# Build verification · 0.1.0

The project was built using JDK 17, Gradle 8.13, Android Gradle Plugin 8.11.1, Kotlin 2.1.21, platform 36 and Android build-tools 35.0.0. The build environment used a temporary local cache of the standard Google and Maven Central artifacts. The supplied project resolves its dependencies from public repositories.

| Check | Observed result |
| --- | --- |
| Android debug app and practice app | Both assembled. Minimum API 31 and target API 36. |
| Instrumentation APK | Compiled and signed. See device status below. |
| Android lint | No issues in `:app:lintDebug`. |
| Core JVM | 12 tests passed, zero skipped. |
| Provider JVM | 6 tests passed, zero skipped. |
| Python edge | 5 tests passed against loopback fakes. |
| Cross-process smoke | Compiled JVM Responses and compatible chat adapters, with structured output on and off for chat, traversed the Python gateway to a fake HTTP upstream. All three decoded the expected node. |
| Action schema | Validated its 10 variants as a JSON Schema. The resource in the app APK matched the source bytes. |
| Artifact integrity | All three debug APKs passed signature verification and four-byte zip alignment. |
| R8 release | Unsigned, minified release assembled. The packaged JSON matched the source and the manifest retained both Android services. |

## Debug downloads

| Output | Bytes | SHA-256 |
| --- | ---: | --- |
| OpenDroidDive-debug.apk | 26,296,847 | `99d28b48ecbe5704aeb3c501b9c2607d493655f22fdb8cad7106c02fc6538109` |
| DivePractice-debug.apk | 10,369 | `11302c1924c2027dcab5d840bfc4fbdf6fca0d2794b2a121fd6a39593c4bb82c` |

These are disposable debug builds. Keep your release signing credentials private and build your own production package. Gradle reports deprecation notices for eventual Gradle 9 migration. Stay with the included wrapper for the tested configuration.

## Device and network scope

All four Android assertions passed under Robolectric 4.15.1 simulating API 31 with native graphics. The host harness used a temporary copy of the same test methods, a different runner, local Android platform jars and a diagnostic print of the simulated view hierarchy. These checks cover disclosure, switching to OpenAI and showing the model settings, schema lookup and bitmap masking.

A separate unaccelerated Android 12 emulator reached ADB but its system server hit a watchdog restart before boot completed. The package installer was unavailable during startup. Connected instrumentation and live accessibility, gestures, overlays, MediaProjection, microphone and TTS remain unverified on a running device. The CI workflow is supplied and has not been run on GitHub.

No paid provider, live OSS model, real account, payment or user screen was used. The build has no Play approval. Run the [device matrix](TESTING.md) and model compatibility checks in [the architecture notes](ARCHITECTURE.md) before deployment.
