package dev.anilbeesetti.nextplayer.feature.player.npu

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Thread-safe coordinator between PlayerService (main thread) and Media3's GL rendering thread.
 */
class NpuEnhancementController(
    npuHardwareSupported: Boolean,
    private val screenShortEdgePx: Int,
) {
    @Volatile
    private var npuHardwareSupported: Boolean = npuHardwareSupported

    private val stateInternal = MutableStateFlow(
        VideoEnhancementUiState(
            streamProfile = VideoStreamProfile(screenShortEdgePx = screenShortEdgePx),
            plan = VideoEnhancementPolicy.evaluate(
                profile = VideoStreamProfile(screenShortEdgePx = screenShortEdgePx),
                requestedSr = false,
                requestedVfi = false,
                requestedSharpen = false,
                npuHardwareSupported = npuHardwareSupported,
            ),
        ),
    )
    val state: StateFlow<VideoEnhancementUiState> = stateInternal.asStateFlow()

    private val activePlanRef = AtomicReference(stateInternal.value.plan)

    fun currentPlan(): VideoEnhancementPlan = activePlanRef.get()

    fun setNpuHardwareSupported(supported: Boolean, runtimeError: String? = null) {
        this.npuHardwareSupported = supported
        val current = stateInternal.value
        val plan = VideoEnhancementPolicy.evaluate(
            profile = current.streamProfile,
            requestedSr = current.requestedSr,
            requestedVfi = current.requestedVfi,
            requestedSharpen = current.requestedSharpen,
            manualSrTier = current.manualSrTier,
            manualVfiPreset = current.manualVfiPreset,
            npuHardwareSupported = supported,
        )
        activePlanRef.set(plan)
        stateInternal.update {
            it.copy(
                requestedSr = plan.effectiveSrEnabled,
                requestedVfi = plan.effectiveVfiEnabled,
                plan = plan,
                npuRuntimeError = runtimeError,
            )
        }
    }

    fun updateStreamProfile(width: Int, height: Int, frameRate: Float) {
        val current = stateInternal.value
        val newProfile = VideoStreamProfile(
            width = width,
            height = height,
            frameRate = frameRate,
            screenShortEdgePx = screenShortEdgePx,
        )
        if (newProfile == current.streamProfile) return

        val plan = VideoEnhancementPolicy.evaluate(
            profile = newProfile,
            requestedSr = current.requestedSr,
            requestedVfi = current.requestedVfi,
            requestedSharpen = current.requestedSharpen,
            manualSrTier = current.manualSrTier,
            manualVfiPreset = current.manualVfiPreset,
            npuHardwareSupported = npuHardwareSupported,
            preferVfiOnConflict = true,
        )
        activePlanRef.set(plan)
        stateInternal.update {
            it.copy(
                streamProfile = newProfile,
                requestedSr = plan.effectiveSrEnabled,
                requestedVfi = plan.effectiveVfiEnabled,
                requestedSharpen = plan.effectiveSharpenEnabled,
                plan = plan,
                activeStatusNote = buildAutoTransitionNote(
                    prev = it,
                    newPlan = plan,
                ),
            )
        }
    }

    fun setSrEnabled(enabled: Boolean): VideoEnhancementPlan {
        val current = stateInternal.value
        val plan = VideoEnhancementPolicy.evaluate(
            profile = current.streamProfile,
            requestedSr = enabled,
            requestedVfi = current.requestedVfi,
            requestedSharpen = current.requestedSharpen,
            manualSrTier = current.manualSrTier,
            manualVfiPreset = current.manualVfiPreset,
            npuHardwareSupported = npuHardwareSupported,
            preferVfiOnConflict = false, // user explicitly turned SR on -> auto-disable VFI if mutually exclusive
        )
        val switchedOffVfi = enabled && current.plan.effectiveVfiEnabled && !plan.effectiveVfiEnabled && plan.effectiveSrEnabled
        activePlanRef.set(plan)
        stateInternal.update {
            it.copy(
                requestedSr = plan.effectiveSrEnabled,
                requestedVfi = plan.effectiveVfiEnabled,
                plan = plan,
                activeStatusNote = if (switchedOffVfi) "当前规格下超分与补帧互斥，已自动关闭补帧" else null,
                npuRuntimeError = if (enabled) null else it.npuRuntimeError,
            )
        }
        return plan
    }

    fun setVfiEnabled(enabled: Boolean): VideoEnhancementPlan {
        val current = stateInternal.value
        val plan = VideoEnhancementPolicy.evaluate(
            profile = current.streamProfile,
            requestedSr = current.requestedSr,
            requestedVfi = enabled,
            requestedSharpen = current.requestedSharpen,
            manualSrTier = current.manualSrTier,
            manualVfiPreset = current.manualVfiPreset,
            npuHardwareSupported = npuHardwareSupported,
            preferVfiOnConflict = true, // user explicitly turned VFI on -> auto-disable SR if mutually exclusive
        )
        val switchedOffSr = enabled && current.plan.effectiveSrEnabled && !plan.effectiveSrEnabled && plan.effectiveVfiEnabled
        activePlanRef.set(plan)
        stateInternal.update {
            it.copy(
                requestedSr = plan.effectiveSrEnabled,
                requestedVfi = plan.effectiveVfiEnabled,
                plan = plan,
                activeStatusNote = if (switchedOffSr) "当前规格下超分与补帧互斥，已自动关闭超分" else null,
                npuRuntimeError = if (enabled) null else it.npuRuntimeError,
            )
        }
        return plan
    }

    fun setSharpenEnabled(enabled: Boolean): VideoEnhancementPlan {
        val current = stateInternal.value
        val plan = VideoEnhancementPolicy.evaluate(
            profile = current.streamProfile,
            requestedSr = current.requestedSr,
            requestedVfi = current.requestedVfi,
            requestedSharpen = enabled,
            manualSrTier = current.manualSrTier,
            manualVfiPreset = current.manualVfiPreset,
            npuHardwareSupported = npuHardwareSupported,
            preferVfiOnConflict = true,
        )
        activePlanRef.set(plan)
        stateInternal.update {
            it.copy(
                requestedSharpen = plan.effectiveSharpenEnabled,
                plan = plan,
                activeStatusNote = null,
            )
        }
        return plan
    }

    fun setManualSrTier(tier: ManualSrTier): VideoEnhancementPlan {
        val current = stateInternal.value
        val plan = VideoEnhancementPolicy.evaluate(
            profile = current.streamProfile,
            requestedSr = current.requestedSr,
            requestedVfi = current.requestedVfi,
            requestedSharpen = current.requestedSharpen,
            manualSrTier = tier,
            manualVfiPreset = current.manualVfiPreset,
            npuHardwareSupported = npuHardwareSupported,
            preferVfiOnConflict = false,
        )
        activePlanRef.set(plan)
        stateInternal.update {
            it.copy(
                manualSrTier = tier,
                requestedSr = plan.effectiveSrEnabled,
                requestedVfi = plan.effectiveVfiEnabled,
                plan = plan,
                activeStatusNote = null,
            )
        }
        return plan
    }

    fun setManualVfiPreset(preset: ManualVfiPreset): VideoEnhancementPlan {
        val current = stateInternal.value
        val plan = VideoEnhancementPolicy.evaluate(
            profile = current.streamProfile,
            requestedSr = current.requestedSr,
            requestedVfi = current.requestedVfi,
            requestedSharpen = current.requestedSharpen,
            manualSrTier = current.manualSrTier,
            manualVfiPreset = preset,
            npuHardwareSupported = npuHardwareSupported,
            preferVfiOnConflict = true,
        )
        activePlanRef.set(plan)
        stateInternal.update {
            it.copy(
                manualVfiPreset = preset,
                plan = plan,
                activeStatusNote = null,
            )
        }
        return plan
    }

    fun reportTelemetry(srMs: Float, vfiMs: Float, runtimeError: String? = null) {
        stateInternal.update {
            it.copy(
                lastSrTimeMs = srMs,
                lastVfiTimeMs = vfiMs,
                npuRuntimeError = runtimeError,
            )
        }
    }

    private fun buildAutoTransitionNote(
        prev: VideoEnhancementUiState,
        newPlan: VideoEnhancementPlan,
    ): String? {
        if (prev.plan.effectiveSrEnabled && !newPlan.effectiveSrEnabled) {
            return when (newPlan.srDisableReason) {
                FeatureDisableReason.ALREADY_MEETS_SCREEN_RESOLUTION -> "当前视频已达屏幕清晰度，已自动关闭 NPU 超分"
                FeatureDisableReason.FPS_TOO_HIGH_FOR_SR -> "当前视频帧率过高，已自动关闭 NPU 超分"
                else -> null
            }
        }
        if (prev.plan.effectiveVfiEnabled && !newPlan.effectiveVfiEnabled) {
            if (newPlan.vfiDisableReason == FeatureDisableReason.FPS_ALREADY_HIGH_NO_VFI_NEEDED) {
                return "当前视频已是高帧率，已自动关闭补帧"
            }
        }
        return null
    }
}
