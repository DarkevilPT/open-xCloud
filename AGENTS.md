# AGENTS.md

## Language policy

- Blood is the primary and mandatory programming language for the Linux desktop client in `blood/`.
- Write application source in Blood (`.blood`). Do not add Python, Rust, C, C++, Go or JavaScript for application functionality without explicit approval.
- Native C in `blood/native/` is a grandfathered FFI bridge for libraries that Blood cannot bind yet (libdatachannel, FFmpeg, libopus, libcurl, image decoders, Wayland/XCB). Do not extend it for logic that can live in Blood; move new logic into `.blood` files.
- The legacy Rust tree in `linux/` and the Android app in `app/` predate the Blood Linux client. Do not grow either language surface for Linux work.
- Bash is allowed for build automation, packaging and toolchain setup.

## Toolchain

- Compiler: Blood 0.0.23 (pinned by `blood/package.lock` and CI), installed with the official installer.
- Setup: `make blood-setup` runs `blood/packaging/linux/setup-toolchain.sh install`, which installs Blood into `~/.blood`, adds it to PATH and verifies the build.
- Inner loop: `make dev-check`, `make dev-test`, `make dev-build`, `make dev-run`.
- Follow the official Blood skill and docs: https://github.com/anomalyco/blood/blob/dev/skills/blood/SKILL.md
- Never build an AppImage to test a source change; package only when releasing (`make dev-package`).

## Migration status

See `docs/BLOOD-MIGRATION-PLAN.md` for the component inventory and the phased path to moving remaining native pieces into Blood.
