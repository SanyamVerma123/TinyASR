package com.tinyflow.app.asr

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Offline TinyASR INT4 Zipformer + Silero VAD + tinylid + tinypar streaming engine.
 * Captures 16 kHz mono PCM from AudioRecord with hardware AGC/NS/EC enabled, preserves
 * every sample until stop (including a playable WAV clip), normalizes quiet speech safely,
 * and feeds float32 frames over JNI to libtinyasr.a.
 */
class TinyAsrEngine(private val modelManager: TinyAsrModelManager) {

    companion object {
        private const val SAMPLE_RATE_HZ = 16_000
        private const val CHUNK_SAMPLES = 1600 // 100 ms frames

        val isNativeLoaded: Boolean by lazy {
            try {
                System.loadLibrary("tinyasr_jni")
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }

        /**
         * Safely boosts quiet microphone speech up to [maxGain]x toward [targetPeak]
         * without amplifying background silence or clipping loud voices.
         */
        fun normalizeQuietPcm16k(
            samples: FloatArray,
            length: Int = samples.size,
            targetPeak: Float = 0.5f,
            maxGain: Float = 10f,
        ): FloatArray {
            var peak = 0f
            for (i in 0 until length) {
                val mag = abs(samples[i])
                if (mag > peak) peak = mag
            }
            if (peak < 0.002f || peak >= targetPeak * 0.85f) {
                return if (length == samples.size) samples else samples.copyOf(length)
            }
            val gain = (targetPeak / peak).coerceAtMost(maxGain)
            val out = FloatArray(length)
            for (i in 0 until length) {
                out[i] = (samples[i] * gain).coerceIn(-0.98f, 0.98f)
            }
            return out
        }
    }

    private var nativeHandle: Long = 0L
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null
    private var captureJob: Job? = null
    private var recordedPcmBuffer: ByteArrayOutputStream? = null

    @Volatile private var isStopping: Boolean = false

    private val _partialTranscript = MutableStateFlow("")
    val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private val _detectedLanguage = MutableStateFlow<String?>(null)
    val detectedLanguage: StateFlow<String?> = _detectedLanguage.asStateFlow()

    private val _lastRecordingWavFile = MutableStateFlow<File?>(null)
    val lastRecordingWavFile: StateFlow<File?> = _lastRecordingWavFile.asStateFlow()

    suspend fun ensureInitialized(
        packId: String,
        useVad: Boolean,
        useLid: Boolean,
        usePar: Boolean,
        threads: Int,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isNativeLoaded) return@withContext false
        val pack = TinyAsrCatalog.findPack(packId) ?: return@withContext false
        val tzfFile = modelManager.localFileFor(pack.extractedName)
        val vadFile = modelManager.localFileFor("silero_vad.onnx")
        if (!tzfFile.exists() || !vadFile.exists()) {
            return@withContext false
        }

        val lidPath = if (useLid) modelManager.localFileFor("tinylid.bin").takeIf(File::exists)?.absolutePath else null
        val parPath = if (usePar) modelManager.localFileFor("tinypar.tpar").takeIf(File::exists)?.absolutePath else null

        release()
        nativeSetThreads(threads)
        nativeHandle = nativeCreate(
            tzfPath = tzfFile.absolutePath,
            vadPath = if (useVad) vadFile.absolutePath else null,
            lidPath = lidPath,
            parPath = parPath,
        )
        nativeHandle != 0L
    }

