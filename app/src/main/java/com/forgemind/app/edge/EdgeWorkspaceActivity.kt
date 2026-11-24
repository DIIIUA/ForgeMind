package com.forgemind.app.edge

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Splitscreen
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.ViewColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.forgemind.app.ui.components.ForgeTopDismissibleSnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.MainActivity
import com.forgemind.app.R
import com.forgemind.app.bridge.InAppDocumentParser
import com.forgemind.app.data.model.AppInterfaceMode
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.AttachmentPickSource
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeModuleType
import com.forgemind.app.data.model.EdgeQuickAction
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.data.model.WindowPresentation
import com.forgemind.app.data.model.WindowSplitLayout
import com.forgemind.app.i18n.LocaleHelper
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ChatImageGalleryHelper
import com.forgemind.app.ui.screens.settings.EdgeTriggerEditorDialog
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeMindTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
import kotlin.math.abs

/**
 * Transparent, frameless multi-window workspace Activity for Edge mode.
 *
 * Shares the exact same process-scoped [MainViewModel] as [MainActivity] so Chat, Files, Terminal,
 * Browser, and Settings are 100% identical inside and outside the classic shell, with native support
 * for Compose sheets/dialogs, system pickers, camera, split panes, live resize with safe minimums,
 * and Edit/Lock workflow.
 */
class EdgeWorkspaceActivity : ComponentActivity() {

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
    private var pendingPickTarget: PickTarget = PickTarget.CHAT
    private var pendingCameraUri: Uri? = null
    private val awaitingSystemPickerState = mutableStateOf(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    private val pickChatAttachments = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        uris.forEach { vm.addAttachmentFromUri(it) }
    }

