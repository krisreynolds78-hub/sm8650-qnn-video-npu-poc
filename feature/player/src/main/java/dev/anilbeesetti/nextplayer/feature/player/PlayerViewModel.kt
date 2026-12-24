package dev.anilbeesetti.nextplayer.feature.player

import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.lifecycle.viewModelScope
import dev.anilbeesetti.nextplayer.core.data.repository.DuplicateVideoTagException
import dev.anilbeesetti.nextplayer.core.data.repository.MediaRepository
import dev.anilbeesetti.nextplayer.core.data.repository.PreferencesRepository
import dev.anilbeesetti.nextplayer.core.data.repository.VideoTagRepository
import dev.anilbeesetti.nextplayer.core.domain.GetSortedPlaylistUseCase
import dev.anilbeesetti.nextplayer.core.model.LoopMode
import dev.anilbeesetti.nextplayer.core.model.PlayerPreferences
import dev.anilbeesetti.nextplayer.core.model.Video
import dev.anilbeesetti.nextplayer.core.model.VideoContentScale
import dev.anilbeesetti.nextplayer.core.model.VideoTag
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.base.MviViewModel
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderMode
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderServiceState
import dev.anilbeesetti.nextplayer.feature.player.npu.ManualSrTier
import dev.anilbeesetti.nextplayer.feature.player.npu.ManualVfiPreset
import dev.anilbeesetti.nextplayer.feature.player.npu.VideoEnhancementUiState
import dev.anilbeesetti.nextplayer.feature.player.state.SubtitleOptionsEvent
import dev.anilbeesetti.nextplayer.feature.player.state.VideoZoomEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.annotation.InjectedParam
import org.koin.core.annotation.KoinViewModel

