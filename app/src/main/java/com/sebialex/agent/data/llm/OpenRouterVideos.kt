package com.sebialex.agent.data.llm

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
 * generate_video through OpenRouter's Videos API (`POST https://openrouter.ai/api/v1/videos`).
 * The request returns a `polling_url`; poll it until the job completes, then download
 * `unsigned_urls[0]`. Uses the OpenRouter key ring (a failing key rotates like chat requests do).
 */
class OpenRouterVideos(
    private val keys: KeyPool,
    /** Chosen in Settings > Models > Video generation. */
    private val model: () -> String,
    private val endpoint: String = VideoModels.OPENROUTER_VIDEOS_ENDPOINT,
) : VideoGenerator {

    override suspend fun generate(prompt: String, options: VideoOptions): GeneratedVideo = withContext(Dispatchers.IO) {
        var key = keys.activeKey(KeyPool.OPENROUTER) ?: throw IOException("no OpenRouter key: add one in Settings > Models")
        val tried = HashSet<String>()
        while (true) {
            tried += key
            try {
                return@withContext request(key, prompt, options).also { keys.markKeyOk(KeyPool.OPENROUTER, key) }
            } catch (e: IOException) {
                if (!KeyPool.isKeyFailure(e.message)) throw e
                val next = keys.rotateKey(KeyPool.OPENROUTER, key, e.message.orEmpty())
                if (next == null || next in tried) throw e
                key = next
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IOException("unreachable")
    }

    private suspend fun request(key: String, prompt: String, options: VideoOptions): GeneratedVideo {
        val body = buildJsonObject {
            put("model", model())
            put("prompt", prompt)
            options.seconds?.let { put("duration", it) }
            options.resolution?.let { put("resolution", it) }
            options.aspectRatio?.takeIf { it.matches(Regex("^\\d{1,2}:\\d{1,2}$")) }?.let { put("aspect_ratio", it) }
            options.negativePrompt?.takeIf { it.isNotBlank() }?.let { put("negative_prompt", it) }
            options.seed?.let { put("seed", it) }
        }.toString()
        val created = post(key, body)
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val root = json.parseToJsonElement(created).jsonObject
        val pollingUrl = (root["polling_url"] as? JsonPrimitive)?.content
            ?: throw IOException("OpenRouter did not return a polling_url")
        return awaitDone(key, pollingUrl)
    }

    /** Polls the job until it completes, then downloads the first unsigned URL. */
    private suspend fun awaitDone(key: String, pollingUrl: String): GeneratedVideo {
        val deadline = System.currentTimeMillis() + MAX_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            delay(POLL_MS)
            val conn = URL(pollingUrl).openConnection() as HttpURLConnection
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
                        val urls = (root["unsigned_urls"] as? kotlinx.serialization.json.JsonArray)
                        val url = urls?.mapNotNull { (it as? JsonPrimitive)?.content }?.firstOrNull()
                            ?: (root["url"] as? JsonPrimitive)?.content
                            ?: throw IOException("OpenRouter job completed but returned no video URL")
                        return download(url)
                    }
                    "failed", "error" -> {
                        val err = (root["error"] as? JsonPrimitive)?.content
                            ?: (root["message"] as? JsonPrimitive)?.content
                            ?: "unknown error"
                        throw IOException("OpenRouter video generation failed: $err")
                    }
                    "processing", "pending", "queued", "running", "in_progress" -> continue
                    else -> continue
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("OpenRouter video was not ready within ${MAX_WAIT_MS / 60_000} minutes")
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
            conn.setRequestProperty("HTTP-Referer", "https://github.com/sebialex1/ai-agent-android")
            conn.setRequestProperty("X-Title", "Agent for Android")
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = MediaModels.errorDetail(text)
                val hint = when (code) {
                    402 -> " — video generation needs more OpenRouter credit: top up or pick a cheaper model."
                    403 -> " — the video provider denied this model: pick a different one in Settings > Models > Video generation."
                    else -> ""
                }
                throw IOException("HTTP $code" + (if (!detail.isNullOrBlank()) ": $detail" else "") + hint)
            }
            return text
        } finally {
            conn.disconnect()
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
