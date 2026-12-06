package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.history.BranchMergeRequest
import com.forgemind.app.data.history.ContextTransferMode
import com.forgemind.app.data.history.InternalBranchVariant
import com.forgemind.app.data.model.DefaultChatTitles
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun BranchMergeDialog(vm: MainViewModel) {
    val sourceId by vm.mergeBranchDialogSessionId.collectAsState()
    val sid = sourceId ?: return
    val activeSessions by vm.activeSessions.collectAsState()
    val archivedSessions by vm.archivedSessions.collectAsState()
    val lineageGraph by vm.chatLineageGraph.collectAsState()
    val busy by vm.branchOperationBusy.collectAsState()
    val error by vm.branchOperationError.collectAsState()

    val allSessions = remember(activeSessions, archivedSessions) { activeSessions + archivedSessions }
    val sourceSession = remember(allSessions, sid) { allSessions.firstOrNull { it.id == sid } } ?: return
    val lineage = lineageGraph.lineageOf(sid)
    val parentSession = remember(allSessions, lineage?.parentSessionId) {
        lineage?.parentSessionId?.let { pid -> allSessions.firstOrNull { it.id == pid } }
    }
    val destinationCandidates = remember(activeSessions, sid, parentSession?.id) {
        val others = activeSessions.filter { it.id != sid }
        if (parentSession != null && others.none { it.id == parentSession.id }) listOf(parentSession) + others
        else others
    }

    var internalForks by remember(sid) { mutableStateOf<List<InternalBranchVariant>>(emptyList()) }
    LaunchedEffect(sid) {
        internalForks = vm.loadInternalForks(sid)
    }
    val nonActiveForks = remember(internalForks) { internalForks.filterNot { it.isActive } }

    var activeTab by remember(sid) {
        mutableIntStateOf(if (parentSession == null && nonActiveForks.isNotEmpty() && lineage?.childSessionIds.isNullOrEmpty()) 1 else 0)
    }
    var createNewChat by remember(sid) { mutableStateOf(destinationCandidates.isEmpty()) }
    var selectedTargetId by remember(sid, parentSession?.id) {
        mutableStateOf(parentSession?.id ?: destinationCandidates.firstOrNull()?.id)
    }
    var selectedForkId by remember(sid, nonActiveForks) {
        mutableStateOf(nonActiveForks.firstOrNull()?.childMessageId)
    }
    var mode by remember(sid) { mutableStateOf(ContextTransferMode.FULL_LOSSLESS) }
    var archiveSource by remember(sid) { mutableStateOf(false) }
    var note by remember(sid) { mutableStateOf("") }
    var targetDropdownOpen by remember { mutableStateOf(false) }

    val fallbackNewChatTitle = stringResource(R.string.floating_new_chat)
    fun displayTitle(s: ChatSessionEntity): String =
        if (DefaultChatTitles.isDefault(s.title, fallbackNewChatTitle)) fallbackNewChatTitle else s.title

    AlertDialog(
        onDismissRequest = { if (!busy) vm.closeMergeBranchDialog() },
        containerColor = ForgeColors.SurfaceCard,
        titleContentColor = ForgeColors.TextPrimary,
        textContentColor = ForgeColors.TextPrimary,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(FmIcons.Layers, contentDescription = null, tint = ForgeColors.AccentBlue, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.merge_dlg_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.merge_dlg_desc),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = activeTab == 0,
                        onClick = { activeTab = 0 },
                        label = { Text(stringResource(R.string.merge_dlg_tab_chats), fontSize = ForgeType.Caption) }
                    )
                    FilterChip(
                        selected = activeTab == 1,
                        onClick = { activeTab = 1 },
                        label = { Text(stringResource(R.string.merge_dlg_tab_internal), fontSize = ForgeType.Caption) }
                    )
                }

                if (activeTab == 0) {
                    Text(
                        text = stringResource(R.string.merge_dlg_target_label),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextSecondary
                    )
                    Box {
                        val selectedSession = destinationCandidates.firstOrNull { it.id == selectedTargetId }
                        val buttonText = when {
                            createNewChat -> stringResource(R.string.merge_dlg_target_new)
                            selectedSession != null && selectedSession.id == parentSession?.id ->
                                stringResource(R.string.merge_dlg_target_parent_fmt, displayTitle(selectedSession))
                            selectedSession != null -> displayTitle(selectedSession)
                            else -> stringResource(R.string.merge_dlg_target_new)
                        }
                        OutlinedButton(
                            onClick = { targetDropdownOpen = true },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(buttonText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Icon(FmIcons.ChevronDown, null, modifier = Modifier.size(16.dp))
                        }
                        DropdownMenu(expanded = targetDropdownOpen, onDismissRequest = { targetDropdownOpen = false }) {
                            parentSession?.let { parent ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.merge_dlg_target_parent_fmt, displayTitle(parent)), fontWeight = FontWeight.SemiBold) },
                                    onClick = {
                                        createNewChat = false
                                        selectedTargetId = parent.id
                                        targetDropdownOpen = false
                                    }
                                )
                            }
                            destinationCandidates.filter { it.id != parentSession?.id }.take(20).forEach { cand ->
                                DropdownMenuItem(
                                    text = { Text(displayTitle(cand), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = {
                                        createNewChat = false
                                        selectedTargetId = cand.id
                                        targetDropdownOpen = false
                                    }
                                )
                            }
                            HorizontalDivider(color = ForgeColors.Divider)
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.merge_dlg_target_new)) },
                                leadingIcon = { Icon(FmIcons.Add, null, modifier = Modifier.size(16.dp)) },
                                onClick = {
                                    createNewChat = true
                                    targetDropdownOpen = false
                                }
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ForgeRadius.ShapeS)
                            .clickable(enabled = !busy) { archiveSource = !archiveSource }
                            .padding(vertical = 2.dp)
                    ) {
                        Checkbox(checked = archiveSource, onCheckedChange = { archiveSource = it }, enabled = !busy)
                        Text(
                            text = stringResource(R.string.merge_dlg_archive_source),
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.TextPrimary
                        )
                    }
                } else {
                    if (nonActiveForks.isEmpty()) {
                        Text(
                            text = stringResource(R.string.merge_dlg_internal_empty),
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.TextSecondary
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            nonActiveForks.forEach { variant ->
                                val selected = variant.childMessageId == selectedForkId
                                Surface(
                                    color = if (selected) ForgeColors.AccentTint else ForgeColors.BgDeep,
                                    shape = ForgeRadius.ShapeS,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) ForgeColors.AccentBlue else ForgeColors.BorderSubtle
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(ForgeRadius.ShapeS)
                                        .clickable(enabled = !busy) { selectedForkId = variant.childMessageId }
                                ) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = "◀ ${variant.branchIndex}/${variant.totalCount} ▶",
                                                fontSize = ForgeType.Caption,
                                                fontWeight = FontWeight.SemiBold,
                                                color = ForgeColors.AccentBlue
                                            )
                                            Text(
                                                text = stringResource(R.string.merge_dlg_internal_turns_fmt, variant.turnCount),
                                                fontSize = ForgeType.Caption,
                                                color = ForgeColors.TextSecondary
                                            )
                                        }
                                        Text(
                                            text = variant.preview.ifBlank { variant.role },
                                            fontSize = ForgeType.Meta,
                                            color = ForgeColors.TextPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = ForgeColors.Divider)

                Text(
                    text = stringResource(R.string.merge_dlg_mode_label),
                    fontSize = ForgeType.Caption,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextSecondary
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModeChoiceRow(
                        selected = mode == ContextTransferMode.FULL_LOSSLESS,
                        enabled = !busy,
                        label = stringResource(R.string.merge_dlg_mode_full),
                        onClick = { mode = ContextTransferMode.FULL_LOSSLESS }
                    )
                    ModeChoiceRow(
                        selected = mode == ContextTransferMode.AI_SUMMARY,
                        enabled = !busy,
                        label = stringResource(R.string.merge_dlg_mode_summary),
                        onClick = { mode = ContextTransferMode.AI_SUMMARY }
                    )
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    enabled = !busy,
                    label = { Text(stringResource(R.string.merge_dlg_note_hint), fontSize = ForgeType.Caption) },
                    minLines = 1,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )

                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (!error.isNullOrBlank()) {
                    Text(error.orEmpty(), fontSize = ForgeType.Caption, color = ForgeColors.DangerRed)
                }
            }
        },
        confirmButton = {
            val canConfirm = !busy && when (activeTab) {
                0 -> createNewChat || !selectedTargetId.isNullOrBlank()
                else -> nonActiveForks.any { it.childMessageId == selectedForkId }
            }
            Button(
                enabled = canConfirm,
                onClick = {
                    if (activeTab == 0) {
                        vm.executeBranchMerge(
                            BranchMergeRequest(
                                sourceSessionId = sid,
                                targetSessionId = if (createNewChat) null else selectedTargetId,
                                createNewChat = createNewChat,
                                newChatTitle = "${displayTitle(sourceSession)} · merged",
                                mode = mode,
                                archiveSource = archiveSource,
                                note = note
                            )
                        )
                    } else {
                        val picked = nonActiveForks.firstOrNull { it.childMessageId == selectedForkId } ?: return@Button
                        vm.executeInternalBranchMerge(
                            sessionId = sid,
                            parentKey = picked.parentKey,
                            sourceChildMessageId = picked.childMessageId,
                            mode = mode,
                            note = note
                        )
                    }
                }
            ) {
                Text(stringResource(R.string.merge_dlg_action))
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = vm::closeMergeBranchDialog) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
fun ContinueProjectDialog(vm: MainViewModel) {
    val target by vm.continueProjectDialogState.collectAsState()
    val current = target ?: return
    val activeSessions by vm.activeSessions.collectAsState()
    val archivedSessions by vm.archivedSessions.collectAsState()
    val folders by vm.folders.collectAsState()
    val busy by vm.branchOperationBusy.collectAsState()
    val error by vm.branchOperationError.collectAsState()

    val allSessions = remember(activeSessions, archivedSessions) { activeSessions + archivedSessions }
    val folderCandidates = remember(allSessions, folders, current.folderId) {
        if (current.folderId == null) {
            listOfNotNull(allSessions.firstOrNull { it.id == current.sourceSessionId })
        } else {
            val ids = com.forgemind.app.data.db.FolderHierarchy.descendants(current.folderId, folders)
            allSessions.filter { it.folderId in ids }.ifEmpty {
                listOfNotNull(allSessions.firstOrNull { it.id == current.sourceSessionId })
            }
        }
    }

    var selectedSourceId by remember(current.sourceSessionId) { mutableStateOf(current.sourceSessionId) }
    val selectedSource = folderCandidates.firstOrNull { it.id == selectedSourceId } ?: folderCandidates.firstOrNull() ?: return
    var mode by remember(current.sourceSessionId) { mutableStateOf(ContextTransferMode.FULL_LOSSLESS) }
    var goalNote by remember(current.sourceSessionId) { mutableStateOf("") }
    var sourceDropdown by remember { mutableStateOf(false) }
    var hasProfile by remember(selectedSource.workspacePath) { mutableStateOf(false) }

    LaunchedEffect(selectedSource.workspacePath) {
        hasProfile = withContext(Dispatchers.IO) {
            vm.readWorkspaceProjectProfile(selectedSource.workspacePath).isNotBlank()
        }
    }

    val fallbackTitle = stringResource(R.string.floating_new_chat)
    fun displayTitle(s: ChatSessionEntity): String =
        if (DefaultChatTitles.isDefault(s.title, fallbackTitle)) fallbackTitle else s.title

    var title by remember(current.sourceSessionId, current.folderName) {
        val base = current.folderName?.takeIf { it.isNotBlank() } ?: displayTitle(selectedSource)
        mutableStateOf("$base · next")
    }

    AlertDialog(
        onDismissRequest = { if (!busy) vm.closeContinueProjectDialog() },
        containerColor = ForgeColors.SurfaceCard,
        titleContentColor = ForgeColors.TextPrimary,
        textContentColor = ForgeColors.TextPrimary,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(FmIcons.Forward, contentDescription = null, tint = ForgeColors.AccentEmerald, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.continue_dlg_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.continue_dlg_desc),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary
                )

                Text(
                    text = stringResource(R.string.continue_dlg_source_label),
                    fontSize = ForgeType.Caption,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextSecondary
                )
                Box {
                    OutlinedButton(
                        onClick = { if (folderCandidates.size > 1) sourceDropdown = true },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(displayTitle(selectedSource), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (folderCandidates.size > 1) Icon(FmIcons.ChevronDown, null, modifier = Modifier.size(16.dp))
                    }
                    DropdownMenu(expanded = sourceDropdown, onDismissRequest = { sourceDropdown = false }) {
                        folderCandidates.take(15).forEach { cand ->
                            DropdownMenuItem(
                                text = { Text(displayTitle(cand), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                onClick = {
                                    selectedSourceId = cand.id
                                    sourceDropdown = false
                                }
                            )
                        }
                    }
                }

                if (hasProfile) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ForgeRadius.ShapeS)
                            .background(ForgeColors.AccentEmerald.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(FmIcons.CheckCircle, null, tint = ForgeColors.AccentEmerald, modifier = Modifier.size(15.dp))
                        Text(
                            text = stringResource(R.string.continue_dlg_profile_found),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.AccentEmerald
                        )
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    enabled = !busy,
                    singleLine = true,
                    label = { Text(stringResource(R.string.drawer_title), fontSize = ForgeType.Caption) },
                    modifier = Modifier.fillMaxWidth()
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModeChoiceRow(
                        selected = mode == ContextTransferMode.FULL_LOSSLESS,
                        enabled = !busy,
                        label = stringResource(R.string.merge_dlg_mode_full),
                        onClick = { mode = ContextTransferMode.FULL_LOSSLESS }
                    )
                    ModeChoiceRow(
                        selected = mode == ContextTransferMode.AI_SUMMARY,
                        enabled = !busy,
                        label = stringResource(R.string.merge_dlg_mode_summary),
                        onClick = { mode = ContextTransferMode.AI_SUMMARY }
                    )
                }

                OutlinedTextField(
                    value = goalNote,
                    onValueChange = { goalNote = it },
                    enabled = !busy,
                    label = { Text(stringResource(R.string.continue_dlg_goal_hint), fontSize = ForgeType.Caption) },
                    minLines = 1,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )

                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (!error.isNullOrBlank()) {
                    Text(error.orEmpty(), fontSize = ForgeType.Caption, color = ForgeColors.DangerRed)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = {
                    vm.executeContinueProject(
                        sourceSessionId = selectedSource.id,
                        folderId = current.folderId,
                        folderName = current.folderName,
                        mode = mode,
                        newTitle = title,
                        note = goalNote
                    )
                }
            ) {
                Text(stringResource(R.string.continue_dlg_action))
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = vm::closeContinueProjectDialog) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun ModeChoiceRow(
    selected: Boolean,
    enabled: Boolean,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) ForgeColors.AccentTint else ForgeColors.BgDeep,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, if (selected) ForgeColors.AccentBlue else ForgeColors.BorderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeS)
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.size(18.dp))
            Text(label, fontSize = ForgeType.Caption, color = ForgeColors.TextPrimary)
        }
    }
}