    private val pickTypedDocuments = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        when (pendingPickTarget) {
            PickTarget.CHAT -> uris.forEach { vm.addAttachmentFromUri(it) }
            PickTarget.EXPLORER -> vm.uploadFilesToExplorer(uris)
        }
    }

    private val pickNetworkDocuments = registerForActivityResult(
        object : ActivityResultContracts.OpenMultipleDocuments() {
            override fun createIntent(context: Context, input: Array<String>): Intent =
                super.createIntent(context, input).apply {
                    putExtra(Intent.EXTRA_LOCAL_ONLY, false)
                }
        }
    ) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        when (pendingPickTarget) {
            PickTarget.CHAT -> uris.forEach { vm.addAttachmentFromUri(it) }
            PickTarget.EXPLORER -> vm.uploadFilesToExplorer(uris)
        }
    }

    private val pickFolderTreeForImport = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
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
        }
    }

    private val pickSafDirectory = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            vm.setSafFolderUri(uri)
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
        awaitingSystemPickerState.value = false
        uri?.let { vm.exportCurrentSessionMarkdown(it) }
    }

    private val createZipBackup = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        awaitingSystemPickerState.value = false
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
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            vm.exportSessionsMarkdownToFolder(uri, ids)
        }
    }

    private val pickZipRestore = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.importAllArchiveZip(it) } }

    private val requestAudioPerm = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.toggleVoiceRecording()
        else vm.showToast(getString(R.string.perm_mic_required))
    }

    private fun createTempCameraUri(prefix: String, ext: String): Uri? = runCatching {
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "${prefix}_${stamp}.${ext}")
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

    private fun executeQuickAction(action: EdgeQuickAction) {
        val cfg = vm.edgeWorkspaceConfig.value
        when (action) {
            EdgeQuickAction.VOICE_INPUT -> {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    vm.toggleVoiceRecording()
                } else {
                    requestAudioPerm.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            EdgeQuickAction.STOP_AGENT -> vm.stopAgent()
            EdgeQuickAction.NEW_CHAT -> vm.createNewSession()
            EdgeQuickAction.TOGGLE_TURBO -> vm.toggleAgentBrowserTurbo()
            EdgeQuickAction.TOGGLE_AUTO_SPEAK -> vm.cycleAutoSpeakMode()
            EdgeQuickAction.STOP_TTS -> vm.stopSpeaking()
            EdgeQuickAction.COMPACT_CONTEXT -> vm.compactContextNow()
            EdgeQuickAction.TOGGLE_TICKER -> vm.toggleAiTicker()
            EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> vm.setEdgeLayoutLocked(!cfg.layoutLocked)
            EdgeQuickAction.OPEN_CHAT -> openOrAddModuleWindow(EdgeModuleType.CHAT, getString(R.string.nav_chat))
            EdgeQuickAction.OPEN_FILES -> openOrAddModuleWindow(EdgeModuleType.FILES, getString(R.string.nav_files))
            EdgeQuickAction.OPEN_TERMINAL -> openOrAddModuleWindow(EdgeModuleType.TERMINAL, getString(R.string.nav_terminal))
            EdgeQuickAction.OPEN_BROWSER -> openOrAddModuleWindow(EdgeModuleType.BROWSER, getString(R.string.nav_browser))
            EdgeQuickAction.OPEN_SETTINGS -> openOrAddModuleWindow(EdgeModuleType.APP_SCREEN_PORTAL, getString(R.string.nav_settings))
            EdgeQuickAction.OPEN_SETTINGS_PROVIDERS -> openMainAppSettings("PROVIDERS")
            EdgeQuickAction.OPEN_SETTINGS_MCP -> openMainAppSettings("MCP")
            EdgeQuickAction.OPEN_SETTINGS_VOICE -> openMainAppSettings("VOICE")
            EdgeQuickAction.OPEN_ASSISTANTS -> openOrAddModuleWindow(EdgeModuleType.ASSISTANTS_SKILLS, getString(R.string.chat_menu_assistants))
            EdgeQuickAction.OPEN_SKILLS -> openOrAddModuleWindow(EdgeModuleType.SKILLS_PROMPTS, "Скиллы и инструкции")
            EdgeQuickAction.OPEN_MEMORY -> openOrAddModuleWindow(EdgeModuleType.MEMORY, getString(R.string.chat_menu_memory))
            EdgeQuickAction.EXPORT_BACKUP -> {
                awaitingSystemPickerState.value = true
                createZipBackup.launch("forgemind_backup.zip")
            }
            EdgeQuickAction.EXPORT_MARKDOWN -> {
                awaitingSystemPickerState.value = true
                createMarkdownExport.launch("forgemind_chat.md")
            }
            EdgeQuickAction.OPEN_EDGE_DESIGNER -> openMainAppSettings("EDGE_WORKSPACE")
            EdgeQuickAction.SWITCH_TO_CLASSIC -> {
                vm.saveEdgeWorkspaceConfig(cfg.copy(interfaceMode = AppInterfaceMode.CLASSIC))
                EdgeWorkspaceBridge.closeAll()
                startActivity(Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                })
                finishWithoutAnimation()
            }
            EdgeQuickAction.CLOSE_ALL_WINDOWS -> {
                EdgeWorkspaceBridge.closeAll()
                finishWithoutAnimation()
            }
        }
    }

    private fun openOrAddModuleWindow(module: EdgeModuleType, fallbackTitle: String) {
        val cfg = vm.edgeWorkspaceConfig.value
        val existing = cfg.triggers.firstOrNull { it.quickAction == null && module in it.modules }
        if (existing != null) {
            EdgeWorkspaceBridge.openTriggerWindow(this, existing.id, cfg.allowMultiWindow)
        } else {
            val created = EdgeTriggerConfig(
                id = "ephemeral_${module.name.lowercase()}",
                title = fallbackTitle,
                iconId = EdgeIconCatalog.iconIdForModule(module),
                shape = TriggerShape.EDGE_SLIM_BAR,
                widthDp = 8,
                heightDp = 68,
                windowWidthPercent = 94,
                windowHeightPercent = 74,
                modules = listOf(module)
            )
            vm.saveEdgeWorkspaceConfig(cfg.copy(triggers = cfg.triggers + created))
            EdgeWorkspaceBridge.openTriggerWindow(this, created.id, cfg.allowMultiWindow)
        }
    }

    private fun openMainAppSettings(tabName: String) {
        startActivity(Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
            putExtra(MainActivity.EXTRA_OPEN_SECTION, "SETTINGS")
            putExtra(MainActivity.EXTRA_OPEN_SETTINGS_TAB, tabName)
        })
    }

    private fun finishWithoutAnimation() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onStart() {
        super.onStart()
        EdgeWorkspaceBridge.setStageVisible(true)
    }

    override fun onStop() {
        super.onStop()
        EdgeWorkspaceBridge.setStageVisible(false)
        (application as ForgeMindApp).container.chatDrafts.flushSoon()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        val callbacks = EdgeModuleCallbacks(
            onPickChatAttachments = { pickChatAttachments.launch(arrayOf("*/*")) },
            onPickChatSource = { src -> launchAttachmentPick(src, PickTarget.CHAT) },
            onRequestVoiceRecord = { executeQuickAction(EdgeQuickAction.VOICE_INPUT) },
            onSaveAttachment = { att ->
                if (att.kind == AttachmentKind.IMAGE || InAppDocumentParser.isImageExtension(att.name)) {
                    ChatImageGalleryHelper.triggerDownloadWithToast(
                        context = this,
                        scope = lifecycleScope,
                        source = att.localPath,
                        suggestedName = att.name
                    )
                } else {
                    pendingAttachmentToSave = att
                    createAttachmentSave.launch(att.name)
                }
            },
            onExportMarkdown = { createMarkdownExport.launch("forgemind_chat.md") },
            onExportZip = { createZipBackup.launch("forgemind_backup.zip") },
            onExportSelectedZip = { ids ->
                pendingBatchSessionIds = ids
                createSelectedZipExport.launch("forgemind_chats_${ids.size}.zip")
            },
            onExportSelectedToDeviceFolder = { ids ->
                pendingBatchSessionIds = ids
                pickSelectedMarkdownFolder.launch(null)
            },
            onImportZip = { pickZipRestore.launch(arrayOf("application/zip", "application/octet-stream")) },
            onPickSafFolder = { pickSafDirectory.launch(null) },
            onUploadFileClick = { launchAttachmentPick(AttachmentPickSource.DOCUMENT, PickTarget.EXPLORER) },
            onPickUploadSource = { src -> launchAttachmentPick(src, PickTarget.EXPLORER) },
            onLanguageChanged = { recreate() },
            onExecuteQuickAction = { executeQuickAction(it) },
            onOpenSettingsTabInline = { tab -> openMainAppSettings(tab) },
            onHideToDesktop = {
                EdgeWorkspaceBridge.closeAll()
                finishWithoutAnimation()
            }
        )

        setContent {
            ForgeMindTheme {
                val edgeConfig by vm.edgeWorkspaceConfig.collectAsState()
                val openIds by EdgeWorkspaceBridge.openTriggerIds.collectAsState()
                val pendingEditId by EdgeWorkspaceBridge.pendingEditTriggerId.collectAsState()
                val pendingQuickAction by EdgeWorkspaceBridge.pendingQuickAction.collectAsState()
                val toastMessage by vm.toastMessage.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                var editingTrigger by remember { mutableStateOf<EdgeTriggerConfig?>(null) }
                var isCreatingNew by remember { mutableStateOf(false) }

                LaunchedEffect(pendingQuickAction) {
                    val act = pendingQuickAction ?: return@LaunchedEffect
                    EdgeWorkspaceBridge.consumePendingQuickAction()
                    executeQuickAction(act)
                }

                LaunchedEffect(pendingEditId, edgeConfig.triggers) {
                    val req = pendingEditId
                    if (!req.isNullOrBlank()) {
                        edgeConfig.triggers.firstOrNull { it.id == req }?.let {
                            editingTrigger = it
                            isCreatingNew = false
                        }
                        EdgeWorkspaceBridge.consumePendingEditTriggerId()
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

                val openTriggers = remember(openIds, edgeConfig.triggers) {
                    openIds.mapNotNull { id -> edgeConfig.triggers.firstOrNull { it.id == id } }
                }

                // Auto-dismiss transparent stage when all windows are closed and not editing
                val awaitingSystemPicker by awaitingSystemPickerState
                LaunchedEffect(openTriggers.size, edgeConfig.layoutLocked, editingTrigger, pendingQuickAction, pendingEditId, awaitingSystemPicker) {
                    if (openTriggers.isEmpty() && edgeConfig.layoutLocked && editingTrigger == null &&
                        pendingQuickAction == null && pendingEditId == null && !awaitingSystemPicker
                    ) {
                        finishWithoutAnimation()
                    }
                }

                BackHandler {
                    val top = openTriggers.lastOrNull()
                    if (top != null) {
                        EdgeWorkspaceBridge.closeTrigger(top.id)
                    } else {
                        if (!edgeConfig.layoutLocked) vm.setEdgeLayoutLocked(true)
                        finishWithoutAnimation()
                    }
                }

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                ) {
                    val stageW = constraints.maxWidth.coerceAtLeast(1)
                    val stageH = constraints.maxHeight.coerceAtLeast(1)
                    val density = LocalDensity.current
                    val stageWDp = with(density) { stageW.toDp().value }.roundToInt()
                    val stageHDp = with(density) { stageH.toDp().value }.roundToInt()

                    // Tap on transparent background dismisses windows only when locked (never in edit mode)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                if (!edgeConfig.layoutLocked) Color.Black.copy(alpha = 0.24f)
                                else Color.Transparent
                            )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                if (edgeConfig.layoutLocked) {
                                    EdgeWorkspaceBridge.closeAll()
                                    finishWithoutAnimation()
                                }
                            }
                    )

                    // Render every open frameless window in Z-order
                    openTriggers.forEach { trig ->
                        EdgeFloatingWindowCard(
                            trigger = trig,
                            globalLocked = edgeConfig.layoutLocked,
                            stageWidthPx = stageW,
                            stageHeightPx = stageH,
                            stageWidthDp = stageWDp,
                            stageHeightDp = stageHDp,
                            vm = vm,
                            callbacks = callbacks,
                            onBringToFront = { EdgeWorkspaceBridge.bringToFront(trig.id) },
                            onUpdateTrigger = { updated ->
                                val norm = updated.normalized()
                                vm.saveEdgeWorkspaceConfig(
                                    edgeConfig.copy(
                                        triggers = edgeConfig.triggers.map { if (it.id == norm.id) norm else it }
                                    )
                                )
                            },
                            onToggleLayoutEdit = { vm.setEdgeLayoutLocked(!edgeConfig.layoutLocked) },
                            onOpenEditor = {
                                isCreatingNew = false
                                editingTrigger = trig
                            },
                            onClose = { EdgeWorkspaceBridge.closeTrigger(trig.id) }
                        )
                    }

                    // Bottom floating Edit/Confirm bar visible only during Layout Customization Mode
                    AnimatedVisibility(
                        visible = !edgeConfig.layoutLocked,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp, start = 12.dp, end = 12.dp)
                    ) {
                        Surface(
                            color = ForgeColors.SurfaceCard.copy(alpha = 0.96f),
                            shape = ForgeRadius.ShapeL,
                            border = BorderStroke(1.2.dp, ForgeColors.AccentEmerald.copy(alpha = 0.7f)),
                            shadowElevation = 10.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    FmIcons.LockOpen,
                                    contentDescription = null,
                                    tint = ForgeColors.AccentAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = stringResource(R.string.edge_edit_mode_banner),
                                    fontSize = ForgeType.Caption,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ForgeColors.TextPrimary,
                                    maxLines = 1
                                )
                                OutlinedButton(
                                    onClick = {
                                        isCreatingNew = true
                                        editingTrigger = EdgeTriggerConfig.functionButtonPanelTemplate(edgeConfig.triggers.size)
                                    },
                                    border = BorderStroke(1.dp, ForgeColors.AccentCyan.copy(alpha = 0.65f)),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Icon(FmIcons.Grid, null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("Кнопки", fontSize = ForgeType.Caption, color = ForgeColors.AccentCyan)
                                }
                                OutlinedButton(
                                    onClick = {
                                        isCreatingNew = true
                                        editingTrigger = EdgeTriggerConfig(
                                            id = UUID.randomUUID().toString(),
                                            title = "${getString(R.string.edge_new_window_prefix)} ${edgeConfig.triggers.size + 1}",
                                            iconId = "geo_prism",
                                            shape = TriggerShape.EDGE_TAB,
                                            widthDp = 24,
                                            heightDp = 64,
                                            cornerRadiusDp = 12,
                                            anchor = EdgeAnchor.RIGHT,
                                            edgeOffsetFraction = (0.22f + (edgeConfig.triggers.size % 6) * 0.12f).coerceAtMost(0.88f)
                                        )
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Icon(FmIcons.Add, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text(stringResource(R.string.action_create), fontSize = ForgeType.Caption)
                                }
                                Button(
                                    onClick = { vm.setEdgeLayoutLocked(true) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ForgeColors.AccentEmerald,
                                        contentColor = Color(0xFF0A140F)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Icon(FmIcons.Check, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text(stringResource(R.string.edge_lock_confirm_btn), fontSize = ForgeType.Caption, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    // Fallback in-app ticker if service ticker isn't already drawn globally
                    InAppAiTickerOverlay(vm = vm)

                    ForgeTopDismissibleSnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                }

                editingTrigger?.let { target ->
                    EdgeTriggerEditorDialog(
                        initial = target,
                        isNew = isCreatingNew,
                        onDismiss = { editingTrigger = null },
                        onSave = { saved ->
                            val clean = saved.normalized()
                            val nextTriggers = if (edgeConfig.triggers.any { it.id == clean.id }) {
                                edgeConfig.triggers.map { if (it.id == clean.id) clean else it }
                            } else {
                                edgeConfig.triggers + clean
                            }
                            vm.saveEdgeWorkspaceConfig(edgeConfig.copy(triggers = nextTriggers))
                            // A new button opens its window so its content can be seen; editing an
                            // existing one leaves the windows as they were.
                            if (clean.quickAction == null && isCreatingNew) {
                                EdgeWorkspaceBridge.openTriggerWindow(this@EdgeWorkspaceActivity, clean.id, edgeConfig.allowMultiWindow)
                            }
                            editingTrigger = null
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun EdgeFloatingWindowCard(
    trigger: EdgeTriggerConfig,
    globalLocked: Boolean,
    stageWidthPx: Int,
    stageHeightPx: Int,
    stageWidthDp: Int,
    stageHeightDp: Int,
    vm: MainViewModel,
    callbacks: EdgeModuleCallbacks,
    onBringToFront: () -> Unit,
    onUpdateTrigger: (EdgeTriggerConfig) -> Unit,
    onToggleLayoutEdit: () -> Unit,
    onOpenEditor: () -> Unit,
    onClose: () -> Unit
) {
    val density = LocalDensity.current
    val isLocked = globalLocked || trigger.locked
    var isFullscreen by remember(trigger.id) { mutableStateOf(trigger.presentation == WindowPresentation.FULLSCREEN_OVERLAY) }

    // Safe minimum bounds derived from the actual modules & split layout so content NEVER overflows!
    val (minWDp, minHDp) = remember(trigger.modules, trigger.windowLayout, trigger.customButtonColumns, trigger.showWindowHeader, stageWidthDp, stageHeightDp) {
        EdgeTriggerConfig.computeMinWindowDp(trigger, stageWidthDp, stageHeightDp)
    }
    val minWPx = with(density) { minWDp.dp.toPx() }.coerceAtMost(stageWidthPx.toFloat())
    val minHPx = with(density) { minHDp.dp.toPx() }.coerceAtMost(stageHeightPx.toFloat())

    val initialW = (stageWidthPx * trigger.windowWidthPercent / 100f).coerceIn(minWPx, stageWidthPx.toFloat())
    val initialH = (stageHeightPx * trigger.windowHeightPercent / 100f).coerceIn(minHPx, stageHeightPx.toFloat())
    val initialX = (stageWidthPx * trigger.windowXFraction).coerceIn(0f, (stageWidthPx - initialW).coerceAtLeast(0f))
    val initialY = (stageHeightPx * trigger.windowYFraction).coerceIn(0f, (stageHeightPx - initialH).coerceAtLeast(0f))

    // The box state belongs to this window on this stage. It used to be keyed on the saved percents and on
    // boxW/boxH: every resize frame then recreated boxX/boxY from the saved fractions (the bottom-left
    // corner fought itself) and every drop snapped the window by the whole-percent rounding.
    var boxW by remember(trigger.id, stageWidthPx) { mutableFloatStateOf(initialW) }
    var boxH by remember(trigger.id, stageHeightPx) { mutableFloatStateOf(initialH) }
    var boxX by remember(trigger.id, stageWidthPx) { mutableFloatStateOf(initialX) }
    var boxY by remember(trigger.id, stageHeightPx) { mutableFloatStateOf(initialY) }
    var interacting by remember(trigger.id) { mutableStateOf(false) }
    var splitRatio by remember(trigger.id, trigger.splitRatio) { mutableFloatStateOf(trigger.splitRatio) }
    var selectedTabIndex by remember(trigger.id, trigger.modules.size) { mutableIntStateOf(0) }

    // Geometry saved elsewhere (the editor, another device size) is adopted when it differs by more than
    // the rounding of our own save.
    LaunchedEffect(trigger.windowWidthPercent, trigger.windowHeightPercent, trigger.windowXFraction, trigger.windowYFraction, minWPx, minHPx) {
        if (interacting) return@LaunchedEffect
        val tolX = stageWidthPx / 100f + 1f
        val tolY = stageHeightPx / 100f + 1f
        if (abs(boxW - initialW) > tolX) boxW = initialW
        if (abs(boxH - initialH) > tolY) boxH = initialH
        if (abs(boxX - initialX) > tolX) boxX = initialX
        if (abs(boxY - initialY) > tolY) boxY = initialY
    }

    // Read only inside layout lambdas and gesture callbacks: moving or resizing a window re-places and
    // re-measures it without recomposing the chat, terminal or file list inside, which made it lag.
    val curW: () -> Float = { if (isFullscreen) stageWidthPx.toFloat() else boxW.coerceIn(minWPx, stageWidthPx.toFloat()) }
    val curH: () -> Float = { if (isFullscreen) stageHeightPx.toFloat() else boxH.coerceIn(minHPx, stageHeightPx.toFloat()) }
    val narrowLimitPx = with(density) { 320.dp.toPx() }
    val isNarrowWindow by remember(narrowLimitPx, stageWidthPx, minWPx) { derivedStateOf { curW() < narrowLimitPx } }
    val latestTrigger by rememberUpdatedState(trigger)
    val latestOnUpdateTrigger by rememberUpdatedState(onUpdateTrigger)

    val accentColor = remember(trigger.colorHex) {
        runCatching { Color(android.graphics.Color.parseColor(trigger.colorHex)) }.getOrDefault(ForgeColors.AccentText)
    }
    val bgBaseColor = remember(trigger.windowBgHex) {
        runCatching { Color(android.graphics.Color.parseColor(trigger.windowBgHex)) }.getOrDefault(ForgeColors.SurfaceDark)
    }
    val cornerDp = if (isFullscreen) 0.dp else trigger.windowCornerRadiusDp.dp
    val showFramelessChrome = trigger.frameless && isLocked && !trigger.showWindowHeader

    fun persistGeometry() {
        interacting = false
        val nextWPct = ((boxW / stageWidthPx.toFloat()) * 100f).roundToInt().coerceIn(30, 100)
        val nextHPct = ((boxH / stageHeightPx.toFloat()) * 100f).roundToInt().coerceIn(22, 98)
        val nextXFrac = (boxX / stageWidthPx.toFloat()).coerceIn(0f, 0.92f)
        val nextYFrac = (boxY / stageHeightPx.toFloat()).coerceIn(0f, 0.88f)
        latestOnUpdateTrigger(
            latestTrigger.copy(
                windowWidthPercent = nextWPct,
                windowHeightPercent = nextHPct,
                windowXFraction = nextXFrac,
                windowYFraction = nextYFrac,
                splitRatio = splitRatio.coerceIn(0.25f, 0.75f)
            )
        )
    }

    Surface(
        color = bgBaseColor.copy(alpha = trigger.windowAlpha),
        shape = RoundedCornerShape(cornerDp),
        border = when {
            !isLocked -> BorderStroke(1.8.dp, ForgeColors.AccentEmerald.copy(alpha = 0.85f))
            isFullscreen || showFramelessChrome -> null
            else -> BorderStroke(1.dp, ForgeColors.BorderSubtle.copy(alpha = 0.75f))
        },
        shadowElevation = if (isFullscreen) 0.dp else 14.dp,
        modifier = Modifier
            .offset {
                if (isFullscreen) IntOffset.Zero else IntOffset(
                    boxX.coerceIn(0f, (stageWidthPx - curW()).coerceAtLeast(0f)).roundToInt(),
                    boxY.coerceIn(0f, (stageHeightPx - curH()).coerceAtLeast(0f)).roundToInt()
                )
            }
            .layout { measurable, _ ->
                val w = curW().roundToInt()
                val h = curH().roundToInt()
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(w, h) { placeable.place(0, 0) }
            }
            .clip(RoundedCornerShape(cornerDp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onBringToFront() }
    ) {
        Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Ultra-sleek top bar (drag handle in edit mode, minimal controls when locked)
                if (!showFramelessChrome) {
                    val dragModifier = if (!isLocked && !isFullscreen) {
                        Modifier.pointerInput(trigger.id, stageWidthPx, stageHeightPx, minWPx, minHPx) {
                            detectDragGestures(
                                onDragStart = { interacting = true; onBringToFront() },
                                onDragEnd = { persistGeometry() },
                                onDragCancel = { persistGeometry() }
                            ) { change, dragAmount ->
                                change.consume()
                                boxX = (boxX + dragAmount.x).coerceIn(0f, (stageWidthPx - curW()).coerceAtLeast(0f))
                                boxY = (boxY + dragAmount.y).coerceIn(0f, (stageHeightPx - curH()).coerceAtLeast(0f))
                            }
                        }
                    } else Modifier

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (!isLocked) 34.dp else 28.dp)
                            .background(ForgeColors.SurfaceDark.copy(alpha = 0.92f))
                            .then(dragModifier)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (!isLocked) {
                            Icon(
                                FmIcons.DragHandle,
                                contentDescription = null,
                                tint = ForgeColors.AccentEmerald,
                                modifier = Modifier.size(15.dp)
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(accentColor)
                            )
                        }

                        // Compact module tab strip directly inside the slim bar when in TABS mode with 2+ modules
                        if (trigger.modules.size > 1 && trigger.windowLayout == WindowSplitLayout.TABS) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                trigger.modules.forEachIndexed { idx, mod ->
                                    val active = idx == selectedTabIndex.coerceIn(0, trigger.modules.lastIndex)
                                    Surface(
                                        color = if (active) accentColor.copy(alpha = 0.22f) else Color.Transparent,
                                        shape = ForgeRadius.ShapeXS,
                                        modifier = Modifier
                                            .clip(ForgeRadius.ShapeXS)
                                            .clickable { selectedTabIndex = idx }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Icon(
                                                EdgeIconCatalog.composeIconForModule(mod),
                                                contentDescription = null,
                                                tint = if (active) accentColor else ForgeColors.TextSecondary,
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Text(
                                                text = edgeModuleShortTitle(mod),
                                                fontSize = ForgeType.Caption,
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (active) ForgeColors.TextPrimary else ForgeColors.TextSecondary,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = trigger.title,
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        // Quick split-layout cycle button (always visible when 2+ modules exist: tap again to switch Vertical <-> Horizontal <-> Grid <-> Tabs!)
                        if (trigger.modules.size > 1) {
                            val layoutIcon = when (trigger.windowLayout) {
                                WindowSplitLayout.TABS -> FmIcons.Tabs
                                WindowSplitLayout.SPLIT_HORIZONTAL -> FmIcons.SplitV
                                WindowSplitLayout.SPLIT_VERTICAL -> FmIcons.SplitH
                                WindowSplitLayout.GRID -> FmIcons.Grid
                            }
                            TinyWindowButton(
                                icon = layoutIcon,
                                tint = ForgeColors.AccentCyan,
                                onClick = {
                                    val cycle = listOf(
                                        WindowSplitLayout.SPLIT_VERTICAL,
                                        WindowSplitLayout.SPLIT_HORIZONTAL,
                                        WindowSplitLayout.GRID,
                                        WindowSplitLayout.TABS
                                    )
                                    val next = cycle[(cycle.indexOf(trigger.windowLayout) + 1) % cycle.size]
                                    onUpdateTrigger(trigger.copy(windowLayout = next))
                                }
                            )
                        }

                        if (!isLocked) {
                            TinyWindowButton(
                                icon = FmIcons.Edit,
                                tint = ForgeColors.AccentText,
                                onClick = onOpenEditor
                            )
                        }

                        TinyWindowButton(
                            icon = if (isLocked) FmIcons.Lock else FmIcons.LockOpen,
                            tint = if (isLocked) ForgeColors.TextTertiary else ForgeColors.AccentEmerald,
                            onClick = onToggleLayoutEdit
                        )

                        TinyWindowButton(
                            icon = if (isFullscreen) FmIcons.Collapse else FmIcons.Expand,
                            tint = ForgeColors.TextSecondary,
                            onClick = { isFullscreen = !isFullscreen }
                        )

                        TinyWindowButton(
                            icon = FmIcons.Close,
                            tint = ForgeColors.DangerRed,
                            onClick = onClose
                        )
                    }
                }

                // Body: single module, tabs, horizontal split (Left + Right), vertical split (Top + Bottom), or Grid!
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clipToBounds()
                ) {
                    val mods = trigger.modules.ifEmpty { listOf(EdgeModuleType.CHAT) }
                    val hasWideFullModule = mods.any {
                        it == EdgeModuleType.CHAT || it == EdgeModuleType.FILES ||
                            it == EdgeModuleType.BROWSER || it == EdgeModuleType.APP_SCREEN_PORTAL
                    }
                    val effectiveLayout = when {
                        mods.size <= 1 -> WindowSplitLayout.TABS
                        trigger.windowLayout == WindowSplitLayout.SPLIT_HORIZONTAL && isNarrowWindow && hasWideFullModule ->
                            WindowSplitLayout.SPLIT_VERTICAL
                        else -> trigger.windowLayout
                    }

                    when (effectiveLayout) {
                        WindowSplitLayout.TABS -> {
                            val activeMod = mods[selectedTabIndex.coerceIn(0, mods.lastIndex)]
                            EdgeModuleSurface(
                                module = activeMod,
                                trigger = trigger,
                                vm = vm,
                                callbacks = callbacks,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        WindowSplitLayout.SPLIT_HORIZONTAL -> {
                            var rightSubIndex by remember(trigger.id, mods.size) { mutableIntStateOf(0) }
                            val rightMods = mods.drop(1)
                            val clampedRatio = splitRatio.coerceIn(0.28f, 0.72f)
                            Row(modifier = Modifier.fillMaxSize().clipToBounds()) {
                                Box(
                                    modifier = Modifier
                                        .weight(clampedRatio)
                                        .fillMaxHeight()
                                        .clipToBounds()
                                ) {
                                    EdgeModuleSurface(
                                        module = mods[0],
                                        trigger = trigger,
                                        vm = vm,
                                        callbacks = callbacks
                                    )
                                }

                                // Draggable split divider (interactive in edit mode, crisp hairline when locked)
                                Box(
                                    modifier = Modifier
                                        .width(if (!isLocked) 10.dp else 1.5.dp)
                                        .fillMaxHeight()
                                        .background(
                                            if (!isLocked) ForgeColors.AccentEmerald.copy(alpha = 0.28f)
                                            else ForgeColors.BorderSubtle
                                        )
                                        .then(
                                            if (!isLocked) {
                                                Modifier.pointerInput(trigger.id, stageWidthPx, minWPx) {
                                                    detectDragGestures(
                                                        onDragStart = { interacting = true },
                                                        onDragEnd = { persistGeometry() },
                                                        onDragCancel = { persistGeometry() }
                                                    ) { change, drag ->
                                                        change.consume()
                                                        val delta = drag.x / curW().coerceAtLeast(1f)
                                                        splitRatio = (splitRatio + delta).coerceIn(0.28f, 0.72f)
                                                    }
                                                }
                                            } else Modifier
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (!isLocked) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.dp)
                                                .height(34.dp)
                                                .clip(CircleShape)
                                                .background(ForgeColors.AccentEmerald)
                                        )
                                    }
                                }

                                Column(
                                    modifier = Modifier
                                        .weight(1f - clampedRatio)
                                        .fillMaxHeight()
                                        .clipToBounds()
                                ) {
                                    if (rightMods.size > 1) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(ForgeColors.SurfaceDark)
                                                .horizontalScroll(rememberScrollState())
                                                .padding(horizontal = 4.dp, vertical = 3.dp),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            rightMods.forEachIndexed { idx, rm ->
                                                val sel = idx == rightSubIndex.coerceIn(0, rightMods.lastIndex)
                                                Text(
                                                    text = edgeModuleShortTitle(rm),
                                                    fontSize = ForgeType.Caption,
                                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (sel) accentColor else ForgeColors.TextSecondary,
                                                    modifier = Modifier
                                                        .clip(ForgeRadius.ShapeXS)
                                                        .background(if (sel) accentColor.copy(alpha = 0.18f) else Color.Transparent)
                                                        .clickable { rightSubIndex = idx }
                                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                    Box(modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                                        EdgeModuleSurface(
                                            module = rightMods[rightSubIndex.coerceIn(0, rightMods.lastIndex)],
                                            trigger = trigger,
                                            vm = vm,
                                            callbacks = callbacks
                                        )
                                    }
                                }
                            }
                        }

                        WindowSplitLayout.SPLIT_VERTICAL -> {
                            var bottomSubIndex by remember(trigger.id, mods.size) { mutableIntStateOf(0) }
                            val bottomMods = mods.drop(1)
                            val clampedRatio = splitRatio.coerceIn(0.28f, 0.72f)
                            Column(modifier = Modifier.fillMaxSize().clipToBounds()) {
                                Box(
                                    modifier = Modifier
                                        .weight(clampedRatio)
                                        .fillMaxWidth()
                                        .clipToBounds()
                                ) {
                                    EdgeModuleSurface(
                                        module = mods[0],
                                        trigger = trigger,
                                        vm = vm,
                                        callbacks = callbacks
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(if (!isLocked) 10.dp else 1.5.dp)
                                        .background(
                                            if (!isLocked) ForgeColors.AccentEmerald.copy(alpha = 0.28f)
                                            else ForgeColors.BorderSubtle
                                        )
                                        .then(
                                            if (!isLocked) {
                                                Modifier.pointerInput(trigger.id, stageHeightPx, minHPx) {
                                                    detectDragGestures(
                                                        onDragStart = { interacting = true },
                                                        onDragEnd = { persistGeometry() },
                                                        onDragCancel = { persistGeometry() }
                                                    ) { change, drag ->
                                                        change.consume()
                                                        val delta = drag.y / curH().coerceAtLeast(1f)
                                                        splitRatio = (splitRatio + delta).coerceIn(0.28f, 0.72f)
                                                    }
                                                }
                                            } else Modifier
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (!isLocked) {
                                        Box(
                                            modifier = Modifier
                                                .width(36.dp)
                                                .height(3.dp)
                                                .clip(CircleShape)
                                                .background(ForgeColors.AccentEmerald)
                                        )
                                    }
                                }

                                Column(
                                    modifier = Modifier
                                        .weight(1f - clampedRatio)
                                        .fillMaxWidth()
                                        .clipToBounds()
                                ) {
                                    if (bottomMods.size > 1) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(ForgeColors.SurfaceDark)
                                                .horizontalScroll(rememberScrollState())
                                                .padding(horizontal = 4.dp, vertical = 3.dp),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            bottomMods.forEachIndexed { idx, bm ->
                                                val sel = idx == bottomSubIndex.coerceIn(0, bottomMods.lastIndex)
                                                Text(
                                                    text = edgeModuleShortTitle(bm),
                                                    fontSize = ForgeType.Caption,
                                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (sel) accentColor else ForgeColors.TextSecondary,
                                                    modifier = Modifier
                                                        .clip(ForgeRadius.ShapeXS)
                                                        .background(if (sel) accentColor.copy(alpha = 0.18f) else Color.Transparent)
                                                        .clickable { bottomSubIndex = idx }
                                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                    Box(modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                                        EdgeModuleSurface(
                                            module = bottomMods[bottomSubIndex.coerceIn(0, bottomMods.lastIndex)],
                                            trigger = trigger,
                                            vm = vm,
                                            callbacks = callbacks
                                        )
                                    }
                                }
                            }
                        }

                        WindowSplitLayout.GRID -> {
                            val gridRows = remember(mods) { mods.chunked(2) }
                            Column(
                                modifier = Modifier.fillMaxSize().clipToBounds(),
                                verticalArrangement = Arrangement.spacedBy(1.5.dp)
                            ) {
                                gridRows.forEach { rowMods ->
                                    Row(
                                        modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                                        horizontalArrangement = Arrangement.spacedBy(1.5.dp)
                                    ) {
                                        rowMods.forEach { mod ->
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                                    .border(0.5.dp, ForgeColors.BorderSubtle.copy(alpha = 0.6f))
                                                    .clipToBounds()
                                            ) {
                                                EdgeModuleSurface(
                                                    module = mod,
                                                    trigger = trigger,
                                                    vm = vm,
                                                    callbacks = callbacks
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

            // Ultra-minimal floating corner pill in 100% frameless locked mode (when header is hidden)
            if (showFramelessChrome) {
                Surface(
                    color = ForgeColors.SurfaceDark.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(bottomStart = 12.dp),
                    modifier = Modifier.align(Alignment.TopEnd)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (trigger.modules.size > 1) {
                            val layoutIcon = when (trigger.windowLayout) {
                                WindowSplitLayout.TABS -> FmIcons.Tabs
                                WindowSplitLayout.SPLIT_HORIZONTAL -> FmIcons.SplitV
                                WindowSplitLayout.SPLIT_VERTICAL -> FmIcons.SplitH
                                WindowSplitLayout.GRID -> FmIcons.Grid
                            }
                            TinyWindowButton(layoutIcon, ForgeColors.AccentCyan) {
                                val cycle = listOf(
                                    WindowSplitLayout.SPLIT_VERTICAL,
                                    WindowSplitLayout.SPLIT_HORIZONTAL,
                                    WindowSplitLayout.GRID,
                                    WindowSplitLayout.TABS
                                )
                                val next = cycle[(cycle.indexOf(trigger.windowLayout) + 1) % cycle.size]
                                onUpdateTrigger(trigger.copy(windowLayout = next))
                            }
                        }
                        TinyWindowButton(FmIcons.Lock, ForgeColors.TextTertiary, onToggleLayoutEdit)
                        TinyWindowButton(
                            if (isFullscreen) FmIcons.Collapse else FmIcons.Expand,
                            ForgeColors.TextSecondary
                        ) { isFullscreen = !isFullscreen }
                        TinyWindowButton(FmIcons.Close, ForgeColors.DangerRed, onClose)
                    }
                }
            }

            // Live resize corners in edit mode only, clamped to [minWPx, minHPx] so content never clips.
            // Each corner has a 44 dp touch target around a small visible tab, and reports its screen
            // rectangle so edge buttons lying over it let the touch through instead of opening a window.
            if (!isLocked && !isFullscreen) {
                val hostView = LocalView.current
                DisposableEffect(trigger.id) {
                    onDispose { EdgeWorkspaceBridge.clearWindowTouchZones(trigger.id) }
                }
                fun Modifier.touchZone(name: String): Modifier = onGloballyPositioned { coords ->
                    val b = coords.boundsInWindow()
                    val loc = IntArray(2)
                    hostView.getLocationOnScreen(loc)
                    EdgeWorkspaceBridge.setWindowTouchZone(
                        "${trigger.id}/$name",
                        android.graphics.Rect(
                            loc[0] + b.left.roundToInt(), loc[1] + b.top.roundToInt(),
                            loc[0] + b.right.roundToInt(), loc[1] + b.bottom.roundToInt()
                        )
                    )
                }

                // Bottom-right: grows to the right and down.
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(44.dp)
                        .touchZone("resize_br")
                        .pointerInput(trigger.id, minWPx, minHPx, stageWidthPx, stageHeightPx) {
                            detectDragGestures(
                                onDragStart = { interacting = true; onBringToFront() },
                                onDragEnd = { persistGeometry() },
                                onDragCancel = { persistGeometry() }
                            ) { change, drag ->
                                change.consume()
                                val maxW = (stageWidthPx - boxX).coerceAtLeast(minWPx)
                                val maxH = (stageHeightPx - boxY).coerceAtLeast(minHPx)
                                boxW = (boxW + drag.x).coerceIn(minWPx, maxW)
                                boxH = (boxH + drag.y).coerceIn(minHPx, maxH)
                            }
                        },
                    contentAlignment = Alignment.BottomEnd
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(topStart = 12.dp))
                            .background(ForgeColors.AccentEmerald.copy(alpha = 0.85f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            FmIcons.Expand,
                            contentDescription = null,
                            tint = Color(0xFF0A140F),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                // Bottom-left: moves the left edge, keeps the right edge in place, grows down.
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .size(44.dp)
                        .touchZone("resize_bl")
                        .pointerInput(trigger.id, minWPx, minHPx, stageWidthPx, stageHeightPx) {
                            detectDragGestures(
                                onDragStart = { interacting = true; onBringToFront() },
                                onDragEnd = { persistGeometry() },
                                onDragCancel = { persistGeometry() }
                            ) { change, drag ->
                                change.consume()
                                val rightEdge = boxX + boxW
                                val nextX = (boxX + drag.x).coerceIn(0f, (rightEdge - minWPx).coerceAtLeast(0f))
                                boxW = (rightEdge - nextX).coerceIn(minWPx, stageWidthPx.toFloat())
                                boxX = nextX
                                val maxH = (stageHeightPx - boxY).coerceAtLeast(minHPx)
                                boxH = (boxH + drag.y).coerceIn(minHPx, maxH)
                            }
                        },
                    contentAlignment = Alignment.BottomStart
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(topEnd = 12.dp))
                            .background(ForgeColors.AccentEmerald.copy(alpha = 0.85f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            FmIcons.Expand,
                            contentDescription = null,
                            tint = Color(0xFF0A140F),
                            modifier = Modifier.size(14.dp).graphicsLayer { scaleX = -1f }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TinyWindowButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(14.dp)
        )
    }
}

@Composable
private fun edgeModuleShortTitle(module: EdgeModuleType): String = when (module) {
    EdgeModuleType.CHAT -> stringResource(R.string.nav_chat)
    EdgeModuleType.MODEL_SWITCHER -> stringResource(R.string.edge_mod_models)
    EdgeModuleType.MCP_PLUGINS -> "MCP"
    EdgeModuleType.ASSISTANTS_SKILLS -> "Профили"
    EdgeModuleType.SKILLS_PROMPTS -> "Скиллы"
    EdgeModuleType.MEMORY -> stringResource(R.string.chat_menu_memory)
    EdgeModuleType.AGENT_CONTROL -> stringResource(R.string.edge_mod_agent)
    EdgeModuleType.TERMINAL -> stringResource(R.string.nav_terminal)
    EdgeModuleType.QUICK_SETTINGS -> stringResource(R.string.edge_mod_quick)
    EdgeModuleType.FILES -> stringResource(R.string.nav_files)
    EdgeModuleType.BROWSER -> stringResource(R.string.nav_browser)
    EdgeModuleType.CUSTOM_BUTTONS -> stringResource(R.string.edge_mod_buttons)
    EdgeModuleType.APP_SCREEN_PORTAL -> stringResource(R.string.nav_settings)
}
