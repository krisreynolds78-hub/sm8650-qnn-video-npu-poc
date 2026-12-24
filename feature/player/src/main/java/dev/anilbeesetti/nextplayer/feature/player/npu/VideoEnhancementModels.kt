package dev.anilbeesetti.nextplayer.feature.player.npu

import androidx.compose.runtime.Immutable

/**
 * Verified Qualcomm SM8650 (Hexagon HTP v75) Real-World Perceptual GAN Super-Resolution
 * context binaries compiled with QAIRT 2.49.0 (NHWC uint8 IO, scale = 1/255, offset = 0).
 *
 * - 04 NomosUni OTF-Med 2× (16L SRVGGNetCompact): primary real-world deblur/deblock/denoise GAN
 * - 02 Ani4Kv2 UltraCompact 2× (8L SRVGGNetCompact): ultra-fast GAN for high-FPS & dual SR+VFI
 */
enum class NpuSrModel(
    val id: String,
    val displayName: String,
    val assetPath: String,
    val graphName: String,
    val inputHeight: Int,
    val inputWidth: Int,
    val outputHeight: Int,
    val outputWidth: Int,
    val inputTensorId: Int,
    val outputTensorId: Int,
    val scaleFactor: Int,
    val estimatedMs: Float,
) {
    NOMOSUNI_OTF_2X_360P(
        id = "nomosuni_otf_compact_2x_360p",
        displayName = "04 NomosUni 感知超分 2× (360p→720p)",
        assetPath = "npu_models/nomosuni_otf_compact_2x_360p_w8a8_v75.bin",
        graphName = "nomosuni_otf_compact_2x_360p_fp32",
        inputHeight = 360,
        inputWidth = 640,
        outputHeight = 720,
        outputWidth = 1280,
        inputTensorId = 1,
        outputTensorId = 148,
        scaleFactor = 2,
        estimatedMs = 15.86f,
    ),
    NOMOSUNI_OTF_2X_540P(
        id = "nomosuni_otf_compact_2x_540p",
        displayName = "04 NomosUni 感知超分 2× (540p→1080p)",
        assetPath = "npu_models/nomosuni_otf_compact_2x_540p_w8a8_v75.bin",
        graphName = "nomosuni_otf_compact_2x_540p_fp32",
        inputHeight = 540,
        inputWidth = 960,
        outputHeight = 1080,
        outputWidth = 1920,
        inputTensorId = 1,
        outputTensorId = 148,
        scaleFactor = 2,
        estimatedMs = 36.05f,
    ),
    ANI4KV2_ULTRACOMPACT_2X_360P(
        id = "ani4kv2_ultracompact_2x_360p",
        displayName = "02 Ani4Kv2 极速感知 2× (360p→720p)",
        assetPath = "npu_models/ani4kv2_ultracompact_2x_360p_w8a8_v75.bin",
        graphName = "ani4kv2_ultracompact_2x_360p_fp32",
        inputHeight = 360,
        inputWidth = 640,
        outputHeight = 720,
        outputWidth = 1280,
        inputTensorId = 1,
        outputTensorId = 84,
        scaleFactor = 2,
        estimatedMs = 11.07f,
    ),
    ANI4KV2_ULTRACOMPACT_2X_540P(
        id = "ani4kv2_ultracompact_2x_540p",
        displayName = "02 Ani4Kv2 极速感知 2× (540p→1080p)",
        assetPath = "npu_models/ani4kv2_ultracompact_2x_540p_w8a8_v75.bin",
        graphName = "ani4kv2_ultracompact_2x_540p_fp32",
        inputHeight = 540,
        inputWidth = 960,
        outputHeight = 1080,
        outputWidth = 1920,
        inputTensorId = 1,
        outputTensorId = 84,
        scaleFactor = 2,
        estimatedMs = 23.38f,
    ),
    ANI4KV2_ULTRACOMPACT_2X_720P(
        id = "ani4kv2_ultracompact_2x_720p",
        displayName = "02 Ani4Kv2 极速感知 2× (720p→2K)",
        assetPath = "npu_models/ani4kv2_ultracompact_2x_720p_w8a8_v75.bin",
        graphName = "ani4kv2_ultracompact_2x_720p_fp32",
        inputHeight = 720,
        inputWidth = 1280,
        outputHeight = 1440,
        outputWidth = 2560,
        inputTensorId = 1,
        outputTensorId = 84,
        scaleFactor = 2,
        estimatedMs = 51.04f,
    ),
}

/**
 * Verified Qualcomm SM8650 (Hexagon HTP v75) RIFE 4.9 arbitrary-timestep (7-channel)
 * bidirectional optical flow + mask models for lock-to-60fps NPU + GPU warp interpolation.
 */
