package com.forgemind.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import com.forgemind.app.ui.components.ForgeTopDismissibleSnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.forgemind.app.bridge.InAppDocumentParser
import com.forgemind.app.data.model.AppInterfaceMode
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.AttachmentPickSource
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.edge.InAppAiTickerOverlay
import com.forgemind.app.floating.FloatingChatService
import com.forgemind.app.ui.AppSection
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ChatImageGalleryHelper
import com.forgemind.app.ui.labelRes
import com.forgemind.app.ui.screens.chat.ChatScreen
import com.forgemind.app.ui.screens.files.FilesScreen
import com.forgemind.app.ui.screens.preview.PreviewScreen
import com.forgemind.app.ui.screens.settings.SettingsScreen
import com.forgemind.app.ui.screens.terminal.TerminalScreen
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeMindTheme
import com.forgemind.app.i18n.LocaleHelper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons

class MainActivity : ComponentActivity() {
    private var mainUiInitialized = false
    private var justMovedToBackInEdgeOnly = false

    override fun onResume() {
        super.onResume()
        if (!mainUiInitialized) {
            if (justMovedToBackInEdgeOnly) {
                justMovedToBackInEdgeOnly = false
                return
            }
            val app = application as? ForgeMindApp
            val edgeCfg = app?.container?.settingsRepo?.edgeWorkspaceConfig?.value
            val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
            if (edgeCfg?.interfaceMode == AppInterfaceMode.EDGE_WIDGETS && canOverlay && !forceClassicState.value) {
                // User tapped ForgeMind in Recents while in Edge-only mode: launch Edge chat BEFORE
                // backgrounding MainActivity so Android 15+/HyperOS BAL never suppresses the window.
                EdgeWorkspaceService.start(this, null, openChatImmediately = false)
                val chatTrig = edgeCfg.triggers.firstOrNull {
                    it.enabled && it.modules.contains(com.forgemind.app.data.model.EdgeModuleType.CHAT)
                }
                if (chatTrig != null) {
                    com.forgemind.app.edge.EdgeWorkspaceBridge.openTriggerWindow(this, chatTrig.id)
                }
                justMovedToBackInEdgeOnly = true
                moveToBackKeepingRecents()
                return
            }
            ensureMainUiInitialized(intent)
        }
        com.forgemind.app.edge.EdgeWorkspaceBridge.setClassicForeground(true)
        vm.onChatSurfaceResumed()
    }

    override fun onPause() {
        com.forgemind.app.edge.EdgeWorkspaceBridge.setClassicForeground(false)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        (application as ForgeMindApp).container.chatDrafts.flushSoon()
    }


    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    private enum class PickTarget { CHAT, EXPLORER }

    private val vm: MainViewModel by lazy {
        val app = application as ForgeMindApp
        ViewModelProvider(
            app.container.sharedMainViewModelStore,
            ViewModelProvider.AndroidViewModelFactory.getInstance(application)
        )[MainViewModel::class.java]
    }
    private var pendingAttachmentToSave: ChatAttachment? = null
    private var pendingBatchSessionIds: Set<String> = emptySet()
    private var pendingMarkdownExportSessionId: String? = null
    private var pendingPickTarget: PickTarget = PickTarget.CHAT
    private var pendingCameraUri: Uri? = null
    private val forceClassicState = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val edgeLaunchNonce = kotlinx.coroutines.flow.MutableStateFlow(0)
    private var lastAutoHiddenNonce: Int = -1

