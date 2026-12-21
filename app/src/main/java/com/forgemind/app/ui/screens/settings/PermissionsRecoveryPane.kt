package com.forgemind.app.ui.screens.settings

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.forgemind.app.R
import com.forgemind.app.accessibility.ForgeAccessibilityService
import com.forgemind.app.setup.LocalAdb
import com.forgemind.app.setup.PermissionAuthPolicy
import com.forgemind.app.setup.PermissionAuthState
import com.forgemind.app.setup.PermissionRecoveryPlan
import com.forgemind.app.setup.PermissionVisualStatus
import com.forgemind.app.setup.SetupGrant
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.AccessibilityDisclosureDialog
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.components.ForgeGroup
import com.forgemind.app.ui.components.ForgeRowDivider
import com.forgemind.app.ui.components.ForgeSwitchRow
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeSpace
import com.forgemind.app.ui.theme.ForgeMindTheme
import com.forgemind.app.ui.theme.ForgeType
import kotlinx.coroutines.launch

@StringRes
internal fun SetupGrant.titleRes(): Int = when (this) {
    SetupGrant.OVERLAY -> R.string.setup_overlay
    SetupGrant.ACCESSIBILITY -> R.string.setup_screen_control
    SetupGrant.SECURE_SETTINGS -> R.string.adb_secure_settings
    SetupGrant.TERMUX_COMMAND -> R.string.adb_termux_commands
    SetupGrant.MICROPHONE -> R.string.setup_microphone
    SetupGrant.NOTIFICATIONS -> R.string.setup_notifications
    SetupGrant.STORAGE -> R.string.setup_storage
    SetupGrant.BATTERY -> R.string.setup_battery
}

@StringRes
internal fun SetupGrant.bodyRes(): Int = when (this) {
    SetupGrant.OVERLAY -> R.string.setup_overlay_body
    SetupGrant.ACCESSIBILITY -> R.string.setup_screen_control_body
    SetupGrant.SECURE_SETTINGS -> R.string.adb_secure_settings
    SetupGrant.TERMUX_COMMAND -> R.string.setup_termux_permission_needed
    SetupGrant.MICROPHONE -> R.string.setup_microphone_body
    SetupGrant.NOTIFICATIONS -> R.string.setup_notifications_body
    SetupGrant.STORAGE -> R.string.setup_storage_body
    SetupGrant.BATTERY -> R.string.setup_battery_body
}

