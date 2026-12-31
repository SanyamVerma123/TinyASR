package com.tinyflow.app.asr

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class TinyAsrPackSpec(
    val id: String,
    val title: String,
    val languages: String,
    val isoCodes: List<String>,
    val archiveName: String,
    val extractedName: String,
    val sizeMiB: Int,
)

object TinyAsrCatalog {
    const val BASE_URL = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/"

    val packs = listOf(
        TinyAsrPackSpec(
            id = "tinyasr-en-ru-uk",
            title = "TinyASR INT4 · EN / RU / UK",
            languages = "EN · RU · UK",
            isoCodes = listOf("en", "ru", "uk"),
            archiveName = "en-ru-uk.tzf.gz",
            extractedName = "en-ru-uk.tzf",
            sizeMiB = 34,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-en-es-it-pt",
            title = "TinyASR INT4 · ES / IT / PT",
            languages = "ES · IT · PT",
            isoCodes = listOf("es", "it", "pt"),
            archiveName = "en-es-it-pt.tzf.gz",
            extractedName = "en-es-it-pt.tzf",
            sizeMiB = 33,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-fr-de",
            title = "TinyASR INT4 · FR / DE",
            languages = "FR · DE",
            isoCodes = listOf("fr", "de"),
            archiveName = "fr-de.tzf.gz",
            extractedName = "fr-de.tzf",
            sizeMiB = 33,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-hi-mr-ur",
            title = "TinyASR INT4 · HI / MR / UR",
            languages = "HI · MR · UR",
            isoCodes = listOf("hi", "mr", "ur"),
            archiveName = "hi-mr-ur.tzf.gz",
            extractedName = "hi-mr-ur.tzf",
            sizeMiB = 32,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-ar",
            title = "TinyASR INT4 · Arabic",
            languages = "AR",
            isoCodes = listOf("ar"),
            archiveName = "ar.tzf.gz",
            extractedName = "ar.tzf",
            sizeMiB = 32,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-gu-bn-pa-si-or-as",
            title = "TinyASR INT4 · East Indic & Sinhala",
            languages = "GU · BN · PA · SI · OR · AS",
            isoCodes = listOf("gu", "bn", "pa", "si", "or", "as"),
            archiveName = "gu-bn-pa-si-or-as.tzf.gz",
            extractedName = "gu-bn-pa-si-or-as.tzf",
            sizeMiB = 37,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-ta-te-kn-ml",
            title = "TinyASR INT4 · Dravidian Languages",
            languages = "TA · TE · KN · ML",
            isoCodes = listOf("ta", "te", "kn", "ml"),
            archiveName = "ta-te-kn-ml.tzf.gz",
            extractedName = "ta-te-kn-ml.tzf",
            sizeMiB = 37,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-ja",
            title = "TinyASR INT4 · Japanese",
            languages = "JA",
            isoCodes = listOf("ja"),
            archiveName = "ja.tzf.gz",
            extractedName = "ja.tzf",
            sizeMiB = 37,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-zh",
            title = "TinyASR INT4 · Chinese",
            languages = "ZH",
            isoCodes = listOf("zh"),
            archiveName = "zh.tzf.gz",
            extractedName = "zh.tzf",
            sizeMiB = 38,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-ko",
            title = "TinyASR INT4 · Korean",
            languages = "KO",
            isoCodes = listOf("ko"),
            archiveName = "ko.tzf.gz",
            extractedName = "ko.tzf",
            sizeMiB = 36,
        ),
        TinyAsrPackSpec(
            id = "tinyasr-pl-cs-sk",
            title = "TinyASR INT4 · PL / CS / SK",
            languages = "PL · CS · SK",
            isoCodes = listOf("pl", "cs", "sk"),
            archiveName = "pl-cs-sk.tzf.gz",
            extractedName = "pl-cs-sk.tzf",
            sizeMiB = 32,
        ),
    )

    val coreArchives = listOf(
        "silero_vad.onnx.gz" to "silero_vad.onnx",
        "tinylid.bin.gz" to "tinylid.bin",
        "tinypar.tpar.gz" to "tinypar.tpar",
    )

    fun findPack(id: String): TinyAsrPackSpec? = packs.find { it.id == id }

