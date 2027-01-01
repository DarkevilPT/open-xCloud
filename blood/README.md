# open-xCloud Linux Desktop

Native Linux desktop client for **open-xCloud**, built with Blood (`pkg/ui`, native Wayland/X11, Vulkan via `wgpu-native` v29, HarfBuzz/FreeType text rendering, and system `libcurl` TLS).

## Highlights

- Horizontal Android-matched layout with Steam Big Picture hero focus strip
- Live Xbox Cloud Gaming catalog and real CDN cover art caching (`~/.cache/open-xcloud/covers`)
- Vector icons, Starfield night-sky backdrop, and NeonFrame double-ring selection glow
- Four switchable themes: **Classic**, **Liquid Glass**, **Material You**, and **OpenGamepadUI**
- Working classic **Minimize**, **Maximize**, and **Close** window controls on both Wayland (`xdg_toplevel`) and X11 (ICCCM/EWMH), plus native OS titlebar decorations
- Microsoft OAuth2 device-code sign-in and manual GitHub Releases update checks using system `libcurl` / OpenSSL TLS

## Toolchain setup

Blood is the primary toolchain for this client. Install the pinned compiler (0.0.23, matching
CI and `package.lock`) with the official installer and verify check/test/build in one command:

```bash
make blood-setup
```

This runs `blood/packaging/linux/setup-toolchain.sh`, which installs Blood into `~/.blood`
via https://github.com/anomalyco/blood, adds `~/.blood/bin` to your shell profile and
`~/.local/bin/blood`, then runs `blood check`, `blood test` and `blood build --dev`.
Use `bash blood/packaging/linux/setup-toolchain.sh verify` to re-verify an existing machine.

## Build and Test

```bash
cd blood
BLOOD_CC="$PWD/packaging/linux/blood-clang" blood check
BLOOD_CC="$PWD/packaging/linux/blood-clang" blood test
BLOOD_CC="$PWD/packaging/linux/blood-clang" blood build -o target/open-xcloud
```

## Fast dev loop

```bash
make dev-build    # incremental `blood build --dev --symbols`, updates the persistent AppDir
make dev-run      # runs AppDir/AppRun with the bundled libraries; logs to dev-logs/
make dev-logs     # show the captured stdout/stderr and exit status
make dev-test
make dev-check
make dev-package  # full release build + AppImage
make dev-smoke    # headless run of the packaged AppImage
```

`blood build --dev` keeps Blood's cache, and the AppDir (`target/linux-<arch>/OpenXCloud.AppDir`)
is updated in place, so a source edit never regenerates the AppImage.

## Package AppImage

```bash
BLOOD_CC="$PWD/blood/packaging/linux/blood-clang" ./blood/packaging/linux/build-appimage.sh
```
