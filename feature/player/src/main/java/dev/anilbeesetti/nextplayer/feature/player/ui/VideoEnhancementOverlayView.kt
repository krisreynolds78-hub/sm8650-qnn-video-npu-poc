package dev.anilbeesetti.nextplayer.feature.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.feature.player.npu.FeatureDisableReason
import dev.anilbeesetti.nextplayer.feature.player.npu.ManualSrTier
import dev.anilbeesetti.nextplayer.feature.player.npu.ManualVfiPreset
import dev.anilbeesetti.nextplayer.feature.player.npu.VideoEnhancementUiState
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BoxScope.VideoEnhancementOverlayView(
    show: Boolean,
    state: VideoEnhancementUiState,
    onSetSrEnabled: (Boolean) -> Unit,
    onSetVfiEnabled: (Boolean) -> Unit,
    onSetSharpenEnabled: (Boolean) -> Unit,
    onSelectManualSrTier: (ManualSrTier) -> Unit,
    onSelectManualVfiPreset: (ManualVfiPreset) -> Unit,
) {
    OverlayView(
        show = show,
        title = stringResource(R.string.npu_enhancement_title),
    ) {
        val profile = state.streamProfile
        val plan = state.plan

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Stream info & auto-gating summary banner
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val specText = if (profile.isMetadataKnown) {
                        stringResource(
                            R.string.npu_video_spec_fmt,
                            profile.width,
                            profile.height,
                            profile.frameRate,
                            profile.screenShortEdgePx,
                        )
                    } else {
                        stringResource(R.string.npu_manual_mode_banner)
                    }
                    Text(
                        text = specText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )

                    val policySummary = when {
                        !plan.npuHardwareSupported -> stringResource(R.string.npu_disabled_hardware)
                        plan.canCoexistSrAndVfi -> stringResource(R.string.npu_coexist_supported)
                        plan.srAvailable && plan.vfiAvailable -> stringResource(R.string.npu_coexist_exclusive)
                        !plan.srAvailable && plan.vfiAvailable ->
                            stringResource(R.string.npu_sr_disabled_screen_cap, profile.screenShortEdgePx)
                        else -> null
                    }
                    if (policySummary != null) {
                        Text(
                            text = policySummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // 1. NPU Super-Resolution switch
            val srSubtitle = when {
                !plan.srAvailable -> disableReasonText(plan.srDisableReason, profile.screenShortEdgePx)
                plan.effectiveSrEnabled && plan.selectedSrModel != null -> {
                    val msText = if (state.lastSrTimeMs > 0f) {
                        String.format(Locale.US, " · 实测 %.1f ms", state.lastSrTimeMs)
                    } else {
                        ""
                    }
                    "${plan.selectedSrModel.displayName}$msText"
                }
                else -> stringResource(R.string.npu_sr_desc)
            }
            EnhancementToggleRow(
                title = stringResource(R.string.npu_sr_title),
                subtitle = srSubtitle,
                checked = plan.effectiveSrEnabled,
                enabled = plan.srAvailable,
                onCheckedChange = onSetSrEnabled,
            )

            // 2. NPU 2× Frame Interpolation switch
            val vfiSubtitle = when {
                !plan.vfiAvailable -> disableReasonText(plan.vfiDisableReason, profile.screenShortEdgePx)
                plan.effectiveVfiEnabled && plan.selectedVfiModel != null -> {
                    val msText = if (state.lastVfiTimeMs > 0f) {
                        String.format(Locale.US, " · 实测 %.1f ms", state.lastVfiTimeMs)
                    } else {
                        ""
                    }
                    "${plan.selectedVfiModel.displayName}$msText"
                }
                else -> stringResource(R.string.npu_vfi_desc)
            }
            EnhancementToggleRow(
                title = stringResource(R.string.npu_vfi_title),
                subtitle = vfiSubtitle,
                checked = plan.effectiveVfiEnabled,
                enabled = plan.vfiAvailable,
                onCheckedChange = onSetVfiEnabled,
            )

            // 3. GPU CAS Sharpening switch (always available!)
            EnhancementToggleRow(
                title = stringResource(R.string.gpu_sharpen_title),
                subtitle = stringResource(R.string.gpu_sharpen_desc),
                checked = plan.effectiveSharpenEnabled,
                enabled = plan.sharpenAvailable,
                onCheckedChange = onSetSharpenEnabled,
            )

            // Manual fallback controls when container metadata is unreadable
            if (plan.isManualFallback && plan.npuHardwareSupported) {
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.npu_manual_sr_tier),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = state.manualSrTier == ManualSrTier.LOW_270P,
                        onClick = { onSelectManualSrTier(ManualSrTier.LOW_270P) },
                        label = { Text("低清 2× (360p→720p 04感知)") },
                    )
                    FilterChip(
                        selected = state.manualSrTier == ManualSrTier.SD_540P,
                        onClick = { onSelectManualSrTier(ManualSrTier.SD_540P) },
                        label = { Text("标清 2× (540p→1080p)") },
                    )
                    FilterChip(
                        selected = state.manualSrTier == ManualSrTier.HD_720P,
                        onClick = { onSelectManualSrTier(ManualSrTier.HD_720P) },
                        label = { Text("高清 2× (720p→2K 02极速)") },
                    )
                }

                Text(
                    text = stringResource(R.string.npu_manual_vfi_preset),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = state.manualVfiPreset == ManualVfiPreset.SMOOTH_60,
                        onClick = { onSelectManualVfiPreset(ManualVfiPreset.SMOOTH_60) },
                        label = { Text("60fps 高速 (W8A8)") },
                    )
                    FilterChip(
                        selected = state.manualVfiPreset == ManualVfiPreset.CINEMA_48,
                        onClick = { onSelectManualVfiPreset(ManualVfiPreset.CINEMA_48) },
                        label = { Text("60fps 影院无损 (W8A16)") },
                    )
                }
            }

            // Status / auto-switch notification or runtime error
            val note = state.npuRuntimeError ?: state.activeStatusNote
            if (!note.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (state.npuRuntimeError != null) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.npuRuntimeError != null) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun EnhancementToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .alpha(if (enabled) 1f else 0.48f)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null,
        )
    }
}

@Composable
private fun disableReasonText(reason: FeatureDisableReason?, screenShortEdgePx: Int): String =
    when (reason) {
        FeatureDisableReason.ALREADY_MEETS_SCREEN_RESOLUTION ->
            stringResource(R.string.npu_sr_disabled_screen_cap, screenShortEdgePx)
        FeatureDisableReason.FPS_TOO_HIGH_FOR_SR ->
            stringResource(R.string.npu_sr_disabled_high_fps)
        FeatureDisableReason.FPS_ALREADY_HIGH_NO_VFI_NEEDED ->
            stringResource(R.string.npu_vfi_disabled_high_fps)
        FeatureDisableReason.NPU_UNAVAILABLE ->
            stringResource(R.string.npu_disabled_hardware)
        null -> ""
    }
