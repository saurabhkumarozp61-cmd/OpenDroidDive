# Test plan

Use only synthetic data and a disposable test profile. The included practice application has no declared runtime permissions and no upstream network. The Android app is debuggable in this workflow.

## Automated tests

```sh
./gradlew :core:test :providers:test :app:assembleDebug :practice:assembleDebug :app:assembleDebugAndroidTest
./gradlew :app:lintDebug
python -m unittest discover -s edge -v
adb devices
./gradlew :app:connectedDebugAndroidTest
```

For a host-only Android simulation run `python3 tools/host_checks.py` with JDK 17 and `ANDROID_HOME` set. It stages a temporary copy, swaps only the test runner, and downloads Robolectric and its Android platform dependencies. It leaves the shipping build and connected-device tests unchanged. The separate CI device job needs a Linux runner with working hardware virtualization.

The core tests cover the ten variants, malformed input, expiry and single use, wrong window/package, sensitive operations, privacy and rate gating, fallback and cancellation. Provider tests use MockWebServer and replay. The Python suite uses disposable HTTP and WebSocket servers on loopback. The Compose tests cover initial consent, routing UI, packaged schema lookup and bitmap masks. The test APK does not enable accessibility or approve projection.

## Device matrix

Run on API 31, 33, 34 and 36, including a manufacturer build with aggressive background management. Use both portrait and landscape, larger system fonts and at least one non-English locale. Run these separately from automated tests. Record failures and timings without recording sensitive screens.

| Scenario | Procedure and expected outcome |
| --- | --- |
| Disclosure | Decline access. Start stays disabled. Grant service and overlay access manually. Check that consent is required on a fresh setup. |
| Coach | Launch the default practice goal. Tap Next. Only Blue is outlined. The sample still says “Choose a color” until you tap it. Move the panel and check bounds. |
| Execute | With the same goal, reject first. The label stays unchanged. On a fresh step approve once. Expect “Blue selected” and the offline session to end. Repeat with Long press Green and Type Hello. |
| Stale review | Change a control or switch apps while review is open. Verify no stale action runs. Let a separate review expire after 15 seconds. Rotate or lock the phone. Check that the overlay disappears. |
| Barge-in | Delay a mock provider. Tap Edit / Mic before it responds. Try a spoken correction, a typed correction, and cancellation. Verify that no old operation is dispatched. Deny the mic and try text. |
| Capture lifecycle | Opt in with a synthetic canvas target. Deny projection and retry. Check the typed foreground notification, one-time consent and system stop callback. Pause and Stop must release Surface, ImageReader and projection. Check rotation and process death. |
| Frame safety | Put a synthetic address in a node and a fake token on the canvas. Inspect the actual JPEG preview. Reject it. Verify the edge receives no JPEG. Never assume arbitrary canvas text was detected. Check unchanged and minimally changed grids. |
| High risk | With synthetic controls named Send, Delete, Pay, Allow, OTP and Password, verify manual takeover or a hard stop. Test a disguised control to confirm that an ordinary action still requires approval. |
| Policy denial | Use a second app, split screen, permission dialog, secure screen or denied package. Confirm the session does not dispatch there. Revoke overlay permission during a stalled request. |
| Transport | Exercise 401, 429, timeout, refusal, malformed extra field and image size overflow. Verify refusals and invalid actions stop. A temporary failure may use the configured planner or offline matcher. |
| Costs | Enter known per-million inputs and verify the recorded usage and elapsed times against fake response counts. Missing usage must display unknown. Test eight requests and five-minute expiry. |
| Release | Run `:app:assembleRelease`, sign privately, repeat schema and service tests under R8, review logs and permissions, and measure memory/battery over repeated sessions. |

Examine `adb shell dumpsys media_projection` and `adb shell dumpsys window` after teardown on your own test profile. Avoid exporting raw dumps as they can contain unrelated personal information.
