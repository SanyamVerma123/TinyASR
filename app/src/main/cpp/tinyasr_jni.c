#include <android/log.h>
#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"
#include "tinylid.h"

#define LOG_TAG "TinyAsrJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static uint8_t *read_entire_file(const char *path, size_t *out_len) {
    if (!path || !out_len) return NULL;
    FILE *fp = fopen(path, "rb");
    if (!fp) return NULL;
    if (fseek(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        return NULL;
    }
    long size = ftell(fp);
    if (size <= 0) {
        fclose(fp);
        return NULL;
    }
    if (fseek(fp, 0, SEEK_SET) != 0) {
        fclose(fp);
        return NULL;
    }
    uint8_t *buf = (uint8_t *) malloc((size_t) size);
    if (!buf) {
        fclose(fp);
        return NULL;
    }
    size_t read_bytes = fread(buf, 1, (size_t) size, fp);
    fclose(fp);
    if (read_bytes != (size_t) size) {
        free(buf);
        return NULL;
    }
    *out_len = read_bytes;
    return buf;
}

static void throw_runtime(JNIEnv *env, const char *msg) {
    jclass cls = (*env)->FindClass(env, "java/lang/RuntimeException");
    if (cls) {
        (*env)->ThrowNew(env, cls, msg ? msg : "TinyASR native error");
    }
}

/* ==================== Library info ==================== */

JNIEXPORT jint JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeVersion(JNIEnv *env, jobject thiz) {
    return (jint) tinyasr_version();
}

/* ==================== Model lifecycle ==================== */

JNIEXPORT jlong JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeLoadModel(
        JNIEnv *env,
        jobject thiz,
        jstring tzf_path,
        jstring vad_path,
        jstring para_path,
        jint threads) {
    if (!tzf_path || !vad_path) {
        throw_runtime(env, "Model path or VAD path is null");
        return 0L;
    }

    const char *c_tzf = (*env)->GetStringUTFChars(env, tzf_path, NULL);
    const char *c_vad = (*env)->GetStringUTFChars(env, vad_path, NULL);
    const char *c_para = para_path ? (*env)->GetStringUTFChars(env, para_path, NULL) : NULL;

    char err[512];
    memset(err, 0, sizeof(err));

    tinyasr_models *m = tinyasr_load_file(c_tzf, c_vad, err, sizeof(err));
    if (!m) {
        LOGE("tinyasr_load_file failed: %s", err);
        (*env)->ReleaseStringUTFChars(env, tzf_path, c_tzf);
        (*env)->ReleaseStringUTFChars(env, vad_path, c_vad);
        if (c_para) (*env)->ReleaseStringUTFChars(env, para_path, c_para);
        throw_runtime(env, err[0] ? err : "Failed to load TinyASR model");
        return 0L;
    }

    if (c_para && c_para[0] != '\0') {
        memset(err, 0, sizeof(err));
        if (!tinyasr_set_para_file(m, c_para, err, sizeof(err))) {
            LOGE("tinyasr_set_para_file failed (non-fatal): %s", err);
        } else {
            LOGI("tinypar loaded successfully");
        }
    }

    uint32_t t = (threads > 0) ? (uint32_t) threads : 1u;
    tinyasr_set_threads(m, t);

    LOGI("TinyASR v%u loaded (%u languages, threads=%u)",
         tinyasr_version(), tinyasr_lang_count(m), t);

    (*env)->ReleaseStringUTFChars(env, tzf_path, c_tzf);
    (*env)->ReleaseStringUTFChars(env, vad_path, c_vad);
    if (c_para) (*env)->ReleaseStringUTFChars(env, para_path, c_para);

    return (jlong) (intptr_t) m;
}

JNIEXPORT void JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeSetModelThreads(
        JNIEnv *env,
        jobject thiz,
        jlong model_handle,
        jint threads) {
    tinyasr_models *m = (tinyasr_models *) (intptr_t) model_handle;
    if (!m) return;
    tinyasr_set_threads(m, (threads > 0) ? (uint32_t) threads : 1u);
}

