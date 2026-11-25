package com.forgemind.app.edge

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeModuleType
import com.forgemind.app.data.model.EdgeQuickAction
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private data class TutorialCoachStep(
    val title: String,
    val body: String,
    val accent: Color,
    @DrawableRes val iconRes: Int,
    val targetTrigger: EdgeTriggerConfig?,
    val showPointer: Boolean = true
)

private fun parseTriggerAccent(hex: String, fallback: Color): Color {
    val parsed = runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrNull() ?: return fallback
    return if (parsed.luminance() < 0.16f) lerp(parsed, Color.White, 0.42f) else parsed
}

private fun fallbackCenterForTrigger(
    t: EdgeTriggerConfig,
    stageWidthPx: Float,
    stageHeightPx: Float
): Offset {
    val sw = stageWidthPx.coerceAtLeast(1f)
    val sh = stageHeightPx.coerceAtLeast(1f)
    return when (t.anchor) {
        EdgeAnchor.LEFT -> Offset(sw * 0.035f, sh * t.edgeOffsetFraction.coerceIn(0.06f, 0.94f))
        EdgeAnchor.RIGHT -> Offset(sw * 0.965f, sh * t.edgeOffsetFraction.coerceIn(0.06f, 0.94f))
        EdgeAnchor.TOP -> Offset(sw * t.edgeOffsetFraction.coerceIn(0.06f, 0.94f), sh * 0.04f)
        EdgeAnchor.BOTTOM -> Offset(sw * t.edgeOffsetFraction.coerceIn(0.06f, 0.94f), sh * 0.96f)
        EdgeAnchor.FREE -> Offset(
            sw * t.freeXFraction.coerceIn(0.04f, 0.96f),
            sh * t.freeYFraction.coerceIn(0.05f, 0.95f)
        )
    }
}

private fun orderRealButtonsNaturally(
    buttons: List<EdgeTriggerConfig>,
    liveCenters: Map<String, Pair<Float, Float>>,
    stageW: Float,
    stageH: Float
): List<EdgeTriggerConfig> {
    if (buttons.size <= 1) return buttons
    fun pos(t: EdgeTriggerConfig): Offset {
        val live = liveCenters[t.id]
        return if (live != null) Offset(live.first, live.second) else fallbackCenterForTrigger(t, stageW, stageH)
    }
    // Group by anchor, starting with the side that holds the most buttons (then smooth top-to-bottom order)
    val counts = buttons.groupingBy { it.anchor }.eachCount()
    val anchorRank = buttons.map { it.anchor }.distinct().sortedWith(
        compareByDescending<EdgeAnchor> { counts[it] ?: 0 }
            .thenBy {
                when (it) {
                    EdgeAnchor.RIGHT -> 0
                    EdgeAnchor.LEFT -> 1
                    EdgeAnchor.TOP -> 2
                    EdgeAnchor.BOTTOM -> 3
                    EdgeAnchor.FREE -> 4
                }
            }
    ).withIndex().associate { it.value to it.index }

    return buttons.sortedWith(
        compareBy<EdgeTriggerConfig> { anchorRank[it.anchor] ?: 99 }
            .thenBy { pos(it).y }
            .thenBy { pos(it).x }
    )
}

