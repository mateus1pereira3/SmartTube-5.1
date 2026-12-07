#include <jni.h>
#include <stdlib.h>
#include <stdint.h>
#include <string.h>
#include <android/log.h>
#include "aften.h"

#define TAG "AC3ENC"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

/* stub exigido por a52enc.c quando nao ha SIMD */
void apply_simd_restrictions(AftenSimdInstructions *x) { (void)x; }

typedef struct {
    AftenContext ctx;
    int channels;
    unsigned char outbuf[A52_MAX_CODED_FRAME_SIZE];
} Enc;

static jlong nInit(JNIEnv* env, jclass c, jint channels, jint samplerate, jint bitrate) {
    Enc* e = (Enc*)calloc(1, sizeof(Enc));
    if (!e) return 0;
    aften_set_defaults(&e->ctx);
    e->channels = channels;
    e->ctx.channels = channels;
    e->ctx.samplerate = samplerate;
    e->ctx.sample_format = A52_SAMPLE_FMT_S16;
    e->ctx.system.n_threads = 1;
    e->ctx.params.encoding_mode = AFTEN_ENC_MODE_CBR;
    e->ctx.params.bitrate = bitrate;
    e->ctx.verbose = 0;
    int acmod = 0, lfe = 0;
    aften_wav_channels_to_acmod(channels, 0xFFFFFFFF, &acmod, &lfe);
    e->ctx.acmod = acmod;
    e->ctx.lfe = lfe;
    if (aften_encode_init(&e->ctx) != 0) { LOGI("init FALHOU"); free(e); return 0; }
    LOGI("init OK ch=%d sr=%d br=%d acmod=%d lfe=%d", channels, samplerate, bitrate, acmod, lfe);
    return (jlong)(intptr_t)e;
}

static jint nEncode(JNIEnv* env, jclass c, jlong handle, jshortArray pcm, jbyteArray out) {
    Enc* e = (Enc*)(intptr_t)handle;
    if (!e) return -1;
    jshort* in = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (!in) return -2;
    aften_remap_wav_to_a52(in, A52_SAMPLES_PER_FRAME, e->channels, A52_SAMPLE_FMT_S16, e->ctx.acmod);
    int bytes = aften_encode_frame(&e->ctx, e->outbuf, in);
    (*env)->ReleaseShortArrayElements(env, pcm, in, JNI_ABORT);
    if (bytes > 0) (*env)->SetByteArrayRegion(env, out, 0, bytes, (jbyte*)e->outbuf);
    return bytes;
}

static void nClose(JNIEnv* env, jclass c, jlong handle) {
    Enc* e = (Enc*)(intptr_t)handle;
    if (e) { aften_encode_close(&e->ctx); free(e); }
}

static const char* CLS = "com/liskovsoft/smartyoutubetv2/common/exoplayer/versions/audio/Ac3Encoder";
static const JNINativeMethod METHODS[] = {
    {"nativeInit",   "(III)J", (void*)nInit},
    {"nativeEncode", "(J[S[B)I", (void*)nEncode},
    {"nativeClose",  "(J)V", (void*)nClose},
};

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    JNIEnv* env;
    if ((*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_6) != JNI_OK) return -1;
    jclass cls = (*env)->FindClass(env, CLS);
    if (!cls) { LOGI("FindClass FALHOU: %s", CLS); return -1; }
    if ((*env)->RegisterNatives(env, cls, METHODS, 3) != 0) { LOGI("RegisterNatives FALHOU"); return -1; }
    LOGI("JNI registado");
    return JNI_VERSION_1_6;
}
