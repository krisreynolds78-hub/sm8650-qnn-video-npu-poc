package dev.anilbeesetti.nextplayer.feature.videopicker.composables

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.anilbeesetti.nextplayer.core.model.VideoTag
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.CancelButton
import dev.anilbeesetti.nextplayer.core.ui.components.DoneButton
import dev.anilbeesetti.nextplayer.core.ui.components.NextDialog
import dev.anilbeesetti.nextplayer.core.ui.components.NextOutlinedTextField
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoTagsManagerDialog(
    tags: List<VideoTag>,
    tagUsageCounts: Map<Long, Int>,
    folderName: String?,
    currentFolderTotalVideos: Int,
    currentFolderTaggedVideos: Int,
    tagErrorRes: Int?,
    onCreateTag: (String) -> Unit,
    onRenameTag: (Long, String) -> Unit,
    onDeleteTag: (Long) -> Unit,
    onClearError: () -> Unit,
    onSaveJsonClick: (exportAllVideos: Boolean) -> Unit,
    onShareJsonClick: (exportAllVideos: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var newTagName by rememberSaveable { mutableStateOf(value = "") }
    var exportAllVideos by rememberSaveable(folderName) { mutableStateOf(value = folderName == null) }
    var tagPendingRename by rememberSaveable { mutableStateOf<VideoTag?>(value = null) }
    var tagPendingDelete by rememberSaveable { mutableStateOf<VideoTag?>(value = null) }

    val submitNewTag = {
        val trimmed = newTagName.trim()
        if (trimmed.isNotEmpty()) {
            onCreateTag(trimmed)
            newTagName = ""
        }
    }

    NextDialog(
        onDismissRequest = {
            onClearError()
            onDismiss()
        },
        title = { Text(text = stringResource(R.string.tags_and_export)) },
        content = {
            HorizontalDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.manage_tags),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NextOutlinedTextField(
                        value = newTagName,
                        onValueChange = {
                            newTagName = it
                            if (tagErrorRes != null) onClearError()
                        },
                        label = { Text(text = stringResource(R.string.tag_name_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitNewTag() }),
                        modifier = Modifier.weight(weight = 1f),
                    )
                    FilledTonalIconButton(
                        onClick = submitNewTag,
                        enabled = newTagName.trim().isNotEmpty(),
                    ) {
                        Icon(
                            imageVector = NextIcons.Add,
                            contentDescription = stringResource(R.string.add_tag),
                        )
                    }
                }

                if (tagErrorRes != null) {
                    Text(
                        text = stringResource(id = tagErrorRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (tags.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.no_tags_yet),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = stringResource(R.string.no_tags_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(state = rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        tags.forEach { tag ->
                            val count = tagUsageCounts[tag.id] ?: 0
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            start = 12.dp,
                                            end = 4.dp,
                                            top = 2.dp,
                                            bottom = 2.dp,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = NextIcons.Tag,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = tag.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(weight = 1f),
                                    )
                                    InfoChip(text = "$count")
                                    IconButton(
                                        onClick = { tagPendingRename = tag },
                                    ) {
                                        Icon(
                                            imageVector = NextIcons.Edit,
                                            contentDescription = stringResource(R.string.rename_tag),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { tagPendingDelete = tag },
                                    ) {
                                        Icon(
                                            imageVector = NextIcons.Delete,
                                            contentDescription = stringResource(R.string.delete_tag),
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                Text(
                    text = stringResource(R.string.export_json),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )

                if (folderName != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = !exportAllVideos,
                            onClick = { exportAllVideos = false },
                            label = {
                                Text(
                                    text = stringResource(
                                        R.string.export_scope_current_folder,
                                        folderName,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            modifier = Modifier.weight(weight = 1f),
                        )
                        FilterChip(
                            selected = exportAllVideos,
                            onClick = { exportAllVideos = true },
                            label = {
                                Text(
                                    text = stringResource(R.string.export_scope_all_videos),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.export_scope_all_videos),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (!exportAllVideos && folderName != null) {
                    Text(
                        text = stringResource(
                            R.string.tagged_count_summary,
                            currentFolderTaggedVideos,
                            currentFolderTotalVideos,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onSaveJsonClick(exportAllVideos) },
                        modifier = Modifier.weight(weight = 1f),
                    ) {
                        Icon(
                            imageVector = NextIcons.Export,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.save_json_file),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = { onShareJsonClick(exportAllVideos) },
                    ) {
                        Icon(
                            imageVector = NextIcons.Share,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.share_json_file),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {
            DoneButton(
                onClick = {
                    onClearError()
                    onDismiss()
                },
            )
        },
    )

    tagPendingRename?.let { target ->
        var editedName by rememberSaveable(target.id) { mutableStateOf(value = target.name) }
        NextDialog(
            onDismissRequest = { tagPendingRename = null },
            title = { Text(text = stringResource(R.string.rename_tag)) },
            content = {
                NextOutlinedTextField(
                    value = editedName,
                    onValueChange = { editedName = it },
                    label = { Text(text = stringResource(R.string.tag_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = editedName.trim()
                        if (trimmed.isNotEmpty()) {
                            onRenameTag(
                                target.id,
                                trimmed,
                            )
                            tagPendingRename = null
                        }
                    },
                    enabled = editedName.trim().isNotEmpty(),
                ) { Text(text = stringResource(R.string.save)) }
            },
            dismissButton = { CancelButton(onClick = { tagPendingRename = null }) },
        )
    }

    tagPendingDelete?.let { target ->
        NextDialog(
            onDismissRequest = { tagPendingDelete = null },
            title = { Text(text = stringResource(R.string.delete_tag)) },
            content = {
                Text(
                    text = stringResource(
                        R.string.delete_tag_confirmation,
                        target.name,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteTag(target.id)
                        tagPendingDelete = null
                    },
                ) {
                    Text(
                        text = stringResource(R.string.delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = { CancelButton(onClick = { tagPendingDelete = null }) },
        )
    }
}
