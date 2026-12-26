#define _GNU_SOURCE
#include <ctype.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <pthread.h>
#include <setjmp.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

#include <curl/curl.h>
#include <png.h>
#include <jpeglib.h>

#if __has_include(<wayland-client-core.h>)
#define OXC_HAS_WAYLAND 1
#include <wayland-client-core.h>
#else
#define OXC_HAS_WAYLAND 0
#endif

#if __has_include(<xcb/xcb.h>)
#define OXC_HAS_XCB 1
#include <xcb/xcb.h>
#else
#define OXC_HAS_XCB 0
#endif

/* -------------------------------------------------------------------------
 * Native Window Controls (Wayland xdg_toplevel + X11 EWMH / ICCCM)
 * ------------------------------------------------------------------------- */

static pthread_mutex_t g_win_mu = PTHREAD_MUTEX_INITIALIZER;
static bool g_win_maximized = false;

#if OXC_HAS_WAYLAND
static struct wl_display *g_wl_dpy = NULL;
static struct wl_proxy *g_wl_toplevel = NULL;

/* XDG-shell v1 opcodes (stable protocol, never change) */
#define OXC_XDG_TOPLEVEL_SET_MAXIMIZED   9u
#define OXC_XDG_TOPLEVEL_UNSET_MAXIMIZED 10u
#define OXC_XDG_TOPLEVEL_SET_MINIMIZED   13u

struct wl_display *wl_display_connect(const char *name) {
    typedef struct wl_display *(*fn_t)(const char *);
    static fn_t real_fn = NULL;
    if (!real_fn) real_fn = (fn_t)dlsym(RTLD_NEXT, "wl_display_connect");
    if (!real_fn) return NULL;
    struct wl_display *dpy = real_fn(name);
    if (dpy) {
        pthread_mutex_lock(&g_win_mu);
        g_wl_dpy = dpy;
        pthread_mutex_unlock(&g_win_mu);
    }
    return dpy;
}

void wl_display_disconnect(struct wl_display *display) {
    typedef void (*fn_t)(struct wl_display *);
    static fn_t real_fn = NULL;
    if (!real_fn) real_fn = (fn_t)dlsym(RTLD_NEXT, "wl_display_disconnect");
    pthread_mutex_lock(&g_win_mu);
    if (g_wl_dpy == display) {
        g_wl_dpy = NULL;
        g_wl_toplevel = NULL;
        g_win_maximized = false;
    }
    pthread_mutex_unlock(&g_win_mu);
    if (real_fn) real_fn(display);
}

int wl_proxy_add_listener(struct wl_proxy *proxy, void (**implementation)(void), void *data) {
    typedef int (*fn_t)(struct wl_proxy *, void (**)(void), void *);
    static fn_t real_fn = NULL;
    if (!real_fn) real_fn = (fn_t)dlsym(RTLD_NEXT, "wl_proxy_add_listener");
    if (!real_fn) return -1;
    if (proxy) {
        const char *cls = wl_proxy_get_class(proxy);
        if (cls && strcmp(cls, "xdg_toplevel") == 0) {
            pthread_mutex_lock(&g_win_mu);
            g_wl_toplevel = proxy;
            pthread_mutex_unlock(&g_win_mu);
        }
    }
    return real_fn(proxy, implementation, data);
}
#endif

#if OXC_HAS_XCB
static xcb_atom_t oxc_x11_intern(xcb_connection_t *c, const char *name) {
    xcb_intern_atom_cookie_t ck = xcb_intern_atom(c, 0, (uint16_t)strlen(name), name);
    xcb_intern_atom_reply_t *rep = xcb_intern_atom_reply(c, ck, NULL);
    if (!rep) return XCB_ATOM_NONE;
    xcb_atom_t atom = rep->atom;
    free(rep);
    return atom;
}

static bool oxc_x11_window_has_pid(xcb_connection_t *c, xcb_window_t win, xcb_atom_t atom_pid, uint32_t want_pid) {
    xcb_get_property_cookie_t ck = xcb_get_property(c, 0, win, atom_pid, XCB_ATOM_CARDINAL, 0, 1);
    xcb_get_property_reply_t *rep = xcb_get_property_reply(c, ck, NULL);
    if (!rep) return false;
    bool match = false;
    if (xcb_get_property_value_length(rep) >= 4) {
        uint32_t pid = *(const uint32_t *)xcb_get_property_value(rep);
        match = (pid == want_pid);
    }
    free(rep);
    return match;
}

static xcb_window_t oxc_x11_find_own_window(xcb_connection_t *c, xcb_window_t root) {
    uint32_t self_pid = (uint32_t)getpid();
    xcb_atom_t atom_pid = oxc_x11_intern(c, "_NET_WM_PID");
    if (atom_pid == XCB_ATOM_NONE) return XCB_NONE;

    xcb_atom_t atom_clients = oxc_x11_intern(c, "_NET_CLIENT_LIST");
    if (atom_clients != XCB_ATOM_NONE) {
        xcb_get_property_cookie_t ck = xcb_get_property(c, 0, root, atom_clients, XCB_ATOM_WINDOW, 0, 1024);
        xcb_get_property_reply_t *rep = xcb_get_property_reply(c, ck, NULL);
        if (rep) {
            int n = xcb_get_property_value_length(rep) / 4;
            const xcb_window_t *wins = (const xcb_window_t *)xcb_get_property_value(rep);
            for (int i = n - 1; i >= 0; i--) {
                if (oxc_x11_window_has_pid(c, wins[i], atom_pid, self_pid)) {
                    xcb_window_t found = wins[i];
                    free(rep);
                    return found;
                }
            }
            free(rep);
        }
    }

    xcb_query_tree_cookie_t tck = xcb_query_tree(c, root);
    xcb_query_tree_reply_t *trep = xcb_query_tree_reply(c, tck, NULL);
    if (!trep) return XCB_NONE;
    int n = xcb_query_tree_children_length(trep);
    const xcb_window_t *kids = xcb_query_tree_children(trep);
    xcb_window_t found = XCB_NONE;
    for (int i = n - 1; i >= 0; i--) {
        if (oxc_x11_window_has_pid(c, kids[i], atom_pid, self_pid)) {
            found = kids[i];
            break;
        }
    }
    free(trep);
    return found;
}

static uint64_t oxc_x11_minimize(void) {
    if (!getenv("DISPLAY")) return 0;
    int screen_num = 0;
    xcb_connection_t *c = xcb_connect(NULL, &screen_num);
    if (!c || xcb_connection_has_error(c)) {
        if (c) xcb_disconnect(c);
        return 0;
    }
    const xcb_setup_t *setup = xcb_get_setup(c);
    xcb_screen_iterator_t it = xcb_setup_roots_iterator(setup);
    for (int i = 0; i < screen_num; i++) xcb_screen_next(&it);
    xcb_window_t root = it.data ? it.data->root : XCB_NONE;
    xcb_window_t win = root != XCB_NONE ? oxc_x11_find_own_window(c, root) : XCB_NONE;
    uint64_t ok = 0;
    if (win != XCB_NONE) {
        xcb_atom_t change_state = oxc_x11_intern(c, "WM_CHANGE_STATE");
        if (change_state != XCB_ATOM_NONE) {
            xcb_client_message_event_t ev;
            memset(&ev, 0, sizeof(ev));
            ev.response_type = XCB_CLIENT_MESSAGE;
            ev.format = 32;
            ev.window = win;
            ev.type = change_state;
            ev.data.data32[0] = 3u; /* IconicState */
            xcb_send_event(c, 0, root,
                           XCB_EVENT_MASK_SUBSTRUCTURE_REDIRECT | XCB_EVENT_MASK_SUBSTRUCTURE_NOTIFY,
                           (const char *)&ev);
            xcb_flush(c);
            ok = 1;
        }
    }
    xcb_disconnect(c);
    return ok;
}

