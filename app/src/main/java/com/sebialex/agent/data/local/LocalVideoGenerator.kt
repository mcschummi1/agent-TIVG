package com.sebialex.agent.data.local

import com.sebialex.agent.data.llm.GeneratedVideo
import com.sebialex.agent.data.llm.VideoGenerator
import com.sebialex.agent.data.llm.VideoOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * generate_video on this phone: LTX-Video 2B Distilled runs locally, nothing leaves the device.
 *
 * Backend selection follows the device family:
 * - Exynos (e.g. S24 Exynos): Vulkan GPU compute on the Xclipse GPU, CPU fallback.
 * - Snapdragon: Hexagon NPU where supported, Vulkan GPU fallback.
 * - Other: Vulkan GPU, CPU fallback.
 *
 * The native GGUF inference engine (gguf + Vulkan compute shaders) is loaded via JNI.
 * Until the native library is integrated, this reports a readable error instead of crashing.
 */
class LocalVideoGenerator(
    private val context: android.content.Context,
    /** The ready model directory, or null while the model is not on the phone. */
    private val modelDir: () -> File?,
    /** The model's human name, for readable errors. */
    private val modelName: String,
    /** Preferred backend: "gpu", "cpu" or "npu". Read per generation from settings. */
    private val backend: () -> String = { DeviceInfo.preferredVideoBackend() },
    /** Progress readout for the chat's step row. */
    private val onProgress: (String) -> Unit = {},
) : VideoGenerator {

    override suspend fun generate(prompt: String, options: VideoOptions): GeneratedVideo = withContext(Dispatchers.IO) {
        val dir = modelDir() ?: throw IOException(
            "The on-device video model ($modelName) is not downloaded yet. " +
                "Get it in Settings > Models > Video generation > On-device, or pick a cloud video model. " +
                "Nothing was generated.",
        )
        val ggufFile = File(dir, ggufFileName())
        if (!ggufFile.exists()) throw IOException(
            "The on-device video model ($modelName) files are incomplete. " +
                "Re-download it in Settings > Models > Video generation. Nothing was generated.",
        )

        // RAM pre-flight: LTX-Video 2B Q4_0 needs roughly 4-6 GB free.
        val minAvail = minRamBytes()
        val ramCheck = VideoGenMemory.check(context, minAvail)
        if (ramCheck != null) throw IOException(ramCheck)

        val backendName = backend().lowercase()
        onProgress("loading model on $backendName…")

        // The native engine would be loaded and run here via JNI.
        // It needs: GGUF parser, Vulkan compute pipeline for the diffusion transformer,
        // VAE decoder for frames, and MP4 encoding (or raw frame output for ffmpeg).
        // Until the native library (libltxvideo.so) is integrated, report clearly.
        throw IOException(
            "On-device video generation ($modelName, backend: $backendName) is not yet available in this build. " +
                "The native LTX-Video engine (GGUF + Vulkan compute) needs to be compiled and integrated. " +
                "Pick a cloud provider (Agnes AI, OpenRouter, Magic Hour) in Settings > Models > Video generation instead.",
        )
    }

    private fun ggufFileName(): String = when {
        "q8" in modelName.lowercase() -> "ltx-video-2b-distilled-q8_0.gguf"
        else -> "ltx-video-2b-distilled-q4_0.gguf"
    }

    /** Minimum free RAM in bytes for this model. Q4_0 ~4 GB, Q8_0 ~6 GB. */
    private fun minRamBytes(): Long = if ("q8" in modelName.lowercase()) {
        6L * 1024 * 1024 * 1024
    } else {
        4L * 1024 * 1024 * 1024
    }
}

/** Free-RAM pre-flight for on-device video generation. */
internal object VideoGenMemory {
    /** A readable refusal when free RAM is too small, else null. */
    fun check(context: android.content.Context, minAvailBytes: Long): String? {
        val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return null
        val info = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        if (info.availMem >= minAvailBytes) return null
        return "Not enough free memory for on-device video generation (needs " +
            "≈ ${LocalModels.formatSize(minAvailBytes)} free; the phone has " +
            "${LocalModels.formatSize(info.availMem)}). Close other apps and try again."
    }
}
