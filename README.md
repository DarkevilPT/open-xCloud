<p align="center"><img src="assets/logo.png" alt="open-xCloud" width="300"></p>

<h1 align="center">open-xCloud</h1>

<p align="center"><b>🎮 Xbox Cloud Gaming, native on Android and Linux.</b><br>
No WebView. No Chromium. No browser in the middle — just WebRTC, a real decoder and your controller.</p>

<p align="center">
  <a href="https://github.com/DarkevilPT/open-xCloud/releases/latest"><img src="https://img.shields.io/github/v/release/DarkevilPT/open-xCloud?label=download&style=for-the-badge&color=107C10" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?style=for-the-badge" alt="Android 11+">
  <img src="https://img.shields.io/badge/Linux-ARM64-8CCF4D?style=for-the-badge" alt="Linux ARM64">
  <img src="https://img.shields.io/badge/license-GPL--3.0--or--later-0F62FE?style=for-the-badge" alt="GPL-3.0 license">
</p>

<p align="center"><a href="README.pt.md">🇵🇹 Ler em português</a></p>

<p align="center"><img src="docs/media/readme-hero.png" alt="open-xCloud library and a native cloud gaming session" width="100%"></p>

---

## 🎬 Real gameplay

<div align="center"><img src="docs/media/session-linux.gif" alt="Path of Exile 2 streaming in open-xCloud on Linux" width="820"><br><i>Path of Exile 2 on the Linux client. Recorded, not a mockup.</i></div>

## ✨ What's inside

- 🎮 **Native cloud gaming** — Xbox's own services over WebRTC, decoded natively. No browser engine.
- 🕹️ **Controller-first** — dashboard, settings, menus and the in-session panel all move with a gamepad, with a visible focus ring and automatic scrolling.
- 📚 **Your library** — cloud shelf, owned Xbox games, favourites and instant search.
- 🎨 **Four looks** — Classic, Liquid Glass, Material You and OpenGamepadUI.
- 🌍 **29 languages** — English, Português, Español, Français, Deutsch, 日本語, 한국어, العربية and more.
- 📱 **Any screen** — phone, tablet, TV and Linux desktop, with or without on-screen controls.
- 🔔 **Built-in updates** — install stable or beta straight from Settings.

## 🖼️ Screens

<table>
<tr>
<td width="60%" align="center"><img src="docs/media/library-landscape.jpg" alt="The open-xCloud library"><br><b>Your library</b> — covers, badges, favourites and search.</td>
<td width="40%" align="center"><img src="docs/media/session-linux.jpg" alt="A live session with on-screen controls"><br><b>In the game</b> — touch pad, live stats and the session bar.</td>
</tr>
</table>

## 🚀 Install

1. ⬇️ Download the APK from the [latest release](https://github.com/DarkevilPT/open-xCloud/releases/latest).
2. 📂 Allow installs from unknown apps, then open the APK.
3. 🔐 Sign in with your Microsoft account and press **Play**.

**Linux ARM64:** grab `open-xCloud-linux-arm64.AppImage` from the same release, run `chmod +x` and launch it. Needs glibc 2.35+ and a Vulkan/OpenGL driver. Details in [`linux/README.md`](linux/README.md).

> 💡 Already using it? **Settings → Update app** installs the new version over the old one and keeps your sign-in, favourites and settings.

## 🎮 Controller

| Action | What it does |
| --- | --- |
| **D-pad / left stick** | Move between covers, settings and session controls |
| **A** | Open / select / toggle |
| **B** | Back / close the current panel |
| **X** | Search |
| **Y / Menu** | Open Settings |
| **LB / RB** | Switch tabs |
| **L3 + R3** | Open the in-session panel |
| **View + Menu** | Open the Xbox menu (save / quit in game) |

## 🛠️ Build

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

JDK 17, Android SDK 34, NDK 28.2. APK output: `app/build/outputs/apk/debug/app-debug.apk`.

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

open-xCloud is **free and open source under the [GNU GPL v3](LICENSE)**. It is an unofficial client, not affiliated with or endorsed by Microsoft or Xbox. Sign in with your own account and play only the games and subscriptions you own. Microsoft's terms of service still apply.
