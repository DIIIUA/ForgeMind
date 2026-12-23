package com.forgemind.app

import androidx.room.withTransaction

import kotlinx.coroutines.flow.first

import android.app.Application
import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.EditorTabSnapshot
import com.forgemind.app.bridge.TerminalSessionManager
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.TermuxPackageInventoryManager
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.archive.ChatArchiveManager
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.llm.ContextCompactor
import com.forgemind.app.llm.LanAiScanner
import com.forgemind.app.llm.LlmRouter
import com.forgemind.app.llm.ModelScanner
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.ui.AppSection
import com.forgemind.app.ui.OpenEditorTab
import com.forgemind.app.voice.AudioRecorder
import com.forgemind.app.voice.SttManager
import com.forgemind.app.voice.TtsManager
import com.forgemind.app.voice.VoiceCaptureCoordinator
import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.LocalPreviewServer
import com.forgemind.app.web.WebScraperEngine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.eclipse.tm4e.core.registry.IThemeSource

class AppContainer(app: Application) {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val editionAccess by lazy {
        com.forgemind.app.license.EditionAccessPolicy(
            BuildConfig.DEMO_BUILD,
            if (BuildConfig.PLAY_STORE_BUILD) ({ _ -> true }) else licenseManager::hasFeature
        )
    }
    val conversationFeatures by lazy { com.forgemind.app.data.prefs.ConversationFeatureStore(app, editionAccess) }
    val chatDrafts by lazy { com.forgemind.app.data.prefs.ChatDraftStore(app, appScope) }
    val schedules by lazy {
        com.forgemind.app.scheduling.ScheduleService(
            context = app,
            store = conversationFeatures,
            db = db,
            isAgentRunningProvider = { engineDelegate.isInitialized() && engineDelegate.value.isRunning.value },
            executeQueuedRun = { pending ->
                com.forgemind.app.scheduling.ScheduledPromptWorker.executeOccurrence(
                    appContext = app,
                    c = this,
                    taskId = pending.taskId,
                    expectedRevision = pending.revision,
                    expectedDue = pending.dueAt,
                    runNowNonce = if (pending.isRunNow) pending.occurrenceId.substringAfter(":now:", "") else null,
                    cancelRedundantWork = true
                )
            }
        )
    }
    val semanticSearch by lazy { com.forgemind.app.data.memory.LocalSemanticSearch(app) }
    val knowledgeRepository by lazy { com.forgemind.app.data.knowledge.KnowledgeRepository(db,
        com.forgemind.app.data.knowledge.KnowledgeSourceStore(java.io.File(app.filesDir, "knowledge_sources")), semanticSearch) }
    val localAiManager by lazy { com.forgemind.app.localai.LocalAiModelManager(app, settingsRepo, editionAccess) }
    val databaseRecovery: com.forgemind.app.data.recovery.DatabaseRecoveryManager by lazy { com.forgemind.app.data.recovery.DatabaseRecoveryManager(app,
        db = { db }, features = { conversationFeatures },
        quiesce = { if (engineDelegate.isInitialized()) engineDelegate.value.quiesceForStorageRecovery() else "[]" },
        closeDatabase = { if (databaseDelegate.isInitialized()) databaseDelegate.value.close() },
        protectedStoreStartup={protectedStoreRecovery.startup()},
        configurationStartup={configurationRecovery.startup()},
        configurationRecovery={configurationRecovery},
        historySyncStartup={historySync.startup()},
        ownerMaintenance={action->if(engineDelegate.isInitialized())engineDelegate.value.withMaintenance{action()}else action()},
        onBlocked = {
            if(historySyncDelegate.isInitialized())historySyncDelegate.value.invalidate()
            if (engineDelegate.isInitialized()) {
                engineDelegate.value.freezeForStorageRecovery()
                databaseRecovery.preserveVolatile(engineDelegate.value.capturedStorageRecoveryData())
            }
            runCatching {
                val work = androidx.work.WorkManager.getInstance(app)
                listOf("forgemind-local-periodic", "forgemind-local-changed", "forgemind-local-manual",
                    "forgemind-webdav-periodic", "forgemind-webdav-manual",
                    com.forgemind.app.data.sync.HistorySyncWork.PERIODIC,
                    com.forgemind.app.data.sync.HistorySyncWork.MANUAL).forEach { work.cancelUniqueWork(it) }
                conversationFeatures.schedules.value.forEach { work.cancelAllWorkByTag(com.forgemind.app.scheduling.ScheduleService.tag(it.id)) }
            }
            app.stopService(android.content.Intent(app,com.forgemind.app.edge.EdgeWorkspaceService::class.java))
            app.stopService(android.content.Intent(app,com.forgemind.app.floating.FloatingChatService::class.java))
            appScope.launch(Dispatchers.Main) { sharedMainViewModelStore.clear() }
        }) }
    private val databaseDelegate: Lazy<ForgeMindDatabase> = lazy {
        val name = databaseRecovery.choiceForOpen().active
        ForgeMindDatabase.build(app, name, databaseRecovery.factory(name))
    }
    val db: ForgeMindDatabase get() = databaseDelegate.value
    val protectedStoreRecovery by lazy{com.forgemind.app.data.credentials.ProtectedStoreRecoveryManager(app,{databaseRecovery})}
    val configurationRecovery by lazy{com.forgemind.app.data.config.ConfigurationRecoveryManager(app,
        {db},{databaseRecovery},{settingsRepo},{credentialVault},{skillRepository},synchronizationPending={historySync.blocksDatabaseReplacement()})}
    private val historySyncDelegate:Lazy<com.forgemind.app.data.sync.HistorySyncManager> =lazy{com.forgemind.app.data.sync.HistorySyncManager(app,{db},{databaseRecovery},
        {conversationFeatures},{knowledgeRepository},
        maintenance={action->agentEngine.withMaintenance{action()}},reconcileSchedules={schedules.restore()},
        configurationRecovery={configurationRecovery},settings={settingsRepo},
        cancelRequests={historySyncWork.cancelAndAwait()},restoreWork={historySyncWork.restoreSchedule()},
        enqueueManual={historySyncWork.enqueueNow()},enqueueResolved={profile,decision->historySyncWork.enqueueDecision(profile,decision)})}
    val historySync:com.forgemind.app.data.sync.HistorySyncManager get()=historySyncDelegate.value
    val historySyncWork:com.forgemind.app.data.sync.HistorySyncWork by lazy{com.forgemind.app.data.sync.HistorySyncWork(app,{historySync})}
    val historyOwner:com.forgemind.app.data.sync.HistorySyncOwnerManager by lazy{
        com.forgemind.app.data.sync.HistorySyncOwnerManager(app,{databaseRecovery},{historySync.ownerWorkspaces()},
            {action->historySync.ownerBoundary{action()}},{slot,workspace,action->historySync.ownerKey(slot,workspace,action)})
    }
    val historyIntentOwner:com.forgemind.app.data.sync.HistorySyncIntentOwnerManager by lazy {
        com.forgemind.app.data.sync.HistorySyncIntentOwnerManager(app,{historySync.ownerWorkspaces()},
            {source,workspace,action->historySync.ownerKey(source,workspace,action)},{historySync.ownerIntentCurrent()})
    }
    val settingsRepo: SettingsRepository by lazy { SettingsRepository(app) }
    val quickSettings by lazy { com.forgemind.app.quickcontrols.ApplicationQuickSettings(this) }
    val skillRepository by lazy { com.forgemind.app.data.skills.SkillRepository(
        com.forgemind.app.data.skills.FileSkillBackend(java.io.File(app.filesDir,"skills/library.json"),com.forgemind.app.data.config.AndroidConfigurationStore.gate(app))) }
    val credentialVault by lazy { com.forgemind.app.data.credentials.CredentialVault(
        com.forgemind.app.data.credentials.AndroidCredentialBackend(app)) }
    val licenseManager: com.forgemind.app.license.LicenseManager by lazy {
        com.forgemind.app.license.LicenseManager(
            storage = object : com.forgemind.app.license.LicenseTokenStorage {
                override fun getToken(): String? = try{settingsRepo.getLicenseToken()}
                    catch(_:com.forgemind.app.data.credentials.SecretStorageUnavailable){null}
                override fun setToken(token: String?) = settingsRepo.setLicenseToken(token)
            }
        )
    }
    val termuxBridge: TermuxBridge by lazy { TermuxBridge(app) }
    val workspaceManager: WorkspaceManager by lazy {
        WorkspaceManager(app, termuxBridge, db.snapshotDao())
    }
    val termuxPackageInventory: TermuxPackageInventoryManager by lazy {
        TermuxPackageInventoryManager(workspaceManager, termuxBridge)
    }
    val permissionAuthStore by lazy {
        com.forgemind.app.setup.PermissionAuthorizationStore(app)
    }
    val connectionShortcutStore by lazy {
        com.forgemind.app.setup.ConnectionShortcutStore(app)
    }
    val connectionShortcutRunner by lazy {
        com.forgemind.app.setup.ConnectionShortcutRunner(
            com.forgemind.app.setup.AndroidConnectionTargetExecutor(
                context = app,
                db = db,
                settingsRepo = settingsRepo,
                termuxBridge = termuxBridge,
                termuxPackageInventory = termuxPackageInventory,
                mcpManager = mcpManager,
                mcpHostServer = mcpHostServer,
                permissionStore = permissionAuthStore,
                appScope = appScope,
                isAgentBusy = { engineDelegate.isInitialized() && engineDelegate.value.isRunning.value },
                editionAccess = editionAccess
            )
        )
    }
    val terminalManager: TerminalSessionManager by lazy {
        TerminalSessionManager(
            termuxBridge = termuxBridge,
            editionAccess = editionAccess,
            dynamicEnvProvider = {
                val cfg = settingsRepo.mcpHostSettings.value
                val port = mcpHostServer.boundPort.takeIf { it > 0 } ?: cfg.port
                buildMap {
                    put("FORGEMIND_MCP_PORT", port.toString())
                    put("FORGEMIND_MCP_URL", "http://127.0.0.1:$port/mcp")
                    put("FORGEMIND_LOCAL_AI_URL", "http://127.0.0.1:$port/api/local-ai")
                    put("FORGEMIND_LOCAL_OPENAI_URL", "http://127.0.0.1:$port/v1")
                    put("FORGEMIND_MCP_TOKEN", if (cfg.requireAuth) cfg.authToken else "")
                }
            }
        ) {
            workspaceManager.getInternalProjectDir("default")
        }
    }
    val mcpManager: McpClientManager by lazy {
        McpClientManager(
            mcpServerDao = db.mcpServerDao(),
            termuxBridge = termuxBridge,
            chatFilesDir = workspaceManager.chatFilesDir,
            editionAccess = editionAccess,
            readSecretHeaders = settingsRepo::getMcpServerHeaders,
            writeSecretHeaders = settingsRepo::saveMcpServerHeaders,
            deleteSecretHeaders = settingsRepo::deleteMcpServerHeaders,
            stripRoomHeaders = true
        )
    }
    val mcpHostServer: ForgeMcpHostServer by lazy {
        ForgeMcpHostServer(
            toolRegistryProvider = { toolRegistry },
            searchSettingsProvider = { settingsRepo.searchSettings.value },
            localAiManagerProvider = { localAiManager },
            workspaceManagerProvider = { workspaceManager },
            mediaGenerationEngineProvider = { mediaGenerationEngine }
        )
    }
    val webScraper: WebScraperEngine by lazy { WebScraperEngine(app) }
    val localPreviewServer: LocalPreviewServer by lazy { LocalPreviewServer() }
    val browserController: AgentBrowserController by lazy { AgentBrowserController(app, editionAccess) }
    private val webDavBackupStore by lazy { com.forgemind.app.data.backup.WebDavBackupStore(app) }
    private val localBackupsDelegate = lazy {
        com.forgemind.app.data.backup.LocalBackupCoordinator(app, db, archiveManager,
            webDavBackupStore.installationId, conversationFeatures, appScope)
    }
    val localBackups: com.forgemind.app.data.backup.LocalBackupCoordinator get() = localBackupsDelegate.value
    val isAgentRunning: Boolean get() = engineDelegate.isInitialized() && engineDelegate.value.isRunning.value
    val webDavBackups by lazy {
        com.forgemind.app.data.backup.WebDavBackupCoordinator(app,
            webDavBackupStore, localBackups)
    }
    val archiveManager: ChatArchiveManager by lazy {
        ChatArchiveManager(
            db = db,
            chatFilesDir = workspaceManager.chatFilesDir,
            features = conversationFeatures,
            attachmentCacheDir = java.io.File(app.cacheDir, "attachments")
        )
    }

