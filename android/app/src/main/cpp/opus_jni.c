#include <jni.h>
#include <opus.h>
#include <stdlib.h>

#define RATE 16000
/* 120 ms, the longest frame Opus allows, at 16 kHz. */
#define MAX_FRAME 1920

/*
 * Decodes one chunk: `packets` holds its Opus packets one after the other and `sizes` the length
 * of each. Returns 16 kHz mono PCM, or null when the decoder cannot be created. A packet the
 * decoder refuses becomes 20 ms of silence, so the rest of the chunk keeps its place in time.
 */
JNIEXPORT jfloatArray JNICALL
Java_com_liveratti_digausted_transcription_NativeOpus_decode16k(JNIEnv *env, jobject self, jbyteArray packets, jintArray sizes) {
    (void) self;
    jsize count = (*env)->GetArrayLength(env, sizes);
    jsize total = (*env)->GetArrayLength(env, packets);
    int err = OPUS_OK;
    OpusDecoder *decoder = opus_decoder_create(RATE, 1, &err);
    if (err != OPUS_OK || decoder == NULL) return NULL;
    jbyte *data = (*env)->GetByteArrayElements(env, packets, NULL);
    jint *len = (*env)->GetIntArrayElements(env, sizes, NULL);
    size_t room = (size_t) count * 320 + MAX_FRAME;
    float *pcm = malloc(room * sizeof(float));
    size_t n = 0;
    jsize at = 0;
    for (jsize i = 0; pcm != NULL && i < count; i++) {
        if (len[i] < 0 || len[i] > total - at) break;
        if (n + MAX_FRAME > room) {
            size_t bigger = room * 2 + MAX_FRAME;
            float *more = realloc(pcm, bigger * sizeof(float));
            if (more == NULL) break;
            pcm = more;
            room = bigger;
        }
        int got = opus_decode_float(decoder, (const unsigned char *) data + at, len[i], pcm + n, MAX_FRAME, 0);
        if (got < 0) {
            for (got = 0; got < 320; got++) pcm[n + got] = 0.f;
        }
        n += (size_t) got;
        at += len[i];
    }
    jfloatArray out = NULL;
    if (pcm != NULL && (out = (*env)->NewFloatArray(env, (jsize) n)) != NULL) {
        (*env)->SetFloatArrayRegion(env, out, 0, (jsize) n, pcm);
    }
    free(pcm);
    (*env)->ReleaseIntArrayElements(env, sizes, len, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, packets, data, JNI_ABORT);
    opus_decoder_destroy(decoder);
    return out;
}