JNIEXPORT jobjectArray JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeModelLanguages(
        JNIEnv *env,
        jobject thiz,
        jlong model_handle) {
    tinyasr_models *m = (tinyasr_models *) (intptr_t) model_handle;
    jclass str_cls = (*env)->FindClass(env, "java/lang/String");
    if (!m) return (*env)->NewObjectArray(env, 0, str_cls, NULL);

    uint32_t count = tinyasr_lang_count(m);
    jobjectArray arr = (*env)->NewObjectArray(env, (jsize) count, str_cls, NULL);
    for (uint32_t i = 0; i < count; ++i) {
        const char *code = tinyasr_lang(m, i);
        jstring jcode = (*env)->NewStringUTF(env, code ? code : "");
        (*env)->SetObjectArrayElement(env, arr, (jsize) i, jcode);
        (*env)->DeleteLocalRef(env, jcode);
    }
    return arr;
}

JNIEXPORT void JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeFreeModel(
        JNIEnv *env,
        jobject thiz,
        jlong model_handle) {
    tinyasr_models *m = (tinyasr_models *) (intptr_t) model_handle;
    if (m) {
        tinyasr_free(m);
    }
}

/* ==================== Live Streaming Session ==================== */

JNIEXPORT jlong JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeSessionNew(
        JNIEnv *env,
        jobject thiz,
        jlong model_handle,
        jstring lang,
        jint beam,
        jint low_cpu) {
    tinyasr_models *m = (tinyasr_models *) (intptr_t) model_handle;
    if (!m || !lang) return 0L;

    const char *c_lang = (*env)->GetStringUTFChars(env, lang, NULL);
    char err[512];
    memset(err, 0, sizeof(err));

    tinyasr_session *s = tinyasr_session_new(
            m,
            c_lang,
            NULL,
            beam > 0 ? (uint32_t) beam : 4u,
            low_cpu ? 1 : 0,
            err,
            sizeof(err));

    if (!s) {
        LOGE("tinyasr_session_new(%s) failed: %s", c_lang, err);
    }
    (*env)->ReleaseStringUTFChars(env, lang, c_lang);
    return (jlong) (intptr_t) s;
}

JNIEXPORT void JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeSessionSetContext(
        JNIEnv *env,
        jobject thiz,
        jlong session_handle,
        jstring title,
        jstring description,
        jstring caption,
        jfloat score) {
    tinyasr_session *s = (tinyasr_session *) (intptr_t) session_handle;
    if (!s) return;

    const char *c_title = title ? (*env)->GetStringUTFChars(env, title, NULL) : NULL;
    const char *c_desc = description ? (*env)->GetStringUTFChars(env, description, NULL) : NULL;
    const char *c_cap = caption ? (*env)->GetStringUTFChars(env, caption, NULL) : NULL;

    tinyasr_session_set_context(s, c_title, c_desc, c_cap, (float) score);

    if (c_title) (*env)->ReleaseStringUTFChars(env, title, c_title);
    if (c_desc) (*env)->ReleaseStringUTFChars(env, description, c_desc);
    if (c_cap) (*env)->ReleaseStringUTFChars(env, caption, c_cap);
}

JNIEXPORT jstring JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeSessionPush(
        JNIEnv *env,
        jobject thiz,
        jlong session_handle,
        jfloatArray pcm,
        jint length) {
    tinyasr_session *s = (tinyasr_session *) (intptr_t) session_handle;
    if (!s || !pcm || length <= 0) return (*env)->NewStringUTF(env, "[]");

    jfloat *buf = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (!buf) return (*env)->NewStringUTF(env, "[]");

    const char *json = tinyasr_session_push(s, buf, (size_t) length);
    (*env)->ReleaseFloatArrayElements(env, pcm, buf, JNI_ABORT);

    return (*env)->NewStringUTF(env, json ? json : "[]");
}

