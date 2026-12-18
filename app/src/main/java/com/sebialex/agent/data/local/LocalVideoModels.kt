package com.sebialex.agent.data.local

import kotlinx.serialization.Serializable

/**
 * An on-device video model (LTX-Video 2B Distilled, GGUF format).
 * Downloads from Hugging Face as GGUF files, stored like the on-device image models.
 */
@Serializable
data class LocalVideoModel(
    /** Settings model id, always starting with [LocalVideoModels.PREFIX]. */
    val id: String,
    val name: String,
    val tagline: String,
    /** Directory name the model files live in. */
    val slug: String,
    /** Hugging Face repo and file for the GGUF weights. */
    val hfRepo: String,
    val hfFile: String,
    val hfCommit: String,
    /** Expected file size in bytes (for resumable download verification). */
    val sizeBytes: Long,
    /** Phone RAM below which generation will likely be killed. */
    val minRamGb: Int = 8,
    val license: String = "",
    val pageUrl: String? = null,
)

object LocalVideoModels {
    const val PREFIX = "local/video/"

    private fun hfUrl(repo: String, commit: String, file: String) =
        "https://huggingface.co/$repo/resolve/$commit/$file"

    /** LTX-Video 2B Distilled in GGUF Q4_0 — the default for on-device video generation.
     *  ~2 GB, runs on Vulkan GPU (Exynos Xclipse) with CPU fallback. */
    private const val LTX_Q4_COMMIT = "main"

    val catalog: List<LocalVideoModel> = listOf(
        LocalVideoModel(
            id = PREFIX + "ltx-video-2b-q4",
            name = "LTX-Video 2B Distilled (Q4_0)",
            tagline = "LTX-Video 2B distilled, 4-bit quantization. Vulkan GPU on Exynos/Snapdragon, CPU fallback. ~512x320, 1-5s clips.",
            slug = "ltx-video-2b-q4",
            hfRepo = "Lightricks/LTX-Video-2B-distilled-gguf",
            hfFile = "ltx-video-2b-distilled-q4_0.gguf",
            hfCommit = LTX_Q4_COMMIT,
            sizeBytes = 1_500_000_000L, // ~1.5 GB Q4_0
            minRamGb = 6,
            license = "LTX-Video Community License",
            pageUrl = "https://huggingface.co/Lightricks/LTX-Video-2B-distilled-gguf",
        ),
        LocalVideoModel(
            id = PREFIX + "ltx-video-2b-q8",
            name = "LTX-Video 2B Distilled (Q8_0)",
            tagline = "LTX-Video 2B distilled, 8-bit quantization. Higher quality, needs more RAM (~3 GB).",
            slug = "ltx-video-2b-q8",
            hfRepo = "Lightricks/LTX-Video-2B-distilled-gguf",
            hfFile = "ltx-video-2b-distilled-q8_0.gguf",
            hfCommit = LTX_Q4_COMMIT,
            sizeBytes = 2_800_000_000L, // ~2.8 GB Q8_0
            minRamGb = 8,
            license = "LTX-Video Community License",
            pageUrl = "https://huggingface.co/Lightricks/LTX-Video-2B-distilled-gguf",
        ),
    )

    val all: List<LocalVideoModel> get() = catalog

    fun isDeviceVideoModel(id: String): Boolean = id.startsWith(PREFIX)

    fun resolve(id: String): LocalVideoModel? = catalog.firstOrNull { it.id == id }

    fun displayName(id: String): String = resolve(id)?.name ?: id

    fun downloadUrl(model: LocalVideoModel): String = hfUrl(model.hfRepo, model.hfCommit, model.hfFile)
}
