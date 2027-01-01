#define _GNU_SOURCE
#include "open_xcloud_internal.h"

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
#include <execinfo.h>
#include <signal.h>
#include <stdarg.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>

#include <curl/curl.h>
#include <png.h>
#include <jpeglib.h>

#if __has_include(<wayland-client.h>)
#define OXC_HAS_WAYLAND 1
#include <wayland-client.h>
#elif __has_include(<wayland-client-core.h>)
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
 * Pointer / Touch Bridge for Linux On-Screen Long Press
 *
 * Bridges Linux X11/Wayland right-click long-press events (Button 3 / BTN_RIGHT,
 * emitted by Android X11/Wayland containers such as DroidDeck on touch hold)
 * and native Wayland wl_touch events into Blood UI's pointer path while
 * streaming so on-screen ABXY and trigger holds always stay active.
 * ------------------------------------------------------------------------- */

static pthread_mutex_t g_ptr_mu = PTHREAD_MUTEX_INITIALIZER;
static bool g_ptr_right_down = false;
static uint64_t g_ptr_right_down_ms = 0u;
static uint64_t g_ptr_right_pulse_ms = 0u;
static uint64_t g_ptr_left_down_ms = 0u;

static uint64_t oxc_mono_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000u + (uint64_t)(ts.tv_nsec / 1000000L);
}

static void oxc_note_left_press(void) {
    uint64_t now = oxc_mono_ms();
    pthread_mutex_lock(&g_ptr_mu);
    g_ptr_left_down_ms = now;
    g_ptr_right_pulse_ms = 0u;
    pthread_mutex_unlock(&g_ptr_mu);
}

static void oxc_note_right_press(void) {
    uint64_t now = oxc_mono_ms();
    pthread_mutex_lock(&g_ptr_mu);
    g_ptr_right_down = true;
    g_ptr_right_down_ms = now;
    g_ptr_right_pulse_ms = 0u;
    pthread_mutex_unlock(&g_ptr_mu);
}

static bool oxc_is_right_down(void) {
    pthread_mutex_lock(&g_ptr_mu);
    bool down = g_ptr_right_down;
    pthread_mutex_unlock(&g_ptr_mu);
    return down;
}

static void oxc_note_right_release(void) {
    uint64_t now = oxc_mono_ms();
    pthread_mutex_lock(&g_ptr_mu);
    uint64_t elapsed = (now >= g_ptr_right_down_ms) ? (now - g_ptr_right_down_ms) : 0u;
    g_ptr_right_down = false;
    g_ptr_right_pulse_ms = (elapsed <= 180u) ? now : 0u;
    pthread_mutex_unlock(&g_ptr_mu);
}

uint64_t oxc_stream_consume_hold_latch(void) {
    uint64_t now = oxc_mono_ms();
    uint64_t latched = 0u;
    pthread_mutex_lock(&g_ptr_mu);
    if (g_ptr_right_pulse_ms > 0u
        && g_ptr_right_pulse_ms >= g_ptr_left_down_ms
        && now >= g_ptr_right_pulse_ms
        && (now - g_ptr_right_pulse_ms) <= 500u) {
        latched = 1u;
    }
    g_ptr_right_pulse_ms = 0u;
    pthread_mutex_unlock(&g_ptr_mu);
    return latched;
}

/* -------------------------------------------------------------------------
 * Native Window Controls (Wayland xdg_toplevel + X11 EWMH / ICCCM)
 * ------------------------------------------------------------------------- */

static pthread_mutex_t g_win_mu = PTHREAD_MUTEX_INITIALIZER;
static bool g_win_maximized = false;

#if OXC_HAS_WAYLAND
static struct wl_display *g_wl_dpy = NULL;
static struct wl_proxy *g_wl_toplevel = NULL;

#define OXC_XDG_TOPLEVEL_SET_MAXIMIZED   9u
#define OXC_XDG_TOPLEVEL_UNSET_MAXIMIZED 10u
#define OXC_XDG_TOPLEVEL_SET_MINIMIZED   13u

#ifdef WL_POINTER_BUTTON_STATE_PRESSED
static struct wl_proxy *g_wl_ptr_proxy = NULL;
static const struct wl_pointer_listener *g_wl_ptr_real_impl = NULL;
static struct wl_pointer_listener g_wl_ptr_wrapped_impl;
static void *g_wl_ptr_data = NULL;

static const struct wl_seat_listener *g_wl_seat_real_impl = NULL;
static struct wl_seat_listener g_wl_seat_wrapped_impl;
static struct wl_touch *g_wl_touch = NULL;
static int32_t g_wl_touch_active_id = -1;

static int oxc_wl_real_add_listener(struct wl_proxy *proxy, void (**implementation)(void), void *data) {
    typedef int (*fn_t)(struct wl_proxy *, void (**)(void), void *);
    static fn_t real_fn = NULL;
    if (!real_fn) real_fn = (fn_t)dlsym(RTLD_NEXT, "wl_proxy_add_listener");
    if (!real_fn) return -1;
    return real_fn(proxy, implementation, data);
}

static void oxc_wl_ptr_button(
    void *data, struct wl_pointer *pointer, uint32_t serial,
    uint32_t time, uint32_t button, uint32_t state
) {
    const struct wl_pointer_listener *real = g_wl_ptr_real_impl;
    if (!real || !real->button) return;
    if (button == 0x111u) {
        if (state == WL_POINTER_BUTTON_STATE_PRESSED && oxc_stream_is_active()) {
            oxc_note_right_press();
            real->button(data, pointer, serial, time, 0x110u, state);
            return;
        }
        if (state == WL_POINTER_BUTTON_STATE_RELEASED && oxc_is_right_down()) {
            oxc_note_right_release();
            real->button(data, pointer, serial, time, 0x110u, state);
            return;
        }
    } else if (button == 0x110u && state == WL_POINTER_BUTTON_STATE_PRESSED) {
        oxc_note_left_press();
    }
    real->button(data, pointer, serial, time, button, state);
}

static void oxc_wl_touch_down(
    void *data, struct wl_touch *touch, uint32_t serial, uint32_t time,
    struct wl_surface *surface, int32_t id, wl_fixed_t x, wl_fixed_t y
) {
    (void)data; (void)touch;
    if (!surface || g_wl_touch_active_id >= 0) return;
    const struct wl_pointer_listener *real = g_wl_ptr_real_impl;
    void *pdata = g_wl_ptr_data;
    struct wl_pointer *ptr = (struct wl_pointer *)g_wl_ptr_proxy;
    if (!real || !real->motion || !real->button || !pdata) return;
    g_wl_touch_active_id = id;
    oxc_note_left_press();
    real->motion(pdata, ptr, time, x, y);
    real->button(pdata, ptr, serial, time, 0x110u, WL_POINTER_BUTTON_STATE_PRESSED);
}

static void oxc_wl_touch_up(
    void *data, struct wl_touch *touch, uint32_t serial, uint32_t time, int32_t id
) {
    (void)data; (void)touch;
    if (id != g_wl_touch_active_id) return;
    g_wl_touch_active_id = -1;
    const struct wl_pointer_listener *real = g_wl_ptr_real_impl;
    void *pdata = g_wl_ptr_data;
    struct wl_pointer *ptr = (struct wl_pointer *)g_wl_ptr_proxy;
    if (!real || !real->button || !pdata) return;
    real->button(pdata, ptr, serial, time, 0x110u, WL_POINTER_BUTTON_STATE_RELEASED);
}

static void oxc_wl_touch_motion(
    void *data, struct wl_touch *touch, uint32_t time, int32_t id, wl_fixed_t x, wl_fixed_t y
) {
    (void)data; (void)touch;
    if (id != g_wl_touch_active_id) return;
    const struct wl_pointer_listener *real = g_wl_ptr_real_impl;
    void *pdata = g_wl_ptr_data;
    struct wl_pointer *ptr = (struct wl_pointer *)g_wl_ptr_proxy;
    if (!real || !real->motion || !pdata) return;
    real->motion(pdata, ptr, time, x, y);
}

static void oxc_wl_touch_frame(void *data, struct wl_touch *touch) { (void)data; (void)touch; }

static void oxc_wl_touch_cancel(void *data, struct wl_touch *touch) {
    (void)data; (void)touch;
    if (g_wl_touch_active_id < 0) return;
    g_wl_touch_active_id = -1;
    const struct wl_pointer_listener *real = g_wl_ptr_real_impl;
    void *pdata = g_wl_ptr_data;
    struct wl_pointer *ptr = (struct wl_pointer *)g_wl_ptr_proxy;
    if (!real || !real->button || !pdata) return;
    real->button(pdata, ptr, 0u, 0u, 0x110u, WL_POINTER_BUTTON_STATE_RELEASED);
}

#ifdef WL_TOUCH_SHAPE_SINCE_VERSION
static void oxc_wl_touch_shape(void *data, struct wl_touch *touch, int32_t id, wl_fixed_t major, wl_fixed_t minor) {
    (void)data; (void)touch; (void)id; (void)major; (void)minor;
}
#endif

#ifdef WL_TOUCH_ORIENTATION_SINCE_VERSION
static void oxc_wl_touch_orientation(void *data, struct wl_touch *touch, int32_t id, wl_fixed_t orientation) {
    (void)data; (void)touch; (void)id; (void)orientation;
}
#endif

static const struct wl_touch_listener g_wl_touch_l = {
    .down = oxc_wl_touch_down,
    .up = oxc_wl_touch_up,
    .motion = oxc_wl_touch_motion,
    .frame = oxc_wl_touch_frame,
    .cancel = oxc_wl_touch_cancel,
#ifdef WL_TOUCH_SHAPE_SINCE_VERSION
    .shape = oxc_wl_touch_shape,
#endif
#ifdef WL_TOUCH_ORIENTATION_SINCE_VERSION
    .orientation = oxc_wl_touch_orientation,
#endif
};

static void oxc_wl_seat_caps(void *data, struct wl_seat *seat, uint32_t caps) {
    const struct wl_seat_listener *real = g_wl_seat_real_impl;
    if (real && real->capabilities) {
        real->capabilities(data, seat, caps);
    }
    if ((caps & WL_SEAT_CAPABILITY_TOUCH) != 0u) {
        if (!g_wl_touch) {
            g_wl_touch = wl_seat_get_touch(seat);
            if (g_wl_touch) {
                oxc_wl_real_add_listener((struct wl_proxy *)g_wl_touch, (void (**)(void))&g_wl_touch_l, data);
            }
        }
    } else if (g_wl_touch) {
        wl_touch_destroy(g_wl_touch);
        g_wl_touch = NULL;
        g_wl_touch_active_id = -1;
    }
}
#endif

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
#ifdef WL_POINTER_BUTTON_STATE_PRESSED
        if (g_wl_touch) {
            wl_touch_destroy(g_wl_touch);
            g_wl_touch = NULL;
        }
        g_wl_touch_active_id = -1;
        g_wl_ptr_proxy = NULL;
        g_wl_ptr_real_impl = NULL;
        g_wl_ptr_data = NULL;
        g_wl_seat_real_impl = NULL;
#endif
    }
    pthread_mutex_unlock(&g_win_mu);
    if (real_fn) real_fn(display);
}

int wl_proxy_add_listener(struct wl_proxy *proxy, void (**implementation)(void), void *data) {
    typedef int (*fn_t)(struct wl_proxy *, void (**)(void), void *);
    static fn_t real_fn = NULL;
    if (!real_fn) real_fn = (fn_t)dlsym(RTLD_NEXT, "wl_proxy_add_listener");
    if (!real_fn) return -1;
    if (proxy && implementation) {
        const char *cls = wl_proxy_get_class(proxy);
        if (cls && strcmp(cls, "xdg_toplevel") == 0) {
            pthread_mutex_lock(&g_win_mu);
            g_wl_toplevel = proxy;
            pthread_mutex_unlock(&g_win_mu);
        }
#ifdef WL_POINTER_BUTTON_STATE_PRESSED
        else if (cls && strcmp(cls, "wl_pointer") == 0) {
            g_wl_ptr_proxy = proxy;
            g_wl_ptr_real_impl = (const struct wl_pointer_listener *)implementation;
            g_wl_ptr_data = data;
            g_wl_ptr_wrapped_impl = *g_wl_ptr_real_impl;
            g_wl_ptr_wrapped_impl.button = oxc_wl_ptr_button;
            return real_fn(proxy, (void (**)(void))&g_wl_ptr_wrapped_impl, data);
        } else if (cls && strcmp(cls, "wl_seat") == 0) {
            g_wl_seat_real_impl = (const struct wl_seat_listener *)implementation;
            g_wl_seat_wrapped_impl = *g_wl_seat_real_impl;
            g_wl_seat_wrapped_impl.capabilities = oxc_wl_seat_caps;
            return real_fn(proxy, (void (**)(void))&g_wl_seat_wrapped_impl, data);
        }
#endif
    }
    return real_fn(proxy, implementation, data);
}
#endif

#if OXC_HAS_XCB
xcb_generic_event_t *xcb_poll_for_event(xcb_connection_t *c) {
    typedef xcb_generic_event_t *(*fn_t)(xcb_connection_t *);
    static fn_t real_fn = NULL;
    if (!real_fn) real_fn = (fn_t)dlsym(RTLD_NEXT, "xcb_poll_for_event");
    if (!real_fn) return NULL;
    xcb_generic_event_t *ev = real_fn(c);
    if (!ev) return NULL;
    uint8_t type = ev->response_type & 0x7Fu;
    if (type == XCB_BUTTON_PRESS || type == XCB_BUTTON_RELEASE) {
        xcb_button_press_event_t *bp = (xcb_button_press_event_t *)ev;
        if (bp->detail == 3) {
            if (type == XCB_BUTTON_PRESS && oxc_stream_is_active()) {
                oxc_note_right_press();
                bp->detail = 1;
            } else if (type == XCB_BUTTON_RELEASE && oxc_is_right_down()) {
                oxc_note_right_release();
                bp->detail = 1;
            }
        } else if (bp->detail == 1 && type == XCB_BUTTON_PRESS) {
            oxc_note_left_press();
        }
    }
    return ev;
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
            ev.data.data32[0] = 3u;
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
            ev.data.data32[0] = 2u;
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

void oxc_mkdir_p(const char *path) {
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

bool oxc_get_home_sub(const char *env_xdg, const char *fallback_rel, const char *leaf, char *out, size_t cap) {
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
 * Image Decoding (PNG + JPEG) + Center-Crop Bilinear Resampler + Circle Mask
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

static void oxc_apply_circle_mask_rgba(uint8_t *rgba, uint32_t w, uint32_t h) {
    float cx = (float)w * 0.5f;
    float cy = (float)h * 0.5f;
    float r = ((float)(w < h ? w : h) * 0.5f) - 1.0f;
    for (uint32_t y = 0; y < h; y++) {
        float dy = ((float)y + 0.5f) - cy;
        for (uint32_t x = 0; x < w; x++) {
            float dx = ((float)x + 0.5f) - cx;
            float dist = sqrtf(dx * dx + dy * dy);
            uint8_t *px = rgba + ((size_t)y * w + x) * 4u;
            if (dist >= r + 1.0f) {
                px[0] = px[1] = px[2] = px[3] = 0;
            } else if (dist > r - 0.5f) {
                float cov = (r + 1.0f - dist) / 1.5f;
                if (cov < 0.0f) cov = 0.0f;
                if (cov > 1.0f) cov = 1.0f;
                px[3] = (uint8_t)((float)px[3] * cov + 0.5f);
            }
        }
    }
}

uint8_t *oxc_read_entire_file(const char *path, size_t *out_len) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) { fclose(f); return NULL; }
    long sz = ftell(f);
    if (sz <= 0 || sz > 16 * 1024 * 1024) { fclose(f); return NULL; }
    rewind(f);
    uint8_t *buf = (uint8_t *)malloc((size_t)sz + 1u);
    if (!buf) { fclose(f); return NULL; }
    size_t got = fread(buf, 1, (size_t)sz, f);
    fclose(f);
    if (got != (size_t)sz) { free(buf); return NULL; }
    buf[got] = '\0';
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
 * libcurl HTTP Client (system TLS / OpenSSL)
 * ------------------------------------------------------------------------- */

static pthread_once_t g_curl_once = PTHREAD_ONCE_INIT;
static void oxc_curl_init_once(void) {
    curl_global_init(CURL_GLOBAL_DEFAULT);
}

static size_t oxc_curl_write_cb(void *ptr, size_t size, size_t nmemb, void *userdata) {
    OxcBuf *b = (OxcBuf *)userdata;
    size_t add = size * nmemb;
    if (add == 0) return 0;
    if (b->len + add > b->max_bytes) return 0;
    if (b->len + add + 1 > b->cap) {
        size_t ncap = b->cap ? b->cap * 2 : 8192;
        while (ncap < b->len + add + 1) ncap *= 2;
        if (ncap > b->max_bytes + 1) ncap = b->max_bytes + 1;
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

bool oxc_curl_request_ex(
    const char *url,
    const char *method,
    const char *post_body,
    const char *content_type,
    const char *const *extra_headers,
    size_t max_bytes,
    long timeout_sec,
    bool keep_error_body,
    OxcBuf *out,
    long *http_code
) {
    pthread_once(&g_curl_once, oxc_curl_init_once);
    memset(out, 0, sizeof(*out));
    out->max_bytes = max_bytes;
    if (http_code) *http_code = 0;

    CURL *curl = curl_easy_init();
    if (!curl) return false;

    struct curl_slist *hdrs = NULL;
    hdrs = curl_slist_append(hdrs, "User-Agent: open-xCloud/0.15.12 (Linux)");
    if (content_type) {
        char ct[160];
        snprintf(ct, sizeof(ct), "Content-Type: %s", content_type);
        hdrs = curl_slist_append(hdrs, ct);
    }
    if (extra_headers) {
        for (int i = 0; extra_headers[i]; i++) {
            hdrs = curl_slist_append(hdrs, extra_headers[i]);
        }
    }

    curl_easy_setopt(curl, CURLOPT_URL, url);
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, hdrs);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, oxc_curl_write_cb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, out);
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 1L);
    curl_easy_setopt(curl, CURLOPT_MAXREDIRS, 5L);
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, timeout_sec);
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, 10L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYPEER, 1L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYHOST, 2L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);

    if (method && strcmp(method, "DELETE") == 0) {
        curl_easy_setopt(curl, CURLOPT_CUSTOMREQUEST, "DELETE");
    } else if (post_body || (method && strcmp(method, "POST") == 0)) {
        const char *body = post_body ? post_body : "";
        curl_easy_setopt(curl, CURLOPT_POST, 1L);
        curl_easy_setopt(curl, CURLOPT_POSTFIELDS, body);
        curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, (long)strlen(body));
    }

    CURLcode res = curl_easy_perform(curl);
    long code = 0;
    curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &code);
    if (http_code) *http_code = code;

    curl_slist_free_all(hdrs);
    curl_easy_cleanup(curl);

    if (res != CURLE_OK) {
        free(out->data);
        out->data = NULL;
        out->len = 0;
        return false;
    }
    if (code < 200 || code >= 300) {
        if (!keep_error_body) {
            free(out->data);
            out->data = NULL;
            out->len = 0;
        }
        return false;
    }
    if (!out->data) {
        out->data = (uint8_t *)calloc(1, 1);
        out->len = 0;
        out->cap = 1;
    }
    return true;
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
    return oxc_curl_request_ex(url, post_body ? "POST" : "GET", post_body, content_type,
                               NULL, max_bytes, timeout_sec, false, out, http_code);
}

