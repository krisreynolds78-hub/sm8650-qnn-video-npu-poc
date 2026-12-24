package dev.anilbeesetti.nextplayer.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import dev.anilbeesetti.nextplayer.core.database.entities.VideoTagAssignmentEntity
import dev.anilbeesetti.nextplayer.core.database.entities.VideoTagEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface VideoTagDao {

    @Query("SELECT * FROM video_tag ORDER BY sort_order ASC, id ASC")
    fun observeTags(): Flow<List<VideoTagEntity>>

    @Query("SELECT * FROM video_tag ORDER BY sort_order ASC, id ASC")
    suspend fun getTags(): List<VideoTagEntity>

    @Query("SELECT * FROM video_tag WHERE name = :name LIMIT 1")
    suspend fun getTagByName(name: String): VideoTagEntity?

    @Query("SELECT MAX(sort_order) FROM video_tag")
    suspend fun getMaxSortOrder(): Int?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTag(tag: VideoTagEntity): Long

    @Query("UPDATE video_tag SET name = :name WHERE id = :tagId")
    suspend fun renameTag(tagId: Long, name: String)

    @Query("DELETE FROM video_tag WHERE id = :tagId")
    suspend fun deleteTag(tagId: Long)

    @Query("SELECT * FROM video_tag_assignment")
    fun observeAllAssignments(): Flow<List<VideoTagAssignmentEntity>>

    @Query("SELECT tag_id FROM video_tag_assignment WHERE video_uri = :videoUri")
    fun observeTagIdsForVideo(videoUri: String): Flow<List<Long>>

    @Query("SELECT * FROM video_tag_assignment")
    suspend fun getAllAssignments(): List<VideoTagAssignmentEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM video_tag_assignment WHERE video_uri = :videoUri AND tag_id = :tagId)",
    )
    suspend fun hasAssignment(videoUri: String, tagId: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAssignment(assignment: VideoTagAssignmentEntity)

    @Query("DELETE FROM video_tag_assignment WHERE video_uri = :videoUri AND tag_id = :tagId")
    suspend fun deleteAssignment(videoUri: String, tagId: Long)

    @Transaction
    suspend fun createTag(name: String): Long {
        val nextSortOrder = (getMaxSortOrder() ?: -1) + 1
        return insertTag(
            tag = VideoTagEntity(
                name = name,
                sortOrder = nextSortOrder,
            ),
        )
    }

    @Transaction
    suspend fun toggleAssignment(videoUri: String, tagId: Long): Boolean =
        if (hasAssignment(videoUri = videoUri, tagId = tagId)) {
            deleteAssignment(
                videoUri = videoUri,
                tagId = tagId,
            )
            false
        } else {
            insertAssignment(
                assignment = VideoTagAssignmentEntity(
                    videoUri = videoUri,
                    tagId = tagId,
                ),
            )
            true
        }
}
