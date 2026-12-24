package dev.anilbeesetti.nextplayer.core.data.repository

import dev.anilbeesetti.nextplayer.core.model.VideoTag
import kotlinx.coroutines.flow.Flow

interface VideoTagRepository {
    fun observeTags(): Flow<List<VideoTag>>
    fun observeVideoTagsMap(): Flow<Map<String, List<VideoTag>>>
    fun observeTagIdsForVideo(videoUri: String): Flow<Set<Long>>
    suspend fun getTags(): List<VideoTag>
    suspend fun getVideoTagsMap(): Map<String, List<VideoTag>>
    suspend fun createTag(name: String): Long
    suspend fun renameTag(tagId: Long, name: String)
    suspend fun deleteTag(tagId: Long)
    suspend fun toggleVideoTag(videoUri: String, tagId: Long): Boolean
}

class DuplicateVideoTagException(name: String) : IllegalArgumentException(
    "Video tag already exists: $name",
)
