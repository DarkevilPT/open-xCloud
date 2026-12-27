#include "open_xcloud_internal.h"
#include "open_xcloud_video.h"

#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include <libavcodec/avcodec.h>
#include <libswscale/swscale.h>

#define RING_SLOTS        4096u
#define SLOT_BYTES        1500u
#define MAX_MISSING       256
#define AU_MAX_BYTES      (4u * 1024u * 1024u)
#define NACK_REORDER_MS   4.0
#define NACK_RETRY_MS     35.0
#define NACK_MAX_TRIES    4
#define GIVE_UP_MS        150.0
#define KEYFRAME_RETRY_MS 250.0
#define KEYFRAME_WAIT_MS  700.0
#define BACKLOG_RESYNC    40u
#define PRESENT_SMALL_W   1280
#define PRESENT_SMALL_H   720

typedef struct {
    int64_t ext;
    uint32_t ts;
    uint16_t len;
    bool marker;
    bool key;
    bool used;
    uint8_t data[SLOT_BYTES];
} Slot;

typedef struct {
    int64_t ext;
    double since_ms;
    double sent_ms;
    int tries;
} Missing;

struct OxcVideo {
    OxcVideoHooks hooks;
    double frame_ms;
    int target_kbps;
    atomic_bool stop;
    pthread_t decode_thread;
    pthread_t convert_thread;

    /* Reorder ring, guarded by mu */
    pthread_mutex_t mu;
    pthread_cond_t arrived;
    Slot *ring;
    bool started;
    int64_t next;
    int64_t highest;
    Missing missing[MAX_MISSING];
    int missing_n;
    bool need_key;
    double need_key_since_ms;
    double last_key_req_ms;
    uint32_t backlog;

    /* RTCP state, guarded by mu */
    uint32_t ssrc;
    int64_t base_ext;
    uint32_t last_sr;
    double last_sr_ms;
    double jitter;
    double prev_transit;
    bool have_transit;
    double last_report_ms;
    uint64_t received;
    uint64_t prior_received;
    int64_t prior_expected;
    double remb_kbps;

    /* Decoder, owned by the decode thread */
    AVCodecContext *ctx;
    AVPacket *pkt;
    AVFrame *frame;
    uint8_t *au;
    size_t au_len;
    size_t au_cap;
    double over_since_ms;
    double decode_avg_ms;

    /* Decode -> convert mailbox, guarded by box_mu: only the newest picture matters */
    pthread_mutex_t box_mu;
    pthread_cond_t box_cv;
    AVFrame *box;
    bool box_full;

    /* Converted pictures: back is written, ready is newest, front belongs to the UI */
    pthread_mutex_t out_mu;
    uint8_t *buf[3];
    size_t cap[3];
    uint32_t buf_w[3], buf_h[3];
    uint64_t buf_seq[3];
    int back, ready, front;
    bool fresh;
    uint64_t seq;
    bool small;

    pthread_mutex_t stats_mu;
    OxcVideoStats st;
    double window_ms;
    uint64_t window_converted;
    uint64_t window_shown;
    int slow_display_s;
    uint64_t window_bytes;
    atomic_ullong bytes;
};

static double now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec * 1000.0 + (double)ts.tv_nsec / 1000000.0;
}

static void wait_ms(pthread_cond_t *cv, pthread_mutex_t *mu, double ms) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    ts.tv_nsec += (long)(ms * 1000000.0);
    ts.tv_sec += ts.tv_nsec / 1000000000L;
    ts.tv_nsec %= 1000000000L;
    pthread_cond_timedwait(cv, mu, &ts);
}

const uint8_t *oxc_strip_rtp(const uint8_t *pkt, size_t len, size_t *out_len, bool *marker, uint16_t *seq, uint32_t *ts) {
    if (len < 12 || (pkt[0] >> 6) != 2u) return NULL;
    if (marker) *marker = (pkt[1] & 0x80u) != 0;
    if (seq) *seq = (uint16_t)(((uint16_t)pkt[2] << 8) | pkt[3]);
    if (ts) *ts = ((uint32_t)pkt[4] << 24) | ((uint32_t)pkt[5] << 16) | ((uint32_t)pkt[6] << 8) | pkt[7];
    size_t hdr = 12u + (size_t)(pkt[0] & 0x0Fu) * 4u;
    if (hdr > len) return NULL;
    if (pkt[0] & 0x10u) {
        if (hdr + 4u > len) return NULL;
        hdr += 4u + (size_t)(((uint16_t)pkt[hdr + 2] << 8) | pkt[hdr + 3]) * 4u;
        if (hdr > len) return NULL;
    }
    size_t end = len;
    if (pkt[0] & 0x20u) {
        uint8_t pad = pkt[len - 1];
        if (pad == 0 || pad > end - hdr) return NULL;
        end -= pad;
    }
    *out_len = end - hdr;
    return pkt + hdr;
}

