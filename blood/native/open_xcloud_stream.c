#define _GNU_SOURCE
#include "open_xcloud_internal.h"

#include <ctype.h>
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <math.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

#include <rtc/rtc.h>
#include <opus/opus.h>
#include <libavcodec/avcodec.h>
#include <libavutil/imgutils.h>
#include <libavutil/opt.h>
#include <libswscale/swscale.h>

/* -------------------------------------------------------------------------
 * Stream Status Codes
 * ------------------------------------------------------------------------- */
#define OXC_ST_IDLE        0
#define OXC_ST_REQUESTING  1
#define OXC_ST_PROVISION   2
#define OXC_ST_NEGOTIATING 3
#define OXC_ST_STREAMING   4
#define OXC_ST_ERROR       5
#define OXC_ST_ENDED       6

/* xCloud Input Button Bits (exact Android InputPacketSerializer.kt) */
#define OXC_BTN_NEXUS          2u
#define OXC_BTN_MENU           4u
#define OXC_BTN_VIEW           8u
#define OXC_BTN_A              16u
#define OXC_BTN_B              32u
#define OXC_BTN_X              64u
#define OXC_BTN_Y              128u
#define OXC_BTN_DPAD_UP        256u
#define OXC_BTN_DPAD_DOWN      512u
#define OXC_BTN_DPAD_LEFT      1024u
#define OXC_BTN_DPAD_RIGHT     2048u
#define OXC_BTN_LEFT_SHOULDER  4096u
#define OXC_BTN_RIGHT_SHOULDER 8192u
#define OXC_BTN_LEFT_THUMB     16384u
#define OXC_BTN_RIGHT_THUMB    32768u

/* Present live video at up to 1280x720 RGBA for smooth 60fps Vulkan texture upload on ARM64 */
#define OXC_PRESENT_MAX_W 1280u
#define OXC_PRESENT_MAX_H 720u

static double oxc_now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec * 1000.0 + (double)ts.tv_nsec / 1000000.0;
}

static void oxc_make_uuid(char out[40]) {
    unsigned char b[16];
    int fd = open("/dev/urandom", O_RDONLY);
    if (fd >= 0) {
        ssize_t n = read(fd, b, sizeof(b));
        (void)n;
        close(fd);
    } else {
        uint64_t t = (uint64_t)time(NULL) ^ ((uint64_t)getpid() << 16);
        for (int i = 0; i < 16; i++) b[i] = (unsigned char)((t >> ((i % 8) * 8)) ^ (unsigned)(i * 37));
    }
    b[6] = (unsigned char)((b[6] & 0x0Fu) | 0x40u);
    b[8] = (unsigned char)((b[8] & 0x3Fu) | 0x80u);
    snprintf(out, 40,
        "%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-%02x%02x%02x%02x%02x%02x",
        b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7],
        b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]);
}

/* -------------------------------------------------------------------------
 * Dynamic Audio Output (PipeWire/PulseAudio via libpulse-simple, ALSA fallback)
 * ------------------------------------------------------------------------- */

typedef struct {
    int format;
    uint32_t rate;
    uint8_t channels;
} OxcPaSampleSpec;

typedef struct {
    uint32_t maxlength;
    uint32_t tlength;
    uint32_t prebuf;
    uint32_t minreq;
    uint32_t fragsize;
} OxcPaBufferAttr;

typedef struct {
    void *pa_lib;
    void *pa_handle;
    void *(*pa_new)(const char *, const char *, int, const char *, const char *,
                    const OxcPaSampleSpec *, const void *, const OxcPaBufferAttr *, int *);
    int (*pa_write)(void *, const void *, size_t, int *);
    void (*pa_free)(void *);

    void *alsa_lib;
    void *alsa_handle;
    int (*alsa_open)(void **, const char *, int, int);
    int (*alsa_set_params)(void *, int, int, unsigned int, unsigned int, int, unsigned int);
    long (*alsa_writei)(void *, const void *, unsigned long);
    int (*alsa_prepare)(void *);
    int (*alsa_close)(void *);
} OxcAudioOut;

static void oxc_audio_open(OxcAudioOut *a) {
    memset(a, 0, sizeof(*a));
    /* 1. Try PulseAudio / PipeWire-pulse simple API (works seamlessly on modern Linux desktops) */
    a->pa_lib = dlopen("libpulse-simple.so.0", RTLD_LAZY | RTLD_LOCAL);
    if (a->pa_lib) {
        a->pa_new = dlsym(a->pa_lib, "pa_simple_new");
        a->pa_write = dlsym(a->pa_lib, "pa_simple_write");
        a->pa_free = dlsym(a->pa_lib, "pa_simple_free");
        if (a->pa_new && a->pa_write && a->pa_free) {
            OxcPaSampleSpec ss = { 3 /* PA_SAMPLE_S16LE */, 48000u, 2u };
            OxcPaBufferAttr attr = {
                (uint32_t)-1,
                48000u * 4u / 20u, /* ~50ms target latency */
                (uint32_t)-1,
                (uint32_t)-1,
                (uint32_t)-1
            };
            int err = 0;
            a->pa_handle = a->pa_new(NULL, "open-xCloud", 1 /* PA_STREAM_PLAYBACK */,
                                     NULL, "Xbox Cloud Audio", &ss, NULL, &attr, &err);
            if (a->pa_handle) return;
        }
        dlclose(a->pa_lib);
        a->pa_lib = NULL;
    }

    /* 2. Fallback to ALSA (libasound.so.2) */
    a->alsa_lib = dlopen("libasound.so.2", RTLD_LAZY | RTLD_LOCAL);
    if (a->alsa_lib) {
        a->alsa_open = dlsym(a->alsa_lib, "snd_pcm_open");
        a->alsa_set_params = dlsym(a->alsa_lib, "snd_pcm_set_params");
        a->alsa_writei = dlsym(a->alsa_lib, "snd_pcm_writei");
        a->alsa_prepare = dlsym(a->alsa_lib, "snd_pcm_prepare");
        a->alsa_close = dlsym(a->alsa_lib, "snd_pcm_close");
        if (a->alsa_open && a->alsa_set_params && a->alsa_writei && a->alsa_close) {
            if (a->alsa_open(&a->alsa_handle, "default", 0 /* PLAYBACK */, 0) == 0) {
                /* SND_PCM_FORMAT_S16_LE=2, SND_PCM_ACCESS_RW_INTERLEAVED=3 */
                if (a->alsa_set_params(a->alsa_handle, 2, 3, 2, 48000, 1, 60000) == 0) {
                    return;
                }
                a->alsa_close(a->alsa_handle);
                a->alsa_handle = NULL;
            }
        }
        dlclose(a->alsa_lib);
        a->alsa_lib = NULL;
    }
}

static void oxc_audio_write(OxcAudioOut *a, const int16_t *pcm, int frames) {
    if (frames <= 0) return;
    if (a->pa_handle && a->pa_write) {
        int err = 0;
        a->pa_write(a->pa_handle, pcm, (size_t)frames * 2u * sizeof(int16_t), &err);
    } else if (a->alsa_handle && a->alsa_writei) {
        long w = a->alsa_writei(a->alsa_handle, pcm, (unsigned long)frames);
        if (w < 0 && a->alsa_prepare) {
            a->alsa_prepare(a->alsa_handle);
            a->alsa_writei(a->alsa_handle, pcm, (unsigned long)frames);
        }
    }
}

static void oxc_audio_close(OxcAudioOut *a) {
    if (a->pa_handle && a->pa_free) a->pa_free(a->pa_handle);
    if (a->pa_lib) dlclose(a->pa_lib);
    if (a->alsa_handle && a->alsa_close) a->alsa_close(a->alsa_handle);
    if (a->alsa_lib) dlclose(a->alsa_lib);
    memset(a, 0, sizeof(*a));
}

/* -------------------------------------------------------------------------
 * Input State (Keyboard + Linux evdev Gamepad -> 38-byte xCloud Binary Packet)
 * ------------------------------------------------------------------------- */

typedef struct {
    uint16_t key_buttons;
    int16_t key_lx;
    int16_t key_ly;
    int16_t key_rx;
    int16_t key_ry;
    uint16_t key_lt;
    uint16_t key_rt;

    uint16_t pad_buttons;
    int16_t pad_lx;
    int16_t pad_ly;
    int16_t pad_rx;
    int16_t pad_ry;
    uint16_t pad_lt;
    uint16_t pad_rt;

    bool guide_pulse;
    double guide_until_ms;
} OxcInputState;

static void oxc_write_u16_le(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFFu);
    p[1] = (uint8_t)((v >> 8) & 0xFFu);
}

static void oxc_write_i16_le(uint8_t *p, int16_t v) {
    oxc_write_u16_le(p, (uint16_t)v);
}

static void oxc_write_u32_le(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFFu);
    p[1] = (uint8_t)((v >> 8) & 0xFFu);
    p[2] = (uint8_t)((v >> 16) & 0xFFu);
    p[3] = (uint8_t)((v >> 24) & 0xFFu);
}

static void oxc_write_u32_be(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)((v >> 24) & 0xFFu);
    p[1] = (uint8_t)((v >> 16) & 0xFFu);
    p[2] = (uint8_t)((v >> 8) & 0xFFu);
    p[3] = (uint8_t)(v & 0xFFu);
}

static void oxc_write_f64_le(uint8_t *p, double v) {
    uint64_t bits = 0;
    memcpy(&bits, &v, sizeof(bits));
    for (int i = 0; i < 8; i++) p[i] = (uint8_t)((bits >> (i * 8)) & 0xFFu);
}

static int16_t oxc_clamp_axis(int32_t v) {
    if (v > 32767) return 32767;
    if (v < -32767) return -32767;
    return (int16_t)v;
}

static uint16_t oxc_clamp_trig(int32_t v) {
    if (v > 65535) return 65535;
    if (v < 0) return 0;
    return (uint16_t)v;
}

static void oxc_build_client_metadata_pkt(uint8_t out[15], uint32_t seq, double ts_ms) {
    oxc_write_u16_le(out + 0, 8u); /* REPORT_CLIENT_METADATA */
    oxc_write_u32_le(out + 2, seq);
    oxc_write_f64_le(out + 6, ts_ms);
    out[14] = 0u; /* maxTouchpoints */
}

static void oxc_build_gamepad_pkt(uint8_t out[38], uint32_t seq, double ts_ms, const OxcInputState *in) {
    uint16_t btns = (uint16_t)(in->key_buttons | in->pad_buttons);
    if (in->guide_pulse && oxc_now_ms() < in->guide_until_ms) {
        btns |= OXC_BTN_NEXUS;
    }
    int16_t lx = oxc_clamp_axis((int32_t)in->key_lx + (int32_t)in->pad_lx);
    int16_t ly = oxc_clamp_axis((int32_t)in->key_ly + (int32_t)in->pad_ly);
    int16_t rx = oxc_clamp_axis((int32_t)in->key_rx + (int32_t)in->pad_rx);
    int16_t ry = oxc_clamp_axis((int32_t)in->key_ry + (int32_t)in->pad_ry);
    uint16_t lt = oxc_clamp_trig((int32_t)in->key_lt + (int32_t)in->pad_lt);
    uint16_t rt = oxc_clamp_trig((int32_t)in->key_rt + (int32_t)in->pad_rt);

    oxc_write_u16_le(out + 0, 2u); /* REPORT_GAMEPAD */
    oxc_write_u32_le(out + 2, seq);
    oxc_write_f64_le(out + 6, ts_ms);
    out[14] = 1u; /* 1 gamepad frame */
    out[15] = 0u; /* gamepadIndex = 0 */
    oxc_write_u16_le(out + 16, btns);
    oxc_write_i16_le(out + 18, lx);
    oxc_write_i16_le(out + 20, ly);
    oxc_write_i16_le(out + 22, rx);
    oxc_write_i16_le(out + 24, ry);
    oxc_write_u16_le(out + 26, lt);
    oxc_write_u16_le(out + 28, rt);
    oxc_write_u32_le(out + 30, 1u); /* PhysicalPhysicality (LE) */
    oxc_write_u32_be(out + 34, 1u); /* VirtualPhysicality (BE — exact xCloud spec) */
}

/* -------------------------------------------------------------------------
 * Stream Session Context
 * ------------------------------------------------------------------------- */

#define OXC_MAX_LOCAL_CANDS 24
#define OXC_AU_INIT_CAP     (256u * 1024u)
#define OXC_AU_MAX_CAP      (2u * 1024u * 1024u)

typedef struct {
    char cand[512];
    char mid[32];
} OxcIceCand;

