package com.forgemind.app.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.forgemind.app.MainActivity
import com.forgemind.app.R
import com.forgemind.app.agent.AgentForegroundService
import com.forgemind.app.bridge.RemoteTermuxClient
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.floating.FloatingChatService
import com.forgemind.app.i18n.LocaleHelper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class UnifiedNotificationState(
    val agentActive: Boolean = false,
    val agentStatus: String = "",
    val edgeActive: Boolean = false,
    val edgeTriggerCount: Int = 0,
    val floatingActive: Boolean = false,
    val termuxConnected: Boolean = false,
    val termuxStatus: String = "",
    val previewPort: Int = 0,
    val mcpHostPort: Int = 0
) {
    val activeServiceCount: Int
        get() = (if (agentActive) 1 else 0) +
            (if (edgeActive) 1 else 0) +
            (if (floatingActive) 1 else 0)

    val hasAnyActiveService: Boolean
        get() = activeServiceCount > 0
}

data class UnifiedNotificationLabels(
    val appTitle: String = "ForgeMind",
    val agentWorkingFallback: String = "Agent is working...",
    val agentLineFmt: String = "Agent: %1\$s",
    val edgeShortFmt: String = "Edge: %1\$d",
    val edgeLineFmt: String = "Edge workspace: %1\$d active triggers",
    val floatingShort: String = "Floating chat",
    val floatingLine: String = "Floating chat: active",
    val previewLineFmt: String = "Preview server: 127.0.0.1:%1\$d",
    val mcpLineFmt: String = "MCP server: 127.0.0.1:%1\$d",
    val tickerAction: String = "Ticker",
    val stopGeneric: String = "Stop",
    val stopAgent: String = "Stop agent",
    val stopEdge: String = "Stop edge",
    val stopFloating: String = "Stop chat"
)

enum class UnifiedNotificationActionKind {
    STOP_AGENT,
    TOGGLE_TICKER,
    STOP_EDGE,
    STOP_FLOATING
}

data class UnifiedNotificationActionSpec(
    val kind: UnifiedNotificationActionKind,
    val label: String
)

data class UnifiedNotificationContent(
    val title: String,
    val compactText: String,
    val expandedText: String,
    val actions: List<UnifiedNotificationActionSpec>
)

/** Pure formatting and action-selection rules so JVM unit tests can verify every combination cleanly. */
object UnifiedNotificationFormatter {

    fun formatTermuxLine(rawStatus: String): String {
        val clean = rawStatus.trim()
        if (clean.isEmpty()) return ""
        return if (clean.startsWith("Termux", ignoreCase = true)) {
            clean
        } else {
            "Termux: $clean"
        }
    }

    fun selectActions(
        state: UnifiedNotificationState,
        labels: UnifiedNotificationLabels
    ): List<UnifiedNotificationActionSpec> {
        val singleService = state.activeServiceCount == 1
        val out = ArrayList<UnifiedNotificationActionSpec>(3)

        if (state.agentActive) {
            out += UnifiedNotificationActionSpec(
                kind = UnifiedNotificationActionKind.STOP_AGENT,
                label = if (singleService) labels.stopGeneric else labels.stopAgent
            )
        }

        // Preserve Ticker shortcut whenever there is room after guaranteeing a Stop button per active service.
        val remainingStopSlots = (if (state.edgeActive) 1 else 0) + (if (state.floatingActive) 1 else 0)
        if (state.edgeActive && out.size + remainingStopSlots < 3) {
            out += UnifiedNotificationActionSpec(
                kind = UnifiedNotificationActionKind.TOGGLE_TICKER,
                label = labels.tickerAction
            )
        }

        if (state.edgeActive) {
            out += UnifiedNotificationActionSpec(
                kind = UnifiedNotificationActionKind.STOP_EDGE,
                label = if (singleService) labels.stopGeneric else labels.stopEdge
            )
        }

        if (state.floatingActive) {
            out += UnifiedNotificationActionSpec(
                kind = UnifiedNotificationActionKind.STOP_FLOATING,
                label = if (singleService) labels.stopGeneric else labels.stopFloating
            )
        }

        return out.take(3)
    }