/* ------------------------------------------------------------------ RTCP */

static void put32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v >> 24); p[1] = (uint8_t)(v >> 16); p[2] = (uint8_t)(v >> 8); p[3] = (uint8_t)v;
}

static uint32_t get32(const uint8_t *p) {
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | p[3];
}

/* Receiver report; every feedback message rides behind one. Caller holds mu. */
static int build_rr(OxcVideo *v, uint8_t *p, double now) {
    int64_t expected = v->highest - v->base_ext + 1;
    int64_t lost = expected - (int64_t)v->received;
    if (lost < 0) lost = 0;
    if (lost > 0x7FFFFF) lost = 0x7FFFFF;
    int64_t di = expected - v->prior_expected;
    int64_t dr = (int64_t)(v->received - v->prior_received);
    uint32_t fraction = di > 0 && di > dr ? (uint32_t)(((di - dr) << 8) / di) : 0u;
    if (fraction > 255u) fraction = 255u;

    p[0] = 0x81; p[1] = 201; p[2] = 0; p[3] = 7;
    put32(p + 4, 1u);
    put32(p + 8, v->ssrc);
    put32(p + 12, (fraction << 24) | (uint32_t)lost);
    put32(p + 16, (uint32_t)v->highest);
    put32(p + 20, (uint32_t)v->jitter);
    put32(p + 24, v->last_sr);
    put32(p + 28, v->last_sr ? (uint32_t)((now - v->last_sr_ms) * 65.536) : 0u);
    return 32;
}

static int build_pli(OxcVideo *v, uint8_t *p) {
    p[0] = 0x81; p[1] = 206; p[2] = 0; p[3] = 2;
    put32(p + 4, 1u);
    put32(p + 8, v->ssrc);
    return 12;
}

static int build_remb(OxcVideo *v, uint8_t *p) {
    uint32_t mant = (uint32_t)(v->remb_kbps * 1000.0);
    uint32_t exp = 0;
    while (mant > 0x3FFFFu) { mant >>= 1; exp++; }
    p[0] = 0x8F; p[1] = 206; p[2] = 0; p[3] = 5;
    put32(p + 4, 1u);
    put32(p + 8, 0u);
    memcpy(p + 12, "REMB", 4);
    put32(p + 16, (1u << 24) | (exp << 18) | mant);
    put32(p + 20, v->ssrc);
    return 24;
}

/* Caller holds mu; returns bytes to send. */
static int build_nack(OxcVideo *v, uint8_t *p, double now) {
    uint8_t *fci = p + 12;
    int n = 0;
    for (int i = 0; i < v->missing_n && n < 32; i++) {
        Missing *m = &v->missing[i];
        if (m->tries >= NACK_MAX_TRIES) continue;
        bool due = m->tries == 0 ? now - m->since_ms >= NACK_REORDER_MS : now - m->sent_ms >= NACK_RETRY_MS;
        if (!due) continue;
        m->tries++;
        m->sent_ms = now;
        uint16_t seq = (uint16_t)m->ext;
        if (n > 0) {
            uint16_t pid = (uint16_t)((fci[(n - 1) * 4] << 8) | fci[(n - 1) * 4 + 1]);
            uint16_t d = (uint16_t)(seq - pid);
            if (d >= 1 && d <= 16) {
                uint16_t blp = (uint16_t)((fci[(n - 1) * 4 + 2] << 8) | fci[(n - 1) * 4 + 3]);
                blp |= (uint16_t)(1u << (d - 1));
                fci[(n - 1) * 4 + 2] = (uint8_t)(blp >> 8);
                fci[(n - 1) * 4 + 3] = (uint8_t)blp;
                continue;
            }
        }
        fci[n * 4] = (uint8_t)(seq >> 8);
        fci[n * 4 + 1] = (uint8_t)seq;
        fci[n * 4 + 2] = 0;
        fci[n * 4 + 3] = 0;
        n++;
    }
    if (n == 0) return 0;
    p[0] = 0x81; p[1] = 205; p[2] = 0; p[3] = (uint8_t)(2 + n);
    put32(p + 4, 1u);
    put32(p + 8, v->ssrc);
    return 12 + n * 4;
}

