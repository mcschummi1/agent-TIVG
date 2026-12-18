package com.sebialex.agent.data.local

import android.content.Context
import android.os.Build

/**
 * Device family detection for on-device model optimization.
 * Samsung Exynos and Qualcomm Snapdragon have different GPU/NPU architectures:
 * - Exynos (e.g. S24 Exynos): Xclipse GPU (RDNA 3-based), Vulkan compute works, OpenCL is unreliable.
 * - Snapdragon: Adreno GPU + Hexagon NPU, NPU path available where supported.
 */
enum class DeviceFamily { EXYNOS, SNAPDRAGON, MEDIATEK, OTHER, UNKNOWN }

enum class NpuSupport { NONE, SUPPORTED, UNKNOWN }

object DeviceInfo {

    /** Detect the SoC family from build properties. */
    fun family(): DeviceFamily {
        val hardware = Build.HARDWARE?.lowercase().orEmpty()
        val board = Build.BOARD?.lowercase().orEmpty()
        val device = Build.DEVICE?.lowercase().orEmpty()
        val model = Build.MODEL?.lowercase().orEmpty()
        val brand = Build.BRAND?.lowercase().orEmpty()
        val manufacturer = Build.MANUFACTURER?.lowercase().orEmpty()

        val combined = "$hardware $board $device $model $brand $manufacturer"
        return when {
            "exynos" in combined -> DeviceFamily.EXYNOS
            "snapdragon" in combined || "qcom" in combined || "sdm" in combined -> DeviceFamily.SNAPDRAGON
            "mediatek" in combined || "mt" in combined -> DeviceFamily.MEDIATEK
            "samsung" in manufacturer -> {
                // Samsung devices are usually Exynos (international) or Snapdragon (US/China).
                // Check model number for hints.
                when {
                    "sm-s92" in combined || "sm-s91" in combined -> DeviceFamily.EXYNOS // S24
                    "sm-g99" in combined -> DeviceFamily.EXYNOS // S23
                    else -> DeviceFamily.UNKNOWN
                }
            }
            else -> DeviceFamily.UNKNOWN
        }
    }

    /** Whether the device likely has a usable NPU for on-device inference. */
    fun npuSupport(): NpuSupport = when (family()) {
        DeviceFamily.SNAPDRAGON -> NpuSupport.SUPPORTED // Hexagon NPU on recent Snapdragon
        DeviceFamily.EXYNOS -> NpuSupport.NONE // Exynos NPU is not exposed to third-party apps
        else -> NpuSupport.UNKNOWN
    }

    /** The recommended backend for on-device video generation on this device. */
    fun preferredVideoBackend(): String = when (family()) {
        DeviceFamily.EXYNOS -> "gpu" // Vulkan compute on Xclipse, CPU fallback
        DeviceFamily.SNAPDRAGON -> "npu" // Hexagon NPU where supported
        else -> "gpu"
    }

    /** Human-readable device description for settings display. */
    fun describe(context: Context): String {
        val fam = family()
        val npu = npuSupport()
        return buildString {
            append("SoC: ${fam.name.lowercase().replaceFirstChar { it.uppercase() }}")
            when (npu) {
                NpuSupport.SUPPORTED -> append(" · NPU available")
                NpuSupport.NONE -> append(" · no NPU access")
                NpuSupport.UNKNOWN -> append(" · NPU unknown")
            }
        }
    }
}