typedef struct {
    pthread_mutex_t mu;
    atomic_bool cancel;
    atomic_bool active;
    uint64_t session_id;

    int status;
    char status_msg[256];
    char error_msg[256];
    char stats_str[160];
    char codec_str[32];

    /* Request parameters */
    char title_id[64];
    char product_id[32];
    char game_name[128];
    char locale[24];
    char pref_region[32];
    int req_w;
    int req_h;
    int req_fps;
    int req_bitrate_kbps;

    /* Active GSSV session */
    char host[160];
    char gs_token[8192];
    char session_path[256];
    char device_hdr[1024];

    /* WebRTC handles (libdatachannel) */
    int pc;
    int tr_video;
    int tr_audio;
    int dc_chat;
    int dc_control;
    int dc_input;
    int dc_message;

    bool handshake_done;
    bool input_started;
    bool was_connected;
    uint32_t input_seq;
    double start_ms;
    double last_keyframe_req_ms;

    /* Local ICE candidates */
    OxcIceCand local_cands[OXC_MAX_LOCAL_CANDS];
    int local_cand_count;
    bool gathering_done;

    /* H.264 RTP depacketizer + FFmpeg decoder */
    pthread_mutex_t video_mu;
    uint8_t *au_buf;
    size_t au_len;
    size_t au_cap;
    bool fu_active;
    uint16_t last_rtp_seq;
    bool have_rtp_seq;
    uint32_t last_rtp_ts;
    bool have_rtp_ts;
    const AVCodec *av_codec;
    AVCodecContext *av_ctx;
    AVFrame *av_frame;
    AVPacket *av_pkt;
    struct SwsContext *sws;
    int sws_src_w, sws_src_h, sws_src_fmt;
    int sws_dst_w, sws_dst_h;

    /* Decoded RGBA presentation buffer */
    pthread_mutex_t frame_mu;
    uint8_t *rgba_buf;
    size_t rgba_cap;
    uint32_t frame_w;
    uint32_t frame_h;
    uint32_t src_w;
    uint32_t src_h;
    uint64_t frame_seq;
    uint64_t fps_window_frames;
    double fps_window_start_ms;
    double measured_fps;

    /* Opus audio decoder + Linux audio output */
    pthread_mutex_t audio_mu;
    OpusDecoder *opus;
    OxcAudioOut audio_out;
    bool audio_ready;

    /* Input state + evdev thread */
    pthread_mutex_t input_mu;
    OxcInputState input;
    bool input_dirty;
    bool evdev_running;
    pthread_t evdev_thread;
} OxcStreamCtx;

static pthread_mutex_t g_stream_mu = PTHREAD_MUTEX_INITIALIZER;
static OxcStreamCtx *g_stream = NULL;
static uint64_t g_stream_seq_gen = 0;
static _Atomic bool g_stream_running = false;

bool oxc_stream_is_active(void) {
    return atomic_load(&g_stream_running);
}

static void oxc_stream_set_state(OxcStreamCtx *c, int st, const char *msg, const char *err) {
    char old_msg[128];
    pthread_mutex_lock(&c->mu);
    snprintf(old_msg, sizeof(old_msg), "%s", c->status_msg);
    c->status = st;
    if (msg) snprintf(c->status_msg, sizeof(c->status_msg), "%s", msg);
    if (err) snprintf(c->error_msg, sizeof(c->error_msg), "%s", err);
    pthread_mutex_unlock(&c->mu);
    if (msg && (strcmp(old_msg, msg) != 0 || err)) {
        oxc_diag_log("stream[%d]: %s%s%s", st, msg,
                     err ? " | " : "", err ? err : "");
    } else if (err) {
        oxc_diag_log("stream[%d] error: %s", st, err);
    }
}

static bool oxc_stream_is_cancelled(OxcStreamCtx *c) {
    return atomic_load(&c->cancel);
}

/* -------------------------------------------------------------------------
 * xCloud DataChannel Control / Message / Input Protocol
 * ------------------------------------------------------------------------- */

static void oxc_dc_send_text(int dc, const char *txt) {
    if (dc <= 0 || !txt || !rtcIsOpen(dc)) return;
    /* libdatachannel: negative size = null-terminated UTF-8 string! */
    rtcSendMessage(dc, txt, -1);
}

static void oxc_dc_send_bin(int dc, const uint8_t *data, int len) {
    if (dc <= 0 || !data || len <= 0 || !rtcIsOpen(dc)) return;
    rtcSendMessage(dc, (const char *)data, len);
}

static void oxc_send_keyframe_request(OxcStreamCtx *c) {
    double now = oxc_now_ms();
    pthread_mutex_lock(&c->mu);
    if (now - c->last_keyframe_req_ms < 1200.0) {
        pthread_mutex_unlock(&c->mu);
        return;
    }
    c->last_keyframe_req_ms = now;
    int ctrl = c->dc_control;
    int vtr = c->tr_video;
    pthread_mutex_unlock(&c->mu);

    oxc_dc_send_text(ctrl, "{\"message\":\"videoKeyframeRequested\",\"ifrRequested\":true}");
    if (vtr > 0) rtcRequestKeyframe(vtr);
}

static void oxc_send_system_message(int dc, const char *target, const char *content_json) {
    char uuid[40];
    oxc_make_uuid(uuid);
    char esc_content[1024];
    oxc_json_escape(content_json, esc_content, sizeof(esc_content));
    char msg[1536];
    snprintf(msg, sizeof(msg),
        "{\"type\":\"Message\",\"content\":\"%s\",\"id\":\"%s\",\"target\":\"%s\",\"cv\":\"\"}",
        esc_content, uuid, target);
    oxc_dc_send_text(dc, msg);
}

static void oxc_authorize_control_and_gamepad(OxcStreamCtx *c) {
    int ctrl = c->dc_control;
    if (ctrl <= 0 || !rtcIsOpen(ctrl)) return;
    oxc_dc_send_text(ctrl,
        "{\"message\":\"authorizationRequest\",\"accessKey\":\"4BDB3609-C1F1-4195-9B37-FEFF45DA8B8E\"}");
    oxc_dc_send_text(ctrl,
        "{\"message\":\"gamepadChanged\",\"gamepadIndex\":0,\"wasAdded\":true}");
    oxc_send_keyframe_request(c);
}

static void oxc_send_system_config(OxcStreamCtx *c) {
    int dc = c->dc_message;
    if (dc <= 0 || !rtcIsOpen(dc)) return;

    oxc_send_system_message(dc, "/streaming/systemUi/configuration",
        "{\"version\":[0,2,0],\"systemUis\":[10]}");
    char uuid[40], install_json[128];
    oxc_make_uuid(uuid);
    snprintf(install_json, sizeof(install_json), "{\"clientAppInstallId\":\"%s\"}", uuid);
    oxc_send_system_message(dc, "/streaming/properties/clientappinstallidchanged", install_json);
    oxc_send_system_message(dc, "/streaming/characteristics/orientationchanged", "{\"orientation\":0}");
    oxc_send_system_message(dc, "/streaming/characteristics/touchinputenabledchanged", "{\"touchInputEnabled\":false}");
    oxc_send_system_message(dc, "/streaming/characteristics/clientdevicecapabilities", "{}");

    char dims[256];
    snprintf(dims, sizeof(dims),
        "{\"horizontal\":%d,\"vertical\":%d,\"preferredWidth\":%d,\"preferredHeight\":%d,"
        "\"safeAreaLeft\":0,\"safeAreaTop\":0,\"safeAreaRight\":%d,\"safeAreaBottom\":%d,"
        "\"supportsCustomResolution\":true}",
        c->req_w, c->req_h, c->req_w, c->req_h, c->req_w, c->req_h);
    oxc_send_system_message(dc, "/streaming/characteristics/dimensionschanged", dims);
}

static void oxc_start_input_channel(OxcStreamCtx *c) {
    pthread_mutex_lock(&c->mu);
    if (c->input_started || c->dc_input <= 0 || !rtcIsOpen(c->dc_input)) {
        pthread_mutex_unlock(&c->mu);
        return;
    }
    c->input_started = true;
    uint32_t seq = ++c->input_seq;
    int idc = c->dc_input;
    double ts = oxc_now_ms() - c->start_ms;
    pthread_mutex_unlock(&c->mu);

    uint8_t meta[15];
    oxc_build_client_metadata_pkt(meta, seq, ts);
    oxc_dc_send_bin(idc, meta, 15);
}

static void oxc_transmit_gamepad_now(OxcStreamCtx *c) {
    pthread_mutex_lock(&c->mu);
    if (!c->input_started || c->dc_input <= 0 || !rtcIsOpen(c->dc_input)) {
        pthread_mutex_unlock(&c->mu);
        return;
    }
    uint32_t seq = ++c->input_seq;
    int idc = c->dc_input;
    double ts = oxc_now_ms() - c->start_ms;
    pthread_mutex_unlock(&c->mu);

    pthread_mutex_lock(&c->input_mu);
    OxcInputState snap = c->input;
    c->input_dirty = false;
    pthread_mutex_unlock(&c->input_mu);

    uint8_t pkt[38];
    oxc_build_gamepad_pkt(pkt, seq, ts, &snap);
    oxc_dc_send_bin(idc, pkt, 38);
}

static void RTC_API oxc_on_message_open(int id, void *ptr) {
    (void)id; (void)ptr;
    oxc_diag_log("stream: datachannel message open");
    OxcStreamCtx *c = (OxcStreamCtx *)ptr;
    if (!c || oxc_stream_is_cancelled(c)) return;
    char uuid[40], hs[256];
    oxc_make_uuid(uuid);
    snprintf(hs, sizeof(hs),
        "{\"type\":\"Handshake\",\"version\":\"messageV1\",\"id\":\"%s\",\"cv\":\"0\"}", uuid);
    oxc_dc_send_text(id, hs);
}

static void RTC_API oxc_on_message_rx(int id, const char *message, int size, void *ptr) {
    (void)id;
    OxcStreamCtx *c = (OxcStreamCtx *)ptr;
    if (!c || !message || oxc_stream_is_cancelled(c)) return;
    size_t len = (size < 0) ? strlen(message) : (size_t)size;
    char type[64] = "";
    if (oxc_json_find_string_in_span(message, message + len, "type", type, sizeof(type))) {
        if (strcmp(type, "HandshakeAck") == 0) {
            pthread_mutex_lock(&c->mu);
            c->handshake_done = true;
            pthread_mutex_unlock(&c->mu);
            oxc_authorize_control_and_gamepad(c);
            oxc_send_system_config(c);
            oxc_start_input_channel(c);
        }
    }
}

static void RTC_API oxc_on_control_open(int id, void *ptr) {
    (void)id; (void)ptr;
    oxc_diag_log("stream: datachannel control open");
    (void)id;
    OxcStreamCtx *c = (OxcStreamCtx *)ptr;
    if (!c || oxc_stream_is_cancelled(c)) return;
    pthread_mutex_lock(&c->mu);
    bool hs = c->handshake_done;
    pthread_mutex_unlock(&c->mu);
    if (hs) oxc_authorize_control_and_gamepad(c);
}

static void RTC_API oxc_on_input_open(int id, void *ptr) {
    (void)id; (void)ptr;
    oxc_diag_log("stream: datachannel input open");
    (void)id;
    OxcStreamCtx *c = (OxcStreamCtx *)ptr;
    if (!c || oxc_stream_is_cancelled(c)) return;
    pthread_mutex_lock(&c->mu);
    bool hs = c->handshake_done;
    pthread_mutex_unlock(&c->mu);
    if (hs) oxc_start_input_channel(c);
}

/* -------------------------------------------------------------------------
 * H.264 RFC 6184 RTP Depacketizer + FFmpeg H.264 Decode + sws RGBA Output
 * ------------------------------------------------------------------------- */

static bool oxc_au_reserve(OxcStreamCtx *c, size_t extra) {
    if (c->au_len + extra > OXC_AU_MAX_CAP) {
        c->au_len = 0;
        c->fu_active = false;
        return false;
    }
    if (c->au_len + extra <= c->au_cap) return true;
    size_t ncap = c->au_cap ? c->au_cap * 2 : OXC_AU_INIT_CAP;
    while (ncap < c->au_len + extra) ncap *= 2;
    if (ncap > OXC_AU_MAX_CAP) ncap = OXC_AU_MAX_CAP;
    uint8_t *nb = (uint8_t *)realloc(c->au_buf, ncap);
    if (!nb) return false;
    c->au_buf = nb;
    c->au_cap = ncap;
    return true;
}

static void oxc_au_append(OxcStreamCtx *c, const uint8_t *data, size_t len) {
    if (len == 0 || !oxc_au_reserve(c, len)) return;
    memcpy(c->au_buf + c->au_len, data, len);
    c->au_len += len;
}

static void oxc_au_append_start_code(OxcStreamCtx *c) {
    static const uint8_t sc[4] = { 0x00, 0x00, 0x00, 0x01 };
    oxc_au_append(c, sc, 4);
}

