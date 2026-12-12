package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.data.db.*
import com.forgemind.app.data.memory.*
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType

private enum class MemoryTab { NOTES, PROPOSALS, SETTINGS }
private enum class MemoryScopeFilter { ALL, CHAT, GLOBAL, LEGACY }

@Composable
private fun localizedMemoryScope(scope: MemoryScope): String = when (scope) {
    MemoryScope.CHAT -> stringResource(R.string.memory_scope_chat)
    MemoryScope.ASSISTANT -> stringResource(R.string.memory_scope_assistant)
    MemoryScope.FOLDER -> stringResource(R.string.memory_scope_folder)
    MemoryScope.MODEL -> stringResource(R.string.memory_scope_model)
    MemoryScope.GLOBAL -> stringResource(R.string.memory_scope_global)
}

private fun scopeBadgeColor(scopeType: String, scopeKey: String): Color = when {
    scopeType == "CHAT" -> ForgeColors.AccentCyan
    scopeType == "GLOBAL" && scopeKey == MemoryPolicy.USER_PROFILE_KEY -> ForgeColors.AccentEmerald
    else -> ForgeColors.AccentAmber
}

private fun proposalActionColor(action: String): Color = when (action) {
    "create" -> ForgeColors.AccentEmerald
    "update" -> ForgeColors.AccentBlue
    else -> ForgeColors.DangerRed
}

private fun isProposalApplicable(proposal: MemoryProposalEntity, chatId: String): Boolean =
    (proposal.scopeType == "CHAT" && proposal.scopeKey == chatId) ||
        (proposal.scopeType == "GLOBAL" && proposal.scopeKey == MemoryPolicy.USER_PROFILE_KEY)

/**
 * Compact, actionable inline notification banner displayed in ChatScreen and EdgeMemoryPane
 * whenever the current chat has pending memory proposals awaiting owner review.
 */
