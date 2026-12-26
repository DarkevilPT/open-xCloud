#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BLOOD_BIN="${BLOOD_BIN:-blood}"
APPIMAGE_TOOL="${APPIMAGETOOL:-appimagetool}"
ARCH="$(uname -m)"

case "$ARCH" in
  x86_64) APP_ARCH=x86_64; APPIMAGE_ARCH=x86_64 ;;
  aarch64) APP_ARCH=arm64; APPIMAGE_ARCH=arm64 ;;
  *)
    echo "Unsupported Blood AppImage architecture: $ARCH" >&2
    exit 1
    ;;
esac

OUT="${BLOOD_TARGET_DIR:-$ROOT/target}/linux-$APP_ARCH"
APPDIR="$OUT/OpenXCloudBlood.AppDir"
BIN="$OUT/open-xcloud-blood"

command -v "$BLOOD_BIN" >/dev/null
command -v "$APPIMAGE_TOOL" >/dev/null
command -v file >/dev/null
command -v ldd >/dev/null

mkdir -p "$OUT"
(cd "$ROOT" && "$BLOOD_BIN" pkg fetch && "$BLOOD_BIN" build -o "$BIN")
file "$BIN" | grep -Eqi "$ARCH|$APP_ARCH"

rm -rf "$APPDIR"
mkdir -p "$APPDIR/usr/bin" \
  "$APPDIR/usr/share/applications" \
  "$APPDIR/usr/share/icons/hicolor/512x512/apps"
install -m 755 "$BIN" "$APPDIR/usr/bin/open-xcloud"
install -m 644 "$ROOT/../linux/packaging/linux/nimbus.png" "$APPDIR/open-xcloud.png"
install -m 644 "$ROOT/../linux/packaging/linux/nimbus.png" \
  "$APPDIR/usr/share/icons/hicolor/512x512/apps/open-xcloud.png"

cat > "$APPDIR/open-xcloud.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=open-xCloud Blood
Comment=Experimental Blood client shell
Exec=open-xcloud
Icon=open-xcloud
Categories=Game;
Terminal=false
DESKTOP
install -m 644 "$APPDIR/open-xcloud.desktop" \
  "$APPDIR/usr/share/applications/open-xcloud.desktop"

cat > "$APPDIR/AppRun" <<'RUN'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
exec "$HERE/usr/bin/open-xcloud" "$@"
RUN
chmod 755 "$APPDIR/AppRun"
ln -sf open-xcloud.png "$APPDIR/.DirIcon"

ARCH="$APPIMAGE_ARCH" APPIMAGE_EXTRACT_AND_RUN=1 "$APPIMAGE_TOOL" --no-appstream \
  "$APPDIR" "$OUT/open-xCloud-blood-linux-$APP_ARCH.AppImage"
tar -C "$OUT" -czf "$OUT/open-xCloud-blood-linux-$APP_ARCH.tar.gz" \
  open-xcloud-blood
(cd "$OUT" && sha256sum "open-xCloud-blood-linux-$APP_ARCH.AppImage" \
  "open-xCloud-blood-linux-$APP_ARCH.tar.gz") > "$OUT/BLOOD-SHA256SUMS"