/* Sends whatever feedback is due. Must be called without mu. */
static void feedback_tick(OxcVideo *v) {
    uint8_t out[512];
    int len = 0;
    bool ask_key = false;
    double now = now_ms();

    pthread_mutex_lock(&v->mu);
    if (!v->started) {
        pthread_mutex_unlock(&v->mu);
        return;
    }
    int rr = build_rr(v, out, now);
    len = rr;
    len += build_nack(v, out + len, now);
    if (v->need_key && now - v->last_key_req_ms >= KEYFRAME_RETRY_MS) {
        v->last_key_req_ms = now;
        ask_key = true;
        len += build_pli(v, out + len);
    }
    if (now - v->last_report_ms >= 1000.0) {
        int64_t expected = v->highest - v->base_ext + 1;
        int64_t di = expected - v->prior_expected;
        int64_t dr = (int64_t)(v->received - v->prior_received);
        double loss = di > 0 && di > dr ? (double)(di - dr) / (double)di : 0.0;
        if (loss > 0.08) v->remb_kbps *= 0.8;
        else if (loss < 0.02) v->remb_kbps *= 1.08;
        if (v->remb_kbps < 3000.0) v->remb_kbps = 3000.0;
        if (v->remb_kbps > v->target_kbps) v->remb_kbps = v->target_kbps;
        v->last_report_ms = now;
        v->prior_expected = expected;
        v->prior_received = v->received;
        len += build_remb(v, out + len);
    }
    pthread_mutex_unlock(&v->mu);

    if (len > rr && v->hooks.send_rtcp) v->hooks.send_rtcp(v->hooks.user, out, len);
    if (ask_key) {
        pthread_mutex_lock(&v->stats_mu);
        v->st.keyframe_requests++;
        pthread_mutex_unlock(&v->stats_mu);
        if (v->hooks.request_keyframe) v->hooks.request_keyframe(v->hooks.user);
    }
}

static void on_rtcp(OxcVideo *v, const uint8_t *p, size_t len) {
    size_t off = 0;
    while (off + 8 <= len) {
        size_t n = ((size_t)((p[off + 2] << 8) | p[off + 3]) + 1u) * 4u;
        if (off + n > len) return;
        if (p[off + 1] == 200 && n >= 28) {
            pthread_mutex_lock(&v->mu);
            v->last_sr = (get32(p + off + 8) << 16) | (get32(p + off + 12) >> 16);
            v->last_sr_ms = now_ms();
            pthread_mutex_unlock(&v->mu);
        }
        off += n;
    }
}

/* ---------------------------------------------------------- Reorder ring */

static Slot *slot_at(OxcVideo *v, int64_t ext) {
    Slot *s = &v->ring[(uint64_t)ext % RING_SLOTS];
    return s->used && s->ext == ext ? s : NULL;
}

static bool payload_is_key(const uint8_t *p, size_t len) {
    uint8_t t = p[0] & 0x1Fu;
    if (t == 5 || t == 7) return true;
    if (t == 28 && len >= 2) return (p[1] & 0x80u) && ((p[1] & 0x1Fu) == 5 || (p[1] & 0x1Fu) == 7);
    if (t == 24) {
        size_t off = 1;
        while (off + 3 <= len) {
            size_t n = (size_t)((p[off] << 8) | p[off + 1]);
            uint8_t nt = p[off + 2] & 0x1Fu;
            if (nt == 5 || nt == 7) return true;
            off += 2 + n;
        }
    }
    return false;
}

static void require_key(OxcVideo *v, double now) {
    if (!v->need_key) v->need_key_since_ms = now;
    v->need_key = true;
}

static bool drop_missing(OxcVideo *v, int64_t ext, bool *asked) {
    for (int i = 0; i < v->missing_n; i++) {
        if (v->missing[i].ext != ext) continue;
        *asked = v->missing[i].tries > 0;
        memmove(&v->missing[i], &v->missing[i + 1], (size_t)(v->missing_n - i - 1) * sizeof(Missing));
        v->missing_n--;
        return true;
    }
    return false;
}

static void forget_missing_before(OxcVideo *v, int64_t ext) {
    int k = 0;
    for (int i = 0; i < v->missing_n; i++) {
        if (v->missing[i].ext >= ext) v->missing[k++] = v->missing[i];
    }
    v->missing_n = k;
}