    fun format(
        state: UnifiedNotificationState,
        labels: UnifiedNotificationLabels
    ): UnifiedNotificationContent {
        val effectiveAgentStatus = state.agentStatus.trim().ifBlank { labels.agentWorkingFallback }
        val title = if (state.agentActive) {
            "${labels.appTitle} · $effectiveAgentStatus"
        } else {
            labels.appTitle
        }

        val compactParts = ArrayList<String>(5)
        val detailLines = ArrayList<String>(6)

        if (state.agentActive) {
            detailLines += String.format(labels.agentLineFmt, effectiveAgentStatus)
        }
        if (state.edgeActive) {
            compactParts += String.format(labels.edgeShortFmt, state.edgeTriggerCount)
            detailLines += String.format(labels.edgeLineFmt, state.edgeTriggerCount)
        }
        if (state.floatingActive) {
            compactParts += labels.floatingShort
            detailLines += labels.floatingLine
        }

        val termuxLine = formatTermuxLine(state.termuxStatus)
        if (termuxLine.isNotEmpty()) {
            compactParts += termuxLine
            detailLines += termuxLine
        }

        if (state.previewPort > 0) {
            compactParts += "Preview :${state.previewPort}"
            detailLines += String.format(labels.previewLineFmt, state.previewPort)
        }
        if (state.mcpHostPort > 0) {
            compactParts += "MCP :${state.mcpHostPort}"
            detailLines += String.format(labels.mcpLineFmt, state.mcpHostPort)
        }

        val compactText = when {
            compactParts.isNotEmpty() -> compactParts.joinToString(" · ")
            state.agentActive -> effectiveAgentStatus
            else -> labels.appTitle
        }
        val expandedText = if (detailLines.isNotEmpty()) {
            detailLines.joinToString("\n")
        } else {
            compactText
        }

        return UnifiedNotificationContent(
            title = title,
            compactText = compactText,
            expandedText = expandedText,
            actions = selectActions(state, labels)
        )
    }
}

/**
 * Single ongoing status notification shared across ForgeMind's foreground services
 * (Agent, Edge Workspace, Floating Chat) with live Termux / Preview / MCP status and
 * per-service Stop actions.
 */
object UnifiedStatusNotification {
    const val CHANNEL_ID = "forgemind_status"
    const val NOTIFICATION_ID = 4100

    private val LEGACY_NOTIFICATION_IDS = intArrayOf(1042, 4109, 4040)
    private const val KEY_AGENT = "agent"
    private const val KEY_EDGE = "edge"
    private const val KEY_FLOATING = "floating"

    private const val REQ_OPEN_MAIN = 201
    private const val REQ_OPEN_EDGE_SETTINGS = 202
    private const val REQ_STOP_AGENT = 210
    private const val REQ_TOGGLE_TICKER = 211
    private const val REQ_STOP_EDGE = 212
    private const val REQ_STOP_FLOATING = 213

    private val lock = Any()
    @Volatile
    private var state = UnifiedNotificationState()
    @Volatile
    private var lastSignature: String? = null
    private val legacyCleaned = AtomicBoolean(false)
    private val rebindCallbacks = ConcurrentHashMap<String, () -> Unit>()

    fun hasAnyActiveService(): Boolean = state.hasAnyActiveService

