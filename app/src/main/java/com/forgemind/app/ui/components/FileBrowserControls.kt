package com.forgemind.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.data.db.SshProfileEntity
import com.forgemind.app.data.model.AttachmentPickSource
import com.forgemind.app.data.model.FileBrowserFilterEngine
import com.forgemind.app.data.model.FileDateFilter
import com.forgemind.app.data.model.FileListFilterState
import com.forgemind.app.data.model.FileSizeFilter
import com.forgemind.app.data.model.FileSortField
import com.forgemind.app.data.model.FileTypeFilter
import com.forgemind.app.data.model.WorkspaceFileItem
import com.forgemind.app.ui.formatByteCount
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.InterFont
import com.forgemind.app.ui.theme.MonoFont
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.ForgeRadius

private enum class ExpandedSourcePanel {
    NONE,
    CAMERA,
    FOLDER,
    NETWORK
}

private val AccentViolet = Color(0xFFC084FC)
private val AccentGold = Color(0xFFF59E0B)

/**
 * 3x2 ForgeMind Graphite source picker grid for '+', shared between Chat attach dialog and Files screen.
 */
@Composable
fun AttachmentSourcePickerGrid(
    onPickSource: (AttachmentPickSource) -> Unit,
    modifier: Modifier = Modifier,
    sshProfiles: List<SshProfileEntity> = emptyList(),
    onSelectSshProfile: ((String) -> Unit)? = null,
    onPickSafFolder: (() -> Unit)? = null,
    compact: Boolean = false
) {
    var expandedPanel by remember { mutableStateOf(ExpandedSourcePanel.NONE) }
    val enabledSsh = remember(sshProfiles) { sshProfiles.filter { it.enabled } }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SourceActionTile(
                icon = Icons.Rounded.Description,
                label = stringResource(R.string.file_picker_document),
                accent = ForgeColors.AccentCyan,
                active = false,
                compact = compact,
                onClick = {
                    expandedPanel = ExpandedSourcePanel.NONE
                    onPickSource(AttachmentPickSource.DOCUMENT)
                },
                modifier = Modifier.weight(1f)
            )
            SourceActionTile(
                icon = Icons.Rounded.Image,
                label = stringResource(R.string.file_picker_image),
                accent = ForgeColors.AccentEmerald,
                active = false,
                compact = compact,
                onClick = {
                    expandedPanel = ExpandedSourcePanel.NONE
                    onPickSource(AttachmentPickSource.IMAGE)
                },
                modifier = Modifier.weight(1f)
            )
            SourceActionTile(
                icon = Icons.Rounded.Videocam,
                label = stringResource(R.string.file_picker_video),
                accent = AccentViolet,
                active = false,
                compact = compact,
                onClick = {
                    expandedPanel = ExpandedSourcePanel.NONE
                    onPickSource(AttachmentPickSource.VIDEO)
                },
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SourceActionTile(
                icon = Icons.Rounded.PhotoCamera,
                label = stringResource(R.string.file_picker_camera),
                accent = ForgeColors.AccentAmber,
                active = expandedPanel == ExpandedSourcePanel.CAMERA,
                compact = compact,
                onClick = {
                    expandedPanel = if (expandedPanel == ExpandedSourcePanel.CAMERA) {
                        ExpandedSourcePanel.NONE
                    } else {
                        ExpandedSourcePanel.CAMERA
                    }
                },
                modifier = Modifier.weight(1f)
            )
            SourceActionTile(
                icon = Icons.Rounded.Folder,
                label = stringResource(R.string.file_picker_folder),
                accent = AccentGold,
                active = expandedPanel == ExpandedSourcePanel.FOLDER,
                compact = compact,
                onClick = {
                    if (onPickSafFolder != null) {
                        expandedPanel = if (expandedPanel == ExpandedSourcePanel.FOLDER) {
                            ExpandedSourcePanel.NONE
                        } else {
                            ExpandedSourcePanel.FOLDER
                        }
                    } else {
                        expandedPanel = ExpandedSourcePanel.NONE
                        onPickSource(AttachmentPickSource.FOLDER)
                    }
                },
                modifier = Modifier.weight(1f)
            )
            SourceActionTile(
                icon = Icons.Rounded.CloudQueue,
                label = stringResource(R.string.file_picker_network),
                accent = ForgeColors.AccentBlue,
                active = expandedPanel == ExpandedSourcePanel.NETWORK,
                compact = compact,
                onClick = {
                    if (enabledSsh.isNotEmpty() && onSelectSshProfile != null) {
                        expandedPanel = if (expandedPanel == ExpandedSourcePanel.NETWORK) {
                            ExpandedSourcePanel.NONE
                        } else {
                            ExpandedSourcePanel.NETWORK
                        }
                    } else {
                        expandedPanel = ExpandedSourcePanel.NONE
                        onPickSource(AttachmentPickSource.NETWORK_DRIVE)
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        // Camera photo/video sub-choices
        AnimatedVisibility(
            visible = expandedPanel == ExpandedSourcePanel.CAMERA,
            enter = expandVertically(tween(150)) + fadeIn(tween(130)),
            exit = shrinkVertically(tween(120)) + fadeOut(tween(100))
        ) {
            Surface(
                color = ForgeColors.SurfaceElevated,
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ForgeActionPill(
                        text = stringResource(R.string.file_picker_camera_photo),
                        icon = Icons.Rounded.PhotoCamera,
                        accentColor = ForgeColors.AccentAmber,
                        contentColor = ForgeColors.AccentAmber,
                        borderColor = ForgeColors.AccentAmber.copy(alpha = 0.6f),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            expandedPanel = ExpandedSourcePanel.NONE
                            onPickSource(AttachmentPickSource.CAMERA_PHOTO)
                        }
                    )
                    ForgeActionPill(
                        text = stringResource(R.string.file_picker_camera_video),
                        icon = Icons.Rounded.Videocam,
                        accentColor = AccentViolet,
                        contentColor = AccentViolet,
                        borderColor = AccentViolet.copy(alpha = 0.6f),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            expandedPanel = ExpandedSourcePanel.NONE
                            onPickSource(AttachmentPickSource.CAMERA_VIDEO)
                        }
                    )
                }
            }
        }

        // Folder import vs SAF mount (used in FilesScreen)
        AnimatedVisibility(
            visible = expandedPanel == ExpandedSourcePanel.FOLDER && onPickSafFolder != null,
            enter = expandVertically(tween(150)) + fadeIn(tween(130)),
            exit = shrinkVertically(tween(120)) + fadeOut(tween(100))
        ) {
            Surface(
                color = ForgeColors.SurfaceElevated,
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(1.dp, AccentGold.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ForgeActionPill(
                        text = stringResource(R.string.file_picker_folder_import),
                        icon = Icons.Rounded.Folder,
                        accentColor = AccentGold,
                        contentColor = AccentGold,
                        borderColor = AccentGold.copy(alpha = 0.6f),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            expandedPanel = ExpandedSourcePanel.NONE
                            onPickSource(AttachmentPickSource.FOLDER)
                        }
                    )
                    ForgeActionPill(
                        text = stringResource(R.string.file_picker_folder_open_saf),
                        icon = Icons.Rounded.FolderOpen,
                        accentColor = ForgeColors.AccentCyan,
                        contentColor = ForgeColors.AccentCyan,
                        borderColor = ForgeColors.AccentCyan.copy(alpha = 0.6f),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            expandedPanel = ExpandedSourcePanel.NONE
                            onPickSafFolder?.invoke()
                        }
                    )
                }
            }
        }

        // Network drive: Android cloud/SMB providers + configured SSH/SFTP profiles
        AnimatedVisibility(
            visible = expandedPanel == ExpandedSourcePanel.NETWORK,
            enter = expandVertically(tween(150)) + fadeIn(tween(130)),
            exit = shrinkVertically(tween(120)) + fadeOut(tween(100))
        ) {
            Surface(
                color = ForgeColors.SurfaceElevated,
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(1.dp, ForgeColors.AccentBlue.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ForgeActionPill(
                        text = stringResource(R.string.file_picker_network_cloud),
                        icon = Icons.Rounded.CloudQueue,
                        accentColor = ForgeColors.AccentBlue,
                        contentColor = ForgeColors.AccentBlue,
                        borderColor = ForgeColors.AccentBlue.copy(alpha = 0.65f),
                        onClick = {
                            expandedPanel = ExpandedSourcePanel.NONE
                            onPickSource(AttachmentPickSource.NETWORK_DRIVE)
                        }
                    )
                    enabledSsh.forEach { prof ->
                        ForgeActionPill(
                            text = prof.name,
                            icon = Icons.Rounded.Storage,
                            accentColor = ForgeColors.AccentEmerald,
                            contentColor = ForgeColors.AccentEmerald,
                            borderColor = ForgeColors.AccentEmerald.copy(alpha = 0.55f),
                            onClick = {
                                expandedPanel = ExpandedSourcePanel.NONE
                                onSelectSshProfile?.invoke(prof.id)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceActionTile(
    icon: ImageVector,
    label: String,
    accent: Color,
    active: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = if (active) accent.copy(alpha = 0.16f) else ForgeColors.SurfaceElevated,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(
            1.dp,
            if (active) accent.copy(alpha = 0.75f) else ForgeColors.BorderSubtle.copy(alpha = 0.85f)
        ),
        modifier = modifier
            .clip(ForgeRadius.ShapeS)
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = if (compact) 7.dp else 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(if (compact) 28.dp else 32.dp)
                    .background(accent.copy(alpha = 0.16f), ForgeRadius.ShapeS),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = accent,
                    modifier = Modifier.size(if (compact) 16.dp else 18.dp)
                )
            }
            Text(
                text = label,
                fontSize = if (compact) 10.5.sp else 11.sp,
                fontWeight = FontWeight.Medium,
                color = if (active) accent else ForgeColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * Compact Graphite sort + filter + quick-search bar used in both FilesScreen ExplorerPane and Chat's AiHomeAttachDialog.
 */
@Composable
fun FileSortFilterBar(
    state: FileListFilterState,
    onStateChange: (FileListFilterState) -> Unit,
    totalCount: Int,
    visibleCount: Int,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var searchExpanded by remember { mutableStateOf(false) }
    var filtersExpanded by remember { mutableStateOf(false) }
    val activeFilterCount = state.activeFilterCount()
    val showSearchRow = searchExpanded || state.query.isNotBlank()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            // Search toggle button
            ForgeIconButton(
                icon = Icons.Rounded.Search,
                contentDescription = stringResource(R.string.file_filter_search_hint),
                active = showSearchRow,
                activeColor = ForgeColors.AccentBlue,
                tint = if (showSearchRow) ForgeColors.AccentBlue else ForgeColors.TextSecondary,
                size = if (compact) 28.dp else 30.dp,
                iconSize = if (compact) 15.dp else 16.dp,
                onClick = {
                    if (showSearchRow && state.query.isNotBlank()) {
                        onStateChange(state.copy(query = ""))
                        searchExpanded = false
                    } else {
                        searchExpanded = !searchExpanded
                    }
                }
            )

            // Sort field selector dropdown
            Box {
                val sortLabel = sortFieldShortLabel(state.sortField)
                Surface(
                    color = if (state.sortField != FileSortField.NAME) {
                        ForgeColors.AccentBlue.copy(alpha = 0.14f)
                    } else {
                        ForgeColors.SurfaceElevated
                    },
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(
                        1.dp,
                        if (state.sortField != FileSortField.NAME) {
                            ForgeColors.AccentBlue.copy(alpha = 0.55f)
                        } else {
                            ForgeColors.BorderSubtle
                        }
                    ),
                    modifier = Modifier
                        .clip(ForgeRadius.ShapeS)
                        .clickable { sortMenuExpanded = true }
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = if (compact) 7.dp else 9.dp,
                            vertical = if (compact) 4.dp else 5.dp
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Sort,
                            contentDescription = null,
                            tint = if (state.sortField != FileSortField.NAME) ForgeColors.AccentBlue else ForgeColors.TextSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = sortLabel,
                            fontSize = if (compact) 11.sp else 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = ForgeColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                DropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { sortMenuExpanded = false }
                ) {
                    val sortOptions = listOf(
                        Triple(FileSortField.NAME, R.string.file_sort_name, Icons.Rounded.SortByAlpha),
                        Triple(FileSortField.MODIFIED_AT, R.string.file_sort_modified_full, Icons.Rounded.Schedule),
                        Triple(FileSortField.CREATED_AT, R.string.file_sort_created_full, Icons.Rounded.Event),
                        Triple(FileSortField.SIZE, R.string.file_sort_size, Icons.Rounded.DataUsage),
                        Triple(FileSortField.TYPE, R.string.file_sort_type, Icons.Rounded.Category)
                    )
                    sortOptions.forEach { (field, labelRes, icon) ->
                        val selected = state.sortField == field
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(labelRes),
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) ForgeColors.AccentBlue else ForgeColors.TextPrimary
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (selected) ForgeColors.AccentBlue else ForgeColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            trailingIcon = if (selected) {
                                {
                                    Icon(
                                        imageVector = if (state.ascending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                                        contentDescription = null,
                                        tint = ForgeColors.AccentBlue,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            onClick = {
                                sortMenuExpanded = false
                                onStateChange(state.withSortField(field))
                            }
                        )
                    }
                    HorizontalDivider(color = ForgeColors.BorderSubtle)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.file_sort_folders_first),
                                color = ForgeColors.TextPrimary
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Folder,
                                contentDescription = null,
                                tint = ForgeColors.AccentAmber,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = if (state.foldersFirst) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = ForgeColors.AccentEmerald,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else null,
                        onClick = {
                            sortMenuExpanded = false
                            onStateChange(state.copy(foldersFirst = !state.foldersFirst))
                        }
                    )
                }
            }

            // Direction toggle (ASC / DESC)
            ForgeIconButton(
                icon = if (state.ascending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                contentDescription = stringResource(R.string.file_sort_direction_desc),
                active = !state.ascending,
                activeColor = ForgeColors.AccentBlue,
                tint = if (!state.ascending) ForgeColors.AccentBlue else ForgeColors.TextSecondary,
                size = if (compact) 28.dp else 30.dp,
                iconSize = if (compact) 15.dp else 16.dp,
                onClick = { onStateChange(state.toggleDirection()) }
            )

            // Filter drawer toggle pill
            val filterActive = filtersExpanded || activeFilterCount > 0
            Surface(
                color = if (filterActive) ForgeColors.AccentEmerald.copy(alpha = 0.14f) else ForgeColors.SurfaceElevated,
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(
                    1.dp,
                    if (filterActive) ForgeColors.AccentEmerald.copy(alpha = 0.6f) else ForgeColors.BorderSubtle
                ),
                modifier = Modifier
                    .clip(ForgeRadius.ShapeS)
                    .clickable { filtersExpanded = !filtersExpanded }
            ) {
                Row(
                    modifier = Modifier.padding(
                        horizontal = if (compact) 7.dp else 9.dp,
                        vertical = if (compact) 4.dp else 5.dp
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FilterList,
                        contentDescription = null,
                        tint = if (filterActive) ForgeColors.AccentEmerald else ForgeColors.TextSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (activeFilterCount > 0) {
                            "${stringResource(R.string.file_filter_btn)} · $activeFilterCount"
                        } else {
                            stringResource(R.string.file_filter_btn)
                        },
                        fontSize = if (compact) 11.sp else 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (filterActive) ForgeColors.AccentEmerald else ForgeColors.TextPrimary,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (state.hasAnyFiltering()) {
                Text(
                    text = "$visibleCount/$totalCount",
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                ForgeIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.file_filter_reset),
                    tint = ForgeColors.TextSecondary,
                    size = if (compact) 26.dp else 28.dp,
                    iconSize = 14.dp,
                    onClick = {
                        onStateChange(state.clearFiltersOnly())
                        searchExpanded = false
                    }
                )
            }
        }

        // Quick name search box
        AnimatedVisibility(
            visible = showSearchRow,
            enter = expandVertically(tween(140)) + fadeIn(tween(120)),
            exit = shrinkVertically(tween(110)) + fadeOut(tween(90))
        ) {
            Surface(
                color = ForgeColors.SurfaceElevated,
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(1.dp, ForgeColors.AccentBlue.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = ForgeColors.AccentBlue,
                        modifier = Modifier.size(16.dp)
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (state.query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.file_filter_search_hint),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextTertiary,
                                maxLines = 1
                            )
                        }
                        BasicTextField(
                            value = state.query,
                            onValueChange = { onStateChange(state.copy(query = it)) },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontFamily = InterFont,
                                fontSize = ForgeType.Meta,
                                color = ForgeColors.TextPrimary
                            ),
                            cursorBrush = SolidColor(ForgeColors.AccentBlue),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (state.query.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.file_filter_reset),
                            tint = ForgeColors.TextSecondary,
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .clickable { onStateChange(state.copy(query = "")) }
                        )
                    }
                }
            }
        }

        // Expandable filter chips (Type + Date/Time + Size)
        AnimatedVisibility(
            visible = filtersExpanded,
            enter = expandVertically(tween(150)) + fadeIn(tween(130)),
            exit = shrinkVertically(tween(120)) + fadeOut(tween(100))
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                // Type filters
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    val typeOptions = listOf(
                        FileTypeFilter.ALL to R.string.file_filter_type_all,
                        FileTypeFilter.FOLDERS to R.string.file_filter_type_folders,
                        FileTypeFilter.DOCUMENTS to R.string.file_filter_type_docs,
                        FileTypeFilter.IMAGES to R.string.file_filter_type_images,
                        FileTypeFilter.VIDEO to R.string.file_filter_type_video,
                        FileTypeFilter.AUDIO to R.string.file_filter_type_audio,
                        FileTypeFilter.CODE to R.string.file_filter_type_code,
                        FileTypeFilter.ARCHIVES to R.string.file_filter_type_archives
                    )
                    typeOptions.forEach { (type, labelRes) ->
                        CompactFilterChip(
                            label = stringResource(labelRes),
                            selected = state.typeFilter == type,
                            accent = ForgeColors.AccentBlue,
                            onClick = { onStateChange(state.copy(typeFilter = type)) }
                        )
                    }
                }

                // Date & time filters
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    val dateOptions = listOf(
                        FileDateFilter.ALL to R.string.file_filter_date_all,
                        FileDateFilter.LAST_HOUR to R.string.file_filter_date_hour,
                        FileDateFilter.TODAY to R.string.file_filter_date_today,
                        FileDateFilter.LAST_7_DAYS to R.string.file_filter_date_7d,
                        FileDateFilter.LAST_30_DAYS to R.string.file_filter_date_30d
                    )
                    dateOptions.forEach { (dateFilter, labelRes) ->
                        CompactFilterChip(
                            label = stringResource(labelRes),
                            selected = state.dateFilter == dateFilter,
                            accent = ForgeColors.AccentCyan,
                            onClick = { onStateChange(state.copy(dateFilter = dateFilter)) }
                        )
                    }
                }

                // Size filters
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val sizeOptions = listOf(
                        FileSizeFilter.ALL to R.string.file_filter_size_all,
                        FileSizeFilter.UNDER_1MB to R.string.file_filter_size_small,
                        FileSizeFilter.FROM_1_TO_20MB to R.string.file_filter_size_medium,
                        FileSizeFilter.OVER_20MB to R.string.file_filter_size_large
                    )
                    sizeOptions.forEach { (sizeFilter, labelRes) ->
                        CompactFilterChip(
                            label = stringResource(labelRes),
                            selected = state.sizeFilter == sizeFilter,
                            accent = ForgeColors.AccentAmber,
                            onClick = { onStateChange(state.copy(sizeFilter = sizeFilter)) }
                        )
                    }
                    if (activeFilterCount > 0) {
                        CompactFilterChip(
                            label = stringResource(R.string.file_filter_reset),
                            selected = false,
                            accent = ForgeColors.DangerRed,
                            textColor = ForgeColors.DangerRed,
                            onClick = { onStateChange(state.clearFiltersOnly()) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactFilterChip(
    label: String,
    selected: Boolean,
    accent: Color,
    textColor: Color? = null,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) accent.copy(alpha = 0.2f) else ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(
            1.dp,
            if (selected) accent.copy(alpha = 0.75f) else ForgeColors.BorderSubtle.copy(alpha = 0.8f)
        ),
        modifier = Modifier
            .clip(ForgeRadius.ShapeS)
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            fontSize = ForgeType.Caption,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor ?: if (selected) accent else ForgeColors.TextSecondary,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun sortFieldShortLabel(field: FileSortField): String = when (field) {
    FileSortField.NAME -> stringResource(R.string.file_sort_name)
    FileSortField.MODIFIED_AT -> stringResource(R.string.file_sort_modified)
    FileSortField.CREATED_AT -> stringResource(R.string.file_sort_created)
    FileSortField.SIZE -> stringResource(R.string.file_sort_size)
    FileSortField.TYPE -> stringResource(R.string.file_sort_type)
}

/**
 * Formats compact secondary line under a file/folder row showing size + formatted date/time matching the active sort.
 */
@Composable
fun formatWorkspaceItemMetadata(
    item: WorkspaceFileItem,
    sortField: FileSortField
): String {
    val ts = FileBrowserFilterEngine.effectiveTimestamp(item, sortField)
    val tsText = remember(ts) { FileBrowserFilterEngine.formatTimestamp(ts) }
    val createdPrefix = if (sortField == FileSortField.CREATED_AT && tsText.isNotEmpty()) {
        stringResource(R.string.file_meta_created_prefix) + " "
    } else {
        ""
    }
    return buildString {
        if (!item.isDirectory) {
            append(formatByteCount(item.sizeBytes))
            if (tsText.isNotEmpty()) {
                append(" • ")
                append(createdPrefix)
                append(tsText)
            }
        } else if (tsText.isNotEmpty()) {
            append(createdPrefix)
            append(tsText)
        }
    }
}

/**
 * Graphite dialog opened from the '+' button in FilesScreen ExplorerPane to upload by category or create items.
 */
@Composable
fun FileAddSourceDialog(
    currentPathLabel: String,
    sshProfiles: List<SshProfileEntity>,
    onPickSource: (AttachmentPickSource) -> Unit,
    onSelectSshProfile: (String) -> Unit,
    onPickSafFolder: () -> Unit,
    onCreateNew: (isDir: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier
                .fillMaxWidth(0.93f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.file_picker_add_title),
                            fontSize = ForgeType.Title,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary
                        )
                        Text(
                            text = currentPathLabel,
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ForgeIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_cancel),
                        tint = ForgeColors.TextSecondary,
                        size = 30.dp,
                        iconSize = 16.dp,
                        onClick = onDismiss
                    )
                }

                AttachmentSourcePickerGrid(
                    onPickSource = { source ->
                        onDismiss()
                        onPickSource(source)
                    },
                    sshProfiles = sshProfiles,
                    onSelectSshProfile = { sshId ->
                        onDismiss()
                        onSelectSshProfile(sshId)
                    },
                    onPickSafFolder = {
                        onDismiss()
                        onPickSafFolder()
                    }
                )

                HorizontalDivider(color = ForgeColors.BorderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onCreateNew(false)
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.NoteAdd, null, tint = ForgeColors.AccentBlue, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.files_new_file), fontSize = ForgeType.Caption, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onCreateNew(true)
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.CreateNewFolder, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.files_new_folder), fontSize = ForgeType.Caption, maxLines = 1)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }
        }
    }
}
