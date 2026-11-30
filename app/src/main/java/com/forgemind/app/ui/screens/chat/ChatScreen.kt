package com.forgemind.app.ui.screens.chat

import androidx.compose.runtime.CompositionLocalProvider

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import kotlinx.coroutines.flow.distinctUntilChanged
import com.forgemind.app.ui.components.ContextRing
import com.forgemind.app.ui.components.StatusDot
import com.forgemind.app.ui.components.rememberConnectionHeaderSummary
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.InterFont
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.AttachmentPickSource
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.ContextWindowResolver
import com.forgemind.app.data.model.FileBrowserFilterEngine
import com.forgemind.app.data.model.FileListFilterState
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ModelInfo
import com.forgemind.app.data.model.ProviderCategory
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.ReasoningEffort
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.data.model.WorkspaceFileItem
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.llm.ModelScanner
import com.forgemind.app.ui.AppSection
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.localizedName
import com.forgemind.app.ui.resolvedDisplayName
import com.forgemind.app.ui.components.AttachmentSourcePickerGrid
import com.forgemind.app.ui.components.ChatMessageBubble
import com.forgemind.app.ui.components.ConnectionStatusStrip
import com.forgemind.app.ui.components.ContextUsageBar
import com.forgemind.app.ui.components.FileSortFilterBar
import com.forgemind.app.ui.components.ForgeActionPill
import com.forgemind.app.ui.components.ForgeIconButton
import com.forgemind.app.ui.components.PendingApprovalBanner
import com.forgemind.app.ui.components.PreparedModelCatalog
import com.forgemind.app.ui.components.ScrollToBottomFab
import com.forgemind.app.ui.components.formatBytes
import com.forgemind.app.ui.components.formatWorkspaceItemMetadata
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.MonoFont
import kotlinx.coroutines.launch
import com.forgemind.app.agent.QueuedInputMode
import androidx.compose.material.icons.rounded.Schedule
import com.forgemind.app.ui.components.ForgeFilledButton
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    vm: MainViewModel,
    onPickAttachments: () -> Unit,
    onPickAttachmentSource: (AttachmentPickSource) -> Unit = { onPickAttachments() },
    onRequestVoiceRecord: () -> Unit,
    onSaveAttachment: (ChatAttachment) -> Unit,
    onExportMarkdown: () -> Unit,
    onExportZip: () -> Unit,
    onExportSelectedZip: (Set<String>) -> Unit = {},
    onExportSelectedToDeviceFolder: (Set<String>) -> Unit = {},
    onImportZip: () -> Unit,
    onPickSafFolder: () -> Unit,
    onToggleFloatingChat: () -> Unit = {},
    isFloatingChatActive: Boolean = false,
    onOpenSettingsTab: (String) -> Unit = vm::openSettingsTab
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val currentSession by vm.currentSession.collectAsState()
    val groupConversation by vm.groupConversation.collectAsState()
    val historyPresentation by vm.historyPresentation.collectAsState()
    val branchView = historyPresentation.branch
    val historyPage = historyPresentation.page
    var jumpToLatestHistory by remember(currentSession?.id) { mutableStateOf(false) }
    var jumpToFirstHistory by remember(currentSession?.id) { mutableStateOf(false) }
    val activeSessions by vm.activeSessions.collectAsState()
    val archivedSessions by vm.archivedSessions.collectAsState()
    val folders by vm.folders.collectAsState()
    val searchResults by vm.searchResults.collectAsState()
    val searchHits by vm.sessionSearchHits.collectAsState()
    val searchBusy by vm.sessionSearchBusy.collectAsState()
    val showChatSearch by vm.showChatSearch.collectAsState()
    val chatQuery by vm.chatSearchQuery.collectAsState()
    val chatSnapshot by vm.currentChatSearchSnapshot.collectAsState()
    val chatHits = if(chatSnapshot.first == chatQuery) chatSnapshot.second else emptyList()
    val chatTarget by vm.chatSearchTarget.collectAsState()
    val providerConfigs by vm.providerConfigs.collectAsState()
    val hiddenBuiltInProviders by vm.hiddenBuiltInProviders.collectAsState()
    val providerHealth by vm.providerHealth.collectAsState()
    val scannedModels by vm.scannedModels.collectAsState()
    val favoriteModels by vm.favoriteModels.collectAsState()
    val safTreeUri by vm.safTreeUri.collectAsState()

    val assistantProfiles by vm.assistantProfiles.collectAsState()
    val memoryProposals by vm.memoryProposals.collectAsState()
    val compactionBusy by vm.compactionBusy.collectAsState()
    val compactionFailures by vm.compactionFailures.collectAsState()
    val chatArchiveContext by vm.chatArchiveContext.collectAsState()
    val checkpoints by vm.compactionCheckpoints.collectAsState()
    val contextSettings by vm.agentSettings.collectAsState()
    val isAgentRunning by vm.isAgentRunning.collectAsState()
    val queuedAll by vm.queuedInputs.collectAsState()
    val statusBanner by vm.agentStatusBanner.collectAsState()
    val pendingApprovals by vm.pendingApprovals.collectAsState()
    val pendingModelFallback by vm.pendingModelFallback.collectAsState()
    val compressionEvents by vm.compactionEvents.collectAsState()
    val commandMode by vm.commandMode.collectAsState()
    val pendingChatCommand by vm.pendingChatCommand.collectAsState()
    val composerText by vm.composerText.collectAsState()
    val draftAttachments by vm.draftAttachments.collectAsState()
    val isRecording by vm.isRecording.collectAsState()
    val voiceAmplitude by vm.voiceAmplitude.collectAsState()
    val isSpeakingTts by vm.isSpeakingTts.collectAsState()
    val isTtsPaused by vm.isTtsPaused.collectAsState()
    val speakingMessageId by vm.speakingMessageId.collectAsState()
    val voiceSettings by vm.voiceSettings.collectAsState()
    val agentBrowserTurbo by vm.agentBrowserTurbo.collectAsState()
    val agentBrowserTabs by vm.agentBrowserTabs.collectAsState()

    val usageRecords by vm.usageChatRecords.collectAsState()
    val usageByMessage=remember(usageRecords) { usageRecords.groupBy { it.messageId } }
    var showUsage by remember(currentSession?.id) { mutableStateOf(false) }
    var usageMessage by remember(currentSession?.id) { mutableStateOf<String?>(null) }
    if(showUsage) com.forgemind.app.ui.components.UsageDetailsDialog(vm,usageMessage) { showUsage=false }
    var showHistorySyncSettings by remember {mutableStateOf(false)}
    if(showHistorySyncSettings) com.forgemind.app.ui.components.CompactFeatureDialog(
        stringResource(R.string.history_sync_settings),{showHistorySyncSettings=false}) {
        com.forgemind.app.ui.screens.settings.HistorySyncPanel(vm,compact=true)
    }
    ConversationFeatureDialogs(vm)
    ContextExclusionDialog(vm)
    var showModelSheet by remember { mutableStateOf(false) }
    var promptDialogSession by remember(currentSession?.id) { mutableStateOf<ChatSessionEntity?>(null) }
    var showCompactConfirmDialog by remember(currentSession?.id) { mutableStateOf(false) }
    var showMemory by remember(currentSession?.id) { mutableStateOf(false) }
    var showAssistants by remember { mutableStateOf(false) }
    var showAiAttachDialog by remember { mutableStateOf(false) }
    var showTurboInfoDialog by remember { mutableStateOf(false) }
    var editingMessage by remember { mutableStateOf<ChatMessageEntity?>(null) }
    var showConnectionsSheet by remember { mutableStateOf(false) }
    var showChatMenu by remember { mutableStateOf(false) }
    var showChatPermissions by remember(currentSession?.id) {mutableStateOf(false)}
    if(showChatPermissions) currentSession?.let {owner ->
        ChatPermissionsDialog(vm,owner.id) {showChatPermissions=false}
    }
    val context = LocalContext.current
    // Keep the selected reasoning outside LazyColumn: new agent rows must not dispose its dialog.
    var thinkingMessage by remember(currentSession?.id) { mutableStateOf<ChatMessageEntity?>(null) }
    thinkingMessage?.takeIf {it.sessionId==currentSession?.id}?.let {selected ->
        com.forgemind.app.ui.components.MessageThinkingDialog(
            text=selected.thinking,
            onClose={thinkingMessage=null},
            onCopy={
                runCatching {com.forgemind.app.ui.components.copyToClipboard(context,"Thinking",selected.thinking)}
                    .onSuccess {vm.showToast(context.getString(R.string.copied_to_clipboard))}
                    .onFailure {vm.showToast(context.getString(R.string.chat_msg_copy_failed))}
            }
        )
    }
    val providerLabels = remember(providerConfigs) {
        providerConfigs.mapValues { (_, cfg) -> cfg.resolvedDisplayName(context) }
    }

    val orderedVisibleProviders = remember(providerConfigs, hiddenBuiltInProviders) {
        SettingsRepository.orderedProviderConfigs(providerConfigs, hiddenBuiltInProviders)
    }
    val session = currentSession
    val rawProvId = session?.providerId ?: ProviderType.OPENROUTER.id
    val activeProvCfg = orderedVisibleProviders.firstOrNull { it.providerId == rawProvId }
        ?: providerConfigs[rawProvId]?.takeIf { rawProvId.lowercase() !in hiddenBuiltInProviders }
        ?: orderedVisibleProviders.firstOrNull()
        ?: (providerConfigs[rawProvId] ?: ProviderConfig(rawProvId))
    val activeProvId = activeProvCfg.providerId
    val activeProvType = ProviderType.fromId(activeProvId)
    val contextWindow = activeProvCfg.contextWindow

    val visibleMessages = remember(branchView.activeMessages) {
        branchView.activeMessages.filter {
            it.role != LlmRole.TOOL.name && (it.role != LlmRole.SYSTEM.name ||
                it.toolName in com.forgemind.app.agent.ModelFallbackSequence.UI_EVENT_TOOL_NAMES)
        }
    }
    val mcpServers by vm.mcpServers.collectAsState()
    val sshProfiles by vm.sshProfiles.collectAsState()
    val connectedSshIds by vm.connectedSshProfileIds.collectAsState()
    val sshReachability by vm.sshReachability.collectAsState()
    val mcpHostSettings by vm.mcpHostSettings.collectAsState()
    val mcpHostRuntime by vm.mcpHostRuntime.collectAsState()
    val connectionStripExpanded by vm.connectionStripExpanded.collectAsState()

    val readingSettings by vm.agentSettings.collectAsState()
    val reading = rememberChatReadingState(session?.id, visibleMessages, isAgentRunning,
        readingSettings.chatAutoFollow, readingSettings.chatPinAnswerStart,
        leadingItems=if(historyPage.sessionId==session?.id && historyPage.hasOlder) 1 else 0,
        latestWindow=!historyPage.hasNewer,hasNewer=historyPage.hasNewer)
    val listState = reading.listState
    val isAtBottom = reading.atBottom
    val searchTargetIndex = visibleMessages.indexOfFirst { it.id == chatTarget?.messageId }
    LaunchedEffect(session?.id,chatTarget?.messageId) {
        val target=chatTarget?.messageId
        if(target!=null && visibleMessages.none {it.id==target}) vm.focusHistoryTarget(target)
    }
    LaunchedEffect(historyPage,jumpToFirstHistory) {
        if(jumpToFirstHistory && historyPage.sessionId==session?.id && !historyPage.loading && !historyPage.hasOlder) {
            reading.follow=false;reading.jump(0);jumpToFirstHistory=false
        }
    }
    LaunchedEffect(historyPage,jumpToLatestHistory) {
        if(jumpToLatestHistory && historyPage.sessionId==session?.id && !historyPage.loading && !historyPage.hasNewer) {
            reading.bottom();jumpToLatestHistory=false
        }
    }
    LaunchedEffect(showChatSearch, chatHits, chatTarget) {
        if (showChatSearch && chatTarget == null) vm.chatSearchTarget.value = chatHits.firstOrNull()
    }
    LaunchedEffect(session?.id, chatTarget, searchTargetIndex) {
        if (showChatSearch && searchTargetIndex >= 0) { reading.follow = false; reading.jumpMessage(searchTargetIndex) }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = ForgeColors.SurfaceDark,
                modifier = Modifier.widthIn(max = 320.dp)
            ) {
                ChatDrawerContent(
                    activeSessions = activeSessions,
                    archivedSessions = archivedSessions,
                    folders = folders,
                    searchResults = searchResults,
                    searchHits = searchHits,
                    searchBusy = searchBusy,
                    currentSessionId = session?.id,
                    onSearchQuery = { vm.searchSessions(it) },
                    onNewChat = { folderId ->
                        vm.createNewSession(folderId)
                        scope.launch { drawerState.close() }
                    },
                    onSelectSession = { sid ->
                        vm.openSearchResult(sid)
                        scope.launch { drawerState.close() }
                    },
                    onCreateFolder = { name, parent, color -> vm.createFolder(name, parent, color) },
                    onUpdateFolder = { id, name, parent, color -> vm.updateFolder(id, name, parent, color) },
                    onDeleteFolder = { fid, moveMem -> vm.deleteFolder(fid, moveMem) },
                    onOpenFolderMemory = { fid ->
                        vm.memoryFolderOverride.value = fid
                        showMemory = true
                        scope.launch { drawerState.close() }
                    },
                    onCountFolderMemoryNotes = { fid -> vm.countFolderMemoryNotes(fid) },
                    onAssignFolder = { sid, fid -> vm.assignSessionFolder(sid, fid) },
                    onTogglePin = { sid, pinned -> vm.togglePinSession(sid, pinned) },
                    onToggleArchive = { sid, arch -> vm.toggleArchiveSession(sid, arch) },
                    onDeleteSession = { vm.deleteSession(it) },
                    onEditInstruction = { targetSession -> promptDialogSession = targetSession },
                    onBatchDelete = { ids -> vm.deleteSessions(ids) },
                    onBatchArchive = { ids, arch -> vm.archiveSessions(ids, arch) },
                    onBatchAssignFolder = { ids, fid -> vm.assignSessionsFolder(ids, fid) },
                    onBatchExportZip = onExportSelectedZip,
                    onBatchExportDeviceFolder = onExportSelectedToDeviceFolder,
                    onExportMarkdown = onExportMarkdown,
                    onExportZip = onExportZip,
                    onImportZip = onImportZip
                )
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ForgeColors.BgDeep)
        ) {
            val connSummary = rememberConnectionHeaderSummary(
                mcpServers = mcpServers,
                sshProfiles = sshProfiles,
                connectedSshIds = connectedSshIds,
                sshReachability = sshReachability,
                safTreeUri = safTreeUri
            )
            val contextRatio = (session?.estimatedContextTokens ?: 0).toFloat() /
                contextWindow.coerceAtLeast(1024).toFloat()
            val contextPct = (contextRatio.coerceIn(0f, 1f) * 100f).toInt()
            val openAiWindowsCount = agentBrowserTabs.size
            val headerTitle = session?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.floating_new_chat)
            val modelShort = (session?.modelId ?: activeProvCfg.modelId).substringAfterLast('/')
            val modelDot = resolveProviderStatusDotColor(
                config = activeProvCfg,
                activeProviderId = activeProvId,
                providerHealth = providerHealth
            ) ?: ForgeColors.AccentAmber
            val modelChipDesc = stringResource(R.string.chat_model_chip_desc, modelShort)
            val connSheetLabel = stringResource(R.string.conn_sheet_title)

            // 56 dp header: chats · title + model picker · floating chat · context ring · menu
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ForgeIconButton(
                    icon = FmIcons.Menu,
                    contentDescription = stringResource(R.string.chat_open_drawer),
                    onClick = { scope.launch { drawerState.open() } },
                    size = 48.dp,
                    iconSize = 22.dp
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(ForgeRadius.ShapeS)
                        .clickable(onClickLabel = modelChipDesc) { showModelSheet = true }
                        .semantics(mergeDescendants = true) { contentDescription = modelChipDesc }
                        .padding(horizontal = 4.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = headerTitle,
                        fontSize = ForgeType.Body,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    when {
                        pendingApprovals.isNotEmpty() -> HeaderStatusText(
                            text = stringResource(R.string.chat_waiting_approval),
                            color = ForgeColors.AccentAmber,
                            icon = FmIcons.Hourglass
                        )
                        isAgentRunning -> HeaderStatusText(
                            text = statusBanner ?: stringResource(R.string.chat_agent_working),
                            color = ForgeColors.AccentText,
                            icon = null
                        )
                        else -> Row(
                            modifier = Modifier
                                .height(22.dp)
                                .clip(ForgeRadius.ShapeM)
                                .background(ForgeColors.SurfaceElevated)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            StatusDot(color = modelDot)
                            Text(
                                text = modelShort,
                                fontSize = ForgeType.Caption,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.Medium,
                                color = ForgeColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (activeProvCfg.enableThinking) {
                                Icon(
                                    FmIcons.Thinking,
                                    contentDescription = null,
                                    tint = ForgeColors.AccentAmber,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Icon(
                                FmIcons.ChevronDown,
                                contentDescription = null,
                                tint = ForgeColors.TextSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
                ForgeIconButton(
                    icon = FmIcons.HideToDesktop,
                    contentDescription = stringResource(R.string.chat_floating_btn),
                    onClick = onToggleFloatingChat,
                    active = isFloatingChatActive,
                    size = 48.dp,
                    iconSize = 20.dp
                )
                if (session != null && session.estimatedContextTokens.toLong() + activeProvCfg.maxTokens.coerceAtLeast(0) >= contextWindow.toLong() * 9 / 10) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(ForgeRadius.ShapeS)
                            .clickable { showCompactConfirmDialog = true }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Icon(FmIcons.Warning, contentDescription = null, tint = ForgeColors.DangerRed, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("$contextPct%", color = ForgeColors.DangerRed, fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold)
                    }
                }
                val ringDesc = stringResource(R.string.chat_context_ring_desc, contextPct)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = ringDesc) { showCompactConfirmDialog = true }
                        .semantics { contentDescription = ringDesc },
                    contentAlignment = Alignment.Center
                ) {
                    ContextRing(ratio = contextRatio)
                }
                ForgeIconButton(
                    icon = FmIcons.Search,
                    contentDescription = stringResource(R.string.chat_search_btn_desc),
                    onClick = { vm.showChatSearch.value = !showChatSearch },
                    active = showChatSearch,
                    tint = ForgeColors.TextPrimary,
                    size = 48.dp,
                    iconSize = 22.dp
                )
                Box {
                    ForgeIconButton(
                        icon = FmIcons.More,
                        contentDescription = stringResource(R.string.chat_more),
                        onClick = { showChatMenu = true },
                        size = 44.dp
                    )
                    DropdownMenu(
                        expanded = showChatMenu,
                        onDismissRequest = { showChatMenu = false },
                        containerColor = ForgeColors.SurfaceElevated,
                        shape = ForgeRadius.ShapeM
                    ) {
                        val speakMode = voiceSettings.autoSpeakMode()
                        val speakModeLabel = when (speakMode) {
                            com.forgemind.app.data.model.AutoSpeakMode.OFF -> stringResource(R.string.tts_mode_off)
                            com.forgemind.app.data.model.AutoSpeakMode.AFTER_REPLY -> stringResource(R.string.tts_mode_after)
                            com.forgemind.app.data.model.AutoSpeakMode.STREAMING -> stringResource(R.string.tts_mode_streaming)
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_menu_voice_fmt, speakModeLabel)) },
                            leadingIcon = {
                                Icon(
                                    if (speakMode == com.forgemind.app.data.model.AutoSpeakMode.OFF)
                                        FmIcons.SpeakerOff
                                    else FmIcons.Speaker,
                                    contentDescription = null,
                                    tint = if (speakMode == com.forgemind.app.data.model.AutoSpeakMode.OFF)
                                        ForgeColors.TextSecondary else ForgeColors.AccentText
                                )
                            },
                            onClick = {
                                vm.cycleAutoSpeakMode()
                                showChatMenu = false
                            }
                        )
                        val tickerOn = vm.edgeWorkspaceConfig.collectAsState().value.tickerEnabled
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (tickerOn) R.string.chat_menu_ticker_on else R.string.chat_menu_ticker_off
                                    )
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    FmIcons.Ticker,
                                    contentDescription = null,
                                    tint = if (tickerOn) ForgeColors.AccentCyan else ForgeColors.TextSecondary
                                )
                            },
                            onClick = {
                                vm.toggleAiTicker()
                                showChatMenu = false
                            }
                        )
                        HorizontalDivider(color = ForgeColors.Divider)
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_menu_instruction)) },
                            leadingIcon = { Icon(FmIcons.Instruction, contentDescription = null) },
                            onClick = {
                                showChatMenu = false
                                session?.let { promptDialogSession = it }
                            }
                        )
                        DropdownMenuItem(
                            text={Text(stringResource(R.string.team_workspace_title))},
                            leadingIcon={Icon(FmIcons.Assistant,contentDescription=null)},
                            onClick={showChatMenu=false;vm.openTeamWorkspace()})
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_menu_assistants)) },
                            leadingIcon = { Icon(FmIcons.Assistant, contentDescription = null) },
                            onClick = { showChatMenu = false; showAssistants = true }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_menu_memory)) },
                            leadingIcon = { Icon(FmIcons.Memory, contentDescription = null) },
                            onClick = { showChatMenu = false; showMemory = true }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.knowledge_title)) },
                            leadingIcon = { Icon(FmIcons.Memory, contentDescription = null) },
                            onClick = { showChatMenu = false; vm.openKnowledge() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_menu_context)) },
                            leadingIcon = { Icon(FmIcons.Context, contentDescription = null) },
                            onClick = {
                                showChatMenu = false
                                showCompactConfirmDialog = true
                            }
                        )
                        HorizontalDivider(color = ForgeColors.Divider)
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_menu_tool_perms)) },
                            leadingIcon = { Icon(FmIcons.Shield, contentDescription = null) },
                            onClick = { showChatPermissions = true; showChatMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.usage_title)) },
                            onClick = { showChatMenu=false;usageMessage=null;showUsage=true }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.task_plan_title)) },
                            leadingIcon = { Icon(FmIcons.Check, contentDescription = null) },
                            onClick = { vm.openTaskPlan(); showChatMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_menu_schedules)) },
                            leadingIcon = { Icon(FmIcons.Clock, contentDescription = null) },
                            onClick = { vm.showSchedules.value = true; showChatMenu = false }
                        )
                        val syncState by vm.historySyncState.collectAsState()
                        val syncSettingsBusy by vm.historySyncSettingsBusy.collectAsState()
                        val syncing=syncState.phase in setOf(
                            com.forgemind.app.data.sync.HistorySyncPhase.QUEUED,
                            com.forgemind.app.data.sync.HistorySyncPhase.RUNNING,
                            com.forgemind.app.data.sync.HistorySyncPhase.WAITING)
                        DropdownMenuItem(
                            enabled=syncing || !syncSettingsBusy,
                            text={Text(stringResource(if(syncing)R.string.history_sync_stop else R.string.history_sync_now))},
                            onClick={showChatMenu=false;showHistorySyncSettings=true;if(syncing)vm.stopHistorySync()else vm.synchronizeHistory()})
                        DropdownMenuItem(text={Text(stringResource(R.string.history_sync_settings))},
                            onClick={showChatMenu=false;showHistorySyncSettings=true})
                        HorizontalDivider(color = ForgeColors.Divider)
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_menu_copy_chat)) },
                            leadingIcon = { Icon(FmIcons.Copy, contentDescription = null) },
                            onClick = {
                                vm.copyCurrentConversation { text -> com.forgemind.app.ui.components.copyToClipboard(context,"ForgeMind",text) }
                                showChatMenu = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_menu_export_md)) },
                            leadingIcon = { Icon(FmIcons.FileDoc, contentDescription = null) },
                            onClick = {
                                showChatMenu = false
                                onExportMarkdown()
                            }
                        )
                    }
                }
            }

            groupConversation.takeIf { it.sessionId==currentSession?.id }?.let { view ->
                if(view.state?.enabled==true) TextButton(onClick=vm::openTeamWorkspace,modifier=Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.group_banner,view.state.participants.size))
                }
                else if(view.error!=null) Text(view.error,color=ForgeColors.AccentAmber,modifier=Modifier.padding(horizontal=12.dp))
            }
            currentSession?.assistantId?.let { selectedId ->
                assistantProfiles.firstOrNull { it.id == selectedId }?.let { profile ->
                    TextButton(onClick = { showAssistants = true }) { Text(stringResource(R.string.chat_assistant_chip_fmt, profile.name)) }
                }
            }
            val pendingMemoryCount = memoryProposals.count { it.sourceSessionId == currentSession?.id }
            if (pendingMemoryCount > 0) {
                TextButton(onClick = { showMemory = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.chat_memory_pending_fmt, pendingMemoryCount))
                }
            }

            com.forgemind.app.ui.components.TaskPlanStrip(vm)
            // Thin progress line while the agent works; a hairline divider otherwise.
            Box(modifier = Modifier.fillMaxWidth().height(2.dp)) {
                if (isAgentRunning) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxSize(),
                        color = ForgeColors.AccentText,
                        trackColor = Color.Transparent
                    )
                } else {
                    HorizontalDivider(
                        modifier = Modifier.align(Alignment.BottomCenter),
                        thickness = 1.dp,
                        color = ForgeColors.Divider
                    )
                }
            }

            if (showChatSearch) ChatSearchControls(chatQuery, { vm.chatSearchTarget.value = null; vm.chatSearchQuery.value = it }, chatHits, chatTarget,
                { vm.chatSearchTarget.value = it }, { vm.showChatSearch.value = false; vm.chatSearchQuery.value = ""; vm.chatSearchTarget.value = null })

            if(historyPage.sessionId==session?.id && historyPage.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if(historyPage.sessionId==session?.id && historyPage.error) Row(Modifier.fillMaxWidth().padding(horizontal=16.dp)) {
                Text(stringResource(R.string.history_load_error),Modifier.weight(1f))
                TextButton(onClick=vm::refreshHistoryPage) {Text(stringResource(R.string.history_retry))}
            }
            // Messages feed
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (visibleMessages.isEmpty()) {
                    val needsKey = activeProvCfg.requiresApiKey() && activeProvCfg.parsedKeys().isEmpty()
                    val needsSetup = !needsKey && !activeProvCfg.isReadyForUse()
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .heightIn(min = maxHeight)
                                .padding(horizontal = 16.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .background(ForgeColors.AccentTint, ForgeRadius.ShapeM),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = FmIcons.AiSpark,
                                        contentDescription = null,
                                        tint = ForgeColors.AccentText,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.chat_empty_title),
                                    fontSize = ForgeType.Display,
                                    lineHeight = 30.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = ForgeColors.TextPrimary,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = stringResource(R.string.chat_hero_desc),
                                    fontSize = ForgeType.Body,
                                    lineHeight = 22.sp,
                                    color = ForgeColors.TextSecondary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.widthIn(max = 320.dp)
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                EmptyHintCard(
                                    icon = FmIcons.Terminal,
                                    title = stringResource(R.string.chat_chip_env_title),
                                    subtitle = stringResource(R.string.chat_chip_env_sub),
                                    onClick = { vm.updateComposerText(context.getString(R.string.chat_chip_env_prompt)) }
                                )
                                EmptyHintCard(
                                    icon = FmIcons.Files,
                                    title = stringResource(R.string.chat_chip_files_title),
                                    subtitle = stringResource(R.string.chat_chip_files_sub),
                                    onClick = { vm.updateComposerText(context.getString(R.string.chat_chip_files_prompt)) }
                                )
                                EmptyHintCard(
                                    icon = FmIcons.Mcp,
                                    title = stringResource(R.string.chat_chip_mcp_title),
                                    subtitle = stringResource(R.string.chat_chip_mcp_sub),
                                    onClick = { vm.updateComposerText(context.getString(R.string.chat_chip_mcp_prompt)) }
                                )
                            }
                            when {
                                needsKey -> EmptySetupBanner(
                                    text = stringResource(R.string.chat_add_key_cta),
                                    action = stringResource(R.string.nav_settings),
                                    onClick = { onOpenSettingsTab("PROVIDERS") }
                                )
                                needsSetup -> EmptySetupBanner(
                                    text = stringResource(R.string.chat_setup_lan_cta),
                                    action = stringResource(R.string.nav_settings),
                                    onClick = { onOpenSettingsTab("PROVIDERS") }
                                )
                                safTreeUri.isNullOrBlank() -> EmptySetupBanner(
                                    text = stringResource(R.string.chat_saf_not_connected),
                                    action = stringResource(R.string.chat_connect),
                                    onClick = onPickSafFolder
                                )
                            }
                        }
                    }
                } else {
                    val lastAssistantId = remember(visibleMessages) {
                        visibleMessages.lastOrNull { it.role == LlmRole.ASSISTANT.name }?.id
                    }
                    Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        if(historyPage.sessionId==session?.id && historyPage.hasOlder) item(key="history-load-older") {
                            TextButton(onClick={reading.follow=false;vm.loadOlderHistory()},modifier=Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.history_older,historyPage.start))
                            }
                        }
                        itemsIndexed(visibleMessages, key = { _, it -> it.id }) { idx, msg ->
                            val isUserMsg = msg.role == LlmRole.USER.name
                            val hasCards = msg.toolCardsJson.isNotBlank() && msg.toolCardsJson != "[]"
                            val isAssistantInterrupted = !isUserMsg && !msg.isStreaming && (
                                msg.isError ||
                                    msg.content.trimEnd().endsWith("*(stopped)*") ||
                                    msg.content.trimEnd().endsWith("*(остановлено)*") ||
                                    msg.content.trim() == com.forgemind.app.agent.AgentEngine.STOPPED_BEFORE_ANSWER ||
                                    (msg.content.isBlank() && !hasCards)
                                )
                            val isLastUserWithoutReply = isUserMsg && idx == visibleMessages.lastIndex
                            val isFinalAssistantInTurn = !isUserMsg && !msg.isStreaming && (
                                idx == visibleMessages.lastIndex ||
                                    visibleMessages[idx + 1].role == LlmRole.USER.name
                                )
                            val canRetry = !isAgentRunning && (isFinalAssistantInTurn || isAssistantInterrupted || isLastUserWithoutReply)
                            val canEdit = !isAgentRunning && (isUserMsg || (isFinalAssistantInTurn && msg.toolCallsJson == "[]"))
                            val switchInfo = branchView.switchInfoByMessageId[msg.id]

                            CompositionLocalProvider(LocalChatSearchQuery provides (if(showChatSearch) chatQuery else ""),
                                LocalChatSearchFocus provides (if(showChatSearch && chatTarget?.messageId == msg.id) chatTarget else null)) {
                            if (msg.excludedFromContext) Text(stringResource(R.string.chat_excluded_badge), color = ForgeColors.AccentAmber, fontSize = ForgeType.Caption)
                            ChatMessageBubble(
                                message = msg,
                                isSpeakingThis = isSpeakingTts && speakingMessageId == msg.id,
                                canRetry = canRetry,
                                canEdit = canEdit,
                                branchSwitch = switchInfo,
                                showActions = !msg.isStreaming,
                                isLastAssistant = msg.id == lastAssistantId,
                                providerLabel = msg.providerId?.let { providerLabels[it] },
                                onChangeModel = { showModelSheet = true },
                                onOpenApiJournal = { vm.openApiJournal(msg.sessionId) },
                                usageRecords=usageByMessage[msg.id].orEmpty(),
                                onOpenUsage={usageMessage=msg.id;showUsage=true},
                                onSelectBranch = { pKey, childId -> vm.selectMessageBranch(pKey, childId) },
                                onRetryClick = { vm.prepareRegeneration(msg) },
                                onBranchText = { text -> vm.prepareFragmentBranch(msg, text) },
                                onQuoteText = vm::quoteFragment,
                                onOpenThinking = {reading.follow=false;thinkingMessage=msg},
                                onExcludeContext = if(!msg.isStreaming && msg.role in setOf("USER", "ASSISTANT")) ({ vm.exclusionRequest.value = msg }) else null,
                                onEditClick = { editingMessage = msg },
                                onSpeakClick = { vm.speakMessage(msg.id, msg.content) },
                                onCopyText = { vm.showToast(it) },
                                onSaveAttachment = onSaveAttachment,
                                onRestoreSnapshot = { vm.restoreSnapshot(it) },
                                onError = { vm.showToast(it) }
                            )
                            }
                        }
                        item(key = "__bottom_anchor__") {
                            AnswerStartSpacer(reading, readingSettings.chatPinAnswerStart && isAgentRunning && !historyPage.hasNewer)
                        }
                        if(historyPage.sessionId==session?.id && historyPage.hasNewer) item(key="history-load-newer") {
                            TextButton(onClick={reading.follow=false;vm.loadNewerHistory()},modifier=Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.history_newer,historyPage.viewRows.size-historyPage.end))
                            }
                        }
                    }
                    ScrollToBottomFab(
                        visible = (!isAtBottom || historyPage.hasNewer) && visibleMessages.isNotEmpty(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 12.dp),
                        onClick = {
                            if(historyPage.hasNewer) {jumpToLatestHistory=true;vm.showLatestHistory()}
                            else scope.launch { reading.bottom() }
                        }
                    )
                    }
                    if (visibleMessages.isNotEmpty()) {
                        ChatReadingControls(
                            reading,
                            readingSettings.chatAutoFollow,
                            readingSettings.chatPinAnswerStart,
                            { follow, pin -> vm.saveAgentSettings(readingSettings.copy(chatAutoFollow = follow, chatPinAnswerStart = pin)) },
                            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            onJumpToStart={reading.follow=false;jumpToFirstHistory=true;vm.showFirstHistory()},
                            onPreviousPage=if(historyPage.hasOlder) ({vm.loadOlderHistory()}) else null,
                            onNextPage=if(historyPage.hasNewer) ({vm.loadNewerHistory()}) else null
                        )
                    }
                    }
                }
            }

            // Tool approval: a card right above the composer — the thumb is already there and the feed doesn't jump.
            val queuedHere = queuedAll.filter { it.sessionId == session?.id }
            if (queuedHere.isNotEmpty()) {
                QueuedInputsPanel(
                    items = queuedHere,
                    isAgentRunning = isAgentRunning,
                    onSendNow = { vm.sendQueuedNow(it) },
                    onEdit = { vm.editQueued(it) },
                    onRemove = { vm.removeQueued(it) }
                )
            }

            var dismissedCompactionStamp by remember(session?.id) { mutableStateOf(0L) }
            val latestCompaction = compressionEvents.lastOrNull { it.sessionId == session?.id && !it.restored }
            if (latestCompaction != null && latestCompaction.createdAt > dismissedCompactionStamp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp)
                        .clip(ForgeRadius.ShapeS)
                        .background(ForgeColors.SurfaceCard)
                        .border(1.dp, ForgeColors.BorderSubtle, ForgeRadius.ShapeS)
                        .clickable { showCompactConfirmDialog = true }
                        .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(
                            if (latestCompaction.automatic) R.string.chat_compacted_banner_auto_fmt else R.string.chat_compacted_banner_manual_fmt,
                            latestCompaction.before,
                            latestCompaction.after
                        ),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    ForgeIconButton(
                        icon = FmIcons.Close,
                        contentDescription = stringResource(R.string.action_close),
                        onClick = { dismissedCompactionStamp = latestCompaction.createdAt },
                        size = 28.dp,
                        iconSize = 14.dp
                    )
                }
            }
            AnimatedVisibility(
                visible = pendingApprovals.isNotEmpty(),
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(120))
            ) {
                pendingApprovals.firstOrNull()?.let { pending ->
                    PendingApprovalBanner(
                        approval = pending,
                        onAllow = { vm.resolveApproval(pending.id, true) },
                        onDeny = { vm.resolveApproval(pending.id, false) },
                        onEditArguments = { vm.updateApprovalArguments(pending.id, it) },
                        onRemember = { vm.rememberApproval(pending.id) }
                    )
                }
            }

            // Shown in every chat: the run waits for this answer even when another chat is open.
            pendingModelFallback?.let { pending ->
                val elsewhere = pending.sessionId != session?.id
                com.forgemind.app.ui.components.ModelFallbackBanner(
                    pending = pending,
                    onSwitch = { vm.resolveModelFallback(pending.id, true) },
                    onCancel = { vm.resolveModelFallback(pending.id, false) },
                    inOtherChat = elsewhere,
                    onOpenChat = if (elsewhere) ({ vm.selectSession(pending.sessionId) }) else null
                )
            }

            // "Now speaking" bar: speed + stop (replaces the header pills).
            AnimatedVisibility(
                visible = isSpeakingTts,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(120))
            ) {
                val speedLabel = if ((voiceSettings.ttsSpeed * 100f + 0.5f).toInt() % 10 == 0) {
                    String.format(java.util.Locale.US, "%.1f×", voiceSettings.ttsSpeed)
                } else {
                    String.format(java.util.Locale.US, "%.2f×", voiceSettings.ttsSpeed)
                }
                val speedDesc = stringResource(R.string.tts_speed_desc, speedLabel)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 4.dp)
                        .height(48.dp)
                        .clip(ForgeRadius.ShapeL)
                        .background(ForgeColors.SurfaceCard)
                        .padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        if (isTtsPaused) FmIcons.Pause else FmIcons.Speaker,
                        contentDescription = null,
                        tint = if (isTtsPaused) ForgeColors.AccentAmber else ForgeColors.AccentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(if (isTtsPaused) R.string.tts_paused_bar else R.string.tts_speaking_bar),
                        fontSize = ForgeType.Body,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(ForgeRadius.ShapeL)
                            .background(ForgeColors.SurfaceElevated)
                            .clickable(onClickLabel = speedDesc) { vm.cycleTtsSpeed() }
                            .semantics { contentDescription = speedDesc }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(speedLabel, fontFamily = MonoFont, fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                    }
                    ForgeIconButton(
                        icon = if (isTtsPaused) FmIcons.Play else FmIcons.Pause,
                        contentDescription = stringResource(if (isTtsPaused) R.string.tts_resume_speaking else R.string.tts_pause_speaking),
                        onClick = { vm.toggleTtsPause() },
                        active = isTtsPaused,
                        activeColor = ForgeColors.AccentAmber,
                        tint = if (isTtsPaused) ForgeColors.AccentAmber else ForgeColors.AccentText,
                        size = 40.dp,
                        iconSize = 20.dp
                    )
                    ForgeIconButton(
                        icon = FmIcons.Stop,
                        contentDescription = stringResource(R.string.tts_stop_speaking),
                        onClick = { vm.stopSpeaking() },
                        tint = ForgeColors.TextPrimary,
                        size = 40.dp,
                        iconSize = 18.dp
                    )
                }
            }

            // Composer: the only bordered element besides code blocks.
            val composerShape = ForgeRadius.ShapeL
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .clip(composerShape)
                    .background(ForgeColors.SurfaceDark)
                    .border(1.dp, ForgeColors.BorderSubtle, composerShape)
                    .padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 4.dp)
            ) {
                if (draftAttachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 6.dp, end = 6.dp, top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        draftAttachments.forEach { att ->
                            Row(
                                modifier = Modifier
                                    .height(32.dp)
                                    .clip(ForgeRadius.ShapeM)
                                    .background(ForgeColors.SurfaceElevated)
                                    .padding(start = 10.dp, end = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    FmIcons.Attach,
                                    contentDescription = null,
                                    tint = ForgeColors.TextSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${att.name} · ${formatBytes(att.sizeBytes)}",
                                    fontSize = ForgeType.Meta,
                                    color = ForgeColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 180.dp)
                                )
                                ForgeIconButton(
                                    icon = FmIcons.Close,
                                    contentDescription = stringResource(R.string.action_delete),
                                    onClick = { vm.removeDraftAttachment(att.id) },
                                    size = 28.dp,
                                    iconSize = 14.dp
                                )
                            }
                        }
                    }
                }

                if (commandMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 6.dp, top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            FmIcons.Terminal,
                            contentDescription = null,
                            tint = ForgeColors.AccentAmber,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.chat_cmd_mode_banner),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.AccentAmber,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        ForgeIconButton(
                            icon = FmIcons.Close,
                            contentDescription = stringResource(R.string.action_close),
                            onClick = { vm.setCommandMode(false) },
                            tint = ForgeColors.AccentAmber,
                            size = 26.dp,
                            iconSize = 14.dp
                        )
                    }
                }

                if (isRecording) {
                    val recTransition = rememberInfiniteTransition(label = "recPulse")
                    val recAlpha by recTransition.animateFloat(
                        initialValue = 0.35f,
                        targetValue = 1.0f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(550, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "recDotAlpha"
                    )
                    val smoothedAmp by animateFloatAsState(
                        targetValue = voiceAmplitude.coerceIn(0.06f, 1f),
                        animationSpec = tween(90),
                        label = "recAmp"
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .alpha(recAlpha)
                                .background(ForgeColors.DangerRed, CircleShape)
                        )
                        Text(stringResource(R.string.chat_recording), fontSize = ForgeType.Body, color = ForgeColors.TextPrimary)
                        LinearProgressIndicator(
                            progress = { smoothedAmp },
                            modifier = Modifier
                                .weight(1f)
                                .height(4.dp)
                                .clip(ForgeRadius.ShapeXS),
                            color = ForgeColors.TextPrimary,
                            trackColor = ForgeColors.SurfaceElevated
                        )
                    }
                }

                val inputHint = stringResource(R.string.chat_input_hint)
                BasicTextField(
                    value = composerText,
                    onValueChange = { vm.updateComposerText(it) },
                    textStyle = TextStyle(
                        fontFamily = InterFont,
                        fontSize = ForgeType.Body,
                        lineHeight = 22.sp,
                        color = ForgeColors.TextPrimary
                    ),
                    cursorBrush = SolidColor(ForgeColors.AccentText),
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .padding(horizontal = 12.dp, vertical = 11.dp)
                        .semantics { contentDescription = inputHint },
                    decorationBox = { inner ->
                        Box {
                            if (composerText.isEmpty()) {
                                Text(inputHint, fontSize = ForgeType.Body, lineHeight = 22.sp, color = ForgeColors.TextTertiary, maxLines = 1)
                            }
                            inner()
                        }
                    }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    ForgeIconButton(
                        icon = FmIcons.Add,
                        contentDescription = stringResource(R.string.chat_attach_desc),
                        onClick = { showAiAttachDialog = true },
                        size = 44.dp,
                        iconSize = 22.dp
                    )
                    ForgeIconButton(
                        icon = FmIcons.Terminal,
                        contentDescription = stringResource(R.string.chat_cmd_mode_desc),
                        onClick = { vm.setCommandMode(!commandMode) },
                        active = commandMode,
                        activeColor = ForgeColors.AccentAmber,
                        tint = if (commandMode) ForgeColors.AccentAmber else ForgeColors.TextSecondary,
                        size = 40.dp,
                        iconSize = 19.dp
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        val tickerEnabled = vm.edgeWorkspaceConfig.collectAsState().value.tickerEnabled
                        val turboDesc = stringResource(if (agentBrowserTurbo) R.string.turbo_toggle_turn_off else R.string.turbo_toggle_turn_on)
                        Row(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(ForgeRadius.ShapeM)
                                .background(ForgeColors.SurfaceElevated)
                                .clickable(onClickLabel = connSheetLabel) { showConnectionsSheet = true }
                                .semantics { contentDescription = connSheetLabel }
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                HeaderStatusDot(
                                    label = connSummary.sshText ?: "SSH",
                                    color = if (connSummary.sshText != null) connSummary.sshColor else ForgeColors.TextTertiary,
                                    hollow = connSummary.sshText == null || connSummary.sshHollow
                                )
                                connSummary.mcpText?.let { HeaderStatusDot(it, connSummary.mcpColor) }
                                HeaderStatusDot("SAF", ForgeColors.AccentEmerald, hollow = !connSummary.safOn)
                                Row(
                                    modifier = Modifier
                                        .clip(ForgeRadius.ShapeXS)
                                        .clickable(onClickLabel = turboDesc) { vm.toggleAgentBrowserTurbo() }
                                        .semantics(mergeDescendants = true) { contentDescription = turboDesc },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    val turboColor = if (agentBrowserTurbo) ForgeColors.AccentText else ForgeColors.TextTertiary
                                    Icon(
                                        FmIcons.Turbo,
                                        contentDescription = null,
                                        tint = turboColor,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = when {
                                            agentBrowserTurbo && openAiWindowsCount > 1 ->
                                                stringResource(R.string.turbo_status_fmt, openAiWindowsCount)
                                            else -> "Turbo"
                                        },
                                        fontSize = ForgeType.Caption,
                                        lineHeight = 16.sp,
                                        fontWeight = if (agentBrowserTurbo) FontWeight.SemiBold else FontWeight.Normal,
                                        color = turboColor,
                                        maxLines = 1
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .clip(ForgeRadius.ShapeXS)
                                        .clickable { vm.toggleAiTicker() },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    val tickerColor = if (tickerEnabled) ForgeColors.AccentCyan else ForgeColors.TextTertiary
                                    Icon(
                                        FmIcons.Ticker,
                                        contentDescription = stringResource(R.string.edge_ticker_title),
                                        tint = tickerColor,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.edge_ticker_short),
                                        fontSize = ForgeType.Caption,
                                        lineHeight = 16.sp,
                                        fontWeight = if (tickerEnabled) FontWeight.SemiBold else FontWeight.Normal,
                                        color = tickerColor,
                                        maxLines = 1
                                    )
                                }
                            }
                            Icon(
                                FmIcons.ChevronDown,
                                contentDescription = null,
                                tint = ForgeColors.TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    val isCommandDraft = commandMode || com.forgemind.app.ui.ChatTerminalCommand.extract(composerText) != null
                    val hasDraft = composerText.isNotBlank() || draftAttachments.isNotEmpty()
                    if (!(isAgentRunning && !isCommandDraft && hasDraft)) ForgeIconButton(
                        icon = if (isRecording) FmIcons.Stop else FmIcons.Mic,
                        contentDescription = stringResource(R.string.chat_voice_input_desc),
                        onClick = onRequestVoiceRecord,
                        active = isRecording,
                        activeColor = ForgeColors.DangerRed,
                        tint = if (isRecording) ForgeColors.DangerRed else ForgeColors.TextSecondary,
                        size = 44.dp,
                        iconSize = 20.dp
                    )
                    if (isAgentRunning && !isCommandDraft && hasDraft) {
                        // Agent is busy and the user typed something: both ways to send are visible.
                        ForgeActionPill(
                            text = stringResource(R.string.queue_send_after),
                            icon = FmIcons.Clock,
                            onClick = { vm.sendMessage(mode = QueuedInputMode.AFTER_RUN) },
                            minHeight = 44.dp
                        )
                        ForgeFilledButton(
                            text = stringResource(R.string.queue_send_now),
                            icon = FmIcons.ArrowUp,
                            onClick = { vm.sendMessage(mode = QueuedInputMode.NEXT_STEP) }
                        )
                        ForgeIconButton(
                            icon = FmIcons.Stop,
                            contentDescription = stringResource(R.string.action_stop_full),
                            onClick = { vm.stopAgent() },
                            tint = ForgeColors.DangerRed,
                            size = 44.dp,
                            iconSize = 20.dp
                        )
                    } else if (isAgentRunning && !isCommandDraft) {
                        val stopDesc = stringResource(R.string.action_stop_full)
                        Row(
                            modifier = Modifier
                                .height(44.dp)
                                .clip(ForgeRadius.ShapeL)
                                .background(ForgeColors.DangerRed.copy(alpha = 0.14f))
                                .clickable(onClickLabel = stopDesc) { vm.stopAgent() }
                                .padding(start = 14.dp, end = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(FmIcons.Stop, contentDescription = null, tint = ForgeColors.DangerRed, modifier = Modifier.size(16.dp))
                            Text(
                                stringResource(R.string.action_stop),
                                fontSize = ForgeType.Body,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.DangerRed
                            )
                        }
                    } else {
                        val canSend = composerText.isNotBlank() || draftAttachments.isNotEmpty()
                        val sendDesc = stringResource(if (isCommandDraft) R.string.chat_review_command_desc else R.string.action_send)
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(if (canSend) ForgeColors.AccentFill else ForgeColors.SurfaceElevated)
                                .clickable(enabled = canSend, role = Role.Button, onClickLabel = sendDesc) { vm.sendMessage() }
                                .semantics { contentDescription = sendDesc },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                FmIcons.ArrowUp,
                                contentDescription = null,
                                tint = if (canSend) Color.White else ForgeColors.TextDisabled,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    pendingChatCommand?.let { ChatCommandConfirmDialog(it, vm::confirmChatCommand, vm::dismissChatCommand) }

    if (showModelSheet) {
        ModelPickerBottomSheet(
            currentProviderId = activeProvId,
            currentModelId = session?.modelId ?: activeProvCfg.modelId,
            providerConfigs = providerConfigs,
            hiddenBuiltInProviders = hiddenBuiltInProviders,
            providerHealth = providerHealth,
            scannedModels = scannedModels,
            favoriteModels = favoriteModels,
            onScanModels = { cfg, cb -> vm.scanModelsForProvider(cfg, cb) },
            onToggleFavorite = { provId, modelId -> vm.toggleFavoriteModel(provId, modelId) },
            onUpdateReasoningEffort = { provId, effort -> vm.updateReasoningEffort(provId, effort) },
            onSetContextAuto = { provId, modelId -> vm.setModelContextWindowAuto(provId, modelId) },
            onSetContextManual = { provId, modelId, tokens -> vm.setModelContextWindowManual(provId, modelId, tokens) },
            onSelectModel = { provId, modelId ->
                vm.updateSessionModel(provId, modelId)
                showModelSheet = false
            },
            onOpenSettings = {
                showModelSheet = false
                onOpenSettingsTab("PROVIDERS")
            },
            onDismiss = { showModelSheet = false }
        )
    }

    if (showConnectionsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showConnectionsSheet = false },
            containerColor = ForgeColors.SurfaceDark,
            scrimColor = ForgeColors.Scrim,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(vertical = 9.dp)
                        .size(width = 32.dp, height = 4.dp)
                        .background(ForgeColors.BorderHighlight, ForgeRadius.ShapeXS)
                )
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.conn_sheet_title),
                        fontSize = ForgeType.Title,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        showConnectionsSheet = false
                        onOpenSettingsTab("__ROOT__")
                    }) {
                        Text(stringResource(R.string.nav_settings), fontWeight = FontWeight.SemiBold)
                    }
                }
                // Model row → model sheet
                val sheetModel = (session?.modelId ?: activeProvCfg.modelId).substringAfterLast('/')
                val sheetProv = activeProvCfg.resolvedDisplayName(context)
                ConnectionSheetRow(
                    icon = FmIcons.AiSpark,
                    title = sheetModel,
                    subtitle = sheetProv,
                    onClick = {
                        showConnectionsSheet = false
                        showModelSheet = true
                    }
                ) {
                    StatusDot(
                        color = resolveProviderStatusDotColor(
                            config = activeProvCfg,
                            activeProviderId = activeProvId,
                            providerHealth = providerHealth
                        ) ?: ForgeColors.AccentAmber
                    )
                }
                // Turbo: switch + (i) with the full description
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .padding(start = 16.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(ForgeColors.AccentTint, ForgeRadius.ShapeS),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(FmIcons.Turbo, contentDescription = null, tint = ForgeColors.AccentText, modifier = Modifier.size(20.dp))
                    }
                    Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(stringResource(R.string.turbo_row_title), fontSize = ForgeType.Body, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary, maxLines = 1)
                        Text(
                            text = stringResource(R.string.turbo_row_sub, agentBrowserTabs.size),
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ForgeIconButton(
                        icon = FmIcons.Info,
                        contentDescription = stringResource(R.string.turbo_info_desc),
                        onClick = { showTurboInfoDialog = true },
                        size = 44.dp,
                        iconSize = 20.dp
                    )
                    Switch(
                        checked = agentBrowserTurbo,
                        onCheckedChange = { vm.toggleAgentBrowserTurbo() },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = ForgeColors.AccentFill,
                            checkedBorderColor = Color.Transparent,
                            uncheckedThumbColor = ForgeColors.TextSecondary,
                            uncheckedTrackColor = ForgeColors.SurfaceElevated,
                            uncheckedBorderColor = ForgeColors.BorderHighlight
                        )
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    thickness = 1.dp,
                    color = ForgeColors.Divider
                )
                // Every contour with its own actions: MCP toggles/tests, SSH test, SAF, Termux, MCP host.
                ConnectionStatusStrip(
                    mcpServers = mcpServers,
                    sshProfiles = sshProfiles,
                    connectedSshIds = connectedSshIds,
                    safTreeUri = safTreeUri,
                    isTermuxIntentReady = remember { vm.isTermuxIntentReady() },
                    decodeTools = { vm.decodeMcpTools(it) },
                    expanded = true,
                    onExpandedChange = { if (!it) showConnectionsSheet = false },
                    sshReachability = sshReachability,
                    mcpHostSettings = mcpHostSettings,
                    mcpHostRuntime = mcpHostRuntime,
                    onRefreshAll = { vm.refreshConnectionIndicators() },
                    onToggleMcp = { srv, enabled -> vm.toggleMcpServer(srv, enabled) },
                    onTestMcp = { id -> vm.testMcpServer(id) },
                    onTestSsh = { prof -> vm.testSshConnection(prof) { res -> vm.showToast(res) } },
                    onOpenSettings = {
                        showConnectionsSheet = false
                        onOpenSettingsTab("__ROOT__")
                    }
                )
            }
        }
    }

    val teamParent by vm.teamWorkspaceSession.collectAsState()
    teamParent?.takeIf { it==currentSession?.id }?.let { TeamWorkspaceDialog(vm,it) }
    if (showAssistants) AssistantProfilesDialog(vm) { showAssistants = false }
    if (showMemory) MemoryManagerDialog(vm) { showMemory = false }
    KnowledgeManagerDialog(vm)

    if (showCompactConfirmDialog && session != null) {
        val inheritedLimit = com.forgemind.app.data.memory.AssistantPolicy.historyLimit(-1,
            assistantProfiles.firstOrNull { it.id == session.assistantId }?.historyMessageLimit, activeProvCfg.historyMessageLimit)
        val effectiveDialogLimit = com.forgemind.app.agent.ContextHistoryPolicy.effectiveLimit(session.historyMessageLimit, inheritedLimit)
        val contextSelection = com.forgemind.app.agent.ContextHistoryPolicy.select(
            com.forgemind.app.agent.ContextExclusionPolicy.eligible(historyPage.branch.activeMessages).filter { it.orderIndex >= session.compactedUpToOrder },
            effectiveDialogLimit,false,contextSettings.keepRecentToolResults)
        val recentTools=contextSelection.messages.filter {it.role=="TOOL"}.takeLast(contextSettings.keepRecentToolResults.coerceIn(1,100)).map {it.id}.toSet()
        val longIds=historyPage.fullHeaders.filter {it.longContent}.map {it.graph.id}.toSet()
        val foldedCount=if(contextSettings.preserveFullHistoryPrefix || !contextSettings.collapseOldToolResults) 0 else
            contextSelection.messages.count {it.role=="TOOL" && it.id !in recentTools && it.id in longIds}
        ContextControlsDialog(
            session = session,
            contextWindow = contextWindow,
            reserve = activeProvCfg.maxTokens.coerceAtLeast(0),
            inheritedLimit = inheritedLimit,
            preserveFullHistoryPrefix = contextSettings.preserveFullHistoryPrefix,
            checkpoints = checkpoints,
            busy = compactionBusy,
            agentBusy = isAgentRunning,
            omitted = contextSelection.omittedMessages,
            folded = foldedCount,
            compactionHistory = compressionEvents.filter { it.sessionId == session.id },
            autoCompactionPaused = session.id in compactionFailures,
            databaseMode = chatArchiveContext.databaseMode,
            onLimit = vm::updateChatHistoryLimit,
            onCompact = vm::compactContextNow,
            onArchive = vm::archiveContextNow,
            onUndo = vm::undoCompaction,
            onCancel = vm::cancelCompaction,
            onDismiss = { showCompactConfirmDialog = false }
        )
    }

    if (showTurboInfoDialog) {
        AlertDialog(
            onDismissRequest = { showTurboInfoDialog = false },
            title = {
                Text(
                    stringResource(R.string.turbo_info_title),
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val statusTint = if (agentBrowserTurbo) ForgeColors.AccentAmber else ForgeColors.TextSecondary
                    Surface(
                        color = statusTint.copy(alpha = 0.14f),
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, statusTint.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(
                                if (agentBrowserTurbo) R.string.turbo_info_status_on else R.string.turbo_info_status_off
                            ),
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.SemiBold,
                            color = if (agentBrowserTurbo) ForgeColors.AccentAmber else ForgeColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                    if (agentBrowserTabs.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.browser_ai_windows_fmt, agentBrowserTabs.size),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.AccentEmerald
                            )
                            agentBrowserTabs.forEach { tab ->
                                val label = tab.title.ifBlank { tab.url.ifBlank { stringResource(R.string.browser_empty_tab_label) } }
                                Text(
                                    text = "• [${tab.id}${if (tab.isActive) "*" else ""}] $label",
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.turbo_info_body),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextPrimary,
                        lineHeight = 17.sp
                    )
                }
            },
            confirmButton = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = {
                        showTurboInfoDialog = false
                        vm.setAgentBrowserMode(true)
                        vm.selectSection(AppSection.PREVIEW)
                    }) {
                        Text(stringResource(R.string.turbo_open_agent_browser), fontSize = ForgeType.Caption, maxLines = 1)
                    }
                    Button(
                        onClick = { vm.toggleAgentBrowserTurbo() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (agentBrowserTurbo) ForgeColors.SurfaceElevated else ForgeColors.AccentAmber
                        )
                    ) {
                        Text(
                            stringResource(
                                if (agentBrowserTurbo) R.string.turbo_toggle_turn_off else R.string.turbo_toggle_turn_on
                            ),
                            fontSize = ForgeType.Caption,
                            maxLines = 1,
                            color = if (agentBrowserTurbo) ForgeColors.TextPrimary else Color.Black
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showTurboInfoDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    promptDialogSession?.takeIf {it.id==currentSession?.id}?.let { targetSession ->
        ChatInstructionsDialog(vm,targetSession) {promptDialogSession=null}
    }

    if (showAiAttachDialog) {
        AiHomeAttachDialog(
            vm = vm,
            safTreeUri = safTreeUri,
            onPickSource = { source ->
                showAiAttachDialog = false
                onPickAttachmentSource(source)
            },
            onPickFromDevice = {
                showAiAttachDialog = false
                onPickAttachments()
            },
            onPickSafFolder = {
                showAiAttachDialog = false
                onPickSafFolder()
            },
            onDismiss = { showAiAttachDialog = false }
        )
    }

    editingMessage?.let { targetMsg ->
        var draftText by remember(targetMsg.id) { mutableStateOf(targetMsg.content) }
        AlertDialog(
            onDismissRequest = { editingMessage = null },
            title = { Text(stringResource(R.string.chat_edit_msg_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        placeholder = { Text(stringResource(R.string.chat_edit_msg_hint)) },
                        minLines = 3,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(R.string.chat_edit_msg_note),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        enabled = draftText.isNotBlank(),
                        onClick = {
                            vm.editConversationMessage(targetMsg, draftText, resend = false)
                            editingMessage = null
                        }
                    ) { Text(stringResource(R.string.action_save), fontSize = ForgeType.Caption) }
                    Button(
                        enabled = draftText.isNotBlank() && !isAgentRunning && targetMsg.role == "USER",
                        onClick = {
                            vm.editConversationMessage(targetMsg, draftText, resend = true)
                            editingMessage = null
                        }
                    ) { Text(stringResource(R.string.chat_and_send), fontSize = ForgeType.Caption) }
                }
            },
            dismissButton = {
                TextButton(onClick = { editingMessage = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

@Composable
private fun AiHomeAttachDialog(
    vm: MainViewModel,
    safTreeUri: String?,
    onPickSource: (AttachmentPickSource) -> Unit,
    onPickFromDevice: () -> Unit,
    onPickSafFolder: () -> Unit,
    onDismiss: () -> Unit
) {
    val sshProfiles by vm.sshProfiles.collectAsState()
    val hasSaf = !safTreeUri.isNullOrBlank()
    var activeEnv by remember {
        mutableStateOf(WorkspaceEnvType.INTERNAL)
    }
    var activeSshId by remember { mutableStateOf<String?>(null) }
    var currentPath by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<WorkspaceFileItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var attachedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var filterState by remember { mutableStateOf(FileListFilterState()) }

    val filteredItems = remember(items, filterState) {
        FileBrowserFilterEngine.apply(items, filterState)
    }

    LaunchedEffect(activeEnv, currentPath, activeSshId) {
        loading = true
        errorMsg = null
        vm.listFilesForAttachPicker(activeEnv, currentPath, activeSshId).fold(
            onSuccess = { items = it },
            onFailure = {
                items = emptyList()
                errorMsg = it.message
            }
        )
        loading = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 670.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.chat_files_dialog_title),
                        fontSize = ForgeType.Title,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary
                    )
                    ForgeIconButton(
                        icon = FmIcons.Close,
                        contentDescription = stringResource(R.string.action_cancel),
                        tint = ForgeColors.TextSecondary,
                        size = 30.dp,
                        iconSize = 16.dp,
                        onClick = onDismiss
                    )
                }

                // 6-category attachment source chooser (Document, Image, Video, Camera, Folder, Network Drive)
                AttachmentSourcePickerGrid(
                    onPickSource = onPickSource,
                    sshProfiles = sshProfiles,
                    onSelectSshProfile = { sshId ->
                        activeEnv = WorkspaceEnvType.TERMUX_SSH
                        activeSshId = sshId
                        currentPath = ""
                    },
                    compact = true
                )

                HorizontalDivider(color = ForgeColors.BorderSubtle)

                // Browsable workspace/phone/SAF/SSH tabs
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = activeEnv == WorkspaceEnvType.INTERNAL,
                        onClick = {
                            activeEnv = WorkspaceEnvType.INTERNAL
                            activeSshId = null
                            currentPath = ""
                        },
                        label = { Text(stringResource(R.string.env_internal), fontSize = ForgeType.Caption) }
                    )
                    FilterChip(
                        selected = activeEnv == WorkspaceEnvType.DEVICE_STORAGE,
                        onClick = {
                            activeEnv = WorkspaceEnvType.DEVICE_STORAGE
                            activeSshId = null
                            currentPath = ""
                        },
                        label = { Text(stringResource(R.string.env_device_storage), fontSize = ForgeType.Caption) }
                    )
                    FilterChip(
                        selected = activeEnv == WorkspaceEnvType.SAF,
                        onClick = {
                            if (!hasSaf) {
                                onPickSafFolder()
                            } else {
                                activeEnv = WorkspaceEnvType.SAF
                                activeSshId = null
                                currentPath = ""
                            }
                        },
                        label = {
                            Text(
                                if (hasSaf) stringResource(R.string.env_saf_short) else stringResource(R.string.chat_select_folder),
                                fontSize = ForgeType.Caption
                            )
                        }
                    )
                    sshProfiles.filter { it.enabled }.forEach { prof ->
                        FilterChip(
                            selected = activeEnv == WorkspaceEnvType.TERMUX_SSH && activeSshId == prof.id,
                            onClick = {
                                activeEnv = WorkspaceEnvType.TERMUX_SSH
                                activeSshId = prof.id
                                currentPath = ""
                            },
                            label = { Text(prof.name, fontSize = ForgeType.Caption) }
                        )
                    }
                }

                // Sort & filter controls inside the attach browser
                FileSortFilterBar(
                    state = filterState,
                    onStateChange = { filterState = it },
                    totalCount = items.size,
                    visibleCount = filteredItems.size,
                    compact = true
                )

                if (currentPath.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(
                            onClick = {
                                val trimmed = currentPath.trimEnd('/')
                                currentPath = if (trimmed.contains('/')) trimmed.substringBeforeLast('/') else ""
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(FmIcons.Back, stringResource(R.string.action_up), modifier = Modifier.size(16.dp))
                        }
                        Text(
                            currentPath,
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (loading) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    }
                } else if (errorMsg != null) {
                    Text(errorMsg.orEmpty(), fontSize = ForgeType.Caption, color = ForgeColors.DangerRed)
                } else if (items.isEmpty()) {
                    Text(
                        stringResource(R.string.chat_folder_empty_ai),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary,
                        modifier = Modifier.padding(vertical = 10.dp)
                    )
                } else if (filteredItems.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            stringResource(R.string.file_filter_empty_match),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { filterState = filterState.clearFiltersOnly() }) {
                            Text(stringResource(R.string.file_filter_reset), fontSize = ForgeType.Caption)
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(filteredItems, key = { "${it.envType.id}:${it.sshServerId ?: ""}:${it.path}" }) { item ->
                            val key = "${item.envType.id}:${item.sshServerId ?: ""}:${item.path}"
                            val picked = key in attachedKeys
                            val metaLine = formatWorkspaceItemMetadata(item, filterState.sortField)
                            val (rowIcon, rowTint) = run {
                                when {
                                    picked -> FmIcons.CheckCircle to ForgeColors.AccentEmerald
                                    item.isDirectory -> FmIcons.Files to ForgeColors.AccentAmber
                                    else -> {
                                        val ext = item.name.substringAfterLast('.', "").lowercase()
                                        when (ext) {
                                            "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "json", "xml",
                                            "sh", "bash", "yaml", "yml", "toml", "gradle", "sql", "html", "css",
                                            "c", "cpp", "h", "hpp", "rs", "go" -> FmIcons.FileCode to ForgeColors.AccentBlue
                                            "md", "markdown", "txt", "log", "csv", "conf", "ini", "properties",
                                            "doc", "docx", "odt", "rtf", "xls", "xlsx", "ods", "ppt", "pptx", "odp" ->
                                                FmIcons.FileDoc to ForgeColors.AccentCyan
                                            "png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "heic", "heif" ->
                                                FmIcons.FileImage to ForgeColors.AccentEmerald
                                            "mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v" ->
                                                FmIcons.FileVideo to Color(0xFFC084FC)
                                            "pdf" -> FmIcons.FilePdf to Color(0xFFF87171)
                                            "zip", "tar", "gz", "tgz", "7z", "rar", "apk" ->
                                                FmIcons.Archive to ForgeColors.AccentAmber
                                            "mp3", "wav", "ogg", "m4a", "flac", "aac" ->
                                                FmIcons.FileAudio to Color(0xFFA78BFA)
                                            else -> Icons.AutoMirrored.Rounded.InsertDriveFile to ForgeColors.AccentBlue
                                        }
                                    }
                                }
                            }
                            Surface(
                                color = if (picked) ForgeColors.AccentBlue.copy(alpha = 0.16f) else ForgeColors.SurfaceElevated,
                                shape = ForgeRadius.ShapeS,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (item.isDirectory) {
                                            currentPath = item.path
                                        } else {
                                            vm.attachWorkspaceItemInChat(item)
                                            attachedKeys = attachedKeys + key
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .background(rowTint.copy(alpha = 0.14f), ForgeRadius.ShapeS),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = rowIcon,
                                            contentDescription = null,
                                            tint = rowTint,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            item.name,
                                            fontSize = ForgeType.Meta,
                                            fontWeight = if (item.isDirectory) FontWeight.Medium else FontWeight.Normal,
                                            color = ForgeColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (metaLine.isNotEmpty()) {
                                            Text(
                                                text = metaLine,
                                                fontSize = ForgeType.Caption,
                                                color = ForgeColors.TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (item.isDirectory) {
                                        ForgeIconButton(
                                            icon = if (picked) FmIcons.CheckCircle else FmIcons.Attach,
                                            contentDescription = stringResource(R.string.file_picker_attach_folder_desc),
                                            tint = if (picked) ForgeColors.AccentEmerald else ForgeColors.AccentBlue,
                                            size = 28.dp,
                                            iconSize = 15.dp,
                                            onClick = {
                                                vm.attachWorkspaceFolderInChat(item, switchToChat = false)
                                                attachedKeys = attachedKeys + key
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = ForgeColors.BorderSubtle)

                // Footer actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onPickFromDevice,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(FmIcons.Upload, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            stringResource(R.string.chat_from_phone_to_home),
                            fontSize = ForgeType.Caption,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.action_done), fontSize = ForgeType.Caption)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatDrawerContent(
    activeSessions: List<ChatSessionEntity>,
    archivedSessions: List<ChatSessionEntity>,
    folders: List<ChatFolderEntity>,
    searchResults: List<ChatSessionEntity>,
    searchHits: Map<String, com.forgemind.app.data.model.ChatSearchHit>,
    searchBusy: Boolean,
    currentSessionId: String?,
    onSearchQuery: (String) -> Unit,
    onNewChat: (String?) -> Unit,
    onSelectSession: (String) -> Unit,
    onCreateFolder: (String, String?, String) -> Unit,
    onUpdateFolder: (String, String, String?, String) -> Unit,
    onDeleteFolder: (String, Boolean) -> Unit,
    onOpenFolderMemory: (String) -> Unit,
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
    var showArchiveTab by remember { mutableStateOf(false) }
    var selectedFolderId by remember { mutableStateOf<String?>(null) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var renameFolderTarget by remember { mutableStateOf<ChatFolderEntity?>(null) }
    var deleteFolderTarget by remember { mutableStateOf<ChatFolderEntity?>(null) }
    var deleteFolderMemoryCount by remember { mutableIntStateOf(0) }
    val selectedFolder = remember(folders, selectedFolderId) {
        folders.firstOrNull { it.id == selectedFolderId }
    }
    LaunchedEffect(selectedFolderId, folders) {
        if (selectedFolderId != null && folders.none { it.id == selectedFolderId }) {
            selectedFolderId = null
        }
    }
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

    val selectedFolderIds = remember(folders, selectedFolderId) { selectedFolderId?.let { com.forgemind.app.data.db.FolderHierarchy.descendants(it, folders) }.orEmpty() }
    val baseList = when {
        query.isNotBlank() -> searchResults
        showArchiveTab -> archivedSessions
        selectedFolderId != null -> activeSessions.filter { it.folderId?.let(selectedFolderIds::contains) == true }
        else -> activeSessions
    }

    fun exitMultiSelect() {
        multiSelectMode = false
        selectedIds = emptySet()
    }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .padding(12.dp)
    ) {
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
                        val allIds = baseList.map { it.id }.toSet()
                        selectedIds = if (selectedIds.containsAll(allIds) && allIds.isNotEmpty()) {
                            emptySet()
                        } else {
                            allIds
                        }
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
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                        onClick = { showNewFolderDialog = true },
                        size = 34.dp,
                        iconSize = 17.dp
                    )
                    ForgeIconButton(
                        icon = FmIcons.Add,
                        contentDescription = stringResource(R.string.floating_new_chat),
                        onClick = { onNewChat(selectedFolderId) },
                        active = true,
                        activeColor = ForgeColors.AccentBlue,
                        tint = ForgeColors.AccentBlue,
                        size = 34.dp,
                        iconSize = 18.dp
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                onSearchQuery(it)
            },
            placeholder = { Text(stringResource(R.string.drawer_search_chats), fontSize = ForgeType.Meta) },
            leadingIcon = { Icon(FmIcons.Search, null, modifier = Modifier.size(18.dp)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = !showArchiveTab && selectedFolderId == null,
                onClick = {
                    showArchiveTab = false
                    selectedFolderId = null
                },
                label = { Text(stringResource(R.string.drawer_tab_all, activeSessions.size), fontSize = ForgeType.Caption) }
            )
            FilterChip(
                selected = showArchiveTab,
                onClick = {
                    showArchiveTab = true
                    selectedFolderId = null
                },
                leadingIcon = { Icon(FmIcons.Archive, null, modifier = Modifier.size(14.dp)) },
                label = { Text(stringResource(R.string.drawer_tab_archive, archivedSessions.size), fontSize = ForgeType.Caption) }
            )
            folders.forEach { folder ->
                FilterChip(
                    selected = !showArchiveTab && selectedFolderId == folder.id,
                    onClick = {
                        showArchiveTab = false
                        selectedFolderId = folder.id
                    },
                    leadingIcon = { Icon(FmIcons.Files, null, modifier = Modifier.size(14.dp), tint = chatFolderTint(folder.colorHex)) },
                    label = { Text(com.forgemind.app.data.db.FolderHierarchy.path(folder.id, folders), fontSize = ForgeType.Caption) }
                )
            }
        }

        if (!showArchiveTab && selectedFolder != null && !multiSelectMode) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ForgeColors.SurfaceCard, ForgeRadius.ShapeS)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = com.forgemind.app.data.db.FolderHierarchy.path(selectedFolder.id, folders),
                    fontSize = ForgeType.Caption,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.AccentBlue,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(
                        onClick = { onOpenFolderMemory(selectedFolder.id) },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            FmIcons.Memory,
                            contentDescription = stringResource(R.string.drawer_folder_memory),
                            tint = ForgeColors.AccentBlue,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = { renameFolderTarget = selectedFolder },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            FmIcons.Edit,
                            contentDescription = stringResource(R.string.folder_edit_title),
                            tint = ForgeColors.TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = { deleteFolderTarget = selectedFolder },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            FmIcons.Delete,
                            contentDescription = stringResource(R.string.drawer_folder_delete),
                            tint = ForgeColors.DangerRed,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = ForgeColors.BorderSubtle, modifier = Modifier.padding(vertical = 8.dp))

        if (query.isNotBlank()) Text(if (searchBusy) stringResource(R.string.chat_drawer_searching) else stringResource(R.string.chat_drawer_found_fmt, baseList.size), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(baseList, key = { it.id }) { s ->
                val checked = s.id in selectedIds
                DrawerSessionRow(
                    session = s,
                    isSelected = s.id == currentSessionId,
                    multiSelectMode = multiSelectMode,
                    isChecked = checked,
                    folders = folders,
                    onClick = {
                        if (multiSelectMode) {
                            selectedIds = if (checked) selectedIds - s.id else selectedIds + s.id
                        } else {
                            onSelectSession(s.id)
                        }
                    },
                    onLongPress = {
                        if (!multiSelectMode) {
                            multiSelectMode = true
                        }
                        selectedIds = selectedIds + s.id
                    },
                    onTogglePin = { onTogglePin(s.id, !s.isPinned) },
                    onToggleArchive = { onToggleArchive(s.id, !s.isArchived) },
                    onAssignFolder = { fid -> onAssignFolder(s.id, fid) },
                    onEditInstruction = { onEditInstruction(s) },
                    onDelete = { onDeleteSession(s.id) }
                )
                if (query.isNotBlank()) searchHits[s.id]?.let { hit ->
                    CompositionLocalProvider(LocalChatSearchQuery provides query.trim()) {
                        Text(highlightChatText(androidx.compose.ui.text.AnnotatedString(hit.excerpt)), maxLines = 3,
                            fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary,
                            modifier = Modifier.fillMaxWidth().clickable { onSelectSession(s.id) }.padding(horizontal = 14.dp, vertical = 6.dp))
                    }
                }
            }
        }

        HorizontalDivider(color = ForgeColors.BorderSubtle, modifier = Modifier.padding(vertical = 8.dp))

        if (multiSelectMode) {
            val hasSelection = selectedIds.isNotEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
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
                            onBatchArchive(ids, !showArchiveTab)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            if (showArchiveTab) FmIcons.Unarchive else FmIcons.Archive,
                            null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            stringResource(if (showArchiveTab) R.string.drawer_unarchive else R.string.drawer_batch_archive),
                            fontSize = ForgeType.Caption,
                            maxLines = 1
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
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

    if (showNewFolderDialog) {
        FolderEditorDialog(title = stringResource(R.string.drawer_new_folder_title), folders = folders,
            initialParentId = selectedFolderId, onDismiss = { showNewFolderDialog = false },
            onSave = { name, parent, color -> onCreateFolder(name, parent, color); showNewFolderDialog = false })
    }
    renameFolderTarget?.let { target ->
        FolderEditorDialog(title = stringResource(R.string.folder_edit_title), folders = folders, editing = target,
            onDismiss = { renameFolderTarget = null },
            onSave = { name, parent, color -> onUpdateFolder(target.id, name, parent, color); renameFolderTarget = null })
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
                    Text(
                        text = stringResource(R.string.folder_delete_children_kept),
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextSecondary
                    )
                    if (deleteFolderMemoryCount > 0) {
                        Text(
                            text = stringResource(R.string.drawer_folder_delete_memory_count, deleteFolderMemoryCount),
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.TextPrimary
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { keepMemoryForReview = !keepMemoryForReview }
                        ) {
                            Checkbox(
                                checked = keepMemoryForReview,
                                onCheckedChange = { keepMemoryForReview = it }
                            )
                            Text(
                                text = stringResource(R.string.drawer_folder_delete_keep_memory_global),
                                fontSize = ForgeType.Meta,
                                color = ForgeColors.TextPrimary
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteFolder(target.id, keepMemoryForReview && deleteFolderMemoryCount > 0)
                        if (selectedFolderId == target.id) selectedFolderId = null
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
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    Text(
                        stringResource(R.string.drawer_batch_app_folder_header),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextSecondary
                    )
                    TextButton(onClick = {
                        val ids = selectedIds
                        showBatchFolderDialog = false
                        exitMultiSelect()
                        onBatchAssignFolder(ids, null)
                    }) { Text(stringResource(R.string.label_no_folder)) }
                    folders.forEach { f ->
                        TextButton(onClick = {
                            val ids = selectedIds
                            showBatchFolderDialog = false
                            exitMultiSelect()
                            onBatchAssignFolder(ids, f.id)
                        }) {
                            Icon(FmIcons.Files, null, modifier = Modifier.size(15.dp), tint = ForgeColors.AccentBlue)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(com.forgemind.app.data.db.FolderHierarchy.path(f.id, folders))
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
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
                        ) { Icon(FmIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBatchFolderDialog = false }) { Text(stringResource(R.string.action_close)) }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerSessionRow(
    session: ChatSessionEntity,
    isSelected: Boolean,
    multiSelectMode: Boolean = false,
    isChecked: Boolean = false,
    folders: List<ChatFolderEntity>,
    onClick: () -> Unit,
    onLongPress: () -> Unit = {},
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onAssignFolder: (String?) -> Unit,
    onEditInstruction: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    var folderDialog by remember { mutableStateOf(false) }

    val rowHighlight = when {
        multiSelectMode && isChecked -> ForgeColors.AccentBlue.copy(alpha = 0.22f)
        isSelected -> ForgeColors.AccentBlue.copy(alpha = 0.14f)
        else -> Color.Transparent
    }

    Surface(
        color = rowHighlight,
        shape = ForgeRadius.ShapeS,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(ForgeRadius.ShapeS)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (multiSelectMode) {
                Checkbox(
                    checked = isChecked,
                    onCheckedChange = { onClick() },
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
            } else if (session.isPinned) {
                Icon(
                    FmIcons.Pin,
                    null,
                    tint = ForgeColors.AccentAmber,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                val localizedTitle = if (
                    session.title.equals("Новый чат", ignoreCase = true) ||
                    session.title.equals("New chat", ignoreCase = true)
                ) {
                    stringResource(R.string.floating_new_chat)
                } else session.title
                Text(
                    text = localizedTitle,
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = session.modelId.substringAfterLast('/'),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    maxLines = 1
                )
            }
            if (!multiSelectMode) {
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(28.dp)) {
                        Icon(FmIcons.More, null, tint = ForgeColors.TextSecondary, modifier = Modifier.size(16.dp))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.drawer_chat_instruction)) },
                            leadingIcon = {
                                Icon(
                                    FmIcons.Instruction,
                                    null,
                                    tint = if (!session.customSystemPrompt.isNullOrBlank()) {
                                        ForgeColors.AccentBlue
                                    } else {
                                        ForgeColors.TextPrimary
                                    }
                                )
                            },
                            onClick = {
                                menuOpen = false
                                onEditInstruction()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (session.isPinned) stringResource(R.string.drawer_unpin) else stringResource(R.string.drawer_pin)) },
                            leadingIcon = { Icon(FmIcons.Pin, null) },
                            onClick = {
                                menuOpen = false
                                onTogglePin()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.drawer_move_folder)) },
                            leadingIcon = { Icon(FmIcons.Files, null) },
                            onClick = {
                                menuOpen = false
                                folderDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (session.isArchived) stringResource(R.string.drawer_unarchive) else stringResource(R.string.drawer_archive)) },
                            leadingIcon = { Icon(if (session.isArchived) FmIcons.Unarchive else FmIcons.Archive, null) },
                            onClick = {
                                menuOpen = false
                                onToggleArchive()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed) },
                            leadingIcon = { Icon(FmIcons.Delete, null, tint = ForgeColors.DangerRed) },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            }
                        )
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
                Column {
                    TextButton(onClick = {
                        onAssignFolder(null)
                        folderDialog = false
                    }) { Text(stringResource(R.string.label_no_folder)) }
                    folders.forEach { f ->
                        TextButton(onClick = {
                            onAssignFolder(f.id)
                            folderDialog = false
                        }) { Text(com.forgemind.app.data.db.FolderHierarchy.path(f.id, folders)) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { folderDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }
}

internal fun resolveProviderStatusDotColor(
    config: ProviderConfig,
    activeProviderId: String,
    providerHealth: Map<String, Boolean?>
): Color? = when (providerHealth[config.providerId]) {
    true -> ForgeColors.AccentEmerald
    false -> ForgeColors.DangerRed
    null -> if (config.shouldShowStatusDot(activeProviderId)) ForgeColors.AccentAmber else null
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ModelPickerBottomSheet(
    currentProviderId: String,
    currentModelId: String,
    providerConfigs: Map<String, ProviderConfig>,
    hiddenBuiltInProviders: Set<String> = emptySet(),
    providerHealth: Map<String, Boolean?> = emptyMap(),
    scannedModels: Map<String, List<ModelInfo>>,
    favoriteModels: List<String>,
    onScanModels: (ProviderConfig, (String) -> Unit) -> Unit,
    onToggleFavorite: (String, String) -> Unit,
    onUpdateReasoningEffort: (String, ReasoningEffort) -> Unit,
    onSetContextAuto: (String, String) -> Unit = { _, _ -> },
    onSetContextManual: (String, String, Int) -> Unit = { _, _, _ -> },
    onSelectModel: (String, String) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val allOrderedProviders = remember(providerConfigs, hiddenBuiltInProviders) {
        SettingsRepository.orderedProviderConfigs(providerConfigs, hiddenBuiltInProviders)
    }
    var selectedProv by remember {
        mutableStateOf(
            if (allOrderedProviders.any { it.providerId == currentProviderId } || allOrderedProviders.isEmpty()) {
                currentProviderId
            } else {
                allOrderedProviders.first().providerId
            }
        )
    }
    LaunchedEffect(allOrderedProviders) {
        if (allOrderedProviders.isNotEmpty() && allOrderedProviders.none { it.providerId == selectedProv }) {
            selectedProv = allOrderedProviders.first().providerId
        }
    }
    var provCategoryFilter by remember { mutableStateOf<ProviderCategory?>(null) }
    val visibleProviders = remember(allOrderedProviders, provCategoryFilter) {
        if (provCategoryFilter == null) allOrderedProviders
        else allOrderedProviders.filter { it.effectiveCategory() == provCategoryFilter }
    }
    val cfg = providerConfigs[selectedProv] ?: ProviderConfig(selectedProv)
    val provType = ProviderType.fromId(selectedProv)
    var customModel by remember(selectedProv) {
        mutableStateOf(if (selectedProv == currentProviderId) currentModelId else cfg.modelId)
    }
    var showCustomField by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember(selectedProv) { mutableStateOf<String?>(null) }
    var onlyFree by remember(selectedProv) { mutableStateOf(false) }
    var scanNote by remember(selectedProv) { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }

    val catalog = remember(scannedModels[selectedProv], cfg.savedModels) {
        PreparedModelCatalog.from(
            ModelScanner.mergeSavedModels(scannedModels[selectedProv].orEmpty(), cfg)
        )
    }

    // Auto-scan live models when switching to a configured provider with an empty cache
    LaunchedEffect(selectedProv) {
        val rawScanned = scannedModels[selectedProv].orEmpty()
        val hasCreds = cfg.isReadyForUse() || provType == ProviderType.OPENROUTER
        if (rawScanned.isEmpty() && hasCreds && !scanning) {
            scanning = true
            onScanModels(cfg) { msg ->
                scanning = false
                scanNote = msg
            }
        }
    }

    val favIdsForSelectedProv = remember(favoriteModels, selectedProv) {
        val prefix = "$selectedProv::"
        favoriteModels.mapNotNullTo(HashSet()) { token ->
            if (token.startsWith(prefix)) token.substring(prefix.length).takeIf { it.isNotEmpty() } else null
        }
    }

    val filteredItems = remember(catalog, searchQuery, selectedCategory, onlyFree, favIdsForSelectedProv) {
        catalog.filter(
            query = searchQuery,
            selectedCategory = selectedCategory,
            onlyFree = onlyFree,
            favoriteIdsForProvider = favIdsForSelectedProv
        )
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ForgeColors.SurfaceDark
    ) {
        val sheetCtx = LocalContext.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Header row: Title + Scan + API Keys / Settings
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.chat_provider_modal_title),
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.Bold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (scanning) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(ForgeColors.SurfaceElevated, ForgeRadius.ShapeS)
                                .border(1.dp, ForgeColors.BorderHighlight, ForgeRadius.ShapeS),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = ForgeColors.AccentBlue)
                        }
                    } else {
                        ForgeIconButton(
                            icon = FmIcons.Refresh,
                            contentDescription = stringResource(R.string.chat_scan_desc),
                            onClick = {
                                scanning = true
                                onScanModels(cfg) { msg ->
                                    scanning = false
                                    scanNote = msg
                                }
                            },
                            tint = ForgeColors.AccentBlue,
                            size = 34.dp,
                            iconSize = 18.dp
                        )
                    }
                    ForgeActionPill(
                        text = stringResource(R.string.chat_api_keys_cta),
                        icon = FmIcons.Settings,
                        onClick = onOpenSettings,
                        minHeight = 34.dp
                    )
                }
            }

            // 1-Tap Favorites bar across all providers
            val visibleFavorites = remember(favoriteModels, hiddenBuiltInProviders) {
                favoriteModels.distinct().mapNotNull { token ->
                    val favProv = token.substringBefore("::", "")
                    val favModel = token.substringAfter("::", "")
                    if (favProv.isNotBlank() && favModel.isNotBlank() && favProv.lowercase() !in hiddenBuiltInProviders) {
                        Triple(token, favProv, favModel)
                    } else {
                        null
                    }
                }
            }
            if (visibleFavorites.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(visibleFavorites, key = { it.first }) { (_, favProv, favModel) ->
                        val isCurrentFav = favProv == currentProviderId && favModel == currentModelId
                        val pShort = (providerConfigs[favProv] ?: ProviderConfig(favProv)).resolvedDisplayName(sheetCtx)
                        FilterChip(
                            selected = isCurrentFav,
                            onClick = { onSelectModel(favProv, favModel) },
                            leadingIcon = {
                                Icon(FmIcons.StarFilled, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(14.dp))
                            },
                            label = {
                                Text(
                                    "${favModel.substringAfterLast('/')} · $pShort",
                                    fontSize = ForgeType.Caption,
                                    maxLines = 1
                                )
                            }
                        )
                    }
                }
            }

            // Provider category filter (All / Cloud / Local LAN / Custom)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    null to stringResource(R.string.prov_cat_all),
                    ProviderCategory.CLOUD to stringResource(R.string.prov_cat_cloud),
                    ProviderCategory.LOCAL_LAN to stringResource(R.string.prov_cat_lan),
                    ProviderCategory.CUSTOM to stringResource(R.string.prov_cat_custom)
                ).forEach { (cat, label) ->
                    val sel = provCategoryFilter == cat
                    ForgeActionPill(
                        text = label,
                        active = sel,
                        accentColor = ForgeColors.AccentBlue,
                        onClick = {
                            provCategoryFilter = cat
                            val nextList = if (cat == null) allOrderedProviders else allOrderedProviders.filter { it.effectiveCategory() == cat }
                            if (nextList.isNotEmpty() && nextList.none { it.providerId == selectedProv }) {
                                selectedProv = nextList.first().providerId
                            }
                        },
                        minHeight = 28.dp,
                        fontSize = ForgeType.Caption,
                        horizontalPadding = 9.dp,
                        verticalPadding = 4.dp
                    )
                }
            }

            // Provider selector chips (Built-ins + User-created LAN & Custom providers)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                visibleProviders.forEach { pCfg ->
                    val dotColor = resolveProviderStatusDotColor(
                        config = pCfg,
                        activeProviderId = currentProviderId,
                        providerHealth = providerHealth
                    )
                    val provTitle = pCfg.resolvedDisplayName(sheetCtx)
                    FilterChip(
                        selected = selectedProv == pCfg.providerId,
                        onClick = { selectedProv = pCfg.providerId },
                        label = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (dotColor != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .background(dotColor, CircleShape)
                                    )
                                }
                                Text(
                                    text = provTitle,
                                    fontSize = ForgeType.Caption,
                                    maxLines = 1
                                )
                            }
                        }
                    )
                }
            }

            // Reasoning Effort quick bar
            if (provType.supportsThinking) {
                val activeEffort = cfg.reasoningEffort()
                Surface(
                    color = ForgeColors.SurfaceCard,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(top = 3.dp)
                        ) {
                            Icon(FmIcons.Memory, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(15.dp))
                            Text(stringResource(R.string.reasoning_effort_label), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            listOf(
                                ReasoningEffort.OFF to stringResource(R.string.reasoning_off),
                                ReasoningEffort.LOW to stringResource(R.string.reasoning_low),
                                ReasoningEffort.MEDIUM to stringResource(R.string.reasoning_medium),
                                ReasoningEffort.HIGH to stringResource(R.string.reasoning_high)
                            ).forEach { (eff, label) ->
                                val sel = activeEffort == eff
                                Surface(
                                    color = if (sel) ForgeColors.AccentAmber.copy(alpha = 0.22f) else ForgeColors.SurfaceElevated,
                                    shape = ForgeRadius.ShapeXS,
                                    border = BorderStroke(
                                        1.dp,
                                        if (sel) ForgeColors.AccentAmber else ForgeColors.BorderHighlight.copy(alpha = 0.6f)
                                    ),
                                    modifier = Modifier
                                        .clip(ForgeRadius.ShapeXS)
                                        .clickable { onUpdateReasoningEffort(selectedProv, eff) }
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = ForgeType.Caption,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                        color = if (sel) ForgeColors.AccentAmber else ForgeColors.TextPrimary,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Context Window quick selector (Auto per model + 1-tap presets + Custom)
            val activeModelForProv = (if (selectedProv == currentProviderId) currentModelId else cfg.modelId)
                .ifBlank { cfg.modelId }
            val scannedCtxForActive = catalog.byId[activeModelForProv.trim()]?.contextLength
            val isManualCtx = cfg.isManualContextForModel(activeModelForProv)
            val effectiveCtxTokens = if (selectedProv == currentProviderId && cfg.modelId == activeModelForProv) {
                cfg.contextWindow
            } else {
                cfg.resolveContextWindowForModel(activeModelForProv, scannedCtxForActive)
            }
            var showCustomCtxInput by remember(selectedProv) { mutableStateOf(false) }
            var customCtxDigits by remember(selectedProv, effectiveCtxTokens) {
                mutableStateOf(effectiveCtxTokens.toString())
            }

            Surface(
                color = ForgeColors.SurfaceCard,
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val ctxSummary = if (!isManualCtx) {
                            "${stringResource(R.string.ctx_window_quick_label)}: ${stringResource(R.string.ctx_window_auto)} · ${ContextWindowResolver.formatTokensShort(effectiveCtxTokens)}"
                        } else {
                            "${stringResource(R.string.ctx_window_quick_label)}: ${ContextWindowResolver.formatTokensShort(effectiveCtxTokens)}"
                        }
                        Text(
                            text = ctxSummary,
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.AccentCyan,
                            maxLines = 1,
                            softWrap = false
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            val autoSel = !isManualCtx && !showCustomCtxInput
                            Surface(
                                color = if (autoSel) ForgeColors.AccentCyan.copy(alpha = 0.22f) else ForgeColors.SurfaceElevated,
                                shape = ForgeRadius.ShapeXS,
                                border = BorderStroke(
                                    1.dp,
                                    if (autoSel) ForgeColors.AccentCyan else ForgeColors.BorderHighlight.copy(alpha = 0.6f)
                                ),
                                modifier = Modifier
                                    .clip(ForgeRadius.ShapeXS)
                                    .clickable {
                                        showCustomCtxInput = false
                                        onSetContextAuto(selectedProv, activeModelForProv)
                                    }
                            ) {
                                Text(
                                    text = stringResource(R.string.ctx_window_auto),
                                    fontSize = ForgeType.Caption,
                                    fontWeight = if (autoSel) FontWeight.Bold else FontWeight.Medium,
                                    color = if (autoSel) ForgeColors.AccentCyan else ForgeColors.TextPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }

                            ContextWindowResolver.PRESET_WINDOWS.forEach { presetTokens ->
                                val sel = isManualCtx && !showCustomCtxInput && effectiveCtxTokens == presetTokens
                                Surface(
                                    color = if (sel) ForgeColors.AccentBlue.copy(alpha = 0.22f) else ForgeColors.SurfaceElevated,
                                    shape = ForgeRadius.ShapeXS,
                                    border = BorderStroke(
                                        1.dp,
                                        if (sel) ForgeColors.AccentBlue else ForgeColors.BorderHighlight.copy(alpha = 0.6f)
                                    ),
                                    modifier = Modifier
                                        .clip(ForgeRadius.ShapeXS)
                                        .clickable {
                                            showCustomCtxInput = false
                                            onSetContextManual(selectedProv, activeModelForProv, presetTokens)
                                        }
                                ) {
                                    Text(
                                        text = ContextWindowResolver.formatTokensShort(presetTokens),
                                        fontSize = ForgeType.Caption,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                        color = if (sel) ForgeColors.AccentBlue else ForgeColors.TextPrimary,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Surface(
                                color = if (showCustomCtxInput) ForgeColors.AccentAmber.copy(alpha = 0.22f) else ForgeColors.SurfaceElevated,
                                shape = ForgeRadius.ShapeXS,
                                border = BorderStroke(
                                    1.dp,
                                    if (showCustomCtxInput) ForgeColors.AccentAmber else ForgeColors.BorderHighlight.copy(alpha = 0.6f)
                                ),
                                modifier = Modifier
                                    .clip(ForgeRadius.ShapeXS)
                                    .clickable { showCustomCtxInput = !showCustomCtxInput }
                            ) {
                                Text(
                                    text = stringResource(R.string.ctx_window_custom_btn),
                                    fontSize = ForgeType.Caption,
                                    fontWeight = if (showCustomCtxInput) FontWeight.Bold else FontWeight.Medium,
                                    color = if (showCustomCtxInput) ForgeColors.AccentAmber else ForgeColors.TextPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    AnimatedVisibility(visible = showCustomCtxInput) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = customCtxDigits,
                                onValueChange = { customCtxDigits = it.filter { ch -> ch.isDigit() }.take(8) },
                                label = { Text(stringResource(R.string.ctx_window_custom_label), fontSize = ForgeType.Caption) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    val parsed = customCtxDigits.toIntOrNull()?.coerceIn(1_024, 4_000_000)
                                    if (parsed != null) {
                                        onSetContextManual(selectedProv, activeModelForProv, parsed)
                                        showCustomCtxInput = false
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentBlue)
                            ) {
                                Text(stringResource(R.string.action_apply), fontSize = ForgeType.Caption)
                            }
                        }
                    }
                }
            }

            // Inline Search + Custom ID toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    leadingIcon = { Icon(FmIcons.Search, null, modifier = Modifier.size(17.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(26.dp)) {
                                Icon(FmIcons.Close, null, modifier = Modifier.size(15.dp))
                            }
                        }
                    },
                    placeholder = { Text(stringResource(R.string.model_search_hint), fontSize = ForgeType.Caption) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { showCustomField = !showCustomField },
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 10.dp)
                ) {
                    Icon(FmIcons.Edit, null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("ID", fontSize = ForgeType.Caption)
                }
            }

            AnimatedVisibility(visible = showCustomField) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = customModel,
                        onValueChange = { customModel = it },
                        label = { Text(stringResource(R.string.model_custom_id_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onSelectModel(selectedProv, customModel.ifBlank { cfg.modelId }) },
                        colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentBlue)
                    ) {
                        Text(stringResource(R.string.action_apply), fontSize = ForgeType.Caption)
                    }
                }
            }

            // Virtualized Category + FREE filter chips
            if (catalog.categories.size > 1 || catalog.hasAnyFree) {
                val allFilterLabel = stringResource(R.string.model_filter_all)
                val countSuffix = if (filteredItems.size != catalog.size) {
                    "${filteredItems.size}/${catalog.size}"
                } else {
                    "${catalog.size}"
                }
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item(key = "__all__") {
                        FilterChip(
                            selected = selectedCategory == null && !onlyFree,
                            onClick = {
                                selectedCategory = null
                                onlyFree = false
                            },
                            label = { Text("$allFilterLabel ($countSuffix)", fontSize = ForgeType.Caption) }
                        )
                    }
                    if (catalog.hasAnyFree) {
                        item(key = "__free__") {
                            FilterChip(
                                selected = onlyFree,
                                onClick = { onlyFree = !onlyFree },
                                label = { Text("FREE", fontSize = ForgeType.Caption, color = ForgeColors.AccentEmerald) }
                            )
                        }
                    }
                    items(catalog.categories, key = { "cat_$it" }) { cat ->
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                            label = { Text(cat, fontSize = ForgeType.Caption) }
                        )
                    }
                }
            }

            scanNote?.let {
                Text(it, fontSize = ForgeType.Caption, color = ForgeColors.AccentEmerald)
            }

            // Unified inline model list (no second popup dialog!)
            Surface(
                color = ForgeColors.SurfaceCard,
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 330.dp)
            ) {
                when {
                    filteredItems.isEmpty() && scanning -> {
                        Box(modifier = Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(modifier = Modifier.size(26.dp))
                        }
                    }
                    filteredItems.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (catalog.isEmpty) cfg.modelId else stringResource(R.string.model_no_matches),
                                fontFamily = if (catalog.isEmpty) MonoFont else null,
                                color = ForgeColors.TextSecondary,
                                fontSize = ForgeType.Meta
                            )
                            Button(
                                onClick = {
                                    val chosen = searchQuery.trim().ifBlank { customModel.ifBlank { cfg.modelId } }
                                    onSelectModel(selectedProv, chosen)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentBlue)
                            ) {
                                Text(stringResource(R.string.chat_use_model), fontSize = ForgeType.Caption)
                            }
                        }
                    }
                    else -> {
                        val activeCleanForProv = (if (selectedProv == currentProviderId) currentModelId else cfg.modelId).trim()
                        val effCategoryForProv = cfg.effectiveCategory()
                        val selectedDesc = stringResource(R.string.model_selected_desc)
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            items(
                                items = filteredItems,
                                key = { it.model.id },
                                contentType = { "chat_model_row" }
                            ) { item ->
                                val m = item.model
                                val isSelected = m.id == activeCleanForProv
                                val isFav = m.id in favIdsForSelectedProv
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectModel(selectedProv, m.id) }
                                        .background(if (isSelected) ForgeColors.AccentBlue.copy(alpha = 0.15f) else Color.Transparent)
                                        .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = item.shortTitle,
                                                fontSize = ForgeType.Meta,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (item.isFree) ForgeColors.AccentEmerald else ForgeColors.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            m.pricingHint?.takeIf { it.isNotBlank() }?.let { hint ->
                                                Surface(
                                                    color = ForgeColors.SurfaceElevated,
                                                    shape = ForgeRadius.ShapeXS
                                                ) {
                                                    Text(
                                                        text = hint,
                                                        fontSize = ForgeType.Caption,
                                                        color = if (item.isFree) ForgeColors.AccentEmerald else ForgeColors.AccentCyan,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                            Text(m.capabilities.label(), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                                            val manualRowCtx = cfg.modelContextOverrides[m.id]
                                            val rowCtxTokens = manualRowCtx
                                                ?: m.contextLength?.takeIf { it > 0 }
                                                ?: ContextWindowResolver.inferContextWindow(
                                                    modelId = m.id,
                                                    providerType = provType,
                                                    category = effCategoryForProv
                                                )
                                            val rowCtxPrefix = when {
                                                manualRowCtx != null -> ""
                                                m.contextLength != null && m.contextLength > 0 -> ""
                                                else -> "~"
                                            }
                                            Text(
                                                text = "$rowCtxPrefix${ContextWindowResolver.formatTokensShort(rowCtxTokens)}",
                                                fontSize = ForgeType.Caption,
                                                color = if (manualRowCtx != null) ForgeColors.AccentBlue else ForgeColors.TextSecondary
                                            )
                                        }
                                        if (item.showSubtitleId) {
                                            Text(
                                                text = m.id,
                                                fontFamily = MonoFont,
                                                fontSize = ForgeType.Caption,
                                                color = ForgeColors.TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (isSelected) {
                                        Icon(
                                            FmIcons.Check,
                                            contentDescription = selectedDesc,
                                            tint = ForgeColors.AccentBlue,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { onToggleFavorite(selectedProv, m.id) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (isFav) FmIcons.StarFilled else FmIcons.Star,
                                            contentDescription = null,
                                            tint = if (isFav) ForgeColors.AccentAmber else ForgeColors.TextSecondary.copy(alpha = 0.6f),
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                                HorizontalDivider(color = ForgeColors.BorderSubtle.copy(alpha = 0.35f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderStatusText(text: String, color: Color, icon: ImageVector?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        }
        Text(
            text = text,
            fontSize = ForgeType.Caption,
            lineHeight = 16.sp,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HeaderStatusDot(label: String, color: Color, hollow: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        StatusDot(color = color, hollow = hollow)
        Text(
            text = label,
            fontSize = ForgeType.Caption,
            lineHeight = 16.sp,
            color = ForgeColors.TextSecondary,
            maxLines = 1
        )
    }
}

@Composable
private fun EmptyHintCard(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeM)
            .background(ForgeColors.SurfaceCard)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(ForgeColors.AccentTint, ForgeRadius.ShapeS),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = ForgeColors.AccentText, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = ForgeType.Body, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
            Text(
                subtitle,
                fontSize = ForgeType.Meta,
                lineHeight = 18.sp,
                color = ForgeColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmptySetupBanner(text: String, action: String, onClick: () -> Unit) {
    val dash = ForgeColors.BorderHighlight
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRoundRect(
                    color = dash,
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
                    ),
                    cornerRadius = CornerRadius(14.dp.toPx())
                )
            }
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = text,
            fontSize = ForgeType.Meta,
            lineHeight = 18.sp,
            color = ForgeColors.TextSecondary,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 44.dp)) {
            Text(action, fontWeight = FontWeight.SemiBold, color = ForgeColors.AccentText)
        }
    }
}

@Composable
private fun ConnectionSheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .height(60.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(ForgeColors.SurfaceElevated, ForgeRadius.ShapeS),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = ForgeColors.TextSecondary, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = ForgeType.Body, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
        Icon(FmIcons.ChevronRight, contentDescription = null, tint = ForgeColors.TextTertiary, modifier = Modifier.size(18.dp))
    }
}

/** Messages typed while the agent works, each with visible actions: now / edit / remove. */
@Composable
private fun QueuedInputsPanel(
    items: List<com.forgemind.app.agent.QueuedUserInput>,
    isAgentRunning: Boolean,
    onSendNow: (String) -> Unit,
    onEdit: (String) -> Unit,
    onRemove: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(ForgeRadius.ShapeM)
            .background(ForgeColors.SurfaceCard)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.queue_title_fmt, items.size),
            fontSize = ForgeType.Caption,
            fontWeight = FontWeight.SemiBold,
            color = ForgeColors.TextSecondary
        )
        items.forEach { item ->
            val now = item.mode == QueuedInputMode.NEXT_STEP
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            when {
                                now -> R.string.queue_mode_now
                                isAgentRunning -> R.string.queue_mode_after
                                else -> R.string.queue_mode_waiting
                            }
                        ),
                        fontSize = ForgeType.Caption,
                        color = if (now) ForgeColors.AccentText else ForgeColors.TextTertiary
                    )
                    Text(
                        text = item.text.ifBlank { stringResource(R.string.queue_attachments_only_fmt, item.attachments.size) },
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!now) {
                    ForgeActionPill(
                        text = stringResource(R.string.queue_send_now),
                        onClick = { onSendNow(item.id) },
                        active = true
                    )
                }
                ForgeIconButton(
                    icon = FmIcons.Edit,
                    contentDescription = stringResource(R.string.queue_edit),
                    onClick = { onEdit(item.id) },
                    size = 40.dp,
                    iconSize = 18.dp
                )
                ForgeIconButton(
                    icon = FmIcons.Close,
                    contentDescription = stringResource(R.string.queue_remove),
                    onClick = { onRemove(item.id) },
                    size = 40.dp,
                    iconSize = 18.dp
                )
            }
        }
    }
}
