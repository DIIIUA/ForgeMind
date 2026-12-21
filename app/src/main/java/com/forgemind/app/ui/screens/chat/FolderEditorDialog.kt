package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.FolderHierarchy
import com.forgemind.app.data.model.ChatArchiveSettings
import com.forgemind.app.data.model.FolderArchiveMode
import com.forgemind.app.data.model.FolderArchiveOverride
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeType

internal fun chatFolderTint(hex: String): Color =
    if (hex.isEmpty()) ForgeColors.AccentBlue else runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(ForgeColors.AccentBlue)

@Composable
internal fun FolderEditorDialog(
    title: String,
    folders: List<ChatFolderEntity>,
    editing: ChatFolderEntity? = null,
    initialParentId: String? = null,
    archiveSettings: ChatArchiveSettings? = null,
    onSaveArchiveOverride: ((FolderArchiveOverride?) -> Unit)? = null,
    onDismiss: () -> Unit,
    onSave: (String, String?, String) -> Unit
) {
    val parents = remember(folders, editing) { FolderHierarchy.availableParents(editing, folders) }
    var name by remember(editing?.id) { mutableStateOf(editing?.name.orEmpty()) }
    var color by remember(editing?.id) { mutableStateOf(editing?.colorHex.orEmpty()) }
    var parentId by remember(editing?.id, initialParentId) {
        mutableStateOf((editing?.parentId ?: initialParentId)?.takeIf { id -> parents.any { it.id == id } })
    }
    var parentMenu by remember { mutableStateOf(false) }

    val existingOverride = remember(editing?.id, archiveSettings) {
        editing?.id?.let { archiveSettings?.folderOverrides?.get(it) }
    }
    val effectivePolicy = remember(editing?.id, archiveSettings) {
        editing?.id?.let { archiveSettings?.effectiveFolderPolicy(it) }
    }
    var archiveMode by remember(editing?.id, existingOverride) {
        mutableStateOf(existingOverride?.mode ?: FolderArchiveMode.INHERIT_FOLDERS_DEFAULT)
    }
    var archiveDaysText by remember(editing?.id, existingOverride) {
        mutableStateOf((existingOverride?.archiveAfterDays ?: 0).toString())
    }
    var keepActiveText by remember(editing?.id, existingOverride) {
        val initial = existingOverride?.keepActiveCount
            ?: if (existingOverride?.mode == FolderArchiveMode.FOLDER_DATABASE) ChatArchiveSettings.DEFAULT_DATABASE_KEEP_ACTIVE else 0
        mutableStateOf(initial.toString())
    }
    var showArchiveInline by remember(editing?.id, effectivePolicy) {
        mutableStateOf(effectivePolicy?.showArchiveInline ?: archiveSettings?.folderShowArchiveInlineDefault ?: true)
    }
    var sharedContextEnabled by remember(editing?.id, effectivePolicy) {
        mutableStateOf(effectivePolicy?.sharedContextEnabled ?: archiveSettings?.folderSharedContextDefault ?: true)
    }
    var includeSubfolders by remember(editing?.id, effectivePolicy) {
        mutableStateOf(effectivePolicy?.includeSubfolders ?: archiveSettings?.folderIncludeSubfoldersDefault ?: false)
    }
    var inlineTouched by remember(editing?.id) { mutableStateOf(existingOverride?.showArchiveInline != null) }
    var sharedTouched by remember(editing?.id) { mutableStateOf(existingOverride?.sharedContextEnabled != null) }
    var subTouched by remember(editing?.id) { mutableStateOf(existingOverride?.includeSubfolders != null) }

    val validParent = parentId == null || parents.any { it.id == parentId }
    AlertDialog(onDismissRequest = onDismiss, containerColor = ForgeColors.SurfaceCard,
        title = { Text(title) }, text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.drawer_new_folder_hint)) }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.folder_depth_hint), style = MaterialTheme.typography.bodySmall)
                Box {
                    OutlinedButton(onClick = { parentMenu = true }) {
                        val path = parentId?.let { FolderHierarchy.path(it, folders) }
                        Text(stringResource(R.string.folder_parent_fmt, path?.ifBlank { stringResource(R.string.folder_parent_unavailable) }
                            ?: stringResource(R.string.folder_root)))
                    }
                    DropdownMenu(expanded = parentMenu, onDismissRequest = { parentMenu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.folder_root)) }, onClick = { parentId = null; parentMenu = false })
                        for (folder in parents) DropdownMenuItem(text = { Text(FolderHierarchy.path(folder.id, folders)) },
                            onClick = { parentId = folder.id; parentMenu = false })
                    }
                }
                com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.folder_color)) {
                    OutlinedTextField(value = color, onValueChange = { color = it }, singleLine = true,
                        label = { Text(stringResource(R.string.folder_color)) }, isError = !FolderHierarchy.validColor(color.trim()), modifier = Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (hex in listOf("", "#60A5FA", "#34D399", "#FBBF24", "#F87171", "#A78BFA")) {
                            FilterChip(selected = color.equals(hex, ignoreCase = true), onClick = { color = hex },
                                label = { Text(if(hex.isEmpty()) stringResource(R.string.folder_default_color) else hex, color = chatFolderTint(hex)) })
                        }
                    }
                }

                if (editing != null && archiveSettings != null && onSaveArchiveOverride != null) {
                    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.folder_archive_section_title)) {
                        HorizontalDivider(color = ForgeColors.BorderSubtle, modifier = Modifier.padding(vertical = 4.dp))
                        Text(
                            text = stringResource(R.string.folder_archive_section_title),
                            fontSize = ForgeType.Meta,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary
                        )
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val modes = listOf(
                                FolderArchiveMode.INHERIT_FOLDERS_DEFAULT to R.string.folder_archive_mode_inherit,
                                FolderArchiveMode.FOLDER_DATABASE to R.string.folder_archive_mode_database,
                                FolderArchiveMode.CUSTOM to R.string.folder_archive_mode_custom,
                                FolderArchiveMode.NEVER to R.string.folder_archive_mode_never
                            )
                            for ((mode, labelRes) in modes) {
                                FilterChip(
                                    selected = archiveMode == mode,
                                    onClick = {
                                        archiveMode = mode
                                        if (mode == FolderArchiveMode.FOLDER_DATABASE && (keepActiveText.toIntOrNull() ?: 0) <= 0) {
                                            keepActiveText = ChatArchiveSettings.DEFAULT_DATABASE_KEEP_ACTIVE.toString()
                                        }
                                    },
                                    label = { Text(stringResource(labelRes), fontSize = ForgeType.Caption) }
                                )
                            }
                        }
                        if (archiveMode == FolderArchiveMode.FOLDER_DATABASE) {
                            Text(
                                text = stringResource(R.string.folder_archive_mode_database_hint),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.AccentCyan
                            )
                        }
                        if (archiveMode == FolderArchiveMode.CUSTOM || archiveMode == FolderArchiveMode.FOLDER_DATABASE) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedTextField(
                                    value = archiveDaysText,
                                    onValueChange = { s -> archiveDaysText = s.filter(Char::isDigit).take(4) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    label = { Text(stringResource(R.string.folder_archive_days_label), fontSize = ForgeType.Caption) },
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = keepActiveText,
                                    onValueChange = { s -> keepActiveText = s.filter(Char::isDigit).take(3) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    label = { Text(stringResource(R.string.folder_archive_keep_active_label), fontSize = ForgeType.Caption) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        FolderToggleRow(
                            title = stringResource(R.string.folder_shared_context_toggle),
                            subtitle = stringResource(R.string.folder_shared_context_sub),
                            checked = sharedContextEnabled,
                            onCheckedChange = { sharedContextEnabled = it; sharedTouched = true }
                        )
                        FolderToggleRow(
                            title = stringResource(R.string.folder_show_archive_inline_toggle),
                            subtitle = null,
                            checked = showArchiveInline,
                            onCheckedChange = { showArchiveInline = it; inlineTouched = true }
                        )
                        FolderToggleRow(
                            title = stringResource(R.string.folder_include_subfolders_toggle),
                            subtitle = null,
                            checked = includeSubfolders,
                            onCheckedChange = { includeSubfolders = it; subTouched = true }
                        )
                    }

                }
            }
        }, confirmButton = {
            TextButton(enabled = name.isNotBlank() && validParent && FolderHierarchy.validColor(color.trim()),
                onClick = {
                    if (editing != null && onSaveArchiveOverride != null) {
                        val days = archiveDaysText.toIntOrNull()?.coerceIn(0, 3650) ?: 0
                        val keep = keepActiveText.toIntOrNull()?.coerceIn(0, 500) ?: 0
                        val override = FolderArchiveOverride(
                            mode = archiveMode,
                            archiveAfterDays = if (archiveMode == FolderArchiveMode.CUSTOM || archiveMode == FolderArchiveMode.FOLDER_DATABASE) days else 0,
                            keepActiveCount = if (archiveMode == FolderArchiveMode.CUSTOM || archiveMode == FolderArchiveMode.FOLDER_DATABASE) keep else 0,
                            showArchiveInline = if (inlineTouched) showArchiveInline else null,
                            sharedContextEnabled = if (sharedTouched) sharedContextEnabled else null,
                            includeSubfolders = if (subTouched) includeSubfolders else null
                        )
                        onSaveArchiveOverride(override)
                    }
                    onSave(name.trim(), parentId, color.trim())
                }) { Text(stringResource(R.string.action_save)) }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun FolderToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = ForgeType.Caption, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

