package dev.anilbeesetti.nextplayer.feature.player.npu

/**
 * Pure deterministic policy engine derived from Xiaomi 14 (SM8650 / HTP v75) native C++ benchmarks:
 *
 * Perceptual GAN SR (W8A8):
 * - 04 NomosUni OTF-Med 2×:  360p→720p = 15.86 ms (63.1 FPS) | 540p→1080p = 36.05 ms (27.7 FPS)
 * - 02 Ani4Kv2 UltraCompact: 360p→720p = 11.07 ms (90.4 FPS) | 540p→1080p = 23.38 ms (42.8 FPS) | 720p→2K = 51.04 ms (19.6 FPS)
 *
 * Arbitrary-Timestep 60fps VFI (RIFE 4.9 7-ch, resolution-independent NPU flow + GPU full-res warp):
 * - 192×320 W8A16 (cinema lossless 0.017 px): 9.89 ms (101.1 calls/s -> 54% NPU at 25→60fps!)
 * - 192×320 W8A8  (high-speed):               5.80 ms (172.5 calls/s -> 32% NPU at 25→60fps!)
 * - 128×256 W8A8  (ultra-fast dual partner):  3.35 ms (298.4 calls/s -> 18% NPU at 25→60fps!)
 */
object VideoEnhancementPolicy {

    private const val SCREEN_CAP_RATIO = 0.85f
    private const val HIGH_FPS_VFI_LOCKOUT = 45f
    private const val COEXIST_MAX_SHORT_EDGE = 540
    private const val COEXIST_MAX_FPS = 35f
    private const val HD_720_MAX_SHORT_EDGE = 800
    private const val HD_720_MAX_SR_FPS = 20f
    private const val SD_540_MAX_SR_FPS = 40f
    private const val LOW_360_MAX_SR_FPS = 90f

    fun evaluate(
        profile: VideoStreamProfile,
        requestedSr: Boolean,
        requestedVfi: Boolean,
        requestedSharpen: Boolean,
        manualSrTier: ManualSrTier = ManualSrTier.SD_540P,
        manualVfiPreset: ManualVfiPreset = ManualVfiPreset.CINEMA_48,
        npuHardwareSupported: Boolean = true,
        preferVfiOnConflict: Boolean = true,
    ): VideoEnhancementPlan {
        if (!npuHardwareSupported) {
            return VideoEnhancementPlan(
                isManualFallback = !profile.isMetadataKnown,
                npuHardwareSupported = false,
                srAvailable = false,
                srDisableReason = FeatureDisableReason.NPU_UNAVAILABLE,
                vfiAvailable = false,
                vfiDisableReason = FeatureDisableReason.NPU_UNAVAILABLE,
                canCoexistSrAndVfi = false,
                sharpenAvailable = true,
                effectiveSrEnabled = false,
                effectiveVfiEnabled = false,
                effectiveSharpenEnabled = requestedSharpen,
                selectedSrModel = null,
                selectedVfiModel = null,
            )
        }

        // Fallback manual mode when container metadata is incomplete/unreadable
        if (!profile.isMetadataKnown) {
            val srModel = when (manualSrTier) {
                ManualSrTier.LOW_270P -> NpuSrModel.NOMOSUNI_OTF_2X_360P
                ManualSrTier.SD_540P -> if (requestedVfi) NpuSrModel.ANI4KV2_ULTRACOMPACT_2X_540P else NpuSrModel.NOMOSUNI_OTF_2X_540P
                ManualSrTier.HD_720P -> NpuSrModel.ANI4KV2_ULTRACOMPACT_2X_720P
            }
            val canCoexist = manualSrTier != ManualSrTier.HD_720P
            var effSr = requestedSr
            var effVfi = requestedVfi
            if (effSr && effVfi && !canCoexist) {
                if (preferVfiOnConflict) effSr = false else effVfi = false
            }
            val vfiModel = when {
                !effVfi -> null
                effSr && manualSrTier == ManualSrTier.SD_540P -> NpuVfiModel.RIFE49_ARBT_128X256_W8A8
                effSr -> NpuVfiModel.RIFE49_ARBT_192X320_W8A8
                manualVfiPreset == ManualVfiPreset.CINEMA_48 -> NpuVfiModel.RIFE49_ARBT_192X320_W8A16
                else -> NpuVfiModel.RIFE49_ARBT_192X320_W8A8
            }
            return VideoEnhancementPlan(
                isManualFallback = true,
                npuHardwareSupported = true,
                srAvailable = true,
                srDisableReason = null,
                vfiAvailable = true,
                vfiDisableReason = null,
                canCoexistSrAndVfi = canCoexist,
                sharpenAvailable = true,
                effectiveSrEnabled = effSr,
                effectiveVfiEnabled = effVfi,
                effectiveSharpenEnabled = requestedSharpen,
                selectedSrModel = if (effSr) srModel else null,
                selectedVfiModel = vfiModel,
            )
        }

        val shortEdge = profile.shortEdgePx
        val fps = profile.frameRate
        val screenCapPx = (profile.screenShortEdgePx.coerceAtLeast(720) * SCREEN_CAP_RATIO).toInt()

        // 1. Evaluate Perceptual NPU SR availability based on verified Xiaomi 14 HTP v75 throughput
        val (srAvailable, srDisableReason) = when {
            shortEdge >= screenCapPx || shortEdge > HD_720_MAX_SHORT_EDGE ->
                false to FeatureDisableReason.ALREADY_MEETS_SCREEN_RESOLUTION

            shortEdge <= 360 ->
                if (fps <= LOW_360_MAX_SR_FPS) {
                    true to null
                } else {
                    false to FeatureDisableReason.FPS_TOO_HIGH_FOR_SR
                }

            shortEdge <= COEXIST_MAX_SHORT_EDGE ->
                if (fps <= SD_540_MAX_SR_FPS) {
                    true to null
                } else {
                    false to FeatureDisableReason.FPS_TOO_HIGH_FOR_SR
                }

            else -> // 540 < shortEdge <= 800 (720p tier: 02 runs at 51 ms = 19.6 FPS -> only real-time <= 20fps)
                if (fps <= HD_720_MAX_SR_FPS) {
                    true to null
                } else {
                    false to FeatureDisableReason.FPS_TOO_HIGH_FOR_SR
                }
        }

        // 2. Evaluate 60fps arbitrary-t VFI availability (independent of video resolution!)
        val (vfiAvailable, vfiDisableReason) = if (fps > HIGH_FPS_VFI_LOCKOUT) {
            false to FeatureDisableReason.FPS_ALREADY_HIGH_NO_VFI_NEEDED
        } else {
            true to null
        }

        // 3. Evaluate SR + 60fps VFI coexistence
        val canCoexist = srAvailable &&
            vfiAvailable &&
            shortEdge <= COEXIST_MAX_SHORT_EDGE &&
            fps <= COEXIST_MAX_FPS

        // 4. Resolve effective toggles
        var effSr = requestedSr && srAvailable
        var effVfi = requestedVfi && vfiAvailable
        if (effSr && effVfi && !canCoexist) {
            if (preferVfiOnConflict) effSr = false else effVfi = false
        }

        // 5. Auto-route optimal verified SM8650 v2 models
        val selectedSrModel = if (!effSr) {
            null
        } else {
            selectOptimalSrModel(shortEdge = shortEdge, fps = fps, dualWithVfi = effVfi)
        }

        val selectedVfiModel = if (!effVfi) {
            null
        } else {
            selectOptimalVfiModel(shortEdge = shortEdge, fps = fps, dualWithSr = effSr)
        }

        return VideoEnhancementPlan(
            isManualFallback = false,
            npuHardwareSupported = true,
            srAvailable = srAvailable,
            srDisableReason = srDisableReason,
            vfiAvailable = vfiAvailable,
            vfiDisableReason = vfiDisableReason,
            canCoexistSrAndVfi = canCoexist,
            sharpenAvailable = true,
            effectiveSrEnabled = effSr,
            effectiveVfiEnabled = effVfi,
            effectiveSharpenEnabled = requestedSharpen,
            selectedSrModel = selectedSrModel,
            selectedVfiModel = selectedVfiModel,
        )
    }

