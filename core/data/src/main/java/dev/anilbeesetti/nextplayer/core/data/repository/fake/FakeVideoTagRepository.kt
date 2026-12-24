package dev.anilbeesetti.nextplayer.core.data.repository.fake

import dev.anilbeesetti.nextplayer.core.data.repository.DuplicateVideoTagException
import dev.anilbeesetti.nextplayer.core.data.repository.VideoTagRepository
import dev.anilbeesetti.nextplayer.core.model.VideoTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

class FakeVideoTagRepository : VideoTagRepository {
    private var nextId = 1L
    private val tagsState = MutableStateFlow<List<VideoTag>>(emptyList())
    private val assignmentsState = MutableStateFlow<Map<String, Set<Long>>>(emptyMap())

    override fun observeTags(): Flow<List<VideoTag>> = tagsState

    override fun observeVideoTagsMap(): Flow<Map<String, List<VideoTag>>> = combine(
        tagsState,
        assignmentsState,
    ) { tags, assignments ->
        val byId = tags.associateBy(VideoTag::id)
        assignments.mapValues { (_, ids) ->
            ids.mapNotNull { byId[it] }
                .sortedWith(compareBy<VideoTag> { it.sortOrder }.thenBy { it.id })
        }
    }

    override fun observeTagIdsForVideo(videoUri: String): Flow<Set<Long>> =
        assignmentsState.map { it[videoUri].orEmpty() }

    override suspend fun getTags(): List<VideoTag> = tagsState.value

    override suspend fun getVideoTagsMap(): Map<String, List<VideoTag>> {
        val byId = tagsState.value.associateBy(VideoTag::id)
        return assignmentsState.value.mapValues { (_, ids) ->
            ids.mapNotNull { byId[it] }
                .sortedWith(compareBy<VideoTag> { it.sortOrder }.thenBy { it.id })
        }
    }

    override suspend fun createTag(name: String): Long {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Tag name cannot be blank" }
        if (tagsState.value.any { it.name == trimmed }) {
            throw DuplicateVideoTagException(name = trimmed)
        }
        val id = nextId++
        val sortOrder = (tagsState.value.maxOfOrNull { it.sortOrder } ?: -1) + 1
        tagsState.update {
            it + VideoTag(
                id = id,
                name = trimmed,
                sortOrder = sortOrder,
            )
        }
        return id
    }

    override suspend fun renameTag(tagId: Long, name: String) {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Tag name cannot be blank" }
        if (tagsState.value.any { it.name == trimmed && it.id != tagId }) {
            throw DuplicateVideoTagException(name = trimmed)
        }
        tagsState.update { tags ->
            tags.map { if (it.id == tagId) it.copy(name = trimmed) else it }
        }
    }

    override suspend fun deleteTag(tagId: Long) {
        tagsState.update { tags -> tags.filterNot { it.id == tagId } }
        assignmentsState.update { map ->
            map.mapValues { (_, ids) -> ids - tagId }.filterValues { it.isNotEmpty() }
        }
    }

    override suspend fun toggleVideoTag(videoUri: String, tagId: Long): Boolean {
        var added = false
        assignmentsState.update { map ->
            val current = map[videoUri].orEmpty()
            val updated = if (tagId in current) {
                added = false
                current - tagId
            } else {
                added = true
                current + tagId
            }
            if (updated.isEmpty()) map - videoUri else map + (videoUri to updated)
        }
        return added
    }
}
