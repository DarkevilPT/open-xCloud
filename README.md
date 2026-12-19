<p align="center"><img src="assets/logo.png" alt="open-xCloud" width="360"></p>

<h1 align="center">open-xCloud</h1>

<p align="center"><b>Xbox Cloud Gaming, native on Android.</b> No WebView, no browser, no Chromium video
element — just Xbox's own services, WebRTC, the device's hardware decoder and a controller.</p>

<p align="center">
  <a href="https://github.com/DarkevilPT/open-xCloud/releases/latest"><img src="https://img.shields.io/github/v/release/DarkevilPT/open-xCloud?label=download&style=for-the-badge&color=107C10" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?style=for-the-badge" alt="Android 11+">
  <img src="https://img.shields.io/badge/license-MIT-0F62FE?style=for-the-badge" alt="MIT license">
  <img src="https://img.shields.io/badge/status-work%20in%20progress-E8A33D?style=for-the-badge" alt="Work in progress">
</p>

<p align="center"><a href="README.pt.md">🇵🇹 Ler em português</a></p>

---

open-xCloud talks to Xbox's own services, opens the stream over WebRTC, decodes it on the device's
hardware decoder, and sends controller input straight down xCloud's binary input channel. Sign in
once with a Microsoft code, browse your cloud library, press Play, and play with a real controller, a
keyboard and mouse, or the touch screen.

<p align="center"><img src="docs/media/session-menu.png" alt="In-session menu over a running game" width="820"></p>

## The short story

> The Xbox app on Android does not do cloud gaming at all. It only streams from your own console.
>
> Open `xbox.com` in a browser, though, and cloud gaming works fine.

That gap is what this project closes. open-xCloud gives the browser experience a native Android
home: the same cloud library, the same titles, the same account — without a browser tab, a
Chromebook or a PC in the middle.

**What it costs, in plain terms.** Xbox's free tier lets you play a handful of free-to-play cloud
titles in short sessions with ads, roughly 30 minutes at a time. For longer sessions and the full
cloud catalogue you need Xbox Game Pass Ultimate, around $11 a month at the time of writing — prices
change, so check Microsoft's current price before subscribing. **open-xCloud itself is free and
always will be:** it contains no ads, no tracking and no purchases, and it never asks you to pay for
anything. The subscription, if you choose to have one, is between you and Microsoft.

## Contents