static void oxc_decode_h264_au(OxcStreamCtx *c) {
    if (c->au_len == 0 || !c->av_ctx || !c->av_frame || !c->av_pkt) {
        c->au_len = 0;
        return;
    }
    c->av_pkt->data = c->au_buf;
    c->av_pkt->size = (int)c->au_len;

    int ret = avcodec_send_packet(c->av_ctx, c->av_pkt);
    c->au_len = 0;
    if (ret < 0) {
        oxc_send_keyframe_request(c);
        return;
    }

    while (avcodec_receive_frame(c->av_ctx, c->av_frame) == 0) {
        AVFrame *f = c->av_frame;
        if (f->width <= 0 || f->height <= 0) continue;

        int dst_w = f->width;
        int dst_h = f->height;
        if (dst_w > (int)OXC_PRESENT_MAX_W || dst_h > (int)OXC_PRESENT_MAX_H) {
            float sx = (float)OXC_PRESENT_MAX_W / (float)dst_w;
            float sy = (float)OXC_PRESENT_MAX_H / (float)dst_h;
            float sc = sx < sy ? sx : sy;
            dst_w = ((int)((float)dst_w * sc) + 1) & ~1;
            dst_h = ((int)((float)dst_h * sc) + 1) & ~1;
            if (dst_w < 2) dst_w = 2;
            if (dst_h < 2) dst_h = 2;
        }

        if (!c->sws || c->sws_src_w != f->width || c->sws_src_h != f->height ||
            c->sws_src_fmt != f->format || c->sws_dst_w != dst_w || c->sws_dst_h != dst_h) {
            if (c->sws) sws_freeContext(c->sws);
            c->sws = sws_getContext(
                f->width, f->height, (enum AVPixelFormat)f->format,
                dst_w, dst_h, AV_PIX_FMT_RGBA,
                SWS_FAST_BILINEAR, NULL, NULL, NULL
            );
            c->sws_src_w = f->width;
            c->sws_src_h = f->height;
            c->sws_src_fmt = f->format;
            c->sws_dst_w = dst_w;
            c->sws_dst_h = dst_h;
        }
        if (!c->sws) continue;

        size_t need = (size_t)dst_w * (size_t)dst_h * 4u;
        pthread_mutex_lock(&c->frame_mu);
        if (need > c->rgba_cap) {
            uint8_t *nb = (uint8_t *)realloc(c->rgba_buf, need);
            if (!nb) {
                pthread_mutex_unlock(&c->frame_mu);
                continue;
            }
            c->rgba_buf = nb;
            c->rgba_cap = need;
        }
        uint8_t *dst_planes[4] = { c->rgba_buf, NULL, NULL, NULL };
        int dst_strides[4] = { dst_w * 4, 0, 0, 0 };
        sws_scale(c->sws, (const uint8_t *const *)f->data, f->linesize, 0, f->height,
                  dst_planes, dst_strides);
        c->frame_w = (uint32_t)dst_w;
        c->frame_h = (uint32_t)dst_h;
        c->src_w = (uint32_t)f->width;
        c->src_h = (uint32_t)f->height;
        c->frame_seq++;

        double now = oxc_now_ms();
        c->fps_window_frames++;
        if (c->fps_window_start_ms <= 0.0) {
            c->fps_window_start_ms = now;
        } else if (now - c->fps_window_start_ms >= 1000.0) {
            c->measured_fps = (double)c->fps_window_frames * 1000.0 / (now - c->fps_window_start_ms);
            c->fps_window_frames = 0;
            c->fps_window_start_ms = now;
            pthread_mutex_lock(&c->mu);
            snprintf(c->stats_str, sizeof(c->stats_str), "%ux%u • %.0f FPS • %s",
                     c->src_w, c->src_h, c->measured_fps, c->codec_str[0] ? c->codec_str : "H.264");
            pthread_mutex_unlock(&c->mu);
        }
        pthread_mutex_unlock(&c->frame_mu);

        if (c->status != OXC_ST_STREAMING) {
            oxc_diag_log("stream: first video frame %ux%u", c->src_w, c->src_h);
            oxc_stream_set_state(c, OXC_ST_STREAMING, "Streaming", NULL);
        }
    }
}

static const uint8_t *oxc_strip_rtp(const uint8_t *pkt, size_t len, size_t *out_len, bool *marker, uint16_t *seq, uint32_t *ts) {
    if (len < 12) return NULL;
    uint8_t v = (pkt[0] >> 6) & 0x03u;
    if (v != 2u) return NULL;
    bool pad = (pkt[0] & 0x20u) != 0;
    bool ext = (pkt[0] & 0x10u) != 0;
    uint8_t cc = pkt[0] & 0x0Fu;
    if (marker) *marker = (pkt[1] & 0x80u) != 0;
    if (seq) *seq = (uint16_t)(((uint16_t)pkt[2] << 8) | pkt[3]);
    if (ts) *ts = ((uint32_t)pkt[4] << 24) | ((uint32_t)pkt[5] << 16) | ((uint32_t)pkt[6] << 8) | pkt[7];

    size_t hdr = 12u + (size_t)cc * 4u;
    if (hdr > len) return NULL;
    if (ext) {
        if (hdr + 4u > len) return NULL;
        uint16_t ext_words = (uint16_t)(((uint16_t)pkt[hdr + 2] << 8) | pkt[hdr + 3]);
        hdr += 4u + (size_t)ext_words * 4u;
        if (hdr > len) return NULL;
    }
    size_t end = len;
    if (pad) {
        uint8_t pad_len = pkt[len - 1];
        if (pad_len == 0 || pad_len > end - hdr) return NULL;
        end -= pad_len;
    }
    *out_len = end - hdr;
    return pkt + hdr;
}

static void RTC_API oxc_on_video_rtp(int id, const char *message, int size, void *ptr) {
    (void)id;
    OxcStreamCtx *c = (OxcStreamCtx *)ptr;
    if (!c || !message || size <= 12 || oxc_stream_is_cancelled(c)) return;

    size_t plen = 0;
    bool marker = false;
    uint16_t seq = 0;
    uint32_t ts = 0;
    const uint8_t *pay = oxc_strip_rtp((const uint8_t *)message, (size_t)size, &plen, &marker, &seq, &ts);
    if (!pay || plen < 1) return;

    pthread_mutex_lock(&c->video_mu);
    if (c->have_rtp_seq) {
        uint16_t expected = (uint16_t)(c->last_rtp_seq + 1u);
        if (seq != expected) {
            /* Packet loss or reordering: discard partial FU-A fragment and request IDR */
            c->fu_active = false;
            c->au_len = 0;
            oxc_send_keyframe_request(c);
        }
    }
    c->last_rtp_seq = seq;
    c->have_rtp_seq = true;

    if (c->have_rtp_ts && ts != c->last_rtp_ts && c->au_len > 0) {
        oxc_decode_h264_au(c);
    }
    c->last_rtp_ts = ts;
    c->have_rtp_ts = true;

    uint8_t nal_type = pay[0] & 0x1Fu;
    if (nal_type >= 1 && nal_type <= 23) {
        /* Single NAL unit */
        c->fu_active = false;
        oxc_au_append_start_code(c);
        oxc_au_append(c, pay, plen);
    } else if (nal_type == 24) {
        /* STAP-A aggregation */
        c->fu_active = false;
        size_t off = 1;
        while (off + 2 <= plen) {
            uint16_t nlen = (uint16_t)(((uint16_t)pay[off] << 8) | pay[off + 1]);
            off += 2;
            if (nlen == 0 || off + nlen > plen) break;
            oxc_au_append_start_code(c);
            oxc_au_append(c, pay + off, nlen);
            off += nlen;
        }
    } else if (nal_type == 28 && plen >= 2) {
        /* FU-A fragmentation */
        uint8_t fu_ind = pay[0];
        uint8_t fu_hdr = pay[1];
        bool start = (fu_hdr & 0x80u) != 0;
        bool end = (fu_hdr & 0x40u) != 0;
        uint8_t orig_nal = (uint8_t)((fu_ind & 0xE0u) | (fu_hdr & 0x1Fu));
        if (start) {
            c->fu_active = true;
            oxc_au_append_start_code(c);
            oxc_au_append(c, &orig_nal, 1);
            oxc_au_append(c, pay + 2, plen - 2);
        } else if (c->fu_active) {
            oxc_au_append(c, pay + 2, plen - 2);
            if (end) c->fu_active = false;
        }
    }

    if (marker && c->au_len > 0) {
        oxc_decode_h264_au(c);
    }
    pthread_mutex_unlock(&c->video_mu);
}

static void RTC_API oxc_on_audio_rtp(int id, const char *message, int size, void *ptr) {
    (void)id;
    OxcStreamCtx *c = (OxcStreamCtx *)ptr;
    if (!c || !message || size <= 12 || oxc_stream_is_cancelled(c)) return;

    size_t plen = 0;
    const uint8_t *pay = oxc_strip_rtp((const uint8_t *)message, (size_t)size, &plen, NULL, NULL, NULL);
    if (!pay || plen == 0) return;

    pthread_mutex_lock(&c->audio_mu);
    if (c->opus && c->audio_ready) {
        int16_t pcm[2880 * 2]; /* up to 60ms @ 48kHz stereo */
        int frames = opus_decode(c->opus, pay, (opus_int32)plen, pcm, 2880, 0);
        if (frames > 0) {
            oxc_audio_write(&c->audio_out, pcm, frames);
        }
    }
    pthread_mutex_unlock(&c->audio_mu);
}

/* -------------------------------------------------------------------------
 * PeerConnection Callbacks
 * ------------------------------------------------------------------------- */

static void RTC_API oxc_on_local_candidate(int pc, const char *cand, const char *mid, void *ptr) {
    (void)pc;
    OxcStreamCtx *c = (OxcStreamCtx *)ptr;
    if (!c || !cand || !cand[0] || oxc_stream_is_cancelled(c)) return;
    pthread_mutex_lock(&c->mu);
    if (c->local_cand_count < OXC_MAX_LOCAL_CANDS) {
        OxcIceCand *slot = &c->local_cands[c->local_cand_count++];
        const char *clean = (strncmp(cand, "a=", 2) == 0) ? (cand + 2) : cand;
        snprintf(slot->cand, sizeof(slot->cand), "%s", clean);
        snprintf(slot->mid, sizeof(slot->mid), "%s", (mid && mid[0]) ? mid : "0");
    }
    pthread_mutex_unlock(&c->mu);
}

static void RTC_API oxc_on_gathering_state(int pc, rtcGatheringState state, void *ptr) {
    (void)pc;
    OxcStreamCtx *c = (OxcStreamCtx *)ptr;
    if (!c) return;
    if (state == RTC_GATHERING_COMPLETE) {
        pthread_mutex_lock(&c->mu);
        c->gathering_done = true;
        pthread_mutex_unlock(&c->mu);
    }
}

static void RTC_API oxc_on_pc_state(int pc, rtcState state, void *ptr) {
    (void)pc;
    OxcStreamCtx *c = (OxcStreamCtx *)ptr;
    oxc_diag_log("stream: pc state=%d", (int)state);
    if (!c || oxc_stream_is_cancelled(c)) return;
    if (state == RTC_CONNECTED) {
        pthread_mutex_lock(&c->mu);
        c->was_connected = true;
        if (c->status < OXC_ST_STREAMING) {
            c->status = OXC_ST_STREAMING;
            snprintf(c->status_msg, sizeof(c->status_msg), "Connected — waiting for first video frame...");
        }
        pthread_mutex_unlock(&c->mu);
    } else if (state == RTC_FAILED) {
        oxc_stream_set_state(c, OXC_ST_ERROR, "Connection lost", "WebRTC peer connection failed");
    } else if (state == RTC_DISCONNECTED || state == RTC_CLOSED) {
        pthread_mutex_lock(&c->mu);
        bool was = c->was_connected;
        if (c->status != OXC_ST_ERROR) {
            c->status = was ? OXC_ST_ENDED : OXC_ST_ERROR;
            snprintf(c->status_msg, sizeof(c->status_msg), "%s",
                     was ? "Cloud game session ended" : "Stream disconnected");
        }
        pthread_mutex_unlock(&c->mu);
    }
}

/* -------------------------------------------------------------------------
 * Linux evdev Gamepad + Input Keepalive Thread
 * ------------------------------------------------------------------------- */

#define OXC_TEST_BIT(bit, arr) (((arr)[(bit) / 8] >> ((bit) % 8)) & 1)

static int oxc_open_first_gamepad(struct input_absinfo abs_info[ABS_MAX]) {
    DIR *d = opendir("/dev/input");
    if (!d) return -1;
    struct dirent *ent;
    int found = -1;
    while ((ent = readdir(d)) != NULL) {
        if (strncmp(ent->d_name, "event", 5) != 0) continue;
        char path[280];
        snprintf(path, sizeof(path), "/dev/input/%s", ent->d_name);
        int fd = open(path, O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;
        unsigned char keybits[(KEY_MAX / 8) + 1];
        memset(keybits, 0, sizeof(keybits));
        if (ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keybits)), keybits) >= 0) {
            if (OXC_TEST_BIT(BTN_SOUTH, keybits) || OXC_TEST_BIT(BTN_GAMEPAD, keybits)) {
                memset(abs_info, 0, sizeof(struct input_absinfo) * ABS_MAX);
                for (int a = 0; a < ABS_MAX; a++) {
                    ioctl(fd, EVIOCGABS(a), &abs_info[a]);
                }
                found = fd;
                break;
            }
        }
        close(fd);
    }
    closedir(d);
    return found;
}

static int16_t oxc_norm_evdev_stick(int val, const struct input_absinfo *ai, bool invert) {
    int min_v = ai->minimum;
    int max_v = ai->maximum;
    if (max_v <= min_v) { min_v = -32768; max_v = 32767; }
    float mid = 0.5f * (float)(min_v + max_v);
    float half = 0.5f * (float)(max_v - min_v);
    if (half < 1.0f) return 0;
    float norm = ((float)val - mid) / half;
    if (norm > 1.0f) norm = 1.0f;
    if (norm < -1.0f) norm = -1.0f;
    if (fabsf(norm) < 0.10f) return 0; /* 10% deadzone */
    if (invert) norm = -norm;
    return (int16_t)(norm * 32767.0f);
}

static uint16_t oxc_norm_evdev_trig(int val, const struct input_absinfo *ai) {
    int min_v = ai->minimum;
    int max_v = ai->maximum;
    if (max_v <= min_v) { min_v = 0; max_v = 255; }
    float norm = (float)(val - min_v) / (float)(max_v - min_v);
    if (norm < 0.03f) return 0;
    if (norm > 1.0f) norm = 1.0f;
    return (uint16_t)(norm * 65535.0f);
}

