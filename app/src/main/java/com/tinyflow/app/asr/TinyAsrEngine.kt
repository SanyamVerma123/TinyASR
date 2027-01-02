package com.tinyflow.app.asr

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import com.tinyflow.app.data.SnippetEntity
import com.tinyflow.app.data.VocabularyEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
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
import kotlin.math.abs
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
 * High-accuracy, zero-drop on-device streaming + full-context speech engine
 * backed directly by Telegram's official TinyASR v10 (Hugging Face models).
 *
 * Key architecture guarantees:
 * 1. Dedicated THREAD_PRIORITY_AUDIO capture thread with a large 1.5s hardware buffer
 *    feeding an unbounded Channel so TinyASR re-decodes NEVER drop microphone audio.
 * 2. Live streaming preview via tinyasr_session_push while speaking.
 * 3. Optional full-context second pass via tinyasr_file_* (beam=4) with 0.35s tail silence
 *    on the complete clean recording for Telegram-grade accuracy.
 * 4. Strict language isolation: never passes sibling pack languages (like ru/uk inside
 *    en-ru-uk.tzf) to tinylid unless the user explicitly downloaded them.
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

    private var captureThread: Thread? = null
    private var streamJob: Job? = null
    private var audioQueue: Channel<FloatArray>? = null
    private var audioRecord: AudioRecord? = null

    private val fullAudioChunks = ArrayList<FloatArray>()
    private var recordedSamples = 0
    private var peakSample = 0f
    private var startTimeMs = 0L
    private val voiceEnhancer = VoiceEnhancer(SAMPLE_RATE)

    private val committedWords = mutableListOf<JsonWord>()
    private var partialText: String = ""
    private var activeLangCode: String = "en"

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

    fun currentVersion(): Int = modelManager.libVersion

    private suspend fun ensureModelsLoaded(
        targetLang: String,
        threads: Int,
        usePara: Boolean,
    ): Boolean = nativeLock.withLock {
        if (!TinyAsrNative.isAvailable) {
            _engineStatus.value = "Native TinyASR library missing"
            return@withLock false
        }
        val vadFile = modelManager.helperFile("silero-vad") ?: run {
            _engineStatus.value = "Missing Silero VAD helper"
            return@withLock false
        }
        val pack = modelManager.getPackForLanguage(targetLang) ?: run {
            _engineStatus.value = "No pack for $targetLang"
            return@withLock false
        }
        if (!modelManager.isFileReady(pack.fileName, pack.version)) {
            _engineStatus.value = "Download ${targetLang.uppercase()} pack first"
            return@withLock false
        }

        val paraFile = if (usePara) modelManager.helperFile("tinypar") else null
        val tzfFile = modelManager.getFile(pack.fileName)
        val sizeMb = tzfFile.length() / (1024 * 1024)

        if (loadedModelHandle == 0L || loadedPackFile != pack.fileName || loadedParaEnabled != (paraFile != null)) {
            if (loadedModelHandle != 0L) {
                TinyAsrNative.nativeFreeModel(loadedModelHandle)
                loadedModelHandle = 0L
            }
            _engineStatus.value = "Loading ${pack.fileName} (${sizeMb} MB)…"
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

        _engineStatus.value = "TinyASR v${TinyAsrNative.nativeVersion()} · ${pack.fileName} (${sizeMb}MB)"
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
        activeLangCode = initialLang
        _activeLanguage.value = initialLang

        val loaded = ensureModelsLoaded(initialLang, threads, usePara)
        if (!loaded) return@withContext false

        committedWords.clear()
        partialText = ""
        synchronized(fullAudioChunks) { fullAudioChunks.clear() }
        recordedSamples = 0
        peakSample = 0f
        voiceEnhancer.reset()
        _livePartial.value = ""
        _liveAmplitude.value = 0f

        val ctxTitle = dictionaryTerms.takeIf { it.isNotEmpty() }
            ?.joinToString(" ") { it.term }
            ?.take(1200)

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
                _engineStatus.value = "Session init failed for $initialLang"
                return@withContext false
            }
            if (!ctxTitle.isNullOrBlank()) {
                TinyAsrNative.nativeSessionSetContext(session, ctxTitle, null, null, 1.5f)
            }
            activeSessionHandle = session
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        // Large 1.5-second hardware ring buffer prevents ANY frame loss
        val bufferSize = maxOf(minBuf * 4, SAMPLE_RATE * 3)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            _engineStatus.value = "Microphone unavailable"
            return@withContext false
        }

        val queue = Channel<FloatArray>(capacity = Channel.UNLIMITED)
        audioQueue = queue
        audioRecord = recorder
        recorder.startRecording()
        startTimeMs = System.currentTimeMillis()
        _isRecording.value = true

        // 1) Dedicated high-priority audio capture thread (NEVER blocks on TinyASR inference!)
        captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val pcm16 = ShortArray(CHUNK_SAMPLES)
            while (_isRecording.value) {
                val read = recorder.read(pcm16, 0, pcm16.size)
                if (read <= 0) continue

                var localPeak = 0f
                val chunk = FloatArray(read)
                for (i in 0 until read) {
                    chunk[i] = pcm16[i] / 32768.0f
                }
                // Parallel DSP voice enhancer: 80Hz high-pass + adaptive noise gate + gentle AGC
                val enhancedLevel = voiceEnhancer.processInPlace(chunk, read)
                for (i in 0 until read) {
                    val av = abs(chunk[i])
                    if (av > localPeak) localPeak = av
                }
                if (localPeak > peakSample) peakSample = localPeak
                _liveAmplitude.value = enhancedLevel

                synchronized(fullAudioChunks) {
                    fullAudioChunks.add(chunk)
                    recordedSamples += read
                }
                queue.trySend(chunk)
            }
            queue.close()
        }, "TinyFlow-AudioCapture").apply { start() }

        // 2) Streaming consumer coroutine (live partial words only)
        streamJob = scope.launch {
            try {
                for (chunk in queue) {
                    if (!isActive) break
                    val eventsJson = nativeLock.withLock {
                        val s = activeSessionHandle
                        if (s != 0L) TinyAsrNative.nativeSessionPush(s, chunk, chunk.size) else "[]"
                    }
                    applyEvents(eventsJson)
                }
            } catch (_: CancellationException) {
                // normal cancellation
            }
        }
        true
    }

    suspend fun stopAndTranscribe(
        preferredLanguage: String,
        styleId: String,
        autoPunctuation: Boolean,
        smartFormatting: Boolean,
        usePara: Boolean,
        fullContextPass: Boolean,
        threads: Int,
        snippets: List<SnippetEntity>,
        dictionaryTerms: List<VocabularyEntity>,
    ): DictationResult = withContext(Dispatchers.IO) {
        _isRecording.value = false
        _liveAmplitude.value = 0f

        // Wait for capture thread to stop & flush final audio chunk
        captureThread?.join(1500)
        captureThread = null

        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null

        val durationSec = ((System.currentTimeMillis() - startTimeMs) / 1000L).toInt().coerceAtLeast(1)

        // Drain streaming session
        streamJob?.join()
        streamJob = null
        audioQueue = null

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
        val streamingTranscript = joinWords(committedWords).ifBlank { partialText }.trim()

        // Complete clean audio + 0.35s tail silence for accurate final word boundary
        val fullPcm = snapshotAudioWithTailSilence(tailSamples = 5600)

        // Auto-detect language ONLY from languages the user explicitly chose (never sibling pack langs!)
        var finalLang = activeLangCode
        val explicitLangs = modelManager.getUserChosenLanguages()
        if (preferredLanguage.equals("auto", ignoreCase = true) && explicitLangs.size > 1 && fullPcm.size > SAMPLE_RATE) {
            val probArr = FloatArray(1)
            val detected = nativeLock.withLock {
                if (loadedLidHandle != 0L) {
                    TinyAsrNative.nativeLidDetect(
                        lidHandle = loadedLidHandle,
                        pcm = fullPcm,
                        length = fullPcm.size.coerceAtMost(SAMPLE_RATE * 30),
                        candidates = explicitLangs.joinToString(","),
                        outProb = probArr,
                    )
                } else null
            }
            val minProb = if (fullPcm.size >= SAMPLE_RATE * 5) 0.60f else 0.72f
            if (detected != null && probArr[0] >= minProb) {
                finalLang = detected
                activeLangCode = detected
                _activeLanguage.value = detected
            }
        }

        // Run REAL full-context beam=4 file pass on the complete un-dropped audio!
        var rawTranscript = streamingTranscript
        if (fullContextPass && fullPcm.size > 3200 && fullPcm.size <= SAMPLE_RATE * 120) {
            val ready = ensureModelsLoaded(finalLang, threads, usePara)
            if (ready) {
                val ctxTitle = dictionaryTerms.takeIf { it.isNotEmpty() }
                    ?.joinToString(" ") { it.term }
                    ?.take(1200)
                val fullJson = nativeLock.withLock {
                    if (loadedModelHandle != 0L) {
                        TinyAsrNative.nativeTranscribeFull(
                            modelHandle = loadedModelHandle,
                            lang = finalLang,
                            pcm = fullPcm,
                            length = fullPcm.size,
                            contextTitle = ctxTitle,
                            contextScore = 1.5f,
                            beam = 4,
                        )
                    } else "[]"
                }
                val parsed = parseFullFileJson(fullJson)
                if (parsed.isNotBlank()) {
                    rawTranscript = parsed
                }
            }
        }

        val withDictionary = applyDictionaryCorrections(rawTranscript, dictionaryTerms)
        val withSnippets = applySnippets(withDictionary, snippets)
        val refined = if (styleId.equals("style-raw", ignoreCase = true)) {
            withSnippets.trim()
        } else {
            LocalDictationRefiner.refine(
                rawText = withSnippets,
                styleId = styleId,
                autoPunctuation = autoPunctuation,
                smartFormatting = smartFormatting,
                splitParagraphs = usePara,
            )
        }

        val words = refined.split(Regex("\\s+")).count { it.isNotBlank() }
        val passLabel = if (fullContextPass) "2-pass" else "live"
        DictationResult(
            rawText = rawTranscript,
            refinedText = refined,
            detectedLanguage = finalLang,
            durationSec = durationSec,
            wordCount = words,
            engineLabel = "TinyASR v${currentVersion()} · ${finalLang.uppercase()} ($passLabel)",
        )
    }

    suspend fun cancel() = withContext(Dispatchers.IO) {
        _isRecording.value = false
        _liveAmplitude.value = 0f
        _livePartial.value = ""
        captureThread?.join(800)
        captureThread = null
        streamJob?.cancel()
        streamJob?.join()
        streamJob = null
        audioQueue?.close()
        audioQueue = null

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
        val explicit = modelManager.getUserChosenLanguages()
        if (preferred.isNotBlank() && !preferred.equals("auto", ignoreCase = true)) {
            if (modelManager.getPackForLanguage(preferred)?.let {
                    modelManager.isFileReady(it.fileName, it.version)
                } == true
            ) {
                return preferred
            }
        }
        if (fallback.isNotBlank() && explicit.any { it.equals(fallback, ignoreCase = true) }) {
            return fallback
        }
        return explicit.firstOrNull() ?: modelManager.getDownloadedLanguageCodes().firstOrNull() ?: "en"
    }

    private fun snapshotAudioWithTailSilence(tailSamples: Int): FloatArray = synchronized(fullAudioChunks) {
        val total = fullAudioChunks.sumOf { it.size }
        val out = FloatArray(total + tailSamples)
        var pos = 0
        for (chunk in fullAudioChunks) {
            System.arraycopy(chunk, 0, out, pos, chunk.size)
            pos += chunk.size
        }
        out
    }

    private fun parseFullFileJson(jsonStr: String): String {
        if (jsonStr.isBlank() || jsonStr == "[]") return ""
        return runCatching {
            val pieces = JSONArray(jsonStr)
            val allWords = mutableListOf<JsonWord>()
            for (i in 0 until pieces.length()) {
                val piece = pieces.optJSONArray(i) ?: continue
                if (allWords.isNotEmpty()) {
                    val lastText = allWords.last().text
                    if (!lastText.endsWith("\n")) {
                        allWords.add(JsonWord(" ", join = true))
                    }
                }
                allWords.addAll(parseWords(piece))
            }
            joinWords(allWords).replace(Regex(" {2,}"), " ").trim()
        }.getOrDefault("")
    }

    private fun applyEvents(jsonStr: String) {
        if (jsonStr.isBlank() || jsonStr == "[]") return
        runCatching {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val ev = arr.getJSONObject(i)
                when (ev.optString("type")) {
                    "commit" -> {
                        committedWords.addAll(parseWords(ev.optJSONArray("words")))
                        partialText = ""
                    }
                    "replace" -> {
                        committedWords.clear()
                        committedWords.addAll(parseWords(ev.optJSONArray("words")))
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
                add(JsonWord(obj.optString("text"), obj.optBoolean("join", false)))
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
        const val CHUNK_SAMPLES = 1600 // 100 ms chunks
    }
}
