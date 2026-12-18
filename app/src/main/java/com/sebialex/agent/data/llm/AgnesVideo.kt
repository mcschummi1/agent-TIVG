package com.sebialex.agent.data.llm

import com.sebialex.agent.data.secure.SecureSettings
import com.sebialex.agent.domain.agent.KeyPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * generate_video through Agnes AI (`POST https://apihub.agnes-ai.com/v1/videos`).
 * The request is accepted, then the job is polled at `/agnesapi?video_id=<id>` until it
 * completes, and the resulting video URL is downloaded. Uses the Agnes key ring.
 */
class AgnesVideo(
    private val keys: KeyPool,
    /** Chosen in Settings > Models > Video generation; [VideoModels.AGNES_MODEL] until picked. */
    private val model: () -> String = { VideoModels.AGNES_MODEL },
    private val endpoint: String = VideoModels.AGNES_ENDPOINT,
    private val pollEndpoint: String = VideoModels.AGNES_POLL_ENDPOINT,
) : VideoGenerator {

    override suspend fun generate(prompt: String, options: VideoOptions): GeneratedVideo = withContext(Dispatchers.IO) {
        var key = keys.activeKey(ring()) ?: throw IOException("no Agnes AI key: add one in Settings > Models > Video generation")
        val tried = HashSet<String>()
        while (true) {
            tried += key
            try {
                return@withContext request(key, prompt, options).also { keys.markKeyOk(ring(), key) }
            } catch (e: IOException) {
                if (!KeyPool.isKeyFailure(e.message)) throw e
                val next = keys.rotateKey(ring(), key, e.message.orEmpty())
                if (next == null || next in tried) throw e
                key = next
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IOException("unreachable")
    }

    private fun ring(): String = SecureSettings.PROVIDER_AGNES

    private suspend fun request(key: String, prompt: String, options: VideoOptions): GeneratedVideo {
        val seconds = options.seconds?.coerceIn(4, 12)?.toString() ?: "5"
        val body = buildJsonObject {
            put("model", model())
            put("prompt", prompt)
            put("mode", "text")
            put("seconds", seconds)
            put("size", options.resolution?.let { if (it.endsWith("P", true)) it.uppercase() else "720P" } ?: "720P")
            options.aspectRatio?.takeIf { it.matches(Regex("^\\d{1,2}:\\d{1,2}$")) }?.let { put("aspect_ratio", it) }
            put("n", 1)
            options.negativePrompt?.takeIf { it.isNotBlank() }?.let { put("negative_prompt", it) }
            options.seed?.let { put("seed", it) }
        }.toString()
        val created = post(key, body)
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val root = json.parseToJsonElement(created).jsonObject
        val videoId = (root["video_id"] as? JsonPrimitive)?.content
            ?: (root["id"] as? JsonPrimitive)?.content
            ?: throw IOException("Agnes AI did not return a video id")
        val url = awaitDone(key, videoId)
        return download(url)
    }

    /** Polls the job until it completes, then returns the video download URL. */
    private suspend fun awaitDone(key: String, videoId: String): String {
        val deadline = System.currentTimeMillis() + MAX_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            delay(POLL_MS)
            val conn = URL("$pollEndpoint?video_id=$videoId&model_name=${model()}").openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 20_000
                conn.readTimeout = 60_000
                conn.setRequestProperty("Authorization", "Bearer ${key.trim()}")
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw IOException("HTTP $code while polling the video job: $text")
                val json = Json { ignoreUnknownKeys = true; isLenient = true }
                val root = json.parseToJsonElement(text).jsonObject
                val status = (root["status"] as? JsonPrimitive)?.content?.lowercase()
                when (status) {
                    "completed", "complete", "done", "succeeded" -> {
                        return (root["url"] as? JsonPrimitive)?.content
                            ?: (root["video_url"] as? JsonPrimitive)?.content
                            ?: throw IOException("Agnes AI job completed but returned no video URL")
                    }
                    "failed", "error" -> {
                        val err = (root["error"] as? JsonPrimitive)?.content
                            ?: (root["message"] as? JsonPrimitive)?.content
                            ?: "unknown error"
                        throw IOException("Agnes AI video generation failed: $err")
                    }
                    "processing", "pending", "queued", "running" -> continue
                    else -> continue // unknown status: keep polling
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Agnes AI video was not ready within ${MAX_WAIT_MS / 60_000} minutes")
    }

    private fun post(key: String, body: String): String {
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer ${key.trim()}")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = MediaModels.errorDetail(text)
                throw IOException(errorText(code, detail))
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun errorText(code: Int, detail: String?): String {
        val at = if (detail.isNullOrBlank()) "" else ": $detail"
        return when (code) {
            401, 402 -> "Agnes AI rejected the request (HTTP $code): the key is missing, spent or out of credit. Check it in Settings > Models > Video generation."
            429 -> "Agnes AI is rate limiting video requests (HTTP 429). Wait a moment and try again."
            403 -> "Agnes AI refused this prompt (HTTP 403): its safety filter declined it.$at"
            in 500..599 -> "Agnes AI had a server error (HTTP $code)$at. Try again in a moment."
            else -> "HTTP $code$at"
        }
    }

    private fun download(url: String): GeneratedVideo {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 300_000
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("could not download the generated video (HTTP $code)")
            return GeneratedVideo(conn.inputStream.use { it.readBytes() }, conn.contentType ?: "video/mp4")
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val POLL_MS = 5_000L
        const val MAX_WAIT_MS = 15 * 60_000L
    }
}