static void *oxc_input_and_evdev_thread(void *arg) {
    OxcStreamCtx *c = (OxcStreamCtx *)arg;
    struct input_absinfo abs_info[ABS_MAX];
    int pad_fd = -1;
    bool positional_faces = false;
    double last_scan = 0.0;
    double last_tx = 0.0;

    while (!oxc_stream_is_cancelled(c)) {
        double now = oxc_now_ms();
        if (pad_fd < 0 && now - last_scan >= 2000.0) {
            last_scan = now;
            pad_fd = oxc_open_first_gamepad(abs_info);
            positional_faces = pad_fd >= 0 && oxc_evdev_positional_faces(pad_fd);
        }

        bool changed = false;
        if (pad_fd >= 0) {
            struct pollfd pfd = { .fd = pad_fd, .events = POLLIN };
            int pr = poll(&pfd, 1, 12);
            if (pr > 0) {
                if (pfd.revents & (POLLERR | POLLHUP | POLLNVAL)) {
                    close(pad_fd);
                    pad_fd = -1;
                    pthread_mutex_lock(&c->input_mu);
                    c->input.pad_buttons = 0;
                    c->input.pad_lx = c->input.pad_ly = c->input.pad_rx = c->input.pad_ry = 0;
                    c->input.pad_lt = c->input.pad_rt = 0;
                    pthread_mutex_unlock(&c->input_mu);
                    changed = true;
                } else if (pfd.revents & POLLIN) {
                    struct input_event ev;
                    pthread_mutex_lock(&c->input_mu);
                    while (read(pad_fd, &ev, sizeof(ev)) == (ssize_t)sizeof(ev)) {
                        if (ev.type == EV_KEY) {
                            uint16_t bit = 0;
                            switch (ev.code) {
                                case BTN_SOUTH:  bit = OXC_BTN_A; break;
                                case BTN_EAST:   bit = OXC_BTN_B; break;
                                case BTN_WEST:   bit = positional_faces ? OXC_BTN_X : OXC_BTN_Y; break;
                                case BTN_NORTH:  bit = positional_faces ? OXC_BTN_Y : OXC_BTN_X; break;
                                case BTN_TL:     bit = OXC_BTN_LEFT_SHOULDER; break;
                                case BTN_TR:     bit = OXC_BTN_RIGHT_SHOULDER; break;
                                case BTN_SELECT: bit = OXC_BTN_VIEW; break;
                                case BTN_START:  bit = OXC_BTN_MENU; break;
                                case BTN_MODE:   bit = OXC_BTN_NEXUS; break;
                                case BTN_THUMBL: bit = OXC_BTN_LEFT_THUMB; break;
                                case BTN_THUMBR: bit = OXC_BTN_RIGHT_THUMB; break;
                                case BTN_DPAD_UP:    bit = OXC_BTN_DPAD_UP; break;
                                case BTN_DPAD_DOWN:  bit = OXC_BTN_DPAD_DOWN; break;
                                case BTN_DPAD_LEFT:  bit = OXC_BTN_DPAD_LEFT; break;
                                case BTN_DPAD_RIGHT: bit = OXC_BTN_DPAD_RIGHT; break;
                                default: break;
                            }
                            if (bit) {
                                if (ev.value) c->input.pad_buttons |= bit;
                                else c->input.pad_buttons &= (uint16_t)~bit;
                                changed = true;
                            }
                        } else if (ev.type == EV_ABS) {
                            switch (ev.code) {
                                case ABS_X:  c->input.pad_lx = oxc_norm_evdev_stick(ev.value, &abs_info[ABS_X], false); changed = true; break;
                                case ABS_Y:  c->input.pad_ly = oxc_norm_evdev_stick(ev.value, &abs_info[ABS_Y], true); changed = true; break;
                                case ABS_RX: c->input.pad_rx = oxc_norm_evdev_stick(ev.value, &abs_info[ABS_RX], false); changed = true; break;
                                case ABS_RY: c->input.pad_ry = oxc_norm_evdev_stick(ev.value, &abs_info[ABS_RY], true); changed = true; break;
                                case ABS_Z:  c->input.pad_lt = oxc_norm_evdev_trig(ev.value, &abs_info[ABS_Z]); changed = true; break;
                                case ABS_RZ: c->input.pad_rt = oxc_norm_evdev_trig(ev.value, &abs_info[ABS_RZ]); changed = true; break;
                                case ABS_HAT0X:
                                    c->input.pad_buttons &= (uint16_t)~(OXC_BTN_DPAD_LEFT | OXC_BTN_DPAD_RIGHT);
                                    if (ev.value < 0) c->input.pad_buttons |= OXC_BTN_DPAD_LEFT;
                                    else if (ev.value > 0) c->input.pad_buttons |= OXC_BTN_DPAD_RIGHT;
                                    changed = true;
                                    break;
                                case ABS_HAT0Y:
                                    c->input.pad_buttons &= (uint16_t)~(OXC_BTN_DPAD_UP | OXC_BTN_DPAD_DOWN);
                                    if (ev.value < 0) c->input.pad_buttons |= OXC_BTN_DPAD_UP;
                                    else if (ev.value > 0) c->input.pad_buttons |= OXC_BTN_DPAD_DOWN;
                                    changed = true;
                                    break;
                                default: break;
                            }
                        }
                    }
                    pthread_mutex_unlock(&c->input_mu);
                }
            }
        } else {
            struct timespec ts = { 0, 12 * 1000 * 1000L };
            nanosleep(&ts, NULL);
        }

        pthread_mutex_lock(&c->input_mu);
        bool dirty = c->input_dirty;
        if (c->input.guide_pulse && now >= c->input.guide_until_ms) {
            c->input.guide_pulse = false;
            dirty = true;
        }
        pthread_mutex_unlock(&c->input_mu);

        /* Report at 60 Hz even while a button is held: the service can drop a stale hold. */
        if (c->input_started && (changed || dirty || (now - last_tx >= 16.0))) {
            oxc_transmit_gamepad_now(c);
            last_tx = now;
        }
    }

    if (pad_fd >= 0) close(pad_fd);
    return NULL;
}

/* -------------------------------------------------------------------------
 * GSSV Signaling Helpers (v5/sessions/cloud/play, /state, /connect, /sdp, /ice)
 * ------------------------------------------------------------------------- */

static bool oxc_gssv_http_to(
    const OxcStreamCtx *c,
    const char *method,
    const char *path,
    const char *body,
    const char *extra_hdr,
    bool keep_err,
    long timeout_sec,
    OxcBuf *out,
    long *http_code
) {
    char url[512];
    snprintf(url, sizeof(url), "https://%s/%s", c->host, path);
    char *auth = (char *)malloc(8400);
    if (!auth) return false;
    snprintf(auth, 8400, "Authorization: Bearer %s", c->gs_token);

    const char *hdrs[6];
    int hi = 0;
    hdrs[hi++] = auth;
    hdrs[hi++] = "x-gssv-client: XboxComBrowser";
    hdrs[hi++] = "Accept: application/json";
    if (c->device_hdr[0]) hdrs[hi++] = c->device_hdr;
    if (extra_hdr) hdrs[hi++] = extra_hdr;
    hdrs[hi] = NULL;

    bool ok = oxc_curl_request_ex(url, method, body,
                                  body ? "application/json; charset=utf-8" : NULL,
                                  hdrs, 1024 * 1024, timeout_sec, keep_err, out, http_code);
    free(auth);
    return ok;
}

static bool oxc_gssv_http(
    const OxcStreamCtx *c,
    const char *method,
    const char *path,
    const char *body,
    const char *extra_hdr,
    bool keep_err,
    OxcBuf *out,
    long *http_code
) {
    return oxc_gssv_http_to(c, method, path, body, extra_hdr, keep_err, 15L, out, http_code);
}

static bool oxc_gssv_poll_200(
    OxcStreamCtx *c,
    const char *path,
    int max_attempts,
    double max_wait_ms,
    const char *label,
    long *last_code,
    OxcBuf *out
) {
    long code_seen = 0;
    double started_ms = oxc_now_ms();
    for (int i = 0; i < max_attempts; i++) {
        if (oxc_stream_is_cancelled(c) || (max_wait_ms > 0.0 && oxc_now_ms() - started_ms >= max_wait_ms)) {
            if (last_code) *last_code = code_seen;
            return false;
        }
        long code = 0;
        bool ok = oxc_gssv_http_to(c, "GET", path, NULL, NULL, true, 6L, out, &code);
        code_seen = code;
        if (ok && code == 200 && out->data && out->len > 0) {
            if (last_code) *last_code = code;
            return true;
        }
        if (!ok && code != 0 && code != 204) {
            if (last_code) *last_code = code;
            return false;
        }
        free(out->data);
        out->data = NULL;
        out->len = 0;
        if (label && i > 0 && (i % 6) == 0) {
            char pmsg[192];
            snprintf(pmsg, sizeof(pmsg), "%s (%lds, HTTP %ld)...",
                     label, (long)((i * 500L) / 1000L), code_seen);
            oxc_stream_set_state(c, OXC_ST_NEGOTIATING, pmsg, NULL);
        }
        for (int w = 0; w < 5 && !oxc_stream_is_cancelled(c); w++) {
            struct timespec ts = { 0, 100 * 1000 * 1000L };
            nanosleep(&ts, NULL);
        }
    }
    if (last_code) *last_code = code_seen;
    return false;
}

static int oxc_sdp_mid_index(const char *sdp, const char *mid) {
    if (!sdp || !mid || !mid[0]) return 0;
    int idx = 0;
    bool in_media = false;
    int cur_idx = 0;
    const char *p = sdp;
    while (p && *p) {
        const char *nl = strchr(p, '\n');
        size_t ll = nl ? (size_t)(nl - p) : strlen(p);
        if (ll >= 2 && p[0] == 'm' && p[1] == '=') {
            cur_idx = idx++;
            in_media = true;
        } else if (in_media && ll >= 6 && strncmp(p, "a=mid:", 6) == 0) {
            char cur[32];
            size_t ml = ll - 6;
            while (ml > 0 && (p[6 + ml - 1] == '\r' || p[6 + ml - 1] == ' ')) ml--;
            if (ml >= sizeof(cur)) ml = sizeof(cur) - 1;
            memcpy(cur, p + 6, ml);
            cur[ml] = '\0';
            if (strcmp(cur, mid) == 0) return cur_idx;
        }
        if (!nl) break;
        p = nl + 1;
    }
    return cur_idx;
}

static int oxc_add_xcloud_video_track(int pc) {
    static const char *video_sdp =
        "m=video 9 UDP/TLS/RTP/SAVPF 100 101 102 104 106\r\n"
        "c=IN IP4 0.0.0.0\r\n"
        "a=mid:1\r\n"
        "a=recvonly\r\n"
        "a=rtcp-mux\r\n"
        "a=rtpmap:100 H264/90000\r\n"
        "a=rtcp-fb:100 nack\r\n"
        "a=rtcp-fb:100 nack pli\r\n"
        "a=rtcp-fb:100 goog-remb\r\n"
        "a=fmtp:100 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=640033\r\n"
        "a=rtpmap:101 H264/90000\r\n"
        "a=rtcp-fb:101 nack\r\n"
        "a=rtcp-fb:101 nack pli\r\n"
        "a=rtcp-fb:101 goog-remb\r\n"
        "a=fmtp:101 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=64002a\r\n"
        "a=rtpmap:102 H264/90000\r\n"
        "a=rtcp-fb:102 nack\r\n"
        "a=rtcp-fb:102 nack pli\r\n"
        "a=rtcp-fb:102 goog-remb\r\n"
        "a=fmtp:102 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=4d0033\r\n"
        "a=rtpmap:104 H264/90000\r\n"
        "a=rtcp-fb:104 nack\r\n"
        "a=rtcp-fb:104 nack pli\r\n"
        "a=rtcp-fb:104 goog-remb\r\n"
        "a=fmtp:104 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42e01f\r\n"
        "a=rtpmap:106 H264/90000\r\n"
        "a=rtcp-fb:106 nack\r\n"
        "a=rtcp-fb:106 nack pli\r\n"
        "a=rtcp-fb:106 goog-remb\r\n"
        "a=fmtp:106 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42001f\r\n";
    return rtcAddTrack(pc, video_sdp);
}

