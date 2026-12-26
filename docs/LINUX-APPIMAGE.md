# Linux ARM64 AppImage packaging

`blood/packaging/linux/build-appimage.sh` builds the Linux desktop client as a **type-2
AppImage** (ELF with the `AI` magic at byte offset 8, appimagetool + pinned runtime). Keep it a
real AppImage: DroidDeck's app picker rejects other ELF self-extractors with "isto é um programa
Linux, mas não é uma AppImage".

## Bundle rules

- Bundle the app's direct dependencies with `bundle_lib` (wgpu, Wayland/XCB/xkb, fontconfig,
  HarfBuzz/FreeType, libdatachannel, FFmpeg libs, libcurl, OpenSSL, libstdc++/libgcc).
- Also copy the resolved transitive dependencies from `ldd` unless they are libc/core or GPU
  driver libraries (`libvulkan`, `libGL`, `libEGL`, `libdrm`, libc, libm, libpthread, libdl,
  librt, libresolv). Clean KDE/DroidDeck rootfs images lack FFmpeg private libs such as
  `libswresample.so.3`, which otherwise yields `cannot open shared object file` at startup.
- Do **not** copy every `ldd` entry blindly without the exclusion list; bundling driver/core
  libraries broke the ARM64 smoke render previously.

## CI verification

`.github/workflows/linux-appimage.yml` runs the script on an ARM64 runner and then executes the
AppImage with `APPIMAGE_EXTRACT_AND_RUN=1 --headless-render ... --frames 2` and asserts a PNG was
written. The publish job attaches the AppImage, tarball and `SHA256SUMS` to the release.

## DroidDeck usage

- Import the `.AppImage` from DroidDeck (it extracts to `/opt/appimages/user/...`). Do not run it
  directly from `/storage/emulated/0/Download`: that mount is `noexec` and dynamic loading fails
  with `failed to map segment from shared object`.
- Releases can be cut quickly with a direct commit to `main` plus a release tag; Android and
  Linux ARM64 workflows build in parallel (roughly 2.5 and 4 minutes).

## Fast development loop

The persistent AppDir is `blood/target/linux-arm64/OpenXCloud.AppDir` (or the `x86_64` variant
on a desktop machine). It matches the packaged layout and survives dev builds, so libraries and
resources are only replaced when they actually change.

```sh
make dev-check      # blood check
make dev-test       # blood test
make dev-build      # blood build --dev --symbols, update AppDir in place
make dev-run        # execute AppDir/AppRun (add app args after `--`)
make dev-logs       # show the last dev-run stdout/stderr log
make dev-package    # full release build + type-2 AppImage + checksums
make dev-smoke      # run the packaged AppImage headless and verify the PNG
```

`dev.sh` (used by the Makefile) never deletes Blood's cache and never regenerates the AppImage
on `dev-build`. The log lives at `target/linux-<arch>/dev-logs/open-xcloud.log` and records the
exit code or terminating signal. Set `OPENXCLOUD_CLEAN_APPDIR=1` only when you explicitly want a
fresh AppDir.
