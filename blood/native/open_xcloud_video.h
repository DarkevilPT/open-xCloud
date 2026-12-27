#ifndef OPEN_XCLOUD_VIDEO_H
#define OPEN_XCLOUD_VIDEO_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/*
 * Live H.264 receive pipeline: the network callback only files packets into a reorder ring,
 * a decode thread assembles and decodes access units, and a convert thread turns the newest
 * picture into RGBA for the UI. Nothing here blocks packet reception.
 */
typedef struct OxcVideo OxcVideo;

typedef struct {
    void *user;
    void (*send_rtcp)(void *user, const uint8_t *data, int len);
    void (*request_keyframe)(void *user);
    void (*frame_ready)(void *user);
} OxcVideoHooks;

typedef struct {
    uint32_t src_w, src_h;
    double fps;
    double mbps;
    double decode_ms;
    double convert_ms;
    uint64_t frames_decoded;
    uint64_t frames_shown;
    uint64_t frames_dropped;
    uint64_t packets;
    uint64_t recovered;
    uint64_t reordered;
    uint64_t lost;
    uint64_t keyframe_requests;
    uint32_t backlog;
    bool frame_threads;
} OxcVideoStats;

OxcVideo *oxc_video_start(const OxcVideoHooks *hooks, int fps, int bitrate_kbps);
/* Accepts RTP and RTCP exactly as delivered by the track. */
void oxc_video_packet(OxcVideo *v, const uint8_t *data, size_t len);
/* Newest converted picture; valid until the next acquire. Single consumer. */
const uint8_t *oxc_video_acquire(OxcVideo *v, uint32_t *w, uint32_t *h, uint64_t *seq);
uint64_t oxc_video_frame_seq(OxcVideo *v);
void oxc_video_stats(OxcVideo *v, OxcVideoStats *out);
/* Joins the threads; the last picture stays readable until oxc_video_free. */
void oxc_video_stop(OxcVideo *v);
void oxc_video_free(OxcVideo *v);

typedef struct OxcAudio OxcAudio;
OxcAudio *oxc_audio_start(void);
void oxc_audio_packet(OxcAudio *a, const uint8_t *data, size_t len);
void oxc_audio_stop(OxcAudio *a);

const uint8_t *oxc_strip_rtp(const uint8_t *pkt, size_t len, size_t *out_len, bool *marker, uint16_t *seq, uint32_t *ts);

#endif