static void oxc_munge_sdp_bitrate(const char *in_sdp, int bitrate_kbps, char *out_sdp, size_t cap) {
    /* Collect H264 payload types inside the video section (Android parity). */
    char h264[16][8];
    int nh264 = 0;
    bool scan_video = false;
    const char *scan = in_sdp;
    while (*scan && nh264 < 16) {
        const char *nl = strchr(scan, '\n');
        size_t ll = nl ? (size_t)(nl - scan) : strlen(scan);
        if (ll >= 8 && strncmp(scan, "m=video ", 8) == 0) {
            scan_video = true;
        } else if (ll >= 2 && strncmp(scan, "m=", 2) == 0) {
            scan_video = false;
        } else if (scan_video && ll > 9 && strncmp(scan, "a=rtpmap:", 9) == 0) {
            const char *pt = scan + 9;
            const char *q = pt;
            while (*q >= '0' && *q <= '9') q++;
            size_t pn = (size_t)(q - pt);
            if (pn > 0 && pn < 8 && strncmp(q, " H264/", 6) == 0) {
                memcpy(h264[nh264], pt, pn);
                h264[nh264][pn] = '\0';
                nh264++;
            }
        }
        if (!nl) break;
        scan = nl + 1;
    }

    size_t o = 0;
    bool in_video = false;
    bool inserted = false;
    const char *p = in_sdp;
    while (*p && o + 64 < cap) {
        const char *nl = strchr(p, '\n');
        size_t ll = nl ? (size_t)(nl - p) : strlen(p);
        size_t clean = ll;
        while (clean > 0 && p[clean - 1] == '\r') clean--;

        if (strncmp(p, "m=video ", 8) == 0) {
            in_video = true;
            inserted = false;
            if (nh264 > 0) {
                char line[2048];
                size_t ln = clean < sizeof(line) - 1 ? clean : sizeof(line) - 1;
                memcpy(line, p, ln);
                line[ln] = '\0';
                size_t ends[3];
                int t = 0;
                size_t i = 0;
                while (i < ln && t < 3) {
                    while (i < ln && line[i] != ' ') i++;
                    ends[t++] = i;
                    if (i < ln) i++;
                }
                if (t == 3) {
                    size_t head = ends[2];
                    char prio[256] = "";
                    size_t po = 0;
                    char rest[1024] = "";
                    size_t ro = 0;
                    while (i < ln) {
                        size_t st = i;
                        while (i < ln && line[i] != ' ') i++;
                        size_t tl = i - st;
                        if (tl > 0 && tl < 8) {
                            bool is_h = false;
                            for (int k = 0; k < nh264; k++) {
                                if (strlen(h264[k]) == tl && strncmp(line + st, h264[k], tl) == 0) {
                                    is_h = true;
                                    break;
                                }
                            }
                            if (is_h && po + tl + 2 < sizeof(prio)) {
                                if (po > 0) prio[po++] = ' ';
                                memcpy(prio + po, line + st, tl);
                                po += tl;
                                prio[po] = '\0';
                            } else if (!is_h && ro + tl + 2 < sizeof(rest)) {
                                if (ro > 0) rest[ro++] = ' ';
                                memcpy(rest + ro, line + st, tl);
                                ro += tl;
                                rest[ro] = '\0';
                            }
                        } else if (tl > 0 && ro + tl + 2 < sizeof(rest)) {
                            if (ro > 0) rest[ro++] = ' ';
                            memcpy(rest + ro, line + st, tl);
                            ro += tl;
                            rest[ro] = '\0';
                        }
                        if (i < ln) i++;
                    }
                    if (po > 0 && ro > 0) {
                        o += (size_t)snprintf(out_sdp + o, cap - o, "%.*s %s %s\r\n",
                                              (int)head, line, prio, rest);
                    } else {
                        o += (size_t)snprintf(out_sdp + o, cap - o, "%.*s\r\n", (int)ln, line);
                    }
                } else if (o + clean + 2 < cap) {
                    memcpy(out_sdp + o, p, clean);
                    o += clean;
                    out_sdp[o++] = '\r';
                    out_sdp[o++] = '\n';
                }
            } else if (o + clean + 2 < cap) {
                memcpy(out_sdp + o, p, clean);
                o += clean;
                out_sdp[o++] = '\r';
                out_sdp[o++] = '\n';
            }
        } else if (strncmp(p, "m=", 2) == 0) {
            in_video = false;
            if (o + clean + 2 < cap) {
                memcpy(out_sdp + o, p, clean);
                o += clean;
                out_sdp[o++] = '\r';
                out_sdp[o++] = '\n';
            }
        } else if (in_video && strncmp(p, "b=AS:", 5) == 0) {
            if (bitrate_kbps > 0) {
                o += (size_t)snprintf(out_sdp + o, cap - o, "b=AS:%d\r\n", bitrate_kbps);
                inserted = true;
            } else if (o + clean + 2 < cap) {
                memcpy(out_sdp + o, p, clean);
                o += clean;
                out_sdp[o++] = '\r';
                out_sdp[o++] = '\n';
            }
        } else {
            if (o + clean + 2 < cap) {
                memcpy(out_sdp + o, p, clean);
                o += clean;
                out_sdp[o++] = '\r';
                out_sdp[o++] = '\n';
            }
            if (bitrate_kbps > 0 && in_video && !inserted && strncmp(p, "c=", 2) == 0) {
                o += (size_t)snprintf(out_sdp + o, cap - o, "b=AS:%d\r\n", bitrate_kbps);
                inserted = true;
            }
        }
        if (!nl) break;
        p = nl + 1;
    }
    out_sdp[o] = '\0';
}

/* -------------------------------------------------------------------------
 * Main Stream Lifecycle Worker Thread
 * ------------------------------------------------------------------------- */

static void oxc_session_track_path(char *out, size_t cap) {
    out[0] = '\0';
    char dir[512] = "";
    if (!oxc_get_home_sub("XDG_CONFIG_HOME", ".config", "open-xcloud", dir, sizeof(dir))) return;
    snprintf(out, cap, "%s/active_sessions.txt", dir);
}

static void oxc_session_track_append(const char *host, const char *path) {
    char fpath[640];
    oxc_session_track_path(fpath, sizeof(fpath));
    if (!fpath[0] || !host || !path || !host[0] || !path[0]) return;
    FILE *f = fopen(fpath, "a");
    if (!f) return;
    fprintf(f, "%s %s\n", host, path);
    fclose(f);
}

static void oxc_session_track_clear(void) {
    char fpath[640];
    oxc_session_track_path(fpath, sizeof(fpath));
    if (!fpath[0]) return;
    FILE *f = fopen(fpath, "w");
    if (f) fclose(f);
}

/* Delete sessions left behind by a previous crash so they do not hold the cloud slot
   and block new launches behind "WaitingForResources". */
static void oxc_session_cleanup_stale(OxcStreamCtx *c) {
    char fpath[640];
    oxc_session_track_path(fpath, sizeof(fpath));
    if (!fpath[0] || access(fpath, R_OK) != 0) return;
    size_t rlen = 0;
    uint8_t *raw = oxc_read_entire_file(fpath, &rlen);
    if (!raw) return;
    char saved_host[160];
    snprintf(saved_host, sizeof(saved_host), "%s", c->host);
    const char *p = (const char *)raw;
    const char *end = p + rlen;
    while (p < end) {
        const char *nl = memchr(p, '\n', (size_t)(end - p));
        size_t ll = nl ? (size_t)(nl - p) : (size_t)(end - p);
        char line[300];
        if (ll >= sizeof(line)) ll = sizeof(line) - 1;
        memcpy(line, p, ll);
        line[ll] = '\0';
        char *sp = strchr(line, ' ');
        if (sp) {
            *sp = '\0';
            char *sess = sp + 1;
            while (*sess == '/') sess++;
            if (line[0] && sess[0]) {
                snprintf(c->host, sizeof(c->host), "%s", line);
                OxcBuf del;
                long dc = 0;
                oxc_gssv_http(c, "DELETE", sess, NULL, NULL, false, &del, &dc);
                free(del.data);
                oxc_diag_log("stream: cleaned stale session %s on %s (http=%ld)", sess, line, dc);
            }
        }
        if (!nl) break;
        p = nl + 1;
    }
    free(raw);
    snprintf(c->host, sizeof(c->host), "%s", saved_host);
    oxc_session_track_clear();
}

static void oxc_stream_cleanup_resources(OxcStreamCtx *c) {
    atomic_store(&c->cancel, true);

    if (c->evdev_running) {
        pthread_join(c->evdev_thread, NULL);
        c->evdev_running = false;
    }

    /* Delete cloud session on server cleanly */
    if (c->session_path[0] && c->host[0] && c->gs_token[0]) {
        OxcBuf dummy;
        long code = 0;
        oxc_gssv_http(c, "DELETE", c->session_path, NULL, NULL, false, &dummy, &code);
        free(dummy.data);
    }
    oxc_session_track_clear();

    if (c->dc_chat > 0) { rtcDeleteDataChannel(c->dc_chat); c->dc_chat = 0; }
    if (c->dc_control > 0) { rtcDeleteDataChannel(c->dc_control); c->dc_control = 0; }
    if (c->dc_input > 0) { rtcDeleteDataChannel(c->dc_input); c->dc_input = 0; }
    if (c->dc_message > 0) { rtcDeleteDataChannel(c->dc_message); c->dc_message = 0; }
    if (c->tr_video > 0) { rtcDeleteTrack(c->tr_video); c->tr_video = 0; }
    if (c->tr_audio > 0) { rtcDeleteTrack(c->tr_audio); c->tr_audio = 0; }
    if (c->pc > 0) {
        rtcClosePeerConnection(c->pc);
        rtcDeletePeerConnection(c->pc);
        c->pc = 0;
    }

    pthread_mutex_lock(&c->audio_mu);
    if (c->audio_ready) {
        oxc_audio_close(&c->audio_out);
        c->audio_ready = false;
    }
    if (c->opus) {
        opus_decoder_destroy(c->opus);
        c->opus = NULL;
    }
    pthread_mutex_unlock(&c->audio_mu);

    pthread_mutex_lock(&c->video_mu);
    if (c->sws) { sws_freeContext(c->sws); c->sws = NULL; }
    if (c->av_frame) { av_frame_free(&c->av_frame); }
    if (c->av_pkt) { av_packet_free(&c->av_pkt); }
    if (c->av_ctx) { avcodec_free_context(&c->av_ctx); }
    free(c->au_buf);
    c->au_buf = NULL;
    c->au_len = c->au_cap = 0;
    pthread_mutex_unlock(&c->video_mu);

    atomic_store(&c->active, false);
}

