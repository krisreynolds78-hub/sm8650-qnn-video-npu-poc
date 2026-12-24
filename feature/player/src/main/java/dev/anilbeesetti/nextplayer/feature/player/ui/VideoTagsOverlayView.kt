package dev.anilbeesetti.nextplayer.feature.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.anilbeesetti.nextplayer.core.model.VideoTag
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.CancelButton
import dev.anilbeesetti.nextplayer.core.ui.components.NextDialog
import dev.anilbeesetti.nextplayer.core.ui.components.NextOutlinedTextField
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons

@OptIn(
    ExperimentalLayoutApi::class,
    ExperimentalMaterial3Api::class,
)
@Composable
fun BoxScope.VideoTagsOverlayView(
    show: Boolean,
    allTags: List<VideoTag>,
    selectedTagIds: Set<Long>,
    tagErrorRes: Int?,
    onToggleTag: (Long) -> Unit,
    onCreateTagAndApply: (String) -> Unit,
    onRenameTag: (Long, String) -> Unit,
    onDeleteTag: (Long) -> Unit,
    onClearError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hapticFeedback = LocalHapticFeedback.current
    var newTagName by rememberSaveable { mutableStateOf(value = "") }
    var isManageMode by rememberSaveable { mutableStateOf(value = false) }
    var tagPendingRename by rememberSaveable { mutableStateOf<VideoTag?>(value = null) }
    var tagPendingDelete by rememberSaveable { mutableStateOf<VideoTag?>(value = null) }

    val submitNewTag = {
        val trimmed = newTagName.trim()
        if (trimmed.isNotEmpty()) {
            onCreateTagAndApply(trimmed)
            newTagName = ""
        }
    }

    val appliedTagNames = allTags.filter { it.id in selectedTagIds }.map(VideoTag::name)

    OverlayView(
        modifier = modifier,
        show = show,
        title = null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 24.dp,
                    end = 16.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.video_tags),
                style = MaterialTheme.typography.headlineSmall,
            )
            if (allTags.isNotEmpty()) {
                TextButton(onClick = { isManageMode = !isManageMode }) {
                    Text(
                        text = stringResource(
                            id = if (isManageMode) {
                                R.string.done_editing
                            } else {
                                R.string.manage_tags
                            },
                        ),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(state = rememberScrollState())
                .padding(
                    start = 24.dp,
                    end = 24.dp,
                    top = 4.dp,
                    bottom = 24.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (appliedTagNames.isEmpty()) {
                    stringResource(R.string.no_tags_selected)
                } else {
                    stringResource(
                        R.string.current_video_tags,
                        appliedTagNames.joinToString(separator = "、"),
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (appliedTagNames.isEmpty()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
                fontWeight = if (appliedTagNames.isEmpty()) FontWeight.Normal else FontWeight.Medium,
            )

            if (allTags.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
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
            } else if (!isManageMode) {
                Text(
                    text = stringResource(R.string.quick_tag_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    allTags.forEach { tag ->
                        val isSelected = tag.id in selectedTagIds
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                onToggleTag(tag.id)
                            },
                            label = {
                                Text(
                                    text = tag.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                            },
                            leadingIcon = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = NextIcons.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                                    )
                                }
                            } else {
                                null
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    allTags.forEach { tag ->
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
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = tag.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(weight = 1f),
                                )
                                IconButton(onClick = { tagPendingRename = tag }) {
                                    Icon(
                                        imageVector = NextIcons.Edit,
                                        contentDescription = stringResource(R.string.rename_tag),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(onClick = { tagPendingDelete = tag }) {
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
        }
    }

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
