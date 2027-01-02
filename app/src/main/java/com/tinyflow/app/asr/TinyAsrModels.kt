package com.tinyflow.app.asr

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class TinyAsrCatalogEntry(
    val languages: List<String>,
    val modelUrl: String,
    val version: Int,
    val fileName: String,
)

data class TinyAsrLanguageRow(
    val code: String,
    val baseCode: String,
    val displayName: String,
    val variantLabel: String?,
    val packFileName: String,
    val packLanguages: List<String>,
    val modelUrl: String,
    val version: Int,
    val isDownloaded: Boolean,
    val isPreset: Boolean,
)

data class ModelDownloadProgress(
    val packFileName: String,
    val langCode: String,
    val progress: Float,
    val statusText: String,
    val isError: Boolean = false,
)

/**
 * Hardened downloader for Telegram's official Hugging Face TinyASR v10 models.
 *
 * Fixes download failures seen on some Android phones / mobile carriers:
 * - Forces HTTP/1.1 + Accept-Encoding: identity (prevents OkHttp transparent gunzip bugs & HTTP/2 resets).
 * - Downloads to a resumable .gz.part file using HTTP Range headers with up to 3 automatic retries.
 * - Verifies gzip magic bytes (0x1F 0x8B) before decompressing (also accepts raw uncompressed if CDN stripped gzip).
 * - Serializes concurrent download taps with a Mutex so two taps never corrupt the same temp file.
 * - Records a language as "user chosen" ONLY after the download completes & verifies on disk.
 */
class TinyAsrModelManager(private val context: Context) {

    private val downloadMutex = Mutex()

    private val client = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val modelsDir: File = File(context.filesDir, "tinyasr_models").apply { mkdirs() }
    private val manifestCacheFile = File(modelsDir, "models.json")
    private val metaPrefs = context.getSharedPreferences("tinyasr_pack_meta", Context.MODE_PRIVATE)

    private val _catalog = MutableStateFlow<List<TinyAsrCatalogEntry>>(emptyList())
    val catalog: StateFlow<List<TinyAsrCatalogEntry>> = _catalog.asStateFlow()

    private val _downloadProgress = MutableStateFlow<ModelDownloadProgress?>(null)
    val downloadProgress: StateFlow<ModelDownloadProgress?> = _downloadProgress.asStateFlow()

    private val _refreshVersion = MutableStateFlow(0)
    val refreshVersion: StateFlow<Int> = _refreshVersion.asStateFlow()

    val libVersion: Int
        get() = if (TinyAsrNative.isAvailable) {
            runCatching { TinyAsrNative.nativeVersion() }.getOrDefault(MAX_SUPPORTED_VERSION)
        } else {
            MAX_SUPPORTED_VERSION
        }

    init {
        loadCachedManifest()
    }

    private fun loadCachedManifest() {
        val raw = if (manifestCacheFile.exists()) {
            runCatching { manifestCacheFile.readText() }.getOrNull()
        } else {
            null
        }
        val parsed = parseCatalog(raw ?: FALLBACK_MODELS_JSON)
        _catalog.value = if (parsed.isNotEmpty()) parsed else parseCatalog(FALLBACK_MODELS_JSON)
    }

