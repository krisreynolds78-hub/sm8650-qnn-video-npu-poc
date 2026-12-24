package dev.anilbeesetti.nextplayer.feature.player.npu

import android.os.Bundle

internal object NpuEnhancementExtras {
    private const val KEY_WIDTH = "npu_video_width"
    private const val KEY_HEIGHT = "npu_video_height"
    private const val KEY_FPS = "npu_video_fps"
    private const val KEY_SCREEN_SHORT = "npu_screen_short_px"
    private const val KEY_REQ_SR = "npu_req_sr"
    private const val KEY_REQ_VFI = "npu_req_vfi"
    private const val KEY_REQ_SHARPEN = "npu_req_sharpen"
    private const val KEY_MANUAL_SR_TIER = "npu_manual_sr_tier"
    private const val KEY_MANUAL_VFI_PRESET = "npu_manual_vfi_preset"
    private const val KEY_NPU_SUPPORTED = "npu_hw_supported"
    private const val KEY_SR_MS = "npu_last_sr_ms"
    private const val KEY_VFI_MS = "npu_last_vfi_ms"
    private const val KEY_STATUS_NOTE = "npu_status_note"
    private const val KEY_RUNTIME_ERROR = "npu_runtime_error"

    fun writeToBundle(bundle: Bundle, state: VideoEnhancementUiState) {
        bundle.putInt(KEY_WIDTH, state.streamProfile.width)
        bundle.putInt(KEY_HEIGHT, state.streamProfile.height)
        bundle.putFloat(KEY_FPS, state.streamProfile.frameRate)
        bundle.putInt(KEY_SCREEN_SHORT, state.streamProfile.screenShortEdgePx)
        bundle.putBoolean(KEY_REQ_SR, state.requestedSr)
        bundle.putBoolean(KEY_REQ_VFI, state.requestedVfi)
        bundle.putBoolean(KEY_REQ_SHARPEN, state.requestedSharpen)
        bundle.putString(KEY_MANUAL_SR_TIER, state.manualSrTier.name)
        bundle.putString(KEY_MANUAL_VFI_PRESET, state.manualVfiPreset.name)
        bundle.putBoolean(KEY_NPU_SUPPORTED, state.plan.npuHardwareSupported)
        bundle.putFloat(KEY_SR_MS, state.lastSrTimeMs)
        bundle.putFloat(KEY_VFI_MS, state.lastVfiTimeMs)
        bundle.putString(KEY_STATUS_NOTE, state.activeStatusNote)
        bundle.putString(KEY_RUNTIME_ERROR, state.npuRuntimeError)
    }

    fun readFromBundle(bundle: Bundle): VideoEnhancementUiState {
        val profile = VideoStreamProfile(
            width = bundle.getInt(KEY_WIDTH, 0),
            height = bundle.getInt(KEY_HEIGHT, 0),
            frameRate = bundle.getFloat(KEY_FPS, 0f),
            screenShortEdgePx = bundle.getInt(KEY_SCREEN_SHORT, 1200),
        )
        val reqSr = bundle.getBoolean(KEY_REQ_SR, false)
        val reqVfi = bundle.getBoolean(KEY_REQ_VFI, false)
        val reqSharpen = bundle.getBoolean(KEY_REQ_SHARPEN, false)
        val manualSrTier = bundle.getString(KEY_MANUAL_SR_TIER)
            ?.let { name -> ManualSrTier.entries.find { it.name == name } }
            ?: ManualSrTier.SD_540P
        val manualVfiPreset = bundle.getString(KEY_MANUAL_VFI_PRESET)
            ?.let { name -> ManualVfiPreset.entries.find { it.name == name } }
            ?: ManualVfiPreset.SMOOTH_60
        val npuSupported = bundle.getBoolean(KEY_NPU_SUPPORTED, true)
        val plan = VideoEnhancementPolicy.evaluate(
            profile = profile,
            requestedSr = reqSr,
            requestedVfi = reqVfi,
            requestedSharpen = reqSharpen,
            manualSrTier = manualSrTier,
            manualVfiPreset = manualVfiPreset,
            npuHardwareSupported = npuSupported,
        )
        return VideoEnhancementUiState(
            streamProfile = profile,
            requestedSr = reqSr,
            requestedVfi = reqVfi,
            requestedSharpen = reqSharpen,
            manualSrTier = manualSrTier,
            manualVfiPreset = manualVfiPreset,
            plan = plan,
            lastSrTimeMs = bundle.getFloat(KEY_SR_MS, -1f),
            lastVfiTimeMs = bundle.getFloat(KEY_VFI_MS, -1f),
            activeStatusNote = bundle.getString(KEY_STATUS_NOTE),
            npuRuntimeError = bundle.getString(KEY_RUNTIME_ERROR),
        )
    }
}
