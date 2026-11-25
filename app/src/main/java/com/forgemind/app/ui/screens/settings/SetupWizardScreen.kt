package com.forgemind.app.ui.screens.settings

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.forgemind.app.R
import com.forgemind.app.accessibility.ForgeAccessibilityService
import com.forgemind.app.data.model.AppInterfaceMode
import com.forgemind.app.i18n.AppLanguage
import com.forgemind.app.setup.SetupMode
import com.forgemind.app.setup.SetupStep
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.screens.chat.SemanticModelDialog
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType

@StringRes
private fun SetupStep.title(): Int = when (this) {
    SetupStep.WELCOME -> R.string.setup_welcome
    SetupStep.MODELS -> R.string.settings_tab_providers
    SetupStep.ENVIRONMENT -> R.string.settings_tab_envs
    SetupStep.PERMISSIONS -> R.string.setup_permissions
    SetupStep.MCP -> R.string.settings_tab_mcp
    SetupStep.VOICE -> R.string.settings_tab_voice
    SetupStep.AGENT -> R.string.settings_tab_agent_web
    SetupStep.APPEARANCE -> R.string.settings_group_appearance
    SetupStep.REVIEW -> R.string.setup_review
}

@StringRes
private fun SetupStep.description(): Int = when (this) {
    SetupStep.WELCOME -> R.string.setup_welcome_body
    SetupStep.MODELS -> R.string.setup_models_body
    SetupStep.ENVIRONMENT -> R.string.setup_environment_body
    SetupStep.PERMISSIONS -> R.string.setup_permissions_body
    SetupStep.MCP -> R.string.setup_mcp_body
    SetupStep.VOICE -> R.string.setup_voice_body
    SetupStep.AGENT -> R.string.setup_agent_body
    SetupStep.APPEARANCE -> R.string.setup_appearance_body
    SetupStep.REVIEW -> R.string.setup_review_body
}

