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

The `.AppImage` is a native ELF self-extracting bundle. It does not mount a filesystem and does
not require FUSE. On first launch it verifies and extracts its contents to
`$XDG_CACHE_HOME/open-xcloud-appimage` (or `$HOME/.cache/open-xcloud-appimage`) and runs from there.

If it does not open from the file manager, run it from a terminal to see the error message:
`./open-xCloud-linux-arm64.AppImage`.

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

# Keep the familiar .AppImage download as a native ELF self-extractor, so it launches like an
# executable without a FUSE mount and shows a desktop error instead of failing silently.
PAYLOAD="$OUT/open-xCloud-linux-$APP_ARCH.tar.gz"
PAYLOAD_SHA="$(sha256sum "$PAYLOAD" | cut -d ' ' -f 1)"
PAYLOAD_SIZE="$(stat -c %s "$PAYLOAD")"
BUNDLE_NAME="open-xCloud-linux-$APP_ARCH"
APPIMAGE="$OUT/open-xCloud-linux-$APP_ARCH.AppImage"
LAUNCHER_SRC="$OUT/open-xcloud-launcher.c"
LAUNCHER_BIN="$OUT/open-xcloud-launcher"

cat > "$LAUNCHER_SRC" <<'LAUNCHER_C'
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

#define CACHE_NAME "open-xcloud-appimage"

static const char *SELF_PATH = NULL;

static void notify_error(const char *message) {
    fprintf(stderr, "open-xCloud: %s\n", message);
    if (isatty(STDERR_FILENO)) return;
    pid_t pid = fork();
    if (pid == 0) {
        execlp("kdialog", "kdialog", "--error", message, (char *)NULL);
        execlp("zenity", "zenity", "--error", "--text", message, (char *)NULL);
        _exit(127);
    }
    if (pid > 0) waitpid(pid, NULL, 0);
}

static void fail(const char *message) {
    notify_error(message);
    exit(1);
}

/* Minimal SHA-256, used only to refuse a truncated or modified download. */
static const uint32_t SHA_K[64] = {
    0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
    0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
    0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
    0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
    0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
    0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
    0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
    0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
};

typedef struct { uint32_t h[8]; uint64_t total; uint8_t buf[64]; size_t used; } Sha256;

static uint32_t rotr(uint32_t x, unsigned n) { return (x >> n) | (x << (32 - n)); }

static void sha_block(Sha256 *ctx, const uint8_t *p) {
    uint32_t w[64];
    for (int i = 0; i < 16; i++) {
        w[i] = ((uint32_t)p[i * 4] << 24) | ((uint32_t)p[i * 4 + 1] << 16) |
               ((uint32_t)p[i * 4 + 2] << 8) | p[i * 4 + 3];
    }
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    uint32_t a = ctx->h[0], b = ctx->h[1], c = ctx->h[2], d = ctx->h[3];
    uint32_t e = ctx->h[4], f = ctx->h[5], g = ctx->h[6], h = ctx->h[7];
    for (int i = 0; i < 64; i++) {
        uint32_t s1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        uint32_t t1 = h + s1 + ch + SHA_K[i] + w[i];
        uint32_t s0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
        uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
        uint32_t t2 = s0 + maj;
        h = g; g = f; f = e; e = d + t1;
        d = c; c = b; b = a; a = t1 + t2;
    }
    ctx->h[0] += a; ctx->h[1] += b; ctx->h[2] += c; ctx->h[3] += d;
    ctx->h[4] += e; ctx->h[5] += f; ctx->h[6] += g; ctx->h[7] += h;
}

static void sha_init(Sha256 *ctx) {
    ctx->h[0] = 0x6a09e667; ctx->h[1] = 0xbb67ae85;
    ctx->h[2] = 0x3c6ef372; ctx->h[3] = 0xa54ff53a;
    ctx->h[4] = 0x510e527f; ctx->h[5] = 0x9b05688c;
    ctx->h[6] = 0x1f83d9ab; ctx->h[7] = 0x5be0cd19;
    ctx->total = 0;
    ctx->used = 0;
}

static void sha_update(Sha256 *ctx, const uint8_t *data, size_t len) {
    ctx->total += len;
    while (len > 0) {
        size_t take = 64 - ctx->used;
        if (take > len) take = len;
        memcpy(ctx->buf + ctx->used, data, take);
        ctx->used += take;
        data += take;
        len -= take;
        if (ctx->used == 64) {
            sha_block(ctx, ctx->buf);
            ctx->used = 0;
        }
    }
}

