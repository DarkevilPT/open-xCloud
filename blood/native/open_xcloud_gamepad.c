/*
 * Linux desktop gamepad navigation bridge.
 *
 * Reads standard evdev gamepads (Xbox, DualShock/DualSense, 8BitDo, generic
 * controllers) on a dedicated thread and injects synthetic keyboard events
 * into the Blood UI window host. Buttons are posted as private-use key codes
 * that only blood/nav.blood understands, so they never type into text fields.
 * While live video plays the app pauses this bridge and the stream owns the pad.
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

#define OXC_NAV_MAX_PADS 4

typedef struct {
    int fd;
    char name[32];
    int x_min;
    int x_max;
    int y_min;
    int y_max;
    int abs_x;
    int abs_y;
    int hat_x;
    int hat_y;
    uint32_t buttons;
    uint32_t tapped;
    bool positional_faces;
} OxcNavPad;

#define OXC_NAV_EV_KEY      7u
/* Same order as open_xcloud.nav_key_of; OXC_GP_* bit n maps to code base + n. */
#define OXC_NAV_KEY_BASE    0xE100
#define OXC_NAV_KEY_COUNT   12u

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
static _Atomic uint64_t g_ui_host = 0u;
static _Atomic int g_nav_started = 0;
static pthread_t g_nav_thread;

/* Sony and Nintendo drivers report face buttons by position. Xbox-style and generic
 * pads report BTN_X (alias of BTN_NORTH) for X and BTN_Y (alias of BTN_WEST) for Y. */
bool oxc_evdev_positional_faces(int fd) {
    struct input_id id;
    if (ioctl(fd, EVIOCGID, &id) < 0) return false;
    return id.vendor == 0x054cu || id.vendor == 0x057eu;
}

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

static uint32_t oxc_nav_key_bit(const OxcNavPad *pad, unsigned short code) {
    switch (code) {
        case BTN_SOUTH:      return OXC_GP_A;
        case BTN_EAST:       return OXC_GP_B;
        case BTN_WEST:       return pad->positional_faces ? OXC_GP_X : OXC_GP_Y;
        case BTN_NORTH:      return pad->positional_faces ? OXC_GP_Y : OXC_GP_X;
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
        for (unsigned code = BTN_SOUTH; code <= BTN_DPAD_RIGHT; code++) {
            if (oxc_nav_has_bit(keybits, code)) pad->buttons |= oxc_nav_key_bit(pad, (unsigned short)code);
        }
    }
    struct input_absinfo ai;
    if (ioctl(pad->fd, EVIOCGABS(ABS_HAT0X), &ai) == 0) pad->hat_x = ai.value;
    if (ioctl(pad->fd, EVIOCGABS(ABS_HAT0Y), &ai) == 0) pad->hat_y = ai.value;
}

static bool oxc_nav_open_pad(OxcNavPad *pad, const char *name) {
    char path[64];
    snprintf(path, sizeof(path), "/dev/input/%s", name);
    int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return false;
    if (!oxc_nav_is_gamepad(fd)) {
        close(fd);
        return false;
    }

    memset(pad, 0, sizeof(*pad));
    pad->fd = fd;
    pad->positional_faces = oxc_evdev_positional_faces(fd);
    snprintf(pad->name, sizeof(pad->name), "%s", name);
    pad->x_min = -32768;
    pad->x_max = 32767;
    pad->y_min = -32768;
    pad->y_max = 32767;
    struct input_absinfo ai;
    if (ioctl(fd, EVIOCGABS(ABS_X), &ai) == 0) {
        pad->x_min = ai.minimum;
        pad->x_max = ai.maximum;
        pad->abs_x = ai.value;
    }
    if (ioctl(fd, EVIOCGABS(ABS_Y), &ai) == 0) {
        pad->y_min = ai.minimum;
        pad->y_max = ai.maximum;
        pad->abs_y = ai.value;
    }
    oxc_nav_read_initial_state(pad);
    return true;
}

static bool oxc_nav_scan_pads(OxcNavPad *pads) {
    DIR *dir = opendir("/dev/input");
    if (!dir) return false;
    bool added = false;
    struct dirent *ent;
    while ((ent = readdir(dir)) != NULL) {
        if (strncmp(ent->d_name, "event", 5u) != 0 || strlen(ent->d_name) >= sizeof(pads[0].name)) continue;
        int slot = -1;
        bool known = false;
        for (int i = 0; i < OXC_NAV_MAX_PADS; i++) {
            if (pads[i].fd < 0) {
                if (slot < 0) slot = i;
            } else if (strcmp(pads[i].name, ent->d_name) == 0) {
                known = true;
            }
        }
        if (slot < 0) break;
        if (!known && oxc_nav_open_pad(&pads[slot], ent->d_name)) added = true;
    }
    closedir(dir);
    return added;
}

static void oxc_nav_close_pad(OxcNavPad *pad) {
    if (pad->fd >= 0) close(pad->fd);
    pad->fd = -1;
    pad->buttons = 0u;
    pad->tapped = 0u;
    pad->hat_x = 0;
    pad->hat_y = 0;
    pad->abs_x = 0;
    pad->abs_y = 0;
}

