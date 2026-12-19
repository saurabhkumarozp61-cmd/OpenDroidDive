"""Single-user loopback edge. No device actions, persistence, arbitrary URLs or API keys in APKs."""
from __future__ import annotations

import asyncio
import base64
import binascii
import hmac
import json
import logging
import os
import time
from collections import deque
from dataclasses import dataclass
from typing import Any
from urllib.parse import urlsplit

from aiohttp import ClientError, ClientSession, ClientTimeout, WSMsgType, web

CLOUD = "/v1/responses"
CHAT = "/v1/chat/completions"
REALTIME = "/v1/realtime"
LIMIT = 524288
LOG = logging.getLogger("dive.edge")


@dataclass(frozen=True)
class Config:
    token: str
    models: frozenset[str]
    key: str = ""
    oss: str = ""
    oss_key: str = ""
    audio: bool = False
    cloud: str = "https://api.openai.com"  # Only tests inject another origin.

    def __post_init__(self):
        if not 16 <= len(self.token) <= 256 or not self.token.isascii() or self.token.startswith("sk-"):
            raise ValueError("Provide a separate random DIVE_TOKEN")
        if not self.models or not (self.key or self.oss):
            raise ValueError("Set DIVE_MODELS and one or both upstreams")
        if self.token in (self.key, self.oss_key):
            raise ValueError("Use separate edge credentials")
        if self.oss:
            u = urlsplit(self.oss)
            if (not u.hostname or u.username or u.password or u.query or u.fragment
                    or u.path not in ("", "/") or not (u.scheme == "https" or
                    (u.scheme == "http" and u.hostname in ("localhost", "127.0.0.1", "::1")))):
                raise ValueError("OSS_ORIGIN needs HTTPS or loopback and no path")

    @classmethod
    def from_env(cls):
        models = frozenset(s.strip() for s in os.getenv("DIVE_MODELS", "").split(",") if s.strip())
        return cls(os.environ["DIVE_TOKEN"], models, os.getenv("OPENAI_API_KEY", ""),
                   os.getenv("OSS_ORIGIN", "").rstrip("/"), os.getenv("OSS_API_KEY", ""),
                   os.getenv("DIVE_AUDIO") == "1")


def auth(key: str) -> dict[str, str]:
    return {"Authorization": "Bearer " + key} if key else {}


def validate(payload: Any, route: str, config: Config) -> dict:
    if not isinstance(payload, dict) or str(payload.get("model")) not in config.models:
        raise web.HTTPForbidden()
    if route == CLOUD:
        if not config.key:
            raise web.HTTPForbidden()
        allowed = {"model", "input", "instructions", "text", "store", "max_output_tokens"}
        if payload.get("store") is not False or payload.get("max_output_tokens") != 1400:
            raise web.HTTPBadRequest()
        messages = payload.get("input")
    else:
        if not config.oss:
            raise web.HTTPForbidden()
        allowed = {"model", "messages", "response_format", "stream", "max_tokens"}
        if payload.get("stream") is not False or payload.get("max_tokens") != 768:
            raise web.HTTPBadRequest()
        messages = payload.get("messages")
    if set(payload) - allowed or not isinstance(messages, list) or not 1 <= len(messages) <= 2:
        raise web.HTTPBadRequest()
    images = 0
    for message in messages:
        if (not isinstance(message, dict) or set(message) != {"role", "content"}
                or message["role"] not in ("user", "system")):
            raise web.HTTPBadRequest()
        content = message["content"]
        if isinstance(content, str) and message["role"] == "system":
            continue
        if not isinstance(content, list) or not 1 <= len(content) <= 2:
            raise web.HTTPBadRequest()
        for part in content:
            if not isinstance(part, dict):
                raise web.HTTPBadRequest()
            kind = part.get("type")
            if kind in ("input_text", "text") and set(part) == {"type", "text"} and isinstance(part["text"], str):
                continue
            if kind not in ("image_url", "input_image") or set(part) != {"type", "image_url"}:
                raise web.HTTPBadRequest()
            image = part["image_url"]
            if isinstance(image, dict) and set(image) == {"url"}:
                image = image["url"]
            if not isinstance(image, str) or not image.startswith("data:image/jpeg;base64,"):
                raise web.HTTPBadRequest()
            images += 1
            try:
                data = base64.b64decode(image.split(",", 1)[1], validate=True)
            except (binascii.Error, ValueError):
                raise web.HTTPBadRequest() from None
            if images > 1 or not 0 < len(data) <= 163840 or not data.startswith(b"\xff\xd8"):
                raise web.HTTPBadRequest()
    return payload