    private fun selectOptimalSrModel(shortEdge: Int, fps: Float, dualWithVfi: Boolean): NpuSrModel =
        when {
            shortEdge <= 360 -> {
                if (fps > 60f) {
                    // 61-90fps: 02 UltraCompact (11.07 ms = 90.4 FPS)
                    NpuSrModel.ANI4KV2_ULTRACOMPACT_2X_360P
                } else {
                    // <= 60fps (solo or dual with 60fps VFI): 04 NomosUni OTF-Med (15.86 ms = 63.1 FPS)
                    NpuSrModel.NOMOSUNI_OTF_2X_360P
                }
            }

            shortEdge <= COEXIST_MAX_SHORT_EDGE -> {
                if (dualWithVfi || fps > 26f) {
                    // 480p/540p at 30fps or dual with 60fps VFI: 02 UltraCompact (23.38 ms = 42.8 FPS)
                    NpuSrModel.ANI4KV2_ULTRACOMPACT_2X_540P
                } else {
                    // 480p/540p solo <= 26fps (24/25fps cinema): 04 NomosUni OTF-Med (36.05 ms = 27.7 FPS)
                    NpuSrModel.NOMOSUNI_OTF_2X_540P
                }
            }

            else -> NpuSrModel.ANI4KV2_ULTRACOMPACT_2X_720P
        }

    private fun selectOptimalVfiModel(shortEdge: Int, fps: Float, dualWithSr: Boolean): NpuVfiModel =
        when {
            !dualWithSr -> {
                // Solo 60fps VFI at ANY resolution (360p -> 4K):
                // RIFE 4.9 192x320 W8A16 takes only 9.89 ms (101 calls/s, 0.017 px error)!
                // Even 24/25->60fps uses only ~54% NPU -> cinema-lossless W8A16 everywhere!
                NpuVfiModel.RIFE49_ARBT_192X320_W8A16
            }

            shortEdge <= 360 -> {
                // Dual with 04 SR (15.86 ms) at <=360p:
                // 25*15.86 + 55*5.80 = 715 ms/s (71% NPU) -> 192x320 W8A8 sharp flow + 04 SR at 60fps!
                NpuVfiModel.RIFE49_ARBT_192X320_W8A8
            }

            else -> {
                // Dual with 02 SR (23.38 ms) at 480p/540p:
                // 25*23.38 + 55*3.35 = 769 ms/s (77% NPU) -> 128x256 W8A8 ultra-fast + 02 SR 1080p 60fps!
                NpuVfiModel.RIFE49_ARBT_128X256_W8A8
            }
        }
}