    val selectedSection = kotlinx.coroutines.flow.MutableStateFlow(AppSection.CHAT)
    val editorTabs = kotlinx.coroutines.flow.MutableStateFlow<List<OpenEditorTab>>(emptyList())
    val activeEditorTabId = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** Both manual UI and agent callbacks commit through this admission boundary. */
    fun addOrGetEditorTab(tab: OpenEditorTab): OpenEditorTab = synchronized(editorTabs) {
        if (tab.path.isNotBlank()) {
            val existing = editorTabs.value.firstOrNull {
                it.path == tab.path && it.env == tab.env && it.sshServerId == tab.sshServerId
            }
            if (existing != null) return@synchronized existing
        }
        editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.EDITOR_TABS, editorTabs.value.size)
        editorTabs.value = editorTabs.value + tab
        tab
    }

    fun addEditorTab(tab: OpenEditorTab) {
        addOrGetEditorTab(tab)
    }
    val previewPort = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Shared ViewModelStore so MainActivity (classic) and EdgeWorkspaceActivity (frameless) share the exact same live state. */
    val sharedMainViewModelStore = androidx.lifecycle.ViewModelStore()

    val apiJournal by lazy { com.forgemind.app.data.diagnostics.ApiJournal(app, db.apiRequestLogDao(), appScope) }
    val usageLedger by lazy { com.forgemind.app.data.usage.UsageLedgerRepository(db.usageLedgerDao(),appScope) }
    val llmRouter: LlmRouter by lazy {
        LlmRouter(
            diagnostics = apiJournal.hub,
            usageRecorder = usageLedger,
            isLocalOnlyMode = { settingsRepo.agentSettings.value.localOnlyMode }
        )
    }
    val mediaGenerationEngine: com.forgemind.app.media.MediaGenerationEngine by lazy {
        com.forgemind.app.media.MediaGenerationEngine(
            workspaceManager = workspaceManager,
            mediaSettingsProvider = { settingsRepo.mediaGenerationSettings.value },
            providerConfigsProvider = { settingsRepo.providerConfigs.value },
            isLocalOnlyMode = { settingsRepo.agentSettings.value.localOnlyMode },
            diagnostics = apiJournal.hub,
            localHttpBaseUrlProvider = {
                val st = mcpHostServer.runtimeState.value
                val port = st.boundPort.takeIf { it > 0 } ?: settingsRepo.mcpHostSettings.value.port
                if (st.isRunning && port > 0) "http://127.0.0.1:$port" else null
            }
        )
    }
    val modelScanner: ModelScanner by lazy { ModelScanner() }
    val lanAiScanner: LanAiScanner by lazy { LanAiScanner() }
    val compactor: ContextCompactor by lazy { ContextCompactor(llmRouter) }
    val audioRecorder: AudioRecorder by lazy {
        AudioRecorder(app).apply {
            onUnexpectedStop = {
                ttsManager.onUserMicFinished()
                voiceCaptureCoordinator.syncMicrophoneForeground(false)
            }
        }
    }
    val sttManager: SttManager by lazy { SttManager(app, settingsRepo) }
    val ttsManager: TtsManager by lazy { TtsManager(app) }
    val voiceCaptureCoordinator: VoiceCaptureCoordinator by lazy { VoiceCaptureCoordinator() }
    val chatDictation by lazy { com.forgemind.app.voice.ChatDictationController(voiceCaptureCoordinator,
        com.forgemind.app.voice.AndroidDictationCapture(app, settingsRepo, audioRecorder, sttManager),
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        onMicStarted = { ttsManager.onUserMicStarted(it) }, onMicFinished = { ttsManager.onUserMicFinished(it) }) }
    val realtimeVoice by lazy { com.forgemind.app.voice.realtime.RealtimeVoiceController(
        app, settingsRepo, db, { agentEngine }, voiceCaptureCoordinator, ttsManager) }

    val agentTeam by lazy { com.forgemind.app.agent.team.AgentTeamController(db,settingsRepo,llmRouter,
        folderTitle = { title -> app.getString(R.string.agent_team_folder, title) },
        toolRuntime = { agentEngine.teamToolRuntime() },groupPartialText = app.getString(R.string.group_partial_record)) }

    val toolRegistry: AgentToolRegistry by lazy {
        AgentToolRegistry(
            onReadCurrentInstructions = { sid, args -> agentEngine.readCurrentInstructions(sid, args) },
            storageAvailable = { databaseRecovery.state.value.phase == com.forgemind.app.data.recovery.StoragePhase.READY },
            workspaceManager = workspaceManager,
            termuxBridge = termuxBridge,
            mcpManager = mcpManager,
            webScraper = webScraper,
            browserController = browserController,
            credentialVault = credentialVault,
            skillRepository = skillRepository,
            localPreviewServer = localPreviewServer,
            terminalManager = terminalManager,
            archiveManager = archiveManager,
            semanticSearch = semanticSearch,
            knowledgeRepository = knowledgeRepository,
            teamController = agentTeam,
            localAiManager = localAiManager,
            mediaGenerationEngine = mediaGenerationEngine,
            termuxPackageInventory = termuxPackageInventory,
            editionAccess = editionAccess,
            appContext = app,
            localAiEndpointBaseUrlProvider = {
                val st = mcpHostServer.runtimeState.value
                val port = st.boundPort.takeIf { it > 0 } ?: settingsRepo.mcpHostSettings.value.port
                if (st.isRunning && port > 0) "http://127.0.0.1:$port" else null
            },
            db = db,
            settingsRepo = settingsRepo,
            ttsManager = ttsManager,
            onOpenBrowserUrl = { url ->
                appScope.launch(Dispatchers.Main) {
                    browserController.navigate(url, enableAgentMode = false, waitFinishMs = 6000L)
                }
            },
            onNavigateSection = { sectionName ->
                val sec = AppSection.entries.firstOrNull { it.name.equals(sectionName, ignoreCase = true) }
                    ?: return@AgentToolRegistry false
                selectedSection.value = sec
                true
            },
            onOpenEditorTab = { env, path, content, sshId ->
                val cleanName = path.substringAfterLast('/').ifBlank { path }
                val sha = workspaceManager.sha256Hex(content.toByteArray(Charsets.UTF_8))
                synchronized(editorTabs) {
                    val existing = editorTabs.value.firstOrNull {
                        com.forgemind.app.agent.EditorTabSyncPolicy.matchesTab(it, env, path, sshId)
                    }
                    if (existing != null) {
                        val res = com.forgemind.app.agent.EditorTabSyncPolicy.syncFromDisk(
                            tabs = editorTabs.value,
                            env = env,
                            path = path,
                            diskContent = content,
                            diskSha256 = sha,
                            sshServerId = sshId,
                            deleted = false,
                            forceReload = false
                        )
                        editorTabs.value = res.tabs
                    } else {
                        val tab = OpenEditorTab(
                            id = java.util.UUID.randomUUID().toString(),
                            title = cleanName,
                            path = path,
                            env = env,
                            content = content,
                            sshServerId = sshId,
                            sizeBytes = content.toByteArray(Charsets.UTF_8).size.toLong(),
                            diskSha256 = sha,
                            bufferRevision = 1L,
                            diskRevision = 1L,
                            externalChanged = false
                        )
                        addOrGetEditorTab(tab)
                        // Never steal or hijack user's active view/tab when agent opens a file in the background
                    }
                }
                cleanName
            },
            onListEditorTabs = {
                val activeId = activeEditorTabId.value
                editorTabs.value.map { tab ->
                    EditorTabSnapshot(
                        id = tab.id,
                        title = tab.title,
                        path = tab.path,
                        env = tab.env,
                        isDirty = tab.isDirty,
                        isActive = tab.id == activeId,
                        content = tab.content,
                        sshServerId = tab.sshServerId,
                        diskSha256 = tab.diskSha256,
                        bufferRevision = tab.bufferRevision,
                        diskRevision = tab.diskRevision,
                        externalChanged = tab.externalChanged
                    )
                }
            },
            onSyncEditorTabFromDisk = { env, path, diskContent, diskSha256, sshId, deleted, forceReload ->
                synchronized(editorTabs) {
                    val res = com.forgemind.app.agent.EditorTabSyncPolicy.syncFromDisk(
                        tabs = editorTabs.value,
                        env = env,
                        path = path,
                        diskContent = diskContent,
                        diskSha256 = diskSha256,
                        sshServerId = sshId,
                        deleted = deleted,
                        forceReload = forceReload
                    )
                    if (res.tabs !== editorTabs.value) {
                        editorTabs.value = res.tabs
                    }
                    when (res.outcome) {
                        com.forgemind.app.agent.EditorTabSyncPolicy.SyncOutcome.NOT_OPEN -> null
                        else -> res.outcome.name.lowercase()
                    }
                }
            },
            onCloseEditorTab = { tabId, env, path, sshId ->
                synchronized(editorTabs) {
                    val res = com.forgemind.app.agent.EditorTabSyncPolicy.close(
                        tabs = editorTabs.value,
                        activeTabId = activeEditorTabId.value,
                        tabId = tabId,
                        env = env,
                        path = path,
                        sshServerId = sshId
                    )
                    if (res.closedTab != null) {
                        editorTabs.value = res.tabs
                        activeEditorTabId.value = res.nextActiveTabId
                        true
                    } else {
                        false
                    }
                }
            },
            onPreviewPortChanged = { port -> previewPort.value = port },
            onCompactContext = { sid, mode, keep -> agentEngine.compactSessionForTool(sid, mode, keep) },
            onManageSchedule = { sid, args -> schedules.manage(sid, args) },
            onValidateSchedule = { args -> schedules.preflight(args) }
        )
    }
    val taskPlans by lazy { com.forgemind.app.agent.tasks.TaskPlanRepository(com.forgemind.app.agent.tasks.RoomTaskPlanStorage(db)) }
    private val engineDelegate: Lazy<AgentEngine> = lazy {
        AgentEngine(
            context = app,
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            settingsRepo = settingsRepo,
            llmRouter = llmRouter,
            compactor = compactor,
            toolRegistry = toolRegistry,
            streamingSpeech = ttsManager,
            conversationFeatures = conversationFeatures,
            assistantDao = db.assistantDao(),
            taskPlans = taskPlans,
            historySource = com.forgemind.app.data.history.ChatHistorySource(db),
            teamController = agentTeam,
            usageLedger = usageLedger,
            onRunStarting = { sessionId ->
                rememberSwitcherActivity(sessionId)
                if (localBackupsDelegate.isInitialized()) {
                    localBackups.yieldToInteractiveAgent()
                }
            },
            onRunBecameIdle = {
                schedules.onAgentIdle()
            },
            onSessionRunFinished = { sessionId ->
                rememberSwitcherActivity(sessionId)
            },
            messageTransaction = { block -> db.withTransaction { block() } },
            sparkTextSender = { sessionId,text,attachments -> realtimeVoice.sendSparkText(sessionId,text,attachments) },
            sparkPreparedSender = { sessionId,prefix,parent -> realtimeVoice.retrySparkTurn(sessionId,prefix,parent) }
        )
    }
    val agentEngine: AgentEngine get() {
        databaseRecovery.gate.requireReady()
        val engine=engineDelegate.value
        try{databaseRecovery.gate.requireReady()}catch(error:Throwable) {
            // onBlocked may have observed an uninitialized Lazy while its constructor was running.
            engine.freezeForStorageRecovery()
            databaseRecovery.preserveVolatile(engine.capturedStorageRecoveryData())
            throw error
        }
        return engine
    }

    private fun rememberSwitcherActivity(sessionId: String) {
        val eventAt = System.currentTimeMillis()
        appScope.launch {
            try { settingsRepo.chatSwitcher.recordAutomaticActivity(sessionId, eventAt) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { android.util.Log.w("ForgeMind", "Could not save chat switcher activity", error) }
        }
    }
}