void oxc_video_packet(OxcVideo *v, const uint8_t *data, size_t len) {
    if (!v || len < 8 || atomic_load(&v->stop)) return;
    if (data[1] >= 192 && data[1] <= 223) {
        on_rtcp(v, data, len);
        return;
    }
    size_t plen = 0;
    bool marker = false;
    uint16_t seq = 0;
    uint32_t ts = 0;
    const uint8_t *pay = oxc_strip_rtp(data, len, &plen, &marker, &seq, &ts);
    if (!pay || plen > SLOT_BYTES) return;
    atomic_fetch_add(&v->bytes, len);

    double now = now_ms();
    uint64_t recovered = 0, reordered = 0;
    pthread_mutex_lock(&v->mu);
    if (!v->started) {
        v->started = true;
        v->ssrc = get32(data + 8);
        v->base_ext = v->next = seq;
        v->highest = (int64_t)seq - 1;
        v->last_report_ms = now - 1000.0;
        v->need_key_since_ms = now;
        v->last_key_req_ms = now;
    }
    int64_t ext = v->highest + (int16_t)(uint16_t)(seq - (uint16_t)v->highest);
    if (ext - v->highest > 2000 || ext >= v->next + (int64_t)RING_SLOTS) {
        /* The sender jumped or we fell hopelessly behind: restart from here. */
        v->next = ext;
        v->base_ext = ext;
        v->highest = ext - 1;
        v->received = v->prior_received = 0;
        v->prior_expected = 0;
        v->missing_n = 0;
        require_key(v, now);
    }
    Slot *s = &v->ring[(uint64_t)ext % RING_SLOTS];
    if (ext < v->next || (s->used && s->ext == ext)) {
        pthread_mutex_unlock(&v->mu);
        return;
    }
    v->received++;
    if (ext > v->highest) {
        for (int64_t m = v->highest + 1; m < ext && v->missing_n < MAX_MISSING; m++) {
            v->missing[v->missing_n++] = (Missing){ .ext = m, .since_ms = now };
        }
        v->highest = ext;
    } else {
        bool asked = false;
        if (drop_missing(v, ext, &asked)) {
            if (asked) recovered = 1; else reordered = 1;
        }
    }
    double transit = now * 90.0 - (double)ts;
    if (v->have_transit) {
        double d = transit - v->prev_transit;
        if (d < 0) d = -d;
        if (d < 450000.0) v->jitter += (d - v->jitter) / 16.0;
    }
    v->prev_transit = transit;
    v->have_transit = true;

    s->used = true;
    s->ext = ext;
    s->ts = ts;
    s->len = (uint16_t)plen;
    s->marker = marker;
    s->key = plen > 0 && payload_is_key(pay, plen);
    memcpy(s->data, pay, plen);
    pthread_cond_signal(&v->arrived);
    pthread_mutex_unlock(&v->mu);

    pthread_mutex_lock(&v->stats_mu);
    v->st.packets++;
    v->st.recovered += recovered;
    v->st.reordered += reordered;
    pthread_mutex_unlock(&v->stats_mu);
    feedback_tick(v);
}

/* ------------------------------------------------------- Access units */

static void au_append(OxcVideo *v, const uint8_t *data, size_t len) {
    size_t need = v->au_len + len + AV_INPUT_BUFFER_PADDING_SIZE;
    if (need > AU_MAX_BYTES) return;
    if (need > v->au_cap) {
        size_t cap = v->au_cap ? v->au_cap : 256u * 1024u;
        while (cap < need) cap *= 2;
        uint8_t *nb = realloc(v->au, cap);
        if (!nb) return;
        v->au = nb;
        v->au_cap = cap;
    }
    memcpy(v->au + v->au_len, data, len);
    v->au_len += len;
}

static void au_packet(OxcVideo *v, const uint8_t *p, size_t len) {
    static const uint8_t sc[4] = { 0, 0, 0, 1 };
    if (len == 0) return;
    uint8_t t = p[0] & 0x1Fu;
    if (t >= 1 && t <= 23) {
        au_append(v, sc, 4);
        au_append(v, p, len);
    } else if (t == 24) {
        size_t off = 1;
        while (off + 2 <= len) {
            size_t n = (size_t)((p[off] << 8) | p[off + 1]);
            off += 2;
            if (n == 0 || off + n > len) break;
            au_append(v, sc, 4);
            au_append(v, p + off, n);
            off += n;
        }
    } else if (t == 28 && len >= 2) {
        if (p[1] & 0x80u) {
            uint8_t nal = (uint8_t)((p[0] & 0xE0u) | (p[1] & 0x1Fu));
            au_append(v, sc, 4);
            au_append(v, &nal, 1);
        }
        au_append(v, p + 2, len - 2);
    }
}

typedef struct { bool ok; bool key; int64_t end; int64_t gap; } Unit;

