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
import kotlinx.coroutines.flow.collectLatest
import com.forgemind.app.ui.components.ContextRing
import com.forgemind.app.ui.components.sparkAccentColor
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
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.ui.platform.LocalDensity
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
import com.forgemind.app.data.model.effectiveRealtimeProfile
import com.forgemind.app.voice.realtime.VoiceContextPolicy
import com.forgemind.app.voice.realtime.SparkUsageSource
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
    showFloatingChatButton: Boolean = true,
    quickActionsWindowed: Boolean = false,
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
    val archivedTotalCount by vm.archivedSessionsCount.collectAsState()
    val archivedCountsByFolder by vm.archivedCountsByFolder.collectAsState()
    val chatArchiveSettings by vm.chatArchiveSettings.collectAsState()
    val folders by vm.folders.collectAsState()
    val lineageGraph by vm.chatLineageGraph.collectAsState()
    val archiveUndo by vm.archiveUndo.collectAsState()
    val currentWorkMode by vm.currentWorkMode.collectAsState()
    val a11yConnected by com.forgemind.app.accessibility.ForgeAccessibilityService.isConnected.collectAsState()
    val allSessions = remember(activeSessions, currentSession) {
        val cur = currentSession
        if (cur != null && activeSessions.none { it.id == cur.id }) activeSessions + cur else activeSessions
    }
    val searchResults by vm.searchResults.collectAsState()
    val searchHits by vm.sessionSearchHits.collectAsState()
    val searchBusy by vm.sessionSearchBusy.collectAsState()
    val showChatSearch by vm.showChatSearch.collectAsState()
    val chatQuery by vm.chatSearchQuery.collectAsState()
    val chatSearchBusy by vm.chatSearchBusy.collectAsState()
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
    val runningAgentSessionIds by vm.runningAgentSessionIds.collectAsState()
    val statusBannersBySession by vm.statusBannersBySession.collectAsState()
    val queuedAll by vm.queuedInputs.collectAsState()
    val statusBanner by vm.currentSessionStatusBanner.collectAsState()
    var showRunningChatsDialog by remember { mutableStateOf(false) }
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
    val speechPlaybackProgress by vm.speechPlaybackProgress.collectAsState()
    val voiceSettings by vm.voiceSettings.collectAsState()
    val sparkStates by vm.sparkStates.collectAsState()
    val sparkEditor by vm.sparkEditor.collectAsState()
    sparkEditor?.let { request -> SparkEditorDialog(vm,request,currentSession) { onOpenSettingsTab("VOICE") } }
    val agentBrowserTurbo by vm.agentBrowserTurbo.collectAsState()
    val agentBrowserTabs by vm.agentBrowserTabs.collectAsState()

    val usageRecords by vm.usageChatRecords.collectAsState()
    val usageByMessage=remember(usageRecords) { usageRecords.groupBy { it.messageId } }
    var showUsage by remember(currentSession?.id) { mutableStateOf(false) }
    var usageMessage by remember(currentSession?.id) { mutableStateOf<String?>(null) }
    val switcherChats by vm.chatSwitcherChats.collectAsState()
    if (showRunningChatsDialog) {
        ChatSwitcherDialog(vm, switcherChats, runningAgentSessionIds, statusBannersBySession, currentSession?.id) {
            showRunningChatsDialog = false
        }
    }

    if (showUsage) com.forgemind.app.ui.components.UsageDetailsDialog(vm,usageMessage) { showUsage=false }
    var showHistorySyncSettings by remember {mutableStateOf(false)}
    if(showHistorySyncSettings) com.forgemind.app.ui.components.CompactFeatureDialog(
        stringResource(R.string.history_sync_settings),{showHistorySyncSettings=false}) {
        com.forgemind.app.ui.screens.settings.HistorySyncPanel(vm,compact=true)
    }
    ConversationFeatureDialogs(vm)
    ContextExclusionDialog(vm)
    var showModelSheet by remember { mutableStateOf(false) }
    var promptDialogSession by remember { mutableStateOf<ChatSessionEntity?>(null) }
    var showCompactConfirmDialog by remember(currentSession?.id) { mutableStateOf(false) }
    var showMemory by remember(currentSession?.id) { mutableStateOf(false) }
    var showAssistants by remember { mutableStateOf(false) }
    var showAiAttachDialog by remember { mutableStateOf(false) }
    var showTurboInfoDialog by remember { mutableStateOf(false) }
    var editingMessage by remember(currentSession?.id) { mutableStateOf<ChatMessageEntity?>(null) }
    var showConnectionsSheet by remember { mutableStateOf(false) }
    var showChatMenu by remember { mutableStateOf(false) }
    var showChatPermissions by remember(currentSession?.id) {mutableStateOf(false)}
    if(showChatPermissions) currentSession?.let {owner ->
        ChatPermissionsDialog(vm,owner.id) {showChatPermissions=false}
    }
    val context = LocalContext.current
    val handsFreeState by vm.handsFreeState.collectAsState()
    val realtimeAmplitude by vm.realtimeVoiceAmplitude.collectAsState()
    val dictationTranscribing by vm.isTranscribingVoice.collectAsState()
    val dictationSession by vm.chatDictation.collectAsState()
    var showMicrophoneMode by remember { mutableStateOf(false) }
    if (showMicrophoneMode) com.forgemind.app.ui.components.CompactFeatureDialog(
        stringResource(R.string.dictation_mode_title), { showMicrophoneMode = false }) {
        com.forgemind.app.ui.components.DictationModeSelector(voiceSettings.dictationMode, vm::setDictationMode,
            autoSend = { voiceSettings.shouldAutoSendDictation(it) }, onAutoSend = vm::setDictationAutoSend)
    }
    var pendingDictationTap by remember { mutableStateOf<String?>(null) }
    val requestDictationMic = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        val target = pendingDictationTap; pendingDictationTap = null
        if (granted && target != null && vm.currentSessionId.value == target &&
            vm.voiceSettings.value.dictationMode == com.forgemind.app.data.model.DictationMode.TAP_TO_RECORD) {
            vm.toggleChatDictation(quickActionsWindowed)
        } else vm.showToast(context.getString(if (granted) R.string.dictation_permission_ready else R.string.perm_mic_required))
    }
    fun canStartDictation(tap: Boolean): Boolean {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) {
            pendingDictationTap = if (tap) vm.currentSessionId.value else null
            requestDictationMic.launch(android.Manifest.permission.RECORD_AUDIO)
        }
        return granted
    }
    var showVoiceConversationSettings by remember { mutableStateOf(false) }
    fun toggleVoiceConversationSettings() {
        val spark = currentSession?.takeIf { it.chatMode == "spark" }
        if (spark != null) {
            val editor = vm.sparkEditor.value
            if (editor?.sessionId == spark.id && editor.voiceOnly) vm.sparkEditor.value = null
            else vm.openSparkEditor(spark.id, voiceOnly = true)
        } else showVoiceConversationSettings = !showVoiceConversationSettings
    }
    if (showVoiceConversationSettings) com.forgemind.app.ui.components.CompactFeatureDialog(
        stringResource(R.string.voice_handsfree_title), { showVoiceConversationSettings = false }) {
        com.forgemind.app.ui.components.RealtimeVoiceSettingsCard(vm, onOpenCredentials = {
            showVoiceConversationSettings = false; vm.openSettingsTab("PROVIDERS")
        })
    }
    val requestHandsFreeMicPerm = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            vm.startHandsFreeVoice()
        } else {
            vm.showToast(context.getString(R.string.perm_mic_required))
        }
    }
    fun launchHandsFreeVoice() {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            vm.startHandsFreeVoice()
        } else {
            requestHandsFreeMicPerm.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }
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
    val activeSessionModel = session?.modelId?.takeIf { it.isNotBlank() } ?: activeProvCfg.modelId
    val scannedCtxForSession = scannedModels[activeProvId]
        ?.firstOrNull { it.id == activeSessionModel.trim() }
        ?.contextLength
    val sparkContextProfile = remember(session?.chatMode,session?.sparkConfigJson,session?.modelId,voiceSettings) {
        if(session?.chatMode=="spark") com.forgemind.app.data.model.SparkChatConfig.decode(session.sparkConfigJson)
            .resolve(voiceSettings,session.modelId)?.effectiveRealtimeProfile() else null
    }
    val sparkUsage = session?.takeIf {it.chatMode=="spark"}?.let {VoiceContextPolicy.sparkUsage(it,sparkStates[it.id])}
    val contextWindow = if(session?.chatMode=="spark") {
        VoiceContextPolicy.inputWindow(sparkContextProfile)
    } else activeProvCfg.resolveContextWindowForModel(
        targetModelId = activeSessionModel,
        scannedContextLength = scannedCtxForSession,
        preferStoredCurrent = (activeProvCfg.effectiveCategory() == ProviderCategory.LOCAL_LAN ||
            activeProvCfg.effectiveCategory() == ProviderCategory.CUSTOM) && scannedCtxForSession == null
    )
    LaunchedEffect(activeProvId, activeSessionModel) {
        if (session?.chatMode!="spark" && activeProvId in providerConfigs) vm.ensureModelContextResolved(activeProvId, activeSessionModel)
    }

    val visibleMessages = remember(branchView.activeMessages) {
        branchView.activeMessages.filter {
            it.role != LlmRole.TOOL.name && (it.role != LlmRole.SYSTEM.name ||
                it.toolName in com.forgemind.app.agent.ModelFallbackSequence.UI_EVENT_TOOL_NAMES)
        }
    }
    val displayTurns = remember(visibleMessages, branchView.switchInfoByMessageId) {
        com.forgemind.app.ui.components.AssistantTurnGrouping.group(
            visibleMessages = visibleMessages,
            switchByMessageId = branchView.switchInfoByMessageId
        )
    }
    val displayMessages = remember(displayTurns) { displayTurns.map { it.displayMessage } }
    val mcpServers by vm.mcpServers.collectAsState()
    val sshProfiles by vm.sshProfiles.collectAsState()
    val connectedSshIds by vm.connectedSshProfileIds.collectAsState()
    val sshReachability by vm.sshReachability.collectAsState()
    val mcpHostSettings by vm.mcpHostSettings.collectAsState()
    val mcpHostRuntime by vm.mcpHostRuntime.collectAsState()
    val connectionStripExpanded by vm.connectionStripExpanded.collectAsState()

    val readingSettings by vm.agentSettings.collectAsState()
    val pageReady = historyPage.sessionId == session?.id
    val pageHasOlder = pageReady && historyPage.hasOlder
    val pageHasNewer = pageReady && historyPage.hasNewer
    val isRunningHere = session != null && session.id in runningAgentSessionIds
    val reading = rememberChatReadingState(
        sessionId = session?.id,
        messages = displayMessages,
        running = isRunningHere,
        autoFollow = readingSettings.chatAutoFollow,
        pinStart = readingSettings.chatPinAnswerStart,
        leadingItems = if (pageHasOlder) 1 else 0,
        latestWindow = !pageHasNewer,
        hasNewer = pageHasNewer,
        suppressInitialBottom = showChatSearch && chatTarget != null
    )
    val listState = reading.listState
    LaunchedEffect(reading, session?.id) {
        snapshotFlow { reading.touchActive || reading.dragActive || (reading.listState.isScrollInProgress && !reading.programmatic) }
            .distinctUntilChanged().collectLatest { active ->
                if (active) while (true) {
                    vm.noteChatSwitcherActivity(session?.id)
                    kotlinx.coroutines.delay(1000)
                }
            }
    }
    val isAtBottom = reading.atBottom
    val searchTargetIndex = displayTurns.indexOfFirst { it.containsMessageId(chatTarget?.messageId) }
    LaunchedEffect(session?.id,chatTarget?.messageId) {
        val target=chatTarget?.messageId
        if(target!=null && displayTurns.none { it.containsMessageId(target) }) vm.focusHistoryTarget(target)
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

    val isTopChatWindow = com.forgemind.app.ui.components.LocalEdgeWindowIsTop.current
    val quickChatRequest by vm.quickChatRequest.collectAsState()
    LaunchedEffect(quickChatRequest, session?.id, isTopChatWindow) {
        val request = quickChatRequest ?: return@LaunchedEffect
        if (!com.forgemind.app.quickcontrols.QuickChatDispatch.matches(request, session?.id, quickActionsWindowed, isTopChatWindow)) return@LaunchedEffect
        if (!vm.claimQuickChatAction(request)) return@LaunchedEffect
        when (request.action) {
            com.forgemind.app.quickcontrols.QuickChatAction.NEW_SPARK ->
                if(vm.sparkEditor.value?.sessionId==null && vm.sparkEditor.value!=null) vm.sparkEditor.value=null else vm.openSparkEditor()
            com.forgemind.app.quickcontrols.QuickChatAction.SPARK_PROFILE ->
                if(vm.sparkEditor.value!=null) vm.sparkEditor.value=null else vm.openSparkEditor(session?.takeIf {it.chatMode=="spark"}?.id)
            com.forgemind.app.quickcontrols.QuickChatAction.INSTRUCTIONS -> promptDialogSession =
                if (promptDialogSession?.id == request.sessionId) null else session
            com.forgemind.app.quickcontrols.QuickChatAction.MEMORY -> showMemory = !showMemory
            com.forgemind.app.quickcontrols.QuickChatAction.KNOWLEDGE ->
                if (vm.knowledgeDialogSession.value == request.sessionId) vm.closeKnowledge() else vm.openKnowledge()
            com.forgemind.app.quickcontrols.QuickChatAction.ASSISTANTS -> showAssistants = !showAssistants
            com.forgemind.app.quickcontrols.QuickChatAction.TEAM ->
                if (vm.teamWorkspaceSession.value == request.sessionId) vm.closeTeamWorkspace() else vm.openTeamWorkspace()
            com.forgemind.app.quickcontrols.QuickChatAction.CONTEXT -> showCompactConfirmDialog = !showCompactConfirmDialog
            com.forgemind.app.quickcontrols.QuickChatAction.TASK_PLAN ->
                if (vm.taskPlanDialogSession.value == request.sessionId) vm.closeTaskPlan() else vm.openTaskPlan(request.sessionId)
            com.forgemind.app.quickcontrols.QuickChatAction.SCHEDULES -> vm.showSchedules.value = !vm.showSchedules.value
            com.forgemind.app.quickcontrols.QuickChatAction.PERMISSIONS -> showChatPermissions = !showChatPermissions
            com.forgemind.app.quickcontrols.QuickChatAction.USAGE -> {
                showUsage = !showUsage || usageMessage != null
                usageMessage = null
            }
            com.forgemind.app.quickcontrols.QuickChatAction.HISTORY_SYNC -> {
                showHistorySyncSettings = true
                val active = vm.historySyncState.value.phase in setOf(com.forgemind.app.data.sync.HistorySyncPhase.QUEUED,
                    com.forgemind.app.data.sync.HistorySyncPhase.RUNNING, com.forgemind.app.data.sync.HistorySyncPhase.WAITING)
                if (active) vm.stopHistorySync() else vm.synchronizeHistory()
            }
            com.forgemind.app.quickcontrols.QuickChatAction.HISTORY_SYNC_SETTINGS -> showHistorySyncSettings = !showHistorySyncSettings
            com.forgemind.app.quickcontrols.QuickChatAction.MERGE_BRANCH ->
                if (vm.mergeBranchDialogSessionId.value == request.sessionId) vm.closeMergeBranchDialog() else vm.openMergeBranchDialog(request.sessionId)
            com.forgemind.app.quickcontrols.QuickChatAction.CONTINUE_CHAT ->
                if (vm.continueProjectDialogState.value?.sourceSessionId == request.sessionId) vm.closeContinueProjectDialog() else vm.openContinueProjectForSession(request.sessionId)
            com.forgemind.app.quickcontrols.QuickChatAction.COPY_CHAT -> vm.copyCurrentConversation {
                com.forgemind.app.ui.components.copyToClipboard(context, "ForgeMind", it)
            }
            com.forgemind.app.quickcontrols.QuickChatAction.EXPORT_CHAT -> onExportMarkdown()
            com.forgemind.app.quickcontrols.QuickChatAction.SEARCH -> {
                vm.showChatSearch.value = !vm.showChatSearch.value
                if (!vm.showChatSearch.value) {
                    vm.chatSearchQuery.value = ""
                    vm.chatSearchTarget.value = null
                }
            }
            com.forgemind.app.quickcontrols.QuickChatAction.MODELS -> showModelSheet = !showModelSheet
            com.forgemind.app.quickcontrols.QuickChatAction.HANDS_FREE ->
                if (handsFreeState.active) vm.stopHandsFreeVoice() else launchHandsFreeVoice()
            com.forgemind.app.quickcontrols.QuickChatAction.HANDS_FREE_PAUSE -> vm.toggleHandsFreePause()
            com.forgemind.app.quickcontrols.QuickChatAction.HANDS_FREE_END -> vm.stopHandsFreeVoice()
            com.forgemind.app.quickcontrols.QuickChatAction.HANDS_FREE_SETTINGS -> toggleVoiceConversationSettings()
            com.forgemind.app.quickcontrols.QuickChatAction.PAUSE -> vm.requestTaskPause(request.sessionId)
            com.forgemind.app.quickcontrols.QuickChatAction.RESUME -> vm.resumeLiveTask(request.sessionId)
            com.forgemind.app.quickcontrols.QuickChatAction.API_JOURNAL ->
                if (vm.apiJournalVisible.value && vm.apiJournalSession.value == request.sessionId) vm.closeApiJournal() else vm.openApiJournal(request.sessionId)
        }
    }

    androidx.activity.compose.BackHandler(enabled = isTopChatWindow && drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }
    androidx.activity.compose.BackHandler(enabled = isTopChatWindow && !drawerState.isOpen && showChatSearch) {
        vm.showChatSearch.value = false
        vm.chatSearchQuery.value = ""
        vm.chatSearchTarget.value = null
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = ForgeColors.SurfaceDark,
                modifier = Modifier.widthIn(max = 336.dp)
            ) {
                val pendingApprovalSessionIds = remember(pendingApprovals) {
                    pendingApprovals.mapNotNull { it.sessionId.takeIf { id -> id.isNotBlank() } }.toSet()
                }
                ChatDrawerPanel(
                    activeSessions = activeSessions,
                    archivedSessionsFlow = vm.archivedSessions,
                    archivedTotalCount = archivedTotalCount,
                    archivedCountsByFolder = archivedCountsByFolder,
                    chatArchiveSettings = chatArchiveSettings,
                    observeArchivedInFolder = { fid, lim -> vm.observeArchivedInFolder(fid, lim) },
                    onSaveFolderArchiveOverride = { fid, ov -> vm.saveFolderArchiveOverride(fid, ov) },
                    folders = folders,
                    lineageGraph = lineageGraph,
                    runningAgentSessionIds = runningAgentSessionIds,
                    pendingApprovalSessionIds = pendingApprovalSessionIds,
                    archiveUndo = archiveUndo,
                    searchResults = searchResults,
                    searchHits = searchHits,
                    searchBusy = searchBusy,
                    currentSessionId = session?.id,
                    onSearchQuery = { vm.searchSessions(it) },
                    onNewSpark = { vm.openSparkEditor(); scope.launch { drawerState.close() } },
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
                    onContinueProjectFolder = { fid ->
                        scope.launch { drawerState.close() }
                        vm.openContinueProjectForFolder(fid)
                    },
                    onContinueProjectSession = { sid ->
                        scope.launch { drawerState.close() }
                        vm.openContinueProjectForSession(sid)
                    },
                    onMergeBranchSession = { sid ->
                        scope.launch { drawerState.close() }
                        vm.openMergeBranchDialog(sid)
                    },
                    onUndoArchive = { vm.undoLastArchive() },
                    onDismissArchiveUndo = { vm.dismissArchiveUndo() },
                    onCountFolderMemoryNotes = { fid -> vm.countFolderMemoryNotes(fid) },
                    onAssignFolder = { sid, fid -> vm.assignSessionFolder(sid, fid) },
                    onTogglePin = { sid, pinned -> vm.togglePinSession(sid, pinned) },
                    onToggleArchive = { sid, arch -> vm.toggleArchiveSession(sid, arch) },
                    onDeleteSession = { vm.deleteSession(it) },
                    onEditInstruction = { targetSession ->
                        scope.launch {
                            promptDialogSession = vm.loadFullSessionForEdit(targetSession.id) ?: targetSession
                        }
                    },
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
            val currentChatProposals = remember(memoryProposals, session?.id) {
                val sid = session?.id ?: return@remember emptyList()
                memoryProposals.filter { it.sourceSessionId == sid }
            }
            val memoryBusy by vm.memoryBusy.collectAsState()
            val hasActiveContextHistory = !pageReady ||
                branchView.activeMessages.isNotEmpty() ||
                !session?.compactedSummary.isNullOrBlank()
            // Loading an empty page of transcript rows says nothing about the Live prompt.
            val displayedContextTokens = sparkUsage?.tokens ?: if (session != null && hasActiveContextHistory)
                session.estimatedContextTokens.coerceAtLeast(0) else 0
            val contextRatio = if(contextWindow>0) displayedContextTokens.toFloat() /
                contextWindow.coerceAtLeast(1024).toFloat() else 0f
            val contextPct = (contextRatio.coerceIn(0f, 1f) * 100f).toInt()
            LaunchedEffect(session?.id, sparkUsage, contextWindow) {
                if(sparkUsage!=null) com.forgemind.app.voice.realtime.VoiceConnectionDiagnostics.context(
                    sparkUsage.connection,sparkUsage.source.diagnostic,sparkUsage.tokens,contextWindow)
            }
            val openAiWindowsCount = agentBrowserTabs.size
            val localizedDefaultTitle = stringResource(R.string.floating_new_chat)
            val headerTitle = session?.title?.takeIf {
                it.isNotBlank() && !com.forgemind.app.data.model.DefaultChatTitles.isDefault(it, localizedDefaultTitle)
            } ?: localizedDefaultTitle
            val modelShort = (session?.modelId ?: activeProvCfg.modelId).substringAfterLast('/')
            val modelDot = if(session?.chatMode=="spark") {
                val live=sparkStates[session.id]
                when { live?.error!=null -> ForgeColors.DangerRed; live?.active==true -> sparkAccentColor(); else -> ForgeColors.TextSecondary }
            } else resolveProviderStatusDotColor(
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
                        isRunningHere -> HeaderStatusText(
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
                ChatSwitcherButton(switcherChats.size, runningAgentSessionIds.size) {
                    showRunningChatsDialog = true
                }
                val edgeCfgForTopBar by vm.edgeWorkspaceConfig.collectAsState()
                if (showFloatingChatButton && edgeCfgForTopBar.interfaceMode == com.forgemind.app.data.model.AppInterfaceMode.CLASSIC) {
                    ForgeIconButton(
                        icon = FmIcons.HideToDesktop,
                        contentDescription = stringResource(R.string.chat_floating_btn),
                        onClick = onToggleFloatingChat,
                        active = isFloatingChatActive,
                        size = 48.dp,
                        iconSize = 20.dp
                    )
                }
                val contextHigh = if(session?.chatMode=="spark") contextWindow>0 && contextRatio>=.9f
                    else session != null && ContextWindowResolver.isNearContextLimit(
                    usedTokens = displayedContextTokens,
                    maxTokens = activeProvCfg.maxTokens,
                    contextWindow = contextWindow
                )
                val waitingForUsage = sparkUsage?.source == SparkUsageSource.WAITING
                val ringDesc = when {
                    waitingForUsage -> stringResource(R.string.live_context_waiting)
                    sparkUsage?.source == SparkUsageSource.PREVIOUS ->
                        stringResource(R.string.live_context_previous,displayedContextTokens)
                    session?.chatMode=="spark" && contextWindow==0 -> stringResource(R.string.live_context_open_unknown)
                    else -> stringResource(R.string.chat_context_ring_desc, contextPct)
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = ringDesc) { showCompactConfirmDialog = true }
                        .semantics { contentDescription = ringDesc },
                    contentAlignment = Alignment.Center
                ) {
                    ContextRing(ratio = if (contextHigh) contextRatio.coerceAtLeast(0.9f) else contextRatio)
                    if (waitingForUsage) {
                        Text("…",fontSize=12.sp,color=ForgeColors.TextSecondary)
                    } else if (contextHigh) {
                        Text(
                            text = "$contextPct%",
                            fontSize = 9.sp,
                            lineHeight = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = ForgeColors.DangerRed,
                            maxLines = 1
                        )
                    }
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
                    Box {
                        ForgeIconButton(
                            icon = FmIcons.More,
                            contentDescription = stringResource(R.string.chat_more),
                            onClick = { showChatMenu = true },
                            size = 44.dp
                        )
                        if (currentChatProposals.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 8.dp, end = 8.dp)
                                    .size(9.dp)
                                    .background(ForgeColors.AccentAmber, CircleShape)
                            )
                        }
                    }
                    if (showChatMenu) {
                        val tickerOn = vm.edgeWorkspaceConfig.collectAsState().value.tickerEnabled
                        val syncState by vm.historySyncState.collectAsState()
                        val syncSettingsBusy by vm.historySyncSettingsBusy.collectAsState()
                        val syncing = syncState.phase in setOf(
                            com.forgemind.app.data.sync.HistorySyncPhase.QUEUED,
                            com.forgemind.app.data.sync.HistorySyncPhase.RUNNING,
                            com.forgemind.app.data.sync.HistorySyncPhase.WAITING
                        )
                        val curPlan by vm.currentTaskPlan.collectAsState()
                        val planActive = session?.id?.let { curPlan?.forSession(it)?.planningEnabled == true } == true
                        ChatOverflowActionsDialog(
                            speakMode = voiceSettings.autoSpeakMode(),
                            dictationMode = voiceSettings.dictationMode,
                            tickerOn = tickerOn,
                            pendingMemoryProposals = currentChatProposals.size,
                            taskPlanActive = planActive,
                            syncingHistory = syncing,
                            syncActionEnabled = syncing || !syncSettingsBusy,
                            onDismiss = { showChatMenu = false },
                            onCycleSpeakMode = { vm.cycleAutoSpeakMode() },
                            onOpenMicrophoneMode = { showMicrophoneMode = true },
                            onToggleTicker = { vm.toggleAiTicker() },
                            onOpenInstructions = { session?.let { promptDialogSession = it } },
                            onOpenMemory = {
                                vm.memoryInitialTab.value = if (currentChatProposals.isNotEmpty()) 1 else 0
                                showMemory = true
                            },
                            onOpenKnowledge = { vm.openKnowledge() },
                            onOpenAssistants = { showAssistants = true },
                            onOpenTeamWorkspace = { vm.openTeamWorkspace() },
                            onOpenContext = { showCompactConfirmDialog = true },
                            onOpenTaskPlan = { vm.openTaskPlan() },
                            onOpenSchedules = { vm.showSchedules.value = true },
                            onOpenToolPermissions = { showChatPermissions = true },
                            onOpenUsage = { usageMessage = null; showUsage = true },
                            onSyncHistoryToggle = {
                                showHistorySyncSettings = true
                                if (syncing) vm.stopHistorySync() else vm.synchronizeHistory()
                            },
                            onOpenHistorySyncSettings = { showHistorySyncSettings = true },
                            onOpenMergeBranch = { session?.let { vm.openMergeBranchDialog(it.id) } },
                            onContinueInNewChat = { session?.let { vm.openContinueProjectForSession(it.id) } },
                            onCopyChat = {
                                vm.copyCurrentConversation { text ->
                                    com.forgemind.app.ui.components.copyToClipboard(context, "ForgeMind", text)
                                }
                            },
                            onExportMarkdown = { onExportMarkdown() }
                        )
                    }
                }
            }

            ChatHeaderLineageStrip(
                session = session,
                lineage = session?.id?.let { lineageGraph.lineageOf(it) },
                allSessions = allSessions,
                onOpenSession = { vm.selectSession(it) },
                onMergeBranch = { vm.openMergeBranchDialog(it) },
                onUnarchive = { vm.toggleArchiveSession(it, false) }
            )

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
            if (currentChatProposals.isNotEmpty() && session != null) {
                MemoryProposalNotificationBanner(
                    proposals = currentChatProposals,
                    currentChatId = session.id,
                    busy = memoryBusy,
                    onApprove = { vm.approveMemoryProposal(it) },
                    onReject = { vm.rejectMemoryProposal(it) },
                    onOpenProposals = {
                        vm.memoryInitialTab.value = 1
                        showMemory = true
                    }
                )
            }

            com.forgemind.app.ui.components.TaskPlanStrip(vm)
            // Thin progress line while the agent works; a hairline divider otherwise.
            Box(modifier = Modifier.fillMaxWidth().height(2.dp)) {
                if (isRunningHere) {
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

            if (showChatSearch) ChatSearchControls(
                query = chatQuery,
                onQuery = { vm.chatSearchTarget.value = null; vm.chatSearchQuery.value = it },
                hits = chatHits,
                target = chatTarget,
                onTarget = { vm.chatSearchTarget.value = it },
                onClose = { vm.showChatSearch.value = false; vm.chatSearchQuery.value = ""; vm.chatSearchTarget.value = null },
                searching = chatSearchBusy
            )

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
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                androidx.compose.ui.graphics.Brush.radialGradient(
                                    colors = listOf(
                                        ForgeColors.AccentGlow,
                                        Color.Transparent
                                    ),
                                    radius = 640f
                                )
                            )
                    ) {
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
                                        .size(56.dp)
                                        .background(ForgeColors.AccentTint, ForgeRadius.ShapeM)
                                        .border(1.dp, ForgeColors.AccentText.copy(alpha = 0.35f), ForgeRadius.ShapeM),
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
                                val connectedParts = remember(
                                    needsKey, needsSetup, activeProvCfg, sshProfiles,
                                    connectedSshIds, sshReachability, safTreeUri, mcpServers, a11yConnected
                                ) {
                                    val liveSsh = sshProfiles.filter {
                                        it.enabled && (it.id in connectedSshIds || sshReachability[it.id] == true)
                                    }
                                    val isTermux: (com.forgemind.app.data.db.SshProfileEntity) -> Boolean = { p ->
                                        p.host == "127.0.0.1" || p.host.equals("localhost", ignoreCase = true) ||
                                            p.name.contains("termux", ignoreCase = true)
                                    }
                                    val termuxReady = liveSsh.any(isTermux)
                                    val remoteSshCount = liveSsh.count { !isTermux(it) }
                                    val connectedMcpCount = mcpServers.count {
                                        it.enabled && it.lastError.isNullOrBlank() && it.lastConnectedAt != null
                                    }
                                    buildList {
                                        if (!needsKey && !needsSetup) add(activeProvCfg.resolvedDisplayName(context))
                                        if (termuxReady) add("Termux")
                                        if (remoteSshCount > 0) add(if (remoteSshCount == 1) "SSH" else "SSH ($remoteSshCount)")
                                        if (!safTreeUri.isNullOrBlank()) add("SAF")
                                        if (connectedMcpCount > 0) add("MCP ($connectedMcpCount)")
                                        if (a11yConnected) add("Screen")
                                    }
                                }
                                Surface(
                                    color = ForgeColors.SurfaceCard,
                                    shape = ForgeRadius.ShapeM,
                                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle)
                                ) {
                                    Text(
                                        text = if (connectedParts.isNotEmpty()) {
                                            stringResource(R.string.chat_empty_stack_ready_fmt, connectedParts.joinToString(" · "))
                                        } else {
                                            stringResource(R.string.chat_empty_stack_minimal)
                                        },
                                        fontSize = ForgeType.Caption,
                                        color = if (connectedParts.isNotEmpty()) ForgeColors.AccentEmerald else ForgeColors.TextSecondary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                            WorkModeSelectorRow(
                                selected = currentWorkMode,
                                onSelect = { vm.setCurrentWorkMode(it) }
                            )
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
                            Text(
                                text = stringResource(R.string.chat_empty_try_slash),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextTertiary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ForgeRadius.ShapeS)
                                    .clickable { vm.updateComposerText("/") }
                                    .padding(vertical = 4.dp)
                            )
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
                    val lastAssistantKey = remember(displayTurns) {
                        displayTurns.lastOrNull { it.displayMessage.role == LlmRole.ASSISTANT.name }?.stableKey
                    }
                    Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().chatReadingTouchTracking(reading),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        if(historyPage.sessionId==session?.id && historyPage.hasOlder) item(key="history-load-older") {
                            TextButton(onClick={reading.follow=false;vm.loadOlderHistory()},modifier=Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.history_older,historyPage.start))
                            }
                        }
                        itemsIndexed(
                            displayTurns,
                            key = { _, it -> it.stableKey },
                            contentType = { _, it -> it.displayMessage.role }
                        ) { idx, turn ->
                            val msg = turn.displayMessage
                            val tail = turn.tailMessage
                            val isUserMsg = msg.role == LlmRole.USER.name
                            val hasCards = msg.toolCardsJson.isNotBlank() && msg.toolCardsJson != "[]"
                            val isAssistantInterrupted = !isUserMsg && !msg.isStreaming && (
                                msg.isError ||
                                    msg.content.trimEnd().endsWith("*(stopped)*") ||
                                    msg.content.trimEnd().endsWith("*(остановлено)*") ||
                                    msg.content.trim() == com.forgemind.app.agent.AgentEngine.STOPPED_BEFORE_ANSWER ||
                                    (msg.content.isBlank() && !hasCards)
                                )
                            val isLastUserWithoutReply = isUserMsg && idx == displayTurns.lastIndex
                            val isFinalAssistantInTurn = !isUserMsg && !msg.isStreaming && (
                                idx == displayTurns.lastIndex ||
                                    displayTurns[idx + 1].displayMessage.role == LlmRole.USER.name
                                )
                            val canRetry = !isRunningHere && (isFinalAssistantInTurn || isAssistantInterrupted || isLastUserWithoutReply)
                            val canEdit = !isRunningHere && (isUserMsg || (isFinalAssistantInTurn && !turn.isMergedTurn && tail.toolCallsJson == "[]"))
                            val switchInfo = turn.resolveBranchSwitch(branchView.switchInfoByMessageId)
                            val turnUsage = remember(turn.messageIds, usageByMessage) {
                                turn.messages.flatMap { usageByMessage[it.id].orEmpty() }
                            }

                            val pinnedHeight = ChatScrollPolicy.pinnedMinimumHeight(
                                readingSettings.chatPinAnswerStart, reading.pinnedMessageId == msg.id,
                                idx == displayTurns.lastIndex, turn.messages.any { it.isStreaming },
                                reading.pinnedMinHeightPx, listState.layoutInfo.viewportSize.height)
                            Column(Modifier.fillMaxWidth().heightIn(min = with(LocalDensity.current) { pinnedHeight.toDp() })) {
                            CompositionLocalProvider(LocalChatSearchQuery provides (if(showChatSearch) chatQuery else ""),
                                LocalChatSearchFocus provides (if(showChatSearch && turn.containsMessageId(chatTarget?.messageId)) chatTarget else null)) {
                            if (msg.excludedFromContext) Text(stringResource(R.string.chat_excluded_badge), color = ForgeColors.AccentAmber, fontSize = ForgeType.Caption)
                            ChatMessageBubble(
                                message = msg,
                                preambleContent = turn.preambleContent,
                                isSpeakingThis = isSpeakingTts && (speakingMessageId == msg.id || turn.containsMessageId(speakingMessageId)),
                                canRetry = canRetry,
                                canEdit = canEdit,
                                branchSwitch = switchInfo,
                                showActions = !msg.isStreaming,
                                isLastAssistant = turn.stableKey == lastAssistantKey,
                                providerLabel = msg.providerId?.let { providerLabels[it] },
                                onChangeModel = { showModelSheet = true },
                                onOpenApiJournal = { vm.openApiJournal(msg.sessionId) },
                                usageRecords = turnUsage,
                                onOpenUsage = { usageMessage = tail.id; showUsage = true },
                                onSelectBranch = { pKey, childId -> vm.selectMessageBranch(pKey, childId) },
                                onRetryClick = { vm.prepareRegeneration(tail) },
                                onBranchText = { text -> vm.prepareFragmentBranch(tail, text) },
                                onQuoteText = vm::quoteFragment,
                                onOpenThinking = { reading.follow = false; thinkingMessage = msg },
                                onExcludeContext = if(!msg.isStreaming && msg.role in setOf("USER", "ASSISTANT")) ({ vm.requestMessageExclusion(tail, turn.messageIds) }) else null,
                                onEditClick = { editingMessage = tail },
                                onSpeakClick = { vm.speakMessage(tail.id, msg.content) },
                                onCopyText = { vm.showToast(it) },
                                onSaveAttachment = onSaveAttachment,
                                onRestoreSnapshot = { vm.restoreSnapshot(it) },
                                onError = { vm.showToast(it) },
                                onOpenSourceSession = { srcId -> vm.selectSession(srcId) },
                                onToolQuickJump = { jump ->
                                    when (jump) {
                                        com.forgemind.app.ui.components.ToolQuickJump.OPEN_FILES -> vm.selectSection(AppSection.FILES)
                                        com.forgemind.app.ui.components.ToolQuickJump.OPEN_BROWSER -> vm.selectSection(AppSection.PREVIEW)
                                        com.forgemind.app.ui.components.ToolQuickJump.OPEN_TERMINAL -> vm.selectSection(AppSection.TERMINAL)
                                        com.forgemind.app.ui.components.ToolQuickJump.NONE -> Unit
                                    }
                                }
                            )
                            }
                            }
                        }
                        item(key = "__bottom_anchor__") {
                            Spacer(Modifier.height(1.dp))
                        }
                        if(pageHasNewer) item(key="history-load-newer") {
                            TextButton(onClick={reading.follow=false;vm.loadNewerHistory()},modifier=Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.history_newer,historyPage.viewRows.size-historyPage.end))
                            }
                        }
                    }
                    ScrollToBottomFab(
                        visible = (!isAtBottom || pageHasNewer) && visibleMessages.isNotEmpty(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 12.dp),
                        onClick = {
                            if(pageHasNewer) {jumpToLatestHistory=true;vm.showLatestHistory()}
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
                            onPreviousPage=if(pageHasOlder) ({vm.loadOlderHistory()}) else null,
                            onNextPage=if(pageHasNewer) ({vm.loadNewerHistory()}) else null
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
                    isAgentRunning = isRunningHere,
                    canSendNow = isRunningHere || runningAgentSessionIds.size < contextSettings.maxParallelChats.coerceIn(1, 8),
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
                    val elsewhere = pending.sessionId.isNotBlank() && pending.sessionId != session?.id
                    PendingApprovalBanner(
                        approval = pending,
                        onAllow = { vm.resolveApproval(pending.id, true) },
                        onDeny = { vm.resolveApproval(pending.id, false) },
                        onEditArguments = { vm.updateApprovalArguments(pending.id, it) },
                        onRemember = { vm.rememberApproval(pending.id) },
                        queueSize = pendingApprovals.size,
                        inOtherChat = elsewhere,
                        onOpenChat = if (elsewhere) ({ vm.selectSession(pending.sessionId) }) else null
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
                visible = isSpeakingTts && !handsFreeState.active,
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
                        text = if(isTtsPaused) stringResource(R.string.tts_paused_bar)
                            else when(speechPlaybackProgress.phase) {
                                com.forgemind.app.voice.SpeechPlaybackPhase.PREPARING -> stringResource(R.string.voice_phase_preparing)
                                com.forgemind.app.voice.SpeechPlaybackPhase.REQUESTING -> stringResource(R.string.voice_phase_requesting)
                                com.forgemind.app.voice.SpeechPlaybackPhase.RECEIVING -> stringResource(R.string.voice_phase_receiving)
                                com.forgemind.app.voice.SpeechPlaybackPhase.BUFFERING -> stringResource(R.string.voice_phase_buffering)
                                else -> speechPlaybackProgress.currentWord.ifBlank {stringResource(R.string.tts_speaking_bar)}
                            },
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

            androidx.compose.animation.AnimatedVisibility(visible = handsFreeState.active) {
                com.forgemind.app.ui.components.HandsFreeVoiceBar(
                    state = handsFreeState,
                    amplitude = if (handsFreeState.voiceModel.isNotBlank()) realtimeAmplitude else voiceAmplitude,
                    onAction = vm::onHandsFreeOrbTap,
                    onPause = vm::toggleHandsFreePause,
                    onEnd = vm::stopHandsFreeVoice,
                    onSettings = { toggleVoiceConversationSettings() },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            // Slash-command palette directly above composer when typing `/`
            val slashMatches = remember(composerText, a11yConnected) {
                com.forgemind.app.ui.components.ChatSlashCommandRegistry.match(
                    composerText = composerText,
                    playStoreBuild = com.forgemind.app.BuildConfig.PLAY_STORE_BUILD,
                    accessibilityConnected = a11yConnected
                )
            }
            if (slashMatches.isNotEmpty() && !commandMode) {
                val configuration = androidx.compose.ui.platform.LocalConfiguration.current
                val isRu = configuration.locales[0]?.language?.equals("ru", ignoreCase = true) == true
                SlashCommandPaletteBar(
                    commands = slashMatches,
                    onSelect = { cmd ->
                        when (cmd.action) {
                            com.forgemind.app.ui.components.SlashCommandAction.OPEN_STATUS_DASHBOARD -> {
                                vm.updateComposerText("")
                                showConnectionsSheet = true
                            }
                            com.forgemind.app.ui.components.SlashCommandAction.OPEN_CONTINUE_PROJECT -> {
                                vm.updateComposerText("")
                                session?.let { vm.openContinueProjectForSession(it.id) }
                            }
                            com.forgemind.app.ui.components.SlashCommandAction.EXPORT_MARKDOWN -> {
                                vm.updateComposerText("")
                                onExportMarkdown()
                            }
                            com.forgemind.app.ui.components.SlashCommandAction.INSERT_TERM_COMMAND -> {
                                vm.updateComposerText("/term ")
                            }
                            com.forgemind.app.ui.components.SlashCommandAction.INSERT_PROMPT -> {
                                vm.updateComposerText(if (isRu) cmd.starterTemplateRu else cmd.starterTemplateEn)
                            }
                        }
                    }
                )
            }

            // Composer: the only bordered element besides code blocks.
            val composerShape = ForgeRadius.ShapeL
            val isCommandDraft = commandMode || com.forgemind.app.ui.ChatTerminalCommand.extract(composerText) != null
            val hasDraft = composerText.isNotBlank() || draftAttachments.isNotEmpty()
            val dictatingHere = dictationSession != null && dictationSession?.sessionId == currentSession?.id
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

                if (isRecording || dictationTranscribing) {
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
                        Text(stringResource(if (dictationTranscribing) R.string.toast_transcribing_voice else R.string.chat_recording),
                            fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        LinearProgressIndicator(
                            progress = { smoothedAmp },
                            modifier = Modifier
                                .weight(1f)
                                .height(4.dp)
                                .clip(ForgeRadius.ShapeXS),
                            color = ForgeColors.TextPrimary,
                            trackColor = ForgeColors.SurfaceElevated
                        )
                        ForgeIconButton(
                            icon = FmIcons.Close,
                            contentDescription = stringResource(R.string.action_cancel),
                            onClick = { vm.cancelVoiceRecording() },
                            tint = ForgeColors.TextSecondary,
                            size = 32.dp,
                            iconSize = 16.dp
                        )
                    }
                }

                val inputHint = stringResource(R.string.chat_input_hint)
                Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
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
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 8.dp, vertical = 13.dp)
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
                    com.forgemind.app.ui.components.ChatComposerPrimaryAction(
                        command = isCommandDraft, running = isRunningHere, hasDraft = hasDraft, dictating = dictatingHere,
                        onSend = { vm.sendMessage() },
                        onNow = { vm.sendMessage(mode = QueuedInputMode.NEXT_STEP) },
                        onStop = { vm.stopAgent(session?.id) })
                }
                com.forgemind.app.ui.components.ChatComposerSecondaryActions(
                    command = isCommandDraft, running = isRunningHere, hasDraft = hasDraft, dictating = dictatingHere,
                    onAfter = { vm.sendMessage(mode = QueuedInputMode.AFTER_RUN) },
                    onStop = { vm.stopAgent(session?.id) })

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp)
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
                        contentDescription = if (commandMode) stringResource(R.string.action_close) + " · " + stringResource(R.string.chat_cmd_mode_desc) else stringResource(R.string.chat_cmd_mode_desc),
                        onClick = { vm.setCommandMode(!commandMode) },
                        active = commandMode,
                        activeColor = ForgeColors.AccentAmber,
                        tint = if (commandMode) ForgeColors.AccentAmber else ForgeColors.TextSecondary,
                        size = 44.dp,
                        iconSize = 19.dp
                    )
                    run {
                        Box(modifier = Modifier.weight(1f)) {
                            val tickerEnabled = vm.edgeWorkspaceConfig.collectAsState().value.tickerEnabled
                            val turboDesc = stringResource(if (agentBrowserTurbo) R.string.turbo_toggle_turn_off else R.string.turbo_toggle_turn_on)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(36.dp)
                                    .clip(ForgeRadius.ShapeM)
                                    .background(ForgeColors.SurfaceElevated)
                                    .clickable(onClickLabel = connSheetLabel) { showConnectionsSheet = true }
                                    .semantics { contentDescription = connSheetLabel }
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                com.forgemind.app.ui.components.ConnectionMarqueeRow(
                                    modifier = Modifier.weight(1f).height(36.dp)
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
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                    }
                    com.forgemind.app.ui.components.ChatDictationMic(
                        mode = voiceSettings.dictationMode, chatId = currentSession?.id, recording = isRecording,
                        enabled = !dictationTranscribing && !handsFreeState.active,
                        onToggle = { if (vm.chatDictation.value != null || isRecording || canStartDictation(tap = true)) vm.toggleChatDictation(quickActionsWindowed) },
                        onStartHold = {
                            if (vm.chatDictation.value != null || isRecording) { vm.toggleChatDictation(quickActionsWindowed); null }
                            else if (canStartDictation(tap = false)) vm.startChatDictation(quickActionsWindowed) else null
                        },
                        onFinishHold = vm::finishChatDictation, onCancelHold = vm::cancelChatDictation)
                    com.forgemind.app.ui.components.ChatHandsFreeButton(
                        active = handsFreeState.active,
                        enabled = handsFreeState.active || !isRecording && !dictationTranscribing,
                        onStart = { launchHandsFreeVoice() }, onStop = vm::stopHandsFreeVoice)
                }
            }
        }
    }

    pendingChatCommand?.let { ChatCommandConfirmDialog(it, vm::confirmChatCommand, vm::dismissChatCommand) }

    if (showModelSheet && session?.chatMode=="spark") {
        LaunchedEffect(session?.id) { vm.openSparkEditor(session?.id); showModelSheet=false }
    }
    if (showModelSheet && session?.chatMode!="spark") {
        ModelPickerBottomSheet(
            currentProviderId = activeProvId,
            currentModelId = session?.modelId ?: activeProvCfg.modelId,
            providerConfigs = providerConfigs,
            hiddenBuiltInProviders = hiddenBuiltInProviders,
            providerHealth = providerHealth,
            scannedModels = scannedModels,
            favoriteModels = favoriteModels,
            onScanModels = { cfg, cb -> vm.scanModelsForProvider(cfg, onStatus = cb) },
            onToggleFavorite = { provId, modelId -> vm.toggleFavoriteModel(provId, modelId) },
            onRemoveFavorite = vm::removeFavoriteModel,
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
        com.forgemind.app.ui.components.RestoreDialogDensity {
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
                    .navigationBarsPadding()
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
                            checkedThumbColor = ForgeColors.OnAccentFill,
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
                WorkspaceLiveStatusSection(
                    vm = vm,
                    onOpenSettingsTab = onOpenSettingsTab,
                    onOpenSchedules = { vm.showSchedules.value = true },
                    onDismissSheet = { showConnectionsSheet = false }
                )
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
                    },
                    onOpenSettingsTab = { target ->
                        showConnectionsSheet = false
                        onOpenSettingsTab(target)
                    },
                    onAccessibilityDisclosureAccepted = { vm.recordAccessibilityDisclosureAccepted() }
                )
            }
        }
        }
    }

    val teamParent by vm.teamWorkspaceSession.collectAsState()
    teamParent?.takeIf { it==currentSession?.id }?.let { TeamWorkspaceDialog(vm,it) }
    if (showAssistants) AssistantProfilesDialog(vm) { showAssistants = false }
    if (showMemory) MemoryManagerDialog(vm) { showMemory = false }

    if (showCompactConfirmDialog && session?.chatMode=="spark" && sparkUsage!=null) {
        SparkContextDialog(vm,session,voiceSettings,sparkStates[session.id],sparkUsage) {showCompactConfirmDialog=false}
    }
    if (showCompactConfirmDialog && session != null && session.chatMode!="spark") {
        val inheritedLimit = com.forgemind.app.data.memory.AssistantPolicy.historyLimit(-1,
            assistantProfiles.firstOrNull { it.id == session.assistantId }?.historyMessageLimit, activeProvCfg.historyMessageLimit)
        val effectiveDialogLimit = com.forgemind.app.agent.ContextHistoryPolicy.effectiveLimit(session.historyMessageLimit, inheritedLimit)
        val activeBranchForDialog = if (historyPage.sessionId == session.id) historyPage.branch.activeMessages else emptyList()
        val hasDialogHistory = historyPage.sessionId != session.id ||
            activeBranchForDialog.isNotEmpty() ||
            chatArchiveContext.summary.isNotBlank()
        val dialogTokens = if (hasDialogHistory) session.estimatedContextTokens.coerceAtLeast(0) else 0
        val effectiveReserve = ContextWindowResolver.effectiveOutputReserve(activeProvCfg.maxTokens, contextWindow)
        val contextSelection = com.forgemind.app.agent.ContextHistoryPolicy.select(
            com.forgemind.app.agent.ContextExclusionPolicy.eligible(activeBranchForDialog).filter { it.orderIndex >= chatArchiveContext.upToOrder },
            effectiveDialogLimit,false,contextSettings.keepRecentToolResults)
        val recentTools=contextSelection.messages.filter {it.role=="TOOL"}.takeLast(contextSettings.keepRecentToolResults.coerceIn(1,100)).map {it.id}.toSet()
        val longIds=if (historyPage.sessionId == session.id) historyPage.fullHeaders.filter {it.longContent}.map {it.graph.id}.toSet() else emptySet()
        val foldedCount=if(contextSettings.preserveFullHistoryPrefix || !contextSettings.collapseOldToolResults) 0 else
            contextSelection.messages.count {it.role=="TOOL" && it.id !in recentTools && it.id in longIds}
        ContextControlsDialog(
            session = session,
            displayedTokens = dialogTokens,
            contextWindow = contextWindow,
            reserve = effectiveReserve,
            inheritedLimit = inheritedLimit,
            preserveFullHistoryPrefix = contextSettings.preserveFullHistoryPrefix,
            checkpoints = checkpoints,
            busy = compactionBusy,
            agentBusy = isRunningHere,
            omitted = contextSelection.omittedMessages,
            folded = foldedCount,
            compactionHistory = compressionEvents.filter { it.sessionId == session.id },
            autoCompactionPaused = session.id in compactionFailures,
            databaseMode = chatArchiveContext.databaseMode,
            effectiveSummaryLength = chatArchiveContext.summary.length,
            compactionChunkTokens = contextSettings.compactionChunkTokens,
            onCompactionChunkTokens = { chunkTok ->
                vm.saveAgentSettings(contextSettings.copy(compactionChunkTokens = chunkTok))
            },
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
                            color = if (agentBrowserTurbo) ForgeColors.TextPrimary else ForgeColors.contentOn(ForgeColors.AccentAmber)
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

    promptDialogSession?.let { targetSession ->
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

    editingMessage?.takeIf { it.sessionId == currentSession?.id }?.let { targetMsg ->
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
                        enabled = draftText.isNotBlank() && !isAgentRunning,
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
    val draftAttachments by vm.draftAttachments.collectAsState()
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
    var attachingKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var filterState by remember { mutableStateOf(FileListFilterState()) }
    val draftAttachmentNames = remember(draftAttachments) { draftAttachments.mapTo(HashSet()) { it.name } }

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

    com.forgemind.app.ui.components.RestoreDialogDensity {
    val maxAttachH = minOf(670.dp, androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.88f)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier
                .imePadding()
                .fillMaxWidth(0.95f)
                .heightIn(max = maxAttachH)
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

                if (currentPath.isNotBlank() && currentPath.trim() != "/") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(
                            onClick = {
                                val trimmed = currentPath.trimEnd('/')
                                val parent = trimmed.substringBeforeLast('/', "")
                                currentPath = if (trimmed.startsWith("/") && parent.isBlank()) "/" else parent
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
                            val picked = key in attachedKeys && (item.isDirectory || item.name in draftAttachmentNames)
                            val attaching = key in attachingKeys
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
                                    .clickable(enabled = item.isDirectory || (!picked && !attaching)) {
                                        if (item.isDirectory) {
                                            currentPath = item.path
                                        } else {
                                            attachingKeys = attachingKeys + key
                                            vm.attachWorkspaceItemInChat(item) { ok ->
                                                attachingKeys = attachingKeys - key
                                                if (ok) attachedKeys = attachedKeys + key
                                            }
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
                                        if (attaching && !item.isDirectory) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                                color = ForgeColors.AccentBlue
                                            )
                                        } else {
                                            Icon(
                                                imageVector = rowIcon,
                                                contentDescription = null,
                                                tint = rowTint,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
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
                                            enabled = !attaching && !picked,
                                            onClick = {
                                                attachingKeys = attachingKeys + key
                                                vm.attachWorkspaceFolderInChat(item, switchToChat = false) { ok ->
                                                    attachingKeys = attachingKeys - key
                                                    if (ok) attachedKeys = attachedKeys + key
                                                }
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
    onScanModels: (ProviderConfig, (String, Boolean) -> Unit) -> Unit,
    onToggleFavorite: (String, String) -> Unit,
    onRemoveFavorite: (String, String) -> Unit,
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
    if (allOrderedProviders.isEmpty()) {
        com.forgemind.app.ui.components.CompactFeatureDialog(stringResource(R.string.chat_provider_modal_title), onDismiss) {
            Text(stringResource(R.string.providers_empty_hint), color = ForgeColors.TextSecondary)
            val orphanFavorites = favoriteModels.distinct().mapNotNull { token ->
                val provider = token.substringBefore("::", ""); val model = token.substringAfter("::", "")
                if (provider.isBlank() || model.isBlank()) null else Triple(token, provider, model)
            }
            if (orphanFavorites.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                items(orphanFavorites, key = { it.first }) { (_, provider, model) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$model · $provider", Modifier.weight(1f), color = ForgeColors.TextSecondary, maxLines = 2)
                        IconButton(onClick = { onRemoveFavorite(provider, model) }) {
                            Icon(FmIcons.Close, stringResource(R.string.model_favorite_remove, model))
                        }
                    }
                }
            }
            Button(onClick = { onDismiss(); onOpenSettings() }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.providers_add_template))
            }
        }
        return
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
    var scanNotesByProv by remember { mutableStateOf<Map<String, Pair<String, Boolean>>>(emptyMap()) }
    var scanningProviders by remember { mutableStateOf<Set<String>>(emptySet()) }
    val scanning = selectedProv in scanningProviders
    val scanNoteEntry = scanNotesByProv[selectedProv]

    val catalog = remember(scannedModels[selectedProv], cfg.savedModels) {
        PreparedModelCatalog.from(
            ModelScanner.mergeSavedModels(scannedModels[selectedProv].orEmpty(), cfg)
        )
    }

    // Auto-scan live models when switching to a configured provider with an empty cache
    LaunchedEffect(selectedProv) {
        val rawScanned = scannedModels[selectedProv].orEmpty()
        val hasCreds = cfg.isReadyForUse() || provType == ProviderType.OPENROUTER
        val targetProv = cfg.providerId
        if (rawScanned.isEmpty() && hasCreds && targetProv !in scanningProviders) {
            scanningProviders = scanningProviders + targetProv
            onScanModels(cfg) { msg, isError ->
                scanningProviders = scanningProviders - targetProv
                scanNotesByProv = scanNotesByProv + (targetProv to (msg to isError))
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

    com.forgemind.app.ui.components.RestoreDialogDensity {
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
                .imePadding()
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
                                val targetProv = cfg.providerId
                                scanningProviders = scanningProviders + targetProv
                                onScanModels(cfg) { msg, isError ->
                                    scanningProviders = scanningProviders - targetProv
                                    scanNotesByProv = scanNotesByProv + (targetProv to (msg to isError))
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
                        val missingFromCatalog = scannedModels[favProv]?.none { it.id == favModel } == true
                        val isCurrentFav = favProv == currentProviderId && favModel == currentModelId
                        val pShort = (providerConfigs[favProv] ?: ProviderConfig(favProv)).resolvedDisplayName(sheetCtx)
                        FilterChip(
                            selected = isCurrentFav,
                            onClick = { if (favProv in providerConfigs) onSelectModel(favProv, favModel) },
                            leadingIcon = {
                                Icon(FmIcons.StarFilled, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(14.dp))
                            },
                            trailingIcon = {
                                ForgeIconButton(
                                    icon = FmIcons.Close,
                                    contentDescription = stringResource(R.string.model_favorite_remove, favModel),
                                    onClick = { onRemoveFavorite(favProv, favModel) },
                                    size = 32.dp, iconSize = 15.dp
                                )
                            },
                            label = {
                                Text(
                                    "${favModel.substringAfterLast('/')} · $pShort" +
                                        if (missingFromCatalog) "\n" + stringResource(R.string.model_favorite_missing) else "",
                                    fontSize = ForgeType.Caption,
                                    maxLines = 2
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
            val effectiveCtxTokens = cfg.resolveContextWindowForModel(
                targetModelId = activeModelForProv,
                scannedContextLength = scannedCtxForActive,
                preferStoredCurrent = (cfg.effectiveCategory() == ProviderCategory.LOCAL_LAN ||
                    cfg.effectiveCategory() == ProviderCategory.CUSTOM) && scannedCtxForActive == null
            )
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
                                    val parsed = customCtxDigits.toIntOrNull()?.coerceIn(1_024, 16_777_216)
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
                                Icon(
                                    FmIcons.Close,
                                    contentDescription = stringResource(R.string.action_clear),
                                    modifier = Modifier.size(15.dp)
                                )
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
                        onClick = { onSelectModel(selectedProv, customModel.trim().ifBlank { cfg.modelId }) },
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

            scanNoteEntry?.let { (noteText, isError) ->
                Text(
                    noteText,
                    fontSize = ForgeType.Caption,
                    color = if (isError) ForgeColors.DangerRed else ForgeColors.AccentEmerald
                )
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
                                        if (m.capabilities.hasAnyKnown()) {
                                            Text(
                                                text = m.capabilities.label(),
                                                fontSize = ForgeType.Caption,
                                                color = ForgeColors.TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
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
                                            contentDescription = stringResource(
                                                if (isFav) R.string.drawer_unpin else R.string.drawer_pin
                                            ),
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
    canSendNow: Boolean = true,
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
                if (!now && canSendNow) {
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
