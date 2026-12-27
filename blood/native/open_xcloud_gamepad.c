/*
 * Linux desktop gamepad navigation bridge.
 *
 * Reads standard evdev gamepads (Xbox, DualShock/DualSense, 8BitDo, generic
 * controllers) on a dedicated thread and injects synthetic keyboard events
 * into the Blood UI window host. The app controls the navigation context so
 * dashboard, search, overlays and in-stream playback keep distinct mappings.
 */

#include "open_xcloud_internal.h"

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

/* Exported by the Blood Linux host shell (pkg/ui/linux/shell_linux.c). */
extern uint64_t blood_ui_post_event(
    uint64_t host,
    uint64_t kind,
    uint64_t mods,
    int64_t a,
    int64_t b
);

typedef struct {
    int fd;
    int x_min;
    int x_max;
    int y_min;
    int y_max;
    int abs_x;
    int abs_y;
    int hat_x;
    int hat_y;
    uint32_t buttons;
} OxcNavPad;

#define OXC_NAV_EV_KEY      7u
#define OXC_NAV_MOD_SHIFT   2u
#define OXC_NAV_KEY_TAB     9
#define OXC_NAV_KEY_ENTER   13
#define OXC_NAV_KEY_ESCAPE  27
#define OXC_NAV_KEY_UP      63232
#define OXC_NAV_KEY_DOWN    63233
#define OXC_NAV_KEY_LEFT    63234
#define OXC_NAV_KEY_RIGHT   63235

#define OXC_CTX_OVERLAY     1u
#define OXC_CTX_SEARCH      2u
#define OXC_CTX_STREAM      4u

#define OXC_GP_UP           (1u << 0)
#define OXC_GP_DOWN         (1u << 1)
#define OXC_GP_LEFT         (1u << 2)
#define OXC_GP_RIGHT        (1u << 3)
#define OXC_GP_A            (1u << 4)
#define OXC_GP_B            (1u << 5)
#define OXC_GP_X            (1u << 6)
#define OXC_GP_Y            (1u << 7)
#define OXC_GP_LB           (1u << 8)
#define OXC_GP_RB           (1u << 9)
#define OXC_GP_START        (1u << 10)
#define OXC_GP_BACK         (1u << 11)

#define OXC_GP_DIRS (OXC_GP_UP | OXC_GP_DOWN | OXC_GP_LEFT | OXC_GP_RIGHT)

static _Atomic uint64_t g_nav_context = 0u;
static _Atomic int g_nav_started = 0;
static pthread_t g_nav_thread;

static double oxc_nav_mono_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec * 1000.0 + (double)ts.tv_nsec / 1000000.0;
}

static void oxc_nav_sleep_ms(int ms) {
    struct timespec ts;
    ts.tv_sec = ms / 1000;
    ts.tv_nsec = (long)(ms % 1000) * 1000000L;
    nanosleep(&ts, NULL);
}

static bool oxc_nav_has_bit(const unsigned char *bits, unsigned code) {
    return (bits[code / 8u] >> (code % 8u)) & 1u;
}

static bool oxc_nav_is_gamepad(int fd) {
    unsigned char evbits[(EV_MAX / 8u) + 1u];
    unsigned char keybits[(KEY_MAX / 8u) + 1u];
    memset(evbits, 0, sizeof(evbits));
    memset(keybits, 0, sizeof(keybits));
    if (ioctl(fd, EVIOCGBIT(0, sizeof(evbits)), evbits) < 0) return false;
    if (!oxc_nav_has_bit(evbits, EV_KEY)) return false;
    if (!oxc_nav_has_bit(evbits, EV_ABS)) return false;
    if (ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keybits)), keybits) < 0) return false;
    return oxc_nav_has_bit(keybits, BTN_SOUTH)
        || oxc_nav_has_bit(keybits, BTN_EAST)
        || oxc_nav_has_bit(keybits, BTN_GAMEPAD)
        || oxc_nav_has_bit(keybits, BTN_JOYSTICK);
}

static uint32_t oxc_nav_key_bit(unsigned short code) {
    switch (code) {
        case BTN_SOUTH:      return OXC_GP_A;
        case BTN_EAST:       return OXC_GP_B;
        case BTN_WEST:       return OXC_GP_X;
        case BTN_NORTH:      return OXC_GP_Y;
        case BTN_TL:         return OXC_GP_LB;
        case BTN_TR:         return OXC_GP_RB;
        case BTN_START:      return OXC_GP_START;
        case BTN_SELECT:     return OXC_GP_BACK;
        case BTN_DPAD_UP:    return OXC_GP_UP;
        case BTN_DPAD_DOWN:  return OXC_GP_DOWN;
        case BTN_DPAD_LEFT:  return OXC_GP_LEFT;
        case BTN_DPAD_RIGHT: return OXC_GP_RIGHT;
        default:             return 0u;
    }
}