/* Looks for one complete access unit starting at `from`. */
static Unit find_unit(OxcVideo *v, int64_t from) {
    Unit u = { .gap = -1 };
    Slot *s = slot_at(v, from);
    if (!s) {
        if (from <= v->highest) u.gap = from;
        return u;
    }
    uint32_t ts = s->ts;
    for (int64_t e = from; ; e++) {
        s = slot_at(v, e);
        if (!s) {
            if (e <= v->highest) u.gap = e;
            return u;
        }
        if (s->ts != ts) { u.ok = true; u.end = e; return u; }
        if (s->key) u.key = true;
        if (s->marker) { u.ok = true; u.end = e + 1; return u; }
    }
}

static void release_until(OxcVideo *v, int64_t end) {
    for (int64_t e = v->next; e < end; e++) {
        Slot *s = slot_at(v, e);
        if (s) s->used = false;
    }
    v->next = end;
    forget_missing_before(v, end);
}

/* First packet after `from` that begins a new access unit, optionally a complete key unit. */
static int64_t next_unit_start(OxcVideo *v, int64_t from, bool key_only) {
    for (int64_t e = from + 1; e <= v->highest; e++) {
        Slot *prev = slot_at(v, e - 1), *cur = slot_at(v, e);
        if (!prev || !cur || !(prev->marker || prev->ts != cur->ts)) continue;
        if (!key_only) return e;
        Unit u = find_unit(v, e);
        if (u.ok && u.key) return e;
    }
    return -1;
}

static uint32_t count_backlog(OxcVideo *v) {
    uint32_t n = 0;
    for (int64_t e = v->next; e <= v->highest; e++) {
        Slot *s = slot_at(v, e);
        if (s && s->marker) n++;
    }
    return n;
}

static double missing_age(OxcVideo *v, int64_t ext, double now) {
    for (int i = 0; i < v->missing_n; i++) {
        if (v->missing[i].ext == ext) return now - v->missing[i].since_ms;
    }
    return GIVE_UP_MS;
}

static void count_dropped(OxcVideo *v, uint64_t frames, uint64_t packets) {
    pthread_mutex_lock(&v->stats_mu);
    v->st.frames_dropped += frames;
    v->st.lost += packets;
    pthread_mutex_unlock(&v->stats_mu);
}

/* Moves the next decodable access unit into v->au. Returns false on stop. */
static bool next_access_unit(OxcVideo *v) {
    bool got = false;
    while (!atomic_load(&v->stop) && !got) {
        double now = now_ms();
        pthread_mutex_lock(&v->mu);
        if (!v->started) {
            wait_ms(&v->arrived, &v->mu, 20.0);
            pthread_mutex_unlock(&v->mu);
            continue;
        }
        v->backlog = count_backlog(v);
        if (v->need_key || v->backlog > BACKLOG_RESYNC) {
            Unit cur = find_unit(v, v->next);
            int64_t k = cur.ok && cur.key ? -1 : next_unit_start(v, v->next, true);
            if (k > 0) {
                count_dropped(v, 1, 0);
                release_until(v, k);
            } else if (v->backlog > BACKLOG_RESYNC) {
                require_key(v, now);
            }
        }
        Unit u = find_unit(v, v->next);
        if (u.ok) {
            bool waited = now - v->need_key_since_ms > KEYFRAME_WAIT_MS && v->backlog <= BACKLOG_RESYNC;
            if (v->need_key && !u.key && !waited) {
                release_until(v, u.end);
                count_dropped(v, 1, 0);
            } else {
                v->need_key = false;
                v->au_len = 0;
                for (int64_t e = v->next; e < u.end; e++) {
                    Slot *s = slot_at(v, e);
                    au_packet(v, s->data, s->len);
                }
                release_until(v, u.end);
                got = v->au_len > 0;
            }
        } else if (u.gap >= 0 && missing_age(v, u.gap, now) >= GIVE_UP_MS) {
            /* Unrecoverable: keep the last good picture until a clean keyframe. */
            int64_t at = u.gap;
            uint64_t lost = 0;
            while (at <= v->highest && !slot_at(v, at)) { at++; lost++; }
            int64_t start = next_unit_start(v, at, false);
            release_until(v, start > 0 ? start : at);
            require_key(v, now);
            count_dropped(v, 1, lost);
        } else {
            wait_ms(&v->arrived, &v->mu, 8.0);
        }
        pthread_mutex_unlock(&v->mu);
        if (!got) feedback_tick(v);
    }
    return got;
}

/* -------------------------------------------------------------- Decode */