static void oxc_nav_handle_event(OxcNavPad *pad, const struct input_event *ev) {
    if (ev->type == EV_KEY) {
        uint32_t bit = oxc_nav_key_bit(pad, ev->code);
        if (bit != 0u) {
            if (ev->value == 1) pad->tapped |= bit;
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

bool oxc_ui_post_key(int code) {
    uint64_t host = atomic_load(&g_ui_host);
    return host != 0u && blood_ui_post_event(host, OXC_NAV_EV_KEY, 0u, (int64_t)code, 0) != 0u;
}

static void oxc_nav_post_bits(uint64_t host, uint32_t bits) {
    for (uint32_t i = 0u; i < OXC_NAV_KEY_COUNT; i++) {
        if ((bits & (1u << i)) == 0u) continue;
        (void)blood_ui_post_event(host, OXC_NAV_EV_KEY, 0u, (int64_t)(OXC_NAV_KEY_BASE + (int)i), 0);
    }
}

static uint32_t oxc_nav_combined_state(const OxcNavPad *pads) {
    uint32_t state = 0u;
    for (int i = 0; i < OXC_NAV_MAX_PADS; i++) {
        if (pads[i].fd >= 0) state |= oxc_nav_pad_state(&pads[i]);
    }
    return state;
}

static bool oxc_nav_drain_pad(OxcNavPad *pad) {
    struct input_event ev;
    ssize_t n;
    while ((n = read(pad->fd, &ev, sizeof(ev))) == (ssize_t)sizeof(ev)) {
        if (ev.type != EV_SYN) oxc_nav_handle_event(pad, &ev);
    }
    return !(n < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR);
}

static void *oxc_nav_thread(void *arg) {
    uint64_t host = (uint64_t)(uintptr_t)arg;
    OxcNavPad pads[OXC_NAV_MAX_PADS];
    memset(pads, 0, sizeof(pads));
    for (int i = 0; i < OXC_NAV_MAX_PADS; i++) pads[i].fd = -1;

    double next_scan_ms = 0.0;
    double next_repeat_ms = 0.0;
    uint32_t prev_buttons = 0u;
    uint32_t hold_dir = 0u;

    while (true) {
        if ((atomic_load(&g_nav_context) & OXC_CTX_STREAM) != 0u) {
            for (int i = 0; i < OXC_NAV_MAX_PADS; i++) oxc_nav_close_pad(&pads[i]);
            next_scan_ms = 0.0;
            oxc_nav_sleep_ms(120);
            continue;
        }

        double now_ms = oxc_nav_mono_ms();
        if (now_ms >= next_scan_ms) {
            next_scan_ms = now_ms + 1500.0;
            if (oxc_nav_scan_pads(pads)) {
                /* Whatever is already held when a pad appears is not a new press. */
                uint32_t held = oxc_nav_combined_state(pads);
                prev_buttons = held & ~OXC_GP_DIRS;
                hold_dir = oxc_nav_pick_direction(held);
                next_repeat_ms = now_ms + 380.0;
            }
        }

        struct pollfd pfds[OXC_NAV_MAX_PADS];
        for (int i = 0; i < OXC_NAV_MAX_PADS; i++) {
            pfds[i].fd = pads[i].fd;
            pfds[i].events = POLLIN;
            pfds[i].revents = 0;
        }
        int ready = poll(pfds, OXC_NAV_MAX_PADS, hold_dir != 0u ? 15 : 120);
        for (int i = 0; ready > 0 && i < OXC_NAV_MAX_PADS; i++) {
            if (pfds[i].fd < 0 || pfds[i].revents == 0) continue;
            if ((pfds[i].revents & POLLIN) == 0 || !oxc_nav_drain_pad(&pads[i])) oxc_nav_close_pad(&pads[i]);
        }

        now_ms = oxc_nav_mono_ms();
        uint32_t state = oxc_nav_combined_state(pads);
        uint32_t tapped = 0u;
        for (int i = 0; i < OXC_NAV_MAX_PADS; i++) {
            tapped |= pads[i].tapped;
            pads[i].tapped = 0u;
        }
        uint32_t dir = oxc_nav_pick_direction(state);
        if (dir == 0u) {
            oxc_nav_post_bits(host, oxc_nav_pick_direction(tapped));
            hold_dir = 0u;
        } else if (dir != hold_dir) {
            oxc_nav_post_bits(host, dir);
            hold_dir = dir;
            next_repeat_ms = now_ms + 380.0;
        } else if (now_ms >= next_repeat_ms) {
            oxc_nav_post_bits(host, dir);
            next_repeat_ms = now_ms + 115.0;
        }

        uint32_t buttons = state & ~OXC_GP_DIRS;
        oxc_nav_post_bits(host, (buttons & ~prev_buttons) | (tapped & ~OXC_GP_DIRS));
        prev_buttons = buttons;
    }
    return NULL;
}

uint64_t oxc_gamepad_start(uint64_t host) {
    if (host == 0u) return 0u;
    atomic_store(&g_ui_host, host);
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