static void *oxc_stream_worker(void *arg) {
    OxcStreamCtx *c = (OxcStreamCtx *)arg;
    c->start_ms = oxc_now_ms();
    snprintf(c->codec_str, sizeof(c->codec_str), "H.264");

    /* 1. Retrieve & refresh GSSV session auth */
    int64_t exp_at = 0;
    if (!oxc_auth_get_session(c->host, sizeof(c->host), c->gs_token, sizeof(c->gs_token), NULL, 0, &exp_at)) {
        oxc_stream_set_state(c, OXC_ST_ERROR, "Not signed in", "Sign in with your Xbox account to stream.");
        atomic_store(&c->active, false);
        return NULL;
    }
    if (exp_at > 0 && exp_at <= (int64_t)time(NULL) + 90) {
        oxc_stream_set_state(c, OXC_ST_REQUESTING, "Refreshing Xbox Cloud session token...", NULL);
        oxc_auth_refresh_gs_token(c->host, sizeof(c->host), c->gs_token, sizeof(c->gs_token));
    }

    oxc_session_cleanup_stale(c);

    char fallback_host[160];
    snprintf(fallback_host, sizeof(fallback_host), "%s", c->host);
    if (c->pref_region[0] && strcmp(c->pref_region, "auto") != 0) {
        snprintf(c->host, sizeof(c->host), "%s.core.gssv-play-prod.xboxlive.com", c->pref_region);
    } else {
        char working_host[160] = "";
        if (oxc_catalog_get_working_host(working_host, sizeof(working_host)) && working_host[0]) {
            snprintf(c->host, sizeof(c->host), "%s", working_host);
        }
    }

    /* 2. Start cloud session (POST /v5/sessions/cloud/play) */
    const char *os_name = (c->req_h <= 720) ? "android"
                         : (c->req_h <= 1080 ? "tizen" : "windows");
    snprintf(c->device_hdr, sizeof(c->device_hdr),
        "X-MS-Device-Info: {\"appInfo\":{\"env\":{\"clientAppId\":\"www.xbox.com\","
        "\"clientAppType\":\"browser\",\"clientAppVersion\":\"26.1.97\","
        "\"clientSdkVersion\":\"10.3.7\",\"httpEnvironment\":\"prod\",\"sdkInstallId\":\"\"}},"
        "\"dev\":{\"os\":{\"name\":\"%s\",\"ver\":\"22631.2715\",\"platform\":\"desktop\"},"
        "\"hw\":{\"make\":\"Microsoft\",\"model\":\"unknown\",\"sdktype\":\"web\"},"
        "\"browser\":{\"browserName\":\"chrome\",\"browserVersion\":\"140.0.3485.54\"},"
        "\"displayInfo\":{\"dimensions\":{\"widthInPixels\":4096,\"heightInPixels\":2160},"
        "\"pixelDensity\":{\"dpiX\":1,\"dpiY\":1}}}}",
        os_name);

    time_t now_tz = time(NULL);
    struct tm ltm;
    localtime_r(&now_tz, &ltm);
    long tz_offset_min = ltm.tm_gmtoff / 60;

    char client_session_id[40];
    oxc_make_uuid(client_session_id);
    char play_body[1024];
    snprintf(play_body, sizeof(play_body),
        "{\"titleId\":\"%s\",\"systemUpdateGroup\":\"\",\"clientSessionId\":\"%s\","
        "\"settings\":{\"nanoVersion\":\"V3;WebrtcTransport.dll\",\"enableOptionalDataCollection\":false,"
        "\"enableTextToSpeech\":false,\"magnifier\":false,\"highContrast\":0,\"locale\":\"%s\","
        "\"useIceConnection\":false,\"timezoneOffsetMinutes\":%ld,\"sdkType\":\"web\",\"osName\":\"%s\"},"
        "\"serverId\":\"\",\"fallbackRegionNames\":[]}",
        c->title_id, client_session_id, c->locale[0] ? c->locale : "en-US", tz_offset_min, os_name);

    char host_try[4][160];
    int n_try = 0;
    snprintf(host_try[n_try++], 160, "%s", c->host);
    if (fallback_host[0] && strcmp(fallback_host, c->host) != 0 && n_try < 4) {
        snprintf(host_try[n_try++], 160, "%s", fallback_host);
    }
    const char *region_hosts[2] = {
        "xgpuweb.gssv-play-prod.xboxlive.com",
        "xgpuwebf2p.gssv-play-prod.xboxlive.com"
    };
    for (int ri = 0; ri < 2 && n_try < 4; ri++) {
        bool dup = false;
        for (int k = 0; k < n_try; k++) {
            if (strcmp(host_try[k], region_hosts[ri]) == 0) { dup = true; break; }
        }
        if (!dup) snprintf(host_try[n_try++], 160, "%s", region_hosts[ri]);
    }

    bool provisioned = false;
    bool fatal = false;
    char fatal_title[96] = "Session start failed";
    char last_err[512] = "";
    char *prefetched_lpt = NULL;

    for (int hi = 0; hi < n_try && !provisioned && !fatal && !oxc_stream_is_cancelled(c); hi++) {
        snprintf(c->host, sizeof(c->host), "%s", host_try[hi]);
        c->session_path[0] = '\0';

        oxc_stream_set_state(c, OXC_ST_REQUESTING, "Requesting Xbox Cloud console...", NULL);
        oxc_diag_log("stream: POST play host=%s titleId=%s locale=%s res=%dx%d fps=%d bitrate=%d",
                     c->host, c->title_id, c->locale, c->req_w, c->req_h, c->req_fps, c->req_bitrate_kbps);
        OxcBuf play_resp;
        long code = 0;
        bool play_ok = oxc_gssv_http(c, "POST", "v5/sessions/cloud/play", play_body, NULL, true, &play_resp, &code);
        oxc_diag_log("stream: POST play host=%s ok=%d http=%ld", c->host, play_ok ? 1 : 0, code);
        if (!play_ok || !play_resp.data) {
            if (play_resp.data && play_resp.len > 0) {
                char msg[192] = "";
                oxc_json_find_string_in_span((const char *)play_resp.data,
                                             (const char *)play_resp.data + play_resp.len,
                                             "message", msg, sizeof(msg));
                if (strstr((const char *)play_resp.data, "NoEntitlement")) {
                    oxc_entitlement_record(c->product_id, c->title_id, false);
                    snprintf(fatal_title, sizeof(fatal_title), "No entitlement");
                    snprintf(last_err, sizeof(last_err), "Account does not have entitlement for this game (Game Pass or ownership required).");
                    fatal = true;
                } else if (msg[0]) {
                    snprintf(last_err, sizeof(last_err), "Cloud session rejected on %s (HTTP %ld): %s", c->host, code, msg);
                } else {
                    snprintf(last_err, sizeof(last_err), "Failed to start cloud session on %s (HTTP %ld)", c->host, code);
                }
            } else {
                snprintf(last_err, sizeof(last_err), "Could not reach %s (HTTP %ld)", c->host, code);
            }
            free(play_resp.data);
            continue;
        }

        char raw_path[256] = "";
        oxc_json_find_string_in_span((const char *)play_resp.data,
                                     (const char *)play_resp.data + play_resp.len,
                                     "sessionPath", raw_path, sizeof(raw_path));
        free(play_resp.data);
        const char *sp = raw_path;
        while (*sp == '/') sp++;
        snprintf(c->session_path, sizeof(c->session_path), "%s", sp);
        if (!c->session_path[0]) {
            snprintf(last_err, sizeof(last_err), "Server returned no sessionPath from %s", c->host);
            continue;
        }
        oxc_session_track_append(c->host, c->session_path);
        if (!prefetched_lpt) {
            prefetched_lpt = (char *)calloc(1, 4096);
            if (prefetched_lpt && !oxc_auth_fetch_msal_transfer_token(prefetched_lpt, 4096)) {
                free(prefetched_lpt);
                prefetched_lpt = NULL;
            }
        }

        /* 3. Poll /state until Provisioned (handling WaitingForResources & ReadyToConnect MSAL LPT) */
        oxc_stream_set_state(c, OXC_ST_PROVISION, "Provisioning cloud console...", NULL);
        bool msal_sent = false;
        char state_path[300], connect_path[300];
        snprintf(state_path, sizeof(state_path), "%s/state", c->session_path);
        snprintf(connect_path, sizeof(connect_path), "%s/connect", c->session_path);

        double queue_started = 0.0;
        bool retry_this = false;
        for (int poll_i = 0; poll_i < 600 && !oxc_stream_is_cancelled(c); poll_i++) {
            OxcBuf st_resp;
            long sc = 0;
            bool state_ok = oxc_gssv_http(c, "GET", state_path, NULL, NULL, true, &st_resp, &sc) && st_resp.data;
            if (state_ok) {
                const char *ss = (const char *)st_resp.data;
                const char *se = ss + st_resp.len;
                char st_str[64] = "";
                oxc_json_find_string_in_span(ss, se, "state", st_str, sizeof(st_str));

                if (strcmp(st_str, "Provisioned") == 0) {
                    free(st_resp.data);
                    provisioned = true;
                    oxc_entitlement_record(c->product_id, c->title_id, true);
                    break;
                } else if (strcmp(st_str, "ReadyToConnect") == 0) {
                    free(st_resp.data);
                    if (!msal_sent) {
                        msal_sent = true;
                        oxc_stream_set_state(c, OXC_ST_PROVISION, "Authorizing cloud session (MSAL connect)...", NULL);
                        char *lpt = prefetched_lpt;
                        prefetched_lpt = NULL;
                        if (!lpt) lpt = (char *)calloc(1, 4096);
                        if (!lpt || !lpt[0]) {
                            if (lpt && !oxc_auth_fetch_msal_transfer_token(lpt, 4096)) lpt[0] = '\0';
                        }
                        if (!lpt || !lpt[0]) {
                            free(lpt);
                            snprintf(fatal_title, sizeof(fatal_title), "Authorization failed");
                            snprintf(last_err, sizeof(last_err), "Could not mint MSAL console transfer token.");
                            fatal = true;
                            break;
                        }
                        char *esc_lpt = (char *)malloc(8192);
                        char *conn_body = (char *)malloc(8400);
                        if (esc_lpt && conn_body) {
                            oxc_json_escape(lpt, esc_lpt, 8192);
                            snprintf(conn_body, 8400, "{\"userToken\":\"%s\"}", esc_lpt);
                            OxcBuf cr;
                            long cc = 0;
                            oxc_gssv_http(c, "POST", connect_path, conn_body, NULL, true, &cr, &cc);
                            oxc_diag_log("stream: POST connect http=%ld", cc);
                            free(cr.data);
                        }
                        free(esc_lpt);
                        free(conn_body);
                        free(lpt);
                    } else {
                        oxc_stream_set_state(c, OXC_ST_PROVISION, "Finalizing cloud console...", NULL);
                    }
                } else if (strcmp(st_str, "WaitingForResources") == 0) {
                    int64_t wait_s = 0;
                    oxc_json_find_int64_in_span(ss, se, "waitingTimes", &wait_s);
                    free(st_resp.data);
                    if (queue_started <= 0.0) queue_started = oxc_now_ms();
                    double qsec = (oxc_now_ms() - queue_started) / 1000.0;
                    char hshort[40];
                    snprintf(hshort, sizeof(hshort), "%s", c->host);
                    char *hdot = strchr(hshort, '.');
                    if (hdot) *hdot = '\0';
                    char qmsg[220];
                    if (wait_s > 0) {
                        snprintf(qmsg, sizeof(qmsg), "Waiting in Xbox Cloud queue on %s (~%llds, %lds elapsed)...",
                                 hshort, (long long)wait_s, (long)qsec);
                    } else {
                        snprintf(qmsg, sizeof(qmsg), "Waiting for Xbox Cloud hardware on %s (%lds)...",
                                 hshort, (long)qsec);
                    }
                    oxc_stream_set_state(c, OXC_ST_PROVISION, qmsg, NULL);
                    /* A queue that reports no wait time and does not move: try another host. */
                    if (wait_s <= 0 && qsec >= 35.0 && hi + 1 < n_try) {
                        snprintf(last_err, sizeof(last_err), "No cloud hardware was offered on %s after %lds.", c->host, (long)qsec);
                        retry_this = true;
                        break;
                    }
                } else if (strcmp(st_str, "Failed") == 0) {
                    char msg[200] = "";
                    oxc_json_find_string_in_span(ss, se, "message", msg, sizeof(msg));
                    if (strstr(ss, "NoEntitlement")) {
                        oxc_entitlement_record(c->product_id, c->title_id, false);
                        snprintf(msg, sizeof(msg), "Account does not have entitlement for this title.");
                    }
                    free(st_resp.data);
                    snprintf(fatal_title, sizeof(fatal_title), "Cloud session failed");
                    snprintf(last_err, sizeof(last_err), "%s", msg[0] ? msg : "Xbox Cloud session failed to provision.");
                    fatal = true;
                    break;
                } else {
                    free(st_resp.data);
                    char pmsg[160];
                    snprintf(pmsg, sizeof(pmsg), "Provisioning (%s)...", st_str[0] ? st_str : "starting");
                    oxc_stream_set_state(c, OXC_ST_PROVISION, pmsg, NULL);
                }
            } else {
                free(st_resp.data);
            }

            for (int w = 0; w < 2 && !oxc_stream_is_cancelled(c); w++) {
                struct timespec ts = { 0, 100 * 1000 * 1000L };
                nanosleep(&ts, NULL);
            }
        }

        if (provisioned || fatal || oxc_stream_is_cancelled(c)) break;

        if (!retry_this) {
            snprintf(last_err, sizeof(last_err), "Timed out waiting for cloud console on %s.", c->host);
        }
        oxc_diag_log("stream: giving up host=%s (%s), trying next host", c->host, last_err);
        /* Drop the session that never got hardware before trying the next host. */
        if (c->session_path[0]) {
            OxcBuf del;
            long dc = 0;
            oxc_gssv_http(c, "DELETE", c->session_path, NULL, NULL, false, &del, &dc);
            free(del.data);
            c->session_path[0] = '\0';
            oxc_session_track_clear();
        }
    }

    free(prefetched_lpt);
    if (!provisioned || oxc_stream_is_cancelled(c)) {
        if (!oxc_stream_is_cancelled(c)) {
            oxc_stream_set_state(c, OXC_ST_ERROR,
                                 fatal_title[0] ? fatal_title : "Timed out waiting for cloud console",
                                 last_err[0] ? last_err : "Session provisioning timed out.");
        }
        oxc_stream_cleanup_resources(c);
        return NULL;
    }

    /* 4. Initialize FFmpeg H.264 decoder & Opus audio decoder */
    oxc_stream_set_state(c, OXC_ST_NEGOTIATING, "Initializing H.264 & Opus decoders...", NULL);
    pthread_mutex_lock(&c->video_mu);
    c->av_codec = avcodec_find_decoder(AV_CODEC_ID_H264);
    if (c->av_codec) {
        c->av_ctx = avcodec_alloc_context3(c->av_codec);
        if (c->av_ctx) {
            c->av_ctx->flags |= AV_CODEC_FLAG_LOW_DELAY;
            c->av_ctx->flags2 |= AV_CODEC_FLAG2_FAST;
            c->av_ctx->thread_count = 2;
            c->av_ctx->thread_type = FF_THREAD_SLICE;
            if (avcodec_open2(c->av_ctx, c->av_codec, NULL) < 0) {
                avcodec_free_context(&c->av_ctx);
            }
        }
        c->av_frame = av_frame_alloc();
        c->av_pkt = av_packet_alloc();
    }
    pthread_mutex_unlock(&c->video_mu);

    if (!c->av_ctx || !c->av_frame || !c->av_pkt) {
        oxc_stream_set_state(c, OXC_ST_ERROR, "Video decoder error", "Failed to initialize H.264 decoder.");
        oxc_stream_cleanup_resources(c);
        return NULL;
    }

    pthread_mutex_lock(&c->audio_mu);
    int opus_err = 0;
    c->opus = opus_decoder_create(48000, 2, &opus_err);
    oxc_audio_open(&c->audio_out);
    c->audio_ready = (c->audio_out.pa_handle != NULL || c->audio_out.alsa_handle != NULL);
    pthread_mutex_unlock(&c->audio_mu);

    /* 5. Create libdatachannel WebRTC PeerConnection, Tracks, and 4 DataChannels */
    oxc_stream_set_state(c, OXC_ST_NEGOTIATING, "Creating WebRTC offer...", NULL);
    rtcInitLogger(RTC_LOG_WARNING, NULL);

    rtcConfiguration rcfg;
    memset(&rcfg, 0, sizeof(rcfg));
    rcfg.iceServers = NULL;
    rcfg.iceServersCount = 0;
    rcfg.disableAutoNegotiation = true;
    rcfg.enableIceTcp = false;
    rcfg.mtu = 1280;

    c->pc = rtcCreatePeerConnection(&rcfg);
    if (c->pc <= 0) {
        oxc_stream_set_state(c, OXC_ST_ERROR, "WebRTC error", "Failed to create PeerConnection.");
        oxc_stream_cleanup_resources(c);
        return NULL;
    }
    rtcSetUserPointer(c->pc, c);
    rtcSetLocalCandidateCallback(c->pc, oxc_on_local_candidate);
    rtcSetGatheringStateChangeCallback(c->pc, oxc_on_gathering_state);
    rtcSetStateChangeCallback(c->pc, oxc_on_pc_state);

    /* Audio receive track first, as the Xbox web client orders its media sections. */
    rtcTrackInit ainit;
    memset(&ainit, 0, sizeof(ainit));
    ainit.direction = RTC_DIRECTION_SENDRECV;
    ainit.codec = RTC_CODEC_OPUS;
    ainit.payloadType = 111;
    ainit.ssrc = 2u;
    ainit.mid = "0";
    ainit.name = "audio";
    ainit.profile = "minptime=10;useinbandfec=1;stereo=1";
    c->tr_audio = rtcAddTrackEx(c->pc, &ainit);
    if (c->tr_audio > 0) {
        rtcSetUserPointer(c->tr_audio, c);
        rtcChainRtcpReceivingSession(c->tr_audio);
        rtcSetMessageCallback(c->tr_audio, oxc_on_audio_rtp);
    }

    /* Video receive track: offer all H.264 profiles the Xbox Cloud web client offers. */
    c->tr_video = oxc_add_xcloud_video_track(c->pc);
    if (c->tr_video <= 0) {
        rtcTrackInit vinit;
        memset(&vinit, 0, sizeof(vinit));
        vinit.direction = RTC_DIRECTION_RECVONLY;
        vinit.codec = RTC_CODEC_H264;
        vinit.payloadType = 102;
        vinit.ssrc = 1u;
        vinit.mid = "1";
        vinit.profile = "level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42e01f";
        c->tr_video = rtcAddTrackEx(c->pc, &vinit);
    }
    if (c->tr_video > 0) {
        rtcSetUserPointer(c->tr_video, c);
        rtcChainRtcpReceivingSession(c->tr_video);
        rtcSetMessageCallback(c->tr_video, oxc_on_video_rtp);
    }

    /* 4 xCloud DataChannels with exact Android subprotocols */
    rtcDataChannelInit dci;
    memset(&dci, 0, sizeof(dci));
    dci.protocol = "chatV1";
    c->dc_chat = rtcCreateDataChannelEx(c->pc, "chat", &dci);

    memset(&dci, 0, sizeof(dci));
    dci.protocol = "controlV1";
    c->dc_control = rtcCreateDataChannelEx(c->pc, "control", &dci);
    if (c->dc_control > 0) {
        rtcSetUserPointer(c->dc_control, c);
        rtcSetOpenCallback(c->dc_control, oxc_on_control_open);
    }

    memset(&dci, 0, sizeof(dci));
    dci.protocol = "1.0";
    c->dc_input = rtcCreateDataChannelEx(c->pc, "input", &dci);
    if (c->dc_input > 0) {
        rtcSetUserPointer(c->dc_input, c);
        rtcSetOpenCallback(c->dc_input, oxc_on_input_open);
    }

    memset(&dci, 0, sizeof(dci));
    dci.protocol = "messageV1";
    c->dc_message = rtcCreateDataChannelEx(c->pc, "message", &dci);
    if (c->dc_message > 0) {
        rtcSetUserPointer(c->dc_message, c);
        rtcSetOpenCallback(c->dc_message, oxc_on_message_open);
        rtcSetMessageCallback(c->dc_message, oxc_on_message_rx);
    }

    if (rtcSetLocalDescription(c->pc, "offer") < 0) {
        oxc_stream_set_state(c, OXC_ST_ERROR, "WebRTC offer failed", "Could not generate local SDP offer.");
        oxc_stream_cleanup_resources(c);
        return NULL;
    }

    /* The Xbox Cloud service only answers once the offer carries our network
       candidates (the browser client waits for ICE gathering before POST /sdp). */
    oxc_stream_set_state(c, OXC_ST_NEGOTIATING, "Gathering network candidates...", NULL);
    double gather_start = oxc_now_ms();
    for (int w = 0; w < 200 && !oxc_stream_is_cancelled(c); w++) {
        pthread_mutex_lock(&c->mu);
        bool gathered = c->gathering_done;
        pthread_mutex_unlock(&c->mu);
        if (gathered) break;
        if (oxc_now_ms() - gather_start >= 10000.0) break;
        struct timespec gts = { 0, 50 * 1000 * 1000L };
        nanosleep(&gts, NULL);
    }
    pthread_mutex_lock(&c->mu);
    int gathered_cands = c->local_cand_count;
    bool gathered_done = c->gathering_done;
    pthread_mutex_unlock(&c->mu);
    oxc_diag_log("stream: ICE gathering done=%d candidates=%d after %.0fms",
                 gathered_done ? 1 : 0, gathered_cands, oxc_now_ms() - gather_start);

    char *raw_offer = (char *)calloc(1, 32768);
    char *munged_offer = (char *)calloc(1, 32768);
    char *esc_offer = (char *)calloc(1, 70000);
    char *sdp_body = (char *)calloc(1, 73728);
    if (!raw_offer || !munged_offer || !esc_offer || !sdp_body) {
        free(raw_offer); free(munged_offer); free(esc_offer); free(sdp_body);
        oxc_stream_set_state(c, OXC_ST_ERROR, "Out of memory", "SDP buffer allocation failed.");
        oxc_stream_cleanup_resources(c);
        return NULL;
    }

    if (rtcGetLocalDescription(c->pc, raw_offer, 32768) < 0 || !raw_offer[0]) {
        free(raw_offer); free(munged_offer); free(esc_offer); free(sdp_body);
        oxc_stream_set_state(c, OXC_ST_ERROR, "WebRTC offer failed", "Local SDP offer was empty.");
        oxc_stream_cleanup_resources(c);
        return NULL;
    }
    snprintf(munged_offer, 32768, "%s", raw_offer);
    int local_mline[OXC_MAX_LOCAL_CANDS];
    memset(local_mline, 0, sizeof(local_mline));
    {
        pthread_mutex_lock(&c->mu);
        int nca = c->local_cand_count;
        if (nca > OXC_MAX_LOCAL_CANDS) nca = OXC_MAX_LOCAL_CANDS;
        for (int ci = 0; ci < nca; ci++) {
            local_mline[ci] = oxc_sdp_mid_index(munged_offer, c->local_cands[ci].mid);
        }
        pthread_mutex_unlock(&c->mu);
    }
    oxc_json_escape(munged_offer, esc_offer, 70000);
    if (strlen(munged_offer) >= 32760 || strlen(esc_offer) >= 68000) {
        free(raw_offer); free(munged_offer); free(esc_offer); free(sdp_body);
        oxc_stream_set_state(c, OXC_ST_ERROR, "WebRTC offer failed", "Local SDP offer was too large.");
        oxc_stream_cleanup_resources(c);
        return NULL;
    }

    /* 6. Exchange SDP with Xbox Cloud Gaming */
    oxc_stream_set_state(c, OXC_ST_NEGOTIATING, "Sending WebRTC SDP offer...", NULL);
    snprintf(sdp_body, 73728,
        "{\"messageType\":\"offer\",\"sdp\":\"%s\",\"requestId\":\"1\",\"configuration\":{"
        "\"chatConfiguration\":{\"bytesPerSample\":2,\"expectedClipDurationMs\":20,"
        "\"format\":{\"codec\":\"opus\",\"container\":\"webm\"},\"numChannels\":1,\"sampleFrequencyHz\":24000},"
        "\"chat\":{\"minVersion\":1,\"maxVersion\":1},"
        "\"control\":{\"minVersion\":1,\"maxVersion\":3},"
        "\"input\":{\"minVersion\":1,\"maxVersion\":8},"
        "\"message\":{\"minVersion\":1,\"maxVersion\":1}}}",
        esc_offer);
    free(raw_offer); free(munged_offer); free(esc_offer);

    char sdp_path[300];
    snprintf(sdp_path, sizeof(sdp_path), "%s/sdp", c->session_path);
    OxcBuf post_sdp;
    long sc = 0;
    oxc_diag_log("stream: POST /sdp offer_bytes=%zu host=%s", strlen(sdp_body), c->host);
    bool sdp_posted = oxc_gssv_http(c, "POST", sdp_path, sdp_body, NULL, true, &post_sdp, &sc);
    oxc_diag_log("stream: POST /sdp ok=%d http=%ld resp_bytes=%zu", sdp_posted ? 1 : 0, sc, post_sdp.len);
    if (post_sdp.data && post_sdp.len > 0) {
        char snip[200];
        size_t sl = post_sdp.len < sizeof(snip) - 1 ? post_sdp.len : sizeof(snip) - 1;
        memcpy(snip, post_sdp.data, sl);
        snip[sl] = '\0';
        for (size_t k = 0; k < sl; k++) if (snip[k] == '\n' || snip[k] == '\r') snip[k] = ' ';
        oxc_diag_log("stream: POST /sdp response=%s", snip);
    }
    free(sdp_body);
    if (!sdp_posted) {
        char api_msg[200] = "";
        if (post_sdp.data && post_sdp.len > 0) {
            oxc_json_find_string_in_span((const char *)post_sdp.data,
                                         (const char *)post_sdp.data + post_sdp.len,
                                         "message", api_msg, sizeof(api_msg));
        }
        free(post_sdp.data);
        char detail[320];
        if (api_msg[0]) {
            snprintf(detail, sizeof(detail), "Xbox Cloud rejected the offer (HTTP %ld): %s", sc, api_msg);
        } else {
            snprintf(detail, sizeof(detail), "Xbox Cloud rejected the offer (HTTP %ld).", sc);
        }
        oxc_stream_set_state(c, OXC_ST_ERROR, "SDP offer rejected", detail);
        oxc_stream_cleanup_resources(c);
        return NULL;
    }
    free(post_sdp.data);

    oxc_stream_set_state(c, OXC_ST_NEGOTIATING, "Waiting for Xbox Cloud SDP answer...", NULL);
    OxcBuf ans_resp;
    memset(&ans_resp, 0, sizeof(ans_resp));
    long ans_code = 0;
    bool sdp_polled = oxc_gssv_poll_200(c, sdp_path, 60, 45000.0, "Waiting for Xbox Cloud SDP answer", &ans_code, &ans_resp);
    oxc_diag_log("stream: poll /sdp ok=%d http=%ld body=%zu", sdp_polled ? 1 : 0, ans_code, ans_resp.len);
    if (!sdp_polled) {
        char api_msg[200] = "";
        if (ans_resp.data && ans_resp.len > 0) {
            oxc_json_find_string_in_span((const char *)ans_resp.data,
                                         (const char *)ans_resp.data + ans_resp.len,
                                         "message", api_msg, sizeof(api_msg));
        }
        free(ans_resp.data);
        char detail[320];
        if (api_msg[0]) {
            snprintf(detail, sizeof(detail), "No SDP answer from Xbox Cloud (HTTP %ld): %s", ans_code, api_msg);
        } else {
            snprintf(detail, sizeof(detail), "No SDP answer from Xbox Cloud (HTTP %ld).", ans_code);
        }
        oxc_stream_set_state(c, OXC_ST_ERROR, "SDP answer timeout", detail);
        oxc_stream_cleanup_resources(c);
        return NULL;
    }

    char *ex_raw = (char *)calloc(1, 32768);
    char *ans_sdp = (char *)calloc(1, 32768);
    bool got_ans = ex_raw && ans_sdp &&
        oxc_json_find_string_in_span((const char *)ans_resp.data,
                                     (const char *)ans_resp.data + ans_resp.len,
                                     "exchangeResponse", ex_raw, 32768) &&
        oxc_json_find_string_in_span(ex_raw, ex_raw + strlen(ex_raw), "sdp", ans_sdp, 32768) &&
        ans_sdp[0] != '\0';
    free(ans_resp.data);
    free(ex_raw);

    if (!got_ans) {
        free(ans_sdp);
        oxc_stream_set_state(c, OXC_ST_ERROR, "SDP answer invalid", "Xbox Cloud returned an SDP answer that could not be parsed.");
        oxc_stream_cleanup_resources(c);
        return NULL;
    }
    int srd = rtcSetRemoteDescription(c->pc, ans_sdp, "answer");
    oxc_diag_log("stream: setRemoteDescription result=%d answer_bytes=%zu", srd, strlen(ans_sdp));
    if (srd < 0) {
        free(ans_sdp);
        oxc_stream_set_state(c, OXC_ST_ERROR, "SDP answer invalid", "Could not apply Xbox Cloud SDP answer.");
        oxc_stream_cleanup_resources(c);
        return NULL;
    }
    free(ans_sdp);

    /* 7. Wait briefly for local ICE candidates and exchange ICE */
    oxc_stream_set_state(c, OXC_ST_NEGOTIATING, "Negotiating ICE network path...", NULL);
    for (int w = 0; w < 40 && !oxc_stream_is_cancelled(c); w++) {
        pthread_mutex_lock(&c->mu);
        bool ready = c->gathering_done || (c->local_cand_count > 0 && w >= 15);
        pthread_mutex_unlock(&c->mu);
        if (ready) break;
        struct timespec ts = { 0, 100 * 1000 * 1000L };
        nanosleep(&ts, NULL);
    }

    char ice_path[300];
    snprintf(ice_path, sizeof(ice_path), "%s/ice", c->session_path);

    OxcIceCand local_copy[OXC_MAX_LOCAL_CANDS];
    int local_n = 0;
    pthread_mutex_lock(&c->mu);
    local_n = c->local_cand_count;
    if (local_n > OXC_MAX_LOCAL_CANDS) local_n = OXC_MAX_LOCAL_CANDS;
    for (int ci = 0; ci < local_n; ci++) {
        local_copy[ci] = c->local_cands[ci];
    }
    pthread_mutex_unlock(&c->mu);

    size_t ice_cap = 4096 + (size_t)local_n * 800u;
    char *ice_body = (char *)calloc(1, ice_cap);
    if (ice_body) {
        size_t io = (size_t)snprintf(ice_body, ice_cap,
            "{\"messageType\":\"iceCandidate\",\"candidate\":[");
        for (int ci = 0; ci < local_n && io + 800 < ice_cap; ci++) {
            char esc_cand[1024];
            oxc_json_escape(local_copy[ci].cand, esc_cand, sizeof(esc_cand));
            const char *mid = local_copy[ci].mid[0] ? local_copy[ci].mid : "0";
            io += (size_t)snprintf(ice_body + io, ice_cap - io,
                "%s{\"candidate\":\"%s\",\"sdpMid\":\"%s\",\"sdpMLineIndex\":%d}",
                ci ? "," : "", esc_cand, mid, local_mline[ci]);
        }
        snprintf(ice_body + io, ice_cap - io, "]}");
    }

    oxc_diag_log("stream: local candidates=%d gathering_done=%d", local_n, c->gathering_done ? 1 : 0);
    OxcBuf post_ice;
    long ic = 0;
    if (ice_body) {
        oxc_gssv_http(c, "POST", ice_path, ice_body, NULL, false, &post_ice, &ic);
        free(post_ice.data);
        free(ice_body);
    }
    oxc_diag_log("stream: POST /ice http=%ld", ic);

    OxcBuf rem_ice;
    long ice_code = 0;
    bool ice_ok = oxc_gssv_poll_200(c, ice_path, 35, 25000.0, "Waiting for remote ICE candidates", &ice_code, &rem_ice);
    oxc_diag_log("stream: poll /ice ok=%d http=%ld body=%zu", ice_ok ? 1 : 0, ice_code, rem_ice.len);
    if (ice_ok) {
        char *ice_arr = (char *)calloc(1, 32768);
        if (ice_arr && oxc_json_find_string_in_span((const char *)rem_ice.data,
                                                    (const char *)rem_ice.data + rem_ice.len,
                                                    "exchangeResponse", ice_arr, 32768)) {
            const char *p = ice_arr;
            const char *end = p + strlen(ice_arr);
            while (p < end) {
                const char *ob = strchr(p, '{');
                if (!ob || ob >= end) break;
                const char *oe = oxc_json_match_brace(ob, end);
                if (!oe) break;
                char rcand[512] = "", rmid[32] = "0";
                oxc_json_find_string_in_span(ob, oe, "candidate", rcand, sizeof(rcand));
                oxc_json_find_string_in_span(ob, oe, "sdpMid", rmid, sizeof(rmid));
                if (rcand[0] && strcmp(rcand, "a=end-of-candidates") != 0 && strcmp(rcand, "end-of-candidates") != 0) {
                    const char *clean = (strncmp(rcand, "a=", 2) == 0) ? (rcand + 2) : rcand;
                    rtcAddRemoteCandidate(c->pc, clean, rmid[0] ? rmid : "0");
                }
                p = oe;
            }
        }
        free(ice_arr);
        free(rem_ice.data);
    }

    /* 8. Launch Linux evdev + keyboard input loop */
    if (pthread_create(&c->evdev_thread, NULL, oxc_input_and_evdev_thread, c) == 0) {
        c->evdev_running = true;
    }

    /* 9. Keepalive loop until cancelled or session ends */
    char ka_path[300];
    snprintf(ka_path, sizeof(ka_path), "%s/keepalive", c->session_path);
    double last_ka = oxc_now_ms();
    while (!oxc_stream_is_cancelled(c)) {
        pthread_mutex_lock(&c->mu);
        int st = c->status;
        pthread_mutex_unlock(&c->mu);
        if (st == OXC_ST_ERROR || st == OXC_ST_ENDED) break;

        double now = oxc_now_ms();
        if (now - last_ka >= 50000.0) {
            last_ka = now;
            OxcBuf kar;
            long kac = 0;
            oxc_gssv_http(c, "POST", ka_path, "{}", NULL, false, &kar, &kac);
            free(kar.data);
        }
        struct timespec ts = { 0, 100 * 1000 * 1000L };
        nanosleep(&ts, NULL);
    }

    oxc_stream_cleanup_resources(c);
    return NULL;
}