static void oxc_nav_read_initial_state(OxcNavPad *pad) {
    unsigned char keybits[(KEY_MAX / 8u) + 1u];
    memset(keybits, 0, sizeof(keybits));
    if (ioctl(pad->fd, EVIOCGKEY(sizeof(keybits)), keybits) >= 0) {
        if (oxc_nav_has_bit(keybits, BTN_SOUTH)) pad->buttons |= OXC_GP_A;
        if (oxc_nav_has_bit(keybits, BTN_EAST)) pad->buttons |= OXC_GP_B;
        if (oxc_nav_has_bit(keybits, BTN_WEST)) pad->buttons |= OXC_GP_X;
        if (oxc_nav_has_bit(keybits, BTN_NORTH)) pad->buttons |= OXC_GP_Y;
        if (oxc_nav_has_bit(keybits, BTN_TL)) pad->buttons |= OXC_GP_LB;
        if (oxc_nav_has_bit(keybits, BTN_TR)) pad->buttons |= OXC_GP_RB;
        if (oxc_nav_has_bit(keybits, BTN_START)) pad->buttons |= OXC_GP_START;
        if (oxc_nav_has_bit(keybits, BTN_SELECT)) pad->buttons |= OXC_GP_BACK;
        if (oxc_nav_has_bit(keybits, BTN_DPAD_UP)) pad->buttons |= OXC_GP_UP;
        if (oxc_nav_has_bit(keybits, BTN_DPAD_DOWN)) pad->buttons |= OXC_GP_DOWN;
        if (oxc_nav_has_bit(keybits, BTN_DPAD_LEFT)) pad->buttons |= OXC_GP_LEFT;
        if (oxc_nav_has_bit(keybits, BTN_DPAD_RIGHT)) pad->buttons |= OXC_GP_RIGHT;
    }
    struct input_absinfo ai;
    if (ioctl(pad->fd, EVIOCGABS(ABS_HAT0X), &ai) == 0) pad->hat_x = ai.value;
    if (ioctl(pad->fd, EVIOCGABS(ABS_HAT0Y), &ai) == 0) pad->hat_y = ai.value;
}

static int oxc_nav_open_pad(OxcNavPad *pad) {
    DIR *dir = opendir("/dev/input");
    if (!dir) return -1;
    int found = -1;
    struct dirent *ent;
    while ((ent = readdir(dir)) != NULL) {
        if (strncmp(ent->d_name, "event", 5u) != 0) continue;
        char path[300];
        snprintf(path, sizeof(path), "/dev/input/%s", ent->d_name);
        int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        if (oxc_nav_is_gamepad(fd)) {
            found = fd;
            break;
        }
        close(fd);
    }
    closedir(dir);
    if (found < 0) return -1;

    memset(pad, 0, sizeof(*pad));
    pad->fd = found;
    pad->x_min = -32768;
    pad->x_max = 32767;
    pad->y_min = -32768;
    pad->y_max = 32767;
    struct input_absinfo ai;
    if (ioctl(found, EVIOCGABS(ABS_X), &ai) == 0) {
        pad->x_min = ai.minimum;
        pad->x_max = ai.maximum;
        pad->abs_x = ai.value;
    }
    if (ioctl(found, EVIOCGABS(ABS_Y), &ai) == 0) {
        pad->y_min = ai.minimum;
        pad->y_max = ai.maximum;
        pad->abs_y = ai.value;
    }
    oxc_nav_read_initial_state(pad);
    return 0;
}

static void oxc_nav_close_pad(OxcNavPad *pad) {
    if (pad->fd >= 0) close(pad->fd);
    pad->fd = -1;
    pad->buttons = 0u;
    pad->hat_x = 0;
    pad->hat_y = 0;
    pad->abs_x = 0;
    pad->abs_y = 0;
}

