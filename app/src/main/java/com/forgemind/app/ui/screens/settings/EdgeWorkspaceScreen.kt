package com.forgemind.app.ui.screens.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.res.stringResource
import com.forgemind.app.R
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Splitscreen
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewColumn
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.forgemind.app.data.model.AppInterfaceMode
import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeModuleType
import com.forgemind.app.data.model.EdgeQuickAction
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.EdgeWorkspaceConfig
import com.forgemind.app.data.model.TriggerCondition
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.data.model.WindowPresentation
import com.forgemind.app.edge.EdgeIconCatalog
import com.forgemind.app.edge.EdgeWorkspaceBridge
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeType
import java.util.UUID
import kotlin.math.roundToInt
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons

private val EDGE_COLOR_SWATCHES = listOf(
    "#2B66DE",
    "#7AA7FF",
    "#43D18C",
    "#F2B33D",
    "#FF6B6B",
    "#A78BFA",
    "#38BDF8",
    "#E6ECF8"
)

private fun parseComposeColor(hex: String, fallback: Color = Color(0xFF7AA7FF)): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)

private fun iconTintFor(fill: Color): Color =
    if (fill.luminance() > 0.62f) Color(0xFF0D0F13) else Color.White

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EdgeWorkspaceSettingsPane(
    vm: MainViewModel,
    onHideToDesktop: () -> Unit = {}
) {
    val context = LocalContext.current
    val config by vm.edgeWorkspaceConfig.collectAsState()
    val serviceRunning by EdgeWorkspaceService.isRunning.collectAsState()
    val pendingEditId by vm.pendingEditEdgeTriggerId.collectAsState()

    var editingTrigger by remember { mutableStateOf<EdgeTriggerConfig?>(null) }
    var isCreatingNew by remember { mutableStateOf(false) }

    LaunchedEffect(pendingEditId, config.triggers) {
        val target = pendingEditId
        if (!target.isNullOrBlank()) {
            config.triggers.firstOrNull { it.id == target }?.let {
                editingTrigger = it
                isCreatingNew = false
            }
            vm.consumePendingEditEdgeTriggerId()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var canDrawOverlays by remember {
        mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    val livePulse = rememberInfiniteTransition(label = "edge_live_pulse")
    val pulseAlpha by livePulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Interface Mode Selector (Graphite Cards)
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(ForgeRadius.ShapeS)
                                .background(ForgeColors.AccentTint)
                                .border(1.dp, ForgeColors.AccentText.copy(alpha = 0.30f), ForgeRadius.ShapeS),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(FmIcons.Layers, contentDescription = null, tint = ForgeColors.AccentText, modifier = Modifier.size(19.dp))
                        }
                        Column {
                            Text(
                                text = "Режим интерфейса",
                                fontSize = ForgeType.Title,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.TextPrimary
                            )
                            Text(
                                text = if (serviceRunning) "Оверлей активен на рабочем столе" else "Классика или невидимые краевые виджеты",
                                fontSize = ForgeType.Caption,
                                color = if (serviceRunning) ForgeColors.AccentEmerald else ForgeColors.TextSecondary
                            )
                        }
                    }

                    if (serviceRunning) {
                        Row(
                            modifier = Modifier
                                .clip(ForgeRadius.ShapeS)
                                .background(ForgeColors.AccentEmerald.copy(alpha = 0.14f))
                                .border(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.35f), ForgeRadius.ShapeS)
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .alpha(pulseAlpha)
                                    .clip(CircleShape)
                                    .background(ForgeColors.AccentEmerald)
                            )
                            Text("LIVE", fontSize = ForgeType.Caption, fontWeight = FontWeight.Bold, color = ForgeColors.AccentEmerald)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    InterfaceModeCard(
                        title = stringResource(R.string.edge_mode_classic_title),
                        subtitle = stringResource(R.string.edge_mode_classic_short),
                        icon = FmIcons.Smartphone,
                        selected = config.interfaceMode == AppInterfaceMode.CLASSIC,
                        onClick = {
                            vm.updateEdgeWorkspaceConfig { it.copy(interfaceMode = AppInterfaceMode.CLASSIC) }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    InterfaceModeCard(
                        title = stringResource(R.string.edge_mode_edge_title),
                        subtitle = stringResource(R.string.edge_mode_edge_short),
                        icon = FmIcons.Layers,
                        selected = config.interfaceMode == AppInterfaceMode.EDGE_WIDGETS,
                        onClick = {
                            vm.updateEdgeWorkspaceConfig { it.copy(interfaceMode = AppInterfaceMode.EDGE_WIDGETS, hideAppOnLaunch = true) }
                            if (!canDrawOverlays) {
                                requestOverlayPermission()
                            } else if (!serviceRunning) {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    InterfaceModeCard(
                        title = stringResource(R.string.edge_mode_both_title),
                        subtitle = stringResource(R.string.edge_mode_both_short),
                        icon = FmIcons.SplitH,
                        selected = config.interfaceMode == AppInterfaceMode.BOTH,
                        onClick = {
                            vm.updateEdgeWorkspaceConfig { it.copy(interfaceMode = AppInterfaceMode.BOTH) }
                            if (!canDrawOverlays) {
                                requestOverlayPermission()
                            } else if (!serviceRunning) {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                OutlinedButton(
                    onClick = {
                        if (!canDrawOverlays) {
                            requestOverlayPermission()
                        } else {
                            if (!serviceRunning) {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                            com.forgemind.app.edge.EdgeWorkspaceBridge.armButtonsTutorial()
                            com.forgemind.app.edge.EdgeWorkspaceBridge.closeAll()
                            com.forgemind.app.edge.EdgeWorkspaceBridge.openButtonsTutorial(context)
                        }
                    },
                    shape = ForgeRadius.ShapeM,
                    border = BorderStroke(1.dp, ForgeColors.AccentCyan.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(FmIcons.Help, contentDescription = null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.edge_tutorial_replay_btn),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.AccentCyan
                    )
                }

                HorizontalDivider(color = ForgeColors.Divider)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Скрывать приложение при запуске", fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                        Text("Сразу оставлять чистый рабочий стол и твои точки у краёв", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    }
                    Switch(
                        checked = config.hideAppOnLaunch,
                        onCheckedChange = { vm.saveEdgeWorkspaceConfig(config.copy(hideAppOnLaunch = it)) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Мультиоконность", fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                        Text("Держать открытыми сразу несколько кастомных окон", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    }
                    Switch(
                        checked = config.allowMultiWindow,
                        onCheckedChange = { vm.saveEdgeWorkspaceConfig(config.copy(allowMultiWindow = it)) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Фиксация раскладки", fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                        Text(
                            if (config.layoutLocked) "Размеры и позиции окон и граней заблокированы"
                            else "Режим настройки активен — можно двигать и менять размеры",
                            fontSize = ForgeType.Caption,
                            color = if (config.layoutLocked) ForgeColors.TextSecondary else ForgeColors.AccentEmerald
                        )
                    }
                    Switch(
                        checked = config.layoutLocked,
                        onCheckedChange = { vm.setEdgeLayoutLocked(it) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Тактильный отклик", fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                        Text("Лёгкая вибрация при нажатиях, свайпах и ресайзе", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    }
                    Switch(
                        checked = config.hapticFeedback,
                        onCheckedChange = { vm.saveEdgeWorkspaceConfig(config.copy(hapticFeedback = it)) }
                    )
                }

                AnimatedVisibility(
                    visible = !canDrawOverlays,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Surface(
                        color = ForgeColors.AccentAmber.copy(alpha = 0.13f),
                        shape = ForgeRadius.ShapeM,
                        border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.48f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Нужно разрешение «Поверх других окон» (на HyperOS/MIUI также включи «Всплывающие окна» в правах приложения).",
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.AccentAmber
                            )
                            OutlinedButton(
                                onClick = { requestOverlayPermission() },
                                shape = ForgeRadius.ShapeS,
                                border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.6f))
                            ) {
                                Text("Выдать разрешение", color = ForgeColors.AccentAmber)
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            if (!canDrawOverlays) {
                                requestOverlayPermission()
                            } else if (serviceRunning) {
                                EdgeWorkspaceService.stop(context)
                            } else {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                        },
                        shape = ForgeRadius.ShapeM,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (serviceRunning) ForgeColors.DangerRed else ForgeColors.AccentFill,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        Icon(
                            if (serviceRunning) FmIcons.Stop else FmIcons.Play,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (serviceRunning) "Остановить" else "Запустить", fontWeight = FontWeight.SemiBold)
                    }
                    AnimatedVisibility(visible = serviceRunning) {
                        OutlinedButton(
                            onClick = { onHideToDesktop() },
                            shape = ForgeRadius.ShapeM,
                            border = BorderStroke(1.dp, ForgeColors.AccentText.copy(alpha = 0.5f)),
                            modifier = Modifier.height(44.dp)
                        ) {
                            Icon(FmIcons.OpenExternal, contentDescription = null, tint = ForgeColors.AccentText, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("На стол", color = ForgeColors.AccentText, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                // Live Edit & Lock button right on the transparent desktop
                OutlinedButton(
                    onClick = {
                        if (!canDrawOverlays) {
                            requestOverlayPermission()
                        } else {
                            vm.updateEdgeWorkspaceConfig { it.copy(layoutLocked = false, buttonsCollapsed = false) }
                            if (!serviceRunning) {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                            val windowIds = config.triggers
                                .filter { it.enabled && it.showEdgeButton && it.quickAction == null }
                                .map { it.id }
                            EdgeWorkspaceBridge.openEditStage(context, windowIds)
                        }
                    },
                    shape = ForgeRadius.ShapeM,
                    border = BorderStroke(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth().height(42.dp)
                ) {
                    Icon(
                        if (config.layoutLocked) FmIcons.LockOpen else FmIcons.Check,
                        contentDescription = null,
                        tint = ForgeColors.AccentEmerald,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Настроить окна и размеры вживую",
                        color = ForgeColors.AccentEmerald,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = ForgeType.Meta
                    )
                }
            }
        }

        // 1.5 AI Streaming Marquee Ticker Card (works in both Classic and Edge modes!)
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, if (config.tickerEnabled) ForgeColors.AccentCyan.copy(alpha = 0.55f) else ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(ForgeRadius.ShapeS)
                                .background(ForgeColors.AccentCyan.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(FmIcons.Ticker, null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(18.dp))
                        }
                        Column {
                            Text("Бегущая строка ИИ", fontSize = ForgeType.Body, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                            Text(
                                "Полоса фиксированной высоты во всю ширину · тап уменьшает шрифт (1–4 строчки)",
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                        }
                    }
                    Switch(
                        checked = config.tickerEnabled,
                        onCheckedChange = { vm.toggleAiTicker() }
                    )
                }

                Text(
                    "Скорость: ${config.tickerSpeedDpPerSec.roundToInt()} · Шрифт: ${config.tickerFontSizeSp.roundToInt()}sp · Прозрачность: ${(config.tickerAlpha * 100).roundToInt()}%",
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                Slider(
                    value = config.tickerSpeedDpPerSec,
                    onValueChange = { vm.saveEdgeWorkspaceConfig(config.copy(tickerSpeedDpPerSec = it)) },
                    valueRange = 20f..100f
                )
                Slider(
                    value = config.tickerAlpha,
                    onValueChange = { vm.saveEdgeWorkspaceConfig(config.copy(tickerAlpha = it)) },
                    valueRange = 0.20f..0.85f
                )

                val hasTickerButton = config.triggers.any { it.quickAction == EdgeQuickAction.TOGGLE_TICKER }
                OutlinedButton(
                    onClick = {
                        val btn = EdgeTriggerConfig(
                            id = UUID.randomUUID().toString(),
                            title = "Бегущая строка ИИ",
                            symbol = "→",
                            iconId = "ticker",
                            anchor = EdgeAnchor.FREE,
                            freeXFraction = 0.86f,
                            freeYFraction = 0.22f,
                            snapToEdge = false,
                            shape = TriggerShape.ROUNDED_SQUARE,
                            widthDp = 36,
                            heightDp = 36,
                            cornerRadiusDp = 12,
                            colorHex = "#38BDF8",
                            borderColorHex = "#BAE6FD",
                            alpha = 0.85f,
                            quickAction = EdgeQuickAction.TOGGLE_TICKER
                        )
                        vm.saveEdgeWorkspaceConfig(config.copy(triggers = config.triggers + btn, layoutLocked = false))
                    },
                    shape = ForgeRadius.ShapeS,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(FmIcons.Add, null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (hasTickerButton) "Добавить ещё кнопку бегущей строки на экран"
                        else "Вынести кнопку бегущей строки на экран",
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentCyan
                    )
                }
            }
        }

        // 2. Interactive Phone Desktop Preview
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Макет рабочего стола",
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary
                    )
                    Text(
                        text = "Тап по точке → правка",
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentText
                    )
                }
                EdgeDesktopMiniPreview(
                    triggers = config.triggers.filter { it.enabled && it.showEdgeButton },
                    isLive = serviceRunning,
                    pulseAlpha = pulseAlpha,
                    onTapTrigger = { trig ->
                        editingTrigger = trig
                        isCreatingNew = false
                    }
                )
                Text(
                    text = "Тап или свайп от края — открыть окно · Перетаскивание — перенести с примагничиванием · Долгий тап — редактор · Уголок — размер · Кнопка в шапке — развернуть.",
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
            }
        }

        // 3. One-Tap Presets (2x2 Icon Cards)
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Готовые раскладки", fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PresetTileButton(
                        icon = FmIcons.Layers,
                        title = "Стандарт",
                        subtitle = "5 граней + строка",
                        accent = ForgeColors.AccentText,
                        onClick = { vm.saveEdgeWorkspaceConfig(config.copy(triggers = EdgeWorkspaceConfig.defaultTriggers())) },
                        modifier = Modifier.weight(1f)
                    )
                    PresetTileButton(
                        icon = FmIcons.Tabs,
                        title = "Чат + Модели",
                        subtitle = "Одно окно, две вкладки",
                        accent = ForgeColors.AccentCyan,
                        onClick = { vm.saveEdgeWorkspaceConfig(EdgeWorkspaceConfig.splitChatModelsPreset(config.interfaceMode)) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PresetTileButton(
                        icon = Icons.Rounded.RadioButtonChecked,
                        title = "Минимал",
                        subtitle = "2 грани",
                        accent = ForgeColors.AccentEmerald,
                        onClick = { vm.saveEdgeWorkspaceConfig(EdgeWorkspaceConfig.minimalPreset(config.interfaceMode)) },
                        modifier = Modifier.weight(1f)
                    )
                    PresetTileButton(
                        icon = FmIcons.Turbo,
                        title = "Командный",
                        subtitle = "7 граней + голос",
                        accent = ForgeColors.AccentAmber,
                        onClick = { vm.saveEdgeWorkspaceConfig(EdgeWorkspaceConfig.commandCenterPreset(config.interfaceMode)) },
                        modifier = Modifier.weight(1f)
                    )
                }
                PresetTileButton(
                    icon = FmIcons.AiSpark,
                    title = "Чистый лист",
                    subtitle = "Собрать все грани и окна с нуля без ограничений",
                    accent = Color(0xFFA78BFA),
                    onClick = { vm.saveEdgeWorkspaceConfig(EdgeWorkspaceConfig.blankPreset(config.interfaceMode)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // 4. Trigger & Window List + Create Button
        val visibleEdgeTriggers = remember(config.triggers) {
            config.triggers.filter { it.showEdgeButton }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Точки и окна (${visibleEdgeTriggers.size})",
                fontSize = ForgeType.Title,
                fontWeight = FontWeight.SemiBold,
                color = ForgeColors.TextPrimary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = {
                        isCreatingNew = true
                        editingTrigger = EdgeTriggerConfig.functionButtonPanelTemplate(visibleEdgeTriggers.size)
                    },
                    shape = ForgeRadius.ShapeM,
                    border = BorderStroke(1.dp, ForgeColors.AccentCyan.copy(alpha = 0.6f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(FmIcons.Grid, contentDescription = null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Кнопки", fontSize = ForgeType.Caption, color = ForgeColors.AccentCyan, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = {
                        isCreatingNew = true
                        editingTrigger = EdgeTriggerConfig(
                            id = UUID.randomUUID().toString(),
                            title = "Новое окно ${visibleEdgeTriggers.size + 1}",
                            symbol = "◆",
                            iconId = "geo_prism",
                            shape = TriggerShape.EDGE_TAB,
                            widthDp = 24,
                            heightDp = 64,
                            cornerRadiusDp = 12,
                            anchor = EdgeAnchor.RIGHT,
                            edgeOffsetFraction = (0.20f + (visibleEdgeTriggers.size % 6) * 0.12f).coerceAtMost(0.88f)
                        )
                    },
                    shape = ForgeRadius.ShapeM,
                    colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentFill, contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(FmIcons.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Создать", fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (visibleEdgeTriggers.isEmpty()) {
            Surface(
                color = ForgeColors.SurfaceCard,
                shape = ForgeRadius.ShapeM,
                border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Пока нет ни одной точки. Нажми «Создать», чтобы добавить свою первую краевую точку и выбрать, какое окно, значок или быструю кнопку она откроет.",
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary,
                    modifier = Modifier.padding(14.dp)
                )
            }
        } else {
            visibleEdgeTriggers.forEach { trig ->
                EdgeTriggerSummaryCard(
                    trigger = trig,
                    onToggleEnabled = { enabled ->
                        if (trig.isMasterDock()) return@EdgeTriggerSummaryCard
                        vm.saveEdgeWorkspaceConfig(
                            config.copy(triggers = config.triggers.map { if (it.id == trig.id) it.copy(enabled = enabled) else it })
                        )
                    },
                    onEdit = {
                        isCreatingNew = false
                        editingTrigger = trig
                    },
                    onDuplicate = {
                        if (trig.isMasterDock()) return@EdgeTriggerSummaryCard
                        val copy = trig.copy(
                            id = UUID.randomUUID().toString(),
                            title = "${trig.title} (копия)",
                            edgeOffsetFraction = (trig.edgeOffsetFraction + 0.1f).coerceAtMost(0.9f)
                        )
                        vm.saveEdgeWorkspaceConfig(config.copy(triggers = config.triggers + copy))
                    },
                    onDelete = {
                        if (trig.isMasterDock()) return@EdgeTriggerSummaryCard
                        vm.saveEdgeWorkspaceConfig(config.copy(triggers = config.triggers.filterNot { it.id == trig.id }))
                    }
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    editingTrigger?.let { target ->
        EdgeTriggerEditorDialog(
            initial = target,
            isNew = isCreatingNew,
            onDismiss = { editingTrigger = null },
            onSave = { saved ->
                val clean = saved.normalized()
                val nextTriggers = if (config.triggers.any { it.id == clean.id }) {
                    config.triggers.map { if (it.id == clean.id) clean else it }
                } else {
                    config.triggers + clean
                }
                vm.saveEdgeWorkspaceConfig(config.copy(triggers = nextTriggers))
                editingTrigger = null
            }
        )
    }
}

@Composable
private fun InterfaceModeCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor by animateColorAsState(
        targetValue = if (selected) ForgeColors.AccentText else ForgeColors.BorderSubtle,
        animationSpec = tween(220),
        label = "mode_border"
    )
    val bgColor by animateColorAsState(
        targetValue = if (selected) ForgeColors.AccentTint else ForgeColors.SurfaceDark,
        animationSpec = tween(220),
        label = "mode_bg"
    )

    Surface(
        color = bgColor,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .clip(ForgeRadius.ShapeM)
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(ForgeRadius.ShapeS)
                        .background(if (selected) ForgeColors.AccentFill else ForgeColors.SurfaceElevated),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = if (selected) Color.White else ForgeColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (selected) {
                    Icon(
                        FmIcons.CheckCircle,
                        contentDescription = null,
                        tint = ForgeColors.AccentText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Column {
                Text(
                    text = title,
                    fontSize = ForgeType.Meta,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PresetTileButton(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = ForgeColors.SurfaceDark,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = modifier
            .clip(ForgeRadius.ShapeM)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(ForgeRadius.ShapeS)
                    .background(accent.copy(alpha = 0.16f))
                    .border(1.dp, accent.copy(alpha = 0.30f), ForgeRadius.ShapeS),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(17.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary, maxLines = 1)
                Text(subtitle, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TriggerBadgeGlyph(
    trigger: EdgeTriggerConfig,
    scaleFactor: Float = 1f,
    modifier: Modifier = Modifier
) {
    val fill = parseComposeColor(trigger.colorHex)
    val borderCol = parseComposeColor(trigger.borderColorHex, Color.White)
    val rDp = (trigger.cornerRadiusDp * scaleFactor).coerceAtLeast(4f).dp
    val shape = when (trigger.shape) {
        TriggerShape.DOT, TriggerShape.RING -> CircleShape
        TriggerShape.DIAMOND -> RoundedCornerShape((4f * scaleFactor).dp)
        TriggerShape.EDGE_SLIM_BAR, TriggerShape.EDGE_TAB, TriggerShape.EDGE_ARC -> when (trigger.anchor) {
            EdgeAnchor.LEFT -> RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = rDp, bottomEnd = rDp)
            EdgeAnchor.RIGHT -> RoundedCornerShape(topStart = rDp, bottomStart = rDp, topEnd = 0.dp, bottomEnd = 0.dp)
            EdgeAnchor.TOP -> RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = rDp, bottomEnd = rDp)
            EdgeAnchor.BOTTOM -> RoundedCornerShape(topStart = rDp, topEnd = rDp, bottomStart = 0.dp, bottomEnd = 0.dp)
            EdgeAnchor.FREE -> RoundedCornerShape(rDp)
        }
        else -> RoundedCornerShape(rDp)
    }
    val w = if (trigger.shape == TriggerShape.BADGE) (88f * scaleFactor).dp else (trigger.widthDp * scaleFactor).coerceIn(5f, 76f).dp
    val h = if (trigger.shape == TriggerShape.BADGE) (30f * scaleFactor).dp else (trigger.heightDp * scaleFactor).coerceIn(5f, 76f).dp
    val isCleanOnly = EdgeIconCatalog.isCleanShapeOnly(trigger)
    val resolvedDrawable = EdgeIconCatalog.resolveTriggerDrawable(trigger)
    val tint = when (trigger.shape) {
        TriggerShape.RING, TriggerShape.BADGE -> fill
        else -> iconTintFor(fill)
    }

    val bgBrush = Brush.verticalGradient(
        colors = when (trigger.shape) {
            TriggerShape.RING -> listOf(ForgeColors.SurfaceDark.copy(alpha = 0.78f), ForgeColors.SurfaceDark.copy(alpha = 0.78f))
            TriggerShape.BADGE -> listOf(ForgeColors.SurfaceElevated, ForgeColors.SurfaceDark)
            else -> listOf(fill.copy(alpha = 1f), fill.copy(alpha = 0.80f))
        }
    )

    Box(
        modifier = modifier
            .size(w, h)
            .rotate(if (trigger.shape == TriggerShape.DIAMOND) 45f else 0f)
            .alpha(trigger.alpha)
            .clip(shape)
            .background(bgBrush)
            .border(
                width = if (trigger.shape == TriggerShape.RING) (2.2f * scaleFactor).coerceAtLeast(1.5f).dp else 1.dp,
                color = if (trigger.shape == TriggerShape.RING || trigger.shape == TriggerShape.BADGE) fill else borderCol.copy(alpha = 0.72f),
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        when {
            isCleanOnly -> {
                val isVert = trigger.heightDp >= trigger.widthDp
                Box(
                    modifier = Modifier
                        .size(
                            width = if (isVert) (2f * scaleFactor).coerceAtLeast(1.5f).dp else (w * 0.45f),
                            height = if (isVert) (h * 0.45f) else (2f * scaleFactor).coerceAtLeast(1.5f).dp
                        )
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.62f))
                )
            }
            trigger.shape == TriggerShape.BADGE -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.padding(horizontal = 5.dp)
                ) {
                    if (resolvedDrawable != null) {
                        Icon(
                            painter = painterResource(resolvedDrawable),
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size((13f * scaleFactor).coerceAtLeast(9f).dp)
                        )
                    } else {
                        Text(trigger.symbol, fontSize = (9f * scaleFactor).sp, color = tint, maxLines = 1)
                    }
                    Text(
                        text = trigger.title,
                        fontSize = (9.5f * scaleFactor).coerceAtLeast(7.5f).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            resolvedDrawable != null -> {
                val iconDp = (minOf(trigger.widthDp, trigger.heightDp) * scaleFactor * 0.66f).coerceIn(10f, 26f).dp
                Icon(
                    painter = painterResource(resolvedDrawable),
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier
                        .size(iconDp)
                        .rotate(if (trigger.shape == TriggerShape.DIAMOND) -45f else 0f)
                )
            }
            else -> {
                Text(
                    text = trigger.symbol,
                    fontSize = (11f * scaleFactor).coerceIn(8f, 16f).sp,
                    color = tint,
                    maxLines = 1,
                    modifier = Modifier.rotate(if (trigger.shape == TriggerShape.DIAMOND) -45f else 0f)
                )
            }
        }
    }
}

@Composable
private fun EdgeDesktopMiniPreview(
    triggers: List<EdgeTriggerConfig>,
    isLive: Boolean,
    pulseAlpha: Float,
    onTapTrigger: (EdgeTriggerConfig) -> Unit
) {
    val wallpaperBrush = Brush.radialGradient(
        colors = listOf(
            ForgeColors.AccentFill.copy(alpha = 0.22f),
            ForgeColors.BgDeep
        )
    )

    BoxWithConstraints(
        modifier = Modifier
            .width(192.dp)
            .height(332.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(wallpaperBrush)
            .border(
                width = 2.dp,
                color = if (isLive) ForgeColors.AccentText.copy(alpha = 0.65f) else ForgeColors.BorderHighlight,
                shape = RoundedCornerShape(28.dp)
            )
    ) {
        val boxW = constraints.maxWidth
        val boxH = constraints.maxHeight

        // Subtle status bar + camera pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("12:00", fontSize = ForgeType.Caption, color = ForgeColors.TextTertiary)
            Box(
                modifier = Modifier
                    .width(26.dp)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.7f))
            )
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .alpha(if (isLive) pulseAlpha else 0.35f)
                    .clip(CircleShape)
                    .background(if (isLive) ForgeColors.AccentEmerald else ForgeColors.TextTertiary)
            )
        }

        // Minimalist app dock silhouette at the bottom
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
                .clip(ForgeRadius.ShapeM)
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            repeat(4) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(ForgeRadius.ShapeXS)
                        .background(Color.White.copy(alpha = 0.10f))
                )
            }
        }

        // Center wallpaper label
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = "Рабочий стол",
                fontSize = ForgeType.Caption,
                fontWeight = FontWeight.Medium,
                color = ForgeColors.TextTertiary.copy(alpha = 0.65f)
            )
            Text(
                text = if (isLive) "Виджеты активны" else "Прозрачный режим",
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextTertiary.copy(alpha = 0.45f)
            )
        }

        triggers.forEach { trig ->
            val scale = 0.62f
            val estPxW = if (trig.shape == TriggerShape.BADGE) 110 else (trig.widthDp * 1.55f).roundToInt().coerceIn(8, 110)
            val estPxH = if (trig.shape == TriggerShape.BADGE) 44 else (trig.heightDp * 1.55f).roundToInt().coerceIn(8, 110)
            val edgeMargin = if (trig.isFlushEdgeShape()) 0 else 6
            val (ox, oy) = when (trig.anchor) {
                EdgeAnchor.LEFT -> edgeMargin to ((boxH - estPxH) * trig.edgeOffsetFraction).roundToInt()
                EdgeAnchor.RIGHT -> (boxW - estPxW - edgeMargin).coerceAtLeast(0) to ((boxH - estPxH) * trig.edgeOffsetFraction).roundToInt()
                EdgeAnchor.TOP -> ((boxW - estPxW) * trig.edgeOffsetFraction).roundToInt() to (if (trig.isFlushEdgeShape()) 2 else 28)
                EdgeAnchor.BOTTOM -> ((boxW - estPxW) * trig.edgeOffsetFraction).roundToInt() to (boxH - estPxH - (if (trig.isFlushEdgeShape()) 2 else 28)).coerceAtLeast(0)
                EdgeAnchor.FREE -> ((boxW - estPxW) * trig.freeXFraction).roundToInt() to ((boxH - estPxH) * trig.freeYFraction).roundToInt()
            }

            TriggerBadgeGlyph(
                trigger = trig,
                scaleFactor = scale,
                modifier = Modifier
                    .offset { IntOffset(ox.coerceIn(0, (boxW - 8).coerceAtLeast(0)), oy.coerceIn(2, (boxH - 12).coerceAtLeast(2))) }
                    .clickable { onTapTrigger(trig) }
            )
        }
    }
}

@Composable
private fun EdgeTriggerSummaryCard(
    trigger: EdgeTriggerConfig,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    val accent = parseComposeColor(trigger.colorHex)
    val contentSummary = if (trigger.quickAction != null) {
        "Действие: ${quickActionTitleRu(trigger.quickAction)}"
    } else {
        trigger.modules.map { moduleTitleRu(it) }.joinToString(" · ")
    }
    val placement = "${anchorTitleRu(trigger.anchor)} · ${shapeTitleRu(trigger.shape)} (${trigger.widthDp}×${trigger.heightDp}dp)"

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, if (trigger.enabled) accent.copy(alpha = 0.42f) else ForgeColors.BorderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeM)
            .clickable { onEdit() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(ForgeRadius.ShapeS)
                    .background(accent.copy(alpha = 0.16f))
                    .border(1.dp, accent.copy(alpha = 0.45f), ForgeRadius.ShapeS),
                contentAlignment = Alignment.Center
            ) {
                val resolvedDrawable = EdgeIconCatalog.resolveTriggerDrawable(trigger)
                if (resolvedDrawable != null) {
                    Icon(painter = painterResource(resolvedDrawable), contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                } else {
                    Text(trigger.symbol, fontSize = ForgeType.Body, color = accent, fontWeight = FontWeight.Bold)
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = trigger.title,
                    fontSize = ForgeType.Body,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = contentSummary,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.AccentText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = placement,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (trigger.isMasterDock()) {
                Surface(
                    color = accent.copy(alpha = 0.16f),
                    shape = ForgeRadius.ShapeXS,
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = stringResource(R.string.edge_master_dock_required_badge),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Edit, contentDescription = "Edit", tint = ForgeColors.TextSecondary, modifier = Modifier.size(17.dp))
                }
            } else {
                Switch(
                    checked = trigger.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.scale(0.84f)
                )
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Edit, contentDescription = "Edit", tint = ForgeColors.TextSecondary, modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = onDuplicate, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Copy, contentDescription = "Duplicate", tint = ForgeColors.TextSecondary, modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Delete, contentDescription = "Delete", tint = ForgeColors.DangerRed, modifier = Modifier.size(17.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EdgeTriggerEditorDialog(
    initial: EdgeTriggerConfig,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (EdgeTriggerConfig) -> Unit
) {
    var draft by remember(initial.id) { mutableStateOf(initial) }
    var isActionMode by remember(initial.id) { mutableStateOf(initial.quickAction != null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ForgeColors.SurfaceCard,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (isNew) "Новое окно / точка" else draft.title.ifBlank { "Настройка точки" },
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        },
        text = {
          // The preview stays pinned above the list, so every change is visible at any scroll depth.
          Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    color = ForgeColors.BgDeep,
                    shape = ForgeRadius.ShapeM,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Превью кнопки и окна", fontSize = ForgeType.Caption, fontWeight = FontWeight.SemiBold, color = ForgeColors.AccentText)
                            Text(
                                text = "${shapeTitleRu(draft.shape)} · ${draft.widthDp}×${draft.heightDp}dp · ${(draft.alpha * 100).roundToInt()}%",
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                        }
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .padding(start = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            TriggerBadgeGlyph(trigger = draft, scaleFactor = 1.0f)
                        }
                        if (!isActionMode) {
                            Spacer(Modifier.width(12.dp))
                            WindowMiniPreview(draft)
                        }
                    }
                }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {

                OutlinedTextField(
                    value = draft.title,
                    onValueChange = { draft = draft.copy(title = it) },
                    label = { Text("Название") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                fun selectIconWithVisibleSize(newIconId: String) {
                    val isThinBar = draft.shape == TriggerShape.EDGE_SLIM_BAR && minOf(draft.widthDp, draft.heightDp) < 20
                    draft = if (isThinBar && newIconId != EdgeIconCatalog.ID_NONE) {
                        val isHoriz = draft.anchor == EdgeAnchor.TOP || draft.anchor == EdgeAnchor.BOTTOM
                        draft.copy(
                            iconId = newIconId,
                            shape = TriggerShape.EDGE_TAB,
                            widthDp = if (isHoriz) draft.widthDp.coerceAtLeast(56) else draft.widthDp.coerceAtLeast(24),
                            heightDp = if (isHoriz) draft.heightDp.coerceAtLeast(24) else draft.heightDp.coerceAtLeast(56)
                        )
                    } else {
                        draft.copy(iconId = newIconId)
                    }
                }

                // Vector Icon Picker: Clean Form + Phone-Native Minimal Glyphs + Semantic Icons + Custom Text
                Text("Символ / значок на экране", fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = draft.iconId == EdgeIconCatalog.ID_NONE,
                        onClick = { draft = draft.copy(iconId = EdgeIconCatalog.ID_NONE) },
                        label = { Text("Чистая форма", fontSize = ForgeType.Caption) }
                    )
                    FilterChip(
                        selected = draft.iconId == EdgeIconCatalog.ID_AUTO,
                        onClick = { selectIconWithVisibleSize(EdgeIconCatalog.ID_AUTO) },
                        label = { Text("Авто", fontSize = ForgeType.Caption) },
                        leadingIcon = {
                            Icon(FmIcons.AiSpark, contentDescription = null, modifier = Modifier.size(15.dp))
                        }
                    )
                    FilterChip(
                        selected = draft.iconId == EdgeIconCatalog.ID_TEXT,
                        onClick = { selectIconWithVisibleSize(EdgeIconCatalog.ID_TEXT) },
                        label = { Text("Свой символ", fontSize = ForgeType.Caption) }
                    )
                }

                Text("Графический минимализм под тему телефона", fontSize = ForgeType.Caption, color = ForgeColors.AccentText, fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EdgeIconCatalog.minimalEntries.forEach { entry ->
                        val isSel = draft.iconId.equals(entry.id, ignoreCase = true)
                        val accent = parseComposeColor(draft.colorHex)
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(ForgeRadius.ShapeS)
                                .background(if (isSel) accent.copy(alpha = 0.24f) else ForgeColors.SurfaceDark)
                                .border(
                                    width = if (isSel) 1.5.dp else 1.dp,
                                    color = if (isSel) accent else ForgeColors.BorderSubtle,
                                    shape = ForgeRadius.ShapeS
                                )
                                .clickable { selectIconWithVisibleSize(entry.id) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(entry.drawableRes),
                                contentDescription = entry.label,
                                tint = if (isSel) accent else ForgeColors.TextSecondary,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                }

                Text("Смысловые значки", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary, fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EdgeIconCatalog.semanticEntries.forEach { entry ->
                        val isSel = draft.iconId.equals(entry.id, ignoreCase = true)
                        val accent = parseComposeColor(draft.colorHex)
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(ForgeRadius.ShapeS)
                                .background(if (isSel) accent.copy(alpha = 0.24f) else ForgeColors.SurfaceDark)
                                .border(
                                    width = if (isSel) 1.5.dp else 1.dp,
                                    color = if (isSel) accent else ForgeColors.BorderSubtle,
                                    shape = ForgeRadius.ShapeS
                                )
                                .clickable { selectIconWithVisibleSize(entry.id) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(entry.drawableRes),
                                contentDescription = entry.label,
                                tint = if (isSel) accent else ForgeColors.TextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = draft.iconId == EdgeIconCatalog.ID_TEXT) {
                    OutlinedTextField(
                        value = draft.symbol,
                        onValueChange = { draft = draft.copy(symbol = it.take(4)) },
                        label = { Text("Свой текст или эмодзи (до 4 симв.)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                HorizontalDivider(color = ForgeColors.Divider)

                // Trigger Click Behavior: Open Window vs Instant Action (locked for mandatory master dock)
                if (draft.isMasterDock()) {
                    Surface(
                        color = ForgeColors.AccentTint,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, ForgeColors.AccentText.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.edge_tut_btn_dock_desc),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                } else {
                Text("Что делает нажатие", fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !isActionMode,
                        onClick = {
                            isActionMode = false
                            draft = draft.copy(quickAction = null)
                        },
                        leadingIcon = { Icon(FmIcons.Sidebar, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Раскрыть окно") }
                    )
                    FilterChip(
                        selected = isActionMode,
                        onClick = {
                            isActionMode = true
                            draft = draft.copy(quickAction = draft.quickAction ?: EdgeQuickAction.VOICE_INPUT)
                        },
                        leadingIcon = { Icon(FmIcons.Touch, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Быстрая кнопка") }
                    )
                }

                if (isActionMode) {
                    Text("Мгновенное действие", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        EdgeQuickAction.entries.filterNot { it == EdgeQuickAction.TOGGLE_DOCK_BUTTONS }.forEach { act ->
                            FilterChip(
                                selected = draft.quickAction == act,
                                onClick = { draft = draft.copy(quickAction = act) },
                                leadingIcon = {
                                    Icon(
                                        EdgeIconCatalog.composeIconForAction(act),
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                },
                                label = { Text(quickActionTitleRu(act), fontSize = ForgeType.Caption) }
                            )
                        }
                    }
                } else {
                    Text("Наполнение окна (можно несколько)", fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        EdgeModuleType.entries.forEach { mod ->
                            val selected = mod in draft.modules
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val next = if (selected) {
                                        (draft.modules - mod).ifEmpty { listOf(mod) }
                                    } else {
                                        draft.modules + mod
                                    }
                                    draft = draft.copy(modules = next)
                                },
                                leadingIcon = {
                                    Icon(
                                        EdgeIconCatalog.composeIconForModule(mod),
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                },
                                label = { Text(moduleTitleRu(mod), fontSize = ForgeType.Caption) }
                            )
                        }
                    }

                    if (EdgeModuleType.APP_SCREEN_PORTAL in draft.modules) {
                        Text(
                            stringResource(R.string.edge_portal_section_title),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary
                        )
                        val portalTabs = buildList {
                            add("SETTINGS" to stringResource(R.string.nav_settings))
                            add("RECONNECT_CENTER" to stringResource(R.string.settings_tab_reconnect_center))
                            add("PERMISSIONS_RECOVERY" to stringResource(R.string.settings_tab_permissions_recovery))
                            add("TERMUX_SETUP" to stringResource(R.string.settings_tab_termux_setup))
                            add("ENVIRONMENTS" to stringResource(R.string.settings_tab_envs))
                            add("MCP" to stringResource(R.string.settings_tab_mcp))
                            add("MCP_HOST" to stringResource(R.string.settings_tab_mcp_host))
                            add("SCREEN_CONTROL" to stringResource(R.string.settings_tab_screen_control))
                            add("PROVIDERS" to stringResource(R.string.settings_tab_providers))
                            add("LOCAL_AI" to stringResource(R.string.settings_tab_local_ai))
                            add("ASSISTANTS" to stringResource(R.string.chat_menu_assistants))
                            add("AGENT_PERMISSIONS" to stringResource(R.string.settings_tab_agent_permissions))
                            add("AGENT_CONTEXT" to stringResource(R.string.settings_tab_agent_context))
                            add("AGENT_PROMPT" to stringResource(R.string.settings_tab_agent_prompt))
                            add("SKILLS" to stringResource(R.string.skills_title))
                            add("CREDENTIALS" to stringResource(R.string.credentials_title))
                            add("WEB_SEARCH" to stringResource(R.string.settings_tab_web_search))
                            add("MEMORY" to stringResource(R.string.chat_menu_memory))
                            add("SCHEDULES" to stringResource(R.string.chat_menu_schedules))
                            add("EDGE_WORKSPACE" to stringResource(R.string.settings_tab_edge_workspace))
                            add("VOICE" to stringResource(R.string.settings_tab_voice))
                            add("THEME" to stringResource(R.string.settings_tab_theme))
                            add("CHAT_READING" to stringResource(R.string.settings_tab_chat_reading))
                            add("LANGUAGE" to stringResource(R.string.settings_language))
                            add("API_JOURNAL" to stringResource(R.string.api_journal_title))
                            add("STORAGE" to stringResource(R.string.settings_tab_storage))
                            add("BACKUPS" to stringResource(R.string.settings_tab_backups))
                            if (!com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) {
                                add("LICENSE" to stringResource(R.string.settings_tab_license))
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            portalTabs.forEach { (tabId, label) ->
                                val selected = draft.portalSection.equals(tabId, ignoreCase = true)
                                FilterChip(
                                    selected = selected,
                                    onClick = { draft = draft.copy(portalSection = tabId) },
                                    label = { Text(label, fontSize = ForgeType.Caption) }
                                )
                            }
                        }
                    }

                    if (EdgeModuleType.CUSTOM_BUTTONS in draft.modules) {
                        Text("Плитки кнопок в панели (${draft.customButtons.size})", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            EdgeQuickAction.entries.forEach { act ->
                                val selected = act in draft.customButtons
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        val next = if (selected) draft.customButtons - act else draft.customButtons + act
                                        draft = draft.copy(customButtons = next)
                                    },
                                    leadingIcon = {
                                        Icon(
                                            EdgeIconCatalog.composeIconForAction(act),
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    },
                                    label = { Text(quickActionTitleRu(act), fontSize = ForgeType.Caption) }
                                )
                            }
                        }
                        Text("Колонок в сетке: ${draft.customButtonColumns}", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        Slider(
                            value = draft.customButtonColumns.toFloat(),
                            onValueChange = { draft = draft.copy(customButtonColumns = it.roundToInt()) },
                            valueRange = 1f..4f,
                            steps = 2
                        )
                    }
                }
                }

                HorizontalDivider(color = ForgeColors.Divider)

                // Trigger Placement & Shape
                Text("Край и форма триггера", fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EdgeAnchor.entries.forEach { anc ->
                        FilterChip(
                            selected = draft.anchor == anc,
                            onClick = { draft = draft.copy(anchor = anc, snapToEdge = anc != EdgeAnchor.FREE) },
                            label = { Text(anchorTitleRu(anc), fontSize = ForgeType.Caption) }
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TriggerShape.entries.forEach { sh ->
                        val horiz = draft.anchor == EdgeAnchor.TOP || draft.anchor == EdgeAnchor.BOTTOM
                        FilterChip(
                            selected = draft.shape == sh,
                            onClick = {
                                val hasIcon = !EdgeIconCatalog.isCleanShapeOnly(draft)
                                draft = draft.copy(
                                    shape = sh,
                                    widthDp = when (sh) {
                                        TriggerShape.EDGE_SLIM_BAR -> if (horiz) 72 else 8
                                        TriggerShape.EDGE_TAB -> if (horiz) 58 else if (hasIcon) 24 else 16
                                        TriggerShape.EDGE_ARC -> if (horiz) 68 else if (hasIcon) 24 else 16
                                        TriggerShape.PILL -> if (horiz) 64 else if (hasIcon) 24 else 18
                                        TriggerShape.DOT, TriggerShape.RING -> 34
                                        TriggerShape.ROUNDED_SQUARE, TriggerShape.DIAMOND -> 34
                                        TriggerShape.BADGE -> 92
                                    },
                                    heightDp = when (sh) {
                                        TriggerShape.EDGE_SLIM_BAR -> if (horiz) 8 else 72
                                        TriggerShape.EDGE_TAB -> if (horiz) (if (hasIcon) 24 else 16) else 60
                                        TriggerShape.EDGE_ARC -> if (horiz) (if (hasIcon) 24 else 16) else 68
                                        TriggerShape.PILL -> if (horiz) (if (hasIcon) 24 else 18) else 64
                                        TriggerShape.DOT, TriggerShape.RING -> 34
                                        TriggerShape.ROUNDED_SQUARE, TriggerShape.DIAMOND -> 34
                                        TriggerShape.BADGE -> 34
                                    }
                                )
                            },
                            label = { Text(shapeTitleRu(sh), fontSize = ForgeType.Caption) }
                        )
                    }
                }

                Text("Акцентный цвет", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EDGE_COLOR_SWATCHES.forEach { hex ->
                        val c = parseComposeColor(hex)
                        val active = draft.colorHex.equals(hex, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(if (active) 2.5.dp else 1.dp, if (active) Color.White else ForgeColors.BorderSubtle, CircleShape)
                                .clickable { draft = draft.copy(colorHex = hex) },
                            contentAlignment = Alignment.Center
                        ) {
                            if (active) {
                                Icon(FmIcons.Check, contentDescription = null, tint = iconTintFor(c), modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }

                Text("Ширина: ${draft.widthDp} dp · Высота: ${draft.heightDp} dp", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                Slider(
                    value = draft.widthDp.toFloat(),
                    onValueChange = { draft = draft.copy(widthDp = it.roundToInt()) },
                    valueRange = 5f..120f
                )
                Slider(
                    value = draft.heightDp.toFloat(),
                    onValueChange = { draft = draft.copy(heightDp = it.roundToInt()) },
                    valueRange = 5f..160f
                )
                Text(
                    if (draft.anchor == EdgeAnchor.FREE) {
                        "Прозрачность: ${(draft.alpha * 100).roundToInt()}% · Свободная позиция: X ${(draft.freeXFraction * 100).roundToInt()}% / Y ${(draft.freeYFraction * 100).roundToInt()}%"
                    } else {
                        "Прозрачность: ${(draft.alpha * 100).roundToInt()}% · Позиция вдоль края: ${(draft.edgeOffsetFraction * 100).roundToInt()}%"
                    },
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                Slider(
                    value = draft.alpha,
                    onValueChange = { draft = draft.copy(alpha = it) },
                    valueRange = 0.15f..1.0f
                )
                if (draft.anchor == EdgeAnchor.FREE) {
                    Slider(
                        value = draft.freeXFraction,
                        onValueChange = { draft = draft.copy(freeXFraction = it, snapToEdge = false) },
                        valueRange = 0.0f..1.0f
                    )
                    Slider(
                        value = draft.freeYFraction,
                        onValueChange = { draft = draft.copy(freeYFraction = it, snapToEdge = false) },
                        valueRange = 0.04f..0.94f
                    )
                } else {
                    Slider(
                        value = draft.edgeOffsetFraction,
                        onValueChange = { draft = draft.copy(edgeOffsetFraction = it) },
                        valueRange = 0.05f..0.95f
                    )
                }

                if (!isActionMode) {
                    HorizontalDivider(color = ForgeColors.Divider)
                    Text("Окно: комбинация, стиль и размер", fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Режим без рамки (при фиксации)", fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
                        Switch(checked = draft.frameless, onCheckedChange = { draft = draft.copy(frameless = it) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Показывать компактную шапку окна", fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
                        Switch(checked = draft.showWindowHeader, onCheckedChange = { draft = draft.copy(showWindowHeader = it) })
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        WindowPresentation.entries.forEach { pres ->
                            val presIcon = when (pres) {
                                WindowPresentation.EDGE_DRAWER -> FmIcons.Sidebar
                                WindowPresentation.FLOATING_WINDOW -> FmIcons.Layers
                                WindowPresentation.FULLSCREEN_OVERLAY -> FmIcons.Expand
                            }
                            FilterChip(
                                selected = draft.presentation == pres,
                                onClick = { draft = draft.copy(presentation = pres) },
                                leadingIcon = { Icon(presIcon, contentDescription = null, modifier = Modifier.size(15.dp)) },
                                label = { Text(presentationTitleRu(pres), fontSize = ForgeType.Caption) }
                            )
                        }
                    }
                    Text("Автопоказ окна", fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TriggerCondition.entries.forEach { cond ->
                            FilterChip(
                                selected = draft.autoShowCondition == cond,
                                onClick = { draft = draft.copy(autoShowCondition = cond) },
                                label = { Text(conditionTitleRu(cond), fontSize = ForgeType.Caption) }
                            )
                        }
                    }
                    Text(
                        "Окно: ${draft.windowWidthPercent}% × ${draft.windowHeightPercent}% · Углы: ${draft.windowCornerRadiusDp}dp · Фон: ${(draft.windowAlpha * 100).roundToInt()}%",
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                    Slider(
                        value = draft.windowWidthPercent.toFloat(),
                        onValueChange = { draft = draft.copy(windowWidthPercent = it.roundToInt()) },
                        valueRange = 30f..100f
                    )
                    Slider(
                        value = draft.windowHeightPercent.toFloat(),
                        onValueChange = { draft = draft.copy(windowHeightPercent = it.roundToInt()) },
                        valueRange = 22f..98f
                    )
                    Slider(
                        value = draft.windowAlpha,
                        onValueChange = { draft = draft.copy(windowAlpha = it) },
                        valueRange = 0.25f..1.0f
                    )
                    Slider(
                        value = draft.windowCornerRadiusDp.toFloat(),
                        onValueChange = { draft = draft.copy(windowCornerRadiusDp = it.roundToInt()) },
                        valueRange = 0f..36f
                    )
                }
            }
          }
        },
        confirmButton = {
            Button(
                onClick = { onSave(draft) },
                shape = ForgeRadius.ShapeS,
                colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentFill, contentColor = Color.White)
            ) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

private fun anchorTitleRu(a: EdgeAnchor): String = when (a) {
    EdgeAnchor.LEFT -> "Левый край"
    EdgeAnchor.RIGHT -> "Правый край"
    EdgeAnchor.TOP -> "Верх"
    EdgeAnchor.BOTTOM -> "Низ"
    EdgeAnchor.FREE -> "Свободно"
}

private fun shapeTitleRu(s: TriggerShape): String = when (s) {
    TriggerShape.EDGE_SLIM_BAR -> "Грань (полоска)"
    TriggerShape.EDGE_TAB -> "Язычок у края"
    TriggerShape.EDGE_ARC -> "Обтекаемая дуга"
    TriggerShape.DOT -> "Точка"
    TriggerShape.PILL -> "Капсула"
    TriggerShape.ROUNDED_SQUARE -> "Квадрат"
    TriggerShape.RING -> "Кольцо"
    TriggerShape.DIAMOND -> "Ромб"
    TriggerShape.BADGE -> "Плашка"
}

private fun presentationTitleRu(p: WindowPresentation): String = when (p) {
    WindowPresentation.EDGE_DRAWER -> "Выезд от края"
    WindowPresentation.FLOATING_WINDOW -> "Плавающее окно"
    WindowPresentation.FULLSCREEN_OVERLAY -> "Полный экран"
}

private fun conditionTitleRu(c: TriggerCondition): String = when (c) {
    TriggerCondition.MANUAL -> "Вручную"
    TriggerCondition.ON_AGENT_RUNNING -> "Пока агент работает"
    TriggerCondition.ON_APPROVAL -> "При подтверждении"
}

@Composable
private fun moduleTitleRu(m: EdgeModuleType): String = when (m) {
    EdgeModuleType.CHAT -> "Полный Чат"
    EdgeModuleType.MODEL_SWITCHER -> "Инфо и выбор моделей"
    EdgeModuleType.MCP_PLUGINS -> "MCP / Плагины"
    EdgeModuleType.ASSISTANTS_SKILLS -> "Профили моделей / Ассистенты"
    EdgeModuleType.SKILLS_PROMPTS -> "Скиллы и инструкции"
    EdgeModuleType.MEMORY -> "Память"
    EdgeModuleType.AGENT_CONTROL -> "Агент и подтверждения"
    EdgeModuleType.TERMINAL -> "Полный Терминал"
    EdgeModuleType.QUICK_SETTINGS -> "Быстрые настройки"
    EdgeModuleType.CONNECTION_CENTER -> stringResource(R.string.edge_mod_connection_center)
    EdgeModuleType.FILES -> "Полные Файлы"
    EdgeModuleType.BROWSER -> "Полный Браузер"
    EdgeModuleType.CUSTOM_BUTTONS -> "Панель кнопок (функции)"
    EdgeModuleType.APP_SCREEN_PORTAL -> stringResource(R.string.edge_portal_section_title)
}

@Composable
private fun quickActionTitleRu(a: EdgeQuickAction): String = when (a) {
    EdgeQuickAction.VOICE_INPUT -> "Голос (STT)"
    EdgeQuickAction.STOP_AGENT -> "Стоп агента"
    EdgeQuickAction.NEW_CHAT -> "Новый чат"
    EdgeQuickAction.TOGGLE_TURBO -> "Turbo вкл/выкл"
    EdgeQuickAction.TOGGLE_AUTO_SPEAK -> "Автоозвучка"
    EdgeQuickAction.STOP_TTS -> "Стоп TTS"
    EdgeQuickAction.COMPACT_CONTEXT -> "Сжать контекст"
    EdgeQuickAction.TOGGLE_TICKER -> "Бегущая строка ИИ"
    EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> "Режим настройки / Фиксация"
    EdgeQuickAction.RECONNECT_ALL_STACK -> stringResource(R.string.edge_act_reconnect_all)
    EdgeQuickAction.RECONNECT_CODING_STACK -> stringResource(R.string.edge_act_reconnect_coding)
    EdgeQuickAction.RECONNECT_SERVER_STACK -> stringResource(R.string.edge_act_reconnect_server)
    EdgeQuickAction.OPEN_RECONNECT_CENTER -> stringResource(R.string.edge_act_open_reconnect_center)
    EdgeQuickAction.OPEN_PERMISSIONS_RECOVERY -> stringResource(R.string.edge_act_open_permissions_recovery)
    EdgeQuickAction.OPEN_TERMUX_SETUP -> stringResource(R.string.edge_act_open_termux_setup)
    EdgeQuickAction.OPEN_CHAT -> "Окно: Чат"
    EdgeQuickAction.OPEN_FILES -> "Окно: Файлы"
    EdgeQuickAction.OPEN_TERMINAL -> "Окно: Терминал"
    EdgeQuickAction.OPEN_BROWSER -> "Окно: Браузер"
    EdgeQuickAction.OPEN_SETTINGS -> "Окно: Настройки"
    EdgeQuickAction.OPEN_SETTINGS_PROVIDERS -> "Модели и ключи"
    EdgeQuickAction.OPEN_SETTINGS_MCP -> "Настройки MCP"
    EdgeQuickAction.OPEN_SETTINGS_VOICE -> "Настройки Голоса"
    EdgeQuickAction.OPEN_ASSISTANTS -> "Окно: Профили моделей"
    EdgeQuickAction.OPEN_SKILLS -> "Окно: Скиллы"
    EdgeQuickAction.OPEN_MEMORY -> "Окно: Память"
    EdgeQuickAction.EXPORT_BACKUP -> "Бэкап ZIP"
    EdgeQuickAction.EXPORT_MARKDOWN -> "Экспорт Markdown"
    EdgeQuickAction.OPEN_EDGE_DESIGNER -> "Настройка интерфейса"
    EdgeQuickAction.SWITCH_TO_CLASSIC -> "Классический режим"
    EdgeQuickAction.CLOSE_ALL_WINDOWS -> "Закрыть все окна"
    EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> "Скрыть / показать кнопки"
}

/** Mini window in the editor preview: background, transparency, corner rounding and tabs. */
@Composable
private fun WindowMiniPreview(draft: EdgeTriggerConfig) {
    val shape = RoundedCornerShape((draft.windowCornerRadiusDp * 0.5f).dp)
    val accent = parseComposeColor(draft.colorHex)
    Box(
        modifier = Modifier
            .size(width = 86.dp, height = 60.dp)
            .clip(shape)
            .background(parseComposeColor(draft.windowBgHex).copy(alpha = draft.windowAlpha))
            .border(1.dp, ForgeColors.BorderSubtle, shape)
    ) {
        Column {
            if (draft.showWindowHeader || draft.modules.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(12.dp).background(ForgeColors.SurfaceDark.copy(alpha = 0.92f)).padding(horizontal = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(Modifier.size(4.dp).clip(CircleShape).background(accent))
                    draft.modules.take(4).forEachIndexed { i, _ ->
                        Box(
                            Modifier.width(12.dp).height(4.dp).clip(RoundedCornerShape(2.dp))
                                .background(if (i == 0) accent.copy(alpha = 0.8f) else ForgeColors.TextTertiary.copy(alpha = 0.5f))
                        )
                    }
                }
            }
            Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(0.9f, 0.9f, 0.55f).forEach { w ->
                    Box(Modifier.fillMaxWidth(w).height(3.dp).clip(RoundedCornerShape(2.dp)).background(ForgeColors.TextTertiary.copy(alpha = 0.35f)))
                }
            }
        }
    }
}

