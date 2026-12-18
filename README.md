# open-xCloud

<p align="center"><img src="assets/logo.png" alt="open-xCloud" width="340"></p>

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
- **Cover art** cached at low memory cost, search, filters and local favourites, tiles that this
  account cannot start dimmed rather than hidden.
- **Native streaming.** `libwebrtc` renders straight onto a `SurfaceView` through a hardware
  `MediaCodec` decoder, with low-latency flags and vendor hooks where the device offers them — no
  Chromium `<video>` element in the path.
- **Native input.** Android key and motion events are serialised into xCloud's little-endian binary
  input DataChannel, with a configurable inner deadzone and rumble through the vibrator.
  `Select + Start` toggles the in-stream overlay.
- **Live telemetry.** Negotiated codec (read back from the SDP answer), decoder name, low-latency
  indicator, resolution, decode time, FPS, ping, bitrate and frame loss.
- **Settings that work.** Stream quality, region, storefront, stats overlay, rumble, stick deadzone
  and screen fit are dropdowns, and the app speaks 28 languages the catalogue also offers — English,
  Português (Brasil and Portugal), Español (España and México), Français, Deutsch, Italiano,
  Nederlands, Dansk, Norsk, Svenska, Suomi, Polski, Čeština, Slovenčina, Magyar, Română, Български,
  Hrvatski, Ελληνικά, Русский, Українська, Türkçe, 日本語, 한국어, 中文 (简体 and 繁體) and العربية.
  The first launch follows the device language, and no screen ever falls back to English mid-page.
- **Dashboard.** Section tabs (all games, recently played, favourites) in a pill at the top with
  search, account and settings beside them, a wall of square covers on a night sky with each name
  inside its frame, the wordmark and a connection dot bottom-left, and controller glyphs that double
  as touch shortcuts bottom-right.
- **Menu behind the mark.** Tap the wordmark for your gamertag and tier, Make this my default
  launcher, Settings and Close app. Long-press a cover for Play and Add or Remove favourite.
- **On-screen controls, laid out as an Xbox pad.** Triggers and shoulders at the corners, D-pad and
  left stick, ABXY and the right stick, L3/R3, View/Menu and a top-centre controller that puts the
  pad away. Size and opacity are settings, and Edit controls opens a layout editor where every
  control is dragged to its place and sized with − / +; Reset restores the preset. Off by default.
- **Updates from GitHub.** Settings offers an update screen with two channels: **stable** (the
  newest release published without the prerelease flag) and **beta** (the newest published build of
  any kind). The app downloads the APK into its cache and hands it to Android's installer, so the
  system's own confirmation and "install unknown apps" permission still apply. A channel never
  offers a build older than the one installed.
- **Diagnostics.** Device, language, settings, hosts, timings and a timestamped event log, shareable
  as a text file straight from Settings.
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

## Releases and update channels

The in-app updater reads this repository's GitHub releases, so the release flags are the contract:

| Channel | GitHub | Tag |
| --- | --- | --- |
| Stable | a published release **without** the prerelease flag, carrying the tested APK | `vX.Y.Z` |
| Beta | the newest published release, prereleases included | `vX.Y.Z-beta` |

```bash
# beta: a build to try on a phone
gh release create v0.8.0-beta ./open-xCloud-0.8.0-debug.apk --repo DarkevilPT/open-xCloud \
  --title "open-xCloud 0.8.0 beta (debug)" --prerelease --notes "..."

# stable: promote the build that has held up
gh release create v0.8.0 ./open-xCloud-0.8.0-debug.apk --repo DarkevilPT/open-xCloud \
  --title "open-xCloud 0.8.0" --notes "..."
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
| `app/src/main/java/com/openxcloud/diagnostics` | Event log and the shareable diagnostics report |
| `app/src/main/java/com/openxcloud/ui` | Library, sign-in, stream screen, covers, favourites, settings |

## Legal

Unofficial client. Not affiliated with, endorsed by, or sponsored by Microsoft or Xbox. You sign in
with your own account and play what your subscription includes. See `LICENSE` and `NOTICE`.