static void sha_final(Sha256 *ctx, char out[65]) {
    uint64_t bits = ctx->total * 8;
    uint8_t pad = 0x80;
    sha_update(ctx, &pad, 1);
    uint8_t zero = 0;
    while (ctx->used != 56) sha_update(ctx, &zero, 1);
    uint8_t lenbuf[8];
    for (int i = 0; i < 8; i++) lenbuf[i] = (uint8_t)(bits >> (56 - 8 * i));
    sha_update(ctx, lenbuf, 8);
    for (int i = 0; i < 8; i++) {
        snprintf(out + i * 8, 9, "%08x", ctx->h[i]);
    }
    out[64] = '\0';
}

static int ensure_dir(const char *path) {
    char tmp[PATH_MAX];
    snprintf(tmp, sizeof(tmp), "%s", path);
    size_t len = strlen(tmp);
    if (len && tmp[len - 1] == '/') tmp[len - 1] = '\0';
    for (char *p = tmp + 1; *p; p++) {
        if (*p != '/') continue;
        *p = '\0';
        if (mkdir(tmp, 0700) != 0 && errno != EEXIST) return -1;
        *p = '/';
    }
    if (mkdir(tmp, 0700) != 0 && errno != EEXIST) return -1;
    return 0;
}

static int file_executable(const char *path) {
    struct stat st;
    return stat(path, &st) == 0 && S_ISREG(st.st_mode) && access(path, X_OK) == 0;
}

static int read_self(const char *path, uint8_t **out, size_t size) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    uint8_t *buf = malloc(size);
    if (!buf) { close(fd); return -1; }
    size_t done = 0;
    while (done < size) {
        ssize_t n = read(fd, buf + done, size - done);
        if (n <= 0) { free(buf); close(fd); return -1; }
        done += (size_t)n;
    }
    close(fd);
    *out = buf;
    return 0;
}

static off_t self_size(const char *path) {
    struct stat st;
    if (stat(path, &st) != 0) return -1;
    return st.st_size;
}

static int extract_payload(const uint8_t *payload, size_t size, const char *dest) {
    int fds[2];
    if (pipe(fds) != 0) return -1;
    pid_t pid = fork();
    if (pid == 0) {
        dup2(fds[0], STDIN_FILENO);
        close(fds[0]); close(fds[1]);
        execlp("tar", "tar", "-xzf", "-", "-C", dest, (char *)NULL);
        _exit(127);
    }
    close(fds[0]);
    size_t done = 0;
    while (done < size) {
        ssize_t n = write(fds[1], payload + done, size - done);
        if (n <= 0) { close(fds[1]); break; }
        done += (size_t)n;
    }
    close(fds[1]);
    int status = 0;
    if (pid < 0 || waitpid(pid, &status, 0) < 0) return -1;
    return WIFEXITED(status) && WEXITSTATUS(status) == 0 ? 0 : -1;
}

static void remove_tree(const char *path) {
    pid_t pid = fork();
    if (pid == 0) {
        execlp("rm", "rm", "-rf", path, (char *)NULL);
        _exit(127);
    }
    if (pid > 0) waitpid(pid, NULL, 0);
}

