#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"
#include "tinylid.h"

typedef struct {
    tinyasr_t* asr;
    tinylid_t* lid;
} tinyasr_jni_ctx;

JNIEXPORT void JNICALL
Java_com_tinyflow_app_asr_TinyAsrEngine_nativeSetThreads(
        JNIEnv* env,
        jobject thiz,
        jint threads) {
    tinyasr_set_threads((int) threads);
}

JNIEXPORT jlong JNICALL
Java_com_tinyflow_app_asr_TinyAsrEngine_nativeCreate(
        JNIEnv* env,
        jobject thiz,
        jstring tzf_path,
        jstring vad_path,
        jstring lid_path,
        jstring par_path) {
    const char* c_tzf = (*env)->GetStringUTFChars(env, tzf_path, NULL);
    const char* c_vad = vad_path ? (*env)->GetStringUTFChars(env, vad_path, NULL) : NULL;
    const char* c_lid = lid_path ? (*env)->GetStringUTFChars(env, lid_path, NULL) : NULL;
    const char* c_par = par_path ? (*env)->GetStringUTFChars(env, par_path, NULL) : NULL;

    tinyasr_jni_ctx* ctx = (tinyasr_jni_ctx*) calloc(1, sizeof(tinyasr_jni_ctx));
    if (ctx != NULL) {
        ctx->asr = tinyasr_create(c_tzf, c_vad, c_par);
        if (c_lid != NULL) {
            ctx->lid = tinylid_create(c_lid);
        }
    }

    (*env)->ReleaseStringUTFChars(env, tzf_path, c_tzf);
    if (c_vad) (*env)->ReleaseStringUTFChars(env, vad_path, c_vad);
    if (c_lid) (*env)->ReleaseStringUTFChars(env, lid_path, c_lid);
    if (c_par) (*env)->ReleaseStringUTFChars(env, par_path, c_par);

    if (ctx == NULL || ctx->asr == NULL) {
        free(ctx);
        return 0L;
    }
    return (jlong) (intptr_t) ctx;
}

JNIEXPORT void JNICALL
Java_com_tinyflow_app_asr_TinyAsrEngine_nativeFeedPcm(
        JNIEnv* env,
        jobject thiz,
        jlong handle,
        jfloatArray samples,
        jint length) {
    tinyasr_jni_ctx* ctx = (tinyasr_jni_ctx*) (intptr_t) handle;
    if (!ctx || !ctx->asr || length <= 0) return;
    jfloat* buf = (*env)->GetFloatArrayElements(env, samples, NULL);
    tinyasr_feed_pcm(ctx->asr, buf, (int) length);
    if (ctx->lid) {
        tinylid_feed_pcm(ctx->lid, buf, (int) length);
    }
    (*env)->ReleaseFloatArrayElements(env, samples, buf, JNI_ABORT);
}

JNIEXPORT jstring JNICALL
Java_com_tinyflow_app_asr_TinyAsrEngine_nativeGetPartialResult(
        JNIEnv* env,
        jobject thiz,
        jlong handle) {
    tinyasr_jni_ctx* ctx = (tinyasr_jni_ctx*) (intptr_t) handle;
    if (!ctx || !ctx->asr) return (*env)->NewStringUTF(env, "");
    const char* text = tinyasr_get_partial(ctx->asr);
    return (*env)->NewStringUTF(env, text ? text : "");
}

JNIEXPORT jstring JNICALL
Java_com_tinyflow_app_asr_TinyAsrEngine_nativeGetDetectedLanguage(
        JNIEnv* env,
        jobject thiz,
        jlong handle) {
    tinyasr_jni_ctx* ctx = (tinyasr_jni_ctx*) (intptr_t) handle;
    if (!ctx || !ctx->lid) return NULL;
    const char* lang = tinylid_top_language(ctx->lid);
    return lang ? (*env)->NewStringUTF(env, lang) : NULL;
}

JNIEXPORT jstring JNICALL
Java_com_tinyflow_app_asr_TinyAsrEngine_nativeFinishStream(
        JNIEnv* env,
        jobject thiz,
        jlong handle) {
    tinyasr_jni_ctx* ctx = (tinyasr_jni_ctx*) (intptr_t) handle;
    if (!ctx || !ctx->asr) return (*env)->NewStringUTF(env, "");
    const char* text = tinyasr_finish_second_pass(ctx->asr);
    return (*env)->NewStringUTF(env, text ? text : "");
}

JNIEXPORT void JNICALL
Java_com_tinyflow_app_asr_TinyAsrEngine_nativeDestroy(
        JNIEnv* env,
        jobject thiz,
        jlong handle) {
    tinyasr_jni_ctx* ctx = (tinyasr_jni_ctx*) (intptr_t) handle;
    if (!ctx) return;
    if (ctx->asr) tinyasr_destroy(ctx->asr);
    if (ctx->lid) tinylid_destroy(ctx->lid);
    free(ctx);
}
