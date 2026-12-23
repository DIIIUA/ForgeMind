package com.forgemind.app.floating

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
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.MainActivity
import com.forgemind.app.R
import com.forgemind.app.i18n.LocaleHelper
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.ConversationBranching
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.PendingApproval
import com.forgemind.app.data.model.SttProviderType
import com.forgemind.app.voice.SttFallbackPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class FloatingChatService : Service() {
    private var lastWindowWarningMs = -10_000L
    private fun reportWindowFailure(failure: RuntimeException) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastWindowWarningMs < 10_000L) return
        lastWindowWarningMs = now
        android.util.Log.w("ForgeMindFloating", "Window update failed: ${failure.javaClass.simpleName}")
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var messagesJob: Job? = null
    private var storageReady = false
    private var pendingStorageSession: String? = null
    private var windowManager: WindowManager? = null

    private enum class OverlayMode { BUBBLE, CARD, TICKER }

    private var bubbleView: View? = null
    private var cardView: View? = null
    private var tickerView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var cardParams: WindowManager.LayoutParams? = null
    private var tickerParams: WindowManager.LayoutParams? = null

    private var overlayMode: OverlayMode = OverlayMode.BUBBLE
    private var isExpanded: Boolean
        get() = overlayMode == OverlayMode.CARD
        set(value) { overlayMode = if (value) OverlayMode.CARD else OverlayMode.BUBBLE }
    private var activeSessionId: String? = null
        set(value) {
            field = value
            if (overlayMode != OverlayMode.BUBBLE) {
                (application as? ForgeMindApp)?.container?.agentEngine?.setFocusedSession(value, mainSurface = false)
            }
        }
    private var currentModelName: String = "ForgeMind AI"

    private lateinit var messagesContainer: LinearLayout
    private lateinit var messagesScrollView: ScrollView
    private lateinit var statusTextView: TextView
    private lateinit var titleTextView: TextView
    private lateinit var inputEditText: EditText
    private lateinit var actionButton: ImageView // Switches between Send and Stop
    private lateinit var micButton: ImageView
    private lateinit var statusIndicatorDot: View
    private lateinit var cardStatusDot: View
    private lateinit var tickerStatusDot: View
    private lateinit var tickerBadgeView: TextView
    private lateinit var tickerScrollView: HorizontalScrollView
    private lateinit var tickerTextView: TextView
    private lateinit var tickerSubtitleView: TextView
    private lateinit var tickerMicButton: ImageView
    private var isTickerTwoLineMode: Boolean = false
    private var lastTickerFullText: String = ""
    private lateinit var approvalsContainer: LinearLayout
    private lateinit var drawerScrim: View
    private lateinit var drawerLayout: LinearLayout
    private lateinit var sessionsListContainer: LinearLayout
    private var drawerWidthPx: Int = 0
    private var bubbleSnapAnimator: ValueAnimator? = null
    private var dotPulseAnimator: ObjectAnimator? = null
    private var tickerDotPulseAnimator: ObjectAnimator? = null
    private var micPulseAnimator: ObjectAnimator? = null
    private var tickerScrollAnimator: ValueAnimator? = null

    private var isAgentRunning = false
    private var isRecording = false
    private var isTranscribingVoice = false
    private var activeVoiceUsesAndroidSpeech = false
    private var recordingStartedInTicker = false
    private var tickerMicPulseAnimator: ObjectAnimator? = null
    private var isCardInputFocusable = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        _isRunning.value = true
        ensureChannel()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        serviceScope.launch {
            val app = application as ForgeMindApp
            if (!app.container.databaseRecovery.awaitReady()) { stopSelf(); return@launch }
            if (!createViews()) return@launch
            storageReady = true
            observeAgentState()
            pendingStorageSession?.let { activeSessionId = it; startObservingMessages(it) }
            pendingStorageSession = null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val targetSession = intent?.getStringExtra(EXTRA_SESSION_ID)
        if (!targetSession.isNullOrBlank()) {
            if (storageReady) { activeSessionId = targetSession; startObservingMessages(targetSession) }
            else pendingStorageSession = targetSession
        }
        registerUnifiedFloatingState()
        val notifId = com.forgemind.app.notifications.UnifiedStatusNotification.NOTIFICATION_ID
        val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        var lastStartFailure = "UNKNOWN"
        val inForeground = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val primaryType = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            runCatching {
                ServiceCompat.startForeground(this, notifId, buildNotification(), primaryType)
            }.onFailure { lastStartFailure = it.javaClass.simpleName.take(64) }.isSuccess || (hasMic && runCatching {
                ServiceCompat.startForeground(
                    this,
                    notifId,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            }.onFailure { lastStartFailure = it.javaClass.simpleName.take(64) }.isSuccess)
        } else {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else 0
            runCatching {
                ServiceCompat.startForeground(this, notifId, buildNotification(), fgsType)
            }.onFailure { lastStartFailure = it.javaClass.simpleName.take(64) }.isSuccess || (fgsType != 0 && runCatching {
                ServiceCompat.startForeground(this, notifId, buildNotification(), 0)
            }.onFailure { lastStartFailure = it.javaClass.simpleName.take(64) }.isSuccess)
        }
        if (!inForeground) {
            android.util.Log.w("ForgeMindFloating", "FOREGROUND_START_FAILED kind=$lastStartFailure")
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (com.forgemind.app.AppShutdownCoordinator.shouldShutdownOnTaskRemoved(rootIntent)) {
            com.forgemind.app.AppShutdownCoordinator.shutdownAll(applicationContext)
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    private var isServiceDestroyed = false

    override fun onDestroy() {
        restoreVisibleMainChatFocus()
        isServiceDestroyed = true
        val stillActive = com.forgemind.app.notifications.UnifiedStatusNotification.updateFloating(
            context = this,
            active = false
        )
        com.forgemind.app.notifications.UnifiedStatusNotification.detachOrRemoveForeground(this, stillActive)
        super.onDestroy()
        if (activeInstance === this) {
            activeInstance = null
        }
        val app = application as? ForgeMindApp
        if (isRecording && app != null) {
            isRecording = false
            if (activeVoiceUsesAndroidSpeech) {
                activeVoiceUsesAndroidSpeech = false
                runCatching { app.container.sttManager.cancelAndroidSpeech() }
            } else {
                runCatching { app.container.audioRecorder.cancelRecording() }
            }
            runCatching { app.container.ttsManager.onUserMicFinished() }
        }
        _isRunning.value = false
        runCatching { releaseCardInputFocus() }
        bubbleView?.animate()?.cancel()
        cardView?.animate()?.cancel()
        tickerView?.animate()?.cancel()
        bubbleSnapAnimator?.cancel()
        dotPulseAnimator?.cancel()
        tickerDotPulseAnimator?.cancel()
        micPulseAnimator?.cancel()
        tickerMicPulseAnimator?.cancel()
        tickerScrollAnimator?.cancel()
        serviceScope.cancel()
        removeViews()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun liveScreenBounds(): Pair<Int, Int> {
        val wm = windowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val b = runCatching { wm.currentWindowMetrics.bounds }.getOrNull()
            if (b != null && b.width() > 0 && b.height() > 0) return b.width() to b.height()
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    private fun liveSafeTopInset(): Int {
        val wm = windowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val (sw, sh) = liveScreenBounds()
            return runCatching {
                val wi = wm.currentWindowMetrics.windowInsets
                val cutout = wi.getInsets(android.view.WindowInsets.Type.displayCutout())
                val visibleBars = wi.getInsets(
                    android.view.WindowInsets.Type.statusBars() or
                        android.view.WindowInsets.Type.navigationBars()
                )
                com.forgemind.app.edge.EdgeTriggerLayoutMath.resolveOverlaySafeInsets(
                    isLandscape = sw > sh,
                    cutout = com.forgemind.app.edge.EdgeTriggerLayoutMath.SafeInsets(cutout.left, cutout.top, cutout.right, cutout.bottom),
                    visibleSystemBars = com.forgemind.app.edge.EdgeTriggerLayoutMath.SafeInsets(visibleBars.left, visibleBars.top, visibleBars.right, visibleBars.bottom)
                ).top
            }.getOrDefault(0)
        }
        val (sw, sh) = liveScreenBounds()
        return if (sw > sh) 0 else dpToPx(24)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val wm = windowManager ?: return
        val (sw, sh) = liveScreenBounds()
        val safeTop = liveSafeTopInset()
        bubbleParams?.let { bp ->
            val bw = bubbleView?.width?.takeIf { it > 0 } ?: bp.width.coerceAtLeast(dpToPx(56))
            val bh = bubbleView?.height?.takeIf { it > 0 } ?: bp.height.coerceAtLeast(dpToPx(56))
            bp.x = if (bp.x + bw / 2 < sw / 2) dpToPx(14) else (sw - bw - dpToPx(14)).coerceAtLeast(0)
            bp.y = bp.y.coerceIn(safeTop, (sh - bh).coerceAtLeast(safeTop))
            if (overlayMode == OverlayMode.BUBBLE) {
                bubbleView?.let { runCatching { wm.updateViewLayout(it, bp) } }
            }
        }
        cardParams?.let { cp ->
            cp.width = cp.width.coerceIn(dpToPx(280).coerceAtMost(sw), (sw * 0.98f).toInt().coerceAtLeast(dpToPx(240)))
            cp.height = cp.height.coerceIn(dpToPx(260).coerceAtMost(sh), (sh * 0.92f).toInt().coerceAtLeast(dpToPx(220)))
            val maxOx = ((sw - cp.width) / 2).coerceAtLeast(0)
            val maxOy = ((sh - cp.height) / 2).coerceAtLeast(0)
            cp.x = cp.x.coerceIn(-maxOx, maxOx)
            cp.y = cp.y.coerceIn(-maxOy, maxOy)
            if (overlayMode == OverlayMode.CARD) {
                cardView?.let { runCatching { wm.updateViewLayout(it, cp) } }
            }
        }
        tickerParams?.let { tp ->
            tp.width = (sw * 0.94f).toInt().coerceAtMost(dpToPx(480))
            val th = tickerView?.height?.takeIf { it > 0 } ?: dpToPx(44)
            tp.y = tp.y.coerceIn(safeTop, (sh - th).coerceAtLeast(safeTop))
            if (overlayMode == OverlayMode.TICKER) {
                tickerView?.let { runCatching { wm.updateViewLayout(it, tp) } }
            }
        }
    }

    private fun createViews(): Boolean {
        val wm = windowManager ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !android.provider.Settings.canDrawOverlays(this)) {
            stopSelf()
            return false
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val (sw, sh) = liveScreenBounds()
        val safeTop = liveSafeTopInset()

        // 1. Bubble Layout Params
        val bSize = dpToPx(56)
        bubbleParams = WindowManager.LayoutParams(
            bSize,
            bSize,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = dpToPx(160).coerceIn(safeTop, (sh - bSize).coerceAtLeast(safeTop))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                isFitInsetsIgnoringVisibility = false
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        // 2. Card Layout Params (with persisted user size preference)
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val defaultW = (sw * 0.92f).toInt().coerceAtMost(dpToPx(440))
        val defaultH = (sh * 0.65f).toInt().coerceAtMost(dpToPx(650))
        val cardWidth = prefs.getInt(KEY_CARD_WIDTH, defaultW).coerceIn(dpToPx(280).coerceAtMost(sw), (sw * 0.98f).toInt())
        val cardHeight = prefs.getInt(KEY_CARD_HEIGHT, defaultH).coerceIn(dpToPx(260).coerceAtMost(sh), (sh * 0.92f).toInt())

        cardParams = WindowManager.LayoutParams(
            cardWidth,
            cardHeight,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        // 3. Ticker Bar Layout Params (non-focusable HUD strip so underlying apps keep keyboard focus)
        val tickerWidth = (sw * 0.94f).toInt().coerceAtMost(dpToPx(480))
        val tickerSavedY = prefs.getInt(KEY_TICKER_Y, safeTop)
            .coerceIn(safeTop, (sh - dpToPx(48)).coerceAtLeast(safeTop))
        tickerParams = WindowManager.LayoutParams(
            tickerWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = tickerSavedY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                isFitInsetsIgnoringVisibility = false
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        buildBubbleView()
        buildCardView()
        buildTickerView()

        bubbleView?.let {
            try {
                wm.addView(it, bubbleParams)
            } catch (failure: RuntimeException) { reportWindowFailure(failure) }
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBubbleView() {
        val frame = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#1E2A44"), Color.parseColor("#15181E"))
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dpToPx(2), Color.parseColor("#7AA7FF"))
            }
            elevation = dpToPx(10).toFloat()
        }

        val emblemView = ImageView(this).apply {
            setImageResource(R.drawable.ic_stat_forgemind)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#7AA7FF"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dpToPx(13), dpToPx(13), dpToPx(13), dpToPx(13))
        }
        frame.addView(emblemView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        statusIndicatorDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#43D18C"))
                setStroke(dpToPx(2), Color.parseColor("#15181E"))
            }
        }
        val dotSize = dpToPx(13)
        val dotParams = FrameLayout.LayoutParams(dotSize, dotSize).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = dpToPx(2)
            rightMargin = dpToPx(2)
        }
        frame.addView(statusIndicatorDot, dotParams)

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        frame.setOnTouchListener { _, event ->
            val bp = bubbleParams ?: return@setOnTouchListener false
            val wm = windowManager ?: return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    bubbleSnapAnimator?.cancel()
                    initialX = bp.x
                    initialY = bp.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    frame.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90L).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (Math.abs(dx) > 12 || Math.abs(dy) > 12) {
                        isDragging = true
                    }
                    val (sw, sh) = liveScreenBounds()
                    val safeTop = liveSafeTopInset()
                    bp.x = (initialX + dx).coerceIn(0, (sw - frame.width).coerceAtLeast(0))
                    bp.y = (initialY + dy).coerceIn(
                        safeTop,
                        (sh - frame.height).coerceAtLeast(safeTop)
                    )
                    try {
                        wm.updateViewLayout(frame, bp)
                    } catch (failure: RuntimeException) { reportWindowFailure(failure) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    frame.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(140L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                    if (!isDragging && event.action == MotionEvent.ACTION_UP) {
                        expandToCard()
                    } else {
                        val screenWidth = resources.displayMetrics.widthPixels
                        val targetX = if (bp.x + frame.width / 2 < screenWidth / 2) {
                            dpToPx(14)
                        } else {
                            screenWidth - frame.width - dpToPx(14)
                        }
                        bubbleSnapAnimator?.cancel()
                        bubbleSnapAnimator = ValueAnimator.ofInt(bp.x, targetX).apply {
                            duration = 200L
                            interpolator = DecelerateInterpolator()
                            addUpdateListener { anim ->
                                bp.x = anim.animatedValue as Int
                                try {
                                    wm.updateViewLayout(frame, bp)
                                } catch (failure: RuntimeException) { reportWindowFailure(failure) }
                            }
                            start()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = frame
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCardView() {
        val rootFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(16).toFloat()
                setColor(Color.parseColor("#15181E"))
                setStroke(dpToPx(1), Color.parseColor("#242933"))
            }
            elevation = dpToPx(14).toFloat()
            clipToOutline = true
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && isCardInputFocusable) {
                    releaseCardInputFocus()
                }
                false
            }
        }

        // Layer 1: Main Content Container (Header + Messages + Approvals + Footer)
        val contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Header: [Menu] + Title/Status + [Minimize] + [Fullscreen] + [Close]
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#1C2028"), Color.parseColor("#181B22"))
            )
            setPadding(dpToPx(8), dpToPx(8), dpToPx(8), dpToPx(8))
            gravity = Gravity.CENTER_VERTICAL
        }

        // Drawer Menu Button
        val btnMenu = createHeaderIconButton(
            iconRes = R.drawable.ic_fm_menu,
            tintColor = Color.parseColor("#A3AAB8"),
            bgColor = Color.parseColor("#242933")
        ) { toggleDrawer() }
        header.addView(btnMenu)

        val headerTextLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dpToPx(10)
                rightMargin = dpToPx(6)
            }
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cardStatusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#43D18C"))
            }
        }
        titleRow.addView(cardStatusDot, LinearLayout.LayoutParams(dpToPx(7), dpToPx(7)).apply {
            rightMargin = dpToPx(6)
        })

        titleTextView = TextView(this).apply {
            text = "ForgeMind"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#ECEEF2"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        titleRow.addView(titleTextView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        statusTextView = TextView(this).apply {
            text = getString(R.string.floating_ready)
            textSize = 10.5f
            setTextColor(Color.parseColor("#A3AAB8"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        headerTextLayout.addView(titleRow)
        headerTextLayout.addView(statusTextView)
        header.addView(headerTextLayout)

        // Action buttons: Ticker strip (left of minimize), Minimize to bubble, Fullscreen app, Close overlay
        val btnTicker = createHeaderIconButton(
            iconRes = R.drawable.ic_fm_ticker,
            tintColor = Color.parseColor("#7AA7FF"),
            bgColor = Color.parseColor("#1C2028")
        ) { switchToTicker() }
        val btnMinimize = createHeaderIconButton(
            iconRes = R.drawable.ic_fm_hide_to_desktop,
            tintColor = Color.parseColor("#A3AAB8"),
            bgColor = Color.parseColor("#242933")
        ) { collapseToBubble() }
        val btnFullscreen = createHeaderIconButton(
            iconRes = R.drawable.ic_fm_open_external,
            tintColor = Color.parseColor("#7AA7FF"),
            bgColor = Color.parseColor("#1E2A44")
        ) { openFullApp() }
        val btnClose = createHeaderIconButton(
            iconRes = R.drawable.ic_fm_close,
            tintColor = Color.parseColor("#FFB3B3"),
            bgColor = Color.parseColor("#331D24")
        ) { stopSelf() }

        header.addView(btnTicker)
        header.addView(btnMinimize)
        header.addView(btnFullscreen)
        header.addView(btnClose)

        // Header drag listener
        var hInitialX = 0
        var hInitialY = 0
        var hTouchX = 0f
        var hTouchY = 0f
        header.setOnTouchListener { _, event ->
            val cp = cardParams ?: return@setOnTouchListener false
            val wm = windowManager ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    hInitialX = cp.x
                    hInitialY = cp.y
                    hTouchX = event.rawX
                    hTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - hTouchX).toInt()
                    val dy = (event.rawY - hTouchY).toInt()
                    val (sw, sh) = liveScreenBounds()
                    val maxOffsetX = ((sw - cp.width) / 2).coerceAtLeast(0)
                    val maxOffsetY = ((sh - cp.height) / 2).coerceAtLeast(0)
                    cp.x = (hInitialX + dx).coerceIn(-maxOffsetX, maxOffsetX)
                    cp.y = (hInitialY + dy).coerceIn(-maxOffsetY, maxOffsetY)
                    try {
                        wm.updateViewLayout(rootFrame, cp)
                    } catch (failure: RuntimeException) { reportWindowFailure(failure) }
                    true
                }
                else -> false
            }
        }
        contentLayout.addView(header)
        val headerDivider = View(this).apply {
            setBackgroundColor(Color.parseColor("#242933"))
        }
        contentLayout.addView(headerDivider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpToPx(1)))

        // Messages list
        messagesScrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isFillViewport = true
        }
        messagesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(10), dpToPx(8), dpToPx(10), dpToPx(8))
        }
        messagesScrollView.addView(messagesContainer)
        contentLayout.addView(messagesScrollView)

        // Approvals Banner Container
        approvalsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#261D12"))
                setStroke(dpToPx(1), Color.parseColor("#F2B33D"))
                cornerRadius = dpToPx(10).toFloat()
            }
            setPadding(dpToPx(10), dpToPx(8), dpToPx(10), dpToPx(8))
            visibility = View.GONE
        }
        val appLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dpToPx(8), 0, dpToPx(8), dpToPx(4))
        }
        contentLayout.addView(approvalsContainer, appLp)

        val footerDivider = View(this).apply {
            setBackgroundColor(Color.parseColor("#242933"))
        }
        contentLayout.addView(footerDivider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpToPx(1)))

        // Footer input bar (extra left padding keeps bottom-left resize grip clear of input)
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#15181E"))
            }
            setPadding(dpToPx(26), dpToPx(8), dpToPx(10), dpToPx(10))
            gravity = Gravity.CENTER_VERTICAL
        }

        inputEditText = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dpToPx(8)
            }
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(20).toFloat()
                setColor(Color.parseColor("#1C2028"))
                setStroke(dpToPx(1), Color.parseColor("#2A2F39"))
            }
            setPadding(dpToPx(14), dpToPx(9), dpToPx(14), dpToPx(9))
            hint = getString(R.string.floating_input_hint)
            setHintTextColor(Color.parseColor("#858D9C"))
            setTextColor(Color.parseColor("#ECEEF2"))
            textSize = 13f
            maxLines = 4
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && !isCardInputFocusable) {
                    acquireCardInputFocus()
                }
                false
            }
        }
        footer.addView(inputEditText)

        // Microphone Button (42x42dp circular vector button)
        val btnSize = dpToPx(42)
        val btnIconPad = dpToPx(10)
        micButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_fm_mic)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#A3AAB8"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(btnIconPad, btnIconPad, btnIconPad, btnIconPad)
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply {
                rightMargin = dpToPx(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1C2028"))
                setStroke(dpToPx(1), Color.parseColor("#2A2F39"))
            }
            attachPressFeedback(this)
            setOnClickListener { toggleVoiceRecording() }
        }
        footer.addView(micButton)

        // Action Button: Send or Stop (42x42dp circular vector button)
        actionButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_fm_send)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(btnIconPad, btnIconPad, btnIconPad, btnIconPad)
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#7AA7FF"))
            }
            attachPressFeedback(this)
            setOnClickListener {
                if (isAgentRunning) {
                    stopAgentRun()
                } else {
                    sendCurrentMessage()
                }
            }
        }
        footer.addView(actionButton)
        contentLayout.addView(footer)
        rootFrame.addView(contentLayout)

        // Layer 2: Corner Resize Handle (bottom-left vector grip away from Send button)
        val resizeGripSize = dpToPx(34)
        val resizeGrip = ImageView(this).apply {
            setImageResource(R.drawable.ic_fg_resize_grip_left)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#858D9C"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dpToPx(4), dpToPx(12), dpToPx(12), dpToPx(4))
        }
        val resizeParams = FrameLayout.LayoutParams(resizeGripSize, resizeGripSize).apply {
            gravity = Gravity.BOTTOM or Gravity.START
        }

        var startW = 0
        var startH = 0
        var startX = 0
        var startY = 0
        var startTouchX = 0f
        var startTouchY = 0f
        val dm = resources.displayMetrics
        val minW = dpToPx(280)
        val maxW = (dm.widthPixels * 0.98f).toInt()
        val minH = dpToPx(320)
        val maxH = (dm.heightPixels * 0.92f).toInt()

        resizeGrip.setOnTouchListener { _, event ->
            val cp = cardParams ?: return@setOnTouchListener false
            val wm = windowManager ?: return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startW = cp.width
                    startH = cp.height
                    startX = cp.x
                    startY = cp.y
                    startTouchX = event.rawX
                    startTouchY = event.rawY
                    resizeGrip.imageTintList = ColorStateList.valueOf(Color.parseColor("#7AA7FF"))
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startTouchX).toInt()
                    val dy = (event.rawY - startTouchY).toInt()
                    val next = calculateBottomLeftResize(
                        startW = startW,
                        startH = startH,
                        startCenterX = startX,
                        startCenterY = startY,
                        dx = dx,
                        dy = dy,
                        minW = minW,
                        maxW = maxW,
                        minH = minH,
                        maxH = maxH
                    )
                    cp.width = next.width
                    cp.height = next.height
                    cp.x = next.centerX
                    cp.y = next.centerY
                    try {
                        wm.updateViewLayout(rootFrame, cp)
                    } catch (failure: RuntimeException) { reportWindowFailure(failure) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    resizeGrip.imageTintList = ColorStateList.valueOf(Color.parseColor("#858D9C"))
                    // Persist user preferred dimensions
                    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putInt(KEY_CARD_WIDTH, cp.width)
                        .putInt(KEY_CARD_HEIGHT, cp.height)
                        .apply()
                    true
                }
                else -> false
            }
        }
        rootFrame.addView(resizeGrip, resizeParams)

        // Layer 3: Sliding Sessions Drawer (Left sidebar)
        buildSessionsDrawer(rootFrame)

        cardView = rootFrame
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildTickerView() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#EE15181E"), Color.parseColor("#EE181B22"))
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(15).toFloat()
                setStroke(dpToPx(1), Color.parseColor("#7AA7FF"))
            }
            setPadding(dpToPx(10), dpToPx(7), dpToPx(7), dpToPx(7))
            elevation = dpToPx(14).toFloat()
        }

        // Left status dot + optional tool/status pill
        tickerStatusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#43D18C"))
            }
        }
        bar.addView(tickerStatusDot, LinearLayout.LayoutParams(dpToPx(8), dpToPx(8)).apply {
            rightMargin = dpToPx(7)
        })

        tickerBadgeView = TextView(this).apply {
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#7AA7FF"))
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(6).toFloat()
                setColor(Color.parseColor("#1E2A44"))
                setStroke(dpToPx(1), Color.parseColor("#1E2A44"))
            }
            setPadding(dpToPx(6), dpToPx(2), dpToPx(6), dpToPx(2))
            maxLines = 1
            visibility = View.GONE
        }
        bar.addView(tickerBadgeView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            rightMargin = dpToPx(7)
        })

        // Center area: toggles between 1-line running ticker (HorizontalScrollView) & 2-line subtitle
        val centerHolder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dpToPx(6)
            }
        }

        tickerScrollView = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
        }
        tickerTextView = TextView(this).apply {
            text = getString(R.string.floating_ticker_empty)
            textSize = 12.5f
            setTextColor(Color.parseColor("#ECEEF2"))
            setSingleLine(true)
            setPadding(dpToPx(2), dpToPx(2), dpToPx(24), dpToPx(2))
        }
        tickerScrollView.addView(tickerTextView)

        tickerSubtitleView = TextView(this).apply {
            text = getString(R.string.floating_ticker_empty)
            textSize = 12f
            setTextColor(Color.parseColor("#ECEEF2"))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.START
            visibility = View.GONE
        }

        centerHolder.addView(tickerScrollView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        centerHolder.addView(tickerSubtitleView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        bar.addView(centerHolder)

        // Vertical drag + tap-to-toggle (1-line running ticker <-> 2-line subtitle)
        var startY = 0
        var touchDownX = 0f
        var touchDownY = 0f
        var draggedVertically = false
        val dragListener = View.OnTouchListener { _, event ->
            val tp = tickerParams ?: return@OnTouchListener false
            val wm = windowManager ?: return@OnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tickerScrollAnimator?.cancel()
                    startY = tp.y
                    touchDownX = event.rawX
                    touchDownY = event.rawY
                    draggedVertically = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = kotlin.math.abs(event.rawX - touchDownX)
                    val dy = event.rawY - touchDownY
                    if (kotlin.math.abs(dy) > dpToPx(10) && kotlin.math.abs(dy) > dx) {
                        draggedVertically = true
                        val (_, sh) = liveScreenBounds()
                        val safeTop = liveSafeTopInset()
                        val barH = bar.height.takeIf { it > 0 } ?: dpToPx(44)
                        tp.y = (startY + dy.toInt()).coerceIn(
                            safeTop,
                            (sh - barH).coerceAtLeast(safeTop)
                        )
                        runCatching { wm.updateViewLayout(bar, tp) }
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (draggedVertically) {
                        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .putInt(KEY_TICKER_Y, tp.y)
                            .apply()
                        true
                    } else if (event.actionMasked == MotionEvent.ACTION_UP &&
                        kotlin.math.abs(event.rawX - touchDownX) < dpToPx(8) &&
                        kotlin.math.abs(event.rawY - touchDownY) < dpToPx(8)
                    ) {
                        toggleTickerLineMode()
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
        bar.setOnTouchListener(dragListener)
        tickerScrollView.setOnTouchListener(dragListener)
        tickerSubtitleView.setOnTouchListener(dragListener)

        // Quick right buttons: [Mic] [Expand to Card] [Minimize to Bubble]
        val miniBtnSize = dpToPx(30)
        val miniPad = dpToPx(6)
        tickerMicButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_fm_mic)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#A3AAB8"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(miniPad, miniPad, miniPad, miniPad)
            layoutParams = LinearLayout.LayoutParams(miniBtnSize, miniBtnSize).apply {
                rightMargin = dpToPx(4)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1C2028"))
                setStroke(dpToPx(1), Color.parseColor("#2A2F39"))
            }
            attachPressFeedback(this)
            setOnClickListener { toggleVoiceRecording() }
        }
        val btnBackCard = ImageView(this).apply {
            setImageResource(R.drawable.ic_fm_expand)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#7AA7FF"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(miniPad, miniPad, miniPad, miniPad)
            layoutParams = LinearLayout.LayoutParams(miniBtnSize, miniBtnSize).apply {
                rightMargin = dpToPx(4)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(8).toFloat()
                setColor(Color.parseColor("#1C2028"))
                setStroke(dpToPx(1), Color.parseColor("#1E2A44"))
            }
            attachPressFeedback(this)
            setOnClickListener { expandFromTickerToCard() }
        }
        val btnMinBubble = ImageView(this).apply {
            setImageResource(R.drawable.ic_fm_hide_to_desktop)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#A3AAB8"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(miniPad, miniPad, miniPad, miniPad)
            layoutParams = LinearLayout.LayoutParams(miniBtnSize, miniBtnSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(8).toFloat()
                setColor(Color.parseColor("#242933"))
                setStroke(dpToPx(1), Color.parseColor("#3A404C"))
            }
            attachPressFeedback(this)
            setOnClickListener { collapseTickerToBubble() }
        }

        bar.addView(tickerMicButton)
        bar.addView(btnBackCard)
        bar.addView(btnMinBubble)

        tickerView = bar
    }

    private fun toggleTickerLineMode() {
        isTickerTwoLineMode = !isTickerTwoLineMode
        tickerScrollAnimator?.cancel()
        if (isTickerTwoLineMode) {
            tickerScrollView.visibility = View.GONE
            tickerSubtitleView.visibility = View.VISIBLE
        } else {
            tickerSubtitleView.visibility = View.GONE
            tickerScrollView.visibility = View.VISIBLE
            scheduleTickerScroll(streaming = isAgentRunning)
        }
    }

    private fun updateTickerText(rawText: String, streaming: Boolean) {
        val clean = rawText
            .replace(Regex("```[a-zA-Z0-9_-]*"), " ")
            .replace("```", " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\|[\\s:-]+(\\|[\\s:-]+)*\\|?"), " ")
            .replace(Regex("\\s*\\|\\s*"), " · ")
            .replace(Regex("(?:·\\s*){2,}"), "· ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '·')
        val display = clean.ifBlank { getString(R.string.floating_ticker_empty) }
        lastTickerFullText = display
        if (!this::tickerTextView.isInitialized) return
        tickerTextView.text = display
        tickerSubtitleView.text = display
        if (overlayMode == OverlayMode.TICKER && !isTickerTwoLineMode) {
            scheduleTickerScroll(streaming = streaming)
        }
    }

    private fun scheduleTickerScroll(streaming: Boolean) {
        if (!this::tickerScrollView.isInitialized) return
        tickerScrollView.post {
            val contentW = tickerTextView.width
            val viewportW = tickerScrollView.width
            val maxScroll = (contentW - viewportW).coerceAtLeast(0)
            if (maxScroll <= 0) {
                tickerScrollAnimator?.cancel()
                tickerScrollView.scrollTo(0, 0)
                return@post
            }
            // Comfortable human reading speed (~34 dp/sec on any screen density, no artificial 28s speed-up cap)
            val comfortPxPerSec = dpToPx(34).coerceAtLeast(1)
            if (streaming) {
                val curX = tickerScrollView.scrollX.coerceIn(0, maxScroll)
                val delta = maxScroll - curX
                if (delta <= dpToPx(4)) return@post
                tickerScrollAnimator?.cancel()
                val streamPxPerSec = dpToPx(38).coerceAtLeast(1)
                val segDurationMs = ((delta.toDouble() / streamPxPerSec) * 1000.0).toLong().coerceAtLeast(350L)
                tickerScrollAnimator = ValueAnimator.ofInt(curX, maxScroll).apply {
                    duration = segDurationMs
                    interpolator = android.view.animation.LinearInterpolator()
                    addUpdateListener { anim ->
                        tickerScrollView.scrollTo(anim.animatedValue as Int, 0)
                    }
                    start()
                }
            } else {
                tickerScrollAnimator?.cancel()
                tickerScrollView.scrollTo(0, 0)
                val durationMs = ((maxScroll.toDouble() / comfortPxPerSec) * 1000.0).toLong().coerceAtLeast(3800L)
                tickerScrollAnimator = ValueAnimator.ofInt(0, maxScroll).apply {
                    startDelay = 1100L
                    duration = durationMs
                    interpolator = android.view.animation.LinearInterpolator()
                    addUpdateListener { anim ->
                        tickerScrollView.scrollTo(anim.animatedValue as Int, 0)
                    }
                    start()
                }
            }
        }
    }

    private fun buildSessionsDrawer(rootFrame: FrameLayout) {
        val dm = resources.displayMetrics
        drawerWidthPx = (dm.widthPixels * 0.72f).toInt().coerceAtMost(dpToPx(300))

        drawerScrim = View(this).apply {
            setBackgroundColor(Color.parseColor("#88050609"))
            alpha = 0f
            visibility = View.GONE
            setOnClickListener { hideDrawer() }
        }
        rootFrame.addView(drawerScrim, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        drawerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0D0F13"))
                setStroke(dpToPx(1), Color.parseColor("#242933"))
            }
            elevation = dpToPx(20).toFloat()
            translationX = -drawerWidthPx.toFloat()
            visibility = View.GONE
        }
        val drawerParams = FrameLayout.LayoutParams(drawerWidthPx, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.START or Gravity.TOP
        }

        // Drawer Header: Chats title + close drawer button
        val dHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(14), dpToPx(10), dpToPx(8), dpToPx(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#181B22"))
            }
        }
        val dTitle = TextView(this).apply {
            text = getString(R.string.floating_chats)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#ECEEF2"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnCloseDrawer = createHeaderIconButton(
            iconRes = R.drawable.ic_fm_close,
            tintColor = Color.parseColor("#A3AAB8"),
            bgColor = Color.parseColor("#242933")
        ) { hideDrawer() }
        dHeader.addView(dTitle)
        dHeader.addView(btnCloseDrawer)
        drawerLayout.addView(dHeader)

        // Inside Drawer: New chat button with vector icon
        val btnNewChat = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#2B66DE"), Color.parseColor("#2B66DE"))
            ).apply {
                cornerRadius = dpToPx(10).toFloat()
            }
            setPadding(dpToPx(12), dpToPx(9), dpToPx(12), dpToPx(9))
            attachPressFeedback(this)
            setOnClickListener { createNewChatFromDrawer() }
        }
        val newChatIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_fm_add)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dpToPx(16), dpToPx(16)).apply {
                rightMargin = dpToPx(6)
            }
        }
        val newChatLabel = TextView(this).apply {
            text = getString(R.string.floating_new_chat)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        btnNewChat.addView(newChatIcon)
        btnNewChat.addView(newChatLabel)

        val btnLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dpToPx(10), dpToPx(10), dpToPx(10), dpToPx(8))
        }
        drawerLayout.addView(btnNewChat, btnLp)

        // Sessions list inside drawer
        val sv = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isFillViewport = true
        }
        sessionsListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(8), dpToPx(4), dpToPx(8), dpToPx(10))
        }
        sv.addView(sessionsListContainer)
        drawerLayout.addView(sv)

        rootFrame.addView(drawerLayout, drawerParams)
    }

    private fun toggleDrawer() {
        if (drawerLayout.visibility == View.VISIBLE && drawerLayout.translationX > -drawerWidthPx * 0.5f) {
            hideDrawer()
        } else {
            showDrawer()
        }
    }

    private fun showDrawer() {
        refreshSessionsList()
        drawerScrim.visibility = View.VISIBLE
        drawerScrim.animate().cancel()
        drawerScrim.animate().alpha(1f).setDuration(200L).start()

        drawerLayout.visibility = View.VISIBLE
        drawerLayout.animate().cancel()
        if (drawerLayout.translationX < -drawerWidthPx) {
            drawerLayout.translationX = -drawerWidthPx.toFloat()
        }
        drawerLayout.animate()
            .translationX(0f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()
    }

    private fun hideDrawer() {
        if (drawerLayout.visibility != View.VISIBLE) return
        drawerScrim.animate().cancel()
        drawerScrim.animate()
            .alpha(0f)
            .setDuration(170L)
            .withEndAction { drawerScrim.visibility = View.GONE }
            .start()

        drawerLayout.animate().cancel()
        drawerLayout.animate()
            .translationX(-drawerWidthPx.toFloat())
            .setDuration(190L)
            .setInterpolator(DecelerateInterpolator(1.3f))
            .withEndAction { drawerLayout.visibility = View.GONE }
            .start()
    }

    private fun refreshSessionsList() {
        val app = application as? ForgeMindApp ?: return
        serviceScope.launch(Dispatchers.IO) {
            val sessions = app.container.db.sessionDao().getAll()
            withContext(Dispatchers.Main) {
                sessionsListContainer.removeAllViews()
                for (s in sessions) {
                    val isSelected = s.id == activeSessionId
                    val item = LinearLayout(this@FloatingChatService).apply {
                        orientation = LinearLayout.VERTICAL
                        background = GradientDrawable().apply {
                            cornerRadius = dpToPx(10).toFloat()
                            setColor(if (isSelected) Color.parseColor("#1E2A44") else Color.parseColor("#15181E"))
                            if (isSelected) {
                                setStroke(dpToPx(1), Color.parseColor("#7AA7FF"))
                            } else {
                                setStroke(dpToPx(1), Color.parseColor("#1C2028"))
                            }
                        }
                        setPadding(dpToPx(11), dpToPx(9), dpToPx(11), dpToPx(9))
                        attachPressFeedback(this)
                        setOnClickListener {
                            activeSessionId = s.id
                            titleTextView.text = s.title
                            currentModelName = s.modelId
                            startObservingMessages(s.id)
                            hideDrawer()
                        }
                    }

                    val titleV = TextView(this@FloatingChatService).apply {
                        text = s.title.ifBlank { getString(R.string.floating_untitled) }
                        textSize = 12.5f
                        typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        setTextColor(if (isSelected) Color.parseColor("#7AA7FF") else Color.parseColor("#A3AAB8"))
                        maxLines = 1
                    }
                    val modelV = TextView(this@FloatingChatService).apply {
                        text = s.modelId.substringAfterLast('/')
                        textSize = 10f
                        setTextColor(Color.parseColor("#858D9C"))
                        maxLines = 1
                    }
                    item.addView(titleV)
                    item.addView(modelV)

                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = dpToPx(4)
                    }
                    sessionsListContainer.addView(item, lp)
                }
            }
        }
    }

    private fun createNewChatFromDrawer() {
        val app = application as? ForgeMindApp ?: return
        val container = app.container

        serviceScope.launch(Dispatchers.IO) {
            val newSession = ChatSessionEntity(
                id = UUID.randomUUID().toString(),
                title = getString(R.string.floating_new_chat),
                modelId = currentModelName
            )
            container.db.sessionDao().upsert(newSession)
            activeSessionId = newSession.id
            withContext(Dispatchers.Main) {
                titleTextView.text = newSession.title
                statusTextView.text = getString(R.string.floating_ready)
                startObservingMessages(newSession.id)
                hideDrawer()
            }
        }
    }

    private fun updateActionButton(running: Boolean) {
        isAgentRunning = running
        if (running) {
            actionButton.setImageResource(R.drawable.ic_fm_stop)
            actionButton.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FF6B6B"))
            }
        } else {
            actionButton.setImageResource(R.drawable.ic_fm_send)
            actionButton.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#7AA7FF"))
            }
        }
        actionButton.imageTintList = ColorStateList.valueOf(Color.WHITE)
    }

    private fun stopAgentRun() {
        val app = application as? ForgeMindApp ?: return
        app.container.ttsManager.stop()
        app.container.agentEngine.cancelRun()
        statusTextView.text = getString(R.string.floating_stopped)
        updateActionButton(false)
    }

    private fun acquireCardInputFocus() {
        val cp = cardParams ?: return
        val card = cardView ?: return
        val wm = windowManager ?: return
        if (!isCardInputFocusable) {
            isCardInputFocusable = true
            cp.flags = cp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            cp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
            if (overlayMode == OverlayMode.CARD) {
                runCatching { wm.updateViewLayout(card, cp) }
            }
        }
        if (this::inputEditText.isInitialized) {
            inputEditText.post {
                inputEditText.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(inputEditText, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun releaseCardInputFocus(): Boolean {
        val cp = cardParams ?: return false
        val card = cardView ?: return false
        val wm = windowManager ?: return false
        val wasFocusable = isCardInputFocusable ||
            (cp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
        if (this::inputEditText.isInitialized) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            runCatching { imm?.hideSoftInputFromWindow(inputEditText.windowToken, 0) }
            inputEditText.clearFocus()
        }
        isCardInputFocusable = false
        cp.flags = cp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        cp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
        if (overlayMode == OverlayMode.CARD && wasFocusable) {
            runCatching { wm.updateViewLayout(card, cp) }
        }
        return wasFocusable
    }

    private fun expandToCard() {
        val wm = windowManager ?: return
        val bubble = bubbleView ?: return
        val card = cardView ?: return
        if (overlayMode == OverlayMode.CARD) return
        val prevMode = overlayMode
        overlayMode = OverlayMode.CARD
        (application as? ForgeMindApp)?.container?.agentEngine?.setFocusedSession(activeSessionId, mainSurface = false)
        isCardInputFocusable = false
        cardParams?.let { cp ->
            cp.flags = cp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        tickerScrollAnimator?.cancel()

        if (prevMode == OverlayMode.BUBBLE) {
            runCatching { wm.removeView(bubble) }
        } else if (prevMode == OverlayMode.TICKER) {
            tickerView?.let { runCatching { wm.removeView(it) } }
        }

        card.animate().cancel()
        card.alpha = 0f
        card.scaleX = 0.90f
        card.scaleY = 0.90f

        try {
            wm.addView(card, cardParams)
        } catch (failure: RuntimeException) { reportWindowFailure(failure) }

        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(210L)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .start()

        messagesScrollView.post {
            messagesScrollView.fullScroll(ScrollView.FOCUS_DOWN)
        }
    }

    private fun switchToTicker() {
        val wm = windowManager ?: return
        val card = cardView ?: return
        val ticker = tickerView ?: return
        if (overlayMode == OverlayMode.TICKER) return
        val prevMode = overlayMode
        overlayMode = OverlayMode.TICKER
        (application as? ForgeMindApp)?.container?.agentEngine?.setFocusedSession(activeSessionId, mainSurface = false)
        drawerScrim.visibility = View.GONE
        drawerLayout.visibility = View.GONE
        drawerLayout.translationX = -drawerWidthPx.toFloat()

        if (prevMode == OverlayMode.CARD) {
            releaseCardInputFocus()
            card.animate().cancel()
            runCatching { wm.removeView(card) }
            card.alpha = 1f
            card.scaleX = 1f
            card.scaleY = 1f
        } else if (prevMode == OverlayMode.BUBBLE) {
            bubbleView?.let { runCatching { wm.removeView(it) } }
        }

        ticker.animate().cancel()
        ticker.alpha = 0f
        ticker.translationY = -dpToPx(12).toFloat()
        runCatching { wm.addView(ticker, tickerParams) }
        ticker.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(190L)
            .setInterpolator(DecelerateInterpolator(1.4f))
            .start()

        if (!isTickerTwoLineMode) {
            scheduleTickerScroll(streaming = isAgentRunning)
        }
    }

    private fun expandFromTickerToCard() {
        expandToCard()
    }

    private fun restoreVisibleMainChatFocus() {
        if (com.forgemind.app.edge.EdgeWorkspaceBridge.isClassicForeground ||
            com.forgemind.app.edge.EdgeWorkspaceBridge.isStageVisible.value) {
            (application as? ForgeMindApp)?.container?.agentEngine?.restoreMainSurfaceFocus()
        }
    }

    private fun collapseTickerToBubble() {
        val wm = windowManager ?: return
        val ticker = tickerView ?: return
        val bubble = bubbleView ?: return
        if (overlayMode != OverlayMode.TICKER) return
        overlayMode = OverlayMode.BUBBLE
        restoreVisibleMainChatFocus()
        tickerScrollAnimator?.cancel()

        ticker.animate().cancel()
        ticker.animate()
            .alpha(0f)
            .translationY(-dpToPx(10).toFloat())
            .setDuration(140L)
            .withEndAction {
                runCatching { wm.removeView(ticker) }
                ticker.alpha = 1f
                ticker.translationY = 0f
                if (isServiceDestroyed || overlayMode != OverlayMode.BUBBLE) return@withEndAction
                bubble.alpha = 0f
                bubble.scaleX = 0.78f
                bubble.scaleY = 0.78f
                runCatching { wm.addView(bubble, bubbleParams) }
                bubble.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(200L)
                    .setInterpolator(OvershootInterpolator(1.2f))
                    .start()
            }
            .start()
    }

    private fun collapseToBubble() {
        val wm = windowManager ?: return
        val bubble = bubbleView ?: return
        val card = cardView ?: return
        if (overlayMode == OverlayMode.TICKER) {
            collapseTickerToBubble()
            return
        }
        if (overlayMode != OverlayMode.CARD) return
        releaseCardInputFocus()
        overlayMode = OverlayMode.BUBBLE
        restoreVisibleMainChatFocus()
        drawerScrim.visibility = View.GONE
        drawerLayout.visibility = View.GONE
        drawerLayout.translationX = -drawerWidthPx.toFloat()

        card.animate().cancel()
        card.animate()
            .alpha(0f)
            .scaleX(0.90f)
            .scaleY(0.90f)
            .setDuration(150L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                runCatching { wm.removeView(card) }
                card.alpha = 1f
                card.scaleX = 1f
                card.scaleY = 1f
                if (isServiceDestroyed || overlayMode != OverlayMode.BUBBLE) return@withEndAction
                bubble.alpha = 0f
                bubble.scaleX = 0.78f
                bubble.scaleY = 0.78f
                runCatching { wm.addView(bubble, bubbleParams) }
                bubble.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(200L)
                    .setInterpolator(OvershootInterpolator(1.2f))
                    .start()
            }
            .start()
    }

    private fun sendCurrentMessage() {
        val text = inputEditText.text.toString().trim()
        if (text.isBlank()) return
        inputEditText.setText("")
        releaseCardInputFocus()

        val app = application as? ForgeMindApp ?: return
        val container = app.container

        serviceScope.launch(Dispatchers.IO) {
            val sessionId = activeSessionId
                ?: container.settingsRepo.getActiveSessionId()?.takeIf { it.isNotBlank() }
                ?: container.db.sessionDao().getAll().firstOrNull()?.id ?: run {
                val newSession = ChatSessionEntity(
                    id = UUID.randomUUID().toString(),
                    title = text.take(30),
                    modelId = currentModelName
                )
                container.db.sessionDao().upsert(newSession)
                newSession.id
            }
            activeSessionId = sessionId
            withContext(Dispatchers.Main) {
                startObservingMessages(sessionId)
            }
            if(container.db.sessionDao().getById(sessionId)?.chatMode=="spark") {
                try { container.realtimeVoice.sendSparkText(sessionId,text) }
                catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
                catch(_:Exception) { withContext(Dispatchers.Main) {
                    inputEditText.setText(listOf(inputEditText.text.toString(),text).filter(String::isNotBlank).joinToString("\n"))
                    android.widget.Toast.makeText(this@FloatingChatService,getString(R.string.spark_send_failed),android.widget.Toast.LENGTH_LONG).show()
                } }
                return@launch
            }
            container.agentEngine.sendUserTurn(
                sessionId = sessionId,
                userText = text,
                attachments = emptyList(),
                onReplyComplete = { reply ->
                    container.ttsManager.speakAutoReply(null, reply, container.settingsRepo.voiceSettings.value)
                }
            )
        }
    }

    private fun sendTextDirectly(text: String, immediate: Boolean = false) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val app = application as? ForgeMindApp ?: return
        val container = app.container
        serviceScope.launch(Dispatchers.IO) {
            val sessionId = activeSessionId
                ?: container.settingsRepo.getActiveSessionId()?.takeIf { it.isNotBlank() }
                ?: container.db.sessionDao().getAll().firstOrNull()?.id ?: run {
                val newSession = ChatSessionEntity(
                    id = UUID.randomUUID().toString(),
                    title = clean.take(30),
                    modelId = currentModelName
                )
                container.db.sessionDao().upsert(newSession)
                newSession.id
            }
            activeSessionId = sessionId
            withContext(Dispatchers.Main) {
                startObservingMessages(sessionId)
            }
            val onReply: (String) -> Unit = { reply ->
                container.ttsManager.speakAutoReply(null, reply, container.settingsRepo.voiceSettings.value)
            }
            try {
                if(container.db.sessionDao().getById(sessionId)?.chatMode=="spark") {
                    if(immediate) container.realtimeVoice.interruptSpark(sessionId)
                    container.realtimeVoice.sendSparkText(sessionId,clean)
                    return@launch
                }
                if (immediate) {
                    check(container.agentEngine.sendUserTurnImmediately(sessionId, clean, emptyList(), onReply)) {
                        getString(R.string.floating_send_stopped)
                    }
                } else {
                    container.agentEngine.sendUserTurn(sessionId, clean, emptyList(), onReply)
                }
            } catch(cancelled: kotlinx.coroutines.CancellationException) {throw cancelled}
            catch(failure: Exception) {
                withContext(Dispatchers.Main) {
                    val draft=inputEditText.text.toString()
                    inputEditText.setText(listOf(draft,clean).filter{it.isNotBlank()}.joinToString("\n"))
                    statusTextView.text=failure.message ?: getString(R.string.floating_voice_saved)
                    android.widget.Toast.makeText(this@FloatingChatService,getString(R.string.floating_msg_not_sent),android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun promoteMicrophoneForeground(active: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val fgsType = if (active && hasMic) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        }
        registerUnifiedFloatingState()
        runCatching {
            ServiceCompat.startForeground(
                this,
                com.forgemind.app.notifications.UnifiedStatusNotification.NOTIFICATION_ID,
                buildNotification(),
                fgsType
            )
        }
    }

    private fun setVoiceUiRecording(recording: Boolean) {
        if (recording) {
            micButton.setImageResource(R.drawable.ic_fm_stop)
            micButton.imageTintList = ColorStateList.valueOf(Color.WHITE)
            micButton.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FF6B6B"))
                setStroke(dpToPx(2), Color.parseColor("#FFB3B3"))
            }
            if (this::tickerMicButton.isInitialized) {
                tickerMicButton.setImageResource(R.drawable.ic_fm_stop)
                tickerMicButton.imageTintList = ColorStateList.valueOf(Color.WHITE)
                tickerMicButton.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#FF6B6B"))
                }
            }
            startMicPulseAnimation()
            updateStatusDots(isAgentRunning)
            statusTextView.text = getString(R.string.floating_listening)
            if (this::tickerBadgeView.isInitialized) {
                tickerBadgeView.text = "🎤"
                tickerBadgeView.visibility = View.VISIBLE
            }
        } else {
            stopMicPulseAnimation()
            micButton.setImageResource(R.drawable.ic_fm_mic)
            micButton.imageTintList = ColorStateList.valueOf(Color.parseColor("#A3AAB8"))
            micButton.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1C2028"))
                setStroke(dpToPx(1), Color.parseColor("#2A2F39"))
            }
            if (this::tickerMicButton.isInitialized) {
                tickerMicButton.setImageResource(R.drawable.ic_fm_mic)
                tickerMicButton.imageTintList = ColorStateList.valueOf(Color.parseColor("#A3AAB8"))
                tickerMicButton.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#1C2028"))
                    setStroke(dpToPx(1), Color.parseColor("#2A2F39"))
                }
            }
            updateStatusDots(isAgentRunning)
        }
    }

    private fun handleRecognizedOverlayText(
        app: ForgeMindApp,
        text: String,
        startedInTicker: Boolean
    ) {
        if (text.isBlank()) {
            statusTextView.text = getString(R.string.toast_recording_empty)
            if (this::tickerBadgeView.isInitialized) tickerBadgeView.visibility = View.GONE
            return
        }
        val latestVoice = app.container.settingsRepo.voiceSettings.value
        val origin = if (startedInTicker) com.forgemind.app.data.model.VoiceInputOrigin.EDGE_MICROPHONE
            else com.forgemind.app.data.model.VoiceInputOrigin.WINDOWED_CHAT
        val interruptNow = latestVoice.voiceInterruptMode.shouldInterrupt(origin)
        val shouldSend = interruptNow || startedInTicker || overlayMode == OverlayMode.TICKER || latestVoice.autoSendAfterVoice
        if (shouldSend) {
            statusTextView.text = getString(R.string.floating_ready)
            sendTextDirectly(text, immediate = interruptNow)
        } else {
            val current = inputEditText.text.toString()
            inputEditText.setText(if (current.isBlank()) text else "$current $text")
            inputEditText.setSelection(inputEditText.text.length)
            statusTextView.text = getString(R.string.floating_ready)
        }
        if (this::tickerBadgeView.isInitialized) tickerBadgeView.visibility = View.GONE
    }

    private fun toggleVoiceRecording() {
        val app = application as? ForgeMindApp ?: return
        val recorder = app.container.audioRecorder
        val stt = app.container.sttManager
        val coord = app.container.voiceCaptureCoordinator
        val voiceSettings = app.container.settingsRepo.voiceSettings.value
        val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        when (
            com.forgemind.app.voice.VoiceCaptureCoordinator.decideToggleAction(
                isAndroidListening = stt.isAndroidListening.value,
                isAudioRecording = recorder.isRecording.value,
                isTranscribing = isTranscribingVoice || coord.isTranscribing.value,
                hasRecordAudioPermission = hasMic,
                sttProvider = voiceSettings.sttProvider
            )
        ) {
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.STOP_ANDROID_SPEECH -> {
                stt.stopAndroidSpeech()
                return
            }
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.STOP_AUDIO_AND_TRANSCRIBE -> {
                if (!coord.captureBusy.compareAndSet(false, true)) return
                isRecording = false
                isTranscribingVoice = true
                coord.setTranscribing(true)
                val startedInTicker = recordingStartedInTicker
                setVoiceUiRecording(false)
                statusTextView.text = getString(R.string.floating_transcribing)
                if (this::tickerBadgeView.isInitialized) {
                    tickerBadgeView.text = "…"
                    tickerBadgeView.visibility = View.VISIBLE
                }
                serviceScope.launch(Dispatchers.IO) {
                    var recordedFile: File? = null
                    var micReleased = false
                    try {
                        recordedFile = recorder.stopRecording()
                        val file = recordedFile
                        if (file != null && file.exists() && file.length() > 512) {
                            val primary = stt.transcribeAudioFile(file, voiceSettings)
                            val result = if (primary.isFailure && SttFallbackPolicy.shouldTryAndroidFallback(voiceSettings.sttProvider, voiceSettings.sttAutoFallback)) {
                                withContext(Dispatchers.Main) {
                                    statusTextView.text = getString(R.string.floating_listening)
                                }
                                stt.recognizeWithAndroidSpeech(voiceSettings.sttLanguage)
                            } else {
                                primary
                            }
                            val cleaned = result.map { com.forgemind.app.voice.SttHallucinationFilter.clean(it) }
                            app.container.ttsManager.onUserMicFinished()
                            micReleased = true
                            cleaned.onSuccess { text ->
                                withContext(Dispatchers.Main) {
                                    handleRecognizedOverlayText(app, text, startedInTicker)
                                }
                            }.onFailure { err ->
                                withContext(Dispatchers.Main) {
                                    statusTextView.text = getString(R.string.floating_stt_err, err.message?.take(48) ?: "")
                                    if (this@FloatingChatService::tickerBadgeView.isInitialized) {
                                        tickerBadgeView.visibility = View.GONE
                                    }
                                }
                            }
                        } else {
                            withContext(Dispatchers.Main) {
                                statusTextView.text = getString(R.string.toast_recording_empty)
                                if (this@FloatingChatService::tickerBadgeView.isInitialized) {
                                    tickerBadgeView.visibility = View.GONE
                                }
                            }
                        }
                    } finally {
                        runCatching { recordedFile?.delete() }
                        if (!micReleased) app.container.ttsManager.onUserMicFinished()
                        coord.resetBusy()
                        withContext(Dispatchers.Main) {
                            isTranscribingVoice = false
                            promoteMicrophoneForeground(false)
                        }
                    }
                }
                return
            }
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.IGNORE_BUSY -> return
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.REQUIRE_PERMISSION -> {
                statusTextView.text = getString(R.string.perm_mic_required)
                android.widget.Toast.makeText(this, getString(R.string.perm_mic_required), android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.START_ANDROID_SPEECH -> {
                if (!coord.captureBusy.compareAndSet(false, true)) return
                promoteMicrophoneForeground(true)
                app.container.ttsManager.onUserMicStarted()
                val startedInTicker = overlayMode == OverlayMode.TICKER
                isRecording = true
                activeVoiceUsesAndroidSpeech = true
                recordingStartedInTicker = startedInTicker
                setVoiceUiRecording(true)
                serviceScope.launch {
                    var micReleased = false
                    try {
                        val res = stt.recognizeWithAndroidSpeech(voiceSettings.sttLanguage)
                            .map { com.forgemind.app.voice.SttHallucinationFilter.clean(it) }
                        app.container.ttsManager.onUserMicFinished()
                        micReleased = true
                        withContext(Dispatchers.Main) {
                            isRecording = false
                            activeVoiceUsesAndroidSpeech = false
                            setVoiceUiRecording(false)
                            res.fold(
                                onSuccess = { text -> handleRecognizedOverlayText(app, text, startedInTicker) },
                                onFailure = { err ->
                                    statusTextView.text = getString(R.string.floating_stt_err, err.message?.take(48) ?: "")
                                    if (this@FloatingChatService::tickerBadgeView.isInitialized) {
                                        tickerBadgeView.visibility = View.GONE
                                    }
                                }
                            )
                        }
                    } finally {
                        if (!micReleased) app.container.ttsManager.onUserMicFinished()
                        coord.resetBusy()
                        withContext(Dispatchers.Main) {
                            if (activeVoiceUsesAndroidSpeech) {
                                isRecording = false
                                activeVoiceUsesAndroidSpeech = false
                                setVoiceUiRecording(false)
                            }
                            promoteMicrophoneForeground(false)
                        }
                    }
                }
                return
            }
            com.forgemind.app.voice.VoiceCaptureCoordinator.ToggleAction.START_AUDIO_RECORDING -> {
                if (!coord.captureBusy.compareAndSet(false, true)) return
                promoteMicrophoneForeground(true)
                app.container.ttsManager.onUserMicStarted()
                val startedInTicker = overlayMode == OverlayMode.TICKER
                val wavFile = File(cacheDir, "floating_voice_${System.currentTimeMillis()}.wav")
                val startRes = recorder.startRecording(wavFile)
                if (startRes.isSuccess) {
                    isRecording = true
                    activeVoiceUsesAndroidSpeech = false
                    recordingStartedInTicker = startedInTicker
                    setVoiceUiRecording(true)
                } else {
                    app.container.ttsManager.onUserMicFinished()
                    promoteMicrophoneForeground(false)
                    statusTextView.text = startRes.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.floating_mic_err)
                }
                coord.captureBusy.set(false)
            }
        }
    }

    private fun startObservingMessages(sessionId: String) {
        messagesJob?.cancel()
        val app = application as? ForgeMindApp ?: return
        val msgDao = app.container.db.messageDao()
        val sesDao = app.container.db.sessionDao()

        messagesJob = serviceScope.launch {
            combine(
                msgDao.observeForSession(sessionId),
                sesDao.observeById(sessionId),
                app.container.agentEngine.liveStreamingMessage
            ) { dbMsgs, session, live ->
                val msgs = if (live != null && live.sessionId == sessionId) {
                    val idx = dbMsgs.indexOfLast { it.id == live.id }
                    if (idx >= 0) dbMsgs.toMutableList().apply { set(idx, live) }
                    else dbMsgs + live
                } else dbMsgs
                ConversationBranching.resolve(msgs, session?.branchSelectionsJson.orEmpty()).activeMessages
            }.collectLatest { visibleMsgs ->
                updateMessagesUi(visibleMsgs)
            }
        }
    }

    private fun updateMessagesUi(messages: List<ChatMessageEntity>) {
        // Update live Ticker strip from the latest assistant reply (or thinking fallback while streaming/running)
        val latestAssistant = messages.lastOrNull {
            it.role.equals(LlmRole.ASSISTANT.name, ignoreCase = true) &&
                (it.content.isNotBlank() || ((it.isStreaming || isAgentRunning) && it.thinking.isNotBlank()))
        }
        if (latestAssistant != null) {
            val tickerSource = if (latestAssistant.content.isNotBlank()) {
                latestAssistant.content
            } else {
                "💭 ${latestAssistant.thinking.takeLast(180)}"
            }
            updateTickerText(tickerSource, streaming = latestAssistant.isStreaming || isAgentRunning)
        } else {
            updateTickerText("", streaming = false)
        }

        messagesContainer.removeAllViews()
        val recent = messages.takeLast(25)
        for (m in recent) {
            if (m.role == LlmRole.SYSTEM.name) continue
            val isUser = m.role.equals(LlmRole.USER.name, ignoreCase = true)

            val msgBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dpToPx(12).toFloat()
                    setColor(if (isUser) Color.parseColor("#1E2A44") else Color.parseColor("#15181E"))
                    setStroke(dpToPx(1), Color.parseColor(if (isUser) "#1E2A44" else "#242933"))
                }
                setPadding(dpToPx(11), dpToPx(8), dpToPx(11), dpToPx(8))
            }

            // Role / Author header
            val authorView = TextView(this).apply {
                text = if (isUser) getString(R.string.label_you) else "ForgeMind (${currentModelName.substringAfterLast('/')})"
                textSize = 10.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (isUser) Color.parseColor("#7AA7FF") else Color.parseColor("#43D18C"))
            }
            msgBox.addView(authorView)

            // Thinking snippet (clean vector icon)
            if (!isUser && m.thinking.isNotBlank()) {
                val thinkingBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = GradientDrawable().apply {
                        cornerRadius = dpToPx(8).toFloat()
                        setColor(Color.parseColor("#211B13"))
                        setStroke(dpToPx(1), Color.parseColor("#47361B"))
                    }
                    setPadding(dpToPx(8), dpToPx(6), dpToPx(8), dpToPx(6))
                }
                val thinkHeader = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val thinkIcon = ImageView(this).apply {
                    setImageResource(R.drawable.ic_fm_thinking)
                    imageTintList = ColorStateList.valueOf(Color.parseColor("#F2B33D"))
                    layoutParams = LinearLayout.LayoutParams(dpToPx(13), dpToPx(13)).apply {
                        rightMargin = dpToPx(5)
                    }
                }
                val thinkTitle = TextView(this).apply {
                    text = getString(R.string.label_thinking_chars, m.thinking.length)
                    textSize = 10.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#F2B33D"))
                }
                thinkHeader.addView(thinkIcon)
                thinkHeader.addView(thinkTitle)
                thinkingBox.addView(thinkHeader)

                val thinkingBody = TextView(this).apply {
                    text = "${m.thinking.take(180)}${if (m.thinking.length > 180) "..." else ""}"
                    textSize = 11f
                    setTextColor(Color.parseColor("#A3AAB8"))
                    setPadding(0, dpToPx(3), 0, 0)
                }
                thinkingBox.addView(thinkingBody)

                val thinkLp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dpToPx(5)
                    bottomMargin = dpToPx(4)
                }
                msgBox.addView(thinkingBox, thinkLp)
            }

            // Tool execution badge (clean vector terminal icon on pill)
            if (!m.toolName.isNullOrBlank()) {
                val toolPill = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = GradientDrawable().apply {
                        cornerRadius = dpToPx(6).toFloat()
                        setColor(Color.parseColor("#181B22"))
                        setStroke(dpToPx(1), Color.parseColor("#1E2A44"))
                    }
                    setPadding(dpToPx(7), dpToPx(4), dpToPx(8), dpToPx(4))
                }
                val toolIcon = ImageView(this).apply {
                    setImageResource(R.drawable.ic_fg_tool)
                    imageTintList = ColorStateList.valueOf(Color.parseColor("#7AA7FF"))
                    layoutParams = LinearLayout.LayoutParams(dpToPx(13), dpToPx(13)).apply {
                        rightMargin = dpToPx(5)
                    }
                }
                val toolLabel = TextView(this).apply {
                    text = m.toolName
                    textSize = 10.5f
                    typeface = Typeface.MONOSPACE
                    setTextColor(Color.parseColor("#A9C6FF"))
                }
                toolPill.addView(toolIcon)
                toolPill.addView(toolLabel)
                val toolLp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dpToPx(4)
                    bottomMargin = dpToPx(2)
                }
                msgBox.addView(toolPill, toolLp)
            }

            // Main message content
            if (m.content.isNotBlank()) {
                val contentView = TextView(this).apply {
                    text = m.content
                    textSize = 12f
                    setTextColor(if (isUser) Color.parseColor("#ECEEF2") else Color.parseColor("#A3AAB8"))
                }
                val contentLp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dpToPx(2)
                }
                msgBox.addView(contentView, contentLp)
            }

            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dpToPx(6)
            }
            messagesContainer.addView(msgBox, lp)
        }
        messagesScrollView.post {
            messagesScrollView.fullScroll(ScrollView.FOCUS_DOWN)
        }
    }

    private fun observeAgentState() {
        val app = application as? ForgeMindApp ?: return
        val engine = app.container.agentEngine

        serviceScope.launch {
            engine.isRunning.collectLatest { running ->
                updateActionButton(running)
                updateStatusDots(running)
            }
        }

        serviceScope.launch {
            engine.statusBanner.collectLatest { banner ->
                val clean = banner?.trim().orEmpty()
                statusTextView.text = clean.ifBlank { getString(R.string.floating_ready) }
                // Never show statusBanner ("Выполняет команды...") inside tickerBadgeView so it never
                // crowds out or covers the running ticker strip; active execution is shown on tickerStatusDot.
                if (this@FloatingChatService::tickerBadgeView.isInitialized &&
                    !isRecording &&
                    !isTranscribingVoice &&
                    !app.container.ttsManager.isSpeaking.value
                ) {
                    tickerBadgeView.visibility = View.GONE
                }
            }
        }

        serviceScope.launch {
            engine.pendingModelFallback.collectLatest { pending ->
                updateApprovalsUi(engine.pendingApprovals.value, pending)
            }
        }

        serviceScope.launch {
            app.container.ttsManager.lastError.collectLatest { err ->
                if (!err.isNullOrBlank()) {
                    statusTextView.text = err.take(64)
                    android.widget.Toast.makeText(this@FloatingChatService, err, android.widget.Toast.LENGTH_SHORT).show()
                    app.container.ttsManager.clearError()
                }
            }
        }

        serviceScope.launch {
            app.container.ttsManager.isSpeaking.collectLatest { speaking ->
                if (this@FloatingChatService::tickerBadgeView.isInitialized && !isRecording && !isTranscribingVoice) {
                    if (speaking) {
                        tickerBadgeView.text = "🔊"
                        tickerBadgeView.visibility = View.VISIBLE
                        tickerBadgeView.setOnClickListener { app.container.ttsManager.stop() }
                    } else {
                        tickerBadgeView.visibility = View.GONE
                        tickerBadgeView.setOnClickListener(null)
                    }
                }
            }
        }

        // Observe pending approvals and render approval dialog directly in the floating card!
        serviceScope.launch {
            engine.pendingApprovals.collectLatest { approvals ->
                updateApprovalsUi(approvals, engine.pendingModelFallback.value)
            }
        }

        // Keep Floating Chat mic state synced when voice capture is stopped from Classic or Edge
        serviceScope.launch {
            kotlinx.coroutines.flow.combine(
                app.container.audioRecorder.isRecording,
                app.container.sttManager.isAndroidListening,
                app.container.voiceCaptureCoordinator.isTranscribing
            ) { rec, listening, trans -> Triple(rec, listening, trans) }.collectLatest { (rec, listening, trans) ->
                val active = rec || listening
                if (isRecording && !active) {
                    isRecording = false
                    setVoiceUiRecording(false)
                }
                if (isTranscribingVoice && !trans) {
                    isTranscribingVoice = false
                }
            }
        }

        serviceScope.launch(Dispatchers.IO) {
            if (activeSessionId != null) return@launch
            val savedId = app.container.settingsRepo.getActiveSessionId()?.takeIf { it.isNotBlank() }
            val session = savedId?.let { app.container.db.sessionDao().getById(it) }
                ?: app.container.db.sessionDao().getAll().firstOrNull()
            if (activeSessionId != null) return@launch
            activeSessionId = session?.id
            currentModelName = session?.modelId ?: "ForgeMind AI"
            withContext(Dispatchers.Main) {
                titleTextView.text = session?.title ?: "ForgeMind"
                activeSessionId?.let { startObservingMessages(it) }
            }
        }
    }

    private fun updateApprovalsUi(
        approvals: List<PendingApproval>,
        pendingFallback: com.forgemind.app.agent.PendingModelFallback? = null
    ) {
        // Any chat: the agent waits for this answer even if the window shows another chat.
        val fallback = pendingFallback
        approvalsContainer.removeAllViews()
        if (approvals.isEmpty() && fallback == null) {
            approvalsContainer.visibility = View.GONE
            return
        }
        approvalsContainer.visibility = View.VISIBLE
        val app = application as? ForgeMindApp ?: return
        val engine = app.container.agentEngine

        val first = fallback?.let {
            PendingApproval(
                id = it.id, toolName = "model_fallback",
                title = getString(
                    when {
                        it.step.crossesToExternal -> R.string.fallback_external_guard_title
                        it.step.mandatoryGuard -> R.string.fallback_guard_title
                        else -> R.string.fallback_title
                    }
                ),
                details = getString(R.string.fallback_route, it.step.from.label, it.step.to.label)
            )
        } ?: approvals.first()
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val warnIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_fm_warning)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#F2B33D"))
            layoutParams = LinearLayout.LayoutParams(dpToPx(15), dpToPx(15)).apply {
                rightMargin = dpToPx(6)
            }
        }
        val titleView = TextView(this).apply {
            val baseTitle = if (fallback != null) first.title else getString(R.string.floating_approval_title, first.toolName)
            text = if (fallback == null && approvals.size > 1) {
                "$baseTitle (${getString(R.string.agent_approval_queue_fmt, approvals.size)})"
            } else baseTitle
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F2B33D"))
        }
        titleRow.addView(warnIcon)
        titleRow.addView(titleView)
        approvalsContainer.addView(titleRow)

        val detailView = TextView(this).apply {
            text = first.details.take(150)
            textSize = 10.5f
            setTextColor(Color.parseColor("#A3AAB8"))
            setPadding(0, dpToPx(3), 0, 0)
        }
        approvalsContainer.addView(detailView)

        if (fallback == null && !first.error.isNullOrBlank()) {
            approvalsContainer.addView(TextView(this).apply {
                text = first.error
                textSize = 10.5f
                setTextColor(Color.parseColor("#FF6B6B"))
                setPadding(0, dpToPx(3), 0, 0)
            })
        }
        val activeCountdown = if (fallback == null) first.countdown else null
        if (activeCountdown != null) {
            approvalsContainer.addView(TextView(this).apply {
                text = getString(R.string.chat_approval_countdown_fmt, activeCountdown)
                textSize = 10.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#F2B33D"))
                setPadding(0, dpToPx(3), 0, 0)
            })
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dpToPx(6), 0, 0)
        }

        val btnAllow = createApprovalPillButton(
            iconRes = R.drawable.ic_fm_check,
            label = getString(if (fallback == null) R.string.action_allow
                else if (fallback.step.mandatoryGuard) R.string.fallback_continue else R.string.fallback_switch),
            bgColor = Color.parseColor("#43D18C"),
            fgColor = Color.parseColor("#06120E")
        ) {
            if (activeCountdown != null) return@createApprovalPillButton
            if (fallback != null) engine.resolveModelFallback(first.id, true)
            else engine.resolveApproval(first.id, true)
        }.apply {
            if (activeCountdown != null) {
                isEnabled = false
                isClickable = false
                alpha = 0.45f
            }
        }

        val btnDeny = createApprovalPillButton(
            iconRes = R.drawable.ic_fm_close,
            label = getString(if (fallback != null) R.string.fallback_cancel else R.string.action_deny),
            bgColor = Color.parseColor("#FF6B6B"),
            fgColor = Color.WHITE
        ) {
            if (fallback != null) engine.resolveModelFallback(first.id, false)
            else engine.resolveApproval(first.id, false)
        }
        val denyParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            leftMargin = dpToPx(8)
        }

        btnRow.addView(btnAllow)
        btnRow.addView(btnDeny, denyParams)
        approvalsContainer.addView(btnRow)
    }

    private fun createApprovalPillButton(
        @DrawableRes iconRes: Int,
        label: String,
        bgColor: Int,
        fgColor: Int,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dpToPx(8).toFloat()
        }
        setPadding(dpToPx(10), dpToPx(5), dpToPx(12), dpToPx(5))
        attachPressFeedback(this)
        addView(ImageView(this@FloatingChatService).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(fgColor)
            layoutParams = LinearLayout.LayoutParams(dpToPx(14), dpToPx(14)).apply {
                rightMargin = dpToPx(4)
            }
        })
        addView(TextView(this@FloatingChatService).apply {
            text = label
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(fgColor)
        })
        setOnClickListener { onClick() }
    }

    private fun openFullApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
            activeSessionId?.let { putExtra("EXTRA_SESSION_ID", it) }
        }
        runCatching { startActivity(intent) }
        collapseToBubble()
    }

    private fun removeViews() {
        val wm = windowManager ?: return
        bubbleView?.let { runCatching { wm.removeView(it) } }
        cardView?.let { runCatching { wm.removeView(it) } }
        tickerView?.let { runCatching { wm.removeView(it) } }
        bubbleView = null
        cardView = null
        tickerView = null
    }

    private fun createHeaderIconButton(
        @DrawableRes iconRes: Int,
        tintColor: Int,
        bgColor: Int,
        onClick: () -> Unit
    ): ImageView {
        val s = dpToPx(31)
        val p = dpToPx(6)
        val strokeColor = Color.argb(
            135,
            Color.red(tintColor),
            Color.green(tintColor),
            Color.blue(tintColor)
        )
        return ImageView(this).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(tintColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(s, s).apply {
                leftMargin = dpToPx(4)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(9).toFloat()
                setColor(bgColor)
                setStroke(dpToPx(1), strokeColor)
            }
            attachPressFeedback(this)
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPressFeedback(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.90f).scaleY(0.90f).alpha(0.85f).setDuration(80L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(130L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
            false
        }
    }

    private fun updateStatusDots(running: Boolean) {
        val dotColor = when {
            isRecording -> Color.parseColor("#FF6B6B")
            running -> Color.parseColor("#7AA7FF")
            else -> Color.parseColor("#43D18C")
        }
        statusIndicatorDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
            setStroke(dpToPx(2), Color.parseColor("#15181E"))
        }
        if (this::cardStatusDot.isInitialized) {
            cardStatusDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(dotColor)
            }
        }
        if (this::tickerStatusDot.isInitialized) {
            tickerStatusDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(dotColor)
            }
        }
        dotPulseAnimator?.cancel()
        tickerDotPulseAnimator?.cancel()
        if (running) {
            dotPulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
                statusIndicatorDot,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.32f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.32f, 1f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.55f, 1f)
            ).apply {
                duration = 950L
                repeatCount = ValueAnimator.INFINITE
                start()
            }
            if (this::tickerStatusDot.isInitialized) {
                tickerDotPulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
                    tickerStatusDot,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.36f, 1f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.36f, 1f),
                    PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.42f, 1f)
                ).apply {
                    duration = 850L
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
        } else {
            statusIndicatorDot.scaleX = 1f
            statusIndicatorDot.scaleY = 1f
            statusIndicatorDot.alpha = 1f
            if (this::tickerStatusDot.isInitialized) {
                tickerStatusDot.scaleX = 1f
                tickerStatusDot.scaleY = 1f
                tickerStatusDot.alpha = 1f
            }
        }
    }

    private fun startMicPulseAnimation() {
        micPulseAnimator?.cancel()
        tickerMicPulseAnimator?.cancel()
        micPulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            micButton,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.08f, 1f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.08f, 1f)
        ).apply {
            duration = 800L
            repeatCount = ValueAnimator.INFINITE
            start()
        }
        if (this::tickerMicButton.isInitialized) {
            tickerMicPulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
                tickerMicButton,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.12f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.12f, 1f)
            ).apply {
                duration = 800L
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
    }

    private fun stopMicPulseAnimation() {
        micPulseAnimator?.cancel()
        micPulseAnimator = null
        tickerMicPulseAnimator?.cancel()
        tickerMicPulseAnimator = null
        micButton.scaleX = 1f
        micButton.scaleY = 1f
        if (this::tickerMicButton.isInitialized) {
            tickerMicButton.scaleX = 1f
            tickerMicButton.scaleY = 1f
        }
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun registerUnifiedFloatingState() {
        com.forgemind.app.notifications.UnifiedStatusNotification.updateFloating(
            context = this,
            active = true,
            rebindCallback = {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!isServiceDestroyed && activeInstance === this) {
                        val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                            this,
                            android.Manifest.permission.RECORD_AUDIO
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        val fgsType = when {
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                                if (isRecording && hasMic) {
                                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                                } else {
                                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                                }
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isRecording && hasMic ->
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                            else -> 0
                        }
                        runCatching {
                            ServiceCompat.startForeground(
                                this,
                                com.forgemind.app.notifications.UnifiedStatusNotification.NOTIFICATION_ID,
                                buildNotification(),
                                fgsType
                            )
                        }
                    }
                }
            }
        )
    }

    private fun ensureChannel() {
        com.forgemind.app.notifications.UnifiedStatusNotification.ensureChannel(this)
    }

    private fun buildNotification(): Notification {
        registerUnifiedFloatingState()
        return com.forgemind.app.notifications.UnifiedStatusNotification.buildNotification(this)
    }

    companion object {
        const val ACTION_STOP = "com.forgemind.app.STOP_FLOATING"
        private const val EXTRA_SESSION_ID = "EXTRA_SESSION_ID"
        private const val PREFS_NAME = "floating_chat_prefs"
        private const val KEY_CARD_WIDTH = "card_width"
        private const val KEY_CARD_HEIGHT = "card_height"
        private const val KEY_TICKER_Y = "ticker_y"

        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()

        @Volatile
        private var activeInstance: FloatingChatService? = null

        fun collectVisibleOverlayBounds(): List<com.forgemind.app.accessibility.ProtectedOverlayRect> {
            val inst = activeInstance ?: return emptyList()
            val activeView = when (inst.overlayMode) {
                OverlayMode.CARD -> inst.cardView
                OverlayMode.TICKER -> inst.tickerView
                OverlayMode.BUBBLE -> inst.bubbleView
            } ?: return emptyList()
            if (!activeView.isAttachedToWindow || activeView.visibility != View.VISIBLE) return emptyList()
            if (activeView.width <= 0 || activeView.height <= 0) return emptyList()
            val loc = IntArray(2)
            activeView.getLocationOnScreen(loc)
            return listOf(
                com.forgemind.app.accessibility.ProtectedOverlayRect(
                    kind = "floating_chat",
                    label = inst.overlayMode.name.lowercase(),
                    left = loc[0],
                    top = loc[1],
                    right = loc[0] + activeView.width,
                    bottom = loc[1] + activeView.height
                )
            )
        }

        fun setTemporarilyHiddenForScreenCapture(hidden: Boolean): Boolean {
            val inst = activeInstance ?: return false
            val targetVis = if (hidden) View.INVISIBLE else View.VISIBLE
            var touched = false
            listOfNotNull(inst.bubbleView, inst.cardView, inst.tickerView).forEach { v ->
                if (v.isAttachedToWindow && v.visibility != targetVis) {
                    v.visibility = targetVis
                    touched = true
                }
            }
            return touched
        }

        /**
         * Ensures the floating chat card releases input focus (`FLAG_NOT_FOCUSABLE`) before
         * Accessibility screen inspection or actions so the underlying Android app stays `[active,focused]`.
         */
        suspend fun yieldWindowFocusForScreenAction() {
            val inst = activeInstance ?: return
            val released = withContext(Dispatchers.Main) {
                inst.releaseCardInputFocus()
            }
            if (released) {
                kotlinx.coroutines.delay(75L)
            }
        }

        data class ResizeBounds(
            val width: Int,
            val height: Int,
            val centerX: Int,
            val centerY: Int
        )

        /**
         * Computes the new width/height and window center coordinates when dragging the bottom-left
         * resize handle with Gravity.CENTER, keeping the top and right edges anchored.
         */
        fun calculateBottomLeftResize(
            startW: Int,
            startH: Int,
            startCenterX: Int,
            startCenterY: Int,
            dx: Int,
            dy: Int,
            minW: Int,
            maxW: Int,
            minH: Int,
            maxH: Int
        ): ResizeBounds {
            val newW = (startW - dx).coerceIn(minW, maxW)
            val newH = (startH + dy).coerceIn(minH, maxH)
            val newCenterX = startCenterX - (newW - startW) / 2
            val newCenterY = startCenterY + (newH - startH) / 2
            return ResizeBounds(width = newW, height = newH, centerX = newCenterX, centerY = newCenterY)
        }

        fun start(context: Context, sessionId: String? = null) {
            val intent = Intent(context, FloatingChatService::class.java).apply {
                sessionId?.let { putExtra(EXTRA_SESSION_ID, it) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingChatService::class.java)
            context.stopService(intent)
        }

        fun toggle(context: Context, sessionId: String? = null) {
            if (_isRunning.value) {
                stop(context)
            } else {
                start(context, sessionId)
            }
        }
    }
}