@Composable
fun SetupWizardScreen(
    vm: MainViewModel,
    onPickSafFolder: () -> Unit,
    onExportZip: () -> Unit,
    onImportZip: () -> Unit,
    onLanguageChanged: () -> Unit,
    onFinished: () -> Unit = {}
) {
    val progress by vm.setupWizard.progress.collectAsState()
    val transferBusy by vm.settingsTransferBusy.collectAsState()
    val edgeCfg by vm.edgeWorkspaceConfig.collectAsState()
    val step = progress.step
    val steps = SetupStep.entries
    val index = steps.indexOf(step)
    var returnToReview by remember { mutableStateOf(false) }
    var runButtonsTutorialAfterFinish by remember {
        mutableStateOf(edgeCfg.interfaceMode != AppInterfaceMode.CLASSIC)
    }

    // Logical trigger: automatically ON for Buttons-only or Both, automatically OFF for Classic
    LaunchedEffect(edgeCfg.interfaceMode) {
        runButtonsTutorialAfterFinish = edgeCfg.interfaceMode != AppInterfaceMode.CLASSIC
    }

    fun finishWizard(completed: Boolean) {
        val cfg = vm.edgeWorkspaceConfig.value
        val shouldShowTutorial = completed &&
            cfg.interfaceMode != AppInterfaceMode.CLASSIC &&
            runButtonsTutorialAfterFinish
        if (shouldShowTutorial) {
            // Arm before closing wizard so EdgeWorkspaceActivity never auto-dismisses in between frames
            com.forgemind.app.edge.EdgeWorkspaceBridge.armButtonsTutorial()
            if (cfg.interfaceMode == AppInterfaceMode.BOTH) {
                com.forgemind.app.edge.EdgeWorkspaceBridge.armReopenClassicAfterTutorial()
            } else {
                com.forgemind.app.edge.EdgeWorkspaceBridge.clearReopenClassicAfterTutorial()
            }
        } else {
            com.forgemind.app.edge.EdgeWorkspaceBridge.dismissButtonsTutorial()
            com.forgemind.app.edge.EdgeWorkspaceBridge.clearReopenClassicAfterTutorial()
        }
        if (completed) vm.setupWizard.complete() else vm.setupWizard.defer()
        onFinished()
    }

    BackHandler {
        if (!transferBusy) {
            when {
                returnToReview && step != SetupStep.REVIEW -> {
                    returnToReview = false
                    vm.setupWizard.visit(SetupStep.REVIEW)
                }
                index > 0 -> vm.setupWizard.visit(steps[index - 1])
                else -> finishWizard(completed = false)
            }
        }
    }
    Column(Modifier.fillMaxSize().background(ForgeColors.BgDeep).testTag("setup_wizard")) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    FmIcons.AiSpark,
                    contentDescription = null,
                    tint = ForgeColors.AccentText,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    stringResource(R.string.setup_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = ForgeColors.TextPrimary
                )
            }
            Text(
                stringResource(R.string.setup_step_count, index + 1, steps.size),
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextSecondary
            )
        }
        LinearProgressIndicator(
            progress = { (index + 1f) / steps.size },
            modifier = Modifier.fillMaxWidth(),
            color = ForgeColors.AccentText
        )
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            steps.forEach { target ->
                FilterChip(
                    selected = step == target,
                    enabled = !transferBusy,
                    onClick = {
                        returnToReview = false
                        vm.setupWizard.visit(target)
                    },
                    label = { Text(stringResource(target.title()), fontSize = ForgeType.Caption) }
                )
            }
        }
        if (returnToReview && step != SetupStep.REVIEW) {
            Surface(
                color = ForgeColors.AccentTint,
                border = BorderStroke(1.dp, ForgeColors.AccentText.copy(alpha = 0.45f)),
                shape = ForgeRadius.ShapeM,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(ForgeRadius.ShapeM)
                    .clickable(enabled = !transferBusy) {
                        returnToReview = false
                        vm.setupWizard.visit(SetupStep.REVIEW)
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        FmIcons.Back,
                        contentDescription = null,
                        tint = ForgeColors.AccentText,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.setup_return_to_review_banner),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.AccentText,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        key(step) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(step.title()),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = ForgeColors.TextPrimary
                )
                Text(stringResource(step.description()), color = ForgeColors.TextSecondary)
                if (step !in setOf(SetupStep.WELCOME, SetupStep.PERMISSIONS, SetupStep.REVIEW)) {
                    Text(
                        stringResource(R.string.setup_save_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = ForgeColors.AccentAmber
                    )
                }
                when (step) {
                    SetupStep.WELCOME -> SetupWelcomeStep(
                        vm = vm,
                        progressMode = progress.mode,
                        onLanguageChanged = onLanguageChanged
                    )
                    SetupStep.MODELS -> ProvidersSettingsPane(vm)
                    SetupStep.ENVIRONMENT -> {
                        TermuxSetup(vm)
                        EnvironmentsSettingsPane(vm, onPickSafFolder, showLegacyBridge = false)
                    }
                    SetupStep.PERMISSIONS -> SetupPermissions(vm)
                    SetupStep.MCP -> {
                        SetupPhoneAsMcpBanner(vm)
                        BuiltInMcpHostCard(vm)
                        HorizontalDivider(color = ForgeColors.Divider)
                        McpSettingsPane(vm)
                    }
                    SetupStep.VOICE -> VoiceSettingsPane(vm)
                    SetupStep.AGENT -> {
                        var semanticDialog by remember { mutableStateOf(false) }
                        OutlinedButton(onClick = { semanticDialog = true }) {
                            Text(stringResource(R.string.setup_semantic))
                        }
                        if (semanticDialog) SemanticModelDialog(vm) { semanticDialog = false }
                        AgentPermissionsSettingsPane(vm)
                        WebSearchSettingsPane(vm)
                        AgentContextSettingsPane(vm)
                    }
                    SetupStep.APPEARANCE -> {
                        SetupLanguage(vm, onLanguageChanged)
                        ThemeSettingsPane(vm)
                    }
                    SetupStep.REVIEW -> {
                        SetupReview(vm) { targetStep ->
                            returnToReview = true
                            vm.setupWizard.visit(targetStep)
                        }
                        val buttonsModeActive = edgeCfg.interfaceMode != AppInterfaceMode.CLASSIC
                        Surface(
                            color = ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeM,
                            border = BorderStroke(
                                1.dp,
                                if (buttonsModeActive && runButtonsTutorialAfterFinish) {
                                    ForgeColors.AccentCyan.copy(alpha = 0.50f)
                                } else {
                                    ForgeColors.BorderSubtle
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ForgeRadius.ShapeM)
                                .clickable(enabled = buttonsModeActive) {
                                    runButtonsTutorialAfterFinish = !runButtonsTutorialAfterFinish
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Checkbox(
                                    checked = buttonsModeActive && runButtonsTutorialAfterFinish,
                                    enabled = buttonsModeActive,
                                    onCheckedChange = { runButtonsTutorialAfterFinish = it }
                                )
                                Text(
                                    text = stringResource(R.string.setup_show_buttons_tutorial_on_finish),
                                    fontSize = ForgeType.Meta,
                                    fontWeight = FontWeight.Medium,
                                    color = if (buttonsModeActive) ForgeColors.TextPrimary else ForgeColors.TextTertiary,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = ForgeColors.Divider)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = { finishWizard(completed = false) },
                enabled = !transferBusy,
                modifier = Modifier.testTag("setup_later")
            ) { Text(stringResource(R.string.setup_later)) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (returnToReview && step != SetupStep.REVIEW) {
                    Button(
                        onClick = {
                            returnToReview = false
                            vm.setupWizard.visit(SetupStep.REVIEW)
                        },
                        enabled = !transferBusy,
                        modifier = Modifier.testTag("setup_next")
                    ) {
                        Text(stringResource(R.string.setup_back_to_review))
                    }
                } else {
                    if (index > 0) {
                        TextButton(
                            onClick = { vm.setupWizard.visit(steps[index - 1]) },
                            enabled = !transferBusy
                        ) {
                            Text(stringResource(R.string.action_back))
                        }
                    }
                    Button(
                        onClick = {
                            if (step == SetupStep.REVIEW) {
                                finishWizard(completed = true)
                            } else {
                                vm.setupWizard.visit(steps[index + 1])
                            }
                        },
                        enabled = !transferBusy,
                        modifier = Modifier.testTag("setup_next")
                    ) {
                        Text(stringResource(if (step == SetupStep.REVIEW) R.string.setup_finish else R.string.setup_next))
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupWelcomeStep(
    vm: MainViewModel,
    progressMode: SetupMode,
    onLanguageChanged: () -> Unit
) {
    val context = LocalContext.current
    val resume = resumeRevision()
    val edgeCfg by vm.edgeWorkspaceConfig.collectAsState()
    val canOverlay = remember(resume) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    }

    // 1. Primary question: which interface mode to work in
    Text(
        text = stringResource(R.string.setup_choose_mode_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = ForgeColors.TextPrimary
    )
    Text(
        text = stringResource(R.string.setup_choose_mode_sub),
        style = MaterialTheme.typography.bodySmall,
        color = ForgeColors.TextSecondary
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SetupModeOptionCard(
            title = stringResource(R.string.edge_mode_classic_title),
            description = stringResource(R.string.setup_mode_classic_desc),
            icon = FmIcons.Smartphone,
            accent = ForgeColors.AccentBlue,
            selected = edgeCfg.interfaceMode == AppInterfaceMode.CLASSIC,
            onClick = {
                vm.updateEdgeWorkspaceConfig { it.copy(interfaceMode = AppInterfaceMode.CLASSIC) }
            }
        )
        SetupModeOptionCard(
            title = stringResource(R.string.edge_mode_edge_title),
            description = stringResource(R.string.setup_mode_edge_desc),
            icon = FmIcons.Layers,
            accent = ForgeColors.AccentEmerald,
            selected = edgeCfg.interfaceMode == AppInterfaceMode.EDGE_WIDGETS,
            onClick = {
                vm.updateEdgeWorkspaceConfig {
                    it.copy(interfaceMode = AppInterfaceMode.EDGE_WIDGETS, hideAppOnLaunch = true)
                }
            }
        )
        SetupModeOptionCard(
            title = stringResource(R.string.edge_mode_both_title),
            description = stringResource(R.string.setup_mode_both_desc),
            icon = FmIcons.SplitH,
            accent = ForgeColors.AccentCyan,
            selected = edgeCfg.interfaceMode == AppInterfaceMode.BOTH,
            onClick = {
                vm.updateEdgeWorkspaceConfig { it.copy(interfaceMode = AppInterfaceMode.BOTH) }
            }
        )
    }

    // Immediate overlay permission prompt when Buttons or Both is chosen
    if (edgeCfg.interfaceMode != AppInterfaceMode.CLASSIC) {
        Surface(
            color = if (canOverlay) ForgeColors.AccentEmerald.copy(alpha = 0.12f) else ForgeColors.AccentAmber.copy(alpha = 0.14f),
            shape = ForgeRadius.ShapeM,
            border = BorderStroke(
                1.dp,
                if (canOverlay) ForgeColors.AccentEmerald.copy(alpha = 0.45f) else ForgeColors.AccentAmber.copy(alpha = 0.55f)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (canOverlay) FmIcons.CheckCircle else FmIcons.Warning,
                    contentDescription = null,
                    tint = if (canOverlay) ForgeColors.AccentEmerald else ForgeColors.AccentAmber,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.setup_overlay),
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary
                    )
                    Text(
                        text = stringResource(
                            if (canOverlay) R.string.setup_overlay_ready_short else R.string.setup_overlay_needed_short
                        ),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                }
                if (!canOverlay) {
                    OutlinedButton(
                        onClick = {
                            openSettings(
                                context,
                                vm,
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.setup_configure), fontSize = ForgeType.Caption)
                    }
                }
            }
        }
    }

    HorizontalDivider(color = ForgeColors.Divider)

    Text(
        text = stringResource(R.string.setup_automation_heading),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = ForgeColors.TextPrimary
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SetupMode.entries.forEach { mode ->
            FilterChip(
                selected = progressMode == mode,
                onClick = { vm.setupWizard.mode(mode) },
                label = {
                    Text(
                        stringResource(
                            if (mode == SetupMode.MANUAL) R.string.setup_manual else R.string.setup_automatic
                        )
                    )
                }
            )
        }
    }
    Text(
        stringResource(
            if (progressMode == SetupMode.AUTOMATIC) R.string.setup_automatic_body else R.string.setup_manual_body
        ),
        style = MaterialTheme.typography.bodySmall,
        color = ForgeColors.TextSecondary
    )

    SetupLanguage(vm, onLanguageChanged)
    SettingsTransferControls(vm)
}

@Composable
private fun SetupModeOptionCard(
    title: String,
    description: String,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) accent.copy(alpha = 0.14f) else ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(
            width = if (selected) 1.6.dp else 1.dp,
            color = if (selected) accent else ForgeColors.BorderSubtle
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeM)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(ForgeRadius.ShapeS)
                    .background(accent.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    fontSize = ForgeType.Body,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary
                )
                Text(
                    text = description,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    lineHeight = 16.sp
                )
            }
            if (selected) {
                Icon(
                    FmIcons.CheckCircle,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun SetupPhoneAsMcpBanner(vm: MainViewModel) {
    val host by vm.mcpHostRuntime.collectAsState()
    val a11y by ForgeAccessibilityService.isConnected.collectAsState()
    val context = LocalContext.current
    var showA11yDisclosure by remember { mutableStateOf(false) }

    if (showA11yDisclosure) {
        com.forgemind.app.ui.components.AccessibilityDisclosureDialog(
            onAccept = {
                showA11yDisclosure = false
                ForgeAccessibilityService.openAccessibilitySettings(context)
            },
            onDecline = { showA11yDisclosure = false }
        )
    }

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(
            1.dp,
            if (host.isRunning) ForgeColors.AccentEmerald.copy(alpha = 0.55f) else ForgeColors.AccentText.copy(alpha = 0.4f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(FmIcons.Smartphone, null, tint = ForgeColors.AccentText, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.setup_phone_mcp_title),
                    fontWeight = FontWeight.Bold,
                    color = ForgeColors.TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                SetupStatusPill(
                    ok = host.isRunning,
                    label = stringResource(if (host.isRunning) R.string.setup_running else R.string.setup_not_running)
                )
            }
            Text(
                text = stringResource(R.string.setup_phone_mcp_desc),
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextSecondary,
                lineHeight = 16.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${stringResource(R.string.setup_screen_control)}: ${
                        stringResource(if (a11y) R.string.setup_enabled else R.string.setup_not_enabled)
                    }",
                    fontSize = ForgeType.Caption,
                    color = if (a11y) ForgeColors.AccentEmerald else ForgeColors.AccentAmber
                )
                if (!a11y) {
                    TextButton(
                        onClick = { showA11yDisclosure = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(stringResource(R.string.setup_configure), fontSize = ForgeType.Caption)
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupStatusPill(ok: Boolean, label: String) {
    val tint = if (ok) ForgeColors.AccentEmerald else ForgeColors.AccentAmber
    Surface(
        color = tint.copy(alpha = 0.16f),
        shape = CircleShape,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.45f))
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun SetupLanguage(vm: MainViewModel, onLanguageChanged: () -> Unit) {
    val current by vm.appLanguage.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            val language = AppLanguage.fromCode(current)
            Text(
                stringResource(R.string.settings_language) + ": " +
                    if (language == AppLanguage.SYSTEM) stringResource(R.string.settings_lang_system) else language.displayName
            )
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            AppLanguage.entries.forEach { language ->
                DropdownMenuItem(
                    text = {
                        Text(
                            if (language == AppLanguage.SYSTEM) stringResource(R.string.settings_lang_system)
                            else language.displayName
                        )
                    },
                    onClick = {
                        expanded = false
                        vm.setAppLanguage(language.code)
                        onLanguageChanged()
                    }
                )
            }
        }
    }
}

/** Re-read actual system grants after returning from Android Settings or a permission dialog. */
@Composable
private fun resumeRevision(): Int {
    val owner = LocalLifecycleOwner.current
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return revision
}

private fun openSettings(context: Context, vm: MainViewModel, intent: Intent) {
    runCatching { context.startActivity(intent) }.onFailure {
        vm.showToast(context.getString(R.string.setup_settings_unavailable))
    }
}

private fun appSettings(context: Context, packageName: String = context.packageName) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

@Composable
private fun SetupPermissionCard(
    @StringRes title: Int,
    @StringRes explanation: Int,
    granted: Boolean,
    onOpen: () -> Unit,
    onAppSettings: (() -> Unit)? = null
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ForgeColors.SurfaceCard),
        border = BorderStroke(1.dp, if (granted) ForgeColors.AccentEmerald.copy(alpha = 0.35f) else ForgeColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(title), fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                SetupStatusPill(
                    ok = granted,
                    label = stringResource(if (granted) R.string.setup_enabled else R.string.setup_not_enabled)
                )
            }
            Text(stringResource(explanation), style = MaterialTheme.typography.bodySmall, color = ForgeColors.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpen) { Text(stringResource(R.string.setup_configure)) }
                onAppSettings?.let { action ->
                    TextButton(onClick = action) { Text(stringResource(R.string.setup_app_settings)) }
                }
            }
        }
    }
}

@Composable
private fun SetupPermissions(vm: MainViewModel) {
    val context = LocalContext.current
    val resume = resumeRevision()
    var permissionRevision by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permissionRevision++ }
    val requestBatch = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionRevision++ }
    val progress by vm.setupWizard.progress.collectAsState()
    val connected by ForgeAccessibilityService.isConnected.collectAsState()
    val grants = remember(resume, permissionRevision) {
        listOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            NotificationManagerCompat.from(context).areNotificationsEnabled(),
            Settings.canDrawOverlays(context),
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName),
            Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
        )
    }
    val details = { openSettings(context, vm, appSettings(context)) }
    if (progress.mode == SetupMode.AUTOMATIC) {
        LocalAdbSetupCard()
        Text(stringResource(R.string.setup_auto_permissions), color = ForgeColors.TextSecondary)
        Button(
            onClick = {
                val missing = buildList {
                    if (!grants[0]) add(Manifest.permission.RECORD_AUDIO)
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED
                    ) add(Manifest.permission.POST_NOTIFICATIONS)
                }
                if (missing.isNotEmpty()) requestBatch.launch(missing.toTypedArray())
            },
            enabled = !grants[0] || (Build.VERSION.SDK_INT >= 33 && !grants[1])
        ) {
            Text(stringResource(R.string.setup_request_basic_permissions))
        }
    }
    var showA11yDisclosure by remember { mutableStateOf(false) }
    if (showA11yDisclosure) {
        com.forgemind.app.ui.components.AccessibilityDisclosureDialog(
            onAccept = {
                showA11yDisclosure = false
                ForgeAccessibilityService.openAccessibilitySettings(context)
            },
            onDecline = { showA11yDisclosure = false }
        )
    }
    SetupPermissionCard(
        R.string.setup_overlay,
        R.string.setup_overlay_body,
        grants[2],
        {
            openSettings(context, vm, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
        },
        details
    )
    SetupPermissionCard(
        R.string.setup_battery,
        R.string.setup_battery_body,
        grants[3],
        { openSettings(context, vm, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
        details
    )
    SetupPermissionCard(
        R.string.setup_screen_control,
        R.string.setup_screen_control_body,
        connected,
        { if (connected) ForgeAccessibilityService.openAccessibilitySettings(context) else showA11yDisclosure = true }
    )
    SetupPermissionCard(
        R.string.setup_notifications,
        R.string.setup_notifications_body,
        grants[1],
        {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            else openSettings(
                context,
                vm,
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            )
        }
    )
    SetupPermissionCard(
        R.string.setup_microphone,
        R.string.setup_microphone_body,
        grants[0],
        { launcher.launch(Manifest.permission.RECORD_AUDIO) },
        details
    )
    if (Build.VERSION.SDK_INT >= 30) {
        SetupPermissionCard(
            R.string.setup_storage,
            R.string.setup_storage_body,
            grants[4],
            {
                openSettings(
                    context,
                    vm,
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                )
            },
            details
        )
    }
}

@Composable
private fun TermuxSetup(vm: MainViewModel) {
    val context = LocalContext.current
    val resume = resumeRevision()
    var revision by remember { mutableIntStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    val installed = remember(resume) { runCatching { context.packageManager.getPackageInfo("com.termux", 0) }.isSuccess }
    val granted = remember(resume, revision) { vm.isTermuxIntentReady() }
    val bridgeReady = remember(resume, revision) { vm.isTermuxBridgeReady() }
    val progress by vm.setupWizard.progress.collectAsState()
    val preparing by vm.setupPreparingTermux.collectAsState()
    val preparationResult by vm.setupTermuxResult.collectAsState()
    LaunchedEffect(progress.mode, installed, granted) {
        if (progress.mode == SetupMode.AUTOMATIC && installed && granted && !vm.setupWizard.preparationAttempted) {
            vm.prepareTermuxForSetup()
        }
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = ForgeColors.SurfaceCard),
        border = BorderStroke(
            1.dp,
            if (bridgeReady || granted) ForgeColors.AccentEmerald.copy(alpha = 0.4f) else ForgeColors.BorderSubtle
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Termux", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                SetupStatusPill(
                    ok = bridgeReady || (installed && granted),
                    label = when {
                        bridgeReady -> stringResource(R.string.setup_termux_bridge_ready)
                        installed && granted -> stringResource(R.string.setup_enabled)
                        installed -> stringResource(R.string.setup_not_enabled)
                        else -> stringResource(R.string.setup_not_installed)
                    }
                )
            }
            Text(stringResource(if (installed) R.string.setup_termux_present else R.string.setup_termux_missing))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val fallbackUrl = if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) {
                        "https://termux.dev/"
                    } else {
                        "https://github.com/termux/termux-app#installation"
                    }
                    val intent = context.packageManager.getLaunchIntentForPackage("com.termux")
                        ?: Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl))
                    openSettings(context, vm, intent)
                }) { Text(stringResource(if (installed) R.string.setup_open_termux else R.string.setup_get_termux)) }
                if (installed) {
                    OutlinedButton(onClick = {
                        vm.refreshConnectionIndicators()
                        revision++
                    }) {
                        Text(stringResource(R.string.setup_check_connection))
                    }
                }
            }
            if (installed) {
                Text(
                    stringResource(if (granted) R.string.setup_termux_granted else R.string.setup_termux_permission_needed),
                    color = if (granted) ForgeColors.AccentEmerald else ForgeColors.AccentAmber,
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { request.launch("com.termux.permission.RUN_COMMAND") }) {
                        Text(stringResource(R.string.setup_termux_grant))
                    }
                    TextButton(onClick = { openSettings(context, vm, appSettings(context)) }) {
                        Text(stringResource(R.string.setup_app_settings))
                    }
                }
                Text(stringResource(R.string.setup_termux_external), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(
                        ClipData.newPlainText(
                            "Termux",
                            "mkdir -p ~/.termux && printf '\\nallow-external-apps = true\\n' >> ~/.termux/termux.properties"
                        )
                    )
                    vm.showToast(context.getString(R.string.copied_to_clipboard))
                }) { Text(stringResource(R.string.setup_copy_permission_command)) }
                TextButton(onClick = { openSettings(context, vm, appSettings(context, "com.termux")) }) {
                    Text(stringResource(R.string.setup_termux_background))
                }
                if (progress.mode == SetupMode.AUTOMATIC || !bridgeReady) {
                    Text(stringResource(R.string.daemon_scope), style = MaterialTheme.typography.bodySmall, color = ForgeColors.TextSecondary)
                    if (preparing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    preparationResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (!preparing && preparationResult == null && vm.setupWizard.preparationAttempted) {
                        Text(stringResource(R.string.setup_install_unknown), style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = vm::prepareTermuxForSetup, enabled = granted && !preparing) {
                        Text(stringResource(if (preparing) R.string.setup_preparing else R.string.daemon_prepare))
                    }
                }
            }
        }
    }
}

