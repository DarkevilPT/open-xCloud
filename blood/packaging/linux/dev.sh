#!/usr/bin/env bash
# Fast local loop for the Blood Linux client. Never regenerates the AppImage unless dev-package
# runs, and never discards Blood's incremental build cache or the persistent AppDir.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/lib.sh"

usage() {
  cat <<'USAGE'
Usage: dev.sh <command> [args]

  dev-check     Blood type/ownership check
  dev-test      Blood tests (extra args are passed through)
  dev-build     Incremental Blood dev build with symbols; updates AppDir in place
  dev-run       Launch the persistent AppDir (AppRun), capturing stdout/stderr
  dev-logs      Show the latest dev-run log (append ' -f' to follow)
  dev-package   Full release check/test/build plus AppImage + tarball
  dev-smoke     Run the packaged AppImage headless and verify the rendered PNG
USAGE
}

cmd="${1:-}"
if [[ -z "$cmd" ]]; then usage; exit 2; fi
shift

case "$cmd" in
  dev-check)
    cd "$ROOT"
    exec "$BLOOD_BIN" check "$@"
    ;;

  dev-test)
    cd "$ROOT"
    exec "$BLOOD_BIN" test "$@"
    ;;

  dev-build)
    mkdir -p "$OUT"
    (
      cd "$ROOT"
      "$BLOOD_BIN" pkg fetch >/dev/null
      "$BLOOD_BIN" build --dev --symbols -o "$BIN"
    )
    validate_binary "$BIN"
    ensure_appdir_layout
    sync_appdir_binary "$BIN"
    verify_appdir
    echo "dev-build: $APPDIR ready"
    ;;

  dev-run)
    if [[ ! -x "$APPDIR/AppRun" || ! -x "$APPDIR/usr/bin/open-xcloud" ]]; then
      echo "AppDir is not built yet; run dev-build first" >&2
      exit 1
    fi
    mkdir -p "$(dirname "$DEV_LOG")"
    printf '\n===== %s dev-run =====\n' "$(date '+%Y-%m-%d %H:%M:%S')" >> "$DEV_LOG"
    set +e
    "$APPDIR/AppRun" "$@" 2>&1 | tee -a "$DEV_LOG"
    status=${PIPESTATUS[0]}
    set -e
    if [[ "$status" -gt 128 ]]; then
      printf 'exit=%d (signal %d)\n' "$status" "$((status - 128))" >> "$DEV_LOG"
    else
      printf 'exit=%d\n' "$status" >> "$DEV_LOG"
    fi
    exit "$status"
    ;;

  dev-logs)
    if [[ ! -f "$DEV_LOG" ]]; then
      echo "No dev log yet at $DEV_LOG" >&2
      exit 1
    fi
    if [[ "${1:-}" == "-f" ]]; then
      exec tail -n 200 -f "$DEV_LOG"
    fi
    echo "$DEV_LOG"
    tail -n 200 "$DEV_LOG"
    ;;

  dev-package)
    exec "$SCRIPT_DIR/build-appimage.sh" "$@"
    ;;

  dev-smoke)
    if [[ ! -x "$APPIMAGE" ]]; then
      echo "No AppImage at $APPIMAGE; run dev-package first" >&2
      exit 1
    fi
    out="$OUT/dev-smoke.png"
    rm -f "$out"
    APPIMAGE_EXTRACT_AND_RUN=1 "$APPIMAGE" --headless-render "$out" --frames 2
    test -s "$out"
    file "$out" | grep -q "PNG image data"
    echo "dev-smoke: $out"
    ;;

  -h|--help|help)
    usage
    ;;

  *)
    echo "Unknown command: $cmd" >&2
    usage
    exit 2
    ;;
esac
