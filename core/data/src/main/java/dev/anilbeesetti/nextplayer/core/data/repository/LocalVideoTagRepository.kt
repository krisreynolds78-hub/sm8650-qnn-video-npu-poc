package dev.anilbeesetti.nextplayer.core.data.repository

import dev.anilbeesetti.nextplayer.core.database.dao.VideoTagDao
import dev.anilbeesetti.nextplayer.core.database.entities.VideoTagAssignmentEntity
import dev.anilbeesetti.nextplayer.core.database.entities.VideoTagEntity
import dev.anilbeesetti.nextplayer.core.model.VideoTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import org.koin.core.annotation.Single

@Single
class LocalVideoTagRepository(private val videoTagDao: VideoTagDao) : VideoTagRepository {

    override fun observeTags(): Flow<List<VideoTag>> = videoTagDao.observeTags().map { entities ->
        entities.map(transform = VideoTagEntity::toModel)
    }

    override fun observeVideoTagsMap(): Flow<Map<String, List<VideoTag>>> = combine(
        videoTagDao.observeTags(),
        videoTagDao.observeAllAssignments(),
    ) { tagEntities, assignments ->
        buildVideoTagsMap(
            tagEntities = tagEntities,
            assignments = assignments,
        )
    }

    override fun observeTagIdsForVideo(videoUri: String): Flow<Set<Long>> =
        videoTagDao.observeTagIdsForVideo(videoUri = videoUri).map { it.toSet() }

    override suspend fun getTags(): List<VideoTag> =
        videoTagDao.getTags().map(transform = VideoTagEntity::toModel)

    override suspend fun getVideoTagsMap(): Map<String, List<VideoTag>> = buildVideoTagsMap(
        tagEntities = videoTagDao.getTags(),
        assignments = videoTagDao.getAllAssignments(),
    )

    override suspend fun createTag(name: String): Long {
        val validatedName = name.validatedTagName()
        val existing = videoTagDao.getTagByName(name = validatedName)
        if (existing != null) throw DuplicateVideoTagException(name = validatedName)
        return videoTagDao.createTag(name = validatedName)
    }

    override suspend fun renameTag(tagId: Long, name: String) {
        val validatedName = name.validatedTagName()
        val existing = videoTagDao.getTagByName(name = validatedName)
        if (existing != null && existing.id != tagId) {
            throw DuplicateVideoTagException(name = validatedName)
        }
        videoTagDao.renameTag(
            tagId = tagId,
            name = validatedName,
        )
    }

    override suspend fun deleteTag(tagId: Long) {
        videoTagDao.deleteTag(tagId = tagId)
    }

    override suspend fun toggleVideoTag(videoUri: String, tagId: Long): Boolean =
        videoTagDao.toggleAssignment(
            videoUri = videoUri,
            tagId = tagId,
        )

    private fun buildVideoTagsMap(
        tagEntities: List<VideoTagEntity>,
        assignments: List<VideoTagAssignmentEntity>,
    ): Map<String, List<VideoTag>> {
        val tagsById = tagEntities.associate { it.id to it.toModel() }
        return assignments
            .groupBy(keySelector = VideoTagAssignmentEntity::videoUri)
            .mapValues { (_, items) ->
                items.mapNotNull { tagsById[it.tagId] }
                    .sortedWith(compareBy<VideoTag> { it.sortOrder }.thenBy { it.id })
            }
    }
}

private fun String.validatedTagName(): String =
    trim().also { require(it.isNotEmpty()) { "Tag name cannot be blank" } }

private fun VideoTagEntity.toModel() = VideoTag(
    id = id,
    name = name,
    sortOrder = sortOrder,
    createdAt = createdAt,
)
