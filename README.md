# open-xCloud

A native Android client for Xbox Cloud Gaming. No WebView, no browser: open-xCloud talks to Xbox's
own services, opens the stream over WebRTC, decodes it on the device's hardware decoder, and sends
controller input straight down xCloud's binary input channel.

Sign in once with a Microsoft code, browse your cloud library, press Play, and play with a real
controller, a keyboard and mouse, or the touch screen.

## Features

- **Dashboard first.** The app opens straight to your library shell; sign-in is a button in the top
  bar, and a stored session is restored silently in the background.
- **Sign-in without a browser page embedded.** Microsoft's device-code flow: the app shows a code,
  you approve it on any phone or computer, and it signs in by itself and syncs the library. The code
  screen offers Copy code and Open login page, and polling starts within a second of the code
  appearing.
- **Resilient networking.** Requests fall back to DNS-over-HTTPS when the carrier resolver fails, and
  transient failures during sign-in are retried instead of aborting the flow.
- **The whole catalogue, signed in or not.** Signed out, the library is Xbox's public Game Pass
  cloud shelf (300+ titles, each with its xCloud title id). After signing in, the session service's
  own title list is merged in, so anything your account can stream — including titles the public
  shelf does not carry — appears too, with your recently played ones pinned first.
- **Cloud badge.** Every tile that streams on cloud carries the cloud mark, like play.xbox.com.
- **Cover art** cached at low memory cost, search, filters and local favourites.
- **Native streaming.** `libwebrtc` renders straight onto a `SurfaceView` through a hardware
  `MediaCodec` decoder, with low-latency flags and vendor hooks where the device offers them — no
  Chromium `<video>` element in the path.
- **Native input.** Android key and motion events are serialised into xCloud's little-endian binary
  input DataChannel, with a configurable inner deadzone and rumble through the vibrator.
  `Select + Start` toggles the in-stream overlay.
- **Live telemetry.** Decoder name, low-latency indicator, resolution, decode time, FPS, ping,
  bitrate and frame loss.
- **Settings that work.** Stream quality, region, stats overlay, rumble, stick deadzone, app
  language (English, Português, Español, Français) and storefront — all applied to the session, not
  decorative switches.
- **Dashboard.** Section tabs (all games, recently played, favourites) in a pill at the top with
  search and settings beside it, a wall of large covers on a night sky, the wordmark and connection
  state bottom-left, and controller glyphs bottom-right — the same shape as LunaONE's library.
- **Phones, tablets and TV.** Responsive poster grid, no orientation lock outside the stream,
  system-bar insets honoured, leanback entry and banner.

## Requirements

- Android 11 (API 30) or newer, `arm64-v8a` and/or `armeabi-v7a`.
- An Xbox Game Pass Ultimate account for cloud titles.
- A controller (Bluetooth or USB) is recommended; a touch layout also works.

## Build

```bash
./gradlew :app:assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/app-debug.apk`. Requirements: JDK 17, Android SDK
`platforms;android-34` and `build-tools;34.0.0`.

```bash
./gradlew testDebugUnitTest     # input serialisation, SDP munging, library filtering
./gradlew assembleDebug -Pabi=armeabi-v7a   # single-ABI build for 32-bit devices
```

## Signing in

1. Open the app — your library shell appears. Tap **Sign in** in the top bar.
2. Tap **Open login page**, sign in, and enter the code shown in the app (or tap **Copy code**).
3. Return to open-xCloud — it notices the approval, signs in, and loads your library.

## Layout

| Path | Contents |
| --- | --- |
| `app/src/main/java/com/openxcloud/auth` | Microsoft device-code flow, token refresh, xCloud login |
| `app/src/main/java/com/openxcloud/api` | Cloud catalogue, library and session API client |
| `app/src/main/java/com/openxcloud/webrtc` | WebRTC session, SDP handling, low-latency decoder |
| `app/src/main/java/com/openxcloud/input` | Controller/keyboard input encoding and rumble |
| `app/src/main/java/com/openxcloud/ui` | Library, sign-in, stream screen, covers, favourites |

## Legal

Unofficial client. Not affiliated with, endorsed by, or sponsored by Microsoft or Xbox. You sign in
with your own account and play what your subscription includes. See `LICENSE` and `NOTICE`.