static bool open_decoder(OxcVideo *v, bool frame_threads) {
    if (v->ctx) avcodec_free_context(&v->ctx);
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_H264);
    if (!codec || !(v->ctx = avcodec_alloc_context3(codec))) return false;
    long cpus = sysconf(_SC_NPROCESSORS_ONLN);
    v->ctx->thread_count = cpus >= 6 ? 4 : (cpus >= 4 ? 3 : 2);
    if (frame_threads) {
        /* Costs a frame or two of latency but uses every core on single-slice streams. */
        v->ctx->thread_type = FF_THREAD_FRAME;
    } else {
        v->ctx->thread_type = FF_THREAD_SLICE;
        v->ctx->flags |= AV_CODEC_FLAG_LOW_DELAY;
    }
    if (avcodec_open2(v->ctx, codec, NULL) < 0) {
        avcodec_free_context(&v->ctx);
        return false;
    }
    return true;
}

static void publish_picture(OxcVideo *v) {
    pthread_mutex_lock(&v->box_mu);
    if (v->box_full) av_frame_unref(v->box);
    av_frame_move_ref(v->box, v->frame);
    v->box_full = true;
    pthread_cond_signal(&v->box_cv);
    pthread_mutex_unlock(&v->box_mu);
}

/* Slice decoding cannot keep up on one core: switch to frame threads at a keyframe. */
static void watch_load(OxcVideo *v, double took) {
    v->decode_avg_ms = v->decode_avg_ms <= 0.0 ? took : v->decode_avg_ms * 0.95 + took * 0.05;
    double now = now_ms();
    bool over = v->decode_avg_ms > v->frame_ms * 0.85;
    if (!over || v->st.frame_threads) { v->over_since_ms = 0.0; return; }
    if (v->over_since_ms <= 0.0) { v->over_since_ms = now; return; }
    if (now - v->over_since_ms < 1500.0) return;
    if (!open_decoder(v, true)) return;
    pthread_mutex_lock(&v->stats_mu);
    v->st.frame_threads = true;
    pthread_mutex_unlock(&v->stats_mu);
    v->decode_avg_ms = 0.0;
    pthread_mutex_lock(&v->mu);
    require_key(v, now);
    v->last_key_req_ms = 0.0;
    pthread_mutex_unlock(&v->mu);
    oxc_diag_log("video: decoder overloaded, switched to frame threading");
}

static void *decode_main(void *arg) {
    OxcVideo *v = arg;
    while (next_access_unit(v)) {
        if (!v->ctx && !open_decoder(v, v->st.frame_threads)) break;
        memset(v->au + v->au_len, 0, AV_INPUT_BUFFER_PADDING_SIZE);
        v->pkt->data = v->au;
        v->pkt->size = (int)v->au_len;
        double t0 = now_ms();
        int ret = avcodec_send_packet(v->ctx, v->pkt);
        uint64_t n = 0;
        uint32_t w = 0, h = 0;
        while (ret >= 0 && avcodec_receive_frame(v->ctx, v->frame) == 0) {
            if (v->frame->width <= 0 || v->frame->height <= 0) { av_frame_unref(v->frame); continue; }
            w = (uint32_t)v->frame->width;
            h = (uint32_t)v->frame->height;
            n++;
            publish_picture(v);
        }
        double took = now_ms() - t0;
        if (ret < 0) {
            pthread_mutex_lock(&v->mu);
            require_key(v, t0);
            pthread_mutex_unlock(&v->mu);
        }
        pthread_mutex_lock(&v->stats_mu);
        v->st.frames_decoded += n;
        v->st.decode_ms = v->decode_avg_ms;
        v->st.backlog = v->backlog;
        if (w) { v->st.src_w = w; v->st.src_h = h; }
        pthread_mutex_unlock(&v->stats_mu);
        watch_load(v, took);
        feedback_tick(v);
    }
    return NULL;
}

/* ------------------------------------------------------------- Convert */