class ForgeMindApp : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun persistEdgeWorkspaceUpdate(
        transform: (com.forgemind.app.data.model.EdgeWorkspaceConfig) -> com.forgemind.app.data.model.EdgeWorkspaceConfig
    ) {
        if (!this::container.isInitialized) return
        appScope.launch {
            container.settingsRepo.updateEdgeWorkspaceConfig(transform)
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (Application.getProcessName() == "$packageName:storage_restart") return
        com.forgemind.app.accessibility.ForgeAccessibilityService.registerAppContext(applicationContext)
        container = AppContainer(this)

        runCatching { PDFBoxResourceLoader.init(applicationContext) }
        initTextMate()

        val a11yHealJob = appScope.launch {
            runCatching {
                com.forgemind.app.accessibility.ForgeAccessibilityService.ensureConnectedOrSelfHeal(applicationContext)
            }
        }

        appScope.launch {
            if (!container.databaseRecovery.awaitReady()) return@launch
            val settingsAvailable=runCatching{container.settingsRepo.loadAll()}.isSuccess
            if(!settingsAvailable)container.settingsRepo.initialization.first{it}
            // Keep workspaceManager.safRootUri synchronized immediately after settings load (no startup race)
            appScope.launch {
                container.settingsRepo.safTreeUri.collect { uriStr ->
                    container.workspaceManager.safRootUri = uriStr?.takeIf { it.isNotBlank() }?.let {
                        runCatching { android.net.Uri.parse(it) }.getOrNull()
                    }
                }
            }
            runCatching { container.credentialVault.refresh() }
            runCatching { container.skillRepository.refresh() }
            runCatching { a11yHealJob.join() }
            runCatching {
                val plan = container.permissionAuthStore.observeSystemGrants()
                if (plan.droppedBySystem.isNotEmpty() && container.permissionAuthStore.state.value.autoRecoverViaAdbEnabled) {
                    appScope.launch {
                        runCatching {
                            container.connectionShortcutRunner.reconnectSingle(
                                com.forgemind.app.setup.ConnectionTarget.PERMISSIONS_ADB_RECOVERY
                            )
                        }
                    }
                }
            }
            container.localAiManager.refreshState()
            if (!BuildConfig.PLAY_STORE_BUILD) {
                container.licenseManager.refreshFromStorage()
            }
            runCatching { container.localBackups.let { backups ->
                runCatching { backups.restoreSchedule() }.onFailure { backups.reportFailure() }
            } }
            container.schedules.restore()
            runCatching{container.historySyncWork.restoreSchedule(runOnStartup=true)}
            runCatching { container.webDavBackups.restoreSchedule() }
            appScope.launch {
                kotlinx.coroutines.flow.combine(container.settingsRepo.mcpHostSettings,container.databaseRecovery.state){cfg,storage->
                    if(storage.phase==com.forgemind.app.data.recovery.StoragePhase.READY)cfg else cfg.copy(enabled=false)
                }.collect {cfg->container.mcpHostServer.applySettings(cfg)}
            }
            runCatching { container.terminalManager.ensureAiShellStarted() }
            container.settingsRepo.safTreeUri.value?.let { uriStr ->
                runCatching {
                    container.workspaceManager.safRootUri = android.net.Uri.parse(uriStr)
                }
            }
            val sshProfiles = container.db.sshProfileDao().getAll()
            if (sshProfiles.isEmpty()) {
                val termuxDef = TermuxBridge.defaultTermuxProfile()
                val externalDef = TermuxBridge.defaultExternalSshProfile()
                container.db.sshProfileDao().upsert(termuxDef)
                container.db.sshProfileDao().upsert(externalDef)
                container.termuxBridge.updateProfiles(listOf(termuxDef, externalDef))
            } else {
                val updatedList = sshProfiles.toMutableList()
                val untouchedLegacy = updatedList.firstOrNull {
                    it.id == "default_termux" &&
                        it.port == 8022 &&
                        it.username.isBlank() &&
                        it.password.isBlank() &&
                        it.privateKeyPem.isBlank()
                }
                if (untouchedLegacy != null) {
                    val upgraded = TermuxBridge.defaultTermuxProfile().copy(isDefault = untouchedLegacy.isDefault)
                    container.db.sshProfileDao().upsert(upgraded)
                    val idx = updatedList.indexOfFirst { it.id == untouchedLegacy.id }
                    if (idx >= 0) updatedList[idx] = upgraded
                }
                if (updatedList.size == 1 && updatedList.none { it.id == "external_ssh" }) {
                    val ext = TermuxBridge.defaultExternalSshProfile()
                    container.db.sshProfileDao().upsert(ext)
                    updatedList += ext
                }
                container.termuxBridge.updateProfiles(updatedList)
            }
            container.termuxBridge.updateMcpServers(
                container.mcpManager.hydrateAvailableServers(container.db.mcpServerDao().getAll())
            )
            // Keep the single shared status notification updated with live Termux, Preview, and MCP states.
            appScope.launch {
                val remoteTermux = com.forgemind.app.bridge.RemoteTermuxClient.get(applicationContext)
                kotlinx.coroutines.flow.combine(remoteTermux.connected, remoteTermux.status) { connected, status ->
                    connected to status
                }.collect { (connected, status) ->
                    com.forgemind.app.notifications.UnifiedStatusNotification.updateTermux(
                        applicationContext,
                        connected,
                        status
                    )
                }
            }
            appScope.launch {
                container.previewPort.collect { port ->
                    com.forgemind.app.notifications.UnifiedStatusNotification.updatePreviewPort(
                        applicationContext,
                        port
                    )
                }
            }
            appScope.launch {
                container.mcpHostServer.runtimeState.collect { rt ->
                    com.forgemind.app.notifications.UnifiedStatusNotification.updateMcpHostPort(
                        applicationContext,
                        if (rt.isRunning) rt.boundPort else 0
                    )
                }
            }
            // Silently wake configured local Termux helper & sshd in background after reboot/kill,
            // then snapshot installed Termux packages into internal/_temp/termux_packages.txt.
            appScope.launch {
                runCatching {
                    com.forgemind.app.setup.TermuxHelperSetup.ensureRunningOnLaunch(applicationContext)
                }
                runCatching {
                    container.termuxBridge.ensureLocalTermuxSshdRunning()
                }
                runCatching {
                    container.termuxPackageInventory.refresh(reason = "app_launch", force = true)
                }
            }
        }
    }

    private val memoryTrimListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    companion object {
        /** Wall-clock timestamp when this Android process started (used for unambiguous restart verification). */
        val PROCESS_STARTED_AT_MS: Long = System.currentTimeMillis()
    }

    fun registerMemoryTrimListener(listener: () -> Unit): () -> Unit {
        memoryTrimListeners.add(listener)
        return { memoryTrimListeners.remove(listener) }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!this::container.isInitialized) return
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            runCatching { container.semanticSearch.releaseRuntime() }
            runCatching { container.browserController.trimBackgroundWebViews(keepActive = true) }
            memoryTrimListeners.forEach { listener -> runCatching { listener() } }
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            runCatching { container.localAiManager.releaseRuntime() }
            if (level < android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                memoryTrimListeners.forEach { listener -> runCatching { listener() } }
            }
        }
    }

    private fun initTextMate() {
        runCatching {
            FileProviderRegistry.getInstance().addFileProvider(AssetsFileResolver(assets))
            GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")
            val themes = listOf("ayu-dark", "darcula", "quietlight", "solarized_dark")
            val reg = ThemeRegistry.getInstance()
            for (name in themes) {
                val path = "textmate/$name.json"
                val src = IThemeSource.fromInputStream(assets.open(path), path, null)
                reg.loadTheme(ThemeModel(src, name))
            }
            reg.setTheme("ayu-dark")
        }
    }
}