/* -------------------------------------------------------------------------
 * Public C FFI Functions Called by Blood NativeHost
 * ------------------------------------------------------------------------- */

uint64_t oxc_stream_stop(void) {
    atomic_store(&g_stream_running, false);
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *old = g_stream;
    g_stream = NULL;
    pthread_mutex_unlock(&g_stream_mu);

    if (!old) return 0u;
    atomic_store(&old->cancel, true);
    /* Wait briefly for clean worker teardown */
    for (int i = 0; i < 40 && atomic_load(&old->active); i++) {
        struct timespec ts = { 0, 50 * 1000 * 1000L };
        nanosleep(&ts, NULL);
    }
    if (!atomic_load(&old->active)) {
        free(old->rgba_buf);
        pthread_mutex_destroy(&old->mu);
        pthread_mutex_destroy(&old->video_mu);
        pthread_mutex_destroy(&old->frame_mu);
        pthread_mutex_destroy(&old->audio_mu);
        pthread_mutex_destroy(&old->input_mu);
        free(old);
    }
    return 1u;
}

uint64_t oxc_stream_start(
    const uint8_t *title_id, uint64_t tid_len,
    const uint8_t *product_id, uint64_t pid_len,
    const uint8_t *locale, uint64_t loc_len,
    const uint8_t *pref_region, uint64_t reg_len,
    uint64_t width, uint64_t height, uint64_t fps, uint64_t bitrate_kbps
) {
    oxc_stream_stop();

    if (!title_id || tid_len == 0 || tid_len >= 64) return 0u;

    OxcStreamCtx *c = (OxcStreamCtx *)calloc(1, sizeof(OxcStreamCtx));
    if (!c) return 0u;
    pthread_mutex_init(&c->mu, NULL);
    pthread_mutex_init(&c->video_mu, NULL);
    pthread_mutex_init(&c->frame_mu, NULL);
    pthread_mutex_init(&c->audio_mu, NULL);
    pthread_mutex_init(&c->input_mu, NULL);

    memcpy(c->title_id, title_id, (size_t)tid_len);
    c->title_id[tid_len] = '\0';
    if (product_id && pid_len > 0 && pid_len < sizeof(c->product_id)) {
        memcpy(c->product_id, product_id, (size_t)pid_len);
        c->product_id[pid_len] = '\0';
    }
    if (locale && loc_len > 0 && loc_len < sizeof(c->locale)) {
        memcpy(c->locale, locale, (size_t)loc_len);
        c->locale[loc_len] = '\0';
    } else {
        snprintf(c->locale, sizeof(c->locale), "en-US");
    }
    if (pref_region && reg_len > 0 && reg_len < sizeof(c->pref_region)) {
        memcpy(c->pref_region, pref_region, (size_t)reg_len);
        c->pref_region[reg_len] = '\0';
    } else {
        snprintf(c->pref_region, sizeof(c->pref_region), "auto");
    }

    c->req_w = (width >= 640 && width <= 1920) ? (int)width : 1280;
    c->req_h = (height >= 360 && height <= 1080) ? (int)height : 720;
    c->req_fps = (fps == 30) ? 30 : 60;
    c->req_bitrate_kbps = (bitrate_kbps >= 2000 && bitrate_kbps <= 25000) ? (int)bitrate_kbps : 12000;
    c->status = OXC_ST_REQUESTING;
    snprintf(c->status_msg, sizeof(c->status_msg), "Starting Xbox Cloud session...");
    atomic_store(&c->active, true);

    pthread_mutex_lock(&g_stream_mu);
    c->session_id = ++g_stream_seq_gen;
    g_stream = c;
    pthread_mutex_unlock(&g_stream_mu);
    atomic_store(&g_stream_running, true);

    pthread_t th;
    if (pthread_create(&th, NULL, oxc_stream_worker, c) == 0) {
        pthread_detach(th);
        return 1u;
    }
    atomic_store(&c->active, false);
    oxc_stream_stop();
    return 0u;
}

