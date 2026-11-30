package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.FolderHierarchy
import com.forgemind.app.ui.theme.ForgeColors

internal fun chatFolderTint(hex: String): Color =
    if (hex.isEmpty()) ForgeColors.AccentBlue else runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(ForgeColors.AccentBlue)

@Composable
internal fun FolderEditorDialog(
    title: String,
    folders: List<ChatFolderEntity>,
    editing: ChatFolderEntity? = null,
    initialParentId: String? = null,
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
    val validParent = parentId == null || parents.any { it.id == parentId }
    AlertDialog(onDismissRequest = onDismiss, containerColor = ForgeColors.SurfaceCard,
        title = { Text(title) }, text = {
            Column(Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                OutlinedTextField(value = color, onValueChange = { color = it }, singleLine = true,
                    label = { Text(stringResource(R.string.folder_color)) }, isError = !FolderHierarchy.validColor(color.trim()), modifier = Modifier.fillMaxWidth())
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (hex in listOf("", "#60A5FA", "#34D399", "#FBBF24", "#F87171", "#A78BFA")) {
                        FilterChip(selected = color.equals(hex, ignoreCase = true), onClick = { color = hex },
                            label = { Text(if(hex.isEmpty()) stringResource(R.string.folder_default_color) else hex, color = chatFolderTint(hex)) })
                    }
                }
            }
        }, confirmButton = {
            TextButton(enabled = name.isNotBlank() && validParent && FolderHierarchy.validColor(color.trim()),
                onClick = { onSave(name.trim(), parentId, color.trim()) }) { Text(stringResource(R.string.action_save)) }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } })
}
