package com.tinyflow.app.asr

/**
 * Direct JNI bridge to Telegram's open-source TinyASR v10 Rust/C library.
 * Compiled from https://github.com/dkaraush/tinyasr into libtinyasr_jni.so (arm64-v8a).
 */
internal object TinyAsrNative {
    val isAvailable: Boolean = try {
        System.loadLibrary("tinyasr_jni")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    external fun nativeVersion(): Int

    external fun nativeLoadModel(
        tzfPath: String,
        vadPath: String,
        paraPath: String?,
        threads: Int,
    ): Long

    external fun nativeSetModelThreads(modelHandle: Long, threads: Int)
    external fun nativeModelLanguages(modelHandle: Long): Array<String>
    external fun nativeFreeModel(modelHandle: Long)

    external fun nativeSessionNew(
        modelHandle: Long,
        lang: String,
        beam: Int,
        lowCpu: Int,
    ): Long

    external fun nativeSessionSetContext(
        sessionHandle: Long,
        title: String?,
        description: String?,
        caption: String?,
        score: Float,
    )

    external fun nativeSessionPush(
        sessionHandle: Long,
        pcm: FloatArray,
        length: Int,
    ): String

    external fun nativeSessionFinish(sessionHandle: Long): String
    external fun nativeSessionFree(sessionHandle: Long)

    external fun nativeTranscribeFull(
        modelHandle: Long,
        lang: String,
        pcm: FloatArray,
        length: Int,
        contextTitle: String?,
        contextScore: Float,
        beam: Int,
    ): String

    external fun nativeLoadLid(
        lidPath: String,
        vadPath: String?,
        threads: Int,
    ): Long

    external fun nativeLidDetect(
        lidHandle: Long,
        pcm: FloatArray,
        length: Int,
        candidates: String?,
        outProb: FloatArray,
    ): String?

    external fun nativeFreeLid(lidHandle: Long)
}
