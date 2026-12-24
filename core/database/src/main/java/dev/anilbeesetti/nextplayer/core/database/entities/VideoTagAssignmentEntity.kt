package dev.anilbeesetti.nextplayer.core.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "video_tag_assignment",
    primaryKeys = ["video_uri", "tag_id"],
    foreignKeys = [
        ForeignKey(
            entity = VideoTagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tag_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["video_uri"]),
        Index(value = ["tag_id"]),
    ],
)
data class VideoTagAssignmentEntity(
    @ColumnInfo(name = "video_uri")
    val videoUri: String,
    @ColumnInfo(name = "tag_id")
    val tagId: Long,
    @ColumnInfo(name = "tagged_at")
    val taggedAt: Long = System.currentTimeMillis(),
)