- [The short story](#the-short-story)
- [Install](#install)
- [Features](#features)
- [Screens](#screens)
- [Known issues](#known-issues)
- [Disclaimer](#disclaimer)
- [Requirements](#requirements)
- [Build](#build)
- [Signing in](#signing-in)
- [Releases and update channels](#releases-and-update-channels)
- [Layout](#layout)

## Install

1. Download the APK from the [latest release](https://github.com/DarkevilPT/open-xCloud/releases/latest).
2. Allow your browser or file manager to install unknown apps, then open the APK.
3. Launch open-xCloud and sign in with your Microsoft account (see [Signing in](#signing-in)).

The app updates itself: **Settings › Update app** offers the **stable** channel (released, tested
builds) and the **beta** channel (the newest debug build on GitHub). It downloads the APK and hands
it to Android's installer, so the system's own confirmation still applies.

Every published build is signed with the same project key, so a new release installs **on top of the
previous one**: your sign-in, favourites, settings and saved on-screen layout carry over and there is
no uninstall step. (Builds up to and including 0.9.0 were signed with throwaway debug keys, so that
one upgrade from an older install still needs a manual uninstall. From 0.9.1 onward updates are in
place.)

If Android ever refuses an update, the app's Update screen now checks the key of the download before
opening the installer and says so plainly instead of failing silently, with a button that removes the
old package.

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
- **A session that owns the screen.** The status and navigation bars hide while you play, and the
  session pill offers stats, Fit / Stretch / Fill, on-screen controls and exit without ever leaving
  the stream.
- **Settings that work.** Account and updates first, then language, storefront, stream quality,
  region, stats overlay, rumble, stick deadzone and screen fit — as dropdowns, in 28 languages the
  catalogue also offers, chosen from the device locale on first launch. No screen ever falls back to
  English mid-page.
- **Three themes.** Settings › Theme keeps the original deep-navy shell as **Classic**, switches the
  whole app to **Liquid glass** — translucent films, soft light borders, a colour-lit night sky and a
  blurred backdrop behind every overlay on Android 12+ — or to **Material You**, whose tonal
  surfaces and accents are taken from your wallpaper on Android 12+ and from the Material 3 dark
  baseline on Android 11.
- **Dashboard.** Section tabs (all games, recently played, favourites) in a pill at the top with
  search, account and settings beside them — text in landscape, Xbox-style home and library glyphs in
  portrait, where labels would truncate — a wall of square covers on a night sky with each name
  inside its frame, the wordmark and a connection dot bottom-left, and controller glyphs that double
  as touch shortcuts bottom-right.
- **Menu behind the mark.** Tap the wordmark for your gamertag and tier, Make this my default
  launcher, Settings and Close app. Long-press a cover for Play and Add or Remove favourite.
- **On-screen controls, laid out as an Xbox pad.** Triggers and shoulders at the corners, D-pad and
  left stick, ABXY and the right stick, L3/R3, View/Menu and a top-centre controller that puts the
  pad away. Size and opacity are settings, and Edit controls opens a layout editor where every
  control is dragged to its place and sized with − / +; Reset restores the preset. Off by default.
- **Diagnostics.** Device, language, settings, hosts, timings and a timestamped event log, shareable
  as a text file straight from Settings.
- **Phones, tablets and TV.** Responsive poster grid, no orientation lock outside the stream,
  system-bar insets honoured, leanback entry and banner.

## Screens

| In a session | The session menu |
| --- | --- |
| ![Gameplay with the on-screen pad](docs/media/session-gameplay.png) | ![Session menu with fit and controls options](docs/media/session-menu.png) |

The clip below is from a real phone session, not a mockup.

<p align="center"><img src="docs/media/screen-fit.gif" alt="A recorded session showing the on-screen pad and the fit menu" width="820"></p>

## Known issues

> **This is a work in progress.** open-xCloud is a hobby client that grows from what actually breaks
> on real devices. Expect rough edges between releases.

- **Screen fit and panel sizes.** How a stream maps onto different phone, tablet and TV aspect ratios
  is still being tuned. A device may letterbox, crop slightly, or need **Fit**, **Stretch** or
  **Fill** picked by hand from the session menu before it looks right; rotating mid-session or
  starting on an unusual panel can leave the picture at the wrong shape until the session restarts.
  The clip in [Screens](#screens) shows this being worked through on a phone.
- **Hardware decoders vary.** Codec and resolution negotiation depends on the device's decoder
  (some advertise HEVC and then refuse 1080p). The app falls back to H.264, but a stubborn decoder
  may need a second Play.
- **Signing.** Releases are signed with one project key so updates install in place. A build from a
  different signature cannot be installed over this one, and the Update screen will say so.
- **Updates need GitHub.** The in-app updater calls the GitHub API. On networks that block it, the
  update screen reports the failure instead of hanging, and the APK can always be sideloaded.
- **Not every title behaves.** Some games send their own Xbox Guide prompt or require a specific
  input layout; report the title with its diagnostics.

Found something else? Open an [issue](https://github.com/DarkevilPT/open-xCloud/issues) with the
device model, Android version and the diagnostics text from **Settings › Diagnostics › Share
diagnostics**.

## Disclaimer

open-xCloud is **free and open source under the [MIT license](LICENSE)**. Anyone may use it, fork
it, change it, strip it apart, ship their own build or abuse it however they like — that is what the
license is for. If you fork it, keep `LICENSE` and `NOTICE` so the work that came before you is
credited.

It is an **unofficial client**: not affiliated with, endorsed by, or sponsored by Microsoft or Xbox.
You sign in with your own Microsoft account and play what your own subscription includes; nothing
here grants access to games you do not own or a subscription you do not pay for. Running it against
Xbox's services is your own decision and your own responsibility — the authors provide no warranty of
any kind, and Microsoft's terms of service still apply to your account.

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

## Releases and update channels

The in-app updater reads this repository's GitHub releases, so the release flags are the contract:

| Channel | GitHub | Tag |
| --- | --- | --- |
| Stable | a published release **without** the prerelease flag, carrying the tested APK | `vX.Y.Z` |
| Beta | the newest published release, prereleases included | `vX.Y.Z-beta` |

```bash
# beta: a build to try on a phone
gh release create v0.9.1-beta ./open-xCloud-0.9.1-debug.apk --repo DarkevilPT/open-xCloud \
  --title "open-xCloud 0.9.1 beta (debug)" --prerelease --notes "..."

# stable: promote the build that has held up
gh release create v0.9.1 ./open-xCloud-0.9.1-debug.apk --repo DarkevilPT/open-xCloud \
  --title "open-xCloud 0.9.1" --notes "..."
```

### Signing releases

Release builds are signed with a single project key so the updater can replace the installed app.
The key is never committed: put it at `keystore/open-xcloud.jks` (ignored by git) or point
`OPENXCLOUD_KEYSTORE` at it, with `OPENXCLOUD_STORE_PASSWORD`, `OPENXCLOUD_KEY_ALIAS` and
`OPENXCLOUD_KEY_PASSWORD` if the defaults do not apply. Without a key Gradle falls back to the
Android debug key and every build gets a different signature, which is fine for poking at the code
but breaks updates.

## Layout

| Path | Contents |
| --- | --- |
| `app/src/main/java/com/openxcloud/auth` | Microsoft device-code flow, token refresh, xCloud login |
| `app/src/main/java/com/openxcloud/api` | Cloud catalogue, library, session API and the GitHub update client |
| `app/src/main/java/com/openxcloud/webrtc` | WebRTC session, SDP handling, low-latency decoder |
| `app/src/main/java/com/openxcloud/input` | Controller/keyboard input encoding and rumble |
| `app/src/main/java/com/openxcloud/diagnostics` | Event log and the shareable diagnostics report |
| `app/src/main/java/com/openxcloud/ui` | Library, sign-in, stream screen, covers, favourites, settings, updater |
| `docs/media` | Screenshots and the screen-fit clip used above |