static void *convert_main(void *arg) {
    OxcVideo *v = arg;
    AVFrame *f = av_frame_alloc();
    struct SwsContext *sws = NULL;
    int sw = 0, sh = 0, sfmt = -1, dw = 0, dh = 0, sspace = -1, srange = -1;
    double avg = 0.0;
    int samples = 0;

    while (f && !atomic_load(&v->stop)) {
        pthread_mutex_lock(&v->box_mu);
        if (!v->box_full) wait_ms(&v->box_cv, &v->box_mu, 20.0);
        bool have = v->box_full;
        if (have) {
            av_frame_move_ref(f, v->box);
            v->box_full = false;
        }
        pthread_mutex_unlock(&v->box_mu);
        if (!have) continue;

        double t0 = now_ms();
        int tw = f->width, th = f->height;
        int max_w = v->small ? PRESENT_SMALL_W : (int)OXC_STREAM_MAX_W;
        int max_h = v->small ? PRESENT_SMALL_H : (int)OXC_STREAM_MAX_H;
        if (tw > max_w || th > max_h) {
            double k = (double)max_w / tw < (double)max_h / th ? (double)max_w / tw : (double)max_h / th;
            tw = ((int)(tw * k) + 1) & ~1;
            th = ((int)(th * k) + 1) & ~1;
        }
        if (!sws || sw != f->width || sh != f->height || sfmt != f->format || dw != tw || dh != th ||
            sspace != (int)f->colorspace || srange != (int)f->color_range) {
            sws_freeContext(sws);
            sw = f->width; sh = f->height; sfmt = f->format; dw = tw; dh = th;
            sspace = (int)f->colorspace; srange = (int)f->color_range;
            sws = sws_getContext(sw, sh, (enum AVPixelFormat)sfmt, dw, dh, AV_PIX_FMT_RGBA,
                                 SWS_FAST_BILINEAR, NULL, NULL, NULL);
            if (sws) {
                /* swscale assumes BT.601; HD game video is BT.709 unless the stream says otherwise. */
                bool sd = sspace == AVCOL_SPC_SMPTE170M || sspace == AVCOL_SPC_BT470BG
                    || (sspace == AVCOL_SPC_UNSPECIFIED && sh < 720);
                const int *coef = sws_getCoefficients(sd ? SWS_CS_ITU601 : SWS_CS_ITU709);
                sws_setColorspaceDetails(sws, coef, srange == AVCOL_RANGE_JPEG, coef, 1, 0, 1 << 16, 1 << 16);
            }
        }
        int b = v->back;
        size_t need = (size_t)dw * (size_t)dh * 4u;
        if (need > v->cap[b]) {
            free(v->buf[b]);
            v->buf[b] = malloc(need + 64u);
            v->cap[b] = v->buf[b] ? need : 0u;
        }
        if (sws && v->buf[b]) {
            uint8_t *planes[4] = { v->buf[b] };
            int strides[4] = { dw * 4 };
            sws_scale(sws, (const uint8_t *const *)f->data, f->linesize, 0, f->height, planes, strides);
            double t1 = now_ms();
            avg = avg <= 0.0 ? t1 - t0 : avg * 0.95 + (t1 - t0) * 0.05;
            if (!v->small && ++samples > 90 && avg > v->frame_ms * 0.8) {
                v->small = true;
                avg = 0.0;
                oxc_diag_log("video: colour conversion too slow at full size, presenting 720p");
            }

            pthread_mutex_lock(&v->out_mu);
            v->buf_w[b] = (uint32_t)dw;
            v->buf_h[b] = (uint32_t)dh;
            v->buf_seq[b] = ++v->seq;
            v->back = v->ready;
            v->ready = b;
            v->fresh = true;
            pthread_mutex_unlock(&v->out_mu);

            pthread_mutex_lock(&v->stats_mu);
            v->st.convert_ms = avg;
            v->window_converted++;
            if (v->window_ms <= 0.0) {
                v->window_ms = t1;
                v->window_converted = v->window_shown = 0;
                v->window_bytes = atomic_load(&v->bytes);
            } else if (t1 - v->window_ms >= 1000.0) {
                uint64_t bytes = atomic_load(&v->bytes);
                v->st.fps = (double)v->window_shown * 1000.0 / (t1 - v->window_ms);
                v->st.mbps = (double)(bytes - v->window_bytes) * 8.0 / 1000.0 / (t1 - v->window_ms);
                /* A hidden window shows almost nothing; that says nothing about the GPU. */
                bool behind = v->window_shown >= 8 && v->window_shown * 4 < v->window_converted * 3;
                v->slow_display_s = behind ? v->slow_display_s + 1 : 0;
                v->window_ms = t1;
                v->window_converted = v->window_shown = 0;
                v->window_bytes = bytes;
            }
            bool slow_display = v->slow_display_s >= 4;
            pthread_mutex_unlock(&v->stats_mu);
            if (slow_display && !v->small) {
                v->small = true;
                oxc_diag_log("video: display cannot keep up at full size, presenting 720p");
            }
            if (v->hooks.frame_ready) v->hooks.frame_ready(v->hooks.user);
        }
        av_frame_unref(f);
    }
    sws_freeContext(sws);
    av_frame_free(&f);
    return NULL;
}