void oxc_stream_diag_snapshot(char *out, size_t cap) {
    if (!out || cap == 0) return;
    out[0] = '\0';
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *c = g_stream;
    if (!c) {
        snprintf(out, cap, "stream=(none)");
        pthread_mutex_unlock(&g_stream_mu);
        return;
    }
    pthread_mutex_lock(&c->mu);
    snprintf(out, cap,
        "stream=status:%d title:%s titleId:%s product:%s host:%s session:%s msg:%s error:%s stats:%s codec:%s",
        c->status,
        c->title_id, c->title_id, c->product_id,
        c->host[0] ? c->host : "-",
        c->session_path[0] ? c->session_path : "-",
        c->status_msg, c->error_msg[0] ? c->error_msg : "-",
        c->stats_str[0] ? c->stats_str : "-",
        c->codec_str[0] ? c->codec_str : "-");
    pthread_mutex_unlock(&c->mu);
    pthread_mutex_unlock(&g_stream_mu);
}

uint64_t oxc_stream_status(void) {
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *c = g_stream;
    uint64_t st = OXC_ST_IDLE;
    if (c) {
        pthread_mutex_lock(&c->mu);
        st = (uint64_t)c->status;
        pthread_mutex_unlock(&c->mu);
    }
    pthread_mutex_unlock(&g_stream_mu);
    return st;
}

uint64_t oxc_stream_get_field(uint64_t field, uint8_t *out, uint64_t cap) {
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *c = g_stream;
    uint64_t n = 0;
    if (c) {
        pthread_mutex_lock(&c->mu);
        const char *src = "";
        switch (field) {
            case 0: src = c->status_msg; break;
            case 1: src = c->error_msg; break;
            case 2: src = c->stats_str; break;
            case 3: src = c->codec_str; break;
            default: src = ""; break;
        }
        size_t sl = strlen(src);
        if (sl > cap) sl = (size_t)cap;
        if (out && sl > 0) memcpy(out, src, sl);
        n = (uint64_t)sl;
        pthread_mutex_unlock(&c->mu);
    }
    pthread_mutex_unlock(&g_stream_mu);
    return n;
}

uint64_t oxc_stream_frame_seq(void) {
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *c = g_stream;
    uint64_t seq = 0;
    if (c) {
        pthread_mutex_lock(&c->frame_mu);
        seq = c->frame_seq;
        pthread_mutex_unlock(&c->frame_mu);
    }
    pthread_mutex_unlock(&g_stream_mu);
    return seq;
}

uint64_t oxc_stream_take_frame(uint8_t *dst, uint64_t dst_cap, uint64_t *dims_out, uint64_t dims_cap) {
    if (!dst || !dims_out || dims_cap < 2) return 0u;
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *c = g_stream;
    uint64_t seq = 0;
    if (c) {
        pthread_mutex_lock(&c->frame_mu);
        if (c->rgba_buf && c->frame_w > 0 && c->frame_h > 0) {
            uint64_t need = (uint64_t)c->frame_w * (uint64_t)c->frame_h * 4u;
            if (need <= dst_cap) {
                memcpy(dst, c->rgba_buf, (size_t)need);
                dims_out[0] = (uint64_t)c->frame_w;
                dims_out[1] = (uint64_t)c->frame_h;
                seq = c->frame_seq;
            }
        }
        pthread_mutex_unlock(&c->frame_mu);
    }
    pthread_mutex_unlock(&g_stream_mu);
    return seq;
}

uint64_t oxc_stream_set_key_button(uint64_t bit, uint64_t pressed) {
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *c = g_stream;
    if (c) {
        pthread_mutex_lock(&c->input_mu);
        if (pressed) c->input.key_buttons |= (uint16_t)bit;
        else c->input.key_buttons &= (uint16_t)~bit;
        c->input_dirty = true;
        pthread_mutex_unlock(&c->input_mu);
    }
    pthread_mutex_unlock(&g_stream_mu);
    return 1u;
}

/* axis_id: 0=LX, 1=LY, 2=RX, 3=RY, 4=LT(0..65535), 5=RT(0..65535) */
uint64_t oxc_stream_set_key_axis(uint64_t axis_id, int64_t val) {
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *c = g_stream;
    if (c) {
        pthread_mutex_lock(&c->input_mu);
        switch (axis_id) {
            case 0: c->input.key_lx = oxc_clamp_axis((int32_t)val); break;
            case 1: c->input.key_ly = oxc_clamp_axis((int32_t)val); break;
            case 2: c->input.key_rx = oxc_clamp_axis((int32_t)val); break;
            case 3: c->input.key_ry = oxc_clamp_axis((int32_t)val); break;
            case 4: c->input.key_lt = oxc_clamp_trig((int32_t)val); break;
            case 5: c->input.key_rt = oxc_clamp_trig((int32_t)val); break;
            default: break;
        }
        c->input_dirty = true;
        pthread_mutex_unlock(&c->input_mu);
    }
    pthread_mutex_unlock(&g_stream_mu);
    return 1u;
}

uint64_t oxc_stream_send_guide(void) {
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *c = g_stream;
    if (c) {
        pthread_mutex_lock(&c->input_mu);
        c->input.guide_pulse = true;
        c->input.guide_until_ms = oxc_now_ms() + 140.0;
        c->input_dirty = true;
        pthread_mutex_unlock(&c->input_mu);
    }
    pthread_mutex_unlock(&g_stream_mu);
    return 1u;
}

uint64_t oxc_stream_request_keyframe(void) {
    pthread_mutex_lock(&g_stream_mu);
    OxcStreamCtx *c = g_stream;
    if (c) oxc_send_keyframe_request(c);
    pthread_mutex_unlock(&g_stream_mu);
    return 1u;
}