JNIEXPORT jstring JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeSessionFinish(
        JNIEnv *env,
        jobject thiz,
        jlong session_handle) {
    tinyasr_session *s = (tinyasr_session *) (intptr_t) session_handle;
    if (!s) return (*env)->NewStringUTF(env, "[]");

    const char *json = tinyasr_session_finish(s);
    return (*env)->NewStringUTF(env, json ? json : "[]");
}

JNIEXPORT void JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeSessionFree(
        JNIEnv *env,
        jobject thiz,
        jlong session_handle) {
    tinyasr_session *s = (tinyasr_session *) (intptr_t) session_handle;
    if (s) {
        tinyasr_session_free(s);
    }
}

/* ==================== Full-context File Pass (highest accuracy) ==================== */

JNIEXPORT jstring JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeTranscribeFull(
        JNIEnv *env,
        jobject thiz,
        jlong model_handle,
        jstring lang,
        jfloatArray pcm,
        jint length,
        jstring context_title,
        jfloat context_score,
        jint beam) {
    tinyasr_models *m = (tinyasr_models *) (intptr_t) model_handle;
    if (!m || !lang || !pcm || length <= 0) {
        return (*env)->NewStringUTF(env, "[]");
    }

    const char *c_lang = (*env)->GetStringUTFChars(env, lang, NULL);
    char err[512];
    memset(err, 0, sizeof(err));

    tinyasr_file *f = tinyasr_file_new(
            m,
            c_lang,
            beam > 0 ? (uint32_t) beam : 4u,
            err,
            sizeof(err));
    if (!f) {
        LOGE("tinyasr_file_new(%s) failed: %s", c_lang, err);
        (*env)->ReleaseStringUTFChars(env, lang, c_lang);
        return (*env)->NewStringUTF(env, "[]");
    }
    (*env)->ReleaseStringUTFChars(env, lang, c_lang);

    if (context_title) {
        const char *c_ctx = (*env)->GetStringUTFChars(env, context_title, NULL);
        if (c_ctx && c_ctx[0] != '\0') {
            tinyasr_file_set_context(f, c_ctx, NULL, NULL, context_score > 0.0f ? context_score : 1.5f);
        }
        (*env)->ReleaseStringUTFChars(env, context_title, c_ctx);
    }

    jfloat *buf = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (!buf) {
        tinyasr_file_free(f);
        return (*env)->NewStringUTF(env, "[]");
    }

    /* Push full audio in 1-second chunks and drain ready pieces */
    size_t cap = 4096;
    size_t used = 1;
    char *out = (char *) malloc(cap);
    if (!out) {
        (*env)->ReleaseFloatArrayElements(env, pcm, buf, JNI_ABORT);
        tinyasr_file_free(f);
        return (*env)->NewStringUTF(env, "[]");
    }
    out[0] = '[';
    out[1] = '\0';
    int first_piece = 1;

    const size_t step = 16000;
    size_t total = (size_t) length;
    size_t pos = 0;
    while (pos < total) {
        size_t chunk = (total - pos < step) ? (total - pos) : step;
        tinyasr_file_push(f, buf + pos, chunk);
        pos += chunk;

        const char *piece;
        while ((piece = tinyasr_file_next(f)) != NULL) {
            size_t plen = strlen(piece);
            if (used + plen + 4 >= cap) {
                cap = (cap + plen + 4096) * 2;
                char *tmp = (char *) realloc(out, cap);
                if (!tmp) break;
                out = tmp;
            }
            if (!first_piece) out[used++] = ',';
            first_piece = 0;
            memcpy(out + used, piece, plen);
            used += plen;
            out[used] = '\0';
        }
    }

    tinyasr_file_finish(f);
    const char *piece;
    while ((piece = tinyasr_file_next(f)) != NULL) {
        size_t plen = strlen(piece);
        if (used + plen + 4 >= cap) {
            cap = (cap + plen + 4096) * 2;
            char *tmp = (char *) realloc(out, cap);
            if (!tmp) break;
            out = tmp;
        }
        if (!first_piece) out[used++] = ',';
        first_piece = 0;
        memcpy(out + used, piece, plen);
        used += plen;
        out[used] = '\0';
    }

    out[used++] = ']';
    out[used] = '\0';

    (*env)->ReleaseFloatArrayElements(env, pcm, buf, JNI_ABORT);
    tinyasr_file_free(f);

    jstring res = (*env)->NewStringUTF(env, out);
    free(out);
    return res;
}

