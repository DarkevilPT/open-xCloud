#include "open_xcloud_internal.h"
#include "open_xcloud_video.h"

#include <dlfcn.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <opus/opus.h>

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
 * Playback thread: the network callback only files packets, so a full sound
 * buffer can never hold up video reception.
 * ------------------------------------------------------------------------- */

#define AUDIO_SLOTS      32u
#define AUDIO_START      3
#define AUDIO_MAX_QUEUED 12
#define AUDIO_KEEP       4
#define AUDIO_DRY_WAITS  3

typedef struct {
    bool used;
    int64_t ext;
    uint16_t len;
    uint8_t data[1500];
} AudioSlot;

struct OxcAudio {
    pthread_t thread;
    pthread_mutex_t mu;
    pthread_cond_t arrived;
    atomic_bool stop;
    bool started;
    int64_t next;
    int64_t highest;
    AudioSlot ring[AUDIO_SLOTS];
};

void oxc_audio_packet(OxcAudio *a, const uint8_t *data, size_t len) {
    if (!a || len < 12 || (data[1] >= 192 && data[1] <= 223)) return;
    size_t plen = 0;
    uint16_t seq = 0;
    const uint8_t *pay = oxc_strip_rtp(data, len, &plen, NULL, &seq, NULL);
    if (!pay || plen == 0 || plen > sizeof(a->ring[0].data)) return;
    pthread_mutex_lock(&a->mu);
    if (!a->started) {
        a->started = true;
        a->next = seq;
        a->highest = (int64_t)seq - 1;
    }
    int64_t ext = a->highest + (int16_t)(uint16_t)(seq - (uint16_t)a->highest);
    if (ext >= a->next + (int64_t)AUDIO_SLOTS) {
        for (uint32_t i = 0; i < AUDIO_SLOTS; i++) a->ring[i].used = false;
        a->next = ext;
    }
    if (ext >= a->next) {
        AudioSlot *s = &a->ring[(uint64_t)ext % AUDIO_SLOTS];
        s->used = true;
        s->ext = ext;
        s->len = (uint16_t)plen;
        memcpy(s->data, pay, plen);
        if (ext > a->highest) a->highest = ext;
        pthread_cond_signal(&a->arrived);
    }
    pthread_mutex_unlock(&a->mu);
}

static void *oxc_audio_main(void *arg) {
    OxcAudio *a = arg;
    OxcAudioOut out;
    int err = 0;
    OpusDecoder *opus = opus_decoder_create(48000, 2, &err);
    oxc_audio_open(&out);
    bool audible = opus && (out.pa_handle || out.alsa_handle);
    if (!audible) oxc_diag_log("audio: no usable PulseAudio/PipeWire or ALSA output");
    bool filling = true;
    int dry = 0;
    int last_frames = 960;
    int16_t pcm[5760 * 2];
    uint8_t pkt[1500];

    while (!atomic_load(&a->stop)) {
        int len = -1;
        bool fec = false;
        pthread_mutex_lock(&a->mu);
        int queued = a->started ? (int)(a->highest - a->next + 1) : 0;
        if (queued > AUDIO_MAX_QUEUED) {
            a->next = a->highest - AUDIO_KEEP + 1;
            queued = AUDIO_KEEP;
        }
        /* The sound server holds the slack, so an empty ring is normal; only a long gap means it ran dry. */
        if (queued > 0) dry = 0;
        else if (dry >= AUDIO_DRY_WAITS) filling = true;
        if (filling && queued >= AUDIO_START) filling = false;
        AudioSlot *s = &a->ring[(uint64_t)a->next % AUDIO_SLOTS];
        AudioSlot *n = &a->ring[(uint64_t)(a->next + 1) % AUDIO_SLOTS];
        if (!filling && s->used && s->ext == a->next) {
            len = s->len;
            memcpy(pkt, s->data, (size_t)len);
            s->used = false;
            a->next++;
        } else if (!filling && queued >= 2) {
            /* Missing packet with newer ones waiting: rebuild it from redundancy or conceal it. */
            len = 0;
            if (n->used && n->ext == a->next + 1) {
                fec = true;
                len = n->len;
                memcpy(pkt, n->data, (size_t)len);
            }
            a->next++;
        } else {
            struct timespec ts;
            clock_gettime(CLOCK_MONOTONIC, &ts);
            ts.tv_nsec += 20 * 1000000L;
            if (ts.tv_nsec >= 1000000000L) { ts.tv_sec++; ts.tv_nsec -= 1000000000L; }
            if (pthread_cond_timedwait(&a->arrived, &a->mu, &ts) != 0) dry++;
        }
        pthread_mutex_unlock(&a->mu);
        if (len < 0 || !audible) continue;
        int frames = len == 0
            ? opus_decode(opus, NULL, 0, pcm, last_frames, 0)
            : opus_decode(opus, pkt, len, pcm, fec ? last_frames : 5760, fec ? 1 : 0);
        if (frames > 0) {
            if (!fec && len > 0) last_frames = frames;
            oxc_audio_write(&out, pcm, frames);
        }
    }
    oxc_audio_close(&out);
    if (opus) opus_decoder_destroy(opus);
    return NULL;
}

OxcAudio *oxc_audio_start(void) {
    OxcAudio *a = calloc(1, sizeof(*a));
    if (!a) return NULL;
    pthread_condattr_t ca;
    pthread_condattr_init(&ca);
    pthread_condattr_setclock(&ca, CLOCK_MONOTONIC);
    pthread_cond_init(&a->arrived, &ca);
    pthread_condattr_destroy(&ca);
    pthread_mutex_init(&a->mu, NULL);
    if (pthread_create(&a->thread, NULL, oxc_audio_main, a) != 0) {
        free(a);
        return NULL;
    }
    return a;
}

/* Call only after the track that feeds it is gone. */
void oxc_audio_stop(OxcAudio *a) {
    if (!a) return;
    atomic_store(&a->stop, true);
    pthread_mutex_lock(&a->mu);
    pthread_cond_broadcast(&a->arrived);
    pthread_mutex_unlock(&a->mu);
    pthread_join(a->thread, NULL);
    pthread_cond_destroy(&a->arrived);
    pthread_mutex_destroy(&a->mu);
    free(a);
}
