package com.sebialex.agent.data.llm

import com.sebialex.agent.data.secure.SecureSettings
import com.sebialex.agent.domain.agent.KeyPool

/**
 * The model that generate_video uses: which provider serves it plus the model id there, so the
 * same id on two providers never collides. [provider] is one of [PROVIDER_AGNES],
 * [PROVIDER_OPENROUTER], [PROVIDER_MAGICHOUR], [PROVIDER_POLLINATIONS], [PROVIDER_DEVICE]
 * (on-device LTX-Video), or `custom:<provider id>`.
 */
data class VideoModelRef(val provider: String, val model: String)

/** One video model the user can pick, with the provider it runs on. */
data class VideoModelOption(
    val ref: VideoModelRef,
    val providerName: String,
    /** Display name. */
    val name: String,
    /** Why the model is listed. */
    val source: String,
    /** Rough cost hint shown in Settings when known (e.g. "~$0.05/clip"). */
    val costHint: String? = null,
)

/**
 * Which providers can generate video, and which of their models. Only real, documented
 * capabilities are listed:
 * - Agnes AI: `POST https://apihub.agnes-ai.com/v1/videos` (model `agnes-video-2.5-flash`);
 * - OpenRouter: video models from its catalog (`/api/v1/videos`);
 * - Magic Hour: video models from its catalog;
 * - Pollinations: keyed video endpoint (no free anonymous tier for video);
 * - On-device: LTX-Video 2B distilled (GGUF Q4_0/Q8_0) via Vulkan GPU, CPU fallback, or
 *   Snapdragon NPU where supported.
 */
object VideoModels {
    const val PROVIDER_AGNES = "agnes"
    const val PROVIDER_OPENROUTER = KeyPool.OPENROUTER
    const val PROVIDER_MAGICHOUR = "magichour"
    const val PROVIDER_POLLINATIONS = SecureSettings.PROVIDER_POLLINATIONS
    /** generate_video runs on the phone itself (Settings > Models > Video generation), no provider. */
    const val PROVIDER_DEVICE = "device"

    const val AGNES_ENDPOINT = "https://apihub.agnes-ai.com/v1/videos"
    const val AGNES_POLL_ENDPOINT = "https://apihub.agnes-ai.com/agnesapi"
    const val AGNES_MODEL = "agnes-video-2.5-flash"

    const val OPENROUTER_VIDEOS_ENDPOINT = "https://openrouter.ai/api/v1/videos"

    /** Magic Hour's video generation endpoint. */
    const val MAGICHOUR_ENDPOINT = "https://api.magic-hour.ai/v1/video/generations"

    /** What generate_video used before the picker existed; shown as the default until the user picks. */
    val DEFAULT = VideoModelRef(PROVIDER_POLLINATIONS, PollinationsVideo.DEFAULT_MODEL)

    /** The Agnes AI video model (the only one they document for text-to-video today). */
    fun agnesModels(): List<VideoModelOption> = listOf(
        VideoModelOption(
            VideoModelRef(PROVIDER_AGNES, AGNES_MODEL),
            "Agnes AI",
            "Agnes Video 2.5 Flash",
            "Agnes AI text-to-video API",
            costHint = "~$0.05-0.20/clip (4-12s, 720P)",
        ),
    )

    /** Pollinations video models (keyed; the flash models are the cheap ones). */
    fun pollinationsModels(): List<VideoModelOption> = listOf(
        VideoModelOption(
            VideoModelRef(PROVIDER_POLLINATIONS, PollinationsVideo.DEFAULT_MODEL),
            "Pollinations",
            "Seedance 2.5 Flash",
            "Pollinations keyed video endpoint",
            costHint = "cheap with pollen balance",
        ),
    )

    /** On-device LTX-Video models. */
    fun deviceModels(): List<VideoModelOption> = com.sebialex.agent.data.local.LocalVideoModels.all.map { m ->
        VideoModelOption(
            VideoModelRef(PROVIDER_DEVICE, m.id),
            "On-device",
            m.name,
            m.tagline,
            costHint = "free (on-device) · needs ${m.minRamGb}+ GB RAM",
        )
    }

    /** OpenRouter video models — fetched live from the catalog when the picker opens. */
    fun parseOpenRouterVideoModels(body: String): List<VideoModelOption> {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val data = root["data"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return data.mapNotNull { el ->
            val o = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val outputs = ((o["architecture"] as? kotlinx.serialization.json.JsonObject)?.get("output_modalities") as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            if (outputs != null && "video" !in outputs) return@mapNotNull null
            val name = (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: id
            VideoModelOption(VideoModelRef(PROVIDER_OPENROUTER, id), "OpenRouter", name, "OpenRouter video catalog")
        }.sortedBy { it.name.lowercase() }
    }

    /** Magic Hour video models (from their catalog or documented defaults). */
    fun magicHourModels(): List<VideoModelOption> = listOf(
        VideoModelOption(
            VideoModelRef(PROVIDER_MAGICHOUR, "video"),
            "Magic Hour",
            "Magic Hour Video",
            "Magic Hour text-to-video API",
            costHint = "check magic-hour.ai pricing",
        ),
    )
}
