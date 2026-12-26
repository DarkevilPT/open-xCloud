#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
REPO_ROOT="$(cd "$ROOT/.." && pwd)"
BLOOD_BIN="${BLOOD_BIN:-blood}"
APPIMAGE_TOOL="${APPIMAGETOOL:-appimagetool}"
ARCH="$(uname -m)"

case "$ARCH" in
  x86_64) APP_ARCH=x86_64; APPIMAGE_ARCH=x86_64 ;;
  aarch64) APP_ARCH=arm64; APPIMAGE_ARCH=arm64 ;;
  *)
    echo "Unsupported Linux AppImage architecture: $ARCH" >&2
    exit 1
    ;;
esac

OUT="${OPENXCLOUD_TARGET_DIR:-$ROOT/target}/linux-$APP_ARCH"
APPDIR="$OUT/OpenXCloud.AppDir"
BIN="$OUT/open-xcloud"
LOGO_SRC="$REPO_ROOT/app/src/main/res/drawable/ic_logo.png"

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

file "$BIN" | grep -Eqi "$ARCH|$APP_ARCH"

# Fail closed if the native desktop window host, Vulkan GPU renderer, or text engine were not linked.
LDD_OUT="$(ldd "$BIN")"
echo "$LDD_OUT"
for req in libwgpu_native.so libwayland-client.so libxcb.so libharfbuzz.so libfreetype.so libcurl.so; do
  if ! echo "$LDD_OUT" | grep -q "$req"; then
    echo "Missing required native runtime library in binary: $req" >&2
    exit 1
  fi
done
if echo "$LDD_OUT" | grep -q "not found"; then
  echo "Binary has unresolved shared libraries" >&2
  exit 1
fi

rm -rf "$APPDIR"
mkdir -p "$APPDIR/usr/bin"   "$APPDIR/usr/lib"   "$APPDIR/usr/share/open-xcloud"   "$APPDIR/usr/share/applications"   "$APPDIR/usr/share/icons/hicolor/512x512/apps"

install -m 755 "$BIN" "$APPDIR/usr/bin/open-xcloud"
install -m 644 "$LOGO_SRC" "$APPDIR/open-xcloud.png"
install -m 644 "$LOGO_SRC" "$APPDIR/usr/share/open-xcloud/ic_logo.png"
install -m 644 "$LOGO_SRC" "$APPDIR/usr/share/icons/hicolor/512x512/apps/open-xcloud.png"
cat > "$APPDIR/usr/share/open-xcloud/README.md" <<'README'
# open-xCloud Linux

The portable tarball is the recommended package for DroidDeck because its launcher
is already executable and does not require AppImage FUSE support.

For the AppImage, grant execute permission once:

```sh
chmod +x open-xCloud-linux-arm64.AppImage
```

On a Linux runtime without FUSE, launch it with:

```sh
APPIMAGE_EXTRACT_AND_RUN=1 ./open-xCloud-linux-arm64.AppImage
```
README

# Bundle the application, streaming, graphics, desktop, and TLS runtime libraries inside the AppImage.
# Core system libraries and Vulkan drivers stay on the host so the package follows the device ABI.
bundle_lib() {
  local pattern="$1"
  local resolved
  resolved="$(echo "$LDD_OUT" | awk -v p="$pattern" '$1 ~ p && $3 ~ /^\// { print $3; exit }')"
  if [[ -n "$resolved" && -f "$resolved" ]]; then
    local soname
    soname="$(echo "$LDD_OUT" | awk -v p="$pattern" '$1 ~ p && $3 ~ /^\// { print $1; exit }')"
    cp -L "$resolved" "$APPDIR/usr/lib/$soname"
    chmod 644 "$APPDIR/usr/lib/$soname"
  fi
}

