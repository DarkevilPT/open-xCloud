# Contributing to open-xCloud

## Design principles

1. **No WebView, no heavy UI runtimes.** Plain Android views, minimal dependencies, low-allocation
   paths — the app has to stay usable on modest hardware.
2. **Hardware low-latency first.** Verify `MediaCodec` flags (`KEY_LOW_LATENCY`, vendor Codec2
   hooks) and avoid extra GPU blit or `SurfaceTexture` copies.
3. **Measure before optimizing.** Include before/after decode time, FPS, CPU and RAM evidence for
   performance changes.
4. **Never commit secrets or device data.** Tokens, keys, local IPs and `local.properties` stay out
   of git.

## Local development

```sh
./gradlew testDebugUnitTest     # JVM tests: input serialisation, SDP munging, library filtering
./gradlew assembleDebug         # universal APK (arm64-v8a + armeabi-v7a)
./gradlew assembleDebug -Pabi=armeabi-v7a   # single ABI
```

Requires JDK 17 and Android SDK 34.

## Pull requests

- One change per pull request, with a short note on what it fixes and how it was checked.
- Keep the package structure: `auth`, `api`, `webrtc`, `input`, `ui`.
- Android hardware behaviour (decode, input, audio) needs a note about the device and Android
  version it was tested on.
