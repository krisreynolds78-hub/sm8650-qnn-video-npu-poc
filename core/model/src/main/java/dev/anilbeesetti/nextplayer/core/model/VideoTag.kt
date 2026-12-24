package dev.anilbeesetti.nextplayer.core.model

import java.io.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable as KxSerializable
import kotlinx.serialization.json.Json

@KxSerializable
data class VideoTag(
    val id: Long,
    val name: String,
    val sortOrder: Int = 0,
    val createdAt: Long = 0L,
) : Serializable

@KxSerializable
data class VideoTagExportReport(
    @SerialName("schema_version")
    val schemaVersion: Int = 1,
    @SerialName("exported_at")
    val exportedAt: String,
    @SerialName("scope")
    val scope: VideoTagExportScope,
    @SerialName("summary")
    val summary: VideoTagExportSummary,
    @SerialName("defined_tags")
    val definedTags: List<VideoTagExportTag>,
    @SerialName("videos")
    val videos: List<VideoTagExportItem>,
)

@KxSerializable
data class VideoTagExportScope(
    @SerialName("type")
    val type: String,
    @SerialName("folder_path")
    val folderPath: String? = null,
    @SerialName("folder_name")
    val folderName: String? = null,
)

@KxSerializable
data class VideoTagExportSummary(
    @SerialName("total_videos")
    val totalVideos: Int,
    @SerialName("tagged_videos")
    val taggedVideos: Int,
    @SerialName("untagged_videos")
    val untaggedVideos: Int,
    @SerialName("tag_counts")
    val tagCounts: Map<String, Int>,
)

@KxSerializable
data class VideoTagExportTag(
    @SerialName("id")
    val id: Long,
    @SerialName("name")
    val name: String,
    @SerialName("sort_order")
    val sortOrder: Int,
)

@KxSerializable
data class VideoTagExportItem(
    @SerialName("name")
    val name: String,
    @SerialName("title")
    val title: String,
    @SerialName("path")
    val path: String,
    @SerialName("uri")
    val uri: String,
    @SerialName("date_modified_ms")
    val dateModifiedMs: Long,
    @SerialName("date_modified")
    val dateModified: String,
    @SerialName("duration_ms")
    val durationMs: Long,
    @SerialName("size_bytes")
    val sizeBytes: Long,
    @SerialName("is_tagged")
    val isTagged: Boolean,
    @SerialName("tags")
    val tags: List<String>,
)

object VideoTagExportCodec {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = true
    }

    fun buildReport(
        videos: List<Video>,
        definedTags: List<VideoTag>,
        videoTagsByUri: Map<String, List<VideoTag>>,
        folderPath: String? = null,
        folderName: String? = null,
        exportedAtMillis: Long = System.currentTimeMillis(),
    ): VideoTagExportReport {
        val sortedDefinedTags = definedTags.sortedWith(
            compareBy<VideoTag> { it.sortOrder }.thenBy { it.id },
        )
        val tagCounts = linkedMapOf<String, Int>()
        sortedDefinedTags.forEach { tag -> tagCounts[tag.name] = 0 }

        val exportedVideos = videos.map { video ->
            val appliedTags = videoTagsByUri[video.uriString]
                .orEmpty()
                .sortedWith(compareBy<VideoTag> { it.sortOrder }.thenBy { it.id })
                .map { it.name }
            appliedTags.forEach { tagName ->
                tagCounts[tagName] = (tagCounts[tagName] ?: 0) + 1
            }
            val dateModifiedMs = normalizeTimestampMillis(video.dateModified)
            VideoTagExportItem(
                name = video.nameWithExtension,
                title = video.displayName,
                path = video.path,
                uri = video.uriString,
                dateModifiedMs = dateModifiedMs,
                dateModified = formatDateTime(dateModifiedMs),
                durationMs = video.duration,
                sizeBytes = video.size,
                isTagged = appliedTags.isNotEmpty(),
                tags = appliedTags,
            )
        }

        val taggedVideosCount = exportedVideos.count { it.isTagged }
        val scope = if (folderPath != null) {
            VideoTagExportScope(
                type = "folder",
                folderPath = folderPath,
                folderName = folderName ?: folderPath.substringAfterLast(delimiter = "/"),
            )
        } else {
            VideoTagExportScope(
                type = "all",
                folderPath = null,
                folderName = null,
            )
        }

        return VideoTagExportReport(
            schemaVersion = 1,
            exportedAt = formatIsoDateTime(exportedAtMillis),
            scope = scope,
            summary = VideoTagExportSummary(
                totalVideos = exportedVideos.size,
                taggedVideos = taggedVideosCount,
                untaggedVideos = exportedVideos.size - taggedVideosCount,
                tagCounts = tagCounts,
            ),
            definedTags = sortedDefinedTags.map { tag ->
                VideoTagExportTag(
                    id = tag.id,
                    name = tag.name,
                    sortOrder = tag.sortOrder,
                )
            },
            videos = exportedVideos,
        )
    }

    fun encodeToJson(report: VideoTagExportReport): String = json.encodeToString(
        serializer = VideoTagExportReport.serializer(),
        value = report,
    )

    fun decodeFromJson(rawJson: String): VideoTagExportReport = json.decodeFromString(
        deserializer = VideoTagExportReport.serializer(),
        string = rawJson,
    )

    private fun normalizeTimestampMillis(timestamp: Long): Long = when {
        timestamp <= 0L -> 0L
        timestamp < 100_000_000_000L -> timestamp * 1000L
        else -> timestamp
    }

    private fun formatDateTime(millis: Long): String {
        if (millis <= 0L) return ""
        return SimpleDateFormat(
            "yyyy-MM-dd HH:mm:ss",
            Locale.US,
        ).format(Date(millis))
    }

    private fun formatIsoDateTime(millis: Long): String {
        val raw = SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ssZ",
            Locale.US,
        ).format(Date(millis))
        return if (raw.length >= 5) {
            raw.dropLast(n = 2) + ":" + raw.takeLast(n = 2)
        } else {
            raw
        }
    }
}