private data class ReviewCheckRow(
    @StringRes val labelRes: Int,
    val value: String,
    val ready: Boolean,
    val targetStep: SetupStep
)

@Composable
private fun SetupReview(
    vm: MainViewModel,
    onJumpToStep: (SetupStep) -> Unit
) {
    val context = LocalContext.current
    val resume = resumeRevision()
    val edgeCfg by vm.edgeWorkspaceConfig.collectAsState()
    val providers by vm.providerConfigs.collectAsState()
    val activeProvider by vm.activeProviderId.collectAsState()
    val ssh by vm.sshProfiles.collectAsState()
    val connectedSsh by vm.connectedSshProfileIds.collectAsState()
    val servers by vm.mcpServers.collectAsState()
    val host by vm.mcpHostRuntime.collectAsState()
    val saf by vm.safTreeUri.collectAsState()
    val a11y by ForgeAccessibilityService.isConnected.collectAsState()
    val semantic by vm.semanticModelReady.collectAsState()

    val canOverlay = remember(resume) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    }
    val batteryUnrestricted = remember(resume) {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)
    }
    val termuxReady = remember(resume) { vm.isTermuxBridgeReady() || vm.isTermuxIntentReady() }

    val configuredMcp = servers.count { it.enabled }
    val lastSuccessfulMcp = servers.count { it.enabled && it.lastConnectedAt != null && it.lastError.isNullOrBlank() }
    val activeModel = providers[activeProvider]?.modelId.orEmpty()
    val modeLabel = when (edgeCfg.interfaceMode) {
        AppInterfaceMode.CLASSIC -> stringResource(R.string.edge_mode_classic_title)
        AppInterfaceMode.EDGE_WIDGETS -> stringResource(R.string.edge_mode_edge_title)
        AppInterfaceMode.BOTH -> stringResource(R.string.edge_mode_both_title)
    }

    val rows = listOf(
        ReviewCheckRow(
            R.string.settings_tab_edge_workspace,
            modeLabel,
            edgeCfg.interfaceMode == AppInterfaceMode.CLASSIC || canOverlay,
            SetupStep.WELCOME
        ),
        ReviewCheckRow(
            R.string.settings_tab_providers,
            activeModel.ifBlank { stringResource(R.string.setup_not_selected) },
            activeModel.isNotBlank(),
            SetupStep.MODELS
        ),
        ReviewCheckRow(
            R.string.setup_battery,
            stringResource(if (batteryUnrestricted) R.string.setup_enabled else R.string.setup_not_enabled),
            batteryUnrestricted,
            SetupStep.PERMISSIONS
        ),
        ReviewCheckRow(
            R.string.setup_overlay,
            stringResource(if (canOverlay) R.string.setup_enabled else R.string.setup_not_enabled),
            canOverlay,
            SetupStep.PERMISSIONS
        ),
        ReviewCheckRow(
            R.string.settings_tab_envs,
            "${if (termuxReady) "Termux OK" else "Termux —"} · " +
                stringResource(R.string.setup_ssh_summary, ssh.count { it.enabled }, connectedSsh.size),
            termuxReady || connectedSsh.isNotEmpty(),
            SetupStep.ENVIRONMENT
        ),
        ReviewCheckRow(
            R.string.setup_mcp_host,
            stringResource(if (host.isRunning) R.string.setup_running else R.string.setup_not_running),
            host.isRunning,
            SetupStep.MCP
        ),
        ReviewCheckRow(
            R.string.settings_tab_mcp,
            stringResource(R.string.setup_mcp_summary, configuredMcp, lastSuccessfulMcp),
            lastSuccessfulMcp > 0 || host.isRunning,
            SetupStep.MCP
        ),
        ReviewCheckRow(
            R.string.setup_screen_control,
            stringResource(if (a11y) R.string.setup_enabled else R.string.setup_not_enabled),
            a11y,
            SetupStep.PERMISSIONS
        ),
        ReviewCheckRow(
            R.string.setup_folder,
            stringResource(if (saf.isNullOrBlank()) R.string.setup_not_selected else R.string.setup_selected),
            !saf.isNullOrBlank(),
            SetupStep.ENVIRONMENT
        ),
        ReviewCheckRow(
            R.string.setup_semantic,
            stringResource(if (semantic) R.string.setup_installed else R.string.setup_not_installed),
            semantic,
            SetupStep.AGENT
        )
    )

    rows.forEach { row ->
        Card(
            colors = CardDefaults.cardColors(containerColor = ForgeColors.SurfaceCard),
            border = BorderStroke(
                1.dp,
                if (row.ready) ForgeColors.AccentEmerald.copy(alpha = 0.32f) else ForgeColors.BorderSubtle
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clip(ForgeRadius.ShapeM)
                .clickable { onJumpToStep(row.targetStep) }
        ) {
            Row(
                Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (row.ready) FmIcons.CheckCircle else FmIcons.Warning,
                    contentDescription = null,
                    tint = if (row.ready) ForgeColors.AccentEmerald else ForgeColors.AccentAmber,
                    modifier = Modifier.size(18.dp)
                )
                Column(Modifier.weight(1f)) {
                    Text(stringResource(row.labelRes), fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                    Text(row.value, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                }
                Icon(
                    FmIcons.ChevronRight,
                    contentDescription = null,
                    tint = ForgeColors.TextTertiary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
    Text(stringResource(R.string.setup_review_checks), color = ForgeColors.TextSecondary)
}