static uint64_t oxc_x11_toggle_maximize(void) {
    if (!getenv("DISPLAY")) return 0;
    int screen_num = 0;
    xcb_connection_t *c = xcb_connect(NULL, &screen_num);
    if (!c || xcb_connection_has_error(c)) {
        if (c) xcb_disconnect(c);
        return 0;
    }
    const xcb_setup_t *setup = xcb_get_setup(c);
    xcb_screen_iterator_t it = xcb_setup_roots_iterator(setup);
    for (int i = 0; i < screen_num; i++) xcb_screen_next(&it);
    xcb_window_t root = it.data ? it.data->root : XCB_NONE;
    xcb_window_t win = root != XCB_NONE ? oxc_x11_find_own_window(c, root) : XCB_NONE;
    uint64_t ok = 0;
    if (win != XCB_NONE) {
        xcb_atom_t net_state = oxc_x11_intern(c, "_NET_WM_STATE");
        xcb_atom_t max_h = oxc_x11_intern(c, "_NET_WM_STATE_MAXIMIZED_HORZ");
        xcb_atom_t max_v = oxc_x11_intern(c, "_NET_WM_STATE_MAXIMIZED_VERT");
        if (net_state != XCB_ATOM_NONE && max_h != XCB_ATOM_NONE && max_v != XCB_ATOM_NONE) {
            xcb_client_message_event_t ev;
            memset(&ev, 0, sizeof(ev));
            ev.response_type = XCB_CLIENT_MESSAGE;
            ev.format = 32;
            ev.window = win;
            ev.type = net_state;
            ev.data.data32[0] = 2u; /* _NET_WM_STATE_TOGGLE */
            ev.data.data32[1] = max_h;
            ev.data.data32[2] = max_v;
            ev.data.data32[3] = 1u;
            xcb_send_event(c, 0, root,
                           XCB_EVENT_MASK_SUBSTRUCTURE_REDIRECT | XCB_EVENT_MASK_SUBSTRUCTURE_NOTIFY,
                           (const char *)&ev);
            xcb_flush(c);
            pthread_mutex_lock(&g_win_mu);
            g_win_maximized = !g_win_maximized;
            ok = g_win_maximized ? 1u : 2u;
            pthread_mutex_unlock(&g_win_mu);
        }
    }
    xcb_disconnect(c);
    return ok;
}
#endif

uint64_t oxc_window_minimize(void) {
#if OXC_HAS_WAYLAND
    pthread_mutex_lock(&g_win_mu);
    struct wl_display *dpy = g_wl_dpy;
    struct wl_proxy *top = g_wl_toplevel;
    pthread_mutex_unlock(&g_win_mu);
    if (dpy && top) {
        uint32_t ver = wl_proxy_get_version(top);
        wl_proxy_marshal_flags(top, OXC_XDG_TOPLEVEL_SET_MINIMIZED, NULL, ver, 0u);
        wl_display_flush(dpy);
        return 1u;
    }
#endif
#if OXC_HAS_XCB
    return oxc_x11_minimize();
#else
    return 0u;
#endif
}

uint64_t oxc_window_toggle_maximize(void) {
#if OXC_HAS_WAYLAND
    pthread_mutex_lock(&g_win_mu);
    struct wl_display *dpy = g_wl_dpy;
    struct wl_proxy *top = g_wl_toplevel;
    if (dpy && top) {
        g_win_maximized = !g_win_maximized;
        bool max_now = g_win_maximized;
        pthread_mutex_unlock(&g_win_mu);
        uint32_t ver = wl_proxy_get_version(top);
        uint32_t op = max_now ? OXC_XDG_TOPLEVEL_SET_MAXIMIZED : OXC_XDG_TOPLEVEL_UNSET_MAXIMIZED;
        wl_proxy_marshal_flags(top, op, NULL, ver, 0u);
        wl_display_flush(dpy);
        return max_now ? 1u : 2u;
    }
    pthread_mutex_unlock(&g_win_mu);
#endif
#if OXC_HAS_XCB
    return oxc_x11_toggle_maximize();
#else
    return 0u;
#endif
}

/* -------------------------------------------------------------------------
 * Directory / Path Helpers
 * ------------------------------------------------------------------------- */

static void oxc_mkdir_p(const char *path) {
    char tmp[512];
    size_t n = strlen(path);
    if (n == 0 || n >= sizeof(tmp)) return;
    memcpy(tmp, path, n + 1);
    for (size_t i = 1; i < n; i++) {
        if (tmp[i] == '/') {
            tmp[i] = '\0';
            mkdir(tmp, 0700);
            tmp[i] = '/';
        }
    }
    mkdir(tmp, 0700);
}

static bool oxc_get_home_sub(const char *env_xdg, const char *fallback_rel, const char *leaf, char *out, size_t cap) {
    const char *base = getenv(env_xdg);
    if (base && base[0] == '/') {
        int r = snprintf(out, cap, "%s/%s", base, leaf);
        if (r > 0 && (size_t)r < cap) {
            oxc_mkdir_p(out);
            return true;
        }
    }
    const char *home = getenv("HOME");
    if (!home || !home[0]) return false;
    int r = snprintf(out, cap, "%s/%s/%s", home, fallback_rel, leaf);
    if (r <= 0 || (size_t)r >= cap) return false;
    oxc_mkdir_p(out);
    return true;
}

