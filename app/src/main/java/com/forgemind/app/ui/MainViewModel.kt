package com.forgemind.app.ui

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import com.forgemind.app.data.model.SparkChatConfig
import com.forgemind.app.data.model.RealtimeContextSettings
import com.forgemind.app.data.model.effectiveRealtimeProfile
import com.forgemind.app.data.model.ChatDialogueMode
import com.forgemind.app.data.model.SpeechConnectionKind
import com.forgemind.app.data.model.isSparkDialogue

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.StringRes
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.forgemind.app.data.model.ChatContentSearch
import com.forgemind.app.data.model.ChatSearchHit
import com.forgemind.app.data.prefs.ChatDraft
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.R
import com.forgemind.app.bridge.InAppDocumentParser
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.TerminalViewMode
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.i18n.LocaleHelper
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.db.SqliteRowBounds
import com.forgemind.app.data.db.SshProfileEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.ConversationBranching
import com.forgemind.app.data.model.EdgeWorkspaceConfig
import com.forgemind.app.data.model.McpHostSettings
import com.forgemind.app.data.model.McpToolInfo
import com.forgemind.app.data.model.McpTransport
import com.forgemind.app.data.model.ModelInfo
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderCategory
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.ReasoningEffort
import com.forgemind.app.data.model.ResolvedBranchView
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.SttProviderType
import com.forgemind.app.data.model.TtsProviderType
import com.forgemind.app.data.model.UiThemeSettings
import com.forgemind.app.data.model.VoiceSettings
import com.forgemind.app.data.model.RealtimeVoiceProvider
import com.forgemind.app.data.model.realtimeProfile
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.data.model.WorkspaceFileItem
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.llm.ConnectionTestResult
import com.forgemind.app.llm.DiscoveredLanAiServer
import com.forgemind.app.llm.LanAiScanner
import com.forgemind.app.llm.ModelScanner
import com.forgemind.app.voice.SttFallbackPolicy
import com.forgemind.app.voice.TtsManager
import com.forgemind.app.voice.XttsHealthStatus
import com.forgemind.app.voice.realtime.RealtimeVoiceCatalog
import com.forgemind.app.voice.realtime.RealtimeCatalogState
import com.forgemind.app.voice.realtime.VoiceCatalogList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.debounce
import com.forgemind.app.data.history.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import com.forgemind.app.agent.QueuedInputMode
import com.forgemind.app.agent.QueuedUserInput

enum class EditorTabKind {
    TEXT_CODE,
    MARKDOWN,
    IMAGE,
    PDF,
    DOCUMENT,
    ARCHIVE,
    BINARY
}

data class OpenEditorTab(
    val id: String,
    val title: String,
    val path: String,
    val env: WorkspaceEnvType,
    val content: String = "",
    val isDirty: Boolean = false,
    val sshServerId: String? = null,
    val version: Long = 0L,
    val kind: EditorTabKind = EditorTabKind.TEXT_CODE,
    val localCachePath: String? = null,
    val sizeBytes: Long = 0L,
    val mimeType: String = "application/octet-stream",
    val subtitle: String? = null,
    val diskSha256: String? = null,
    val bufferRevision: Long = 1L,
    val diskRevision: Long = 1L,
    val externalChanged: Boolean = false
) {
    val hasConflict: Boolean get() = isDirty && externalChanged
}

enum class AppSection(val label: String) {
    CHAT("Chat"),
    FILES("AI Files"),
    TERMINAL("Terminal"),
    PREVIEW("Browser"),
    SETTINGS("Settings")
}