private fun describeTriggerStep(
    context: Context,
    t: EdgeTriggerConfig
): TutorialCoachStep {
    val accent = parseTriggerAccent(t.colorHex, ForgeColors.AccentText)
    val qa = t.quickAction
    if (qa != null) {
        val iconRes = when (qa) {
            EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> R.drawable.ic_fm_emblem_aperture
            EdgeQuickAction.VOICE_INPUT -> R.drawable.ic_fm_mic
            EdgeQuickAction.TOGGLE_TICKER -> R.drawable.ic_fm_ticker
            EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> R.drawable.ic_fm_drag_handle
            EdgeQuickAction.OPEN_SETTINGS,
            EdgeQuickAction.OPEN_EDGE_DESIGNER,
            EdgeQuickAction.OPEN_SETTINGS_PROVIDERS,
            EdgeQuickAction.OPEN_SETTINGS_MCP,
            EdgeQuickAction.OPEN_SETTINGS_VOICE -> R.drawable.ic_fm_settings
            EdgeQuickAction.OPEN_CHAT, EdgeQuickAction.NEW_CHAT -> R.drawable.ic_fm_chat
            EdgeQuickAction.OPEN_TERMINAL -> R.drawable.ic_fm_terminal
            EdgeQuickAction.OPEN_FILES -> R.drawable.ic_fm_files
            EdgeQuickAction.OPEN_BROWSER -> R.drawable.ic_fm_browser
            else -> R.drawable.ic_fm_ai_spark
        }
        val body = when (qa) {
            EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> context.getString(R.string.edge_tut_btn_dock_desc)
            EdgeQuickAction.VOICE_INPUT -> context.getString(R.string.edge_tut_btn_voice_desc)
            EdgeQuickAction.TOGGLE_TICKER -> context.getString(R.string.edge_tut_btn_ticker_desc)
            EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> context.getString(R.string.edge_tut_btn_layout_desc)
            EdgeQuickAction.OPEN_SETTINGS, EdgeQuickAction.OPEN_EDGE_DESIGNER ->
                context.getString(R.string.edge_tut_btn_settings_desc)
            EdgeQuickAction.OPEN_CHAT, EdgeQuickAction.NEW_CHAT ->
                context.getString(R.string.edge_tut_btn_chat_desc)
            EdgeQuickAction.OPEN_TERMINAL, EdgeQuickAction.OPEN_FILES, EdgeQuickAction.OPEN_BROWSER ->
                context.getString(R.string.edge_tut_btn_terminal_desc)
            else -> context.getString(R.string.edge_tut_btn_quick_desc)
        }
        return TutorialCoachStep(
            title = t.title,
            body = body,
            accent = accent,
            iconRes = iconRes,
            targetTrigger = t,
            showPointer = true
        )
    }

    val mods = t.modules
    val primaryMod = mods.firstOrNull()
    val hasChat = EdgeModuleType.CHAT in mods
    val hasTerminal = EdgeModuleType.TERMINAL in mods
    val hasSettings = EdgeModuleType.APP_SCREEN_PORTAL in mods ||
        EdgeModuleType.QUICK_SETTINGS in mods ||
        EdgeModuleType.MODEL_SWITCHER in mods ||
        EdgeModuleType.MCP_PLUGINS in mods
    val hasHub = EdgeModuleType.CUSTOM_BUTTONS in mods || EdgeModuleType.AGENT_CONTROL in mods

    val (iconRes, body) = when {
        primaryMod == EdgeModuleType.CHAT || (hasChat && !hasTerminal && !hasSettings && !hasHub) ->
            R.drawable.ic_fm_chat to context.getString(R.string.edge_tut_btn_chat_desc)
        primaryMod == EdgeModuleType.TERMINAL || (hasTerminal && !hasChat && !hasSettings) ->
            R.drawable.ic_fm_terminal to context.getString(R.string.edge_tut_btn_terminal_desc)
        primaryMod == EdgeModuleType.FILES || primaryMod == EdgeModuleType.BROWSER ->
            (if (primaryMod == EdgeModuleType.BROWSER) R.drawable.ic_fm_browser else R.drawable.ic_fm_files) to
                context.getString(R.string.edge_tut_btn_terminal_desc)
        hasSettings && !hasChat ->
            R.drawable.ic_fm_settings to context.getString(R.string.edge_tut_btn_settings_desc)
        hasHub ->
            R.drawable.ic_fm_grid to context.getString(R.string.edge_tut_btn_hub_desc)
        hasChat ->
            R.drawable.ic_fm_chat to context.getString(R.string.edge_tut_btn_chat_desc)
        else ->
            R.drawable.ic_fm_layers to context.getString(R.string.edge_tut_btn_generic_desc, t.title)
    }

    return TutorialCoachStep(
        title = t.title,
        body = body,
        accent = accent,
        iconRes = iconRes,
        targetTrigger = t,
        showPointer = true
    )
}

/**
 * Dynamic visual coach-mark tutorial drawn over the real full-screen overlay coordinates.
 * Walks strictly through the user's ACTUAL visible edge buttons (zero phantom/illusory buttons),
 * matching each button's exact live screen center, color, icon, and purpose, followed by a concise finish card.
 */
