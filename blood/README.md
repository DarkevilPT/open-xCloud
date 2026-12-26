# open-xCloud Blood rewrite

This directory is the experimental Blood rewrite of the Linux client. It is intentionally
separate from `linux/` while the runtime boundaries are being rebuilt.

## Current slice

- Native Blood desktop shell using `pkg/ui`
- Horizontal Android-style dashboard
- Library, settings and account surfaces
- Classic, Glass and Material You theme state
- Blood-owned account/session state with an explicit auth-adapter boundary
- Blood-owned update channel and verification state; no release is installable before verification
- Device-code login interaction model with copy/cancel states
- Blood-owned state/update messages and a small test seam

## Not release-ready

The current slice has no Xbox network, device-code exchange, WebRTC transport, decoder, audio
pipeline, controller backend or persistent account store. The account/session model now refuses to
fabricate a signed-in state while the Blood-native authentication adapter is pending. These
capabilities are being added behind explicit Blood services and C ABI boundaries; the Rust client
remains the only release implementation until each boundary has an equivalent verified
implementation.

Blood 0.0.23 also requires the Linux desktop headers and Vulkan/wgpu-native runtime described by
`pkg/ui`. Build the shell with:

```sh
blood test
blood check
blood lint
blood build
```

The experimental desktop artifact can be packaged on a matching Linux host with:

```sh
BLOOD_BIN=/path/to/blood \
APPIMAGETOOL=/path/to/appimagetool \
./packaging/linux/build-appimage.sh
```

This produces an architecture-specific AppImage under `target/`. It is a shell artifact only until
the native host dependencies, account adapter, xCloud transport, media pipeline and controller
backends are complete.

The Linux host may still return exit code 2 when the renderer development headers are unavailable.
