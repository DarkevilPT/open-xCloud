#include <libavutil/buffer.h>

typedef struct OxcAomFilmGrainParams {
    int enable;
    AVBufferRef *sets[8];
} OxcAomFilmGrainParams;

void ff_aom_uninit_film_grain_params(void *params) {
    OxcAomFilmGrainParams *grain = (OxcAomFilmGrainParams *)params;
    for (int i = 0; i < 8; i++) {
        av_buffer_unref(&grain->sets[i]);
    }
    grain->enable = 0;
}
