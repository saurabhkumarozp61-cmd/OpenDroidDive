import base64
import unittest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer
from gateway import Config, create_app, CLOUD, CHAT, REALTIME, auth

TOKEN = "test-device-token-only"
BODY = {"model": "fake", "input": [{"role": "user", "content": [{"type": "input_text", "text": "test"}]}],
        "store": False, "max_output_tokens": 1400}


class GatewayTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.requests = []
        upstream = web.Application()

        async def handler(req):
            self.requests.append((req.path, req.headers.get("Authorization"), await req.json()))
            return web.json_response({"ok": True})

        async def transcription(req):
            ws = web.WebSocketResponse()
            await ws.prepare(req)
            async for message in ws:
                item = message.json()
                self.requests.append(item)
                if item["type"] == "session.update":
                    await ws.send_json({"type": "session.updated"})
                if item["type"] == "input_audio_buffer.commit":
                    await ws.send_json({"type": "conversation.item.input_audio_transcription.completed",
                                        "transcript": "blue"})
                    break
            return ws

        upstream.router.add_post(CLOUD, handler)
        upstream.router.add_post(CHAT, handler)
        upstream.router.add_get(REALTIME, transcription)
        self.upstream = TestServer(upstream)
        await self.upstream.start_server()
        origin = str(self.upstream.make_url("/")).rstrip("/")
        self.client = TestClient(TestServer(create_app(Config(TOKEN, frozenset(["fake"]), "cloud-key",
                                                               origin, "oss-key", True, origin))))
        await self.client.start_server()

    async def asyncTearDown(self):
        await self.client.close()
        await self.upstream.close()

    async def test_edge_key_is_replaced(self):
        response = await self.client.post(CLOUD, json=BODY, headers=auth(TOKEN))
        self.assertEqual(200, response.status)
        self.assertEqual({"ok": True}, await response.json())
        self.assertEqual([(CLOUD, "Bearer cloud-key", BODY)], self.requests)

    async def test_oss_isolated(self):
        oss = {"model": "fake", "messages": [{"role": "user", "content": [{"type": "text", "text": "hi"}]}],
               "stream": False, "max_tokens": 768}
        response = await self.client.post(CHAT, json=oss, headers=auth(TOKEN))
        self.assertEqual(response.status, 200)
        self.assertEqual(self.requests[0][1], "Bearer oss-key")

    async def test_denied_before_network(self):
        for change, token, code in [({}, "", 401), ({"store": True}, TOKEN, 400),
                                     ({"tools": []}, TOKEN, 400), ({"model": "other"}, TOKEN, 403),
                                     ({"input": [{"role": "user", "content": [{"type": "input_image",
                                         "image_url": "https://example.org/test"}]}]}, TOKEN, 400)]:
            with self.subTest(change=change):
                r = await self.client.post(CLOUD, json=BODY | change, headers=auth(token))
                self.assertEqual(code, r.status)
        self.assertFalse(self.requests)

    async def test_voice_forces_transcription(self):
        async with self.client.ws_connect(REALTIME + "?intent=transcription", headers=auth(TOKEN)) as ws:
            await ws.send_json({"type": "session.update", "session": {"type": "realtime"}})
            self.assertEqual((await ws.receive_json())["type"], "session.updated")
            await ws.send_json({"type": "input_audio_buffer.append", "audio": base64.b64encode(bytes(4800)).decode()})
            await ws.send_json({"type": "input_audio_buffer.commit"})
            self.assertEqual("blue", (await ws.receive_json())["transcript"])
        self.assertEqual("transcription", self.requests[0]["session"]["type"])

    def test_reject_insecure_remote_origin(self):
        with self.assertRaises(ValueError):
            Config(TOKEN, frozenset(["fake"]), oss="http://example.org")
