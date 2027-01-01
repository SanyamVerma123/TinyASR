package com.tinyflow.app.asr

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.tinyflow.app.data.SnippetEntity
import com.tinyflow.app.data.VocabularyEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

data class DictationResult(
    val rawText: String,
    val refinedText: String,
    val detectedLanguage: String,
    val durationSec: Int,
    val wordCount: Int,
    val engineLabel: String,
)

/**
 * Low-latency, on-device streaming speech engine backed by Telegram's TinyASR v10.
 *
 * - Keeps the loaded TinyASR pack & tinylid model warm in RAM between dictations.
 * - Captures 16 kHz mono PCM16, converts to float[-1, 1], and streams chunks directly
 *   into tinyasr_session_push with live RMS levels for the glassmorphic waveform pill.
 * - Applies Dictionary context biasing, tinylid auto-detection, tinypar paragraphs,
 *   Snippet voice triggers, and LocalDictationRefiner formatting.
 */
class TinyAsrEngine(
    private val context: Context,
    private val modelManager: TinyAsrModelManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nativeLock = Mutex()

    private var loadedModelHandle: Long = 0L
    private var loadedPackFile: String? = null
    private var loadedParaEnabled: Boolean = false
    private var loadedLidHandle: Long = 0L
    private var activeSessionHandle: Long = 0L

    private var recordJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private val fullAudioChunks = ArrayList<FloatArray>()
    private var recordedSamples = 0
    private var startTimeMs = 0L

    private val committedWords = mutableListOf<JsonWord>()
    private var partialText: String = ""
    private var lastDetectedLang: String = "en"

    private val _liveAmplitude = MutableStateFlow(0f)
    val liveAmplitude: StateFlow<Float> = _liveAmplitude.asStateFlow()

    private val _livePartial = MutableStateFlow("")
    val livePartial: StateFlow<String> = _livePartial.asStateFlow()

    private val _activeLanguage = MutableStateFlow("en")
    val activeLanguage: StateFlow<String> = _activeLanguage.asStateFlow()

    private val _engineStatus = MutableStateFlow("Ready")
    val engineStatus: StateFlow<String> = _engineStatus.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    data class JsonWord(val text: String, val join: Boolean)

    val isNativeReady: Boolean
        get() = TinyAsrNative.isAvailable && modelManager.hasRequiredHelpers() && modelManager.hasAnySpeechPack()

    fun currentVersion(): Int = modelManager.libVersion

    private suspend fun ensureModelsLoaded(
        targetLang: String,
        threads: Int,
        usePara: Boolean,
    ): Boolean = nativeLock.withLock {
        if (!TinyAsrNative.isAvailable) {
            _engineStatus.value = "Native TinyASR library not loaded"
            return@withLock false
        }
        val vadFile = modelManager.helperFile("silero-vad") ?: run {
            _engineStatus.value = "Missing Silero VAD helper"
            return@withLock false
        }
        val pack = modelManager.getPackForLanguage(targetLang) ?: run {
            _engineStatus.value = "No pack found for $targetLang"
            return@withLock false
        }
        if (!modelManager.isFileReady(pack.fileName, pack.version)) {
            _engineStatus.value = "Download ${targetLang.uppercase()} pack first"
            return@withLock false
        }

        val paraFile = if (usePara) modelManager.helperFile("tinypar") else null
        val tzfFile = modelManager.getFile(pack.fileName)

        if (loadedModelHandle == 0L || loadedPackFile != pack.fileName || loadedParaEnabled != (paraFile != null)) {
            if (loadedModelHandle != 0L) {
                TinyAsrNative.nativeFreeModel(loadedModelHandle)
                loadedModelHandle = 0L
            }
            _engineStatus.value = "Loading ${pack.fileName.removeSuffix(".tzf")}…"
            val handle = runCatching {
                TinyAsrNative.nativeLoadModel(
                    tzfPath = tzfFile.absolutePath,
                    vadPath = vadFile.absolutePath,
                    paraPath = paraFile?.absolutePath,
                    threads = threads.coerceIn(1, 8),
                )
            }.onFailure {
                _engineStatus.value = "Load error: ${it.message}"
            }.getOrDefault(0L)

            if (handle == 0L) return@withLock false
            loadedModelHandle = handle
            loadedPackFile = pack.fileName
            loadedParaEnabled = paraFile != null
        } else {
            TinyAsrNative.nativeSetModelThreads(loadedModelHandle, threads.coerceIn(1, 8))
        }

        if (loadedLidHandle == 0L) {
            val lidFile = modelManager.helperFile("tinylid")
            if (lidFile != null) {
                loadedLidHandle = runCatching {
                    TinyAsrNative.nativeLoadLid(lidFile.absolutePath, vadFile.absolutePath, 2)
                }.getOrDefault(0L)
            }
        }

        _engineStatus.value = "TinyASR v${TinyAsrNative.nativeVersion()} · ${pack.fileName.removeSuffix(".tzf")}"
        true
    }

    @SuppressLint("MissingPermission")
    suspend fun startListening(
        preferredLanguage: String,
        fallbackLanguage: String,
        threads: Int,
        usePara: Boolean,
        dictionaryTerms: List<VocabularyEntity>,
    ): Boolean = withContext(Dispatchers.IO) {
        if (_isRecording.value) return@withContext true

        val initialLang = resolveStartLanguage(preferredLanguage, fallbackLanguage)
        lastDetectedLang = initialLang
        _activeLanguage.value = initialLang

        val loaded = ensureModelsLoaded(initialLang, threads, usePara)
        if (!loaded) return@withContext false

        committedWords.clear()
        partialText = ""
        fullAudioChunks.clear()
        recordedSamples = 0
        _livePartial.value = ""
        _liveAmplitude.value = 0f

        nativeLock.withLock {
            if (activeSessionHandle != 0L) {
                TinyAsrNative.nativeSessionFree(activeSessionHandle)
                activeSessionHandle = 0L
            }
            val session = TinyAsrNative.nativeSessionNew(
                modelHandle = loadedModelHandle,
                lang = initialLang,
                beam = 4,
                lowCpu = 0,
            )
            if (session == 0L) {
                _engineStatus.value = "Could not start session for $initialLang"
                return@withContext false
            }
            if (dictionaryTerms.isNotEmpty()) {
                val ctxWords = dictionaryTerms.joinToString(" ") { it.term }.take(1500)
                TinyAsrNative.nativeSessionSetContext(session, ctxWords, null, null, 1.8f)
            }
            activeSessionHandle = session
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(CHUNK_SAMPLES * 4)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            _engineStatus.value = "Microphone unavailable"
            return@withContext false
        }

        audioRecord = recorder
        recorder.startRecording()
        startTimeMs = System.currentTimeMillis()
        _isRecording.value = true

        val autoMode = preferredLanguage.equals("auto", ignoreCase = true)
        val candidates = modelManager.getDownloadedLanguageCodes()
        var nextLidCheckSec = 1

        recordJob = scope.launch {
            val pcm16 = ShortArray(CHUNK_SAMPLES)
            val pcmF = FloatArray(CHUNK_SAMPLES)
            var lidConfirmed = !autoMode

            try {
                while (isActive && _isRecording.value) {
                    val read = recorder.read(pcm16, 0, pcm16.size)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    val chunkCopy = FloatArray(read)
                    for (i in 0 until read) {
                        val v = pcm16[i] / 32768.0f
                        pcmF[i] = v
                        chunkCopy[i] = v
                        sumSq += (v * v)
                    }
                    val rms = sqrt(sumSq / read).toFloat()
                    _liveAmplitude.value = (rms * 5.2f).coerceIn(0f, 1f)

                    synchronized(fullAudioChunks) {
                        fullAudioChunks.add(chunkCopy)
                        recordedSamples += read
                    }

                    // Streaming push to TinyASR
                    val eventsJson = nativeLock.withLock {
                        val s = activeSessionHandle
                        if (s != 0L) TinyAsrNative.nativeSessionPush(s, chunkCopy, read) else "[]"
                    }
                    applyEvents(eventsJson)

                    // Optional progressive tinylid re-check at 1s, 2s, 5s, 10s
                    val sec = recordedSamples / SAMPLE_RATE
                    if (!lidConfirmed && autoMode && candidates.size > 1 && loadedLidHandle != 0L && sec >= nextLidCheckSec) {
                        val minProb = when {
                            sec >= 5 -> 0.60f
                            sec >= 2 -> 0.75f
                            else -> 0.85f
                        }
                        val audioSnapshot = snapshotAudio()
                        val probArr = FloatArray(1)
                        val detected = nativeLock.withLock {
                            if (loadedLidHandle != 0L) {
                                TinyAsrNative.nativeLidDetect(
                                    lidHandle = loadedLidHandle,
                                    pcm = audioSnapshot,
                                    length = audioSnapshot.size,
                                    candidates = candidates.joinToString(","),
                                    outProb = probArr,
                                )
                            } else null
                        }
                        if (detected != null && probArr[0] >= minProb) {
                            lidConfirmed = true
                            if (!detected.equals(lastDetectedLang, ignoreCase = true)) {
                                switchLanguageAndReplay(detected, threads, usePara, dictionaryTerms, audioSnapshot)
                            }
                        }
                        nextLidCheckSec = when (nextLidCheckSec) {
                            1 -> 2
                            2 -> 5
                            5 -> 10
                            else -> Int.MAX_VALUE
                        }
                    }
                }
            } catch (_: CancellationException) {
                // normal cancel
            }
        }
        true
    }

    private suspend fun switchLanguageAndReplay(
        newLang: String,
        threads: Int,
        usePara: Boolean,
        dictionaryTerms: List<VocabularyEntity>,
        audioSoFar: FloatArray,
    ) {
        if (!ensureModelsLoaded(newLang, threads, usePara)) return
        lastDetectedLang = newLang
        _activeLanguage.value = newLang

        val json = nativeLock.withLock {
            if (activeSessionHandle != 0L) {
                TinyAsrNative.nativeSessionFree(activeSessionHandle)
            }
            val s = TinyAsrNative.nativeSessionNew(loadedModelHandle, newLang, 4, 0)
            activeSessionHandle = s
            if (s != 0L) {
                if (dictionaryTerms.isNotEmpty()) {
                    val ctx = dictionaryTerms.joinToString(" ") { it.term }.take(1500)
                    TinyAsrNative.nativeSessionSetContext(s, ctx, null, null, 1.8f)
                }
                TinyAsrNative.nativeSessionPush(s, audioSoFar, audioSoFar.size)
            } else "[]"
        }
        committedWords.clear()
        partialText = ""
        applyEvents(json)
    }

    suspend fun stopAndTranscribe(
        styleId: String,
        autoPunctuation: Boolean,
        smartFormatting: Boolean,
        usePara: Boolean,
        snippets: List<SnippetEntity>,
        dictionaryTerms: List<VocabularyEntity>,
    ): DictationResult = withContext(Dispatchers.IO) {
        _isRecording.value = false
        _liveAmplitude.value = 0f

        recordJob?.cancel()
        recordJob?.join()
        recordJob = null

        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null

        val durationSec = ((System.currentTimeMillis() - startTimeMs) / 1000L).toInt().coerceAtLeast(1)

        val finishJson = nativeLock.withLock {
            val s = activeSessionHandle
            val out = if (s != 0L) TinyAsrNative.nativeSessionFinish(s) else "[]"
            if (s != 0L) {
                TinyAsrNative.nativeSessionFree(s)
                activeSessionHandle = 0L
            }
            out
        }
        applyEvents(finishJson)

        val rawTranscript = joinWords(committedWords).ifBlank { partialText }.trim()
        val withDictionary = applyDictionaryCorrections(rawTranscript, dictionaryTerms)
        val withSnippets = applySnippets(withDictionary, snippets)
        val refined = LocalDictationRefiner.refine(
            rawText = withSnippets,
            styleId = styleId,
            autoPunctuation = autoPunctuation,
            smartFormatting = smartFormatting,
            splitParagraphs = usePara,
        )

        val words = refined.split(Regex("\\s+")).count { it.isNotBlank() }
        DictationResult(
            rawText = rawTranscript,
            refinedText = refined,
            detectedLanguage = lastDetectedLang,
            durationSec = durationSec,
            wordCount = words,
            engineLabel = "TinyASR v${currentVersion()} · ${lastDetectedLang.uppercase()}",
        )
    }

    suspend fun cancel() = withContext(Dispatchers.IO) {
        _isRecording.value = false
        _liveAmplitude.value = 0f
        _livePartial.value = ""
        recordJob?.cancel()
        recordJob?.join()
        recordJob = null

        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null

        nativeLock.withLock {
            if (activeSessionHandle != 0L) {
                TinyAsrNative.nativeSessionFree(activeSessionHandle)
                activeSessionHandle = 0L
            }
        }
        committedWords.clear()
        partialText = ""
        synchronized(fullAudioChunks) { fullAudioChunks.clear() }
        recordedSamples = 0
    }

    fun releaseAll() {
        scope.launch {
            cancel()
            nativeLock.withLock {
                if (loadedModelHandle != 0L) {
                    TinyAsrNative.nativeFreeModel(loadedModelHandle)
                    loadedModelHandle = 0L
                }
                if (loadedLidHandle != 0L) {
                    TinyAsrNative.nativeFreeLid(loadedLidHandle)
                    loadedLidHandle = 0L
                }
                loadedPackFile = null
            }
        }
    }

    private fun resolveStartLanguage(preferred: String, fallback: String): String {
        val downloaded = modelManager.getDownloadedLanguageCodes()
        if (preferred.isNotBlank() && !preferred.equals("auto", ignoreCase = true)) {
            if (modelManager.getPackForLanguage(preferred)?.let {
                    modelManager.isFileReady(it.fileName, it.version)
                } == true
            ) {
                return preferred
            }
        }
        if (fallback.isNotBlank() && downloaded.any { it.equals(fallback, ignoreCase = true) }) {
            return fallback
        }
        return downloaded.firstOrNull() ?: "en"
    }

    private fun snapshotAudio(): FloatArray = synchronized(fullAudioChunks) {
        val total = fullAudioChunks.sumOf { it.size }.coerceAtMost(SAMPLE_RATE * 30)
        val out = FloatArray(total)
        var pos = 0
        for (chunk in fullAudioChunks) {
            val copyLen = chunk.size.coerceAtMost(total - pos)
            if (copyLen <= 0) break
            System.arraycopy(chunk, 0, out, pos, copyLen)
            pos += copyLen
        }
        out
    }

    private fun applyEvents(jsonStr: String) {
        if (jsonStr.isBlank() || jsonStr == "[]") return
        runCatching {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val ev = arr.getJSONObject(i)
                when (ev.optString("type")) {
                    "commit" -> {
                        val words = parseWords(ev.optJSONArray("words"))
                        committedWords.addAll(words)
                        partialText = ""
                    }
                    "replace" -> {
                        val words = parseWords(ev.optJSONArray("words"))
                        committedWords.clear()
                        committedWords.addAll(words)
                        partialText = ""
                    }
                    "partial" -> {
                        val open = joinWords(parseWords(ev.optJSONArray("open")))
                        val tail = joinWords(parseWords(ev.optJSONArray("tail")))
                        partialText = listOf(open, tail).filter { it.isNotBlank() }.joinToString(" ")
                    }
                }
            }
            val committed = joinWords(committedWords)
            _livePartial.value = listOf(committed, partialText)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .trim()
        }
    }

    private fun parseWords(arr: JSONArray?): List<JsonWord> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj: JSONObject = arr.optJSONObject(i) ?: continue
                add(
                    JsonWord(
                        text = obj.optString("text"),
                        join = obj.optBoolean("join", false),
                    )
                )
            }
        }
    }

    private fun joinWords(words: List<JsonWord>): String {
        if (words.isEmpty()) return ""
        val sb = StringBuilder()
        for (w in words) {
            if (w.text.isEmpty()) continue
            if (sb.isNotEmpty() && !w.join && !sb.last().isWhitespace() && !w.text.startsWith("\n")) {
                sb.append(' ')
            }
            sb.append(w.text)
        }
        return sb.toString()
    }

    private fun applyDictionaryCorrections(text: String, terms: List<VocabularyEntity>): String {
        var out = text
        for (entry in terms) {
            val hint = entry.phoneticHint.trim()
            val target = entry.term.trim()
            if (hint.isNotEmpty() && target.isNotEmpty()) {
                val rx = Regex("\\b${Regex.escape(hint)}\\b", RegexOption.IGNORE_CASE)
                out = rx.replace(out, target)
            }
        }
        return out
    }

    private fun applySnippets(text: String, snippets: List<SnippetEntity>): String {
        var out = text
        for (snippet in snippets) {
            if (!snippet.enabled) continue
            val trigger = snippet.triggerPhrase.trim()
            if (trigger.isEmpty()) continue
            val rx = Regex("\\b${Regex.escape(trigger)}\\b", RegexOption.IGNORE_CASE)
            out = rx.replace(out, snippet.expansion)
        }
        return out
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHUNK_SAMPLES = 1600 // 100 ms chunks for crisp live feedback
    }
}