@Composable
fun MemoryProposalNotificationBanner(
    proposals: List<MemoryProposalEntity>,
    currentChatId: String,
    busy: Boolean,
    onApprove: (MemoryProposalEntity) -> Unit,
    onReject: (MemoryProposalEntity) -> Unit,
    onOpenProposals: () -> Unit,
    modifier: Modifier = Modifier
) {
    val first = proposals.firstOrNull() ?: return
    val applicable = isProposalApplicable(first, currentChatId)
    val actionColor = proposalActionColor(first.action)
    val actionLabel = stringResource(
        when (first.action) {
            "create" -> R.string.memory_action_create
            "update" -> R.string.memory_action_update
            else -> R.string.memory_action_delete
        }
    )
    val scopeLabel = when {
        first.scopeType == "CHAT" -> stringResource(R.string.memory_scope_chat)
        first.scopeType == "GLOBAL" && first.scopeKey == MemoryPolicy.USER_PROFILE_KEY -> stringResource(R.string.memory_scope_global)
        else -> stringResource(R.string.memory_legacy_title)
    }
    val scopeColor = scopeBadgeColor(first.scopeType, first.scopeKey)

    Surface(
        color = ForgeColors.AccentAmber.copy(alpha = 0.09f),
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.42f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = FmIcons.Memory,
                    contentDescription = null,
                    tint = ForgeColors.AccentAmber,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.memory_banner_title_fmt, proposals.size),
                    fontSize = ForgeType.Caption,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.AccentAmber,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                MemoryPillBadge(text = actionLabel, tint = actionColor)
                MemoryPillBadge(text = scopeLabel, tint = scopeColor)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ForgeRadius.ShapeS)
                    .clickable(onClick = onOpenProposals),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = first.title.ifBlank { first.previousTitle },
                    fontSize = ForgeType.Meta,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val preview = if (first.action == "delete") first.previousContent else first.content
                if (preview.isNotBlank()) {
                    Text(
                        text = preview.replace(Regex("\\s+"), " ").trim(),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (applicable) {
                    Button(
                        enabled = !busy,
                        onClick = { onApprove(first) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ForgeColors.AccentEmerald,
                            contentColor = ForgeColors.contentOn(ForgeColors.AccentEmerald)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 32.dp)
                    ) {
                        Text(
                            stringResource(R.string.memory_approve),
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { onReject(first) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 32.dp)
                ) {
                    Text(
                        stringResource(R.string.memory_reject),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.DangerRed,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onOpenProposals,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.heightIn(min = 32.dp)
                ) {
                    Text(
                        text = if (proposals.size > 1) {
                            "${stringResource(R.string.memory_banner_review_all)} (${proposals.size})"
                        } else {
                            stringResource(R.string.memory_details_btn)
                        },
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentBlue,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun MemoryManagerDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val busy by vm.memoryBusy.collectAsState()
    val closeDialog = {
        vm.memoryFolderOverride.value = null
        vm.memoryInitialTab.value = null
        onDismiss()
    }
    DisposableEffect(Unit) {
        onDispose {
            vm.memoryFolderOverride.value = null
            vm.memoryInitialTab.value = null
        }
    }
    com.forgemind.app.ui.components.RestoreDialogDensity {
    Dialog(
        onDismissRequest = { if (!busy) closeDialog() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .imePadding()
                .widthIn(max = 600.dp)
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.90f),
            shape = MaterialTheme.shapes.large,
            color = ForgeColors.SurfaceCard,
            contentColor = ForgeColors.TextPrimary
        ) {
            MemoryManagerContent(
                vm = vm,
                embedded = false,
                onDismiss = closeDialog
            )
        }
    }
    }
}

/**
 * Unified 3-tab Memory Manager (`Notes` / `Proposals` / `Settings`).
 * Renders inside a scrollable Dialog (`embedded = false`) OR directly inline inside Settings (`embedded = true`).
 */
@Composable
fun MemoryManagerContent(
    vm: MainViewModel,
    embedded: Boolean = false,
    onDismiss: (() -> Unit)? = null
) {
    val context by vm.memoryContext.collectAsState()
    val folderOverride by vm.memoryFolderOverride.collectAsState()
    val requestedInitialTab by vm.memoryInitialTab.collectAsState()
    val allNotes by vm.memoryNotes.collectAsState()
    val allProposals by vm.memoryProposals.collectAsState()
    val settings by vm.agentSettings.collectAsState()
    val legacyNotes by vm.legacyMemoryNotes.collectAsState()
    val folders by vm.folders.collectAsState()
    val profiles by vm.assistantProfiles.collectAsState()
    val semanticMode by vm.memorySemanticMode.collectAsState()
    val semanticResults by vm.semanticVisibleMemory.collectAsState()
    val modelReady by vm.semanticModelReady.collectAsState()
    val semanticBusy by vm.semanticUiBusy.collectAsState()
    val semanticStatus by vm.semanticStatus.collectAsState()
    val busy by vm.memoryBusy.collectAsState()
    val error by vm.memoryError.collectAsState()
    val query by vm.memoryQuery.collectAsState()
    val limit by vm.memoryListLimit.collectAsState()

    LaunchedEffect(Unit) { vm.refreshLegacyMemory() }

    val current = context
    if (current == null) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.chat_menu_memory), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.memory_no_active_chat), color = ForgeColors.TextSecondary)
            onDismiss?.let { close ->
                TextButton(onClick = close) { Text(stringResource(R.string.action_close)) }
            }
        }
        return
    }

    LaunchedEffect(current, query, semanticMode) {
        if (semanticMode) vm.resetSemanticQuery()
    }

    val reviewNotes = remember(legacyNotes, folderOverride) {
        legacyNotes.filter {
            folderOverride == null ||
                (it.scopeKey == folderOverride && it.scopeType in setOf("FOLDER", "LEGACY_FOLDER"))
        }
    }
    val visibleNotesAll = remember(semanticMode, semanticResults, allNotes, current) {
        if (semanticMode) semanticResults.map { it.first }.filter(current::allows)
        else allNotes.filter(current::allows)
    }
    val proposals = remember(allProposals, current.chatId) {
        allProposals.filter { it.sourceSessionId == current.chatId }
    }

    var activeTab by remember(current.chatId, requestedInitialTab) {
        val init = when (requestedInitialTab) {
            1 -> MemoryTab.PROPOSALS
            2 -> MemoryTab.SETTINGS
            0 -> MemoryTab.NOTES
            else -> if (proposals.isNotEmpty()) MemoryTab.PROPOSALS else MemoryTab.NOTES
        }
        mutableStateOf(init)
    }
    LaunchedEffect(requestedInitialTab) {
        when (requestedInitialTab) {
            0 -> activeTab = MemoryTab.NOTES
            1 -> activeTab = MemoryTab.PROPOSALS
            2 -> activeTab = MemoryTab.SETTINGS
        }
        if (requestedInitialTab != null) vm.memoryInitialTab.value = null
    }

    var scopeFilter by remember(current.chatId, folderOverride) {
        mutableStateOf(
            if (folderOverride != null && reviewNotes.isNotEmpty()) MemoryScopeFilter.LEGACY
            else MemoryScopeFilter.ALL
        )
    }
    var searchSettings by remember { mutableStateOf(false) }
    var editing by remember(current.chatId) { mutableStateOf<MemoryNoteEntity?>(null) }
    var creating by remember(current.chatId) { mutableStateOf(false) }
    var reviewing by remember(current.chatId) { mutableStateOf<MemoryProposalEntity?>(null) }
    var legacyAssignment by remember(current.chatId) { mutableStateOf<Pair<MemoryNoteEntity, Boolean>?>(null) }
    var legacyDeleting by remember(current.chatId) { mutableStateOf<MemoryNoteEntity?>(null) }

    val filteredNotes = remember(visibleNotesAll, scopeFilter) {
        when (scopeFilter) {
            MemoryScopeFilter.ALL -> visibleNotesAll
            MemoryScopeFilter.CHAT -> visibleNotesAll.filter { it.scopeType == "CHAT" }
            MemoryScopeFilter.GLOBAL -> visibleNotesAll.filter { it.scopeType == "GLOBAL" }
            MemoryScopeFilter.LEGACY -> emptyList()
        }
    }

    val labelThisChat = stringResource(R.string.memory_scope_chat)
    val labelDeleted = stringResource(R.string.memory_scope_deleted)
    val labelAllChats = stringResource(R.string.memory_scope_global)
    val labelLegacy = stringResource(R.string.memory_legacy_title)
    val labelAssistantFmt = stringResource(R.string.memory_scope_assistant_fmt)
    val labelFolderFmt = stringResource(R.string.memory_scope_folder_fmt)
    val labelModelFmt = stringResource(R.string.memory_scope_model_fmt)
    fun label(type: String, key: String): String = when (type) {
        "CHAT" -> labelThisChat
        "ASSISTANT" -> String.format(labelAssistantFmt, profiles.firstOrNull { it.id == key }?.name ?: labelDeleted)
        "FOLDER" -> String.format(labelFolderFmt, folders.firstOrNull { it.id == key }?.name ?: key)
        "MODEL" -> String.format(labelModelFmt, runCatching { kotlinx.serialization.json.Json.decodeFromString<List<String>>(key).joinToString(" / ") }.getOrDefault(key))
        "GLOBAL" -> if (key == MemoryPolicy.USER_PROFILE_KEY) labelAllChats else labelLegacy
        else -> "$type · $key"
    }

    val containerMod = if (embedded) Modifier.fillMaxWidth() else Modifier.fillMaxSize().padding(14.dp)

    Column(modifier = containerMod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Header (compact when embedded inside Settings, full with Close when in Dialog)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                if (!embedded) {
                    Text(
                        text = stringResource(R.string.chat_menu_memory),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                folderOverride?.let { fid ->
                    Text(
                        text = stringResource(R.string.memory_folder_review_fmt, folders.firstOrNull { it.id == fid }?.name ?: fid),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentBlue,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    enabled = !busy,
                    onClick = { vm.memoryError.value = null; creating = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(FmIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.memory_add_note), fontSize = ForgeType.Caption)
                }
                onDismiss?.let { close ->
                    IconButton(onClick = close, enabled = !busy, modifier = Modifier.size(34.dp)) {
                        Icon(FmIcons.Close, contentDescription = stringResource(R.string.action_close), tint = ForgeColors.TextSecondary)
                    }
                }
            }
        }

        // 3 clear tabs: Notes / Proposals (with amber count) / Settings
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = activeTab == MemoryTab.NOTES,
                onClick = { activeTab = MemoryTab.NOTES },
                label = { Text(stringResource(R.string.memory_tab_notes_fmt, visibleNotesAll.size), fontSize = ForgeType.Caption) }
            )
            FilterChip(
                selected = activeTab == MemoryTab.PROPOSALS,
                onClick = { activeTab = MemoryTab.PROPOSALS },
                leadingIcon = if (proposals.isNotEmpty()) {
                    { Icon(FmIcons.Memory, contentDescription = null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(14.dp)) }
                } else null,
                label = {
                    Text(
                        text = stringResource(R.string.memory_tab_proposals_fmt, proposals.size),
                        fontSize = ForgeType.Caption,
                        color = if (proposals.isNotEmpty() && activeTab != MemoryTab.PROPOSALS) ForgeColors.AccentAmber else Color.Unspecified
                    )
                }
            )
            FilterChip(
                selected = activeTab == MemoryTab.SETTINGS,
                onClick = { activeTab = MemoryTab.SETTINGS },
                label = { Text(stringResource(R.string.memory_tab_settings), fontSize = ForgeType.Caption) }
            )
        }

        error?.let {
            Surface(
                color = ForgeColors.DangerRed.copy(alpha = 0.12f),
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(1.dp, ForgeColors.DangerRed.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(it, color = ForgeColors.DangerRed, fontSize = ForgeType.Caption, modifier = Modifier.padding(8.dp))
            }
        }

        // Content area (LazyColumn in Dialog; normal Column when embedded inside scrollable Settings)
        @Composable
        fun renderTabBody() {
            when (activeTab) {
                MemoryTab.NOTES -> {
                    if (folderOverride != null) {
                        Surface(
                            color = ForgeColors.AccentBlue.copy(alpha = 0.10f),
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(1.dp, ForgeColors.AccentBlue.copy(alpha = 0.3f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.memory_folder_shared_context_hint),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    // Scope filter chips
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = scopeFilter == MemoryScopeFilter.ALL,
                            onClick = { scopeFilter = MemoryScopeFilter.ALL },
                            label = { Text(stringResource(R.string.memory_filter_all), fontSize = ForgeType.Caption) }
                        )
                        FilterChip(
                            selected = scopeFilter == MemoryScopeFilter.CHAT,
                            onClick = { scopeFilter = MemoryScopeFilter.CHAT },
                            label = { Text(stringResource(R.string.memory_filter_chat), fontSize = ForgeType.Caption) }
                        )
                        FilterChip(
                            selected = scopeFilter == MemoryScopeFilter.GLOBAL,
                            onClick = { scopeFilter = MemoryScopeFilter.GLOBAL },
                            label = { Text(stringResource(R.string.memory_filter_profile), fontSize = ForgeType.Caption) }
                        )
                        if (reviewNotes.isNotEmpty()) {
                            FilterChip(
                                selected = scopeFilter == MemoryScopeFilter.LEGACY,
                                onClick = { scopeFilter = MemoryScopeFilter.LEGACY },
                                label = { Text(stringResource(R.string.memory_filter_legacy_fmt, reviewNotes.size), fontSize = ForgeType.Caption) }
                            )
                        }
                    }

                    if (scopeFilter == MemoryScopeFilter.LEGACY) {
                        Text(stringResource(R.string.memory_legacy_explanation), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        reviewNotes.forEach { legacy ->
                            Surface(
                                color = ForgeColors.SurfaceElevated,
                                shape = ForgeRadius.ShapeM,
                                border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    MemoryPillBadge(text = label(legacy.scopeType, legacy.scopeKey), tint = ForgeColors.AccentAmber)
                                    Text(legacy.title, fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                                    Text(legacy.content, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                        OutlinedButton(onClick = { legacyAssignment = legacy to false }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                                            Text(stringResource(R.string.memory_assign_chat), fontSize = ForgeType.Caption)
                                        }
                                        OutlinedButton(onClick = { legacyAssignment = legacy to true }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                                            Text(stringResource(R.string.memory_assign_profile), fontSize = ForgeType.Caption)
                                        }
                                        TextButton(onClick = { legacyDeleting = legacy }, enabled = !busy) {
                                            Text(stringResource(R.string.action_delete), fontSize = ForgeType.Caption, color = ForgeColors.DangerRed)
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        // Compact search + mode chips
                        OutlinedTextField(
                            value = query,
                            onValueChange = { vm.memoryQuery.value = it; vm.memoryListLimit.value = 50 },
                            placeholder = { Text(stringResource(R.string.memory_search_label), fontSize = ForgeType.Meta) },
                            leadingIcon = { Icon(FmIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            trailingIcon = if (query.isNotEmpty()) {
                                {
                                    IconButton(onClick = { vm.memoryQuery.value = "" }, modifier = Modifier.size(28.dp)) {
                                        Icon(FmIcons.Close, contentDescription = stringResource(R.string.action_clear), modifier = Modifier.size(16.dp))
                                    }
                                }
                            } else null,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(
                                selected = !semanticMode,
                                onClick = { vm.memorySemanticMode.value = false },
                                label = { Text(stringResource(R.string.memory_mode_keyword), fontSize = ForgeType.Caption) }
                            )
                            FilterChip(
                                selected = semanticMode,
                                onClick = { vm.memorySemanticMode.value = true },
                                label = { Text(stringResource(R.string.memory_mode_semantic), fontSize = ForgeType.Caption) }
                            )
                            if (semanticMode) {
                                Spacer(Modifier.weight(1f))
                                if (!modelReady) {
                                    TextButton(onClick = { searchSettings = true }) {
                                        Text(stringResource(R.string.semantic_dlg_download), fontSize = ForgeType.Caption)
                                    }
                                } else {
                                    Button(
                                        onClick = vm::searchMemoryByMeaning,
                                        enabled = query.isNotBlank() && !semanticBusy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text(stringResource(R.string.memory_find_btn), fontSize = ForgeType.Caption)
                                    }
                                    if (semanticBusy) {
                                        TextButton(onClick = vm::cancelSemanticSearch) {
                                            Text(stringResource(R.string.memory_stop_search), fontSize = ForgeType.Caption)
                                        }
                                    }
                                }
                            }
                        }
                        if (semanticMode && semanticStatus.isNotBlank()) {
                            Text(semanticStatus, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        }

                        if (filteredNotes.isEmpty()) {
                            Surface(
                                color = ForgeColors.SurfaceElevated,
                                shape = ForgeRadius.ShapeM,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.memory_empty),
                                    fontSize = ForgeType.Meta,
                                    color = ForgeColors.TextSecondary,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        } else {
                            filteredNotes.forEach { note ->
                                val badgeColor = scopeBadgeColor(note.scopeType, note.scopeKey)
                                Surface(
                                    color = ForgeColors.SurfaceElevated,
                                    shape = ForgeRadius.ShapeM,
                                    border = BorderStroke(1.dp, if (note.enabled) ForgeColors.BorderSubtle else ForgeColors.Divider),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            MemoryPillBadge(text = label(note.scopeType, note.scopeKey), tint = badgeColor)
                                            if (semanticMode) {
                                                semanticResults.firstOrNull { it.first.id == note.id }?.let {
                                                    Text(
                                                        text = stringResource(R.string.memory_similarity_fmt, it.second),
                                                        fontSize = ForgeType.Caption,
                                                        color = ForgeColors.AccentCyan
                                                    )
                                                }
                                            }
                                            Spacer(Modifier.weight(1f))
                                            Switch(
                                                checked = note.enabled,
                                                onCheckedChange = { vm.memoryAction({ vm.memoryRepository.toggle(current, note) }) },
                                                enabled = !busy
                                            )
                                        }
                                        Text(
                                            text = note.title,
                                            fontSize = ForgeType.Body,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (note.enabled) ForgeColors.TextPrimary else ForgeColors.TextSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = note.content.take(240) + if (note.content.length > 240) "…" else "",
                                            fontSize = ForgeType.Caption,
                                            color = ForgeColors.TextSecondary,
                                            maxLines = 4,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            TextButton(
                                                onClick = { vm.memoryError.value = null; editing = note },
                                                enabled = !busy,
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                                modifier = Modifier.height(30.dp)
                                            ) {
                                                Text(stringResource(R.string.memory_open_edit), fontSize = ForgeType.Caption)
                                            }
                                        }
                                    }
                                }
                            }
                            if (!semanticMode && visibleNotesAll.size == limit) {
                                TextButton(onClick = { vm.memoryListLimit.value += 50 }) {
                                    Text(stringResource(R.string.memory_show_more))
                                }
                            }
                        }
                    }
                }

                MemoryTab.PROPOSALS -> {
                    if (proposals.isEmpty()) {
                        Surface(
                            color = ForgeColors.SurfaceElevated,
                            shape = ForgeRadius.ShapeM,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.memory_proposals_empty),
                                fontSize = ForgeType.Meta,
                                color = ForgeColors.TextSecondary,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    } else {
                        val applicableCount = proposals.count { isProposalApplicable(it, current.chatId) }
                        var confirmRejectAll by remember { mutableStateOf(false) }
                        if (confirmRejectAll) {
                            AlertDialog(
                                onDismissRequest = { confirmRejectAll = false },
                                containerColor = ForgeColors.SurfaceCard,
                                title = { Text(stringResource(R.string.memory_reject_all)) },
                                text = { Text("${stringResource(R.string.memory_reject_all)} (${proposals.size})?") },
                                confirmButton = {
                                    TextButton(onClick = {
                                        confirmRejectAll = false
                                        vm.rejectAllMemoryProposals(proposals)
                                    }) { Text(stringResource(R.string.memory_reject_all), color = ForgeColors.DangerRed) }
                                },
                                dismissButton = {
                                    TextButton(onClick = { confirmRejectAll = false }) { Text(stringResource(R.string.action_cancel)) }
                                }
                            )
                        }
                        if (proposals.size > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (applicableCount > 0) {
                                    Button(
                                        enabled = !busy,
                                        onClick = { vm.approveAllApplicableMemoryProposals(proposals) },
                                        colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentEmerald, contentColor = ForgeColors.contentOn(ForgeColors.AccentEmerald)),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.weight(1f).heightIn(min = 34.dp)
                                    ) {
                                        Text(
                                            stringResource(R.string.memory_approve_all_fmt, applicableCount),
                                            fontSize = ForgeType.Caption,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                OutlinedButton(
                                    enabled = !busy,
                                    onClick = { confirmRejectAll = true },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 34.dp)
                                ) {
                                    Text(
                                        stringResource(R.string.memory_reject_all),
                                        fontSize = ForgeType.Caption,
                                        color = ForgeColors.DangerRed,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        proposals.forEach { proposal ->
                            val applicable = isProposalApplicable(proposal, current.chatId)
                            val actionColor = proposalActionColor(proposal.action)
                            val scopeColor = scopeBadgeColor(proposal.scopeType, proposal.scopeKey)
                            val actionLabel = stringResource(
                                when (proposal.action) {
                                    "create" -> R.string.memory_action_create
                                    "update" -> R.string.memory_action_update
                                    else -> R.string.memory_action_delete
                                }
                            )
                            Surface(
                                color = ForgeColors.SurfaceElevated,
                                shape = ForgeRadius.ShapeM,
                                border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.42f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        MemoryPillBadge(text = actionLabel, tint = actionColor)
                                        MemoryPillBadge(text = label(proposal.scopeType, proposal.scopeKey), tint = scopeColor)
                                    }
                                    if (!applicable) {
                                        Text(
                                            text = stringResource(R.string.memory_legacy_proposal_explanation),
                                            fontSize = ForgeType.Caption,
                                            color = ForgeColors.AccentAmber
                                        )
                                    }
                                    Text(
                                        text = proposal.title.ifBlank { proposal.previousTitle },
                                        fontSize = ForgeType.Body,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ForgeColors.TextPrimary
                                    )
                                    if (proposal.action == "update" && proposal.previousContent.isNotBlank()) {
                                        Text(
                                            text = "${stringResource(R.string.memory_proposal_before_fmt, proposal.previousTitle)}: ${proposal.previousContent.take(120)}",
                                            fontSize = ForgeType.Caption,
                                            color = ForgeColors.TextTertiary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    val bodyText = if (proposal.action == "delete") proposal.previousContent else proposal.content
                                    if (bodyText.isNotBlank()) {
                                        Text(
                                            text = bodyText.take(260) + if (bodyText.length > 260) "…" else "",
                                            fontSize = ForgeType.Caption,
                                            color = ForgeColors.TextSecondary,
                                            maxLines = 4,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (applicable) {
                                            Button(
                                                enabled = !busy,
                                                onClick = { vm.approveMemoryProposal(proposal) },
                                                colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentEmerald, contentColor = ForgeColors.contentOn(ForgeColors.AccentEmerald)),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                                modifier = Modifier.height(32.dp)
                                            ) {
                                                Text(stringResource(R.string.memory_approve), fontSize = ForgeType.Caption)
                                            }
                                        }
                                        OutlinedButton(
                                            enabled = !busy,
                                            onClick = { vm.rejectMemoryProposal(proposal) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.height(32.dp)
                                        ) {
                                            Text(stringResource(R.string.memory_reject), fontSize = ForgeType.Caption, color = ForgeColors.DangerRed)
                                        }
                                        Spacer(Modifier.weight(1f))
                                        TextButton(
                                            enabled = !busy,
                                            onClick = { vm.memoryError.value = null; reviewing = proposal },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(32.dp)
                                        ) {
                                            Text(stringResource(R.string.memory_details_btn), fontSize = ForgeType.Caption)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                MemoryTab.SETTINGS -> {
                    Surface(
                        color = ForgeColors.SurfaceElevated,
                        shape = ForgeRadius.ShapeM,
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(stringResource(R.string.memory_enable_toggle), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold)
                                    Text(stringResource(R.string.memory_enable_desc), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                                }
                                Switch(settings.memoryEnabled, { vm.saveAgentSettings(settings.copy(memoryEnabled = it)) })
                            }
                            Text(stringResource(R.string.memory_budget_fmt, settings.memoryBudgetTokens), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                            Slider(
                                value = settings.memoryBudgetTokens.coerceIn(256, 8192).toFloat(),
                                onValueChange = { vm.saveAgentSettings(settings.copy(memoryBudgetTokens = (it.toInt() / 256 * 256).coerceIn(256, 8192))) },
                                valueRange = 256f..8192f,
                                steps = 30
                            )
                            HorizontalDivider(color = ForgeColors.Divider)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(stringResource(R.string.memory_recall_enabled), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold)
                                    Text(stringResource(R.string.memory_recall_desc), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                                }
                                Switch(
                                    checked = settings.historyRecallEnabled,
                                    onCheckedChange = { vm.saveAgentSettings(settings.copy(historyRecallEnabled = it)) },
                                    enabled = settings.memoryEnabled
                                )
                            }
                            if (settings.historyRecallEnabled) {
                                Text(stringResource(R.string.memory_recall_budget, settings.historyRecallBudgetTokens), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                                Slider(
                                    value = settings.historyRecallBudgetTokens.coerceIn(256, 4096).toFloat(),
                                    onValueChange = { vm.saveAgentSettings(settings.copy(historyRecallBudgetTokens = (it.toInt() / 256 * 256).coerceIn(256, 4096))) },
                                    valueRange = 256f..4096f,
                                    steps = 14,
                                    enabled = settings.memoryEnabled
                                )
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = vm::openKnowledge,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.knowledge_title), fontSize = ForgeType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = { searchSettings = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.memory_search_btn), fontSize = ForgeType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    Surface(
                        color = ForgeColors.SurfaceElevated,
                        shape = ForgeRadius.ShapeM,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("• " + stringResource(R.string.memory_settings_legend_chat), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                            Text("• " + stringResource(R.string.memory_settings_legend_profile), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        }
                    }
                }
            }
        }

        if (embedded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                renderTabBody()
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "memory-body-${activeTab.name}-${scopeFilter.name}") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        renderTabBody()
                    }
                }
            }
        }
    }

    // Secondary dialogs (Semantic model, Legacy confirm, Create/Edit note, Full Proposal diff)
    legacyDeleting?.let { note ->
        AlertDialog(
            onDismissRequest = { legacyDeleting = null },
            containerColor = ForgeColors.SurfaceCard,
            title = { Text(stringResource(R.string.memory_delete_confirm_title)) },
            text = { Text(stringResource(R.string.memory_legacy_delete_confirm) + "\n\n" + note.title) },
            confirmButton = {
                TextButton(
                    onClick = { vm.deleteLegacyMemory(note); legacyDeleting = null },
                    enabled = !busy
                ) { Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed) }
            },
            dismissButton = { OutlinedButton(onClick = { legacyDeleting = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
    legacyAssignment?.let { (note, profile) ->
        AlertDialog(
            onDismissRequest = { legacyAssignment = null },
            containerColor = ForgeColors.SurfaceCard,
            title = { Text(stringResource(if (profile) R.string.memory_assign_profile else R.string.memory_assign_chat)) },
            text = { Text(stringResource(if (profile) R.string.memory_profile_confirm else R.string.memory_chat_confirm) + "\n\n" + note.title) },
            confirmButton = {
                Button(
                    onClick = { vm.assignLegacyMemory(note, current.chatId, profile); legacyAssignment = null },
                    enabled = !busy
                ) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = { OutlinedButton(onClick = { legacyAssignment = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
    if (searchSettings) SemanticModelDialog(vm) { searchSettings = false }

    if (creating || editing != null) {
        val original = editing
        var scope by remember(original, current, folderOverride) {
            mutableStateOf(original?.scopeType?.let(MemoryScope::valueOf) ?: MemoryScope.CHAT)
        }
        var title by remember(original) { mutableStateOf(original?.title.orEmpty()) }
        var content by remember(original) { mutableStateOf(original?.content.orEmpty()) }
        var deleting by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) { creating = false; editing = null } },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(if (original == null) R.string.memory_new_note_title else R.string.memory_edit_note_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    error?.let { Text(it, color = ForgeColors.DangerRed, fontSize = ForgeType.Caption) }
                    if (original == null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(MemoryScope.CHAT, MemoryScope.GLOBAL).forEach { value ->
                                FilterChip(
                                    selected = scope == value,
                                    onClick = { scope = value },
                                    label = { Text(localizedMemoryScope(value), fontSize = ForgeType.Caption) }
                                )
                            }
                        }
                    } else {
                        MemoryPillBadge(text = label(original.scopeType, original.scopeKey), tint = scopeBadgeColor(original.scopeType, original.scopeKey))
                    }
                    if (scope == MemoryScope.GLOBAL) Text(stringResource(R.string.memory_scope_hint_global), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.memory_title_counter_fmt, title.length)) }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(content, { content = it }, label = { Text(stringResource(R.string.memory_content_counter_fmt, content.length)) }, minLines = 4, modifier = Modifier.fillMaxWidth())
                    if (original != null) {
                        TextButton(onClick = { deleting = true }, enabled = !busy) {
                            Text(stringResource(R.string.memory_delete_note_btn), color = ForgeColors.DangerRed)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && title.isNotBlank() && title.length <= 120 && content.isNotBlank() && content.length <= 8000,
                    onClick = { vm.memoryAction({ vm.memoryRepository.save(current, scope, title, content, original) }, { creating = false; editing = null }) }
                ) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { creating = false; editing = null }, enabled = !busy) { Text(stringResource(R.string.action_cancel)) }
            }
        )
        if (deleting && original != null) {
            AlertDialog(
                onDismissRequest = { deleting = false },
                containerColor = ForgeColors.SurfaceCard,
                titleContentColor = ForgeColors.TextPrimary,
                textContentColor = ForgeColors.TextPrimary,
                title = { Text(stringResource(R.string.memory_delete_confirm_title)) },
                text = { Text(label(original.scopeType, original.scopeKey) + "\n" + original.title) },
                confirmButton = {
                    TextButton(
                        onClick = { vm.memoryAction({ vm.memoryRepository.delete(current, original) }, { deleting = false; editing = null }) },
                        enabled = !busy
                    ) { Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed) }
                },
                dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.action_cancel)) } }
            )
        }
    }

    reviewing?.let { proposal ->
        val applicable = isProposalApplicable(proposal, current.chatId)
        AlertDialog(
            onDismissRequest = { if (!busy) reviewing = null },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.memory_proposal_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    error?.let { Text(it, color = ForgeColors.DangerRed, fontSize = ForgeType.Caption) }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MemoryPillBadge(text = label(proposal.scopeType, proposal.scopeKey), tint = scopeBadgeColor(proposal.scopeType, proposal.scopeKey))
                    }
                    if (!applicable) Text(stringResource(R.string.memory_legacy_proposal_explanation), fontSize = ForgeType.Caption, color = ForgeColors.AccentAmber)
                    Text(
                        stringResource(
                            when (proposal.action) {
                                "create" -> R.string.memory_proposal_create
                                "update" -> R.string.memory_proposal_update
                                else -> R.string.memory_proposal_delete
                            }
                        ),
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (proposal.action != "create") {
                        Text(stringResource(R.string.memory_proposal_before_fmt, proposal.previousTitle), fontWeight = FontWeight.SemiBold, fontSize = ForgeType.Caption)
                        Text(proposal.previousContent, fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
                    }
                    if (proposal.action != "delete") {
                        Text(stringResource(R.string.memory_proposal_proposed_fmt, proposal.title), fontWeight = FontWeight.SemiBold, fontSize = ForgeType.Caption)
                        Text(proposal.content, fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
                    }
                    TextButton(onClick = { reviewing = null }, enabled = !busy) { Text(stringResource(R.string.memory_decide_later)) }
                }
            },
            confirmButton = {
                Button(
                    onClick = { vm.approveMemoryProposal(proposal) { reviewing = null } },
                    enabled = !busy && applicable,
                    colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentEmerald, contentColor = ForgeColors.contentOn(ForgeColors.AccentEmerald))
                ) { Text(stringResource(R.string.memory_approve)) }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { vm.rejectMemoryProposal(proposal) { reviewing = null } },
                    enabled = !busy
                ) { Text(stringResource(R.string.memory_reject), color = ForgeColors.DangerRed) }
            }
        )
    }
}

@Composable
private fun MemoryPillBadge(text: String, tint: Color) {
    Surface(
        color = tint.copy(alpha = 0.16f),
        shape = ForgeRadius.ShapeXS
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
