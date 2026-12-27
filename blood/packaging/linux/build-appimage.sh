#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/lib.sh"

APPIMAGE_TOOL="${APPIMAGETOOL:-appimagetool}"

command -v "$BLOOD_BIN" >/dev/null
command -v "$APPIMAGE_TOOL" >/dev/null
command -v file >/dev/null
command -v ldd >/dev/null
test -f "$LOGO_SRC"

mkdir -p "$OUT"
(
  cd "$ROOT"
  "$BLOOD_BIN" pkg fetch
  "$BLOOD_BIN" check
  "$BLOOD_BIN" test
  "$BLOOD_BIN" build -o "$BIN"
)

validate_binary "$BIN"

if [[ "${OPENXCLOUD_CLEAN_APPDIR:-0}" == "1" ]]; then
  rm -rf "$APPDIR"
fi
ensure_appdir_layout
sync_appdir_binary "$BIN"
verify_appdir

ARCH="$APPIMAGE_ARCH" APPIMAGE_EXTRACT_AND_RUN=1 "$APPIMAGE_TOOL" --no-appstream \
  "$APPDIR" "$APPIMAGE"
chmod 755 "$APPIMAGE"

(cd "$OUT" && sha256sum "open-xCloud-linux-$APP_ARCH.AppImage") > "$OUT/SHA256SUMS"
cat "$OUT/SHA256SUMS"
