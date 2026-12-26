#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
REPO_ROOT="$(cd "$ROOT/.." && pwd)"
BLOOD_BIN="${BLOOD_BIN:-blood}"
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
STAGE="$OUT/open-xCloud-linux-$APP_ARCH"
BIN="$OUT/open-xcloud"
LOGO_SRC="$REPO_ROOT/app/src/main/res/drawable/ic_logo.png"

command -v "$BLOOD_BIN" >/dev/null
command -v file >/dev/null
command -v ldd >/dev/null
command -v sha256sum >/dev/null
command -v tar >/dev/null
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

rm -rf "$STAGE"
mkdir -p "$STAGE/bin" "$STAGE/lib" "$STAGE/share/open-xcloud"
install -m 755 "$BIN" "$STAGE/bin/open-xcloud"
install -m 644 "$LOGO_SRC" "$STAGE/share/open-xcloud/ic_logo.png"

# Bundle the application, streaming, graphics, desktop, and TLS runtime libraries.
# Core system libraries and Vulkan drivers stay on the host so the package follows the device ABI.
bundle_lib() {
  local pattern="$1"
  local resolved
  resolved="$(echo "$LDD_OUT" | awk -v p="$pattern" '$1 ~ p && $3 ~ /^\// { print $3; exit }')"
  if [[ -n "$resolved" && -f "$resolved" ]]; then
    local soname
    soname="$(echo "$LDD_OUT" | awk -v p="$pattern" '$1 ~ p && $3 ~ /^\// { print $1; exit }')"
    cp -L "$resolved" "$STAGE/lib/$soname"
    chmod 644 "$STAGE/lib/$soname"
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

test -f "$STAGE/lib/libwgpu_native.so"

if command -v patchelf >/dev/null 2>&1; then
  patchelf --set-rpath '$ORIGIN/../lib' "$STAGE/bin/open-xcloud"
fi

cat > "$STAGE/open-xcloud" <<'RUN'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
export LD_LIBRARY_PATH="$HERE/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
exec "$HERE/bin/open-xcloud" "$@"
RUN
chmod 755 "$STAGE/open-xcloud"

cat > "$STAGE/share/open-xcloud/README.md" <<'README'
# open-xCloud Linux

The `.AppImage` is a self-extracting executable bundle. It does not mount a filesystem and does
not require FUSE. On first launch it verifies and extracts its contents to
`$XDG_CACHE_HOME/open-xcloud-appimage` (or `$HOME/.cache/open-xcloud-appimage`) and runs from there.

Grant execute permission once if the file manager did not preserve it:

```sh
chmod +x open-xCloud-linux-arm64.AppImage
```
README

cat > "$STAGE/share/open-xcloud/open-xcloud.desktop" <<'DESKTOP'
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

# Verify the portable payload resolves with its bundled runtime libraries.
if LD_LIBRARY_PATH="$STAGE/lib" ldd "$STAGE/bin/open-xcloud" | grep -q "not found"; then
  echo "Portable bundle has unresolved libraries" >&2
  exit 1
fi

tar -C "$OUT" -czf "$OUT/open-xCloud-linux-$APP_ARCH.tar.gz" "open-xCloud-linux-$APP_ARCH"

# Keep the familiar .AppImage download, but use a shell self-extractor instead of a FUSE mount.
PAYLOAD="$OUT/open-xCloud-linux-$APP_ARCH.payload.tar.gz"
cp "$OUT/open-xCloud-linux-$APP_ARCH.tar.gz" "$PAYLOAD"
PAYLOAD_SHA="$(sha256sum "$PAYLOAD" | cut -d ' ' -f 1)"
BUNDLE_NAME="open-xCloud-linux-$APP_ARCH"
APPIMAGE="$OUT/open-xCloud-linux-$APP_ARCH.AppImage"

sed \
  -e "s/@ARCHIVE_SHA@/$PAYLOAD_SHA/g" \
  -e "s/@BUNDLE_NAME@/$BUNDLE_NAME/g" \
  <<'APPIMAGE_HEADER' > "$APPIMAGE"
#!/bin/sh
set -eu
umask 077

SELF="$(readlink -f -- "$0")"
ARCHIVE_SHA="@ARCHIVE_SHA@"
BUNDLE_NAME="@BUNDLE_NAME@"
ARCHIVE_START="$(awk '/^__OPENXCLOUD_ARCHIVE_BELOW__$/ { print NR + 1; exit }' "$SELF")"
if [ -z "$ARCHIVE_START" ]; then
  echo "open-xCloud bundle is missing its payload" >&2
  exit 1
fi

CACHE_PARENT="${XDG_CACHE_HOME:-${HOME:-${TMPDIR:-/tmp}}/.cache}"
CACHE_ROOT="$CACHE_PARENT/open-xcloud-appimage"
if ! mkdir -p "$CACHE_ROOT" 2>/dev/null || [ ! -w "$CACHE_ROOT" ]; then
  CACHE_ROOT="${TMPDIR:-/tmp}/open-xcloud-appimage-${UID:-0}"
  mkdir -p "$CACHE_ROOT"
fi
APP_ROOT="$CACHE_ROOT/$ARCHIVE_SHA"
APP_LAUNCHER="$APP_ROOT/$BUNDLE_NAME/open-xcloud"
LOCK_DIR="$APP_ROOT.lock"
TMP_DIR=""
LOCK_OWNER=0

cleanup() {
  if [ -n "$TMP_DIR" ]; then
    rm -rf "$TMP_DIR"
  fi
  if [ "$LOCK_OWNER" -eq 1 ]; then
    rm -rf "$LOCK_DIR"
  fi
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

wait_count=0
while [ ! -x "$APP_LAUNCHER" ]; do
  if mkdir "$LOCK_DIR" 2>/dev/null; then
    LOCK_OWNER=1
    printf '%s\n' "$$" > "$LOCK_DIR/pid"
    TMP_DIR="$(mktemp -d "$CACHE_ROOT/.extract.XXXXXX")"

    payload_file="$TMP_DIR/payload.tar.gz"
    tail -n +"$ARCHIVE_START" "$SELF" > "$payload_file"
    actual_sha="$(sha256sum "$payload_file" | cut -d ' ' -f 1)"
    if [ "$actual_sha" != "$ARCHIVE_SHA" ]; then
      echo "open-xCloud bundle checksum verification failed" >&2
      exit 1
    fi

    rm -rf "$APP_ROOT"
    tar -tzf "$payload_file" >/dev/null
    tar -xzf "$payload_file" -C "$TMP_DIR"
    rm "$payload_file"
    if [ ! -x "$TMP_DIR/$BUNDLE_NAME/open-xcloud" ]; then
      echo "open-xCloud bundle is incomplete" >&2
      exit 1
    fi
    mkdir -p "$APP_ROOT"
    mv "$TMP_DIR/$BUNDLE_NAME" "$APP_ROOT/$BUNDLE_NAME"
    rm -rf "$TMP_DIR"
    TMP_DIR=""
    rm -rf "$LOCK_DIR"
    LOCK_OWNER=0
    break
  fi

  if [ -r "$LOCK_DIR/pid" ]; then
    lock_pid="$(cat "$LOCK_DIR/pid" 2>/dev/null || true)"
    case "$lock_pid" in
      ''|*[!0-9]*) ;;
      *)
        if ! kill -0 "$lock_pid" 2>/dev/null; then
          rm -rf "$LOCK_DIR"
          continue
        fi
        ;;
    esac
  elif [ "$wait_count" -gt 20 ]; then
    rm -rf "$LOCK_DIR"
    continue
  fi

  wait_count=$((wait_count + 1))
  if [ "$wait_count" -gt 120 ]; then
    echo "Timed out waiting for open-xCloud extraction" >&2
    exit 1
  fi
  sleep 0.25
done

exec "$APP_LAUNCHER" "$@"
__OPENXCLOUD_ARCHIVE_BELOW__
APPIMAGE_HEADER

cat "$PAYLOAD" >> "$APPIMAGE"
rm "$PAYLOAD"
chmod 755 "$APPIMAGE"

(cd "$OUT" && sha256sum "open-xCloud-linux-$APP_ARCH.AppImage" "open-xCloud-linux-$APP_ARCH.tar.gz") > "$OUT/SHA256SUMS"
cat "$OUT/SHA256SUMS"
