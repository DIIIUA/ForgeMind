package com.forgemind.app.setup

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.forgemind.app.R
import com.forgemind.app.accessibility.ForgeAccessibilityService
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.TermuxDaemonApi
import com.forgemind.app.bridge.TermuxPackageInventoryManager
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.db.SshProfileEntity
import com.forgemind.app.data.model.AppInterfaceMode
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.i18n.LocaleHelper
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class ConnectionTarget {
    PERMISSIONS_ADB_RECOVERY,
    TERMUX_HELPER,
    SSH_PROFILES,
    MCP_HOST,
    MCP_CLIENTS,
    SAF_STORAGE,
    OVERLAY_EDGE,
    SCREEN_ACCESSIBILITY
}

enum class ConnectionNodeStatus {
    OK,
    NEEDS_ATTENTION,
    UNCONFIGURED,
    RUNNING,
    ERROR
}

data class ConnectionNodeDiagnostic(
    val target: ConnectionTarget,
    val status: ConnectionNodeStatus,
    val detail: String,
    val fixTab: String? = null,
    val canAutoFix: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class ConnectionShortcut(
    val id: String,
    val title: String,
    val targets: List<ConnectionTarget>,
    val builtIn: Boolean = false,
    val pinned: Boolean = true
)

data class ShortcutRunState(
    val runningShortcutId: String? = null,
    val activeTarget: ConnectionTarget? = null,
    val diagnostics: Map<ConnectionTarget, ConnectionNodeDiagnostic> = emptyMap(),
    val lastSummary: String = "",
    val lastCompletedAtMs: Long? = null
) {
    val isRunning: Boolean get() = runningShortcutId != null
    val okCount: Int get() = diagnostics.values.count { it.status == ConnectionNodeStatus.OK }
    val problemCount: Int get() = diagnostics.values.count {
        it.status == ConnectionNodeStatus.NEEDS_ATTENTION || it.status == ConnectionNodeStatus.ERROR
    }
    val configuredCount: Int get() = diagnostics.values.count { it.status != ConnectionNodeStatus.UNCONFIGURED }
}

interface ConnectionTargetExecutor {
    suspend fun inspect(target: ConnectionTarget): ConnectionNodeDiagnostic
    suspend fun reconnect(target: ConnectionTarget): ConnectionNodeDiagnostic
}

object BuiltInConnectionShortcuts {
    const val ID_ALL_STACK = "builtin_all_stack"
    const val ID_CODING_TERMUX = "builtin_coding_termux"
    const val ID_REMOTE_SERVER = "builtin_remote_server"
    const val ID_SCREEN_EDGE = "builtin_screen_edge"
    const val ID_AFTER_REBOOT = "builtin_after_reboot"

    val ALL: List<ConnectionShortcut> = listOf(
        ConnectionShortcut(
            id = ID_ALL_STACK,
            title = "All Stack",
            targets = listOf(
                ConnectionTarget.PERMISSIONS_ADB_RECOVERY,
                ConnectionTarget.TERMUX_HELPER,
                ConnectionTarget.SSH_PROFILES,
                ConnectionTarget.MCP_HOST,
                ConnectionTarget.MCP_CLIENTS,
                ConnectionTarget.SAF_STORAGE,
                ConnectionTarget.OVERLAY_EDGE,
                ConnectionTarget.SCREEN_ACCESSIBILITY
            ),
            builtIn = true,
            pinned = true
        ),
        ConnectionShortcut(
            id = ID_CODING_TERMUX,
            title = "Termux + SSH + MCP",
            targets = listOf(
                ConnectionTarget.TERMUX_HELPER,
                ConnectionTarget.SSH_PROFILES,
                ConnectionTarget.MCP_HOST,
                ConnectionTarget.MCP_CLIENTS,
                ConnectionTarget.SAF_STORAGE
            ),
            builtIn = true,
            pinned = true
        ),
        ConnectionShortcut(
            id = ID_REMOTE_SERVER,
            title = "SSH + MCP",
            targets = listOf(
                ConnectionTarget.SSH_PROFILES,
                ConnectionTarget.MCP_CLIENTS
            ),
            builtIn = true,
            pinned = true
        ),
        ConnectionShortcut(
            id = ID_SCREEN_EDGE,
            title = "Screen + Edge",
            targets = listOf(
                ConnectionTarget.PERMISSIONS_ADB_RECOVERY,
                ConnectionTarget.OVERLAY_EDGE,
                ConnectionTarget.SCREEN_ACCESSIBILITY
            ),
            builtIn = true,
            pinned = true
        ),
        ConnectionShortcut(
            id = ID_AFTER_REBOOT,
            title = "After Reboot",
            targets = listOf(
                ConnectionTarget.PERMISSIONS_ADB_RECOVERY,
                ConnectionTarget.TERMUX_HELPER,
                ConnectionTarget.SSH_PROFILES,
                ConnectionTarget.MCP_HOST,
                ConnectionTarget.MCP_CLIENTS,
                ConnectionTarget.OVERLAY_EDGE,
                ConnectionTarget.SCREEN_ACCESSIBILITY
            ),
            builtIn = true,
            pinned = true
        )
    )
}

/**
 * Pure runner that executes composite reconnect shortcuts sequentially, preserving user-visible
 * per-target progress and never aborting remaining targets when one target needs user action.
 */
class ConnectionShortcutRunner(
    private val executor: ConnectionTargetExecutor,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(ShortcutRunState())
    val state: StateFlow<ShortcutRunState> = _state.asStateFlow()

    suspend fun inspectTargets(targets: List<ConnectionTarget> = ConnectionTarget.entries): Map<ConnectionTarget, ConnectionNodeDiagnostic> =
        mutex.withLock {
            val map = _state.value.diagnostics.toMutableMap()
            for (target in targets.distinct()) {
                val diag = try {
                    executor.inspect(target)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    ConnectionNodeDiagnostic(
                        target = target,
                        status = ConnectionNodeStatus.ERROR,
                        detail = e.message?.take(160).orEmpty().ifBlank { e.javaClass.simpleName },
                        updatedAtMs = clockMs()
                    )
                }
                map[target] = diag
            }
            _state.value = _state.value.copy(diagnostics = map.toMap())
            map.toMap()
        }

    suspend fun runShortcut(shortcut: ConnectionShortcut): ShortcutRunState = mutex.withLock {
        val uniqueTargets = shortcut.targets.distinct()
        val working = _state.value.diagnostics.toMutableMap()
        val snapshotBefore = working.toMap()
        _state.value = _state.value.copy(
            runningShortcutId = shortcut.id,
            activeTarget = uniqueTargets.firstOrNull()
        )
        try {
            for (target in uniqueTargets) {
                working[target] = working[target]?.copy(status = ConnectionNodeStatus.RUNNING)
                    ?: ConnectionNodeDiagnostic(target, ConnectionNodeStatus.RUNNING, "", updatedAtMs = clockMs())
                _state.value = _state.value.copy(
                    activeTarget = target,
                    diagnostics = working.toMap()
                )
                val result = try {
                    executor.reconnect(target)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    ConnectionNodeDiagnostic(
                        target = target,
                        status = ConnectionNodeStatus.ERROR,
                        detail = e.message?.take(160).orEmpty().ifBlank { e.javaClass.simpleName },
                        updatedAtMs = clockMs()
                    )
                }
                working[target] = result
                _state.value = _state.value.copy(diagnostics = working.toMap())
            }
            val ran = uniqueTargets.mapNotNull { working[it] }
            val ok = ran.count { it.status == ConnectionNodeStatus.OK }
            val issues = ran.count {
                it.status == ConnectionNodeStatus.NEEDS_ATTENTION || it.status == ConnectionNodeStatus.ERROR
            }
            val summary = "${shortcut.title}: $ok OK" + if (issues > 0) " · $issues!" else ""
            val finalState = _state.value.copy(
                runningShortcutId = null,
                activeTarget = null,
                diagnostics = working.toMap(),
                lastSummary = summary,
                lastCompletedAtMs = clockMs()
            )
            _state.value = finalState
            finalState
        } catch (c: CancellationException) {
            val cleaned = working.toMutableMap()
            for ((k, v) in working) {
                if (v.status == ConnectionNodeStatus.RUNNING) {
                    val prev = snapshotBefore[k]
                    if (prev != null) cleaned[k] = prev else cleaned.remove(k)
                }
            }
            _state.value = _state.value.copy(
                runningShortcutId = null,
                activeTarget = null,
                diagnostics = cleaned.toMap()
            )
            throw c
        }
    }

    suspend fun reconnectSingle(
        target: ConnectionTarget,
        displayTitle: String = target.name
    ): ConnectionNodeDiagnostic {
        val shortcut = ConnectionShortcut(
            id = "single_${target.name.lowercase()}",
            title = displayTitle.ifBlank { target.name },
            targets = listOf(target),
            builtIn = false,
            pinned = false
        )
        val result = runShortcut(shortcut)
        return result.diagnostics[target]
            ?: ConnectionNodeDiagnostic(target, ConnectionNodeStatus.ERROR, "Unknown result", updatedAtMs = clockMs())
    }
}

class ConnectionShortcutStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _customShortcuts = MutableStateFlow(loadCustom())
    val customShortcuts: StateFlow<List<ConnectionShortcut>> = _customShortcuts.asStateFlow()

    val allShortcuts: List<ConnectionShortcut>
        get() = BuiltInConnectionShortcuts.ALL + _customShortcuts.value

    private fun loadCustom(): List<ConnectionShortcut> {
        val raw = prefs.getString(KEY_CUSTOM, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<ConnectionShortcut>>(raw) }
            .getOrDefault(emptyList())
            .filter { it.id.isNotBlank() && it.title.isNotBlank() && it.targets.isNotEmpty() }
            .map { it.copy(builtIn = false) }
    }

    private fun saveCustom(list: List<ConnectionShortcut>) {
        prefs.edit().putString(KEY_CUSTOM, json.encodeToString(list)).apply()
        _customShortcuts.value = list
    }

    fun upsertCustom(title: String, targets: List<ConnectionTarget>, pinned: Boolean = true, existingId: String? = null): ConnectionShortcut {
        val cleanTitle = title.trim().take(36)
        require(cleanTitle.isNotEmpty()) { "Shortcut title cannot be blank" }
        val cleanTargets = targets.distinct()
        require(cleanTargets.isNotEmpty()) { "Select at least one target" }
        val id = existingId?.takeIf { it.startsWith("custom_") } ?: ("custom_" + java.util.UUID.randomUUID().toString().take(8))
        val created = ConnectionShortcut(id = id, title = cleanTitle, targets = cleanTargets, builtIn = false, pinned = pinned)
        val next = _customShortcuts.value.filterNot { it.id == id } + created
        saveCustom(next)
        return created
    }

    fun deleteCustom(id: String) {
        if (!id.startsWith("custom_")) return
        saveCustom(_customShortcuts.value.filterNot { it.id == id })
    }

    fun findById(id: String): ConnectionShortcut? = allShortcuts.firstOrNull { it.id == id }

    companion object {
        private const val PREFS_NAME = "forgemind_connection_shortcuts"
        private const val KEY_CUSTOM = "custom_shortcuts_v1"
    }
}