    @SuppressLint("MissingPermission")
    fun startStreaming(scope: CoroutineScope, cacheDir: File? = null): Boolean {
        if (!isNativeLoaded || nativeHandle == 0L) return false
        isStopping = false
        _partialTranscript.value = ""
        _detectedLanguage.value = null
        recordedPcmBuffer = ByteArrayOutputStream(SAMPLE_RATE_HZ * 2 * 10)

        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(CHUNK_SAMPLES * 2 * 2)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufBytes,
            )
        } catch (_: SecurityException) {
            return false
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }

        val sessionId = recorder.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
            aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
        }
        if (AutomaticGainControl.isAvailable()) {
            agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
        }

        audioRecord = recorder
        recorder.startRecording()
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            releaseAudioEffects()
            recorder.release()
            audioRecord = null
            return false
        }

        captureJob = scope.launch(Dispatchers.IO) {
            val pcmShort = ShortArray(CHUNK_SAMPLES)
            val pcmFloat = FloatArray(CHUNK_SAMPLES)
            val pcmByteBuf = ByteBuffer.allocate(CHUNK_SAMPLES * 2).order(ByteOrder.LITTLE_ENDIAN)
            while (isActive) {
                val read = recorder.read(pcmShort, 0, CHUNK_SAMPLES)
                if (read > 0 && nativeHandle != 0L) {
                    pcmByteBuf.clear()
                    for (i in 0 until read) {
                        pcmByteBuf.putShort(pcmShort[i])
                        pcmFloat[i] = pcmShort[i] / 32768.0f
                    }
                    recordedPcmBuffer?.write(pcmByteBuf.array(), 0, read * 2)

                    val normalized = normalizeQuietPcm16k(pcmFloat, length = read)
                    nativeFeedPcm(nativeHandle, normalized, read)

                    val partial = nativeGetPartialResult(nativeHandle)
                    if (partial.isNotBlank()) {
                        _partialTranscript.value = partial
                    }
                    val lang = nativeGetDetectedLanguage(nativeHandle)
                    if (!lang.isNullOrBlank()) {
                        _detectedLanguage.value = lang
                    }
                } else if (isStopping || read < 0 || recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    break
                }
            }
            if (cacheDir != null) {
                val rawBytes = recordedPcmBuffer?.toByteArray()
                if (rawBytes != null && rawBytes.isNotEmpty()) {
                    runCatching {
                        val wavFile = File(cacheDir, "tinyflow_last_recording.wav")
                        writePcm16kWav(wavFile, rawBytes, SAMPLE_RATE_HZ)
                        _lastRecordingWavFile.value = wavFile
                    }
                }
            }
        }
        return true
    }

    suspend fun stopAndFinalize(): String = withContext(Dispatchers.IO) {
        isStopping = true
        // Stop AudioRecord first so any in-flight read() completes with the trailing PCM samples
        // and the capture loop drains them into nativeFeedPcm() before we call nativeFinishStream().
        val recorder = audioRecord
        recorder?.runCatching { stop() }
        captureJob?.join()
        captureJob = null
        releaseAudioEffects()
        recorder?.runCatching { release() }
        audioRecord = null

        if (!isNativeLoaded || nativeHandle == 0L) return@withContext _partialTranscript.value
        val finalized = nativeFinishStream(nativeHandle).trim()
        finalized.ifEmpty { _partialTranscript.value.trim() }
    }

    fun release() {
        isStopping = true
        captureJob?.cancel()
        captureJob = null
        releaseAudioEffects()
        audioRecord?.runCatching {
            stop()
            release()
        }
        audioRecord = null
        recordedPcmBuffer = null
        if (isNativeLoaded && nativeHandle != 0L) {
            nativeDestroy(nativeHandle)
            nativeHandle = 0L
        }
    }

    private fun releaseAudioEffects() {
        aec?.runCatching { release() }
        aec = null
        noiseSuppressor?.runCatching { release() }
        noiseSuppressor = null
        agc?.runCatching { release() }
        agc = null
    }

    private fun writePcm16kWav(outFile: File, pcm16le: ByteArray, sampleRate: Int) {
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcm16le.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort()) // PCM
            putShort(1.toShort()) // mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2.toShort()) // block align
            putShort(16.toShort()) // bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm16le.size)
        }.array()

        FileOutputStream(outFile).use { fos ->
            fos.write(header)
            fos.write(pcm16le)
        }
    }

    private external fun nativeSetThreads(threads: Int)
    private external fun nativeCreate(
        tzfPath: String,
        vadPath: String?,
        lidPath: String?,
        parPath: String?,
    ): Long
    private external fun nativeFeedPcm(handle: Long, samples: FloatArray, length: Int)
    private external fun nativeGetPartialResult(handle: Long): String
    private external fun nativeGetDetectedLanguage(handle: Long): String?
    private external fun nativeFinishStream(handle: Long): String
    private external fun nativeDestroy(handle: Long)
}