uint64_t oxc_config_dir(uint8_t *out, uint64_t cap) {
    char dir[512];
    if (!oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", dir, sizeof(dir))) return 0;
    size_t n = strlen(dir);
    if (n > cap) n = (size_t)cap;
    if (out && n > 0) memcpy(out, dir, n);
    return (uint64_t)n;
}

uint64_t oxc_find_logo_path(uint8_t *out, uint64_t cap) {
    char exe[512];
    ssize_t el = readlink("/proc/self/exe", exe, sizeof(exe) - 1);
    char dir[512] = "";
    if (el > 0) {
        exe[el] = '\0';
        char *slash = strrchr(exe, '/');
        if (slash) {
            *slash = '\0';
            snprintf(dir, sizeof(dir), "%s", exe);
        }
    }
    const char *candidates[6];
    char buf0[600], buf1[600], buf2[600], buf3[600];
    int count = 0;
    if (dir[0]) {
        snprintf(buf0, sizeof(buf0), "%s/../../open-xcloud.png", dir);
        candidates[count++] = buf0;
        snprintf(buf1, sizeof(buf1), "%s/../share/open-xcloud/ic_logo.png", dir);
        candidates[count++] = buf1;
        snprintf(buf2, sizeof(buf2), "%s/ic_logo.png", dir);
        candidates[count++] = buf2;
        snprintf(buf3, sizeof(buf3), "%s/../../app/src/main/res/drawable/ic_logo.png", dir);
        candidates[count++] = buf3;
    }
    candidates[count++] = "/workspace/open-xCloud/app/src/main/res/drawable/ic_logo.png";
    candidates[count++] = "app/src/main/res/drawable/ic_logo.png";

    for (int i = 0; i < count; i++) {
        if (access(candidates[i], R_OK) == 0) {
            size_t n = strlen(candidates[i]);
            if (n > cap) n = (size_t)cap;
            if (out && n > 0) memcpy(out, candidates[i], n);
            return (uint64_t)n;
        }
    }
    return 0;
}

/* -------------------------------------------------------------------------
 * Safe OS Actions (xdg-open, clipboard)
 * ------------------------------------------------------------------------- */

uint64_t oxc_open_url(const uint8_t *url, uint64_t len) {
    if (!url || len == 0 || len >= 1024) return 0;
    char buf[1024];
    memcpy(buf, url, (size_t)len);
    buf[len] = '\0';
    if (strncmp(buf, "https://", 8) != 0 && strncmp(buf, "http://", 7) != 0) return 0;
    pid_t pid = fork();
    if (pid == 0) {
        int devnull = open("/dev/null", O_RDWR);
        if (devnull >= 0) {
            dup2(devnull, STDIN_FILENO);
            dup2(devnull, STDOUT_FILENO);
            dup2(devnull, STDERR_FILENO);
            close(devnull);
        }
        setsid();
        execlp("xdg-open", "xdg-open", buf, (char *)NULL);
        _exit(127);
    }
    return pid > 0 ? 1u : 0u;
}

uint64_t oxc_copy_clipboard(const uint8_t *text, uint64_t len) {
    if (!text || len == 0 || len > 4096) return 0;
    int fds[2];
    if (pipe(fds) != 0) return 0;
    pid_t pid = fork();
    if (pid == 0) {
        close(fds[1]);
        dup2(fds[0], STDIN_FILENO);
        close(fds[0]);
        int devnull = open("/dev/null", O_WRONLY);
        if (devnull >= 0) {
            dup2(devnull, STDOUT_FILENO);
            dup2(devnull, STDERR_FILENO);
            close(devnull);
        }
        if (getenv("WAYLAND_DISPLAY")) {
            execlp("wl-copy", "wl-copy", (char *)NULL);
        }
        execlp("xclip", "xclip", "-selection", "clipboard", (char *)NULL);
        execlp("xsel", "xsel", "--clipboard", "--input", (char *)NULL);
        _exit(127);
    }
    close(fds[0]);
    if (pid > 0) {
        ssize_t ignored = write(fds[1], text, (size_t)len);
        (void)ignored;
    }
    close(fds[1]);
    return pid > 0 ? 1u : 0u;
}

/* -------------------------------------------------------------------------
 * Image Decoding (PNG + JPEG) + Center-Crop Bilinear Resampler -> RGBA8888
 * ------------------------------------------------------------------------- */

static uint8_t *oxc_decode_png_bytes(const uint8_t *data, size_t len, uint32_t *out_w, uint32_t *out_h) {
    if (len < 8 || png_sig_cmp((png_const_bytep)data, 0, 8) != 0) return NULL;
    png_image image;
    memset(&image, 0, sizeof(image));
    image.version = PNG_IMAGE_VERSION;
    if (!png_image_begin_read_from_memory(&image, data, len)) return NULL;
    if (image.width == 0 || image.height == 0 || image.width > 4096 || image.height > 4096) {
        png_image_free(&image);
        return NULL;
    }
    image.format = PNG_FORMAT_RGBA;
    size_t sz = PNG_IMAGE_SIZE(image);
    uint8_t *buf = (uint8_t *)malloc(sz);
    if (!buf) {
        png_image_free(&image);
        return NULL;
    }
    if (!png_image_finish_read(&image, NULL, buf, 0, NULL)) {
        free(buf);
        png_image_free(&image);
        return NULL;
    }
    *out_w = image.width;
    *out_h = image.height;
    return buf;
}

typedef struct {
    struct jpeg_error_mgr pub;
    jmp_buf env;
} OxcJpegErr;

static void oxc_jpeg_error_exit(j_common_ptr cinfo) {
    OxcJpegErr *err = (OxcJpegErr *)cinfo->err;
    longjmp(err->env, 1);
}

static uint8_t *oxc_decode_jpeg_bytes(const uint8_t *data, size_t len, uint32_t *out_w, uint32_t *out_h) {
    if (len < 3 || data[0] != 0xFF || data[1] != 0xD8) return NULL;
    struct jpeg_decompress_struct cinfo;
    OxcJpegErr jerr;
    memset(&cinfo, 0, sizeof(cinfo));
    cinfo.err = jpeg_std_error(&jerr.pub);
    jerr.pub.error_exit = oxc_jpeg_error_exit;
    uint8_t *rgba = NULL;
    uint8_t *row = NULL;
    if (setjmp(jerr.env)) {
        free(row);
        free(rgba);
        jpeg_destroy_decompress(&cinfo);
        return NULL;
    }
    jpeg_create_decompress(&cinfo);
    jpeg_mem_src(&cinfo, data, (unsigned long)len);
    if (jpeg_read_header(&cinfo, TRUE) != JPEG_HEADER_OK) {
        jpeg_destroy_decompress(&cinfo);
        return NULL;
    }
    cinfo.out_color_space = JCS_RGB;
    jpeg_start_decompress(&cinfo);
    uint32_t w = cinfo.output_width;
    uint32_t h = cinfo.output_height;
    if (w == 0 || h == 0 || w > 4096 || h > 4096) {
        jpeg_destroy_decompress(&cinfo);
        return NULL;
    }
    rgba = (uint8_t *)malloc((size_t)w * h * 4u);
    row = (uint8_t *)malloc((size_t)w * 3u);
    if (!rgba || !row) {
        free(row);
        free(rgba);
        jpeg_destroy_decompress(&cinfo);
        return NULL;
    }
    while (cinfo.output_scanline < h) {
        uint32_t y = cinfo.output_scanline;
        JSAMPROW ptr = row;
        jpeg_read_scanlines(&cinfo, &ptr, 1);
        uint8_t *dst = rgba + (size_t)y * w * 4u;
        for (uint32_t x = 0; x < w; x++) {
            dst[x * 4u + 0] = row[x * 3u + 0];
            dst[x * 4u + 1] = row[x * 3u + 1];
            dst[x * 4u + 2] = row[x * 3u + 2];
            dst[x * 4u + 3] = 255u;
        }
    }
    jpeg_finish_decompress(&cinfo);
    jpeg_destroy_decompress(&cinfo);
    free(row);
    *out_w = w;
    *out_h = h;
    return rgba;
}

/* Center-crop cover resize with bilinear filtering */
static void oxc_resize_cover_rgba(
    const uint8_t *src, uint32_t sw, uint32_t sh,
    uint8_t *dst, uint32_t dw, uint32_t dh
) {
    float src_aspect = (float)sw / (float)sh;
    float dst_aspect = (float)dw / (float)dh;
    float crop_x = 0.0f, crop_y = 0.0f, crop_w = (float)sw, crop_h = (float)sh;
    if (src_aspect > dst_aspect) {
        crop_w = (float)sh * dst_aspect;
        crop_x = ((float)sw - crop_w) * 0.5f;
    } else {
        crop_h = (float)sw / dst_aspect;
        crop_y = ((float)sh - crop_h) * 0.5f;
    }

    for (uint32_t y = 0; y < dh; y++) {
        float sy = crop_y + ((float)y + 0.5f) * (crop_h / (float)dh) - 0.5f;
        if (sy < 0.0f) sy = 0.0f;
        if (sy > (float)(sh - 1u)) sy = (float)(sh - 1u);
        uint32_t y0 = (uint32_t)sy;
        uint32_t y1 = y0 + 1u < sh ? y0 + 1u : y0;
        float fy = sy - (float)y0;
        for (uint32_t x = 0; x < dw; x++) {
            float sx = crop_x + ((float)x + 0.5f) * (crop_w / (float)dw) - 0.5f;
            if (sx < 0.0f) sx = 0.0f;
            if (sx > (float)(sw - 1u)) sx = (float)(sw - 1u);
            uint32_t x0 = (uint32_t)sx;
            uint32_t x1 = x0 + 1u < sw ? x0 + 1u : x0;
            float fx = sx - (float)x0;

            const uint8_t *p00 = src + ((size_t)y0 * sw + x0) * 4u;
            const uint8_t *p10 = src + ((size_t)y0 * sw + x1) * 4u;
            const uint8_t *p01 = src + ((size_t)y1 * sw + x0) * 4u;
            const uint8_t *p11 = src + ((size_t)y1 * sw + x1) * 4u;
            uint8_t *out = dst + ((size_t)y * dw + x) * 4u;
            for (int c = 0; c < 4; c++) {
                float top = (float)p00[c] * (1.0f - fx) + (float)p10[c] * fx;
                float bot = (float)p01[c] * (1.0f - fx) + (float)p11[c] * fx;
                float v = top * (1.0f - fy) + bot * fy;
                int iv = (int)(v + 0.5f);
                if (iv < 0) iv = 0;
                if (iv > 255) iv = 255;
                out[c] = (uint8_t)iv;
            }
        }
    }
}

static uint8_t *oxc_read_entire_file(const char *path, size_t *out_len) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) { fclose(f); return NULL; }
    long sz = ftell(f);
    if (sz <= 0 || sz > 16 * 1024 * 1024) { fclose(f); return NULL; }
    rewind(f);
    uint8_t *buf = (uint8_t *)malloc((size_t)sz);
    if (!buf) { fclose(f); return NULL; }
    size_t got = fread(buf, 1, (size_t)sz, f);
    fclose(f);
    if (got != (size_t)sz) { free(buf); return NULL; }
    *out_len = got;
    return buf;
}