/**
 * Real Android executor wiring composite shortcuts directly to ForgeMind's existing managers.
 * Respects all Termux safety invariants: never kills user sessions or user servers.
 */
class AndroidConnectionTargetExecutor(
    private val context: Context,
    private val db: ForgeMindDatabase,
    private val settingsRepo: SettingsRepository,
    private val termuxBridge: TermuxBridge,
    private val termuxPackageInventory: TermuxPackageInventoryManager,
    private val mcpManager: McpClientManager,
    private val mcpHostServer: ForgeMcpHostServer,
    private val permissionStore: PermissionAuthorizationStore,
    private val appScope: CoroutineScope,
    private val isAgentBusy: () -> Boolean = { false },
    private val editionAccess: com.forgemind.app.license.EditionAccessPolicy = com.forgemind.app.license.EditionAccessPolicy()
) : ConnectionTargetExecutor {

    private fun str(resId: Int, vararg args: Any): String =
        LocaleHelper.wrapContext(context).getString(resId, *args)

    private fun grantLabel(grant: SetupGrant): String = str(
        when (grant) {
            SetupGrant.OVERLAY -> R.string.setup_overlay
            SetupGrant.ACCESSIBILITY -> R.string.setup_screen_control
            SetupGrant.SECURE_SETTINGS -> R.string.adb_secure_settings
            SetupGrant.TERMUX_COMMAND -> R.string.adb_termux_commands
            SetupGrant.MICROPHONE -> R.string.setup_microphone
            SetupGrant.NOTIFICATIONS -> R.string.setup_notifications
            SetupGrant.STORAGE -> R.string.setup_storage
            SetupGrant.BATTERY -> R.string.setup_battery
        }
    )

    override suspend fun inspect(target: ConnectionTarget): ConnectionNodeDiagnostic =
        withContext(Dispatchers.IO) {
            when (target) {
                ConnectionTarget.PERMISSIONS_ADB_RECOVERY -> inspectPermissionsRecovery()
                ConnectionTarget.TERMUX_HELPER -> inspectTermux()
                ConnectionTarget.SSH_PROFILES -> inspectSsh(probe = false)
                ConnectionTarget.MCP_HOST -> inspectMcpHost()
                ConnectionTarget.MCP_CLIENTS -> inspectMcpClients()
                ConnectionTarget.SAF_STORAGE -> inspectSaf()
                ConnectionTarget.OVERLAY_EDGE -> inspectOverlayEdge()
                ConnectionTarget.SCREEN_ACCESSIBILITY -> inspectAccessibility()
            }
        }

    override suspend fun reconnect(target: ConnectionTarget): ConnectionNodeDiagnostic =
        withContext(Dispatchers.IO) {
            when (target) {
                ConnectionTarget.PERMISSIONS_ADB_RECOVERY -> reconnectPermissionsViaAdb()
                ConnectionTarget.TERMUX_HELPER -> reconnectTermux()
                ConnectionTarget.SSH_PROFILES -> inspectSsh(probe = true)
                ConnectionTarget.MCP_HOST -> reconnectMcpHost()
                ConnectionTarget.MCP_CLIENTS -> reconnectMcpClients()
                ConnectionTarget.SAF_STORAGE -> inspectSaf()
                ConnectionTarget.OVERLAY_EDGE -> reconnectOverlayEdge()
                ConnectionTarget.SCREEN_ACCESSIBILITY -> reconnectAccessibility()
            }
        }

    private fun inspectPermissionsRecovery(): ConnectionNodeDiagnostic {
        val plan = permissionStore.observeSystemGrants()
        val auth = permissionStore.state.value
        return when {
            plan.droppedBySystem.isEmpty() && auth.authorizedManually.isEmpty() -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.PERMISSIONS_ADB_RECOVERY,
                status = ConnectionNodeStatus.UNCONFIGURED,
                detail = str(R.string.conn_diag_manual_pending),
                fixTab = "PERMISSIONS_RECOVERY",
                canAutoFix = false
            )
            plan.droppedBySystem.isEmpty() -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.PERMISSIONS_ADB_RECOVERY,
                status = ConnectionNodeStatus.OK,
                detail = str(R.string.conn_diag_perms_ok_fmt, plan.granted.size),
                fixTab = "PERMISSIONS_RECOVERY",
                canAutoFix = false
            )
            else -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.PERMISSIONS_ADB_RECOVERY,
                status = ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = str(
                    R.string.conn_diag_perms_dropped_fmt,
                    plan.droppedBySystem.size,
                    plan.droppedBySystem.joinToString { grantLabel(it) }
                ),
                fixTab = "PERMISSIONS_RECOVERY",
                canAutoFix = Build.VERSION.SDK_INT >= 30 && auth.autoRecoverViaAdbEnabled && LocalAdb.get(context).state.value.paired && plan.eligibleForAdbRecovery.isNotEmpty()
            )
        }
    }

    private suspend fun reconnectPermissionsViaAdb(): ConnectionNodeDiagnostic {
        val plan = permissionStore.observeSystemGrants()
        val auth = permissionStore.state.value
        if (plan.droppedBySystem.isEmpty()) return inspectPermissionsRecovery()
        if (Build.VERSION.SDK_INT < 30 || !auth.autoRecoverViaAdbEnabled) {
            return inspectPermissionsRecovery()
        }
        val adb = LocalAdb.get(context)
        if (!adb.state.value.paired) {
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.PERMISSIONS_ADB_RECOVERY,
                status = ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = str(R.string.conn_diag_adb_not_paired_fmt, plan.droppedBySystem.size),
                fixTab = "PERMISSIONS_RECOVERY",
                canAutoFix = false
            )
        }
        val eligible = plan.eligibleForAdbRecovery
        if (eligible.isEmpty()) return inspectPermissionsRecovery()
        val connected = adb.state.value.connected || adb.connect()
        if (!connected) {
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.PERMISSIONS_ADB_RECOVERY,
                status = ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = str(R.string.conn_diag_adb_unreachable),
                fixTab = "PERMISSIONS_RECOVERY",
                canAutoFix = false
            )
        }
        try {
            adb.grant(eligible)
        } finally {
            adb.disconnect()
        }
        val after = permissionStore.observeSystemGrants()
        val restoredCount = (plan.droppedBySystem.size - after.droppedBySystem.size).coerceAtLeast(0)
        permissionStore.recordRecoveryOutcome(str(R.string.conn_diag_adb_restored_fmt, restoredCount, plan.droppedBySystem.size))
        return inspectPermissionsRecovery()
    }

    private suspend fun inspectTermux(): ConnectionNodeDiagnostic {
        if (!termuxBridge.isTermuxInstalled()) {
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.TERMUX_HELPER,
                status = ConnectionNodeStatus.UNCONFIGURED,
                detail = str(R.string.conn_diag_termux_not_installed),
                fixTab = "TERMUX_SETUP"
            )
        }
        if (!termuxBridge.hasTermuxPermission()) {
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.TERMUX_HELPER,
                status = ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = str(R.string.conn_diag_termux_perm_missing),
                fixTab = "TERMUX_SETUP"
            )
        }
        val configured = TermuxDaemonApi.configured(context)
        val live = termuxBridge.remote.available()
        return when {
            live -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.TERMUX_HELPER,
                status = ConnectionNodeStatus.OK,
                detail = str(R.string.conn_diag_termux_helper_ready_fmt, TermuxHelperSetup.VERSION),
                fixTab = "TERMUX_SETUP",
                canAutoFix = true
            )
            configured -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.TERMUX_HELPER,
                status = ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = str(R.string.conn_diag_termux_helper_stopped),
                fixTab = "TERMUX_SETUP",
                canAutoFix = true
            )
            else -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.TERMUX_HELPER,
                status = ConnectionNodeStatus.UNCONFIGURED,
                detail = str(R.string.conn_diag_termux_helper_unprepared),
                fixTab = "TERMUX_SETUP",
                canAutoFix = true
            )
        }
    }

    private suspend fun reconnectTermux(): ConnectionNodeDiagnostic {
        if (!termuxBridge.isTermuxInstalled() || !termuxBridge.hasTermuxPermission()) {
            return inspectTermux()
        }
        // Strict Termux connect order:
        // Step 1: Install / connect Termux helper once (no redundant second prepare() on failure)
        var prepareFailure: String? = null
        if (!termuxBridge.remote.available()) {
            val prepareRes = runCatching { TermuxHelperSetup.prepare(context) }
            if (prepareRes.isFailure) {
                prepareFailure = prepareRes.exceptionOrNull()?.message
                    ?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
                    ?.take(140)
            }
        }
        // Step 2: Explicit reconnect of RemoteTermuxClient + refresh bridge states
        val connected = termuxBridge.remote.available()
        termuxBridge.refreshConnectionStates()
        if (connected) {
            termuxPackageInventory.refreshAsync(appScope, reason = "shortcut_reconnect", force = true)
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.TERMUX_HELPER,
                status = ConnectionNodeStatus.OK,
                detail = str(R.string.conn_diag_termux_helper_awake_fmt, TermuxHelperSetup.VERSION),
                fixTab = "TERMUX_SETUP",
                canAutoFix = true
            )
        }
        return ConnectionNodeDiagnostic(
            target = ConnectionTarget.TERMUX_HELPER,
            status = ConnectionNodeStatus.NEEDS_ATTENTION,
            detail = prepareFailure ?: str(R.string.conn_diag_termux_helper_no_reply),
            fixTab = "TERMUX_SETUP",
            canAutoFix = true
        )
    }

    private suspend fun inspectSsh(probe: Boolean): ConnectionNodeDiagnostic {
        val rawProfiles = db.sshProfileDao().getAll()
        val remoteBridgeReady = termuxBridge.remote.installed() && termuxBridge.remote.available()
        val helperConfigured = TermuxDaemonApi.configured(context)
        val hasUnified = termuxBridge.hasUnifiedTermux()
        val connectedIds = termuxBridge.connectedProfileIds.value
        val hasConnectedLocalTermux = rawProfiles.any {
            it.id == "default_termux" && it.enabled && it.username.isNotBlank() && it.id in connectedIds
        }
        val profiles = filterEffectiveSshProfiles(
            profiles = rawProfiles,
            helperActiveOrConfigured = remoteBridgeReady || helperConfigured || hasUnified,
            usesRemoteBridge = { id -> remoteBridgeReady && termuxBridge.usesRemoteBridge(id) },
            includeConfiguredLocalTermux = probe || hasConnectedLocalTermux
        )
        if (profiles.isEmpty()) {
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.SSH_PROFILES,
                status = ConnectionNodeStatus.UNCONFIGURED,
                detail = str(R.string.conn_diag_ssh_none),
                fixTab = "ENVIRONMENTS"
            )
        }
        if (probe) {
            // Step 3: SSH test (runs after Termux helper prepare + reconnect)
            runCatching { termuxBridge.ensureLocalTermuxSshdRunning() }
            termuxBridge.refreshConnectionStates()
            termuxBridge.probeEnabledProfilesReachability()
            var okCount = 0
            var lastErr: String? = null
            for (prof in profiles) {
                if (prof.username.isNotBlank()) {
                    val res = termuxBridge.testSshConnection(prof)
                    if (res.isSuccess) {
                        okCount++
                        if (prof.id == "default_termux" || prof.host == "127.0.0.1" || prof.host.equals("localhost", ignoreCase = true)) {
                            termuxPackageInventory.refreshAsync(appScope, reason = "shortcut_ssh_test", force = true)
                        }
                    } else {
                        lastErr = "${prof.name}: ${res.exceptionOrNull()?.message.orEmpty().take(70)}"
                    }
                } else if (lastErr == null) {
                    lastErr = "${prof.name}: ${str(R.string.ssh_user_unset)}"
                }
            }
            return if (okCount == profiles.size) {
                ConnectionNodeDiagnostic(
                    target = ConnectionTarget.SSH_PROFILES,
                    status = ConnectionNodeStatus.OK,
                    detail = str(R.string.conn_diag_ssh_reachable_fmt, okCount, profiles.size),
                    fixTab = "ENVIRONMENTS",
                    canAutoFix = true
                )
            } else {
                ConnectionNodeDiagnostic(
                    target = ConnectionTarget.SSH_PROFILES,
                    status = ConnectionNodeStatus.NEEDS_ATTENTION,
                    detail = lastErr ?: str(R.string.conn_diag_ssh_reachable_fmt, okCount, profiles.size),
                    fixTab = "ENVIRONMENTS",
                    canAutoFix = true
                )
            }
        } else {
            val connected = termuxBridge.connectedProfileIds.value
            val ok = profiles.count { it.id in connected }
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.SSH_PROFILES,
                status = if (ok == profiles.size) ConnectionNodeStatus.OK else ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = str(R.string.conn_diag_ssh_active_fmt, ok, profiles.size),
                fixTab = "ENVIRONMENTS",
                canAutoFix = true
            )
        }
    }

    private fun inspectMcpHost(): ConnectionNodeDiagnostic {
        val cfg = settingsRepo.mcpHostSettings.value
        val rt = mcpHostServer.runtimeState.value
        return when {
            !cfg.enabled -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.MCP_HOST,
                status = ConnectionNodeStatus.UNCONFIGURED,
                detail = str(R.string.conn_diag_mcp_host_disabled),
                fixTab = "MCP_HOST"
            )
            rt.isRunning -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.MCP_HOST,
                status = ConnectionNodeStatus.OK,
                detail = str(R.string.conn_diag_mcp_host_running_fmt, rt.boundPort),
                fixTab = "MCP_HOST",
                canAutoFix = true
            )
            else -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.MCP_HOST,
                status = ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = rt.lastError?.take(100).orEmpty().ifBlank { str(R.string.conn_diag_mcp_host_stopped) },
                fixTab = "MCP_HOST",
                canAutoFix = true
            )
        }
    }

    private fun reconnectMcpHost(): ConnectionNodeDiagnostic {
        val cfg = settingsRepo.mcpHostSettings.value
        if (!cfg.enabled) return inspectMcpHost()
        if (!mcpHostServer.runtimeState.value.isRunning) {
            runCatching { mcpHostServer.applySettings(cfg.copy(enabled = false)) }
            runCatching { mcpHostServer.applySettings(cfg) }
        }
        return inspectMcpHost()
    }

    private suspend fun effectiveEnabledMcpServers(): List<com.forgemind.app.data.db.McpServerEntity> {
        val configured = db.mcpServerDao().getAll().filter { it.enabled }
        val limit = editionAccess.limit(com.forgemind.app.license.WorkspaceCapacity.MCP_CONNECTIONS)
        return if (limit == Int.MAX_VALUE) configured else configured.sortedBy { it.id }.take(limit)
    }

    private suspend fun inspectMcpClients(): ConnectionNodeDiagnostic {
        val enabled = effectiveEnabledMcpServers()
        if (enabled.isEmpty()) {
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.MCP_CLIENTS,
                status = ConnectionNodeStatus.UNCONFIGURED,
                detail = str(R.string.conn_diag_mcp_none),
                fixTab = "MCP"
            )
        }
        val ok = enabled.count { it.lastConnectedAt != null && it.lastError.isNullOrBlank() }
        val firstErr = enabled.firstOrNull { !it.lastError.isNullOrBlank() }
        return ConnectionNodeDiagnostic(
            target = ConnectionTarget.MCP_CLIENTS,
            status = if (ok == enabled.size) ConnectionNodeStatus.OK else ConnectionNodeStatus.NEEDS_ATTENTION,
            detail = if (firstErr != null) {
                "$ok/${enabled.size} · ${firstErr.name}: ${firstErr.lastError.orEmpty().take(64)}"
            } else {
                str(R.string.conn_diag_mcp_ready_fmt, ok, enabled.size)
            },
            fixTab = "MCP",
            canAutoFix = true
        )
    }

    private suspend fun reconnectMcpClients(): ConnectionNodeDiagnostic {
        val enabled = effectiveEnabledMcpServers()
        if (enabled.isEmpty()) return inspectMcpClients()
        val agentBusy = runCatching { isAgentBusy() }.getOrDefault(false)
        var ok = 0
        var preservedWhileBusy = 0
        var firstErr: String? = null
        for (srv in enabled) {
            val looksHealthy = srv.lastConnectedAt != null && srv.lastError.isNullOrBlank()
            if (agentBusy && looksHealthy) {
                ok++
                preservedWhileBusy++
                continue
            }
            mcpManager.resetServerSession(srv.id)
            val res = mcpManager.connectAndDiscover(srv.id)
            if (res.isSuccess) ok++ else if (firstErr == null) {
                firstErr = "${srv.name}: ${res.exceptionOrNull()?.message.orEmpty().take(72)}"
            }
        }
        val detail = when {
            firstErr != null -> firstErr
            preservedWhileBusy > 0 -> str(R.string.conn_diag_mcp_agent_busy_fmt, preservedWhileBusy, enabled.size)
            else -> str(R.string.conn_diag_mcp_connected_fmt, ok, enabled.size)
        }
        return ConnectionNodeDiagnostic(
            target = ConnectionTarget.MCP_CLIENTS,
            status = if (ok == enabled.size) ConnectionNodeStatus.OK else ConnectionNodeStatus.NEEDS_ATTENTION,
            detail = detail,
            fixTab = "MCP",
            canAutoFix = true
        )
    }

    private fun inspectSaf(): ConnectionNodeDiagnostic {
        val uriStr = settingsRepo.safTreeUri.value
        if (uriStr.isNullOrBlank()) {
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.SAF_STORAGE,
                status = ConnectionNodeStatus.UNCONFIGURED,
                detail = str(R.string.conn_diag_saf_none),
                fixTab = "ENVIRONMENTS"
            )
        }
        val persisted = runCatching {
            val targetUri = Uri.parse(uriStr)
            context.contentResolver.persistedUriPermissions.any { it.uri == targetUri && it.isReadPermission }
        }.getOrDefault(false)
        return ConnectionNodeDiagnostic(
            target = ConnectionTarget.SAF_STORAGE,
            status = if (persisted) ConnectionNodeStatus.OK else ConnectionNodeStatus.NEEDS_ATTENTION,
            detail = str(if (persisted) R.string.conn_diag_saf_active else R.string.conn_diag_saf_expired),
            fixTab = "ENVIRONMENTS"
        )
    }

    private fun inspectOverlayEdge(): ConnectionNodeDiagnostic {
        val cfg = settingsRepo.edgeWorkspaceConfig.value
        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        val running = EdgeWorkspaceService.isRunning.value
        return when {
            cfg.interfaceMode == AppInterfaceMode.CLASSIC && !running -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.OVERLAY_EDGE,
                status = if (canOverlay) ConnectionNodeStatus.OK else ConnectionNodeStatus.UNCONFIGURED,
                detail = str(if (canOverlay) R.string.conn_diag_edge_classic_ready else R.string.conn_diag_edge_classic),
                fixTab = "EDGE_WORKSPACE"
            )
            !canOverlay -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.OVERLAY_EDGE,
                status = ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = str(R.string.conn_diag_edge_overlay_needed),
                fixTab = "PERMISSIONS_RECOVERY"
            )
            running -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.OVERLAY_EDGE,
                status = ConnectionNodeStatus.OK,
                detail = str(R.string.conn_diag_edge_running_fmt, cfg.triggers.count { it.enabled }),
                fixTab = "EDGE_WORKSPACE",
                canAutoFix = true
            )
            else -> ConnectionNodeDiagnostic(
                target = ConnectionTarget.OVERLAY_EDGE,
                status = ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = str(R.string.conn_diag_edge_stopped),
                fixTab = "EDGE_WORKSPACE",
                canAutoFix = true
            )
        }
    }

    private suspend fun reconnectOverlayEdge(): ConnectionNodeDiagnostic {
        val cfg = settingsRepo.edgeWorkspaceConfig.value
        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        if (canOverlay && cfg.interfaceMode != AppInterfaceMode.CLASSIC && !EdgeWorkspaceService.isRunning.value) {
            runCatching { EdgeWorkspaceService.start(context) }
            withTimeoutOrNull(2500L) {
                EdgeWorkspaceService.isRunning.first { it }
            }
        }
        return inspectOverlayEdge()
    }

    private fun inspectAccessibility(): ConnectionNodeDiagnostic {
        val connected = ForgeAccessibilityService.isConnected.value
        if (connected) {
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.SCREEN_ACCESSIBILITY,
                status = ConnectionNodeStatus.OK,
                detail = str(R.string.conn_diag_a11y_active),
                fixTab = "SCREEN_CONTROL"
            )
        }
        val listedInSecureSettings = ForgeAccessibilityService.isListedInSecureSettings(context)
        if (listedInSecureSettings) {
            return ConnectionNodeDiagnostic(
                target = ConnectionTarget.SCREEN_ACCESSIBILITY,
                status = ConnectionNodeStatus.NEEDS_ATTENTION,
                detail = str(R.string.conn_diag_a11y_listed_binding),
                fixTab = "SCREEN_CONTROL",
                canAutoFix = true
            )
        }
        val auth = permissionStore.state.value
        val dropped = auth.hasManuallyAuthorized(SetupGrant.ACCESSIBILITY)
        val canAdbRestore = dropped &&
            Build.VERSION.SDK_INT >= 30 &&
            auth.autoRecoverViaAdbEnabled &&
            LocalAdb.get(context).state.value.paired &&
            SetupGrant.ACCESSIBILITY in PermissionAuthPolicy.eligibleForAdbRecovery(setOf(SetupGrant.ACCESSIBILITY), auth)
        return ConnectionNodeDiagnostic(
            target = ConnectionTarget.SCREEN_ACCESSIBILITY,
            status = if (dropped) ConnectionNodeStatus.NEEDS_ATTENTION else ConnectionNodeStatus.UNCONFIGURED,
            detail = str(if (dropped) R.string.conn_diag_a11y_dropped else R.string.conn_diag_a11y_off),
            fixTab = "PERMISSIONS_RECOVERY",
            canAutoFix = canAdbRestore
        )
    }

    private suspend fun reconnectAccessibility(): ConnectionNodeDiagnostic {
        if (!ForgeAccessibilityService.isConnected.value) {
            runCatching { ForgeAccessibilityService.ensureConnectedOrSelfHeal(context) }
        }
        if (!ForgeAccessibilityService.isConnected.value && !ForgeAccessibilityService.isListedInSecureSettings(context)) {
            val auth = permissionStore.state.value
            val eligible = PermissionAuthPolicy.eligibleForAdbRecovery(setOf(SetupGrant.ACCESSIBILITY), auth)
            if (Build.VERSION.SDK_INT >= 30 && auth.autoRecoverViaAdbEnabled && eligible.isNotEmpty()) {
                val adb = LocalAdb.get(context)
                if (adb.state.value.paired && (adb.state.value.connected || adb.connect())) {
                    try {
                        adb.grant(eligible)
                    } finally {
                        adb.disconnect()
                    }
                    runCatching { ForgeAccessibilityService.ensureConnectedOrSelfHeal(context) }
                }
            }
        }
        return inspectAccessibility()
    }

    companion object {
        /**
         * Filters out the default local Termux placeholder profile when it has no SSH username
         * configured (or during passive status checks when Termux Helper handles local shell).
         * During explicit SSH test/reconnect ([includeConfiguredLocalTermux] = true), a configured
         * local Termux SSH profile (with non-blank username) is included so Step 3 (Test SSH) runs.
         */
        internal fun filterEffectiveSshProfiles(
            profiles: List<SshProfileEntity>,
            helperActiveOrConfigured: Boolean,
            usesRemoteBridge: (String) -> Boolean = { false },
            includeConfiguredLocalTermux: Boolean = false
        ): List<SshProfileEntity> = profiles.filter { prof ->
            if (!prof.enabled || prof.host.isBlank()) return@filter false
            val isDefaultLocalTermux = prof.id == "default_termux"
            if (isDefaultLocalTermux) {
                if (prof.username.isBlank()) return@filter false
                if (!includeConfiguredLocalTermux && (helperActiveOrConfigured || usesRemoteBridge(prof.id))) {
                    return@filter false
                }
                return@filter true
            }
            if (usesRemoteBridge(prof.id)) return@filter false
            true
        }
    }
}
