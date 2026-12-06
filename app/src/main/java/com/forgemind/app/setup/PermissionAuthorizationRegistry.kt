package com.forgemind.app.setup

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.forgemind.app.accessibility.ForgeAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Local-only record of permissions that the user explicitly granted manually at least once on this
 * device. Kept outside portable .fms settings so a fresh device always goes through explicit user
 * consent first.
 */
data class PermissionAuthState(
    val authorizedManually: Set<SetupGrant> = emptySet(),
    val accessibilityDisclosureAcceptedAtMs: Long? = null,
    val autoRecoverViaAdbEnabled: Boolean = false,
    val lastRecoveryAtMs: Long? = null,
    val lastRecoverySummary: String = ""
) {
    val hasAccessibilityDisclosure: Boolean
        get() = accessibilityDisclosureAcceptedAtMs != null && accessibilityDisclosureAcceptedAtMs > 0L

    fun hasManuallyAuthorized(grant: SetupGrant): Boolean = grant in authorizedManually
}

enum class PermissionVisualStatus {
    GRANTED,
    DROPPED_BY_SYSTEM,
    NOT_YET_AUTHORIZED
}

data class PermissionRecoveryPlan(
    val granted: Set<SetupGrant>,
    val droppedBySystem: List<SetupGrant>,
    val neverAuthorized: List<SetupGrant>,
    val eligibleForAdbRecovery: Set<SetupGrant>
) {
    val nextGuidedGrant: SetupGrant?
        get() = droppedBySystem.firstOrNull()
}

/**
 * Pure policy implementing "manual first, automated recovery afterwards":
 * 1. Any permission currently observed as granted by Android is recorded as manually authorized.
 * 2. If Android/OEM (e.g. HyperOS/MIUI) later revokes a previously authorized permission, it is
 *    flagged as [PermissionVisualStatus.DROPPED_BY_SYSTEM] for 1-tap Guided Recovery or optional
 *    Local ADB Recovery.
 * 3. Local ADB recovery NEVER grants permissions the user has never manually authorized before.
 *    For [SetupGrant.ACCESSIBILITY], both prior manual authorization AND recorded Prominent
 *    Disclosure acceptance are required.
 */
object PermissionAuthPolicy {
    val GUIDED_ORDER: List<SetupGrant> = listOf(
        SetupGrant.OVERLAY,
        SetupGrant.BATTERY,
        SetupGrant.ACCESSIBILITY,
        SetupGrant.TERMUX_COMMAND,
        SetupGrant.NOTIFICATIONS,
        SetupGrant.MICROPHONE,
        SetupGrant.STORAGE
    )

    /** Grants presented to the user in the manual permission checklist (excludes ADB-only SECURE_SETTINGS). */
    val USER_FACING_GRANTS: List<SetupGrant> = GUIDED_ORDER

    fun observeGranted(
        state: PermissionAuthState,
        currentlyGranted: Set<SetupGrant>,
        nowMs: Long = System.currentTimeMillis()
    ): PermissionAuthState {
        val merged = state.authorizedManually + currentlyGranted
        val disclosureTs = if (SetupGrant.ACCESSIBILITY in currentlyGranted && !state.hasAccessibilityDisclosure) {
            nowMs
        } else {
            state.accessibilityDisclosureAcceptedAtMs
        }
        return if (merged == state.authorizedManually && disclosureTs == state.accessibilityDisclosureAcceptedAtMs) {
            state
        } else {
            state.copy(
                authorizedManually = merged,
                accessibilityDisclosureAcceptedAtMs = disclosureTs
            )
        }
    }

    fun statusOf(
        grant: SetupGrant,
        state: PermissionAuthState,
        currentlyGranted: Set<SetupGrant>
    ): PermissionVisualStatus = when {
        grant in currentlyGranted -> PermissionVisualStatus.GRANTED
        grant in state.authorizedManually -> PermissionVisualStatus.DROPPED_BY_SYSTEM
        else -> PermissionVisualStatus.NOT_YET_AUTHORIZED
    }