    suspend fun refreshCatalog(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val lastFetch = metaPrefs.getLong("manifest_fetched_at", 0L)
        val stale = System.currentTimeMillis() - lastFetch > 24 * 60 * 60 * 1000L
        if (!force && manifestCacheFile.exists() && !stale && _catalog.value.isNotEmpty()) {
            return@withContext true
        }

        return@withContext runCatching {
            val req = Request.Builder()
                .url(MODELS_JSON_URL)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@runCatching false
                val body = res.body?.string() ?: return@runCatching false
                val parsed = parseCatalog(body)
                if (parsed.isNotEmpty()) {
                    manifestCacheFile.writeText(body)
                    metaPrefs.edit().putLong("manifest_fetched_at", System.currentTimeMillis()).apply()
                    _catalog.value = parsed
                    _refreshVersion.value++
                    true
                } else {
                    false
                }
            }
        }.getOrDefault(false)
    }

    private fun parseCatalog(rawJson: String): List<TinyAsrCatalogEntry> {
        return runCatching {
            val arr = JSONArray(rawJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val langsArr = obj.getJSONArray("languages")
                    val langs = buildList {
                        for (j in 0 until langsArr.length()) {
                            add(langsArr.getString(j))
                        }
                    }
                    val url = obj.getString("model")
                    val version = obj.getInt("version")
                    val fileName = url.substringAfterLast('/').removeSuffix(".gz")
                    add(TinyAsrCatalogEntry(langs, url, version, fileName))
                }
            }
        }.getOrDefault(emptyList())
    }

    fun resolveByCode(): Map<String, TinyAsrCatalogEntry> {
        val maxVer = libVersion
        val best = linkedMapOf<String, TinyAsrCatalogEntry>()
        for (entry in _catalog.value) {
            if (entry.version > maxVer) continue
            for (code in entry.languages) {
                val key = normalizeCode(code)
                val existing = best[key]
                if (existing == null || entry.version > existing.version) {
                    best[key] = entry
                }
            }
        }
        return best
    }

    fun getLanguageRows(): List<TinyAsrLanguageRow> {
        val resolved = resolveByCode()
        val seenBases = linkedSetOf<String>()
        val rows = mutableListOf<TinyAsrLanguageRow>()

        for ((_, entry) in resolved) {
            val first = entry.languages.firstOrNull() ?: continue
            if (isHelper(first)) continue
            for (code in entry.languages) {
                if (isHelper(code)) continue
                val base = code.substringBefore('-').substringBefore('_').lowercase()
                if (!seenBases.add(base)) continue
                val displayName = Locale.forLanguageTag(base).getDisplayLanguage(Locale.getDefault())
                    .replaceFirstChar { it.uppercaseChar() }
                    .ifBlank { base.uppercase() }
                val variant = code.substringAfter('-', "").ifBlank { null }
                rows += TinyAsrLanguageRow(
                    code = code,
                    baseCode = base,
                    displayName = displayName,
                    variantLabel = variant,
                    packFileName = entry.fileName,
                    packLanguages = entry.languages,
                    modelUrl = entry.modelUrl,
                    version = entry.version,
                    isDownloaded = isFileReady(entry.fileName, entry.version),
                    isPreset = base in QUICK_PRESET_BASES,
                )
            }
        }

        return rows.sortedWith(
            compareByDescending<TinyAsrLanguageRow> { it.baseCode == "en" }
                .thenByDescending { it.baseCode == "hi" }
                .thenByDescending { it.isPreset }
                .thenByDescending { it.isDownloaded }
        )
    }

    fun getUserChosenLanguages(): List<String> {
        val raw = metaPrefs.getString("user_chosen_langs", "").orEmpty()
        val chosen = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val resolved = resolveByCode()
        return chosen.filter { code ->
            val entry = resolved[normalizeCode(code)]
            entry != null && isFileReady(entry.fileName, entry.version)
        }.distinctBy { normalizeCode(it).substringBefore('-') }
    }

    fun getDownloadedLanguageCodes(): List<String> {
        val explicit = getUserChosenLanguages()
        if (explicit.isNotEmpty()) return explicit
        val resolved = resolveByCode()
        return resolved.entries
            .filter { (code, entry) -> !isHelper(code) && isFileReady(entry.fileName, entry.version) }
            .map { it.value.languages.first { l -> normalizeCode(l) == it.key } }
            .distinctBy { it.substringBefore('-').lowercase() }
    }

    private fun recordUserChosenLanguage(langCode: String) {
        if (isHelper(langCode)) return
        val existing = metaPrefs.getString("user_chosen_langs", "").orEmpty()
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
        existing.add(langCode)
        metaPrefs.edit().putString("user_chosen_langs", existing.joinToString(",")).apply()
    }

    fun getPackForLanguage(langCode: String): TinyAsrCatalogEntry? {
        val resolved = resolveByCode()
        val key = normalizeCode(langCode)
        resolved[key]?.let { return it }
        val base = key.substringBefore('-')
        return resolved.entries.firstOrNull { it.key.substringBefore('-') == base }?.value
    }

    fun getFile(fileName: String): File = File(modelsDir, fileName)

    fun isFileReady(fileName: String, maxVersion: Int = libVersion): Boolean {
        val f = getFile(fileName)
        if (!f.exists() || f.length() < 1024L) return false
        val savedVer = metaPrefs.getInt("ver_$fileName", 0)
        return savedVer in 1..maxVersion
    }

    fun helperFile(helperCode: String): File? {
        val entry = resolveByCode()[normalizeCode(helperCode)] ?: return null
        return if (isFileReady(entry.fileName, entry.version)) getFile(entry.fileName) else null
    }

    fun hasRequiredHelpers(): Boolean =
        helperFile("silero-vad") != null && helperFile("tinylid") != null

    fun hasAnySpeechPack(): Boolean = getDownloadedLanguageCodes().isNotEmpty()

    fun totalDownloadedBytes(): Long =
        modelsDir.listFiles()
            ?.filter {
                it.isFile && it.name != "models.json" &&
                    !it.name.endsWith(".tmp") && !it.name.endsWith(".part")
            }
            ?.sumOf { it.length() } ?: 0L

    suspend fun downloadLanguagePack(langCode: String): Boolean = downloadMutex.withLock {
        val label = Locale.forLanguageTag(langCode.substringBefore('-'))
            .getDisplayLanguage(Locale.getDefault())
            .replaceFirstChar { it.uppercaseChar() }
            .ifBlank { langCode.uppercase() }

        // 1) Make sure helper packs exist first (if one fails, stop and show clear error)
        val helpers = listOf("silero-vad" to "voice detector", "tinylid" to "auto-detect", "tinypar" to "paragraphs")
        for ((hCode, hLabel) in helpers) {
            val hEntry = resolveByCode()[normalizeCode(hCode)] ?: continue
            if (!isFileReady(hEntry.fileName, hEntry.version)) {
                val ok = downloadEntryWithRetry(hEntry, hLabel, langCode)
                if (!ok) return@withLock false
            }
        }

        // 2) Download speech model pack
        val entry = getPackForLanguage(langCode) ?: run {
            _downloadProgress.value = ModelDownloadProgress(
                packFileName = langCode,
                langCode = langCode,
                progress = 0f,
                statusText = "Couldn't find $label. Refresh list & retry.",
                isError = true,
            )
            return@withLock false
        }

        val ok = if (isFileReady(entry.fileName, entry.version)) {
            true
        } else {
            downloadEntryWithRetry(entry, label, langCode)
        }

        if (ok) {
            recordUserChosenLanguage(langCode)
            _refreshVersion.value++
            _downloadProgress.value = null
        }
        ok
    }

    private suspend fun downloadEntryWithRetry(
        entry: TinyAsrCatalogEntry,
        label: String,
        langCode: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val target = getFile(entry.fileName)
        val gzPart = File(modelsDir, "${entry.fileName}.gz.part")
        val tmpOut = File(modelsDir, "${entry.fileName}.tmp")

        var lastError = "Network error"

        for (attempt in 1..MAX_RETRIES) {
            try {
                // Ensure storage directory exists
                modelsDir.mkdirs()

                val existingBytes = if (gzPart.exists()) gzPart.length() else 0L
                _downloadProgress.value = ModelDownloadProgress(
                    packFileName = entry.fileName,
                    langCode = langCode,
                    progress = 0.02f,
                    statusText = if (attempt == 1) "Connecting to download $label…"
                    else "Retrying $label ($attempt/$MAX_RETRIES)…",
                )

                val reqBuilder = Request.Builder()
                    .url(entry.modelUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept-Encoding", "identity")
                    .header("Accept", "*/*")

                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }

                client.newCall(reqBuilder.build()).execute().use { res ->
                    if (res.code == 416) {
                        // Already completely downloaded on disk
                    } else if (!res.isSuccessful) {
                        if (res.code in 400..499 && res.code != 408 && res.code != 429) {
                            lastError = "Server returned HTTP ${res.code}"
                            gzPart.delete()
                            throw IOException(lastError)
                        }
                        throw IOException("HTTP ${res.code}")
                    } else {
                        val isResumed = res.code == 206 && existingBytes > 0L
                        val body = res.body ?: throw IOException("Empty response")
                        val contentLen = body.contentLength()
                        val totalBytes = when {
                            isResumed && contentLen > 0L -> existingBytes + contentLen
                            contentLen > 0L -> contentLen
                            else -> -1L
                        }

                        var downloaded = if (isResumed) existingBytes else 0L
                        val buf = ByteArray(32 * 1024)
                        var lastUiEmitMs = 0L

                        FileOutputStream(gzPart, isResumed).use { out ->
                            body.byteStream().use { inp ->
                                while (true) {
                                    val n = inp.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    downloaded += n
                                    val now = System.currentTimeMillis()
                                    if (now - lastUiEmitMs >= 120L) {
                                        lastUiEmitMs = now
                                        val frac = if (totalBytes > 0L) {
                                            (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0.02f, 0.92f)
                                        } else {
                                            0.5f
                                        }
                                        val mbDone = downloaded / (1024f * 1024f)
                                        val text = if (totalBytes > 0L) {
                                            val mbAll = totalBytes / (1024f * 1024f)
                                            String.format(Locale.US, "Downloading %s · %.1f / %.1f MB", label, mbDone, mbAll)
                                        } else {
                                            String.format(Locale.US, "Downloading %s · %.1f MB", label, mbDone)
                                        }
                                        _downloadProgress.value = ModelDownloadProgress(
                                            packFileName = entry.fileName,
                                            langCode = langCode,
                                            progress = frac,
                                            statusText = text,
                                        )
                                    }
                                }
                            }
                            out.flush()
                            runCatching { out.fd.sync() }
                        }

                        if (totalBytes > 0L && gzPart.length() < totalBytes) {
                            throw IOException("Incomplete download (${gzPart.length()} / $totalBytes bytes)")
                        }
                    }
                }

                // Stage 2: Verify & extract safely
                _downloadProgress.value = ModelDownloadProgress(
                    packFileName = entry.fileName,
                    langCode = langCode,
                    progress = 0.95f,
                    statusText = "Unpacking $label…",
                )

                val isGzip = isGzipFile(gzPart)
                val extractBuf = ByteArray(32 * 1024)
                if (tmpOut.exists()) tmpOut.delete()

                if (isGzip) {
                    GZIPInputStream(BufferedInputStream(FileInputStream(gzPart), 32 * 1024)).use { gz ->
                        FileOutputStream(tmpOut).use { out ->
                            while (true) {
                                val n = gz.read(extractBuf)
                                if (n < 0) break
                                out.write(extractBuf, 0, n)
                            }
                            out.flush()
                            runCatching { out.fd.sync() }
                        }
                    }
                } else {
                    gzPart.copyTo(tmpOut, overwrite = true)
                }

                if (tmpOut.length() < 1024L) {
                    gzPart.delete()
                    tmpOut.delete()
                    throw IOException("Downloaded file was empty or corrupted")
                }

                if (target.exists()) target.delete()
                if (!tmpOut.renameTo(target)) {
                    tmpOut.copyTo(target, overwrite = true)
                    tmpOut.delete()
                }
                gzPart.delete()

                metaPrefs.edit()
                    .putInt("ver_${entry.fileName}", entry.version)
                    .putString("url_${entry.fileName}", entry.modelUrl)
                    .apply()

                _refreshVersion.value++
                return@withContext true
            } catch (t: Throwable) {
                tmpOut.delete()
                if (t is java.util.zip.ZipException) {
                    gzPart.delete()
                }
                lastError = friendlyError(t)
                if (attempt < MAX_RETRIES) {
                    delay(1200L * attempt)
                }
            }
        }

        _downloadProgress.value = ModelDownloadProgress(
            packFileName = entry.fileName,
            langCode = langCode,
            progress = 0f,
            statusText = "Failed to download $label: $lastError",
            isError = true,
        )
        false
    }

    private fun isGzipFile(file: File): Boolean {
        if (!file.exists() || file.length() < 2L) return false
        return runCatching {
            FileInputStream(file).use { inp ->
                val b0 = inp.read()
                val b1 = inp.read()
                b0 == 0x1F && b1 == 0x8B
            }
        }.getOrDefault(false)
    }

    private fun friendlyError(t: Throwable): String {
        val msg = t.message.orEmpty()
        return when {
            msg.contains("Unable to resolve host", ignoreCase = true) -> "No internet connection or DNS error"
            msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space", ignoreCase = true) -> "Not enough storage space"
            msg.contains("timeout", ignoreCase = true) -> "Connection timed out — tap Retry"
            msg.contains("unexpected end of stream", ignoreCase = true) -> "Connection dropped — tap Retry"
            msg.contains("EOF", ignoreCase = true) -> "Incomplete file — tap Retry"
            msg.isNotBlank() -> msg.take(70)
            else -> "Network failure — tap Retry"
        }
    }

    fun deletePack(fileName: String) {
        getFile(fileName).delete()
        File(modelsDir, "$fileName.gz.part").delete()
        File(modelsDir, "$fileName.tmp").delete()
        metaPrefs.edit().remove("ver_$fileName").remove("url_$fileName").apply()
        _refreshVersion.value++
    }

    fun clearDownloadError() {
        _downloadProgress.value = null
    }

    private fun isHelper(code: String): Boolean {
        val c = normalizeCode(code)
        return c == "tinylid" || c == "tinypar" || c == "silero-vad"
    }

    private fun normalizeCode(code: String): String = code.lowercase().replace('_', '-')

    companion object {
        const val MODELS_JSON_URL =
            "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models.json"
        const val MAX_SUPPORTED_VERSION = 10
        private const val MAX_RETRIES = 3
        private const val USER_AGENT = "TinyFlow/2.6 (Android)"
        val QUICK_PRESET_BASES = setOf("en", "hi", "mr", "ur", "es", "fr", "de")

        private val FALLBACK_MODELS_JSON = """
            [
              { "languages": ["tinylid"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/tinylid.bin.gz", "version": 10 },
              { "languages": ["tinypar"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/tinypar.tpar.gz", "version": 10 },
              { "languages": ["silero-vad"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/silero_vad.onnx.gz", "version": 10 },
              { "languages": ["en", "ru", "uk"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-ru-uk.tzf.gz", "version": 10 },
              { "languages": ["hi", "hi-Deva", "mr", "mr-Deva", "ur"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/hi-mr-ur.tzf.gz", "version": 10 },
              { "languages": ["es", "it", "pt"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-es-it-pt.tzf.gz", "version": 10 },
              { "languages": ["fr", "de"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/fr-de.tzf.gz", "version": 10 },
              { "languages": ["bn"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/bn.tzf.gz", "version": 10 },
              { "languages": ["ta", "te", "kn", "ml"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/ta-te-kn-ml.tzf.gz", "version": 10 },
              { "languages": ["gu", "pa", "si", "or", "as"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/gu-bn-pa-si-or-as.tzf.gz", "version": 10 },
              { "languages": ["zh-Hans", "zh-Hant"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/zh.tzf.gz", "version": 10 },
              { "languages": ["ja", "ja-Hira", "ja-Kana"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/ja.tzf.gz", "version": 10 },
              { "languages": ["ko"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/ko.tzf.gz", "version": 10 },
              { "languages": ["ar", "ar-EG", "ar-Levantine", "ar-Gulf"], "model": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/ar.tzf.gz", "version": 10 }
            ]
        """.trimIndent()
    }
}
