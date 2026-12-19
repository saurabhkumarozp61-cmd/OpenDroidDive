# OpenDroid Dive

An Android-first, model-agnostic screen coach and supervised action runner. Kotlin, Compose, an optional Python edge, and a separate permission-free practice app. MIT licensed. Independent project.

**Start offline.** The default goal is “Tap Blue” in Dive Practice. Coach shows a rectangle. Execute asks before each action. Stop and Take over both end the entire session. Pause cancels the step and turns capture off. Edit / Mic cancels first, then accepts text or a reviewed voice transcript. No background listening.

## Three-step quickstart

### 1. Build and install

Use JDK 17, Android SDK platform 36, build-tools 35.0.0, platform-tools, and an Android 12+ test device. Set `ANDROID_HOME` or Android Studio's local SDK path. Use a disposable profile with no real accounts. Install both apps with the included Gradle 8.13 wrapper. On Windows use `gradlew.bat`.

```sh
./gradlew :core:test :providers:test :app:assembleDebug :practice:assembleDebug
adb install -r practice/build/outputs/apk/debug/practice-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

If using the supplied debug APKs directly, install both from the same build. Debug signatures are for testing. A fresh checkout uses your own debug key, so Android may require uninstalling the previous test build before replacing it.

### 2. Pick one route

| Route in Dive | What you need |
| --- | --- |
| Offline | No server or token. Skip to step 3. Commands include `Tap Blue`, `Long press Green`, `Find Amber`, `Scroll down`, `Type Hello`, `Back`, `Home`. |
| Self-hosted | An OpenAI-compatible Ollama or vLLM service on the host. Set `OSS_ORIGIN` to its origin without `/v1`. Use the exact served model name. For image review, run a vision-capable model. |
| OpenAI | Put the upstream API key on the host only. Configure the routine ID and, optionally, a planner ID such as `gpt-6.3-astra` if enabled for your account. Add both IDs to the allowlist. |

For either network route use Python 3.12 and an authenticated edge over USB. The following commands use a POSIX shell. Keep this terminal open. Enter the generated session token on the phone. Do not put provider keys in the APK, repo or phone.

```sh
python3 -m venv .venv
. .venv/bin/activate
python -m pip install -r edge/requirements.txt
python -m unittest discover -s edge -v
adb reverse tcp:8787 tcp:8787
export DIVE_TOKEN="$(python -c 'import secrets; print(secrets.token_urlsafe(32))')"
printf 'Temporary device token = %s\n' "$DIVE_TOKEN"
```

**For local OSS**, start a compatible server first. The example assumes a model already available in Ollama. Change its tag to the served ID from your installation. vLLM commonly uses port 8000. If the server needs a key, set `OSS_API_KEY` in the host environment.

```sh
export OSS_ORIGIN=http://127.0.0.1:11434
export DIVE_MODELS='gemma3:4b'
python edge/gateway.py
```

**For OpenAI**, use an authorized key and model IDs. Enter the key using a hidden terminal prompt. The example model IDs are configurable and availability varies. To enable optional Realtime transcription set `DIVE_AUDIO=1` on the host and enable microphone sharing separately in the app.

```sh
export OPENAI_API_KEY="$(python -c 'import getpass; print(getpass.getpass("OpenAI key > "))')"
export DIVE_MODELS='gpt-4.1-mini,gpt-6.3-astra'
python edge/gateway.py
```

The edge binds to loopback only. On the phone leave the origin at `http://127.0.0.1:8787` for USB. A remote edge needs a separately secured HTTPS origin with WebSocket upgrade support and server authentication. No arbitrary URLs are forwarded. End the edge process, rotate the token, and run `adb reverse --remove tcp:8787` when finished.

### 3. Run a supervised session

Open **OpenDroid Dive**. Read the access disclosure, agree if appropriate, enable the accessibility service and permit display over other apps. Return to Dive, leave the target set to `org.opendroid.practice`, and choose a mode and route. Network routes require a token, model ID and explicit data-sharing consent. For an OSS server without `response_format` support, turn off **Server supports JSON schema**. Local validation remains strict.

Tap **Start Coach**, then **Next** over the practice app. Follow the highlight and check the result. End the session, select Execute and retry. The only approval that can dispatch an action is the current **Approve once** control. For another app enter its exact package, launch it full screen and press Next. **Move** switches the control panel between top and bottom. When editing, confirm the transcript, then press Next back in the target. The command editor stops screen sharing.

If sideload restrictions prevent enabling the service, review your OS's restricted-settings guidance and use an appropriate test profile. Never bypass enterprise controls. Disable the service and overlay permission after testing.

## Source map

| Location | Contents |
| --- | --- |
| `core/src/main/kotlin/org/opendroid/dive/core/` | Contracts, strict parser, frame gate, human approval, policy and router |
| `core/src/main/resources/action.schema.json` | Single schema used locally and in both remote requests |
| `providers/src/main/kotlin/org/opendroid/dive/providers/` | Offline matching, replay, HTTP adapters, streamed transcription |
| `app/src/main/kotlin/org/opendroid/dive/` | Compose setup, accessibility, session, overlay, capture, speech |
| `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/` | Android permissions, services, cleartext policy |
| `practice/` | Isolated sample buttons, text field and scroll surface |
| `edge/gateway.py` | Token authentication, model allowlist, request caps, WebSocket relay |
| [Architecture](docs/ARCHITECTURE.md) | Dataflow, contracts, latency and cost budgets |
| [Security and distribution](docs/SECURITY.md) | Privacy limits, sideloading and Play policy |
| [Testing](docs/TESTING.md) | Automated checks and device matrix |
| [Build verification](docs/VERIFICATION.md) | What was actually exercised for this delivery |

This is a supervised developer build. Test against your own device and endpoints before relying on it. Do not use sensitive accounts, credentials or real transactions.
