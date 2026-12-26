# Blood migration plan

Status: planning only. No mass rewrite is in progress.

The Linux desktop client in `blood/` is a Blood application (`pkg/ui`). Its remaining
non-Blood code, the legacy Rust Linux client and the Android app are inventoried below with
what can realistically move to Blood and in which order.

## Toolchain baseline

- Compiler: Blood **0.0.23** (official installer, `~/.blood/bin/blood`; pinned by `blood/package.lock` and `.github/workflows/linux-appimage.yml`).
- Setup: `make blood-setup` / `blood/packaging/linux/setup-toolchain.sh` (install official toolchain, configure PATH, verify `blood check`, `blood test`, `blood build --dev`).
- Reusable commands: `make dev-check`, `make dev-test`, `make dev-build`, `make dev-run`, `make dev-logs`, `make dev-package`, `make dev-smoke`.
- Capy project setup (`OPXC` / `darkevilpt/open-xcloud`) runs `setup-toolchain.sh install-only` on fresh machines and exposes the check/test/build commands.

## Inventory

| Area | Location | Language | Size | Role |
| --- | --- | --- | --- | --- |
| Linux UI + state | `blood/*.blood` | Blood | 7 files, ~3.6k lines | UI, reducer, settings, catalog state, native bindings |
| Linux native bridge | `blood/native/*.c`, `*.h` | C | 3 files + header, ~5.7k lines | HTTP/auth/catalog/cover decode, libdatachannel/FFmpeg/Opus stream, Wayland/XCB helpers |
| Legacy Linux client | `linux/crates`, `linux/vendor` | Rust | 67 files, ~28.3k lines | Previous Nimbus-based Linux app, superseded by `blood/` |
| Android app | `app/src/main/java`, `app/src/test/java` | Kotlin/Java | ~19.5k lines | Android client, reference implementation for parity |
| Android native | `app/src/main/cpp` | C/C++ | ~50.9k lines | Winlator/lsfg/dxbc third-party and JNI (mostly vendored) |
| Automation | `*.sh`, `.github/workflows` | Shell/YAML | ~1.4k lines | Build/package/CI (allowed) |
| Build config | `*.gradle.kts`, `Makefile`, `CMake` | Kotlin DSL/Make | small | Build configuration (not app logic) |

No Python, JavaScript, TypeScript or Go source is tracked in the repository.

## What can realistically move to Blood

### Phase 1 — Blood-native Linux logic (low risk, high value)
- Move JSON/string/parser helpers and settings/catalog transformations from `blood/native/open_xcloud_native.c` into Blood (`std.Json`, `str`, `Map`).
- Move account/catalog orchestration and error formatting into Blood modules; keep only transport FFI calls native.
- Replace image decode/resize helpers with Blood's `pkg/image` if it covers JPEG/PNG scaling to the cover size.
- Move diagnostics formatting to Blood and keep only the file/signal handler native.

### Phase 2 — Networking and auth
- Evaluate Blood's `http` / `tls` packages for GSSV/state/play/SDP/ICE calls and catalog/GitHub API requests.
- Keep FFI only where system TLS certificate validation or existing libcurl behaviours (proxy, DoH) cannot yet be matched in Blood.
- Full auth flow migration requires proving device-code polling, token refresh and MSAL transfer-token flows against the Android client.

### Phase 3 — Desktop shell helpers
- Window controls: `pkg/ui` already owns windows; remove the Wayland/XCB `dlsym` shims when `ui` exposes equivalent minimize/maximize/close controls.
- Clipboard and process helpers stay native only if `ui`/`std` lacks them.

### Phase 4 — Streaming core (keep FFI for now)
- `open_xcloud_stream.c` bridges libdatachannel (WebRTC), FFmpeg (H.264), Opus and Linux audio/input. Blood has no drop-in equivalents yet.
- Keep this bridge; do not start a parallel streamer. Revisit only when Blood gains WebRTC/RTP/decoder libraries.

### Phase 5 — Legacy cleanup
- After Linux parity is verified, remove the legacy Rust client under `linux/` (or mark it archived) so only the Blood client remains.
- Android (`app/`) is a separate platform target: Blood currently has no production Android UI/WebRTC stack, so it stays Kotlin/C++ until Blood's Android surface driver matures. Do not rewrite it now.

## Constraints and verification

- Every phase must keep `make dev-check`, `make dev-test` and `make dev-build` green.
- Do not translate existing C decoders/transport into Blood by hand while they work; prefer incremental replacement behind the same `NativeHost` contract.
- Keep one implementation per feature; never duplicate state logic across C and Blood.