bundle_lib '^libwgpu_native\.so'
bundle_lib '^libharfbuzz\.so'
bundle_lib '^libfreetype\.so'
bundle_lib '^libgraphite2\.so'
bundle_lib '^libpng16\.so'
bundle_lib '^libjpeg\.so'
bundle_lib '^libxkbcommon\.so'
bundle_lib '^libxcb-randr\.so'
bundle_lib '^libdatachannel\.so'
bundle_lib '^libavcodec\.so'
bundle_lib '^libswscale\.so'
bundle_lib '^libavutil\.so'
bundle_lib '^libopus\.so'
bundle_lib '^libcurl\.so'
bundle_lib '^libwayland-client\.so'
bundle_lib '^libxcb\.so'
bundle_lib '^libfontconfig\.so'
bundle_lib '^libssl\.so'
bundle_lib '^libcrypto\.so'
bundle_lib '^libstdc\+\+\.so'
bundle_lib '^libgcc_s\.so'

# Copy every resolved transitive dependency too. A clean Ubuntu/KDE rootfs has the desktop
# stack but not FFmpeg's codec libraries (libswresample, libvpx, ...), and the app fails to
# start without them. Core libc and GPU driver libraries stay on the host.
while read -r soname arrow resolved _; do
  [[ "$arrow" == "=>" && "$resolved" = /* && -f "$resolved" ]] || continue
  case "$soname" in
    linux-vdso*|ld-linux*|libc.so*|libm.so*|libpthread*|libdl*|librt*|libresolv*) continue ;;
    libvulkan*|libGL*|libEGL*|libdrm*) continue ;;
  esac
  if [[ -f "$APPDIR/usr/lib/$soname" ]]; then continue; fi
  cp -L "$resolved" "$APPDIR/usr/lib/$soname"
  chmod 644 "$APPDIR/usr/lib/$soname"
done <<< "$LDD_OUT"

test -f "$APPDIR/usr/lib/libwgpu_native.so"

if command -v patchelf >/dev/null 2>&1; then
  patchelf --set-rpath '$ORIGIN/../lib' "$APPDIR/usr/bin/open-xcloud"
fi

cat > "$APPDIR/open-xcloud.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=open-xCloud
Comment=Xbox Cloud Gaming client for Linux
Exec=open-xcloud
Icon=open-xcloud
Categories=Game;
StartupWMClass=open-xCloud
Terminal=false
DESKTOP
install -m 644 "$APPDIR/open-xcloud.desktop"   "$APPDIR/usr/share/applications/open-xcloud.desktop"

cat > "$APPDIR/AppRun" <<'RUN'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
export LD_LIBRARY_PATH="$HERE/usr/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
exec "$HERE/usr/bin/open-xcloud" "$@"
RUN
chmod 755 "$APPDIR/AppRun"
ln -sf open-xcloud.png "$APPDIR/.DirIcon"

# Verify AppImage binary resolves cleanly using only bundled + host libs
LD_LIBRARY_PATH="$APPDIR/usr/lib" ldd "$APPDIR/usr/bin/open-xcloud" | grep -q "not found" && {
  echo "AppDir binary has unresolved libraries" >&2
  exit 1
} || true

ARCH="$APPIMAGE_ARCH" APPIMAGE_EXTRACT_AND_RUN=1 "$APPIMAGE_TOOL" --no-appstream   "$APPDIR" "$OUT/open-xCloud-linux-$APP_ARCH.AppImage"
chmod 755 "$OUT/open-xCloud-linux-$APP_ARCH.AppImage"

# Also package a portable tar.gz bundle with the binary, bundled libs, and icon
STAGE="$OUT/open-xCloud-linux-$APP_ARCH"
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

tar -C "$OUT" -czf "$OUT/open-xCloud-linux-$APP_ARCH.tar.gz" "open-xCloud-linux-$APP_ARCH"
rm -rf "$STAGE"

(cd "$OUT" && sha256sum "open-xCloud-linux-$APP_ARCH.AppImage"   "open-xCloud-linux-$APP_ARCH.tar.gz") > "$OUT/SHA256SUMS"
cat "$OUT/SHA256SUMS"