    fun ensureChannel(context: Context) {
        val localized = LocaleHelper.wrapContext(context.applicationContext)
        val nm = localized.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                localized.getString(R.string.unified_notif_channel),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
        }
        if (legacyCleaned.compareAndSet(false, true)) {
            LEGACY_NOTIFICATION_IDS.forEach { oldId ->
                runCatching { nm.cancel(oldId) }
            }
        }
    }

    fun updateAgent(
        context: Context,
        active: Boolean,
        status: String? = null,
        rebindCallback: (() -> Unit)? = null
    ): Boolean {
        if (active && rebindCallback != null) rebindCallbacks[KEY_AGENT] = rebindCallback
        if (!active) rebindCallbacks.remove(KEY_AGENT)
        val snapshot = synchronized(lock) {
            val seededTermux = seedTermuxIfBlank(context, state)
            state = seededTermux.copy(
                agentActive = active,
                agentStatus = if (active) status.orEmpty() else ""
            )
            state
        }
        return snapshot.hasAnyActiveService
    }

    fun updateEdge(
        context: Context,
        active: Boolean,
        triggerCount: Int = 0,
        rebindCallback: (() -> Unit)? = null
    ): Boolean {
        if (active && rebindCallback != null) rebindCallbacks[KEY_EDGE] = rebindCallback
        if (!active) rebindCallbacks.remove(KEY_EDGE)
        val snapshot = synchronized(lock) {
            val seededTermux = seedTermuxIfBlank(context, state)
            state = seededTermux.copy(
                edgeActive = active,
                edgeTriggerCount = if (active) triggerCount.coerceAtLeast(0) else 0
            )
            state
        }
        return snapshot.hasAnyActiveService
    }

    fun updateFloating(
        context: Context,
        active: Boolean,
        rebindCallback: (() -> Unit)? = null
    ): Boolean {
        if (active && rebindCallback != null) rebindCallbacks[KEY_FLOATING] = rebindCallback
        if (!active) rebindCallbacks.remove(KEY_FLOATING)
        val snapshot = synchronized(lock) {
            val seededTermux = seedTermuxIfBlank(context, state)
            state = seededTermux.copy(floatingActive = active)
            state
        }
        return snapshot.hasAnyActiveService
    }

    fun updateTermux(context: Context, connected: Boolean, status: String) {
        val shouldRefresh = synchronized(lock) {
            if (state.termuxConnected == connected && state.termuxStatus == status) {
                false
            } else {
                state = state.copy(termuxConnected = connected, termuxStatus = status)
                state.hasAnyActiveService
            }
        }
        if (shouldRefresh) refreshIfActive(context)
    }

    fun updatePreviewPort(context: Context, port: Int) {
        val clean = port.coerceAtLeast(0)
        val shouldRefresh = synchronized(lock) {
            if (state.previewPort == clean) {
                false
            } else {
                state = state.copy(previewPort = clean)
                state.hasAnyActiveService
            }
        }
        if (shouldRefresh) refreshIfActive(context)
    }

    fun updateMcpHostPort(context: Context, port: Int) {
        val clean = port.coerceAtLeast(0)
        val shouldRefresh = synchronized(lock) {
            if (state.mcpHostPort == clean) {
                false
            } else {
                state = state.copy(mcpHostPort = clean)
                state.hasAnyActiveService
            }
        }
        if (shouldRefresh) refreshIfActive(context)
    }

    private fun seedTermuxIfBlank(context: Context, current: UnifiedNotificationState): UnifiedNotificationState {
        if (current.termuxStatus.isNotBlank()) return current
        return runCatching {
            val client = RemoteTermuxClient.get(context.applicationContext)
            current.copy(
                termuxConnected = client.connected.value,
                termuxStatus = client.status.value
            )
        }.getOrDefault(current)
    }

    private fun loadLabels(localized: Context): UnifiedNotificationLabels = UnifiedNotificationLabels(
        appTitle = "ForgeMind",
        agentWorkingFallback = localized.getString(R.string.chat_agent_working),
        agentLineFmt = localized.getString(R.string.unified_notif_agent_line_fmt),
        edgeShortFmt = localized.getString(R.string.unified_notif_edge_short_fmt),
        edgeLineFmt = localized.getString(R.string.unified_notif_edge_line_fmt),
        floatingShort = localized.getString(R.string.unified_notif_floating_short),
        floatingLine = localized.getString(R.string.unified_notif_floating_line),
        previewLineFmt = localized.getString(R.string.unified_notif_preview_line_fmt),
        mcpLineFmt = localized.getString(R.string.unified_notif_mcp_line_fmt),
        tickerAction = localized.getString(R.string.edge_ticker_short),
        stopGeneric = localized.getString(R.string.action_stop),
        stopAgent = localized.getString(R.string.unified_notif_stop_agent),
        stopEdge = localized.getString(R.string.unified_notif_stop_edge),
        stopFloating = localized.getString(R.string.unified_notif_stop_floating)
    )

    fun buildNotification(context: Context): Notification {
        ensureChannel(context)
        val app = context.applicationContext
        val localized = LocaleHelper.wrapContext(app)
        val snapshot = synchronized(lock) {
            seedTermuxIfBlank(app, state).also { state = it }
        }
        val labels = loadLabels(localized)
        val content = UnifiedNotificationFormatter.format(snapshot, labels)

        val tapPending = if (!snapshot.agentActive && snapshot.edgeActive) {
            PendingIntent.getActivity(
                app,
                REQ_OPEN_EDGE_SETTINGS,
                Intent(app, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                    putExtra(MainActivity.EXTRA_OPEN_SECTION, "SETTINGS")
                    putExtra(MainActivity.EXTRA_OPEN_SETTINGS_TAB, "EDGE_WORKSPACE")
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getActivity(
                app,
                REQ_OPEN_MAIN,
                Intent(app, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(MainActivity.EXTRA_FORCE_CLASSIC, true)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val builder = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_forgemind)
            .setContentTitle(content.title)
            .setContentText(content.compactText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.expandedText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(tapPending)

        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        content.actions.forEach { action ->
            val pending = when (action.kind) {
                UnifiedNotificationActionKind.STOP_AGENT -> PendingIntent.getService(
                    app,
                    REQ_STOP_AGENT,
                    Intent(app, AgentForegroundService::class.java).apply {
                        this.action = AgentForegroundService.ACTION_STOP_AGENT
                    },
                    piFlags
                )
                UnifiedNotificationActionKind.TOGGLE_TICKER -> PendingIntent.getService(
                    app,
                    REQ_TOGGLE_TICKER,
                    Intent(app, EdgeWorkspaceService::class.java).apply {
                        this.action = EdgeWorkspaceService.ACTION_TOGGLE_TICKER
                    },
                    piFlags
                )
                UnifiedNotificationActionKind.STOP_EDGE -> PendingIntent.getService(
                    app,
                    REQ_STOP_EDGE,
                    Intent(app, EdgeWorkspaceService::class.java).apply {
                        this.action = EdgeWorkspaceService.ACTION_STOP
                    },
                    piFlags
                )
                UnifiedNotificationActionKind.STOP_FLOATING -> PendingIntent.getService(
                    app,
                    REQ_STOP_FLOATING,
                    Intent(app, FloatingChatService::class.java).apply {
                        this.action = FloatingChatService.ACTION_STOP
                    },
                    piFlags
                )
            }
            val iconRes = when (action.kind) {
                UnifiedNotificationActionKind.STOP_AGENT -> android.R.drawable.ic_media_pause
                UnifiedNotificationActionKind.STOP_FLOATING -> android.R.drawable.ic_menu_close_clear_cancel
                UnifiedNotificationActionKind.TOGGLE_TICKER,
                UnifiedNotificationActionKind.STOP_EDGE -> 0
            }
            builder.addAction(iconRes, action.label, pending)
        }

        val localeTag = localized.resources.configuration.locales[0]?.toLanguageTag().orEmpty()
        lastSignature = "$localeTag|${content.title}|${content.expandedText}|${content.actions.joinToString { it.label }}"
        return builder.build()
    }

    fun refreshIfActive(context: Context, force: Boolean = false) {
        val snapshot = synchronized(lock) { state }
        if (!snapshot.hasAnyActiveService) return
        val app = context.applicationContext
        val localized = LocaleHelper.wrapContext(app)
        val localeTag = localized.resources.configuration.locales[0]?.toLanguageTag().orEmpty()
        val content = UnifiedNotificationFormatter.format(snapshot, loadLabels(localized))
        val signature = "$localeTag|${content.title}|${content.expandedText}|${content.actions.joinToString { it.label }}"
        if (!force && signature == lastSignature) return
        runCatching {
            val nm = app.getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIFICATION_ID, buildNotification(app))
        }
    }

    /**
     * Safely detaches this service from the shared notification if another foreground service
     * is still running, or removes it completely if this was the last active foreground service.
     */
    fun detachOrRemoveForeground(service: Service, stillActive: Boolean) {
        if (stillActive) {
            runCatching {
                ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_DETACH)
            }
            refreshIfActive(service, force = true)
            // Re-assert FGS ownership on one surviving service so HyperOS/OEMs preserve ONGOING state.
            rebindCallbacks.values.firstOrNull()?.let { rebind ->
                runCatching { rebind() }
            }
        } else {
            lastSignature = null
            runCatching {
                ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            cancel(service)
        }
    }

    fun cancel(context: Context) {
        lastSignature = null
        runCatching {
            val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
            nm.cancel(NOTIFICATION_ID)
        }
    }

    /** Clears all active service registrations and cancels the shared notification immediately. */
    fun resetAndCancel(context: Context) {
        synchronized(lock) {
            state = UnifiedNotificationState()
            rebindCallbacks.clear()
            lastSignature = null
        }
        cancel(context)
    }
}
