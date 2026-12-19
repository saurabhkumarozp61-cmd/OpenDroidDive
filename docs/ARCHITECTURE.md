# Architecture and dataflow

```mermaid
flowchart TD
  U["Next or redirect"] --> S["Session and cancellation"]
  S --> W["Check foreground app and lock state"]
  W --> T["Bounded UI tree"]
  W -->|blocked| H["Manual takeover"]
  T -->|controls available| R["Model router"]
  T -->|opaque or missing controls| C{"Review enabled?"}
  C -->|no| R
  C -->|yes| M["Capture, mask and diff"]
  M --> P{"Share this image?"}
  P -->|approved| R
  P -->|tree only| R
  R --> L["Local matcher"]
  R --> E["Authenticated edge"]
  E --> A["Responses or OSS"]
  L --> G["Safety policy"]
  A --> J["Strict schema validation"]
  J --> G
  G -->|guide| O["Overlay annotations"]
  G -->|sensitive| H
  G -->|execute| B{"Approve once?"}
  B -->|yes| F["Recheck app, tree and expiry"]
  F -->|match| X["One Android action"]
  F -->|changed| H
  B -->|no| O
```

## Control flow

A live accessibility connection is idle until a user-created session. A session holds a main-thread coroutine scope, an explicit target package, one pending decision and one in-flight step. UI input and cancellation are serialized on the main thread. Provider HTTP is asynchronous. Frame processing and PCM acquisition use worker dispatchers. The application does not start a service from boot or listen continuously.

Each **Next** reads one focused application window. The bounded tree contains IDs valid only for that snapshot, parent IDs, roles, labels, bounds, flags and optional checked state. Coordinates are absolute display pixels. A screenshot preserves aspect ratio, and its coordinates map back to the supplied full display width and height. A missing or untrusted active window always denies inspection, even if capture is available.

A planner is used on the first step when configured. Subsequent steps use the routine ID, with the planner as a transient-failure fallback. An offline matcher is last. Failover occurs on an explicit availability failure or router timeout. Authentication errors, malformed output, refusals and safety violations fail closed. A fallback never switches between cloud and self-hosted services. A retry may be billable. Model IDs and prices are inputs, with no dependency on an SDK-specific model enum.

The `AgentProvider` interface exposes a provider ID and `suspend fun propose(turn: Turn): Proposal`. Add an implementation, map the selected route in `SessionConfig` and test it with a mock server. New remote code must call the shared outbound filter and `ActionSchema.decode`. No adapter has a reference to the Android executor.

### Action contract

Each response contains exactly one `action` object. Every field in its variant is required. Unknown fields, duplicate keys, invalid enum values, extra JSON documents and out-of-range values are rejected. The schema uses a root object and a nested `anyOf`. Local checks further restrict text and geometry.

```json
{"action":{"type":"highlight_rect","left":60,"top":410,"right":620,"bottom":510,"caption":"Choose Blue"}}
```

| Type | Required payload | Effect |
| --- | --- | --- |
| tap, long_press | node | Click or hold a live node |
| scroll | node, direction (up or down) | Node scroll, or a short swipe within its bounds |
| type | node, text | Replace accessible field contents, never press Enter |
| back, home | None | One approved system action |
| highlight_rect | left, top, right, bottom, caption | Draw a guide |
| draw_path | points with x and y, caption | Draw a path of 2–32 points |
| ask_confirmation | question | Show a question. Edit / Mic can supply a new instruction. |
| done | message | End the session and display the result |

A guide never reaches the executor. A review expires after 15 seconds and is consumed once. The dispatcher rechecks the same package, window, full filtered tree, action capabilities, mode and policy immediately before dispatch. A previously accepted OS operation cannot be rolled back. A provider cannot grant approval by naming an action or embedding approval text.

## Engineering budgets

These are design targets and limits. Measure on the intended device and network.

| Stage | Budget or cap | Implementation |
| --- | --- | --- |
| Node pass | Target 20–50 ms | ≤120 visible nodes, 300 visits, depth 24. Excess aborts. |
| Offline matching | Target <10 ms | One-turn cache, exact names, unique targets |
| Frame intake | 2.4 s timeout | Opt-in, missing labels or WebView, Canvas, SurfaceView, TextureView |
| Frame transport | Long edge ≤960 px, JPEG quality 68, ≤160 KiB | Black masks before compression. Oversize aborts. |
| Difference gate | ≥2 s since last candidate | 32 × 32 luma samples. At least 11 must differ by ≥16. Returns dirty bounds and gates the full redacted frame. |
| Inference | Target 0.5–3 s, 12 s timeout per provider | At most two distinct remote models per step. Up to about 24 s for serial timeouts. |
| Session | 8 planning steps, 5 minutes | 2 s minimum request interval. 30 authenticated requests/minute per running edge. |
| Voice | ≤10 s sampled audio, 22 s client timeout | 24 kHz mono PCM16, 50 ms chunks, 0.9 s silence cutoff after voice activity |

At most 8 image reviews can reach planning, each with at most two remote attempts. At the cap this is 2.5 MiB of JPEG bytes, approximately 3.34 MiB after base64, excluding text, schemas, audio and headers. No constant video stream is uploaded. Unchanged screens in Coach skip repeat tree requests. A dirty area is a change indicator, not a crop.

Estimated model USD = (input tokens × configured input price + output tokens × configured output price) / 1,000,000. Example only, with 1,200 input tokens at $1/M and 100 output tokens at $4/M, a request costs $0.0016. Eight such requests cost $0.0128 before retries. Unreported usage or unspecified prices show as unknown. Audio billing, hosting, discounted cached tokens and non-token fees need separate metering. The router emits model, elapsed ms, JPEG byte count, usage, outcome and estimated USD without screen content.

## Integration checks before shipping

- Responses uses `POST /v1/responses`, `input_text`, `input_image` with JPEG data URL, `store=false`, `text.format` JSON schema and `max_output_tokens=1400`. Verify model access, vision, structured output subset, refusal behavior and sufficient output allowance for reasoning. The raw parser reads message content under `output[]`.
- Self-hosted uses `POST /v1/chat/completions`, a multimodal content array, `max_tokens=768` and optional `response_format.json_schema`. Verify model-specific chat templates, server flags, image support and response fields.
- OpenAI audio uses `/v1/realtime?intent=transcription`, a transcription `session.update`, PCM append, explicit commit and input transcription delta/completed events. Confirm model ID, endpoint, event names and sample format on both sides. A local TTS voice reads optional guide captions. No conversational audio synthesis is required.
- The SDK-independent adapters use raw HTTP and WebSocket. Keep the `VERIFY` markers and recheck provider documentation when updating models, APIs or endpoint versions.

[Structured outputs](https://developers.openai.com/api/docs/guides/structured-outputs/) · [Vision](https://developers.openai.com/api/docs/guides/images-vision/) · [Realtime transcription](https://developers.openai.com/api/docs/guides/realtime-transcription/) · [Astra model](https://developers.openai.com/api/docs/models/gpt-6.3-astra/)