def create_app(config: Config) -> web.Application:
    attempts: deque[float] = deque()
    http: ClientSession

    @web.middleware
    async def guard(request, handler):
        value = request.headers.get("Authorization", "")
        if not hmac.compare_digest(value.encode(), ("Bearer " + config.token).encode()):
            raise web.HTTPUnauthorized()
        if "Origin" in request.headers or request.headers.get("Content-Encoding"):
            raise web.HTTPForbidden()
        now = time.monotonic()
        while attempts and now - attempts[0] > 60:
            attempts.popleft()
        if len(attempts) >= 30:
            raise web.HTTPTooManyRequests()
        attempts.append(now)
        try:
            return await handler(request)
        except (ClientError, TimeoutError):
            LOG.warning("Upstream unavailable")
            raise web.HTTPBadGateway() from None

    async def resources(_app):
        nonlocal http
        async with ClientSession(timeout=ClientTimeout(total=20, connect=5), trust_env=False) as client:
            http = client
            yield

    async def post(request: web.Request):
        if request.content_type != "application/json" or request.query:
            raise web.HTTPBadRequest()
        try:
            payload = validate(await request.json(), request.path, config)
        except (ValueError, TypeError, RecursionError):
            raise web.HTTPBadRequest() from None
        base, key = (config.cloud, config.key) if request.path == CLOUD else (config.oss, config.oss_key)
        async with http.post(base + request.path, headers=auth(key), json=payload, allow_redirects=False) as r:
            if r.status != 200:
                status = r.status if 400 <= r.status <= 599 else 502
                return web.json_response({"error": "upstream rejected request"}, status=status)
            body = bytearray()
            async for chunk in r.content.iter_chunked(8192):
                body.extend(chunk)
                if len(body) > LIMIT:
                    raise web.HTTPBadGateway()
            return web.Response(body=body, content_type="application/json", headers={"Cache-Control": "no-store"})

    async def audio(request: web.Request):
        if not (config.audio and config.key) or request.query_string != "intent=transcription":
            raise web.HTTPForbidden()
        # VERIFY transcription protocol and model when upgrading. Never proxy arbitrary session updates.
        endpoint = config.cloud.replace("https://", "wss://", 1).replace("http://", "ws://", 1)
        endpoint += REALTIME + "?intent=transcription"
        device = web.WebSocketResponse(max_msg_size=32768, compress=False)
        async with http.ws_connect(endpoint, headers=auth(config.key), max_msg_size=LIMIT) as upstream:
            await device.prepare(request)

            async def send():
                started = committed = False
                total = 0
                async for msg in device:
                    if msg.type != WSMsgType.TEXT or committed:
                        break
                    data = json.loads(msg.data)
                    if not isinstance(data, dict):
                        break
                    kind = data.get("type")
                    if kind == "session.update" and not started:
                        started = True
                        await upstream.send_json({"type": "session.update", "session": {
                            "type": "transcription", "audio": {"input": {
                                "format": {"type": "audio/pcm", "rate": 24000},
                                "transcription": {"model": "gpt-live-transcribe"},
                                "turn_detection": None}}}})
                    elif kind == "input_audio_buffer.append" and started:
                        sample = base64.b64decode(data["audio"], validate=True)
                        total += len(sample)
                        if total > 720000 or not 2 <= len(sample) <= 9600 or len(sample) % 2:
                            break
                        await upstream.send_json({"type": kind, "audio": data["audio"]})
                    elif kind == "input_audio_buffer.commit" and total >= 4800:
                        committed = True
                        await upstream.send_json({"type": kind})
                    else:
                        break

            async def receive():
                async for msg in upstream:
                    if msg.type == WSMsgType.TEXT:
                        data = json.loads(msg.data)
                        if data.get("type") == "error":
                            await device.send_json({"type": "error"})
                            break
                        await device.send_str(msg.data)
                        if data.get("type") == "conversation.item.input_audio_transcription.completed":
                            break

            jobs = [asyncio.create_task(send()), asyncio.create_task(receive())]
            try:
                await asyncio.wait(jobs, timeout=24, return_when=asyncio.FIRST_COMPLETED)
            finally:
                for job in jobs:
                    job.cancel()
                results = await asyncio.gather(*jobs, return_exceptions=True)
                for result in results:
                    if isinstance(result, Exception):
                        LOG.warning("Audio relay ended (%s)", type(result).__name__)
                await device.close()
        return device

    app = web.Application(middlewares=[guard], client_max_size=LIMIT)
    app.cleanup_ctx.append(resources)
    app.router.add_post(CLOUD, post)
    app.router.add_post(CHAT, post)
    app.router.add_get(REALTIME, audio, allow_head=False)
    return app


if __name__ == "__main__":
    web.run_app(create_app(Config.from_env()), host="127.0.0.1", port=8787,
                access_log=None, handler_cancellation=True)