@OptIn(ExperimentalCoroutinesApi::class)
@KoinViewModel
class PlayerViewModel(
    private val mediaRepository: MediaRepository,
    private val preferencesRepository: PreferencesRepository,
    private val videoTagRepository: VideoTagRepository,
    private val getSortedPlaylistUseCase: GetSortedPlaylistUseCase,
    @InjectedParam internal var output: Output,
) : MviViewModel<PlayerUiState, PlayerAction>() {

    data class Output(
        val navigateUp: () -> Unit,
        val selectSubtitle: () -> Unit,
        val selectAudio: () -> Unit,
        val playInBackground: () -> Unit,
        val setVideoDecoderMode: (DecoderMode) -> Unit,
        val setAudioDecoderMode: (DecoderMode) -> Unit,
        val setHdrEnabled: (Boolean) -> Unit,
        val tryDecoderFallback: () -> Unit,
        val requestRename: () -> Unit,
        val setNpuSrEnabled: (Boolean) -> Unit = {},
        val setNpuVfiEnabled: (Boolean) -> Unit = {},
        val setGpuSharpenEnabled: (Boolean) -> Unit = {},
        val setNpuManualSrTier: (ManualSrTier) -> Unit = {},
        val setNpuManualVfiPreset: (ManualVfiPreset) -> Unit = {},
    )

    private val currentVideoUri = MutableStateFlow<String?>(value = null)

    private val stateInternal = MutableStateFlow(
        value = PlayerUiState(
            playerPreferences = preferencesRepository.playerPreferences.value,
        ),
    )
    override val state: StateFlow<PlayerUiState> = stateInternal.asStateFlow()

    init {
        viewModelScope.launch {
            preferencesRepository.playerPreferences.collect { prefs ->
                stateInternal.update { it.copy(playerPreferences = prefs) }
            }
        }
        viewModelScope.launch {
            videoTagRepository.observeTags().collect { tags ->
                stateInternal.update { it.copy(allTags = tags) }
            }
        }
        viewModelScope.launch {
            currentVideoUri.flatMapLatest { uri ->
                if (uri.isNullOrBlank()) {
                    flowOf(emptySet())
                } else {
                    videoTagRepository.observeTagIdsForVideo(videoUri = uri)
                }
            }.collect { tagIds ->
                stateInternal.update { it.copy(currentVideoTagIds = tagIds) }
            }
        }
    }

    override fun onAction(action: PlayerAction) {
        when (action) {
            is PlayerAction.NavigateUp -> output.navigateUp()

            is PlayerAction.SelectSubtitle -> output.selectSubtitle()

            is PlayerAction.SelectAudio -> output.selectAudio()

            is PlayerAction.RequestRename -> output.requestRename()

            is PlayerAction.PlayInBackground -> output.playInBackground()

            is PlayerAction.SetVideoDecoderMode -> output.setVideoDecoderMode(action.mode)

            is PlayerAction.SetAudioDecoderMode -> output.setAudioDecoderMode(action.mode)

            is PlayerAction.SetHdrEnabled -> output.setHdrEnabled(action.enabled)

            is PlayerAction.TryDecoderFallback -> output.tryDecoderFallback()

            is PlayerAction.UpdateDecoderServiceState -> stateInternal.update {
                it.copy(decoderServiceState = action.state)
            }

            is PlayerAction.UpdatePlayWhenReady -> stateInternal.update {
                it.copy(playWhenReady = action.playWhenReady)
            }

            is PlayerAction.UpdatePlayerBrightness -> updatePlayerBrightness(action.value)

            is PlayerAction.UpdateSubtitleOffset -> updateSubtitleOffset(action.y)

            is PlayerAction.SetLoopMode -> setLoopMode(action.loopMode)

            is PlayerAction.ToggleTimeDisplay -> toggleTimeDisplay()

            is PlayerAction.OnVideoZoomEvent -> onVideoZoomEvent(action.event)

            is PlayerAction.OnSubtitleOptionEvent -> onSubtitleOptionEvent(action.event)

            is PlayerAction.UpdateCurrentVideoUri -> {
                currentVideoUri.value = action.uri
            }

            is PlayerAction.ToggleVideoTag -> toggleVideoTag(action.tagId)

            is PlayerAction.CreateTagAndApply -> createTagAndApply(
                name = action.name,
                applyToCurrentVideo = action.applyToCurrentVideo,
            )

            is PlayerAction.RenameTag -> renameTag(
                tagId = action.tagId,
                name = action.name,
            )

            is PlayerAction.DeleteTag -> deleteTag(action.tagId)

            is PlayerAction.ClearTagError -> stateInternal.update {
                it.copy(tagErrorRes = null)
            }

            is PlayerAction.UpdateVideoEnhancementState -> stateInternal.update {
                it.copy(videoEnhancementState = action.state)
            }

            is PlayerAction.SetNpuSrEnabled -> output.setNpuSrEnabled(action.enabled)

            is PlayerAction.SetNpuVfiEnabled -> output.setNpuVfiEnabled(action.enabled)

            is PlayerAction.SetGpuSharpenEnabled -> output.setGpuSharpenEnabled(action.enabled)

            is PlayerAction.SetNpuManualSrTier -> output.setNpuManualSrTier(action.tier)

            is PlayerAction.SetNpuManualVfiPreset -> output.setNpuManualVfiPreset(action.preset)
        }
    }

    suspend fun getPlaylistFromUri(uri: Uri): List<Video> = getSortedPlaylistUseCase.invoke(uri)

    internal fun onVideoRenamed(uri: Uri, title: String) {
        stateInternal.update {
            it.copy(renamedVideoTitles = it.renamedVideoTitles + (uri to title))
        }
    }

    private fun updateVideoZoom(uri: String, zoom: Float) {
        viewModelScope.launch {
            mediaRepository.updateMediumZoom(
                uri = uri,
                zoom = zoom,
            )
        }
    }

    private fun updatePlayerBrightness(value: Float) {
        viewModelScope.launch {
            preferencesRepository.updatePlayerPreferences { it.copy(playerBrightness = value) }
        }
    }

    private fun updateSubtitleOffset(y: Float) {
        viewModelScope.launch {
            preferencesRepository.updatePlayerPreferences { it.copy(subtitleOffsetY = y) }
        }
    }

    private fun updateVideoContentScale(contentScale: VideoContentScale) {
        viewModelScope.launch {
            preferencesRepository.updatePlayerPreferences {
                it.copy(playerVideoZoom = contentScale)
            }
        }
    }

    private fun setLoopMode(loopMode: LoopMode) {
        viewModelScope.launch {
            preferencesRepository.updatePlayerPreferences { it.copy(loopMode = loopMode) }
        }
    }

    private fun toggleTimeDisplay() {
        viewModelScope.launch {
            preferencesRepository.updatePlayerPreferences {
                it.copy(showRemainingTime = !it.showRemainingTime)
            }
        }
    }

    private fun onVideoZoomEvent(event: VideoZoomEvent) {
        when (event) {
            is VideoZoomEvent.ContentScaleChanged -> {
                updateVideoContentScale(event.contentScale)
            }

            is VideoZoomEvent.ZoomChanged -> {
                updateVideoZoom(
                    event.mediaItem.mediaId,
                    event.zoom,
                )
            }
        }
    }

    private fun onSubtitleOptionEvent(event: SubtitleOptionsEvent) {
        when (event) {
            is SubtitleOptionsEvent.DelayChanged -> {
                updateSubtitleDelay(
                    event.mediaItem.mediaId,
                    event.delay,
                )
            }

            is SubtitleOptionsEvent.SpeedChanged -> {
                updateSubtitleSpeed(
                    event.mediaItem.mediaId,
                    event.speed,
                )
            }
        }
    }

    private fun updateSubtitleDelay(uri: String, delay: Long) {
        viewModelScope.launch {
            mediaRepository.updateSubtitleDelay(
                uri = uri,
                delay = delay,
            )
        }
    }

    private fun updateSubtitleSpeed(uri: String, speed: Float) {
        viewModelScope.launch {
            mediaRepository.updateSubtitleSpeed(
                uri = uri,
                speed = speed,
            )
        }
    }

    private fun toggleVideoTag(tagId: Long) {
        val uri = currentVideoUri.value ?: return
        viewModelScope.launch {
            videoTagRepository.toggleVideoTag(
                videoUri = uri,
                tagId = tagId,
            )
        }
    }

    private fun createTagAndApply(name: String, applyToCurrentVideo: Boolean) {
        viewModelScope.launch {
            try {
                val tagId = videoTagRepository.createTag(name = name)
                stateInternal.update { it.copy(tagErrorRes = null) }
                if (applyToCurrentVideo) {
                    currentVideoUri.value?.let { uri ->
                        videoTagRepository.toggleVideoTag(
                            videoUri = uri,
                            tagId = tagId,
                        )
                    }
                }
            } catch (_: DuplicateVideoTagException) {
                stateInternal.update { it.copy(tagErrorRes = R.string.tag_already_exists) }
            } catch (_: IllegalArgumentException) {
                stateInternal.update { it.copy(tagErrorRes = R.string.tag_name_required) }
            }
        }
    }

    private fun renameTag(tagId: Long, name: String) {
        viewModelScope.launch {
            try {
                videoTagRepository.renameTag(
                    tagId = tagId,
                    name = name,
                )
                stateInternal.update { it.copy(tagErrorRes = null) }
            } catch (_: DuplicateVideoTagException) {
                stateInternal.update { it.copy(tagErrorRes = R.string.tag_already_exists) }
            } catch (_: IllegalArgumentException) {
                stateInternal.update { it.copy(tagErrorRes = R.string.tag_name_required) }
            }
        }
    }

    private fun deleteTag(tagId: Long) {
        viewModelScope.launch {
            videoTagRepository.deleteTag(tagId = tagId)
            stateInternal.update { it.copy(tagErrorRes = null) }
        }
    }
}

