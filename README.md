<p align="center"><img src="assets/logo.png" alt="open-xCloud" width="320"></p>

<h1 align="center">open-xCloud</h1>

<p align="center"><b>🎮 Xbox Cloud Gaming, native on Android.</b><br>
No WebView. No Chromium. No browser in the middle — just WebRTC, hardware decoding and your controller.</p>

<p align="center">
  <a href="https://github.com/DarkevilPT/open-xCloud/releases/latest"><img src="https://img.shields.io/github/v/release/DarkevilPT/open-xCloud?label=download&style=for-the-badge&color=107C10" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?style=for-the-badge" alt="Android 11+">
  <img src="https://img.shields.io/badge/Linux-ARM64%20beta-8CCF4D?style=for-the-badge" alt="Linux ARM64 beta">
  <img src="https://img.shields.io/badge/license-GPL--3.0--or--later-0F62FE?style=for-the-badge" alt="GPL-3.0 license">
</p>

<p align="center"><a href="README.pt.md">🇵🇹 Ler em português</a></p>

<p align="center"><img src="docs/media/readme-hero.png" alt="open-xCloud library and a native cloud gaming session" width="100%"></p>

---

## ✨ Why open-xCloud?

- 🎮 **Native cloud gaming** — Xbox's own services, WebRTC and the device's hardware decoder. No browser engine.
- 📚 **Your games, clearly organised** — the cloud shelf, your owned Xbox library, favourites and search.
- 🕹️ **Controller-first** — the dashboard, settings, sub-menus and in-session panel are all reachable with a gamepad.
- 🌍 **29 languages** — English, Português, Español, Français, Deutsch, 日本語, 한국어, العربية and many more.
- 🎨 **Three looks** — Classic, Liquid Glass and Material You.
- 📱 **Phone, tablet or TV** — portrait, landscape and immersive fullscreen streaming.
- 🔔 **Built-in updates** — stable and beta channels directly inside Settings.
- 🧩 **On-screen controls** — Xbox-style touch pad with presets, size, opacity, colour and an editor.

## 🖼️ Screens

<table>
<tr>
<td width="60%" align="center"><img src="docs/media/library-landscape.jpg" alt="The Open-xCloud library on a tablet"><br><b>Your library</b> — covers, badges, favourites and instant search.</td>
<td width="40%" align="center"><img src="docs/media/library-portrait.jpg" alt="The Open-xCloud library on a phone"><br><b>On a phone</b> — tabs become Xbox glyphs.</td>
</tr>
<tr>
<td align="center"><img src="docs/media/session-icons.jpg" alt="A live cloud gaming session"><br><b>In the game</b> — fit controls, live telemetry and the session menu.</td>
<td align="center"><img src="docs/media/session-portrait.jpg" alt="A game running inside open-xCloud"><br><b>Immersive streaming</b> — no browser, no borders.</td>
</tr>
</table>

<div align="center"><img src="docs/media/session.gif" alt="Recorded cloud gaming session" width="760"><br><i>Recorded on a phone. Not a mockup.</i></div>

## 🚀 Install

1. ⬇️ Download the APK from the [latest release](https://github.com/DarkevilPT/open-xCloud/releases/latest).
2. 📂 Allow your browser or file manager to install unknown apps, then open the APK.
3. 🔐 Launch open-xCloud and sign in with your Microsoft account.

**Linux ARM64 beta:** Android prereleases also receive `open-xCloud-linux-arm64.AppImage` in the same GitHub release. Make it executable with `chmod +x` and launch it. The native Linux app is experimental and not yet feature-identical to Android; its build is based on the Nimbus native xCloud engine, with attribution and details in [`linux/README.md`](linux/README.md). It requires Linux ARM64 with glibc 2.35+ and a working Vulkan/OpenGL driver.

> 💡 Already using open-xCloud? Use **Settings → Update app** and choose **Stable** or **Beta**. Updates install over the existing app and keep your sign-in, favourites and settings.

## 🎮 Controller & menus

| Action | What it does |
| --- | --- |
| **D-pad / left stick** | Move between covers, settings, dropdown options and session controls |
| **A** | Open / select / toggle |
| **B** | Back / close the current panel |
| **X** | Search |
| **Y / Menu** | Open Settings on the dashboard |
| **L3 + R3** | Open the in-session panel |
| **View + Menu / Back** | Open the Xbox Menu (save / quit in game) |
| **LB / RB** | Switch library tabs |

Both **Settings** and the **in-session panel** support nested sub-settings with the gamepad. Focus returns to the option you just changed instead of jumping back to the top.

## 🌍 Languages & themes

The interface follows your device locale on first launch and can be changed anytime in **Settings → Language**.

**Languages:** English · Português (Brasil) · Português (Portugal) · Español (España) · Español (México) · Français · Deutsch · Italiano · Nederlands · Dansk · Norsk · Svenska · Suomi · Polski · Čeština · Slovenčina · Magyar · Română · Български · Hrvatski · Ελληνικά · Русский · Українська · Türkçe · 日本語 · 한국어 · 中文（简体） · 中文（繁體） · العربية

**Themes:** Classic · Liquid Glass · Material You

## 🛠️ Build

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

Requirements: JDK 17, Android SDK 34, NDK 28.2. APK output: `app/build/outputs/apk/debug/app-debug.apk`.

<details>
<summary>Release signing</summary>

Set `OPENXCLOUD_KEYSTORE` (or place the key at `keystore/open-xcloud.jks`) before building. Without a key Gradle uses the Android debug key, which is fine for testing but cannot update an installed release.

</details>

## 🙏 Credits

- [OpenCloudGaming/OpenNOW](https://github.com/OpenCloudGaming/OpenNOW) — native streaming knowledge and inspiration.
- [kazar-root/LunaONE](https://github.com/kazar-root/LunaONE) — the project that pushed this idea forward.
- [The412Banner/BannerCloud](https://github.com/The412Banner/BannerCloud) — the Vulkan compositor behind the optional Vulkan path.
- [zortos293](https://github.com/zortos293), [Kief5555](https://github.com/Kief5555) and [kazar-root](https://github.com/kazar-root) — shared work that made this possible.

## ⚖️ Disclaimer

open-xCloud is **free and open source under the [GNU GPL v3](LICENSE)**. It is an unofficial client and is not affiliated with, endorsed by or sponsored by Microsoft or Xbox. You sign in with your own account and use only the games and subscriptions you already own. Microsoft's terms of service still apply.