static void oxc_nav_handle_event(OxcNavPad *pad, const struct input_event *ev) {
    if (ev->type == EV_KEY) {
        uint32_t bit = oxc_nav_key_bit(ev->code);
        if (bit != 0u) {
            if (ev->value) pad->buttons |= bit;
            else pad->buttons &= ~bit;
        }
    } else if (ev->type == EV_ABS) {
        switch (ev->code) {
            case ABS_HAT0X: pad->hat_x = ev->value; break;
            case ABS_HAT0Y: pad->hat_y = ev->value; break;
            case ABS_X: pad->abs_x = ev->value; break;
            case ABS_Y: pad->abs_y = ev->value; break;
            default: break;
        }
    }
}

static uint32_t oxc_nav_pad_state(const OxcNavPad *pad) {
    uint32_t state = pad->buttons;
    if (pad->hat_y < 0) state |= OXC_GP_UP;
    else if (pad->hat_y > 0) state |= OXC_GP_DOWN;
    if (pad->hat_x < 0) state |= OXC_GP_LEFT;
    else if (pad->hat_x > 0) state |= OXC_GP_RIGHT;

    int x_half = (pad->x_max - pad->x_min) / 2;
    int y_half = (pad->y_max - pad->y_min) / 2;
    if (x_half > 0) {
        double nx = (double)(pad->abs_x - (pad->x_min + pad->x_max) / 2) / (double)x_half;
        if (nx < -0.55) state |= OXC_GP_LEFT;
        else if (nx > 0.55) state |= OXC_GP_RIGHT;
    }
    if (y_half > 0) {
        double ny = (double)(pad->abs_y - (pad->y_min + pad->y_max) / 2) / (double)y_half;
        if (ny < -0.55) state |= OXC_GP_UP;
        else if (ny > 0.55) state |= OXC_GP_DOWN;
    }
    return state;
}

static uint32_t oxc_nav_pick_direction(uint32_t state) {
    if (state & OXC_GP_UP) return OXC_GP_UP;
    if (state & OXC_GP_DOWN) return OXC_GP_DOWN;
    if (state & OXC_GP_LEFT) return OXC_GP_LEFT;
    if (state & OXC_GP_RIGHT) return OXC_GP_RIGHT;
    return 0u;
}

static void oxc_nav_post_key(uint64_t host, int32_t key, uint32_t mods) {
    if (host == 0u) return;
    (void)blood_ui_post_event(host, OXC_NAV_EV_KEY, (uint64_t)mods, (int64_t)key, 0);
}

static void oxc_nav_emit_direction(uint64_t host, uint32_t dir, bool focus_mode) {
    if (focus_mode) {
        bool reverse = dir == OXC_GP_UP || dir == OXC_GP_LEFT;
        oxc_nav_post_key(host, OXC_NAV_KEY_TAB, reverse ? OXC_NAV_MOD_SHIFT : 0u);
        return;
    }
    int32_t key = OXC_NAV_KEY_DOWN;
    if (dir == OXC_GP_UP) key = OXC_NAV_KEY_UP;
    else if (dir == OXC_GP_LEFT) key = OXC_NAV_KEY_LEFT;
    else if (dir == OXC_GP_RIGHT) key = OXC_NAV_KEY_RIGHT;
    oxc_nav_post_key(host, key, 0u);
}

static void oxc_nav_emit_pressed(uint64_t host, uint32_t pressed, bool focus_mode) {
    if ((pressed & OXC_GP_A) != 0u) {
        oxc_nav_post_key(host, OXC_NAV_KEY_ENTER, 0u);
    }
    if ((pressed & OXC_GP_B) != 0u && focus_mode) {
        oxc_nav_post_key(host, OXC_NAV_KEY_ESCAPE, 0u);
    }
    if (focus_mode) {
        if ((pressed & OXC_GP_LB) != 0u) {
            oxc_nav_post_key(host, OXC_NAV_KEY_TAB, OXC_NAV_MOD_SHIFT);
        }
        if ((pressed & OXC_GP_RB) != 0u) {
            oxc_nav_post_key(host, OXC_NAV_KEY_TAB, 0u);
        }
        if ((pressed & OXC_GP_START) != 0u) {
            oxc_nav_post_key(host, OXC_NAV_KEY_ESCAPE, 0u);
        }
        if ((pressed & OXC_GP_BACK) != 0u) {
            oxc_nav_post_key(host, OXC_NAV_KEY_ESCAPE, 0u);
        }
        return;
    }

    if ((pressed & OXC_GP_X) != 0u) {
        oxc_nav_post_key(host, 'x', 0u);
    }
    if ((pressed & OXC_GP_Y) != 0u) {
        oxc_nav_post_key(host, 'y', 0u);
    }
    if ((pressed & OXC_GP_LB) != 0u) {
        oxc_nav_post_key(host, '[', 0u);
    }
    if ((pressed & OXC_GP_RB) != 0u) {
        oxc_nav_post_key(host, ']', 0u);
    }
    if ((pressed & OXC_GP_START) != 0u) {
        oxc_nav_post_key(host, 'm', 0u);
    }
    if ((pressed & OXC_GP_BACK) != 0u) {
        oxc_nav_post_key(host, 'g', 0u);
    }
}