data class FileClipboardEntry(
    val item: WorkspaceFileItem,
    val isCut: Boolean
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val c = (application as ForgeMindApp).container
    private val agentSettingsWriteMutex = kotlinx.coroutines.sync.Mutex()

    val taskPauseState = c.agentEngine.taskPauseState
    val taskPlanDialogSession = MutableStateFlow<String?>(null)
    val taskPlanDialogState = taskPlanDialogSession.flatMapLatest { sid ->
        if (sid == null) flowOf(null) else c.taskPlans.observe(sid).map { com.forgemind.app.agent.tasks.OwnedTaskPlan(sid,it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val runningTaskPlan = c.agentEngine.runningSessionId.flatMapLatest { sid ->
        if (sid == null) flowOf(null) else c.taskPlans.observe(sid).map { com.forgemind.app.agent.tasks.OwnedTaskPlan(sid,it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun openTaskPlan(sessionId: String? = null) { taskPlanDialogSession.value = sessionId ?: currentSessionId.value }
    fun closeTaskPlan() { taskPlanDialogSession.value = null }
    private val actionJournal by lazy { com.forgemind.app.data.history.SessionActionJournal(com.forgemind.app.data.history.RoomActionJournalStore(c.db)) }
    suspend fun taskJournalPage(sessionId:String,beforeId:String?,onlyErrors:Boolean,category:String="all") = withContext(Dispatchers.IO) {
        actionJournal.page(sessionId,beforeId,30,onlyErrors,category)
    }
    suspend fun taskJournalResult(sessionId:String,messageId:String) = withContext(Dispatchers.IO) {
        actionJournal.result(sessionId,messageId)
    }

    fun requestTaskPause(sessionId: String? = null) = c.agentEngine.requestTaskPause(sessionId)
    fun resumeLiveTask(sessionId: String? = null) = c.agentEngine.resumeLiveTask(sessionId)
    fun confirmExternalTaskActions(sessionId: String) { viewModelScope.launch {
        try { c.taskPlans.confirmExternalActions(sessionId) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { showToast(failure.message.orEmpty()) }
    } }
    fun resumeSavedTask(sessionId: String) { viewModelScope.launch {
        try { c.agentEngine.resumeSavedTask(sessionId) { reply ->
            c.ttsManager.speakAutoReply(null, reply, c.settingsRepo.voiceSettings.value)
        } }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { showToast(failure.message.orEmpty()) }
    } }
    fun startPlannedTask(sessionId: String, goal: String) {
        if (c.agentEngine.isSessionRunning(sessionId) || goal.isBlank()) return
        viewModelScope.launch {
            try {
                c.taskPlans.enablePlanning(sessionId, goal)
                c.agentEngine.sendUserTurn(sessionId, str(R.string.task_start_prompt, goal), emptyList()) { reply ->
                    c.ttsManager.speakAutoReply(null, reply, c.settingsRepo.voiceSettings.value)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { showToast(failure.message.orEmpty()) }
        }
    }

    fun leaveTaskMode(sessionId: String) { viewModelScope.launch {
        try { c.taskPlans.disablePlanning(sessionId) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { showToast(failure.message.orEmpty()) }
    } }

    val apiRequestRecords = c.apiJournal.records
    val activeApiRequests = c.apiJournal.hub.active
    val apiJournalEnabled = c.apiJournal.enabled
    val apiJournalStorageError = c.apiJournal.storageError
    val apiJournalVisible = MutableStateFlow(false)
    val apiJournalSession = MutableStateFlow<String?>(null)
    fun openApiJournal(sessionId: String? = null) { apiJournalSession.value = sessionId; apiJournalVisible.value = true }
    fun closeApiJournal() { apiJournalVisible.value = false }
    fun setApiJournalEnabled(value: Boolean) = c.apiJournal.setEnabled(value)
    fun clearApiJournal() = c.apiJournal.clear()

    val setupWizard = com.forgemind.app.setup.SetupWizardStore(application)
    private val _settingsLoaded = MutableStateFlow(false)
    val settingsLoaded = _settingsLoaded.asStateFlow()
    val setupPreparingTermux = MutableStateFlow(false)
    val setupTermuxResult = MutableStateFlow<String?>(null)

    fun prepareTermuxForSetup() {
        if (setupPreparingTermux.value) return
        setupPreparingTermux.value = true
        viewModelScope.launch {
            try {
                // Persist before dispatch. Recreating the process must not replay a package install.
                withContext(Dispatchers.IO) { setupWizard.recordPreparationAttempt() }
                com.forgemind.app.setup.TermuxHelperSetup.prepare(getApplication())
                check(c.termuxBridge.remote.available())
                c.termuxBridge.refreshConnectionStates()
                c.termuxPackageInventory.refreshAsync(viewModelScope, reason = "termux_setup", force = true)
                setupTermuxResult.value = str(R.string.daemon_ready)
                inspectConnectionCenter()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                setupTermuxResult.value = str(R.string.setup_install_failed) + "\n" + failure.message.orEmpty()
            } finally { setupPreparingTermux.value = false }
        }
    }

    fun reconnectTermuxBridge(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                setupTermuxResult.value = null
                var ok = c.termuxBridge.remote.available()
                val appCtx = getApplication<ForgeMindApp>()
                if (!ok && com.forgemind.app.bridge.TermuxDaemonApi.configured(appCtx)) {
                    runCatching {
                        com.forgemind.app.setup.TermuxHelperSetup.ensureRunningOnLaunch(appCtx, force = true)
                    }
                    ok = c.termuxBridge.remote.available()
                }
                c.termuxBridge.refreshConnectionStates()
                if (ok) {
                    c.termuxPackageInventory.refreshAsync(viewModelScope, reason = "termux_reconnect", force = true)
                }
                refreshConnectionIndicators()
                inspectConnectionCenter()
            } finally {
                onDone()
            }
        }
    }

    private val localizedAppContext: Context
        get() = LocaleHelper.wrapContext(getApplication())

    private fun str(@StringRes resId: Int, vararg args: Any): String =
        if (args.isEmpty()) localizedAppContext.getString(resId)
        else localizedAppContext.getString(resId, *args)

    val providerConfigs = c.settingsRepo.providerConfigs
    val activeProviderId = c.settingsRepo.activeProviderId
    val hiddenBuiltInProviders: StateFlow<Set<String>> = c.settingsRepo.hiddenBuiltInProviders
    val quickSettingStore get() = c.quickSettings.store
    fun observeQuickSetting(binding: com.forgemind.app.data.model.QuickControlBinding): kotlinx.coroutines.flow.Flow<kotlinx.serialization.json.JsonElement?> {
        val family = com.forgemind.app.quickcontrols.QuickSettingSchema.find(binding.id)?.family ?: return flowOf(null)
        val changes: kotlinx.coroutines.flow.Flow<*> = when (family) {
            com.forgemind.app.quickcontrols.QuickSettingFamily.AGENT -> agentSettings
            com.forgemind.app.quickcontrols.QuickSettingFamily.VOICE -> voiceSettings
            com.forgemind.app.quickcontrols.QuickSettingFamily.SEARCH -> searchSettings
            com.forgemind.app.quickcontrols.QuickSettingFamily.THEME -> uiThemeSettings
            com.forgemind.app.quickcontrols.QuickSettingFamily.EDGE -> edgeWorkspaceConfig
            com.forgemind.app.quickcontrols.QuickSettingFamily.MCP_HOST -> mcpHostSettings
            com.forgemind.app.quickcontrols.QuickSettingFamily.ARCHIVE -> chatArchiveSettings
            com.forgemind.app.quickcontrols.QuickSettingFamily.LOCAL_AI -> c.settingsRepo.localAiSettings
            com.forgemind.app.quickcontrols.QuickSettingFamily.PROVIDER -> combine(providerConfigs, activeProviderId) { configs, id -> configs to id }
        }
        return changes.map { c.quickSettings.store.read(binding) }
    }
    suspend fun commitQuickSetting(binding: com.forgemind.app.data.model.QuickControlBinding, input: String): Boolean {
        return try {
            val spec = requireNotNull(com.forgemind.app.quickcontrols.QuickSettingSchema.find(binding.id))
            c.quickSettings.store.set(binding, com.forgemind.app.quickcontrols.QuickSettingSchema.fromInput(spec, input))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { showToast("Не удалось сохранить. Проверьте значение и доступность подключения."); false }
    }
    fun toggleQuickSetting(binding: com.forgemind.app.data.model.QuickControlBinding) { viewModelScope.launch {
        try { c.quickSettings.store.toggle(binding) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { showToast("Настройка недоступна. Проверьте подключение кнопки.") }
    } }
    fun pinQuickControl(binding: com.forgemind.app.data.model.QuickControlBinding, title: String) { viewModelScope.launch {
        if (!com.forgemind.app.quickcontrols.QuickControlActions.isKnown(binding.id)) return@launch
        c.settingsRepo.updateEdgeWorkspaceConfig { current ->
            val existing = current.triggers.firstOrNull { it.quickControl == binding }
            current.copy(buttonsCollapsed = false, triggers = if (existing != null) current.triggers.map {
                if (it.id == existing.id) it.copy(enabled = true, showEdgeButton = true) else it
            } else current.triggers + com.forgemind.app.quickcontrols.QuickControlActions.newTrigger(binding, title).copy(
                edgeOffsetFraction = (.2f + (current.triggers.size % 6) * .11f).coerceAtMost(.86f)))
        }
        showToast("Кнопка добавлена. Удерживайте её, чтобы изменить вид и положение.")
    } }
    private val _quickChatRequest = MutableStateFlow<com.forgemind.app.quickcontrols.QuickChatRequest?>(null)
    val quickChatRequest = _quickChatRequest.asStateFlow()
    private var quickChatRequestSequence = 0L
    fun requestQuickChatAction(binding: com.forgemind.app.data.model.QuickControlBinding, windowed: Boolean = true) { viewModelScope.launch {
        val action = com.forgemind.app.quickcontrols.QuickChatAction.fromId(binding.id) ?: return@launch
        val origin = currentSessionId.value
        val target = binding.targetId ?: origin
        if (target.isNullOrBlank() || withContext(Dispatchers.IO) { c.db.sessionDao().getById(target) } == null) {
            showToast("Сначала откройте чат. Закреплённый чат мог быть удалён."); return@launch
        }
        if (!com.forgemind.app.quickcontrols.QuickChatDispatch.stillRelevant(origin, currentSessionId.value, target)) return@launch
        if (target != currentSessionId.value) selectSession(target)
        val request = com.forgemind.app.quickcontrols.QuickChatRequest(++quickChatRequestSequence, action, target, windowed)
        _quickChatRequest.value = request
        viewModelScope.launch {
            kotlinx.coroutines.delay(10_000)
            _quickChatRequest.compareAndSet(request, null)
        }
    } }
    fun claimQuickChatAction(request: com.forgemind.app.quickcontrols.QuickChatRequest): Boolean =
        request.sessionId == currentSessionId.value && _quickChatRequest.compareAndSet(request, null)

    val uiThemeSettings: StateFlow<UiThemeSettings> = c.settingsRepo.uiThemeSettings
    val edgeWorkspaceConfig: StateFlow<EdgeWorkspaceConfig> = c.settingsRepo.edgeWorkspaceConfig
    private val _pendingSettingsTab = MutableStateFlow<String?>(null)
    val pendingSettingsTab: StateFlow<String?> = _pendingSettingsTab.asStateFlow()
    private val _navigationRequests = kotlinx.coroutines.flow.MutableSharedFlow<Pair<AppSection, String?>>(extraBufferCapacity = 16)
    val navigationRequests: kotlinx.coroutines.flow.SharedFlow<Pair<AppSection, String?>> = _navigationRequests.asSharedFlow()
    private val _pendingEditEdgeTriggerId = MutableStateFlow<String?>(null)
    val pendingEditEdgeTriggerId: StateFlow<String?> = _pendingEditEdgeTriggerId.asStateFlow()

    fun saveEdgeWorkspaceConfig(config: EdgeWorkspaceConfig) {
        viewModelScope.launch {
            c.settingsRepo.saveEdgeWorkspaceConfig(config)
        }
    }

    fun updateEdgeWorkspaceConfig(transform: (EdgeWorkspaceConfig) -> EdgeWorkspaceConfig) {
        viewModelScope.launch {
            c.settingsRepo.updateEdgeWorkspaceConfig(transform)
        }
    }

    fun removeEdgeTrigger(triggerId: String) {
        updateEdgeWorkspaceConfig { current ->
            current.copy(triggers = current.triggers.filterNot { it.id == triggerId && !it.isMasterDock() })
        }
    }

    fun toggleAiTicker() {
        updateEdgeWorkspaceConfig { it.copy(tickerEnabled = !it.tickerEnabled) }
    }

    fun setEdgeLayoutLocked(locked: Boolean) {
        updateEdgeWorkspaceConfig { cur ->
            if (cur.layoutLocked == locked) cur else cur.copy(layoutLocked = locked)
        }
    }

    fun updateTickerFontSize(sp: Float) {
        updateEdgeWorkspaceConfig { it.copy(tickerFontSizeSp = sp.coerceIn(9f, 24f)) }
    }

    fun updateTickerYFraction(yFraction: Float) {
        updateEdgeWorkspaceConfig { it.copy(tickerYFraction = yFraction.coerceIn(0.0f, 1.0f)) }
    }

    /**
     * Unified live AI feed for the translucent marquee ticker (both inside Classic mode and global overlay):
     * emits Triple(messageKey, text, isStreaming).
     */
    val liveTickerFeed: StateFlow<Triple<String, String, Boolean>> by lazy {
        combine(
            c.agentEngine.liveStreamingMessage,
            c.agentEngine.isRunning,
            c.agentEngine.statusBanner,
            _currentSessionId.flatMapLatest { sid ->
                if (sid == null) flowOf(null)
                else c.db.messageDao().observeLatestAssistant(sid)
                    .retryWhen { cause, attempt ->
                        if (attempt == 0L && SqliteRowBounds.isCursorWindowOverflow(cause)) {
                            withContext(Dispatchers.IO) { c.db.repairOversizedRows() }
                            true
                        } else false
                    }
                    .catch { cause ->
                        android.util.Log.e("MainViewModel", "Failed to observe latest assistant for $sid", cause)
                        emit(null)
                    }
            }
        ) { live, running, banner, latestDb ->
            when {
                live != null && live.content.isNotBlank() -> Triple(live.id, live.content, true)
                running && !banner.isNullOrBlank() -> Triple("status_${banner.hashCode()}", banner, true)
                running -> Triple("status_thinking", str(R.string.ticker_ai_thinking), true)
                latestDb != null && latestDb.content.isNotBlank() -> Triple(latestDb.id, latestDb.content, false)
                else -> Triple("idle", str(R.string.ticker_idle_hint), false)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Triple("idle", "", false))
    }

    fun openSettingsTab(tabName: String) {
        if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD && tabName.equals("LICENSE", ignoreCase = true)) return
        _pendingSettingsTab.value = tabName
        c.selectedSection.value = AppSection.SETTINGS
        _navigationRequests.tryEmit(AppSection.SETTINGS to tabName)
    }
    val historySyncProfile get()=c.historySync.profile
    val historySyncProfiles get()=c.historySync.savedProfiles
    val historySyncState get()=c.historySync.state
    val historySyncSettingsBusy get()=c.historySync.settingsBusy
    val historySyncComparison get()=c.historySync.comparison
    val historyOwner get()=c.historyOwner
    val historySyncController get()=c.historySync
    val historyIntentOwner get()=c.historyIntentOwner
    fun copyHistoryOwnerSnapshot(id:String,onReady:()->Unit) {
        if(archiveBusy.value)return
        c.historyOwner.copyArchive(id){file->
            if(archiveBusy.value)file.delete()
            else {openBackupPreview(com.forgemind.app.data.archive.ArchiveImportMode.COPY){file}
                viewModelScope.launch(Dispatchers.Main){onReady()}}
        }
    }
    suspend fun openHistorySyncReview(review:com.forgemind.app.data.sync.HistorySyncReview)=c.historySync.openReview(review)
    fun historySyncReviewChoices(review:com.forgemind.app.data.sync.HistorySyncReview)=c.historySync.reviewChoices(review)
    fun keepHistorySyncReviewChoices(review:com.forgemind.app.data.sync.HistorySyncReview,
        choices:com.forgemind.app.data.sync.HistorySyncReviewChoices){c.historySync.retainReviewChoices(review,choices)}
    fun resolveHistorySyncReview(review:com.forgemind.app.data.sync.HistorySyncReview,
        choices:Map<com.forgemind.app.data.sync.HistorySyncRecordKey,com.forgemind.app.data.sync.HistorySyncSide>,
        configurationChoices:Map<com.forgemind.app.data.sync.ConfigurationSyncKey,com.forgemind.app.data.sync.HistorySyncSide> = emptyMap()) {
        c.historySync.requestResolve(review,choices,configurationChoices)
    }
    fun refreshHistorySync(){c.historySync.refreshProfile()}
    fun selectHistorySyncProfile(profile:com.forgemind.app.data.sync.HistorySyncJobProfile){c.historySync.requestSelect(profile)}
    fun saveHistorySync(remote:com.forgemind.app.data.sync.HistorySyncRemoteConfig,password:CharArray,httpPassword:String,
        revision:Long?,enabled:Boolean,background:Boolean,unmetered:Boolean,interval:Long,keepHttpIfBlank:Boolean,
        configurationScopes:Set<com.forgemind.app.data.sync.ConfigurationSyncScope> = emptySet()) {
        c.historySync.requestConfigure(remote,password,httpPassword,revision,enabled,background,unmetered,interval,keepHttpIfBlank,configurationScopes)
    }
    fun scheduleHistorySync(profile:com.forgemind.app.data.sync.HistorySyncJobProfile,enabled:Boolean,background:Boolean,unmetered:Boolean,interval:Long,
        configurationScopes:Set<com.forgemind.app.data.sync.ConfigurationSyncScope> = profile.configurationScopes) {
        c.historySync.requestScheduling(profile,enabled,background,unmetered,interval,configurationScopes)
    }
    fun disableHistorySync(){c.historySync.requestDisable()}
    fun stopHistorySync(){c.historySync.requestStop()}
    fun synchronizeHistory() {
        if(c.historySync.profile.value?.enabled==true)c.historySync.requestManual()
    }

    /** Sets the target settings tab without re-emitting a window-navigation event (used by EdgeWorkspaceActivity). */
    fun setPendingSettingsTabOnly(tabName: String) {
        if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD && tabName.equals("LICENSE", ignoreCase = true)) return
        _pendingSettingsTab.value = tabName
    }

    fun consumePendingSettingsTab() {
        _pendingSettingsTab.value = null
    }

    fun requestEditEdgeTrigger(triggerId: String) {
        _pendingEditEdgeTriggerId.value = triggerId
    }

    fun consumePendingEditEdgeTriggerId() {
        _pendingEditEdgeTriggerId.value = null
    }
    val connectionStripExpanded: StateFlow<Boolean> = c.settingsRepo.connectionStripExpanded
    val voiceSettings = c.settingsRepo.voiceSettings
    val searchSettings = c.settingsRepo.searchSettings
    val agentSettings = c.settingsRepo.agentSettings
    val chatArchiveSettings: StateFlow<com.forgemind.app.data.model.ChatArchiveSettings> = c.settingsRepo.chatArchiveSettings
    val mediaGenerationSettings: StateFlow<com.forgemind.app.data.model.MediaGenerationSettings> = c.settingsRepo.mediaGenerationSettings
    private val _mediaTestBusy = MutableStateFlow(false)
    val mediaTestBusy: StateFlow<Boolean> = _mediaTestBusy.asStateFlow()
    private val _mediaLastTestResult = MutableStateFlow<com.forgemind.app.media.MediaGenerationResult?>(null)
    val mediaLastTestResult: StateFlow<com.forgemind.app.media.MediaGenerationResult?> = _mediaLastTestResult.asStateFlow()
    private val _mediaDiscoverBusy = MutableStateFlow(false)
    val mediaDiscoverBusy: StateFlow<Boolean> = _mediaDiscoverBusy.asStateFlow()
    private val _mediaDiscoveredModels = MutableStateFlow<Map<String, com.forgemind.app.data.model.MediaDiscoveryResult>>(emptyMap())
    val mediaDiscoveredModels: StateFlow<Map<String, com.forgemind.app.data.model.MediaDiscoveryResult>> = _mediaDiscoveredModels.asStateFlow()
    val pendingScheduleQueue: StateFlow<List<com.forgemind.app.scheduling.PendingScheduledRun>> = c.conversationFeatures.pendingScheduleQueue
    val mcpHostSettings = c.settingsRepo.mcpHostSettings
    val mcpHostRuntime = c.mcpHostServer.runtimeState
    val editorTheme = c.settingsRepo.editorTheme
    val safTreeUri = c.settingsRepo.safTreeUri
    val favoriteModels = c.settingsRepo.favoriteModels

    private val _providerHealth = MutableStateFlow<Map<String, Boolean?>>(emptyMap())
    val providerHealth: StateFlow<Map<String, Boolean?>> = _providerHealth.asStateFlow()

    val runningAgentSessionId = c.agentEngine.runningSessionId
    val sparkStates = c.realtimeVoice.sparkStates
    val voiceApplicationJobs = c.agentEngine.voiceApplicationJobs.state
    val runningAgentSessionIds = combine(c.agentEngine.runningSessionIds,sparkStates,voiceApplicationJobs) { ordinary,sparks,jobs ->
        ordinary + sparks.values.filter { it.active && (it.working || it.connecting) }.map { it.sessionId } +
            jobs.values.filter { it.status !in com.forgemind.app.voice.realtime.VoiceApplicationJobs.TERMINAL }.map {it.ownerChatId}
    }.stateIn(viewModelScope,SharingStarted.Eagerly,emptySet())
    val liveStreamingMessages = c.agentEngine.liveStreamingMessages
    val statusBannersBySession = c.agentEngine.statusBannersBySession
    val taskPauseStatesBySession = c.agentEngine.taskPauseStatesBySession
    val chatSwitcherState = c.settingsRepo.chatSwitcher.state
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.forgemind.app.data.prefs.ChatSwitcherState())
    private val chatSwitcherClock = kotlinx.coroutines.flow.flow {
        while (true) {
            emit(System.currentTimeMillis())
            kotlinx.coroutines.delay(1000)
        }
    }
    private val chatSwitcherRuntime = runningAgentSessionIds.scan(com.forgemind.app.data.prefs.ChatSwitcherRuntimeState()) { previous, running ->
        previous.update(running, System.currentTimeMillis())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, com.forgemind.app.data.prefs.ChatSwitcherRuntimeState())
    private val chatSwitcherVisibleIds = combine(chatSwitcherState, chatSwitcherRuntime, chatSwitcherClock) { saved, runtime, _ ->
        val now = System.currentTimeMillis()
        runtime.merge(saved, now).visibleIds(runtime.runningIds, now)
    }.distinctUntilChanged()
    val chatSwitcherChats = chatSwitcherVisibleIds.flatMapLatest { ids ->
        if (ids.isEmpty()) flowOf(emptyList<com.forgemind.app.data.db.ChatSwitcherEntry>())
        else combine(ids.chunked(400).map { c.db.chatSwitcherDao().observeByIds(it) }) { groups ->
            val rows = groups.flatMap { it }.associateBy { it.id }
            ids.mapNotNull(rows::get)
        }
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    // Subscribed only while the chooser is open. These rows contain labels, never chat context.
    val chatSwitcherChoices = c.db.chatSwitcherDao().observeChoices()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setChatSwitcherManual(sessionId: String, selected: Boolean) = viewModelScope.launch {
        try { c.settingsRepo.chatSwitcher.setManual(sessionId, selected) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { showToast(str(R.string.chat_switcher_save_error)) }
    }
    fun removeChatSwitcherEntry(sessionId: String) = viewModelScope.launch {
        if (sessionId in runningAgentSessionIds.value) return@launch
        try { c.settingsRepo.chatSwitcher.remove(setOf(sessionId)) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { showToast(str(R.string.chat_switcher_save_error)) }
    }
    private val lastSwitcherTouch = mutableMapOf<String, Long>()
    fun noteChatSwitcherActivity(sessionId: String? = currentSessionId.value) {
        if (sessionId == null || sessionId !in chatSwitcherState.value.automaticActivityAt) return
        val now = System.currentTimeMillis()
        val record = synchronized(lastSwitcherTouch) {
            val last = lastSwitcherTouch[sessionId]
            if (last != null && now - last in 0L until 1000L) false
            else { lastSwitcherTouch[sessionId] = now; true }
        }
        if (record) viewModelScope.launch {
            try { c.settingsRepo.chatSwitcher.touchExisting(sessionId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Chat input and scrolling do not depend on preference writes. */ }
        }
    }
    val runningAgentMessage: StateFlow<ChatMessageEntity?> = combine(
        runningAgentSessionId.flatMapLatest { id ->
            if (id == null) flowOf(null) else c.db.messageDao().observeLatestAssistant(id)
        },
        runningAgentSessionId,
        c.agentEngine.liveStreamingMessage
    ) { dbLatest, runningSid, live ->
        if (runningSid == null) null
        else if (live != null && live.sessionId == runningSid) live
        else dbLatest
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun openRunningAgentChat() {
        runningAgentSessionId.value?.let(::selectSession)
        selectSection(AppSection.CHAT)
    }
    val isAgentRunning = runningAgentSessionIds.map {it.isNotEmpty()}.stateIn(viewModelScope,SharingStarted.Eagerly,false)
    val agentStatusBanner = c.agentEngine.statusBanner
    val pendingApprovals = c.agentEngine.pendingApprovals
    val pendingModelFallback = c.agentEngine.pendingModelFallback

    val isRecording: StateFlow<Boolean> = combine(
        c.audioRecorder.isRecording,
        c.sttManager.isAndroidListening,
        c.chatDictation.state
    ) { rec, listening, dictation -> rec || listening || dictation?.transcribing == false }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val voiceAmplitude: StateFlow<Float> = combine(
        c.audioRecorder.amplitude,
        c.sttManager.androidRmsAmplitude,
        c.sttManager.isAndroidListening
    ) { recAmp, androidAmp, listening -> if (listening) androidAmp else recAmp }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0f)

    private val voiceCaptureBusy get() = c.voiceCaptureCoordinator.captureBusy
    val isTranscribingVoice: StateFlow<Boolean> = c.voiceCaptureCoordinator.isTranscribing
    val chatDictation = c.chatDictation.state
    val isSpeakingTts = c.ttsManager.isSpeaking
    val isTtsPaused = c.ttsManager.isPaused
    val speakingMessageId = c.ttsManager.speakingMessageId
    val speechPlaybackProgress = c.ttsManager.playbackProgress

    val terminalTabs = c.terminalManager.tabs
    val activeTerminalTabId = c.terminalManager.activeTabId
    val aiTerminalState = c.terminalManager.aiTerminalState
    val terminalViewMode = c.terminalManager.viewMode
    val watchSharedTermux = c.terminalManager.watchSharedTermux

    private val _appLanguage = MutableStateFlow(LocaleHelper.getSavedLanguageCode(application))
    val appLanguage: StateFlow<String> = _appLanguage.asStateFlow()

    val browserController = c.browserController
    val aiBrowserUrl: StateFlow<String> = c.browserController.currentUrl
    val agentBrowserMode: StateFlow<Boolean> = c.browserController.agentModeEnabled
    val agentBrowserTurbo: StateFlow<Boolean> = c.browserController.turboModeEnabled
    val agentBrowserTabs: StateFlow<List<com.forgemind.app.web.AgentBrowserTabInfo>> = c.browserController.agentTabs
    val activeAgentBrowserTabId: StateFlow<String> = c.browserController.activeAgentTabId
    val agentBrowserTitle: StateFlow<String> = c.browserController.pageTitle
    val agentBrowserLoading: StateFlow<Boolean> = c.browserController.isLoading
    val agentBrowserProgress: StateFlow<Int> = c.browserController.loadProgress
    val agentBrowserCanGoBack: StateFlow<Boolean> = c.browserController.agentCanGoBack
    val agentBrowserCanGoForward: StateFlow<Boolean> = c.browserController.agentCanGoForward
    val agentBrowserBanner: StateFlow<String?> = c.browserController.lastActionBanner
    val agentBrowserLogs: StateFlow<List<String>> = c.browserController.actionLog
    val agentBrowserConsole: StateFlow<List<String>> = c.browserController.consoleLogs

    val userBrowserUrl: StateFlow<String> = c.browserController.userCurrentUrl
    val userBrowserTitle: StateFlow<String> = c.browserController.userPageTitle
    val userBrowserLoading: StateFlow<Boolean> = c.browserController.userIsLoading
    val userBrowserProgress: StateFlow<Int> = c.browserController.userLoadProgress
    val userBrowserCanGoBack: StateFlow<Boolean> = c.browserController.userCanGoBack
    val userBrowserCanGoForward: StateFlow<Boolean> = c.browserController.userCanGoForward
    val userBrowserConsole: StateFlow<List<String>> = c.browserController.userConsoleLogs
    val browserTabThumbnails: StateFlow<Map<String, android.graphics.Bitmap>> = c.browserController.tabThumbnails
    val browserHumanActionNeeded: StateFlow<com.forgemind.app.web.HumanActionNotice?> = c.browserController.humanActionNeeded

    // Stage 1 loads the top 30 active chat headers (lightweight projection: zero context blobs / zero external chunk reads).
    // Stage 2 lifts the limit in the background right after the active chat is restored.
    private val activeSessionsLimit = MutableStateFlow(30)
    val activeSessions: StateFlow<List<ChatSessionEntity>> = activeSessionsLimit
        .flatMapLatest { limit -> c.db.sessionDao().observeLightByArchive(false, limit) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activeSessionsCount: StateFlow<Int> = c.db.sessionDao().observeCountByArchive(false)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val archivedSessionsCount: StateFlow<Int> = c.db.sessionDao().observeCountByArchive(true)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val archivedCountsByFolder: StateFlow<Map<String, Int>> = c.db.sessionDao().observeArchivedCountsByFolder()
        .map { rows -> rows.associate { it.folderId to it.count } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // Cold lazy archive: stays completely unqueried until the Archive tab, Merge dialog, or Schedules dialog subscribes.
    val archivedSessions: StateFlow<List<ChatSessionEntity>> = c.db.sessionDao().observeLightByArchive(true, Int.MAX_VALUE)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun observeArchivedInFolder(folderId: String, limit: Int): kotlinx.coroutines.flow.Flow<List<ChatSessionEntity>> =
        c.db.sessionDao().observeLightArchivedInFolder(folderId, limit)

    suspend fun loadFullSessionForEdit(sessionId: String): ChatSessionEntity? = withContext(Dispatchers.IO) {
        c.db.sessionDao().getById(sessionId)
    }

    fun saveChatArchiveSettings(settings: com.forgemind.app.data.model.ChatArchiveSettings) {
        viewModelScope.launch {
            c.settingsRepo.saveChatArchiveSettings(settings)
        }
    }

    fun upsertMediaEndpoint(endpoint: com.forgemind.app.data.model.MediaEndpointConfig) {
        viewModelScope.launch {
            runCatching { c.settingsRepo.upsertMediaEndpoint(endpoint) }
                .onSuccess { showToast(str(R.string.media_gen_toast_saved)) }
                .onFailure { showToast(it.message ?: "Error saving media endpoint") }
        }
    }

    fun deleteMediaEndpoint(endpointId: String) {
        viewModelScope.launch {
            runCatching { c.settingsRepo.deleteMediaEndpoint(endpointId) }
                .onSuccess { showToast(str(R.string.media_gen_toast_deleted)) }
                .onFailure { showToast(it.message ?: "Error deleting media endpoint") }
        }
    }

    fun setMediaEndpointDefault(endpointId: String) {
        viewModelScope.launch {
            runCatching { c.settingsRepo.setMediaEndpointDefault(endpointId) }
                .onFailure { showToast(it.message ?: "Error updating default media endpoint") }
        }
    }

    fun clearMediaTestResult() {
        _mediaLastTestResult.value = null
    }

    fun testMediaEndpoint(endpoint: com.forgemind.app.data.model.MediaEndpointConfig, prompt: String) {
        if (_mediaTestBusy.value) return
        viewModelScope.launch {
            _mediaTestBusy.value = true
            _mediaLastTestResult.value = null
            try {
                val res = if (endpoint.kind == com.forgemind.app.data.model.MediaEndpointKind.IMAGE) {
                    c.mediaGenerationEngine.generateImage(
                        com.forgemind.app.media.ImageGenerationRequest(
                            prompt = prompt,
                            endpointQuery = endpoint.id,
                            attachToChat = false,
                            sessionId = _currentSessionId.value.orEmpty()
                        )
                    )
                } else {
                    c.mediaGenerationEngine.generateVideo(
                        com.forgemind.app.media.VideoGenerationRequest(
                            prompt = prompt,
                            endpointQuery = endpoint.id,
                            attachToChat = false,
                            waitTimeoutSeconds = 90,
                            sessionId = _currentSessionId.value.orEmpty()
                        )
                    )
                }
                _mediaLastTestResult.value = res
            } finally {
                _mediaTestBusy.value = false
            }
        }
    }

    fun discoverMediaModels(
        endpoint: com.forgemind.app.data.model.MediaEndpointConfig,
        onResult: ((com.forgemind.app.data.model.MediaDiscoveryResult) -> Unit)? = null
    ) {
        if (_mediaDiscoverBusy.value) return
        viewModelScope.launch {
            _mediaDiscoverBusy.value = true
            try {
                val res = c.mediaGenerationEngine.discoverModels(endpoint)
                _mediaDiscoveredModels.update { it + (endpoint.id to res) }
                onResult?.invoke(res)
            } finally {
                _mediaDiscoverBusy.value = false
            }
        }
    }

    fun saveFolderArchiveOverride(folderId: String, override: com.forgemind.app.data.model.FolderArchiveOverride?) {
        viewModelScope.launch {
            val next = c.settingsRepo.chatArchiveSettings.value.withFolderOverride(folderId, override)
            c.settingsRepo.saveChatArchiveSettings(next)
        }
    }

    fun runAutoArchiveSweep(manual: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val settings = c.settingsRepo.chatArchiveSettings.value
                val sessions = c.db.sessionDao().getLightAll()
                val protectedIds = buildSet {
                    _currentSessionId.value?.let(::add)
                    addAll(c.agentEngine.runningSessionIds.value)
                    c.conversationFeatures.schedules.value
                        .filter { it.enabled }
                        .forEach { add(it.sessionId) }
                }
                val targets = com.forgemind.app.data.model.ChatAutoArchivePolicy.selectSessionsToArchive(
                    sessions = sessions,
                    settings = settings,
                    nowMs = System.currentTimeMillis(),
                    protectedSessionIds = protectedIds
                )
                if (targets.isNotEmpty()) {
                    c.db.sessionDao().setArchivedForIds(targets, true)
                }
                if (manual) {
                    _toastMessage.value = if (targets.isEmpty()) {
                        str(R.string.archive_sweep_none)
                    } else {
                        str(R.string.archive_sweep_done_fmt, targets.size)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                android.util.Log.w("MainViewModel", "Auto-archive sweep failed: ${e.message}")
                if (manual) {
                    showToast(e.message.orEmpty())
                }
            }
        }
    }

    private val lineageRefreshTick = MutableStateFlow(0L)
    val chatLineageGraph: StateFlow<com.forgemind.app.data.history.ChatLineageGraph> =
        combine(activeSessions, lineageRefreshTick) { active, tick ->
            tick to active
        }
            .distinctUntilChangedBy { (tick, all) ->
                tick to all.map { s -> Triple(s.id, s.title, s.folderId) }
            }
            .conflate()
            .mapLatest { (_, all) ->
                withContext(Dispatchers.IO) {
                    runCatching { com.forgemind.app.data.history.ChatLineageResolver.loadFromDb(c.db, all) }
                        .getOrDefault(com.forgemind.app.data.history.ChatLineageGraph())
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.forgemind.app.data.history.ChatLineageGraph())

    fun refreshChatLineage() {
        lineageRefreshTick.value = lineageRefreshTick.value + 1L
    }

    data class ArchivedSessionUndo(val sessionId: String, val title: String, val previousSessionId: String?)
    private val _archiveUndo = MutableStateFlow<ArchivedSessionUndo?>(null)
    val archiveUndo: StateFlow<ArchivedSessionUndo?> = _archiveUndo.asStateFlow()

    data class ContinueProjectTarget(val sourceSessionId: String, val folderId: String?, val folderName: String?)
    val mergeBranchDialogSessionId = MutableStateFlow<String?>(null)
    val continueProjectDialogState = MutableStateFlow<ContinueProjectTarget?>(null)
    private val _branchOperationBusy = MutableStateFlow(false)
    val branchOperationBusy: StateFlow<Boolean> = _branchOperationBusy.asStateFlow()
    private val _branchOperationError = MutableStateFlow<String?>(null)
    val branchOperationError: StateFlow<String?> = _branchOperationError.asStateFlow()
    private val branchMergeRepo by lazy { com.forgemind.app.data.history.BranchMergeRepository(c.db, c.llmRouter) }

    val folders = c.db.folderDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpServers = c.db.mcpServerDao().observeAll()
        .conflate()
        .mapLatest { c.mcpManager.hydrateServersForDisplay(it) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val sshProfiles = c.db.sshProfileDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val skillRecords = c.skillRepository.records
    val skillLibraryError = c.skillRepository.error
    private val _skillBusy = MutableStateFlow(false)
    val skillBusy = _skillBusy.asStateFlow()
    val skillKnownTools: Set<String> get()=c.toolRegistry.permissionToolSpecs().map { it.name }.toSet()
    fun refreshSkills() { viewModelScope.launch { runCatching { c.skillRepository.refresh() } } }
    private fun skillChange(action: suspend ()->Unit) {
        if(_skillBusy.value) return
        _skillBusy.value=true
        viewModelScope.launch(Dispatchers.IO) {
            try { action() }
            catch(cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(_: Exception) { showToast(str(R.string.skills_failed)) }
            finally { _skillBusy.value=false }
        }
    }
    fun approveSkill(record: com.forgemind.app.data.skills.SkillRecord,granted: List<com.forgemind.app.data.skills.SkillCapability>) = skillChange {
        c.skillRepository.approve(record.id,record.revision,record.digest,granted,skillKnownTools)
    }
    fun disableSkill(record: com.forgemind.app.data.skills.SkillRecord) = skillChange { c.skillRepository.disable(record.id,record.revision) }
    fun deleteSkill(record: com.forgemind.app.data.skills.SkillRecord) = skillChange { c.skillRepository.delete(record.id,record.revision) }
    fun importSkill(uri: Uri,update: com.forgemind.app.data.skills.SkillRecord?=null) = skillChange {
        val context=getApplication<ForgeMindApp>()
        val bytes=context.contentResolver.openInputStream(uri)?.use { com.forgemind.app.data.skills.SkillPackageReader.readBounded(it) } ?: error("Cannot read skill")
        val bundle=com.forgemind.app.data.skills.SkillPackageReader.parse(bytes,"Imported skill")
        c.skillRepository.stage(bundle,"owner-file",update?.id,update?.revision)
        showToast(str(R.string.skills_pending_hint))
    }
    fun importSkillUrl(url: String,update: com.forgemind.app.data.skills.SkillRecord?=null) = skillChange {
        val (bundle,source)=com.forgemind.app.data.skills.SkillPackageReader.download(url)
        c.skillRepository.stage(bundle,source,update?.id,update?.revision)
        showToast(str(R.string.skills_pending_hint))
    }
    fun saveSkillDraft(name: String,instructions: String,update: com.forgemind.app.data.skills.SkillRecord?=null) = skillChange {
        val bundle=update?.bundle?.copy(name=name,instructions=instructions) ?: com.forgemind.app.data.skills.SkillBundle(name=name,instructions=instructions)
        c.skillRepository.stage(bundle,"owner-editor",update?.id,update?.revision)
    }

    val credentialMetadata = c.credentialVault.metadata
    val credentialError = c.credentialVault.error
    private val _credentialBusy = MutableStateFlow(false)
    val credentialBusy = _credentialBusy.asStateFlow()
    fun refreshCredentials() { viewModelScope.launch { runCatching { c.credentialVault.refresh() } } }
    fun saveCredential(id: String?, label: String, updates: Map<String,String>, removed: Set<String>,
        apps: Set<String>, origins: Set<String>, revision: Long?, done: (Boolean)->Unit) {
        if(_credentialBusy.value) return
        _credentialBusy.value=true
        viewModelScope.launch {
            try { c.credentialVault.save(id,label,updates,removed,apps,origins,revision);done(true) }
            catch(cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(_: Exception) { showToast(str(R.string.credentials_save_failed));done(false) }
            finally { _credentialBusy.value=false }
        }
    }
    fun deleteCredential(record: com.forgemind.app.data.credentials.CredentialMetadata) {
        if(_credentialBusy.value) return
        _credentialBusy.value=true
        viewModelScope.launch {
            try { c.credentialVault.delete(record.id,record.revision) }
            catch(cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(_: Exception) { showToast(str(R.string.credentials_save_failed)) }
            finally { _credentialBusy.value=false }
        }
    }
    fun importCredentials(uri: Uri) {
        if(_credentialBusy.value) return
        _credentialBusy.value=true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val bytes=getApplication<ForgeMindApp>().contentResolver.openInputStream(uri)?.use {
                    val limit=4*1024*1024
                    val data=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                    while(true) { val n=it.read(buffer);if(n<0) break;check(data.size()+n<=limit);data.write(buffer,0,n) }
                    data.toByteArray()
                } ?: error("Cannot read credential file")
                try {
                    val records=kotlinx.serialization.json.Json.decodeFromString<List<com.forgemind.app.data.credentials.CredentialRecord>>(bytes.toString(Charsets.UTF_8))
                    c.credentialVault.ownerImport(records)
                } finally { bytes.fill(0) }
                showToast(str(R.string.credentials_import_ok))
            } catch(cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(_: Exception) { showToast(str(R.string.credentials_import_failed)) }
            finally { _credentialBusy.value=false }
        }
    }

    val connectedSshProfileIds: StateFlow<Set<String>> = c.termuxBridge.connectedProfileIds
    val sshReachability: StateFlow<Map<String, Boolean>> = c.termuxBridge.sshReachability

    val selectedSection: StateFlow<AppSection> = c.selectedSection.asStateFlow()

    private val fragmentBranches=com.forgemind.app.data.history.FragmentBranchOwnership()
    private val _currentSessionId = MutableStateFlow<String?>(null)
    val currentSessionId: StateFlow<String?> = _currentSessionId.asStateFlow()

    val isCurrentSessionRunning: StateFlow<Boolean> = combine(_currentSessionId, runningAgentSessionIds) { sid, ids ->
        sid != null && sid in ids
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val currentSessionStatusBanner: StateFlow<String?> = combine(_currentSessionId, statusBannersBySession) { sid, banners ->
        sid?.let { banners[it] }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _workModesBySession = MutableStateFlow<Map<String, com.forgemind.app.ui.components.ChatWorkMode>>(emptyMap())
    val currentWorkMode: StateFlow<com.forgemind.app.ui.components.ChatWorkMode> =
        combine(_currentSessionId, _workModesBySession) { sid, map ->
            if (sid == null) com.forgemind.app.ui.components.ChatWorkMode.DEFAULT
            else map[sid] ?: com.forgemind.app.ui.components.ChatWorkMode.DEFAULT
        }.stateIn(viewModelScope, SharingStarted.Eagerly, com.forgemind.app.ui.components.ChatWorkMode.DEFAULT)

    fun setCurrentWorkMode(mode: com.forgemind.app.ui.components.ChatWorkMode) {
        val sid = _currentSessionId.value ?: return
        c.agentEngine.setSessionWorkMode(sid, mode)
        _workModesBySession.update { cur ->
            if (mode == com.forgemind.app.ui.components.ChatWorkMode.DEFAULT) cur - sid else cur + (sid to mode)
        }
    }
    val usageStorageError=c.usageLedger.storageError
    val usageChatRecords=currentSessionId.flatMapLatest { id ->
        if(id==null) kotlinx.coroutines.flow.flowOf(emptyList()) else c.usageLedger.chat(id)
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    val usageMonth=MutableStateFlow(java.time.YearMonth.now())
    val usageMonthRecords=usageMonth.flatMapLatest { month ->
        val zone=java.time.ZoneId.systemDefault()
        c.usageLedger.range(month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli(),
            month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli())
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    val usageRolling30dRecords = run {
        val zone = java.time.ZoneId.systemDefault()
        val start30d = java.time.LocalDate.now(zone).minusDays(29).atStartOfDay(zone).toInstant().toEpochMilli()
        c.usageLedger.range(start30d, Long.MAX_VALUE)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())


    private val pendingCreatedSession = MutableStateFlow<ChatSessionEntity?>(null)
    private val sessionCreationGuard = SessionCreationGuard()

    private val selectedSessionRow = _currentSessionId.flatMapLatest { sid ->
        if (sid == null) flowOf(null) else c.db.sessionDao().observeById(sid)
    }
    val currentSession: StateFlow<ChatSessionEntity?> = combine(
        _currentSessionId,
        selectedSessionRow,
        activeSessions,
        pendingCreatedSession
    ) { id, row, active, pending ->
        when {
            id == null -> null
            row?.id == id -> row
            pending?.id == id -> pending
            else -> active.firstOrNull { it.id == id }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val currentTaskPlan = combine(currentSession, com.forgemind.app.agent.tasks.TaskProcessIdentity.liveRuns) { session, _ -> session?.let {
        com.forgemind.app.agent.tasks.OwnedTaskPlan(it.id,com.forgemind.app.agent.tasks.TaskPlanCodec.view(it.agentTaskJson, c.taskPlans.processId))
    } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)


    val assistantRepository = com.forgemind.app.data.memory.AssistantRepository(c.db)
    val assistantProfiles = c.db.assistantDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val teamWorkspaceSession=MutableStateFlow<String?>(null)
    val teamWorkspaceOffset=MutableStateFlow(0)
    val teamWorkspaceError=MutableStateFlow<String?>(null)
    val groupWorkspaceBusy=MutableStateFlow(false)
    val groupConversation=currentSessionId.flatMapLatest { id ->
        if(id==null) flowOf(com.forgemind.app.agent.team.GroupConversationView())
        else c.agentTeam.conversations.observe(id).catch { failure ->
            if(failure is CancellationException) throw failure
            emit(com.forgemind.app.agent.team.GroupConversationView(id,error=str(R.string.group_unavailable)))
        }
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),com.forgemind.app.agent.team.GroupConversationView())
    val teamWorkspace=combine(teamWorkspaceSession,teamWorkspaceOffset) { id,offset -> id to offset }
        .flatMapLatest { (id,offset) ->
            if(id==null) flowOf(com.forgemind.app.agent.team.TeamWorkspacePage())
            else c.agentTeam.observeWorkspace(id,offset).catch { failure ->
                if(failure is CancellationException) throw failure
                teamWorkspaceError.value=str(R.string.team_load_failed)
                emit(com.forgemind.app.agent.team.TeamWorkspacePage(offset=offset,parentSessionId=id))
            }
        }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),com.forgemind.app.agent.team.TeamWorkspacePage())
    fun openTeamWorkspace() {
        teamWorkspaceOffset.value=0;teamWorkspaceError.value=null;teamWorkspaceSession.value=currentSessionId.value
    }
    fun closeTeamWorkspace() { teamWorkspaceSession.value=null }
    fun createGroupConversation(parentId: String,question: String,targets: List<com.forgemind.app.agent.team.TeamComparisonTarget>,useTools: Boolean) {
        if(teamWorkspaceSession.value!=parentId || currentSessionId.value!=parentId || groupWorkspaceBusy.value || c.agentEngine.isRunning.value) return
        val tasks=try { com.forgemind.app.agent.team.GroupConversationPolicy.tasks(question,targets,useTools) }
            catch(failure: Exception) { teamWorkspaceError.value=failure.message;return }
        groupWorkspaceBusy.value=true;teamWorkspaceError.value=null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val title=str(R.string.group_new_title)+" · "+com.forgemind.app.agent.team.AgentTeamPolicy.page(
                    question.replace(Regex("\\s+")," ").trim(),0,64).second
                val id=c.agentTeam.createGroup(parentId,tasks,title)
                withContext(Dispatchers.Main) {
                    if (currentSessionId.value == parentId) selectSession(id)
                }
                c.agentEngine.sendUserTurn(id,question,emptyList()) { reply ->
                    c.ttsManager.speakAutoReply(null,reply,c.settingsRepo.voiceSettings.value)
                }
            } catch(cancelled: CancellationException) { throw cancelled }
            catch(failure: Exception) { teamWorkspaceError.value=failure.message ?: str(R.string.group_unavailable) }
            finally { groupWorkspaceBusy.value=false }
        }
    }
    fun sendGroupConversation(parentId: String,question: String): Boolean {
        val group=groupConversation.value.takeIf { it.sessionId==parentId }?.state
        if(currentSessionId.value!=parentId || group?.enabled!=true || question.isBlank() || groupWorkspaceBusy.value || c.agentEngine.isRunning.value) return false
        c.agentEngine.sendUserTurn(parentId,question,emptyList()) { reply ->
            c.ttsManager.speakAutoReply(null,reply,c.settingsRepo.voiceSettings.value)
        }
        return true
    }
    fun leaveGroupConversation(parentId: String,revision: Long) {
        if(currentSessionId.value!=parentId || c.agentEngine.isRunning.value || groupWorkspaceBusy.value) return
        groupWorkspaceBusy.value=true
        viewModelScope.launch(Dispatchers.IO) {
            try { c.agentTeam.conversations.leave(parentId,revision) }
            catch(cancelled: CancellationException) { throw cancelled }
            catch(failure: Exception) { teamWorkspaceError.value=failure.message ?: str(R.string.group_unavailable) }
            finally { groupWorkspaceBusy.value=false }
        }
    }
    fun teamWorkspacePage(offset: Int) { teamWorkspaceOffset.value=offset.coerceAtLeast(0) }
    fun startTeamComparison(parentId: String,question: String,targets: List<com.forgemind.app.agent.team.TeamComparisonTarget>,useTools: Boolean) {
        if(teamWorkspaceSession.value!=parentId || currentSessionId.value!=parentId) return
        teamWorkspaceError.value=null
        try {
            val tasks=com.forgemind.app.agent.team.TeamWorkspacePolicy.tasks(question,targets,useTools)
            check(!useTools || agentSettings.value.enableTools) { str(R.string.team_tools_disabled) }
            if(!c.agentEngine.startTeamComparison(parentId,tasks)) teamWorkspaceError.value=str(R.string.team_busy)
            else teamWorkspaceOffset.value=0
        } catch(failure: Exception) { teamWorkspaceError.value=failure.message ?: str(R.string.team_start_failed) }
    }
    suspend fun applyAssistant(profileId: String?, useModel: Boolean, newChat: Boolean) {
        val profile = profileId?.let { c.db.assistantDao().get(it) ?: error(str(R.string.vm_err_profile_deleted)) }
        if (useModel && profile != null && profile.defaultProviderId.isNotBlank()) {
            check(providerConfigs.value.containsKey(profile.defaultProviderId)) { str(R.string.vm_err_profile_provider_deleted) }
        }
        if (newChat) {
            val choice = ordinaryNewChatModel(
                if(useModel) profile?.defaultProviderId?.takeIf {it.isNotBlank()} else null,
                if(useModel) profile?.defaultModelId?.takeIf {it.isNotBlank()} else null)
            val id = UUID.randomUUID().toString()
            c.db.sessionDao().upsert(ChatSessionEntity(id, profile?.name ?: str(R.string.floating_new_chat),
                providerId = choice.providerId,
                modelId = choice.modelId,
                assistantId = profileId))
            selectSession(id)
        } else {
            val id = currentSessionId.value ?: error(str(R.string.vm_err_open_chat_first))
            check(!c.agentEngine.isSessionRunning(id)) { str(R.string.vm_err_stop_before_switch_assistant) }
            assistantRepository.attach(id,profileId,useModel)
        }
    }
    suspend fun deleteAssistant(profile: com.forgemind.app.data.db.AssistantProfileEntity) {
        val runningIds = c.agentEngine.runningSessionIds.value
        val usedByRunning = runningIds.any { sid -> c.db.sessionDao().getById(sid)?.assistantId == profile.id }
        check(!usedByRunning) { str(R.string.vm_err_stop_before_delete_assistant) }
        assistantRepository.delete(profile)
        runCatching { c.knowledgeRepository.pruneUnreferencedSources() }
    }
    val knowledgeDialogSession = MutableStateFlow<String?>(null)
    val knowledgeDocuments = MutableStateFlow<List<com.forgemind.app.data.knowledge.KnowledgeDocumentEntity>>(emptyList())
    val knowledgeResults = MutableStateFlow<com.forgemind.app.data.knowledge.KnowledgeSearchResult?>(null)
    val knowledgeReading = MutableStateFlow<com.forgemind.app.data.knowledge.KnowledgeHit?>(null)
    val knowledgeBusy = MutableStateFlow(false)
    val knowledgeError = MutableStateFlow<String?>(null)
    private var knowledgeJob: kotlinx.coroutines.Job? = null
    fun openKnowledge() {
        knowledgeJob?.cancel()
        knowledgeJob = null
        knowledgeBusy.value = false
        knowledgeDocuments.value = emptyList(); knowledgeResults.value = null; knowledgeReading.value = null
        knowledgeError.value = null; knowledgeDialogSession.value = currentSessionId.value
    }
    fun closeKnowledge() {
        if (!knowledgeBusy.value) {
            knowledgeDialogSession.value = null
            knowledgeReading.value = null
            knowledgeError.value = null
        }
    }
    private fun forceCloseKnowledge() {
        knowledgeJob?.cancel()
        knowledgeJob = null
        knowledgeBusy.value = false
        knowledgeDialogSession.value = null
        knowledgeDocuments.value = emptyList()
        knowledgeResults.value = null
        knowledgeReading.value = null
        knowledgeError.value = null
    }
    fun cancelKnowledge() { knowledgeJob?.cancel() }
    private fun knowledgeAction(block: suspend (com.forgemind.app.data.memory.MemoryContext) -> Unit) {
        if (knowledgeJob?.isActive == true) return
        val sid = knowledgeDialogSession.value ?: return
        knowledgeBusy.value = true; knowledgeError.value = null
        knowledgeJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val session = c.db.sessionDao().getById(sid)
                val fallbackModel = session?.let { s ->
                    s.modelId.ifBlank { providerConfigs.value[s.providerId]?.modelId.orEmpty() }
                }
                block(c.knowledgeRepository.context(sid, provider = session?.providerId, model = fallbackModel))
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { knowledgeError.value = failure.message ?: "Knowledge operation failed" }
            finally { knowledgeBusy.value = false }
        }
    }
    fun refreshKnowledge(more: Boolean = false) = knowledgeAction { context ->
        val rows = c.knowledgeRepository.list(context, offset = if (more) knowledgeDocuments.value.size else 0, includeDisabled = true)
        knowledgeDocuments.value = if (more) (knowledgeDocuments.value + rows).distinctBy { it.id } else rows
    }
    fun searchKnowledge(query: String, mode: String, offset: Int = 0) = knowledgeAction { context ->
        knowledgeResults.value = c.knowledgeRepository.search(context, query, mode, candidateOffset = offset)
    }
    fun readKnowledge(citation: String) = knowledgeAction { context ->
        knowledgeReading.value = c.knowledgeRepository.read(context, citation, includeDisabled = true)
    }
    fun toggleKnowledge(document: com.forgemind.app.data.knowledge.KnowledgeDocumentEntity) = knowledgeAction { context ->
        c.knowledgeRepository.setEnabled(context, document.id, document.revision, !document.enabled)
        knowledgeResults.value = null
        knowledgeDocuments.value = c.knowledgeRepository.list(context, includeDisabled = true)
    }
    fun removeKnowledge(document: com.forgemind.app.data.knowledge.KnowledgeDocumentEntity) = knowledgeAction { context ->
        c.knowledgeRepository.remove(context, document.id, document.revision)
        knowledgeResults.value = null
        knowledgeDocuments.value = c.knowledgeRepository.list(context, includeDisabled = true)
    }
    fun importKnowledge(uris: List<android.net.Uri>, scope: com.forgemind.app.data.memory.MemoryScope,
                        replacing: com.forgemind.app.data.knowledge.KnowledgeDocumentEntity? = null) = knowledgeAction { context ->
        require(replacing == null || uris.size == 1) { "Select one replacement file" }
        val resolver = getApplication<Application>().contentResolver
        val failures = mutableListOf<String>()
        for (uri in uris) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            try {
                val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: uri.lastPathSegment.orEmpty().substringAfterLast('/').ifBlank { "document.txt" }
                val bytes = resolver.openInputStream(uri)?.use { input ->
                    com.forgemind.app.data.knowledge.KnowledgeSourceStore.readBounded(input)
                } ?: error("Cannot open source")
                val reference = "uri:$uri"
                val previous = replacing ?: c.db.knowledgeDao().bySource(scope.name, context.key(scope), reference)
                val id = previous?.id ?: com.forgemind.app.data.knowledge.KnowledgePolicy.documentId(context, scope, reference)
                c.knowledgeRepository.index(context, scope, replacing?.title ?: name.take(160), name, reference,
                    bytes, id, previous?.revision)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { failures += (uri.lastPathSegment ?: "Document") + ": " + failure.message.orEmpty() }
        }
        knowledgeDocuments.value = c.knowledgeRepository.list(context, includeDisabled = true)
        knowledgeResults.value = null
        if (failures.isNotEmpty()) knowledgeError.value = failures.joinToString("\n")
    }

    val semanticModelReady = c.semanticSearch.ready
    val semanticStatus = c.semanticSearch.status
    val semanticUiBusy = MutableStateFlow(false)
    val semanticError = MutableStateFlow<String?>(null)
    val memorySemanticMode = MutableStateFlow(false)
    val semanticMemoryResults = MutableStateFlow<List<Pair<com.forgemind.app.data.db.MemoryNoteEntity,Float>>?>(null)
    private val semanticResultKey = MutableStateFlow<Pair<com.forgemind.app.data.memory.MemoryContext,String>?>(null)
    private var semanticGeneration = 0L
    private var semanticOperation = ""
    private var semanticUiJob: Job? = null
    fun cancelSemanticSearch() { semanticUiJob?.cancel() }
    fun resetSemanticQuery() {
        if (semanticOperation == "search") semanticUiJob?.cancel()
        semanticMemoryResults.value = null
    }
    private fun semanticUiAction(operation: String, block: suspend () -> Unit) {
        semanticUiJob?.cancel()
        val targetError = if (operation == "search") memoryError else semanticError
        targetError.value = null
        semanticUiBusy.value = true
        val generation = ++semanticGeneration
        semanticOperation = operation
        semanticUiJob = viewModelScope.launch {
            try { block() }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (error: Exception) { targetError.value = error.message.orEmpty() }
            finally { if (generation == semanticGeneration) semanticUiBusy.value = false }
        }
    }
    fun downloadSemanticModel() = semanticUiAction("download") { c.semanticSearch.download() }
    fun removeSemanticModel() = semanticUiAction("remove") {
        c.semanticSearch.remove()
        com.forgemind.app.data.history.HistoryRecallIndex.clearPersistedSemanticVectors(getApplication())
        semanticMemoryResults.value = null
    }

    // ---- Local On-Device Vision & Text AI Models (LiteRT-LM) ----
    val localAiState = c.localAiManager.state

    fun refreshLocalAiState() {
        c.localAiManager.refreshState()
    }

    fun downloadLocalAiModel(modelId: String) {
        c.localAiManager.startDownload(modelId)
    }

    fun cancelLocalAiDownload() {
        c.localAiManager.cancelDownload()
    }

    fun importCustomLocalAiModel(uri: Uri, kind: com.forgemind.app.localai.LocalAiTaskKind) {
        viewModelScope.launch {
            c.localAiManager.importCustomModelFromUri(uri, kind).fold(
                onSuccess = { showToast("${it.title} ✓") },
                onFailure = { showToast(it.message ?: "Import failed") }
            )
        }
    }

    fun deleteLocalAiModel(modelId: String) {
        viewModelScope.launch {
            c.localAiManager.deleteModel(modelId)
        }
    }

    fun setActiveLocalAiModel(modelId: String, kind: com.forgemind.app.localai.LocalAiTaskKind) {
        viewModelScope.launch {
            c.localAiManager.setActiveModel(modelId, kind)
        }
    }

    fun setLocalAiBackendPref(pref: com.forgemind.app.localai.LocalAiBackendPref) {
        viewModelScope.launch {
            c.localAiManager.setBackendPref(pref)
        }
    }

    fun setLocalAiRamGuard(enabled: Boolean) {
        viewModelScope.launch {
            c.localAiManager.setEnforceRamGuard(enabled)
        }
    }

    fun unloadLocalAiRuntime() {
        c.localAiManager.releaseRuntime()
    }

    fun cancelLocalAiInference() {
        c.localAiManager.cancelActiveInference()
    }

    fun discardLocalAiPartial(modelId: String) {
        viewModelScope.launch {
            c.localAiManager.discardPartialDownload(modelId)
        }
    }

    suspend fun testLocalAiImageUri(uri: Uri, prompt: String): com.forgemind.app.localai.LocalAiInferenceResult {
        val bytes = kotlinx.coroutines.withContext(Dispatchers.IO) {
            getApplication<ForgeMindApp>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } ?: return com.forgemind.app.localai.LocalAiInferenceResult(
            ok = false,
            text = "",
            modelId = "",
            modelTitle = "",
            backend = "NONE",
            durationMs = 0L,
            error = "Cannot open selected image"
        )
        return c.localAiManager.analyzeImage(
            imageBytes = bytes,
            prompt = prompt
        )
    }

    suspend fun testLocalAiText(text: String, prompt: String): com.forgemind.app.localai.LocalAiInferenceResult {
        return c.localAiManager.analyzeText(
            text = text,
            instruction = prompt
        )
    }
    fun searchMemoryByMeaning() {
        val context = memoryContext.value ?: return
        val query = memoryQuery.value
        semanticResultKey.value = context to query
        semanticMemoryResults.value = null
        semanticUiAction("search") {
            val result = memoryRepository.semanticSearch(context,query,c.semanticSearch,100).second
            if (memoryContext.value == context && memoryQuery.value == query) semanticMemoryResults.value = result
        }
    }

    val memoryRepository = com.forgemind.app.data.memory.MemoryRepository(c.db)
    val memoryFolderOverride = MutableStateFlow<String?>(null)
    val memoryContext = combine(currentSession, providerConfigs, memoryFolderOverride) { session, providers, folderOverride ->
        session?.let { com.forgemind.app.data.memory.MemoryContext(it.id, folderOverride ?: it.folderId, it.providerId,
            it.modelId.ifBlank { providers[it.providerId]?.modelId.orEmpty() }, it.assistantId) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val memoryQuery = MutableStateFlow("")
    val memoryListLimit = MutableStateFlow(50)
    val memoryNotes = combine(memoryContext, memoryQuery, memoryListLimit) { context, query, limit -> Triple(context, query, limit) }
        .flatMapLatest { (context, query, limit) ->
            if (context == null) flowOf(emptyList()) else c.db.memoryDao().observeVisible(context.chatId, context.folderId, context.modelKey,
                com.forgemind.app.data.memory.MemoryPolicy.normalize(query), true, limit, assistant = context.assistantId)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val semanticVisibleMemory = combine(memoryContext, memoryQuery, semanticMemoryResults, semanticResultKey) { ctx, query, rows, key ->
        if (ctx != null && key == ctx to query) ctx to rows.orEmpty() else null
    }.flatMapLatest { state ->
        if (state == null) flowOf(emptyList()) else {
            val (context, results) = state
            c.db.memoryDao().observeByIds(results.map { it.first.id }).map { live ->
                val lookup = live.associateBy { it.id }
                results.mapNotNull { (old, score) -> lookup[old.id]?.takeIf { context.allows(it) && it.enabled && it.revision == old.revision }?.let { it to score } }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val memoryProposals = _currentSessionId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else c.db.memoryDao().observeProposals(id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val memoryInitialTab = MutableStateFlow<Int?>(null)
    val memoryBusy = MutableStateFlow(false)
    val memoryError = MutableStateFlow<String?>(null)
    val legacyMemoryNotes = MutableStateFlow<List<com.forgemind.app.data.db.MemoryNoteEntity>>(emptyList())
    fun refreshLegacyMemory() { viewModelScope.launch {
        try { legacyMemoryNotes.value = memoryRepository.legacyNotes() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { memoryError.value = failure.message.orEmpty() }
    } }
    fun assignLegacyMemory(note: com.forgemind.app.data.db.MemoryNoteEntity, targetChatId: String, profile: Boolean) {
        memoryAction({
            val context = memoryRepository.context(targetChatId)
            memoryRepository.assignLegacy(context, note, profile)
            legacyMemoryNotes.value = memoryRepository.legacyNotes()
        })
    }
    fun deleteLegacyMemory(note: com.forgemind.app.data.db.MemoryNoteEntity) {
        memoryAction({
            memoryRepository.deleteLegacy(note)
            legacyMemoryNotes.value = memoryRepository.legacyNotes()
        })
    }
    fun approveMemoryProposal(
        proposal: com.forgemind.app.data.db.MemoryProposalEntity,
        onDone: () -> Unit = {}
    ) {
        val chatId = _currentSessionId.value ?: proposal.sourceSessionId
        memoryAction(
            action = { memoryRepository.approve(chatId, proposal.id) },
            onDone = {
                showToast(str(R.string.memory_toast_approved_fmt, proposal.title.ifBlank { proposal.scopeType }))
                onDone()
            }
        )
    }
    fun rejectMemoryProposal(
        proposal: com.forgemind.app.data.db.MemoryProposalEntity,
        onDone: () -> Unit = {}
    ) {
        val chatId = _currentSessionId.value ?: proposal.sourceSessionId
        memoryAction(
            action = { memoryRepository.reject(chatId, proposal.id) },
            onDone = {
                showToast(str(R.string.memory_toast_rejected))
                onDone()
            }
        )
    }
    fun approveAllApplicableMemoryProposals(proposals: List<com.forgemind.app.data.db.MemoryProposalEntity>) {
        val chatId = _currentSessionId.value ?: return
        val applicable = proposals.filter {
            it.scopeType == "CHAT" && it.scopeKey == chatId ||
                it.scopeType == "GLOBAL" && it.scopeKey == com.forgemind.app.data.memory.MemoryPolicy.USER_PROFILE_KEY
        }
        if (applicable.isEmpty()) return
        memoryAction(
            action = {
                for (p in applicable) {
                    memoryRepository.approve(chatId, p.id)
                }
            },
            onDone = {
                showToast(str(R.string.memory_toast_approved_all_fmt, applicable.size))
            }
        )
    }
    fun rejectAllMemoryProposals(proposals: List<com.forgemind.app.data.db.MemoryProposalEntity>) {
        val chatId = _currentSessionId.value ?: return
        if (proposals.isEmpty()) return
        memoryAction(
            action = {
                for (p in proposals) {
                    memoryRepository.reject(chatId, p.id)
                }
            },
            onDone = {
                showToast(str(R.string.memory_toast_rejected_all_fmt, proposals.size))
            }
        )
    }
    fun memoryAction(action: suspend () -> Unit, onDone: () -> Unit = {}) {
        if (memoryBusy.value) return
        memoryBusy.value = true
        memoryError.value = null
        viewModelScope.launch {
            try { action(); onDone() }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (e: Exception) { memoryError.value = e.message ?: str(R.string.vm_err_memory_failed) }
            finally { memoryBusy.value = false }
        }
    }

    val compactionCheckpoints = _currentSessionId.flatMapLatest { sid ->
        if (sid == null) flowOf(0) else c.db.sessionDao().observeCompactionCheckpointCount(sid)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    private val _compactionBusy = MutableStateFlow(false)
    val compactionBusy = _compactionBusy.asStateFlow()
    val compactionFailures = c.agentEngine.compactionFailures.failures
    private var compactionJob: kotlinx.coroutines.Job? = null
    fun cancelCompaction() { compactionJob?.cancel() }
    fun updateChatHistoryLimit(limit: Int) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch { c.db.sessionDao().updateHistoryLimit(sid, limit.coerceIn(-1, 10000)) }
    }
    fun undoCompaction() {
        val sid = _currentSessionId.value ?: return
        if (_compactionBusy.value || isAgentRunning.value) return
        viewModelScope.launch { c.agentEngine.undoCompaction(sid).fold(::showToast) { showToast(it.message.orEmpty()) } }
    }

    private val chatHistorySource=ChatHistorySource(c.db)
    private val lazyChatHistory=LazyChatHistory(chatHistorySource)
    private val historyWindow=MutableStateFlow<HistoryWindow?>(null)
    val historyPage=combine(currentSessionId,historyWindow) { id,window ->
        id?.let {window?.takeIf {it.sessionId==id} ?: HistoryWindow(id)}
    }.flatMapLatest { window -> if(window==null) flowOf(HistoryPage()) else lazyChatHistory.observe(window) }
        .scan(HistoryPage()) { previous, next ->
            if (previous.sessionId == next.sessionId && next.loading && next.messages.isEmpty()) previous.copy(loading = true, error = false)
            else if (previous.sessionId == next.sessionId && next.error) previous.copy(loading = false, error = true)
            else next
        }.stateIn(viewModelScope, SharingStarted.Eagerly, HistoryPage())
    fun loadOlderHistory() {val page=historyPage.value;if(page.sessionId==currentSessionId.value && page.hasOlder) historyWindow.value=ChatHistoryPaging.older(page)}
    fun loadNewerHistory() {val page=historyPage.value;if(page.sessionId==currentSessionId.value && page.hasNewer) historyWindow.value=ChatHistoryPaging.newer(page)}
    fun showFirstHistory() {
        val page=historyPage.value
        val first=page.viewRows.firstOrNull() ?: return
        if(page.sessionId==currentSessionId.value) historyWindow.value=HistoryWindow(page.sessionId,first.id,60,false,refresh=System.nanoTime())
    }
    fun showLatestHistory() {currentSessionId.value?.let {historyWindow.value=HistoryWindow(it,refresh=System.nanoTime())}}
    fun refreshHistoryPage() {historyWindow.value=(historyWindow.value ?: currentSessionId.value?.let {HistoryWindow(it)})?.copy(refresh=System.nanoTime())}
    fun focusHistoryTarget(messageId:String) {
        val id=currentSessionId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val snapshot=chatHistorySource.snapshot(id) ?: return@launch
                val window=ChatHistoryPaging.focus(snapshot,messageId) ?: return@launch
                if(currentSessionId.value==id && currentSession.value?.branchSelectionsJson==snapshot.session.branchSelectionsJson &&
                    chatSearchTarget.value?.messageId==messageId) historyWindow.value=window
            } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
            catch(_:Exception) {if(currentSessionId.value==id) showToast(str(R.string.history_load_error))}
        }
    }
    val historyPresentation = combine(historyPage,currentSessionId,currentSession,c.agentEngine.liveStreamingMessages) {page,id,session,liveMap ->
        val live = id?.let { liveMap[it] }
        com.forgemind.app.data.history.ChatHistoryPresentation.resolve(page,id,session,live)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope,SharingStarted.Eagerly,com.forgemind.app.data.history.ChatHistoryPresentation())
    val currentMessages:StateFlow<List<ChatMessageEntity>> = historyPresentation.map {it.branch.activeMessages}
        .stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    val resolvedBranchView:StateFlow<ResolvedBranchView> = historyPresentation.map {it.branch}
        .stateIn(viewModelScope,SharingStarted.Eagerly,ResolvedBranchView(emptyList(),emptyMap(),emptyMap()))
    val chatArchiveContext = combine(currentSession,historyPage) {session,page ->
        try {
        if(session==null || page.sessionId!=session.id || page.branchSelections!=session.branchSelectionsJson)
            com.forgemind.app.agent.ChatArchiveContext("",0,false)
        else withContext(Dispatchers.IO) {
            val ref=com.forgemind.app.agent.ChatContextArchivePolicy.reference(session.compactedSummary)
            val proof=ref?.let {chatHistorySource.archiveCheckpoint(it.checkpointId)}
            com.forgemind.app.agent.ChatContextArchivePolicy.context(session,proof,page.branch.activeMessages)
        }
        } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
        catch(_:Exception) {com.forgemind.app.agent.ChatArchiveContext("",0,false)}
    }.stateIn(viewModelScope,SharingStarted.Eagerly,com.forgemind.app.agent.ChatArchiveContext("",0,false))

    val currentSnapshots: StateFlow<List<FileSnapshotEntity>> = _currentSessionId.flatMapLatest { sid ->
        if (sid == null) flowOf(emptyList())
        else c.db.snapshotDao().observeForSession(sid)
            .retryWhen { cause, attempt ->
                if (attempt == 0L && SqliteRowBounds.isCursorWindowOverflow(cause)) {
                    withContext(Dispatchers.IO) { c.db.repairOversizedRows() }
                    true
                } else false
            }
            .catch { cause ->
                android.util.Log.e("MainViewModel", "Failed to observe snapshots for $sid", cause)
                emit(emptyList())
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _commandMode = MutableStateFlow(false)
    val commandMode = _commandMode.asStateFlow()
    private val _pendingChatCommand = MutableStateFlow<PendingChatCommand?>(null)
    val pendingChatCommand = _pendingChatCommand.asStateFlow()
    fun setCommandMode(enabled: Boolean) { _commandMode.value = enabled; persistComposer() }
    fun dismissChatCommand() { _pendingChatCommand.value = null }

    private fun previewChatCommand(command: String, sourceText: String) {
        val session = currentSession.value ?: return
        if (command.isBlank()) { showToast(str(R.string.vm_toast_enter_term_cmd)); return }
        if (_draftAttachments.value.isNotEmpty()) { showToast(str(R.string.vm_toast_cmd_no_attachments)); return }
        val manager = c.terminalManager
        // Only a manual tab explicitly selected by the human. Never the agent/server pane.
        val tab = manager.tabs.value.firstOrNull { it.id == manager.activeTabId.value && it.acceptsManualChatCommand }
        val useTermux = c.termuxBridge.hasDirectTerminal()
        _pendingChatCommand.value = PendingChatCommand(session.id, command, sourceText, tab?.id,
            tab?.let { "${it.title} · ${it.mode} · ${it.workDir}" }
                ?: if (useTermux) str(R.string.vm_term_target_termux) else str(R.string.vm_term_target_local),
            useTermux, session.workspacePath)
    }

    fun confirmChatCommand() {
        val pending = _pendingChatCommand.value ?: return
        if (_terminalBusy.value) return
        _pendingChatCommand.value = null // consume before launching; double taps cannot send twice
        terminalAction {
            check(_currentSessionId.value == pending.sessionId) { str(R.string.vm_err_chat_changed) }
            val manager = c.terminalManager
            val tabId = if (pending.targetTabId != null) {
                val tab = manager.tabs.value.firstOrNull { it.id == pending.targetTabId }
                check(tab != null && tab.acceptsManualChatCommand) {
                    str(R.string.vm_err_session_closed)
                }
                tab.id
            } else if (pending.createTermux) {
                check(c.termuxBridge.hasDirectTerminal()) { str(R.string.vm_err_termux_unavailable) }
                manager.openManagedTermux(newSession = true)
            } else manager.openLocalShell(c.workspaceManager.getInternalProjectDir(pending.workspacePath))
            manager.selectTab(tabId)
            manager.setViewMode(com.forgemind.app.bridge.TerminalViewMode.MANUAL)
            manager.sendLine(tabId, pending.command)
            if (_composerText.value.trim() == pending.sourceText) _composerText.value = ""
            _commandMode.value = false
            persistComposer()
            selectSection(AppSection.TERMINAL)
            showToast(str(R.string.vm_toast_cmd_sent))
        }
    }

    private val drafts = c.chatDrafts
    private fun persistComposer() {
        _currentSessionId.value?.let { drafts.set(it, ChatDraft(_composerText.value, _draftAttachments.value, _commandMode.value)) }
    }
    suspend fun flushDrafts() = drafts.flush()

    private fun addDraftAttachment(sessionId: String, attachment: ChatAttachment) {
        if (_currentSessionId.value == sessionId) {
            _draftAttachments.value = _draftAttachments.value + attachment
            persistComposer()
        } else drafts.set(sessionId, drafts.get(sessionId).let { it.copy(attachments = it.attachments + attachment) })
    }

    private val _composerText = MutableStateFlow("")
    val composerText: StateFlow<String> = _composerText.asStateFlow()

    private val _draftAttachments = MutableStateFlow<List<ChatAttachment>>(emptyList())
    val draftAttachments: StateFlow<List<ChatAttachment>> = _draftAttachments.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _scannedModels = MutableStateFlow<Map<String, List<ModelInfo>>>(emptyMap())
    val scannedModels: StateFlow<Map<String, List<ModelInfo>>> = _scannedModels.asStateFlow()

    private val _xttsVoices = MutableStateFlow<List<String>>(emptyList())
    val xttsVoices: StateFlow<List<String>> = _xttsVoices.asStateFlow()

    private val _xttsDefaultVoice = MutableStateFlow<String?>(null)
    val xttsDefaultVoice: StateFlow<String?> = _xttsDefaultVoice.asStateFlow()

    private val _edgeTtsVoices = MutableStateFlow(com.forgemind.app.voice.MicrosoftEdgeTtsClient.CURATED_VOICES)
    val edgeTtsVoices: StateFlow<List<com.forgemind.app.voice.EdgeNeuralVoice>> = _edgeTtsVoices.asStateFlow()

    // Explorer & Editor state
    private val _explorerEnv = MutableStateFlow(WorkspaceEnvType.INTERNAL)
    val explorerEnv: StateFlow<WorkspaceEnvType> = _explorerEnv.asStateFlow()

    private val _explorerSshProfileId = MutableStateFlow<String?>(null)
    val explorerSshProfileId: StateFlow<String?> = _explorerSshProfileId.asStateFlow()

    private val _explorerPath = MutableStateFlow("")
    val explorerPath: StateFlow<String> = _explorerPath.asStateFlow()

    private val _explorerItems = MutableStateFlow<List<WorkspaceFileItem>>(emptyList())
    val explorerItems: StateFlow<List<WorkspaceFileItem>> = _explorerItems.asStateFlow()

    private val _explorerError = MutableStateFlow<String?>(null)
    val explorerError: StateFlow<String?> = _explorerError.asStateFlow()

    private val _explorerLoading = MutableStateFlow(false)
    val explorerLoading: StateFlow<Boolean> = _explorerLoading.asStateFlow()

    // Dual-pane (2nd explorer window) & clipboard state
    private val _splitExplorerEnabled = MutableStateFlow(false)
    val splitExplorerEnabled: StateFlow<Boolean> = _splitExplorerEnabled.asStateFlow()
    private val _splitExplorerSideBySide = MutableStateFlow(false)
    /** Two file panes side by side (left | right) instead of one above the other. */
    val splitExplorerSideBySide: StateFlow<Boolean> = _splitExplorerSideBySide.asStateFlow()

    private val _secondExplorerEnv = MutableStateFlow(WorkspaceEnvType.DEVICE_STORAGE)
    val secondExplorerEnv: StateFlow<WorkspaceEnvType> = _secondExplorerEnv.asStateFlow()

    private val _secondExplorerSshProfileId = MutableStateFlow<String?>(null)
    val secondExplorerSshProfileId: StateFlow<String?> = _secondExplorerSshProfileId.asStateFlow()

    private val _secondExplorerPath = MutableStateFlow("")
    val secondExplorerPath: StateFlow<String> = _secondExplorerPath.asStateFlow()

    private val _secondExplorerItems = MutableStateFlow<List<WorkspaceFileItem>>(emptyList())
    val secondExplorerItems: StateFlow<List<WorkspaceFileItem>> = _secondExplorerItems.asStateFlow()

    private val _secondExplorerLoading = MutableStateFlow(false)
    val secondExplorerLoading: StateFlow<Boolean> = _secondExplorerLoading.asStateFlow()

    private val _secondExplorerError = MutableStateFlow<String?>(null)
    val secondExplorerError: StateFlow<String?> = _secondExplorerError.asStateFlow()

    private val _fileClipboard = MutableStateFlow<FileClipboardEntry?>(null)
    val fileClipboard: StateFlow<FileClipboardEntry?> = _fileClipboard.asStateFlow()

    private var pendingUploadSecondPane: Boolean = false
    private var pendingSafSecondPane: Boolean = false
    private var explorerRefreshJob: Job? = null
    private var secondExplorerRefreshJob: Job? = null
    private var explorerRefreshGen: Long = 0L
    private var secondExplorerRefreshGen: Long = 0L
    private var sshReachabilityJob: Job? = null
    private var fullProviderProbeJob: Job? = null
    private val singleProviderProbeJobs = mutableMapOf<String, Job>()

    val editorTabs: StateFlow<List<OpenEditorTab>> = c.editorTabs.asStateFlow()

    val activeEditorTabId: StateFlow<String?> = c.activeEditorTabId.asStateFlow()

    val previewPort: StateFlow<Int> = c.previewPort.asStateFlow()

    private val _searchResults = MutableStateFlow<List<ChatSessionEntity>>(emptyList())
    val searchResults: StateFlow<List<ChatSessionEntity>> = _searchResults.asStateFlow()

    val sessionSearchHits = MutableStateFlow<Map<String, ChatSearchHit>>(emptyMap())
    val sessionSearchBusy = MutableStateFlow(false)
    private var searchJob: Job? = null
    private var latestSearchQuery = ""
    private var searchRevision = 0L
    val showChatSearch = MutableStateFlow(false)
    val chatSearchQuery = MutableStateFlow("")
    val chatSearchTarget = MutableStateFlow<ChatSearchHit?>(null)
    val chatSearchTargetId = chatSearchTarget.map { it?.messageId }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _chatSearchBusy = MutableStateFlow(false)
    val chatSearchBusy: StateFlow<Boolean> = _chatSearchBusy.asStateFlow()
    private val searchHistoryKey = historyPage
        .map { Triple(it.sessionId, it.branchSelections, it.fullHeaders.size) }
        .distinctUntilChanged()
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private val searchSnapshotResults=combine(currentSessionId,searchHistoryKey,showChatSearch,chatSearchQuery) { id,histKey,visible,query ->
        Triple(id,visible,query) to histKey
    }.onEach { (request,_) ->
        val (id,visible,query) = request
        _chatSearchBusy.value = id != null && visible && query.isNotBlank()
    }.debounce(200).mapLatest { (request,_) ->
        val (id,visible,query)=request
        val hits=if(id==null || !visible || query.isBlank()) emptyList() else withContext(Dispatchers.IO) {
            try {chatHistorySource.snapshot(id)?.let {lazyChatHistory.search(it,query)}.orEmpty()}
            catch(cancelled:CancellationException) {throw cancelled}
            catch(_:Exception) {showToast(str(R.string.history_load_error));emptyList()}
        }
        _chatSearchBusy.value = false
        Triple(id,query,hits)
    }
    val currentChatSearchSnapshot=combine(searchSnapshotResults,currentSessionId,chatSearchQuery) { result,id,query ->
        query to if(result.first==id && result.second==query) result.third else emptyList()
    }.stateIn(viewModelScope,SharingStarted.Eagerly,"" to emptyList())
    val currentChatSearchHits=currentChatSearchSnapshot.map {it.second}.stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())

    private val unregisterMemoryTrim = (application as ForgeMindApp).registerMemoryTrimListener {
        lazyChatHistory.trimMemory(_currentSessionId.value)
    }

    init {
        viewModelScope.launch { drafts.error.collect { it?.let(::showToast) } }
        viewModelScope.launch {
            var seen: Map<String, Long> = emptyMap()
            drafts.revisions.collect { revisions ->
                val previous = seen
                seen = revisions
                val sid = _currentSessionId.value ?: return@collect
                if (previous[sid] == revisions[sid]) return@collect
                val draft = drafts.get(sid)
                // Edge dictation and background attachments use the same app-owned draft.
                // Applying a store update must not write it back or start generation.
                _composerText.value = draft.text
                _draftAttachments.value = draft.attachments
                _commandMode.value = draft.commandMode
            }
        }
        viewModelScope.launch {
            c.agentEngine.liveProviderHealth.collect { (pid, healthy) ->
                if (_providerHealth.value[pid] != healthy) {
                    _providerHealth.value = _providerHealth.value + (pid to healthy)
                }
            }
        }
        viewModelScope.launch {
            val settingsAvailable=runCatching{c.settingsRepo.loadAll()}.isSuccess
            if(settingsAvailable)runCatching{c.licenseManager.refreshFromStorage()}
            c.settingsRepo.safTreeUri.value?.takeIf { it.isNotBlank() }?.let { uriStr ->
                runCatching { c.workspaceManager.safRootUri = Uri.parse(uriStr) }
            }
            _settingsLoaded.value = true
            val savedId = c.settingsRepo.activeSessionIdFlow().first()
            val existing = withContext(Dispatchers.IO) {
                savedId?.let { c.db.sessionDao().getById(it) }
                    ?: c.db.sessionDao().observeLightByArchive(false, 1).first().firstOrNull()
            }
            if (existing != null) {
                selectSession(existing.id, recordSwitcherActivity = false)
            } else {
                createNewSession()
            }
            // Stage 2: backfill remaining active chat headers and run deferred DB maintenance
            // completely off the critical startup path so the open chat & top 30 headers render immediately.
            launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(150)
                activeSessionsLimit.value = Int.MAX_VALUE
                runCatching { c.agentEngine.cleanupStaleStateOnStartupOnce() }
                runCatching { c.db.runDeferredMaintenance() }
                runAutoArchiveSweep(manual = false)
            }
            probeProvidersHealth()
            refreshExplorer()
        }

        // Sync SSH profiles pool into TermuxBridge whenever DB changes
        viewModelScope.launch {
            sshProfiles.collect { profiles ->
                if (profiles.isNotEmpty()) {
                    c.termuxBridge.updateProfiles(profiles)
                    val enabled = profiles.filter { it.enabled }
                    val defaultSshId = enabled.firstOrNull { it.isDefault }?.id
                        ?: enabled.firstOrNull()?.id
                        ?: profiles.firstOrNull()?.id
                    val curId = _explorerSshProfileId.value
                    if (curId == null || enabled.none { it.id == curId }) {
                        _explorerSshProfileId.value = defaultSshId
                    }
                    val curSecondId = _secondExplorerSshProfileId.value
                    if (curSecondId == null || enabled.none { it.id == curSecondId }) {
                        _secondExplorerSshProfileId.value = defaultSshId
                    }
                }
                sshReachabilityJob?.cancel()
                sshReachabilityJob = launch {
                    c.termuxBridge.probeEnabledProfilesReachability()
                }
            }
        }

        // Sync MCP servers into TermuxBridge for automatic Cloudflare Access token reuse
        viewModelScope.launch {
            c.db.mcpServerDao().observeAll().collect { servers ->
                c.termuxBridge.updateMcpServers(c.mcpManager.hydrateAvailableServers(servers))
            }
        }

        // Observe TTS errors into toast
        viewModelScope.launch {
            c.ttsManager.lastError.collect { err ->
                if (!err.isNullOrBlank()) {
                    _toastMessage.value = err
                }
            }
        }
    }

    fun selectSection(section: AppSection) {
        c.selectedSection.value = section
        _navigationRequests.tryEmit(section to null)
        if (section == AppSection.FILES) {
            refreshExplorer()
            if (_splitExplorerEnabled.value) {
                refreshSecondExplorer()
            }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    fun showToast(msg: String) {
        val trimmed = msg.trim()
        if (trimmed.isEmpty()) return
        // Suppress exact trivial copy confirmations (buttons already animate a checkmark and Android 13+ shows system clipboard UI).
        val lower = trimmed.lowercase()
        val isTrivialClipboardNotice = lower == str(R.string.copied_to_clipboard).lowercase() ||
            lower == str(R.string.code_copied).lowercase() ||
            lower == str(R.string.toast_copied_clipboard).lowercase() ||
            lower == str(R.string.action_copied).lowercase() ||
            lower == str(R.string.vm_toast_quote_added).lowercase()
        if (isTrivialClipboardNotice) return
        _toastMessage.value = trimmed
    }

    private var pendingShareText: String? = null
    private var pendingShareUri: Uri? = null

    fun receiveIncomingShare(sharedText: String?, streamUri: Uri?) {
        val cleanText = sharedText?.takeIf { it.isNotBlank() }
        if (cleanText == null && streamUri == null) return
        if (_currentSessionId.value != null) {
            if (cleanText != null) updateComposerText(cleanText)
            if (streamUri != null) addAttachmentFromUri(streamUri)
        } else {
            if (cleanText != null) pendingShareText = cleanText
            if (streamUri != null) pendingShareUri = streamUri
        }
    }

    private fun flushPendingIncomingShare() {
        val text = pendingShareText
        val uri = pendingShareUri
        if (text == null && uri == null) return
        pendingShareText = null
        pendingShareUri = null
        if (text != null) updateComposerText(text)
        if (uri != null) addAttachmentFromUri(uri)
    }

    // ---- Chat Sessions & Folders ----
    data class SparkEditorRequest(val sessionId: String? = null, val folderId: String? = null, val voiceOnly: Boolean = false)
    val sparkEditor = MutableStateFlow<SparkEditorRequest?>(null)
    fun openSparkEditor(sessionId: String? = null, folderId: String? = null, voiceOnly: Boolean = false) {
        sparkEditor.value=SparkEditorRequest(sessionId,folderId,voiceOnly)
    }
    fun saveSparkContext(id: String, options: RealtimeContextSettings, reload: Boolean = false) {
        viewModelScope.launch {
            try {
                val chat=c.db.sessionDao().getById(id)?.takeIf {it.isSparkDialogue()} ?: return@launch
                val config=SparkChatConfig.decode(chat.sparkConfigJson).copy(context=options)
                check(config.resolve(c.settingsRepo.voiceSettings.value,chat.modelId)!=null) {"voice_context_invalid"}
                c.db.sessionDao().updateSparkProfile(id,config.encode(),chat.providerId,chat.modelId,System.currentTimeMillis())
                if(reload && !c.realtimeVoice.reloadSparkContext(id)) showToast(str(R.string.live_context_busy))
                else showToast(str(if(reload) R.string.live_context_reloaded else R.string.live_context_saved))
            } catch(cancelled:CancellationException) {throw cancelled}
            catch(_:Exception) {showToast(str(R.string.live_context_failed))}
        }
    }
    fun saveSpark(title: String, connectionId: String, model: String, voice: String, context: RealtimeContextSettings? = null) {
        val request=sparkEditor.value ?: return
        val connection=c.settingsRepo.voiceSettings.value.speechConnections.firstOrNull {
            it.id==connectionId && it.kind==SpeechConnectionKind.REALTIME
        } ?: return
        if(model.isBlank()) return
        viewModelScope.launch {
            try {
                val config=SparkChatConfig(connectionId,voice,context)
                check(config.resolve(c.settingsRepo.voiceSettings.value,model)!=null) { "spark_connection_missing" }
                val id=request.sessionId ?: UUID.randomUUID().toString()
                if(request.sessionId==null) {
                    val chat=ChatSessionEntity(id=id,title=title.trim().ifBlank { str(R.string.spark_name) },
                        folderId=request.folderId,providerId=connection.id,modelId=model.trim(),
                        workspaceEnv=WorkspaceEnvType.INTERNAL.id,workspacePath="default",
                        chatMode=ChatDialogueMode.SPARK.id,sparkConfigJson=config.encode())
                    withContext(Dispatchers.IO) { c.db.sessionDao().insertIgnore(chat) }
                    selectSession(id)
                } else {
                    val previous=c.db.sessionDao().getById(id)
                    val before=previous?.let {SparkChatConfig.decode(it.sparkConfigJson).resolve(c.settingsRepo.voiceSettings.value,it.modelId)?.effectiveRealtimeProfile()}
                    val after=config.resolve(c.settingsRepo.voiceSettings.value,model)?.effectiveRealtimeProfile()
                    if(before?.copy(context=after?.context ?: RealtimeContextSettings())!=after) c.realtimeVoice.stopSpark(id)
                    withContext(Dispatchers.IO) {
                        c.db.sessionDao().updateSparkProfile(id,config.encode(),connection.id,model.trim(),System.currentTimeMillis())
                        if(!request.voiceOnly) c.db.sessionDao().renameById(id,title.trim().ifBlank { str(R.string.spark_name) })
                    }
                }
                sparkEditor.value=null
            } catch(cancelled:CancellationException) { throw cancelled }
            catch(_:Exception) { showToast(str(R.string.spark_save_failed)) }
        }
    }

    private fun ordinaryNewChatModel(providerId: String? = null, modelId: String? = null): com.forgemind.app.data.model.ChatModelChoice {
        // Preserve the fresh-install empty chat; it remains configurable before a connection exists.
        if(c.settingsRepo.providerConfigs.value.isEmpty()) {
            val active=c.settingsRepo.getActiveProviderConfig()
            return com.forgemind.app.data.model.ChatModelChoice(active.providerId,active.modelId)
        }
        return com.forgemind.app.data.model.NewChatModelPolicy.resolve(c.settingsRepo.providerConfigs.value,
            c.settingsRepo.activeProviderId.value,c.settingsRepo.agentSettings.value,providerId=providerId,modelId=modelId)
    }

    fun createNewSession(folderId: String? = null) {
        if (!sessionCreationGuard.tryAcquire()) return
        val choice = try { ordinaryNewChatModel() } catch(error:Exception) {
            sessionCreationGuard.release();showToast(error.message ?: str(R.string.history_load_error));return
        }
        val id = UUID.randomUUID().toString()
        val session = ChatSessionEntity(
            id = id,
            title = str(R.string.floating_new_chat),
            folderId = folderId,
            providerId = choice.providerId,
            modelId = choice.modelId,
            chatMode = com.forgemind.app.data.model.ChatDialogueMode.CHAT.id,
            sparkConfigJson = "{}",
            workspaceEnv = WorkspaceEnvType.INTERNAL.id,
            workspacePath = "default"
        )
        pendingCreatedSession.value = session
        // Switch selection immediately so heavy flatMapLatest Room readers on the outgoing chat
        // cancel right away instead of stalling the new-chat insert behind a busy transaction queue.
        selectSession(id)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                c.db.sessionDao().insertIgnore(session)
                c.settingsRepo.setActiveSessionId(id)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (pendingCreatedSession.value?.id == id) pendingCreatedSession.value = null
                showToast(e.message ?: str(R.string.history_load_error))
            } finally {
                if (_currentSessionId.value != id && pendingCreatedSession.value?.id == id) {
                    pendingCreatedSession.value = null
                }
                sessionCreationGuard.release()
            }
        }
    }

    fun onChatSurfaceResumed() { c.agentEngine.setFocusedSession(_currentSessionId.value) }

    fun selectSession(sessionId: String, recordSwitcherActivity: Boolean = true) {
        c.agentEngine.setFocusedSession(sessionId)
        if (recordSwitcherActivity) viewModelScope.launch {
            try { c.settingsRepo.chatSwitcher.touchExisting(sessionId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Selection remains available if preference storage is unavailable. */ }
        }
        if (_quickChatRequest.value?.sessionId != sessionId) _quickChatRequest.value = null
        fragmentBranches.select(sessionId)
        if (_currentSessionId.value != sessionId) {
            if (_handsFreeState.value.active || c.realtimeVoice.state.value.let { it.active && !it.ownDialogue && it.sessionId == _currentSessionId.value }) stopHandsFreeVoice()
            if (pendingCreatedSession.value?.id != sessionId) {
                pendingCreatedSession.value = null
            }
            if (!c.agentEngine.isRunning.value) {
                c.ttsManager.stop()
            }
            closeTeamWorkspace()
            historyWindow.value=HistoryWindow(sessionId)
            persistComposer()
            val draft = drafts.get(sessionId)
            _composerText.value = draft.text
            _draftAttachments.value = draft.attachments
            _commandMode.value = draft.commandMode
            _pendingChatCommand.value = null
            _currentSessionId.value = sessionId
            c.agentEngine.setFocusedSession(sessionId)
            memoryFolderOverride.value = null
            memoryQuery.value = ""
            semanticMemoryResults.value = null
            forceCloseKnowledge()
            showChatSearch.value = false
            chatSearchQuery.value = ""
            chatSearchTarget.value = null
            regenerationRequest.value = null
            exclusionRequest.value = null
            exclusionTurnIds.value = emptySet()
            if (branchUndo.value?.sessionId != sessionId) {
                branchUndo.value = null
            }
            flushPendingIncomingShare()
        }
        viewModelScope.launch {
            c.settingsRepo.setActiveSessionId(sessionId)
            val session = withContext(Dispatchers.IO) {
                val s = c.db.sessionDao().getById(sessionId) ?: return@withContext null
                if (s.estimatedContextTokens > 0 && s.compactedSummary.isBlank()) {
                    val hasMsgs = chatHistorySource.hasAnyMessages(sessionId)
                    if (!hasMsgs) {
                        c.db.sessionDao().updateContextTokens(sessionId, 0)
                        return@withContext s.copy(estimatedContextTokens = 0)
                    }
                }
                s
            }
            if (session != null) {
                ensureModelContextResolved(session.providerId, session.modelId)
            }
        }
    }

    fun toggleArchiveSession(sessionId: String, archived: Boolean) {
        viewModelScope.launch {
            val prevActive = _currentSessionId.value
            val targetTitle = withContext(Dispatchers.IO) { c.db.sessionDao().getById(sessionId)?.title }.orEmpty()
            c.db.sessionDao().setArchived(sessionId, archived)
            if (archived) {
                _archiveUndo.value = ArchivedSessionUndo(sessionId, targetTitle.ifBlank { str(R.string.floating_new_chat) }, prevActive)
                if (prevActive == sessionId) {
                    val next = c.db.sessionDao().observeLightByArchive(false, 10).first().firstOrNull { it.id != sessionId }
                    if (next != null) selectSession(next.id) else createNewSession()
                }
            } else if (_archiveUndo.value?.sessionId == sessionId) {
                _archiveUndo.value = null
            }
            _toastMessage.value = str(if (archived) R.string.toast_chat_archived else R.string.toast_chat_unarchived)
        }
    }

    fun undoLastArchive() {
        val undo = _archiveUndo.value ?: return
        _archiveUndo.value = null
        viewModelScope.launch {
            c.db.sessionDao().setArchived(undo.sessionId, false)
            if (undo.previousSessionId == undo.sessionId) {
                selectSession(undo.sessionId)
            }
            _toastMessage.value = str(R.string.toast_chat_unarchived)
        }
    }

    fun dismissArchiveUndo() {
        _archiveUndo.value = null
    }

    fun togglePinSession(sessionId: String, pinned: Boolean) {
        viewModelScope.launch { c.db.sessionDao().setPinned(sessionId, pinned) }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            c.realtimeVoice.stopSpark(sessionId)
            c.agentEngine.voiceApplicationJobs.state.value.values.filter {it.ownerChatId==sessionId}.forEach {c.agentEngine.voiceApplicationJobs.cancel(it.id)}
            if (c.agentEngine.isSessionRunning(sessionId)) {
                if (_currentSessionId.value == sessionId) c.ttsManager.stop()
                c.agentEngine.cancelRun(sessionId)
            } else if (_currentSessionId.value == sessionId && !c.agentEngine.isRunning.value) {
                c.ttsManager.stop()
            }
            c.agentEngine.clearQueuedForSessions(setOf(sessionId))
            if (regenerationRequest.value?.sessionId == sessionId) regenerationRequest.value = null
            if (branchUndo.value?.sessionId == sessionId) branchUndo.value = null
            if (exclusionRequest.value?.sessionId == sessionId) {
                exclusionRequest.value = null
                exclusionTurnIds.value = emptySet()
            }
            if (pendingCreatedSession.value?.id == sessionId) pendingCreatedSession.value = null
            if (_currentSessionId.value == sessionId) {
                _composerText.value = ""; _draftAttachments.value = emptyList(); _commandMode.value = false
            }
            if (knowledgeDialogSession.value == sessionId) forceCloseKnowledge()
            drafts.remove(sessionId)
            lazyChatHistory.evictSession(sessionId)
            runCatching { c.schedules.deleteForSessions(setOf(sessionId)) }
            c.db.sessionDao().deleteById(sessionId)
            runCatching { c.settingsRepo.chatSwitcher.remove(setOf(sessionId)) }
            runCatching { c.knowledgeRepository.pruneUnreferencedSources() }
            if (_currentSessionId.value == sessionId) {
                val next = c.db.sessionDao().observeLightByArchive(false, 10).first().firstOrNull()
                if (next != null) selectSession(next.id) else createNewSession()
            }
        }
    }

    fun createFolder(name: String, parentId: String? = null, colorHex: String = "") {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            try { c.db.folderDao().upsert(ChatFolderEntity(UUID.randomUUID().toString(), clean, parentId = parentId, colorHex = colorHex)) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { _toastMessage.value = failure.message.orEmpty() }
        }
    }

    fun updateFolder(id: String, name: String, parentId: String?, colorHex: String) {
        if (name.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                c.db.withTransaction {
                    val current = c.db.folderDao().getById(id) ?: error("Папка не найдена")
                    c.db.folderDao().updateFolder(current.copy(name = name.trim(), parentId = parentId, colorHex = colorHex))
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { _toastMessage.value = failure.message.orEmpty() }
        }
    }

    fun renameFolder(folderId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            c.db.folderDao().renameById(folderId, clean)
        }
    }

    suspend fun countFolderMemoryNotes(folderId: String): Int = withContext(Dispatchers.IO) {
        c.db.memoryDao().countFolderNotes(folderId)
    }

    fun deleteFolder(folderId: String, keepMemoryForReview: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            c.db.withTransaction {
                c.db.sessionDao().clearFolder(folderId)
                if (keepMemoryForReview) {
                    c.db.memoryDao().detachFolderNotesForReview(folderId)
                    c.db.memoryDao().detachFolderProposalsForReview(folderId)
                } else {
                    c.db.memoryDao().deleteFolderProposals(folderId)
                }
                c.db.folderDao().deleteById(folderId)
            }
            runCatching { c.knowledgeRepository.pruneUnreferencedSources() }
            runCatching {
                val cur = c.settingsRepo.chatArchiveSettings.value
                if (folderId in cur.folderOverrides) {
                    c.settingsRepo.saveChatArchiveSettings(cur.withFolderOverride(folderId, null))
                }
            }
            if (memoryFolderOverride.value == folderId) {
                memoryFolderOverride.value = null
            }
        }
    }

    fun assignSessionFolder(sessionId: String, folderId: String?) {
        viewModelScope.launch {
            val s = c.db.sessionDao().getById(sessionId) ?: return@launch
            c.db.sessionDao().upsert(s.copy(folderId = folderId))
        }
    }

    private suspend fun changeConversationBranch(sessionId: String,
        choose: (ChatSessionEntity, List<ChatMessageEntity>) -> String) = withContext(Dispatchers.IO) {
        c.agentEngine.withMaintenance { c.db.withTransaction {
            val session = c.db.sessionDao().getById(sessionId) ?: error(str(R.string.vm_err_chat_deleted))
            val messages = chatHistorySource.snapshot(sessionId)?.headers?.map {it.graph} ?: error(str(R.string.vm_err_chat_deleted))
            val next = choose(session, messages)
            val before = ConversationBranching.resolve(messages, session.branchSelectionsJson)
            val after = ConversationBranching.resolve(messages, next)
            c.db.sessionDao().updateBranchSelections(sessionId, next)
            if ((session.compactedSummary.isNotBlank() || session.compactedUpToOrder > 0) &&
                ConversationBranching.changesCompactedPrefix(before, after, session.compactedUpToOrder)) {
                c.db.sessionDao().updateCompaction(sessionId, "", 0, 0)
                c.db.sessionDao().invalidateCompactions(sessionId)
            } else if (after.activeMessages.isEmpty() && session.compactedSummary.isBlank() && session.estimatedContextTokens != 0) {
                c.db.sessionDao().updateContextTokens(sessionId, 0)
            }
        } }
    }

    fun selectMessageBranch(parentKey: String, childId: String) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            try { changeConversationBranch(sid) { session, messages ->
                check(messages.any { it.id == childId }) { str(R.string.vm_err_msg_deleted) }
                ConversationBranching.withSelection(session.branchSelectionsJson, parentKey, childId)
            } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { showToast(failure.message.orEmpty()) }
        }
    }

    fun deleteSessions(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val runningToCancel = ids.filter { c.agentEngine.isSessionRunning(it) }
            if (runningToCancel.isNotEmpty()) {
                if (_currentSessionId.value in runningToCancel) c.ttsManager.stop()
                runningToCancel.forEach { c.agentEngine.cancelRun(it) }
            } else if (_currentSessionId.value in ids && !c.agentEngine.isRunning.value) {
                c.ttsManager.stop()
            }
            c.agentEngine.clearQueuedForSessions(ids)
            if (regenerationRequest.value?.sessionId in ids) regenerationRequest.value = null
            if (branchUndo.value?.sessionId in ids) branchUndo.value = null
            if (exclusionRequest.value?.sessionId in ids) {
                exclusionRequest.value = null
                exclusionTurnIds.value = emptySet()
            }
            if (pendingCreatedSession.value?.id in ids) pendingCreatedSession.value = null
            if (_currentSessionId.value in ids) {
                _composerText.value = ""; _draftAttachments.value = emptyList(); _commandMode.value = false
            }
            if (knowledgeDialogSession.value in ids) forceCloseKnowledge()
            ids.forEach(drafts::remove)
            ids.forEach(lazyChatHistory::evictSession)
            runCatching { c.schedules.deleteForSessions(ids) }
            c.db.sessionDao().deleteByIds(ids.toList())
            runCatching { c.settingsRepo.chatSwitcher.remove(ids) }
            runCatching { c.knowledgeRepository.pruneUnreferencedSources() }
            if (_currentSessionId.value in ids) {
                val next = c.db.sessionDao().observeLightByArchive(false, ids.size + 5).first().firstOrNull { it.id !in ids }
                if (next != null) selectSession(next.id) else createNewSession()
            }
            _toastMessage.value = str(R.string.toast_batch_deleted_fmt, ids.size)
        }
    }

    fun archiveSessions(ids: Set<String>, archived: Boolean) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            c.db.sessionDao().setArchivedForIds(ids.toList(), archived)
            if (archived && _currentSessionId.value in ids) {
                val next = c.db.sessionDao().observeLightByArchive(false, ids.size + 5).first().firstOrNull { it.id !in ids }
                if (next != null) selectSession(next.id) else createNewSession()
            }
            _toastMessage.value = str(
                if (archived) R.string.toast_batch_archived_fmt else R.string.toast_batch_unarchived_fmt,
                ids.size
            )
        }
    }

    fun assignSessionsFolder(ids: Set<String>, folderId: String?) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            c.db.sessionDao().assignFolderForIds(ids.toList(), folderId)
            _toastMessage.value = str(R.string.toast_batch_moved_folder_fmt, ids.size)
        }
    }

    fun removeFavoriteModel(providerId: String, modelId: String) {
        viewModelScope.launch { c.settingsRepo.removeFavoriteModel(providerId, modelId) }
    }

    fun toggleFavoriteModel(providerId: String, modelId: String) {
        viewModelScope.launch {
            c.settingsRepo.toggleFavoriteModel(providerId, modelId)
        }
    }

    fun updateReasoningEffort(providerId: String, effort: ReasoningEffort) {
        viewModelScope.launch {
            val cfg = c.settingsRepo.getProviderConfig(providerId)
            c.settingsRepo.saveProviderConfig(cfg.withReasoningEffort(effort))
        }
    }

    fun searchSessions(query: String) {
        val clean = query.trim()
        latestSearchQuery = clean
        val revision = ++searchRevision
        searchJob?.cancel()
        _searchResults.value = emptyList()
        sessionSearchHits.value = emptyMap()
        sessionSearchBusy.value = clean.isNotEmpty()
        if (clean.isEmpty()) return
        searchJob = viewModelScope.launch {
            try {
                kotlinx.coroutines.delay(180)
                val result = com.forgemind.app.data.model.ChatSearchRepository(c.db).search(clean)
                if (searchRevision == revision) {
                    sessionSearchHits.value = result.associate { it.first.id to it.second }
                    _searchResults.value = result.map { it.first }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { showToast(str(R.string.vm_toast_search_error_fmt, failure.message.orEmpty())) }
            finally { if (searchRevision == revision) sessionSearchBusy.value = false }
        }
    }

    fun openSearchResult(sessionId: String) {
        val hit = sessionSearchHits.value[sessionId]
        val query = latestSearchQuery
        if (hit?.messageId == null) { selectSession(sessionId); return }
        viewModelScope.launch {
            try {
                val session = c.db.sessionDao().getById(sessionId) ?: return@launch
                val view = ConversationBranching.resolve(chatHistorySource.snapshot(sessionId)?.headers?.map {it.graph}.orEmpty(), session.branchSelectionsJson)
                if (view.activeMessages.none { it.id == hit.messageId }) {
                    check(!c.agentEngine.isSessionRunning(sessionId)) { str(R.string.vm_err_stop_before_branch) }
                    changeConversationBranch(sessionId) { fresh, messages ->
                        val parents = ConversationBranching.resolve(messages, fresh.branchSelectionsJson).effectiveParentById
                        check(hit.messageId in parents) { str(R.string.vm_err_msg_deleted) }
                        var cursor: String? = hit.messageId
                        var selections = fresh.branchSelectionsJson
                        val visited = mutableSetOf<String>()
                        while (cursor != null && visited.add(cursor)) {
                            val parent = parents[cursor] ?: break
                            selections = ConversationBranching.withSelection(selections, parent, cursor)
                            cursor = parent.takeUnless { it == ConversationBranching.ROOT_KEY }
                        }
                        selections
                    }
                    showToast(str(R.string.vm_toast_branch_opened))
                }
                selectSession(sessionId)
                chatSearchQuery.value = query
                chatSearchTarget.value = hit
                showChatSearch.value = true
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { showToast(failure.message.orEmpty()) }
        }
    }

    fun quoteFragment(text: String) {
        if (text.isBlank()) return
        _commandMode.value = false
        updateComposerText(_composerText.value.let { if (it.isBlank()) "" else "$it\n\n" } + ChatContentSearch.quotation(text))
        showToast(str(R.string.vm_toast_quote_added))
    }

    val exclusionRequest = MutableStateFlow<ChatMessageEntity?>(null)
    val exclusionTurnIds = MutableStateFlow<Set<String>>(emptySet())

    fun requestMessageExclusion(message: ChatMessageEntity, turnMessageIds: Set<String> = emptySet()) {
        exclusionTurnIds.value = turnMessageIds
        exclusionRequest.value = message
    }

    fun dismissExclusionRequest() {
        exclusionRequest.value = null
        exclusionTurnIds.value = emptySet()
    }

    fun setMessageExclusion(message: ChatMessageEntity, wholeTurn: Boolean, excluded: Boolean) {
        val capturedTurnIds = exclusionTurnIds.value
        viewModelScope.launch {
            try {
                check(!_compactionBusy.value) { str(R.string.vm_err_wait_compaction) }
                kotlinx.coroutines.withContext(Dispatchers.IO) { c.agentEngine.withMaintenance {
                    c.db.withTransaction {
                        val session = c.db.sessionDao().getById(message.sessionId) ?: error(str(R.string.vm_err_chat_deleted))
                        val view = ConversationBranching.resolve(c.db.messageDao().getForSession(session.id), session.branchSelectionsJson)
                        val groupSeed = capturedTurnIds.takeIf { message.id in it }.orEmpty()
                        val ids = com.forgemind.app.agent.ContextExclusionPolicy.affectedGroup(
                            view.activeMessages, groupSeed, message.id, wholeTurn
                        )
                        c.db.messageDao().setExcluded(session.id, ids, excluded)
                        // Invalidate saved model_handoff packets on the active branch so switching models
                        // (or continuing after an earlier switch) never re-sends excluded/deleted text.
                        val staleHandoffs = view.activeMessages
                            .filter {
                                it.role == com.forgemind.app.data.model.LlmRole.SYSTEM.name &&
                                    it.toolName == com.forgemind.app.agent.ModelHandoffPolicy.EVENT_TOOL_NAME &&
                                    !it.excludedFromContext
                            }
                            .mapTo(hashSetOf()) { it.id }
                        if (staleHandoffs.isNotEmpty()) {
                            c.db.messageDao().setExcluded(session.id, staleHandoffs, true)
                        }
                        c.db.sessionDao().updateCompaction(session.id, "", 0, 0)
                        c.db.sessionDao().invalidateCompactions(session.id)
                    }
                } }
                dismissExclusionRequest()
                showToast(str(if (excluded) R.string.vm_toast_excluded else R.string.vm_toast_restored))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { showToast(failure.message.orEmpty()) }
        }
    }

    private val autoScannedProviderSignatures = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val inFlightContextResolves = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun providerCatalogSignature(cfg: ProviderConfig): String =
        "${cfg.baseUrl.trim()}|${cfg.modelsEndpointUrl.trim()}|${cfg.effectiveWireProtocol().name}|${cfg.customHeadersJson.hashCode()}"

    fun ensureModelContextResolved(
        providerId: String,
        modelId: String? = null,
        allowCatalogScan: Boolean = true
    ) {
        val cleanProv = providerId.trim()
        if (cleanProv.isEmpty()) return
        viewModelScope.launch {
            val cfg = c.settingsRepo.getProviderConfig(cleanProv)
            val cleanModel = modelId?.trim()?.takeIf { it.isNotEmpty() } ?: cfg.modelId.trim()
            if (cleanModel.isEmpty() || !cfg.autoContextWindow || cfg.isManualContextForModel(cleanModel)) {
                return@launch
            }
            val cachedCtx = _scannedModels.value[cleanProv]
                ?.firstOrNull { it.id == cleanModel }
                ?.contextLength
                ?.takeIf { it >= 1_024 }
            if (cachedCtx != null) {
                if (cfg.modelId.trim() == cleanModel && cfg.contextWindow != cachedCtx) {
                    c.settingsRepo.saveProviderConfig(cfg.copy(contextWindow = cachedCtx))
                }
                return@launch
            }
            val resolveKey = "$cleanProv::$cleanModel"
            if (!inFlightContextResolves.add(resolveKey)) return@launch
            try {
                var resolvedCtx = c.modelScanner.probeModelContextLength(cfg, cleanModel)?.takeIf { it >= 1_024 }
                if (resolvedCtx == null && allowCatalogScan) {
                    val hasCreds = cfg.isReadyForUse() || ProviderType.fromId(cleanProv) == ProviderType.OPENROUTER
                    val sig = providerCatalogSignature(cfg)
                    if (hasCreds && autoScannedProviderSignatures[cleanProv] != sig) {
                        autoScannedProviderSignatures[cleanProv] = sig
                        c.modelScanner.scanModels(cfg).onSuccess { rawList ->
                            val deduped = ModelScanner.deduplicateModels(rawList)
                            if (deduped.isNotEmpty()) {
                                c.agentEngine.rememberModelCapabilities(cfg, deduped)
                                _scannedModels.value = _scannedModels.value + (cleanProv to deduped)
                                resolvedCtx = deduped.firstOrNull { it.id == cleanModel }
                                    ?.contextLength
                                    ?.takeIf { it >= 1_024 }
                            }
                        }
                    }
                }
                val finalCtx = resolvedCtx ?: return@launch
                val existingModels = _scannedModels.value[cleanProv].orEmpty()
                val updatedList = ModelScanner.deduplicateModels(
                    if (existingModels.any { it.id == cleanModel }) {
                        existingModels.map { m ->
                            if (m.id == cleanModel) m.copy(contextLength = finalCtx) else m
                        }
                    } else {
                        existingModels + ModelInfo(id = cleanModel, name = cleanModel, contextLength = finalCtx)
                    }
                )
                _scannedModels.value = _scannedModels.value + (cleanProv to updatedList)
                c.agentEngine.rememberModelCapabilities(cfg, updatedList)
                val latestCfg = c.settingsRepo.getProviderConfig(cleanProv)
                if (latestCfg.modelId.trim() == cleanModel &&
                    latestCfg.autoContextWindow &&
                    !latestCfg.isManualContextForModel(cleanModel) &&
                    latestCfg.contextWindow != finalCtx
                ) {
                    c.settingsRepo.saveProviderConfig(latestCfg.copy(contextWindow = finalCtx))
                }
            } finally {
                inFlightContextResolves.remove(resolveKey)
            }
        }
    }

    private var modelSwitchJob: Job? = null
    private val modelSwitchSeq = java.util.concurrent.atomic.AtomicLong(0L)

    fun updateSessionModel(providerId: String, modelId: String) {
        if(currentSession.value?.isSparkDialogue()==true) { openSparkEditor(_currentSessionId.value); return }
        val seq = modelSwitchSeq.incrementAndGet()
        modelSwitchJob?.cancel()
        modelSwitchJob = viewModelScope.launch {
            c.settingsRepo.setActiveProvider(providerId)
            val cfg = c.settingsRepo.getProviderConfig(providerId)
            val scannedCtx = _scannedModels.value[providerId]
                ?.firstOrNull { it.id == modelId }
                ?.contextLength
            val preferStored = (cfg.effectiveCategory() == ProviderCategory.LOCAL_LAN ||
                cfg.effectiveCategory() == ProviderCategory.CUSTOM) &&
                scannedCtx == null &&
                cfg.modelId.trim() == modelId.trim()
            val nextCtx = cfg.resolveContextWindowForModel(modelId, scannedCtx, preferStoredCurrent = preferStored)
            val updatedCfg = cfg.copy(modelId = modelId, contextWindow = nextCtx)
            c.settingsRepo.saveProviderConfig(updatedCfg)
            if (modelSwitchSeq.get() != seq) return@launch
            probeProvidersHealth(providerId)
            val sid = _currentSessionId.value
            val s = sid?.let { c.db.sessionDao().getById(it) }
            if (s != null && modelSwitchSeq.get() == seq) {
                c.db.sessionDao().updateModel(s.id, providerId, modelId)
                c.agentEngine.onModelSelectionChanged(s.id, providerId, modelId)
                if (c.agentEngine.isSessionRunning(s.id))
                    showToast(str(R.string.handoff_switch_boundary))
            }
            if (modelSwitchSeq.get() == seq &&
                updatedCfg.autoContextWindow &&
                !updatedCfg.isManualContextForModel(modelId) &&
                scannedCtx == null
            ) {
                ensureModelContextResolved(providerId, modelId, allowCatalogScan = true)
            }
        }
    }

    fun setModelContextWindowAuto(providerId: String, modelId: String) {
        viewModelScope.launch {
            val cfg = c.settingsRepo.getProviderConfig(providerId)
            val cleanModel = modelId.trim().ifBlank { cfg.modelId }
            val cleanedOverrides = cfg.modelContextOverrides - cleanModel
            val scannedCtx = _scannedModels.value[providerId]
                ?.firstOrNull { it.id == cleanModel }
                ?.contextLength
            val baseAuto = cfg.copy(
                autoContextWindow = true,
                modelContextOverrides = cleanedOverrides
            )
            val resolvedCtx = baseAuto.resolveContextWindowForModel(
                targetModelId = cleanModel,
                scannedContextLength = scannedCtx,
                preferStoredCurrent = false
            )
            val saved = if (baseAuto.modelId == cleanModel || cleanModel.isEmpty()) {
                baseAuto.copy(contextWindow = resolvedCtx)
            } else {
                baseAuto
            }
            c.settingsRepo.saveProviderConfig(saved)
            if (scannedCtx == null && cleanModel.isNotEmpty()) {
                val probed = c.modelScanner.probeModelContextLength(saved, cleanModel)
                if (probed != null && probed >= 1_024) {
                    val curList = _scannedModels.value[providerId].orEmpty()
                    val nextList = ModelScanner.deduplicateModels(
                        if (curList.any { it.id == cleanModel }) {
                            curList.map { if (it.id == cleanModel) it.copy(contextLength = probed) else it }
                        } else {
                            curList + ModelInfo(id = cleanModel, name = cleanModel, contextLength = probed)
                        }
                    )
                    _scannedModels.value = _scannedModels.value + (providerId to nextList)
                    val latest = c.settingsRepo.getProviderConfig(providerId)
                    if (latest.modelId == cleanModel && !latest.isManualContextForModel(cleanModel)) {
                        c.settingsRepo.saveProviderConfig(latest.copy(contextWindow = probed))
                    }
                }
            }
        }
    }

    fun setModelContextWindowManual(providerId: String, modelId: String, tokens: Int) {
        val safeTokens = tokens.coerceIn(1_024, 16_777_216)
        viewModelScope.launch {
            val cfg = c.settingsRepo.getProviderConfig(providerId)
            val cleanModel = modelId.trim().ifBlank { cfg.modelId.trim() }
            val nextOverrides = if (cleanModel.isNotEmpty()) {
                cfg.modelContextOverrides + (cleanModel to safeTokens)
            } else {
                cfg.modelContextOverrides
            }
            val nextCfg = cfg.copy(
                contextWindow = if (cfg.modelId.trim() == cleanModel || cleanModel.isEmpty()) safeTokens else cfg.contextWindow,
                modelContextOverrides = nextOverrides
            )
            c.settingsRepo.saveProviderConfig(nextCfg)
        }
    }

    fun updateSessionWorkspaceEnv(env: WorkspaceEnvType) {
        viewModelScope.launch {
            val sid = _currentSessionId.value ?: return@launch
            val s = c.db.sessionDao().getById(sid) ?: return@launch
            c.db.sessionDao().upsert(s.copy(workspaceEnv = env.id))
            _explorerEnv.value = env
            _explorerPath.value = ""
            refreshExplorer()
        }
    }

    fun updateSessionCustomPrompt(prompt: String, sessionId: String? = null) {
        viewModelScope.launch {
            val sid = sessionId ?: _currentSessionId.value ?: return@launch
            val s = c.db.sessionDao().getById(sid) ?: return@launch
            c.db.sessionDao().upsert(s.copy(customSystemPrompt = prompt))
            _toastMessage.value = str(R.string.toast_chat_prompt_saved)
        }
    }

    // ---- Chat Messaging & Agent ----
    fun updateComposerText(text: String) {
        noteChatSwitcherActivity()
        _composerText.value = text
        persistComposer()
    }

    fun addAttachmentFromUri(uri: Uri) {
        val targetSessionId = _currentSessionId.value ?: return
        viewModelScope.launch {
            val proj = c.db.sessionDao().getById(targetSessionId)?.workspacePath ?: return@launch
            c.workspaceManager.importUriToChatAttachment(uri, proj).fold(
                onSuccess = { att ->
                    addDraftAttachment(targetSessionId, att)
                    refreshExplorer()
                    _toastMessage.value = str(R.string.toast_attached_to_home_fmt, att.name)
                },
                onFailure = { _toastMessage.value = str(R.string.toast_attach_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun addAttachmentsFromFolderTreeUri(treeUri: Uri) {
        val targetSessionId = _currentSessionId.value ?: return
        viewModelScope.launch {
            val proj = c.db.sessionDao().getById(targetSessionId)?.workspacePath ?: return@launch
            c.workspaceManager.importFolderTreeToChatAttachments(treeUri, proj).fold(
                onSuccess = { res ->
                    if (res.attachments.isEmpty()) {
                        _toastMessage.value = str(R.string.toast_folder_attach_empty_fmt, res.folderName)
                    } else {
                        res.attachments.forEach { addDraftAttachment(targetSessionId, it) }
                        refreshExplorer()
                        _toastMessage.value = if (res.skippedCount > 0) {
                            str(R.string.toast_folder_attached_skipped_fmt, res.folderName, res.attachments.size, res.skippedCount)
                        } else {
                            str(R.string.toast_folder_attached_fmt, res.folderName, res.attachments.size)
                        }
                    }
                },
                onFailure = { _toastMessage.value = str(R.string.toast_attach_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun attachWorkspaceFolderInChat(
        item: WorkspaceFileItem,
        switchToChat: Boolean = false,
        onResult: (Boolean) -> Unit = {}
    ) {
        val targetSessionId = _currentSessionId.value ?: run { onResult(false); return }
        if (!item.isDirectory) {
            if (switchToChat) {
                addOutgoingAttachmentFromWorkspace(item)
                onResult(true)
            } else {
                attachWorkspaceItemInChat(item, onResult)
            }
            return
        }
        viewModelScope.launch {
            val proj = c.db.sessionDao().getById(targetSessionId)?.workspacePath ?: run {
                onResult(false)
                return@launch
            }
            c.workspaceManager.attachWorkspaceFolderToChat(
                env = item.envType,
                folderPath = item.path,
                internalProject = proj,
                sshServer = item.sshServerId
            ).fold(
                onSuccess = { res ->
                    if (res.attachments.isEmpty()) {
                        _toastMessage.value = str(R.string.toast_folder_attach_empty_fmt, res.folderName)
                        onResult(false)
                    } else {
                        res.attachments.forEach { addDraftAttachment(targetSessionId, it) }
                        if (switchToChat) c.selectedSection.value = AppSection.CHAT
                        _toastMessage.value = if (res.skippedCount > 0) {
                            str(R.string.toast_folder_attached_skipped_fmt, res.folderName, res.attachments.size, res.skippedCount)
                        } else {
                            str(R.string.toast_folder_attached_fmt, res.folderName, res.attachments.size)
                        }
                        onResult(true)
                    }
                },
                onFailure = {
                    _toastMessage.value = str(R.string.toast_read_file_err_fmt, it.message.orEmpty())
                    onResult(false)
                }
            )
        }
    }

    suspend fun listFilesForAttachPicker(
        env: WorkspaceEnvType,
        path: String = "",
        sshServerId: String? = null
    ): Result<List<WorkspaceFileItem>> {
        val proj = currentSession.value?.workspacePath ?: "default"
        return c.workspaceManager.listFiles(env, path, proj, sshServer = sshServerId).map { list ->
            if (env == WorkspaceEnvType.TERMUX_SSH && sshServerId != null) {
                list.map { it.copy(sshServerId = sshServerId) }
            } else list
        }
    }

    fun attachWorkspaceItemInChat(item: WorkspaceFileItem, onResult: (Boolean) -> Unit = {}) {
        val targetSessionId = _currentSessionId.value ?: run { onResult(false); return }
        if (item.isDirectory) {
            onResult(false)
            return
        }
        viewModelScope.launch {
            val proj = c.db.sessionDao().getById(targetSessionId)?.workspacePath ?: run {
                onResult(false)
                return@launch
            }
            c.workspaceManager.prepareAssistantOutgoingFile(
                item.envType, item.path, proj, sshServer = item.sshServerId
            ).fold(
                onSuccess = { att ->
                    addDraftAttachment(targetSessionId, att.copy(isFromAssistant = false))
                    _toastMessage.value = str(R.string.toast_attached_ai_file_fmt, item.name)
                    onResult(true)
                },
                onFailure = {
                    _toastMessage.value = str(R.string.toast_read_file_err_fmt, it.message.orEmpty())
                    onResult(false)
                }
            )
        }
    }

    fun addOutgoingAttachmentFromWorkspace(item: WorkspaceFileItem) {
        if (item.isDirectory) {
            attachWorkspaceFolderInChat(item, switchToChat = true)
            return
        }
        val targetSessionId = _currentSessionId.value ?: return
        viewModelScope.launch {
            val proj = c.db.sessionDao().getById(targetSessionId)?.workspacePath ?: return@launch
            c.workspaceManager.prepareAssistantOutgoingFile(
                item.envType, item.path, proj, sshServer = item.sshServerId
            ).fold(
                onSuccess = { att ->
                    addDraftAttachment(targetSessionId, att.copy(isFromAssistant = false))
                    c.selectedSection.value = AppSection.CHAT
                    _toastMessage.value = str(R.string.toast_file_attached_fmt, item.name)
                },
                onFailure = { _toastMessage.value = str(R.string.toast_read_file_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun removeDraftAttachment(id: String) {
        _draftAttachments.value = _draftAttachments.value.filterNot { it.id == id }
        persistComposer()
    }

    /** Messages typed while the agent works: «Дослать» (after the run) or «Сейчас» (next step). */
    val queuedInputs: StateFlow<List<QueuedUserInput>> = c.agentEngine.queuedInputs

    /**
     * Send the composer. While the agent is busy the message is not lost: [mode] decides whether it
     * waits for the run to finish ([QueuedInputMode.AFTER_RUN]) or reaches the model at its next step.
     */
    fun sendMessage(overrideText: String? = null, mode: QueuedInputMode = QueuedInputMode.AFTER_RUN, consumeComposer: Boolean = false) {
        val sid = _currentSessionId.value ?: return
        if (overrideText == null) c.chatDictation.state.value?.takeIf { it.sessionId == sid }?.let {
            c.chatDictation.send(it.id)
            return
        }
        val rawText = overrideText ?: _composerText.value
        val text = rawText.trim()
        val atts = _draftAttachments.value
        if (text.isEmpty() && atts.isEmpty()) return
        if (_compactionBusy.value) { showToast(str(R.string.vm_toast_wait_or_cancel_compaction)); return }
        showLatestHistory()
        val effectiveCommandMode = overrideText == null && _commandMode.value
        val command = ChatTerminalCommand.extract(rawText, effectiveCommandMode)
        if (effectiveCommandMode) {
            if (command != null) previewChatCommand(command, text)
            return
        }
        if (command != null) { previewChatCommand(command, text); return }

        viewModelScope.launch {
            var sparkTarget=false
            fun consumeSentSnapshot() {
                if(_currentSessionId.value!=sid) return
                if((overrideText==null || consumeComposer) && _composerText.value==rawText) _composerText.value=""
                if(_draftAttachments.value==atts) _draftAttachments.value=emptyList()
                persistComposer()
            }
            try {
                ChatInteractionRouter.dispatch(sid,c.db.sessionDao()::getById,spark={
                    sparkTarget=true
                    android.util.Log.i("ForgeMindLive",com.forgemind.app.voice.realtime.VoiceConnectionDiagnostics.remember("FM_ROUTE_V1 kind=0 spark=1"))
                    c.realtimeVoice.sendSparkText(sid,text,atts)
                    consumeSentSnapshot()
                },ordinary={
                    android.util.Log.i("ForgeMindLive",com.forgemind.app.voice.realtime.VoiceConnectionDiagnostics.remember("FM_ROUTE_V1 kind=0 spark=0"))
                    val onReply: (String) -> Unit = { replyText ->
                        if (_currentSessionId.value == sid || c.agentEngine.runningSessionIds.value.isEmpty()) {
                            c.ttsManager.speakAutoReply(null, replyText, c.settingsRepo.voiceSettings.value)
                        }
                    }
                    val runningHere = c.agentEngine.isSessionRunning(sid)
                    val effectiveMode = if (mode == QueuedInputMode.NEXT_STEP && !runningHere) {
                        QueuedInputMode.AFTER_RUN
                    } else mode
                    if (runningHere) c.agentEngine.enqueueUserInput(sid, text, atts, effectiveMode, onReply)
                    else c.agentEngine.sendUserTurn(sid, text, atts, onReply)
                    consumeSentSnapshot()
                })
            } catch(cancelled:CancellationException) {throw cancelled}
            catch(failure:Exception) {
                if(consumeComposer && overrideText!=null && _currentSessionId.value==sid) updateComposerText(overrideText)
                showToast(if(sparkTarget) str(R.string.spark_send_failed) else failure.message ?: str(R.string.vm_toast_send_failed_draft_kept))
            }
        }
    }

    fun sendQueuedNow(id: String) {
        if (!c.agentEngine.sendQueuedNow(id) && c.agentEngine.isRunning.value) {
            showToast(str(R.string.vm_toast_stop_turn_first))
        }
    }
    fun removeQueued(id: String) = c.agentEngine.removeQueued(id)

    /** Put a queued message back into the composer to change it. */
    fun editQueued(id: String) {
        val item = c.agentEngine.takeQueuedForEdit(id) ?: return
        if (_currentSessionId.value != item.sessionId) selectSession(item.sessionId)
        _composerText.value = listOf(_composerText.value, item.text).filter { it.isNotBlank() }.joinToString("\n")
        _draftAttachments.value = _draftAttachments.value + item.attachments
        persistComposer()
    }

    val fragmentBranch get()=fragmentBranches.pending
    val regenerationRequest = MutableStateFlow<ChatMessageEntity?>(null)
    data class BranchUndo(val sessionId: String, val selections: String)
    val branchUndo = MutableStateFlow<BranchUndo?>(null)

    fun copyCurrentConversation(onResult:(String)->Unit) {
        val id=currentSessionId.value ?: return
        viewModelScope.launch {
            try {
                val text=withContext(Dispatchers.IO) {lazyChatHistory.copy(chatHistorySource.snapshot(id) ?: error("Chat removed"))}
                onResult(text)
            } catch(cancelled:CancellationException) {throw cancelled}
            catch(_:Exception) {showToast(str(R.string.history_load_error))}
        }
    }
    fun prepareRegeneration(message: ChatMessageEntity) { regenerationRequest.value = message }
    fun confirmRegeneration() {
        val message = regenerationRequest.value ?: return
        regenerationRequest.value = null
        if (c.agentEngine.isSessionRunning(message.sessionId)) { showToast(str(R.string.vm_toast_stop_turn_first)); return }
        if (_compactionBusy.value) { showToast(str(R.string.vm_toast_wait_or_cancel_compaction)); return }
        val session = currentSession.value?.takeIf { it.id == message.sessionId } ?: return
        val view = historyPage.value.branch
        val previous = ConversationBranching.decodeSelections(session.branchSelectionsJson).toMutableMap()
        view.activeMessages.forEach { msg -> view.effectiveParentById[msg.id]?.let { previous[it] = msg.id } }
        branchUndo.value = BranchUndo(session.id, ConversationBranching.encodeSelections(previous))
        retryMessage(message)
    }
    fun undoRegeneration() {
        val undo = branchUndo.value ?: return
        if (c.agentEngine.isSessionRunning(undo.sessionId)) { showToast(str(R.string.vm_toast_stop_turn_first)); return }
        viewModelScope.launch {
            try {
                changeConversationBranch(undo.sessionId) { _, _ -> undo.selections }
                branchUndo.value = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { showToast(failure.message.orEmpty()) }
        }
    }
    fun prepareFragmentBranch(message: ChatMessageEntity, text: String) {
        fragmentBranches.prepare(message.sessionId,message.id,text)
    }
    fun dismissFragmentBranch(request:com.forgemind.app.data.history.FragmentBranchRequest) {
        fragmentBranches.dismiss(request)
    }
    fun createFragmentBranch(
        request: com.forgemind.app.data.history.FragmentBranchRequest,
        text: String,
        sendImmediately: Boolean = true,
        question: String = ""
    ) {
        val claim = fragmentBranches.claim(request, text) ?: return
        viewModelScope.launch {
            try {
                var renderedPrompt = ""
                val id = com.forgemind.app.data.history.FragmentBranchRepository(c.db).create(
                    claim = claim,
                    writeInitialMessage = false
                ) { title, messageId, excerpt ->
                    val base = str(R.string.vm_frag_branch_prompt_fmt, title, messageId, excerpt)
                    val q = question.trim()
                    val combined = if (q.isNotEmpty()) "$base\n\n$q" else base
                    renderedPrompt = combined
                    combined
                }
                refreshChatLineage()
                if (!sendImmediately) {
                    drafts.set(id, com.forgemind.app.data.prefs.ChatDraft(text = renderedPrompt))
                    if (fragmentBranches.maySelect(claim)) selectSession(id)
                } else {
                    if (fragmentBranches.maySelect(claim)) selectSession(id)
                    val onReply: (String) -> Unit = { replyText ->
                        c.ttsManager.speakAutoReply(null, replyText, c.settingsRepo.voiceSettings.value)
                    }
                    if (c.agentEngine.isRunning.value) {
                        c.agentEngine.enqueueUserInput(id, renderedPrompt, emptyList(), QueuedInputMode.AFTER_RUN, onReply)
                    } else {
                        c.agentEngine.sendUserTurn(id, renderedPrompt, emptyList(), onReply)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: com.forgemind.app.data.history.FragmentBranchSourceMissingException) {
                if (fragmentBranches.maySelect(claim)) showToast(str(R.string.frag_branch_source_missing))
            } catch (_: Exception) {
                if (fragmentBranches.maySelect(claim)) showToast(str(R.string.frag_branch_failed))
            }
        }
    }

    fun openMergeBranchDialog(sessionId: String) {
        _branchOperationError.value = null
        mergeBranchDialogSessionId.value = sessionId
    }

    fun closeMergeBranchDialog() {
        mergeBranchDialogSessionId.value = null
        _branchOperationError.value = null
    }

    fun openContinueProjectForFolder(folderId: String) {
        val allFolders = folders.value
        val folder = allFolders.firstOrNull { it.id == folderId } ?: return
        val ids = com.forgemind.app.data.db.FolderHierarchy.descendants(folderId, allFolders)
        val cachedLatest = activeSessions.value.firstOrNull { it.folderId in ids }
        if (cachedLatest != null) {
            _branchOperationError.value = null
            continueProjectDialogState.value = ContinueProjectTarget(cachedLatest.id, folder.id, folder.name)
            return
        }
        viewModelScope.launch {
            val latest = withContext(Dispatchers.IO) {
                c.db.sessionDao().getLightAll().firstOrNull { it.folderId in ids }
            }
            if (latest == null) {
                createNewSession(folderId)
            } else {
                _branchOperationError.value = null
                continueProjectDialogState.value = ContinueProjectTarget(latest.id, folder.id, folder.name)
            }
        }
    }

    fun openContinueProjectForSession(sessionId: String) {
        val cached = activeSessions.value.firstOrNull { it.id == sessionId }
            ?: currentSession.value?.takeIf { it.id == sessionId }
        if (cached != null) {
            val folder = cached.folderId?.let { fid -> folders.value.firstOrNull { it.id == fid } }
            _branchOperationError.value = null
            continueProjectDialogState.value = ContinueProjectTarget(cached.id, folder?.id, folder?.name)
            return
        }
        viewModelScope.launch {
            val sess = withContext(Dispatchers.IO) { c.db.sessionDao().getById(sessionId) } ?: return@launch
            val folder = sess.folderId?.let { fid -> folders.value.firstOrNull { it.id == fid } }
            _branchOperationError.value = null
            continueProjectDialogState.value = ContinueProjectTarget(sess.id, folder?.id, folder?.name)
        }
    }

    fun closeContinueProjectDialog() {
        continueProjectDialogState.value = null
        _branchOperationError.value = null
    }

    suspend fun loadInternalForks(sessionId: String): List<com.forgemind.app.data.history.InternalBranchVariant> =
        runCatching { branchMergeRepo.listInternalForks(sessionId) }.getOrDefault(emptyList())

    fun readWorkspaceProjectProfile(workspacePath: String = currentSession.value?.workspacePath ?: "default"): String =
        runCatching {
            val dir = c.workspaceManager.getInternalProjectDir(workspacePath.ifBlank { "default" })
            com.forgemind.app.ui.components.ProjectProfileReader.readProfileText(dir)
        }.getOrDefault("")

    fun executeBranchMerge(
        request: com.forgemind.app.data.history.BranchMergeRequest,
        onDone: (String) -> Unit = {}
    ) {
        if (_branchOperationBusy.value) return
        _branchOperationBusy.value = true
        _branchOperationError.value = null
        viewModelScope.launch {
            try {
                val cfg = if (request.mode == com.forgemind.app.data.history.ContextTransferMode.AI_SUMMARY) {
                    c.settingsRepo.getActiveProviderConfig()
                } else null
                val result = branchMergeRepo.mergeSessions(request, summaryConfig = cfg)
                refreshChatLineage()
                mergeBranchDialogSessionId.value = null
                selectSession(result.targetSessionId)
                showToast(str(R.string.merge_toast_done))
                onDone(result.targetSessionId)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                _branchOperationError.value = failure.message ?: str(R.string.frag_branch_failed)
            } finally {
                _branchOperationBusy.value = false
            }
        }
    }

    fun executeInternalBranchMerge(
        sessionId: String,
        parentKey: String,
        sourceChildMessageId: String,
        mode: com.forgemind.app.data.history.ContextTransferMode,
        note: String,
        onDone: () -> Unit = {}
    ) {
        if (_branchOperationBusy.value) return
        _branchOperationBusy.value = true
        _branchOperationError.value = null
        viewModelScope.launch {
            try {
                val cfg = if (mode == com.forgemind.app.data.history.ContextTransferMode.AI_SUMMARY) {
                    c.settingsRepo.getActiveProviderConfig()
                } else null
                branchMergeRepo.mergeInternalBranch(sessionId, parentKey, sourceChildMessageId, mode, cfg, note)
                refreshChatLineage()
                mergeBranchDialogSessionId.value = null
                showToast(str(R.string.merge_toast_done))
                onDone()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                _branchOperationError.value = failure.message ?: str(R.string.frag_branch_failed)
            } finally {
                _branchOperationBusy.value = false
            }
        }
    }

    fun executeContinueProject(
        sourceSessionId: String,
        folderId: String?,
        folderName: String?,
        mode: com.forgemind.app.data.history.ContextTransferMode,
        newTitle: String,
        note: String,
        onDone: (String) -> Unit = {}
    ) {
        if (_branchOperationBusy.value) return
        _branchOperationBusy.value = true
        _branchOperationError.value = null
        viewModelScope.launch {
            try {
                val cfg = if (mode == com.forgemind.app.data.history.ContextTransferMode.AI_SUMMARY) {
                    c.settingsRepo.getActiveProviderConfig()
                } else null
                val sourceSession = withContext(Dispatchers.IO) { c.db.sessionDao().getById(sourceSessionId) }
                val profileText = withContext(Dispatchers.IO) {
                    readWorkspaceProjectProfile(sourceSession?.workspacePath ?: "default")
                }
                val result = branchMergeRepo.continueProject(
                    sourceSessionId = sourceSessionId,
                    targetFolderId = folderId,
                    folderName = folderName,
                    mode = mode,
                    summaryConfig = cfg,
                    projectProfileText = profileText,
                    newChatTitle = newTitle,
                    note = note
                )
                refreshChatLineage()
                continueProjectDialogState.value = null
                selectSession(result.targetSessionId)
                showToast(str(R.string.continue_toast_done))
                onDone(result.targetSessionId)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                _branchOperationError.value = failure.message ?: str(R.string.frag_branch_failed)
            } finally {
                _branchOperationBusy.value = false
            }
        }
    }
    fun editConversationMessage(message: ChatMessageEntity, text: String, resend: Boolean) {
        if (message.role == "USER") { editUserMessage(message, text, resend); return }
        if (isAgentRunning.value || message.role != "ASSISTANT" || text.isBlank()) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    c.agentEngine.withMaintenance {
                        c.db.withTransaction {
                            val source = c.db.sessionDao().getById(message.sessionId) ?: return@withTransaction
                            val view = ConversationBranching.resolve(c.db.messageDao().getForSession(source.id), source.branchSelectionsJson)
                            val parent = view.effectiveParentById[message.id] ?: ConversationBranching.ROOT_KEY
                            val edited = message.copy(
                                id = UUID.randomUUID().toString(),
                                content = text,
                                isStreaming = false,
                                isError = false,
                                orderIndex = c.db.messageDao().getMaxOrderIndex(source.id) + 1,
                                parentMessageId = parent,
                                createdAt = System.currentTimeMillis()
                            )
                            c.db.messageDao().upsert(edited)
                            c.db.sessionDao().updateBranchSelections(
                                source.id,
                                ConversationBranching.withSelection(source.branchSelectionsJson, parent, edited.id)
                            )
                            // A previous summary must not silently retain an earlier version of the edited answer.
                            if (message.orderIndex <= source.compactedUpToOrder && source.compactedUpToOrder > 0) {
                                c.db.sessionDao().updateCompaction(source.id, "", 0, 0)
                                c.db.sessionDao().invalidateCompactions(source.id)
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { showToast(failure.message.orEmpty()) }
        }
    }

    fun retryMessage(message: ChatMessageEntity) {
        val sid = message.sessionId.takeIf { it.isNotBlank() } ?: _currentSessionId.value ?: return
        c.agentEngine.retryFromMessage(sid, message) { replyText ->
            c.ttsManager.speakAutoReply(null, replyText, c.settingsRepo.voiceSettings.value)
        }
    }

    fun editUserMessage(message: ChatMessageEntity, newText: String, resend: Boolean) {
        val sid = message.sessionId.takeIf { it.isNotBlank() } ?: _currentSessionId.value ?: return
        c.agentEngine.editUserMessage(sid, message, newText, resend) { replyText ->
            c.ttsManager.speakAutoReply(null, replyText, c.settingsRepo.voiceSettings.value)
        }
        if (!resend) {
            _toastMessage.value = str(R.string.toast_message_saved)
        }
    }

    fun stopAgent(sessionId: String? = null) {
        if (sessionId == null || _currentSessionId.value == sessionId) {
            c.ttsManager.stop()
        }
        if(sessionId==null) c.realtimeVoice.stopAll() else c.realtimeVoice.stopSpark(sessionId)
        c.agentEngine.cancelRun(sessionId)
    }

    fun stopAllAgents() = stopAgent(sessionId = null)
    fun resolveModelFallback(id: String, allow: Boolean) = c.agentEngine.resolveModelFallback(id, allow)

    fun resolveApproval(id: String, allow: Boolean) = c.agentEngine.resolveApproval(id, allow)
    fun updateApprovalArguments(id: String, value: String) = c.agentEngine.updateApprovalArguments(id, value)
    fun rememberApproval(id: String) = c.agentEngine.resolveApproval(id, true, true)
    val showSchedules = MutableStateFlow(false)
    val scheduleError = MutableStateFlow<String?>(null)
    val scheduledPrompts = c.conversationFeatures.schedules
    fun clearScheduleError() { scheduleError.value = null }

    private fun formatScheduleError(failure: Throwable): String {
        val msg = failure.message.orEmpty()
        return when {
            msg.startsWith("INVALID_TIME_DAILY:") -> str(R.string.sched_err_invalid_time_daily)
            msg.startsWith("INVALID_TIME_ONCE:") -> str(R.string.sched_err_invalid_time_once)
            msg.startsWith("INVALID_TIME_ZONE:") -> str(R.string.sched_err_invalid_zone)
            msg == "PAST_SCHEDULE_TIME" -> str(R.string.sched_err_past_time)
            else -> msg.ifBlank { failure::class.java.simpleName }
        }
    }

    fun saveSchedule(task: com.forgemind.app.scheduling.ScheduledPrompt, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            scheduleError.value = null
            try {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val existing = c.conversationFeatures.schedules.value.any { it.id == task.id }
                    if (task.enabled || !existing) {
                        check(c.db.sessionDao().getById(task.sessionId) != null) { str(R.string.vm_err_chat_deleted) }
                    }
                    c.schedules.save(task)
                }
                onSaved()
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (limit: com.forgemind.app.license.EditionLimitException) {
                // EditionAccessDialog already displays the localized capacity prompt; avoid raw English red text.
                scheduleError.value = null
            } catch (failure: Exception) {
                scheduleError.value = formatScheduleError(failure)
            }
        }
    }
    fun deleteSchedule(id: String) {
        scheduleError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { c.schedules.delete(id) }.onFailure { scheduleError.value = formatScheduleError(it) }
        }
    }
    val showCompactionHistory = MutableStateFlow(false)
    val toolGrants = c.conversationFeatures.grants
    val compactionEvents = c.conversationFeatures.compactions
    fun revokeToolGrant(sessionId: String, tool: String) { viewModelScope.launch(Dispatchers.IO) { c.conversationFeatures.revoke(sessionId, tool) } }
    fun clearToolGrants(sessionId: String) { viewModelScope.launch(Dispatchers.IO) { c.conversationFeatures.clearGrants(sessionId) } }

    fun compactContextNow() {
        val sid = _currentSessionId.value ?: return
        if (_compactionBusy.value || c.agentEngine.isSessionRunning(sid)) return
        _compactionBusy.value = true
        compactionJob = viewModelScope.launch {
            try {
                _toastMessage.value = str(R.string.toast_compacting)
                c.agentEngine.compactSessionNow(sid).fold(
                    onSuccess = { _toastMessage.value = it },
                    onFailure = { _toastMessage.value = str(R.string.toast_compact_err_fmt, it.message.orEmpty()) }
                )
            } finally { _compactionBusy.value = false }
        }
    }

    fun archiveContextNow() {
        val sid=_currentSessionId.value ?: return
        if(_compactionBusy.value || c.agentEngine.isSessionRunning(sid)) return
        _compactionBusy.value=true
        compactionJob=viewModelScope.launch {
            try {
                _toastMessage.value=str(R.string.toast_preparing_chat_database)
                c.agentEngine.archiveSessionNow(sid).fold(
                    onSuccess={_toastMessage.value=it},
                    onFailure={_toastMessage.value=str(R.string.toast_chat_database_error,it.message.orEmpty())})
            } finally {_compactionBusy.value=false}
        }
    }

    fun restoreSnapshot(snapshotId: String) {
        viewModelScope.launch {
            val proj = currentSession.value?.workspacePath ?: "default"
            val snap = c.workspaceManager.getSnapshotById(snapshotId)
            c.workspaceManager.restoreSnapshot(snapshotId, proj, userConfirmed = true, force = true).fold(
                onSuccess = { msg ->
                    if (snap != null) {
                        val (snapEnv, snapSsh) = WorkspaceManager.decodeSnapshotEnv(snap.envType)
                        if (snap.fileExistedBefore && snap.previousContent != null) {
                            c.editorTabs.value = c.editorTabs.value.map { tab ->
                                if (tab.env == snapEnv && tab.path == snap.filePath && tab.sshServerId == snapSsh) {
                                    tab.copy(
                                        content = snap.previousContent,
                                        isDirty = false,
                                        version = tab.version + 1
                                    )
                                } else tab
                            }
                        } else if (!snap.fileExistedBefore) {
                            val toClose = c.editorTabs.value.filter {
                                it.env == snapEnv && it.path == snap.filePath && it.sshServerId == snapSsh
                            }
                            toClose.forEach { closeEditorTab(it.id) }
                        }
                        _toastMessage.value = str(R.string.files_reverted_fmt, snap.filePath)
                    } else {
                        _toastMessage.value = msg
                    }
                    refreshExplorer()
                    if (_splitExplorerEnabled.value) {
                        refreshSecondExplorer()
                    }
                },
                onFailure = { _toastMessage.value = str(R.string.toast_revert_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun exportAttachmentToUri(localPath: String, targetUri: Uri) {
        viewModelScope.launch {
            c.workspaceManager.exportLocalFileToUri(localPath, targetUri).fold(
                onSuccess = { _toastMessage.value = str(R.string.toast_file_saved) },
                onFailure = { _toastMessage.value = str(R.string.toast_save_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    // ---- Voice (STT & TTS) ----
    private fun handleRecognizedVoiceInput(
        recognized: String,
        settings: VoiceSettings,
        fromWindowed: Boolean
    ) {
        if (recognized.isBlank()) {
            _toastMessage.value = str(R.string.toast_recording_empty)
            return
        }
        _toastMessage.value = null
        if (settings.voiceInterruptMode.shouldInterrupt(com.forgemind.app.data.model.VoiceInputOrigin.chat(fromWindowed))) {
            sendVoiceImmediately(recognized)
        } else if (settings.autoSendAfterVoice) {
            sendMessage(recognized)
        } else {
            val cur = _composerText.value
            updateComposerText(if (cur.isBlank()) recognized else "$cur $recognized")
        }
    }

    private fun sendVoiceImmediately(recognized: String, consumeComposer: Boolean = false) {
        val text = recognized.trim()
        if (text.isEmpty()) return
        val sid = _currentSessionId.value ?: run {
            val cur = _composerText.value
            updateComposerText(if (cur.isBlank()) text else "$cur $text")
            return
        }
        if (_compactionBusy.value) {
            val cur = _composerText.value
            updateComposerText(if (cur.isBlank()) text else "$cur $text")
            showToast(str(R.string.vm_toast_wait_or_cancel_compaction))
            return
        }
        val atts = _draftAttachments.value
        if (consumeComposer) _composerText.value = ""
        _draftAttachments.value = emptyList()
        persistComposer()
        val onReply: (String) -> Unit = { replyText ->
            c.ttsManager.speakAutoReply(null, replyText, c.settingsRepo.voiceSettings.value)
        }
        viewModelScope.launch {
            try {
                val sent = ChatInteractionRouter.dispatch(sid,c.db.sessionDao()::getById,spark={
                    c.realtimeVoice.interruptSpark(sid)
                    c.realtimeVoice.sendSparkText(sid,text,atts)
                    true
                },ordinary={c.agentEngine.sendUserTurnImmediately(sid, text, atts, onReply)})
                if (!sent) {
                    val cur = _composerText.value
                    updateComposerText(if (cur.isBlank()) text else "$cur $text")
                    if (atts.isNotEmpty()) {
                        _draftAttachments.value = atts + _draftAttachments.value
                        persistComposer()
                    }
                    showToast(str(R.string.floating_send_stopped))
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val cur = _composerText.value
                updateComposerText(if (cur.isBlank()) text else "$cur $text")
                if (atts.isNotEmpty()) {
                    _draftAttachments.value = atts + _draftAttachments.value
                    persistComposer()
                }
                showToast(failure.message ?: str(R.string.vm_toast_send_failed_draft_kept))
            }
        }
    }

    fun cancelVoiceRecording() {
        if (c.chatDictation.cancel()) return
        if (c.sttManager.isAndroidListening.value) {
            c.sttManager.cancelAndroidSpeech()
        }
        if (c.audioRecorder.isRecording.value) {
            c.audioRecorder.cancelRecording()
            c.ttsManager.onUserMicFinished()
        }
        c.voiceCaptureCoordinator.syncMicrophoneForeground(false)
        c.voiceCaptureCoordinator.resetBusy()
    }

    fun toggleVoiceRecording(isWindowed: Boolean = false) {
        if (c.chatDictation.state.value != null) { finishChatDictation(); return }
        if (c.voiceCaptureCoordinator.routeHandsFreeAction()) return
        if (!c.audioRecorder.isRecording.value && !c.sttManager.isAndroidListening.value) {
            startChatDictation(isWindowed)
            return
        }
        val voiceSettings = c.settingsRepo.voiceSettings.value
        val hasMicPermission = androidx.core.content.ContextCompat.checkSelfPermission(
            getApplication(),
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        when (
            com.forgemind.app.voice.VoiceCaptureCoordinator.decideToggleAction(
                isAndroidListening = c.sttManager.isAndroidListening.value,
                isAudioRecording = c.audioRecorder.isRecording.value,
                isTranscribing = c.voiceCaptureCoordinator.isTranscribing.value,
                hasRecordAudioPermission = hasMicPermission,
                sttProvider = voiceSettings.sttProvider
            )
        ) {
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.STOP_ANDROID_SPEECH -> {
                c.sttManager.stopAndroidSpeech()
                return
            }
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.STOP_AUDIO_AND_TRANSCRIBE -> {
                if (!voiceCaptureBusy.compareAndSet(false, true)) return
                c.voiceCaptureCoordinator.setTranscribing(true)
                viewModelScope.launch {
                    var wav: File? = null
                    var micReleased = false
                    try {
                        wav = c.audioRecorder.stopRecording()
                        c.voiceCaptureCoordinator.syncMicrophoneForeground(false)
                        val file = wav
                        if (file == null) {
                            _toastMessage.value = str(R.string.toast_recording_empty)
                            return@launch
                        }
                        val v = c.settingsRepo.voiceSettings.value
                        _toastMessage.value = str(R.string.toast_transcribing_voice)
                        val primary = c.sttManager.transcribeAudioFile(file, v)
                        val res = if (primary.isFailure && SttFallbackPolicy.shouldTryAndroidFallback(v.sttProvider, v.sttAutoFallback)) {
                            _toastMessage.value = str(R.string.floating_listening)
                            c.sttManager.recognizeWithAndroidSpeech(v.sttLanguage)
                        } else {
                            primary
                        }
                        val cleaned = res.map { com.forgemind.app.voice.SttHallucinationFilter.clean(it) }
                        // Release barge-in suppression right before auto-send can start AgentEngine on IO.
                        c.ttsManager.onUserMicFinished()
                        micReleased = true
                        cleaned.fold(
                            onSuccess = { recognized ->
                                handleRecognizedVoiceInput(
                                    recognized = recognized,
                                    settings = c.settingsRepo.voiceSettings.value,
                                    fromWindowed = isWindowed
                                )
                            },
                            onFailure = { _toastMessage.value = str(R.string.floating_stt_err, it.message.orEmpty()) }
                        )
                    } finally {
                        runCatching { wav?.delete() }
                        if (!micReleased) c.ttsManager.onUserMicFinished()
                        c.voiceCaptureCoordinator.syncMicrophoneForeground(false)
                        c.voiceCaptureCoordinator.resetBusy()
                    }
                }
            }
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.IGNORE_BUSY -> return
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.REQUIRE_PERMISSION -> {
                _toastMessage.value = str(R.string.perm_mic_required)
                return
            }
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.START_ANDROID_SPEECH -> {
                if (!voiceCaptureBusy.compareAndSet(false, true)) return
                c.voiceCaptureCoordinator.syncMicrophoneForeground(true)
                c.ttsManager.onUserMicStarted()
                viewModelScope.launch {
                    var micReleased = false
                    try {
                        c.sttManager.recognizeWithAndroidSpeech(voiceSettings.sttLanguage)
                            .map { com.forgemind.app.voice.SttHallucinationFilter.clean(it) }
                            .fold(
                                onSuccess = { recognized ->
                                    c.ttsManager.onUserMicFinished()
                                    micReleased = true
                                    handleRecognizedVoiceInput(
                                        recognized = recognized,
                                        settings = c.settingsRepo.voiceSettings.value,
                                        fromWindowed = isWindowed
                                    )
                                },
                                onFailure = {
                                    _toastMessage.value = str(R.string.floating_stt_err, it.message.orEmpty())
                                }
                            )
                    } finally {
                        if (!micReleased) c.ttsManager.onUserMicFinished()
                        c.voiceCaptureCoordinator.syncMicrophoneForeground(false)
                        c.voiceCaptureCoordinator.resetBusy()
                    }
                }
            }
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.START_AUDIO_RECORDING -> {
                if (!voiceCaptureBusy.compareAndSet(false, true)) return
                c.voiceCaptureCoordinator.syncMicrophoneForeground(true)
                // Barge-in: immediately silence AI speech (regular or streaming) when user presses mic.
                c.ttsManager.onUserMicStarted()
                val out = File(getApplication<ForgeMindApp>().cacheDir, "voice_in_${System.currentTimeMillis()}.wav")
                c.audioRecorder.startRecording(out).onFailure { err ->
                    c.ttsManager.onUserMicFinished()
                    c.voiceCaptureCoordinator.syncMicrophoneForeground(false)
                    _toastMessage.value = err.message?.takeIf { it.isNotBlank() }
                        ?: str(R.string.floating_mic_err)
                }
                voiceCaptureBusy.set(false)
            }
        }
    }

    fun testVoiceSettings(messageId: String, text: String, draft: VoiceSettings) {
        c.ttsManager.speak(messageId, text, draft)
    }

    fun setDictationMode(mode: com.forgemind.app.data.model.DictationMode) {
        viewModelScope.launch { c.settingsRepo.saveDictationMode(mode) }
    }
    fun setDictationAutoSend(mode: com.forgemind.app.data.model.DictationMode, enabled: Boolean) {
        viewModelScope.launch {
            c.settingsRepo.saveDictationAutoSend(mode, enabled)
        }
    }
    fun finishChatDictation(id: String? = null) {
        val owner = c.chatDictation.state.value?.takeIf { id == null || it.id == id } ?: return
        c.chatDictation.finish(owner.id, if (c.settingsRepo.voiceSettings.value.shouldAutoSendDictation(owner.mode))
            com.forgemind.app.voice.DictationDelivery.SEND else com.forgemind.app.voice.DictationDelivery.DRAFT)
    }
    fun cancelChatDictation(id: String) { c.chatDictation.cancel(id) }
    fun toggleChatDictation(windowed: Boolean) {
        if (c.chatDictation.state.value != null) { finishChatDictation(); return }
        if (isRecording.value) { toggleVoiceRecording(windowed); return }
        startChatDictation(windowed)
    }
    fun startChatDictation(windowed: Boolean): String? {
        val sid = _currentSessionId.value ?: return null
        if (androidx.core.content.ContextCompat.checkSelfPermission(getApplication(), android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) { showToast(str(R.string.perm_mic_required)); return null }
        return c.chatDictation.start(sid, c.settingsRepo.voiceSettings.value.dictationMode, windowed,
            onText = { owner, text ->
                val visible = _currentSessionId.value == owner.sessionId && viewModelScope.coroutineContext[Job]?.isActive == true
                if (visible && !_compactionBusy.value && owner.delivery == com.forgemind.app.voice.DictationDelivery.SEND) {
                    val outgoing = listOf(_composerText.value, text).filter(String::isNotBlank).joinToString("\n")
                    if (_commandMode.value) { updateComposerText(outgoing); previewChatCommand(outgoing, outgoing) }
                    else if (c.settingsRepo.voiceSettings.value.voiceInterruptMode.shouldInterrupt(owner.origin))
                        sendVoiceImmediately(outgoing, consumeComposer = true)
                    else sendMessage(outgoing, consumeComposer = true)
                } else {
                    val draft = drafts.get(owner.sessionId)
                    drafts.set(owner.sessionId, draft.copy(text = listOf(draft.text, text).filter(String::isNotBlank).joinToString("\n")))
                    drafts.flushSoon()
                    if (visible) {
                        updateComposerText(drafts.get(owner.sessionId).text)
                        if (owner.delivery == com.forgemind.app.voice.DictationDelivery.SEND) showToast(str(R.string.vm_toast_wait_or_cancel_compaction))
                    }
                    else showToast(str(R.string.dictation_saved_original_chat))
                }
            }, onError = { message -> showToast(if (message == "dictation_empty") str(R.string.toast_recording_empty)
                else str(R.string.floating_stt_err, message)) },
            chatKind = if (currentSession.value?.isSparkDialogue() == true) com.forgemind.app.voice.DictationChatKind.SPARK
                else com.forgemind.app.voice.DictationChatKind.CHAT)
    }

    fun setAutoSpeakMode(mode: com.forgemind.app.data.model.AutoSpeakMode) {
        val next = c.settingsRepo.voiceSettings.value.withAutoSpeakMode(mode)
        if (mode == com.forgemind.app.data.model.AutoSpeakMode.OFF) {
            c.ttsManager.stop()
        }
        saveVoiceSettings(next)
    }

    fun cycleAutoSpeakMode() {
        val next = c.settingsRepo.voiceSettings.value.cycleAutoSpeakMode()
        if (next.autoSpeakMode() == com.forgemind.app.data.model.AutoSpeakMode.OFF) {
            c.ttsManager.stop()
        }
        // The button shows the mode; "voice settings saved" told nothing about what changed.
        viewModelScope.launch { c.settingsRepo.saveVoiceSettings(next) }
    }

    enum class HandsFreeVoicePhase {
        IDLE,
        CONNECTING,
        LISTENING,
        TRANSCRIBING,
        THINKING,
        SPEAKING,
        PAUSED
    }

    data class HandsFreeVoiceState(
        val active: Boolean = false,
        val phase: HandsFreeVoicePhase = HandsFreeVoicePhase.IDLE,
        val lastUserTranscript: String = "",
        val lastAssistantSnippet: String = "",
        val error: String? = null,
        val sessionId: String? = null,
        val voiceModel: String = ""
    )

    private val _handsFreeState = MutableStateFlow(HandsFreeVoiceState())
    val handsFreeState: StateFlow<HandsFreeVoiceState> = combine(_handsFreeState, c.realtimeVoice.state, _currentSessionId) { ordinary, live, sid ->
        when {
            ordinary.active && ordinary.sessionId == sid -> ordinary
            live.sessionId == sid && (live.active || live.error != null) -> HandsFreeVoiceState(
                active = true, sessionId = sid, voiceModel = live.model,
                phase = when {
                    live.error != null || live.paused -> HandsFreeVoicePhase.PAUSED
                    live.connecting -> HandsFreeVoicePhase.CONNECTING
                    live.speaking -> HandsFreeVoicePhase.SPEAKING
                    live.working -> HandsFreeVoicePhase.THINKING
                    else -> HandsFreeVoicePhase.LISTENING
                }, lastUserTranscript = live.transcript, lastAssistantSnippet = live.reply,
                error = live.error?.let(::voiceConnectionErrorText))
            ordinary.sessionId == sid -> ordinary
            else -> HandsFreeVoiceState()
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HandsFreeVoiceState())
    val realtimeVoiceAmplitude = c.realtimeVoice.amplitude
    private var handsFreeOwner: String? = null
    @Volatile private var handsFreeSpeechToken = 0L
    private var handsFreeRunId: String? = null
    private var handsFreeJob: kotlinx.coroutines.Job? = null
    @Volatile
    private var handsFreeListenStopSignal: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    private fun voiceConnectionErrorText(code: String): String = when {
        code == "voice_key_missing" -> str(R.string.voice_error_key)
        code == "voice_model_missing" -> str(R.string.voice_error_model)
        code == "voice_foreground_unavailable" -> str(R.string.voice_error_foreground)
        code == "voice_audio_unavailable" -> str(R.string.voice_error_microphone)
        code == "voice_settings_changed" -> str(R.string.voice_error_settings)
        code == "voice_resume_failed" -> str(R.string.voice_resume_failed)
        code == "session_expiring" || code == "voice_connection_lost" || code.startsWith("voice_connection_closed") ->
            str(R.string.voice_connection_lost) + (Regex("voice_connection_closed_([0-9]{4})").matchEntire(code)?.groupValues?.get(1)?.let { " [$it]" } ?: "")
        code == "voice_response_stalled" -> str(R.string.voice_response_stalled)
        code in setOf("http_401", "http_403", "invalid_api_key") -> str(R.string.voice_error_auth)
        code in setOf("http_429", "voice_quota_exceeded") -> str(R.string.voice_error_limit)
        else -> str(R.string.voice_realtime_error_fmt, code)
    }

    fun startHandsFreeVoice() {
        val sid = _currentSessionId.value ?: return
        val hasMicPermission = androidx.core.content.ContextCompat.checkSelfPermission(
            getApplication(), android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!hasMicPermission) { _toastMessage.value = str(R.string.perm_mic_required); return }
        viewModelScope.launch {
            try {
                ChatInteractionRouter.dispatch(sid,c.db.sessionDao()::getById,spark={
                    android.util.Log.i("ForgeMindLive",com.forgemind.app.voice.realtime.VoiceConnectionDiagnostics.remember("FM_ROUTE_V1 kind=1 spark=1"))
                    if(_currentSessionId.value==sid && !c.realtimeVoice.startSparkVoice(sid)) showToast(str(R.string.voice_capture_busy))
                },ordinary={
                    android.util.Log.i("ForgeMindLive",com.forgemind.app.voice.realtime.VoiceConnectionDiagnostics.remember("FM_ROUTE_V1 kind=1 spark=0"))
                    if(_currentSessionId.value==sid) startOrdinaryHandsFreeVoice(sid)
                })
            } catch(cancelled:CancellationException) {throw cancelled}
            catch(_:Exception) {showToast(str(R.string.spark_connection_required))}
        }
    }
    private fun startOrdinaryHandsFreeVoice(sid:String) {
        c.realtimeVoice.dismissInactiveError()
        if (c.settingsRepo.voiceSettings.value.handsFreeBackend == com.forgemind.app.data.model.HandsFreeBackend.REALTIME) {
            if (!c.realtimeVoice.start(sid)) _toastMessage.value = str(R.string.voice_capture_busy)
            return
        }
        if (handsFreeJob?.isActive == true) return
        if (c.audioRecorder.isRecording.value || c.sttManager.isAndroidListening.value) {
            _toastMessage.value = str(R.string.voice_capture_busy); return
        }
        val owner = java.util.UUID.randomUUID().toString()
        if (!c.voiceCaptureCoordinator.claimHandsFree(owner, stop = ::stopHandsFreeVoice, action = ::onHandsFreeOrbTap)) {
            _toastMessage.value = str(R.string.voice_capture_busy); return
        }
        handsFreeOwner = owner
        _handsFreeState.value = HandsFreeVoiceState(active = true, phase = HandsFreeVoicePhase.LISTENING, sessionId = sid)
        handsFreeJob = viewModelScope.launch {
            try {
                com.forgemind.app.voice.VoiceForegroundService.startAndAwait(getApplication(), owner)
                runHandsFreeLoop(sid)
            }
            catch (ce: CancellationException) { throw ce }
            catch (e: Exception) { _toastMessage.value = str(R.string.voice_realtime_error_fmt, e.javaClass.simpleName) }
            finally {
                if (handsFreeOwner == owner) {
                    c.audioRecorder.cancelRecording(); c.sttManager.cancelAndroidSpeech()
                    c.ttsManager.stopIfToken(handsFreeSpeechToken)
                    c.voiceCaptureCoordinator.syncMicrophoneForeground(false)
                    com.forgemind.app.voice.VoiceForegroundService.stop(getApplication(), owner)
                    c.voiceCaptureCoordinator.releaseHandsFree(owner)
                    handsFreeOwner = null; handsFreeRunId = null; handsFreeSpeechToken = 0L
                    _handsFreeState.value = HandsFreeVoiceState()
                }
            }
        }
    }

    fun stopHandsFreeVoice() {
        val sid = _currentSessionId.value
        if (c.realtimeVoice.state.value.sessionId == sid) c.realtimeVoice.stop()
        handsFreeListenStopSignal?.cancel(); handsFreeListenStopSignal = null
        handsFreeJob?.cancel()
        _handsFreeState.value = HandsFreeVoiceState()
        if (handsFreeOwner != null) {
            c.audioRecorder.cancelRecording(); c.sttManager.cancelAndroidSpeech()
            c.ttsManager.stopIfToken(handsFreeSpeechToken)
        }
    }

    fun toggleHandsFreePause() {
        val live = c.realtimeVoice.state.value
        if (live.sessionId == _currentSessionId.value && (live.active || live.error != null)) {
            if (live.error != null) startHandsFreeVoice() else c.realtimeVoice.togglePause()
            return
        }
        val cur = _handsFreeState.value
        if (!cur.active) return
        if (cur.phase == HandsFreeVoicePhase.PAUSED) {
            _handsFreeState.value = cur.copy(phase = HandsFreeVoicePhase.LISTENING, error = null)
        } else {
            _handsFreeState.value = cur.copy(phase = HandsFreeVoicePhase.PAUSED, error = null)
            handsFreeListenStopSignal?.cancel()
            handsFreeListenStopSignal = null
            c.audioRecorder.cancelRecording()
            c.sttManager.cancelAndroidSpeech()
            c.ttsManager.stopIfToken(handsFreeSpeechToken)
            c.voiceCaptureCoordinator.syncMicrophoneForeground(false)
        }
    }

    fun onHandsFreeOrbTap() {
        val live = c.realtimeVoice.state.value
        if (live.sessionId == _currentSessionId.value && (live.active || live.error != null)) {
            if (live.error != null) startHandsFreeVoice() else c.realtimeVoice.action()
            return
        }
        val cur = _handsFreeState.value
        if (!cur.active) return
        when (cur.phase) {
            HandsFreeVoicePhase.LISTENING -> if (c.sttManager.isAndroidListening.value) c.sttManager.stopAndroidSpeech()
                else handsFreeListenStopSignal?.complete(Unit)
            HandsFreeVoicePhase.PAUSED -> toggleHandsFreePause()
            HandsFreeVoicePhase.SPEAKING, HandsFreeVoicePhase.THINKING -> {
                c.ttsManager.stopIfToken(handsFreeSpeechToken)
                val sid = cur.sessionId
                if (sid != null) handsFreeRunId?.let { c.agentEngine.cancelVoiceTask(sid, it) }
            }
            else -> Unit
        }
    }

    private suspend fun runHandsFreeLoop(sid: String) {
        while (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive != false && _handsFreeState.value.active) {
            if(c.db.sessionDao().getById(sid)?.isSparkDialogue()==true) {
                // A legacy STT/TTS loop must never impersonate a Spark Live conversation.
                val previous=handsFreeJob
                handsFreeJob?.cancel();handsFreeListenStopSignal?.cancel();handsFreeListenStopSignal=null
                _handsFreeState.value=HandsFreeVoiceState()
                viewModelScope.launch {
                    previous?.join()
                    if(_currentSessionId.value==sid) startHandsFreeVoice()
                }
                return
            }
            if (_handsFreeState.value.phase == HandsFreeVoicePhase.PAUSED) {
                kotlinx.coroutines.delay(150)
                continue
            }
            val voice = c.settingsRepo.voiceSettings.value
            val recognized = listenOneHandsFreeTurn(voice)
            if (!_handsFreeState.value.active) break
            if (_handsFreeState.value.phase == HandsFreeVoicePhase.PAUSED) continue
            if (recognized.isNullOrBlank()) {
                kotlinx.coroutines.delay(320)
                continue
            }
            _handsFreeState.value = _handsFreeState.value.copy(
                phase = HandsFreeVoicePhase.THINKING,
                lastUserTranscript = recognized,
                lastAssistantSnippet = "",
                error = null
            )
            // Wait briefly if a previous agent run is still finishing
            while (c.agentEngine.isSessionRunning(sid) && _handsFreeState.value.active &&
                _handsFreeState.value.phase != HandsFreeVoicePhase.PAUSED
            ) {
                kotlinx.coroutines.delay(120)
            }
            if (!_handsFreeState.value.active || _handsFreeState.value.phase == HandsFreeVoicePhase.PAUSED) continue

            val replyDeferred = kotlinx.coroutines.CompletableDeferred<String>()
            try {
                val accepted = c.agentEngine.sendHandsFreeTurn(sid, recognized,
                    onSpeechStarted = { token ->
                        handsFreeSpeechToken = token
                        if (!_handsFreeState.value.active || _handsFreeState.value.phase == HandsFreeVoicePhase.PAUSED) c.ttsManager.stopIfToken(token)
                    }, onReplyComplete = { replyText -> replyDeferred.complete(replyText) })
                if (!accepted) {
                    _handsFreeState.value = _handsFreeState.value.copy(phase = HandsFreeVoicePhase.PAUSED,
                        error = str(R.string.voice_capture_busy))
                    continue
                }
                handsFreeRunId = c.agentEngine.activeVoiceRunId(sid)
            } catch (ce: CancellationException) { throw ce
            } catch (e: Exception) {
                _handsFreeState.value = _handsFreeState.value.copy(
                    phase = HandsFreeVoicePhase.PAUSED,
                    error = e.message ?: str(R.string.vm_toast_send_failed_draft_kept)
                )
                continue
            }

            // Wait for generation while showing live streaming snippet
            while (_handsFreeState.value.active && _handsFreeState.value.phase != HandsFreeVoicePhase.PAUSED) {
                val streamingText = c.agentEngine.liveStreamingMessages.value[sid]?.content.orEmpty()
                if (streamingText.isNotBlank()) {
                    _handsFreeState.value = _handsFreeState.value.copy(
                        lastAssistantSnippet = streamingText.takeLast(280),
                        phase = if (c.ttsManager.isSpeaking.value) HandsFreeVoicePhase.SPEAKING else HandsFreeVoicePhase.THINKING
                    )
                }
                if (replyDeferred.isCompleted) break
                if (!c.agentEngine.isSessionRunning(sid)) break
                kotlinx.coroutines.delay(100)
            }
            if (!_handsFreeState.value.active || _handsFreeState.value.phase == HandsFreeVoicePhase.PAUSED) continue

            val finalReply = if (replyDeferred.isCompleted) replyDeferred.await() else ""
            if (finalReply.isNotBlank()) {
                _handsFreeState.value = _handsFreeState.value.copy(lastAssistantSnippet = finalReply.take(280))
            }

            // A pending synthesis job also owns the microphone boundary, even before first audio.
            while (c.ttsManager.isBusyForToken(handsFreeSpeechToken) && _handsFreeState.value.active &&
                _handsFreeState.value.phase != HandsFreeVoicePhase.PAUSED) {
                _handsFreeState.value = _handsFreeState.value.copy(phase = HandsFreeVoicePhase.SPEAKING)
                kotlinx.coroutines.delay(60)
            }
            if (!_handsFreeState.value.active) break
            if (_handsFreeState.value.phase != HandsFreeVoicePhase.PAUSED) {
                // Acoustic echo settle before reopening microphone
                kotlinx.coroutines.delay(380)
            }
        }
    }

    private suspend fun listenOneHandsFreeTurn(voice: VoiceSettings): String? {
        _handsFreeState.value = _handsFreeState.value.copy(phase = HandsFreeVoicePhase.LISTENING, error = null)
        c.voiceCaptureCoordinator.syncMicrophoneForeground(true)
        val micOwner = handsFreeOwner ?: return null
        c.ttsManager.onUserMicStarted(micOwner)
        var wavFile: File? = null
        try {
            if (voice.sttProvider == SttProviderType.ANDROID_SPEECH) {
                val res = c.sttManager.recognizeWithAndroidSpeech(voice.sttLanguage)
                    .map { com.forgemind.app.voice.SttHallucinationFilter.clean(it) }
                return res.fold(
                    onSuccess = { it.takeIf { s -> s.isNotBlank() } },
                    onFailure = { err ->
                        if (_handsFreeState.value.active && _handsFreeState.value.phase != HandsFreeVoicePhase.PAUSED) {
                            _handsFreeState.value = _handsFreeState.value.copy(error = err.message)
                        }
                        null
                    }
                )
            }
            val stopSignal = kotlinx.coroutines.CompletableDeferred<Unit>()
            handsFreeListenStopSignal = stopSignal
            val out = File(getApplication<ForgeMindApp>().cacheDir, "handsfree_in_${System.currentTimeMillis()}.wav")
            val started = c.audioRecorder.startRecording(
                outputFile = out,
                autoStopOnSilenceMs = 1400L,
                onSilenceAutoStop = { stopSignal.complete(Unit) }
            )
            if (started.isFailure) {
                handsFreeListenStopSignal = null
                _handsFreeState.value = _handsFreeState.value.copy(
                    phase = HandsFreeVoicePhase.PAUSED,
                    error = started.exceptionOrNull()?.message ?: str(R.string.floating_mic_err)
                )
                return null
            }
            try {
                stopSignal.await()
            } catch (cancelled: CancellationException) {
                c.audioRecorder.cancelRecording()
                if (!_handsFreeState.value.active) throw cancelled
                return null
            } finally {
                if (handsFreeListenStopSignal === stopSignal) handsFreeListenStopSignal = null
            }
            if (!_handsFreeState.value.active || _handsFreeState.value.phase == HandsFreeVoicePhase.PAUSED) {
                c.audioRecorder.cancelRecording()
                return null
            }
            wavFile = c.audioRecorder.stopRecording()
            c.voiceCaptureCoordinator.syncMicrophoneForeground(false)
            val file = wavFile
            if (file == null) {
                return null
            }
            _handsFreeState.value = _handsFreeState.value.copy(phase = HandsFreeVoicePhase.TRANSCRIBING)
            val primary = c.sttManager.transcribeAudioFile(file, voice)
            val res = if (primary.isFailure && SttFallbackPolicy.shouldTryAndroidFallback(voice.sttProvider, voice.sttAutoFallback)) {
                c.sttManager.recognizeWithAndroidSpeech(voice.sttLanguage)
            } else primary
            val cleaned = res.map { com.forgemind.app.voice.SttHallucinationFilter.clean(it) }
            return cleaned.fold(
                onSuccess = { it.takeIf { s -> s.isNotBlank() } },
                onFailure = { err ->
                    _handsFreeState.value = _handsFreeState.value.copy(error = err.message)
                    null
                }
            )
        } finally {
            c.ttsManager.onUserMicFinished(micOwner)
            runCatching { wavFile?.delete() }
            c.voiceCaptureCoordinator.syncMicrophoneForeground(false)
        }
    }

    fun speakMessage(messageId: String?, text: String) {
        if (c.ttsManager.isSpeaking.value && c.ttsManager.speakingMessageId.value == messageId) {
            c.ttsManager.stop()
        } else {
            c.ttsManager.speak(messageId, text, c.settingsRepo.voiceSettings.value)
        }
    }

    fun stopSpeaking() = c.ttsManager.stop()

    fun toggleTtsPause() = c.ttsManager.togglePause()

    fun updateLiveTtsSpeed(speed: Float) = c.ttsManager.updateLiveSpeed(speed)

    fun setTtsSpeed(speed: Float) {
        val clamped = TtsManager.clampTtsSpeed(speed)
        c.ttsManager.updateLiveSpeed(clamped)
        val cur = c.settingsRepo.voiceSettings.value
        if (kotlin.math.abs(cur.ttsSpeed - clamped) >= 0.005f) {
            viewModelScope.launch {
                c.settingsRepo.saveVoiceSettings(c.settingsRepo.voiceSettings.value.copy(ttsSpeed = clamped))
            }
        }
    }

    fun cycleTtsSpeed() {
        val presets = listOf(0.85f, 1.0f, 1.2f, 1.4f, 1.6f, 2.0f)
        val cur = c.settingsRepo.voiceSettings.value.ttsSpeed
        val next = presets.firstOrNull { it > cur + 0.05f } ?: presets.first()
        setTtsSpeed(next)
    }

    fun loadEdgeTtsVoices(
        forceRefresh: Boolean = true,
        onStatus: ((String, Boolean) -> Unit)? = null,
        onDone: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            c.ttsManager.loadMicrosoftEdgeVoices(forceRefresh = forceRefresh).fold(
                onSuccess = { list ->
                    if (list.isNotEmpty()) {
                        _edgeTtsVoices.value = list
                    }
                    val msg = str(R.string.edge_tts_voices_loaded_fmt, list.size)
                    onDone(msg)
                    onStatus?.invoke(msg, true)
                },
                onFailure = { err ->
                    val msg = str(R.string.toast_generic_err_fmt, err.message.orEmpty())
                    onDone(msg)
                    onStatus?.invoke(msg, false)
                }
            )
        }
    }

    fun testXttsAndLoadVoices(settings: VoiceSettings, onResult: (XttsHealthStatus) -> Unit) {
        viewModelScope.launch {
            val res = c.ttsManager.testAndLoadXttsVoices(settings)
            if (res.voices.isNotEmpty()) {
                _xttsVoices.value = res.voices
                _xttsDefaultVoice.value = res.defaultVoice ?: res.voices.firstOrNull()
                val cur = c.settingsRepo.voiceSettings.value
                val defaultVoice = _xttsDefaultVoice.value
                if (!defaultVoice.isNullOrBlank()) {
                    if (settings.ttsProvider == TtsProviderType.XTTS_EXTERNAL) {
                        if (cur.xttsExternalVoice.isBlank()) {
                            c.settingsRepo.saveVoiceSettings(cur.copy(xttsExternalVoice = defaultVoice))
                        }
                    } else {
                        if (cur.xttsVoice.isBlank()) {
                            c.settingsRepo.saveVoiceSettings(cur.copy(xttsVoice = defaultVoice))
                        }
                    }
                }
            }
            onResult(res)
        }
    }

    // ---- File Explorer & Code Editor ----
    private fun activeExplorerSshId(): String? =
        if (_explorerEnv.value == WorkspaceEnvType.TERMUX_SSH) _explorerSshProfileId.value else null

    private fun activeSecondExplorerSshId(): String? =
        if (_secondExplorerEnv.value == WorkspaceEnvType.TERMUX_SSH) _secondExplorerSshProfileId.value else null

    fun setSplitExplorerEnabled(enabled: Boolean) {
        val wasEnabled = _splitExplorerEnabled.value
        _splitExplorerEnabled.value = enabled
        if (enabled && (!wasEnabled || _secondExplorerItems.value.isEmpty())) {
            refreshSecondExplorer()
        }
    }

    /** "2 windows": first tap stacks two panes, second tap puts them side by side, third tap closes one. */
    fun toggleSplitExplorer() {
        when {
            !_splitExplorerEnabled.value -> {
                _splitExplorerSideBySide.value = false
                setSplitExplorerEnabled(true)
            }
            !_splitExplorerSideBySide.value -> _splitExplorerSideBySide.value = true
            else -> {
                _splitExplorerSideBySide.value = false
                setSplitExplorerEnabled(false)
            }
        }
    }

    fun selectExplorerEnv(env: WorkspaceEnvType) {
        _explorerEnv.value = env
        _explorerPath.value = ""
        refreshExplorer()
    }

    fun selectExplorerSshProfile(profileId: String) {
        _explorerSshProfileId.value = profileId
        _explorerEnv.value = WorkspaceEnvType.TERMUX_SSH
        _explorerPath.value = ""
        refreshExplorer()
    }

    fun navigateExplorer(path: String) {
        _explorerPath.value = path
        refreshExplorer()
    }

    fun navigateExplorerUp() {
        val cur = _explorerPath.value.trimEnd('/')
        if (cur.isBlank() || cur == "/") return
        val parent = cur.substringBeforeLast('/', "")
        _explorerPath.value = if (cur.startsWith("/") && parent.isBlank()) "/" else parent
        refreshExplorer()
    }

    fun refreshExplorer() {
        val gen = ++explorerRefreshGen
        val targetEnv = _explorerEnv.value
        val targetPath = _explorerPath.value
        val sshId = activeExplorerSshId()
        explorerRefreshJob?.cancel()
        explorerRefreshJob = viewModelScope.launch {
            _explorerLoading.value = true
            _explorerError.value = null
            val proj = currentSession.value?.workspacePath ?: "default"
            c.workspaceManager.listFiles(targetEnv, targetPath, proj, sshServer = sshId).fold(
                onSuccess = { list ->
                    if (gen != explorerRefreshGen) return@fold
                    _explorerItems.value = if (sshId != null) {
                        list.map { it.copy(sshServerId = sshId) }
                    } else list
                },
                onFailure = { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    if (gen != explorerRefreshGen) return@fold
                    _explorerItems.value = emptyList()
                    _explorerError.value = err.message ?: str(R.string.err_dir_read)
                }
            )
            if (gen == explorerRefreshGen) {
                _explorerLoading.value = false
            }
        }
    }

    fun selectSecondExplorerEnv(env: WorkspaceEnvType) {
        _secondExplorerEnv.value = env
        _secondExplorerPath.value = ""
        refreshSecondExplorer()
    }

    fun selectSecondExplorerSshProfile(profileId: String) {
        _secondExplorerSshProfileId.value = profileId
        _secondExplorerEnv.value = WorkspaceEnvType.TERMUX_SSH
        _secondExplorerPath.value = ""
        refreshSecondExplorer()
    }

    fun navigateSecondExplorer(path: String) {
        _secondExplorerPath.value = path
        refreshSecondExplorer()
    }

    fun navigateSecondExplorerUp() {
        val cur = _secondExplorerPath.value.trimEnd('/')
        if (cur.isBlank() || cur == "/") return
        val parent = cur.substringBeforeLast('/', "")
        _secondExplorerPath.value = if (cur.startsWith("/") && parent.isBlank()) "/" else parent
        refreshSecondExplorer()
    }

    fun refreshSecondExplorer() {
        val gen = ++secondExplorerRefreshGen
        val targetEnv = _secondExplorerEnv.value
        val targetPath = _secondExplorerPath.value
        val sshId = activeSecondExplorerSshId()
        secondExplorerRefreshJob?.cancel()
        secondExplorerRefreshJob = viewModelScope.launch {
            _secondExplorerLoading.value = true
            _secondExplorerError.value = null
            val proj = currentSession.value?.workspacePath ?: "default"
            c.workspaceManager.listFiles(targetEnv, targetPath, proj, sshServer = sshId).fold(
                onSuccess = { list ->
                    if (gen != secondExplorerRefreshGen) return@fold
                    _secondExplorerItems.value = if (sshId != null) {
                        list.map { it.copy(sshServerId = sshId) }
                    } else list
                },
                onFailure = { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    if (gen != secondExplorerRefreshGen) return@fold
                    _secondExplorerItems.value = emptyList()
                    _secondExplorerError.value = err.message ?: str(R.string.err_dir_read)
                }
            )
            if (gen == secondExplorerRefreshGen) {
                _secondExplorerLoading.value = false
            }
        }
    }

    fun prepareExplorerUpload(toSecondPane: Boolean) {
        pendingUploadSecondPane = toSecondPane
    }

    fun cancelPendingExplorerUpload() {
        pendingUploadSecondPane = false
    }

    fun prepareExplorerSafPick(forSecondPane: Boolean) {
        pendingSafSecondPane = forSecondPane
    }

    fun cancelPendingExplorerSafPick() {
        pendingSafSecondPane = false
    }

    fun uploadFileToExplorer(uri: Uri, toSecondPane: Boolean = pendingUploadSecondPane) {
        uploadFilesToExplorer(listOf(uri), toSecondPane = toSecondPane)
    }

    fun uploadFilesToExplorer(uris: List<Uri>, toSecondPane: Boolean = pendingUploadSecondPane) {
        pendingUploadSecondPane = false
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val proj = currentSession.value?.workspacePath ?: "default"
            val targetEnv = if (toSecondPane) _secondExplorerEnv.value else _explorerEnv.value
            val targetPath = if (toSecondPane) _secondExplorerPath.value else _explorerPath.value
            val sshId = if (toSecondPane) activeSecondExplorerSshId() else activeExplorerSshId()
            if (toSecondPane) _secondExplorerLoading.value = true else _explorerLoading.value = true
            var successCount = 0
            var lastMessage: String? = null
            var lastError: String? = null
            for (uri in uris) {
                c.workspaceManager.importDeviceUriToEnv(uri, targetEnv, targetPath, proj, sshServer = sshId).fold(
                    onSuccess = {
                        successCount++
                        lastMessage = it
                    },
                    onFailure = {
                        lastError = it.message.orEmpty()
                    }
                )
            }
            if (successCount > 0) {
                _toastMessage.value = if (successCount == 1 && lastMessage != null) {
                    val uploadedName = lastMessage!!.substringAfter("'", "").substringBefore("'", "")
                    if (uploadedName.isNotBlank()) str(R.string.files_uploaded_fmt, uploadedName) else lastMessage
                } else {
                    str(R.string.toast_uploaded_many_fmt, successCount)
                }
                refreshExplorer()
                if (_splitExplorerEnabled.value || toSecondPane) {
                    refreshSecondExplorer()
                }
            } else {
                if (toSecondPane) _secondExplorerLoading.value = false else _explorerLoading.value = false
                if (lastError != null) {
                    _toastMessage.value = str(R.string.toast_upload_err_fmt, lastError.orEmpty())
                }
            }
        }
    }

    fun uploadFolderTreeToExplorer(treeUri: Uri, toSecondPane: Boolean = pendingUploadSecondPane) {
        pendingUploadSecondPane = false
        viewModelScope.launch {
            val proj = currentSession.value?.workspacePath ?: "default"
            val targetEnv = if (toSecondPane) _secondExplorerEnv.value else _explorerEnv.value
            val targetPath = if (toSecondPane) _secondExplorerPath.value else _explorerPath.value
            val sshId = if (toSecondPane) activeSecondExplorerSshId() else activeExplorerSshId()
            if (toSecondPane) _secondExplorerLoading.value = true else _explorerLoading.value = true
            c.workspaceManager.importFolderTreeToEnv(treeUri, targetEnv, targetPath, proj, sshServer = sshId).fold(
                onSuccess = {
                    _toastMessage.value = it
                    refreshExplorer()
                    if (_splitExplorerEnabled.value || toSecondPane) {
                        refreshSecondExplorer()
                    }
                },
                onFailure = {
                    if (toSecondPane) _secondExplorerLoading.value = false else _explorerLoading.value = false
                    _toastMessage.value = str(R.string.toast_upload_err_fmt, it.message.orEmpty())
                }
            )
        }
    }

    fun createFileOrFolder(name: String, isDir: Boolean, inSecondPane: Boolean = false) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val targetEnv = if (inSecondPane) _secondExplorerEnv.value else _explorerEnv.value
        val base = if (inSecondPane) _secondExplorerPath.value else _explorerPath.value
        val full = c.workspaceManager.joinEnvPath(targetEnv, base, clean)
        val proj = currentSession.value?.workspacePath ?: "default"
        val sshId = if (inSecondPane) activeSecondExplorerSshId() else activeExplorerSshId()
        viewModelScope.launch {
            if (!isDir && c.workspaceManager.existsInEnv(targetEnv, full, proj, sshServer = sshId)) {
                _toastMessage.value = str(R.string.files_file_already_exists_fmt, clean)
                return@launch
            }
            val res = if (isDir) {
                c.workspaceManager.createFolder(targetEnv, full, proj, sshServer = sshId)
                    .map { str(R.string.files_folder_created_fmt, clean) }
            } else {
                c.workspaceManager.writeFile(targetEnv, full, "", saveSnapshot = false, internalProject = proj, sshServer = sshId)
                    .map { str(R.string.toast_created_fmt, clean) }
            }
            res.fold(
                onSuccess = {
                    _toastMessage.value = it
                    refreshExplorer()
                    if (_splitExplorerEnabled.value || inSecondPane) {
                        refreshSecondExplorer()
                    }
                },
                onFailure = { _toastMessage.value = str(R.string.toast_generic_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun renameExplorerItem(item: WorkspaceFileItem, newName: String) {
        val clean = newName.trim().replace('/', '_').replace('\\', '_')
        if (clean.isEmpty() || clean == item.name || clean == "." || clean == "..") return
        val parentDir = item.path.trimEnd('/').let { p ->
            val idx = p.lastIndexOf('/')
            when {
                idx < 0 -> ""
                idx == 0 -> "/"
                else -> p.substring(0, idx)
            }
        }
        val destPath = c.workspaceManager.joinEnvPath(item.envType, parentDir, clean)
        val proj = currentSession.value?.workspacePath ?: "default"
        viewModelScope.launch {
            c.workspaceManager.moveOrRenameFile(item.envType, item.path, destPath, proj, sshServer = item.sshServerId).fold(
                onSuccess = {
                    c.editorTabs.value = c.editorTabs.value.map { tab ->
                        if (tab.env == item.envType && tab.sshServerId == item.sshServerId) {
                            when {
                                tab.path == item.path -> tab.copy(path = destPath, title = clean)
                                item.isDirectory && tab.path.startsWith(item.path.trimEnd('/') + "/") -> {
                                    val suffix = tab.path.removePrefix(item.path.trimEnd('/'))
                                    tab.copy(path = destPath.trimEnd('/') + suffix)
                                }
                                else -> tab
                            }
                        } else tab
                    }
                    _toastMessage.value = str(R.string.files_renamed_fmt, clean)
                    refreshExplorer()
                    if (_splitExplorerEnabled.value) {
                        refreshSecondExplorer()
                    }
                },
                onFailure = { _toastMessage.value = str(R.string.toast_generic_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun deleteExplorerItem(item: WorkspaceFileItem) {
        val proj = currentSession.value?.workspacePath ?: "default"
        viewModelScope.launch {
            c.workspaceManager.deleteFile(item.envType, item.path, proj, sshServer = item.sshServerId, userConfirmed = true).fold(
                onSuccess = {
                    if (_fileClipboard.value?.item?.let {
                            it.envType == item.envType && it.path == item.path && it.sshServerId == item.sshServerId
                        } == true
                    ) {
                        _fileClipboard.value = null
                    }
                    val deletedPrefix = item.path.trimEnd('/') + "/"
                    val staleTabIds = c.editorTabs.value.filter { tab ->
                        tab.env == item.envType && tab.sshServerId == item.sshServerId &&
                            (tab.path == item.path || (item.isDirectory && tab.path.startsWith(deletedPrefix)))
                    }.map { it.id }
                    staleTabIds.forEach { closeEditorTab(it) }
                    _toastMessage.value = str(R.string.files_deleted_fmt, item.name)
                    refreshExplorer()
                    if (_splitExplorerEnabled.value) {
                        refreshSecondExplorer()
                    }
                },
                onFailure = { _toastMessage.value = str(R.string.toast_delete_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun copyOrCutToClipboard(item: WorkspaceFileItem, isCut: Boolean) {
        _fileClipboard.value = FileClipboardEntry(item = item, isCut = isCut)
    }

    fun clearFileClipboard() {
        _fileClipboard.value = null
    }

    fun pasteClipboardToExplorer(toSecondPane: Boolean = false) {
        val entry = _fileClipboard.value ?: return
        val targetEnv = if (toSecondPane) _secondExplorerEnv.value else _explorerEnv.value
        val targetDir = if (toSecondPane) _secondExplorerPath.value else _explorerPath.value
        val targetSsh = if (toSecondPane) activeSecondExplorerSshId() else activeExplorerSshId()
        transferExplorerItem(
            item = entry.item,
            targetEnv = targetEnv,
            targetSshServerId = targetSsh,
            targetDirPath = targetDir,
            move = entry.isCut
        )
    }

    fun transferBetweenExplorerPanes(
        item: WorkspaceFileItem,
        toSecondPane: Boolean,
        move: Boolean
    ) {
        val targetEnv = if (toSecondPane) _secondExplorerEnv.value else _explorerEnv.value
        val targetDir = if (toSecondPane) _secondExplorerPath.value else _explorerPath.value
        val targetSsh = if (toSecondPane) activeSecondExplorerSshId() else activeExplorerSshId()
        transferExplorerItem(
            item = item,
            targetEnv = targetEnv,
            targetSshServerId = targetSsh,
            targetDirPath = targetDir,
            move = move
        )
    }

    fun transferExplorerItem(
        item: WorkspaceFileItem,
        targetEnv: WorkspaceEnvType,
        targetSshServerId: String? = null,
        targetDirPath: String = "",
        move: Boolean = false
    ) {
        val proj = currentSession.value?.workspacePath ?: "default"
        val destPath = c.workspaceManager.joinEnvPath(targetEnv, targetDirPath, item.name)
        viewModelScope.launch {
            c.workspaceManager.transferFile(
                sourceEnv = item.envType,
                sourcePath = item.path,
                targetEnv = targetEnv,
                targetPath = destPath,
                internalProject = proj,
                sourceSshServer = item.sshServerId,
                targetSshServer = targetSshServerId,
                move = move,
                userConfirmed = true
            ).fold(
                onSuccess = {
                    if (move && _fileClipboard.value?.item?.let {
                            it.envType == item.envType && it.path == item.path && it.sshServerId == item.sshServerId
                        } == true
                    ) {
                        _fileClipboard.value = null
                    }
                    if (move) {
                        val movedPrefix = item.path.trimEnd('/') + "/"
                        c.editorTabs.value = c.editorTabs.value.map { tab ->
                            if (tab.env == item.envType && tab.sshServerId == item.sshServerId) {
                                when {
                                    tab.path == item.path -> tab.copy(
                                        env = targetEnv,
                                        path = destPath,
                                        sshServerId = targetSshServerId
                                    )
                                    item.isDirectory && tab.path.startsWith(movedPrefix) -> {
                                        val suffix = tab.path.removePrefix(item.path.trimEnd('/'))
                                        tab.copy(
                                            env = targetEnv,
                                            path = destPath.trimEnd('/') + suffix,
                                            sshServerId = targetSshServerId
                                        )
                                    }
                                    else -> tab
                                }
                            } else tab
                        }
                    }
                    _toastMessage.value = str(R.string.files_transfer_done_fmt, item.name)
                    refreshExplorer()
                    if (_splitExplorerEnabled.value) {
                        refreshSecondExplorer()
                    }
                },
                onFailure = { _toastMessage.value = str(R.string.toast_transfer_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun openFileInEditor(item: WorkspaceFileItem, inSecondPane: Boolean = false) {
        if (item.isDirectory) {
            if (inSecondPane) navigateSecondExplorer(item.path) else navigateExplorer(item.path)
            return
        }
        val existing = c.editorTabs.value.firstOrNull {
            it.path == item.path && it.env == item.envType && it.sshServerId == item.sshServerId
        }
        if (existing != null) {
            c.activeEditorTabId.value = existing.id
            return
        }
        try { c.editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.EDITOR_TABS, c.editorTabs.value.size) }
        catch (_: com.forgemind.app.license.EditionLimitException) { return }
        val proj = currentSession.value?.workspacePath ?: "default"
        val appCtx = getApplication<ForgeMindApp>()
        val cacheKey = "${item.envType.id}:${item.sshServerId.orEmpty()}:${item.path}:${item.lastModified}:${item.sizeBytes}"
        val maxPreviewReadBytes = 32 * 1024 * 1024
        val maxTextEditorBytes = 8 * 1024 * 1024
        viewModelScope.launch {
            if (item.sizeBytes > maxPreviewReadBytes.toLong()) {
                val directLocalPath = when (item.envType) {
                    WorkspaceEnvType.INTERNAL -> runCatching {
                        java.io.File(c.workspaceManager.getInternalProjectDir(proj), item.path).canonicalPath
                    }.getOrNull()
                    WorkspaceEnvType.DEVICE_STORAGE -> runCatching {
                        java.io.File(c.workspaceManager.getDeviceStorageRoot(), item.path.trimStart('/')).canonicalPath
                    }.getOrNull()
                    else -> null
                }
                val tab = OpenEditorTab(
                    id = UUID.randomUUID().toString(),
                    title = item.name,
                    path = item.path,
                    env = item.envType,
                    sshServerId = item.sshServerId,
                    kind = EditorTabKind.BINARY,
                    localCachePath = directLocalPath,
                    sizeBytes = item.sizeBytes,
                    mimeType = WorkspaceManager.guessMimeType(item.name)
                )
                val added = try { c.addOrGetEditorTab(tab) }
                catch (_: com.forgemind.app.license.EditionLimitException) { return@launch }
                c.activeEditorTabId.value = added.id
                return@launch
            }
            c.workspaceManager.readRawBytes(
                item.envType,
                item.path,
                proj,
                sshServer = item.sshServerId,
                maxBytes = maxPreviewReadBytes
            ).fold(
                onSuccess = { bytes ->
                    var tooLargeForText = false
                    val tab = withContext(Dispatchers.IO) {
                        val mime = WorkspaceManager.guessMimeType(item.name)
                        val needsCachedPreview = InAppDocumentParser.isImageExtension(item.name) ||
                            InAppDocumentParser.isPdfExtension(item.name) ||
                            InAppDocumentParser.isOfficeDocumentExtension(item.name) ||
                            InAppDocumentParser.isArchiveExtension(item.name) ||
                            WorkspaceManager.looksBinaryBytes(bytes) ||
                            bytes.size > maxTextEditorBytes
                        val cachedFile = if (needsCachedPreview) {
                            InAppDocumentParser.cacheBytesForPreview(
                                cacheDir = appCtx.cacheDir,
                                uniqueKey = cacheKey,
                                fileName = item.name,
                                bytes = bytes
                            )
                        } else null
                        when {
                            InAppDocumentParser.isImageExtension(item.name) -> {
                                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeFile(cachedFile!!.absolutePath, opts)
                                val dims = if (opts.outWidth > 0 && opts.outHeight > 0) {
                                    "${opts.outWidth}x${opts.outHeight}"
                                } else null
                                OpenEditorTab(
                                    id = UUID.randomUUID().toString(),
                                    title = item.name,
                                    path = item.path,
                                    env = item.envType,
                                    sshServerId = item.sshServerId,
                                    kind = EditorTabKind.IMAGE,
                                    localCachePath = cachedFile.absolutePath,
                                    sizeBytes = bytes.size.toLong(),
                                    mimeType = mime,
                                    subtitle = dims
                                )
                            }
                            InAppDocumentParser.isPdfExtension(item.name) -> {
                                val parsed = InAppDocumentParser.parsePdf(bytes)
                                OpenEditorTab(
                                    id = UUID.randomUUID().toString(),
                                    title = item.name,
                                    path = item.path,
                                    env = item.envType,
                                    content = parsed.text,
                                    sshServerId = item.sshServerId,
                                    kind = EditorTabKind.PDF,
                                    localCachePath = cachedFile!!.absolutePath,
                                    sizeBytes = bytes.size.toLong(),
                                    mimeType = "application/pdf",
                                    subtitle = if (parsed.pageCount > 0) str(R.string.viewer_pages_count_fmt, parsed.pageCount) else null
                                )
                            }
                            InAppDocumentParser.isOfficeDocumentExtension(item.name) -> {
                                val parsed = InAppDocumentParser.parseOfficeOrStructuredDocument(item.name, bytes)
                                OpenEditorTab(
                                    id = UUID.randomUUID().toString(),
                                    title = item.name,
                                    path = item.path,
                                    env = item.envType,
                                    content = parsed.text,
                                    sshServerId = item.sshServerId,
                                    kind = EditorTabKind.DOCUMENT,
                                    localCachePath = cachedFile!!.absolutePath,
                                    sizeBytes = bytes.size.toLong(),
                                    mimeType = mime,
                                    subtitle = InAppDocumentParser.extensionOf(item.name).uppercase()
                                )
                            }
                            InAppDocumentParser.isArchiveExtension(item.name) -> {
                                val parsed = InAppDocumentParser.listArchiveEntries(bytes)
                                OpenEditorTab(
                                    id = UUID.randomUUID().toString(),
                                    title = item.name,
                                    path = item.path,
                                    env = item.envType,
                                    content = parsed.text,
                                    sshServerId = item.sshServerId,
                                    kind = EditorTabKind.ARCHIVE,
                                    localCachePath = cachedFile!!.absolutePath,
                                    sizeBytes = bytes.size.toLong(),
                                    mimeType = mime,
                                    subtitle = str(R.string.viewer_archive_entries_fmt, parsed.entryCount)
                                )
                            }
                            WorkspaceManager.looksBinaryBytes(bytes) -> {
                                OpenEditorTab(
                                    id = UUID.randomUUID().toString(),
                                    title = item.name,
                                    path = item.path,
                                    env = item.envType,
                                    sshServerId = item.sshServerId,
                                    kind = EditorTabKind.BINARY,
                                    localCachePath = cachedFile!!.absolutePath,
                                    sizeBytes = bytes.size.toLong(),
                                    mimeType = mime
                                )
                            }
                            bytes.size > maxTextEditorBytes -> {
                                tooLargeForText = true
                                OpenEditorTab(
                                    id = UUID.randomUUID().toString(),
                                    title = item.name,
                                    path = item.path,
                                    env = item.envType,
                                    sshServerId = item.sshServerId,
                                    kind = EditorTabKind.BINARY,
                                    localCachePath = cachedFile!!.absolutePath,
                                    sizeBytes = bytes.size.toLong(),
                                    mimeType = mime
                                )
                            }
                            InAppDocumentParser.isMarkdownExtension(item.name) -> {
                                OpenEditorTab(
                                    id = UUID.randomUUID().toString(),
                                    title = item.name,
                                    path = item.path,
                                    env = item.envType,
                                    content = bytes.toString(Charsets.UTF_8),
                                    sshServerId = item.sshServerId,
                                    kind = EditorTabKind.MARKDOWN,
                                    localCachePath = null,
                                    sizeBytes = bytes.size.toLong(),
                                    mimeType = "text/markdown"
                                )
                            }
                            else -> {
                                OpenEditorTab(
                                    id = UUID.randomUUID().toString(),
                                    title = item.name,
                                    path = item.path,
                                    env = item.envType,
                                    content = bytes.toString(Charsets.UTF_8),
                                    sshServerId = item.sshServerId,
                                    kind = EditorTabKind.TEXT_CODE,
                                    localCachePath = null,
                                    sizeBytes = bytes.size.toLong(),
                                    mimeType = mime,
                                    diskSha256 = c.workspaceManager.sha256Hex(bytes)
                                )
                            }
                        }
                    }
                    val added = try { c.addOrGetEditorTab(tab) }
                    catch (_: com.forgemind.app.license.EditionLimitException) { return@fold }
                    c.activeEditorTabId.value = added.id
                    if (tooLargeForText) {
                        _toastMessage.value = str(
                            R.string.files_file_too_large_editor_fmt,
                            formatByteCount(bytes.size.toLong()),
                            formatByteCount(maxTextEditorBytes.toLong())
                        )
                    }
                },
                onFailure = { _toastMessage.value = str(R.string.toast_open_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun selectEditorTab(id: String?) {
        c.activeEditorTabId.value = id?.ifBlank { null }
    }

    fun closeEditorTab(id: String) {
        val currentTabs = c.editorTabs.value
        val closed = currentTabs.firstOrNull { it.id == id }
        val rest = currentTabs.filterNot { it.id == id }
        c.editorTabs.value = rest
        if (c.activeEditorTabId.value == id) {
            c.activeEditorTabId.value = rest.lastOrNull()?.id
        }
        val cachePath = closed?.localCachePath
        if (!cachePath.isNullOrBlank() && rest.none { it.localCachePath == cachePath }) {
            val previewRoot = java.io.File(getApplication<ForgeMindApp>().cacheDir, "previews").canonicalPath
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val f = java.io.File(cachePath)
                    if (f.canonicalPath.startsWith(previewRoot + java.io.File.separator)) {
                        f.delete()
                    }
                }
            }
        }
    }

    fun updateEditorContent(tabId: String, newText: String) {
        c.editorTabs.value = c.editorTabs.value.map { t ->
            if (t.id == tabId && t.content != newText) {
                t.copy(content = newText, isDirty = true, bufferRevision = t.bufferRevision + 1L)
            } else t
        }
    }

    fun reloadEditorTabFromDisk(tabId: String) {
        val tab = c.editorTabs.value.firstOrNull { it.id == tabId } ?: return
        val proj = currentSession.value?.workspacePath ?: "default"
        viewModelScope.launch {
            c.workspaceManager.readRawBytes(tab.env, tab.path, proj, tab.sshServerId).fold(
                onSuccess = { bytes ->
                    val freshText = bytes.toString(Charsets.UTF_8)
                    val freshSha = c.workspaceManager.sha256Hex(bytes)
                    synchronized(c.editorTabs) {
                        val res = com.forgemind.app.agent.EditorTabSyncPolicy.syncFromDisk(
                            tabs = c.editorTabs.value,
                            env = tab.env,
                            path = tab.path,
                            diskContent = freshText,
                            diskSha256 = freshSha,
                            sshServerId = tab.sshServerId,
                            deleted = false,
                            forceReload = true
                        )
                        c.editorTabs.value = res.tabs
                    }
                },
                onFailure = { _toastMessage.value = str(R.string.toast_open_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun saveActiveEditorTab(tabId: String? = null, onSaved: (() -> Unit)? = null) {
        val targetId = tabId ?: c.activeEditorTabId.value
        val tab = c.editorTabs.value.firstOrNull { it.id == targetId } ?: return
        val savedContent = tab.content
        val proj = currentSession.value?.workspacePath ?: "default"
        viewModelScope.launch {
            c.workspaceManager.writeFile(
                tab.env,
                tab.path,
                savedContent,
                saveSnapshot = false,
                internalProject = proj,
                sshServer = tab.sshServerId
            ).fold(
                onSuccess = {
                    val savedSha = c.workspaceManager.sha256Hex(savedContent.toByteArray(Charsets.UTF_8))
                    c.editorTabs.value = c.editorTabs.value.map {
                        if (it.id == tab.id && it.content == savedContent) {
                            it.copy(
                                isDirty = false,
                                externalChanged = false,
                                diskSha256 = savedSha,
                                diskRevision = it.diskRevision + 1L
                            )
                        } else it
                    }
                    _toastMessage.value = str(R.string.toast_saved_name_fmt, tab.title)
                    refreshExplorer()
                    if (_splitExplorerEnabled.value) {
                        refreshSecondExplorer()
                    }
                    onSaved?.invoke()
                },
                onFailure = { _toastMessage.value = str(R.string.toast_save_err_fmt, it.message.orEmpty()) }
            )
        }
    }

    fun attachTabToChat(tab: OpenEditorTab) {
        val item = WorkspaceFileItem(
            name = tab.title,
            path = tab.path,
            isDirectory = false,
            sizeBytes = tab.sizeBytes,
            envType = tab.env,
            sshServerId = tab.sshServerId
        )
        addOutgoingAttachmentFromWorkspace(item)
    }

    // ---- Terminal ----
    fun setTerminalViewMode(mode: TerminalViewMode) = c.terminalManager.setViewMode(mode)
    fun restartAiShell() { viewModelScope.launch { c.terminalManager.restartAiShell() } }
    fun clearAiTerminalLog() = c.terminalManager.clearAiTerminalLog()
    fun restoreAiTerminalLog() = c.terminalManager.restoreAiTerminalLog()
    fun openLocalShellTab() {
        val proj = currentSession.value?.workspacePath ?: "default"
        val dir = c.workspaceManager.getInternalProjectDir(proj)
        try { c.terminalManager.openLocalShell(dir) }
        catch (_: com.forgemind.app.license.EditionLimitException) { }
    }

    fun openSshTerminalTab(profile: SshProfileEntity? = null) {
        val prof = profile ?: c.termuxBridge.activeProfile
        try { c.terminalManager.openSshTerminal(prof, prof.name) }
        catch (_: com.forgemind.app.license.EditionLimitException) { }
    }

    private val _terminalBusy = MutableStateFlow(false)
    val terminalBusy: StateFlow<Boolean> = _terminalBusy
    private fun terminalAction(action: suspend () -> Unit) {
        if (_terminalBusy.value) return
        _terminalBusy.value = true
        viewModelScope.launch {
            try { action() }
            catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (error: Exception) { showToast(error.message ?: "Terminal action failed") }
            finally { _terminalBusy.value = false }
        }
    }
    fun openTermuxTerminalTab(newSession: Boolean = false) = terminalAction {
        c.terminalManager.openManagedTermux(newSession)
    }
    private var managedTerminalsRestored = false
    fun restoreTermuxTerminalsOnce() {
        if (managedTerminalsRestored) return
        managedTerminalsRestored = true
        viewModelScope.launch {
            val available = runCatching { c.termuxBridge.remote.available(forCommands = true) }.getOrDefault(false)
            if (!available) return@launch
            terminalAction {
                c.terminalManager.openManagedTermux(newSession = false)
            }
        }
    }
    fun openAgentTerminalTab() = terminalAction {
        if (c.termuxBridge.hasUnifiedTermux()) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            check(com.forgemind.app.bridge.SharedTermuxRuntime.ensureSession(c.termuxBridge.appContext))
        }
        c.terminalManager.openTermuxShell()
    }
    fun restartTerminalSession(id: String) = terminalAction { c.terminalManager.restartManagedTermux(id) }
    fun keepTerminalSession(id: String, keep: Boolean) = terminalAction { c.terminalManager.setSessionKeep(id, keep) }
    fun openSessionInTermux() = terminalAction { c.terminalManager.openSessionInTermux() }

    fun selectTermuxShellWindow() = c.terminalManager.selectTermuxShellWindow()
    fun selectTerminalTab(id: String) = c.terminalManager.selectTab(id)
    fun closeTerminalTab(id: String) = terminalAction { c.terminalManager.closeManagedTermux(id) }
    fun sendTerminalCommand(id: String, cmd: String) = c.terminalManager.sendLine(id, cmd)
    fun sendTerminalCtrlC(id: String) = c.terminalManager.sendCtrlC(id)
    fun sendTerminalTab(id: String) = c.terminalManager.sendTab(id)
    fun sendTerminalEsc(id: String) = c.terminalManager.sendEsc(id)
    fun sendTerminalUp(id: String) = c.terminalManager.sendUpArrow(id)
    fun sendTerminalDown(id: String) = c.terminalManager.sendDownArrow(id)
    fun sendTerminalLeft(id: String) = c.terminalManager.sendLeftArrow(id)
    fun sendTerminalRight(id: String) = c.terminalManager.sendRightArrow(id)
    fun clearTerminal(id: String) = c.terminalManager.clearOutput(id)

    // ---- Browser & Local HTTP Preview ----
    fun setAgentBrowserMode(enabled: Boolean) {
        c.browserController.setAgentMode(enabled)
    }

    fun setAgentBrowserTurbo(enabled: Boolean) {
        c.browserController.setTurboMode(enabled)
    }

    fun toggleAgentBrowserTurbo() {
        c.browserController.setTurboMode(!c.browserController.turboModeEnabled.value)
    }

    fun switchAgentBrowserTab(tabId: String) {
        c.browserController.switchAgentTab(tabId)
    }

    fun createNewAgentBrowserTab(): Boolean = try {
        c.browserController.createOrSelectTab(requestedTabId = null, initialUrl = "", makeActive = true)
        true
    } catch (_: com.forgemind.app.license.EditionLimitException) {
        false
    } catch (limit: IllegalStateException) {
        _toastMessage.value = limit.message
        false
    }

    fun closeAgentBrowserTab(tabId: String) {
        c.browserController.closeAgentTab(tabId)
    }

    fun closeOtherAgentBrowserTabs() {
        c.browserController.closeOtherAgentTabs()
    }

    fun closeOtherUserBrowserTabs() {
        c.browserController.closeOtherUserTabs()
    }

    fun openAgentBrowserForHumanAction(tabId: String) {
        c.browserController.switchAgentTab(tabId)
        c.browserController.setAgentMode(true)
        c.browserController.clearHumanActionNeeded(tabId)
        selectSection(AppSection.PREVIEW)
    }

    fun dismissBrowserHumanAction() {
        c.browserController.clearHumanActionNeeded()
    }

    fun openBrowserUrl(url: String, forAgent: Boolean = false) {
        val clean = url.trim()
        if (clean.isBlank()) {
            if (forAgent) c.browserController.resetAgentBrowser()
            else c.browserController.resetUserToHome()
        } else {
            viewModelScope.launch {
                if (forAgent) {
                    c.browserController.navigate(clean, enableAgentMode = false)
                } else {
                    c.browserController.navigateFromUser(clean)
                }
            }
        }
    }

    fun startStaticPreviewServer(openInBrowser: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val proj = currentSession.value?.workspacePath ?: "default"
                val dir = c.workspaceManager.getInternalProjectDir(proj)
                val port = c.localPreviewServer.start(dir)
                c.previewPort.value = port
                if (openInBrowser && port > 0) {
                    val url = "http://127.0.0.1:$port/"
                    if (agentBrowserMode.value) {
                        c.browserController.navigate(url, enableAgentMode = false)
                    } else {
                        c.browserController.navigateFromUser(url)
                    }
                }
            }.onFailure { err ->
                _toastMessage.value = str(R.string.toast_generic_err_fmt, err.message.orEmpty())
            }
        }
    }

    fun stopStaticPreviewServer() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { c.localPreviewServer.stop() }
            c.previewPort.value = 0
            _toastMessage.value = str(R.string.browser_local_server_stopped)
        }
    }

    // ---- Settings, Providers, MCP, SSH, Archive ----
    fun setAppLanguage(code: String) {
        LocaleHelper.setSavedLanguageCode(getApplication(), code)
        _appLanguage.value = LocaleHelper.getSavedLanguageCode(getApplication())
    }

    fun setConnectionStripExpanded(expanded: Boolean) {
        viewModelScope.launch {
            c.settingsRepo.setConnectionStripExpanded(expanded)
        }
    }

    fun saveUiThemeSettings(settings: UiThemeSettings) {
        viewModelScope.launch {
            c.settingsRepo.saveUiThemeSettings(settings)
        }
    }

    fun resetUiThemeSettings() {
        viewModelScope.launch {
            c.settingsRepo.resetUiThemeSettings()
        }
    }

    fun probeProvidersHealth(onlyProviderId: String? = null) {
        if (onlyProviderId == null) {
            fullProviderProbeJob?.cancel()
        } else {
            singleProviderProbeJobs[onlyProviderId]?.cancel()
        }
        val job = viewModelScope.launch {
            val configs = c.settingsRepo.providerConfigs.value
            val hidden = c.settingsRepo.hiddenBuiltInProviders.value
            val activeId = c.settingsRepo.activeProviderId.value
            val visible = SettingsRepository.orderedProviderConfigs(configs, hidden)
            val targets = if (onlyProviderId != null) {
                listOfNotNull(
                    visible.firstOrNull { it.providerId == onlyProviderId }
                        ?: configs[onlyProviderId]
                )
            } else {
                visible.filter { it.shouldShowStatusDot(activeId) }
            }
            if (onlyProviderId == null) {
                val dotIds = targets.map { it.providerId }.toSet()
                val cleaned = _providerHealth.value.filterKeys { it in dotIds }.toMutableMap()
                targets.forEach { cleaned[it.providerId] = null }
                _providerHealth.value = cleaned
            } else if (targets.isNotEmpty()) {
                val next = _providerHealth.value.toMutableMap()
                targets.forEach { next[it.providerId] = null }
                _providerHealth.value = next
            }
            if (targets.isEmpty()) return@launch
            val probed = coroutineScope {
                targets.map { cfg ->
                    async { cfg.providerId to c.modelScanner.probeReachability(cfg) }
                }.awaitAll()
            }
            _providerHealth.value = _providerHealth.value + probed
        }
        if (onlyProviderId == null) {
            fullProviderProbeJob = job
        } else {
            singleProviderProbeJobs[onlyProviderId] = job
        }
    }

    fun saveProviderConfig(config: ProviderConfig, makeActive: Boolean = false) {
        viewModelScope.launch {
            val prevCfg = c.settingsRepo.getProviderConfig(config.providerId)
            val invalidPrices = config.modelPrices.size > 500 ||
                config.modelPrices.keys.any { it.isBlank() || it.length > 512 } ||
                runCatching { config.modelPrices.values.forEach { it.validate() } }.isFailure
            if (invalidPrices) {
                _toastMessage.value = str(R.string.usage_invalid_price)
                return@launch
            }
            val endpointChanged = prevCfg.baseUrl != config.baseUrl ||
                prevCfg.modelsEndpointUrl != config.modelsEndpointUrl ||
                prevCfg.effectiveWireProtocol() != config.effectiveWireProtocol() ||
                prevCfg.customHeadersJson != config.customHeadersJson
            val scannedCtx = if (endpointChanged) {
                null
            } else {
                _scannedModels.value[config.providerId]
                    ?.firstOrNull { it.id == config.modelId.trim() }
                    ?.contextLength
            }
            val configToSave = if (config.autoContextWindow && !config.isManualContextForModel(config.modelId)) {
                val modelChanged = config.modelId.trim() != prevCfg.modelId.trim()
                val preferStored = !modelChanged && !endpointChanged &&
                    (config.effectiveCategory() == ProviderCategory.LOCAL_LAN ||
                        config.effectiveCategory() == ProviderCategory.CUSTOM) &&
                    scannedCtx == null
                val resolvedCtx = config.resolveContextWindowForModel(
                    targetModelId = config.modelId,
                    scannedContextLength = scannedCtx,
                    preferStoredCurrent = preferStored
                )
                config.copy(contextWindow = resolvedCtx)
            } else {
                config
            }
            try { c.settingsRepo.saveProviderConfig(configToSave) }
            catch(cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(_: Exception) { _toastMessage.value=str(R.string.proxy_save_failed);return@launch }
            if (endpointChanged) {
                _scannedModels.value = _scannedModels.value - configToSave.providerId
                autoScannedProviderSignatures.remove(configToSave.providerId)
            }
            val shouldSyncCurrentSession = makeActive ||
                c.settingsRepo.activeProviderId.value == configToSave.providerId ||
                currentSession.value?.providerId == configToSave.providerId
            if (makeActive) {
                c.settingsRepo.setActiveProvider(configToSave.providerId)
            }
            if (shouldSyncCurrentSession) {
                val sid = _currentSessionId.value
                val s = sid?.let { c.db.sessionDao().getById(it) }
                if (s != null && (makeActive || s.providerId == configToSave.providerId)) {
                    c.db.sessionDao().upsert(
                        s.copy(
                            providerId = configToSave.providerId,
                            modelId = configToSave.modelId.ifBlank { s.modelId }
                        )
                    )
                }
            }
            _toastMessage.value = str(
                R.string.toast_provider_saved_fmt,
                configToSave.resolvedDisplayName(localizedAppContext)
            )
            probeProvidersHealth(configToSave.providerId)
            if (configToSave.autoContextWindow && !configToSave.isManualContextForModel(configToSave.modelId)) {
                ensureModelContextResolved(configToSave.providerId, configToSave.modelId, allowCatalogScan = true)
            }
        }
    }

    fun removeProvider(providerId: String) {
        viewModelScope.launch {
            val removed = c.settingsRepo.removeProvider(providerId)
            if (!removed) return@launch
            val sid = _currentSessionId.value
            val s = sid?.let { c.db.sessionDao().getById(it) }
            if (s != null && s.providerId.equals(providerId, ignoreCase = true)) {
                val fallbackCfg = c.settingsRepo.getActiveProviderConfig()
                c.db.sessionDao().upsert(
                    s.copy(providerId = fallbackCfg.providerId, modelId = fallbackCfg.modelId)
                )
            }
            _scannedModels.value = _scannedModels.value - providerId
            _providerHealth.value = _providerHealth.value - providerId
            _toastMessage.value = str(R.string.prov_deleted_toast)
            probeProvidersHealth()
        }
    }

    fun deleteCustomProvider(providerId: String) {
        removeProvider(providerId)
    }

    fun resetBuiltInProviders(clearApiKeys: Boolean = false) {
        viewModelScope.launch {
            c.settingsRepo.resetBuiltInProviders(clearApiKeys)
            _scannedModels.value = emptyMap()
            _toastMessage.value = str(R.string.prov_reset_done_toast)
            probeProvidersHealth()
        }
    }

    fun testProviderConnection(config: ProviderConfig, onResult: (ConnectionTestResult) -> Unit) {
        viewModelScope.launch {
            _providerHealth.value = _providerHealth.value + (config.providerId to null)
            val res = c.llmRouter.testConnection(config)
            _providerHealth.value = _providerHealth.value + (config.providerId to res.success)
            onResult(res)
        }
    }

    fun scanLanAiServers(customHost: String = "", onResult: (List<DiscoveredLanAiServer>) -> Unit) {
        viewModelScope.launch {
            val found = c.lanAiScanner.scanNetwork(customHost)
            onResult(found)
        }
    }

    fun probeSpecificLanHost(customHost: String, onResult: (List<DiscoveredLanAiServer>) -> Unit) {
        viewModelScope.launch {
            val found = c.lanAiScanner.probeSpecificHost(customHost)
            onResult(found)
        }
    }

    fun connectDirectLanInput(rawInput: String, onResult: (ProviderConfig?) -> Unit = {}) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            onResult(null)
            return
        }
        viewModelScope.launch {
            val probed = c.lanAiScanner.probeSpecificHost(trimmed)
            val server = probed.firstOrNull() ?: LanAiScanner.buildDirectEndpointServer(trimmed)
            if (server == null) {
                onResult(null)
                return@launch
            }
            val cfg = connectDiscoveredLanServer(server, server.models.firstOrNull())
            onResult(cfg)
        }
    }

    fun connectDiscoveredLanServer(
        server: DiscoveredLanAiServer,
        selectedModel: String? = null
    ): ProviderConfig {
        val chosenModel = selectedModel?.trim()?.takeIf { it.isNotEmpty() }
            ?: server.models.firstOrNull()
            ?: server.suggestedProviderType.defaultModel
        val existingBuiltIn = c.settingsRepo.getProviderConfig(server.suggestedProviderType.id)
        val targetId = if (server.host == "127.0.0.1" && server.suggestedProviderType == ProviderType.OLLAMA) {
            ProviderType.OLLAMA.id
        } else if (!existingBuiltIn.isReadyForUse() &&
            existingBuiltIn.baseUrl == server.suggestedProviderType.defaultBaseUrl
        ) {
            server.suggestedProviderType.id
        } else {
            val slug = "${server.host.replace('.', '_').replace(':', '_')}_${server.port}"
            "lan_${server.suggestedProviderType.id}_$slug"
        }
        val isBuiltInTarget = ProviderType.findById(targetId) != null
        val prev = c.settingsRepo.getProviderConfig(targetId)
        val mergedSaved = (listOf(chosenModel) + server.models + prev.savedModels)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(24)
        val baseCfg = prev.copy(
            providerId = targetId,
            baseUrl = server.baseUrl,
            modelId = chosenModel,
            customDisplayName = if (isBuiltInTarget) prev.customDisplayName else server.engineLabel,
            isUserCreated = !isBuiltInTarget,
            categoryOverride = ProviderCategory.LOCAL_LAN,
            wireProtocolOverride = server.wireProtocol,
            authMode = if (prev.parsedKeys().isEmpty()) ProviderAuthMode.NONE else prev.authMode,
            savedModels = mergedSaved
        )
        val detectedCtx = server.modelContextLengths[chosenModel]
        val resolvedCtx = baseCfg.resolveContextWindowForModel(chosenModel, detectedCtx)
        val cfg = baseCfg.copy(contextWindow = resolvedCtx)
        if (server.models.isNotEmpty()) {
            _scannedModels.value = _scannedModels.value + (
                targetId to ModelScanner.deduplicateModels(
                    server.models.map { m ->
                        ModelInfo(
                            id = m,
                            name = m,
                            contextLength = server.modelContextLengths[m]
                        )
                    }
                )
            )
        }
        saveProviderConfig(cfg, makeActive = true)
        return cfg
    }

    fun scanModelsForProvider(
        config: ProviderConfig,
        persistContextUpdate: Boolean = true,
        onStatus: ((message: String, isError: Boolean) -> Unit)? = null,
        onDone: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            c.modelScanner.scanModels(config).fold(
                onSuccess = { rawList ->
                    val list = ModelScanner.deduplicateModels(rawList)
                    c.agentEngine.rememberModelCapabilities(config, list)
                    _scannedModels.value = _scannedModels.value + (config.providerId to list)
                    if (persistContextUpdate) {
                        val latest = c.settingsRepo.getProviderConfig(config.providerId)
                        val autoSelectedModel = if ((latest.modelId.isBlank() || latest.modelId == "default") && list.isNotEmpty()) {
                            list.first().id
                        } else {
                            latest.modelId
                        }
                        val activeModelInfo = list.firstOrNull { it.id == autoSelectedModel }
                        var updated = latest
                        if (autoSelectedModel != latest.modelId && autoSelectedModel.isNotBlank()) {
                            updated = updated.copy(
                                modelId = autoSelectedModel,
                                savedModels = (listOf(autoSelectedModel) + updated.savedModels).distinct()
                            )
                        }
                        if (updated.autoContextWindow && !updated.isManualContextForModel(autoSelectedModel)) {
                            val preferStored = updated.effectiveCategory() == ProviderCategory.LOCAL_LAN &&
                                activeModelInfo?.contextLength == null
                            val resolvedCtx = updated.resolveContextWindowForModel(
                                targetModelId = autoSelectedModel,
                                scannedContextLength = activeModelInfo?.contextLength,
                                preferStoredCurrent = preferStored
                            )
                            if (resolvedCtx >= 1_024 && updated.contextWindow != resolvedCtx) {
                                updated = updated.copy(contextWindow = resolvedCtx)
                            }
                        }
                        if (updated != latest) {
                            c.settingsRepo.saveProviderConfig(updated)
                        }
                    }
                    val msg = str(R.string.scan_models_found_fmt, list.size)
                    onStatus?.invoke(msg, false)
                    onDone(msg)
                },
                onFailure = {
                    val msg = str(R.string.scan_err_fmt, it.message.orEmpty())
                    onStatus?.invoke(msg, true)
                    onDone(msg)
                }
            )
        }
    }

    fun speechConnectionCredentials(id: String) = c.settingsRepo.speechCredentials(id)
    fun saveSpeechConnection(connection: com.forgemind.app.data.model.SpeechConnection,
        credentials: com.forgemind.app.data.model.SpeechConnectionCredentials, select: Boolean,
        before:com.forgemind.app.data.model.SpeechConnection?=null,
        beforeCredentials:com.forgemind.app.data.model.SpeechConnectionCredentials?=null,done: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            try { c.settingsRepo.saveSpeechConnection(connection,credentials,select,before,beforeCredentials); done(true); _toastMessage.value=str(R.string.toast_voice_saved) }
            catch(ce:CancellationException){throw ce}
            catch(error:Exception){done(false);_toastMessage.value=str(if(error.message=="voice_connection_changed") R.string.speech_connection_conflict else R.string.voice_settings_save_failed)}
        }
    }
    fun selectSpeechConnection(id: String) { viewModelScope.launch { try { c.settingsRepo.selectSpeechConnection(id) }
        catch(ce:CancellationException){throw ce} catch(_:Exception){_toastMessage.value=str(R.string.voice_settings_save_failed)} } }
    fun selectSpeechBuiltin(kind: com.forgemind.app.data.model.SpeechConnectionKind, builtin: String) { viewModelScope.launch {
        try { c.settingsRepo.selectSpeechBuiltin(kind,builtin) } catch(ce:CancellationException){throw ce}
        catch(_:Exception){_toastMessage.value=str(R.string.voice_settings_save_failed)} } }
    fun deleteSpeechConnection(id: String) { viewModelScope.launch { try { c.settingsRepo.deleteSpeechConnection(id) }
        catch(ce:CancellationException){throw ce} catch(_:Exception){_toastMessage.value=str(R.string.voice_settings_save_failed)} } }

    fun saveVoicePreferences(before:VoiceSettings,draft:VoiceSettings) {
        viewModelScope.launch {
            try { c.settingsRepo.saveVoicePreferences(before,draft);_toastMessage.value=str(R.string.toast_voice_saved) }
            catch(cancelled:CancellationException) {throw cancelled}
            catch(_:Exception) {_toastMessage.value=str(R.string.voice_settings_save_failed)}
        }
    }
    fun saveVoiceSettings(settings: VoiceSettings) {
        viewModelScope.launch {
            try {
                c.settingsRepo.saveVoiceSettings(settings)
                _toastMessage.value = str(R.string.toast_voice_saved)
            } catch (ce: CancellationException) { throw ce }
            catch (_: Exception) { _toastMessage.value = str(R.string.voice_settings_save_failed) }
        }
    }

    val realtimeCredentialRevision get() = c.settingsRepo.realtimeCredentialRevision
    fun realtimeOwnKey(provider: RealtimeVoiceProvider) = c.settingsRepo.realtimeOwnKey(provider)
    fun realtimeConfig(settings: VoiceSettings, independentKey: String? = null) = c.settingsRepo.resolveRealtimeConfig(settings, independentKey)
    fun saveRealtimeVoiceSettings(settings: VoiceSettings, independentKeys: Map<RealtimeVoiceProvider, String> = emptyMap()) {
        viewModelScope.launch {
            try {
                c.settingsRepo.saveRealtimeVoiceSettings(settings, independentKeys)
                _toastMessage.value = str(R.string.toast_voice_saved)
            } catch (ce: CancellationException) { throw ce }
            catch (_: Exception) { _toastMessage.value = str(R.string.voice_settings_save_failed) }
        }
    }
    private val _realtimeVoiceCatalog = MutableStateFlow(RealtimeCatalogState())
    val realtimeVoiceCatalog: kotlinx.coroutines.flow.StateFlow<RealtimeCatalogState> = _realtimeVoiceCatalog
    private var realtimeVoiceCatalogJob: Job? = null
    fun loadRealtimeVoiceCatalog(settings: VoiceSettings, force: Boolean = false, independentKey: String? = null) {
        val profile = settings.realtimeProfile()
        val config = c.settingsRepo.resolveRealtimeConfig(settings, independentKey)
        val target = RealtimeVoiceCatalog.target(profile, config)
        if (!force && _realtimeVoiceCatalog.value.target == target) return
        realtimeVoiceCatalogJob?.cancel()
        val fallback = RealtimeVoiceCatalog.initialVoices(profile)
        _realtimeVoiceCatalog.value = RealtimeCatalogState(target, loading = config != null,
            voices = fallback, models = VoiceCatalogList(issue = if (config == null) "connection_missing" else null))
        if (config == null) return
        realtimeVoiceCatalogJob = viewModelScope.launch {
            val result = try { RealtimeVoiceCatalog().load(profile, config) }
            catch (ce: CancellationException) { throw ce }
            catch (_: Exception) { VoiceCatalogList(issue = "unavailable") to fallback.copy(issue = "unavailable") }
            ensureActive()
            if (_realtimeVoiceCatalog.value.target == target)
                _realtimeVoiceCatalog.value = RealtimeCatalogState(target, models = result.first, voices = result.second)
        }
    }
    val realtimeConnectionTest = MutableStateFlow<String?>(null)
    private var realtimeConnectionTestJob: kotlinx.coroutines.Job? = null
    fun clearRealtimeVoiceTest() { realtimeConnectionTestJob?.cancel(); realtimeConnectionTest.value = null }
    fun testRealtimeVoice(settings: VoiceSettings, independentKey: String? = null) {
        realtimeConnectionTestJob?.cancel()
        realtimeConnectionTest.value = "…"
        realtimeConnectionTestJob = viewModelScope.launch {
            realtimeConnectionTest.value = try {
                val model = c.realtimeVoice.checkConnection(settings, independentKey)
                str(R.string.voice_realtime_connected_fmt, model)
            } catch (ce: CancellationException) { throw ce }
            catch (_: Exception) { str(R.string.voice_realtime_test_failed) }
        }
    }

    fun saveSearchSettings(settings: SearchSettings) {
        viewModelScope.launch {
            c.settingsRepo.saveSearchSettings(settings)
            _toastMessage.value = str(R.string.toast_search_saved)
        }
    }

    fun permissionTools() = c.toolRegistry.permissionToolSpecs()
    val chatPermissionOverrides = c.conversationFeatures.permissionPolicies.policies
    val chatPermissionsLoadFailed get() = c.conversationFeatures.permissionPolicies.loadFailed
    val instructionPresets = c.conversationFeatures.instructionPresets.presets
    val instructionPresetsLoadFailed get() = c.conversationFeatures.instructionPresets.loadFailed

    private fun changeChatPermissions(sessionId: String, change: (AgentSettings) -> AgentSettings?) {
        viewModelScope.launch {
            try {
                agentSettingsWriteMutex.withLock {
                    withContext(Dispatchers.IO) {
                        check(c.db.sessionDao().getById(sessionId) != null) { "Чат уже удалён" }
                        val store = c.conversationFeatures.permissionPolicies
                        val next = change(store.effective(sessionId,c.settingsRepo.agentSettings.value))
                        // Old remembered approvals must not bypass a newly chosen ASK rule.
                        c.conversationFeatures.clearGrants(sessionId)
                        store.set(sessionId,next?.let {com.forgemind.app.data.model.ToolApprovalOverride.from(it)})
                    }
                }
            } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
            catch(failure:Exception) {showToast(failure.message.orEmpty())}
        }
    }
    fun useChatPermissionOverride(sessionId: String, enabled: Boolean) =
        changeChatPermissions(sessionId) {if(enabled) it else null}
    fun applyChatPermissionPreset(sessionId: String, mode: String) = changeChatPermissions(sessionId) {
        com.forgemind.app.agent.ToolPermissionPolicy.preset(it,mode)
    }
    fun applyChatPermissionGroup(sessionId: String, group: com.forgemind.app.agent.ToolPermissionGroup, allowed: Boolean) =
        changeChatPermissions(sessionId) {com.forgemind.app.agent.ToolPermissionPolicy.setGroup(it,group,allowed)}
    fun setChatToolApproval(sessionId: String, name: String, choice: String) = changeChatPermissions(sessionId) { current ->
        val allow=current.allowedTools.filterNot {it.equals(name,true)}
        val ask=current.blockedTools.filterNot {it.equals(name,true)}
        current.copy(allowedTools=if(choice=="ALLOW") allow+name else allow,
            blockedTools=if(choice=="ASK") ask+name else ask)
    }
    suspend fun saveInstructionPreset(id:String?,name:String,text:String) = withContext(Dispatchers.IO) {
        c.conversationFeatures.instructionPresets.save(id,name,text)
    }
    suspend fun deleteInstructionPreset(id:String) = withContext(Dispatchers.IO) {
        c.conversationFeatures.instructionPresets.delete(id)
    }

    /** Per-tool choices replace conflicting entries; category switches apply in DEFAULT mode. */
    private suspend fun persistAgentSettings(next: AgentSettings) {
        val current = c.settingsRepo.agentSettings.value
        val granted = c.conversationFeatures.grants.value.map { it.toolName }.toSet()
        val changed = com.forgemind.app.agent.ToolPermissionPolicy.changedCommands(current,next,granted)
        if (changed.isNotEmpty()) withContext(Dispatchers.IO) { c.conversationFeatures.clearToolGrants(changed) }
        c.settingsRepo.saveAgentSettings(next)
        _toastMessage.value = str(R.string.toast_agent_saved)
    }

    fun setToolApproval(name: String, choice: String) { viewModelScope.launch {
        agentSettingsWriteMutex.withLock {
            withContext(Dispatchers.IO) { c.conversationFeatures.clearToolGrants(setOf(name)) }
            val current = c.settingsRepo.agentSettings.value
            val allow = current.allowedTools.filterNot { it.equals(name,true) }
            val ask = current.blockedTools.filterNot { it.equals(name,true) }
            persistAgentSettings(current.copy(
                allowedTools = if (choice == "ALLOW") allow + name else allow,
                blockedTools = if (choice == "ASK") ask + name else ask))
        }
    } }

    fun applyPermissionPreset(mode: String) { viewModelScope.launch {
        agentSettingsWriteMutex.withLock {
            withContext(Dispatchers.IO) { c.conversationFeatures.clearToolGrants() }
            persistAgentSettings(com.forgemind.app.agent.ToolPermissionPolicy.preset(c.settingsRepo.agentSettings.value,mode))
        }
    } }

    fun applyPermissionGroup(group: com.forgemind.app.agent.ToolPermissionGroup, allowed: Boolean) { viewModelScope.launch {
        agentSettingsWriteMutex.withLock {
            val affected = c.conversationFeatures.grants.value.map { it.toolName }.filterTo(mutableSetOf()) {
                group in com.forgemind.app.agent.ToolPermissionPolicy.groups(it) }
            withContext(Dispatchers.IO) { c.conversationFeatures.clearToolGrants(affected) }
            persistAgentSettings(com.forgemind.app.agent.ToolPermissionPolicy.setGroup(c.settingsRepo.agentSettings.value,group,allowed))
        }
    } }

    fun saveAgentSettings(settings: AgentSettings) {
        val before = c.settingsRepo.agentSettings.value
        viewModelScope.launch { agentSettingsWriteMutex.withLock {
            persistAgentSettings(com.forgemind.app.agent.ToolPermissionPolicy.mergeEdit(before,settings,c.settingsRepo.agentSettings.value))
        } }
    }

    private fun releasePersistedSafUriBestEffort(oldUriString: String?, keepUriString: String? = null) {
        if (oldUriString.isNullOrBlank() || oldUriString == keepUriString) return
        runCatching {
            val oldUri = Uri.parse(oldUriString)
            val resolver = getApplication<ForgeMindApp>().contentResolver
            resolver.releasePersistableUriPermission(
                oldUri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    fun setSafFolderUri(uri: Uri, setAsChatEnv: Boolean = false, readOnly: Boolean = false) {
        val forSecondPane = pendingSafSecondPane && !setAsChatEnv
        pendingSafSecondPane = false
        viewModelScope.launch {
            val uriStr = uri.toString()
            val prevUriStr = c.settingsRepo.safTreeUri.value
            releasePersistedSafUriBestEffort(prevUriStr, keepUriString = uriStr)
            c.workspaceManager.safRootUri = uri
            c.settingsRepo.setSafTreeUri(uriStr)
            if (forSecondPane) {
                _secondExplorerEnv.value = WorkspaceEnvType.SAF
                _secondExplorerPath.value = ""
            } else {
                _explorerEnv.value = WorkspaceEnvType.SAF
                _explorerPath.value = ""
            }
            if (setAsChatEnv) {
                val sid = _currentSessionId.value
                val session = sid?.let { c.db.sessionDao().getById(it) }
                if (session != null) {
                    c.db.sessionDao().upsert(session.copy(workspaceEnv = WorkspaceEnvType.SAF.id))
                }
            }
            refreshExplorer()
            if (_splitExplorerEnabled.value || forSecondPane) {
                refreshSecondExplorer()
            }
            _toastMessage.value = if (readOnly) {
                str(R.string.files_saf_readonly_toast)
            } else {
                str(R.string.toast_saf_connected_fmt, formatSafTreeLabelLocalized(localizedAppContext, uriStr))
            }
        }
    }

    fun clearSafFolderUri() {
        viewModelScope.launch {
            val prevUriStr = c.settingsRepo.safTreeUri.value
            releasePersistedSafUriBestEffort(prevUriStr)
            c.workspaceManager.safRootUri = null
            c.settingsRepo.setSafTreeUri(null)
            if (_explorerEnv.value == WorkspaceEnvType.SAF) {
                _explorerEnv.value = WorkspaceEnvType.INTERNAL
                _explorerPath.value = ""
                refreshExplorer()
            }
            if (_secondExplorerEnv.value == WorkspaceEnvType.SAF) {
                _secondExplorerEnv.value = WorkspaceEnvType.DEVICE_STORAGE
                _secondExplorerPath.value = ""
                if (_splitExplorerEnabled.value) {
                    refreshSecondExplorer()
                }
            }
            val sid = _currentSessionId.value
            val session = sid?.let { c.db.sessionDao().getById(it) }
            if (session != null && session.workspaceEnv == WorkspaceEnvType.SAF.id) {
                c.db.sessionDao().upsert(session.copy(workspaceEnv = WorkspaceEnvType.INTERNAL.id))
            }
            _toastMessage.value = str(R.string.toast_saf_cleared)
        }
    }

    private val _testingMcpServerIds = MutableStateFlow<Set<String>>(emptySet())
    val testingMcpServerIds: StateFlow<Set<String>> = _testingMcpServerIds.asStateFlow()

    fun upsertMcpServer(
        id: String? = null,
        name: String,
        transport: McpTransport,
        endpoint: String,
        headersJson: String,
        onResult: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
            val cleanEndpoint = endpoint.trim()
            val normalizedHeaders = headersJson.ifBlank { "{}" }
            val existing = id?.let { c.db.mcpServerDao().getById(it)?.let(c.mcpManager::hydrateServer) }
            val sameConfig = existing != null &&
                existing.transport == transport.name &&
                existing.endpoint.trim().trimEnd('/').equals(cleanEndpoint.trimEnd('/'), ignoreCase = true) &&
                existing.headersJson == normalizedHeaders
            val server = McpServerEntity(
                id = id ?: UUID.randomUUID().toString(),
                name = name.trim(),
                transport = transport.name,
                endpoint = cleanEndpoint,
                headersJson = normalizedHeaders,
                enabled = existing?.enabled ?: true,
                cachedToolsJson = if (sameConfig) existing!!.cachedToolsJson else "[]",
                instructions = if (sameConfig) existing!!.instructions else "",
                lastConnectedAt = if (sameConfig) existing!!.lastConnectedAt else null,
                lastError = if (sameConfig) existing!!.lastError else null
            )
            try { c.mcpManager.saveServer(server) }
            catch (_: com.forgemind.app.license.EditionLimitException) {
                onResult(false)
                return@launch
            }
            onResult(true)
            if (server.enabled) {
                testMcpServer(server.id)
            }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _toastMessage.value = str(R.string.mcp_headers_unavailable)
                onResult(false)
            }
        }
    }

    fun loadMcpServerForEditing(id: String, onResult: (McpServerEntity?) -> Unit) {
        viewModelScope.launch {
            try {
                val current = c.db.mcpServerDao().getById(id)?.let(c.mcpManager::hydrateServer)
                onResult(current)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _toastMessage.value = str(R.string.mcp_headers_unavailable)
                onResult(null)
            }
        }
    }

    fun toggleMcpServer(server: McpServerEntity, enabled: Boolean) { viewModelScope.launch {
        try { c.quickSettings.setMcpServer(server.id, enabled) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: com.forgemind.app.license.EditionLimitException) { }
        catch (_: Exception) { showToast("Не удалось изменить состояние MCP") }
    } }
    fun toggleQuickMcpServer(id: String) { viewModelScope.launch {
        try { c.quickSettings.setMcpServer(id) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: com.forgemind.app.license.EditionLimitException) { }
        catch (_: Exception) { showToast("Сервер MCP недоступен. Измените или удалите кнопку.") }
    } }

    fun deleteMcpServer(id: String) {
        viewModelScope.launch {
            c.mcpManager.deleteServer(id)
        }
    }

    fun testMcpServer(serverId: String) {
        var added = false
        _testingMcpServerIds.update { cur ->
            if (serverId in cur) cur else {
                added = true
                cur + serverId
            }
        }
        if (!added) return
        viewModelScope.launch {
            try {
                _toastMessage.value = str(R.string.toast_mcp_connecting)
                c.mcpManager.connectAndDiscover(serverId).fold(
                    onSuccess = { tools ->
                        _toastMessage.value = str(R.string.toast_mcp_connected_fmt, tools.size)
                    },
                    onFailure = { _toastMessage.value = str(R.string.toast_mcp_err_fmt, it.message.orEmpty()) }
                )
            } finally {
                _testingMcpServerIds.update { it - serverId }
            }
        }
    }

    fun updateMcpHostSettings(settings: McpHostSettings, showSavedToast: Boolean = false) {
        viewModelScope.launch {
            c.settingsRepo.saveMcpHostSettings(settings)
            if (showSavedToast) {
                val port = settings.port.coerceIn(1024, 65535)
                _toastMessage.value = str(R.string.toast_mcp_host_saved_fmt, port)
            }
        }
    }

    fun regenerateMcpHostToken() {
        viewModelScope.launch {
            c.settingsRepo.regenerateMcpHostToken()
            _toastMessage.value = str(R.string.toast_mcp_host_token_regen)
        }
    }

    fun saveSshProfile(profile: SshProfileEntity, makeDefault: Boolean = false) {
        viewModelScope.launch {
            com.forgemind.app.data.config.AndroidConfigurationStore.gate(getApplication<ForgeMindApp>()).write {
            if (makeDefault) {
                c.db.sshProfileDao().clearDefault()
            }
            val saved = if (makeDefault) profile.copy(isDefault = true, enabled = true) else profile
            c.db.sshProfileDao().upsert(saved)
            c.termuxBridge.updateProfiles(c.db.sshProfileDao().getAll())
            val hostLabel = saved.host.ifBlank { str(R.string.toast_host_not_set) }
            _toastMessage.value = if (saved.isDefault) {
                str(R.string.toast_ssh_saved_primary_fmt, saved.name, hostLabel, saved.port)
            } else {
                str(R.string.toast_ssh_saved_fmt, saved.name, hostLabel, saved.port)
            }
            }
        }
    }

    fun toggleSshProfileEnabled(profile: SshProfileEntity, enabled: Boolean) {
        viewModelScope.launch {
            com.forgemind.app.data.config.AndroidConfigurationStore.gate(getApplication<ForgeMindApp>()).write {
            val updated = profile.copy(enabled = enabled)
            c.db.sshProfileDao().upsert(updated)
            c.termuxBridge.updateProfiles(c.db.sshProfileDao().getAll())
            }
        }
    }

    fun saveAndActivateSshProfile(profile: SshProfileEntity) {
        saveSshProfile(profile.copy(enabled = true), makeDefault = true)
    }

    fun activateSshProfile(id: String) {
        viewModelScope.launch {
            com.forgemind.app.data.config.AndroidConfigurationStore.gate(getApplication<ForgeMindApp>()).write {
            val profile = c.db.sshProfileDao().getAll().firstOrNull { it.id == id } ?: return@write
            c.db.sshProfileDao().clearDefault()
            val updated = profile.copy(isDefault = true, enabled = true)
            c.db.sshProfileDao().upsert(updated)
            c.termuxBridge.updateProfiles(c.db.sshProfileDao().getAll())
            _toastMessage.value = str(R.string.toast_ssh_primary_fmt, updated.name, updated.host, updated.port)
            }
        }
    }

    fun deleteSshProfile(id: String) {
        viewModelScope.launch {
            com.forgemind.app.data.config.AndroidConfigurationStore.gate(getApplication<ForgeMindApp>()).write {
            val before = c.db.sshProfileDao().getAll()
            val removing = before.firstOrNull { it.id == id }
            c.db.sshProfileDao().deleteById(id)
            if (removing?.isDefault == true) {
                val remaining = c.db.sshProfileDao().getAll()
                val next = remaining.firstOrNull() ?: TermuxBridge.defaultTermuxProfile().also {
                    c.db.sshProfileDao().upsert(it)
                }
                val activeNext = next.copy(isDefault = true, enabled = true)
                c.db.sshProfileDao().upsert(activeNext)
            }
            c.termuxBridge.updateProfiles(c.db.sshProfileDao().getAll())
            _toastMessage.value = str(R.string.toast_ssh_deleted)
            }
        }
    }

    fun testSshConnection(
        profile: SshProfileEntity,
        onStatus: ((String, Boolean) -> Unit)? = null,
        onResult: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            c.termuxBridge.testSshConnection(profile).fold(
                onSuccess = {
                    if (profile.id == "default_termux" ||
                        profile.host == "127.0.0.1" ||
                        profile.host.equals("localhost", ignoreCase = true)
                    ) {
                        c.termuxPackageInventory.refreshAsync(viewModelScope, reason = "ssh_test", force = true)
                    }
                    onResult(it)
                    onStatus?.invoke(it, true)
                },
                onFailure = {
                    val msg = str(R.string.toast_generic_err_fmt, it.message.orEmpty())
                    onResult(msg)
                    onStatus?.invoke(msg, false)
                }
            )
        }
    }

    private val helperAutoUpgradeAttempted = java.util.concurrent.atomic.AtomicBoolean(false)

    fun refreshConnectionIndicators() {
        c.termuxBridge.refreshConnectionStates()
        probeProvidersHealth()
        viewModelScope.launch {
            if (helperAutoUpgradeAttempted.compareAndSet(false, true)) {
                runCatching { com.forgemind.app.setup.TermuxHelperSetup.ensureRunningOnLaunch(getApplication()) }
            } else {
                runCatching { com.forgemind.app.setup.TermuxHelperSetup.ensureRunningOnLaunch(getApplication(), force = false) }
            }
            runCatching { c.termuxBridge.ensureLocalTermuxSshdRunning() }
            val enabledServers = c.db.mcpServerDao().getAll().filter { it.enabled }
            // On-demand MCP: do NOT auto-probe MCP servers during general indicator refresh.
            // Each MCP server is only checked when the user taps Test or the model explicitly queries it.
            val sshReach = c.termuxBridge.probeEnabledProfilesReachability()
            val remoteBridgeReady = c.termuxBridge.remote.installed() && c.termuxBridge.remote.available()
            val sharedTermuxBuild = c.termuxBridge.hasUnifiedTermux() || remoteBridgeReady
            val sshProf = if (sharedTermuxBuild) {
                val remoteProfiles = c.termuxBridge.getEnabledProfiles().filterNot {
                    if (remoteBridgeReady) c.termuxBridge.usesRemoteBridge(it.id) else it.id == "default_termux"
                }
                remoteProfiles.firstOrNull { it.isDefault } ?: remoteProfiles.firstOrNull()
            } else c.termuxBridge.activeProfile
            val sshRes = if (sshProf != null && sshProf.enabled && sshProf.host.isNotBlank() && sshProf.username.isNotBlank()) {
                c.termuxBridge.testSshConnection(sshProf)
            } else null
            val termuxSummary = if (remoteBridgeReady) c.termuxBridge.remote.status.value else if (sharedTermuxBuild) {
                val available = withContext(Dispatchers.IO) {
                    runCatching {
                        com.forgemind.app.bridge.SharedTermuxRuntime.requireReady(getApplication<ForgeMindApp>())
                    }.isSuccess
                }
                str(if (available) R.string.conn_termux_shared_available else R.string.conn_termux_shared_setup)
            } else null
            val mcpSummary = if (enabledServers.isEmpty()) {
                str(R.string.status_mcp_disabled)
            } else {
                "MCP: ${enabledServers.size}"
            }
            val sshSummary = when {
                sshRes != null && sshRes.isSuccess -> str(R.string.status_ssh_ok)
                sshRes == null && sshReach.values.any { it } -> str(R.string.status_ssh_ok)
                sshRes == null -> str(R.string.status_ssh_not_set)
                else -> str(R.string.status_ssh_err)
            }
            if (sharedTermuxBuild || (sshRes != null && sshRes.isSuccess) || sshReach["default_termux"] == true) {
                c.termuxPackageInventory.refreshAsync(viewModelScope, reason = "connection_refresh", force = true)
            }
            _toastMessage.value = listOfNotNull(mcpSummary, termuxSummary,
                sshSummary.takeIf { !sharedTermuxBuild || sshProf != null }).joinToString(" • ")
        }
    }

    fun isTermuxIntentReady(): Boolean =
        c.termuxBridge.isTermuxInstalled() && c.termuxBridge.hasTermuxPermission()

    fun isTermuxBridgeReady(): Boolean = c.termuxBridge.hasDirectTerminal()

    fun decodeMcpTools(raw: String): List<McpToolInfo> =
        c.mcpManager.decodeTools(raw)

    private val _settingsTransferBusy = MutableStateFlow(false)
    val settingsTransferBusy: StateFlow<Boolean> = _settingsTransferBusy.asStateFlow()

    private val _configurationPreview=MutableStateFlow<com.forgemind.app.data.config.ConfigurationPreview?>(null)
    val configurationPreview=_configurationPreview.asStateFlow()
    fun dismissConfigurationPreview(){_configurationPreview.value?.close();_configurationPreview.value=null}
    fun confirmConfigurationImport() {
        if(_settingsTransferBusy.value || isAgentRunning.value)return
        val preview=_configurationPreview.value?:return
        _configurationPreview.value=null;_settingsTransferBusy.value=true
        viewModelScope.launch(Dispatchers.IO) {
            try{c.configurationRecovery.apply(preview)}
            catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:Exception){_toastMessage.value=str(R.string.settings_transfer_failed)}
            finally{preview.close();_settingsTransferBusy.value=false}
        }
    }
    fun transferSettings(uri: Uri, password: CharArray, restore: Boolean) {
        if (_settingsTransferBusy.value || isAgentRunning.value) {
            password.fill('\u0000')
            showToast(str(R.string.settings_transfer_stop_agent))
            return
        }
        _settingsTransferBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val context = getApplication<ForgeMindApp>()
                val transfer = com.forgemind.app.data.archive.SettingsTransfer(context, c.settingsRepo, c.db, c.credentialVault, c.skillRepository)
                val resolver = context.contentResolver
                if (restore) {
                    val bytes = resolver.openInputStream(uri)?.use {
                        com.forgemind.app.data.archive.SettingsBackupCipher.readBounded(it)
                    } ?: error("Cannot read backup")
                    val preview=transfer.preview(bytes,password)
                    _configurationPreview.value?.close();_configurationPreview.value=preview
                } else {
                    val bytes = transfer.export(password)
                    WorkspaceManager.writeBytesToSafUri(context, uri, bytes, "application/octet-stream")
                    val readback = resolver.openInputStream(uri)?.use {
                        com.forgemind.app.data.archive.SettingsBackupCipher.readBounded(it)
                    } ?: error("Cannot verify backup")
                    check(readback.contentEquals(bytes)) { "Backup verification failed" }
                    _toastMessage.value = str(R.string.settings_transfer_export_ok)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Never include a malformed settings value or a credential in the UI error:
                // only the kind of failure is shown.
                _toastMessage.value = str(when (error) {
                    is javax.crypto.AEADBadTagException -> R.string.settings_transfer_bad_password
                    is java.io.IOException, is SecurityException -> R.string.settings_transfer_io_error
                    is IllegalArgumentException ->
                        if (restore) R.string.settings_transfer_bad_file else R.string.settings_transfer_failed
                    else -> R.string.settings_transfer_failed
                })
            } finally {
                password.fill('\u0000')
                _settingsTransferBusy.value = false
            }
        }
    }

    fun exportAllArchiveZip(targetUri: Uri) {
        if (archiveBusy.value) return
        archiveBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val stats = WorkspaceManager.writeStreamToSafUri(
                    getApplication<ForgeMindApp>(),
                    targetUri,
                    "application/zip"
                ) { out ->
                    c.archiveManager.exportFullZip(out)
                }
                _toastMessage.value = str(
                    R.string.toast_export_zip_ok_fmt,
                    stats.sessionsImported,
                    stats.messagesImported,
                    stats.filesRestored
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _toastMessage.value = str(R.string.toast_export_err_fmt, failure.message.orEmpty())
            } finally {
                archiveBusy.value = false
            }
        }
    }

    val localBackupConfig = c.localBackups.store.config
    val localBackupStatus = c.localBackups.store.status
    val localBackupCopies = c.localBackups.copies
    val localBackupRunning = c.localBackups.busy
    val localBackupSettingsBusy = MutableStateFlow(false)
    fun configureLocalBackup(config: com.forgemind.app.data.backup.LocalBackupConfig) {
        if (localBackupSettingsBusy.value) return
        localBackupSettingsBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try { c.localBackups.configure(config); _toastMessage.value = str(R.string.local_backup_saved) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { _toastMessage.value = str(R.string.local_backup_failure) }
            finally { localBackupSettingsBusy.value = false }
        }
    }
    fun createLocalBackup() {
        if (localBackupSettingsBusy.value) return
        localBackupSettingsBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try { c.localBackups.enqueueNow(); _toastMessage.value = str(R.string.webdav_queued) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { _toastMessage.value = str(R.string.local_backup_failure) }
            finally { localBackupSettingsBusy.value = false }
        }
    }
    fun restoreLocalBackup(name: String) = openBackupPreview { c.localBackups.stage(name) }
    fun previewRecoveryArtifact(token:com.forgemind.app.data.recovery.RecoveryArtifactToken) =
        openBackupPreview { c.databaseRecovery.stageArtifact(token) }

    val webDavBackupConfig = c.webDavBackups.store.config
    val webDavBackupStatus = c.webDavBackups.store.status
    val webDavBackupRunning = c.webDavBackups.running.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val webDavSettingsBusy = MutableStateFlow(false)

    fun configureWebDavBackup(config: com.forgemind.app.data.backup.WebDavBackupConfig, password: String?, runNow: Boolean = false) {
        if (webDavSettingsBusy.value) return
        webDavSettingsBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                c.webDavBackups.configure(config, password)
                if (runNow) c.webDavBackups.enqueueNow()
                _toastMessage.value = str(if(runNow) R.string.webdav_queued else R.string.webdav_saved)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { _toastMessage.value = failure.message ?: str(R.string.webdav_backup_failure) }
            finally { webDavSettingsBusy.value = false }
        }
    }

    fun forgetWebDavPassword() {
        viewModelScope.launch(Dispatchers.IO) {
            try { c.webDavBackups.store.forgetPassword(); _toastMessage.value = str(R.string.webdav_password_removed) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { _toastMessage.value = failure.message ?: str(R.string.webdav_backup_failure) }
        }
    }

    fun restoreLastWebDavBackup() = openBackupPreview { c.webDavBackups.downloadLast() }
    fun restoreLocalWebDavBackup(name: String) = openBackupPreview { c.webDavBackups.stageLocal(name) }

    private fun openBackupPreview(mode:com.forgemind.app.data.archive.ArchiveImportMode=com.forgemind.app.data.archive.ArchiveImportMode.RESTORE,
        loadFile: suspend () -> java.io.File) {
        if (archiveBusy.value) return
        dismissArchivePreview()
        archiveBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            var temporary: java.io.File? = null
            try {
                temporary = loadFile()
                archivePreview.value = c.archiveManager.previewImport(temporary,mode)
                temporary = null // The preview now owns the file.
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { archiveReport.value = str(R.string.vm_archive_open_failed_fmt, failure.message.orEmpty()) }
            finally { temporary?.delete(); archiveBusy.value = false }
        }
    }

    val archivePreview = MutableStateFlow<com.forgemind.app.data.archive.ArchivePreview?>(null)
    val archiveBusy = MutableStateFlow(false)
    val archiveReport = MutableStateFlow<String?>(null)

    fun dismissArchivePreview() {
        if (archiveBusy.value) return
        archivePreview.value?.file?.delete()
        archivePreview.value = null
    }

    fun setArchiveImportMode(mode: com.forgemind.app.data.archive.ArchiveImportMode) {
        val preview = archivePreview.value ?: return
        if (archiveBusy.value || preview.mode == mode) return
        archiveBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                check(com.forgemind.app.data.archive.ArchivePreviewReader.hash(preview.file) == preview.digest) {
                    "Архив изменился после просмотра"
                }
                archivePreview.value = c.archiveManager.previewImport(preview.file, mode, preview.copyNamespace)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { archiveReport.value = str(R.string.vm_archive_open_failed_fmt, failure.message.orEmpty()) }
            finally { archiveBusy.value = false }
        }
    }

    fun applyArchivePreview() {
        val preview=archivePreview.value ?: return
        if (archiveBusy.value || preview.conflicts.isNotEmpty()) return
        archiveBusy.value=true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val stats=c.agentEngine.withMaintenance { c.archiveManager.applyPreview(preview) }
                archiveReport.value=buildString {
                    appendLine(str(R.string.vm_archive_done_fmt, stats.sessionsImported, stats.messagesImported, stats.foldersImported, stats.filesRestored))
                    preview.changes.groupingBy { it.action }.eachCount().forEach { (action,count) -> appendLine("$action: $count") }
                    appendLine(str(R.string.vm_archive_preserved_fmt, preview.preservedSessions))
                    appendLine(str(R.string.archive_verified_entities_fmt, stats.verifiedEntities))
                    stats.warnings.forEach { appendLine(it) }
                }
                preview.file.delete();archivePreview.value=null
                refreshExplorer()
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { archiveReport.value=str(R.string.vm_archive_failed_fmt, failure.message.orEmpty()) }
            finally { archiveBusy.value=false }
        }
    }

    fun importAllArchiveZip(sourceUri: Uri) {
        if (archiveBusy.value) return
        dismissArchivePreview()
        archiveBusy.value=true
        viewModelScope.launch(Dispatchers.IO) {
            val file=java.io.File.createTempFile("archive-preview-", ".zip",getApplication<ForgeMindApp>().cacheDir)
            try {
                getApplication<ForgeMindApp>().contentResolver.openInputStream(sourceUri)?.use { inp ->
                    com.forgemind.app.data.archive.ArchivePreviewReader.copyBounded(inp,file)
                } ?: error(str(R.string.toast_cannot_open_archive))
                archivePreview.value=c.archiveManager.previewImport(file)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { file.delete();throw cancelled }
            catch (failure: Exception) { file.delete();archiveReport.value=str(R.string.vm_archive_open_failed_fmt, failure.message.orEmpty()) }
            finally { archiveBusy.value=false }
        }
    }

    private fun writeUtf8ToSafUri(targetUri: Uri, content: String, mimeType: String = "text/markdown") {
        val bytes = content.toByteArray(Charsets.UTF_8)
        WorkspaceManager.writeBytesToSafUri(
            context = getApplication<ForgeMindApp>(),
            targetUri = targetUri,
            bytes = bytes,
            mimeType = mimeType
        )
    }

    fun exportCurrentSessionMarkdown(targetUri: Uri, explicitSessionId: String? = null) {
        if (archiveBusy.value) return
        archiveBusy.value = true
        val fallbackSession = currentSession.value
        val fallbackMsgs = currentMessages.value
        val targetId = explicitSessionId ?: _currentSessionId.value ?: fallbackSession?.id
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val session = (targetId?.let { c.db.sessionDao().getById(it) })
                    ?: fallbackSession
                    ?: c.db.sessionDao().getAll().maxByOrNull { it.updatedAt }
                    ?: error("Активный чат не найден")
                val dbMsgs = c.db.messageDao().getForSession(session.id)
                val msgs = if (dbMsgs.isNotEmpty() || fallbackSession?.id != session.id) dbMsgs else fallbackMsgs
                val md = c.archiveManager.exportSessionToMarkdown(session, msgs)
                writeUtf8ToSafUri(targetUri, md)
                _toastMessage.value = str(R.string.toast_exported_md)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _toastMessage.value = str(R.string.toast_export_err_fmt, failure.message.orEmpty())
            } finally {
                archiveBusy.value = false
            }
        }
    }

    fun exportSelectedArchiveZip(targetUri: Uri, ids: Set<String>) {
        if (ids.isEmpty() || archiveBusy.value) return
        archiveBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val stats = WorkspaceManager.writeStreamToSafUri(
                    getApplication<ForgeMindApp>(),
                    targetUri,
                    "application/zip"
                ) { out ->
                    c.archiveManager.exportFullZip(out, sessionIds = ids)
                }
                _toastMessage.value = str(
                    R.string.toast_export_zip_ok_fmt,
                    stats.sessionsImported,
                    stats.messagesImported,
                    stats.filesRestored
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _toastMessage.value = str(R.string.toast_export_err_fmt, failure.message.orEmpty())
            } finally {
                archiveBusy.value = false
            }
        }
    }

    fun exportSessionsMarkdownToFolder(treeUri: Uri, ids: Set<String>) {
        if (ids.isEmpty() || archiveBusy.value) return
        archiveBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<ForgeMindApp>()
                val rootDoc = DocumentFile.fromTreeUri(app, treeUri)
                    ?: error(str(R.string.err_dir_read))
                val sessions = c.db.sessionDao().getAll().filter { it.id in ids }
                var written = 0
                for (session in sessions) {
                    val msgs = c.db.messageDao().getForSession(session.id)
                    val md = c.archiveManager.exportSessionToMarkdown(session, msgs)
                    val safeTitle = c.archiveManager.sanitizeFileName(session.title, "chat")
                    val shortId = session.id.take(6)
                    val fileName = "${safeTitle}_$shortId.md"
                    rootDoc.findFile(fileName)?.delete()
                    val docFile = rootDoc.createFile("text/markdown", fileName)
                        ?: rootDoc.createFile("application/octet-stream", fileName)
                        ?: continue
                    writeUtf8ToSafUri(docFile.uri, md)
                    written++
                }
                _toastMessage.value = str(R.string.toast_batch_saved_md_folder_fmt, written)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _toastMessage.value = str(R.string.toast_export_err_fmt, failure.message.orEmpty())
            } finally {
                archiveBusy.value = false
            }
        }
    }

    private val tempStorageManager by lazy {
        com.forgemind.app.bridge.TempStorageManager(getApplication(), c.workspaceManager)
    }

    private val _tempStorageReport = MutableStateFlow<com.forgemind.app.bridge.TempStorageReport?>(null)
    val tempStorageReport: StateFlow<com.forgemind.app.bridge.TempStorageReport?> = _tempStorageReport.asStateFlow()

    private val _tempStorageBusy = MutableStateFlow(false)
    val tempStorageBusy: StateFlow<Boolean> = _tempStorageBusy.asStateFlow()

    private suspend fun collectReferencedAttachmentPaths(): Set<String> {
        val allMsgs = c.db.messageDao().getAll()
        val paths = HashSet<String>(allMsgs.size)
        for (m in allMsgs) {
            if (m.attachmentsJson.isBlank() || m.attachmentsJson == "[]") continue
            val atts = runCatching {
                com.forgemind.app.llm.LlmHttpFactory.json.decodeFromString<List<ChatAttachment>>(m.attachmentsJson)
            }.getOrDefault(emptyList())
            for (att in atts) {
                if (!att.hiddenFromChatUi && att.localPath.isNotBlank()) {
                    paths += att.localPath
                }
            }
        }
        paths += drafts.allReferencedAttachmentPaths()
        return paths
    }

    fun refreshTempStorageReport() {
        viewModelScope.launch(Dispatchers.IO) {
            _tempStorageBusy.value = true
            try {
                val refs = collectReferencedAttachmentPaths()
                _tempStorageReport.value = tempStorageManager.inspect(refs)
            } finally {
                _tempStorageBusy.value = false
            }
        }
    }

    fun clearTempStorageCategory(category: com.forgemind.app.bridge.TempStorageCategory) {
        if (_tempStorageBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _tempStorageBusy.value = true
            try {
                if (category == com.forgemind.app.bridge.TempStorageCategory.BROWSER ||
                    category == com.forgemind.app.bridge.TempStorageCategory.APP_CACHE
                ) {
                    c.browserController.clearBrowserDiskCache()
                }
                val refs = collectReferencedAttachmentPaths()
                val res = tempStorageManager.clearCategory(category, refs)
                _tempStorageReport.value = tempStorageManager.inspect(refs)
                val sizeStr = com.forgemind.app.bridge.TempStorageManager.formatBytes(res.freedBytes)
                _toastMessage.value = str(R.string.storage_toast_cleared_fmt, res.deletedFiles, sizeStr)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _toastMessage.value = e.message ?: "Cleanup failed"
            } finally {
                _tempStorageBusy.value = false
            }
        }
    }

    fun clearAllTempStorage() {
        if (_tempStorageBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _tempStorageBusy.value = true
            try {
                c.browserController.clearBrowserDiskCache()
                val refs = collectReferencedAttachmentPaths()
                val res = tempStorageManager.clearAll(refs)
                _tempStorageReport.value = tempStorageManager.inspect(refs)
                val sizeStr = com.forgemind.app.bridge.TempStorageManager.formatBytes(res.freedBytes)
                _toastMessage.value = str(R.string.storage_toast_cleared_fmt, res.deletedFiles, sizeStr)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _toastMessage.value = e.message ?: "Cleanup failed"
            } finally {
                _tempStorageBusy.value = false
            }
        }
    }

    val licenseState: StateFlow<com.forgemind.app.license.LicenseState> =
        if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) {
            MutableStateFlow(com.forgemind.app.license.LicenseState()).asStateFlow()
        } else {
            c.licenseManager.state
        }

    fun hasLicenseFeature(feature: String): Boolean =
        if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) true else c.licenseManager.hasFeature(feature)
    val editionAccess get() = c.editionAccess

    fun activateLicense(rawToken: String): com.forgemind.app.license.LicenseVerificationResult {
        if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) {
            return com.forgemind.app.license.LicenseVerificationResult.Invalid(
                com.forgemind.app.license.LicenseRejectReason.WRONG_PRODUCT,
                "Google Play build is licensed via Play Store"
            )
        }
        val result = c.licenseManager.activate(rawToken)
        if (result is com.forgemind.app.license.LicenseVerificationResult.Valid) {
            showToast(str(R.string.license_toast_activated))
        }
        return result
    }

    fun clearLicense() {
        if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) return
        c.licenseManager.clear()
        showToast(str(R.string.license_toast_removed))
    }

    fun verifyLicenseOnline() {
        if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) return
        viewModelScope.launch {
            c.licenseManager.verifyOnline()
        }
    }

    val permissionAuthState: StateFlow<com.forgemind.app.setup.PermissionAuthState> = c.permissionAuthStore.state
    val shortcutRunState: StateFlow<com.forgemind.app.setup.ShortcutRunState> = c.connectionShortcutRunner.state
    val customConnectionShortcuts: StateFlow<List<com.forgemind.app.setup.ConnectionShortcut>> = c.connectionShortcutStore.customShortcuts

    fun observeSystemPermissions(): com.forgemind.app.setup.PermissionRecoveryPlan =
        c.permissionAuthStore.observeSystemGrants()

    fun snapshotSystemPermissions(): Set<com.forgemind.app.setup.SetupGrant> =
        c.permissionAuthStore.snapshotCurrentGrants()

    fun recordAccessibilityDisclosureAccepted() {
        c.permissionAuthStore.recordAccessibilityDisclosureAccepted()
    }

    fun recordManualPermissionAuthorization(grant: com.forgemind.app.setup.SetupGrant) {
        c.permissionAuthStore.recordManualAuthorization(grant)
    }

    fun forgetManualPermissionAuthorization(grant: com.forgemind.app.setup.SetupGrant) {
        c.permissionAuthStore.forgetManualAuthorization(grant)
    }

    fun setAutoRecoverViaAdbEnabled(enabled: Boolean) {
        c.permissionAuthStore.setAutoRecoverViaAdbEnabled(enabled)
    }

    fun recordPermissionRecoveryOutcome(summary: String) {
        c.permissionAuthStore.recordRecoveryOutcome(summary)
    }

    fun inspectConnectionCenter() {
        viewModelScope.launch {
            c.connectionShortcutRunner.inspectTargets()
        }
    }

    fun runConnectionShortcut(shortcutId: String) {
        val shortcut = c.connectionShortcutStore.findById(shortcutId) ?: return
        viewModelScope.launch {
            val result = c.connectionShortcutRunner.runShortcut(shortcut)
            if (result.lastSummary.isNotBlank()) {
                _toastMessage.value = result.lastSummary
            }
        }
    }

    fun reconnectConnectionTarget(target: com.forgemind.app.setup.ConnectionTarget) {
        viewModelScope.launch {
            val labelRes = when (target) {
                com.forgemind.app.setup.ConnectionTarget.PERMISSIONS_ADB_RECOVERY -> R.string.conn_target_adb_recovery
                com.forgemind.app.setup.ConnectionTarget.TERMUX_HELPER -> R.string.conn_target_termux
                com.forgemind.app.setup.ConnectionTarget.SSH_PROFILES -> R.string.conn_target_ssh
                com.forgemind.app.setup.ConnectionTarget.MCP_HOST -> R.string.conn_target_mcp_host
                com.forgemind.app.setup.ConnectionTarget.MCP_CLIENTS -> R.string.conn_target_mcp_clients
                com.forgemind.app.setup.ConnectionTarget.SAF_STORAGE -> R.string.conn_target_saf
                com.forgemind.app.setup.ConnectionTarget.OVERLAY_EDGE -> R.string.conn_target_overlay_edge
                com.forgemind.app.setup.ConnectionTarget.SCREEN_ACCESSIBILITY -> R.string.conn_target_a11y
            }
            val diag = c.connectionShortcutRunner.reconnectSingle(target, str(labelRes))
            _toastMessage.value = diag.detail
        }
    }

    fun saveCustomConnectionShortcut(
        title: String,
        targets: List<com.forgemind.app.setup.ConnectionTarget>,
        pinned: Boolean = true,
        existingId: String? = null
    ) {
        runCatching {
            c.connectionShortcutStore.upsertCustom(title, targets, pinned, existingId)
        }.onFailure {
            _toastMessage.value = it.message.orEmpty()
        }
    }

    fun deleteCustomConnectionShortcut(id: String) {
        c.connectionShortcutStore.deleteCustom(id)
    }

    fun pinSettingsTabToEdge(tabName: String, title: String) {
        if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD && tabName.equals("LICENSE", ignoreCase = true)) return
        val pinnedId = "pinned_tab_${tabName.lowercase()}"
        val cleanTitle = title.trim().take(32).ifBlank { tabName }
        updateEdgeWorkspaceConfig { cur ->
            val existing = cur.triggers.firstOrNull {
                it.id == pinnedId || (
                    it.quickAction == null &&
                        com.forgemind.app.data.model.EdgeModuleType.APP_SCREEN_PORTAL in it.modules &&
                        it.portalSection.equals(tabName, ignoreCase = true)
                    )
            }
            if (existing != null) {
                cur.copy(
                    buttonsCollapsed = false,
                    triggers = cur.triggers.map {
                        if (it.id == existing.id) {
                            it.copy(
                                title = cleanTitle,
                                enabled = true,
                                showEdgeButton = true,
                                portalSection = tabName
                            )
                        } else it
                    }
                )
            } else {
                val occupied = cur.triggers
                    .filter { it.enabled && it.showEdgeButton }
                    .map { it.edgeOffsetFraction }
                val candidates = listOf(0.20f, 0.32f, 0.44f, 0.56f, 0.68f, 0.80f, 0.14f, 0.26f, 0.38f, 0.50f, 0.62f, 0.74f, 0.86f)
                val offset = candidates.firstOrNull { cand ->
                    occupied.none { kotlin.math.abs(it - cand) < 0.06f }
                } ?: (0.18f + (cur.triggers.size % 6) * 0.11f).coerceIn(0.12f, 0.86f)
                val trigger = com.forgemind.app.data.model.EdgeTriggerConfig(
                    id = pinnedId,
                    title = cleanTitle,
                    iconId = "settings",
                    shape = com.forgemind.app.data.model.TriggerShape.EDGE_TAB,
                    widthDp = 24,
                    heightDp = 56,
                    enabled = true,
                    showEdgeButton = true,
                    edgeOffsetFraction = offset,
                    modules = listOf(com.forgemind.app.data.model.EdgeModuleType.APP_SCREEN_PORTAL),
                    portalSection = tabName
                )
                cur.copy(buttonsCollapsed = false, triggers = cur.triggers + trigger)
            }
        }
        val isClassic = edgeWorkspaceConfig.value.interfaceMode == com.forgemind.app.data.model.AppInterfaceMode.CLASSIC
        _toastMessage.value = str(
            if (isClassic) R.string.settings_pinned_to_edge_classic_fmt else R.string.settings_pinned_to_edge_fmt,
            cleanTitle
        )
    }

    override fun onCleared() {
        runCatching { unregisterMemoryTrim() }
        archivePreview.value?.file?.delete()
        archivePreview.value = null
        dismissConfigurationPreview()
        super.onCleared()
    }

}