int main(int argc, char **argv) {
    char self[PATH_MAX];
    ssize_t len = readlink("/proc/self/exe", self, sizeof(self) - 1);
    if (len <= 0) {
        const char *fallback = argv[0];
        if (!realpath(fallback, self)) fail("could not resolve the AppImage path");
    } else {
        self[len] = '\0';
    }
    SELF_PATH = self;

    off_t total = self_size(self);
    if (total < (off_t)ARCHIVE_SIZE) fail("the AppImage payload is incomplete");
    off_t offset = total - (off_t)ARCHIVE_SIZE;

    int fd = open(self, O_RDONLY);
    if (fd < 0) fail("could not open the AppImage");
    if (lseek(fd, offset, SEEK_SET) < 0) fail("could not read the AppImage payload");
    uint8_t *payload = malloc(ARCHIVE_SIZE);
    if (!payload) fail("not enough memory to read the AppImage payload");
    size_t done = 0;
    while (done < ARCHIVE_SIZE) {
        ssize_t n = read(fd, payload + done, ARCHIVE_SIZE - done);
        if (n <= 0) fail("the AppImage payload is truncated");
        done += (size_t)n;
    }
    close(fd);

    Sha256 sha;
    sha_init(&sha);
    sha_update(&sha, payload, ARCHIVE_SIZE);
    char digest[65];
    sha_final(&sha, digest);
    if (strcmp(digest, ARCHIVE_SHA) != 0) fail("the AppImage checksum verification failed");

    char cache[PATH_MAX];
    const char *xdg = getenv("XDG_CACHE_HOME");
    const char *home = getenv("HOME");
    const char *tmp = getenv("TMPDIR");
    if (xdg && *xdg) snprintf(cache, sizeof(cache), "%s/" CACHE_NAME, xdg);
    else if (home && *home) snprintf(cache, sizeof(cache), "%s/.cache/" CACHE_NAME, home);
    else snprintf(cache, sizeof(cache), "%s/" CACHE_NAME, (tmp && *tmp) ? tmp : "/tmp");
    if (ensure_dir(cache) != 0 || access(cache, W_OK) != 0) {
        snprintf(cache, sizeof(cache), "%s/" CACHE_NAME "-%d", (tmp && *tmp) ? tmp : "/tmp", (int)getuid());
        if (ensure_dir(cache) != 0) fail("could not create the open-xCloud cache directory");
    }

    char app_root[PATH_MAX];
    char app_launcher[PATH_MAX];
    snprintf(app_root, sizeof(app_root), "%s/%s", cache, ARCHIVE_SHA);
    snprintf(app_launcher, sizeof(app_launcher), "%s/%s/open-xcloud", app_root, BUNDLE_NAME);

    if (!file_executable(app_launcher)) {
        char lock[PATH_MAX];
        snprintf(lock, sizeof(lock), "%s.lock", app_root);
        int holder = 0;
        for (int attempt = 0; attempt < 240 && !holder; attempt++) {
            if (mkdir(lock, 0700) == 0) {
                holder = 1;
                char pidfile[PATH_MAX];
                snprintf(pidfile, sizeof(pidfile), "%s/pid", lock);
                FILE *f = fopen(pidfile, "w");
                if (f) { fprintf(f, "%d\n", (int)getpid()); fclose(f); }
            } else {
                char pidfile[PATH_MAX];
                snprintf(pidfile, sizeof(pidfile), "%s/pid", lock);
                FILE *f = fopen(pidfile, "r");
                if (f) {
                    int pid = 0;
                    if (fscanf(f, "%d", &pid) == 1 && pid > 0 && kill(pid, 0) != 0 && errno == ESRCH) {
                        fclose(f);
                        remove_tree(lock);
                        continue;
                    }
                    fclose(f);
                } else if (attempt > 20) {
                    remove_tree(lock);
                    continue;
                }
                usleep(250 * 1000);
            }
        }
        if (!holder) fail("timed out waiting for the AppImage extraction");

        char stage_template[PATH_MAX];
        snprintf(stage_template, sizeof(stage_template), "%s/.extract.XXXXXX", cache);
        char *stage = mkdtemp(stage_template);
        if (!stage) { remove_tree(lock); fail("could not create the extraction directory"); }
        if (extract_payload(payload, ARCHIVE_SIZE, stage) != 0) {
            remove_tree(stage);
            remove_tree(lock);
            fail("could not extract the AppImage payload");
        }
        char staged_root[PATH_MAX];
        snprintf(staged_root, sizeof(staged_root), "%s/%s", stage, BUNDLE_NAME);
        if (!file_executable(staged_root)) {
            char staged[PATH_MAX];
            snprintf(staged, sizeof(staged), "%s/open-xcloud", staged_root);
            if (!file_executable(staged)) {
                remove_tree(stage);
                remove_tree(lock);
                fail("the AppImage payload is incomplete");
            }
        }
        remove_tree(app_root);
        if (ensure_dir(app_root) != 0) {
            remove_tree(stage);
            remove_tree(lock);
            fail("could not create the AppImage cache directory");
        }
        char target[PATH_MAX];
        snprintf(target, sizeof(target), "%s/%s", app_root, BUNDLE_NAME);
        if (rename(staged_root, target) != 0) {
            remove_tree(stage);
            remove_tree(lock);
            fail("could not move the extracted AppImage into its cache");
        }
        remove_tree(stage);
        remove_tree(lock);
    }
    free(payload);

    char **args = calloc((size_t)argc + 1, sizeof(char *));
    if (!args) fail("not enough memory to launch open-xCloud");
    args[0] = app_launcher;
    for (int i = 1; i < argc; i++) args[i] = argv[i];
    args[argc] = NULL;
    execv(app_launcher, args);
    fail("could not launch the extracted open-xCloud");
    return 1;
}
LAUNCHER_C

LAUNCHER_CC="${CC:-cc}"
command -v "$LAUNCHER_CC" >/dev/null
"$LAUNCHER_CC" -O2 -s \
  -DARCHIVE_SHA="\"$PAYLOAD_SHA\"" \
  -DARCHIVE_SIZE="${PAYLOAD_SIZE}UL" \
  -DBUNDLE_NAME="\"$BUNDLE_NAME\"" \
  -o "$LAUNCHER_BIN" "$LAUNCHER_SRC"
rm "$LAUNCHER_SRC"

cat "$LAUNCHER_BIN" "$PAYLOAD" > "$APPIMAGE"
rm "$LAUNCHER_BIN"
chmod 755 "$APPIMAGE"

(cd "$OUT" && sha256sum "open-xCloud-linux-$APP_ARCH.AppImage" "open-xCloud-linux-$APP_ARCH.tar.gz") > "$OUT/SHA256SUMS"
cat "$OUT/SHA256SUMS"
