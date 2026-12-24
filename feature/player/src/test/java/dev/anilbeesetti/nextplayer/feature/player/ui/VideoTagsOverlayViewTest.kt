package dev.anilbeesetti.nextplayer.feature.player.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.anilbeesetti.nextplayer.core.model.VideoTag
import dev.anilbeesetti.nextplayer.core.ui.theme.NextPlayerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-port")
class VideoTagsOverlayViewTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun oneTapMultiTagTogglesChineseTags() {
        val tags = listOf(
            VideoTag(id = 1L, name = "精选", sortOrder = 0),
            VideoTag(id = 2L, name = "待剪辑", sortOrder = 1),
        )
        var selectedIds by mutableStateOf<Set<Long>>(emptySet())

        composeRule.setContent {
            NextPlayerTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    VideoTagsOverlayView(
                        show = true,
                        allTags = tags,
                        selectedTagIds = selectedIds,
                        tagErrorRes = null,
                        onToggleTag = { id ->
                            selectedIds = if (id in selectedIds) {
                                selectedIds - id
                            } else {
                                selectedIds + id
                            }
                        },
                        onCreateTagAndApply = {},
                        onRenameTag = { _, _ -> },
                        onDeleteTag = {},
                        onClearError = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText(text = "精选").assertIsDisplayed().performClick()
        composeRule.onNodeWithText(text = "待剪辑").assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals(setOf(1L, 2L), selectedIds)
        }

        composeRule.onNodeWithText(text = "精选").performClick()
        composeRule.runOnIdle {
            assertEquals(setOf(2L), selectedIds)
        }
    }
}
