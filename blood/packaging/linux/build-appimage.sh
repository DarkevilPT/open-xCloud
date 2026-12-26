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

# Also package a portable tar.gz bundle with the binary, bundled libs, and icon
rm -rf "$STAGE"
mkdir -p "$STAGE/bin" "$STAGE/lib" "$STAGE/share/open-xcloud"
install -m 755 "$APPDIR/usr/bin/open-xcloud" "$STAGE/bin/open-xcloud"
cp -a "$APPDIR/usr/lib/." "$STAGE/lib/"
install -m 644 "$LOGO_SRC" "$STAGE/share/open-xcloud/ic_logo.png"
install -m 644 "$APPDIR/usr/share/open-xcloud/README.md" "$STAGE/share/open-xcloud/README.md"
cat > "$STAGE/open-xcloud" <<'WRAP'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
export LD_LIBRARY_PATH="$HERE/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
exec "$HERE/bin/open-xcloud" "$@"
WRAP
chmod 755 "$STAGE/open-xcloud"

tar -C "$OUT" -czf "$TARBALL" "open-xCloud-linux-$APP_ARCH"
rm -rf "$STAGE"

(cd "$OUT" && sha256sum "open-xCloud-linux-$APP_ARCH.AppImage" "open-xCloud-linux-$APP_ARCH.tar.gz") > "$OUT/SHA256SUMS"
cat "$OUT/SHA256SUMS"
