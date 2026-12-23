package com.forgemind.app.edge

import kotlinx.coroutines.flow.map

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.graphics.ColorUtils
import androidx.compose.ui.graphics.toArgb
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.data.model.ThemeContrast
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.MainActivity
import com.forgemind.app.R
import com.forgemind.app.data.model.AppInterfaceMode
import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeModuleType
import com.forgemind.app.data.model.EdgeQuickAction
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.EdgeWorkspaceConfig
import com.forgemind.app.data.model.TriggerCondition
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.data.model.UiThemeSettings
import com.forgemind.app.floating.FloatingChatService
import com.forgemind.app.i18n.LocaleHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import com.forgemind.app.data.model.AutoSpeakMode
import com.forgemind.app.data.model.SpeechConnections

/**
 * Always-on overlay service for ForgeMind's Edge Workspace mode & global AI Marquee Ticker:
 * - Renders flush, phone-native edge triggers (slim bars, tabs, curved arcs, or free buttons)
 *   hugging the screen edge with zero awkward protrusion.
 * - Opens full-featured frameless Compose windows via [EdgeWorkspaceActivity] & [EdgeWorkspaceBridge]
 *   so every surface (Chat, Files, Terminal, Browser, Settings, Split layouts) is 100% identical to
 *   the original app.
 * - Renders the full-width translucent [AiMarqueeTickerView] across the screen during live AI
 *   generation in both Classic and Edge modes, shrinking smoothly on tap.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EdgeWorkspaceService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var storageReady = false
    private val pendingStorageIntents = mutableListOf<Intent>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null

    private data class OverlayPalette(
        val bgDeep: Int = Color.parseColor("#0D0F13"),
        val surfaceDark: Int = Color.parseColor("#15181E"),
        val surfaceCard: Int = Color.parseColor("#1C2028"),
        val surfaceElevated: Int = Color.parseColor("#242933"),
        val accentFill: Int = Color.parseColor("#2B66DE"),
        val accentText: Int = Color.parseColor("#7AA7FF"),
        val borderSubtle: Int = Color.parseColor("#2A2F39"),
        val textPrimary: Int = Color.parseColor("#ECEEF2"),
        val emerald: Int = Color.parseColor("#43D18C"),
        val amber: Int = Color.parseColor("#F2B33D"),
        val danger: Int = Color.parseColor("#FF6B6B")
    )

    private var palette = OverlayPalette()

    private class TriggerHolder(
        var config: EdgeTriggerConfig,
        val view: View,
        val visualView: View,
        val params: WindowManager.LayoutParams,
        var pulseAnimator: ObjectAnimator? = null,
        var snapAnimator: ValueAnimator? = null,
        /** A finger is on this button: never move or replace its window until it lifts. */
        var touching: Boolean = false,
        /** A config change arrived while the button was busy; apply it once the gesture or snap ends. */
        var needsResync: Boolean = false,
        var themeDirty: Boolean = false,
        var cancelCaptureGesture: (() -> Unit)? = null
    ) {
        val busy: Boolean get() = touching || snapAnimator?.isRunning == true
    }

    private val triggerHolders = LinkedHashMap<String, TriggerHolder>()

    private var tickerView: AiMarqueeTickerView? = null
    private var tickerParams: WindowManager.LayoutParams? = null
    private var tickerFeedJob: Job? = null

    private var currentConfig: EdgeWorkspaceConfig = EdgeWorkspaceConfig()
    private val activeSessionIdFlow = MutableStateFlow<String?>(null)
    private var edgeDictation: com.forgemind.app.voice.EdgeDictationBridge? = null
    private var lastApprovalIds: Set<String> = emptySet()
    private val autoOpenedApprovalTriggerIds = mutableSetOf<String>()
    private var lastRunningFlag: Boolean = false
    private var lastApprovalFlag: Boolean = false
    private var hasAnimatedInitialTriggers: Boolean = false
    private var lastLayoutLocked: Boolean? = null
    private var lastButtonsCollapsed: Boolean? = null
    private var lastScreenSize: Pair<Int, Int>? = null
    private var lastDisplayRotation: Int = -1
    private var lastNotifCount: Int = -1
    private var lastNotifLocaleTag: String = ""
    private var flightOverlayView: FrameLayout? = null
    private var flightAnimator: ValueAnimator? = null
    private var flightLandingCleanup: (() -> Unit)? = null
    private var pendingSyncAfterFlight: Boolean = false

    /**
     * Everything that changes how an edge button looks. Its position fractions are applied in place,
     * and the fields of the window it opens (size, place, split, colours) do not touch the button at all,
     * so dragging or resizing a window no longer rebuilds its button.
     */
    private fun triggerVisualKey(t: EdgeTriggerConfig): EdgeTriggerConfig = t.copy(
        edgeOffsetFraction = 0f,
        freeXFraction = 0f,
        freeYFraction = 0f,
        snapToEdge = true,
        presentation = WINDOW_KEY_DEFAULTS.presentation,
        windowWidthPercent = 0,
        windowHeightPercent = 0,
        windowXFraction = 0f,
        windowYFraction = 0f,
        windowCornerRadiusDp = 0,
        windowAlpha = 0f,
        windowBgHex = "",
        showWindowHeader = true,
        frameless = true,
        locked = false,
        windowLayout = WINDOW_KEY_DEFAULTS.windowLayout,
        splitRatio = 0f,
        autoShowCondition = WINDOW_KEY_DEFAULTS.autoShowCondition,
        customButtons = emptyList(),
        customButtonColumns = 0,
        portalSection = ""
    )

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        android.util.Log.i("ForgeMindEdge", "lifecycle=create")
        activeInstance = this
        _isRunning.value = true
        ensureChannel()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        if (FloatingChatService.isRunning.value) {
            runCatching { FloatingChatService.stop(this) }
        }

        val app = application as? ForgeMindApp
        if (app != null) {
            currentConfig = app.container.settingsRepo.edgeWorkspaceConfig.value
            serviceScope.launch {
                app.container.settingsRepo.loadAll()
                if (!app.container.databaseRecovery.awaitReady()) { stopSelf(); return@launch }
                currentConfig = app.container.settingsRepo.edgeWorkspaceConfig.value
                storageReady = true
                applyThemeToPalette(app.container.settingsRepo.uiThemeSettings.value)
                activeSessionIdFlow.value = app.container.settingsRepo.getActiveSessionId()
                    ?: withContext(Dispatchers.IO) { app.container.db.sessionDao().getAll().firstOrNull()?.id }
                observeTheme(app)
                observeConfig(app)
                observeOpenWindows()
                observeExternalAppReturn()
                observeTouchZones()
                observeQuickActionStates(app)
                observeAgentSignals(app)
                observeTtsErrors(app)
                app.container.voiceCaptureCoordinator.registerMicrophoneForegroundPromoter { active ->
                    mainHandler.post { promoteMicrophoneForeground(active) }
                }
                pendingStorageIntents.toList().forEach(::handleStorageReadyIntent)
                pendingStorageIntents.clear()
            }
        }
    }

    private fun observeExternalAppReturn() {
        val tracker = EdgeExternalReturn()
        val home = packageManager.resolveActivity(
            android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        serviceScope.launch {
            kotlinx.coroutines.flow.combine(
                EdgeWorkspaceBridge.isStageVisible, EdgeWorkspaceBridge.openTriggerIds,
                com.forgemind.app.accessibility.ForgeAccessibilityService.foregroundPackage
            ) { visible, ids, foreground -> Triple(visible, ids, foreground) }.collect { (visible, ids, foreground) ->
                if (tracker.observe(visible, ids.isNotEmpty(), foreground, packageName, home)) {
                    val locked = (getSystemService(android.content.Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isKeyguardLocked == true
                    if (!locked && storageReady) {
                        withContext(kotlinx.coroutines.Dispatchers.Main) {
                            ids.lastOrNull()?.let { EdgeWorkspaceBridge.openTriggerWindow(this@EdgeWorkspaceService, it, currentConfig.allowMultiWindow) }
                        }
                    }
                }
            }
        }
    }

    private fun observeTtsErrors(app: ForgeMindApp) {
        serviceScope.launch {
            app.container.ttsManager.lastError.collectLatest { err ->
                if (!err.isNullOrBlank() && !EdgeWorkspaceBridge.isClassicForeground) {
                    showShortToast(err)
                    app.container.ttsManager.clearError()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            rememberActive(this,false); EdgeWorkspaceBridge.closeAll(); stopSelf(); return START_NOT_STICKY
        }
        if (intent == null) {
            val wasActive = getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ACTIVE, false)
            if (!EdgeServiceLifecyclePolicy.restoreNullStart(wasActive, Settings.canDrawOverlays(this))) {
                android.util.Log.i("ForgeMindEdge", "lifecycle=restore_skipped")
                stopSelf()
                return START_NOT_STICKY
            }
            android.util.Log.i("ForgeMindEdge", "lifecycle=system_restore")
        }
        if (storageReady) handleStorageReadyIntent(intent)
        else if (intent != null) pendingStorageIntents += Intent(intent)
        return enterStorageForeground()
    }

    private fun handleStorageReadyIntent(intent: Intent?) {
        when (intent?.action) {
            ACTION_STOP -> {
                rememberActive(this, false)
                EdgeWorkspaceBridge.closeAll()
                stopSelf()
                return
            }
            ACTION_CLOSE_ALL -> {
                EdgeWorkspaceBridge.closeAll()
            }
            ACTION_TOGGLE_TRIGGER -> {
                val tid = intent.getStringExtra(EXTRA_TRIGGER_ID)
                if (!tid.isNullOrBlank()) {
                    currentConfig.triggers.firstOrNull { it.id == tid }?.let { onTriggerActivated(it) }
                }
            }
            ACTION_OPEN_CHAT -> {
                serviceScope.launch {
                    val cfg = currentConfig
                    val chatTrig = cfg.triggers.firstOrNull {
                        it.enabled && com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(it) && EdgeModuleType.CHAT in it.modules
                    } ?: cfg.triggers.firstOrNull { com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(it) }
                    if (chatTrig != null) {
                        EdgeWorkspaceBridge.openTriggerWindow(this@EdgeWorkspaceService, chatTrig.id, cfg.allowMultiWindow)
                    }
                }
            }
            ACTION_TOGGLE_TICKER -> {
                toggleTickerEnabled()
            }
        }
        val targetSession = intent?.getStringExtra(EXTRA_SESSION_ID)
        if (!targetSession.isNullOrBlank()) {
            activeSessionIdFlow.value = targetSession
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun activeTriggerCount(): Int =
        currentConfig.triggers.count { it.enabled && it.showEdgeButton }

    private fun registerUnifiedEdgeState() {
        com.forgemind.app.notifications.UnifiedStatusNotification.updateEdge(
            context = this,
            active = true,
            triggerCount = activeTriggerCount(),
            rebindCallback = {
                mainHandler.post {
                    if (activeInstance === this) {
                        enterStorageForeground(withMicrophone = isVoiceCaptureActive())
                    }
                }
            }
        )
    }

    private fun enterStorageForeground(withMicrophone: Boolean = false): Int {
        // Android 15/16 enforces a 6-hour limit on dataSync foreground services and crashes them with
        // ForegroundServiceDidNotStopInTimeException. Manifest declares specialUse|microphone (NO dataSync):
        // - API 34+: start with SPECIAL_USE (plus MICROPHONE when recording with RECORD_AUDIO granted).
        // - API 29-33: never pass undeclared DATA_SYNC; pass MICROPHONE only when permitted on API 30+, else 0.
        registerUnifiedEdgeState()
        val allowMic = withMicrophone && hasRecordAudioPermission()
        val notifId = com.forgemind.app.notifications.UnifiedStatusNotification.NOTIFICATION_ID
        val inForeground = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val primaryType = if (allowMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            runCatching {
                ServiceCompat.startForeground(this, notifId, buildNotification(), primaryType)
            }.isSuccess || (allowMic && runCatching {
                ServiceCompat.startForeground(
                    this,
                    notifId,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            }.isSuccess)
        } else {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && allowMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            runCatching {
                ServiceCompat.startForeground(this, notifId, buildNotification(), fgsType)
            }.isSuccess || (fgsType != 0 && runCatching {
                ServiceCompat.startForeground(this, notifId, buildNotification(), 0)
            }.isSuccess)
        }
        if (!inForeground) {
            android.util.Log.w("ForgeMindEdge", "lifecycle=foreground_start_failed")
            stopSelf()
            return START_NOT_STICKY
        }
        rememberActive(this, true)
        // Restore the user-enabled overlay after ordinary process reclamation. Do not redeliver actions.
        // This cannot override HyperOS LockScreenClean/force-stop: the OEM cleaner needs an exception.
        return START_STICKY
    }

    /** Dynamically promotes/demotes FGS microphone type on API 34+ so background voice capture works cleanly. */
    private fun promoteMicrophoneForeground(active: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        registerUnifiedEdgeState()
        val wantMic = active && hasRecordAudioPermission()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (wantMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else {
            if (wantMic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        }
        return runCatching {
            ServiceCompat.startForeground(
                this,
                com.forgemind.app.notifications.UnifiedStatusNotification.NOTIFICATION_ID,
                buildNotification(),
                fgsType
            )
        }.isSuccess
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        android.util.Log.w("ForgeMindEdge", "lifecycle=timeout type=$fgsType")
        // Defensive handler for Android 15+ FGS timeouts so the process is never force-crashed.
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (com.forgemind.app.AppShutdownCoordinator.shouldShutdownOnTaskRemoved(rootIntent)) {
            com.forgemind.app.AppShutdownCoordinator.shutdownAll(applicationContext)
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        android.util.Log.i("ForgeMindEdge", "lifecycle=destroy")
        val stillActive = com.forgemind.app.notifications.UnifiedStatusNotification.updateEdge(
            context = this,
            active = false,
            triggerCount = 0
        )
        com.forgemind.app.notifications.UnifiedStatusNotification.detachOrRemoveForeground(this, stillActive)
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        if (activeInstance === this) activeInstance = null
        _isRunning.value = false
        _isTickerOverlayVisible.value = false
        val app = application as? ForgeMindApp
        app?.container?.voiceCaptureCoordinator?.registerMicrophoneForegroundPromoter(null)
        edgeDictation?.cancelOwned()
        edgeDictation = null
        cancelFlightAnimation(invokeCleanup = false)
        removeTickerOverlay()
        removeAllTriggers()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun observeTheme(app: ForgeMindApp) {
        serviceScope.launch {
            app.container.settingsRepo.uiThemeSettings.collectLatest { theme ->
                applyThemeToPalette(theme)
                syncTickerStyle()
            }
        }
    }

    private fun applyThemeToPalette(t: UiThemeSettings) {
        // Native overlays and Compose use the same semantic palette, including light themes.
        // The settings flow can emit before the global palette is updated, so resolve it here too.
        ForgeColors.applyTheme(t)
        val previousPalette = palette
        palette = OverlayPalette(
            bgDeep = ForgeColors.BgDeep.toArgb(),
            surfaceDark = ForgeColors.SurfaceDark.toArgb(),
            surfaceCard = ForgeColors.SurfaceCard.toArgb(),
            surfaceElevated = ForgeColors.SurfaceElevated.toArgb(),
            accentFill = ForgeColors.AccentFill.toArgb(),
            accentText = ForgeColors.AccentText.toArgb(),
            borderSubtle = ForgeColors.BorderSubtle.toArgb(),
            textPrimary = ForgeColors.TextPrimary.toArgb(),
            emerald = ForgeColors.AccentEmerald.toArgb(),
            amber = ForgeColors.AccentAmber.toArgb(),
            danger = ForgeColors.DangerRed.toArgb()
        )
        if (palette != previousPalette) {
            triggerHolders.values.forEach { it.themeDirty = true }
            syncTriggers(currentConfig)
        }
    }

    private fun observeConfig(app: ForgeMindApp) {
        serviceScope.launch {
            app.container.settingsRepo.edgeWorkspaceConfig.collectLatest { cfg ->
                currentConfig = cfg
                EdgeWorkspaceBridge.pruneToEnabled(cfg.triggers.filter { it.enabled }.map { it.id }.toSet())
                // Ticker sliders, drags and lock toggles save the config many times. Rebuilding every
                // edge window for each save made all buttons flicker and the ticker stutter, so only
                // the windows that actually changed are touched.
                syncTriggers(cfg)
                syncTickerOverlay(cfg, app)
                updateNotification()
            }
        }
    }

    private fun observeOpenWindows() {
        serviceScope.launch {
            EdgeWorkspaceBridge.openTriggerIds.collectLatest { openIds ->
                triggerHolders.keys.forEach { tid ->
                    updateTriggerActiveVisual(tid, isOpen = tid in openIds)
                }
            }
        }
    }

    private var touchZones: List<android.graphics.Rect> = emptyList()

    private fun observeTouchZones() {
        serviceScope.launch {
            EdgeWorkspaceBridge.windowTouchZones.collectLatest { zones ->
                touchZones = zones.values.toList()
                applyTouchZones()
            }
        }
    }

    /**
     * Edge buttons that cover a window's resize corner let touches fall through to the window and
     * dim, so grabbing the corner resizes the window instead of opening another one.
     */
    private fun applyTouchZones() {
        val wm = windowManager ?: return
        val loc = IntArray(2)
        val box = android.graphics.Rect()
        triggerHolders.values.toList().forEach { h ->
            val blocked = touchZones.isNotEmpty() && !h.touching && h.view.isAttachedToWindow && h.view.width > 0 && run {
                h.view.getLocationOnScreen(loc)
                box.set(loc[0], loc[1], loc[0] + h.view.width, loc[1] + h.view.height)
                touchZones.any { android.graphics.Rect.intersects(it, box) }
            }
            val notTouchable = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            val flags = if (blocked) h.params.flags or notTouchable else h.params.flags and notTouchable.inv()
            if (flags != h.params.flags) {
                h.params.flags = flags
                runCatching { wm.updateViewLayout(h.view, h.params) }
                h.view.animate().alpha(if (blocked) 0.3f else 1f).setDuration(150L).start()
            }
        }
    }

    private fun observeAgentSignals(app: ForgeMindApp) {
        serviceScope.launch {
            combine(
                app.container.agentEngine.isRunning,
                app.container.agentEngine.pendingApprovals,
                app.container.agentEngine.runningSessionId
            ) { running, approvals, runningSid -> Triple(running, approvals, runningSid) }
                .collectLatest { (running, approvals, runningSid) ->
                    if (!runningSid.isNullOrBlank()) {
                        activeSessionIdFlow.value = runningSid
                    }
                    lastRunningFlag = running
                    lastApprovalFlag = approvals.isNotEmpty()
                    updateTriggerPulseStates(running, approvals.isNotEmpty(), isVoiceCaptureActive())

                    val approvalIds = approvals.map { it.id }.toSet()
                    val hasNewApproval = approvalIds.any { it !in lastApprovalIds }
                    lastApprovalIds = approvalIds

                    if (approvals.isEmpty() && autoOpenedApprovalTriggerIds.isNotEmpty()) {
                        autoOpenedApprovalTriggerIds.toList().forEach { trigId ->
                            EdgeWorkspaceBridge.closeTrigger(trigId)
                        }
                        autoOpenedApprovalTriggerIds.clear()
                    }

                    if (hasNewApproval) {
                        val openIds = EdgeWorkspaceBridge.openTriggerIds.value.toSet()
                        val alreadyShowingApprovalUi = EdgeWorkspaceBridge.isClassicForeground || (
                            EdgeWorkspaceBridge.isStageVisible.value &&
                                currentConfig.triggers.any { trig ->
                                    trig.id in openIds && trig.modules.any {
                                        it == com.forgemind.app.data.model.EdgeModuleType.CHAT ||
                                            it == com.forgemind.app.data.model.EdgeModuleType.AGENT_CONTROL
                                    }
                                }
                            )
                        if (!alreadyShowingApprovalUi) {
                            currentConfig.triggers
                                .filter { it.enabled && com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(it) && it.autoShowCondition == TriggerCondition.ON_APPROVAL }
                                .forEach { trig ->
                                    if (!EdgeWorkspaceBridge.isTriggerOpen(trig.id)) {
                                        autoOpenedApprovalTriggerIds += trig.id
                                        EdgeWorkspaceBridge.openTriggerWindow(this@EdgeWorkspaceService, trig.id, currentConfig.allowMultiWindow)
                                    }
                                }
                        }
                    } else if (running) {
                        currentConfig.triggers
                            .filter { it.enabled && com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(it) && it.autoShowCondition == TriggerCondition.ON_AGENT_RUNNING }
                            .forEach { trig ->
                                if (!EdgeWorkspaceBridge.isTriggerOpen(trig.id)) {
                                    EdgeWorkspaceBridge.openTriggerWindow(this@EdgeWorkspaceService, trig.id, currentConfig.allowMultiWindow)
                                }
                            }
                    }
                }
        }
    }

    // -------------------------------------------------------------------------
    // Full-width Translucent AI Streaming Marquee Ticker Overlay
    // -------------------------------------------------------------------------

    private fun syncTickerOverlay(cfg: EdgeWorkspaceConfig, app: ForgeMindApp) {
        if (!cfg.tickerEnabled || !Settings.canDrawOverlays(this)) {
            removeTickerOverlay()
            return
        }
        val wm = windowManager ?: return
        val (_, screenH) = screenMetrics()
        val insets = safeDisplayInsets()
        val stripHeightPx = dp(AiMarqueeTickerView.stripHeightDpForFont(cfg.tickerFontSizeSp))
        val targetY = EdgeTriggerLayoutMath.computeTickerYForFraction(
            fraction = cfg.tickerYFraction,
            screenH = screenH,
            stripHeightPx = stripHeightPx,
            insetTop = insets.top,
            insetBottom = insets.bottom
        )

        val existing = tickerView
        val existingParams = tickerParams
        if (existing != null && existingParams != null) {
            existing.setPadding(insets.left, 0, insets.right, 0)
            syncTickerStyle()
            if (existingParams.height != stripHeightPx || abs(existingParams.y - targetY) > 2) {
                existingParams.height = stripHeightPx
                existingParams.y = targetY
                runCatching { wm.updateViewLayout(existing, existingParams) }
            }
            return
        }

        val view = AiMarqueeTickerView(this).apply {
            contentDescription = getString(R.string.edge_ticker_short)
            setPadding(insets.left, 0, insets.right, 0)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            stripHeightPx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = targetY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                isFitInsetsIgnoringVisibility = false
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        attachTickerGestures(view, params)
        runCatching {
            wm.addView(view, params)
            tickerView = view
            tickerParams = params
            _isTickerOverlayVisible.value = true
            syncTickerStyle()
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(200L).start()
            startObservingTickerFeed(app, view)
        }
    }

    private fun syncTickerStyle() {
        val view = tickerView ?: return
        val cfg = currentConfig
        view.applyStyle(
            backdropHexOrColor = palette.surfaceDark,
            textColor = palette.textPrimary,
            accentColor = palette.accentText,
            backdropAlpha = cfg.tickerAlpha,
            speedDpPerSec = cfg.tickerSpeedDpPerSec,
            fontSizeSp = cfg.tickerFontSizeSp
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTickerGestures(view: AiMarqueeTickerView, params: WindowManager.LayoutParams) {
        val wm = windowManager ?: return
        val dragSlop = dp(12).toFloat()
        var downY = 0f
        var startY = 0
        var dragged = false
        var longPressed = false

        val hideRunnable = Runnable {
            longPressed = true
            performHaptic(strong = true)
            toggleTickerEnabled(forceOff = true)
        }

        view.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY
                    startY = params.y
                    dragged = false
                    longPressed = false
                    mainHandler.postDelayed(hideRunnable, 680L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - downY
                    if (!dragged && abs(dy) > dragSlop) {
                        dragged = true
                        mainHandler.removeCallbacks(hideRunnable)
                    }
                    if (dragged && !longPressed) {
                        val (_, sh) = screenMetrics()
                        val insets = safeDisplayInsets()
                        val minTop = insets.top
                        val maxTop = (sh - insets.bottom - params.height).coerceAtLeast(minTop)
                        params.y = (startY + dy.roundToInt()).coerceIn(minTop, maxTop)
                        runCatching { wm.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(hideRunnable)
                    if (longPressed) return@setOnTouchListener true
                    if (dragged) {
                        val (_, sh) = screenMetrics()
                        val insets = safeDisplayInsets()
                        val frac = EdgeTriggerLayoutMath.computeTickerFractionForDrop(
                            posY = params.y,
                            screenH = sh,
                            stripHeightPx = params.height,
                            insetTop = insets.top,
                            insetBottom = insets.bottom
                        )
                        saveUpdatedConfig(currentConfig.copy(tickerYFraction = frac))
                    } else {
                        // Single tap shrinks text size step-by-step (20 -> 16 -> 13 -> 11 -> 20 sp)
                        performHaptic()
                        val nextSp = AiMarqueeTickerView.nextSmallerFontSizeSp(view.currentFontSizeSp())
                        view.animateFontSizeTo(nextSp)
                        val nextH = dp(AiMarqueeTickerView.stripHeightDpForFont(nextSp))
                        params.height = nextH
                        runCatching { wm.updateViewLayout(view, params) }
                        saveUpdatedConfig(currentConfig.copy(tickerFontSizeSp = nextSp))
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun startObservingTickerFeed(app: ForgeMindApp, view: AiMarqueeTickerView) {
        tickerFeedJob?.cancel()
        tickerFeedJob = serviceScope.launch {
            val latestAssistantFlow = activeSessionIdFlow.flatMapLatest { sid ->
                val resolvedSid = sid ?: app.container.settingsRepo.getActiveSessionId()
                if (resolvedSid.isNullOrBlank()) flowOf(null)
                else app.container.db.messageDao().observeLatestAssistant(resolvedSid)
            }
            combine(
                app.container.agentEngine.liveStreamingMessage,
                app.container.agentEngine.isRunning,
                app.container.agentEngine.statusBanner,
                latestAssistantFlow
            ) { live, running, banner, latestDb ->
                when {
                    live != null && live.content.isNotBlank() -> Triple(live.id, live.content, true)
                    running && !banner.isNullOrBlank() -> Triple("status_${banner.hashCode()}", banner, true)
                    running -> Triple("status_thinking", getString(R.string.ticker_ai_thinking), true)
                    latestDb != null && latestDb.content.isNotBlank() -> Triple(latestDb.id, latestDb.content, false)
                    else -> Triple("idle", getString(R.string.ticker_idle_hint), false)
                }
            }.collectLatest { (key, text, streaming) ->
                view.updateLiveText(key, text, streaming)
            }
        }
    }

    private fun removeTickerOverlay() {
        tickerFeedJob?.cancel()
        tickerFeedJob = null
        val view = tickerView
        tickerView = null
        tickerParams = null
        _isTickerOverlayVisible.value = false
        if (view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
    }

    private fun toggleTickerEnabled(forceOff: Boolean = false) {
        val next = if (forceOff) false else !currentConfig.tickerEnabled
        saveUpdatedConfig(currentConfig.copy(tickerEnabled = next))
    }

    // -------------------------------------------------------------------------
    // Flush, Phone-Native Edge Triggers
    // -------------------------------------------------------------------------

    private fun removeAllTriggers() {
        val wm = windowManager ?: return
        triggerHolders.values.toList().forEach { holder ->
            holder.cancelCaptureGesture?.invoke()
            holder.cancelCaptureGesture = null
            holder.pulseAnimator?.cancel()
            holder.needsResync = false
            stopSnap(holder)
            runCatching { wm.removeViewImmediate(holder.view) }
        }
        triggerHolders.clear()
        EdgeWorkspaceBridge.updateLiveButtonCenters(emptyMap())
    }

    private fun publishLiveButtonCenters() {
        val centers = LinkedHashMap<String, Pair<Float, Float>>(triggerHolders.size)
        val loc = IntArray(2)
        triggerHolders.forEach { (id, holder) ->
            val v = holder.visualView
            if (v.isAttachedToWindow && v.width > 0 && v.height > 0) {
                v.getLocationOnScreen(loc)
                centers[id] = (loc[0] + v.width / 2f) to (loc[1] + v.height / 2f)
            } else {
                val (hbW, hbH) = triggerHitboxDimensionsPx(holder.config)
                val vw = holder.view.width.takeIf { it > 0 } ?: hbW.takeIf { it > 0 } ?: dp(44)
                val vh = holder.view.height.takeIf { it > 0 } ?: hbH.takeIf { it > 0 } ?: dp(44)
                val visW = dp(holder.config.widthDp).coerceAtMost(vw)
                val visH = dp(holder.config.heightDp).coerceAtMost(vh)
                val cx = when (holder.config.anchor) {
                    EdgeAnchor.LEFT -> holder.params.x + visW / 2f
                    EdgeAnchor.RIGHT -> holder.params.x + vw - visW / 2f
                    else -> holder.params.x + vw / 2f
                }
                val cy = when (holder.config.anchor) {
                    EdgeAnchor.TOP -> holder.params.y + visH / 2f
                    EdgeAnchor.BOTTOM -> holder.params.y + vh - visH / 2f
                    else -> holder.params.y + vh / 2f
                }
                centers[id] = cx to cy
            }
        }
        EdgeWorkspaceBridge.updateLiveButtonCenters(centers)
    }

    private fun visibleEdgeTriggers(cfg: EdgeWorkspaceConfig): List<EdgeTriggerConfig> {
        val allEdge = cfg.triggers.filter { it.enabled && it.showEdgeButton }
        return if (cfg.buttonsCollapsed) allEdge.filter { it.isMasterDock() } else allEdge
    }

    /**
     * Brings the edge windows in line with [cfg] while touching as little as possible: a moved button
     * only gets new coordinates, a restyled one is rebuilt alone, and the lock toggle only repaints.
     * A full rebuild happens only on start and when buttons are added, removed, enabled or disabled.
     */
    private fun syncTriggers(cfg: EdgeWorkspaceConfig) {
        if (flightAnimator?.isRunning == true || flightOverlayView != null) {
            if (lastButtonsCollapsed != null && lastButtonsCollapsed != cfg.buttonsCollapsed) {
                lastButtonsCollapsed = cfg.buttonsCollapsed
                animateDockTransition(cfg, collapsing = cfg.buttonsCollapsed)
            } else {
                pendingSyncAfterFlight = true
            }
            return
        }
        val prevCollapsed = lastButtonsCollapsed
        if (hasAnimatedInitialTriggers && prevCollapsed != null && prevCollapsed != cfg.buttonsCollapsed) {
            lastButtonsCollapsed = cfg.buttonsCollapsed
            lastLayoutLocked = cfg.layoutLocked
            lastScreenSize = screenMetrics()
            animateDockTransition(cfg, collapsing = cfg.buttonsCollapsed)
            return
        }
        val enabled = visibleEdgeTriggers(cfg)
        if (!hasAnimatedInitialTriggers || enabled.map { it.id }.toSet() != triggerHolders.keys) {
            rebuildTriggers(cfg, animateStagger = !hasAnimatedInitialTriggers)
            hasAnimatedInitialTriggers = true
            lastLayoutLocked = cfg.layoutLocked
            lastButtonsCollapsed = cfg.buttonsCollapsed
            lastScreenSize = screenMetrics()
            return
        }
        val (sw, sh) = screenMetrics()
        val editMode = !cfg.layoutLocked
        val placements = computeAllTriggerPlacements(enabled, sw, sh)
        enabled.forEach { t ->
            val holder = triggerHolders[t.id] ?: return@forEach
            val targetPos = placements[t.id]?.let { it.x to it.y }
            when {
                holder.themeDirty || triggerVisualKey(holder.config) != triggerVisualKey(t) -> replaceTrigger(t, sw, sh, editMode, targetPos)
                holder.config != t -> {
                    holder.config = t
                    relayoutTrigger(holder, sw, sh, targetPos)
                }
                else -> relayoutTrigger(holder, sw, sh, targetPos)
            }
        }
        if (lastLayoutLocked != cfg.layoutLocked) {
            lastLayoutLocked = cfg.layoutLocked
            triggerHolders.keys.toList().forEach { id ->
                updateTriggerActiveVisual(id, isOpen = EdgeWorkspaceBridge.isTriggerOpen(id))
            }
        }
        lastButtonsCollapsed = cfg.buttonsCollapsed
        refreshQuickActionVisuals()
        mainHandler.post {
            applyTouchZones()
            publishLiveButtonCenters()
        }
    }

    /** Rebuilds one button in place; waits while a finger or a snap animation is on it. */
    private fun replaceTrigger(
        trig: EdgeTriggerConfig,
        screenW: Int,
        screenH: Int,
        editMode: Boolean,
        resolvedPos: Pair<Int, Int>? = null
    ) {
        val wm = windowManager ?: return
        val old = triggerHolders[trig.id] ?: return
        if (old.busy) {
            old.needsResync = true
            return
        }
        old.pulseAnimator?.cancel()
        val isOpen = EdgeWorkspaceBridge.isTriggerOpen(trig.id)
        val (touchView, visualView) = buildTriggerView(
            trig, isPanelOpen = isOpen || quickActionIsOn(trig.quickAction), editMode = editMode
        )
        val params = buildTriggerLayoutParams(trig, screenW, screenH, resolvedPos)
        attachTriggerGestures(touchView, params, trig.id)
        runCatching { wm.removeViewImmediate(old.view) }
        val added = runCatching { wm.addView(touchView, params) }.isSuccess
        if (added) {
            triggerHolders[trig.id] = TriggerHolder(trig, touchView, visualView, params)
        } else {
            triggerHolders.remove(trig.id)
        }
        // Resets the pulse bookkeeping so a running pulse restarts on the new view.
        updateTriggerPulseStates(lastRunningFlag, lastApprovalFlag, isVoiceCaptureActive())
        mainHandler.post { publishLiveButtonCenters() }
    }

    /** Applies a change that waited for a gesture or a snap animation on this button to finish. */
    private fun resyncTrigger(triggerId: String) {
        val holder = triggerHolders[triggerId] ?: return
        if (holder.busy) return
        holder.needsResync = false
        val target = currentConfig.triggers.firstOrNull { it.id == triggerId && it.enabled }
        if (target == null) {
            syncTriggers(currentConfig)
            return
        }
        val (sw, sh) = screenMetrics()
        val enabled = visibleEdgeTriggers(currentConfig)
        val placements = computeAllTriggerPlacements(enabled, sw, sh)
        val targetPos = placements[target.id]?.let { it.x to it.y }
        if (holder.themeDirty || triggerVisualKey(holder.config) != triggerVisualKey(target)) {
            replaceTrigger(target, sw, sh, editMode = !currentConfig.layoutLocked, resolvedPos = targetPos)
        } else {
            holder.config = target
            relayoutTrigger(holder, sw, sh, targetPos)
        }
        relayoutAllTriggers(enabled, sw, sh, placements)
    }

    /** Moves a button to the position its fractions (and non-overlap layout) describe on the current screen. */
    private fun relayoutTrigger(
        holder: TriggerHolder,
        screenW: Int,
        screenH: Int,
        resolvedPos: Pair<Int, Int>? = null
    ) {
        if (holder.busy) {
            holder.needsResync = true
            return
        }
        val wm = windowManager ?: return
        val (x, y) = resolvedPos ?: run {
            val (hbW, hbH) = triggerHitboxDimensionsPx(holder.config)
            val vw = holder.view.width.takeIf { it > 0 } ?: hbW.takeIf { it > 0 } ?: dp(96)
            val vh = holder.view.height.takeIf { it > 0 } ?: hbH.takeIf { it > 0 } ?: dp(44)
            triggerPosition(holder.config, vw, vh, screenW, screenH)
        }
        if (x == holder.params.x && y == holder.params.y) return
        holder.params.x = x
        holder.params.y = y
        runCatching { wm.updateViewLayout(holder.view, holder.params) }
        mainHandler.post { publishLiveButtonCenters() }
    }

    private fun relayoutAllTriggers(
        triggers: List<EdgeTriggerConfig>,
        screenW: Int,
        screenH: Int,
        precomputed: Map<String, EdgeTriggerLayoutMath.Placement>? = null
    ) {
        val placements = precomputed ?: computeAllTriggerPlacements(triggers, screenW, screenH)
        triggers.forEach { t ->
            val holder = triggerHolders[t.id] ?: return@forEach
            if (!holder.busy) {
                val pos = placements[t.id]?.let { it.x to it.y }
                relayoutTrigger(holder, screenW, screenH, pos)
            }
        }
    }

    /** Re-lays every button and the ticker after a rotation (including 180° flip) or screen size change. */
    private fun relayoutForScreen() {
        val size = screenMetrics()
        val rotation = currentDisplayRotation()
        if (size == lastScreenSize && rotation == lastDisplayRotation) return
        lastScreenSize = size
        lastDisplayRotation = rotation
        if (flightAnimator?.isRunning == true || flightOverlayView != null) {
            cancelFlightAnimation(invokeCleanup = true)
        }
        val (sw, sh) = size
        val enabled = visibleEdgeTriggers(currentConfig)
        val placements = computeAllTriggerPlacements(enabled, sw, sh)
        triggerHolders.entries.toList().forEach { (id, holder) ->
            stopSnap(holder)
            val pos = placements[id]?.let { it.x to it.y }
            when {
                holder.touching -> holder.needsResync = true
                holder.needsResync -> resyncTrigger(id)
                else -> relayoutTrigger(holder, sw, sh, pos)
            }
        }
        (application as? ForgeMindApp)?.let { syncTickerOverlay(currentConfig, it) }
        mainHandler.post {
            applyTouchZones()
            publishLiveButtonCenters()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Posted so the service's display metrics already describe the new orientation;
        // a second guarded pass catches OEMs where WindowMetrics lags one frame behind rotation.
        mainHandler.post {
            ensureChannel()
            updateNotification()
            relayoutForScreen()
        }
        mainHandler.postDelayed({ relayoutForScreen() }, 140L)
    }

    private fun currentDisplayRotation(): Int {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display?.rotation
            } else {
                @Suppress("DEPRECATION")
                windowManager?.defaultDisplay?.rotation
            }
        }.getOrNull() ?: -1
    }

    private fun safeDisplayInsets(): android.graphics.Insets {
        val wm = windowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val resolved = runCatching {
                val (sw, sh) = screenMetrics()
                val wi = wm.currentWindowMetrics.windowInsets
                val cutout = wi.getInsets(android.view.WindowInsets.Type.displayCutout())
                val visibleBars = wi.getInsets(
                    android.view.WindowInsets.Type.statusBars() or
                        android.view.WindowInsets.Type.navigationBars()
                )
                val safe = EdgeTriggerLayoutMath.resolveOverlaySafeInsets(
                    isLandscape = sw > sh,
                    cutout = EdgeTriggerLayoutMath.SafeInsets(cutout.left, cutout.top, cutout.right, cutout.bottom),
                    visibleSystemBars = EdgeTriggerLayoutMath.SafeInsets(visibleBars.left, visibleBars.top, visibleBars.right, visibleBars.bottom)
                )
                android.graphics.Insets.of(safe.left, safe.top, safe.right, safe.bottom)
            }.getOrNull()
            if (resolved != null) return resolved
        }
        return android.graphics.Insets.NONE
    }

    private fun nonFlushSidePadForScreen(screenW: Int, screenH: Int): Int =
        if (screenW > screenH) 0 else dp(20)

    private fun safeEdgeInsets(): EdgeTriggerLayoutMath.SafeInsets {
        val ins = safeDisplayInsets()
        return EdgeTriggerLayoutMath.SafeInsets(
            left = ins.left,
            top = ins.top,
            right = ins.right,
            bottom = ins.bottom
        )
    }

    private fun triggerBoxForLayout(trig: EdgeTriggerConfig): EdgeTriggerLayoutMath.TriggerBox {
        // A pending re-anchor may still have the old native view until its snap finishes.
        val holder = triggerHolders[trig.id]?.takeIf {
            it.config.anchor == trig.anchor && it.config.shape == trig.shape &&
                it.config.widthDp == trig.widthDp && it.config.heightDp == trig.heightDp
        }
        val (hbW, hbH) = triggerHitboxDimensionsPx(trig)
        val vw = holder?.view?.width?.takeIf { it > 0 } ?: hbW.takeIf { it > 0 } ?: dp(96)
        val vh = holder?.view?.height?.takeIf { it > 0 } ?: hbH.takeIf { it > 0 } ?: dp(44)
        val (visW, visH) = when (trig.shape) {
            TriggerShape.BADGE -> {
                val measuredW = holder?.visualView?.width?.takeIf { it > 0 } ?: vw
                val measuredH = holder?.visualView?.height?.takeIf { it > 0 } ?: vh
                measuredW to measuredH
            }
            TriggerShape.DIAMOND -> {
                val size = EdgeTriggerLayoutMath.visualSize(trig.shape, dp(trig.widthDp), dp(trig.heightDp), cornerRadiusPx = dpF(6f))
                size.width.coerceAtMost(vw) to size.height.coerceAtMost(vh)
            }
            else -> dp(trig.widthDp).coerceAtMost(vw) to dp(trig.heightDp).coerceAtMost(vh)
        }
        return EdgeTriggerLayoutMath.TriggerBox(
            config = trig,
            viewW = vw,
            viewH = vh,
            visualW = visW.coerceAtLeast(1),
            visualH = visH.coerceAtLeast(1)
        )
    }

    private fun computeAllTriggerPlacements(
        triggers: List<EdgeTriggerConfig>,
        screenW: Int,
        screenH: Int
    ): Map<String, EdgeTriggerLayoutMath.Placement> {
        if (triggers.isEmpty()) return emptyMap()
        val boxes = triggers.map { triggerBoxForLayout(it) }
        return EdgeTriggerLayoutMath.resolvePlacements(
            boxes = boxes,
            screenW = screenW,
            screenH = screenH,
            insets = safeEdgeInsets(),
            nonFlushSidePadPx = nonFlushSidePadForScreen(screenW, screenH),
            nonFlushEdgeInsetPx = 0,
            minCompactGapPx = dp(8),
            preferredCompactGapPx = dp(14),
            minNormalGapPx = dp(4)
        )
    }

    /**
     * Where a single button of [viewW]×[viewH] px sits for its anchor and fractions.
     * Group-level non-overlap layout is resolved via [computeAllTriggerPlacements].
     */
    private fun triggerPosition(trig: EdgeTriggerConfig, viewW: Int, viewH: Int, screenW: Int, screenH: Int): Pair<Int, Int> {
        val size = EdgeTriggerLayoutMath.visualSize(trig.shape, dp(trig.widthDp), dp(trig.heightDp), cornerRadiusPx = dpF(6f))
        val visW = if (trig.shape == TriggerShape.BADGE) viewW else size.width.coerceAtMost(viewW)
        val visH = if (trig.shape == TriggerShape.BADGE) viewH else size.height.coerceAtMost(viewH)
        val p = EdgeTriggerLayoutMath.resolveSingle(
            box = EdgeTriggerLayoutMath.TriggerBox(trig, viewW, viewH, visW, visH),
            screenW = screenW,
            screenH = screenH,
            insets = safeEdgeInsets(),
            nonFlushSidePadPx = nonFlushSidePadForScreen(screenW, screenH),
            nonFlushEdgeInsetPx = 0
        )
        return p.x to p.y
    }

    private fun rebuildTriggers(config: EdgeWorkspaceConfig, animateStagger: Boolean = false) {
        val wm = windowManager ?: return
        if (!Settings.canDrawOverlays(this)) return

        cancelFlightAnimation()
        removeAllTriggers()
        val (screenW, screenH) = screenMetrics()
        val openIds = EdgeWorkspaceBridge.openTriggerIds.value
        val visible = visibleEdgeTriggers(config)
        val placements = computeAllTriggerPlacements(visible, screenW, screenH)

        visible.forEachIndexed { index, trig ->
            val isOpen = trig.id in openIds
            val (touchView, visualView) = buildTriggerView(
                trig, isPanelOpen = isOpen || quickActionIsOn(trig.quickAction), editMode = !config.layoutLocked
            )
            val pos = placements[trig.id]?.let { it.x to it.y }
            val params = buildTriggerLayoutParams(trig, screenW, screenH, pos)
            attachTriggerGestures(touchView, params, trig.id)
            runCatching {
                wm.addView(touchView, params)
                val holder = TriggerHolder(trig, touchView, visualView, params)
                triggerHolders[trig.id] = holder
                if (trig.shape == TriggerShape.BADGE) {
                    touchView.post {
                        val (curW, curH) = screenMetrics()
                        relayoutAllTriggers(visibleEdgeTriggers(currentConfig), curW, curH)
                    }
                }
                if (animateStagger) {
                    animateTriggerEntry(visualView, trig, delayMs = index * 40L)
                }
            }
        }

        updateTriggerPulseStates(lastRunningFlag, lastApprovalFlag, isVoiceCaptureActive())
        mainHandler.post { publishLiveButtonCenters() }
    }

    private fun toggleButtonsCollapsed(forceExpanded: Boolean = false) {
        val nextCollapsed = if (forceExpanded) false else !currentConfig.buttonsCollapsed
        if (nextCollapsed == currentConfig.buttonsCollapsed) return
        performHaptic(strong = false)
        val nextCfg = currentConfig.copy(buttonsCollapsed = nextCollapsed).normalized()
        currentConfig = nextCfg
        lastButtonsCollapsed = nextCollapsed
        animateDockTransition(nextCfg, collapsing = nextCollapsed)
        val app = application as? ForgeMindApp ?: return
        app.persistEdgeWorkspaceUpdate { cur -> cur.copy(buttonsCollapsed = nextCollapsed) }
    }

    private fun cancelFlightAnimation(invokeCleanup: Boolean = true) {
        val anim = flightAnimator
        flightAnimator = null
        anim?.cancel()
        val cleanup = flightLandingCleanup
        flightLandingCleanup = null
        if (invokeCleanup) cleanup?.invoke()
        val overlay = flightOverlayView
        flightOverlayView = null
        if (overlay != null) {
            runCatching { windowManager?.removeViewImmediate(overlay) }
        }
    }

    private fun triggerVisualRectOnScreen(
        holder: TriggerHolder,
        screenW: Int,
        screenH: Int
    ): android.graphics.RectF {
        val v = holder.visualView
        if (v.isAttachedToWindow && v.width > 0 && v.height > 0) {
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            return android.graphics.RectF(
                loc[0].toFloat(),
                loc[1].toFloat(),
                (loc[0] + v.width).toFloat(),
                (loc[1] + v.height).toFloat()
            )
        }
        val trig = holder.config
        val (hbW, hbH) = triggerHitboxDimensionsPx(trig)
        val vw = holder.view.width.takeIf { it > 0 } ?: hbW.takeIf { it > 0 } ?: dp(44)
        val vh = holder.view.height.takeIf { it > 0 } ?: hbH.takeIf { it > 0 } ?: dp(44)
        val visW = if (trig.shape == TriggerShape.BADGE) dp(92) else dp(trig.widthDp).coerceAtMost(vw)
        val visH = if (trig.shape == TriggerShape.BADGE) dp(32) else dp(trig.heightDp).coerceAtMost(vh)
        val left = when (trig.anchor) {
            EdgeAnchor.LEFT -> holder.params.x.toFloat()
            EdgeAnchor.RIGHT -> (holder.params.x + vw - visW).toFloat()
            else -> (holder.params.x + (vw - visW) / 2f)
        }
        val top = when (trig.anchor) {
            EdgeAnchor.TOP -> holder.params.y.toFloat()
            EdgeAnchor.BOTTOM -> (holder.params.y + vh - visH).toFloat()
            else -> (holder.params.y + (vh - visH) / 2f)
        }
        return android.graphics.RectF(
            left.coerceIn(0f, (screenW - visW).coerceAtLeast(0).toFloat()),
            top.coerceIn(0f, (screenH - visH).coerceAtLeast(0).toFloat()),
            (left + visW).coerceAtMost(screenW.toFloat()),
            (top + visH).coerceAtMost(screenH.toFloat())
        )
    }

    private fun computeArcControlPoint(
        x0: Float,
        y0: Float,
        x2: Float,
        y2: Float,
        screenW: Float,
        screenH: Float
    ): Pair<Float, Float> {
        val midX = (x0 + x2) * 0.5f
        val midY = (y0 + y2) * 0.5f
        val dx = x2 - x0
        val dy = y2 - y0
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val nx = -dy / dist
        val ny = dx / dist
        val toCenterX = screenW * 0.5f - midX
        val toCenterY = screenH * 0.5f - midY
        val sign = if (nx * toCenterX + ny * toCenterY >= 0f) 1f else -1f
        val curveMag = (dist * 0.22f).coerceIn(dpF(20f), dpF(76f))
        return (midX + nx * sign * curveMag) to (midY + ny * sign * curveMag)
    }

    private fun animateMasterDockPulse(holder: TriggerHolder, collapsed: Boolean) {
        val visual = holder.visualView
        visual.animate().cancel()
        val scale = if (holder.config.anchor == EdgeAnchor.FREE) 1.20f else 1f
        visual.animate()
            .scaleX(scale)
            .scaleY(scale)
            .setDuration(95L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                visual.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(250L)
                    .setInterpolator(OvershootInterpolator(1.8f))
                    .start()
            }
            .start()
        val inner = (visual as? ViewGroup)?.getChildAt(0)
        if (inner != null && holder.config.shape != TriggerShape.BADGE) {
            val baseRot = if (holder.config.shape == TriggerShape.DIAMOND) -45f else 0f
            val targetRot = baseRot + if (collapsed) 0f else 45f
            inner.animate()
                .rotation(targetRot)
                .setDuration(280L)
                .setInterpolator(OvershootInterpolator(1.25f))
                .start()
        }
        updateTriggerActiveVisual(holder.config.id, isOpen = false)
    }

    private fun buildFlightOverlayLayoutParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                isFitInsetsIgnoringVisibility = false
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

    private fun setHolderTouchable(holder: TriggerHolder, touchable: Boolean) {
        val wm = windowManager ?: return
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val nextFlags = if (touchable) holder.params.flags and flag.inv() else holder.params.flags or flag
        if (nextFlags != holder.params.flags) {
            holder.params.flags = nextFlags
            runCatching { wm.updateViewLayout(holder.view, holder.params) }
        }
    }

    private fun removeTriggerHolder(id: String) {
        val wm = windowManager ?: return
        val holder = triggerHolders.remove(id) ?: return
        holder.cancelCaptureGesture?.invoke()
        holder.cancelCaptureGesture = null
        holder.pulseAnimator?.cancel()
        holder.needsResync = false
        stopSnap(holder)
        runCatching { wm.removeViewImmediate(holder.view) }
    }

    /**
     * Plays a silky 60/120fps GPU arc-flight animation on a transient non-touchable overlay canvas:
     * - [collapsing] == true: all other edge buttons arc smoothly into the master dock and disappear.
     * - [collapsing] == false: all other edge buttons burst out of the master dock along curved paths
     *   and land seamlessly onto their exact saved screen positions.
     */
    private fun animateDockTransition(cfg: EdgeWorkspaceConfig, collapsing: Boolean) {
        val wm = windowManager ?: return
        if (!Settings.canDrawOverlays(this)) return

        cancelFlightAnimation()
        pendingSyncAfterFlight = false

        val (screenW, screenH) = screenMetrics()
        val editMode = !cfg.layoutLocked
        val openIds = EdgeWorkspaceBridge.openTriggerIds.value

        // Guarantee master dock exists on screen
        val masterTrig = cfg.triggers.firstOrNull { it.isMasterDock() } ?: EdgeWorkspaceConfig.defaultMasterDockTrigger()
        var masterHolder = triggerHolders[masterTrig.id]
        if (masterHolder == null) {
            val (touchView, visualView) = buildTriggerView(
                masterTrig, isPanelOpen = !collapsing, editMode = editMode
            )
            val params = buildTriggerLayoutParams(masterTrig, screenW, screenH)
            attachTriggerGestures(touchView, params, masterTrig.id)
            runCatching {
                wm.addView(touchView, params)
                masterHolder = TriggerHolder(masterTrig, touchView, visualView, params)
                triggerHolders[masterTrig.id] = masterHolder!!
            }
        } else {
            masterHolder.config = masterTrig
        }
        val activeMaster = masterHolder ?: return
        animateMasterDockPulse(activeMaster, collapsed = collapsing)

        val satellites = cfg.triggers.filter { it.enabled && it.showEdgeButton && !it.isMasterDock() }
        if (satellites.isEmpty()) {
            triggerHolders.keys.filterNot { it == masterTrig.id }.toList().forEach { removeTriggerHolder(it) }
            publishLiveButtonCenters()
            return
        }

        val flightCanvas = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        data class FlightItem(
            val trigger: EdgeTriggerConfig,
            val ghost: View,
            val baseAlpha: Float,
            val x0: Float,
            val y0: Float,
            val cx: Float,
            val cy: Float,
            val x2: Float,
            val y2: Float,
            val delayMs: Long,
            var landed: Boolean = false
        )

        if (collapsing) {
            // Snapshot exact live screen rects of every satellite before removing their windows
            val snapshots = satellites.mapNotNull { trig ->
                val h = triggerHolders[trig.id] ?: return@mapNotNull null
                trig to triggerVisualRectOnScreen(h, screenW, screenH)
            }
            if (snapshots.isEmpty()) {
                triggerHolders.keys.filterNot { it == masterTrig.id }.toList().forEach { removeTriggerHolder(it) }
                publishLiveButtonCenters()
                return
            }

            val addedCanvas = runCatching { wm.addView(flightCanvas, buildFlightOverlayLayoutParams()) }.isSuccess
            if (!addedCanvas) {
                triggerHolders.keys.filterNot { it == masterTrig.id }.toList().forEach { removeTriggerHolder(it) }
                publishLiveButtonCenters()
                return
            }
            flightOverlayView = flightCanvas

            flightCanvas.post {
                if (flightOverlayView !== flightCanvas) return@post
                val overlayLoc = IntArray(2)
                flightCanvas.getLocationOnScreen(overlayLoc)
                val ox = overlayLoc[0].toFloat()
                val oy = overlayLoc[1].toFloat()

                val hubRect = triggerVisualRectOnScreen(activeMaster, screenW, screenH)
                val hubCx = hubRect.centerX() - ox
                val hubCy = hubRect.centerY() - oy

                // Sort farthest first so outer buttons catch up and converge smoothly into the master hub
                val ordered = snapshots.sortedByDescending { (_, r) ->
                    hypot((r.centerX() - hubRect.centerX()).toDouble(), (r.centerY() - hubRect.centerY()).toDouble())
                }
                val staggerStep = if (ordered.size > 1) (96L / (ordered.size - 1)).coerceAtMost(24L) else 0L
                val itemDur = 270f

                val items = ordered.mapIndexed { idx, (trig, rect) ->
                    val isOpen = trig.id in openIds || quickActionIsOn(trig.quickAction)
                    val ghost = buildTriggerVisual(trig, isPanelOpen = isOpen, editMode = editMode)
                    val gw = rect.width().roundToInt().coerceAtLeast(dp(6))
                    val gh = rect.height().roundToInt().coerceAtLeast(dp(6))
                    val lp = FrameLayout.LayoutParams(gw, gh, Gravity.TOP or Gravity.START)
                    val x0 = rect.left - ox
                    val y0 = rect.top - oy
                    val x2 = hubCx - gw * 0.5f
                    val y2 = hubCy - gh * 0.5f
                    val (cpx, cpy) = computeArcControlPoint(x0, y0, x2, y2, screenW.toFloat(), screenH.toFloat())
                    ghost.translationX = x0
                    ghost.translationY = y0
                    ghost.pivotX = gw * 0.5f
                    ghost.pivotY = gh * 0.5f
                    val baseAlpha = if (isOpen || editMode) 1f else trig.alpha
                    ghost.alpha = baseAlpha
                    flightCanvas.addView(ghost, lp)
                    FlightItem(trig, ghost, baseAlpha, x0, y0, cpx, cpy, x2, y2, delayMs = idx * staggerStep)
                }

                // Remove real satellite windows now that pixel-matched ghosts are on screen
                triggerHolders.keys.filterNot { it == masterTrig.id }.toList().forEach { removeTriggerHolder(it) }

                val totalMs = (itemDur.toLong() + (items.maxOfOrNull { it.delayMs } ?: 0L)).coerceAtLeast(240L)
                val accel = AccelerateInterpolator(1.55f)
                flightLandingCleanup = {
                    triggerHolders.keys.filterNot { it == masterTrig.id }.toList().forEach { removeTriggerHolder(it) }
                    publishLiveButtonCenters()
                }
                val anim = ValueAnimator.ofFloat(0f, totalMs.toFloat()).apply {
                    duration = totalMs
                    interpolator = android.view.animation.LinearInterpolator()
                    addUpdateListener { va ->
                        val elapsed = va.animatedValue as Float
                        items.forEach { it ->
                            val p = ((elapsed - it.delayMs) / itemDur).coerceIn(0f, 1f)
                            val u = accel.getInterpolation(p)
                            val inv = 1f - u
                            val bx = inv * inv * it.x0 + 2f * inv * u * it.cx + u * u * it.x2
                            val by = inv * inv * it.y0 + 2f * inv * u * it.cy + u * u * it.y2
                            it.ghost.translationX = bx
                            it.ghost.translationY = by
                            val scale = 1f - 0.80f * u
                            it.ghost.scaleX = scale
                            it.ghost.scaleY = scale
                            val fadeP = ((p - 0.45f) / 0.55f).coerceIn(0f, 1f)
                            it.ghost.alpha = it.baseAlpha * (1f - fadeP)
                        }
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (flightAnimator === animation) flightAnimator = null
                            val cleanup = flightLandingCleanup
                            flightLandingCleanup = null
                            cleanup?.invoke()
                            if (flightOverlayView === flightCanvas) {
                                flightOverlayView = null
                                runCatching { wm.removeViewImmediate(flightCanvas) }
                            }
                            if (pendingSyncAfterFlight) {
                                pendingSyncAfterFlight = false
                                syncTriggers(currentConfig)
                            }
                        }
                    })
                }
                flightAnimator = anim
                anim.start()
            }
        } else {
            // Expanding: create real satellite windows hidden (alpha=0, non-touchable) at their targets first
            val allVisible = listOf(masterTrig) + satellites
            val expandedPlacements = computeAllTriggerPlacements(allVisible, screenW, screenH)
            val newlyAddedIds = mutableListOf<String>()
            satellites.forEach { trig ->
                if (triggerHolders[trig.id] == null) {
                    val isOpen = trig.id in openIds
                    val (touchView, visualView) = buildTriggerView(
                        trig, isPanelOpen = isOpen || quickActionIsOn(trig.quickAction), editMode = editMode
                    )
                    touchView.alpha = 0f
                    val pos = expandedPlacements[trig.id]?.let { it.x to it.y }
                    val params = buildTriggerLayoutParams(trig, screenW, screenH, pos).apply {
                        flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    }
                    attachTriggerGestures(touchView, params, trig.id)
                    runCatching {
                        wm.addView(touchView, params)
                        val holder = TriggerHolder(trig, touchView, visualView, params)
                        triggerHolders[trig.id] = holder
                        newlyAddedIds += trig.id
                        if (trig.shape == TriggerShape.BADGE) {
                            touchView.post {
                                val (curW, curH) = screenMetrics()
                                relayoutAllTriggers(visibleEdgeTriggers(currentConfig), curW, curH)
                            }
                        }
                    }
                }
            }

            fun revealAllSatellites() {
                satellites.forEach { trig ->
                    val h = triggerHolders[trig.id] ?: return@forEach
                    h.view.alpha = 1f
                    setHolderTouchable(h, touchable = true)
                }
                updateTriggerPulseStates(lastRunningFlag, lastApprovalFlag, isVoiceCaptureActive())
                applyTouchZones()
                publishLiveButtonCenters()
            }

            val addedCanvas = runCatching { wm.addView(flightCanvas, buildFlightOverlayLayoutParams()) }.isSuccess
            if (!addedCanvas) {
                revealAllSatellites()
                return
            }
            flightOverlayView = flightCanvas
            flightLandingCleanup = { revealAllSatellites() }

            flightCanvas.post {
                if (flightOverlayView !== flightCanvas) return@post
                val overlayLoc = IntArray(2)
                flightCanvas.getLocationOnScreen(overlayLoc)
                val ox = overlayLoc[0].toFloat()
                val oy = overlayLoc[1].toFloat()

                val hubRect = triggerVisualRectOnScreen(activeMaster, screenW, screenH)
                val hubCx = hubRect.centerX() - ox
                val hubCy = hubRect.centerY() - oy

                val targetPairs = satellites.mapNotNull { trig ->
                    val h = triggerHolders[trig.id] ?: return@mapNotNull null
                    trig to triggerVisualRectOnScreen(h, screenW, screenH)
                }
                // Sort nearest first for a lively cascading burst outward from the master button
                val ordered = targetPairs.sortedBy { (_, r) ->
                    hypot((r.centerX() - hubRect.centerX()).toDouble(), (r.centerY() - hubRect.centerY()).toDouble())
                }
                val staggerStep = if (ordered.size > 1) (115L / (ordered.size - 1)).coerceAtMost(28L) else 0L
                val itemDur = 360f

                val items = ordered.mapIndexed { idx, (trig, rect) ->
                    val isOpen = trig.id in openIds || quickActionIsOn(trig.quickAction)
                    val ghost = buildTriggerVisual(trig, isPanelOpen = isOpen, editMode = editMode)
                    val gw = rect.width().roundToInt().coerceAtLeast(dp(6))
                    val gh = rect.height().roundToInt().coerceAtLeast(dp(6))
                    val lp = FrameLayout.LayoutParams(gw, gh, Gravity.TOP or Gravity.START)
                    val x0 = hubCx - gw * 0.5f
                    val y0 = hubCy - gh * 0.5f
                    val x2 = rect.left - ox
                    val y2 = rect.top - oy
                    val (cpx, cpy) = computeArcControlPoint(x0, y0, x2, y2, screenW.toFloat(), screenH.toFloat())
                    ghost.translationX = x0
                    ghost.translationY = y0
                    ghost.pivotX = gw * 0.5f
                    ghost.pivotY = gh * 0.5f
                    ghost.scaleX = 0.20f
                    ghost.scaleY = 0.20f
                    ghost.alpha = 0f
                    val baseAlpha = if (isOpen || editMode) 1f else trig.alpha
                    flightCanvas.addView(ghost, lp)
                    FlightItem(trig, ghost, baseAlpha, x0, y0, cpx, cpy, x2, y2, delayMs = idx * staggerStep)
                }

                val totalMs = (itemDur.toLong() + (items.maxOfOrNull { it.delayMs } ?: 0L)).coerceAtLeast(320L)
                val posInterp = OvershootInterpolator(0.75f)
                val scaleInterp = OvershootInterpolator(1.15f)

                val anim = ValueAnimator.ofFloat(0f, totalMs.toFloat()).apply {
                    duration = totalMs
                    interpolator = android.view.animation.LinearInterpolator()
                    addUpdateListener { va ->
                        val elapsed = va.animatedValue as Float
                        items.forEach { it ->
                            val p = ((elapsed - it.delayMs) / itemDur).coerceIn(0f, 1f)
                            if (p >= 1f) {
                                if (!it.landed) {
                                    it.landed = true
                                    it.ghost.visibility = View.INVISIBLE
                                    triggerHolders[it.trigger.id]?.let { h ->
                                        h.view.alpha = 1f
                                        setHolderTouchable(h, touchable = true)
                                    }
                                }
                                return@forEach
                            }
                            if (p <= 0f) return@forEach
                            val u = posInterp.getInterpolation(p)
                            val inv = 1f - u
                            val bx = inv * inv * it.x0 + 2f * inv * u * it.cx + u * u * it.x2
                            val by = inv * inv * it.y0 + 2f * inv * u * it.cy + u * u * it.y2
                            it.ghost.translationX = bx
                            it.ghost.translationY = by
                            val sc = 0.20f + 0.80f * scaleInterp.getInterpolation(p)
                            it.ghost.scaleX = sc
                            it.ghost.scaleY = sc
                            it.ghost.alpha = it.baseAlpha * (p / 0.35f).coerceIn(0f, 1f)
                        }
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (flightAnimator === animation) flightAnimator = null
                            val cleanup = flightLandingCleanup
                            flightLandingCleanup = null
                            cleanup?.invoke()
                            if (flightOverlayView === flightCanvas) {
                                flightOverlayView = null
                                runCatching { wm.removeViewImmediate(flightCanvas) }
                            }
                            if (pendingSyncAfterFlight) {
                                pendingSyncAfterFlight = false
                                syncTriggers(currentConfig)
                            }
                        }
                    })
                }
                flightAnimator = anim
                anim.start()
            }
        }
    }

    private fun animateTriggerEntry(view: View, trig: EdgeTriggerConfig, delayMs: Long) {
        view.alpha = 0f
        val offset = dpF(14f)
        when (trig.anchor) {
            EdgeAnchor.LEFT -> view.translationX = -offset
            EdgeAnchor.RIGHT -> view.translationX = offset
            EdgeAnchor.TOP -> view.translationY = -offset
            EdgeAnchor.BOTTOM -> view.translationY = offset
            EdgeAnchor.FREE -> Unit
        }
        view.animate()
            .alpha(trig.alpha)
            .translationX(0f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(250L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun isVoiceTrigger(trig: EdgeTriggerConfig): Boolean = trig.quickControl?.let {
        com.forgemind.app.quickcontrols.QuickControlActions.legacy(it.id) == EdgeQuickAction.VOICE_INPUT
    } ?: (trig.quickAction == EdgeQuickAction.VOICE_INPUT)

    private fun isVoiceCaptureActive(): Boolean {
        val app = application as? ForgeMindApp ?: return false
        return com.forgemind.app.voice.EdgeDictationPolicy.capturing(app.container.chatDictation.state.value,
            app.container.audioRecorder.isRecording.value, app.container.sttManager.isAndroidListening.value)
    }

    /** Toggle buttons on the edge light up while their function is on, instead of showing a toast. */
    private fun quickActionIsOn(action: EdgeQuickAction?): Boolean {
        val app = application as? ForgeMindApp ?: return false
        return when (action) {
            EdgeQuickAction.TOGGLE_TICKER -> currentConfig.tickerEnabled
            EdgeQuickAction.TOGGLE_TURBO -> app.container.browserController.turboModeEnabled.value
            EdgeQuickAction.TOGGLE_AUTO_SPEAK -> app.container.settingsRepo.voiceSettings.value.autoSpeakMode() != AutoSpeakMode.OFF
            EdgeQuickAction.VOICE_INPUT -> isVoiceCaptureActive()
            EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> !currentConfig.buttonsCollapsed
            else -> false
        }
    }

    private val litQuickActions = HashMap<String, Boolean>()
    private var quickMcpEnabled: Map<String, Boolean> = emptyMap()
    private fun quickControlIsOn(binding: com.forgemind.app.data.model.QuickControlBinding?): Boolean {
        if (binding == null) return false
        com.forgemind.app.quickcontrols.QuickControlActions.speechConnectionId(binding.id)?.let { id ->
            val voice = (application as? ForgeMindApp)?.container?.settingsRepo?.voiceSettings?.value ?: return false
            return voice.speechConnections.firstOrNull { it.id == id }?.let { SpeechConnections.isSelected(voice,it) } == true
        }
        com.forgemind.app.quickcontrols.QuickControlActions.mcpServerId(binding.id)?.let { return quickMcpEnabled[it] == true }
        com.forgemind.app.quickcontrols.QuickControlActions.legacy(binding.id)?.let { return quickActionIsOn(it) }
        val spec = com.forgemind.app.quickcontrols.QuickSettingSchema.find(binding.id) ?: return false
        if (spec.kind != com.forgemind.app.quickcontrols.QuickSettingKind.BOOLEAN) return false
        val app = application as? ForgeMindApp ?: return false
        return app.container.quickSettings.store.read(binding)?.toString() == "true"
    }


    private fun refreshQuickActionVisuals() {
        triggerHolders.entries.toList().forEach { (id, holder) ->
            speechControlTitle(holder.config.quickControl)?.let { title ->
                holder.visualView.findViewWithTag<TextView>("quick-speech-label")?.text=title
                holder.view.contentDescription=title
            }
            val on = if (holder.config.quickControl != null) quickControlIsOn(holder.config.quickControl)
                else holder.config.quickAction?.let { quickActionIsOn(it) } ?: return@forEach
            if (litQuickActions[id] != on) {
                litQuickActions[id] = on
                updateTriggerActiveVisual(id, isOpen = EdgeWorkspaceBridge.isTriggerOpen(id))
            }
        }
    }

    private fun speechControlTitle(binding:com.forgemind.app.data.model.QuickControlBinding?):String? {
        if(binding==null) return null
        val field=com.forgemind.app.quickcontrols.SpeechQuickField.parse(binding.id)
        val id=com.forgemind.app.quickcontrols.QuickControlActions.speechConnectionId(binding.id) ?: field?.connectionId ?: return null
        val record=(application as? ForgeMindApp)?.container?.settingsRepo?.voiceSettings?.value?.speechConnections?.firstOrNull {it.id==id}
            ?: return getString(R.string.speech_connection_unavailable)
        if(field==null) return record.name
        val label=getString(when(field.field) {"model"->R.string.voice_model;"voice"->R.string.voice_voice;else->R.string.settings_language_label})
        return "${record.name} · $label"
    }

    private fun observeQuickActionStates(app: ForgeMindApp) {
        serviceScope.launch {
            app.container.db.mcpServerDao().observeAll().collect { servers ->
                quickMcpEnabled = servers.associate { it.id to it.enabled }
                refreshQuickActionVisuals()
            }
        }
        serviceScope.launch {
            val repo = app.container.settingsRepo
            val changes = listOf(repo.agentSettings, repo.searchSettings, repo.uiThemeSettings,
                repo.edgeWorkspaceConfig, repo.mcpHostSettings, repo.chatArchiveSettings,
                repo.localAiSettings, repo.providerConfigs, repo.activeProviderId)
            kotlinx.coroutines.flow.merge(*changes.map { flow -> flow.map { Unit } }.toTypedArray()).collect {
                refreshQuickActionVisuals()
            }
        }
        serviceScope.launch {
            combine(
                app.container.browserController.turboModeEnabled,
                app.container.settingsRepo.voiceSettings,
                app.container.audioRecorder.isRecording,
                app.container.sttManager.isAndroidListening,
                app.container.chatDictation.state
            ) { _, _, audioRec, androidListening, dictation ->
                com.forgemind.app.voice.EdgeDictationPolicy.capturing(dictation, audioRec, androidListening)
            }.collectLatest { voiceActive ->
                    promoteMicrophoneForeground(voiceActive)
                    refreshQuickActionVisuals()
                    updateTriggerPulseStates(lastRunningFlag, lastApprovalFlag, voiceActive)
                }
        }
    }

    /** A short bounce acknowledges a one-shot action (stop, new chat, open) on the button itself. */
    private fun flashTrigger(triggerId: String) {
        val holder = triggerHolders[triggerId] ?: return
        val v = holder.visualView
        // Edge-bound silhouettes acknowledge in place; scaling rounded/rotated tips detaches them.
        val scale = if (holder.config.anchor == EdgeAnchor.FREE) 1.18f else 1f
        v.animate().scaleX(scale).scaleY(scale).alpha(1f).setDuration(90L).setInterpolator(DecelerateInterpolator())
            .withEndAction {
                v.animate().scaleX(1f).scaleY(1f).setDuration(240L).setInterpolator(OvershootInterpolator(2f)).start()
                updateTriggerActiveVisual(triggerId, EdgeWorkspaceBridge.isTriggerOpen(triggerId))
            }
            .start()
    }

    private fun updateTriggerActiveVisual(triggerId: String, isOpen: Boolean) {
        val holder = triggerHolders[triggerId] ?: return
        val trig = holder.config
        @Suppress("NAME_SHADOWING")
        val isOpen = isOpen || quickActionIsOn(trig.quickAction) || quickControlIsOn(trig.quickControl)
        val fillColor = parseColorSafe(trig.colorHex, palette.accentText)
        val strokeColor = parseColorSafe(trig.borderColorHex, Color.WHITE)
        holder.visualView.background = buildTriggerBackground(
            trig = trig,
            fillColor = fillColor,
            strokeColor = strokeColor,
            isPanelOpen = isOpen,
            editMode = !currentConfig.layoutLocked
        )
        holder.visualView.animate()
            .alpha(if (isOpen || !currentConfig.layoutLocked) 1.0f else trig.alpha)
            .setDuration(170L)
            .start()
    }

    private fun updateTriggerPulseStates(running: Boolean, hasApprovals: Boolean, recording: Boolean) {
        triggerHolders.values.forEach { holder ->
            val isVoiceTrigger = isVoiceTrigger(holder.config)
            val isTickerTrigger = holder.config.quickAction == EdgeQuickAction.TOGGLE_TICKER
            val isApprovalRelevant = holder.config.autoShowCondition == TriggerCondition.ON_APPROVAL ||
                (com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(holder.config) && !holder.config.isMasterDock() &&
                    (EdgeModuleType.CHAT in holder.config.modules || EdgeModuleType.AGENT_CONTROL in holder.config.modules))
            val shouldPulse = (recording && isVoiceTrigger) || (hasApprovals && isApprovalRelevant) || (running && isTickerTrigger)
            if (shouldPulse && holder.pulseAnimator == null) {
                val anim = ObjectAnimator.ofPropertyValuesHolder(
                    holder.visualView,
                    PropertyValuesHolder.ofFloat(View.ALPHA, holder.config.alpha, 1f, holder.config.alpha)
                ).apply {
                    duration = if (recording && isVoiceTrigger) 650L else 1000L
                    repeatCount = ObjectAnimator.INFINITE
                    interpolator = DecelerateInterpolator()
                    start()
                }
                holder.pulseAnimator = anim
            } else if (!shouldPulse && holder.pulseAnimator != null) {
                holder.pulseAnimator?.cancel()
                holder.pulseAnimator = null
                val lit = EdgeWorkspaceBridge.isTriggerOpen(holder.config.id) ||
                    quickActionIsOn(holder.config.quickAction) ||
                    !currentConfig.layoutLocked
                holder.visualView.alpha = if (lit) 1f else holder.config.alpha
            }
        }
    }

    /**
     * Computes a generous invisible touch hitbox around thin edge handles (e.g. an 8dp slim bar
     * gets a 38dp×56dp touch window flush against the edge) so fingers hit reliably on first tap
     * while the visible handle stays razor-sleek.
     */
    private fun triggerHitboxDimensionsPx(trig: EdgeTriggerConfig): Pair<Int, Int> {
        if (trig.shape == TriggerShape.BADGE) {
            return WindowManager.LayoutParams.WRAP_CONTENT to WindowManager.LayoutParams.WRAP_CONTENT
        }
        val visW = dp(trig.widthDp)
        val visH = dp(trig.heightDp)
        if (trig.shape == TriggerShape.DIAMOND) {
            val size = EdgeTriggerLayoutMath.visualSize(trig.shape, visW, visH, cornerRadiusPx = dpF(6f))
            return size.width.coerceAtLeast(dp(46)) to size.height.coerceAtLeast(dp(46))
        }
        return when (trig.anchor) {
            EdgeAnchor.LEFT, EdgeAnchor.RIGHT -> maxOf(visW, dp(38)) to maxOf(visH, dp(56))
            EdgeAnchor.TOP, EdgeAnchor.BOTTOM -> maxOf(visW, dp(56)) to maxOf(visH, dp(38))
            EdgeAnchor.FREE -> maxOf(visW, dp(44)) to maxOf(visH, dp(44))
        }
    }

    private fun buildTriggerLayoutParams(
        trig: EdgeTriggerConfig,
        screenW: Int,
        screenH: Int,
        resolvedPos: Pair<Int, Int>? = null
    ): WindowManager.LayoutParams {
        val (widthPx, heightPx) = triggerHitboxDimensionsPx(trig)
        val estW = if (widthPx > 0) widthPx else dp(96)
        val estH = if (heightPx > 0) heightPx else dp(44)
        val (px, py) = resolvedPos ?: triggerPosition(trig, estW, estH, screenW, screenH)

        return WindowManager.LayoutParams(
            widthPx,
            heightPx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = px
            y = py
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                isFitInsetsIgnoringVisibility = false
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
    }

    private fun flushCornerRadii(anchor: EdgeAnchor, radiusPx: Float): FloatArray = when (anchor) {
        EdgeAnchor.LEFT -> floatArrayOf(0f, 0f, radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f)
        EdgeAnchor.RIGHT -> floatArrayOf(radiusPx, radiusPx, 0f, 0f, 0f, 0f, radiusPx, radiusPx)
        EdgeAnchor.TOP -> floatArrayOf(0f, 0f, 0f, 0f, radiusPx, radiusPx, radiusPx, radiusPx)
        EdgeAnchor.BOTTOM -> floatArrayOf(radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f)
        EdgeAnchor.FREE -> FloatArray(8) { radiusPx }
    }

    private fun buildTriggerBackground(
        trig: EdgeTriggerConfig,
        fillColor: Int,
        strokeColor: Int,
        isPanelOpen: Boolean,
        editMode: Boolean
    ): Drawable {
        val activeBorder = when {
            editMode -> palette.emerald
            isPanelOpen -> Color.WHITE
            else -> strokeColor
        }
        val strokeAlpha = if (isPanelOpen || editMode) 0.92f else 0.55f
        val label = contrastIconTint(fillColor)
        val topSheen = ThemeContrast.backgroundForText(lighten(fillColor, if (isPanelOpen) 0.08f else 0.04f), label, fillColor)
        val bottomDepth = ThemeContrast.backgroundForText(darken(fillColor, 0.05f), label, fillColor)

        return when (trig.shape) {
            TriggerShape.EDGE_ARC -> EdgeArcDrawable(
                anchor = trig.anchor,
                topColor = withAlpha(topSheen, if (isPanelOpen) 0.95f else 0.86f),
                bottomColor = withAlpha(bottomDepth, if (isPanelOpen) 0.95f else 0.86f),
                strokeColor = withAlpha(activeBorder, strokeAlpha),
                strokeWidthPx = dpF(if (isPanelOpen || editMode) 1.5f else 1f)
            )
            TriggerShape.EDGE_SLIM_BAR, TriggerShape.EDGE_TAB -> GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(topSheen, bottomDepth)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                val r = dpF(trig.cornerRadiusDp.coerceAtLeast(8).toFloat())
                cornerRadii = flushCornerRadii(trig.anchor, r)
                setStroke(dp(if (isPanelOpen || editMode) 2 else 1), withAlpha(activeBorder, strokeAlpha))
            }
            TriggerShape.DOT -> GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(topSheen, bottomDepth)
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(if (isPanelOpen || editMode) 2 else 1), withAlpha(activeBorder, strokeAlpha))
            }
            TriggerShape.RING -> GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(withAlpha(if (isPanelOpen) fillColor else palette.surfaceDark, if (isPanelOpen) 0.34f else 0.72f))
                setStroke(dp(3), if (editMode) palette.emerald else if (isPanelOpen) Color.WHITE else fillColor)
            }
            TriggerShape.PILL -> GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(topSheen, bottomDepth)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(trig.cornerRadiusDp.coerceAtLeast(10).toFloat())
                setStroke(dp(if (isPanelOpen || editMode) 2 else 1), withAlpha(activeBorder, strokeAlpha))
            }
            TriggerShape.ROUNDED_SQUARE -> GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(topSheen, bottomDepth)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(trig.cornerRadiusDp.coerceAtLeast(8).toFloat())
                setStroke(dp(if (isPanelOpen || editMode) 2 else 1), withAlpha(activeBorder, strokeAlpha))
            }
            TriggerShape.DIAMOND -> GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(topSheen, bottomDepth)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(6f)
                setStroke(dp(if (isPanelOpen || editMode) 2 else 1), withAlpha(activeBorder, strokeAlpha))
            }
            TriggerShape.BADGE -> GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(withAlpha(palette.surfaceElevated, 0.94f), withAlpha(palette.surfaceDark, 0.94f))
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(trig.cornerRadiusDp.coerceAtLeast(14).toFloat())
                setStroke(dp(if (isPanelOpen || editMode) 2 else 1), withAlpha(if (editMode) palette.emerald else fillColor, 0.85f))
            }
        }
    }

    private fun buildTriggerVisual(trig: EdgeTriggerConfig, isPanelOpen: Boolean, editMode: Boolean): FrameLayout {
        val fillColor = parseColorSafe(trig.colorHex, palette.accentText)
        val strokeColor = parseColorSafe(trig.borderColorHex, Color.WHITE)
        val visual = FrameLayout(this).apply {
            alpha = if (isPanelOpen || editMode) 1f else trig.alpha
            elevation = if (trig.isFlushEdgeShape()) dpF(2f) else dpF(6f)
            background = buildTriggerBackground(trig, fillColor, strokeColor, isPanelOpen, editMode)
            if (trig.shape == TriggerShape.DIAMOND) rotation = 45f
            if (trig.shape == TriggerShape.BADGE) setPadding(dp(10), dp(6), dp(12), dp(6))
        }

        val resolvedDrawable = EdgeIconCatalog.resolveTriggerDrawable(trig)
        val iconTint = when (trig.shape) {
            TriggerShape.RING, TriggerShape.BADGE -> palette.accentText
            else -> contrastIconTint(fillColor)
        }
        val dockExtraRot = if (trig.isMasterDock() && !currentConfig.buttonsCollapsed) 45f else 0f

        when {
            EdgeIconCatalog.isCleanShapeOnly(trig) -> {
                if (trig.shape == TriggerShape.EDGE_SLIM_BAR) {
                    val isVert = trig.heightDp >= trig.widthDp
                    val bar = View(this).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dpF(2f)
                            setColor(withAlpha(Color.WHITE, 0.55f))
                        }
                    }
                    val bw = if (isVert) dp(2) else (dp(trig.widthDp) * 0.45f).roundToInt().coerceAtLeast(dp(10))
                    val bh = if (isVert) (dp(trig.heightDp) * 0.42f).roundToInt().coerceAtLeast(dp(12)) else dp(2)
                    visual.addView(bar, FrameLayout.LayoutParams(bw, bh, Gravity.CENTER))
                }
            }
            trig.shape == TriggerShape.BADGE -> {
                val badgeRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                if (resolvedDrawable != null) {
                    badgeRow.addView(ImageView(this).apply {
                        setImageResource(resolvedDrawable)
                        setColorFilter(iconTint, PorterDuff.Mode.SRC_IN)
                        layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(5) }
                    })
                } else {
                    badgeRow.addView(TextView(this).apply {
                        text = trig.symbol
                        setTextColor(iconTint)
                        textSize = 11.5f
                        setPadding(0, 0, dp(4), 0)
                    })
                }
                badgeRow.addView(TextView(this).apply {
                    tag = "quick-speech-label"
                    text = speechControlTitle(trig.quickControl) ?: trig.title
                    setTextColor(palette.textPrimary)
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                visual.addView(badgeRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            }
            resolvedDrawable != null -> {
                val minSide = minOf(trig.widthDp, trig.heightDp)
                val iconSizeDp = (minSide * 0.68f).roundToInt().coerceIn(10, 26)
                val iv = ImageView(this).apply {
                    setImageResource(resolvedDrawable)
                    setColorFilter(iconTint, PorterDuff.Mode.SRC_IN)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    val baseRot = when {
                        trig.shape == TriggerShape.DIAMOND -> -45f
                        trig.iconId == "geo_chevron" && trig.anchor == EdgeAnchor.LEFT -> 180f
                        else -> 0f
                    }
                    rotation = baseRot + dockExtraRot
                }
                visual.addView(iv, FrameLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp), Gravity.CENTER))
            }
            else -> {
                val tv = TextView(this).apply {
                    text = trig.symbol
                    setTextColor(iconTint)
                    textSize = if (minOf(trig.widthDp, trig.heightDp) <= 18) 9.5f else 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    maxLines = 1
                    rotation = (if (trig.shape == TriggerShape.DIAMOND) -45f else 0f) + dockExtraRot
                }
                visual.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            }
        }
        return visual
    }

    private fun buildTriggerView(trig: EdgeTriggerConfig, isPanelOpen: Boolean, editMode: Boolean): Pair<View, View> {
        val visual = buildTriggerVisual(trig, isPanelOpen, editMode)

        // Wrap visual handle inside a transparent touch-target container so even razor-thin edge bars
        // are effortless to tap on the first try while remaining visually flush and minimal.
        val touchContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val childGravity = when (trig.anchor) {
            EdgeAnchor.LEFT -> Gravity.LEFT or Gravity.CENTER_VERTICAL
            EdgeAnchor.RIGHT -> Gravity.RIGHT or Gravity.CENTER_VERTICAL
            EdgeAnchor.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
            EdgeAnchor.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            EdgeAnchor.FREE -> Gravity.CENTER
        }
        val childW = if (trig.shape == TriggerShape.BADGE) ViewGroup.LayoutParams.WRAP_CONTENT else dp(trig.widthDp)
        val childH = if (trig.shape == TriggerShape.BADGE) ViewGroup.LayoutParams.WRAP_CONTENT else dp(trig.heightDp)
        if (trig.shape == TriggerShape.DIAMOND) {
            // Align the rotated envelope, not its unrotated rectangle, to the physical edge.
            val size = EdgeTriggerLayoutMath.visualSize(trig.shape, childW, childH, cornerRadiusPx = dpF(6f))
            val slot = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
            slot.addView(visual, FrameLayout.LayoutParams(childW, childH, Gravity.CENTER))
            touchContainer.addView(slot, FrameLayout.LayoutParams(size.width, size.height, childGravity))
        } else {
            touchContainer.addView(visual, FrameLayout.LayoutParams(childW, childH, childGravity))
        }
        return touchContainer to visual
    }

    /**
     * Edge button gestures:
     * - tap, or a quick swipe inward while the layout is locked, opens the button;
     * - long press lifts the button (haptic + scale); keep the finger down and drag to move it, even
     *   with the layout locked, along its selected edge (FREE moves in both axes). Releasing without
     *   moving opens only this button's editor;
     * - in layout edit mode the button follows the finger at once, in every direction.
     * Nothing here rebuilds windows mid-gesture: the drop is saved once, on release.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachTriggerGestures(
        view: View,
        params: WindowManager.LayoutParams,
        triggerId: String
    ) {
        val wm = windowManager ?: return
        val dragSlop = dp(8).toFloat()
        val swipeThreshold = dp(24).toFloat()
        var startRawX = 0f
        var startRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var lifted = false
        var dragging = false
        var editingAtDown = false
        var voiceHold = false
        var voiceHoldToken: String? = null

        fun holder() = triggerHolders[triggerId]

        if (holder()?.config?.let(::isVoiceTrigger) == true) {
            view.contentDescription = getString(R.string.chat_voice_input_desc)
            // Accessibility click uses a latched start/stop even when touch is hold-to-talk.
            view.setOnClickListener { holder()?.config?.let(::onTriggerActivated) }
        }

        val liftRunnable = Runnable {
            if (moved) return@Runnable
            lifted = true
            performHaptic(strong = true)
            val scale = if (holder()?.config?.anchor == EdgeAnchor.FREE) 1.14f else 1f
            holder()?.visualView?.animate()
                ?.scaleX(scale)?.scaleY(scale)?.alpha(1f)
                ?.setDuration(140L)
                ?.setInterpolator(DecelerateInterpolator())
                ?.start()
        }

        fun settleVisual() {
            val h = holder() ?: return
            h.visualView.animate()
                .scaleX(1f).scaleY(1f)
                .setDuration(200L)
                .setInterpolator(OvershootInterpolator(1.4f))
                .start()
            updateTriggerActiveVisual(triggerId, isOpen = EdgeWorkspaceBridge.isTriggerOpen(triggerId))
        }

        fun finishGesture() {
            val h = holder() ?: return
            h.touching = false
            if (h.needsResync) resyncTrigger(triggerId)
        }

        view.setOnTouchListener { _, ev ->
            val trig = holder()?.config ?: return@setOnTouchListener false
            val editMode = !currentConfig.layoutLocked
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    holder()?.touching = true
                    holder()?.let { stopSnap(it) }
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    lifted = false
                    dragging = false
                    editingAtDown = editMode
                    val mode = (application as? ForgeMindApp)?.container?.settingsRepo?.voiceSettings?.value?.dictationMode
                        ?: com.forgemind.app.data.model.DictationMode.TAP_TO_RECORD
                    voiceHold = com.forgemind.app.voice.EdgeDictationPolicy.holdGesture(mode, !editMode, isVoiceTrigger(trig))
                    if (voiceHold) {
                        performHaptic()
                        voiceHoldToken = startEdgeHoldDictation()
                        holder()?.cancelCaptureGesture = {
                            voiceHoldToken?.let { edgeDictation?.releaseHold(it, cancelled = true) }
                            voiceHoldToken = null
                        }
                    } else mainHandler.postDelayed(liftRunnable, LIFT_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (voiceHold) return@setOnTouchListener true
                    val dx = ev.rawX - startRawX
                    val dy = ev.rawY - startRawY
                    if (!moved && hypot(dx.toDouble(), dy.toDouble()) > dragSlop) {
                        moved = true
                        if (!lifted) mainHandler.removeCallbacks(liftRunnable)
                        dragging = lifted || (editingAtDown && editMode)
                    }
                    if (dragging) {
                        val (sw, sh) = screenMetrics()
                        val (hbW, hbH) = triggerHitboxDimensionsPx(trig)
                        val vw = view.width.takeIf { it > 0 } ?: hbW.takeIf { it > 0 } ?: dp(trig.widthDp)
                        val vh = view.height.takeIf { it > 0 } ?: hbH.takeIf { it > 0 } ?: dp(trig.heightDp)
                        val box = triggerBoxForLayout(trig).copy(viewW = vw, viewH = vh)
                        val position = EdgeTriggerLayoutMath.constrainDrag(
                            box, startX + dx.roundToInt(), startY + dy.roundToInt(), sw, sh,
                            safeEdgeInsets(), nonFlushSidePadForScreen(sw, sh),
                            editingLayout = editingAtDown && editMode
                        )
                        params.x = position.x
                        params.y = position.y
                        runCatching { wm.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(liftRunnable)
                    val cancelled = ev.actionMasked == MotionEvent.ACTION_CANCEL
                    holder()?.touching = false
                    if (voiceHold) {
                        voiceHoldToken?.let { edgeDictation?.releaseHold(it, cancelled) }
                        voiceHoldToken = null
                        voiceHold = false
                        holder()?.cancelCaptureGesture = null
                        finishGesture()
                        return@setOnTouchListener true
                    }
                    when {
                        dragging -> {
                            if (lifted) settleVisual()
                            if (cancelled) {
                                params.x = startX
                                params.y = startY
                                runCatching { wm.updateViewLayout(view, params) }
                            } else {
                                persistMovedTriggerPosition(trig, view, params, allowReanchor = editingAtDown && editMode)
                            }
                        }
                        lifted -> {
                            settleVisual()
                            if (!cancelled) {
                                performHaptic()
                                EdgeWorkspaceBridge.openTriggerEditor(this, trig.id)
                            }
                        }
                        cancelled -> Unit
                        !moved -> {
                            performHaptic()
                            onTriggerActivated(trig)
                        }
                        else -> {
                            val dx = ev.rawX - startRawX
                            val dy = ev.rawY - startRawY
                            val isInwardSwipe = when (trig.anchor) {
                                EdgeAnchor.LEFT -> dx > swipeThreshold && abs(dx) > abs(dy) * 1.3f
                                EdgeAnchor.RIGHT -> dx < -swipeThreshold && abs(dx) > abs(dy) * 1.3f
                                EdgeAnchor.TOP -> dy > swipeThreshold && abs(dy) > abs(dx) * 1.3f
                                EdgeAnchor.BOTTOM -> dy < -swipeThreshold && abs(dy) > abs(dx) * 1.3f
                                EdgeAnchor.FREE -> false
                            }
                            if (isInwardSwipe) {
                                performHaptic()
                                onTriggerActivated(trig)
                            }
                        }
                    }
                    finishGesture()
                    true
                }
                else -> false
            }
        }
    }

    private fun animateTriggerPosition(
        triggerId: String,
        view: View,
        params: WindowManager.LayoutParams,
        targetX: Int,
        targetY: Int
    ) {
        val wm = windowManager ?: return
        val fromX = params.x
        val fromY = params.y
        if (fromX == targetX && fromY == targetY) return
        val holder = triggerHolders[triggerId]
        holder?.let { stopSnap(it) }
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                params.x = (fromX + (targetX - fromX) * f).roundToInt()
                params.y = (fromY + (targetY - fromY) * f).roundToInt()
                runCatching { wm.updateViewLayout(view, params) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    // Only a snap that finished on its own applies waiting changes; a stopped one was
                    // detached first by [stopSnap].
                    val h = triggerHolders[triggerId] ?: return
                    if (h.snapAnimator !== animation) return
                    h.snapAnimator = null
                    if (h.needsResync) resyncTrigger(triggerId)
                }
            })
            start()
        }
        holder?.snapAnimator = anim
    }

    /** Stops a snap animation without letting its end listener apply anything. */
    private fun stopSnap(holder: TriggerHolder) {
        val anim = holder.snapAnimator ?: return
        holder.snapAnimator = null
        anim.cancel()
    }

    private fun persistMovedTriggerPosition(
        trig: EdgeTriggerConfig,
        view: View,
        params: WindowManager.LayoutParams,
        allowReanchor: Boolean
    ) {
        val (sw, sh) = screenMetrics()
        val (hbW, hbH) = triggerHitboxDimensionsPx(trig)
        val vw = view.width.takeIf { it > 0 } ?: hbW.takeIf { it > 0 } ?: dp(trig.widthDp)
        val vh = view.height.takeIf { it > 0 } ?: hbH.takeIf { it > 0 } ?: dp(trig.heightDp)

        val insets = safeEdgeInsets()
        var updated = computeDraggedTriggerUpdate(
            trig = trig,
            posX = params.x,
            posY = params.y,
            viewW = vw,
            viewH = vh,
            screenW = sw,
            screenH = sh,
            edgeSnapBandPx = dp(32),
            freeResnapBandPx = dp(20),
            safeTop = insets.top,
            safeBottom = insets.bottom,
            safeLeft = insets.left,
            safeRight = insets.right,
            nonFlushSidePadPx = nonFlushSidePadForScreen(sw, sh),
            allowReanchor = allowReanchor
        )
        if (updated.anchor != trig.anchor || updated.widthDp != trig.widthDp || updated.heightDp != trig.heightDp) {
            val (newW, newH) = triggerHitboxDimensionsPx(updated)
            updated = EdgeTriggerLayoutMath.rebaseDrop(
                triggerBoxForLayout(trig).copy(viewW = vw, viewH = vh), updated, params.x, params.y,
                newW.takeIf { it > 0 } ?: vw, newH.takeIf { it > 0 } ?: vh,
                sw, sh, insets, nonFlushSidePadForScreen(sw, sh)
            )
        }
        val visualChanged = triggerVisualKey(trig) != triggerVisualKey(updated)

        val nextVisible = visibleEdgeTriggers(
            currentConfig.copy(
                triggers = currentConfig.triggers.map { if (it.id == updated.id) updated else it }
            )
        )
        val placements = computeAllTriggerPlacements(nextVisible, sw, sh)
        if (updated.anchor != EdgeAnchor.FREE) {
            val (snapX, snapY) = placements[updated.id]?.let { it.x to it.y }
                ?: triggerPosition(updated, vw, vh, sw, sh)
            animateTriggerPosition(trig.id, view, params, snapX, snapY)
        }

        val holder = triggerHolders[trig.id]
        if (visualChanged && holder != null) {
            // Keep holder.config at the old visual state so syncTriggers / resyncTrigger detects
            // the anchor or dimension change and rebuilds the view cleanly once snap finishes.
            holder.needsResync = true
            if (!holder.busy) {
                replaceTrigger(updated, sw, sh, editMode = !currentConfig.layoutLocked, resolvedPos = placements[updated.id]?.let { it.x to it.y })
            }
        } else {
            holder?.config = updated
        }
        saveUpdatedTrigger(updated)
        relayoutAllTriggers(nextVisible, sw, sh, placements)
        mainHandler.postDelayed({ publishLiveButtonCenters() }, 200L)
    }

    private fun onTriggerActivated(trig: EdgeTriggerConfig) {
        trig.quickControl?.let { binding ->
            val app = application as? ForgeMindApp ?: return
            val legacy = com.forgemind.app.quickcontrols.QuickControlActions.legacy(binding.id)
            val speech = com.forgemind.app.quickcontrols.QuickControlActions.speechConnectionId(binding.id)
            val mcp = com.forgemind.app.quickcontrols.QuickControlActions.mcpServerId(binding.id)
            val setting = com.forgemind.app.quickcontrols.QuickSettingSchema.find(binding.id)
            when {
                speech != null -> serviceScope.launch {
                    try { app.container.settingsRepo.selectSpeechConnection(speech) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { showShortToast(getString(R.string.speech_connection_unavailable)) }
                }
                legacy != null -> executeQuickAction(legacy)
                mcp != null -> serviceScope.launch {
                    try { app.container.quickSettings.setMcpServer(mcp) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { showShortToast(getString(R.string.edge_mcp_unavailable)) }
                }
                setting?.kind == com.forgemind.app.quickcontrols.QuickSettingKind.BOOLEAN -> serviceScope.launch {
                    try { app.container.quickSettings.store.toggle(binding) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { showShortToast(getString(R.string.edge_setting_unavailable)) }
                }
                com.forgemind.app.quickcontrols.QuickChatAction.fromId(binding.id) != null -> EdgeWorkspaceBridge.requestControl(this, binding)
                com.forgemind.app.quickcontrols.SpeechQuickField.parse(binding.id) != null -> EdgeWorkspaceBridge.toggleTriggerWindow(this, trig.id, currentConfig.allowMultiWindow)
                setting != null -> EdgeWorkspaceBridge.toggleTriggerWindow(this, trig.id, currentConfig.allowMultiWindow)
                else -> showShortToast(getString(R.string.edge_action_unavailable))
            }
            return
        }
        val action = trig.quickAction
        if (action != null) {
            if (action != EdgeQuickAction.TOGGLE_DOCK_BUTTONS) {
                flashTrigger(trig.id)
            }
            executeQuickAction(action)
            return
        }
        EdgeWorkspaceBridge.toggleTriggerWindow(this, trig.id, currentConfig.allowMultiWindow)
    }

    private fun executeQuickAction(action: EdgeQuickAction) {
        val app = application as? ForgeMindApp ?: return
        when (action) {
            EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> toggleButtonsCollapsed()
            EdgeQuickAction.TOGGLE_TICKER -> toggleTickerEnabled()
            EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> {
                val nextLocked = !currentConfig.layoutLocked
                val nextCollapsed = if (!nextLocked) false else currentConfig.buttonsCollapsed
                saveUpdatedConfig(currentConfig.copy(layoutLocked = nextLocked, buttonsCollapsed = nextCollapsed))
                if (!nextLocked) {
                    val firstWindowIds = currentConfig.triggers
                        .filter { it.enabled && it.showEdgeButton && com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(it) }
                        .map { it.id }
                    EdgeWorkspaceBridge.openEditStage(this, firstWindowIds)
                }
            }
            EdgeQuickAction.VOICE_INPUT -> toggleVoiceInput(app)
            EdgeQuickAction.STOP_AGENT -> {
                app.container.agentEngine.cancelRun()
            }
            EdgeQuickAction.NEW_CHAT -> {
                serviceScope.launch(Dispatchers.IO) {
                    val provId = app.container.settingsRepo.activeProviderId.value
                    val prov = app.container.settingsRepo.getProviderConfig(provId)
                    val newSession = com.forgemind.app.data.db.ChatSessionEntity(
                        id = java.util.UUID.randomUUID().toString(),
                        title = getString(R.string.floating_new_chat),
                        providerId = prov.providerId,
                        modelId = prov.modelId
                    )
                    app.container.db.sessionDao().upsert(newSession)
                    app.container.settingsRepo.setActiveSessionId(newSession.id)
                    activeSessionIdFlow.value = newSession.id
                }
            }
            EdgeQuickAction.TOGGLE_TURBO -> {
                app.container.browserController.setTurboMode(!app.container.browserController.turboModeEnabled.value)
            }
            EdgeQuickAction.TOGGLE_AUTO_SPEAK -> {
                serviceScope.launch {
                    val cur = app.container.settingsRepo.voiceSettings.value
                    val next = cur.cycleAutoSpeakMode()
                    app.container.settingsRepo.saveVoiceSettings(next)
                    if (next.autoSpeakMode() == AutoSpeakMode.OFF) {
                        app.container.ttsManager.stop()
                    }
                }
            }
            EdgeQuickAction.STOP_TTS -> app.container.ttsManager.stop()
            EdgeQuickAction.COMPACT_CONTEXT -> {
                val sid = activeSessionIdFlow.value ?: return
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { app.container.agentEngine.compactSessionNow(sid) }
                }
            }
            EdgeQuickAction.RECONNECT_ALL_STACK -> {
                serviceScope.launch(Dispatchers.IO) {
                    val sc = app.container.connectionShortcutStore.findById(com.forgemind.app.setup.BuiltInConnectionShortcuts.ID_ALL_STACK)
                        ?: return@launch
                    val res = runCatching { app.container.connectionShortcutRunner.runShortcut(sc) }.getOrNull()
                    val summary = res?.lastSummary?.takeIf { it.isNotBlank() }
                    if (summary != null) showShortToast(summary)
                }
            }
            EdgeQuickAction.RECONNECT_CODING_STACK -> {
                serviceScope.launch(Dispatchers.IO) {
                    val sc = app.container.connectionShortcutStore.findById(com.forgemind.app.setup.BuiltInConnectionShortcuts.ID_CODING_TERMUX)
                        ?: return@launch
                    val res = runCatching { app.container.connectionShortcutRunner.runShortcut(sc) }.getOrNull()
                    val summary = res?.lastSummary?.takeIf { it.isNotBlank() }
                    if (summary != null) showShortToast(summary)
                }
            }
            EdgeQuickAction.RECONNECT_SERVER_STACK -> {
                serviceScope.launch(Dispatchers.IO) {
                    val sc = app.container.connectionShortcutStore.findById(com.forgemind.app.setup.BuiltInConnectionShortcuts.ID_REMOTE_SERVER)
                        ?: return@launch
                    val res = runCatching { app.container.connectionShortcutRunner.runShortcut(sc) }.getOrNull()
                    val summary = res?.lastSummary?.takeIf { it.isNotBlank() }
                    if (summary != null) showShortToast(summary)
                }
            }
            EdgeQuickAction.OPEN_RECONNECT_CENTER,
            EdgeQuickAction.OPEN_PERMISSIONS_RECOVERY,
            EdgeQuickAction.OPEN_TERMUX_SETUP -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_CHAT -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_FILES -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_TERMINAL -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_BROWSER -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_SETTINGS -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_SETTINGS_PROVIDERS -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_SETTINGS_MCP -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_SETTINGS_VOICE -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_ASSISTANTS -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_SKILLS -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_MEMORY -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.EXPORT_BACKUP, EdgeQuickAction.EXPORT_MARKDOWN ->
                EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.OPEN_EDGE_DESIGNER -> EdgeWorkspaceBridge.requestQuickAction(this, action)
            EdgeQuickAction.SWITCH_TO_CLASSIC -> {
                saveUpdatedConfig(currentConfig.copy(interfaceMode = AppInterfaceMode.CLASSIC))
                EdgeWorkspaceBridge.closeAll()
                runCatching {
                    startActivity(Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                    })
                }
            }
            EdgeQuickAction.CLOSE_ALL_WINDOWS -> EdgeWorkspaceBridge.closeAll()
        }
    }

    private fun edgeDictationBridge(app: ForgeMindApp): com.forgemind.app.voice.EdgeDictationBridge =
        edgeDictation ?: com.forgemind.app.voice.EdgeDictationBridge(app.container.chatDictation, serviceScope,
            resolveChat = {
                val repo = app.container.settingsRepo
                val db = app.container.db
                val requested = repo.getActiveSessionId()?.takeIf(String::isNotBlank) ?: activeSessionIdFlow.value
                val existing = requested?.let { db.sessionDao().getById(it) } ?: db.sessionDao().getAll().firstOrNull()
                val sid = existing?.id ?: run {
                    val provider = repo.getProviderConfig(repo.activeProviderId.value)
                    val session = com.forgemind.app.data.db.ChatSessionEntity(java.util.UUID.randomUUID().toString(),
                        getString(R.string.floating_new_chat), providerId = provider.providerId, modelId = provider.modelId)
                    db.sessionDao().upsert(session); repo.setActiveSessionId(session.id); session.id
                }
                activeSessionIdFlow.value = sid
                sid
            }, settings = { app.container.settingsRepo.voiceSettings.value },
            onText = { owner, text -> deliverEdgeDictation(app, owner, text) },
            onError = { message ->
                showShortToast(when (message) {
                    "dictation_empty" -> getString(R.string.toast_recording_empty)
                    "voice_capture_busy" -> getString(R.string.voice_capture_busy)
                    else -> getString(R.string.floating_stt_err, message)
                })
            }).also { edgeDictation = it }

    private fun toggleVoiceInput(app: ForgeMindApp) {
        if (app.container.voiceCaptureCoordinator.routeHandsFreeAction()) return
        if (app.container.chatDictation.state.value == null && !hasRecordAudioPermission()) {
            showShortToast(getString(R.string.perm_mic_required)); return
        }
        edgeDictationBridge(app).toggle()
    }

    private fun startEdgeHoldDictation(): String? {
        val app = application as? ForgeMindApp ?: return null
        if (app.container.chatDictation.state.value == null && !hasRecordAudioPermission()) {
            showShortToast(getString(R.string.perm_mic_required)); return null
        }
        return edgeDictationBridge(app).pressHold()
    }

    private suspend fun deliverEdgeDictation(app: ForgeMindApp, owner: com.forgemind.app.voice.ChatDictationState, text: String) {
        val c = app.container
        fun saveDraft() {
            val draft = c.chatDrafts.get(owner.sessionId)
            c.chatDrafts.set(owner.sessionId, draft.copy(text = listOf(draft.text, text).filter(String::isNotBlank).joinToString("\n")))
            c.chatDrafts.flushSoon()
        }
        try {
            val selected = c.settingsRepo.getActiveSessionId()?.takeIf(String::isNotBlank) ?: activeSessionIdFlow.value
            if (com.forgemind.app.voice.EdgeDictationPolicy.saveAsDraft(owner, selected, c.chatDrafts.get(owner.sessionId).commandMode)) {
                saveDraft()
                if (selected != owner.sessionId) showShortToast(getString(R.string.dictation_saved_original_chat))
                return
            }
            if(c.db.sessionDao().getById(owner.sessionId)?.chatMode=="spark") {
                if(c.settingsRepo.voiceSettings.value.voiceInterruptMode.shouldInterrupt(owner.origin)) c.realtimeVoice.interruptSpark(owner.sessionId)
                c.realtimeVoice.sendSparkText(owner.sessionId,text)
                return
            }
            val onReply: (String) -> Unit = { reply -> c.ttsManager.speakAutoReply(null, reply, c.settingsRepo.voiceSettings.value) }
            if (c.settingsRepo.voiceSettings.value.voiceInterruptMode.shouldInterrupt(owner.origin)) {
                if (!c.agentEngine.sendUserTurnImmediately(owner.sessionId, text, emptyList(), onReplyComplete = onReply)) {
                    saveDraft(); showShortToast(getString(R.string.floating_send_stopped))
                }
            } else c.agentEngine.sendUserTurn(owner.sessionId, text, emptyList(), onReplyComplete = onReply)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { saveDraft(); throw cancelled }
        catch (failure: Exception) {
            saveDraft(); showShortToast(failure.message ?: getString(R.string.floating_msg_not_sent))
        }
    }

    private fun saveUpdatedTrigger(updated: EdgeTriggerConfig) {
        val norm = updated.normalized()
        currentConfig = currentConfig.copy(
            triggers = currentConfig.triggers.map { if (it.id == norm.id) norm else it }
        ).normalized()
        val app = application as? ForgeMindApp ?: return
        app.persistEdgeWorkspaceUpdate { cur ->
            cur.copy(triggers = cur.triggers.map { if (it.id == norm.id) norm else it })
        }
    }

    private fun saveUpdatedConfig(cfg: EdgeWorkspaceConfig) {
        currentConfig = cfg.normalized()
        val app = application as? ForgeMindApp ?: return
        app.persistEdgeWorkspaceUpdate { currentConfig }
    }

    // -------------------------------------------------------------------------
    // Helpers & Foreground Notification
    // -------------------------------------------------------------------------

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun screenMetrics(): Pair<Int, Int> {
        val wm = windowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = runCatching { wm.currentWindowMetrics.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        // Guards against metrics that lag one rotation behind the configuration.
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (landscape == (w >= h)) w to h else h to w
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).roundToInt()

    private fun dpF(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun parseColorSafe(hex: String, fallback: Int): Int =
        runCatching { Color.parseColor(hex) }.getOrDefault(fallback)

    private fun withAlpha(color: Int, alphaFraction: Float): Int {
        val a = (alphaFraction.coerceIn(0f, 1f) * 255).roundToInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun lighten(color: Int, fraction: Float): Int =
        ColorUtils.blendARGB(color, Color.WHITE, fraction.coerceIn(0f, 1f))

    private fun darken(color: Int, fraction: Float): Int =
        ColorUtils.blendARGB(color, Color.BLACK, fraction.coerceIn(0f, 1f))

    private fun contrastIconTint(bgColor: Int): Int =
        ThemeContrast.contentOn(bgColor)

    private fun performHaptic(strong: Boolean = false) {
        if (!currentConfig.hapticFeedback) return
        val vibrated = runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return@runCatching false
            if (!vib.hasVibrator()) return@runCatching false
            val ms = if (strong) 22L else 12L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(ms, if (strong) VibrationEffect.DEFAULT_AMPLITUDE else 100))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(ms)
            }
            true
        }.getOrDefault(false)
        if (!vibrated) {
            val targetView = triggerHolders.values.firstOrNull()?.view ?: tickerView
            val feedback = if (strong) android.view.HapticFeedbackConstants.LONG_PRESS
                else android.view.HapticFeedbackConstants.CLOCK_TICK
            runCatching { targetView?.performHapticFeedback(feedback) }
        }
    }

    private fun showShortToast(msg: String) {
        mainHandler.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
    }

    private fun ensureChannel() {
        com.forgemind.app.notifications.UnifiedStatusNotification.ensureChannel(this)
    }

    private fun updateNotification() {
        val count = activeTriggerCount()
        val localeTag = resources.configuration.locales[0]?.toLanguageTag().orEmpty()
        if (count == lastNotifCount && localeTag == lastNotifLocaleTag) return
        lastNotifCount = count
        lastNotifLocaleTag = localeTag
        registerUnifiedEdgeState()
        com.forgemind.app.notifications.UnifiedStatusNotification.refreshIfActive(this)
    }

    private fun buildNotification(): Notification {
        registerUnifiedEdgeState()
        return com.forgemind.app.notifications.UnifiedStatusNotification.buildNotification(this)
    }

    companion object {
        /** Hold time before a long press lifts an edge button for dragging. */
        private const val LIFT_DELAY_MS = 450L
        private val WINDOW_KEY_DEFAULTS = EdgeTriggerConfig(id = "key")

        const val ACTION_STOP = "com.forgemind.app.edge.STOP"
        const val ACTION_CLOSE_ALL = "com.forgemind.app.edge.CLOSE_ALL"
        const val ACTION_TOGGLE_TRIGGER = "com.forgemind.app.edge.TOGGLE_TRIGGER"
        const val ACTION_OPEN_CHAT = "com.forgemind.app.edge.OPEN_CHAT"
        const val ACTION_TOGGLE_TICKER = "com.forgemind.app.edge.TOGGLE_TICKER"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_TRIGGER_ID = "trigger_id"

        @Volatile
        private var activeInstance: EdgeWorkspaceService? = null

        fun collectVisibleOverlayBounds(): List<com.forgemind.app.accessibility.ProtectedOverlayRect> {
            val inst = activeInstance ?: return emptyList()
            val out = ArrayList<com.forgemind.app.accessibility.ProtectedOverlayRect>(inst.triggerHolders.size + 1)
            val loc = IntArray(2)
            inst.triggerHolders.values.toList().forEach { h ->
                if (h.view.visibility != View.VISIBLE) return@forEach
                val w = h.view.width.takeIf { it > 0 } ?: h.params.width.takeIf { it > 0 } ?: return@forEach
                val ht = h.view.height.takeIf { it > 0 } ?: h.params.height.takeIf { it > 0 } ?: return@forEach
                val left: Int
                val top: Int
                if (h.view.isAttachedToWindow) {
                    h.view.getLocationOnScreen(loc)
                    left = loc[0]
                    top = loc[1]
                } else {
                    left = h.params.x
                    top = h.params.y
                }
                out += com.forgemind.app.accessibility.ProtectedOverlayRect(
                    kind = "edge_button",
                    label = h.config.title.ifBlank { h.config.id },
                    left = left,
                    top = top,
                    right = left + w,
                    bottom = top + ht
                )
            }
            inst.tickerView?.let { tv ->
                if (tv.visibility == View.VISIBLE && tv.isAttachedToWindow && tv.width > 0 && tv.height > 0) {
                    tv.getLocationOnScreen(loc)
                    out += com.forgemind.app.accessibility.ProtectedOverlayRect(
                        kind = "ai_ticker",
                        label = "ticker",
                        left = loc[0],
                        top = loc[1],
                        right = loc[0] + tv.width,
                        bottom = loc[1] + tv.height
                    )
                }
            }
            return out
        }

        fun setTemporarilyHiddenForScreenCapture(hidden: Boolean): Boolean {
            val inst = activeInstance ?: return false
            val targetVis = if (hidden) View.INVISIBLE else View.VISIBLE
            var touched = false
            inst.triggerHolders.values.toList().forEach { h ->
                if (h.view.visibility != targetVis) {
                    h.view.visibility = targetVis
                    touched = true
                }
            }
            inst.tickerView?.let { tv ->
                if (tv.visibility != targetVis) {
                    tv.visibility = targetVis
                    touched = true
                }
            }
            inst.flightOverlayView?.let { fv ->
                if (fv.visibility != targetVis) {
                    fv.visibility = targetVis
                    touched = true
                }
            }
            return touched
        }

        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()

        private val _isTickerOverlayVisible = MutableStateFlow(false)
        val isTickerOverlayVisible = _isTickerOverlayVisible.asStateFlow()

        fun start(context: Context, sessionId: String? = null, openChatImmediately: Boolean = false) {
            val intent = Intent(context, EdgeWorkspaceService::class.java).apply {
                if (!sessionId.isNullOrBlank()) putExtra(EXTRA_SESSION_ID, sessionId)
                if (openChatImmediately) action = ACTION_OPEN_CHAT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        private const val RUNTIME_PREFS = "edge_workspace_runtime"
        private const val KEY_ACTIVE = "service_active"

        /** Whether the user left the edge buttons on; an app update kills the process without asking. */
        private fun rememberActive(context: Context, active: Boolean) {
            context.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ACTIVE, active).apply()
        }

        /** Brings the edge buttons back after an app update if they were on before it. */
        fun restoreAfterUpdate(context: Context) {
            val wasActive = context.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ACTIVE, false)
            if (!wasActive) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) return
            runCatching { start(context) }
        }

        fun stop(context: Context) {
            rememberActive(context, false)
            EdgeWorkspaceBridge.closeAll()
            runCatching { context.stopService(Intent(context, EdgeWorkspaceService::class.java)) }
        }

        fun toggle(context: Context, sessionId: String? = null) {
            if (_isRunning.value) stop(context) else start(context, sessionId, openChatImmediately = true)
        }

        /** Normal use preserves the chosen edge; the full layout editor may select a new edge or FREE. */
        internal fun computeDraggedTriggerUpdate(
            trig: EdgeTriggerConfig,
            posX: Int,
            posY: Int,
            viewW: Int,
            viewH: Int,
            screenW: Int,
            screenH: Int,
            edgeSnapBandPx: Int,
            freeResnapBandPx: Int,
            safeTop: Int = 0,
            safeBottom: Int = 0,
            safeLeft: Int = 0,
            safeRight: Int = 0,
            nonFlushSidePadPx: Int = 0,
            allowReanchor: Boolean = false
        ): EdgeTriggerConfig {
            val topPad = maxOf(safeTop, if (trig.isFlushEdgeShape()) 0 else nonFlushSidePadPx)
            val bottomPad = maxOf(safeBottom, if (trig.isFlushEdgeShape()) 0 else nonFlushSidePadPx)
            val availW = (screenW - safeLeft - safeRight - viewW).coerceAtLeast(1)
            val availH = (screenH - topPad - bottomPad - viewH).coerceAtLeast(1)

            val freeX = ((posX - safeLeft).toFloat() / availW).coerceIn(0f, 1f)
            val freeY = ((posY - topPad).toFloat() / availH).coerceIn(0f, 1f)
            if (!allowReanchor) {
                return if (trig.anchor == EdgeAnchor.FREE) trig.copy(
                    freeXFraction = freeX, freeYFraction = freeY, snapToEdge = false
                ).normalized() else trig.copy(
                    edgeOffsetFraction = EdgeTriggerLayoutMath.computeFractionForDrop(
                        trig.anchor, trig.isFlushEdgeShape(), posX, posY, viewW, viewH, screenW, screenH,
                        EdgeTriggerLayoutMath.SafeInsets(safeLeft, safeTop, safeRight, safeBottom), nonFlushSidePadPx
                    ), snapToEdge = true
                ).normalized()
            }

            val dLeft = posX.coerceAtLeast(0)
            val dRight = (screenW - viewW - posX).coerceAtLeast(0)
            val dTop = (posY - safeTop).coerceAtLeast(0)
            val dBottom = (screenH - safeBottom - viewH - posY).coerceAtLeast(0)
            val minSide = minOf(dLeft, dRight, dTop, dBottom)

            val shouldSnapToEdge = when {
                trig.anchor == EdgeAnchor.FREE -> minSide <= freeResnapBandPx
                !trig.snapToEdge -> minSide <= freeResnapBandPx
                else -> minSide <= edgeSnapBandPx
            }

            if (!shouldSnapToEdge) {
                return trig.copy(
                    anchor = EdgeAnchor.FREE,
                    snapToEdge = false,
                    freeXFraction = freeX,
                    freeYFraction = freeY
                ).normalized()
            }

            val distances = linkedMapOf(EdgeAnchor.LEFT to dLeft, EdgeAnchor.RIGHT to dRight,
                EdgeAnchor.TOP to dTop, EdgeAnchor.BOTTOM to dBottom)
            val newAnchor = if (distances[trig.anchor] == minSide) trig.anchor
                else distances.entries.first { it.value == minSide }.key
            val newOffset = when (newAnchor) {
                EdgeAnchor.LEFT, EdgeAnchor.RIGHT -> ((posY - topPad).toFloat() / availH).coerceIn(0f, 1f)
                EdgeAnchor.TOP, EdgeAnchor.BOTTOM -> ((posX - safeLeft).toFloat() / availW).coerceIn(0f, 1f)
                EdgeAnchor.FREE -> trig.edgeOffsetFraction
            }

            // Swap elongated width/height when transitioning between vertical (LEFT/RIGHT) and horizontal (TOP/BOTTOM) edges.
            val oldIsVertical = trig.anchor == EdgeAnchor.LEFT || trig.anchor == EdgeAnchor.RIGHT
            val oldIsHorizontal = trig.anchor == EdgeAnchor.TOP || trig.anchor == EdgeAnchor.BOTTOM
            val newIsVertical = newAnchor == EdgeAnchor.LEFT || newAnchor == EdgeAnchor.RIGHT
            val newIsHorizontal = newAnchor == EdgeAnchor.TOP || newAnchor == EdgeAnchor.BOTTOM
            val elongated = trig.widthDp != trig.heightDp && trig.shape !in setOf(TriggerShape.DOT, TriggerShape.RING, TriggerShape.ROUNDED_SQUARE, TriggerShape.DIAMOND, TriggerShape.BADGE)
            val shouldSwapDims = elongated && (
                (oldIsVertical && newIsHorizontal && trig.heightDp > trig.widthDp) ||
                    (oldIsHorizontal && newIsVertical && trig.widthDp > trig.heightDp) ||
                    (trig.anchor == EdgeAnchor.FREE && newIsHorizontal && trig.heightDp > trig.widthDp) ||
                    (trig.anchor == EdgeAnchor.FREE && newIsVertical && trig.widthDp > trig.heightDp)
                )

            return trig.copy(
                anchor = newAnchor,
                edgeOffsetFraction = newOffset,
                freeXFraction = freeX,
                freeYFraction = freeY,
                snapToEdge = true,
                widthDp = if (shouldSwapDims) trig.heightDp else trig.widthDp,
                heightDp = if (shouldSwapDims) trig.widthDp else trig.heightDp
            ).normalized()
        }
    }
}
