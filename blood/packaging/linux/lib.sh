#!/usr/bin/env bash
# Shared AppDir/AppImage helpers for the release packager and the fast dev workflow.
set -euo pipefail

ROOT="${OPENXCLOUD_BLOOD_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
REPO_ROOT="$(cd "$ROOT/.." && pwd)"
BLOOD_BIN="${BLOOD_BIN:-}"
if [[ -z "$BLOOD_BIN" ]]; then
  if command -v blood >/dev/null 2>&1; then
    BLOOD_BIN="$(command -v blood)"
  elif [[ -x "$HOME/.blood/bin/blood" ]]; then
    BLOOD_BIN="$HOME/.blood/bin/blood"
  elif [[ -x "$ROOT/.tools/blood" ]]; then
    BLOOD_BIN="$ROOT/.tools/blood"
  else
    BLOOD_BIN="blood"
  fi
fi
export BLOOD_CC="${BLOOD_CC:-$ROOT/packaging/linux/blood-clang}"

case "$(uname -m)" in
  x86_64) APP_ARCH=x86_64; APPIMAGE_ARCH=x86_64 ;;
  aarch64|arm64) APP_ARCH=arm64; APPIMAGE_ARCH=arm64 ;;
  *)
    echo "Unsupported Linux AppImage architecture: $(uname -m)" >&2
    exit 1
    ;;
esac

OUT="${OPENXCLOUD_TARGET_DIR:-$ROOT/target}/linux-$APP_ARCH"
APPDIR="${OPENXCLOUD_APPDIR:-$OUT/OpenXCloud.AppDir}"
BIN="${OPENXCLOUD_BIN:-$OUT/open-xcloud}"
APPIMAGE="$OUT/open-xCloud-linux-$APP_ARCH.AppImage"
TARBALL="$OUT/open-xCloud-linux-$APP_ARCH.tar.gz"
STAGE="$OUT/open-xCloud-linux-$APP_ARCH"
LOGO_SRC="$REPO_ROOT/app/src/main/res/drawable/ic_logo.png"
DEV_LOG="${OPENXCLOUD_DEV_LOG:-$OUT/dev-logs/open-xcloud.log}"

# True when the destination was actually replaced; false when identical.
install_if_changed() {
  local src="$1" dst="$2" mode="${3:-644}"
  if [[ -f "$dst" ]] && cmp -s "$src" "$dst"; then
    return 1
  fi
  mkdir -p "$(dirname "$dst")"
  install -m "$mode" "$src" "$dst"
  return 0
}

write_if_changed() {
  local dest="$1" mode="${2:-644}"
  local tmp
  tmp="$(mktemp)"
  cat > "$tmp"
  if [[ -f "$dest" ]] && cmp -s "$tmp" "$dest"; then
    rm -f "$tmp"
    return 1
  fi
  mkdir -p "$(dirname "$dest")"
  install -m "$mode" "$tmp" "$dest"
  rm -f "$tmp"
  return 0
}

ensure_appdir_layout() {
  APPDIR_CHANGED=0
  mkdir -p \
    "$APPDIR/usr/bin" \
    "$APPDIR/usr/lib" \
    "$APPDIR/usr/share/open-xcloud" \
    "$APPDIR/usr/share/applications" \
    "$APPDIR/usr/share/icons/hicolor/512x512/apps"
  if install_if_changed "$LOGO_SRC" "$APPDIR/open-xcloud.png" 644; then APPDIR_CHANGED=1; fi
  if install_if_changed "$LOGO_SRC" "$APPDIR/usr/share/open-xcloud/ic_logo.png" 644; then APPDIR_CHANGED=1; fi
  if install_if_changed "$LOGO_SRC" "$APPDIR/usr/share/icons/hicolor/512x512/apps/open-xcloud.png" 644; then APPDIR_CHANGED=1; fi

  if write_if_changed "$APPDIR/usr/share/open-xcloud/README.md" 644 <<'README'; then APPDIR_CHANGED=1; fi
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

  if write_if_changed "$APPDIR/open-xcloud.desktop" 644 <<'DESKTOP'; then APPDIR_CHANGED=1; fi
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
  if install_if_changed "$APPDIR/open-xcloud.desktop" "$APPDIR/usr/share/applications/open-xcloud.desktop" 644; then APPDIR_CHANGED=1; fi

  if write_if_changed "$APPDIR/AppRun" 755 <<'RUN'; then APPDIR_CHANGED=1; fi
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
export LD_LIBRARY_PATH="$HERE/usr/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
exec "$HERE/usr/bin/open-xcloud" "$@"
RUN
  local link_target
  link_target="$(readlink "$APPDIR/.DirIcon" 2>/dev/null || true)"
  if [[ "$link_target" != "open-xcloud.png" ]]; then
    ln -sfn open-xcloud.png "$APPDIR/.DirIcon"
    APPDIR_CHANGED=1
  fi
}

