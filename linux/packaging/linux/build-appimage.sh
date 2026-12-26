#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../.."

ARCH=$(uname -m)
if [[ "$ARCH" != "aarch64" ]]; then
  echo "Build the AppImage on an ARM64 Linux host." >&2
  exit 1
fi

BIN="${CARGO_TARGET_DIR:-target}/release/nimbus"
OUT="${CARGO_TARGET_DIR:-target}/linux-arm64"
APPDIR="$OUT/OpenXCloud.AppDir"
APPIMAGE_TOOL="${APPIMAGETOOL:-appimagetool}"

if [[ ! -x "$BIN" ]]; then
  echo "Missing release binary: $BIN" >&2
  exit 1
fi

command -v ldd >/dev/null
command -v "$APPIMAGE_TOOL" >/dev/null
command -v file >/dev/null

XKB_COMMON_X11=$(ldconfig -p | awk '$1 == "libxkbcommon-x11.so.0" && !found { print $NF; found = 1 }')
if [[ -z "$XKB_COMMON_X11" ]]; then
  echo "Missing runtime dependency: libxkbcommon-x11.so.0" >&2
  exit 1
fi

DISPLAY_LIBRARIES=(
  "$XKB_COMMON_X11"
  libwayland-client.so.0
  libwayland-cursor.so.0
  libwayland-egl.so.1
  libxkbcommon.so.0
  libX11.so.6
  libX11-xcb.so.1
  libxcb.so.1
  libxcb-xkb.so.1
  libxcb-shm.so.0
  libxcb-render.so.0
)
DISPLAY_PATHS=()
for library in "${DISPLAY_LIBRARIES[@]}"; do
  if [[ "$library" == /* ]]; then
    resolved="$library"
  else
    resolved=$(ldconfig -p | awk -v name="$library" '$1 == name && !found { print $NF; found = 1 }')
  fi
  if [[ -z "$resolved" || ! -f "$resolved" ]]; then
    echo "Missing runtime dependency: $library" >&2
    exit 1
  fi
  DISPLAY_PATHS+=("$resolved")
done

rm -rf "$APPDIR" "$OUT/open-xcloud"
mkdir -p "$APPDIR/usr/bin" "$APPDIR/usr/lib" \
  "$APPDIR/usr/share/applications" \
  "$APPDIR/usr/share/icons/hicolor/512x512/apps" \
  "$APPDIR/usr/share/licenses/open-xcloud"

install -m 755 "$BIN" "$APPDIR/usr/bin/open-xcloud"
install -m 755 "$BIN" "$OUT/open-xcloud"
strip "$APPDIR/usr/bin/open-xcloud"
strip "$OUT/open-xcloud"

while IFS= read -r library; do
  [[ -f "$library" ]] || continue
  name=$(basename "$library")
  case "$name" in
    ld-linux-aarch64.so.1|libc.so.6|libm.so.6|libpthread.so.0|libdl.so.2|librt.so.1|libresolv.so.2|libutil.so.1)
      continue
      ;;
  esac
  install -m 755 "$library" "$APPDIR/usr/lib/$name"
  package=$(dpkg-query -S "$library" 2>/dev/null | head -n1 | cut -d: -f1 || true)
  copyright="/usr/share/doc/$package/copyright"
  license="$APPDIR/usr/share/licenses/open-xcloud/$package-copyright"
  if [[ -n "$package" && -f "$copyright" && ! -e "$license" ]]; then
    install -m 644 "$copyright" "$license"
  fi
done < <(
  {
    printf "%s\n" "${DISPLAY_PATHS[@]}"
    ldd "$BIN"
    for library in "${DISPLAY_PATHS[@]}"; do
      ldd "$library"
    done
  } | python3 -c '
import sys
for line in sys.stdin:
    for token in line.replace("=>", " ").split():
        if token.startswith("/"):
            print(token)
            break
'
)

install -m 644 crates/nimbus/assets/nimbus-icon.png "$APPDIR/open-xcloud.png"
install -m 644 crates/nimbus/assets/nimbus-icon.png \
  "$APPDIR/usr/share/icons/hicolor/512x512/apps/open-xcloud.png"
install -m 644 packaging/linux/open-xcloud.desktop "$APPDIR/open-xcloud.desktop"
install -m 644 packaging/linux/open-xcloud.desktop \
  "$APPDIR/usr/share/applications/open-xcloud.desktop"
install -m 644 ../LICENSE "$APPDIR/usr/share/licenses/open-xcloud/OPENXCLOUD-GPL-3.0"
install -m 644 LICENSE "$APPDIR/usr/share/licenses/open-xcloud/NIMBUS-MIT"
install -m 644 vendor/android-activity/LICENSE-MIT \
  "$APPDIR/usr/share/licenses/open-xcloud/ANDROID-ACTIVITY-MIT"
install -m 644 vendor/android-activity/LICENSE-APACHE \
  "$APPDIR/usr/share/licenses/open-xcloud/ANDROID-ACTIVITY-APACHE-2.0"
install -m 644 THIRD_PARTY_NOTICES.md \
  "$APPDIR/usr/share/licenses/open-xcloud/THIRD_PARTY_NOTICES.md"

cat > "$APPDIR/AppRun" <<'RUN'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
export LD_LIBRARY_PATH="$HERE/usr/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
exec "$HERE/usr/bin/open-xcloud" "$@"
RUN
chmod 755 "$APPDIR/AppRun"
ln -sf open-xcloud.png "$APPDIR/.DirIcon"

file "$APPDIR/usr/bin/open-xcloud" | grep -q 'ARM aarch64'
ARCH=arm64 APPIMAGE_EXTRACT_AND_RUN=1 "$APPIMAGE_TOOL" --no-appstream \
  "$APPDIR" "$OUT/open-xCloud-linux-arm64.AppImage"

tar -C "$OUT" -czf "$OUT/open-xCloud-linux-arm64.tar.gz" \
  open-xcloud

file "$OUT/open-xCloud-linux-arm64.AppImage"
file "$OUT/open-xcloud"
sha256sum "$OUT/open-xCloud-linux-arm64.AppImage" \
  "$OUT/open-xCloud-linux-arm64.tar.gz" > "$OUT/SHA256SUMS"