@Stable
data class PlayerUiState(
    val playerPreferences: PlayerPreferences = PlayerPreferences(),
    val playWhenReady: Boolean = true,
    val decoderServiceState: DecoderServiceState = DecoderServiceState(),
    // shortcut: titles update only in the player UI until the session supports metadata-only edits.
    val renamedVideoTitles: Map<Uri, String> = emptyMap(),
    val allTags: List<VideoTag> = emptyList(),
    val currentVideoTagIds: Set<Long> = emptySet(),
    val tagErrorRes: Int? = null,
    val videoEnhancementState: VideoEnhancementUiState = VideoEnhancementUiState(),
)

sealed interface PlayerAction {
    data object NavigateUp : PlayerAction
    data object SelectSubtitle : PlayerAction
    data object SelectAudio : PlayerAction
    data object RequestRename : PlayerAction
    data object PlayInBackground : PlayerAction
    data class SetVideoDecoderMode(val mode: DecoderMode) : PlayerAction
    data class SetAudioDecoderMode(val mode: DecoderMode) : PlayerAction
    data class SetHdrEnabled(val enabled: Boolean) : PlayerAction
    data object TryDecoderFallback : PlayerAction
    data class UpdateDecoderServiceState(val state: DecoderServiceState) : PlayerAction
    data class UpdatePlayWhenReady(val playWhenReady: Boolean) : PlayerAction
    data class UpdatePlayerBrightness(val value: Float) : PlayerAction
    data class UpdateSubtitleOffset(val y: Float) : PlayerAction
    data class SetLoopMode(val loopMode: LoopMode) : PlayerAction
    data object ToggleTimeDisplay : PlayerAction
    data class OnVideoZoomEvent(val event: VideoZoomEvent) : PlayerAction
    data class OnSubtitleOptionEvent(val event: SubtitleOptionsEvent) : PlayerAction
    data class UpdateCurrentVideoUri(val uri: String?) : PlayerAction
    data class ToggleVideoTag(val tagId: Long) : PlayerAction
    data class CreateTagAndApply(
        val name: String,
        val applyToCurrentVideo: Boolean = true,
    ) : PlayerAction
    data class RenameTag(val tagId: Long, val name: String) : PlayerAction
    data class DeleteTag(val tagId: Long) : PlayerAction
    data object ClearTagError : PlayerAction
    data class UpdateVideoEnhancementState(val state: VideoEnhancementUiState) : PlayerAction
    data class SetNpuSrEnabled(val enabled: Boolean) : PlayerAction
    data class SetNpuVfiEnabled(val enabled: Boolean) : PlayerAction
    data class SetGpuSharpenEnabled(val enabled: Boolean) : PlayerAction
    data class SetNpuManualSrTier(val tier: ManualSrTier) : PlayerAction
    data class SetNpuManualVfiPreset(val preset: ManualVfiPreset) : PlayerAction
}
