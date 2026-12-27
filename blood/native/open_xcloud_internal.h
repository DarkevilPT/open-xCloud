#ifndef OPEN_XCLOUD_INTERNAL_H
#define OPEN_XCLOUD_INTERNAL_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define OXC_CLIENT_ID "1f907974-e22b-4810-a9de-d9647380c97e"
#define OXC_SCOPE     "xboxlive.signin openid profile offline_access"

#define OXC_AVATAR_W    96u
#define OXC_AVATAR_H    96u
#define OXC_AVATAR_SIZE (OXC_AVATAR_W * OXC_AVATAR_H * 4u)

#define OXC_COVER_W     300u
#define OXC_COVER_H     200u
#define OXC_COVER_SIZE  (OXC_COVER_W * OXC_COVER_H * 4u)

#define OXC_STREAM_MAX_W    1920u
#define OXC_STREAM_MAX_H    1080u
#define OXC_STREAM_MAX_SIZE (OXC_STREAM_MAX_W * OXC_STREAM_MAX_H * 4u)

typedef struct {
    uint8_t *data;
    size_t len;
    size_t cap;
    size_t max_bytes;
} OxcBuf;

/* Filesystem & directory helpers */
void oxc_mkdir_p(const char *path);
bool oxc_get_home_sub(const char *env_xdg, const char *fallback_rel, const char *leaf, char *out, size_t cap);
uint8_t *oxc_read_entire_file(const char *path, size_t *out_len);

/* HTTP helper (uses system libcurl + OpenSSL TLS with full cert verification) */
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
);

/* JSON helpers */
const char *oxc_json_skip_ws(const char *p, const char *end);
const char *oxc_json_parse_string(const char *p, const char *end, char *out, size_t cap);
bool oxc_json_find_string_in_span(const char *start, const char *end, const char *key, char *out, size_t cap);
bool oxc_json_find_bool_in_span(const char *start, const char *end, const char *key, bool *out_val);
bool oxc_json_find_int64_in_span(const char *start, const char *end, const char *key, int64_t *out_val);
const char *oxc_json_match_brace(const char *open_brace, const char *end);
const char *oxc_json_match_bracket(const char *open_bracket, const char *end);
void oxc_json_escape(const char *in, char *out, size_t cap);
void oxc_url_encode(const char *in, char *out, size_t cap);

/* Auth session accessors shared with catalog & live streamer */
bool oxc_auth_get_session(
    char *host_out, size_t host_cap,
    char *gs_token_out, size_t tok_cap,
    char *refresh_out, size_t ref_cap,
    int64_t *expires_at_out
);
bool oxc_auth_refresh_gs_token(char *host_out, size_t host_cap, char *gs_token_out, size_t tok_cap);
bool oxc_auth_fetch_msal_transfer_token(char *out_lpt, size_t cap);
void oxc_auth_set_preferred_region(const char *region_code);
void oxc_auth_get_preferred_region(char *out, size_t cap);

/* Catalog working host shared with live streamer */
bool oxc_catalog_get_working_host(char *out, size_t cap);

/* Diagnostics log shared with Blood UI */
void oxc_diag_init(void);
void oxc_diag_log(const char *fmt, ...);
uint64_t oxc_diag_write(const uint8_t *msg, uint64_t len);
uint64_t oxc_diag_report(uint8_t *out, uint64_t cap);
uint64_t oxc_diag_upload_start(void);
uint64_t oxc_diag_upload_status(void);
uint64_t oxc_diag_upload_field(uint64_t field, uint8_t *out, uint64_t cap);
uint64_t oxc_diag_qr_fetch(
    const uint8_t *url, uint64_t url_len,
    uint8_t *out_rgba, uint64_t out_cap,
    uint64_t *dims_out
);
void oxc_stream_diag_snapshot(char *out, size_t cap);
bool oxc_stream_is_active(void);
uint64_t oxc_stream_consume_hold_latch(void);

/* Entitlement persistence shared with live streamer */
void oxc_entitlement_record(const char *product_id, const char *title_id, bool owned);

/* Linux desktop gamepad navigation bridge (dashboard / overlays) */
uint64_t oxc_gamepad_start(uint64_t host);
uint64_t oxc_gamepad_set_context(uint64_t mode);
bool oxc_evdev_positional_faces(int fd);
/* Private key code that tells the Blood loop a new video picture is waiting. */
#define OXC_KEY_FRAME_READY 0xE1F0
bool oxc_ui_post_key(int code);

#endif