uint64_t oxc_load_image_rgba(
    const uint8_t *path, uint64_t path_len,
    uint8_t *dst, uint64_t dst_cap,
    uint64_t target_w, uint64_t target_h
) {
    if (!path || path_len == 0 || path_len >= 512 || !dst || target_w == 0 || target_h == 0) return 0;
    uint64_t need = target_w * target_h * 4u;
    if (dst_cap < need) return 0;
    char pbuf[512];
    memcpy(pbuf, path, (size_t)path_len);
    pbuf[path_len] = '\0';

    size_t flen = 0;
    uint8_t *raw = oxc_read_entire_file(pbuf, &flen);
    if (!raw) return 0;

    uint32_t sw = 0, sh = 0;
    uint8_t *decoded = oxc_decode_png_bytes(raw, flen, &sw, &sh);
    if (!decoded) decoded = oxc_decode_jpeg_bytes(raw, flen, &sw, &sh);
    free(raw);
    if (!decoded) return 0;

    oxc_resize_cover_rgba(decoded, sw, sh, dst, (uint32_t)target_w, (uint32_t)target_h);
    free(decoded);
    return need;
}

/* -------------------------------------------------------------------------
 * System libcurl HTTPS Client (uses system OpenSSL TLS, never unaudited TLS)
 * ------------------------------------------------------------------------- */

typedef struct {
    uint8_t *data;
    size_t len;
    size_t cap;
    size_t max_bytes;
} OxcBuf;

static size_t oxc_curl_write_cb(void *ptr, size_t size, size_t nmemb, void *userdata) {
    OxcBuf *b = (OxcBuf *)userdata;
    size_t add = size * nmemb;
    if (b->len + add > b->max_bytes) return 0;
    if (b->len + add + 1 > b->cap) {
        size_t ncap = b->cap ? b->cap * 2 : 16384;
        while (ncap < b->len + add + 1) ncap *= 2;
        uint8_t *nb = (uint8_t *)realloc(b->data, ncap);
        if (!nb) return 0;
        b->data = nb;
        b->cap = ncap;
    }
    memcpy(b->data + b->len, ptr, add);
    b->len += add;
    b->data[b->len] = '\0';
    return add;
}

static bool oxc_curl_request(
    const char *url,
    const char *post_body,
    const char *content_type,
    size_t max_bytes,
    long timeout_sec,
    OxcBuf *out,
    long *http_code
) {
    memset(out, 0, sizeof(*out));
    out->max_bytes = max_bytes;
    if (http_code) *http_code = 0;

    CURL *curl = curl_easy_init();
    if (!curl) return false;

    struct curl_slist *hdrs = NULL;
    hdrs = curl_slist_append(hdrs, "User-Agent: open-xCloud/0.15.12 (Linux)");
    if (content_type) {
        char ct[128];
        snprintf(ct, sizeof(ct), "Content-Type: %s", content_type);
        hdrs = curl_slist_append(hdrs, ct);
    }

    curl_easy_setopt(curl, CURLOPT_URL, url);
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, hdrs);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, oxc_curl_write_cb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, out);
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 1L);
    curl_easy_setopt(curl, CURLOPT_MAXREDIRS, 5L);
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, timeout_sec);
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, 8L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYPEER, 1L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYHOST, 2L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    if (post_body) {
        curl_easy_setopt(curl, CURLOPT_POST, 1L);
        curl_easy_setopt(curl, CURLOPT_POSTFIELDS, post_body);
        curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, (long)strlen(post_body));
    }

    CURLcode res = curl_easy_perform(curl);
    long code = 0;
    curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &code);
    if (http_code) *http_code = code;

    curl_slist_free_all(hdrs);
    curl_easy_cleanup(curl);

    if (res != CURLE_OK || code < 200 || code >= 300) {
        free(out->data);
        out->data = NULL;
        out->len = 0;
        return false;
    }
    return out->data != NULL;
}

/* -------------------------------------------------------------------------
 * Minimal Safe JSON String Extractor (for GamePass & OAuth2 responses)
 * ------------------------------------------------------------------------- */

