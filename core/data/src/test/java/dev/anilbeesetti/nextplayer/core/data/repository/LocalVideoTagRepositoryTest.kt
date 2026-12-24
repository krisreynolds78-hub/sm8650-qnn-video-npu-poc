package dev.anilbeesetti.nextplayer.core.data.repository

import androidx.room.Room
import dev.anilbeesetti.nextplayer.core.database.MediaDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LocalVideoTagRepositoryTest {
    private lateinit var database: MediaDatabase
    private lateinit var repository: LocalVideoTagRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            context = RuntimeEnvironment.getApplication(),
            klass = MediaDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = LocalVideoTagRepository(videoTagDao = database.videoTagDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `create rename toggle and delete cascade work with chinese tags`() = runTest {
        val tagOne = repository.createTag(name = "精选")
        val tagTwo = repository.createTag(name = "待剪辑")
        val uri = "content://media/external/video/media/42"

        assertTrue(
            repository.toggleVideoTag(
                videoUri = uri,
                tagId = tagOne,
            ),
        )
        assertTrue(
            repository.toggleVideoTag(
                videoUri = uri,
                tagId = tagTwo,
            ),
        )
        assertEquals(
            listOf("精选", "待剪辑"),
            repository.getVideoTagsMap()[uri]?.map { it.name },
        )

        repository.renameTag(
            tagId = tagOne,
            name = "必留素材",
        )
        assertEquals(
            listOf("必留素材", "待剪辑"),
            repository.observeVideoTagsMap().first()[uri]?.map { it.name },
        )

        assertFalse(
            repository.toggleVideoTag(
                videoUri = uri,
                tagId = tagTwo,
            ),
        )
        assertEquals(
            setOf(tagOne),
            repository.observeTagIdsForVideo(videoUri = uri).first(),
        )

        repository.deleteTag(tagId = tagOne)
        assertTrue(repository.getVideoTagsMap().isEmpty())
    }

    @Test(expected = DuplicateVideoTagException::class)
    fun `duplicate tag name is rejected`() = runTest {
        repository.createTag(name = "精选")
        repository.createTag(name = "  精选  ")
    }
}