static void *oxc_nav_thread(void *arg) {
    uint64_t host = (uint64_t)(uintptr_t)arg;
    OxcNavPad pad;
    memset(&pad, 0, sizeof(pad));
    pad.fd = -1;

    double last_scan_ms = 0.0;
    double next_repeat_ms = 0.0;
    uint32_t prev_state = 0u;
    uint32_t hold_dir = 0u;
    bool had_focus = false;

    while (true) {
        uint64_t ctx = atomic_load(&g_nav_context);
        if ((ctx & OXC_CTX_STREAM) != 0u) {
            oxc_nav_close_pad(&pad);
            prev_state = 0u;
            hold_dir = 0u;
            had_focus = false;
            oxc_nav_sleep_ms(120);
            continue;
        }
        bool focus_mode = (ctx & (OXC_CTX_OVERLAY | OXC_CTX_SEARCH)) != 0u;
        if (focus_mode != had_focus) {
            had_focus = focus_mode;
            hold_dir = 0u;
        }

        double now_ms = oxc_nav_mono_ms();
        if (pad.fd < 0) {
            if (now_ms - last_scan_ms >= 1000.0) {
                last_scan_ms = now_ms;
                if (oxc_nav_open_pad(&pad) == 0) {
                    prev_state = 0u;
                    hold_dir = 0u;
                }
            }
            if (pad.fd < 0) {
                oxc_nav_sleep_ms(80);
                continue;
            }
        }

        struct pollfd pfd;
        pfd.fd = pad.fd;
        pfd.events = POLLIN;
        pfd.revents = 0;
        int ready = poll(&pfd, 1, 40);
        if (ready > 0) {
            if ((pfd.revents & (POLLERR | POLLHUP | POLLNVAL)) != 0) {
                oxc_nav_close_pad(&pad);
                prev_state = 0u;
                hold_dir = 0u;
                continue;
            }
            if ((pfd.revents & POLLIN) != 0) {
                struct input_event ev;
                ssize_t n;
                while ((n = read(pad.fd, &ev, sizeof(ev))) == (ssize_t)sizeof(ev)) {
                    if (ev.type != EV_SYN) oxc_nav_handle_event(&pad, &ev);
                }
                if (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK) {
                    oxc_nav_close_pad(&pad);
                    prev_state = 0u;
                    hold_dir = 0u;
                    continue;
                }
            }
        }

        now_ms = oxc_nav_mono_ms();
        uint32_t state = oxc_nav_pad_state(&pad);
        uint32_t dir = oxc_nav_pick_direction(state & OXC_GP_DIRS);
        if (dir != 0u) {
            if (dir != hold_dir) {
                oxc_nav_emit_direction(host, dir, focus_mode);
                hold_dir = dir;
                next_repeat_ms = now_ms + 380.0;
            } else if (now_ms >= next_repeat_ms) {
                oxc_nav_emit_direction(host, dir, focus_mode);
                next_repeat_ms = now_ms + 115.0;
            }
        } else {
            hold_dir = 0u;
        }

        uint32_t pressed = state & ~prev_state;
        if (pressed != 0u) {
            oxc_nav_emit_pressed(host, pressed, focus_mode);
        }
        prev_state = state;
    }
    return NULL;
}

uint64_t oxc_gamepad_start(uint64_t host) {
    if (host == 0u) return 0u;
    int expected = 0;
    if (!atomic_compare_exchange_strong(&g_nav_started, &expected, 1)) return 1u;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    int rc = pthread_create(&g_nav_thread, &attr, oxc_nav_thread, (void *)(uintptr_t)host);
    pthread_attr_destroy(&attr);
    if (rc != 0) {
        atomic_store(&g_nav_started, 0);
        return 0u;
    }
    return 1u;
}

uint64_t oxc_gamepad_set_context(uint64_t mode) {
    atomic_store(&g_nav_context, mode);
    return 1u;
}
