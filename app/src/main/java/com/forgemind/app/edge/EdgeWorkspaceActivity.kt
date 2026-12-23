package com.forgemind.app.edge

import kotlinx.coroutines.ensureActive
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.boundsInParent
import kotlin.math.hypot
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
import com.forgemind.app.ui.AppSection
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Offset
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
    private var pendingMarkdownExportSessionId: String? = null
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
            override fun createIntent(context: Context, input: Array<String>): Intent =
                super.createIntent(context, input).apply {
                    putExtra(Intent.EXTRA_LOCAL_ONLY, false)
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
        awaitingSystemPickerState.value = false
        val sid = pendingMarkdownExportSessionId
        pendingMarkdownExportSessionId = null
        uri?.let { vm.exportCurrentSessionMarkdown(it, sid) }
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
        awaitingSystemPickerState.value = false
        val ids = pendingBatchSessionIds
        pendingBatchSessionIds = emptySet()
        if (uri != null && ids.isNotEmpty()) {
            vm.exportSelectedArchiveZip(uri, ids)
        }
    }

    private val pickSelectedMarkdownFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        awaitingSystemPickerState.value = false
        val ids = pendingBatchSessionIds
        pendingBatchSessionIds = emptySet()
        if (uri != null && ids.isNotEmpty()) {
            vm.exportSessionsMarkdownToFolder(uri, ids)
        }
    }

    private val pickZipRestore = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        awaitingSystemPickerState.value = false
        uri?.let { vm.importAllArchiveZip(it) }
    }

    private val requestAudioPerm = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            vm.toggleVoiceRecording(isWindowed = true)
        } else {
            vm.showToast(getString(R.string.perm_mic_required))
            if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                runCatching {
                    startActivity(
                        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", packageName, null)
                        }
                    )
                }
            }
        }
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

    private fun executeQuickControl(binding: com.forgemind.app.data.model.QuickControlBinding) {
        com.forgemind.app.quickcontrols.QuickControlActions.speechConnectionId(binding.id)?.let {
            vm.selectSpeechConnection(it)
            return
        }
        val legacy = com.forgemind.app.quickcontrols.QuickControlActions.legacy(binding.id)
        val mcp = com.forgemind.app.quickcontrols.QuickControlActions.mcpServerId(binding.id)
        val spec = com.forgemind.app.quickcontrols.QuickSettingSchema.find(binding.id)
        when {
            legacy != null -> executeQuickAction(legacy)
            mcp != null -> vm.toggleQuickMcpServer(mcp)
            spec?.kind == com.forgemind.app.quickcontrols.QuickSettingKind.BOOLEAN -> vm.toggleQuickSetting(binding)
            com.forgemind.app.quickcontrols.QuickChatAction.fromId(binding.id) != null -> {
                openOrAddModuleWindow(EdgeModuleType.CHAT, getString(R.string.nav_chat))
                vm.requestQuickChatAction(binding, windowed = true)
            }
            spec != null || com.forgemind.app.quickcontrols.SpeechQuickField.parse(binding.id)!=null -> {
                val existing = vm.edgeWorkspaceConfig.value.triggers.firstOrNull { it.quickControl == binding }
                val trigger = existing ?: com.forgemind.app.quickcontrols.QuickControlActions.newTrigger(
                    binding, if(spec!=null) com.forgemind.app.quickcontrols.QuickControlLabels.title(spec, resources.configuration.locales[0].language == "ru") else getString(R.string.speech_connections_title)
                ).copy(showEdgeButton = false)
                if (existing == null) vm.updateEdgeWorkspaceConfig { it.copy(triggers = it.triggers + trigger) }
                EdgeWorkspaceBridge.toggleTriggerWindow(this, trigger.id, vm.edgeWorkspaceConfig.value.allowMultiWindow)
            }
            else -> vm.showToast("Кнопка недоступна. Измените её привязку.")
        }
    }

    private fun executeQuickAction(action: EdgeQuickAction) {
        val cfg = vm.edgeWorkspaceConfig.value
        when (action) {
            EdgeQuickAction.VOICE_INPUT -> {
                val alreadyActive = vm.isRecording.value
                if (alreadyActive || ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    vm.toggleVoiceRecording(isWindowed = true)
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
            EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> {
                vm.updateEdgeWorkspaceConfig { it.copy(buttonsCollapsed = !it.buttonsCollapsed) }
            }
            EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> {
                val nextLocked = !cfg.layoutLocked
                vm.updateEdgeWorkspaceConfig {
                    it.copy(
                        layoutLocked = nextLocked,
                        buttonsCollapsed = if (!nextLocked) false else it.buttonsCollapsed
                    )
                }
            }
            EdgeQuickAction.RECONNECT_ALL_STACK -> vm.runConnectionShortcut(com.forgemind.app.setup.BuiltInConnectionShortcuts.ID_ALL_STACK)
            EdgeQuickAction.RECONNECT_CODING_STACK -> vm.runConnectionShortcut(com.forgemind.app.setup.BuiltInConnectionShortcuts.ID_CODING_TERMUX)
            EdgeQuickAction.RECONNECT_SERVER_STACK -> vm.runConnectionShortcut(com.forgemind.app.setup.BuiltInConnectionShortcuts.ID_REMOTE_SERVER)
            EdgeQuickAction.OPEN_RECONNECT_CENTER -> openOrAddModuleWindow(EdgeModuleType.CONNECTION_CENTER, getString(R.string.settings_tab_reconnect_center))
            EdgeQuickAction.OPEN_PERMISSIONS_RECOVERY -> openSettingsWindow("PERMISSIONS_RECOVERY")
            EdgeQuickAction.OPEN_TERMUX_SETUP -> openSettingsWindow("TERMUX_SETUP")
            EdgeQuickAction.OPEN_CHAT -> openOrAddModuleWindow(EdgeModuleType.CHAT, getString(R.string.nav_chat))
            EdgeQuickAction.OPEN_FILES -> openOrAddModuleWindow(EdgeModuleType.FILES, getString(R.string.nav_files))
            EdgeQuickAction.OPEN_TERMINAL -> openOrAddModuleWindow(EdgeModuleType.TERMINAL, getString(R.string.nav_terminal))
            EdgeQuickAction.OPEN_BROWSER -> openOrAddModuleWindow(EdgeModuleType.BROWSER, getString(R.string.nav_browser))
            EdgeQuickAction.OPEN_SETTINGS -> openSettingsWindow(null)
            EdgeQuickAction.OPEN_SETTINGS_PROVIDERS -> openSettingsWindow("PROVIDERS")
            EdgeQuickAction.OPEN_SETTINGS_MCP -> openSettingsWindow("MCP")
            EdgeQuickAction.OPEN_SETTINGS_VOICE -> openSettingsWindow("VOICE")
            EdgeQuickAction.OPEN_ASSISTANTS -> openOrAddModuleWindow(EdgeModuleType.ASSISTANTS_SKILLS, getString(R.string.chat_menu_assistants))
            EdgeQuickAction.OPEN_SKILLS -> openOrAddModuleWindow(EdgeModuleType.SKILLS_PROMPTS, getString(R.string.edge_mod_skills))
            EdgeQuickAction.OPEN_MEMORY -> openOrAddModuleWindow(EdgeModuleType.MEMORY, getString(R.string.chat_menu_memory))
            EdgeQuickAction.EXPORT_BACKUP -> {
                awaitingSystemPickerState.value = true
                createZipBackup.launch("forgemind_backup.zip")
            }
            EdgeQuickAction.EXPORT_MARKDOWN -> {
                awaitingSystemPickerState.value = true
                pendingMarkdownExportSessionId = vm.currentSessionId.value
                createMarkdownExport.launch("forgemind_chat.md")
            }
            EdgeQuickAction.OPEN_EDGE_DESIGNER -> openSettingsWindow("EDGE_WORKSPACE")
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

    /**
     * "Open X" opens a window that shows only X. It used to open the first window that merely contained
     * X, so "Settings" brought up a window with Memory and Browser tabs as well. Without such a window a
     * stage-only one is made: it has no button on the screen edge.
     */
    private fun openOrAddModuleWindow(module: EdgeModuleType, fallbackTitle: String) {
        val cfg = vm.edgeWorkspaceConfig.value
        val existing = cfg.triggers.firstOrNull {
            it.enabled && it.quickControl == null && it.quickAction == null && it.modules == listOf(module) &&
                (module != EdgeModuleType.APP_SCREEN_PORTAL || it.portalSection == "SETTINGS")
        }
        if (existing != null) {
            EdgeWorkspaceBridge.openTriggerWindow(this, existing.id, cfg.allowMultiWindow)
            return
        }
        val id = "ephemeral_${module.name.lowercase()}"
        val cascade = if (EdgeWorkspaceBridge.openTriggerIds.value.isNotEmpty()) 0.02f else 0f
        val created = EdgeTriggerConfig(
            id = id,
            title = fallbackTitle,
            iconId = EdgeIconCatalog.iconIdForModule(module),
            showEdgeButton = false,
            shape = TriggerShape.EDGE_SLIM_BAR,
            widthDp = 8,
            heightDp = 68,
            presentation = WindowPresentation.FLOATING_WINDOW,
            windowWidthPercent = 94,
            windowHeightPercent = 78,
            windowXFraction = (0.03f + cascade).coerceAtMost(0.08f),
            windowYFraction = (0.08f + cascade).coerceAtMost(0.14f),
            modules = listOf(module),
            portalSection = "SETTINGS"
        )
        vm.updateEdgeWorkspaceConfig { cur ->
            cur.copy(triggers = cur.triggers.filterNot { it.id == id } + created)
        }
        EdgeWorkspaceBridge.openTriggerWindow(this, created.id, cfg.allowMultiWindow)
    }

    /**
     * Opens Settings (optionally jumping directly to [tabName] like "PROVIDERS", "MCP", "VOICE",
     * "EDGE_WORKSPACE") right inside a floating window — never hijacking the screen with Classic mode.
     */
    private fun openSettingsWindow(tabName: String? = null) {
        vm.setPendingSettingsTabOnly(tabName?.takeIf { it.isNotBlank() } ?: "__ROOT__")
        val cfg = vm.edgeWorkspaceConfig.value
        val openIds = EdgeWorkspaceBridge.openTriggerIds.value
        val openSettingsTrigger = openIds.asReversed().firstNotNullOfOrNull { id ->
            cfg.triggers.firstOrNull { tr ->
                tr.id == id &&
                    tr.quickControl == null && tr.quickAction == null &&
                    EdgeModuleType.APP_SCREEN_PORTAL in tr.modules &&
                    tr.portalSection.equals("SETTINGS", ignoreCase = true)
            }
        }
        if (openSettingsTrigger != null) {
            EdgeWorkspaceBridge.openTriggerWindow(this, openSettingsTrigger.id, cfg.allowMultiWindow)
            return
        }
        openOrAddModuleWindow(EdgeModuleType.APP_SCREEN_PORTAL, getString(R.string.nav_settings))
    }

    private fun finishWithoutAnimation() {
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) vm.onChatSurfaceResumed()
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing) return
        activeInstance = this
        EdgeWorkspaceBridge.setStageVisible(true)
    }

    override fun onStop() {
        super.onStop()
        if (activeInstance === this) activeInstance = null
        EdgeWorkspaceBridge.setStageVisible(false)
        (application as ForgeMindApp).container.chatDrafts.flushSoon()
    }

    companion object {
        @Volatile
        private var activeInstance: EdgeWorkspaceActivity? = null

        fun finishActiveAndRemoveTask() {
            val inst = activeInstance ?: return
            inst.runOnUiThread {
                runCatching { inst.finishAndRemoveTask() }
            }
        }

        /**
         * Temporarily marks the transparent windowed-mode stage Activity as non-touchable
         * while an AI Accessibility gesture targets an external app outside ForgeMind's windows,
         * preventing the transparent backdrop from swallowing the tap or dismissing the user's windows.
         */
        suspend fun <T> withStagePassthroughForGesture(block: suspend () -> T): T {
            val caller = kotlinx.coroutines.currentCoroutineContext()
            caller.ensureActive()
            val inst = activeInstance
            val addedFlags = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                runCatching {
                    val win = inst?.window ?: return@runCatching 0
                    val desired = android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    val added = desired and win.attributes.flags.inv()
                    if (added != 0) win.addFlags(added)
                    added
                }.getOrDefault(0)
            }
            return try {
                if (addedFlags != 0) kotlinx.coroutines.delay(25L)
                caller.ensureActive() // A stop before dispatch sends no touch at all.
                block() // Cancellable + bounded by gesture timeout so stop never deadlocks stage flags.
            } finally {
                if (addedFlags != 0) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.Main) {
                        runCatching { inst?.window?.clearFlags(addedFlags) }
                    }
                }
            }
        }

    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (com.forgemind.app.ui.recovery.StorageEntryGate.protect(this)) return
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
            onExportMarkdown = {
                awaitingSystemPickerState.value = true
                pendingMarkdownExportSessionId = vm.currentSessionId.value
                createMarkdownExport.launch("forgemind_chat.md")
            },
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
            onExecuteQuickControl = { executeQuickControl(it) },
            onOpenSettingsTabInline = { tab -> openSettingsWindow(tab) },
            onHideToDesktop = { EdgeWorkspaceBridge.closeAll() }
        )

        setContent {
            ForgeMindTheme {
                com.forgemind.app.ui.components.EditionAccessDialog(vm)
                com.forgemind.app.ui.components.ApiJournalDialog(vm)
                com.forgemind.app.ui.components.TaskPlanDialog(vm)
                com.forgemind.app.ui.screens.chat.ArchiveImportDialog(vm)
                val edgeConfig by vm.edgeWorkspaceConfig.collectAsState()
                val setupProgress by vm.setupWizard.progress.collectAsState()
                val settingsLoaded by vm.settingsLoaded.collectAsState()
                val showSetupWizard = setupProgress.opensAutomatically
                val showButtonsTutorial by EdgeWorkspaceBridge.showButtonsTutorial.collectAsState()
                val openIds by EdgeWorkspaceBridge.openTriggerIds.collectAsState()
                val hiddenForScreenCapture by EdgeWorkspaceBridge.hiddenForScreenCapture.collectAsState()
                val pendingEditId by EdgeWorkspaceBridge.pendingEditTriggerId.collectAsState()
                val pendingQuickAction by EdgeWorkspaceBridge.pendingQuickAction.collectAsState()
                val pendingControl by EdgeWorkspaceBridge.pendingControl.collectAsState()
                LaunchedEffect(pendingControl) {
                    pendingControl?.let { EdgeWorkspaceBridge.consumePendingControl(); executeQuickControl(it) }
                }
                val toastMessage by vm.toastMessage.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                var editingTrigger by remember { mutableStateOf<EdgeTriggerConfig?>(null) }
                var isCreatingNew by remember { mutableStateOf(false) }
                var pendingOpenClassicAfterTutorial by remember { mutableStateOf(false) }

                LaunchedEffect(showButtonsTutorial) {
                    if (showButtonsTutorial && vm.edgeWorkspaceConfig.value.buttonsCollapsed) {
                        vm.updateEdgeWorkspaceConfig { it.copy(buttonsCollapsed = false) }
                    }
                }

                LaunchedEffect(pendingQuickAction) {
                    val act = pendingQuickAction ?: return@LaunchedEffect
                    EdgeWorkspaceBridge.consumePendingQuickAction()
                    executeQuickAction(act)
                }

                // Any in-window navigation (e.g. Chat -> Model Picker -> API Keys, Settings, Browser, Terminal, Files)
                // opens a floating window right here in windowed mode even if there is no edge button for it.
                LaunchedEffect(vm) {
                    vm.navigationRequests.collect { (targetSection, settingsTab) ->
                        if (!EdgeWorkspaceBridge.isStageVisible.value) return@collect
                        when (targetSection) {
                            AppSection.SETTINGS -> openSettingsWindow(settingsTab)
                            AppSection.CHAT -> openOrAddModuleWindow(EdgeModuleType.CHAT, getString(R.string.nav_chat))
                            AppSection.FILES -> openOrAddModuleWindow(EdgeModuleType.FILES, getString(R.string.nav_files))
                            AppSection.TERMINAL -> openOrAddModuleWindow(EdgeModuleType.TERMINAL, getString(R.string.nav_terminal))
                            AppSection.PREVIEW -> openOrAddModuleWindow(EdgeModuleType.BROWSER, getString(R.string.nav_browser))
                        }
                    }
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

                // Retain closing windows until their exit finishes. Stable keys keep chat state alive.
                var retainedWindowIds by remember { mutableStateOf(openIds) }
                val renderedWindowIds = EdgeWindowMotion.renderedIds(retainedWindowIds, openIds)
                val renderedTriggers = renderedWindowIds.mapNotNull { id -> edgeConfig.triggers.firstOrNull { it.id == id } }
                LaunchedEffect(openIds) {
                    retainedWindowIds = renderedWindowIds
                    val scale = kotlin.coroutines.coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor ?: 1f
                    kotlinx.coroutines.delay((EdgeWindowMotion.RETAIN_MS * scale.coerceAtLeast(0f)).toLong())
                    retainedWindowIds = openIds
                }

                // Auto-dismiss transparent stage when all windows are closed and neither wizard nor tutorial is active
                val awaitingSystemPicker by awaitingSystemPickerState
                LaunchedEffect(
                    openIds.size,
                    renderedTriggers.size,
                    edgeConfig.layoutLocked,
                    editingTrigger,
                    pendingQuickAction,
                    pendingControl,
                    pendingEditId,
                    awaitingSystemPicker,
                    showSetupWizard,
                    showButtonsTutorial
                ) {
                    if (openIds.isEmpty() && renderedTriggers.isEmpty() && edgeConfig.layoutLocked && editingTrigger == null &&
                        pendingQuickAction == null && pendingControl == null && pendingEditId == null && !awaitingSystemPicker &&
                        !showSetupWizard && !showButtonsTutorial
                    ) {
                        finishWithoutAnimation()
                    }
                }

                BackHandler(enabled = !showSetupWizard) {
                    if (showButtonsTutorial) {
                        vm.setupWizard.markEdgeTutorialCompleted()
                        EdgeWorkspaceBridge.dismissButtonsTutorial()
                        val reopenClassic = pendingOpenClassicAfterTutorial || EdgeWorkspaceBridge.consumeReopenClassicAfterTutorial()
                        pendingOpenClassicAfterTutorial = false
                        if (reopenClassic) {
                            startActivity(Intent(this@EdgeWorkspaceActivity, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                            })
                        }
                        return@BackHandler
                    }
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
                        .graphicsLayer { alpha = if (hiddenForScreenCapture) 0f else 1f }
                ) {
                    val fullStageW = constraints.maxWidth.coerceAtLeast(1)
                    val fullStageH = constraints.maxHeight.coerceAtLeast(1)

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .displayCutoutPadding()
                    ) {
                        val stageW = constraints.maxWidth.coerceAtLeast(1)
                        val stageH = constraints.maxHeight.coerceAtLeast(1)
                        val density = LocalDensity.current
                        val imeBottomPx = WindowInsets.ime.getBottom(density)
                        val navBottomPx = WindowInsets.navigationBars.getBottom(density)
                        val extraImePx = (imeBottomPx - navBottomPx).coerceAtLeast(0)
                        val visibleStageH = (stageH - extraImePx).coerceAtLeast(1)
                        val stageWDp = with(density) { stageW.toDp().value }.roundToInt()
                        val stageHDp = with(density) { stageH.toDp().value }.roundToInt()

                        // Tap on transparent background dismisses windows only when locked (never in edit/wizard/tutorial)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    when {
                                        showSetupWizard -> Color.Black.copy(alpha = 0.48f)
                                        !edgeConfig.layoutLocked -> Color.Black.copy(alpha = 0.24f)
                                        else -> Color.Transparent
                                    }
                                )
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    if (edgeConfig.layoutLocked && !showSetupWizard && !showButtonsTutorial) {
                                        EdgeWorkspaceBridge.closeAll()
                                    }
                                }
                        )

                        // Render every open frameless window in Z-order (keyed by trigger id so bringToFront never resets drag state)
                        val topTriggerId = openTriggers.lastOrNull()?.id
                        renderedTriggers.forEach { trig ->
                            key(trig.id) {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    com.forgemind.app.ui.components.LocalEdgeWindowIsTop provides (trig.id == topTriggerId)
                                ) {
                                    EdgeFloatingWindowCard(
                                        trigger = trig,
                                        isVisible = trig.id in openIds,
                                        globalLocked = edgeConfig.layoutLocked,
                                        stageWidthPx = stageW,
                                        stageHeightPx = stageH,
                                        visibleStageHeightPx = visibleStageH,
                                        stageWidthDp = stageWDp,
                                        stageHeightDp = stageHDp,
                                        vm = vm,
                                        callbacks = callbacks,
                                        onBringToFront = { EdgeWorkspaceBridge.bringToFront(trig.id) },
                                        onUpdateTrigger = { updated ->
                                            val norm = updated.normalized()
                                            vm.updateEdgeWorkspaceConfig { cur ->
                                                cur.copy(
                                                    triggers = cur.triggers.map { if (it.id == norm.id) norm else it }
                                                )
                                            }
                                        },
                                        onToggleLayoutEdit = { vm.setEdgeLayoutLocked(!edgeConfig.layoutLocked) },
                                        onOpenEditor = {
                                            isCreatingNew = false
                                            editingTrigger = trig
                                        },
                                        onClose = { EdgeWorkspaceBridge.closeTrigger(trig.id) }
                                    )
                                }
                            }
                        }

                        // Setup Wizard right inside the windowed / floating stage!
                        if (showSetupWizard) {
                            Surface(
                                color = ForgeColors.BgDeep,
                                shape = ForgeRadius.ShapeL,
                                border = BorderStroke(1.2.dp, ForgeColors.AccentText.copy(alpha = 0.45f)),
                                shadowElevation = 18.dp,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .imePadding()
                                    .fillMaxWidth(0.96f)
                                    .fillMaxHeight(0.92f)
                            ) {
                                if (settingsLoaded) {
                                    com.forgemind.app.ui.screens.settings.SetupWizardScreen(
                                        vm = vm,
                                        onPickSafFolder = { pickSafDirectory.launch(null) },
                                        onExportZip = {
                                            awaitingSystemPickerState.value = true
                                            createZipBackup.launch("forgemind_backup.zip")
                                        },
                                        onImportZip = {
                                            awaitingSystemPickerState.value = true
                                            pickZipRestore.launch(arrayOf("application/zip", "application/octet-stream"))
                                        },
                                        onLanguageChanged = { recreate() },
                                        onFinished = {
                                            val cfg = vm.edgeWorkspaceConfig.value
                                            val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                                                android.provider.Settings.canDrawOverlays(this@EdgeWorkspaceActivity)
                                            when (cfg.interfaceMode) {
                                                AppInterfaceMode.EDGE_WIDGETS -> {
                                                    if (canOverlay) {
                                                        EdgeWorkspaceBridge.closeAll()
                                                        EdgeWorkspaceService.start(this@EdgeWorkspaceActivity, vm.currentSession.value?.id)
                                                    } else {
                                                        EdgeWorkspaceBridge.dismissButtonsTutorial()
                                                        vm.showToast(getString(R.string.setup_overlay_permission_required_toast))
                                                        startActivity(Intent(this@EdgeWorkspaceActivity, MainActivity::class.java).apply {
                                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                                            putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                                                        })
                                                    }
                                                }
                                                AppInterfaceMode.BOTH -> {
                                                    if (canOverlay) {
                                                        EdgeWorkspaceService.start(this@EdgeWorkspaceActivity, vm.currentSession.value?.id)
                                                        if (EdgeWorkspaceBridge.showButtonsTutorial.value) {
                                                            // Let the user finish the visual buttons tutorial before bringing Classic up
                                                            pendingOpenClassicAfterTutorial = true
                                                            EdgeWorkspaceBridge.closeAll()
                                                        } else {
                                                            startActivity(Intent(this@EdgeWorkspaceActivity, MainActivity::class.java).apply {
                                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                                                putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                                                            })
                                                        }
                                                    } else {
                                                        EdgeWorkspaceBridge.dismissButtonsTutorial()
                                                        vm.showToast(getString(R.string.setup_overlay_permission_required_toast))
                                                        startActivity(Intent(this@EdgeWorkspaceActivity, MainActivity::class.java).apply {
                                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                                            putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                                                        })
                                                    }
                                                }
                                                AppInterfaceMode.CLASSIC -> {
                                                    EdgeWorkspaceBridge.dismissButtonsTutorial()
                                                    EdgeWorkspaceBridge.closeAll()
                                                    EdgeWorkspaceService.stop(this@EdgeWorkspaceActivity)
                                                    startActivity(Intent(this@EdgeWorkspaceActivity, MainActivity::class.java).apply {
                                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                                        putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                                                    })
                                                }
                                            }
                                        }
                                    )
                                } else {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        androidx.compose.material3.CircularProgressIndicator()
                                    }
                                }
                            }
                        }

                        // Bottom floating Edit/Confirm bar visible only during Layout Customization Mode
                    AnimatedVisibility(
                        visible = !edgeConfig.layoutLocked,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .imePadding()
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
                                    Text(stringResource(R.string.edge_new_actions_panel), fontSize = ForgeType.Caption, color = ForgeColors.AccentCyan)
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
                                    Text(stringResource(R.string.edge_new_window), fontSize = ForgeType.Caption)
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

                    // Global RAG / Knowledge & Schedules mounts for Edge multi-window (single host per Activity)
                    com.forgemind.app.ui.screens.chat.KnowledgeManagerDialog(vm)
                    val showSchedulesGlobal by vm.showSchedules.collectAsState()
                    if (showSchedulesGlobal) {
                        com.forgemind.app.ui.screens.chat.SchedulesDialog(vm)
                    }

                    // Human-in-the-loop browser verification handoff banner inside windowed mode
                    if (!showSetupWizard && !showButtonsTutorial) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 6.dp)
                        ) {
                            com.forgemind.app.ui.components.BrowserHumanActionBanner(
                                vm = vm,
                                onOpenTab = { tabId ->
                                    vm.browserController.switchAgentTab(tabId)
                                    vm.browserController.setAgentMode(true)
                                    vm.browserController.clearHumanActionNeeded(tabId)
                                    openOrAddModuleWindow(EdgeModuleType.BROWSER, getString(R.string.nav_browser))
                                }
                            )
                        }
                    }

                    ForgeTopDismissibleSnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                    }

                    // Full-screen interactive coach-mark tutorial with animated arrows aimed at live edge button centers
                    if (!showSetupWizard && showButtonsTutorial) {
                        val liveCenters by EdgeWorkspaceBridge.liveButtonCenters.collectAsState()
                        EdgeButtonsTutorialOverlay(
                            triggers = edgeConfig.triggers,
                            liveButtonCenters = liveCenters,
                            stageWidthPx = fullStageW,
                            stageHeightPx = fullStageH,
                            onOpenChatDemo = {
                                pendingOpenClassicAfterTutorial = false
                                EdgeWorkspaceBridge.clearReopenClassicAfterTutorial()
                                executeQuickAction(EdgeQuickAction.OPEN_CHAT)
                            },
                            onOpenDesigner = {
                                pendingOpenClassicAfterTutorial = false
                                EdgeWorkspaceBridge.clearReopenClassicAfterTutorial()
                                executeQuickAction(EdgeQuickAction.OPEN_EDGE_DESIGNER)
                            },
                            onComplete = {
                                vm.setupWizard.markEdgeTutorialCompleted()
                                EdgeWorkspaceBridge.dismissButtonsTutorial()
                                val reopenClassic = pendingOpenClassicAfterTutorial || EdgeWorkspaceBridge.consumeReopenClassicAfterTutorial()
                                pendingOpenClassicAfterTutorial = false
                                if (reopenClassic) {
                                    startActivity(Intent(this@EdgeWorkspaceActivity, MainActivity::class.java).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                        putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                                    })
                                }
                            }
                        )
                    }
                }

                editingTrigger?.let { target ->
                    EdgeTriggerEditorDialog(
                        initial = target,
                        vm = vm,
                        isNew = isCreatingNew,
                        onDismiss = { editingTrigger = null },
                        onDelete = if (!isCreatingNew && !target.isMasterDock()) ({
                            vm.removeEdgeTrigger(target.id)
                            EdgeWorkspaceBridge.closeTrigger(target.id)
                            editingTrigger = null
                        }) else null,
                        onSave = { saved ->
                            val clean = saved.normalized()
                            vm.updateEdgeWorkspaceConfig { cur ->
                                val nextTriggers = if (cur.triggers.any { it.id == clean.id }) {
                                    cur.triggers.map { if (it.id == clean.id) clean else it }
                                } else {
                                    cur.triggers + clean
                                }
                                cur.copy(triggers = nextTriggers)
                            }
                            // A new button opens its window so its content can be seen; editing an
                            // existing one leaves the windows as they were.
                            if (com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(clean) && isCreatingNew) {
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

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun EdgeFloatingWindowCard(
    trigger: EdgeTriggerConfig,
    isVisible: Boolean,
    globalLocked: Boolean,
    stageWidthPx: Int,
    stageHeightPx: Int,
    visibleStageHeightPx: Int = stageHeightPx,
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
    val windowPresence = remember(trigger.id) { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(isVisible) {
        windowPresence.animateTo(if (isVisible) 1f else 0f,
            androidx.compose.animation.core.tween(if (isVisible) EdgeWindowMotion.ENTER_MS else EdgeWindowMotion.EXIT_MS,
                easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    val isLocked = globalLocked || trigger.locked
    var isFullscreen by rememberSaveable(trigger.id) { mutableStateOf(trigger.presentation == WindowPresentation.FULLSCREEN_OVERLAY) }

    // Safe minimum bounds derived from the actual modules & split layout so content NEVER overflows!
    val (minWDp, minHDp) = remember(trigger.modules, trigger.windowLayout, trigger.customButtonColumns, trigger.showWindowHeader, stageWidthDp, stageHeightDp) {
        EdgeTriggerConfig.computeMinWindowDp(trigger, stageWidthDp, stageHeightDp)
    }
    val minWPx = maxOf(
        with(density) { minWDp.dp.toPx() },
        stageWidthPx * 0.30f
    ).coerceAtMost(stageWidthPx.toFloat())
    val minHPx = maxOf(
        with(density) { minHDp.dp.toPx() },
        stageHeightPx * 0.22f
    ).coerceAtMost(stageHeightPx.toFloat())
    val maxHPx = (stageHeightPx * 0.98f).coerceAtLeast(minHPx)

    val initialBounds = EdgeTriggerLayoutMath.computeWindowInitialBounds(
        widthPercent = trigger.windowWidthPercent,
        heightPercent = trigger.windowHeightPercent,
        xFraction = trigger.windowXFraction,
        yFraction = trigger.windowYFraction,
        stageWidthPx = stageWidthPx,
        stageHeightPx = stageHeightPx,
        minWPx = minWPx,
        minHPx = minHPx,
        maxHPx = maxHPx
    )

    // The box state belongs to this window on this stage. Keeping exact pixel position across drops
    // prevents any grid-like snapping or spring-back when our own async save echoes back.
    var boxW by remember(trigger.id, stageWidthPx) { mutableFloatStateOf(initialBounds.w) }
    var boxH by remember(trigger.id, stageHeightPx) { mutableFloatStateOf(initialBounds.h) }
    var boxX by remember(trigger.id, stageWidthPx) { mutableFloatStateOf(initialBounds.x) }
    var boxY by remember(trigger.id, stageHeightPx) { mutableFloatStateOf(initialBounds.y) }
    var interacting by remember(trigger.id) { mutableStateOf(false) }
    val currentGeom = EdgeTriggerLayoutMath.WindowGeometrySnapshot(
        widthPercent = trigger.windowWidthPercent,
        heightPercent = trigger.windowHeightPercent,
        xFraction = trigger.windowXFraction,
        yFraction = trigger.windowYFraction
    )
    var lastObservedGeom by remember(trigger.id, stageWidthPx, stageHeightPx) { mutableStateOf(currentGeom) }
    val pendingSelfGeoms = remember(trigger.id, stageWidthPx, stageHeightPx) {
        ArrayDeque<EdgeTriggerLayoutMath.WindowGeometrySnapshot>()
    }
    var lastSelfSaveMs by remember(trigger.id, stageWidthPx, stageHeightPx) { mutableStateOf(0L) }
    var splitRatio by remember(trigger.id, trigger.splitRatio) { mutableFloatStateOf(trigger.splitRatio) }
    var selectedTabIndex by rememberSaveable(trigger.id, trigger.modules.size) { mutableIntStateOf(0) }
    val pendingSettingsTab by vm.pendingSettingsTab.collectAsState()
    LaunchedEffect(pendingSettingsTab, trigger.id, trigger.modules) {
        if (!pendingSettingsTab.isNullOrBlank() &&
            trigger.portalSection.equals("SETTINGS", ignoreCase = true)
        ) {
            val portalIdx = trigger.modules.indexOf(EdgeModuleType.APP_SCREEN_PORTAL)
            if (portalIdx >= 0 && selectedTabIndex != portalIdx) {
                selectedTabIndex = portalIdx
            }
        }
    }

    // Adopt geometry saved externally (e.g. via the editor dialog), never snapping back on our own save echoes.
    LaunchedEffect(currentGeom, minWPx, minHPx) {
        if (interacting) return@LaunchedEffect
        if (currentGeom == lastObservedGeom) return@LaunchedEffect
        lastObservedGeom = currentGeom
        val matchIdx = pendingSelfGeoms.indexOfFirst { currentGeom.matches(it) }
        if (matchIdx >= 0) {
            repeat(matchIdx + 1) { pendingSelfGeoms.removeFirst() }
            return@LaunchedEffect
        }
        if (pendingSelfGeoms.isNotEmpty() && (System.currentTimeMillis() - lastSelfSaveMs) < 1500L) {
            return@LaunchedEffect
        }
        pendingSelfGeoms.clear()
        boxW = initialBounds.w
        boxH = initialBounds.h
        boxX = initialBounds.x
        boxY = initialBounds.y
    }

    // Read only inside layout lambdas and gesture callbacks: moving or resizing a window re-places and
    // re-measures it without recomposing the chat, terminal or file list inside, which made it lag.
    // Clamp visually to visibleStageHeightPx when the IME opens without mutating saved boxH / windowHeightPercent.
    val latestStageW by rememberUpdatedState(stageWidthPx)
    val latestStageH by rememberUpdatedState(stageHeightPx)
    val latestVisibleStageH by rememberUpdatedState(visibleStageHeightPx)
    val latestMinW by rememberUpdatedState(minWPx)
    val latestMinH by rememberUpdatedState(minHPx)
    val latestMaxH by rememberUpdatedState(maxHPx)
    val curW: () -> Float = { if (isFullscreen) latestStageW.toFloat() else boxW.coerceIn(latestMinW, latestStageW.toFloat()) }
    val curH: () -> Float = {
        val availH = latestVisibleStageH.toFloat().coerceAtLeast(1f)
        if (isFullscreen) availH
        else boxH.coerceIn(latestMinH.coerceAtMost(availH), availH)
    }
    val latestTrigger by rememberUpdatedState(trigger)
    val latestOnUpdateTrigger by rememberUpdatedState(onUpdateTrigger)
    val latestOnBringToFront by rememberUpdatedState(onBringToFront)

    // Cache by the entire theme contract, not only by a saved per-window colour.
    val bgBaseColor = remember(
        trigger.windowBgHex, ForgeColors.SurfaceDark, ForgeColors.BgDeep,
        ForgeColors.TextPrimary, ForgeColors.TextSecondary, ForgeColors.TextTertiary,
        ForgeColors.AccentText, ForgeColors.AccentCyan, ForgeColors.AccentTint,
        ForgeColors.AccentEmerald, ForgeColors.AccentAmber, ForgeColors.DangerRed
    ) {
        ForgeColors.windowBackground(
            runCatching { Color(android.graphics.Color.parseColor(trigger.windowBgHex)) }.getOrDefault(ForgeColors.SurfaceDark)
        )
    }
    val accentColor = remember(trigger.colorHex, bgBaseColor, ForgeColors.AccentText) {
        ForgeColors.readableOn(
            runCatching { Color(android.graphics.Color.parseColor(trigger.colorHex)) }.getOrDefault(ForgeColors.AccentText),
            listOf(bgBaseColor)
        )
    }
    val cornerDp = if (isFullscreen) 0.dp else trigger.windowCornerRadiusDp.dp
    // Inset the rectangular content past the rounded corners (r * (1 - 1/sqrt(2))).
    // The outer window keeps its selected shape; child controls keep their own geometry.
    val contentInset = if (cornerDp.value > 0f) (cornerDp.value * 0.292894f + 1f).dp else 0.dp
    // Windows switch modules through header tabs only, so a window with several modules keeps its header.
    val showFramelessChrome = trigger.frameless && isLocked && !trigger.showWindowHeader && trigger.modules.size <= 1

    fun persistGeometry(sizeChanged: Boolean = true) {
        interacting = false
        val snap = EdgeTriggerLayoutMath.computeWindowPersistSnapshot(
            boxW = boxW,
            boxH = boxH,
            boxX = boxX,
            boxY = boxY,
            stageWidthPx = latestStageW,
            stageHeightPx = latestStageH,
            fallbackWidthPercent = latestTrigger.windowWidthPercent,
            fallbackHeightPercent = latestTrigger.windowHeightPercent,
            sizeChanged = sizeChanged
        )
        while (pendingSelfGeoms.size >= 8) {
            pendingSelfGeoms.removeFirst()
        }
        pendingSelfGeoms.addLast(snap)
        lastSelfSaveMs = System.currentTimeMillis()
        latestOnUpdateTrigger(
            latestTrigger.copy(
                windowWidthPercent = snap.widthPercent,
                windowHeightPercent = snap.heightPercent,
                windowXFraction = snap.xFraction,
                windowYFraction = snap.yFraction,
                splitRatio = splitRatio.coerceIn(0.25f, 0.75f)
            )
        )
    }

    val hostView = LocalView.current
    val touchSlopPx = remember(hostView) {
        ViewConfiguration.get(hostView.context).scaledTouchSlop.toFloat().coerceAtLeast(8f)
    }
    DisposableEffect(trigger.id) {
        onDispose { EdgeWorkspaceBridge.removeOpenWindowScreenBounds(trigger.id) }
    }

    val isTopEdgeWindow = com.forgemind.app.ui.components.LocalEdgeWindowIsTop.current
    Surface(
        color = bgBaseColor.copy(alpha = trigger.windowAlpha),
        shape = RoundedCornerShape(cornerDp),
        border = when {
            !isLocked -> BorderStroke(1.8.dp, ForgeColors.AccentEmerald.copy(alpha = 0.85f))
            isFullscreen || showFramelessChrome -> null
            isTopEdgeWindow -> BorderStroke(1.2.dp, ForgeColors.AccentFill.copy(alpha = 0.58f))
            else -> BorderStroke(1.dp, ForgeColors.BorderSubtle.copy(alpha = 0.72f))
        },
        shadowElevation = when {
            isFullscreen -> 0.dp
            isTopEdgeWindow -> 18.dp
            else -> 10.dp
        },
        modifier = Modifier
            .offset {
                if (isFullscreen) IntOffset.Zero else IntOffset(
                    boxX.coerceIn(0f, (stageWidthPx - curW()).coerceAtLeast(0f)).roundToInt(),
                    boxY.coerceIn(0f, (visibleStageHeightPx - curH()).coerceAtLeast(0f)).roundToInt()
                )
            }
            .layout { measurable, _ ->
                val w = curW().roundToInt()
                val h = curH().roundToInt()
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(w, h) { placeable.place(0, 0) }
            }
            .graphicsLayer {
                val progress = windowPresence.value
                alpha = progress
                scaleX = .975f + .025f * progress
                scaleY = scaleX
                translationY = with(density) { 6.dp.toPx() } * (1f - progress)
            }
            .onGloballyPositioned { coords ->
                val wRect = coords.boundsInWindow()
                val winLoc = IntArray(2)
                hostView.getLocationOnScreen(winLoc)
                EdgeWorkspaceBridge.setOpenWindowScreenBounds(
                    trigger.id,
                    android.graphics.Rect(
                        (winLoc[0] + wRect.left).roundToInt(),
                        (winLoc[1] + wRect.top).roundToInt(),
                        (winLoc[0] + wRect.right).roundToInt(),
                        (winLoc[1] + wRect.bottom).roundToInt()
                    )
                )
            }
            .clip(RoundedCornerShape(cornerDp))
            .pointerInput(trigger.id) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (ev.type == androidx.compose.ui.input.pointer.PointerEventType.Press) {
                            latestOnBringToFront()
                        }
                    }
                }
            }
    ) {
        Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentInset)
                    .padding(top = if (showFramelessChrome) 24.dp else 0.dp)
            ) {
                // Ultra-sleek top bar (raw-screen-coordinate drag handle in edit mode, minimal controls when locked)
                if (!showFramelessChrome) {
                    val tabRangesPx = remember(trigger.id) { HashMap<Int, Pair<Float, Float>>() }
                    val dragState = remember(trigger.id) {
                        object {
                            var pointerId: Int = MotionEvent.INVALID_POINTER_ID
                            var downRawX: Float = 0f
                            var downRawY: Float = 0f
                            var downLocalX: Float = 0f
                            var startBoxX: Float = 0f
                            var startBoxY: Float = 0f
                            var dragging: Boolean = false
                        }
                    }
                    val dragModifier = if (!isLocked && !isFullscreen) {
                        Modifier.pointerInteropFilter { ev ->
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    dragState.pointerId = ev.getPointerId(0)
                                    dragState.downRawX = ev.rawX
                                    dragState.downRawY = ev.rawY
                                    dragState.downLocalX = ev.x
                                    dragState.startBoxX = boxX
                                    dragState.startBoxY = boxY
                                    dragState.dragging = false
                                    latestOnBringToFront()
                                    true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    val idx = if (dragState.pointerId != MotionEvent.INVALID_POINTER_ID) {
                                        ev.findPointerIndex(dragState.pointerId)
                                    } else 0
                                    if (idx < 0) return@pointerInteropFilter true
                                    val curRawX = ev.getRawX(idx)
                                    val curRawY = ev.getRawY(idx)
                                    val dx = curRawX - dragState.downRawX
                                    val dy = curRawY - dragState.downRawY
                                    if (!dragState.dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlopPx) {
                                        dragState.dragging = true
                                        interacting = true
                                    }
                                    if (dragState.dragging) {
                                        val maxX = (latestStageW - curW()).coerceAtLeast(0f)
                                        val maxY = (latestVisibleStageH - curH()).coerceAtLeast(0f)
                                        boxX = (dragState.startBoxX + dx).coerceIn(0f, maxX)
                                        boxY = (dragState.startBoxY + dy).coerceIn(0f, maxY)
                                    }
                                    true
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    val wasDragging = dragState.dragging
                                    dragState.dragging = false
                                    dragState.pointerId = MotionEvent.INVALID_POINTER_ID
                                    if (wasDragging) {
                                        persistGeometry(sizeChanged = false)
                                    } else if (ev.actionMasked == MotionEvent.ACTION_UP && latestTrigger.modules.size > 1) {
                                        val tapX = dragState.downLocalX
                                        val hitIdx = tabRangesPx.entries.firstOrNull { (_, range) ->
                                            tapX >= range.first && tapX <= range.second
                                        }?.key
                                        if (hitIdx != null && hitIdx in latestTrigger.modules.indices) {
                                            selectedTabIndex = hitIdx
                                        }
                                    }
                                    true
                                }
                                else -> false
                            }
                        }
                    } else Modifier

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (!isLocked) 34.dp else 28.dp)
                            .background(ForgeColors.SurfaceDark.copy(alpha = 0.92f))
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .then(dragModifier),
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
                            if (trigger.modules.size > 1) {
                                var tabsOriginX by remember(trigger.id) { mutableFloatStateOf(0f) }
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .onGloballyPositioned { tabsOriginX = it.boundsInParent().left }
                                        .then(if (isLocked) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    trigger.modules.forEachIndexed { idx, mod ->
                                        val active = idx == selectedTabIndex.coerceIn(0, trigger.modules.lastIndex)
                                        Surface(
                                            color = if (active) accentColor.copy(alpha = 0.22f) else Color.Transparent,
                                            shape = ForgeRadius.ShapeXS,
                                            modifier = Modifier
                                                .onGloballyPositioned { c ->
                                                    val b = c.boundsInParent()
                                                    tabRangesPx[idx] = (tabsOriginX + b.left) to (tabsOriginX + b.right)
                                                }
                                                .clip(ForgeRadius.ShapeXS)
                                                .then(if (isLocked) Modifier.clickable { selectedTabIndex = idx } else Modifier)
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
                        }

                        if (!isLocked) {
                            TinyWindowButton(
                                icon = FmIcons.Edit,
                                tint = ForgeColors.AccentText,
                                onClick = {
                                    pendingSelfGeoms.clear()
                                    onOpenEditor()
                                }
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
                    // Windows show their modules as tabs only; splitting a view belongs to the module
                    // itself (the file manager splits into two panes).
                    val activeMod = mods[selectedTabIndex.coerceIn(0, mods.lastIndex)]
                    EdgeModuleSurface(
                        module = activeMod,
                        trigger = trigger,
                        vm = vm,
                        callbacks = callbacks,
                        modifier = Modifier.fillMaxSize()
                    )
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
                        TinyWindowButton(
                            icon = FmIcons.Lock,
                            tint = ForgeColors.TextTertiary,
                            contentDescription = stringResource(R.string.edge_ui_layout_lock),
                            onClick = onToggleLayoutEdit
                        )
                        TinyWindowButton(
                            icon = if (isFullscreen) FmIcons.Collapse else FmIcons.Expand,
                            tint = ForgeColors.TextSecondary,
                            contentDescription = stringResource(R.string.edge_pres_fullscreen)
                        ) { isFullscreen = !isFullscreen }
                        TinyWindowButton(
                            icon = FmIcons.Close,
                            tint = ForgeColors.DangerRed,
                            contentDescription = stringResource(R.string.action_close),
                            onClick = onClose
                        )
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

                // Bottom-right: grows to the right and down (tracked in raw screen coordinates so offset/layout never oscillates).
                val brState = remember(trigger.id) {
                    object {
                        var pointerId: Int = MotionEvent.INVALID_POINTER_ID
                        var downRawX: Float = 0f
                        var downRawY: Float = 0f
                        var startW: Float = 0f
                        var startH: Float = 0f
                        var active: Boolean = false
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(44.dp)
                        .touchZone("resize_br")
                        .pointerInteropFilter { ev ->
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    brState.pointerId = ev.getPointerId(0)
                                    brState.downRawX = ev.rawX
                                    brState.downRawY = ev.rawY
                                    brState.startW = boxW
                                    brState.startH = boxH
                                    brState.active = true
                                    interacting = true
                                    latestOnBringToFront()
                                    true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (!brState.active) return@pointerInteropFilter true
                                    val idx = ev.findPointerIndex(brState.pointerId)
                                    if (idx < 0) return@pointerInteropFilter true
                                    val dx = ev.getRawX(idx) - brState.downRawX
                                    val dy = ev.getRawY(idx) - brState.downRawY
                                    val maxW = (latestStageW - boxX).coerceAtLeast(latestMinW)
                                    val maxH = (latestVisibleStageH - boxY).coerceAtMost(latestMaxH).coerceAtLeast(latestMinH)
                                    boxW = (brState.startW + dx).coerceIn(latestMinW, maxW)
                                    boxH = (brState.startH + dy).coerceIn(latestMinH, maxH)
                                    true
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    if (brState.active) {
                                        brState.active = false
                                        brState.pointerId = MotionEvent.INVALID_POINTER_ID
                                        persistGeometry(sizeChanged = true)
                                    }
                                    true
                                }
                                else -> false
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

                // Bottom-left: moves the left edge, keeps the right edge in place, grows down (raw screen coordinates).
                val blState = remember(trigger.id) {
                    object {
                        var pointerId: Int = MotionEvent.INVALID_POINTER_ID
                        var downRawX: Float = 0f
                        var downRawY: Float = 0f
                        var startX: Float = 0f
                        var fixedRightEdge: Float = 0f
                        var startH: Float = 0f
                        var active: Boolean = false
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .size(44.dp)
                        .touchZone("resize_bl")
                        .pointerInteropFilter { ev ->
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    blState.pointerId = ev.getPointerId(0)
                                    blState.downRawX = ev.rawX
                                    blState.downRawY = ev.rawY
                                    blState.startX = boxX
                                    blState.fixedRightEdge = boxX + boxW
                                    blState.startH = boxH
                                    blState.active = true
                                    interacting = true
                                    latestOnBringToFront()
                                    true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (!blState.active) return@pointerInteropFilter true
                                    val idx = ev.findPointerIndex(blState.pointerId)
                                    if (idx < 0) return@pointerInteropFilter true
                                    val dx = ev.getRawX(idx) - blState.downRawX
                                    val dy = ev.getRawY(idx) - blState.downRawY
                                    val maxH = (latestVisibleStageH - boxY).coerceAtMost(latestMaxH).coerceAtLeast(latestMinH)
                                    val nextX = (blState.startX + dx)
                                        .coerceIn(0f, (blState.fixedRightEdge - latestMinW).coerceAtLeast(0f))
                                    boxW = (blState.fixedRightEdge - nextX).coerceIn(latestMinW, latestStageW.toFloat())
                                    boxX = nextX
                                    boxH = (blState.startH + dy).coerceIn(latestMinH, maxH)
                                    true
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    if (blState.active) {
                                        blState.active = false
                                        blState.pointerId = MotionEvent.INVALID_POINTER_ID
                                        persistGeometry(sizeChanged = true)
                                    }
                                    true
                                }
                                else -> false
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
    contentDescription: String? = null,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(15.dp)
        )
    }
}

@Composable
private fun edgeModuleShortTitle(module: EdgeModuleType): String = when (module) {
    EdgeModuleType.CHAT -> stringResource(R.string.nav_chat)
    EdgeModuleType.MODEL_SWITCHER -> stringResource(R.string.edge_mod_models)
    EdgeModuleType.MCP_PLUGINS -> "MCP"
    EdgeModuleType.ASSISTANTS_SKILLS -> stringResource(R.string.chat_menu_assistants)
    EdgeModuleType.SKILLS_PROMPTS -> stringResource(R.string.edge_mod_skills)
    EdgeModuleType.MEMORY -> stringResource(R.string.chat_menu_memory)
    EdgeModuleType.AGENT_CONTROL -> stringResource(R.string.edge_mod_agent)
    EdgeModuleType.TERMINAL -> stringResource(R.string.nav_terminal)
    EdgeModuleType.QUICK_SETTINGS -> stringResource(R.string.edge_mod_quick)
    EdgeModuleType.CONNECTION_CENTER -> stringResource(R.string.settings_tab_reconnect_center)
    EdgeModuleType.FILES -> stringResource(R.string.nav_files)
    EdgeModuleType.BROWSER -> stringResource(R.string.nav_browser)
    EdgeModuleType.CUSTOM_BUTTONS -> stringResource(R.string.edge_mod_buttons)
    EdgeModuleType.APP_SCREEN_PORTAL -> stringResource(R.string.nav_settings)
}
