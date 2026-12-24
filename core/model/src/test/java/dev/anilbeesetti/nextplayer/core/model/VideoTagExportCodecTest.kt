package dev.anilbeesetti.nextplayer.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTagExportCodecTest {

    @Test
    fun `defaults use grid layout, date modified, and 3x long press`() {
        val appPrefs = ApplicationPreferences()
        assertEquals(MediaLayoutMode.GRID, appPrefs.mediaLayoutMode)
        assertTrue(appPrefs.showDateModifiedField)

        val playerPrefs = PlayerPreferences()
        assertTrue(playerPrefs.useLongPressControls)
        assertEquals(3.0f, playerPrefs.longPressControlsSpeed, 0.001f)
    }

    @Test
    fun `export includes all videos and raw utf8 chinese tags`() {
        val tagKeep = VideoTag(
            id = 1L,
            name = "精选",
            sortOrder = 0,
        )
        val tagEdit = VideoTag(
            id = 2L,
            name = "待剪辑",
            sortOrder = 1,
        )
        val video1 = Video(
            id = 1L,
            path = "/storage/emulated/0/Movies/素材/clip_01.mp4",
            parentPath = "/storage/emulated/0/Movies/素材",
            duration = 125_000L,
            uriString = "content://media/external/video/media/1",
            nameWithExtension = "clip_01.mp4",
            width = 1920,
            height = 1080,
            size = 48_000_000L,
            dateModified = 1_765_000_000L, // seconds
        )
        val video2 = Video(
            id = 2L,
            path = "/storage/emulated/0/Movies/素材/clip_02.mp4",
            parentPath = "/storage/emulated/0/Movies/素材",
            duration = 64_000L,
            uriString = "content://media/external/video/media/2",
            nameWithExtension = "clip_02.mp4",
            width = 1920,
            height = 1080,
            size = 19_000_000L,
            dateModified = 1_765_001_000_000L, // millis
        )

        val report = VideoTagExportCodec.buildReport(
            videos = listOf(video1, video2),
            definedTags = listOf(tagKeep, tagEdit),
            videoTagsByUri = mapOf(
                video1.uriString to listOf(tagKeep, tagEdit),
            ),
            folderPath = "/storage/emulated/0/Movies/素材",
            folderName = "素材",
            exportedAtMillis = 1_765_002_000_000L,
        )

        val jsonText = VideoTagExportCodec.encodeToJson(report)
        assertTrue(jsonText.contains("\"精选\""))
        assertTrue(jsonText.contains("\"待剪辑\""))
        assertTrue(jsonText.contains("\"is_tagged\": true"))
        assertTrue(jsonText.contains("\"is_tagged\": false"))

        val decoded = VideoTagExportCodec.decodeFromJson(jsonText)
        assertEquals(1, decoded.schemaVersion)
        assertEquals("folder", decoded.scope.type)
        assertEquals("素材", decoded.scope.folderName)
        assertEquals(2, decoded.summary.totalVideos)
        assertEquals(1, decoded.summary.taggedVideos)
        assertEquals(1, decoded.summary.untaggedVideos)
        assertEquals(1, decoded.summary.tagCounts["精选"])
        assertEquals(1, decoded.summary.tagCounts["待剪辑"])

        val first = decoded.videos[0]
        assertTrue(first.isTagged)
        assertEquals(listOf("精选", "待剪辑"), first.tags)
        assertEquals(1_765_000_000_000L, first.dateModifiedMs)

        val second = decoded.videos[1]
        assertFalse(second.isTagged)
        assertEquals(emptyList<String>(), second.tags)
        assertEquals(1_765_001_000_000L, second.dateModifiedMs)
    }
}
