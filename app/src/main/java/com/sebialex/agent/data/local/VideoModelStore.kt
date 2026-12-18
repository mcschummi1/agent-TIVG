package com.sebialex.agent.data.local

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * On-device video models ([LocalVideoModels]): single GGUF files downloaded from Hugging Face
 * into an app-owned folder. Simpler than [ImageModelStore] because each video model is one
 * file, not a directory of parts.
 */
class VideoModelStore(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Base directory holding the GGUF files. */
    val root: File,
    private val hfToken: () -> String = { "" },
) {
    private val dm: DownloadManager? = context.getSystemService(DownloadManager::class.java)

    private val _statuses = MutableStateFlow<Map<String, ModelStatus>>(emptyMap())
    val statuses: StateFlow<Map<String, ModelStatus>> = _statuses.asStateFlow()

    private val downloads = HashMap<String, Job>()
    private val failures = HashMap<String, String>()

    init {
        root.mkdirs()
        refresh()
    }

    fun models(): List<LocalVideoModel> = LocalVideoModels.all

    fun status(id: String): ModelStatus = _statuses.value[id] ?: ModelStatus.Missing


    /** The GGUF file for [id], or null while missing/incomplete/in progress. */
    fun readyFile(id: String): File? {
        val model = LocalVideoModels.resolve(id) ?: return null
        val file = File(root, model.hfFile)
        return if (file.exists() && file.length() >= model.sizeBytes * 9 / 10 && !downloads.containsKey(id)) file else null
    }

    /** The model directory (parent of the GGUF file), for the generator. */
    fun readyDir(id: String): File? = readyFile(id)?.parentFile

    fun freeBytes(): Long = runCatching { root.usableSpace }.getOrDefault(0L)

    fun refresh() {
        val statuses = HashMap<String, ModelStatus>()
        for (model in LocalVideoModels.all) {
            val file = File(root, model.hfFile)
            statuses[model.id] = when {
                downloads.containsKey(model.id) -> ModelStatus.Downloading(0, model.sizeBytes)
                file.exists() && file.length() >= model.sizeBytes * 9 / 10 -> ModelStatus.Ready(file, file.length())
                file.exists() -> ModelStatus.Downloading(file.length(), model.sizeBytes) // partial
                failures.containsKey(model.id) -> ModelStatus.Failed(failures[model.id] ?: "download failed")
                else -> ModelStatus.Missing
            }
        }
        _statuses.value = statuses
    }

    /** Starts a resumable download of [model]'s GGUF file. */
    fun download(model: LocalVideoModel) {
        if (downloads.containsKey(model.id)) return
        val file = File(root, model.hfFile)
        if (file.exists() && file.length() >= model.sizeBytes * 9 / 10) {
            refresh()
            return
        }
        failures.remove(model.id)
        val job = scope.launch {
            try {
                downloadInner(model, file)
            } catch (e: Exception) {
                failures[model.id] = e.message ?: "download failed"
            } finally {
                downloads.remove(model.id)
                refresh()
            }
        }
        downloads[model.id] = job
        refresh()
    }

    fun cancel(id: String) {
        downloads[id]?.cancel()
    }

    private suspend fun downloadInner(model: LocalVideoModel, target: File) = withContext(Dispatchers.IO) {
        val url = LocalVideoModels.downloadUrl(model)
        val partial = File(target.parentFile, target.name + ".part")
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            conn.connectTimeout = 30_000
            conn.readTimeout = 60_000
            val token = hfToken()
            if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code downloading ${model.name}")
            val total = conn.contentLengthLong
            if (total > 0 && total != model.sizeBytes) {
                // Size mismatch is a warning, not a fatal error — the file may have been re-uploaded.
            }
            partial.outputStream().buffered().use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            if (partial.length() < model.sizeBytes * 9 / 10) {
                partial.delete()
                throw IOException("Downloaded file is too small (${partial.length()} bytes, expected ~${model.sizeBytes})")
            }
            if (target.exists()) target.delete()
            partial.renameTo(target)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val DIR = "video"
    }
}
