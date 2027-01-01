package com.tinyflow.app.asr

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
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
    val progress: Float,
    val statusText: String,
)

/**
 * Fetches Telegram's official TinyASR models.json, applies the exact v10 version
 * resolution rule from INTEGRATION.md, downloads and gunzips packs atomically,
 * and manages helper packs (silero-vad, tinylid, tinypar).
 */
class TinyAsrModelManager(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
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
        _catalog.value = parseCatalog(raw ?: FALLBACK_MODELS_JSON)
    }

    suspend fun refreshCatalog(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val lastFetch = metaPrefs.getLong("manifest_fetched_at", 0L)
        val stale = System.currentTimeMillis() - lastFetch > 24 * 60 * 60 * 1000L
        if (!force && manifestCacheFile.exists() && !stale) return@withContext true

        return@withContext runCatching {
            val req = Request.Builder().url(MODELS_JSON_URL).build()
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

    /**
     * Exact per-code resolution rule from INTEGRATION.md:
     * keep the entry with the highest version <= libVersion.
     */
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

        // Priority order: presets (en, hi, mr, ur) -> downloaded -> catalog order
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
        modelsDir.listFiles()?.filter { it.isFile && it.name != "models.json" && !it.name.endsWith(".tmp") }
            ?.sumOf { it.length() } ?: 0L

    suspend fun ensureHelpersDownloaded(): Boolean {
        val helpers = listOf("silero-vad", "tinylid", "tinypar")
        var ok = true
        for (h in helpers) {
            val entry = resolveByCode()[normalizeCode(h)] ?: continue
            if (!isFileReady(entry.fileName, entry.version)) {
                ok = downloadEntry(entry, h) && ok
            }
        }
        return ok
    }

    suspend fun downloadLanguagePack(langCode: String): Boolean {
        val helpersOk = ensureHelpersDownloaded()
        val entry = getPackForLanguage(langCode) ?: return false
        recordUserChosenLanguage(langCode)
        if (isFileReady(entry.fileName, entry.version)) {
            _refreshVersion.value++
            return helpersOk
        }
        return downloadEntry(entry, langCode.uppercase())
    }

    suspend fun downloadEntry(entry: TinyAsrCatalogEntry, label: String): Boolean =
        withContext(Dispatchers.IO) {
            val target = getFile(entry.fileName)
            val tmp = File(modelsDir, "${entry.fileName}.tmp")
            _downloadProgress.value = ModelDownloadProgress(
                packFileName = entry.fileName,
                progress = 0.02f,
                statusText = "Downloading $label…",
            )
            return@withContext try {
                val req = Request.Builder().url(entry.modelUrl).build()
                client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) {
                        _downloadProgress.value = ModelDownloadProgress(
                            entry.fileName, 0f, "Download failed (HTTP ${res.code})",
                        )
                        return@use false
                    }
                    val body = res.body ?: return@use false
                    val total = body.contentLength().coerceAtLeast(1L)
                    var read = 0L
                    val buf = ByteArray(16 * 1024)

                    GZIPInputStream(body.byteStream()).use { gz ->
                        FileOutputStream(tmp).use { out ->
                            while (true) {
                                val n = gz.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                read += n
                                val est = (read.toFloat() / (total * 1.15f)).coerceIn(0.03f, 0.96f)
                                _downloadProgress.value = ModelDownloadProgress(
                                    packFileName = entry.fileName,
                                    progress = est,
                                    statusText = "Downloading $label (${read / (1024 * 1024)} MB)…",
                                )
                            }
                            out.fd.sync()
                        }
                    }

                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                    metaPrefs.edit()
                        .putInt("ver_${entry.fileName}", entry.version)
                        .putString("url_${entry.fileName}", entry.modelUrl)
                        .apply()

                    _refreshVersion.value++
                    _downloadProgress.value = null
                    true
                }
            } catch (t: Throwable) {
                tmp.delete()
                _downloadProgress.value = ModelDownloadProgress(
                    entry.fileName, 0f, "Error: ${t.message ?: "Network failure"}",
                )
                false
            }
        }

    fun deletePack(fileName: String) {
        getFile(fileName).delete()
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