    /**
     * Filters [requested] grants down to those allowed for automated Local ADB recovery:
     * - Every user-facing grant must already be in [PermissionAuthState.authorizedManually].
     * - [SetupGrant.ACCESSIBILITY] additionally requires [PermissionAuthState.hasAccessibilityDisclosure].
     * - [SetupGrant.SECURE_SETTINGS] is allowed as a helper grant once the user has manually
     *   authorized Accessibility (and Disclosure) or explicitly authorized SECURE_SETTINGS before.
     */
    fun eligibleForAdbRecovery(
        requested: Set<SetupGrant>,
        state: PermissionAuthState
    ): Set<SetupGrant> = requested.filterTo(linkedSetOf()) { grant ->
        when (grant) {
            SetupGrant.ACCESSIBILITY ->
                grant in state.authorizedManually && state.hasAccessibilityDisclosure
            SetupGrant.SECURE_SETTINGS ->
                grant in state.authorizedManually ||
                    (SetupGrant.ACCESSIBILITY in state.authorizedManually && state.hasAccessibilityDisclosure)
            else -> grant in state.authorizedManually
        }
    }

    fun buildRecoveryPlan(
        state: PermissionAuthState,
        currentlyGranted: Set<SetupGrant>,
        scope: Collection<SetupGrant> = USER_FACING_GRANTS
    ): PermissionRecoveryPlan {
        val ordered = GUIDED_ORDER.filter { it in scope } + scope.filter { it !in GUIDED_ORDER }
        val dropped = ordered.filter { it !in currentlyGranted && it in state.authorizedManually }
        val never = ordered.filter { it !in currentlyGranted && it !in state.authorizedManually }
        val adbEligible = eligibleForAdbRecovery(dropped.toSet(), state)
        return PermissionRecoveryPlan(
            granted = currentlyGranted,
            droppedBySystem = dropped,
            neverAuthorized = never,
            eligibleForAdbRecovery = adbEligible
        )
    }
}

/**
 * Persists [PermissionAuthState] in private device-local preferences (not backed up into .fms).
 */