/* -------------------------------------------------------------------------
 * Minimal Safe JSON Helpers
 * ------------------------------------------------------------------------- */

const char *oxc_json_skip_ws(const char *p, const char *end) {
    while (p < end && (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n')) p++;
    return p;
}

const char *oxc_json_parse_string(const char *p, const char *end, char *out, size_t cap) {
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

static const char *oxc_json_find_value_in_span(const char *start, const char *end, const char *key) {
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
            p = oxc_json_skip_ws(ke + 1, end);
            if (match && p < end && *p == ':') return oxc_json_skip_ws(p + 1, end);
            p = ke + 1;
        } else {
            p++;
        }
    }
    return NULL;
}

bool oxc_json_find_string_in_span(const char *start, const char *end, const char *key, char *out, size_t cap) {
    const char *v = oxc_json_find_value_in_span(start, end, key);
    if (!v || v >= end || *v != '"') return false;
    return oxc_json_parse_string(v, end, out, cap) != NULL;
}

bool oxc_json_find_bool_in_span(const char *start, const char *end, const char *key, bool *out_val) {
    const char *v = oxc_json_find_value_in_span(start, end, key);
    if (!v || v >= end) return false;
    if (end - v >= 4 && memcmp(v, "true", 4) == 0) {
        if (out_val) *out_val = true;
        return true;
    }
    if (end - v >= 5 && memcmp(v, "false", 5) == 0) {
        if (out_val) *out_val = false;
        return true;
    }
    return false;
}

bool oxc_json_find_int64_in_span(const char *start, const char *end, const char *key, int64_t *out_val) {
    const char *v = oxc_json_find_value_in_span(start, end, key);
    if (!v || v >= end) return false;
    if (*v != '-' && !isdigit((unsigned char)*v)) return false;
    char *ep = NULL;
    long long n = strtoll(v, &ep, 10);
    if (ep == v) return false;
    if (out_val) *out_val = (int64_t)n;
    return true;
}

const char *oxc_json_match_brace(const char *open_brace, const char *end) {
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

const char *oxc_json_match_bracket(const char *open_bracket, const char *end) {
    if (open_bracket >= end || *open_bracket != '[') return NULL;
    int depth = 0;
    bool in_str = false;
    for (const char *p = open_bracket; p < end; p++) {
        if (in_str) {
            if (*p == '\\' && p + 1 < end) p++;
            else if (*p == '"') in_str = false;
        } else {
            if (*p == '"') in_str = true;
            else if (*p == '[') depth++;
            else if (*p == ']') {
                depth--;
                if (depth == 0) return p + 1;
            }
        }
    }
    return NULL;
}

void oxc_json_escape(const char *in, char *out, size_t cap) {
    if (!out || cap == 0) return;
    size_t o = 0;
    for (size_t i = 0; in && in[i] && o + 2 < cap; i++) {
        unsigned char c = (unsigned char)in[i];
        if (c == '"' || c == '\\') {
            if (o + 2 >= cap) break;
            out[o++] = '\\';
            out[o++] = (char)c;
        } else if (c == '\n') {
            if (o + 2 >= cap) break;
            out[o++] = '\\';
            out[o++] = 'n';
        } else if (c == '\r') {
            if (o + 2 >= cap) break;
            out[o++] = '\\';
            out[o++] = 'r';
        } else if (c == '\t') {
            if (o + 2 >= cap) break;
            out[o++] = '\\';
            out[o++] = 't';
        } else if (c >= 0x20) {
            out[o++] = (char)c;
        }
    }
    out[o] = '\0';
}

void oxc_url_encode(const char *in, char *out, size_t cap) {
    static const char hex[] = "0123456789ABCDEF";
    if (!out || cap == 0) return;
    size_t o = 0;
    for (size_t i = 0; in && in[i] && o + 1 < cap; i++) {
        unsigned char c = (unsigned char)in[i];
        if (isalnum(c) || c == '-' || c == '_' || c == '.' || c == '~') out[o++] = (char)c;
        else {
            if (o + 3 >= cap) break;
            out[o++] = '%';
            out[o++] = hex[c >> 4];
            out[o++] = hex[c & 0x0F];
        }
    }
    out[o] = '\0';
}

static bool oxc_str_eq_ci(const char *a, const char *b) {
    while (*a && *b) {
        if (tolower((unsigned char)*a) != tolower((unsigned char)*b)) return false;
        a++;
        b++;
    }
    return *a == '\0' && *b == '\0';
}

static bool oxc_str_contains_ci(const char *haystack, const char *needle) {
    if (!needle[0]) return true;
    size_t nl = strlen(needle);
    for (const char *p = haystack; *p; p++) {
        size_t i = 0;
        while (i < nl && p[i] && tolower((unsigned char)p[i]) == tolower((unsigned char)needle[i])) i++;
        if (i == nl) return true;
    }
    return false;
}

static void oxc_sanitize_id(const char *id, char *out, size_t cap) {
    size_t o = 0;
    for (size_t i = 0; id[i] && o + 1 < cap; i++) {
        char c = id[i];
        if (isalnum((unsigned char)c) || c == '-' || c == '_') out[o++] = c;
    }
    out[o] = '\0';
}

/* -------------------------------------------------------------------------
 * Local Entitlement Persistence (matching Android EntitlementStore)
 * ------------------------------------------------------------------------- */

#define OXC_MAX_ENT_KEYS 256
static pthread_mutex_t g_ent_mu = PTHREAD_MUTEX_INITIALIZER;
static char g_ent_owned[OXC_MAX_ENT_KEYS][64];
static int g_ent_owned_n = 0;
static char g_ent_blocked[OXC_MAX_ENT_KEYS][64];
static int g_ent_blocked_n = 0;
static bool g_ent_loaded = false;

static void oxc_ent_load_locked(void) {
    if (g_ent_loaded) return;
    g_ent_loaded = true;
    char cfg[512], path[560];
    if (!oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", cfg, sizeof(cfg))) return;
    snprintf(path, sizeof(path), "%s/entitlements.conf", cfg);
    FILE *f = fopen(path, "r");
    if (!f) return;
    char line[128];
    while (fgets(line, sizeof(line), f)) {
        size_t l = strlen(line);
        while (l > 0 && (line[l - 1] == '\n' || line[l - 1] == '\r')) line[--l] = '\0';
        if (strncmp(line, "owned=", 6) == 0 && g_ent_owned_n < OXC_MAX_ENT_KEYS) snprintf(g_ent_owned[g_ent_owned_n++], 64, "%s", line + 6);
        else if (strncmp(line, "blocked=", 8) == 0 && g_ent_blocked_n < OXC_MAX_ENT_KEYS) snprintf(g_ent_blocked[g_ent_blocked_n++], 64, "%s", line + 8);
    }
    fclose(f);
}

static void oxc_ent_save_locked(void) {
    char cfg[512], path[560];
    if (!oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", cfg, sizeof(cfg))) return;
    snprintf(path, sizeof(path), "%s/entitlements.conf", cfg);
    FILE *f = fopen(path, "w");
    if (!f) return;
    for (int i = 0; i < g_ent_owned_n; i++) fprintf(f, "owned=%s\n", g_ent_owned[i]);
    for (int i = 0; i < g_ent_blocked_n; i++) fprintf(f, "blocked=%s\n", g_ent_blocked[i]);
    fclose(f);
}

static void oxc_ent_add_key(char list[][64], int *count, const char *key) {
    if (!key || !key[0]) return;
    for (int i = 0; i < *count; i++) {
        if (oxc_str_eq_ci(list[i], key)) return;
    }
    if (*count < OXC_MAX_ENT_KEYS) {
        snprintf(list[(*count)++], 64, "%s", key);
    }
}

static void oxc_ent_rem_key(char list[][64], int *count, const char *key) {
    if (!key || !key[0]) return;
    for (int i = 0; i < *count; i++) {
        if (oxc_str_eq_ci(list[i], key)) {
            list[i][0] = '\0';
            if (i != *count - 1) memcpy(list[i], list[*count - 1], 64);
            (*count)--;
            return;
        }
    }
}

void oxc_entitlement_record(const char *product_id, const char *title_id, bool owned) {
    pthread_mutex_lock(&g_ent_mu);
    oxc_ent_load_locked();
    if (owned) {
        oxc_ent_add_key(g_ent_owned, &g_ent_owned_n, product_id);
        oxc_ent_add_key(g_ent_owned, &g_ent_owned_n, title_id);
        oxc_ent_rem_key(g_ent_blocked, &g_ent_blocked_n, product_id);
        oxc_ent_rem_key(g_ent_blocked, &g_ent_blocked_n, title_id);
    } else {
        oxc_ent_add_key(g_ent_blocked, &g_ent_blocked_n, product_id);
        oxc_ent_add_key(g_ent_blocked, &g_ent_blocked_n, title_id);
        oxc_ent_rem_key(g_ent_owned, &g_ent_owned_n, product_id);
        oxc_ent_rem_key(g_ent_owned, &g_ent_owned_n, title_id);
    }
    oxc_ent_save_locked();
    pthread_mutex_unlock(&g_ent_mu);
}

static int oxc_entitlement_check(const char *product_id, const char *title_id) {
    pthread_mutex_lock(&g_ent_mu);
    oxc_ent_load_locked();
    for (int i = 0; i < g_ent_blocked_n; i++) {
        if ((product_id[0] && oxc_str_eq_ci(g_ent_blocked[i], product_id)) ||
            (title_id[0] && oxc_str_eq_ci(g_ent_blocked[i], title_id))) {
            pthread_mutex_unlock(&g_ent_mu);
            return 0;
        }
    }
    for (int i = 0; i < g_ent_owned_n; i++) {
        if ((product_id[0] && oxc_str_eq_ci(g_ent_owned[i], product_id)) ||
            (title_id[0] && oxc_str_eq_ci(g_ent_owned[i], title_id))) {
            pthread_mutex_unlock(&g_ent_mu);
            return 1;
        }
    }
    pthread_mutex_unlock(&g_ent_mu);
    return -1;
}

static void oxc_entitlement_clear_all(void) {
    pthread_mutex_lock(&g_ent_mu);
    g_ent_owned_n = 0;
    g_ent_blocked_n = 0;
    g_ent_loaded = true;
    char cfg[512], path[560];
    if (oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", cfg, sizeof(cfg))) {
        snprintf(path, sizeof(path), "%s/entitlements.conf", cfg);
        unlink(path);
    }
    pthread_mutex_unlock(&g_ent_mu);
}

/* -------------------------------------------------------------------------
 * Microsoft MSAL -> XBL -> XSTS -> GSSV + Xbox Profile & Gamerpic
 * ------------------------------------------------------------------------- */

static pthread_mutex_t g_auth_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_auth_status = 0; /* 0=signed_out, 1=requesting, 2=showing_code, 3=signed_in, 4=error */
static bool g_auth_running = false;
static bool g_auth_cancel = false;
static char g_auth_user_code[32] = "";
static char g_auth_verify_uri[256] = "https://www.microsoft.com/link";
static char g_auth_gamertag[96] = "";
static char g_auth_gamerpic_url[512] = "";
static char g_auth_error[256] = "";
static char g_auth_refresh_token[4096] = "";
static char g_auth_gs_token[8192] = "";
static char g_auth_host[160] = "";
static char g_auth_region_name[64] = "";
static char g_auth_offering[32] = "";
static char g_auth_pref_region[32] = "auto";
static int64_t g_auth_expires_at = 0;
static uint8_t *g_auth_avatar_rgba = NULL;
static int g_auth_avatar_state = 0; /* 0=none, 1=ready for GPU upload, 2=uploaded */

void oxc_auth_set_preferred_region(const char *region_code) {
    pthread_mutex_lock(&g_auth_mu);
    snprintf(g_auth_pref_region, sizeof(g_auth_pref_region), "%s",
             (region_code && region_code[0]) ? region_code : "auto");
    pthread_mutex_unlock(&g_auth_mu);
}

void oxc_auth_get_preferred_region(char *out, size_t cap) {
    pthread_mutex_lock(&g_auth_mu);
    snprintf(out, cap, "%s", g_auth_pref_region);
    pthread_mutex_unlock(&g_auth_mu);
}

uint64_t oxc_set_preferred_region(const uint8_t *reg, uint64_t len) {
    char buf[32] = "auto";
    if (reg && len > 0 && len < sizeof(buf)) {
        memcpy(buf, reg, (size_t)len);
        buf[len] = '\0';
    }
    oxc_auth_set_preferred_region(buf);
    return 1u;
}

static void oxc_auth_save_account_locked(void) {
    char cfg[512], path[560];
    if (!oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", cfg, sizeof(cfg))) return;
    snprintf(path, sizeof(path), "%s/account.json", cfg);

    char *esc_ref = (char *)malloc(8192);
    char *esc_gs = (char *)malloc(16384);
    char esc_host[320], esc_reg[128], esc_tag[192], esc_pic[1024], esc_off[64];
    if (!esc_ref || !esc_gs) {
        free(esc_ref);
        free(esc_gs);
        return;
    }
    oxc_json_escape(g_auth_refresh_token, esc_ref, 8192);
    oxc_json_escape(g_auth_gs_token, esc_gs, 16384);
    oxc_json_escape(g_auth_host, esc_host, sizeof(esc_host));
    oxc_json_escape(g_auth_region_name, esc_reg, sizeof(esc_reg));
    oxc_json_escape(g_auth_gamertag, esc_tag, sizeof(esc_tag));
    oxc_json_escape(g_auth_gamerpic_url, esc_pic, sizeof(esc_pic));
    oxc_json_escape(g_auth_offering, esc_off, sizeof(esc_off));

    char *json = (char *)malloc(28672);
    if (json) {
        int n = snprintf(json, 28672,
            "{\n"
            "  \"version\": 2,\n"
            "  \"refresh_token\": \"%s\",\n"
            "  \"gs_token\": \"%s\",\n"
            "  \"host\": \"%s\",\n"
            "  \"region_name\": \"%s\",\n"
            "  \"gamertag\": \"%s\",\n"
            "  \"gamerpic_url\": \"%s\",\n"
            "  \"offering\": \"%s\",\n"
            "  \"expires_at\": %lld\n"
            "}\n",
            esc_ref, esc_gs, esc_host, esc_reg, esc_tag, esc_pic, esc_off,
            (long long)g_auth_expires_at);
        if (n > 0) {
            int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
            if (fd >= 0) {
                ssize_t ignored = write(fd, json, (size_t)n);
                (void)ignored;
                close(fd);
            }
        }
        free(json);
    }
    free(esc_ref);
    free(esc_gs);
}

static bool oxc_decode_avatar_bytes_to_slot(const uint8_t *raw, size_t rlen) {
    uint32_t sw = 0, sh = 0;
    uint8_t *decoded = oxc_decode_png_bytes(raw, rlen, &sw, &sh);
    if (!decoded) decoded = oxc_decode_jpeg_bytes(raw, rlen, &sw, &sh);
    if (!decoded) return false;
    uint8_t *scaled = (uint8_t *)malloc(OXC_AVATAR_SIZE);
    if (!scaled) {
        free(decoded);
        return false;
    }
    oxc_resize_cover_rgba(decoded, sw, sh, scaled, OXC_AVATAR_W, OXC_AVATAR_H);
    free(decoded);
    oxc_apply_circle_mask_rgba(scaled, OXC_AVATAR_W, OXC_AVATAR_H);

    pthread_mutex_lock(&g_auth_mu);
    free(g_auth_avatar_rgba);
    g_auth_avatar_rgba = scaled;
    g_auth_avatar_state = 1;
    pthread_mutex_unlock(&g_auth_mu);
    return true;
}

static void oxc_download_gamerpic(const char *raw_url) {
    if (!raw_url || !raw_url[0]) return;
    char url[600];
    if (strncmp(raw_url, "//", 2) == 0) {
        snprintf(url, sizeof(url), "https:%s", raw_url);
    } else if (strncmp(raw_url, "http://", 7) == 0) {
        snprintf(url, sizeof(url), "https://%s", raw_url + 7);
    } else {
        snprintf(url, sizeof(url), "%s", raw_url);
    }

    OxcBuf dl;
    if (!oxc_curl_request(url, NULL, NULL, 4 * 1024 * 1024, 12L, &dl, NULL)) {
        /* Try with Xbox CDN square sizing query if bare URL failed */
        if (strchr(url, '?') == NULL) {
            char sized[640];
            snprintf(sized, sizeof(sized), "%s?w=192&h=192&mode=crop", url);
            if (!oxc_curl_request(sized, NULL, NULL, 4 * 1024 * 1024, 12L, &dl, NULL)) return;
        } else {
            return;
        }
    }

    if (oxc_decode_avatar_bytes_to_slot(dl.data, dl.len)) {
        char cache[512], path[560];
        if (oxc_get_home_sub("XDG_CACHE_HOME", ".cache", "open-xcloud", cache, sizeof(cache))) {
            snprintf(path, sizeof(path), "%s/avatar.img", cache);
            FILE *f = fopen(path, "wb");
            if (f) {
                fwrite(dl.data, 1, dl.len, f);
                fclose(f);
            }
        }
    }
    free(dl.data);
}

static bool oxc_parse_profile_response(const char *s, const char *e, char *tag_out, size_t tag_cap, char *pic_out, size_t pic_cap) {
    tag_out[0] = '\0';
    pic_out[0] = '\0';
    char fallback_pic[512] = "";
    const char *p = s;
    while (p < e) {
        const char *brace = strchr(p, '{');
        if (!brace || brace >= e) break;
        const char *obj_end = oxc_json_match_brace(brace, e);
        if (!obj_end) break;
        char id[64] = "";
        char val[512] = "";
        if (oxc_json_find_string_in_span(brace, obj_end, "id", id, sizeof(id)) &&
            oxc_json_find_string_in_span(brace, obj_end, "value", val, sizeof(val))) {
            if (strcmp(id, "Gamertag") == 0 && val[0]) {
                snprintf(tag_out, tag_cap, "%s", val);
            } else if (strcmp(id, "GameDisplayPicRaw") == 0 && val[0]) {
                snprintf(pic_out, pic_cap, "%s", val);
            } else if (strcmp(id, "DisplayPicRaw") == 0 && val[0]) {
                snprintf(fallback_pic, sizeof(fallback_pic), "%s", val);
            }
        }
        p = brace + 1;
    }
    if (!pic_out[0] && fallback_pic[0]) {
        snprintf(pic_out, pic_cap, "%s", fallback_pic);
    }
    return tag_out[0] != '\0' || pic_out[0] != '\0';
}

static bool oxc_xsts_authorize(const char *user_token, const char *relying_party, char *token_out, size_t tok_cap, char *uhs_out, size_t uhs_cap) {
    char *esc_tok = (char *)malloc(8192);
    char *payload = (char *)malloc(9216);
    if (!esc_tok || !payload) {
        free(esc_tok);
        free(payload);
        return false;
    }
    oxc_json_escape(user_token, esc_tok, 8192);
    snprintf(payload, 9216,
        "{\"Properties\":{\"SandboxId\":\"RETAIL\",\"UserTokens\":[\"%s\"]},"
        "\"RelyingParty\":\"%s\",\"TokenType\":\"JWT\"}",
        esc_tok, relying_party);
    free(esc_tok);

    const char *hdrs[] = {
        "x-xbl-contract-version: 1",
        "Origin: https://www.xbox.com",
        "Referer: https://www.xbox.com/",
        NULL
    };
    OxcBuf resp;
    long code = 0;
    bool ok = oxc_curl_request_ex("https://xsts.auth.xboxlive.com/xsts/authorize",
                                  "POST", payload, "application/json; charset=utf-8",
                                  hdrs, 64 * 1024, 15L, false, &resp, &code);
    free(payload);
    if (!ok) return false;

    const char *s = (const char *)resp.data;
    const char *e = s + resp.len;
    bool got_tok = oxc_json_find_string_in_span(s, e, "Token", token_out, tok_cap);
    if (uhs_out && uhs_cap > 0) {
        uhs_out[0] = '\0';
        oxc_json_find_string_in_span(s, e, "uhs", uhs_out, uhs_cap);
    }
    free(resp.data);
    return got_tok && token_out[0] != '\0';
}

static bool oxc_request_profile_once(const char *url, const char *token, const char *uhs, const char *contract, char *tag_out, size_t tag_cap, char *pic_out, size_t pic_cap) {
    char *auth_hdr = (char *)malloc(8192);
    if (!auth_hdr) return false;
    snprintf(auth_hdr, 8192, "Authorization: XBL3.0 x=%s;%s", uhs, token);
    char ver_hdr[64];
    snprintf(ver_hdr, sizeof(ver_hdr), "x-xbl-contract-version: %s", contract);
    const char *hdrs[] = {
        auth_hdr,
        ver_hdr,
        "Accept: application/json",
        NULL
    };
    OxcBuf resp;
    long code = 0;
    bool ok = oxc_curl_request_ex(url, "GET", NULL, NULL, hdrs, 64 * 1024, 15L, false, &resp, &code);
    free(auth_hdr);
    if (!ok) return false;
    bool parsed = oxc_parse_profile_response((const char *)resp.data, (const char *)resp.data + resp.len,
                                             tag_out, tag_cap, pic_out, pic_cap);
    free(resp.data);
    return parsed;
}

static void oxc_fetch_xbox_profile(const char *user_token, const char *user_uhs) {
    char tag[96] = "";
    char pic[512] = "";

    /* 1. Preferred: XSTS token minted for http://xboxlive.com (exact Android flow) */
    char *xbl_tok = (char *)malloc(4096);
    char xbl_uhs[64] = "";
    if (xbl_tok && oxc_xsts_authorize(user_token, "http://xboxlive.com", xbl_tok, 4096, xbl_uhs, sizeof(xbl_uhs))) {
        const char *uhs = xbl_uhs[0] ? xbl_uhs : user_uhs;
        if (oxc_request_profile_once(
                "https://profile.xboxlive.com/users/me/profile/settings?settings=Gamertag,GameDisplayPicRaw",
                xbl_tok, uhs, "3", tag, sizeof(tag), pic, sizeof(pic))) {
            if (tag[0] || pic[0]) {
                pthread_mutex_lock(&g_auth_mu);
                if (tag[0]) snprintf(g_auth_gamertag, sizeof(g_auth_gamertag), "%s", tag);
                if (pic[0]) snprintf(g_auth_gamerpic_url, sizeof(g_auth_gamerpic_url), "%s", pic);
                pthread_mutex_unlock(&g_auth_mu);
                if (pic[0]) {
                    free(xbl_tok);
                    oxc_download_gamerpic(pic);
                    return;
                }
            }
        }
    }
    free(xbl_tok);

    /* 2. Fallbacks matching Android AuthRepository.fetchProfile */
    struct { const char *url; const char *ver; } attempts[3] = {
        { "https://profile.xboxlive.com/users/me/profile/settings?settings=Gamertag,GameDisplayPicRaw", "2" },
        { "https://profile.xboxlive.com/users/me/profile/settings?settings=Gamertag,GameDisplayPicRaw", "3" },
        { "https://profile.xboxlive.com/users/me/profile/settings?settings=GameDisplayPicRaw", "2" },
    };
    for (int i = 0; i < 3; i++) {
        char t2[96] = "", p2[512] = "";
        if (oxc_request_profile_once(attempts[i].url, user_token, user_uhs, attempts[i].ver,
                                     t2, sizeof(t2), p2, sizeof(p2))) {
            pthread_mutex_lock(&g_auth_mu);
            if (t2[0]) snprintf(g_auth_gamertag, sizeof(g_auth_gamertag), "%s", t2);
            if (p2[0]) snprintf(g_auth_gamerpic_url, sizeof(g_auth_gamerpic_url), "%s", p2);
            pthread_mutex_unlock(&g_auth_mu);
            if (p2[0]) {
                oxc_download_gamerpic(p2);
                return;
            }
        }
    }
}

static bool oxc_parse_gssv_login(
    const char *fallback_host,
    const char *offering,
    const char *s,
    const char *e,
    char *gs_out, size_t gs_cap,
    char *host_out, size_t host_cap,
    char *reg_out, size_t reg_cap,
    int64_t *exp_out,
    char *err_out, size_t err_cap
) {
    if (!oxc_json_find_string_in_span(s, e, "gsToken", gs_out, gs_cap) || !gs_out[0]) {
        char msg[200] = "";
        oxc_json_find_string_in_span(s, e, "message", msg, sizeof(msg));
        if (err_out && err_cap > 0) {
            snprintf(err_out, err_cap, "GSSV %s refused: %s", offering, msg[0] ? msg : "no token");
        }
        return false;
    }

    int64_t dur = 3600;
    oxc_json_find_int64_in_span(s, e, "durationInSeconds", &dur);
    if (dur < 300) dur = 3600;
    *exp_out = (int64_t)time(NULL) + dur;

    /* Pick default region from offeringSettings.regions[] */
    char first_host[160] = "", first_reg[64] = "";
    char def_host[160] = "", def_reg[64] = "";
    char pref_code[32] = "";
    oxc_auth_get_preferred_region(pref_code, sizeof(pref_code));
    char pref_host[160] = "", pref_reg[64] = "";

    const char *rkey = strstr(s, "\"regions\"");
    if (rkey && rkey < e) {
        const char *br = strchr(rkey, '[');
        const char *brend = br ? oxc_json_match_bracket(br, e) : NULL;
        if (br && brend) {
            const char *p = br + 1;
            while (p < brend) {
                const char *ob = strchr(p, '{');
                if (!ob || ob >= brend) break;
                const char *oe = oxc_json_match_brace(ob, brend);
                if (!oe) break;
                char name[64] = "", uri[192] = "";
                bool is_def = false;
                oxc_json_find_string_in_span(ob, oe, "name", name, sizeof(name));
                oxc_json_find_string_in_span(ob, oe, "baseUri", uri, sizeof(uri));
                oxc_json_find_bool_in_span(ob, oe, "isDefault", &is_def);
                const char *clean = uri;
                if (strncmp(clean, "https://", 8) == 0) clean += 8;
                size_t cl = strlen(clean);
                char hbuf[160];
                snprintf(hbuf, sizeof(hbuf), "%s", clean);
                while (cl > 0 && hbuf[cl - 1] == '/') hbuf[--cl] = '\0';
                if (hbuf[0]) {
                    if (!first_host[0]) {
                        snprintf(first_host, sizeof(first_host), "%s", hbuf);
                        snprintf(first_reg, sizeof(first_reg), "%s", name[0] ? name : hbuf);
                    }
                    if (is_def) {
                        snprintf(def_host, sizeof(def_host), "%s", hbuf);
                        snprintf(def_reg, sizeof(def_reg), "%s", name[0] ? name : hbuf);
                    }
                    if (pref_code[0] && strcmp(pref_code, "auto") != 0 &&
                        strncmp(hbuf, pref_code, strlen(pref_code)) == 0 && hbuf[strlen(pref_code)] == '.') {
                        snprintf(pref_host, sizeof(pref_host), "%s", hbuf);
                        snprintf(pref_reg, sizeof(pref_reg), "%s", name[0] ? name : hbuf);
                    }
                }
                p = oe;
            }
        }
    }

    if (pref_host[0]) {
        snprintf(host_out, host_cap, "%s", pref_host);
        snprintf(reg_out, reg_cap, "%s", pref_reg);
    } else if (def_host[0]) {
        snprintf(host_out, host_cap, "%s", def_host);
        snprintf(reg_out, reg_cap, "%s", def_reg);
    } else if (first_host[0]) {
        snprintf(host_out, host_cap, "%s", first_host);
        snprintf(reg_out, reg_cap, "%s", first_reg);
    } else {
        snprintf(host_out, host_cap, "%s", fallback_host);
        snprintf(reg_out, reg_cap, "Auto");
    }
    return true;
}

static bool oxc_gssv_login_offering(
    const char *gssv_xsts,
    const char *offering,
    char *gs_out, size_t gs_cap,
    char *host_out, size_t host_cap,
    char *reg_out, size_t reg_cap,
    int64_t *exp_out,
    char *err_out, size_t err_cap
) {
    char *esc = (char *)malloc(8192);
    char *payload = (char *)malloc(9216);
    if (!esc || !payload) {
        free(esc);
        free(payload);
        return false;
    }
    oxc_json_escape(gssv_xsts, esc, 8192);
    snprintf(payload, 9216, "{\"token\":\"%s\",\"offeringId\":\"%s\"}", esc, offering);
    free(esc);

    char host[128], url[256];
    snprintf(host, sizeof(host), "%s.gssv-play-prod.xboxlive.com", offering);
    snprintf(url, sizeof(url), "https://%s/v2/login/user", host);

    /* Try direct first, then served-country X-Forwarded-For fallbacks (matches Android SignInCountry) */
    const char *xff_ips[] = { NULL, "4.2.2.2", "81.2.69.142", "85.214.132.117", "200.147.67.142" };
    for (int i = 0; i < 5; i++) {
        char xff_hdr[64];
        const char *hdrs[7];
        int hi = 0;
        hdrs[hi++] = "x-gssv-client: XboxComBrowser";
        hdrs[hi++] = "Origin: https://www.xbox.com";
        hdrs[hi++] = "Referer: https://www.xbox.com/";
        hdrs[hi++] = "Cache-Control: no-store, must-revalidate, no-cache";
        if (xff_ips[i]) {
            snprintf(xff_hdr, sizeof(xff_hdr), "X-Forwarded-For: %s", xff_ips[i]);
            hdrs[hi++] = xff_hdr;
        }
        hdrs[hi] = NULL;

        OxcBuf resp;
        long code = 0;
        bool ok = oxc_curl_request_ex(url, "POST", payload, "application/json; charset=utf-8",
                                      hdrs, 128 * 1024, 15L, true, &resp, &code);
        if (resp.data && resp.len > 0) {
            bool got = oxc_parse_gssv_login(host, offering,
                                            (const char *)resp.data, (const char *)resp.data + resp.len,
                                            gs_out, gs_cap, host_out, host_cap, reg_out, reg_cap,
                                            exp_out, err_out, err_cap);
            free(resp.data);
            if (got) {
                free(payload);
                return true;
            }
        } else {
            free(resp.data);
            if (err_out && err_cap > 0) snprintf(err_out, err_cap, "GSSV %s HTTP %ld", offering, code);
        }
        (void)ok;
    }
    free(payload);
    return false;
}

static bool oxc_exchange_msa_for_xcloud(const char *msa_access_token, char *err_out, size_t err_cap) {
    /* 1. Xbox Live User Authenticate */
    char *esc_msa = (char *)malloc(8192);
    char *xbl_payload = (char *)malloc(9216);
    if (!esc_msa || !xbl_payload) {
        free(esc_msa);
        free(xbl_payload);
        snprintf(err_out, err_cap, "Out of memory");
        return false;
    }
    oxc_json_escape(msa_access_token, esc_msa, 8192);
    snprintf(xbl_payload, 9216,
        "{\"Properties\":{\"AuthMethod\":\"RPS\",\"RpsTicket\":\"d=%s\",\"SiteName\":\"user.auth.xboxlive.com\"},"
        "\"RelyingParty\":\"http://auth.xboxlive.com\",\"TokenType\":\"JWT\"}",
        esc_msa);
    free(esc_msa);

    const char *xbl_hdrs[] = {
        "x-xbl-contract-version: 1",
        "Origin: https://www.xbox.com",
        "Referer: https://www.xbox.com/",
        NULL
    };
    OxcBuf xbl_resp;
    long code = 0;
    bool ok = oxc_curl_request_ex("https://user.auth.xboxlive.com/user/authenticate",
                                  "POST", xbl_payload, "application/json; charset=utf-8",
                                  xbl_hdrs, 64 * 1024, 15L, true, &xbl_resp, &code);
    free(xbl_payload);
    if (!ok || !xbl_resp.data) {
        free(xbl_resp.data);
        snprintf(err_out, err_cap, "Xbox Live authentication failed (HTTP %ld)", code);
        return false;
    }

    char *user_token = (char *)malloc(4096);
    char uhs[64] = "";
    bool has_ut = user_token && oxc_json_find_string_in_span((const char *)xbl_resp.data,
                                                             (const char *)xbl_resp.data + xbl_resp.len,
                                                             "Token", user_token, 4096);
    oxc_json_find_string_in_span((const char *)xbl_resp.data,
                                 (const char *)xbl_resp.data + xbl_resp.len,
                                 "uhs", uhs, sizeof(uhs));
    free(xbl_resp.data);
    if (!has_ut || !user_token[0]) {
        free(user_token);
        snprintf(err_out, err_cap, "Xbox Live returned no user token");
        return false;
    }

    /* 2. Fetch Xbox Live Profile (Gamertag + GameDisplayPicRaw gamerpic) */
    if (uhs[0]) {
        oxc_fetch_xbox_profile(user_token, uhs);
    }

    /* 3. XSTS Authorize for GSSV */
    char *gssv_xsts = (char *)malloc(4096);
    if (!gssv_xsts || !oxc_xsts_authorize(user_token, "http://gssv.xboxlive.com/", gssv_xsts, 4096, NULL, 0)) {
        free(user_token);
        free(gssv_xsts);
        snprintf(err_out, err_cap, "XSTS authorization for Xbox Cloud Gaming failed");
        return false;
    }
    free(user_token);

    /* 4. Exchange for GSSV gsToken (xgpuweb first, fallback xgpuwebf2p) */
    char *gs_token = (char *)malloc(8192);
    char host[160] = "", region_name[64] = "", offering[32] = "xgpuweb";
    int64_t expires_at = 0;
    bool got_gs = false;
    if (gs_token) {
        got_gs = oxc_gssv_login_offering(gssv_xsts, "xgpuweb", gs_token, 8192,
                                         host, sizeof(host), region_name, sizeof(region_name),
                                         &expires_at, err_out, err_cap);
        if (!got_gs) {
            snprintf(offering, sizeof(offering), "xgpuwebf2p");
            got_gs = oxc_gssv_login_offering(gssv_xsts, "xgpuwebf2p", gs_token, 8192,
                                             host, sizeof(host), region_name, sizeof(region_name),
                                             &expires_at, err_out, err_cap);
        }
    }
    free(gssv_xsts);
    if (!got_gs) {
        free(gs_token);
        return false;
    }

    pthread_mutex_lock(&g_auth_mu);
    snprintf(g_auth_gs_token, sizeof(g_auth_gs_token), "%s", gs_token);
    snprintf(g_auth_host, sizeof(g_auth_host), "%s", host);
    snprintf(g_auth_region_name, sizeof(g_auth_region_name), "%s", region_name);
    snprintf(g_auth_offering, sizeof(g_auth_offering), "%s", offering);
    g_auth_expires_at = expires_at;
    oxc_auth_save_account_locked();
    pthread_mutex_unlock(&g_auth_mu);
    free(gs_token);
    return true;
}

bool oxc_auth_get_session(
    char *host_out, size_t host_cap,
    char *gs_token_out, size_t tok_cap,
    char *refresh_out, size_t ref_cap,
    int64_t *expires_at_out
) {
    pthread_mutex_lock(&g_auth_mu);
    bool ok = (g_auth_status == 3 && g_auth_gs_token[0] != '\0' && g_auth_host[0] != '\0');
    if (host_out && host_cap > 0) snprintf(host_out, host_cap, "%s", g_auth_host);
    if (gs_token_out && tok_cap > 0) snprintf(gs_token_out, tok_cap, "%s", g_auth_gs_token);
    if (refresh_out && ref_cap > 0) snprintf(refresh_out, ref_cap, "%s", g_auth_refresh_token);
    if (expires_at_out) *expires_at_out = g_auth_expires_at;
    pthread_mutex_unlock(&g_auth_mu);
    return ok;
}

bool oxc_auth_refresh_gs_token(char *host_out, size_t host_cap, char *gs_token_out, size_t tok_cap) {
    char refresh[4096] = "";
    pthread_mutex_lock(&g_auth_mu);
    snprintf(refresh, sizeof(refresh), "%s", g_auth_refresh_token);
    pthread_mutex_unlock(&g_auth_mu);
    if (!refresh[0]) return false;

    char *enc_ref = (char *)malloc(12288);
    char *enc_scope = (char *)malloc(256);
    char *body = (char *)malloc(13312);
    if (!enc_ref || !enc_scope || !body) {
        free(enc_ref); free(enc_scope); free(body);
        return false;
    }
    oxc_url_encode(refresh, enc_ref, 12288);
    oxc_url_encode(OXC_SCOPE, enc_scope, 256);
    snprintf(body, 13312,
        "client_id=%s&grant_type=refresh_token&refresh_token=%s&scope=%s",
        OXC_CLIENT_ID, enc_ref, enc_scope);
    free(enc_ref);
    free(enc_scope);

    const char *hdrs[] = { "Cache-Control: no-store, must-revalidate, no-cache", NULL };
    OxcBuf resp;
    long code = 0;
    bool ok = oxc_curl_request_ex("https://login.microsoftonline.com/consumers/oauth2/v2.0/token",
                                  "POST", body, "application/x-www-form-urlencoded",
                                  hdrs, 64 * 1024, 15L, true, &resp, &code);
    free(body);
    if (!ok || !resp.data) {
        free(resp.data);
        return false;
    }

    char *access_tok = (char *)malloc(4096);
    char *new_ref = (char *)malloc(4096);
    bool got = access_tok && oxc_json_find_string_in_span((const char *)resp.data,
                                                          (const char *)resp.data + resp.len,
                                                          "access_token", access_tok, 4096);
    if (new_ref && oxc_json_find_string_in_span((const char *)resp.data,
                                                (const char *)resp.data + resp.len,
                                                "refresh_token", new_ref, 4096) && new_ref[0]) {
        pthread_mutex_lock(&g_auth_mu);
        snprintf(g_auth_refresh_token, sizeof(g_auth_refresh_token), "%s", new_ref);
        pthread_mutex_unlock(&g_auth_mu);
    }
    free(new_ref);
    free(resp.data);
    if (!got || !access_tok[0]) {
        free(access_tok);
        return false;
    }

    char err[256] = "";
    bool ex_ok = oxc_exchange_msa_for_xcloud(access_tok, err, sizeof(err));
    free(access_tok);
    if (ex_ok) {
        pthread_mutex_lock(&g_auth_mu);
        if (host_out && host_cap > 0) snprintf(host_out, host_cap, "%s", g_auth_host);
        if (gs_token_out && tok_cap > 0) snprintf(gs_token_out, tok_cap, "%s", g_auth_gs_token);
        pthread_mutex_unlock(&g_auth_mu);
    }
    return ex_ok;
}

bool oxc_auth_fetch_msal_transfer_token(char *out_lpt, size_t cap) {
    char refresh[4096] = "";
    pthread_mutex_lock(&g_auth_mu);
    snprintf(refresh, sizeof(refresh), "%s", g_auth_refresh_token);
    pthread_mutex_unlock(&g_auth_mu);
    if (!refresh[0]) return false;

    char *enc_ref = (char *)malloc(12288);
    char *enc_scope = (char *)malloc(256);
    char *body = (char *)malloc(13312);
    if (!enc_ref || !enc_scope || !body) {
        free(enc_ref); free(enc_scope); free(body);
        return false;
    }
    oxc_url_encode(refresh, enc_ref, 12288);
    oxc_url_encode("service::http://Passport.NET/purpose::PURPOSE_XBOX_CLOUD_CONSOLE_TRANSFER_TOKEN",
                   enc_scope, 256);
    snprintf(body, 13312,
        "client_id=%s&scope=%s&grant_type=refresh_token&refresh_token=%s",
        OXC_CLIENT_ID, enc_scope, enc_ref);
    free(enc_ref);
    free(enc_scope);

    OxcBuf resp;
    long code = 0;
    bool ok = oxc_curl_request_ex("https://login.live.com/oauth20_token.srf",
                                  "POST", body, "application/x-www-form-urlencoded",
                                  NULL, 64 * 1024, 15L, false, &resp, &code);
    free(body);
    if (!ok || !resp.data) {
        free(resp.data);
        return false;
    }
    bool got = oxc_json_find_string_in_span((const char *)resp.data,
                                            (const char *)resp.data + resp.len,
                                            "access_token", out_lpt, cap);
    free(resp.data);
    return got && out_lpt[0] != '\0';
}

static void *oxc_auth_silent_worker(void *arg) {
    (void)arg;
    bool ok = oxc_auth_refresh_gs_token(NULL, 0, NULL, 0);
    pthread_mutex_lock(&g_auth_mu);
    if (ok) {
        g_auth_status = 3;
        g_auth_error[0] = '\0';
    } else if (!g_auth_gs_token[0] || g_auth_expires_at <= (int64_t)time(NULL)) {
        /* Saved token could not refresh (e.g. legacy client_id or revoked): clear cleanly */
        g_auth_status = 0;
        g_auth_refresh_token[0] = '\0';
        g_auth_gs_token[0] = '\0';
        g_auth_gamertag[0] = '\0';
        g_auth_gamerpic_url[0] = '\0';
    }
    g_auth_running = false;
    pthread_mutex_unlock(&g_auth_mu);
    return NULL;
}

static void *oxc_auth_worker(void *arg) {
    (void)arg;
    char enc_scope[256], req_body[512];
    oxc_url_encode(OXC_SCOPE, enc_scope, sizeof(enc_scope));
    snprintf(req_body, sizeof(req_body), "client_id=%s&scope=%s", OXC_CLIENT_ID, enc_scope);

    OxcBuf dc;
    long http_code = 0;
    if (!oxc_curl_request_ex("https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode",
                             "POST", req_body, "application/x-www-form-urlencoded",
                             NULL, 32 * 1024, 15L, true, &dc, &http_code) || !dc.data) {
        free(dc.data);
        pthread_mutex_lock(&g_auth_mu);
        g_auth_status = 4;
        snprintf(g_auth_error, sizeof(g_auth_error), "Could not reach Microsoft sign-in (HTTP %ld)", http_code);
        g_auth_running = false;
        pthread_mutex_unlock(&g_auth_mu);
        return NULL;
    }

    char user_code[32] = "";
    // Microsoft consumer device codes are ~1 KB long; truncating one makes the token poll
    // come back as invalid_grant immediately, before the code could possibly be entered.
    char device_code[2048] = "";
    char verify_uri[256] = "https://www.microsoft.com/link";
    int64_t interval_s = 5;
    int64_t expires_in = 900;

    const char *s = (const char *)dc.data;
    const char *e = s + dc.len;
    oxc_json_find_string_in_span(s, e, "user_code", user_code, sizeof(user_code));
    oxc_json_find_string_in_span(s, e, "device_code", device_code, sizeof(device_code));
    oxc_json_find_string_in_span(s, e, "verification_uri", verify_uri, sizeof(verify_uri));
    oxc_json_find_int64_in_span(s, e, "interval", &interval_s);
    oxc_json_find_int64_in_span(s, e, "expires_in", &expires_in);
    free(dc.data);

    if (!user_code[0] || !device_code[0]) {
        pthread_mutex_lock(&g_auth_mu);
        g_auth_status = 4;
        snprintf(g_auth_error, sizeof(g_auth_error), "Unexpected device-code response from Microsoft");
        g_auth_running = false;
        pthread_mutex_unlock(&g_auth_mu);
        return NULL;
    }
    if (interval_s < 2) interval_s = 2;

    pthread_mutex_lock(&g_auth_mu);
    snprintf(g_auth_user_code, sizeof(g_auth_user_code), "%s", user_code);
    snprintf(g_auth_verify_uri, sizeof(g_auth_verify_uri), "%s", verify_uri);
    g_auth_status = 2;
    pthread_mutex_unlock(&g_auth_mu);

    char enc_dc[4096], poll_body[4096];
    oxc_url_encode(device_code, enc_dc, sizeof(enc_dc));
    snprintf(poll_body, sizeof(poll_body),
        "grant_type=urn:ietf:params:oauth:grant-type:device_code&client_id=%s&device_code=%s",
        OXC_CLIENT_ID, enc_dc);

    time_t deadline = time(NULL) + (time_t)expires_in;
    bool first = true;

    while (time(NULL) < deadline) {
        int wait_sec = first ? 1 : (int)interval_s;
        first = false;
        for (int w = 0; w < wait_sec; w++) {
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
        bool ok = oxc_curl_request_ex("https://login.microsoftonline.com/consumers/oauth2/v2.0/token",
                                      "POST", poll_body, "application/x-www-form-urlencoded",
                                      NULL, 64 * 1024, 15L, true, &tok, &code);
        if (ok && tok.data) {
            char *access_tok = (char *)malloc(4096);
            char *refresh_tok = (char *)malloc(4096);
            const char *ts = (const char *)tok.data;
            const char *te = ts + tok.len;
            bool has_at = access_tok && oxc_json_find_string_in_span(ts, te, "access_token", access_tok, 4096);
            if (refresh_tok && oxc_json_find_string_in_span(ts, te, "refresh_token", refresh_tok, 4096) && refresh_tok[0]) {
                pthread_mutex_lock(&g_auth_mu);
                snprintf(g_auth_refresh_token, sizeof(g_auth_refresh_token), "%s", refresh_tok);
                pthread_mutex_unlock(&g_auth_mu);
            }
            free(refresh_tok);
            free(tok.data);

            if (has_at && access_tok[0]) {
                char err[256] = "";
                bool ex_ok = false;
                for (int tries = 0; tries < 3 && !ex_ok; tries++) {
                    ex_ok = oxc_exchange_msa_for_xcloud(access_tok, err, sizeof(err));
                    if (!ex_ok && tries < 2) sleep(1);
                }
                free(access_tok);
                pthread_mutex_lock(&g_auth_mu);
                if (ex_ok) {
                    g_auth_status = 3;
                    g_auth_error[0] = '\0';
                } else {
                    g_auth_status = 4;
                    snprintf(g_auth_error, sizeof(g_auth_error), "%s",
                             err[0] ? err : "Xbox Cloud Gaming token exchange failed");
                }
                g_auth_running = false;
                pthread_mutex_unlock(&g_auth_mu);
                return NULL;
            }
            free(access_tok);
        } else if (tok.data && tok.len > 0) {
            char err_code[64] = "";
            oxc_json_find_string_in_span((const char *)tok.data, (const char *)tok.data + tok.len,
                                         "error", err_code, sizeof(err_code));
            free(tok.data);
            if (strcmp(err_code, "authorization_pending") == 0) {
                continue;
            } else if (strcmp(err_code, "slow_down") == 0) {
                interval_s += 2;
                continue;
            } else if (err_code[0]) {
                pthread_mutex_lock(&g_auth_mu);
                g_auth_status = 4;
                snprintf(g_auth_error, sizeof(g_auth_error), "Sign-in failed (%s)", err_code);
                g_auth_running = false;
                pthread_mutex_unlock(&g_auth_mu);
                return NULL;
            }
        } else {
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

    size_t flen = 0;
    uint8_t *raw = oxc_read_entire_file(path, &flen);
    if (!raw) return 0;

    const char *s = (const char *)raw;
    const char *e = s + flen;
    int64_t ver = 0;
    oxc_json_find_int64_in_span(s, e, "version", &ver);

    char *ref = (char *)calloc(1, 4096);
    char *gs = (char *)calloc(1, 8192);
    char host[160] = "", reg[64] = "", tag[96] = "", pic[512] = "", off[32] = "";
    int64_t exp = 0;

    if (ref) oxc_json_find_string_in_span(s, e, "refresh_token", ref, 4096);
    if (gs) oxc_json_find_string_in_span(s, e, "gs_token", gs, 8192);
    oxc_json_find_string_in_span(s, e, "host", host, sizeof(host));
    oxc_json_find_string_in_span(s, e, "region_name", reg, sizeof(reg));
    oxc_json_find_string_in_span(s, e, "gamertag", tag, sizeof(tag));
    oxc_json_find_string_in_span(s, e, "gamerpic_url", pic, sizeof(pic));
    oxc_json_find_string_in_span(s, e, "offering", off, sizeof(off));
    oxc_json_find_int64_in_span(s, e, "expires_at", &exp);
    free(raw);

    if (ver < 2 || (!ref || !ref[0])) {
        /* Legacy v1 account.json from old client_id cannot mint GSSV tokens */
        free(ref);
        free(gs);
        unlink(path);
        return 0;
    }

    /* Load cached gamerpic from disk immediately so avatar shows on frame 1 */
    char cache[512], apath[560];
    if (oxc_get_home_sub("XDG_CACHE_HOME", ".cache", "open-xcloud", cache, sizeof(cache))) {
        snprintf(apath, sizeof(apath), "%s/avatar.img", cache);
        size_t alen = 0;
        uint8_t *araw = oxc_read_entire_file(apath, &alen);
        if (araw) {
            oxc_decode_avatar_bytes_to_slot(araw, alen);
            free(araw);
        }
    }

    int64_t now = (int64_t)time(NULL);
    bool valid_gs = (gs && gs[0] && host[0] && exp > now + 120);
    bool need_refresh = !valid_gs || !tag[0] || !pic[0];

    pthread_mutex_lock(&g_auth_mu);
    snprintf(g_auth_refresh_token, sizeof(g_auth_refresh_token), "%s", ref);
    if (gs && gs[0]) snprintf(g_auth_gs_token, sizeof(g_auth_gs_token), "%s", gs);
    if (host[0]) snprintf(g_auth_host, sizeof(g_auth_host), "%s", host);
    if (reg[0]) snprintf(g_auth_region_name, sizeof(g_auth_region_name), "%s", reg);
    if (tag[0]) snprintf(g_auth_gamertag, sizeof(g_auth_gamertag), "%s", tag);
    if (pic[0]) snprintf(g_auth_gamerpic_url, sizeof(g_auth_gamerpic_url), "%s", pic);
    if (off[0]) snprintf(g_auth_offering, sizeof(g_auth_offering), "%s", off);
    g_auth_expires_at = exp;
    g_auth_status = valid_gs ? 3 : 1;
    if (need_refresh && !g_auth_running) {
        g_auth_running = true;
        pthread_t th;
        if (pthread_create(&th, NULL, oxc_auth_silent_worker, NULL) == 0) {
            pthread_detach(th);
        } else {
            g_auth_running = false;
        }
    }
    pthread_mutex_unlock(&g_auth_mu);

    free(ref);
    free(gs);
    return valid_gs ? 1u : 2u; /* 1 = immediately signed in, 2 = silent refresh running */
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
    char cache[512], apath[560];
    if (oxc_get_home_sub("XDG_CACHE_HOME", ".cache", "open-xcloud", cache, sizeof(cache))) {
        snprintf(apath, sizeof(apath), "%s/avatar.img", cache);
        unlink(apath);
    }
    oxc_entitlement_clear_all();

    pthread_mutex_lock(&g_auth_mu);
    g_auth_cancel = true;
    g_auth_status = 0;
    g_auth_gamertag[0] = '\0';
    g_auth_gamerpic_url[0] = '\0';
    g_auth_user_code[0] = '\0';
    g_auth_error[0] = '\0';
    g_auth_refresh_token[0] = '\0';
    g_auth_gs_token[0] = '\0';
    g_auth_host[0] = '\0';
    g_auth_region_name[0] = '\0';
    g_auth_offering[0] = '\0';
    g_auth_expires_at = 0;
    free(g_auth_avatar_rgba);
    g_auth_avatar_rgba = NULL;
    g_auth_avatar_state = 0;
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
        case 2: src = g_auth_gamertag[0] ? g_auth_gamertag : "Xbox Account Connected"; break;
        case 3: src = g_auth_error; break;
        case 4: src = g_auth_host; break;
        case 5: src = g_auth_region_name; break;
        case 6: src = strcmp(g_auth_offering, "xgpuweb") == 0 ? "Game Pass Ultimate"
                    : (strcmp(g_auth_offering, "xgpuwebf2p") == 0 ? "Xbox Cloud Free-to-Play" : ""); break;
        default: src = ""; break;
    }
    size_t n = strlen(src);
    if (n > cap) n = (size_t)cap;
    if (out && n > 0) memcpy(out, src, n);
    pthread_mutex_unlock(&g_auth_mu);
    return (uint64_t)n;
}

uint64_t oxc_auth_avatar_ready(void) {
    pthread_mutex_lock(&g_auth_mu);
    uint64_t r = (uint64_t)g_auth_avatar_state;
    pthread_mutex_unlock(&g_auth_mu);
    return r;
}

uint64_t oxc_auth_take_avatar(uint8_t *dst, uint64_t dst_cap) {
    if (!dst || dst_cap < OXC_AVATAR_SIZE) return 0;
    pthread_mutex_lock(&g_auth_mu);
    uint64_t copied = 0;
    if (g_auth_avatar_state == 1 && g_auth_avatar_rgba) {
        memcpy(dst, g_auth_avatar_rgba, OXC_AVATAR_SIZE);
        g_auth_avatar_state = 2;
        copied = OXC_AVATAR_SIZE;
    }
    pthread_mutex_unlock(&g_auth_mu);
    return copied;
}

/* Catalog state (defined below) is reported by the diagnostics snapshot. */
static pthread_mutex_t g_cat_mu;
static int g_cat_status;
static int g_cat_count;
static int g_cat_account_count;
static int g_cat_loaded_covers;
static int g_cat_staged_covers;
static uint64_t g_cat_generation;
static char g_cat_working_host[160];
static char g_cat_market[16];
static char g_cat_lang[16];
uint64_t oxc_catalog_start(const uint8_t *market, uint64_t market_len, const uint8_t *lang, uint64_t lang_len);

/* -------------------------------------------------------------------------
 * Persistent Diagnostics Log (mirrors the Android Diagnostics screen)
 * ------------------------------------------------------------------------- */

static pthread_mutex_t g_diag_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_diag_fd = -1;
static char g_diag_path[640] = "";
static bool g_diag_crash_installed = false;

static void oxc_diag_stamp(char *out, size_t cap) {
    struct timeval tv;
    gettimeofday(&tv, NULL);
    struct tm tmv;
    localtime_r(&tv.tv_sec, &tmv);
    snprintf(out, cap, "%02d:%02d:%02d.%03d", tmv.tm_hour, tmv.tm_min, tmv.tm_sec, (int)(tv.tv_usec / 1000));
}

static void oxc_diag_open_locked(void) {
    if (g_diag_fd >= 0) return;
    char dir[512] = "";
    if (!oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", dir, sizeof(dir))) return;
    snprintf(g_diag_path, sizeof(g_diag_path), "%s/diagnostics.log", dir);
    g_diag_fd = open(g_diag_path, O_WRONLY | O_CREAT | O_APPEND, 0644);
}

static void oxc_diag_crash_handler(int sig, siginfo_t *info, void *uctx) {
    (void)uctx;
    char line[256];
    char stamp[32];
    oxc_diag_stamp(stamp, sizeof(stamp));
    int n = snprintf(line, sizeof(line), "%s  === CRASH signal=%d addr=%p ===\n", stamp, sig, info ? info->si_addr : NULL);
    int fd = g_diag_fd >= 0 ? g_diag_fd : 2;
    if (n > 0) {
        ssize_t wr = write(fd, line, (size_t)n);
        (void)wr;
    }
    void *bt[24];
    int bn = backtrace(bt, 24);
    backtrace_symbols_fd(bt, bn, fd);
    signal(sig, SIG_DFL);
    raise(sig);
}

void oxc_diag_log(const char *fmt, ...) {
    char msg[480];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(msg, sizeof(msg), fmt, ap);
    va_end(ap);
    char stamp[32];
    oxc_diag_stamp(stamp, sizeof(stamp));
    char line[540];
    int n = snprintf(line, sizeof(line), "%s  %s\n", stamp, msg);
    if (n <= 0) return;
    if (n > (int)sizeof(line) - 1) n = (int)sizeof(line) - 1;
    pthread_mutex_lock(&g_diag_mu);
    oxc_diag_open_locked();
    if (g_diag_fd >= 0) {
        ssize_t wr = write(g_diag_fd, line, (size_t)n);
        (void)wr;
    }
    pthread_mutex_unlock(&g_diag_mu);
    ssize_t wr2 = write(STDERR_FILENO, "[oxc] ", 6);
    ssize_t wr3 = write(STDERR_FILENO, line, (size_t)n);
    (void)wr2; (void)wr3;
}

void oxc_diag_init(void) {
    pthread_mutex_lock(&g_diag_mu);
    oxc_diag_open_locked();
    if (g_diag_fd >= 0) {
        struct stat st;
        if (fstat(g_diag_fd, &st) == 0 && st.st_size > 512 * 1024) {
            close(g_diag_fd);
            g_diag_fd = -1;
            size_t rlen = 0;
            uint8_t *raw = oxc_read_entire_file(g_diag_path, &rlen);
            FILE *f = fopen(g_diag_path, "wb");
            if (f) {
                if (raw && rlen > 256 * 1024) fwrite(raw + (rlen - 256 * 1024), 1, 256 * 1024, f);
                else if (raw) fwrite(raw, 1, rlen, f);
                fclose(f);
            }
            free(raw);
            g_diag_fd = open(g_diag_path, O_WRONLY | O_CREAT | O_APPEND, 0644);
        }
    }
    if (!g_diag_crash_installed) {
        g_diag_crash_installed = true;
        struct sigaction sa;
        memset(&sa, 0, sizeof(sa));
        sa.sa_sigaction = oxc_diag_crash_handler;
        sa.sa_flags = SA_SIGINFO;
        sigemptyset(&sa.sa_mask);
        sigaction(SIGSEGV, &sa, NULL);
        sigaction(SIGBUS, &sa, NULL);
        sigaction(SIGABRT, &sa, NULL);
        sigaction(SIGFPE, &sa, NULL);
        sigaction(SIGILL, &sa, NULL);
    }
    pthread_mutex_unlock(&g_diag_mu);
    oxc_diag_log("=== app session start ===");
}

uint64_t oxc_diag_write(const uint8_t *msg, uint64_t len) {
    if (!msg || len == 0) return 0;
    char tmp[480];
    size_t n = len < sizeof(tmp) - 1 ? (size_t)len : sizeof(tmp) - 1;
    memcpy(tmp, msg, n);
    tmp[n] = '\0';
    oxc_diag_log("%s", tmp);
    return 1u;
}

static void oxc_diag_append(char *buf, size_t cap, size_t *o, const char *fmt, ...) {
    if (*o >= cap) return;
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(buf + *o, cap + 1 - *o, fmt, ap);
    va_end(ap);
    if (n > 0) *o += (size_t)n;
    if (*o > cap) *o = cap;
}

uint64_t oxc_diag_report(uint8_t *out, uint64_t cap) {
    if (!out || cap < 128) return 0;
    char *buf = (char *)malloc((size_t)cap + 1);
    if (!buf) return 0;
    size_t lim = (size_t)cap;
    size_t o = 0;

    time_t now = time(NULL);
    struct tm tmv;
    localtime_r(&now, &tmv);
    char when[64];
    strftime(when, sizeof(when), "%Y-%m-%d %H:%M:%S", &tmv);

    pthread_mutex_lock(&g_auth_mu);
    int astatus = g_auth_status;
    char ahost[160], aregion[64], agamertag[96], aerr[256];
    snprintf(ahost, sizeof(ahost), "%s", g_auth_host);
    snprintf(aregion, sizeof(aregion), "%s", g_auth_region_name);
    snprintf(agamertag, sizeof(agamertag), "%s", g_auth_gamertag);
    snprintf(aerr, sizeof(aerr), "%s", g_auth_error);
    pthread_mutex_unlock(&g_auth_mu);

    pthread_mutex_lock(&g_cat_mu);
    int cstatus = g_cat_status;
    int ccount = g_cat_count;
    int account_n = g_cat_account_count;
    int covers_loaded = g_cat_loaded_covers;
    int staged = g_cat_staged_covers;
    uint64_t cgen = g_cat_generation;
    char chost[160];
    snprintf(chost, sizeof(chost), "%s", g_cat_working_host);
    pthread_mutex_unlock(&g_cat_mu);

    char stream_line[768] = "(no stream)";
    oxc_stream_diag_snapshot(stream_line, sizeof(stream_line));

    oxc_diag_append(buf, lim, &o, "open-xCloud Linux diagnostics\n");
    oxc_diag_append(buf, lim, &o, "time=%s\n", when);
    oxc_diag_append(buf, lim, &o, "auth=status:%d host:%s region:%s gamertag:%s error:%s\n",
                    astatus, ahost[0] ? ahost : "-", aregion[0] ? aregion : "-",
                    agamertag[0] ? agamertag : "-", aerr[0] ? aerr : "-");
    oxc_diag_append(buf, lim, &o, "catalog=status:%d titles:%d account:%d covers:%d staged:%d gen:%llu host:%s\n",
                    cstatus, ccount, account_n, covers_loaded, staged, (unsigned long long)cgen,
                    chost[0] ? chost : "-");
    oxc_diag_append(buf, lim, &o, "%s\n", stream_line);
    oxc_diag_append(buf, lim, &o, "logfile=%s\n", g_diag_path[0] ? g_diag_path : "-");
    oxc_diag_append(buf, lim, &o, "events (newest last):\n");

    pthread_mutex_lock(&g_diag_mu);
    oxc_diag_open_locked();
    char path_copy[640];
    snprintf(path_copy, sizeof(path_copy), "%s", g_diag_path);
    pthread_mutex_unlock(&g_diag_mu);

    if (path_copy[0]) {
        size_t rlen = 0;
        uint8_t *raw = oxc_read_entire_file(path_copy, &rlen);
        if (raw && rlen > 0) {
            size_t start = 0;
            size_t want = 48 * 1024;
            if (rlen > want) start = rlen - want;
            /* begin at a full line */
            while (start < rlen && raw[start] != '\n') start++;
            if (start < rlen) start++;
            size_t remain_cap = lim > o ? lim - o : 0;
            if (remain_cap > 1) {
                size_t n = rlen - start;
                if (n > remain_cap - 1) n = remain_cap - 1;
                memcpy(buf + o, raw + start, n);
                o += n;
            }
        }
        free(raw);
    }

    if (o >= lim) o = lim;
    buf[o] = '\0';
    memcpy(out, buf, o);
    free(buf);
    return (uint64_t)o;
}

static pthread_mutex_t g_diag_up_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_diag_up_status = 0; /* 0=idle, 1=uploading, 2=done, 3=error */
static char g_diag_up_url[512] = "";
static char g_diag_up_err[256] = "";

static void *oxc_diag_upload_worker(void *arg) {
    (void)arg;
    uint64_t cap = 96 * 1024;
    uint8_t *report = (uint8_t *)malloc((size_t)cap);
    uint64_t n = report ? oxc_diag_report(report, cap) : 0;
    if (!report || n == 0) {
        free(report);
        pthread_mutex_lock(&g_diag_up_mu);
        g_diag_up_status = 3;
        snprintf(g_diag_up_err, sizeof(g_diag_up_err), "Could not build diagnostics report");
        pthread_mutex_unlock(&g_diag_up_mu);
        return NULL;
    }
    OxcBuf resp;
    long code = 0;
    bool ok = oxc_curl_request_ex("https://paste.rs/", "POST", (const char *)report,
                                  "text/plain; charset=utf-8", NULL, 8192, 20L, true, &resp, &code);
    free(report);
    if (!ok || !resp.data || resp.len == 0) {
        free(resp.data);
        pthread_mutex_lock(&g_diag_up_mu);
        g_diag_up_status = 3;
        snprintf(g_diag_up_err, sizeof(g_diag_up_err), "Upload failed (HTTP %ld)", code);
        pthread_mutex_unlock(&g_diag_up_mu);
        return NULL;
    }
    char url[512] = "";
    size_t rl = resp.len < sizeof(url) - 1 ? resp.len : sizeof(url) - 1;
    memcpy(url, resp.data, rl);
    url[rl] = '\0';
    free(resp.data);
    while (rl > 0 && (url[rl - 1] == '\n' || url[rl - 1] == '\r' || url[rl - 1] == ' ')) url[--rl] = '\0';
    if (rl == 0 || strncmp(url, "https://", 8) != 0) {
        pthread_mutex_lock(&g_diag_up_mu);
        g_diag_up_status = 3;
        snprintf(g_diag_up_err, sizeof(g_diag_up_err), "Unexpected upload response");
        pthread_mutex_unlock(&g_diag_up_mu);
        return NULL;
    }
    pthread_mutex_lock(&g_diag_up_mu);
    g_diag_up_status = 2;
    snprintf(g_diag_up_url, sizeof(g_diag_up_url), "%s", url);
    snprintf(g_diag_up_err, sizeof(g_diag_up_err), "%s", "");
    pthread_mutex_unlock(&g_diag_up_mu);
    return NULL;
}

uint64_t oxc_diag_upload_start(void) {
    pthread_mutex_lock(&g_diag_up_mu);
    if (g_diag_up_status == 1) {
        pthread_mutex_unlock(&g_diag_up_mu);
        return 1u;
    }
    g_diag_up_status = 1;
    g_diag_up_url[0] = '\0';
    g_diag_up_err[0] = '\0';
    pthread_mutex_unlock(&g_diag_up_mu);
    pthread_t th;
    if (pthread_create(&th, NULL, oxc_diag_upload_worker, NULL) == 0) {
        pthread_detach(th);
    } else {
        pthread_mutex_lock(&g_diag_up_mu);
        g_diag_up_status = 3;
        snprintf(g_diag_up_err, sizeof(g_diag_up_err), "Could not start upload worker");
        pthread_mutex_unlock(&g_diag_up_mu);
    }
    return 1u;
}

uint64_t oxc_diag_upload_status(void) {
    pthread_mutex_lock(&g_diag_up_mu);
    uint64_t st = (uint64_t)g_diag_up_status;
    pthread_mutex_unlock(&g_diag_up_mu);
    return st;
}

uint64_t oxc_diag_upload_field(uint64_t field, uint8_t *out, uint64_t cap) {
    pthread_mutex_lock(&g_diag_up_mu);
    const char *src = field == 0 ? g_diag_up_url : g_diag_up_err;
    size_t n = strlen(src);
    if (n > cap) n = (size_t)cap;
    if (out && n > 0) memcpy(out, src, n);
    pthread_mutex_unlock(&g_diag_up_mu);
    return (uint64_t)n;
}

uint64_t oxc_diag_qr_fetch(
    const uint8_t *url, uint64_t url_len,
    uint8_t *out_rgba, uint64_t out_cap,
    uint64_t *dims_out
) {
    if (!url || url_len == 0 || !out_rgba || !dims_out) return 0u;
    char url_z[512];
    size_t ul = url_len < sizeof(url_z) - 1 ? (size_t)url_len : sizeof(url_z) - 1;
    memcpy(url_z, url, ul);
    url_z[ul] = '\0';
    char enc[1024];
    oxc_url_encode(url_z, enc, sizeof(enc));
    char qr_url[1400];
    OxcBuf dl;
    bool fetched = false;
    snprintf(qr_url, sizeof(qr_url),
        "https://api.qrserver.com/v1/create-qr-code/?size=300x300&margin=10&format=png&data=%s", enc);
    if (oxc_curl_request(qr_url, NULL, NULL, 2 * 1024 * 1024, 10L, &dl, NULL) && dl.data && dl.len > 0) {
        fetched = true;
    } else {
        free(dl.data);
        memset(&dl, 0, sizeof(dl));
    }
    if (!fetched) {
        snprintf(qr_url, sizeof(qr_url),
            "https://quickchart.io/qr?size=300&margin=2&text=%s", enc);
        if (oxc_curl_request(qr_url, NULL, NULL, 2 * 1024 * 1024, 10L, &dl, NULL) && dl.data && dl.len > 0) {
            fetched = true;
        } else {
            free(dl.data);
            return 0u;
        }
    }
    uint32_t w = 0, h = 0;
    uint8_t *rgba = oxc_decode_png_bytes(dl.data, dl.len, &w, &h);
    free(dl.data);
    if (!rgba) return 0u;
    size_t need = (size_t)w * (size_t)h * 4u;
    if (need > out_cap) {
        free(rgba);
        return 0u;
    }
    memcpy(out_rgba, rgba, need);
    free(rgba);
    dims_out[0] = (uint64_t)w;
    dims_out[1] = (uint64_t)h;
    return 1u;
}

/* -------------------------------------------------------------------------
 * Account-Synced Xbox Cloud Gaming Catalog + Priority Parallel Cover Worker
 * ------------------------------------------------------------------------- */

#define OXC_MAX_TITLES 16384
#define OXC_COVER_WORKERS 12
#define OXC_MAX_STAGED_COVERS 64

typedef struct {
    char product_id[32];
    char title_id[64];
    char name[128];
    char publisher[96];
    char image_url[320];
    bool is_recent;
    bool has_launch_id;
    int entitlement; /* -1=unknown, 0=false, 1=true */
    bool in_library;
    bool is_gamepass;
    bool is_byog_only;
    bool owned;
    uint8_t *cover_rgba;
    int cover_state; /* 0=pending, 1=ready, 2=uploaded, 3=failed, 4=in_flight */
    int priority;
} OxcLiveTitle;

static pthread_mutex_t g_cat_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_cat_status = 0; /* 0=idle, 1=loading, 2=synced, 3=error */
static uint64_t g_cat_generation = 0;
static int g_cat_count = 0;
static int g_cat_account_count = 0;
static int g_cat_loaded_covers = 0;
static int g_cat_staged_covers = 0;
static char g_cat_market[16] = "US";
static char g_cat_lang[16] = "en-US";
static char g_cat_working_host[160] = "";
static OxcLiveTitle *g_cat_titles = NULL;
static int g_cat_title_cap = 0;
static bool g_cat_worker_running = false;
static bool g_cat_refresh_pending = false;
static bool g_cat_cover_threads_started = false;
static int g_cat_prio_seq = 1;

typedef struct {
    char title_id[64];
    char product_id[32];
    int entitlement; /* -1=unknown, 0=false, 1=true */
    bool in_library;
    bool is_recent;
} OxcRawAccountEntry;

static int oxc_find_title_by_pid(OxcLiveTitle *arr, int count, const char *pid) {
    for (int i = 0; i < count; i++) {
        if (oxc_str_eq_ci(arr[i].product_id, pid)) return i;
    }
    return -1;
}

static void oxc_hydrate_batch(
    const char pids[][32],
    int start_idx,
    int batch_n,
    const char *market,
    const char *lang,
    bool mark_gamepass,
    OxcLiveTitle *out,
    int *out_count
) {
    if (batch_n <= 0) return;
    char body[2048];
    size_t blen = (size_t)snprintf(body, sizeof(body), "{\"Products\":[");
    for (int i = 0; i < batch_n && blen + 40 < sizeof(body); i++) {
        blen += (size_t)snprintf(body + blen, sizeof(body) - blen, "%s\"%s\"",
                                 i ? "," : "", pids[start_idx + i]);
    }
    snprintf(body + blen, sizeof(body) - blen, "]}");

    char hyd_url[256];
    snprintf(hyd_url, sizeof(hyd_url),
        "https://catalog.gamepass.com/products?market=%s&language=%s&hydration=RemoteLowJade0",
        market, lang);

    OxcBuf hyd;
    if (!oxc_curl_request(hyd_url, body, "application/json; charset=utf-8",
                          2 * 1024 * 1024, 15L, &hyd, NULL)) {
        return;
    }

    const char *hstart = (const char *)hyd.data;
    const char *hend = hstart + hyd.len;

    for (int i = 0; i < batch_n; i++) {
        const char *pid = pids[start_idx + i];
        char needle[40];
        snprintf(needle, sizeof(needle), "\"%s\"", pid);
        const char *pos = strstr(hstart, needle);
        if (!pos || pos >= hend) continue;
        const char *q = oxc_json_skip_ws(pos + strlen(needle), hend);
        if (q >= hend || *q != ':') continue;
        q = oxc_json_skip_ws(q + 1, hend);
        if (q >= hend || *q != '{') continue;
        const char *obj_end = oxc_json_match_brace(q, hend);
        if (!obj_end) continue;

        char name[128] = "";
        if (!oxc_json_find_string_in_span(q, obj_end, "ProductTitle", name, sizeof(name)) || !name[0]) {
            continue;
        }

        int slot = oxc_find_title_by_pid(out, *out_count, pid);
        if (slot < 0) {
            if (*out_count >= OXC_MAX_TITLES) continue;
            slot = (*out_count)++;
            memset(&out[slot], 0, sizeof(OxcLiveTitle));
            out[slot].entitlement = -1;
            snprintf(out[slot].product_id, sizeof(out[slot].product_id), "%s", pid);
        }
        OxcLiveTitle *t = &out[slot];
        snprintf(t->name, sizeof(t->name), "%s", name);
        oxc_json_find_string_in_span(q, obj_end, "PublisherName", t->publisher, sizeof(t->publisher));
        if (!t->title_id[0]) {
            char xtid[64] = "";
            if (oxc_json_find_string_in_span(q, obj_end, "XCloudTitleId", xtid, sizeof(xtid)) && xtid[0]) {
                snprintf(t->title_id, sizeof(t->title_id), "%s", xtid);
            }
        }
        if (mark_gamepass) t->is_gamepass = true;

        /* Check BYOG-only in XCloudOfferings.XGPU.Programs */
        const char *prog = strstr(q, "\"Programs\"");
        if (prog && prog < obj_end) {
            const char *br = strchr(prog, '[');
            const char *brend = br ? oxc_json_match_bracket(br, obj_end) : NULL;
            if (br && brend) {
                bool has_byog = oxc_str_contains_ci(br, "BYOG") && (strstr(br, "BYOG") < brend);
                bool has_non_byog = (strstr(br, "GPULTIMATE") && strstr(br, "GPULTIMATE") < brend) ||
                                    (strstr(br, "XGPU") && strstr(br, "XGPU") < brend) ||
                                    (strstr(br, "CORE") && strstr(br, "CORE") < brend) ||
                                    (strstr(br, "STANDARD") && strstr(br, "STANDARD") < brend);
                if (has_byog && !has_non_byog) t->is_byog_only = true;
            }
        }

        /* Extract Image_Tile or Image_Poster URL */
        char raw_url[260] = "";
        const char *img_sec = strstr(q, "\"Image_Tile\"");
        if (!img_sec || img_sec >= obj_end) img_sec = strstr(q, "\"Image_Poster\"");
        if (img_sec && img_sec < obj_end) {
            const char *ib = strchr(img_sec, '{');
            const char *ie = ib ? oxc_json_match_brace(ib, obj_end) : NULL;
            if (ib && ie) {
                oxc_json_find_string_in_span(ib, ie, "URL", raw_url, sizeof(raw_url));
            }
        }
        if (raw_url[0]) {
            if (strncmp(raw_url, "//", 2) == 0) {
                snprintf(t->image_url, sizeof(t->image_url), "https:%s?w=360&h=240&q=80&mode=crop", raw_url);
            } else if (strncmp(raw_url, "http", 4) == 0) {
                snprintf(t->image_url, sizeof(t->image_url), "%s?w=360&h=240&q=80&mode=crop", raw_url);
            }
        }
    }
    free(hyd.data);
}

static int oxc_fetch_gssv_title_list(
    const char *url,
    const char *gs_token,
    bool is_recent,
    OxcRawAccountEntry *out,
    int max_out
) {
    char *auth_hdr = (char *)malloc(8400);
    if (!auth_hdr) return 0;
    snprintf(auth_hdr, 8400, "Authorization: Bearer %s", gs_token);
    const char *hdrs[] = {
        auth_hdr,
        "x-gssv-client: XboxComBrowser",
        "Accept: application/json",
        NULL
    };
    OxcBuf resp;
    long code = 0;
    bool ok = oxc_curl_request_ex(url, "GET", NULL, NULL, hdrs, 32 * 1024 * 1024, 20L, false, &resp, &code);
    free(auth_hdr);
    if (!ok || !resp.data) {
        free(resp.data);
        return 0;
    }

    int count = 0;
    const char *s = (const char *)resp.data;
    const char *e = s + resp.len;
    const char *rkey = strstr(s, "\"results\"");
    if (rkey && rkey < e) {
        const char *br = strchr(rkey, '[');
        const char *brend = br ? oxc_json_match_bracket(br, e) : NULL;
        if (br && brend) {
            const char *p = br + 1;
            while (p < brend && count < max_out) {
                const char *ob = strchr(p, '{');
                if (!ob || ob >= brend) break;
                const char *oe = oxc_json_match_brace(ob, brend);
                if (!oe) break;

                char tid[64] = "", pid[32] = "";
                oxc_json_find_string_in_span(ob, oe, "titleId", tid, sizeof(tid));

                const char *dkey = strstr(ob, "\"details\"");
                const char *ds = ob, *de = oe;
                if (dkey && dkey < oe) {
                    const char *db = strchr(dkey, '{');
                    const char *dbe = db ? oxc_json_match_brace(db, oe) : NULL;
                    if (db && dbe) { ds = db; de = dbe; }
                }
                oxc_json_find_string_in_span(ds, de, "productId", pid, sizeof(pid));
                if (!pid[0]) oxc_json_find_string_in_span(ob, oe, "productId", pid, sizeof(pid));

                if (tid[0] && pid[0]) {
                    OxcRawAccountEntry *ent = &out[count++];
                    memset(ent, 0, sizeof(*ent));
                    snprintf(ent->title_id, sizeof(ent->title_id), "%s", tid);
                    snprintf(ent->product_id, sizeof(ent->product_id), "%s", pid);
                    ent->entitlement = -1;
                    ent->is_recent = is_recent;

                    bool bval = false;
                    if (oxc_json_find_bool_in_span(ds, de, "hasEntitlement", &bval) ||
                        oxc_json_find_bool_in_span(ob, oe, "hasEntitlement", &bval)) {
                        ent->entitlement = bval ? 1 : 0;
                    }
                    bool libval = false;
                    if (oxc_json_find_bool_in_span(ds, de, "inLibrary", &libval) ||
                        oxc_json_find_bool_in_span(ob, oe, "inLibrary", &libval)) {
                        ent->in_library = libval;
                    }
                }
                p = oe;
            }
        }
    }
    free(resp.data);
    return count;
}

typedef struct {
    const char (*pids)[32];
    int n_pids;
    int start;
    int step;
    const char *market;
    const char *lang;
    bool mark_gamepass;
    OxcLiveTitle *local;
    int local_count;
} OxcHydrateTask;

static void *oxc_hydrate_task_worker(void *arg) {
    OxcHydrateTask *t = (OxcHydrateTask *)arg;
    for (int s = t->start; s < t->n_pids; s += t->step * 50) {
        int bn = (t->n_pids - s > 50) ? 50 : (t->n_pids - s);
        oxc_hydrate_batch(t->pids, s, bn, t->market, t->lang, t->mark_gamepass, t->local, &t->local_count);
    }
    return NULL;
}

static void oxc_merge_hydrated_title(OxcLiveTitle *dst, const OxcLiveTitle *src) {
    if (src->name[0]) snprintf(dst->name, sizeof(dst->name), "%s", src->name);
    if (src->publisher[0]) snprintf(dst->publisher, sizeof(dst->publisher), "%s", src->publisher);
    if (src->title_id[0]) snprintf(dst->title_id, sizeof(dst->title_id), "%s", src->title_id);
    if (src->image_url[0]) snprintf(dst->image_url, sizeof(dst->image_url), "%s", src->image_url);
    if (src->is_gamepass) dst->is_gamepass = true;
    if (src->is_byog_only) dst->is_byog_only = true;
    if (src->entitlement >= 0) dst->entitlement = src->entitlement;
}

static void oxc_hydrate_parallel(
    const char pids[][32],
    int n_pids,
    int threads,
    const char *market,
    const char *lang,
    bool mark_gamepass,
    OxcLiveTitle *out,
    int *out_count
) {
    if (n_pids <= 0) return;
    if (threads < 1) threads = 1;
    if (threads > 12) threads = 12;
    if (n_pids <= 50) threads = 1;
    OxcHydrateTask tasks[12];
    pthread_t th[12];
    int spawned = 0;
    for (int t = 0; t < threads; t++) {
        memset(&tasks[t], 0, sizeof(tasks[t]));
        tasks[t].pids = pids;
        tasks[t].n_pids = n_pids;
        tasks[t].start = t * 50;
        tasks[t].step = threads;
        tasks[t].market = market;
        tasks[t].lang = lang;
        tasks[t].mark_gamepass = mark_gamepass;
        tasks[t].local = (OxcLiveTitle *)calloc((size_t)n_pids + 1, sizeof(OxcLiveTitle));
        if (tasks[t].local && pthread_create(&th[t], NULL, oxc_hydrate_task_worker, &tasks[t]) == 0) {
            spawned++;
        } else if (tasks[t].local) {
            oxc_hydrate_task_worker(&tasks[t]);
        }
    }
    for (int t = 0; t < spawned; t++) pthread_join(th[t], NULL);
    for (int t = 0; t < threads; t++) {
        OxcLiveTitle *local = tasks[t].local;
        if (!local) continue;
        for (int i = 0; i < tasks[t].local_count; i++) {
            OxcLiveTitle *src = &local[i];
            if (!src->product_id[0]) continue;
            int slot = oxc_find_title_by_pid(out, *out_count, src->product_id);
            if (slot < 0) {
                if (*out_count >= OXC_MAX_TITLES) continue;
                slot = (*out_count)++;
                out[slot] = *src;
                out[slot].cover_rgba = NULL;
                out[slot].cover_state = 0;
            } else {
                oxc_merge_hydrated_title(&out[slot], src);
            }
        }
        free(local);
    }
}

static bool oxc_fetch_cover_for_slot(int idx, const char *cache_dir) {
    char pid[32], url[320];
    uint64_t my_gen = 0;
    pthread_mutex_lock(&g_cat_mu);
    if (idx < 0 || idx >= g_cat_count) {
        pthread_mutex_unlock(&g_cat_mu);
        return false;
    }
    my_gen = g_cat_generation;
    snprintf(pid, sizeof(pid), "%s", g_cat_titles[idx].product_id);
    snprintf(url, sizeof(url), "%s", g_cat_titles[idx].image_url);
    pthread_mutex_unlock(&g_cat_mu);

    if (!url[0] || !pid[0]) {
        pthread_mutex_lock(&g_cat_mu);
        if (g_cat_generation == my_gen && idx < g_cat_count) g_cat_titles[idx].cover_state = 3;
        pthread_mutex_unlock(&g_cat_mu);
        return false;
    }

    char safe_pid[32];
    oxc_sanitize_id(pid, safe_pid, sizeof(safe_pid));
    char path[600];
    snprintf(path, sizeof(path), "%s/%s.img", cache_dir, safe_pid);
    char rgba_path[640];
    snprintf(rgba_path, sizeof(rgba_path), "%s/%s.rgba", cache_dir, safe_pid);

    /* Fast path: pre-resized RGBA cache avoids re-decoding every launch. */
    uint8_t *scaled = NULL;
    if (access(rgba_path, R_OK) == 0) {
        size_t rg_len = 0;
        uint8_t *cached = oxc_read_entire_file(rgba_path, &rg_len);
        if (cached && rg_len == OXC_COVER_SIZE) {
            scaled = cached;
        } else {
            free(cached);
        }
    }

    if (!scaled) {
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
                snprintf(tmp_path, sizeof(tmp_path), "%s.tmp.%d.%d", path, (int)getpid(), idx);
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
            if (g_cat_generation == my_gen && idx < g_cat_count) g_cat_titles[idx].cover_state = 3;
            pthread_mutex_unlock(&g_cat_mu);
            return false;
        }

        uint32_t sw = 0, sh = 0;
        uint8_t *decoded = oxc_decode_jpeg_bytes(raw, rlen, &sw, &sh);
        if (!decoded) decoded = oxc_decode_png_bytes(raw, rlen, &sw, &sh);
        free(raw);
        if (!decoded) {
            unlink(path);
            unlink(rgba_path);
            pthread_mutex_lock(&g_cat_mu);
            if (g_cat_generation == my_gen && idx < g_cat_count) g_cat_titles[idx].cover_state = 3;
            pthread_mutex_unlock(&g_cat_mu);
            return false;
        }

        scaled = (uint8_t *)malloc(OXC_COVER_SIZE);
        if (!scaled) {
            free(decoded);
            return false;
        }
        oxc_resize_cover_rgba(decoded, sw, sh, scaled, OXC_COVER_W, OXC_COVER_H);
        free(decoded);

        char tmp_rgba[680];
        snprintf(tmp_rgba, sizeof(tmp_rgba), "%s.tmp.%d.%d", rgba_path, (int)getpid(), idx);
        FILE *rf = fopen(tmp_rgba, "wb");
        if (rf) {
            fwrite(scaled, 1, OXC_COVER_SIZE, rf);
            fclose(rf);
            rename(tmp_rgba, rgba_path);
        }
    }

    pthread_mutex_lock(&g_cat_mu);
    if (g_cat_generation == my_gen && idx < g_cat_count) {
        if (!g_cat_titles[idx].cover_rgba) g_cat_staged_covers++;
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

static void *oxc_cover_pool_worker(void *arg) {
    (void)arg;
    char cache_dir[512] = "/tmp/open-xcloud-covers";
    oxc_get_home_sub("XDG_CACHE_HOME", ".cache", "open-xcloud/covers", cache_dir, sizeof(cache_dir));

    while (true) {
        int best_idx = -1;
        int best_prio = -1;

        pthread_mutex_lock(&g_cat_mu);
        if (g_cat_status == 2 && g_cat_staged_covers < OXC_MAX_STAGED_COVERS) {
            for (int i = 0; i < g_cat_count; i++) {
                if (g_cat_titles[i].cover_state == 0 && g_cat_titles[i].image_url[0]) {
                    int pr = g_cat_titles[i].priority;
                    if (best_idx < 0 || pr > best_prio) {
                        best_idx = i;
                        best_prio = pr;
                    }
                }
            }
            if (best_idx >= 0) {
                g_cat_titles[best_idx].cover_state = 4; /* in_flight */
            }
        }
        pthread_mutex_unlock(&g_cat_mu);

        if (best_idx >= 0) {
            oxc_fetch_cover_for_slot(best_idx, cache_dir);
        } else {
            struct timespec ts = { 0, 80 * 1000 * 1000L };
            nanosleep(&ts, NULL);
        }
    }
    return NULL;
}

static void oxc_ensure_cover_pool_locked(void) {
    if (g_cat_cover_threads_started) return;
    g_cat_cover_threads_started = true;
    for (int i = 0; i < OXC_COVER_WORKERS; i++) {
        pthread_t th;
        if (pthread_create(&th, NULL, oxc_cover_pool_worker, NULL) == 0) {
            pthread_detach(th);
        }
    }
}

static void oxc_catalog_restart_if_pending(void);

static void *oxc_catalog_worker(void *arg) {
    (void)arg;
    char market[16], lang[16];
    pthread_mutex_lock(&g_cat_mu);
    snprintf(market, sizeof(market), "%s", g_cat_market);
    snprintf(lang, sizeof(lang), "%s", g_cat_lang);
    pthread_mutex_unlock(&g_cat_mu);
    oxc_diag_log("catalog: start market=%s lang=%s", market, lang);

    OxcLiveTitle *parsed = (OxcLiveTitle *)calloc(OXC_MAX_TITLES, sizeof(OxcLiveTitle));
    if (!parsed) {
        pthread_mutex_lock(&g_cat_mu);
        g_cat_status = 3;
        g_cat_worker_running = false;
        pthread_mutex_unlock(&g_cat_mu);
        oxc_catalog_restart_if_pending();
        return NULL;
    }
    int count = 0;

    /* 1. Fetch public Game Pass Cloud SIGL shelf (300+ titles) */
    char sigl_url[320];
    snprintf(sigl_url, sizeof(sigl_url),
        "https://catalog.gamepass.com/sigls/v3?id=29a81209-df6f-41fd-a528-2ae6b91f719c"
        "&market=%s&language=%s&subscriptionContext=none&platformContext=PC",
        market, lang);

    OxcBuf sigl;
    bool got_sigl = oxc_curl_request(sigl_url, NULL, NULL, 512 * 1024, 12L, &sigl, NULL);
    if (!got_sigl && strcmp(market, "US") != 0) {
        snprintf(market, sizeof(market), "US");
        snprintf(lang, sizeof(lang), "en-US");
        snprintf(sigl_url, sizeof(sigl_url),
            "https://catalog.gamepass.com/sigls/v3?id=29a81209-df6f-41fd-a528-2ae6b91f719c"
            "&market=US&language=en-US&subscriptionContext=none&platformContext=PC");
        got_sigl = oxc_curl_request(sigl_url, NULL, NULL, 512 * 1024, 12L, &sigl, NULL);
    }

    char (*pids)[32] = (char (*)[32])calloc(OXC_MAX_TITLES, 32);
    int n_pids = 0;
    if (got_sigl && sigl.data && pids) {
        const char *p = (const char *)sigl.data;
        const char *end = p + sigl.len;
        while (p < end && n_pids < OXC_MAX_TITLES) {
            const char *hit = strstr(p, "\"id\"");
            if (!hit || hit >= end) break;
            const char *colon = oxc_json_skip_ws(hit + 4, end);
            if (colon < end && *colon == ':') {
                colon = oxc_json_skip_ws(colon + 1, end);
                char idbuf[32] = "";
                const char *after = oxc_json_parse_string(colon, end, idbuf, sizeof(idbuf));
                if (after) {
                    size_t il = strlen(idbuf);
                    if (il >= 10 && il <= 16 && strchr(idbuf, '-') == NULL) {
                        bool dup = false;
                        for (int k = 0; k < n_pids; k++) {
                            if (strcmp(pids[k], idbuf) == 0) { dup = true; break; }
                        }
                        if (!dup) snprintf(pids[n_pids++], 32, "%s", idbuf);
                    }
                    p = after;
                    continue;
                }
            }
            p = hit + 4;
        }
        free(sigl.data);

        /* Hydrate in 50-product batches */
        oxc_diag_log("catalog: public sigl ids=%d", n_pids);
        oxc_hydrate_parallel((const char (*)[32])pids, n_pids, 12, market, lang, true, parsed, &count);
        oxc_diag_log("catalog: public hydrated=%d", count);
    } else if (got_sigl) {
        free(sigl.data);
    }

    /* 2. If signed in, sync authenticated GSSV account library (/v2/titles & /v2/titles/mru) */
    char auth_host[160] = "", *gs_token = (char *)calloc(1, 8192);
    int64_t exp_at = 0;
    int account_titles_n = 0;
    bool signed_in = gs_token && oxc_auth_get_session(auth_host, sizeof(auth_host), gs_token, 8192, NULL, 0, &exp_at);
    if (signed_in && exp_at > 0 && exp_at <= (int64_t)time(NULL) + 60) {
        oxc_auth_refresh_gs_token(auth_host, sizeof(auth_host), gs_token, 8192);
    }

    if (signed_in && gs_token[0] && auth_host[0]) {
        char pref_code[32] = "";
        oxc_auth_get_preferred_region(pref_code, sizeof(pref_code));
        char hosts[5][160];
        int nhosts = 0;
        if (pref_code[0] && strcmp(pref_code, "auto") != 0) {
            snprintf(hosts[nhosts++], 160, "%s.core.gssv-play-prod.xboxlive.com", pref_code);
        }
        snprintf(hosts[nhosts++], 160, "%s", auth_host);
        snprintf(hosts[nhosts++], 160, "xgpuweb.gssv-play-prod.xboxlive.com");
        snprintf(hosts[nhosts++], 160, "xgpuwebf2p.gssv-play-prod.xboxlive.com");

        OxcRawAccountEntry *mru_list = (OxcRawAccountEntry *)calloc(64, sizeof(OxcRawAccountEntry));
        OxcRawAccountEntry *acc_list = (OxcRawAccountEntry *)calloc(OXC_MAX_TITLES, sizeof(OxcRawAccountEntry));
        int mru_n = 0, acc_n = 0;
        char working_host[160] = "";

        if (mru_list && acc_list) {
            for (int h = 0; h < nhosts; h++) {
                char u_mru[320], u_all[320];
                snprintf(u_mru, sizeof(u_mru), "https://%s/v2/titles/mru?mr=25", hosts[h]);
                snprintf(u_all, sizeof(u_all), "https://%s/v2/titles", hosts[h]);
                mru_n = oxc_fetch_gssv_title_list(u_mru, gs_token, true, mru_list, 64);
                acc_n = oxc_fetch_gssv_title_list(u_all, gs_token, false, acc_list, OXC_MAX_TITLES);
                if (acc_n > 0 || mru_n > 0) {
                    snprintf(working_host, sizeof(working_host), "%s", hosts[h]);
                    break;
                }
            }

            /* Collect account productIds missing from public shelf so we hydrate BYOG/owned/MRU games too */
            char (*extra_pids)[32] = (char (*)[32])calloc(OXC_MAX_TITLES, 32);
            int extra_n = 0;
            if (extra_pids) {
                for (int i = 0; i < mru_n && extra_n < OXC_MAX_TITLES; i++) {
                    if (oxc_find_title_by_pid(parsed, count, mru_list[i].product_id) < 0) {
                        snprintf(extra_pids[extra_n++], 32, "%s", mru_list[i].product_id);
                    }
                }
                for (int i = 0; i < acc_n && extra_n < OXC_MAX_TITLES; i++) {
                    if (oxc_find_title_by_pid(parsed, count, acc_list[i].product_id) < 0) {
                        bool dup = false;
                        for (int k = 0; k < extra_n; k++) {
                            if (oxc_str_eq_ci(extra_pids[k], acc_list[i].product_id)) { dup = true; break; }
                        }
                        if (!dup) snprintf(extra_pids[extra_n++], 32, "%s", acc_list[i].product_id);
                    }
                }
                oxc_hydrate_parallel((const char (*)[32])extra_pids, extra_n, 12, market, lang, false, parsed, &count);
                oxc_diag_log("catalog: extra hydrated=%d total=%d", extra_n, count);
                free(extra_pids);
            }

            /* Apply GSSV launch titleIds, entitlement flags, library flags, and MRU recents */
            int flagged_entitled = 0;
            for (int i = 0; i < acc_n; i++) {
                if (acc_list[i].entitlement == 1 || acc_list[i].in_library) flagged_entitled++;
                int slot = oxc_find_title_by_pid(parsed, count, acc_list[i].product_id);
                if (slot < 0 && count < OXC_MAX_TITLES) {
                    slot = count++;
                    memset(&parsed[slot], 0, sizeof(OxcLiveTitle));
                    parsed[slot].entitlement = -1;
                    snprintf(parsed[slot].product_id, sizeof(parsed[slot].product_id), "%s", acc_list[i].product_id);
                    snprintf(parsed[slot].name, sizeof(parsed[slot].name), "%s", acc_list[i].title_id);
                }
                if (slot >= 0) {
                    snprintf(parsed[slot].title_id, sizeof(parsed[slot].title_id), "%s", acc_list[i].title_id);
                    parsed[slot].has_launch_id = true;
                    if (acc_list[i].entitlement >= 0) parsed[slot].entitlement = acc_list[i].entitlement;
                    if (acc_list[i].in_library) parsed[slot].in_library = true;
                }
            }
            for (int i = 0; i < mru_n; i++) {
                int slot = oxc_find_title_by_pid(parsed, count, mru_list[i].product_id);
                if (slot < 0 && count < OXC_MAX_TITLES) {
                    slot = count++;
                    memset(&parsed[slot], 0, sizeof(OxcLiveTitle));
                    parsed[slot].entitlement = -1;
                    snprintf(parsed[slot].product_id, sizeof(parsed[slot].product_id), "%s", mru_list[i].product_id);
                    snprintf(parsed[slot].name, sizeof(parsed[slot].name), "%s", mru_list[i].title_id);
                }
                if (slot >= 0) {
                    snprintf(parsed[slot].title_id, sizeof(parsed[slot].title_id), "%s", mru_list[i].title_id);
                    parsed[slot].has_launch_id = true;
                    parsed[slot].is_recent = true;
                }
            }
            account_titles_n = acc_n > 0 ? acc_n : mru_n;

            /* Compute final accurate ownership matching Android MainActivity + TitleLibraryFilter */
            for (int i = 0; i < count; i++) {
                OxcLiveTitle *t = &parsed[i];
                int local_ent = oxc_entitlement_check(t->product_id, t->title_id);
                if (local_ent == 0) {
                    t->owned = false;
                } else if (local_ent == 1 || t->entitlement == 1 || t->in_library || t->is_recent) {
                    t->owned = true;
                } else if (flagged_entitled == 0 && t->has_launch_id && t->is_gamepass && !t->is_byog_only) {
                    /* Account has Game Pass launchable catalog and service omitted explicit per-title flags */
                    t->owned = true;
                } else {
                    t->owned = false;
                }
            }

            if (working_host[0]) {
                pthread_mutex_lock(&g_cat_mu);
                snprintf(g_cat_working_host, sizeof(g_cat_working_host), "%s", working_host);
                pthread_mutex_unlock(&g_cat_mu);
            }
            oxc_diag_log("catalog: account sync mru=%d all=%d host=%s total=%d",
                         mru_n, acc_n, working_host[0] ? working_host : "-", count);
        }
        free(mru_list);
        free(acc_list);
    } else {
        /* Signed out: no account library ownership */
        oxc_diag_log("catalog: signed out, public only titles=%d", count);
        for (int i = 0; i < count; i++) {
            parsed[i].owned = false;
        }
    }
    free(gs_token);
    free(pids);

    if (count == 0) {
        free(parsed);
        pthread_mutex_lock(&g_cat_mu);
        g_cat_status = 3;
        g_cat_worker_running = false;
        pthread_mutex_unlock(&g_cat_mu);
        oxc_diag_log("catalog: finished with 0 titles");
        oxc_catalog_restart_if_pending();
        return NULL;
    }

    /* Seed initial cover priority: recents first, then top titles */
    for (int i = 0; i < count; i++) {
        parsed[i].priority = parsed[i].is_recent ? (10000 - i) : (count - i);
    }

    pthread_mutex_lock(&g_cat_mu);
    /* Preserve decoded/uploaded cover state for titles that survive a refresh so the
       grid does not go blank or re-download the whole catalog on every sync. */
    int kept_staged = 0;
    for (int i = 0; i < count; i++) {
        if (!parsed[i].product_id[0]) continue;
        for (int j = 0; j < g_cat_count; j++) {
            if (!g_cat_titles[j].product_id[0]) continue;
            if (strcmp(g_cat_titles[j].product_id, parsed[i].product_id) != 0) continue;
            if (g_cat_titles[j].cover_rgba) {
                parsed[i].cover_rgba = g_cat_titles[j].cover_rgba;
                parsed[i].cover_state = 1;
                g_cat_titles[j].cover_rgba = NULL;
                kept_staged++;
            } else if (g_cat_titles[j].cover_state == 2) {
                parsed[i].cover_state = 2;
            } else if (g_cat_titles[j].cover_state == 3) {
                /* Retry failed covers after a refresh. */
                parsed[i].cover_state = 0;
            }
            break;
        }
    }
    for (int i = 0; i < g_cat_count; i++) {
        free(g_cat_titles[i].cover_rgba);
        g_cat_titles[i].cover_rgba = NULL;
    }
    if (count > g_cat_title_cap) {
        int new_cap = g_cat_title_cap ? g_cat_title_cap : 512;
        while (new_cap < count) new_cap *= 2;
        OxcLiveTitle *grown = (OxcLiveTitle *)realloc(g_cat_titles, (size_t)new_cap * sizeof(OxcLiveTitle));
        if (!grown) {
            pthread_mutex_unlock(&g_cat_mu);
            free(parsed);
            oxc_catalog_restart_if_pending();
            return NULL;
        }
        g_cat_titles = grown;
        g_cat_title_cap = new_cap;
    }
    memcpy(g_cat_titles, parsed, (size_t)count * sizeof(OxcLiveTitle));
    g_cat_count = count;
    g_cat_account_count = account_titles_n;
    g_cat_loaded_covers = kept_staged;
    g_cat_staged_covers = kept_staged;
    g_cat_generation++;
    g_cat_status = 2;
    g_cat_worker_running = false;
    oxc_ensure_cover_pool_locked();
    pthread_mutex_unlock(&g_cat_mu);
    oxc_diag_log("catalog: applied titles=%d account=%d gen=%llu kept_covers=%d",
                 count, account_titles_n, (unsigned long long)g_cat_generation, kept_staged);
    free(parsed);
    oxc_catalog_restart_if_pending();
    return NULL;
}

static void oxc_catalog_restart_if_pending(void) {
    pthread_mutex_lock(&g_cat_mu);
    bool again = g_cat_refresh_pending;
    g_cat_refresh_pending = false;
    uint8_t m[16], l[16];
    size_t ml = 0, ll = 0;
    if (again) {
        ml = strlen(g_cat_market);
        if (ml > sizeof(m)) ml = sizeof(m);
        memcpy(m, g_cat_market, ml);
        ll = strlen(g_cat_lang);
        if (ll > sizeof(l)) ll = sizeof(l);
        memcpy(l, g_cat_lang, ll);
    }
    pthread_mutex_unlock(&g_cat_mu);
    if (again) {
        oxc_diag_log("catalog: applying pending refresh");
        oxc_catalog_start(m, ml, l, ll);
    }
}

bool oxc_catalog_get_working_host(char *out, size_t cap) {
    pthread_mutex_lock(&g_cat_mu);
    bool ok = g_cat_working_host[0] != '\0';
    if (ok && out && cap > 0) snprintf(out, cap, "%s", g_cat_working_host);
    pthread_mutex_unlock(&g_cat_mu);
    return ok;
}

uint64_t oxc_catalog_start(const uint8_t *market, uint64_t market_len, const uint8_t *lang, uint64_t lang_len) {
    pthread_mutex_lock(&g_cat_mu);
    if (g_cat_worker_running) {
        g_cat_refresh_pending = true;
        pthread_mutex_unlock(&g_cat_mu);
        oxc_diag_log("catalog: start requested while busy, queued refresh");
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

uint64_t oxc_catalog_generation(void) {
    pthread_mutex_lock(&g_cat_mu);
    uint64_t g = g_cat_generation;
    pthread_mutex_unlock(&g_cat_mu);
    return g;
}

uint64_t oxc_catalog_count(void) {
    pthread_mutex_lock(&g_cat_mu);
    uint64_t c = (uint64_t)g_cat_count;
    pthread_mutex_unlock(&g_cat_mu);
    return c;
}

uint64_t oxc_catalog_account_count(void) {
    pthread_mutex_lock(&g_cat_mu);
    uint64_t c = (uint64_t)g_cat_account_count;
    pthread_mutex_unlock(&g_cat_mu);
    return c;
}

uint64_t oxc_catalog_covers_loaded(void) {
    pthread_mutex_lock(&g_cat_mu);
    uint64_t c = (uint64_t)g_cat_loaded_covers;
    pthread_mutex_unlock(&g_cat_mu);
    return c;
}

uint64_t oxc_catalog_get_field(uint64_t idx, uint64_t field, uint8_t *out, uint64_t cap) {
    pthread_mutex_lock(&g_cat_mu);
    if (idx >= (uint64_t)g_cat_count) {
        pthread_mutex_unlock(&g_cat_mu);
        return 0;
    }
    const OxcLiveTitle *t = &g_cat_titles[idx];
    const char *src = "";
    switch (field) {
        case 0: src = t->product_id; break;
        case 1: src = t->title_id; break;
        case 2: src = t->name; break;
        case 3: src = t->publisher; break;
        default: src = ""; break;
    }
    size_t n = strlen(src);
    if (n > cap) n = (size_t)cap;
    if (out && n > 0) memcpy(out, src, n);
    pthread_mutex_unlock(&g_cat_mu);
    return (uint64_t)n;
}

/* Bitmask: 1=owned, 2=is_recent, 4=has_launch_id, 8=is_gamepass, 16=is_byog_only */
uint64_t oxc_catalog_get_flags(uint64_t idx) {
    pthread_mutex_lock(&g_cat_mu);
    if (idx >= (uint64_t)g_cat_count) {
        pthread_mutex_unlock(&g_cat_mu);
        return 0;
    }
    const OxcLiveTitle *t = &g_cat_titles[idx];
    uint64_t f = 0;
    if (t->owned) f |= 1u;
    if (t->is_recent) f |= 2u;
    if (t->has_launch_id) f |= 4u;
    if (t->is_gamepass) f |= 8u;
    if (t->is_byog_only) f |= 16u;
    pthread_mutex_unlock(&g_cat_mu);
    return f;
}

uint64_t oxc_catalog_prioritize_cover(uint64_t idx) {
    pthread_mutex_lock(&g_cat_mu);
    if (idx < (uint64_t)g_cat_count) {
        /* State 2 means the texture was handed to the UI once and later evicted
           from the bounded GPU pool; re-fetch it (fast path hits the disk cache). */
        if (g_cat_titles[idx].cover_state == 2) {
            g_cat_titles[idx].cover_state = 0;
        }
        if (g_cat_titles[idx].cover_state == 0) {
            g_cat_titles[idx].priority = 100000 + (++g_cat_prio_seq);
        }
    }
    pthread_mutex_unlock(&g_cat_mu);
    return 1u;
}

uint64_t oxc_catalog_take_cover(uint64_t idx, uint8_t *dst, uint64_t dst_cap) {
    if (!dst || dst_cap < OXC_COVER_SIZE) return 0;
    pthread_mutex_lock(&g_cat_mu);
    if (idx >= (uint64_t)g_cat_count || g_cat_titles[idx].cover_state != 1 || !g_cat_titles[idx].cover_rgba) {
        pthread_mutex_unlock(&g_cat_mu);
        return 0;
    }
    memcpy(dst, g_cat_titles[idx].cover_rgba, OXC_COVER_SIZE);
    free(g_cat_titles[idx].cover_rgba);
    g_cat_titles[idx].cover_rgba = NULL;
    g_cat_titles[idx].cover_state = 2;
    if (g_cat_staged_covers > 0) g_cat_staged_covers--;
    pthread_mutex_unlock(&g_cat_mu);
    return OXC_COVER_SIZE;
}

/* -------------------------------------------------------------------------
 * Manual GitHub Releases Update Check (never auto-downloads)
 * ------------------------------------------------------------------------- */

static pthread_mutex_t g_upd_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_upd_status = 0; /* 0=idle, 1=checking, 2=done, 3=error */
static bool g_upd_beta = true;
static char g_upd_tag[64] = "";
static char g_upd_url[256] = "https://github.com/DarkevilPT/open-xCloud/releases";
static char g_upd_changelog[384] = "";

static bool oxc_upd_ci_contains(const char *hay, const char *needle) {
    if (!needle || !*needle) return true;
    size_t nl = strlen(needle);
    for (const char *p = hay; *p; ++p) {
        size_t i = 0;
        while (i < nl && p[i] &&
               tolower((unsigned char)p[i]) == tolower((unsigned char)needle[i])) i++;
        if (i == nl) return true;
    }
    return false;
}

static size_t oxc_upd_utf8_floor(const char *s, size_t len) {
    while (len > 0 && ((unsigned char)s[len] & 0xC0) == 0x80) len--;
    return len;
}

static bool oxc_upd_is_emoji(unsigned cp) {
    if (cp == 0xFE0F || cp == 0x200D || cp == 0x20E3) return true;
    if (cp >= 0x1F000 && cp <= 0x1FAFF) return true;
    if (cp >= 0x2600 && cp <= 0x27BF) return true;
    if (cp >= 0xE0020 && cp <= 0xE007F) return true;
    return false;
}

/* Flattens a GitHub release body into one ticker line: headings and bullets joined by " • ",
 * inline markup removed, and the trailing Install section dropped. */
static void oxc_md_to_ticker(const char *md, char *out, size_t cap) {
    if (!out || cap == 0) return;
    out[0] = '\0';
    if (!md || !*md) return;
    size_t limit = cap > 4 ? cap - 4 : 0;
    size_t used = 0;
    bool truncated = false;
    const char *p = md;
    while (*p) {
        const char *nl = strchr(p, '\n');
        const char *line_end = nl ? nl : p + strlen(p);
        const char *a = p;
        const char *b = line_end;
        while (a < b && (*a == ' ' || *a == '\t' || *a == '\r')) a++;
        while (b > a && (b[-1] == ' ' || b[-1] == '\t' || b[-1] == '\r')) b--;
        if (a < b) {
            char line[1024];
            size_t ll = (size_t)(b - a);
            if (ll >= sizeof(line)) ll = oxc_upd_utf8_floor(a, sizeof(line) - 1);
            memcpy(line, a, ll);
            line[ll] = '\0';
            bool heading = line[0] == '#';
            if (heading && oxc_upd_ci_contains(line, "install")) break;
            char *q = line;
            if (heading) {
                while (*q == '#') q++;
                while (*q == ' ' || *q == '\t') q++;
            } else if ((q[0] == '-' || q[0] == '*' || q[0] == '+') && (q[1] == ' ' || q[1] == '\t')) {
                q += 2;
                while (*q == ' ' || *q == '\t') q++;
            }
            char clean[1024];
            size_t cl = 0;
            size_t ci = 0;
            for (; q[ci] && cl + 1 < sizeof(clean); ) {
                char c = q[ci];
                if (c == '*' && q[ci + 1] == '*') { ci += 2; continue; }
                if (c == '_' && q[ci + 1] == '_') { ci += 2; continue; }
                if (c == '`') { ci++; continue; }
                if (c == '[') {
                    const char *close = strchr(q + ci + 1, ']');
                    if (close && close[1] == '(') {
                        const char *paren = strchr(close + 1, ')');
                        if (paren) {
                            size_t tlen = (size_t)(close - (q + ci + 1));
                            if (cl + tlen < sizeof(clean)) {
                                memcpy(clean + cl, q + ci + 1, tlen);
                                cl += tlen;
                            }
                            ci = (size_t)(paren - q) + 1;
                            continue;
                        }
                    }
                }
                unsigned char uc = (unsigned char)c;
                if (uc >= 0x80) {
                    size_t seq = 1;
                    unsigned cp = uc;
                    if ((uc & 0xE0) == 0xC0 && q[ci + 1]) {
                        seq = 2;
                        cp = ((unsigned)(uc & 0x1F) << 6) | ((unsigned char)q[ci + 1] & 0x3F);
                    } else if ((uc & 0xF0) == 0xE0 && q[ci + 1] && q[ci + 2]) {
                        seq = 3;
                        cp = ((unsigned)(uc & 0x0F) << 12) | (((unsigned char)q[ci + 1] & 0x3F) << 6) |
                             ((unsigned char)q[ci + 2] & 0x3F);
                    } else if ((uc & 0xF8) == 0xF0 && q[ci + 1] && q[ci + 2] && q[ci + 3]) {
                        seq = 4;
                        cp = ((unsigned)(uc & 0x07) << 18) | (((unsigned char)q[ci + 1] & 0x3F) << 12) |
                             (((unsigned char)q[ci + 2] & 0x3F) << 6) | ((unsigned char)q[ci + 3] & 0x3F);
                    }
                    if (oxc_upd_is_emoji(cp)) { ci += seq; continue; }
                    if (cl + seq < sizeof(clean)) {
                        memcpy(clean + cl, q + ci, seq);
                        cl += seq;
                    }
                    ci += seq;
                    continue;
                }
                clean[cl++] = c;
                ci++;
            }
            if (q[ci] != '\0' && cl > 0) cl = oxc_upd_utf8_floor(clean, cl);
            while (cl > 0 && (clean[cl - 1] == ' ' || clean[cl - 1] == '\t')) clean[--cl] = '\0';
            clean[cl] = '\0';
            char *cs = clean;
            while (*cs == ' ' || *cs == '\t') cs++;
            size_t csl = strlen(cs);
            if (csl > 0) {
                if (cs != clean) memmove(clean, cs, csl + 1);
                cl = csl;
            } else {
                cl = 0;
            }
            if (cl > 0) {
                const char *sep = used > 0 ? " \xE2\x80\xA2 " : "";
                size_t seplen = strlen(sep);
                if (used + seplen + cl > limit) {
                    size_t avail = limit > used ? limit - used : 0;
                    if (avail > seplen) {
                        memcpy(out + used, sep, seplen);
                        used += seplen;
                        size_t take = limit - used;
                        if (take > cl) take = cl;
                        memcpy(out + used, clean, take);
                        used += take;
                    } else if (avail > 0) {
                        memcpy(out + used, clean, avail);
                        used += avail;
                    }
                    out[used] = '\0';
                    truncated = true;
                    break;
                }
                memcpy(out + used, sep, seplen);
                used += seplen;
                memcpy(out + used, clean, cl);
                used += cl;
                out[used] = '\0';
            }
        }
        if (!nl) break;
        p = nl + 1;
    }
    if (truncated) {
        used = oxc_upd_utf8_floor(out, used);
        if (used + 3 < cap) {
            memcpy(out + used, "\xE2\x80\xA6", 3);
            out[used + 3] = '\0';
        } else {
            out[used] = '\0';
        }
    }
}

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
    char *raw_body = (char *)calloc(1, 16384);
    char *changelog = (char *)calloc(1, sizeof(g_upd_changelog));
    const char *s = (const char *)resp.data;
    const char *e = s + resp.len;
    oxc_json_find_string_in_span(s, e, "tag_name", tag, sizeof(tag));
    oxc_json_find_string_in_span(s, e, "html_url", html_url, sizeof(html_url));
    if (raw_body && changelog &&
        oxc_json_find_string_in_span(s, e, "body", raw_body, 16384)) {
        oxc_md_to_ticker(raw_body, changelog, sizeof(g_upd_changelog));
    }
    free(resp.data);

    pthread_mutex_lock(&g_upd_mu);
    if (tag[0]) {
        snprintf(g_upd_tag, sizeof(g_upd_tag), "%s", tag);
        snprintf(g_upd_url, sizeof(g_upd_url), "%s", html_url);
        snprintf(g_upd_changelog, sizeof(g_upd_changelog), "%s", changelog ? changelog : "");
        g_upd_status = 2;
    } else {
        g_upd_status = 3;
    }
    pthread_mutex_unlock(&g_upd_mu);
    free(raw_body);
    free(changelog);
    return NULL;
}

uint64_t oxc_update_check(uint64_t beta) {
    pthread_mutex_lock(&g_upd_mu);
    if (g_upd_status == 1) {
        pthread_mutex_unlock(&g_upd_mu);
        return 1u;
    }
    g_upd_beta = (beta != 0);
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
    const char *src = "";
    switch (field) {
        case 0: src = g_upd_tag; break;
        case 1: src = g_upd_url; break;
        case 2: src = g_upd_changelog; break;
        default: src = ""; break;
    }
    size_t n = strlen(src);
    if (n > cap) n = (size_t)cap;
    if (out && n > 0) memcpy(out, src, n);
    pthread_mutex_unlock(&g_upd_mu);
    return (uint64_t)n;
}

uint64_t oxc_is_december(void) {
    time_t now = time(NULL);
    struct tm lt;
    if (!localtime_r(&now, &lt)) return 0u;
    return lt.tm_mon == 11 ? 1u : 0u;
}