enum class NpuVfiModel(
    val id: String,
    val displayName: String,
    val assetPath: String,
    val graphName: String,
    val flowHeight: Int,
    val flowWidth: Int,
    val inChannels: Int,
    val inputTensorId: Int,
    val outputTensorId: Int,
    val is16Bit: Boolean,
    val inputScale: Float,
    val outputScale: Float,
    val outputOffset: Int,
    val estimatedMs: Float,
) {
    RIFE49_ARBT_128X256_W8A8(
        id = "rife49_arbt_128x256_w8a8",
        displayName = "RIFE 4.9 极速 60fps (128×256)",
        assetPath = "npu_models/rife49_arbt_128x256_w8a8_v75.bin",
        graphName = "rife49_arbt_128x256_fp32",
        flowHeight = 128,
        flowWidth = 256,
        inChannels = 7,
        inputTensorId = 1,
        outputTensorId = 533,
        is16Bit = false,
        inputScale = 0.00392156932502985f,
        outputScale = 0.07980465888977051f,
        outputOffset = -124,
        estimatedMs = 3.35f,
    ),
    RIFE49_ARBT_192X320_W8A8(
        id = "rife49_arbt_192x320_w8a8",
        displayName = "RIFE 4.9 高速 60fps (192×320)",
        assetPath = "npu_models/rife49_arbt_192x320_w8a8_v75.bin",
        graphName = "rife49_arbt_192x320_fp32",
        flowHeight = 192,
        flowWidth = 320,
        inChannels = 7,
        inputTensorId = 1,
        outputTensorId = 533,
        is16Bit = false,
        inputScale = 0.00392156932502985f,
        outputScale = 0.10263174772262573f,
        outputOffset = -124,
        estimatedMs = 5.80f,
    ),
    RIFE49_ARBT_192X320_W8A16(
        id = "rife49_arbt_192x320_w8a16",
        displayName = "RIFE 4.9 影院无损 60fps (192×320 W8A16)",
        assetPath = "npu_models/rife49_arbt_192x320_w8a16_v75.bin",
        graphName = "rife49_arbt_192x320_fp32",
        flowHeight = 192,
        flowWidth = 320,
        inChannels = 7,
        inputTensorId = 1,
        outputTensorId = 533,
        is16Bit = true,
        inputScale = 1.5259023712133057e-5f,
        outputScale = 0.00040345892193727195f,
        outputOffset = -31946,
        estimatedMs = 9.89f,
    ),
}

enum class ManualSrTier {
    LOW_270P,
    SD_540P,
    HD_720P,
}

enum class ManualVfiPreset {
    SMOOTH_60,
    CINEMA_48,
}

enum class FeatureDisableReason {
    NPU_UNAVAILABLE,
    ALREADY_MEETS_SCREEN_RESOLUTION,
    FPS_TOO_HIGH_FOR_SR,
    FPS_ALREADY_HIGH_NO_VFI_NEEDED,
}

@Immutable
data class VideoStreamProfile(
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 0f,
    val screenShortEdgePx: Int = 1200,
) {
    val hasResolution: Boolean get() = width > 0 && height > 0
    val hasFrameRate: Boolean get() = frameRate > 1f && frameRate.isFinite()
    val isMetadataKnown: Boolean get() = hasResolution && hasFrameRate
    val shortEdgePx: Int get() = if (hasResolution) minOf(width, height) else 0
    val longEdgePx: Int get() = if (hasResolution) maxOf(width, height) else 0
    val isPortrait: Boolean get() = hasResolution && height > width
}

@Immutable
data class VideoEnhancementPlan(
    val isManualFallback: Boolean = false,
    val npuHardwareSupported: Boolean = true,
    val srAvailable: Boolean = false,
    val srDisableReason: FeatureDisableReason? = null,
    val vfiAvailable: Boolean = false,
    val vfiDisableReason: FeatureDisableReason? = null,
    val canCoexistSrAndVfi: Boolean = false,
    val sharpenAvailable: Boolean = true,
    val effectiveSrEnabled: Boolean = false,
    val effectiveVfiEnabled: Boolean = false,
    val effectiveSharpenEnabled: Boolean = false,
    val selectedSrModel: NpuSrModel? = null,
    val selectedVfiModel: NpuVfiModel? = null,
) {
    val hasAnyActiveEffect: Boolean
        get() = effectiveSrEnabled || effectiveVfiEnabled || effectiveSharpenEnabled
}

@Immutable
data class VideoEnhancementUiState(
    val streamProfile: VideoStreamProfile = VideoStreamProfile(),
    val requestedSr: Boolean = false,
    val requestedVfi: Boolean = false,
    val requestedSharpen: Boolean = false,
    val manualSrTier: ManualSrTier = ManualSrTier.SD_540P,
    val manualVfiPreset: ManualVfiPreset = ManualVfiPreset.CINEMA_48,
    val plan: VideoEnhancementPlan = VideoEnhancementPlan(),
    val lastSrTimeMs: Float = -1f,
    val lastVfiTimeMs: Float = -1f,
    val activeStatusNote: String? = null,
    val npuRuntimeError: String? = null,
)
