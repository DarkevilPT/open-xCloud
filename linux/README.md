# open-xCloud Linux ARM64 beta

This is the experimental native Linux client distributed alongside the Android beta. Its horizontal dashboard follows the Android library's dark navy and green visual language, with All games, My games, Recently played and Favorites views, persistent favorites, account/search/settings actions, selectable Classic, Glass and Material You themes, search, game streaming, remote play, controller support and diagnostics.

The native Linux implementation is a separate Rust desktop application. Its xCloud transport and playback engine are derived from [Nimbus](https://github.com/chneau/nimbus) at commit `ca0cd7d` under the MIT License; see `LICENSE` and `THIRD_PARTY_NOTICES.md`. It does not run the Android APK, and it is not yet feature-identical: the Linux beta currently has English-only UI and manual AppImage updates. Android sign-in and settings data are not shared with Linux.

## Build on Linux ARM64

Use Ubuntu 22.04 ARM64 or a compatible glibc 2.35+ distribution. Install the native build and display dependencies:

```sh
sudo apt-get install build-essential pkg-config cmake clang libclang-dev nasm \
  libva-dev libdrm-dev libudev-dev libasound2-dev libx11-dev libxkbcommon-dev \
  libxkbcommon-x11-0 libvulkan-dev pax-utils patchelf squashfs-tools file curl
```

Install the pinned Rust toolchain with mise, then build and package:

```sh
mise trust
mise install
```

`mise install` builds the minimal static FFmpeg libraries used for H.264 and Opus decoding. To create an AppImage, install the pinned ARM64 `appimagetool` from `.github/workflows/linux-appimage.yml`, then run:

```sh
mise run package
```

The AppImage and portable binary archive are written to `target/linux-arm64/`. A Linux graphics driver with Vulkan or OpenGL support is required; the host's graphics driver is intentionally not bundled. The AppImage requires FUSE 2, or can run with `--appimage-extract-and-run`.

When an Android prerelease is published in this repository, CI builds the Linux ARM64 assets and appends them to that same GitHub release after confirming its APK is present. Already-published prereleases can be populated with the workflow's manual `release_tag` and `publish` inputs.