    fun resolvePackForLanguage(isoCode: String): TinyAsrPackSpec {
        val normalized = isoCode.trim().lowercase().substringBefore('-').substringBefore('_')
        return packs.find { normalized in it.isoCodes } ?: packs.first()
    }
}

/**
 * Downloads and gunzips TinyASR INT4 model packs and core Silero VAD / tinylid / tinypar modules
 * exclusively from TelegramMessenger/TinyASR on HuggingFace using OkHttp.
 */
class TinyAsrModelManager(context: Context) {

    private val modelDir = File(context.filesDir, "tinyasr").apply { mkdirs() }

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun localFileFor(extractedName: String): File = File(modelDir, extractedName)

    fun isPackInstalled(packId: String): Boolean {
        val spec = TinyAsrCatalog.findPack(packId) ?: return false
        return localFileFor(spec.extractedName).exists() &&
            localFileFor("silero_vad.onnx").exists() &&
            localFileFor("tinylid.bin").exists()
    }

    fun hasAnyInstalledPack(): Boolean =
        TinyAsrCatalog.packs.any { localFileFor(it.extractedName).exists() }

    fun listInstalledPackIds(): Set<String> =
        TinyAsrCatalog.packs.filter { isPackInstalled(it.id) }.map { it.id }.toSet()

    fun deletePack(packId: String): Boolean {
        val spec = TinyAsrCatalog.findPack(packId) ?: return false
        val file = localFileFor(spec.extractedName)
        return if (file.exists()) file.delete() else false
    }

    suspend fun ensureCoreModulesInstalled(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            TinyAsrCatalog.coreArchives.forEach { (archive, target) ->
                if (!localFileFor(target).exists()) {
                    downloadAndGunzip(
                        url = TinyAsrCatalog.BASE_URL + archive,
                        destination = localFileFor(target),
                    )
                }
            }
        }
    }

    suspend fun ensurePackForAutoDetectedLanguage(
        isoCode: String,
        autoDownload: Boolean,
    ): TinyAsrPackSpec? {
        val spec = TinyAsrCatalog.resolvePackForLanguage(isoCode)
        if (isPackInstalled(spec.id)) return spec
        if (!autoDownload) return null
        val result = installPackWithCoreModules(spec.id)
        return if (result.isSuccess) spec else null
    }

    suspend fun installPackWithCoreModules(
        packId: String,
        onProgress: (Float) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val spec = TinyAsrCatalog.findPack(packId)
                ?: error("Unknown TinyASR pack: $packId")

            TinyAsrCatalog.coreArchives.forEachIndexed { idx, (archive, target) ->
                if (!localFileFor(target).exists()) {
                    downloadAndGunzip(
                        url = TinyAsrCatalog.BASE_URL + archive,
                        destination = localFileFor(target),
                    )
                }
                onProgress(0.15f + idx * 0.1f)
            }

            val packOut = localFileFor(spec.extractedName)
            if (!packOut.exists()) {
                downloadAndGunzip(
                    url = TinyAsrCatalog.BASE_URL + spec.archiveName,
                    destination = packOut,
                    onFileProgress = { frac -> onProgress(0.35f + frac * 0.65f) },
                )
            }
            onProgress(1.0f)
            packOut
        }
    }

    private fun downloadAndGunzip(
        url: String,
        destination: File,
        onFileProgress: (Float) -> Unit = {},
    ) {
        val tempFile = File(destination.parentFile, "${destination.name}.tmp")
        val request = Request.Builder().url(url).build()
        okHttp.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("Failed to download TinyASR asset (${response.code}): $url")
            }
            val body = response.body ?: error("Empty response body for $url")
            val totalBytes = body.contentLength().coerceAtLeast(1L)
            var downloadedBytes = 0L
            val countingStream = object : java.io.FilterInputStream(body.byteStream()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val count = super.read(b, off, len)
                    if (count > 0) {
                        downloadedBytes += count
                        if (body.contentLength() > 0L) {
                            onFileProgress((downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f))
                        }
                    }
                    return count
                }
            }
            GZIPInputStream(countingStream).use { gzipIn ->
                FileOutputStream(tempFile).use { out ->
                    gzipIn.copyTo(out, bufferSize = 16 * 1024)
                }
            }
        }
        if (!tempFile.renameTo(destination)) {
            tempFile.copyTo(destination, overwrite = true)
            tempFile.delete()
        }
    }
}