/* ==================== Spoken Language ID (tinylid) ==================== */

JNIEXPORT jlong JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeLoadLid(
        JNIEnv *env,
        jobject thiz,
        jstring lid_path,
        jstring vad_path,
        jint threads) {
    if (!lid_path) return 0L;

    const char *c_lid = (*env)->GetStringUTFChars(env, lid_path, NULL);
    size_t lid_len = 0;
    uint8_t *lid_bytes = read_entire_file(c_lid, &lid_len);
    (*env)->ReleaseStringUTFChars(env, lid_path, c_lid);

    if (!lid_bytes) {
        LOGE("Failed to read tinylid file");
        return 0L;
    }

    TinylidModel *lid = tinylid_load(lid_bytes, lid_len);
    free(lid_bytes);
    if (!lid) {
        LOGE("tinylid_load failed");
        return 0L;
    }

    if (vad_path) {
        const char *c_vad = (*env)->GetStringUTFChars(env, vad_path, NULL);
        size_t vad_len = 0;
        uint8_t *vad_bytes = read_entire_file(c_vad, &vad_len);
        (*env)->ReleaseStringUTFChars(env, vad_path, c_vad);
        if (vad_bytes) {
            if (tinylid_set_vad(lid, vad_bytes, vad_len) != 0) {
                LOGE("tinylid_set_vad failed (non-fatal)");
            }
            free(vad_bytes);
        }
    }

    tinylid_set_threads(lid, (threads > 0) ? (uint32_t) threads : 2u);
    LOGI("tinylid loaded (%u languages)", tinylid_num_languages(lid));
    return (jlong) (intptr_t) lid;
}

JNIEXPORT jstring JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeLidDetect(
        JNIEnv *env,
        jobject thiz,
        jlong lid_handle,
        jfloatArray pcm,
        jint length,
        jstring candidates,
        jfloatArray out_prob) {
    TinylidModel *lid = (TinylidModel *) (intptr_t) lid_handle;
    if (!lid || !pcm || length <= 0) return NULL;

    jfloat *buf = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (!buf) return NULL;

    const char *c_cand = candidates ? (*env)->GetStringUTFChars(env, candidates, NULL) : NULL;
    char lang[64];
    memset(lang, 0, sizeof(lang));
    float prob = 0.0f;

    int32_t rc = tinylid_detect(lid, buf, (size_t) length, c_cand, lang, sizeof(lang), &prob);

    if (c_cand) (*env)->ReleaseStringUTFChars(env, candidates, c_cand);
    (*env)->ReleaseFloatArrayElements(env, pcm, buf, JNI_ABORT);

    if (out_prob && (*env)->GetArrayLength(env, out_prob) >= 1) {
        (*env)->SetFloatArrayRegion(env, out_prob, 0, 1, &prob);
    }

    if (rc == 1 && lang[0] != '\0') {
        return (*env)->NewStringUTF(env, lang);
    }
    return NULL;
}

JNIEXPORT void JNICALL
Java_com_tinyflow_app_asr_TinyAsrNative_nativeFreeLid(
        JNIEnv *env,
        jobject thiz,
        jlong lid_handle) {
    TinylidModel *lid = (TinylidModel *) (intptr_t) lid_handle;
    if (lid) {
        tinylid_free(lid);
    }
}