/* ----------------------------------------------------------- Interface */

const uint8_t *oxc_video_acquire(OxcVideo *v, uint32_t *w, uint32_t *h, uint64_t *seq) {
    pthread_mutex_lock(&v->out_mu);
    bool taken = v->fresh;
    if (taken) {
        int f = v->front;
        v->front = v->ready;
        v->ready = f;
        v->fresh = false;
    }
    int i = v->front;
    pthread_mutex_unlock(&v->out_mu);
    if (taken) {
        pthread_mutex_lock(&v->stats_mu);
        v->st.frames_shown++;
        v->window_shown++;
        pthread_mutex_unlock(&v->stats_mu);
    }
    if (v->buf_seq[i] == 0) return NULL;
    *w = v->buf_w[i];
    *h = v->buf_h[i];
    *seq = v->buf_seq[i];
    return v->buf[i];
}

uint64_t oxc_video_frame_seq(OxcVideo *v) {
    pthread_mutex_lock(&v->out_mu);
    uint64_t s = v->seq;
    pthread_mutex_unlock(&v->out_mu);
    return s;
}

void oxc_video_stats(OxcVideo *v, OxcVideoStats *out) {
    pthread_mutex_lock(&v->stats_mu);
    *out = v->st;
    pthread_mutex_unlock(&v->stats_mu);
}

OxcVideo *oxc_video_start(const OxcVideoHooks *hooks, int fps, int bitrate_kbps) {
    OxcVideo *v = calloc(1, sizeof(*v));
    if (!v) return NULL;
    v->hooks = *hooks;
    v->frame_ms = 1000.0 / (fps > 0 ? fps : 60);
    v->target_kbps = bitrate_kbps;
    v->remb_kbps = bitrate_kbps;
    v->need_key = true;
    v->back = 0; v->ready = 1; v->front = 2;
    pthread_condattr_t ca;
    pthread_condattr_init(&ca);
    pthread_condattr_setclock(&ca, CLOCK_MONOTONIC);
    pthread_cond_init(&v->arrived, &ca);
    pthread_cond_init(&v->box_cv, &ca);
    pthread_condattr_destroy(&ca);
    pthread_mutex_init(&v->mu, NULL);
    pthread_mutex_init(&v->box_mu, NULL);
    pthread_mutex_init(&v->out_mu, NULL);
    pthread_mutex_init(&v->stats_mu, NULL);
    v->ring = calloc(RING_SLOTS, sizeof(Slot));
    v->pkt = av_packet_alloc();
    v->frame = av_frame_alloc();
    v->box = av_frame_alloc();
    atomic_store(&v->stop, true);
    if (!v->ring || !v->pkt || !v->frame || !v->box || !open_decoder(v, false)) {
        oxc_video_free(v);
        return NULL;
    }
    atomic_store(&v->stop, false);
    if (pthread_create(&v->decode_thread, NULL, decode_main, v) != 0) {
        atomic_store(&v->stop, true);
        oxc_video_free(v);
        return NULL;
    }
    if (pthread_create(&v->convert_thread, NULL, convert_main, v) != 0) {
        atomic_store(&v->stop, true);
        pthread_join(v->decode_thread, NULL);
        oxc_video_free(v);
        return NULL;
    }
    return v;
}

void oxc_video_stop(OxcVideo *v) {
    if (!v || atomic_exchange(&v->stop, true)) return;
    pthread_mutex_lock(&v->mu);
    pthread_cond_broadcast(&v->arrived);
    pthread_mutex_unlock(&v->mu);
    pthread_mutex_lock(&v->box_mu);
    pthread_cond_broadcast(&v->box_cv);
    pthread_mutex_unlock(&v->box_mu);
    pthread_join(v->decode_thread, NULL);
    pthread_join(v->convert_thread, NULL);
}

void oxc_video_free(OxcVideo *v) {
    if (!v) return;
    oxc_video_stop(v);
    avcodec_free_context(&v->ctx);
    av_packet_free(&v->pkt);
    av_frame_free(&v->frame);
    av_frame_free(&v->box);
    for (int i = 0; i < 3; i++) free(v->buf[i]);
    free(v->ring);
    free(v->au);
    pthread_cond_destroy(&v->arrived);
    pthread_cond_destroy(&v->box_cv);
    pthread_mutex_destroy(&v->mu);
    pthread_mutex_destroy(&v->box_mu);
    pthread_mutex_destroy(&v->out_mu);
    pthread_mutex_destroy(&v->stats_mu);
    free(v);
}
