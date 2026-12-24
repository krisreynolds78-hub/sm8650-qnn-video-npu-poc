package dev.anilbeesetti.nextplayer.feature.videopicker.screens.mediapicker

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.anilbeesetti.nextplayer.core.common.Utils
import dev.anilbeesetti.nextplayer.core.domain.MediaHolder
import dev.anilbeesetti.nextplayer.core.model.ApplicationPreferences
import dev.anilbeesetti.nextplayer.core.model.MediaLayoutMode
import dev.anilbeesetti.nextplayer.core.model.Video
import dev.anilbeesetti.nextplayer.core.model.VideoTag
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.base.DataState
import dev.anilbeesetti.nextplayer.core.ui.theme.NextPlayerTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-port")
class MediaPickerTaggingTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun gridPreviewShowsModifiedDateAndCustomChineseTagBadges() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(application).grantPermissions(Manifest.permission.READ_MEDIA_VIDEO)

        val modifiedSec = 1_765_000_000L
        val expectedDate = Utils.formatDateModified(modifiedSec)
        val tag = VideoTag(id = 1L, name = "精选", sortOrder = 0)
        val video = Video.sample.copy(
            uriString = "content://media/external/video/media/10",
            nameWithExtension = "旅行日记.mp4",
            dateModified = modifiedSec,
        )

        composeRule.setContent {
            NextPlayerTheme {
                MediaPickerScreenContent(
                    state = MediaPickerUiState(
                        folderName = "相机",
                        preferences = ApplicationPreferences(
                            mediaLayoutMode = MediaLayoutMode.GRID,
                            showDateModifiedField = true,
                        ),
                        mediaDataState = DataState.Success(
                            value = MediaHolder(
                                folders = emptyList(),
                                videos = listOf(video),
                            ),
                        ),
                        tags = listOf(tag),
                        videoTagsByUri = mapOf(video.uriString to listOf(tag)),
                    ),
                )
            }
        }

        composeRule.onNodeWithText(text = "旅行日记").assertIsDisplayed()
        composeRule.onNodeWithText(text = expectedDate).assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText(text = "精选").fetchSemanticsNodes().size >= 2,
        )

        val tagsButtonDesc = composeRule.activity.getString(R.string.tags_and_export)
        composeRule.onNodeWithContentDescription(label = tagsButtonDesc).performClick()
        composeRule.onNodeWithText(
            text = composeRule.activity.getString(R.string.save_json_file),
        ).assertIsDisplayed()
    }
}