sync_appdir_binary() {
  local bin="${1:-$BIN}"
  if install_if_changed "$bin" "$APPDIR/usr/bin/open-xcloud" 755; then APPDIR_CHANGED=1; fi
  if command -v patchelf >/dev/null 2>&1; then
    local rpath
    rpath="$(patchelf --print-rpath "$APPDIR/usr/bin/open-xcloud" 2>/dev/null || true)"
    if [[ "$rpath" != '$ORIGIN/../lib' ]]; then
      patchelf --set-rpath '$ORIGIN/../lib' "$APPDIR/usr/bin/open-xcloud"
      APPDIR_CHANGED=1
    fi
  fi
  bundle_runtime_libs "$APPDIR/usr/bin/open-xcloud"
}

bundle_runtime_libs() {
  local target="${1:-$APPDIR/usr/bin/open-xcloud}"
  local ldd_out
  ldd_out="$(ldd "$target")"
  for req in libwgpu_native.so libwayland-client.so libxcb.so libharfbuzz.so libfreetype.so libcurl.so; do
    if ! echo "$ldd_out" | grep -q "$req"; then
      echo "Missing required native runtime library in binary: $req" >&2
      exit 1
    fi
  done
  if echo "$ldd_out" | grep -q "not found"; then
    echo "Binary has unresolved shared libraries" >&2
    exit 1
  fi

  bundle_lib() {
    local pattern="$1" resolved soname
    resolved="$(echo "$ldd_out" | awk -v p="$pattern" '$1 ~ p && $3 ~ /^\// { print $3; exit }')"
    soname="$(echo "$ldd_out" | awk -v p="$pattern" '$1 ~ p && $3 ~ /^\// { print $1; exit }')"
    if [[ -n "$resolved" && -f "$resolved" ]]; then
      if install_if_changed "$resolved" "$APPDIR/usr/lib/$soname" 644; then APPDIR_CHANGED=1; fi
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

  while read -r soname arrow resolved _; do
    [[ "$arrow" == "=>" && "$resolved" = /* && -f "$resolved" ]] || continue
    case "$soname" in
      linux-vdso*|ld-linux*|libc.so*|libm.so*|libpthread*|libdl*|librt*|libresolv*) continue ;;
      libvulkan*|libGL*|libEGL*|libdrm*) continue ;;
    esac
    if install_if_changed "$resolved" "$APPDIR/usr/lib/$soname" 644; then APPDIR_CHANGED=1; fi
  done <<< "$ldd_out"

  if [[ ! -f "$APPDIR/usr/lib/libwgpu_native.so" ]]; then
    echo "AppDir is missing libwgpu_native.so" >&2
    exit 1
  fi
}

validate_binary() {
  local bin="${1:-$BIN}"
  file "$bin" | grep -Eqi "aarch64|arm64|x86_64|x86-64|$APP_ARCH"
  if echo "$(ldd "$bin")" | grep -q "not found"; then
    echo "Binary has unresolved shared libraries" >&2
    exit 1
  fi
}

verify_appdir() {
  if LD_LIBRARY_PATH="$APPDIR/usr/lib" ldd "$APPDIR/usr/bin/open-xcloud" | grep -q "not found"; then
    echo "AppDir binary has unresolved libraries" >&2
    exit 1
  fi
  test -f "$APPDIR/usr/bin/open-xcloud"
  test -x "$APPDIR/AppRun"
  test -f "$APPDIR/open-xcloud.desktop"
  test -f "$APPDIR/open-xcloud.png"
  test -f "$APPDIR/usr/lib/libwgpu_native.so"
}
