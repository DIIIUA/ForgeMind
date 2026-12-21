package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.FolderHierarchy
import com.forgemind.app.data.history.ChatLineageGraph
import com.forgemind.app.data.history.ChatRelationKind
import com.forgemind.app.data.history.ChatSessionLineage
import com.forgemind.app.data.model.ChatArchiveSettings
import com.forgemind.app.data.model.ChatSearchHit
import com.forgemind.app.data.model.DefaultChatTitles
import com.forgemind.app.data.model.FolderArchiveOverride
import com.forgemind.app.ui.MainViewModel
import kotlinx.coroutines.flow.Flow
import com.forgemind.app.ui.components.ForgeActionPill
import com.forgemind.app.ui.components.ForgeIconButton
import com.forgemind.app.ui.components.SparkCreateButton
import com.forgemind.app.ui.components.sparkAccentColor
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType

private enum class DrawerTab { ALL, FOLDERS, BRANCHES, ARCHIVE }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatDrawerPanel(
    activeSessions: List<ChatSessionEntity>,
    archivedSessionsFlow: Flow<List<ChatSessionEntity>>,
    archivedTotalCount: Int,
    archivedCountsByFolder: Map<String, Int>,
    chatArchiveSettings: ChatArchiveSettings,
    observeArchivedInFolder: (folderId: String, limit: Int) -> Flow<List<ChatSessionEntity>>,
    onSaveFolderArchiveOverride: (String, FolderArchiveOverride?) -> Unit,
    folders: List<ChatFolderEntity>,
    lineageGraph: ChatLineageGraph,
    runningAgentSessionIds: Set<String>,
    pendingApprovalSessionIds: Set<String>,
    archiveUndo: MainViewModel.ArchivedSessionUndo?,
    searchResults: List<ChatSessionEntity>,
    searchHits: Map<String, ChatSearchHit>,
    searchBusy: Boolean,
    currentSessionId: String?,
    onSearchQuery: (String) -> Unit,
    onNewChat: (String?) -> Unit,
    onNewSpark: () -> Unit,
    onSelectSession: (String) -> Unit,
    onCreateFolder: (String, String?, String) -> Unit,
    onUpdateFolder: (String, String, String?, String) -> Unit,
    onDeleteFolder: (String, Boolean) -> Unit,
    onOpenFolderMemory: (String) -> Unit,
    onContinueProjectFolder: (String) -> Unit,
    onContinueProjectSession: (String) -> Unit,
    onMergeBranchSession: (String) -> Unit,
    onUndoArchive: () -> Unit,
    onDismissArchiveUndo: () -> Unit,
    onCountFolderMemoryNotes: suspend (String) -> Int,
    onAssignFolder: (String, String?) -> Unit,
    onTogglePin: (String, Boolean) -> Unit,
    onToggleArchive: (String, Boolean) -> Unit,
    onDeleteSession: (String) -> Unit,
    onEditInstruction: (ChatSessionEntity) -> Unit,
    onBatchDelete: (Set<String>) -> Unit,
    onBatchArchive: (Set<String>, Boolean) -> Unit,
    onBatchAssignFolder: (Set<String>, String?) -> Unit,
    onBatchExportZip: (Set<String>) -> Unit,
    onBatchExportDeviceFolder: (Set<String>) -> Unit,
    onExportMarkdown: () -> Unit,
    onExportZip: () -> Unit,
    onImportZip: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var activeTab by remember { mutableStateOf(DrawerTab.ALL) }
    var treeMode by remember { mutableStateOf(true) }
    var collapsedParents by remember { mutableStateOf<Set<String>>(emptySet()) }
    var collapsedFolders by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedFolderArchives by remember { mutableStateOf<Set<String>>(emptySet()) }
    var folderArchiveLimits by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var folderActiveLimits by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderInitialParentId by remember { mutableStateOf<String?>(null) }
    var renameFolderTarget by remember { mutableStateOf<ChatFolderEntity?>(null) }
    var deleteFolderTarget by remember { mutableStateOf<ChatFolderEntity?>(null) }
    var deleteFolderMemoryCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(deleteFolderTarget?.id) {
        val target = deleteFolderTarget
        deleteFolderMemoryCount = if (target != null) {
            runCatching { onCountFolderMemoryNotes(target.id) }.getOrDefault(0)
        } else 0
    }

    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchFolderDialog by remember { mutableStateOf(false) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var deleteSessionTarget by remember { mutableStateOf<ChatSessionEntity?>(null) }

    // Lazy Archive tab collection: stays completely unsubscribed until the user opens the Archive tab.
    val archivedSessions by if (activeTab == DrawerTab.ARCHIVE) {
        archivedSessionsFlow.collectAsState(initial = emptyList())
    } else {
        remember { mutableStateOf(emptyList()) }
    }

    // Lazy per-folder inline archive collections: only queried for folders whose archive spoiler is expanded.
    val folderArchivedRows = remember { mutableStateMapOf<String, List<ChatSessionEntity>>() }
    val activeExpandedArchiveFolders = remember(activeTab, expandedFolderArchives, collapsedFolders) {
        if (activeTab != DrawerTab.FOLDERS) emptyList()
        else expandedFolderArchives.filter { it !in collapsedFolders }.sorted()
    }
    activeExpandedArchiveFolders.forEach { fid ->
        val lim = folderArchiveLimits[fid] ?: 15
        key(fid, lim) {
            val rows by remember(fid, lim) { observeArchivedInFolder(fid, lim) }.collectAsState(initial = emptyList())
            LaunchedEffect(fid, rows) {
                folderArchivedRows[fid] = rows
            }
        }
    }

    val allSessions = remember(activeSessions, archivedSessions) { activeSessions + archivedSessions }
    val sessionsById = remember(allSessions) { allSessions.associateBy { it.id } }
    val foldersById = remember(folders) { folders.associateBy { it.id } }
    val orderedFolders = remember(folders) { FolderHierarchy.ordered(folders) }

    val branchedActiveSessions = remember(activeSessions, lineageGraph) {
        activeSessions.filter { lineageGraph.hasBranchActivity(it.id) }
    }

    val selectableList = remember(query, activeTab, searchResults, activeSessions, archivedSessions, branchedActiveSessions) {
        when {
            query.isNotBlank() -> searchResults
            activeTab == DrawerTab.ARCHIVE -> archivedSessions
            activeTab == DrawerTab.BRANCHES -> branchedActiveSessions
            else -> activeSessions
        }
    }

    fun exitMultiSelect() {
        multiSelectMode = false
        selectedIds = emptySet()
    }

    fun clearQueryOnTabSwitch() {
        if (query.isNotEmpty()) {
            query = ""
            onSearchQuery("")
        }
        if (selectedIds.isNotEmpty()) {
            selectedIds = emptySet()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .padding(12.dp)
    ) {
        // Header row
        if (multiSelectMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { exitMultiSelect() }) {
                        Icon(FmIcons.Close, stringResource(R.string.action_cancel), tint = ForgeColors.TextSecondary)
                    }
                    Text(
                        text = stringResource(R.string.drawer_selected_count_fmt, selectedIds.size),
                        fontSize = ForgeType.Title,
                        fontWeight = FontWeight.Bold,
                        color = ForgeColors.AccentBlue
                    )
                }
                IconButton(
                    onClick = {
                        val allIds = selectableList.map { it.id }.toSet()
                        selectedIds = if (selectedIds.containsAll(allIds) && allIds.isNotEmpty()) emptySet() else allIds
                    }
                ) {
                    Icon(FmIcons.SelectAll, stringResource(R.string.drawer_select_all), tint = ForgeColors.AccentBlue)
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.drawer_title), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = ForgeColors.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (activeTab == DrawerTab.ALL || activeTab == DrawerTab.BRANCHES) {
                        Surface(
                            color = if (treeMode) ForgeColors.AccentTint else ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeS,
                            modifier = Modifier
                                .clip(ForgeRadius.ShapeS)
                                .clickable { treeMode = !treeMode }
                        ) {
                            Text(
                                text = stringResource(if (treeMode) R.string.drawer_view_tree else R.string.drawer_view_feed),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.Medium,
                                color = if (treeMode) ForgeColors.AccentBlue else ForgeColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                    }
                    ForgeIconButton(
                        icon = FmIcons.Checklist,
                        contentDescription = stringResource(R.string.drawer_multiselect_btn),
                        onClick = { multiSelectMode = true },
                        size = 34.dp,
                        iconSize = 17.dp
                    )
                    ForgeIconButton(
                        icon = FmIcons.FolderNew,
                        contentDescription = stringResource(R.string.drawer_new_folder),
                        onClick = {
                            newFolderInitialParentId = null
                            showNewFolderDialog = true
                        },
                        size = 34.dp,
                        iconSize = 17.dp
                    )
                    ForgeIconButton(
                        icon = FmIcons.Add,
                        contentDescription = stringResource(R.string.floating_new_chat),
                        onClick = { onNewChat(null) },
                        active = true,
                        activeColor = ForgeColors.AccentBlue,
                        tint = ForgeColors.AccentBlue,
                        size = 34.dp,
                        iconSize = 18.dp
                    )
                }
            }
        }

        if(!multiSelectMode) SparkCreateButton(onClick=onNewSpark)

        Spacer(Modifier.height(10.dp))

        // Search input
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                onSearchQuery(it)
            },
            placeholder = { Text(stringResource(R.string.drawer_search_chats), fontSize = ForgeType.Meta) },
            leadingIcon = { Icon(FmIcons.Search, null, modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            query = ""
                            onSearchQuery("")
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(FmIcons.Close, contentDescription = stringResource(R.string.action_clear), modifier = Modifier.size(16.dp))
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        // 4 structured tabs: All / Folders / Branches / Archive
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = activeTab == DrawerTab.ALL && query.isBlank(),
                onClick = {
                    clearQueryOnTabSwitch()
                    activeTab = DrawerTab.ALL
                },
                label = { Text(stringResource(R.string.drawer_tab_all, activeSessions.size), fontSize = ForgeType.Caption) }
            )
            FilterChip(
                selected = activeTab == DrawerTab.FOLDERS && query.isBlank(),
                onClick = {
                    clearQueryOnTabSwitch()
                    activeTab = DrawerTab.FOLDERS
                },
                leadingIcon = { Icon(FmIcons.Files, null, modifier = Modifier.size(14.dp)) },
                label = { Text(stringResource(R.string.drawer_tab_folders, folders.size), fontSize = ForgeType.Caption) }
            )
            FilterChip(
                selected = activeTab == DrawerTab.BRANCHES && query.isBlank(),
                onClick = {
                    clearQueryOnTabSwitch()
                    activeTab = DrawerTab.BRANCHES
                },
                leadingIcon = { Icon(FmIcons.Layers, null, modifier = Modifier.size(14.dp)) },
                label = { Text(stringResource(R.string.drawer_tab_branches, branchedActiveSessions.size), fontSize = ForgeType.Caption) }
            )
            FilterChip(
                selected = activeTab == DrawerTab.ARCHIVE && query.isBlank(),
                onClick = {
                    clearQueryOnTabSwitch()
                    activeTab = DrawerTab.ARCHIVE
                },
                leadingIcon = { Icon(FmIcons.Archive, null, modifier = Modifier.size(14.dp)) },
                label = { Text(stringResource(R.string.drawer_tab_archive, archivedTotalCount), fontSize = ForgeType.Caption) }
            )
        }

        // One-step archive undo bar
        archiveUndo?.let { undo ->
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                color = ForgeColors.AccentAmber.copy(alpha = 0.14f),
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.drawer_archive_undo_fmt, undo.title.take(22)),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onUndoArchive,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(stringResource(R.string.drawer_archive_undo_btn), fontSize = ForgeType.Caption, fontWeight = FontWeight.Bold, color = ForgeColors.AccentAmber)
                    }
                    IconButton(onClick = onDismissArchiveUndo, modifier = Modifier.size(26.dp)) {
                        Icon(FmIcons.Close, contentDescription = stringResource(R.string.action_close), tint = ForgeColors.TextSecondary, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        HorizontalDivider(color = ForgeColors.BorderSubtle, modifier = Modifier.padding(vertical = 8.dp))

        if (query.isNotBlank()) {
            Text(
                text = if (searchBusy) stringResource(R.string.chat_drawer_searching)
                else stringResource(R.string.chat_drawer_found_fmt, searchResults.size),
                color = ForgeColors.TextSecondary,
                fontSize = ForgeType.Caption,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }

        // Main hierarchical list
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            fun LazyListScope.emitSessionRow(
                s: ChatSessionEntity,
                indentDepth: Int = 0,
                showFolderChip: Boolean = true,
                keyPrefix: String = "row",
                parentDisplayName: String? = null
            ) {
                val lineage = lineageGraph.lineageOf(s.id)
                val kids = lineage?.childSessionIds.orEmpty().mapNotNull { sessionsById[it] }
                val hasKids = kids.isNotEmpty()
                val collapsed = s.id in collapsedParents
                val checked = s.id in selectedIds
                val folder = s.folderId?.let { foldersById[it] }

                item(key = "$keyPrefix:${s.id}") {
                    DrawerSessionCard(
                        session = s,
                        folder = if (showFolderChip) folder else null,
                        lineage = lineage,
                        parentDisplayName = parentDisplayName,
                        indentDepth = indentDepth,
                        hasChildren = hasKids && treeMode,
                        childrenCount = kids.size,
                        childrenExpanded = !collapsed,
                        onToggleChildren = {
                            collapsedParents = if (collapsed) collapsedParents - s.id else collapsedParents + s.id
                        },
                        isSelected = s.id == currentSessionId,
                        isRunning = s.id in runningAgentSessionIds,
                        needsApproval = s.id in pendingApprovalSessionIds,
                        multiSelectMode = multiSelectMode,
                        isChecked = checked,
                        folders = orderedFolders,
                        onClick = {
                            if (multiSelectMode) {
                                selectedIds = if (checked) selectedIds - s.id else selectedIds + s.id
                            } else {
                                onSelectSession(s.id)
                            }
                        },
                        onLongPress = {
                            if (!multiSelectMode) multiSelectMode = true
                            selectedIds = selectedIds + s.id
                        },
                        onTogglePin = { onTogglePin(s.id, !s.isPinned) },
                        onToggleArchive = { onToggleArchive(s.id, !s.isArchived) },
                        onAssignFolder = { fid -> onAssignFolder(s.id, fid) },
                        onEditInstruction = { onEditInstruction(s) },
                        onContinueSession = { onContinueProjectSession(s.id) },
                        onMergeBranch = { onMergeBranchSession(s.id) },
                        onDelete = { deleteSessionTarget = s }
                    )
                    if (query.isNotBlank()) {
                        searchHits[s.id]?.let { hit ->
                            CompositionLocalProvider(LocalChatSearchQuery provides query.trim()) {
                                Text(
                                    highlightChatText(AnnotatedString(hit.excerpt)),
                                    maxLines = 3,
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextSecondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectSession(s.id) }
                                        .padding(horizontal = 14.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }

            fun LazyListScope.emitTreeGroup(
                sessions: List<ChatSessionEntity>,
                showFolderChip: Boolean,
                keyPrefix: String
            ) {
                val visibleSet = sessions.map { it.id }.toSet()
                val emitted = mutableSetOf<String>()
                fun walk(parent: ChatSessionEntity, depth: Int) {
                    if (!emitted.add(parent.id)) return
                    val parentLineage = lineageGraph.lineageOf(parent.id)
                    val parentTitle = parentLineage?.parentSessionId?.let { pid -> sessionsById[pid]?.title }
                        ?: parentLineage?.parentTitleFallback?.takeIf { it.isNotBlank() }
                    emitSessionRow(
                        s = parent,
                        indentDepth = depth,
                        showFolderChip = showFolderChip,
                        keyPrefix = keyPrefix,
                        parentDisplayName = if (depth == 0) parentTitle else null
                    )
                    if (treeMode && parent.id !in collapsedParents && depth < 2) {
                        val kids = parentLineage?.childSessionIds.orEmpty()
                            .mapNotNull { sessionsById[it] }
                            .filter { it.id in visibleSet && it.id !in emitted }
                        kids.forEach { child -> walk(child, depth + 1) }
                    }
                }
                if (treeMode) {
                    // Emit roots first (those whose parent is not in this visible bucket), then any remaining
                    val roots = sessions.filter { s ->
                        val pid = lineageGraph.lineageOf(s.id)?.parentSessionId
                        pid == null || pid !in visibleSet
                    }
                    roots.forEach { walk(it, 0) }
                    sessions.filter { it.id !in emitted }.forEach { walk(it, 0) }
                } else {
                    sessions.forEach { s ->
                        val lin = lineageGraph.lineageOf(s.id)
                        val pTitle = lin?.parentSessionId?.let { pid -> sessionsById[pid]?.title }
                            ?: lin?.parentTitleFallback?.takeIf { it.isNotBlank() }
                        emitSessionRow(s, indentDepth = 0, showFolderChip = showFolderChip, keyPrefix = keyPrefix, parentDisplayName = pTitle)
                    }
                }
            }

            when {
                query.isNotBlank() -> {
                    searchResults.forEach { s ->
                        val lin = lineageGraph.lineageOf(s.id)
                        val pTitle = lin?.parentSessionId?.let { pid -> sessionsById[pid]?.title }
                            ?: lin?.parentTitleFallback?.takeIf { it.isNotBlank() }
                        emitSessionRow(s, indentDepth = 0, showFolderChip = true, keyPrefix = "search", parentDisplayName = pTitle)
                    }
                }

                activeTab == DrawerTab.ALL -> {
                    val pinned = activeSessions.filter { it.isPinned }
                    val regular = activeSessions.filterNot { it.isPinned }
                    if (pinned.isNotEmpty()) {
                        item(key = "hdr-pinned") {
                            DrawerSectionHeader(stringResource(R.string.drawer_section_pinned), pinned.size, ForgeColors.AccentAmber)
                        }
                        emitTreeGroup(pinned, showFolderChip = true, keyPrefix = "pin")
                    }
                    if (regular.isNotEmpty()) {
                        if (pinned.isNotEmpty()) {
                            item(key = "hdr-recent") {
                                DrawerSectionHeader(stringResource(R.string.drawer_section_recent), regular.size, ForgeColors.TextSecondary)
                            }
                        }
                        emitTreeGroup(regular, showFolderChip = true, keyPrefix = "all")
                    }
                }

                activeTab == DrawerTab.FOLDERS -> {
                    if (orderedFolders.isEmpty()) {
                        item(key = "empty-folders") {
                            Text(
                                text = stringResource(R.string.drawer_empty_folders),
                                fontSize = ForgeType.Meta,
                                color = ForgeColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 14.dp)
                            )
                        }
                    } else {
                        orderedFolders.forEach { folder ->
                            val depth = folderDepth(folder, foldersById)
                            // Hide nested folder if any ancestor is collapsed
                            val ancestorCollapsed = hasCollapsedAncestor(folder, foldersById, collapsedFolders)
                            if (!ancestorCollapsed) {
                                val descIds = FolderHierarchy.descendants(folder.id, orderedFolders)
                                val totalInSubtree = activeSessions.count { it.folderId in descIds }
                                val directChats = activeSessions.filter { it.folderId == folder.id }
                                val folderArchivedCount = archivedCountsByFolder[folder.id] ?: 0
                                val folderPolicy = chatArchiveSettings.effectiveFolderPolicy(folder.id)
                                val isCollapsed = folder.id in collapsedFolders
                                val tint = chatFolderTint(folder.colorHex)

                                item(key = "folder:${folder.id}") {
                                    FolderTreeHeaderRow(
                                        folder = folder,
                                        depth = depth,
                                        tint = tint,
                                        chatCount = totalInSubtree,
                                        archivedCount = folderArchivedCount,
                                        expanded = !isCollapsed,
                                        onToggle = {
                                            collapsedFolders = if (isCollapsed) collapsedFolders - folder.id else collapsedFolders + folder.id
                                        },
                                        onContinueProject = { onContinueProjectFolder(folder.id) },
                                        onNewChatInFolder = {
                                            collapsedFolders = collapsedFolders - folder.id
                                            onNewChat(folder.id)
                                        },
                                        onOpenMemory = { onOpenFolderMemory(folder.id) },
                                        onEdit = { renameFolderTarget = folder },
                                        onDelete = { deleteFolderTarget = folder }
                                    )
                                }
                                if (!isCollapsed) {
                                    if (directChats.isNotEmpty()) {
                                        val activeLim = folderActiveLimits[folder.id] ?: 20
                                        val visibleDirect = if (directChats.size > activeLim) directChats.take(activeLim) else directChats
                                        emitTreeGroup(visibleDirect, showFolderChip = false, keyPrefix = "fld-${folder.id}")
                                        val hiddenActive = directChats.size - visibleDirect.size
                                        if (hiddenActive > 0) {
                                            item(key = "fld-more-act:${folder.id}") {
                                                TextButton(
                                                    onClick = { folderActiveLimits = folderActiveLimits + (folder.id to (activeLim + 20)) },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                                    modifier = Modifier.padding(start = ((depth + 1) * 14).dp)
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.drawer_show_more_fmt, hiddenActive),
                                                        fontSize = ForgeType.Caption,
                                                        color = ForgeColors.AccentBlue
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (folderPolicy.showArchiveInline && folderArchivedCount > 0) {
                                        val archExpanded = folder.id in expandedFolderArchives
                                        item(key = "fld-arch-hdr:${folder.id}") {
                                            FolderInlineArchiveSpoilerRow(
                                                depth = depth + 1,
                                                archivedCount = folderArchivedCount,
                                                expanded = archExpanded,
                                                onToggle = {
                                                    expandedFolderArchives = if (archExpanded) {
                                                        expandedFolderArchives - folder.id
                                                    } else {
                                                        expandedFolderArchives + folder.id
                                                    }
                                                }
                                            )
                                        }
                                        if (archExpanded) {
                                            val loadedArchived = folderArchivedRows[folder.id].orEmpty()
                                            loadedArchived.forEach { archChat ->
                                                val lin = lineageGraph.lineageOf(archChat.id)
                                                val pTitle = lin?.parentSessionId?.let { pid -> sessionsById[pid]?.title }
                                                    ?: lin?.parentTitleFallback?.takeIf { it.isNotBlank() }
                                                emitSessionRow(
                                                    s = archChat,
                                                    indentDepth = (depth + 1).coerceAtMost(3),
                                                    showFolderChip = false,
                                                    keyPrefix = "fld-arch-${folder.id}",
                                                    parentDisplayName = pTitle
                                                )
                                            }
                                            val archLim = folderArchiveLimits[folder.id] ?: 15
                                            val moreArchived = (folderArchivedCount - loadedArchived.size).coerceAtLeast(0)
                                            if (moreArchived > 0 && loadedArchived.size >= archLim) {
                                                item(key = "fld-arch-more:${folder.id}") {
                                                    TextButton(
                                                        onClick = { folderArchiveLimits = folderArchiveLimits + (folder.id to (archLim + 15)) },
                                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                                        modifier = Modifier.padding(start = ((depth + 1) * 14).dp)
                                                    ) {
                                                        Text(
                                                            text = stringResource(R.string.drawer_show_more_fmt, moreArchived),
                                                            fontSize = ForgeType.Caption,
                                                            color = ForgeColors.AccentAmber
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val unfiled = activeSessions.filter { it.folderId == null || it.folderId !in foldersById }
                    if (unfiled.isNotEmpty()) {
                        item(key = "hdr-unfiled") {
                            DrawerSectionHeader(stringResource(R.string.drawer_section_unfiled), unfiled.size, ForgeColors.TextSecondary)
                        }
                        emitTreeGroup(unfiled, showFolderChip = false, keyPrefix = "unfiled")
                    }
                }

                activeTab == DrawerTab.BRANCHES -> {
                    if (branchedActiveSessions.isEmpty()) {
                        item(key = "empty-branches") {
                            Text(
                                text = stringResource(R.string.drawer_empty_branches),
                                fontSize = ForgeType.Meta,
                                color = ForgeColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp)
                            )
                        }
                    } else {
                        emitTreeGroup(branchedActiveSessions, showFolderChip = true, keyPrefix = "br")
                    }
                }

                activeTab == DrawerTab.ARCHIVE -> {
                    if (archivedSessions.isEmpty()) {
                        item(key = "empty-archive") {
                            Text(
                                text = stringResource(R.string.drawer_empty_archive),
                                fontSize = ForgeType.Meta,
                                color = ForgeColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp)
                            )
                        }
                    } else {
                        item(key = "hdr-archive") {
                            DrawerSectionHeader(stringResource(R.string.drawer_section_archived), archivedSessions.size, ForgeColors.AccentAmber)
                        }
                        archivedSessions.forEach { s ->
                            val lin = lineageGraph.lineageOf(s.id)
                            val pTitle = lin?.parentSessionId?.let { pid -> sessionsById[pid]?.title }
                                ?: lin?.parentTitleFallback?.takeIf { it.isNotBlank() }
                            emitSessionRow(s, indentDepth = 0, showFolderChip = true, keyPrefix = "arch", parentDisplayName = pTitle)
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = ForgeColors.BorderSubtle, modifier = Modifier.padding(vertical = 8.dp))

        // Footer actions (Multi-select batch bar OR Backup/Restore pills)
        val isArchiveView = activeTab == DrawerTab.ARCHIVE && query.isBlank()
        if (multiSelectMode) {
            val hasSelection = selectedIds.isNotEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        enabled = hasSelection,
                        onClick = { showBatchFolderDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(FmIcons.FolderOpen, null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.drawer_batch_to_folder), fontSize = ForgeType.Caption, maxLines = 1)
                    }
                    OutlinedButton(
                        enabled = hasSelection,
                        onClick = {
                            val ids = selectedIds
                            exitMultiSelect()
                            onBatchArchive(ids, !isArchiveView)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(if (isArchiveView) FmIcons.Unarchive else FmIcons.Archive, null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            stringResource(if (isArchiveView) R.string.drawer_unarchive else R.string.drawer_batch_archive),
                            fontSize = ForgeType.Caption,
                            maxLines = 1
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        enabled = hasSelection,
                        onClick = {
                            val ids = selectedIds
                            exitMultiSelect()
                            onBatchExportZip(ids)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(FmIcons.FileZip, null, modifier = Modifier.size(15.dp), tint = ForgeColors.AccentEmerald)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.drawer_batch_one_zip), fontSize = ForgeType.Caption, maxLines = 1)
                    }
                    OutlinedButton(
                        enabled = hasSelection,
                        onClick = { showBatchDeleteConfirm = true },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ForgeColors.DangerRed),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(FmIcons.Delete, null, modifier = Modifier.size(15.dp), tint = ForgeColors.DangerRed)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.action_delete), fontSize = ForgeType.Caption, maxLines = 1)
                    }
                }
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ForgeActionPill(
                    text = "MD",
                    icon = FmIcons.Download,
                    onClick = onExportMarkdown,
                    accentColor = ForgeColors.AccentBlue,
                    horizontalPadding = 8.dp
                )
                ForgeActionPill(
                    text = stringResource(R.string.drawer_backup_zip),
                    icon = FmIcons.FileZip,
                    onClick = onExportZip,
                    accentColor = ForgeColors.AccentEmerald,
                    modifier = Modifier.weight(1f),
                    horizontalPadding = 6.dp
                )
                ForgeActionPill(
                    text = stringResource(R.string.drawer_restore_zip),
                    icon = FmIcons.Upload,
                    onClick = onImportZip,
                    accentColor = ForgeColors.AccentAmber,
                    modifier = Modifier.weight(1f),
                    horizontalPadding = 6.dp
                )
            }
        }
    }

    // Dialogs (Folder Create / Edit / Delete, Batch Folder, Delete Chat)
    if (showNewFolderDialog) {
        FolderEditorDialog(
            title = stringResource(R.string.drawer_new_folder_title),
            folders = orderedFolders,
            initialParentId = newFolderInitialParentId,
            onDismiss = { showNewFolderDialog = false },
            onSave = { name, parent, color ->
                onCreateFolder(name, parent, color)
                showNewFolderDialog = false
            }
        )
    }
    renameFolderTarget?.let { target ->
        FolderEditorDialog(
            title = stringResource(R.string.folder_edit_title),
            folders = orderedFolders,
            editing = target,
            archiveSettings = chatArchiveSettings,
            onSaveArchiveOverride = { ov -> onSaveFolderArchiveOverride(target.id, ov) },
            onDismiss = { renameFolderTarget = null },
            onSave = { name, parent, color ->
                onUpdateFolder(target.id, name, parent, color)
                renameFolderTarget = null
            }
        )
    }
    deleteFolderTarget?.let { target ->
        var keepMemoryForReview by remember(target.id) { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { deleteFolderTarget = null },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.drawer_folder_delete_title, target.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.folder_delete_children_kept), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
                    if (deleteFolderMemoryCount > 0) {
                        Text(stringResource(R.string.drawer_folder_delete_memory_count, deleteFolderMemoryCount), fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { keepMemoryForReview = !keepMemoryForReview }
                        ) {
                            Checkbox(checked = keepMemoryForReview, onCheckedChange = { keepMemoryForReview = it })
                            Text(stringResource(R.string.drawer_folder_delete_keep_memory_global), fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteFolder(target.id, keepMemoryForReview && deleteFolderMemoryCount > 0)
                        deleteFolderTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.DangerRed)
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteFolderTarget = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    if (showBatchFolderDialog) {
        var inlineFolderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showBatchFolderDialog = false },
            title = { Text(stringResource(R.string.drawer_batch_folder_dialog_title, selectedIds.size)) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val ids = selectedIds
                            showBatchFolderDialog = false
                            exitMultiSelect()
                            onBatchExportDeviceFolder(ids)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(FmIcons.FolderOpen, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.drawer_batch_save_device_folder), fontSize = ForgeType.Caption)
                    }
                    HorizontalDivider(color = ForgeColors.BorderSubtle, modifier = Modifier.padding(vertical = 4.dp))
                    Text(stringResource(R.string.drawer_batch_app_folder_header), fontSize = ForgeType.Caption, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextSecondary)
                    TextButton(onClick = {
                        val ids = selectedIds
                        showBatchFolderDialog = false
                        exitMultiSelect()
                        onBatchAssignFolder(ids, null)
                    }) { Text(stringResource(R.string.label_no_folder)) }
                    orderedFolders.forEach { f ->
                        TextButton(onClick = {
                            val ids = selectedIds
                            showBatchFolderDialog = false
                            exitMultiSelect()
                            onBatchAssignFolder(ids, f.id)
                        }) {
                            Icon(FmIcons.Files, null, modifier = Modifier.size(15.dp), tint = chatFolderTint(f.colorHex))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(FolderHierarchy.path(f.id, orderedFolders))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = inlineFolderName,
                            onValueChange = { inlineFolderName = it },
                            placeholder = { Text(stringResource(R.string.drawer_new_folder_hint), fontSize = ForgeType.Caption) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            enabled = inlineFolderName.isNotBlank(),
                            onClick = {
                                onCreateFolder(inlineFolderName, null, "")
                                inlineFolderName = ""
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(FmIcons.Add, contentDescription = stringResource(R.string.drawer_new_folder), modifier = Modifier.size(18.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBatchFolderDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    deleteSessionTarget?.let { target ->
        val displayTitle = if (DefaultChatTitles.isDefault(target.title)) {
            stringResource(R.string.floating_new_chat)
        } else target.title
        AlertDialog(
            onDismissRequest = { deleteSessionTarget = null },
            title = { Text("${stringResource(R.string.action_delete)} \"$displayTitle\"?") },
            text = { Text(stringResource(R.string.drawer_batch_delete_body)) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.DangerRed),
                    onClick = {
                        val id = target.id
                        deleteSessionTarget = null
                        onDeleteSession(id)
                    }
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteSessionTarget = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    if (showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { Text(stringResource(R.string.drawer_batch_delete_title, selectedIds.size)) },
            text = { Text(stringResource(R.string.drawer_batch_delete_body)) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.DangerRed),
                    onClick = {
                        val ids = selectedIds
                        showBatchDeleteConfirm = false
                        exitMultiSelect()
                        onBatchDelete(ids)
                    }
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

@Composable
private fun DrawerSectionHeader(title: String, count: Int, tint: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title.uppercase(),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            color = tint
        )
        Text(
            text = count.toString(),
            fontSize = 10.sp,
            color = ForgeColors.TextTertiary
        )
    }
}

@Composable
private fun FolderTreeHeaderRow(
    folder: ChatFolderEntity,
    depth: Int,
    tint: Color,
    chatCount: Int,
    archivedCount: Int = 0,
    expanded: Boolean,
    onToggle: () -> Unit,
    onContinueProject: () -> Unit,
    onNewChatInFolder: () -> Unit,
    onOpenMemory: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val indent = (depth * 14).dp
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = indent, top = 3.dp, bottom = 2.dp)
            .clip(ForgeRadius.ShapeS)
            .clickable(onClick = onToggle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 0.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(28.dp)
                    .background(tint, ForgeRadius.ShapeXS)
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = if (expanded) FmIcons.ChevronDown else FmIcons.ChevronRight,
                contentDescription = null,
                tint = ForgeColors.TextSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(4.dp))
            Icon(FmIcons.Files, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = folder.name,
                fontSize = ForgeType.Meta,
                fontWeight = FontWeight.SemiBold,
                color = ForgeColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Surface(
                color = tint.copy(alpha = 0.14f),
                shape = ForgeRadius.ShapeM
            ) {
                Text(
                    text = if (archivedCount > 0) "$chatCount+$archivedCount" else chatCount.toString(),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                )
            }
            IconButton(onClick = onContinueProject, modifier = Modifier.size(28.dp)) {
                Icon(
                    FmIcons.Forward,
                    contentDescription = stringResource(R.string.drawer_folder_continue_project),
                    tint = ForgeColors.AccentEmerald,
                    modifier = Modifier.size(15.dp)
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(26.dp)) {
                    Icon(FmIcons.More, contentDescription = stringResource(R.string.chat_more), tint = ForgeColors.TextSecondary, modifier = Modifier.size(15.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drawer_folder_continue_project)) },
                        leadingIcon = { Icon(FmIcons.Forward, null, tint = ForgeColors.AccentEmerald) },
                        onClick = { menuOpen = false; onContinueProject() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.floating_new_chat)) },
                        leadingIcon = { Icon(FmIcons.Add, null) },
                        onClick = { menuOpen = false; onNewChatInFolder() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drawer_folder_memory)) },
                        leadingIcon = { Icon(FmIcons.Memory, null, tint = ForgeColors.AccentBlue) },
                        onClick = { menuOpen = false; onOpenMemory() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.folder_edit_title)) },
                        leadingIcon = { Icon(FmIcons.Edit, null) },
                        onClick = { menuOpen = false; onEdit() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drawer_folder_delete), color = ForgeColors.DangerRed) },
                        leadingIcon = { Icon(FmIcons.Delete, null, tint = ForgeColors.DangerRed) },
                        onClick = { menuOpen = false; onDelete() }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun DrawerSessionCard(
    session: ChatSessionEntity,
    folder: ChatFolderEntity?,
    lineage: ChatSessionLineage?,
    parentDisplayName: String?,
    indentDepth: Int,
    hasChildren: Boolean,
    childrenCount: Int,
    childrenExpanded: Boolean,
    onToggleChildren: () -> Unit,
    isSelected: Boolean,
    isRunning: Boolean,
    needsApproval: Boolean,
    multiSelectMode: Boolean,
    isChecked: Boolean,
    folders: List<ChatFolderEntity>,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onAssignFolder: (String?) -> Unit,
    onEditInstruction: () -> Unit,
    onContinueSession: () -> Unit,
    onMergeBranch: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    var folderDialog by remember { mutableStateOf(false) }

    val purple = Color(0xFFA78BFA)
    val isSpark=session.chatMode=="spark"
    val sparkAccent=sparkAccentColor()
    val rowBg = when {
        multiSelectMode && isChecked -> ForgeColors.AccentBlue.copy(alpha = 0.22f)
        isSpark && isSelected -> sparkAccent.copy(alpha=.14f)
        isSelected -> ForgeColors.AccentBlue.copy(alpha = 0.16f)
        isSpark -> sparkAccent.copy(alpha=if(session.isArchived) .025f else .05f)
        session.isArchived -> ForgeColors.SurfaceCard.copy(alpha = 0.55f)
        else -> Color.Transparent
    }
    val rowSurface=rowBg.compositeOver(ForgeColors.SurfaceDark)
    val borderColor = when {
        needsApproval -> ForgeColors.AccentAmber.copy(alpha = 0.65f)
        isSpark -> ForgeColors.readableOn(sparkAccent.copy(alpha=if(isSelected) .85f else .5f).compositeOver(rowSurface),
            listOf(rowSurface),minimum=3.0)
        isSelected -> ForgeColors.AccentBlue.copy(alpha = 0.45f)
        session.isArchived -> ForgeColors.BorderSubtle
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (indentDepth * 14).dp, top = 1.dp, bottom = 1.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (indentDepth > 0) {
            val connectorColor = when (lineage?.relationKind) {
                ChatRelationKind.GROUP_PARTICIPANT -> ForgeColors.AccentEmerald
                ChatRelationKind.TEAM_COMPARISON -> ForgeColors.AccentCyan
                ChatRelationKind.PROJECT_CONTINUE -> ForgeColors.AccentBlue
                else -> purple
            }
            Text(
                text = "↳",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = connectorColor,
                modifier = Modifier.padding(end = 4.dp)
            )
        }

        Surface(
            color = rowBg,
            shape = ForgeRadius.ShapeS,
            border = if (borderColor != Color.Transparent) BorderStroke(1.dp, borderColor) else null,
            modifier = Modifier
                .weight(1f)
                .clip(ForgeRadius.ShapeS)
                .combinedClickable(onClick = onClick, onLongClick = onLongPress)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 9.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (multiSelectMode) {
                    Checkbox(checked = isChecked, onCheckedChange = { onClick() }, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                } else if (session.isPinned) {
                    Icon(FmIcons.Pin, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(13.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                }

                if(isSpark) {
                    Box(Modifier.padding(end=8.dp).size(28.dp).background(sparkAccent.copy(alpha=.12f),ForgeRadius.ShapeS),
                        contentAlignment=Alignment.Center) {
                        Icon(FmIcons.AiSpark,stringResource(R.string.spark_mode_badge),
                            tint=ForgeColors.readableOn(sparkAccent,listOf(rowBg.compositeOver(ForgeColors.SurfaceDark))),modifier=Modifier.size(17.dp))
                    }
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val localizedTitle = if (DefaultChatTitles.isDefault(session.title)) {
                        stringResource(R.string.floating_new_chat)
                    } else session.title
                    Text(
                        text = localizedTitle,
                        fontSize = ForgeType.Meta,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if(isSpark) ForgeColors.readableOn(if(session.isArchived) ForgeColors.TextSecondary else ForgeColors.TextPrimary,
                            listOf(rowBg.compositeOver(ForgeColors.SurfaceDark)))
                            else if (session.isArchived) ForgeColors.TextSecondary else ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (!parentDisplayName.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.drawer_origin_from_fmt, parentDisplayName.take(26)),
                            fontSize = 11.sp,
                            color = purple,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Compact scannable badges row (folder, relation, forks, merged, archive, live status)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if(isSpark) MiniDrawerTag(text=stringResource(R.string.spark_mode_badge),color=sparkAccent)
                        Text(
                            text = session.modelId.substringAfterLast('/'),
                            fontSize = 11.sp,
                            color = ForgeColors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (folder != null) {
                            MiniDrawerTag(text = folder.name.take(14), color = chatFolderTint(folder.colorHex))
                        }
                        if (session.isArchived) {
                            MiniDrawerTag(text = stringResource(R.string.drawer_badge_archived), color = ForgeColors.AccentAmber)
                        }
                        if ((lineage?.groupParticipantCount ?: 0) > 0) {
                            MiniDrawerTag(
                                text = stringResource(R.string.drawer_badge_group_fmt, lineage?.groupParticipantCount ?: 0),
                                color = ForgeColors.AccentEmerald
                            )
                        }
                        when (lineage?.relationKind) {
                            ChatRelationKind.FRAGMENT_BRANCH -> MiniDrawerTag(text = stringResource(R.string.drawer_badge_branch), color = purple)
                            ChatRelationKind.TEAM_COMPARISON -> MiniDrawerTag(
                                text = lineage.roleLabel.take(14).ifBlank { stringResource(R.string.drawer_badge_compare) },
                                color = ForgeColors.AccentCyan
                            )
                            ChatRelationKind.GROUP_PARTICIPANT -> if (lineage.roleLabel.isNotBlank()) {
                                MiniDrawerTag(text = lineage.roleLabel.take(14), color = ForgeColors.AccentEmerald)
                            }
                            ChatRelationKind.PROJECT_CONTINUE -> MiniDrawerTag(text = stringResource(R.string.drawer_badge_continued), color = ForgeColors.AccentBlue)
                            null -> Unit
                        }
                        if (lineage?.mergedIntoSessionId != null) {
                            MiniDrawerTag(text = stringResource(R.string.drawer_badge_merged), color = ForgeColors.AccentEmerald)
                        }
                        if ((lineage?.internalForkCount ?: 0) > 0) {
                            MiniDrawerTag(
                                text = stringResource(R.string.drawer_badge_forks_fmt, lineage?.internalForkCount ?: 0),
                                color = ForgeColors.AccentAmber
                            )
                        }
                        if (needsApproval) {
                            MiniDrawerTag(text = stringResource(R.string.drawer_badge_approval), color = ForgeColors.AccentAmber)
                        } else if (isRunning) {
                            MiniDrawerTag(text = stringResource(R.string.drawer_badge_running), color = ForgeColors.AccentEmerald)
                        }
                    }
                }

                if (hasChildren && !multiSelectMode) {
                    Surface(
                        color = purple.copy(alpha = 0.14f),
                        shape = ForgeRadius.ShapeM,
                        modifier = Modifier
                            .clip(ForgeRadius.ShapeM)
                            .clickable(onClick = onToggleChildren)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "$childrenCount", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = purple)
                            Icon(
                                imageVector = if (childrenExpanded) FmIcons.ChevronDown else FmIcons.ChevronRight,
                                contentDescription = null,
                                tint = purple,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }

                if (!multiSelectMode) {
                    if (session.isArchived) {
                        IconButton(onClick = onToggleArchive, modifier = Modifier.size(28.dp)) {
                            Icon(
                                FmIcons.Unarchive,
                                contentDescription = stringResource(R.string.drawer_unarchive),
                                tint = ForgeColors.AccentEmerald,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(28.dp)) {
                            Icon(FmIcons.More, contentDescription = stringResource(R.string.chat_more), tint = ForgeColors.TextSecondary, modifier = Modifier.size(16.dp))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.drawer_session_continue_new)) },
                                leadingIcon = { Icon(FmIcons.Forward, null, tint = ForgeColors.AccentEmerald) },
                                onClick = { menuOpen = false; onContinueSession() }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.drawer_session_merge_branch)) },
                                leadingIcon = { Icon(FmIcons.Layers, null, tint = ForgeColors.AccentBlue) },
                                onClick = { menuOpen = false; onMergeBranch() }
                            )
                            HorizontalDivider(color = ForgeColors.Divider)
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.drawer_chat_instruction)) },
                                leadingIcon = {
                                    Icon(
                                        FmIcons.Instruction,
                                        null,
                                        tint = if (session.customSystemPrompt.isNotBlank()) ForgeColors.AccentBlue else ForgeColors.TextPrimary
                                    )
                                },
                                onClick = { menuOpen = false; onEditInstruction() }
                            )
                            DropdownMenuItem(
                                text = { Text(if (session.isPinned) stringResource(R.string.drawer_unpin) else stringResource(R.string.drawer_pin)) },
                                leadingIcon = { Icon(FmIcons.Pin, null) },
                                onClick = { menuOpen = false; onTogglePin() }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.drawer_move_folder)) },
                                leadingIcon = { Icon(FmIcons.Files, null) },
                                onClick = { menuOpen = false; folderDialog = true }
                            )
                            DropdownMenuItem(
                                text = { Text(if (session.isArchived) stringResource(R.string.drawer_unarchive) else stringResource(R.string.drawer_archive)) },
                                leadingIcon = { Icon(if (session.isArchived) FmIcons.Unarchive else FmIcons.Archive, null) },
                                onClick = { menuOpen = false; onToggleArchive() }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed) },
                                leadingIcon = { Icon(FmIcons.Delete, null, tint = ForgeColors.DangerRed) },
                                onClick = { menuOpen = false; onDelete() }
                            )
                        }
                    }
                }
            }
        }
    }

    if (folderDialog) {
        AlertDialog(
            onDismissRequest = { folderDialog = false },
            title = { Text(stringResource(R.string.drawer_pick_folder)) },
            text = {
                Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    TextButton(onClick = { onAssignFolder(null); folderDialog = false }) {
                        Text(stringResource(R.string.label_no_folder))
                    }
                    folders.forEach { f ->
                        TextButton(onClick = { onAssignFolder(f.id); folderDialog = false }) {
                            Icon(FmIcons.Files, null, modifier = Modifier.size(14.dp), tint = chatFolderTint(f.colorHex))
                            Spacer(Modifier.width(6.dp))
                            Text(FolderHierarchy.path(f.id, folders))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { folderDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }
}

@Composable
private fun FolderInlineArchiveSpoilerRow(
    depth: Int,
    archivedCount: Int,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val indent = (depth * 14).dp
    Surface(
        color = ForgeColors.AccentAmber.copy(alpha = 0.08f),
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.25f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = indent, top = 2.dp, bottom = 3.dp)
            .clip(ForgeRadius.ShapeS)
            .clickable(onClick = onToggle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = if (expanded) FmIcons.ChevronDown else FmIcons.ChevronRight,
                contentDescription = null,
                tint = ForgeColors.AccentAmber,
                modifier = Modifier.size(14.dp)
            )
            Icon(
                imageVector = FmIcons.Archive,
                contentDescription = null,
                tint = ForgeColors.AccentAmber,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = stringResource(R.string.drawer_folder_archive_spoiler_fmt, archivedCount),
                fontSize = ForgeType.Caption,
                fontWeight = FontWeight.Medium,
                color = ForgeColors.AccentAmber,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun MiniDrawerTag(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.15f),
        shape = ForgeRadius.ShapeXS
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

private fun folderDepth(folder: ChatFolderEntity, byId: Map<String, ChatFolderEntity>): Int {
    var d = 0
    var cur = folder.parentId
    val seen = mutableSetOf(folder.id)
    while (cur != null && seen.add(cur) && d < 3) {
        d++
        cur = byId[cur]?.parentId
    }
    return d
}

private fun hasCollapsedAncestor(
    folder: ChatFolderEntity,
    byId: Map<String, ChatFolderEntity>,
    collapsed: Set<String>
): Boolean {
    var cur = folder.parentId
    val seen = mutableSetOf(folder.id)
    while (cur != null && seen.add(cur)) {
        if (cur in collapsed) return true
        cur = byId[cur]?.parentId
    }
    return false
}