class PermissionAuthorizationStore(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<PermissionAuthState> = _state.asStateFlow()

    private fun load(): PermissionAuthState {
        val rawSet = prefs.getStringSet(KEY_AUTHORIZED, emptySet()).orEmpty()
        val grants = rawSet.mapNotNull { name -> SetupGrant.entries.firstOrNull { it.name == name } }.toSet()
        val disclosureTs = prefs.getLong(KEY_A11Y_DISCLOSURE_MS, 0L).takeIf { it > 0L }
        return PermissionAuthState(
            authorizedManually = grants,
            accessibilityDisclosureAcceptedAtMs = disclosureTs,
            autoRecoverViaAdbEnabled = prefs.getBoolean(KEY_AUTO_ADB, false),
            lastRecoveryAtMs = prefs.getLong(KEY_LAST_RECOVERY_MS, 0L).takeIf { it > 0L },
            lastRecoverySummary = prefs.getString(KEY_LAST_RECOVERY_SUMMARY, "").orEmpty()
        )
    }

    private fun save(next: PermissionAuthState) {
        prefs.edit()
            .putStringSet(KEY_AUTHORIZED, next.authorizedManually.map { it.name }.toSet())
            .putLong(KEY_A11Y_DISCLOSURE_MS, next.accessibilityDisclosureAcceptedAtMs ?: 0L)
            .putBoolean(KEY_AUTO_ADB, next.autoRecoverViaAdbEnabled)
            .putLong(KEY_LAST_RECOVERY_MS, next.lastRecoveryAtMs ?: 0L)
            .putString(KEY_LAST_RECOVERY_SUMMARY, next.lastRecoverySummary)
            .apply()
        _state.value = next
    }

    fun snapshotCurrentGrants(): Set<SetupGrant> = readSystemGrants(context)

    fun observeSystemGrants(): PermissionRecoveryPlan {
        val current = readSystemGrants(context)
        val updated = PermissionAuthPolicy.observeGranted(_state.value, current)
        if (updated != _state.value) save(updated)
        return PermissionAuthPolicy.buildRecoveryPlan(updated, current)
    }

    fun recordManualAuthorization(grant: SetupGrant) {
        val cur = _state.value
        if (grant in cur.authorizedManually) return
        save(cur.copy(authorizedManually = cur.authorizedManually + grant))
    }

    fun recordAccessibilityDisclosureAccepted(nowMs: Long = System.currentTimeMillis()) {
        save(_state.value.copy(accessibilityDisclosureAcceptedAtMs = nowMs))
    }

    fun setAutoRecoverViaAdbEnabled(enabled: Boolean) {
        save(_state.value.copy(autoRecoverViaAdbEnabled = enabled))
    }

    fun recordRecoveryOutcome(summary: String, nowMs: Long = System.currentTimeMillis()) {
        save(_state.value.copy(lastRecoveryAtMs = nowMs, lastRecoverySummary = summary))
    }

    fun forgetManualAuthorization(grant: SetupGrant) {
        val cur = _state.value
        val nextDisclosure = if (grant == SetupGrant.ACCESSIBILITY) null else cur.accessibilityDisclosureAcceptedAtMs
        save(cur.copy(authorizedManually = cur.authorizedManually - grant, accessibilityDisclosureAcceptedAtMs = nextDisclosure))
    }

    companion object {
        private const val PREFS_NAME = "forgemind_permission_auth"
        private const val KEY_AUTHORIZED = "authorized_manually"
        private const val KEY_A11Y_DISCLOSURE_MS = "a11y_disclosure_accepted_ms"
        private const val KEY_AUTO_ADB = "auto_recover_via_adb"
        private const val KEY_LAST_RECOVERY_MS = "last_recovery_ms"
        private const val KEY_LAST_RECOVERY_SUMMARY = "last_recovery_summary"

        enum class AccessibilityRuntimeState {
            CONNECTED,
            AUTHORIZED_DISCONNECTED,
            DISABLED
        }

        fun accessibilityRuntimeState(
            isServiceConnected: Boolean,
            isListedInSecureSettings: Boolean
        ): AccessibilityRuntimeState = when {
            isServiceConnected -> AccessibilityRuntimeState.CONNECTED
            isListedInSecureSettings -> AccessibilityRuntimeState.AUTHORIZED_DISCONNECTED
            else -> AccessibilityRuntimeState.DISABLED
        }

        fun isAccessibilityAuthorizedBySystem(
            isServiceConnected: Boolean,
            isListedInSecureSettings: Boolean
        ): Boolean = isServiceConnected || isListedInSecureSettings

        fun readSystemGrants(context: Context): Set<SetupGrant> = buildSet {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)) {
                add(SetupGrant.OVERLAY)
            }
            if (isAccessibilityAuthorizedBySystem(
                    isServiceConnected = ForgeAccessibilityService.isConnected.value,
                    isListedInSecureSettings = ForgeAccessibilityService.isListedInSecureSettings(context)
                )
            ) {
                add(SetupGrant.ACCESSIBILITY)
            }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
                add(SetupGrant.SECURE_SETTINGS)
            }
            if (ContextCompat.checkSelfPermission(context, "com.termux.permission.RUN_COMMAND") == PackageManager.PERMISSION_GRANTED) {
                add(SetupGrant.TERMUX_COMMAND)
            }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                add(SetupGrant.MICROPHONE)
            }
            if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                add(SetupGrant.NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()) {
                add(SetupGrant.STORAGE)
            }
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm?.isIgnoringBatteryOptimizations(context.packageName) == true) {
                add(SetupGrant.BATTERY)
            }
        }
    }
}