@Composable
internal fun EdgeButtonsTutorialOverlay(
    triggers: List<EdgeTriggerConfig>,
    liveButtonCenters: Map<String, Pair<Float, Float>>,
    stageWidthPx: Int,
    stageHeightPx: Int,
    onOpenChatDemo: () -> Unit,
    onOpenDesigner: () -> Unit,
    onComplete: () -> Unit
) {
    val context = LocalContext.current
    val swF = stageWidthPx.toFloat().coerceAtLeast(1f)
    val shF = stageHeightPx.toFloat().coerceAtLeast(1f)

    // Snapshot the ordered real visible buttons once on tutorial open so the walkthrough is steady
    val orderedRealButtons = remember(triggers, liveButtonCenters.keys) {
        val visible = triggers.filter { it.enabled && it.showEdgeButton }
        orderRealButtonsNaturally(visible, liveButtonCenters, swF, shF).take(7)
    }

    val steps = remember(orderedRealButtons) {
        buildList {
            orderedRealButtons.forEach { trig ->
                add(describeTriggerStep(context, trig))
            }
            add(
                TutorialCoachStep(
                    title = context.getString(R.string.edge_tut_step5_title),
                    body = context.getString(R.string.edge_tut_finish_body),
                    accent = ForgeColors.AccentEmerald,
                    iconRes = R.drawable.ic_fm_check_circle,
                    targetTrigger = null,
                    showPointer = false
                )
            )
        }
    }

    var stepIndex by remember { mutableIntStateOf(0) }
    val current = steps[stepIndex.coerceIn(0, steps.lastIndex)]
    val isLast = stepIndex >= steps.lastIndex

    val pulse = rememberInfiniteTransition(label = "edgeTutorialPulse")
    val beaconPhase by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1050, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "beaconPhase"
    )

    // Exact screen-space target point taken from live EdgeWorkspaceService layout when available
    val targetPoint = remember(current, liveButtonCenters, stageWidthPx, stageHeightPx) {
        val t = current.targetTrigger
        if (t == null) {
            Offset(swF * 0.5f, shF * 0.5f)
        } else {
            val live = liveButtonCenters[t.id]
            if (live != null) Offset(live.first, live.second)
            else fallbackCenterForTrigger(t, swF, shF)
        }
    }

    // Place coach card away from the highlighted button so the curved arrow is unobstructed
    val cardInUpperHalf = targetPoint.y > stageHeightPx * 0.54f
    val cardAlignment = when {
        !current.showPointer -> Alignment.Center
        cardInUpperHalf -> Alignment.TopCenter
        else -> Alignment.BottomCenter
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { /* absorb backdrop taps while tutorial is active */ }
    ) {
        // Animated beacon & curved arrow pointing directly at the real button in its own color
        if (current.showPointer && current.targetTrigger != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val sw = size.width
                val sh = size.height
                val tgt = Offset(
                    targetPoint.x.coerceIn(18f, sw - 18f),
                    targetPoint.y.coerceIn(18f, sh - 18f)
                )

                // Soft expanding target beacon halo in the exact color of the button
                val baseR = 26.dp.toPx()
                val ringR = baseR + (14.dp.toPx() * beaconPhase)
                drawCircle(
                    color = current.accent.copy(alpha = 0.28f * (1f - beaconPhase * 0.35f)),
                    radius = ringR,
                    center = tgt
                )
                drawCircle(
                    color = current.accent.copy(alpha = 0.96f),
                    radius = baseR * 0.74f,
                    center = tgt,
                    style = Stroke(width = 2.8.dp.toPx())
                )

                // Arrow start anchored near the coach card edge facing the target
                val wobble = (beaconPhase - 0.5f) * 10.dp.toPx()
                val startX = sw * 0.50f
                val startY = if (cardInUpperHalf) sh * 0.42f else sh * 0.58f
                val dx = tgt.x - startX
                val dy = tgt.y - startY
                val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
                val endOffset = (baseR + 10.dp.toPx()) + wobble
                val tipX = tgt.x - (dx / dist) * endOffset
                val tipY = tgt.y - (dy / dist) * endOffset

                // Smooth quadratic Bezier curve
                val ctrlX = if (tgt.x > sw * 0.5f) {
                    (startX + tipX) * 0.5f + 26.dp.toPx()
                } else {
                    (startX + tipX) * 0.5f - 26.dp.toPx()
                }
                val ctrlY = (startY + tipY) * 0.5f + if (cardInUpperHalf) 18.dp.toPx() else -18.dp.toPx()

                val curve = Path().apply {
                    moveTo(startX, startY)
                    quadraticTo(ctrlX, ctrlY, tipX, tipY)
                }
                drawPath(
                    path = curve,
                    color = current.accent,
                    style = Stroke(
                        width = 3.4.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )

                // Arrowhead aligned with the tangent at the tip
                val angle = atan2((tipY - ctrlY).toDouble(), (tipX - ctrlX).toDouble())
                val headLen = 14.dp.toPx()
                val spread = Math.toRadians(28.0)
                val p1 = Offset(
                    tipX - (headLen * cos(angle - spread)).toFloat(),
                    tipY - (headLen * sin(angle - spread)).toFloat()
                )
                val p2 = Offset(
                    tipX - (headLen * cos(angle + spread)).toFloat(),
                    tipY - (headLen * sin(angle + spread)).toFloat()
                )
                val head = Path().apply {
                    moveTo(p1.x, p1.y)
                    lineTo(tipX, tipY)
                    lineTo(p2.x, p2.y)
                }
                drawPath(
                    path = head,
                    color = current.accent,
                    style = Stroke(
                        width = 3.4.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            }
        }

        // Coach mark popup card (inset safely from system bars while Canvas stays full-screen exact)
        Surface(
            color = ForgeColors.SurfaceCard.copy(alpha = 0.98f),
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.6.dp, current.accent.copy(alpha = 0.78f)),
            shadowElevation = 18.dp,
            modifier = Modifier
                .align(cardAlignment)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(
                    horizontal = 20.dp,
                    vertical = if (current.showPointer) 40.dp else 24.dp
                )
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(ForgeRadius.ShapeS)
                            .background(current.accent.copy(alpha = 0.20f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(current.iconRes),
                            contentDescription = null,
                            tint = current.accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${stepIndex + 1} / ${steps.size}",
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.Bold,
                            color = current.accent
                        )
                        Text(
                            text = current.title,
                            fontSize = ForgeType.Title,
                            fontWeight = FontWeight.Bold,
                            color = ForgeColors.TextPrimary
                        )
                    }
                }

                Text(
                    text = current.body,
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary,
                    lineHeight = 19.sp
                )

                // Step dots
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    steps.indices.forEach { i ->
                        Box(
                            modifier = Modifier
                                .height(6.dp)
                                .width(if (i == stepIndex) 18.dp else 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (i == stepIndex) current.accent
                                    else ForgeColors.BorderHighlight
                                )
                        )
                    }
                }

                if (isLast) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                onComplete()
                                onOpenDesigner()
                            },
                            border = BorderStroke(1.dp, ForgeColors.AccentCyan.copy(alpha = 0.6f)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                stringResource(R.string.edge_tut_open_designer),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.AccentCyan,
                                maxLines = 1
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                onComplete()
                                onOpenChatDemo()
                            },
                            border = BorderStroke(1.dp, ForgeColors.AccentText.copy(alpha = 0.6f)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                stringResource(R.string.edge_tut_open_chat),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.AccentText,
                                maxLines = 1
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onComplete) {
                        Text(
                            text = stringResource(if (isLast) R.string.edge_tut_close else R.string.edge_tut_skip),
                            fontSize = ForgeType.Meta,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary.copy(alpha = 0.80f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (stepIndex > 0) {
                            OutlinedButton(
                                onClick = { stepIndex-- },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(stringResource(R.string.action_back), fontSize = ForgeType.Caption)
                            }
                        }
                        Button(
                            onClick = {
                                if (isLast) onComplete() else stepIndex++
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = current.accent,
                                contentColor = Color(0xFF0A1016)
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = stringResource(if (isLast) R.string.edge_tut_done else R.string.setup_next),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}