    private val pickChatAttachments = registerForActivityResult(
        object : ActivityResultContracts.OpenMultipleDocuments() {
            override fun createIntent(context: android.content.Context, input: Array<String>): Intent {
                return super.createIntent(context, input).apply {
                    val safUri = vm.safTreeUri.value?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                    if (safUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, safUri)
                    }
                }
            }
        }
    ) { uris ->
        uris.forEach { vm.addAttachmentFromUri(it) }
    }

    private val pickTypedDocuments = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) {
            if (pendingPickTarget == PickTarget.EXPLORER) vm.cancelPendingExplorerUpload()
            return@registerForActivityResult
        }
        when (pendingPickTarget) {
            PickTarget.CHAT -> uris.forEach { vm.addAttachmentFromUri(it) }
            PickTarget.EXPLORER -> vm.uploadFilesToExplorer(uris)
        }
    }

    private val pickNetworkDocuments = registerForActivityResult(
        object : ActivityResultContracts.OpenMultipleDocuments() {
            override fun createIntent(context: android.content.Context, input: Array<String>): Intent {
                return super.createIntent(context, input).apply {
                    putExtra(Intent.EXTRA_LOCAL_ONLY, false)
                }
            }
        }
    ) { uris ->
        if (uris.isEmpty()) {
            if (pendingPickTarget == PickTarget.EXPLORER) vm.cancelPendingExplorerUpload()
            return@registerForActivityResult
        }
        when (pendingPickTarget) {
            PickTarget.CHAT -> uris.forEach { vm.addAttachmentFromUri(it) }
            PickTarget.EXPLORER -> vm.uploadFilesToExplorer(uris)
        }
    }

    private val pickFolderTreeForImport = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) {
            if (pendingPickTarget == PickTarget.EXPLORER) vm.cancelPendingExplorerUpload()
            return@registerForActivityResult
        }
        when (pendingPickTarget) {
            PickTarget.CHAT -> vm.addAttachmentsFromFolderTreeUri(uri)
            PickTarget.EXPLORER -> vm.uploadFolderTreeToExplorer(uri)
        }
    }

    private val captureCameraPhoto = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUri
        pendingCameraUri = null
        if (success && uri != null) {
            when (pendingPickTarget) {
                PickTarget.CHAT -> vm.addAttachmentFromUri(uri)
                PickTarget.EXPLORER -> vm.uploadFileToExplorer(uri)
            }
        } else if (pendingPickTarget == PickTarget.EXPLORER) {
            vm.cancelPendingExplorerUpload()
        }
    }

    private val captureCameraVideo = registerForActivityResult(
        ActivityResultContracts.CaptureVideo()
    ) { success ->
        val uri = pendingCameraUri
        pendingCameraUri = null
        if (success && uri != null) {
            when (pendingPickTarget) {
                PickTarget.CHAT -> vm.addAttachmentFromUri(uri)
                PickTarget.EXPLORER -> vm.uploadFileToExplorer(uri)
            }
        } else if (pendingPickTarget == PickTarget.EXPLORER) {
            vm.cancelPendingExplorerUpload()
        }
    }

    private fun createTempCameraUri(prefix: String, ext: String): Uri? = runCatching {
        val dir = java.io.File(cacheDir, "camera").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val file = java.io.File(dir, "${prefix}_${stamp}.${ext}")
        FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
    }.getOrNull()

    private fun launchAttachmentPick(source: AttachmentPickSource, target: PickTarget) {
        pendingPickTarget = target
        when (source) {
            AttachmentPickSource.DOCUMENT -> pickTypedDocuments.launch(
                arrayOf(
                    "application/pdf",
                    "text/*",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.ms-powerpoint",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/json",
                    "application/xml",
                    "application/rtf",
                    "application/zip",
                    "application/x-zip-compressed",
                    "application/octet-stream"
                )
            )
            AttachmentPickSource.IMAGE -> pickTypedDocuments.launch(arrayOf("image/*"))
            AttachmentPickSource.VIDEO -> pickTypedDocuments.launch(arrayOf("video/*"))
            AttachmentPickSource.FOLDER -> pickFolderTreeForImport.launch(null)
            AttachmentPickSource.NETWORK_DRIVE -> pickNetworkDocuments.launch(arrayOf("*/*"))
            AttachmentPickSource.CAMERA_PHOTO -> {
                val uri = createTempCameraUri("photo", "jpg")
                if (uri == null) {
                    vm.showToast(getString(R.string.toast_camera_unavailable))
                    return
                }
                pendingCameraUri = uri
                runCatching { captureCameraPhoto.launch(uri) }.onFailure {
                    pendingCameraUri = null
                    vm.showToast(getString(R.string.toast_camera_unavailable))
                }
            }
            AttachmentPickSource.CAMERA_VIDEO -> {
                val uri = createTempCameraUri("video", "mp4")
                if (uri == null) {
                    vm.showToast(getString(R.string.toast_camera_unavailable))
                    return
                }
                pendingCameraUri = uri
                runCatching { captureCameraVideo.launch(uri) }.onFailure {
                    pendingCameraUri = null
                    vm.showToast(getString(R.string.toast_camera_unavailable))
                }
            }
        }
    }

    private val pickWorkspaceUpload = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.uploadFileToExplorer(uri)
        else vm.cancelPendingExplorerUpload()
    }

    private val pickSafDirectory = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            var readOnly = false
            val rwOk = runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.isSuccess
            if (!rwOk) {
                readOnly = runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }.isSuccess
            }
            vm.setSafFolderUri(uri, readOnly = readOnly)
        } else {
            vm.cancelPendingExplorerSafPick()
        }
    }

    private val createAttachmentSave = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val target = pendingAttachmentToSave
        pendingAttachmentToSave = null
        if (uri != null && target != null) {
            vm.exportAttachmentToUri(target.localPath, uri)
        }
    }

    private val createMarkdownExport = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        val sid = pendingMarkdownExportSessionId
        pendingMarkdownExportSessionId = null
        uri?.let { vm.exportCurrentSessionMarkdown(it, sid) }
    }

    private val createZipBackup = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        uri?.let { vm.exportAllArchiveZip(it) }
    }

    private val createSelectedZipExport = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val ids = pendingBatchSessionIds
        pendingBatchSessionIds = emptySet()
        if (uri != null && ids.isNotEmpty()) {
            vm.exportSelectedArchiveZip(uri, ids)
        }
    }

    private val pickSelectedMarkdownFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val ids = pendingBatchSessionIds
        pendingBatchSessionIds = emptySet()
        if (uri != null && ids.isNotEmpty()) {
            vm.exportSessionsMarkdownToFolder(uri, ids)
        }
    }

    private val pickZipRestore = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { vm.importAllArchiveZip(it) }
    }

    private val requestAudioPerm = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            vm.toggleVoiceRecording(isWindowed = false)
        } else {
            vm.showToast(getString(R.string.perm_mic_required))
            if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", packageName, null)
                        }
                    )
                }
            }
        }
    }

    private fun isExplicitClassicLaunch(intent: Intent?): Boolean {
        if (intent == null) return false
        if (intent.action == Intent.ACTION_SEND) return true
        if (intent.getBooleanExtra(EXTRA_START_SETUP_WIZARD, false)) return true
        if (intent.getBooleanExtra(EXTRA_FORCE_CLASSIC, false)) return true
        if (!intent.getStringExtra(EXTRA_OPEN_SECTION).isNullOrBlank()) return true
        if (!intent.getStringExtra(EXTRA_OPEN_SETTINGS_TAB).isNullOrBlank()) return true
        if (!intent.getStringExtra(EXTRA_EDIT_EDGE_TRIGGER_ID).isNullOrBlank()) return true
        return false
    }

    private fun moveToBackKeepingRecents() {
        moveTaskToBack(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun tryZeroFlashEdgeLaunch(intent: Intent?): Boolean {
        if (isExplicitClassicLaunch(intent)) return false
        val app = application as? ForgeMindApp ?: return false
        val edgeCfg = app.container.settingsRepo.edgeWorkspaceConfig.value
        if (edgeCfg.interfaceMode != AppInterfaceMode.EDGE_WIDGETS || !edgeCfg.hideAppOnLaunch) return false
        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
        if (!canOverlay) return false
        val setupPrefs = getSharedPreferences("forgemind_setup", Context.MODE_PRIVATE)
        val setupProgress = com.forgemind.app.setup.SetupProgress.restore(
            setupPrefs.getString("step", null),
            setupPrefs.getString("disposition", null),
            setupPrefs.getString("mode", null)
        )
        if (setupProgress.opensAutomatically) return false
        val tutorialCompleted = setupPrefs.getBoolean("edge_tutorial_completed", false)
        EdgeWorkspaceService.start(this, null)
        if (!tutorialCompleted) {
            // Launch tutorial while MainActivity is still TOP foreground so Android 15/16 BAL always allows it
            com.forgemind.app.edge.EdgeWorkspaceBridge.openButtonsTutorial(this)
        }
        // Keep MainActivity alive in the background task (not finished) so ForgeMind remains visible
        // in Android Recents even in Edge-only mode and swiping it away cleanly terminates everything.
        justMovedToBackInEdgeOnly = true
        moveToBackKeepingRecents()
        return true
    }

    private fun applyPostWizardMode() {
        val cfg = vm.edgeWorkspaceConfig.value
        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            Settings.canDrawOverlays(this)
        val tutorialRequested = com.forgemind.app.edge.EdgeWorkspaceBridge.showButtonsTutorial.value
        when (cfg.interfaceMode) {
            AppInterfaceMode.EDGE_WIDGETS -> {
                forceClassicState.value = false
                lastAutoHiddenNonce = edgeLaunchNonce.value
                if (canOverlay) {
                    EdgeWorkspaceService.start(this, vm.currentSession.value?.id)
                    if (tutorialRequested) {
                        // Start EdgeWorkspaceActivity BEFORE backgrounding MainActivity so HyperOS/Android 15+ BAL never blocks it
                        com.forgemind.app.edge.EdgeWorkspaceBridge.openButtonsTutorial(this)
                    }
                    // Park MainActivity in background so the transparent tutorial sits over the desktop
                    // while ForgeMind stays visible in Recents for clean swipe-to-close.
                    moveToBackKeepingRecents()
                } else {
                    com.forgemind.app.edge.EdgeWorkspaceBridge.dismissButtonsTutorial()
                    com.forgemind.app.edge.EdgeWorkspaceBridge.clearReopenClassicAfterTutorial()
                    vm.showToast(getString(R.string.setup_overlay_permission_required_toast))
                }
            }
            AppInterfaceMode.BOTH -> {
                if (canOverlay) {
                    EdgeWorkspaceService.start(this, vm.currentSession.value?.id)
                    if (tutorialRequested) {
                        // Collapse Classic UI onto the desktop for the live buttons tutorial, then reopen Classic on finish/skip
                        com.forgemind.app.edge.EdgeWorkspaceBridge.armReopenClassicAfterTutorial()
                        com.forgemind.app.edge.EdgeWorkspaceBridge.openButtonsTutorial(this)
                        moveToBackKeepingRecents()
                    }
                } else {
                    com.forgemind.app.edge.EdgeWorkspaceBridge.dismissButtonsTutorial()
                    com.forgemind.app.edge.EdgeWorkspaceBridge.clearReopenClassicAfterTutorial()
                    vm.showToast(getString(R.string.setup_overlay_permission_required_toast))
                }
            }
            AppInterfaceMode.CLASSIC -> {
                com.forgemind.app.edge.EdgeWorkspaceBridge.dismissButtonsTutorial()
                com.forgemind.app.edge.EdgeWorkspaceBridge.clearReopenClassicAfterTutorial()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (com.forgemind.app.ui.recovery.StorageEntryGate.protect(this)) return
        // Zero-flash translucent fast path: when Buttons-only mode is configured, never flash the
        // Classic UI at all — start/keep edge buttons and park this task in Recents.
        if (tryZeroFlashEdgeLaunch(intent)) {
            return
        }
        ensureMainUiInitialized(intent)
    }

    private fun ensureMainUiInitialized(launchIntent: Intent?) {
        if (mainUiInitialized) return
        mainUiInitialized = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { setTranslucent(false) }
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        handleIncomingShareIntent(launchIntent)
        handleEdgeNavigationIntent(launchIntent, isNewLaunch = true)

        setContent {
            ForgeMindTheme {
                com.forgemind.app.ui.components.EditionAccessDialog(vm)
                com.forgemind.app.ui.components.ApiJournalDialog(vm)
                com.forgemind.app.ui.components.TaskPlanDialog(vm)
                com.forgemind.app.ui.screens.chat.ArchiveImportDialog(vm)
                val section by vm.selectedSection.collectAsState()
                val setupProgress by vm.setupWizard.progress.collectAsState()
                val settingsLoaded by vm.settingsLoaded.collectAsState()
                val edgeConfig by vm.edgeWorkspaceConfig.collectAsState()
                val forceClassic by forceClassicState.collectAsState()
                val launchNonce by edgeLaunchNonce.collectAsState()
                val showSetup = setupProgress.opensAutomatically
                val toastMessage by vm.toastMessage.collectAsState()
                val aiShellState by vm.aiTerminalState.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(
                    settingsLoaded,
                    showSetup,
                    edgeConfig.interfaceMode,
                    edgeConfig.hideAppOnLaunch,
                    forceClassic,
                    launchNonce
                ) {
                    if (settingsLoaded && !showSetup) {
                        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                            Settings.canDrawOverlays(this@MainActivity)
                        when (edgeConfig.interfaceMode) {
                            AppInterfaceMode.EDGE_WIDGETS -> {
                                if (!forceClassic && canOverlay) {
                                    EdgeWorkspaceService.start(this@MainActivity, vm.currentSession.value?.id)
                                    if (edgeConfig.hideAppOnLaunch && lastAutoHiddenNonce != launchNonce) {
                                        lastAutoHiddenNonce = launchNonce
                                        if (!vm.setupWizard.edgeTutorialCompleted.value) {
                                            com.forgemind.app.edge.EdgeWorkspaceBridge.openButtonsTutorial(this@MainActivity)
                                        }
                                        moveToBackKeepingRecents()
                                    }
                                }
                            }
                            AppInterfaceMode.BOTH -> {
                                if (canOverlay && !EdgeWorkspaceService.isRunning.value) {
                                    EdgeWorkspaceService.start(this@MainActivity, vm.currentSession.value?.id)
                                }
                            }
                            AppInterfaceMode.CLASSIC -> Unit
                        }
                    }
                }

                LaunchedEffect(toastMessage) {
                    val msg = toastMessage
                    if (!msg.isNullOrBlank()) {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
                        vm.clearToast()
                    }
                }

                // The bottom nav stays laid out while the keyboard opens: the IME simply covers it and
                // imePadding() below moves the composer in lockstep with the keyboard animation.
                // (Reading WindowInsets.ime here used to recompose the whole app on every IME frame
                // and the separate nav-bar shrink animation made the composer "creep" at the end.)
                Scaffold(
                    containerColor = ForgeColors.BgDeep,
                    contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
                    bottomBar = {
                        if (!showSetup) androidx.compose.foundation.layout.Column {
                            com.forgemind.app.ui.components.BrowserHumanActionBanner(vm)
                            if (section != AppSection.CHAT) com.forgemind.app.ui.components.AgentRunPanel(vm)
                            ForgeBottomNav(
                                selected = section,
                                terminalBusy = aiShellState.isRunningCommand,
                                onSelect = { vm.selectSection(it) }
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding)
                            .imePadding()
                    ) {
                        val isEdgeWorkspaceRunning by EdgeWorkspaceService.isRunning.collectAsState()
                    val isFloatingChatRunning by FloatingChatService.isRunning.collectAsState()
                    val edgeConfigMain by vm.edgeWorkspaceConfig.collectAsState()
                    LaunchedEffect(edgeConfigMain.interfaceMode) {
                        if (edgeConfigMain.interfaceMode != AppInterfaceMode.CLASSIC && FloatingChatService.isRunning.value) {
                            FloatingChatService.stop(this@MainActivity)
                        }
                    }

                        if (showSetup) {
                            if (settingsLoaded) com.forgemind.app.ui.screens.settings.SetupWizardScreen(
                                vm = vm,
                                onPickSafFolder = { pickSafDirectory.launch(null) },
                                onExportZip = { createZipBackup.launch("forgemind_backup.zip") },
                                onImportZip = { pickZipRestore.launch(arrayOf("application/zip", "application/octet-stream")) },
                                onLanguageChanged = { recreate() },
                                onFinished = { applyPostWizardMode() }
                            ) else androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.align(androidx.compose.ui.Alignment.Center))
                        } else AnimatedContent(
                            targetState = section,
                            transitionSpec = {
                                val direction = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                                (fadeIn(tween(190, easing = FastOutSlowInEasing)) +
                                    slideInHorizontally(tween(210, easing = FastOutSlowInEasing)) { w -> direction * (w / 18) })
                                    .togetherWith(
                                        fadeOut(tween(130)) +
                                            slideOutHorizontally(tween(160)) { w -> -direction * (w / 22) }
                                    )
                            },
                            label = "mainSectionTransition"
                        ) { targetSection ->
                            when (targetSection) {
                                AppSection.CHAT -> ChatScreen(
                                    vm = vm,
                                    onPickAttachments = { pickChatAttachments.launch(arrayOf("*/*")) },
                                    onPickAttachmentSource = { source -> launchAttachmentPick(source, PickTarget.CHAT) },
                                    onRequestVoiceRecord = {
                                        if (vm.isRecording.value ||
                                            ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                                            == PackageManager.PERMISSION_GRANTED
                                        ) {
                                            vm.toggleVoiceRecording(isWindowed = false)
                                        } else {
                                            requestAudioPerm.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    },
                                    onSaveAttachment = { att ->
                                        if (att.kind == AttachmentKind.IMAGE || InAppDocumentParser.isImageExtension(att.name)) {
                                            ChatImageGalleryHelper.triggerDownloadWithToast(
                                                context = this@MainActivity,
                                                scope = lifecycleScope,
                                                source = att.localPath,
                                                suggestedName = att.name
                                            )
                                        } else {
                                            pendingAttachmentToSave = att
                                            createAttachmentSave.launch(att.name)
                                        }
                                    },
                                    onExportMarkdown = {
                                        pendingMarkdownExportSessionId = vm.currentSessionId.value
                                        createMarkdownExport.launch("forgemind_chat.md")
                                    },
                                    onExportZip = {
                                        createZipBackup.launch("forgemind_backup.zip")
                                    },
                                    onExportSelectedZip = { ids ->
                                        pendingBatchSessionIds = ids
                                        createSelectedZipExport.launch("forgemind_chats_${ids.size}.zip")
                                    },
                                    onExportSelectedToDeviceFolder = { ids ->
                                        pendingBatchSessionIds = ids
                                        pickSelectedMarkdownFolder.launch(null)
                                    },
                                    onImportZip = {
                                        pickZipRestore.launch(arrayOf("application/zip", "application/octet-stream"))
                                    },
                                    onPickSafFolder = { pickSafDirectory.launch(null) },
                                    onToggleFloatingChat = {
                                        val cfg = vm.edgeWorkspaceConfig.value
                                        if (cfg.interfaceMode != AppInterfaceMode.CLASSIC) {
                                            if (FloatingChatService.isRunning.value) {
                                                FloatingChatService.stop(this@MainActivity)
                                            }
                                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@MainActivity)) {
                                            val intent = Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:$packageName")
                                            )
                                            startActivity(intent)
                                        } else if (isFloatingChatRunning) {
                                            FloatingChatService.stop(this@MainActivity)
                                        } else {
                                            FloatingChatService.start(this@MainActivity, vm.currentSession.value?.id)
                                            moveTaskToBack(true)
                                        }
                                    },
                                    isFloatingChatActive = isFloatingChatRunning,
                                    showFloatingChatButton = edgeConfigMain.interfaceMode == AppInterfaceMode.CLASSIC
                                )

                                AppSection.FILES -> FilesScreen(
                                    vm = vm,
                                    onUploadFileClick = { pickWorkspaceUpload.launch(arrayOf("*/*")) },
                                    onPickUploadSource = { source -> launchAttachmentPick(source, PickTarget.EXPLORER) },
                                    onPickSafFolderClick = { pickSafDirectory.launch(null) }
                                )

                                AppSection.TERMINAL -> TerminalScreen(vm)

                                AppSection.PREVIEW -> PreviewScreen(vm)

                                AppSection.SETTINGS -> SettingsScreen(
                                    vm = vm,
                                    onExportZip = { createZipBackup.launch("forgemind_backup.zip") },
                                    onImportZip = { pickZipRestore.launch(arrayOf("application/zip", "application/octet-stream")) },
                                    onPickSafFolder = { pickSafDirectory.launch(null) },
                                    onLanguageChanged = { recreate() },
                                    onHideToDesktop = {
                                        moveToBackKeepingRecents()
                                    }
                                )
                            }
                        }

                        // Translucent AI streaming marquee ticker inside Classic mode as well
                        InAppAiTickerOverlay(vm = vm)

                        // Global RAG / Knowledge & Schedules dialog mounts (single host per Activity)
                        com.forgemind.app.ui.screens.chat.KnowledgeManagerDialog(vm)
                        val showSchedulesGlobal by vm.showSchedules.collectAsState()
                        if (showSchedulesGlobal) {
                            com.forgemind.app.ui.screens.chat.SchedulesDialog(vm)
                        }

                        // Swipe-to-dismiss top notification bar (never blocks bottom input or navigation)
                        ForgeTopDismissibleSnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.align(Alignment.TopCenter)
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (com.forgemind.app.ui.recovery.StorageEntryGate.protect(this)) return
        if (tryZeroFlashEdgeLaunch(intent)) {
            return
        }
        if (!mainUiInitialized) {
            ensureMainUiInitialized(intent)
        } else {
            handleIncomingShareIntent(intent)
            handleEdgeNavigationIntent(intent, isNewLaunch = false)
        }
    }

    private fun handleEdgeNavigationIntent(intent: Intent?, isNewLaunch: Boolean) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND) {
            forceClassicState.value = true
            return
        }
        if (intent.getBooleanExtra(EXTRA_START_SETUP_WIZARD, false)) {
            vm.setupWizard.resetForFirstRun()
            forceClassicState.value = true
            return
        }
        val forceClassic = intent.getBooleanExtra(EXTRA_FORCE_CLASSIC, false)
        val openSection = intent.getStringExtra(EXTRA_OPEN_SECTION)
        val openSettingsTab = intent.getStringExtra(EXTRA_OPEN_SETTINGS_TAB)
        val editTriggerId = intent.getStringExtra(EXTRA_EDIT_EDGE_TRIGGER_ID)

        if (forceClassic || !openSection.isNullOrBlank() || !openSettingsTab.isNullOrBlank() || !editTriggerId.isNullOrBlank()) {
            forceClassicState.value = true
            openSection?.let { secName ->
                AppSection.entries.firstOrNull { it.name.equals(secName, ignoreCase = true) }?.let {
                    vm.selectSection(it)
                }
            }
            if (!openSettingsTab.isNullOrBlank()) {
                vm.selectSection(AppSection.SETTINGS)
                vm.openSettingsTab(openSettingsTab)
            }
            if (!editTriggerId.isNullOrBlank()) {
                vm.selectSection(AppSection.SETTINGS)
                vm.openSettingsTab("EDGE_WORKSPACE")
                vm.requestEditEdgeTrigger(editTriggerId)
            }
        } else if (!isNewLaunch && intent.action == Intent.ACTION_MAIN) {
            forceClassicState.value = false
            edgeLaunchNonce.value += 1
        }
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
        val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        vm.receiveIncomingShare(sharedText, streamUri)
    }

    companion object {
        const val EXTRA_FORCE_CLASSIC = "extra_force_classic"
        const val EXTRA_OPEN_SECTION = "extra_open_section"
        const val EXTRA_OPEN_SETTINGS_TAB = "extra_open_settings_tab"
        const val EXTRA_EDIT_EDGE_TRIGGER_ID = "extra_edit_edge_trigger_id"
        const val EXTRA_START_SETUP_WIZARD = "extra_start_setup_wizard"
    }

}

/**
 * 64 dp bottom navigation (redesign): 56×28 accent pill behind the selected icon, 12 sp labels,
 * green dot on Terminal while the AI shell runs. No scale/hide animations — keeps IME frames cheap.
 */
@Composable
private fun ForgeBottomNav(
    selected: AppSection,
    terminalBusy: Boolean,
    onSelect: (AppSection) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ForgeColors.SurfaceDark)
            .windowInsetsPadding(WindowInsets.navigationBars)
    ) {
        HorizontalDivider(color = ForgeColors.Divider, thickness = 1.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .selectableGroup()
        ) {
            AppSection.entries.forEach { tab ->
                val isSelected = selected == tab
                val label = stringResource(tab.labelRes())
                val icon = when (tab) {
                    AppSection.CHAT -> if (isSelected) FmIcons.ChatFilled else FmIcons.Chat
                    AppSection.FILES -> if (isSelected) FmIcons.FilesFilled else FmIcons.Files
                    AppSection.TERMINAL -> if (isSelected) FmIcons.TerminalFilled else FmIcons.Terminal
                    AppSection.PREVIEW -> if (isSelected) FmIcons.BrowserFilled else FmIcons.Browser
                    AppSection.SETTINGS -> if (isSelected) FmIcons.SettingsFilled else FmIcons.Settings
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(tab) }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 56.dp, height = 30.dp)
                            .background(
                                if (isSelected) ForgeColors.AccentText.copy(alpha = 0.16f) else Color.Transparent,
                                ForgeRadius.ShapeM
                            )
                            .then(
                                if (isSelected) Modifier.border(
                                    1.dp,
                                    ForgeColors.AccentText.copy(alpha = 0.30f),
                                    ForgeRadius.ShapeM
                                ) else Modifier
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isSelected) ForgeColors.AccentText else ForgeColors.TextPrimary.copy(alpha = 0.70f),
                            modifier = Modifier.size(21.dp)
                        )
                        if (tab == AppSection.TERMINAL && terminalBusy) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 2.dp, end = 14.dp)
                                    .size(10.dp)
                                    .background(ForgeColors.SurfaceDark, CircleShape)
                                    .padding(2.dp)
                                    .background(ForgeColors.AccentEmerald, CircleShape)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = label,
                        fontSize = ForgeType.Caption,
                        lineHeight = 16.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) ForgeColors.TextPrimary else ForgeColors.TextSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