@Composable
internal fun OemDroppedPermissionsBanner(
    droppedCount: Int,
    onClick: () -> Unit
) {
    if (droppedCount <= 0) return
    Surface(
        color = ForgeColors.AccentAmber.copy(alpha = 0.14f),
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.48f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeM)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                FmIcons.Warning,
                contentDescription = null,
                tint = ForgeColors.AccentAmber,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.perm_rec_oem_banner_title_fmt, droppedCount),
                    fontSize = ForgeType.Meta,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.AccentAmber
                )
                Text(
                    text = stringResource(R.string.perm_rec_oem_banner_sub),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextPrimary
                )
            }
            Icon(
                FmIcons.ChevronRight,
                contentDescription = null,
                tint = ForgeColors.AccentAmber,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@StringRes
private fun oemTipResForDevice(manufacturer: String = Build.MANUFACTURER, brand: String = Build.BRAND): Int {
    val vendor = "$manufacturer $brand".lowercase()
    return when {
        "xiaomi" in vendor || "redmi" in vendor || "poco" in vendor -> R.string.perm_rec_oem_tip_xiaomi
        "samsung" in vendor -> R.string.perm_rec_oem_tip_samsung
        "honor" in vendor || "huawei" in vendor -> R.string.perm_rec_oem_tip_huawei
        else -> R.string.perm_rec_oem_tip_generic
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PermissionsRecoveryPane(vm: MainViewModel) {
    val context = LocalContext.current
    val resume = resumeRevision()
    var localRevision by remember { mutableIntStateOf(0) }
    val authState by vm.permissionAuthState.collectAsState()
    val a11yConnected by ForgeAccessibilityService.isConnected.collectAsState()
    val scope = rememberCoroutineScope()

    val adbClient = remember(context) {
        if (Build.VERSION.SDK_INT >= 30) LocalAdb.get(context) else null
    }
    val adbState = adbClient?.state?.collectAsState()?.value

    var showA11yDisclosure by remember { mutableStateOf(false) }
    var guidedActive by remember { mutableStateOf(false) }
    var lastLaunchedGuidedGrant by remember { mutableStateOf<SetupGrant?>(null) }
    var skippedGuidedGrants by remember { mutableStateOf(emptySet<SetupGrant>()) }
    var attemptedRuntimeGrants by remember { mutableStateOf(emptySet<SetupGrant>()) }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        localRevision++
    }

    LaunchedEffect(resume, localRevision, a11yConnected) {
        vm.observeSystemPermissions()
    }
    val plan = remember(resume, localRevision, a11yConnected, authState) {
        PermissionAuthPolicy.buildRecoveryPlan(authState, vm.snapshotSystemPermissions())
    }
    val nextGuidedTarget = remember(plan.droppedBySystem, skippedGuidedGrants) {
        plan.droppedBySystem.firstOrNull { it !in skippedGuidedGrants }
    }

    fun launchRuntimeOrSettings(grant: SetupGrant, permission: String, fallbackIntent: Intent) {
        val act = context.findActivity()
        val permanentlyDenied = grant in attemptedRuntimeGrants &&
            act != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(act, permission)
        if (permanentlyDenied) {
            openSettings(context, vm, fallbackIntent)
        } else {
            attemptedRuntimeGrants = attemptedRuntimeGrants + grant
            runtimePermissionLauncher.launch(permission)
        }
    }

    fun launchGrantFlow(grant: SetupGrant) {
        when (grant) {
            SetupGrant.OVERLAY -> openSettings(
                context,
                vm,
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
            )
            SetupGrant.BATTERY -> openSettings(
                context,
                vm,
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            )
            SetupGrant.ACCESSIBILITY -> {
                if (a11yConnected) {
                    ForgeAccessibilityService.openAccessibilitySettings(context)
                } else {
                    showA11yDisclosure = true
                }
            }
            SetupGrant.TERMUX_COMMAND -> {
                launchRuntimeOrSettings(grant, "com.termux.permission.RUN_COMMAND", appSettings(context))
            }
            SetupGrant.MICROPHONE -> {
                launchRuntimeOrSettings(grant, Manifest.permission.RECORD_AUDIO, appSettings(context))
            }
            SetupGrant.NOTIFICATIONS -> {
                val notifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    launchRuntimeOrSettings(grant, Manifest.permission.POST_NOTIFICATIONS, notifIntent)
                } else {
                    openSettings(context, vm, notifIntent)
                }
            }
            SetupGrant.STORAGE -> {
                if (Build.VERSION.SDK_INT >= 30) {
                    openSettings(
                        context,
                        vm,
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                    )
                }
            }
            SetupGrant.SECURE_SETTINGS -> {
                openSettings(context, vm, appSettings(context))
            }
        }
    }

    // Auto-advance Guided Recovery when returning from Android Settings (ON_RESUME)
    LaunchedEffect(resume, localRevision, guidedActive, nextGuidedTarget) {
        if (!guidedActive) return@LaunchedEffect
        val next = nextGuidedTarget
        if (next == null) {
            guidedActive = false
            lastLaunchedGuidedGrant = null
            skippedGuidedGrants = emptySet()
            return@LaunchedEffect
        }
        // Only auto-open the next screen if we progressed past the previous grant (avoid infinite loop if user pressed Back)
        if (lastLaunchedGuidedGrant != null && next != lastLaunchedGuidedGrant) {
            lastLaunchedGuidedGrant = next
            launchGrantFlow(next)
        }
    }

    if (showA11yDisclosure) {
        AccessibilityDisclosureDialog(
            onAccept = {
                showA11yDisclosure = false
                vm.recordAccessibilityDisclosureAccepted()
                ForgeAccessibilityService.openAccessibilitySettings(context)
            },
            onDecline = {
                showA11yDisclosure = false
                guidedActive = false
                lastLaunchedGuidedGrant = null
            }
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(ForgeSpace.S)) {
        PermissionsRecoveryHeaderAndList(
            authState = authState,
            plan = plan,
            guidedActive = guidedActive,
            canQuickAdbRestore = Build.VERSION.SDK_INT >= 30 && adbState?.paired == true && plan.eligibleForAdbRecovery.isNotEmpty() && adbState.busy.not(),
            onStartGuided = {
                skippedGuidedGrants = emptySet()
                val first = plan.nextGuidedGrant ?: return@PermissionsRecoveryHeaderAndList
                guidedActive = true
                lastLaunchedGuidedGrant = first
                launchGrantFlow(first)
            },
            onSkipGuided = {
                val current = lastLaunchedGuidedGrant ?: nextGuidedTarget ?: return@PermissionsRecoveryHeaderAndList
                val nextSkipped = skippedGuidedGrants + current
                skippedGuidedGrants = nextSkipped
                val next = plan.droppedBySystem.firstOrNull { it !in nextSkipped }
                if (next == null) {
                    guidedActive = false
                    lastLaunchedGuidedGrant = null
                    skippedGuidedGrants = emptySet()
                } else {
                    lastLaunchedGuidedGrant = next
                    launchGrantFlow(next)
                }
            },
            onStopGuided = {
                guidedActive = false
                lastLaunchedGuidedGrant = null
                skippedGuidedGrants = emptySet()
            },
            onQuickAdbRestore = {
                val client = adbClient ?: return@PermissionsRecoveryHeaderAndList
                val targets = plan.eligibleForAdbRecovery
                if (targets.isEmpty()) return@PermissionsRecoveryHeaderAndList
                scope.launch {
                    val ok = client.state.value.connected || client.connect()
                    if (!ok) {
                        vm.showToast(context.getString(R.string.perm_rec_adb_restore_failed))
                        return@launch
                    }
                    try {
                        client.grant(targets)
                    } finally {
                        client.disconnect()
                    }
                    val after = vm.observeSystemPermissions()
                    val restored = (plan.droppedBySystem.size - after.droppedBySystem.size).coerceAtLeast(0)
                    val summary = context.getString(R.string.conn_diag_adb_restored_fmt, restored, plan.droppedBySystem.size)
                    vm.recordPermissionRecoveryOutcome(summary)
                    vm.showToast(summary)
                    localRevision++
                }
            },
            onGrantClick = { grant -> launchGrantFlow(grant) },
            onOpenAppSettings = { openSettings(context, vm, appSettings(context)) },
            onDismissDropped = { grant ->
                vm.forgetManualPermissionAuthorization(grant)
                localRevision++
            },
            onToggleAutoAdb = { enabled -> vm.setAutoRecoverViaAdbEnabled(enabled) }
        )

        if (Build.VERSION.SDK_INT >= 30) {
            LocalAdbSetupCard(
                permissionAuthState = authState,
                onRequestA11yDisclosure = { showA11yDisclosure = true },
                onGrantsUpdated = { localRevision++ }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PermissionsRecoveryHeaderAndList(
    authState: PermissionAuthState,
    plan: PermissionRecoveryPlan,
    guidedActive: Boolean,
    canQuickAdbRestore: Boolean,
    onStartGuided: () -> Unit,
    onStopGuided: () -> Unit,
    onQuickAdbRestore: () -> Unit,
    onGrantClick: (SetupGrant) -> Unit,
    onSkipGuided: () -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
    onDismissDropped: (SetupGrant) -> Unit = {},
    onToggleAutoAdb: (Boolean) -> Unit
) {
    var oemTipsExpanded by rememberSaveable { mutableStateOf(false) }
    val deviceLabel = remember {
        Build.MANUFACTURER.orEmpty().trim().replaceFirstChar { it.uppercase() }.ifBlank { "Android" }
    }
    Column(verticalArrangement = Arrangement.spacedBy(ForgeSpace.S)) {
        // Policy clarity card ("manual first, automated recovery afterwards")
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeM,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.perm_rec_manual_first_note),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    lineHeight = 16.sp
                )
                if (authState.lastRecoverySummary.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.perm_rec_last_recovery_fmt, authState.lastRecoverySummary),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentText,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Collapsible OEM-specific recovery tips (HyperOS/MIUI, One UI, MagicOS, Android 13+ Restricted Settings)
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeM,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .clip(ForgeRadius.ShapeM)
                .clickable { oemTipsExpanded = !oemTipsExpanded }
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.perm_rec_oem_tips_title, deviceLabel),
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.Medium,
                        color = ForgeColors.TextPrimary
                    )
                    Icon(
                        imageVector = if (oemTipsExpanded) FmIcons.ChevronUp else FmIcons.ChevronDown,
                        contentDescription = null,
                        tint = ForgeColors.TextTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (oemTipsExpanded) {
                    Text(
                        text = stringResource(oemTipResForDevice()),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary,
                        lineHeight = 16.sp
                    )
                    TextButton(
                        onClick = onOpenAppSettings,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(stringResource(R.string.setup_app_settings), fontSize = ForgeType.Caption)
                    }
                }
            }
        }

        // Recovery status / action banner
        if (plan.droppedBySystem.isNotEmpty()) {
            Surface(
                color = ForgeColors.AccentAmber.copy(alpha = 0.13f),
                shape = ForgeRadius.ShapeM,
                border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.perm_rec_oem_banner_title_fmt, plan.droppedBySystem.size),
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.AccentAmber
                    )
                    if (guidedActive) {
                        Text(
                            text = stringResource(R.string.perm_rec_guided_active_fmt, plan.droppedBySystem.size),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextPrimary,
                            lineHeight = 16.sp
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = onStartGuided,
                            shape = ForgeRadius.ShapeS,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ForgeColors.AccentFill,
                                contentColor = ForgeColors.contentOn(ForgeColors.AccentFill)
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                stringResource(R.string.perm_rec_guided_btn_fmt, plan.droppedBySystem.size),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (guidedActive) {
                            OutlinedButton(
                                onClick = onSkipGuided,
                                shape = ForgeRadius.ShapeS,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(stringResource(R.string.perm_rec_guided_skip), fontSize = ForgeType.Caption)
                            }
                            OutlinedButton(
                                onClick = onStopGuided,
                                shape = ForgeRadius.ShapeS,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(stringResource(R.string.perm_rec_guided_stop), fontSize = ForgeType.Caption)
                            }
                        }
                        if (canQuickAdbRestore) {
                            OutlinedButton(
                                onClick = onQuickAdbRestore,
                                shape = ForgeRadius.ShapeS,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    stringResource(R.string.perm_rec_adb_restore_btn_fmt, plan.eligibleForAdbRecovery.size),
                                    fontSize = ForgeType.Caption
                                )
                            }
                        }
                    }
                }
            }
        } else if (authState.authorizedManually.isNotEmpty()) {
            Surface(
                color = ForgeColors.AccentEmerald.copy(alpha = 0.13f),
                shape = ForgeRadius.ShapeM,
                border = BorderStroke(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(FmIcons.CheckCircle, contentDescription = null, tint = ForgeColors.AccentEmerald, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.perm_rec_all_ok),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.Medium,
                        color = ForgeColors.AccentEmerald
                    )
                }
            }
        }

        // Registry list of all user-facing grants
        val visibleGrants = remember {
            PermissionAuthPolicy.USER_FACING_GRANTS.filter {
                it != SetupGrant.STORAGE || Build.VERSION.SDK_INT >= 30
            }
        }
        com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.settings_section_android_permissions)) {
        ForgeGroup {
            visibleGrants.forEachIndexed { index, grant ->
                if (index > 0) ForgeRowDivider()
                val status = PermissionAuthPolicy.statusOf(grant, authState, plan.granted)
                val (badgeLabel, badgeTint) = when (status) {
                    PermissionVisualStatus.GRANTED -> stringResource(R.string.perm_rec_status_active) to ForgeColors.AccentEmerald
                    PermissionVisualStatus.DROPPED_BY_SYSTEM -> stringResource(R.string.perm_rec_status_dropped) to ForgeColors.AccentAmber
                    PermissionVisualStatus.NOT_YET_AUTHORIZED -> stringResource(R.string.perm_rec_status_never) to ForgeColors.TextTertiary
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onGrantClick(grant) }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(grant.titleRes()),
                            fontSize = ForgeType.Body,
                            fontWeight = FontWeight.Medium,
                            color = ForgeColors.TextPrimary
                        )
                        Text(
                            text = stringResource(grant.bodyRes()),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary,
                            lineHeight = 15.sp
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ForgeBadge(badgeLabel, badgeTint)
                        if (status != PermissionVisualStatus.GRANTED) {
                            Text(
                                text = stringResource(R.string.perm_rec_grant_action),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.AccentText
                            )
                        }
                        if (status == PermissionVisualStatus.DROPPED_BY_SYSTEM) {
                            Text(
                                text = stringResource(R.string.perm_rec_dismiss_action),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextTertiary,
                                modifier = Modifier
                                    .clip(ForgeRadius.ShapeXS)
                                    .clickable { onDismissDropped(grant) }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
        }

        // Opt-in toggle for auto-restoring previously authorized grants via Local ADB
        if (Build.VERSION.SDK_INT >= 30) {
            ForgeGroup {
                ForgeSwitchRow(
                    title = stringResource(R.string.perm_rec_auto_adb_title),
                    subtitle = stringResource(R.string.perm_rec_auto_adb_sub),
                    checked = authState.autoRecoverViaAdbEnabled,
                    onCheckedChange = onToggleAutoAdb
                )
            }
        }
    }
}

@Preview(name = "Permissions & OEM Recovery", locale = "ru", showBackground = true, backgroundColor = 0xFF0E0F11, widthDp = 390)
@Composable
private fun PreviewPermissionsRecoveryPane() {
    ForgeMindTheme {
        val state = PermissionAuthState(
            authorizedManually = setOf(
                SetupGrant.OVERLAY,
                SetupGrant.ACCESSIBILITY,
                SetupGrant.BATTERY,
                SetupGrant.TERMUX_COMMAND,
                SetupGrant.MICROPHONE
            ),
            accessibilityDisclosureAcceptedAtMs = 1_700_000_000_000L,
            autoRecoverViaAdbEnabled = true
        )
        val granted = setOf(SetupGrant.OVERLAY, SetupGrant.TERMUX_COMMAND, SetupGrant.MICROPHONE)
        val plan = PermissionAuthPolicy.buildRecoveryPlan(state, granted)
        Box(Modifier.background(ForgeColors.BgDeep).padding(16.dp)) {
            PermissionsRecoveryHeaderAndList(
                authState = state,
                plan = plan,
                guidedActive = false,
                canQuickAdbRestore = true,
                onStartGuided = {},
                onStopGuided = {},
                onQuickAdbRestore = {},
                onGrantClick = {},
                onToggleAutoAdb = {}
            )
        }
    }
}