static const char *oxc_json_skip_ws(const char *p, const char *end) {
    while (p < end && (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n')) p++;
    return p;
}

static const char *oxc_json_parse_string(const char *p, const char *end, char *out, size_t cap) {
    if (p >= end || *p != '"') return NULL;
    p++;
    size_t o = 0;
    while (p < end && *p != '"') {
        char c = *p++;
        if (c == '\\' && p < end) {
            char e = *p++;
            switch (e) {
                case '"': c = '"'; break;
                case '\\': c = '\\'; break;
                case '/': c = '/'; break;
                case 'n': c = '\n'; break;
                case 'r': c = '\r'; break;
                case 't': c = '\t'; break;
                case 'u': {
                    if (p + 4 <= end) {
                        unsigned code = 0;
                        for (int k = 0; k < 4; k++) {
                            char h = p[k];
                            code <<= 4;
                            if (h >= '0' && h <= '9') code |= (unsigned)(h - '0');
                            else if (h >= 'a' && h <= 'f') code |= (unsigned)(h - 'a' + 10);
                            else if (h >= 'A' && h <= 'F') code |= (unsigned)(h - 'A' + 10);
                        }
                        p += 4;
                        if (code < 0x80) {
                            c = (char)code;
                        } else if (code < 0x800) {
                            if (out && o + 2 < cap) {
                                out[o++] = (char)(0xC0 | (code >> 6));
                                out[o++] = (char)(0x80 | (code & 0x3F));
                            }
                            continue;
                        } else {
                            if (out && o + 3 < cap) {
                                out[o++] = (char)(0xE0 | (code >> 12));
                                out[o++] = (char)(0x80 | ((code >> 6) & 0x3F));
                                out[o++] = (char)(0x80 | (code & 0x3F));
                            }
                            continue;
                        }
                    }
                    break;
                }
                default: c = e; break;
            }
        }
        if (out && o + 1 < cap) out[o++] = c;
    }
    if (out && cap > 0) out[o] = '\0';
    return (p < end && *p == '"') ? (p + 1) : NULL;
}

static bool oxc_json_find_string_in_span(const char *start, const char *end, const char *key, char *out, size_t cap) {
    size_t klen = strlen(key);
    const char *p = start;
    while (p < end) {
        if (*p == '"') {
            const char *ks = p + 1;
            const char *ke = ks;
            while (ke < end && *ke != '"') {
                if (*ke == '\\' && ke + 1 < end) ke += 2;
                else ke++;
            }
            if (ke >= end) break;
            bool match = ((size_t)(ke - ks) == klen && memcmp(ks, key, klen) == 0);
            p = ke + 1;
            p = oxc_json_skip_ws(p, end);
            if (match && p < end && *p == ':') {
                p = oxc_json_skip_ws(p + 1, end);
                if (p < end && *p == '"') {
                    return oxc_json_parse_string(p, end, out, cap) != NULL;
                }
            }
        } else {
            p++;
        }
    }
    return false;
}

/* Finds the matching closing brace for '{' at open_brace */
static const char *oxc_json_match_brace(const char *open_brace, const char *end) {
    if (open_brace >= end || *open_brace != '{') return NULL;
    int depth = 0;
    bool in_str = false;
    for (const char *p = open_brace; p < end; p++) {
        if (in_str) {
            if (*p == '\\' && p + 1 < end) p++;
            else if (*p == '"') in_str = false;
        } else {
            if (*p == '"') in_str = true;
            else if (*p == '{') depth++;
            else if (*p == '}') {
                depth--;
                if (depth == 0) return p + 1;
            }
        }
    }
    return NULL;
}

/* -------------------------------------------------------------------------
 * Live Xbox Cloud Gaming Catalog + Cover Art Worker
 * ------------------------------------------------------------------------- */

#define OXC_MAX_TITLES 40
#define OXC_COVER_W    300u
#define OXC_COVER_H    200u
#define OXC_COVER_SIZE (OXC_COVER_W * OXC_COVER_H * 4u)

typedef struct {
    char product_id[32];
    char title_id[64];
    char name[128];
    char publisher[96];
    char image_url[320];
    uint8_t *cover_rgba;
    int cover_state; /* 0 = pending, 1 = ready for GPU upload, 2 = uploaded, 3 = failed */
} OxcLiveTitle;

static pthread_mutex_t g_cat_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_cat_status = 0; /* 0 = idle, 1 = loading, 2 = synced, 3 = error */
static int g_cat_count = 0;
static int g_cat_loaded_covers = 0;
static char g_cat_market[16] = "US";
static char g_cat_lang[16] = "en-US";
static OxcLiveTitle g_cat_titles[OXC_MAX_TITLES];
static bool g_cat_worker_running = false;

static void oxc_sanitize_id(const char *id, char *out, size_t cap) {
    size_t o = 0;
    for (size_t i = 0; id[i] && o + 1 < cap; i++) {
        char c = id[i];
        if (isalnum((unsigned char)c) || c == '-' || c == '_') out[o++] = c;
    }
    out[o] = '\0';
}

static bool oxc_fetch_cover_for_slot(int idx, const char *cache_dir) {
    char pid[32], url[320];
    pthread_mutex_lock(&g_cat_mu);
    if (idx < 0 || idx >= g_cat_count) {
        pthread_mutex_unlock(&g_cat_mu);
        return false;
    }
    snprintf(pid, sizeof(pid), "%s", g_cat_titles[idx].product_id);
    snprintf(url, sizeof(url), "%s", g_cat_titles[idx].image_url);
    pthread_mutex_unlock(&g_cat_mu);

    if (!url[0] || !pid[0]) return false;

    char safe_pid[32];
    oxc_sanitize_id(pid, safe_pid, sizeof(safe_pid));
    char path[600];
    snprintf(path, sizeof(path), "%s/%s.img", cache_dir, safe_pid);

    uint8_t *raw = NULL;
    size_t rlen = 0;
    if (access(path, R_OK) == 0) {
        raw = oxc_read_entire_file(path, &rlen);
    }
    if (!raw) {
        OxcBuf dl;
        if (oxc_curl_request(url, NULL, NULL, 4 * 1024 * 1024, 10L, &dl, NULL)) {
            raw = dl.data;
            rlen = dl.len;
            char tmp_path[640];
            snprintf(tmp_path, sizeof(tmp_path), "%s.tmp.%d", path, (int)getpid());
            FILE *f = fopen(tmp_path, "wb");
            if (f) {
                fwrite(raw, 1, rlen, f);
                fclose(f);
                rename(tmp_path, path);
            }
        }
    }
    if (!raw) {
        pthread_mutex_lock(&g_cat_mu);
        if (idx < g_cat_count) g_cat_titles[idx].cover_state = 3;
        pthread_mutex_unlock(&g_cat_mu);
        return false;
    }

    uint32_t sw = 0, sh = 0;
    uint8_t *decoded = oxc_decode_jpeg_bytes(raw, rlen, &sw, &sh);
    if (!decoded) decoded = oxc_decode_png_bytes(raw, rlen, &sw, &sh);
    free(raw);
    if (!decoded) {
        pthread_mutex_lock(&g_cat_mu);
        if (idx < g_cat_count) g_cat_titles[idx].cover_state = 3;
        pthread_mutex_unlock(&g_cat_mu);
        return false;
    }

    uint8_t *scaled = (uint8_t *)malloc(OXC_COVER_SIZE);
    if (!scaled) {
        free(decoded);
        return false;
    }
    oxc_resize_cover_rgba(decoded, sw, sh, scaled, OXC_COVER_W, OXC_COVER_H);
    free(decoded);

    pthread_mutex_lock(&g_cat_mu);
    if (idx < g_cat_count) {
        free(g_cat_titles[idx].cover_rgba);
        g_cat_titles[idx].cover_rgba = scaled;
        g_cat_titles[idx].cover_state = 1;
        g_cat_loaded_covers++;
    } else {
        free(scaled);
    }
    pthread_mutex_unlock(&g_cat_mu);
    return true;
}

static void *oxc_catalog_worker(void *arg) {
    (void)arg;
    char market[16], lang[16];
    pthread_mutex_lock(&g_cat_mu);
    snprintf(market, sizeof(market), "%s", g_cat_market);
    snprintf(lang, sizeof(lang), "%s", g_cat_lang);
    pthread_mutex_unlock(&g_cat_mu);

    char sigl_url[320];
    snprintf(sigl_url, sizeof(sigl_url),
        "https://catalog.gamepass.com/sigls/v3?id=29a81209-df6f-41fd-a528-2ae6b91f719c"
        "&market=%s&language=%s&subscriptionContext=none&platformContext=PC",
        market, lang);

    OxcBuf sigl;
    if (!oxc_curl_request(sigl_url, NULL, NULL, 512 * 1024, 12L, &sigl, NULL)) {
        if (strcmp(market, "US") != 0) {
            snprintf(sigl_url, sizeof(sigl_url),
                "https://catalog.gamepass.com/sigls/v3?id=29a81209-df6f-41fd-a528-2ae6b91f719c"
                "&market=US&language=en-US&subscriptionContext=none&platformContext=PC");
            if (!oxc_curl_request(sigl_url, NULL, NULL, 512 * 1024, 12L, &sigl, NULL)) {
                pthread_mutex_lock(&g_cat_mu);
                g_cat_status = 3;
                g_cat_worker_running = false;
                pthread_mutex_unlock(&g_cat_mu);
                return NULL;
            }
            snprintf(market, sizeof(market), "US");
            snprintf(lang, sizeof(lang), "en-US");
        } else {
            pthread_mutex_lock(&g_cat_mu);
            g_cat_status = 3;
            g_cat_worker_running = false;
            pthread_mutex_unlock(&g_cat_mu);
            return NULL;
        }
    }

    char pids[OXC_MAX_TITLES][32];
    int n_pids = 0;
    const char *p = (const char *)sigl.data;
    const char *end = p + sigl.len;
    while (p < end && n_pids < OXC_MAX_TITLES) {
        const char *hit = strstr(p, "\"id\"");
        if (!hit || hit >= end) break;
        const char *colon = hit + 4;
        colon = oxc_json_skip_ws(colon, end);
        if (colon < end && *colon == ':') {
            colon = oxc_json_skip_ws(colon + 1, end);
            char idbuf[32] = "";
            const char *after = oxc_json_parse_string(colon, end, idbuf, sizeof(idbuf));
            if (after) {
                /* Skip the shelf metadata UUID (36 chars with dashes); product IDs are 12-char alphanumeric */
                if (strlen(idbuf) >= 10 && strlen(idbuf) <= 16 && strchr(idbuf, '-') == NULL) {
                    bool dup = false;
                    for (int k = 0; k < n_pids; k++) {
                        if (strcmp(pids[k], idbuf) == 0) { dup = true; break; }
                    }
                    if (!dup) {
                        snprintf(pids[n_pids++], 32, "%s", idbuf);
                    }
                }
                p = after;
                continue;
            }
        }
        p = hit + 4;
    }
    free(sigl.data);

    if (n_pids == 0) {
        pthread_mutex_lock(&g_cat_mu);
        g_cat_status = 3;
        g_cat_worker_running = false;
        pthread_mutex_unlock(&g_cat_mu);
        return NULL;
    }

    /* Build hydration JSON body */
    char body[4096];
    size_t blen = 0;
    blen += (size_t)snprintf(body + blen, sizeof(body) - blen, "{\"Products\":[");
    for (int i = 0; i < n_pids; i++) {
        blen += (size_t)snprintf(body + blen, sizeof(body) - blen, "%s\"%s\"", i ? "," : "", pids[i]);
    }
    snprintf(body + blen, sizeof(body) - blen, "]}");

    char hyd_url[256];
    snprintf(hyd_url, sizeof(hyd_url),
        "https://catalog.gamepass.com/products?market=%s&language=%s&hydration=RemoteLowJade0",
        market, lang);

    OxcBuf hyd;
    if (!oxc_curl_request(hyd_url, body, "application/json; charset=utf-8", 2 * 1024 * 1024, 15L, &hyd, NULL)) {
        pthread_mutex_lock(&g_cat_mu);
        g_cat_status = 3;
        g_cat_worker_running = false;
        pthread_mutex_unlock(&g_cat_mu);
        return NULL;
    }

    const char *hstart = (const char *)hyd.data;
    const char *hend = hstart + hyd.len;

    OxcLiveTitle parsed[OXC_MAX_TITLES];
    memset(parsed, 0, sizeof(parsed));
    int count = 0;

    for (int i = 0; i < n_pids && count < OXC_MAX_TITLES; i++) {
        char needle[40];
        snprintf(needle, sizeof(needle), "\"%s\"", pids[i]);
        const char *pos = strstr(hstart, needle);
        if (!pos || pos >= hend) continue;
        const char *q = oxc_json_skip_ws(pos + strlen(needle), hend);
        if (q >= hend || *q != ':') continue;
        q = oxc_json_skip_ws(q + 1, hend);
        if (q >= hend || *q != '{') continue;
        const char *obj_end = oxc_json_match_brace(q, hend);
        if (!obj_end) continue;

        OxcLiveTitle *t = &parsed[count];
        snprintf(t->product_id, sizeof(t->product_id), "%s", pids[i]);
        if (!oxc_json_find_string_in_span(q, obj_end, "ProductTitle", t->name, sizeof(t->name)) || !t->name[0]) {
            continue;
        }
        oxc_json_find_string_in_span(q, obj_end, "PublisherName", t->publisher, sizeof(t->publisher));
        if (!oxc_json_find_string_in_span(q, obj_end, "XCloudTitleId", t->title_id, sizeof(t->title_id))) {
            snprintf(t->title_id, sizeof(t->title_id), "%s", pids[i]);
        }

        /* Prefer Image_Tile -> URL, fallback to Image_Poster -> URL */
        char raw_img[256] = "";
        const char *tile_key = strstr(q, "\"Image_Tile\"");
        if (tile_key && tile_key < obj_end) {
            const char *tb = strchr(tile_key, '{');
            if (tb && tb < obj_end) {
                const char *te = oxc_json_match_brace(tb, obj_end);
                if (te) oxc_json_find_string_in_span(tb, te, "URL", raw_img, sizeof(raw_img));
            }
        }
        if (!raw_img[0]) {
            const char *poster_key = strstr(q, "\"Image_Poster\"");
            if (poster_key && poster_key < obj_end) {
                const char *pb = strchr(poster_key, '{');
                if (pb && pb < obj_end) {
                    const char *pe = oxc_json_match_brace(pb, obj_end);
                    if (pe) oxc_json_find_string_in_span(pb, pe, "URL", raw_img, sizeof(raw_img));
                }
            }
        }
        if (strncmp(raw_img, "//", 2) == 0) {
            snprintf(t->image_url, sizeof(t->image_url), "https:%s?w=360&h=240&q=85&mode=crop", raw_img);
        } else if (strncmp(raw_img, "http", 4) == 0) {
            snprintf(t->image_url, sizeof(t->image_url), "%s?w=360&h=240&q=85&mode=crop", raw_img);
        }
        count++;
    }
    free(hyd.data);

    pthread_mutex_lock(&g_cat_mu);
    for (int i = 0; i < g_cat_count; i++) {
        free(g_cat_titles[i].cover_rgba);
        g_cat_titles[i].cover_rgba = NULL;
    }
    g_cat_count = count;
    g_cat_loaded_covers = 0;
    for (int i = 0; i < count; i++) {
        g_cat_titles[i] = parsed[i];
    }
    g_cat_status = count > 0 ? 2 : 3;
    pthread_mutex_unlock(&g_cat_mu);

    char cache_dir[512];
    if (!oxc_get_home_sub("XDG_CACHE_HOME", ".cache", "open-xcloud/covers", cache_dir, sizeof(cache_dir))) {
        snprintf(cache_dir, sizeof(cache_dir), "/tmp/open-xcloud-covers");
        oxc_mkdir_p(cache_dir);
    }

    /* Download and decode cover art images sequentially/cleanly; UI picks them up as each finishes */
    for (int i = 0; i < count; i++) {
        oxc_fetch_cover_for_slot(i, cache_dir);
    }

    pthread_mutex_lock(&g_cat_mu);
    g_cat_worker_running = false;
    pthread_mutex_unlock(&g_cat_mu);
    return NULL;
}

uint64_t oxc_catalog_start(const uint8_t *market, uint64_t market_len, const uint8_t *lang, uint64_t lang_len) {
    pthread_mutex_lock(&g_cat_mu);
    if (g_cat_worker_running) {
        pthread_mutex_unlock(&g_cat_mu);
        return 1u;
    }
    if (market && market_len > 0 && market_len < sizeof(g_cat_market)) {
        memcpy(g_cat_market, market, (size_t)market_len);
        g_cat_market[market_len] = '\0';
    }
    if (lang && lang_len > 0 && lang_len < sizeof(g_cat_lang)) {
        memcpy(g_cat_lang, lang, (size_t)lang_len);
        g_cat_lang[lang_len] = '\0';
    }
    g_cat_status = 1;
    g_cat_worker_running = true;
    pthread_mutex_unlock(&g_cat_mu);

    pthread_t th;
    if (pthread_create(&th, NULL, oxc_catalog_worker, NULL) == 0) {
        pthread_detach(th);
        return 1u;
    }
    pthread_mutex_lock(&g_cat_mu);
    g_cat_worker_running = false;
    g_cat_status = 3;
    pthread_mutex_unlock(&g_cat_mu);
    return 0u;
}

uint64_t oxc_catalog_status(void) {
    pthread_mutex_lock(&g_cat_mu);
    uint64_t st = (uint64_t)g_cat_status;
    pthread_mutex_unlock(&g_cat_mu);
    return st;
}

uint64_t oxc_catalog_count(void) {
    pthread_mutex_lock(&g_cat_mu);
    uint64_t n = (uint64_t)g_cat_count;
    pthread_mutex_unlock(&g_cat_mu);
    return n;
}

uint64_t oxc_catalog_covers_loaded(void) {
    pthread_mutex_lock(&g_cat_mu);
    uint64_t n = (uint64_t)g_cat_loaded_covers;
    pthread_mutex_unlock(&g_cat_mu);
    return n;
}

uint64_t oxc_catalog_get_field(uint64_t idx, uint64_t field, uint8_t *out, uint64_t cap) {
    pthread_mutex_lock(&g_cat_mu);
    if ((int)idx < 0 || (int)idx >= g_cat_count) {
        pthread_mutex_unlock(&g_cat_mu);
        return 0;
    }
    const char *src = "";
    switch (field) {
        case 0: src = g_cat_titles[idx].product_id; break;
        case 1: src = g_cat_titles[idx].title_id; break;
        case 2: src = g_cat_titles[idx].name; break;
        case 3: src = g_cat_titles[idx].publisher; break;
        case 4: src = g_cat_titles[idx].image_url; break;
        default: src = ""; break;
    }
    size_t n = strlen(src);
    if (n > cap) n = (size_t)cap;
    if (out && n > 0) memcpy(out, src, n);
    pthread_mutex_unlock(&g_cat_mu);
    return (uint64_t)n;
}

uint64_t oxc_catalog_take_cover(uint64_t idx, uint8_t *dst, uint64_t cap) {
    if (!dst || cap < OXC_COVER_SIZE) return 0;
    pthread_mutex_lock(&g_cat_mu);
    if ((int)idx < 0 || (int)idx >= g_cat_count || g_cat_titles[idx].cover_state != 1 || !g_cat_titles[idx].cover_rgba) {
        pthread_mutex_unlock(&g_cat_mu);
        return 0;
    }
    memcpy(dst, g_cat_titles[idx].cover_rgba, OXC_COVER_SIZE);
    free(g_cat_titles[idx].cover_rgba);
    g_cat_titles[idx].cover_rgba = NULL;
    g_cat_titles[idx].cover_state = 2;
    pthread_mutex_unlock(&g_cat_mu);
    return OXC_COVER_SIZE;
}

/* -------------------------------------------------------------------------
 * Microsoft Xbox Live OAuth2 Device-Code Auth (via system libcurl TLS)
 * ------------------------------------------------------------------------- */

static pthread_mutex_t g_auth_mu = PTHREAD_MUTEX_INITIALIZER;
/* 0=signed_out, 1=requesting_code, 2=showing_code, 3=signed_in, 4=error */
static int g_auth_status = 0;
static bool g_auth_cancel = false;
static bool g_auth_running = false;
static char g_auth_user_code[32] = "";
static char g_auth_verify_uri[160] = "https://www.microsoft.com/link";
static char g_auth_label[96] = "";
static char g_auth_error[160] = "";

static void *oxc_auth_worker(void *arg) {
    (void)arg;
    const char *form = "client_id=000000004C20A908&scope=service::user.auth.xboxlive.com::MBI_SSL&response_type=device_code";
    OxcBuf resp;
    if (!oxc_curl_request("https://login.live.com/oauth20_connect.srf",
                          form, "application/x-www-form-urlencoded",
                          64 * 1024, 15L, &resp, NULL)) {
        pthread_mutex_lock(&g_auth_mu);
        g_auth_status = 4;
        snprintf(g_auth_error, sizeof(g_auth_error), "Could not reach Microsoft sign-in service");
        g_auth_running = false;
        pthread_mutex_unlock(&g_auth_mu);
        return NULL;
    }

    char user_code[32] = "";
    char device_code[256] = "";
    char verify_uri[160] = "https://www.microsoft.com/link";
    const char *s = (const char *)resp.data;
    const char *e = s + resp.len;
    oxc_json_find_string_in_span(s, e, "user_code", user_code, sizeof(user_code));
    oxc_json_find_string_in_span(s, e, "device_code", device_code, sizeof(device_code));
    oxc_json_find_string_in_span(s, e, "verification_uri", verify_uri, sizeof(verify_uri));
    free(resp.data);

    if (!user_code[0] || !device_code[0]) {
        pthread_mutex_lock(&g_auth_mu);
        g_auth_status = 4;
        snprintf(g_auth_error, sizeof(g_auth_error), "Unexpected sign-in response from Microsoft");
        g_auth_running = false;
        pthread_mutex_unlock(&g_auth_mu);
        return NULL;
    }

    pthread_mutex_lock(&g_auth_mu);
    snprintf(g_auth_user_code, sizeof(g_auth_user_code), "%s", user_code);
    snprintf(g_auth_verify_uri, sizeof(g_auth_verify_uri), "%s", verify_uri);
    g_auth_status = 2;
    pthread_mutex_unlock(&g_auth_mu);

    char poll_body[512];
    snprintf(poll_body, sizeof(poll_body),
        "client_id=000000004C20A908&grant_type=urn:ietf:params:oauth:grant-type:device_code&device_code=%s",
        device_code);

    for (int attempt = 0; attempt < 90; attempt++) {
        for (int s_wait = 0; s_wait < 5; s_wait++) {
            pthread_mutex_lock(&g_auth_mu);
            bool stop = g_auth_cancel;
            pthread_mutex_unlock(&g_auth_mu);
            if (stop) {
                pthread_mutex_lock(&g_auth_mu);
                g_auth_status = 0;
                g_auth_running = false;
                pthread_mutex_unlock(&g_auth_mu);
                return NULL;
            }
            sleep(1);
        }

        OxcBuf tok;
        long code = 0;
        if (oxc_curl_request("https://login.live.com/oauth20_token.srf",
                             poll_body, "application/x-www-form-urlencoded",
                             64 * 1024, 15L, &tok, &code)) {
            char access_token[64] = "";
            bool has_tok = oxc_json_find_string_in_span((const char *)tok.data,
                                                        (const char *)tok.data + tok.len,
                                                        "access_token", access_token, sizeof(access_token));
            if (has_tok && access_token[0]) {
                char cfg[512], path[560];
                if (oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", cfg, sizeof(cfg))) {
                    snprintf(path, sizeof(path), "%s/account.json", cfg);
                    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
                    if (fd >= 0) {
                        ssize_t ignored = write(fd, tok.data, tok.len);
                        (void)ignored;
                        close(fd);
                    }
                }
                free(tok.data);
                pthread_mutex_lock(&g_auth_mu);
                snprintf(g_auth_label, sizeof(g_auth_label), "Xbox Account Connected");
                g_auth_status = 3;
                g_auth_running = false;
                pthread_mutex_unlock(&g_auth_mu);
                return NULL;
            }
            free(tok.data);
        }
    }

    pthread_mutex_lock(&g_auth_mu);
    g_auth_status = 4;
    snprintf(g_auth_error, sizeof(g_auth_error), "Sign-in code expired — try again");
    g_auth_running = false;
    pthread_mutex_unlock(&g_auth_mu);
    return NULL;
}

uint64_t oxc_auth_init_saved(void) {
    char cfg[512], path[560];
    if (!oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", cfg, sizeof(cfg))) return 0;
    snprintf(path, sizeof(path), "%s/account.json", cfg);
    if (access(path, R_OK) == 0) {
        pthread_mutex_lock(&g_auth_mu);
        snprintf(g_auth_label, sizeof(g_auth_label), "Xbox Account Connected");
        g_auth_status = 3;
        pthread_mutex_unlock(&g_auth_mu);
        return 1u;
    }
    return 0u;
}

uint64_t oxc_auth_start(void) {
    pthread_mutex_lock(&g_auth_mu);
    if (g_auth_running) {
        pthread_mutex_unlock(&g_auth_mu);
        return 1u;
    }
    g_auth_cancel = false;
    g_auth_running = true;
    g_auth_status = 1;
    g_auth_user_code[0] = '\0';
    g_auth_error[0] = '\0';
    pthread_mutex_unlock(&g_auth_mu);

    pthread_t th;
    if (pthread_create(&th, NULL, oxc_auth_worker, NULL) == 0) {
        pthread_detach(th);
        return 1u;
    }
    pthread_mutex_lock(&g_auth_mu);
    g_auth_running = false;
    g_auth_status = 4;
    pthread_mutex_unlock(&g_auth_mu);
    return 0u;
}

uint64_t oxc_auth_cancel(void) {
    pthread_mutex_lock(&g_auth_mu);
    g_auth_cancel = true;
    if (!g_auth_running && g_auth_status != 3) g_auth_status = 0;
    pthread_mutex_unlock(&g_auth_mu);
    return 1u;
}

uint64_t oxc_auth_sign_out(void) {
    char cfg[512], path[560];
    if (oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", cfg, sizeof(cfg))) {
        snprintf(path, sizeof(path), "%s/account.json", cfg);
        unlink(path);
    }
    pthread_mutex_lock(&g_auth_mu);
    g_auth_cancel = true;
    g_auth_status = 0;
    g_auth_label[0] = '\0';
    g_auth_user_code[0] = '\0';
    pthread_mutex_unlock(&g_auth_mu);
    return 1u;
}

uint64_t oxc_auth_status(void) {
    pthread_mutex_lock(&g_auth_mu);
    uint64_t st = (uint64_t)g_auth_status;
    pthread_mutex_unlock(&g_auth_mu);
    return st;
}

uint64_t oxc_auth_get_field(uint64_t field, uint8_t *out, uint64_t cap) {
    pthread_mutex_lock(&g_auth_mu);
    const char *src = "";
    switch (field) {
        case 0: src = g_auth_user_code; break;
        case 1: src = g_auth_verify_uri; break;
        case 2: src = g_auth_label; break;
        case 3: src = g_auth_error; break;
        default: src = ""; break;
    }
    size_t n = strlen(src);
    if (n > cap) n = (size_t)cap;
    if (out && n > 0) memcpy(out, src, n);
    pthread_mutex_unlock(&g_auth_mu);
    return (uint64_t)n;
}

/* -------------------------------------------------------------------------
 * Manual GitHub Releases Update Check (never auto-downloads)
 * ------------------------------------------------------------------------- */

static pthread_mutex_t g_upd_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_upd_status = 0; /* 0=idle, 1=checking, 2=done, 3=error */
static bool g_upd_beta = true;
static char g_upd_tag[64] = "";
static char g_upd_url[256] = "https://github.com/DarkevilPT/open-xCloud/releases";

static void *oxc_update_worker(void *arg) {
    (void)arg;
    pthread_mutex_lock(&g_upd_mu);
    bool want_beta = g_upd_beta;
    pthread_mutex_unlock(&g_upd_mu);

    const char *url = want_beta
        ? "https://api.github.com/repos/DarkevilPT/open-xCloud/releases?per_page=10"
        : "https://api.github.com/repos/DarkevilPT/open-xCloud/releases/latest";

    OxcBuf resp;
    if (!oxc_curl_request(url, NULL, NULL, 256 * 1024, 12L, &resp, NULL)) {
        pthread_mutex_lock(&g_upd_mu);
        g_upd_status = 3;
        pthread_mutex_unlock(&g_upd_mu);
        return NULL;
    }

    char tag[64] = "";
    char html_url[256] = "https://github.com/DarkevilPT/open-xCloud/releases";
    const char *s = (const char *)resp.data;
    const char *e = s + resp.len;
    oxc_json_find_string_in_span(s, e, "tag_name", tag, sizeof(tag));
    oxc_json_find_string_in_span(s, e, "html_url", html_url, sizeof(html_url));
    free(resp.data);

    pthread_mutex_lock(&g_upd_mu);
    if (tag[0]) {
        snprintf(g_upd_tag, sizeof(g_upd_tag), "%s", tag);
        snprintf(g_upd_url, sizeof(g_upd_url), "%s", html_url);
        g_upd_status = 2;
    } else {
        g_upd_status = 3;
    }
    pthread_mutex_unlock(&g_upd_mu);
    return NULL;
}

uint64_t oxc_update_check(uint64_t beta) {
    pthread_mutex_lock(&g_upd_mu);
    if (g_upd_status == 1) {
        pthread_mutex_unlock(&g_upd_mu);
        return 1u;
    }
    g_upd_beta = (beta != 0u);
    g_upd_status = 1;
    pthread_mutex_unlock(&g_upd_mu);

    pthread_t th;
    if (pthread_create(&th, NULL, oxc_update_worker, NULL) == 0) {
        pthread_detach(th);
        return 1u;
    }
    pthread_mutex_lock(&g_upd_mu);
    g_upd_status = 3;
    pthread_mutex_unlock(&g_upd_mu);
    return 0u;
}

uint64_t oxc_update_status(void) {
    pthread_mutex_lock(&g_upd_mu);
    uint64_t st = (uint64_t)g_upd_status;
    pthread_mutex_unlock(&g_upd_mu);
    return st;
}

uint64_t oxc_update_get_field(uint64_t field, uint8_t *out, uint64_t cap) {
    pthread_mutex_lock(&g_upd_mu);
    const char *src = (field == 0) ? g_upd_tag : g_upd_url;
    size_t n = strlen(src);
    if (n > cap) n = (size_t)cap;
    if (out && n > 0) memcpy(out, src, n);
    pthread_mutex_unlock(&g_upd_mu);
    return (uint64_t)n;
}
