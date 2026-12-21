package com.forgemind.app.ui.components

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import com.forgemind.app.ui.theme.ForgeType
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.BranchSwitchInfo
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.PendingApproval
import com.forgemind.app.data.model.ToolExecutionCard
import com.forgemind.app.data.model.ToolExecutionStatus
import androidx.compose.ui.res.stringResource
import com.forgemind.app.R
import com.forgemind.app.ui.formatByteCount
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.MonoFont
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons

private val uiJson = Json { ignoreUnknownKeys = true }

fun decodeToolCards(raw: String): List<ToolExecutionCard> =
    if (raw.isBlank() || raw == "[]") emptyList()
    else runCatching { uiJson.decodeFromString<List<ToolExecutionCard>>(raw) }.getOrDefault(emptyList())

fun decodeAttachments(raw: String): List<ChatAttachment> =
    if (raw.isBlank() || raw == "[]") emptyList()
    else runCatching { uiJson.decodeFromString<List<ChatAttachment>>(raw) }.getOrDefault(emptyList())

fun formatBytes(bytes: Long): String = formatByteCount(bytes)

fun copyToClipboard(context: Context, label: String, text: String, sensitive: Boolean = false) {
    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    if (sensitive && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    cb.setPrimaryClip(clip)
}

fun openAttachmentExternally(context: Context, att: ChatAttachment, onError: (String) -> Unit) {
    openLocalFileExternally(context, File(att.localPath), att.mimeType, att.name, onError)
}

fun shareAttachmentExternally(context: Context, att: ChatAttachment, onError: (String) -> Unit) {
    shareLocalFileExternally(context, File(att.localPath), att.mimeType, att.name, onError)
}

@Composable
fun ScrollToBottomFab(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150)) + scaleIn(tween(150), initialScale = 0.84f),
        exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.84f),
        modifier = modifier
    ) {
        Surface(
            onClick = onClick,
            color = ForgeColors.SurfaceElevated,
            contentColor = ForgeColors.TextPrimary,
            shape = CircleShape,
            shadowElevation = 6.dp,
            modifier = Modifier.size(44.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = FmIcons.ArrowDown,
                    contentDescription = stringResource(R.string.scroll_bottom),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
fun ContextUsageBar(
    estimatedTokens: Int,
    contextWindow: Int,
    onCompactClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val safeWindow = contextWindow.coerceAtLeast(1024)
    val ratio = (estimatedTokens.toFloat() / safeWindow.toFloat()).coerceIn(0f, 1f)
    val pct = (ratio * 100f).toInt()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeS)
            .clickable(onClick = onCompactClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ContextRing(ratio = ratio, diameter = 22.dp)
        Text(
            text = stringResource(
                R.string.context_meter_format,
                formatCompactCount(estimatedTokens),
                formatCompactCount(safeWindow),
                pct
            ),
            fontSize = ForgeType.Meta,
            color = ForgeColors.TextSecondary,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = stringResource(R.string.action_compact_short),
            fontSize = ForgeType.Meta,
            fontWeight = FontWeight.SemiBold,
            color = ForgeColors.AccentText
        )
    }
}

private fun formatCompactCount(n: Int): String = when {
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1_000_000f)
    n >= 1_000 -> String.format(Locale.US, "%.1fK", n / 1_000f)
    else -> n.toString()
}

private fun formatToolDuration(ms: Long): String = when {
    ms <= 0L -> ""
    ms < 1000L -> "${ms} ms"
    else -> String.format(Locale.getDefault(), "%.1f s", ms / 1000f)
}

/**
 * Tool approval card — sits right above the composer (redesign). Amber edge marks the waiting state.
 */
@Composable
fun ModelFallbackBanner(
    pending: com.forgemind.app.agent.PendingModelFallback,
    onSwitch: () -> Unit,
    onCancel: () -> Unit,
    inOtherChat: Boolean = false,
    onOpenChat: (() -> Unit)? = null
) {
    val step = pending.step
    val shape = ForgeRadius.ShapeL
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(shape).background(ForgeColors.SurfaceCard)
            .border(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.6f), shape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            stringResource(
                when {
                    step.crossesToExternal -> R.string.fallback_external_guard_title
                    step.mandatoryGuard -> R.string.fallback_guard_title
                    else -> R.string.fallback_title
                }
            ),
            color = ForgeColors.AccentAmber, fontWeight = FontWeight.SemiBold, fontSize = ForgeType.Body
        )
        Text(
            stringResource(R.string.fallback_route, step.from.label, step.to.label),
            color = ForgeColors.TextPrimary, fontSize = ForgeType.Meta,
            maxLines = 4, overflow = TextOverflow.Ellipsis
        )
        Text(
            stringResource(
                when {
                    step.crossesToExternal -> R.string.fallback_external_guard_detail
                    step.mandatoryGuard -> R.string.fallback_guard_detail
                    else -> R.string.fallback_detail
                }
            ),
            color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption
        )
        if (inOtherChat) {
            Text(
                stringResource(R.string.fallback_other_chat),
                color = ForgeColors.AccentAmber, fontSize = ForgeType.Caption
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (inOtherChat && onOpenChat != null) {
                ForgeActionPill(
                    text = stringResource(R.string.fallback_open_chat), onClick = onOpenChat,
                    minHeight = 44.dp, modifier = Modifier.weight(1f)
                )
            }
            ForgeActionPill(
                text = stringResource(R.string.fallback_cancel), onClick = onCancel,
                minHeight = 44.dp, modifier = Modifier.weight(1f)
            )
            ForgeFilledButton(
                text = stringResource(if (step.mandatoryGuard) R.string.fallback_continue else R.string.fallback_switch),
                onClick = onSwitch, modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun PendingApprovalBanner(
    approval: PendingApproval,
    onAllow: () -> Unit,
    onDeny: () -> Unit,
    modifier: Modifier = Modifier,
    onEditArguments: ((String) -> Unit)? = null,
    onRemember: (() -> Unit)? = null,
    queueSize: Int = 1,
    inOtherChat: Boolean = false,
    onOpenChat: (() -> Unit)? = null
) {
    val shape = ForgeRadius.ShapeL
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 4.dp)
            .clip(shape)
            .background(ForgeColors.SurfaceCard)
            .border(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.35f), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(ForgeColors.AccentAmber.copy(alpha = 0.14f), ForgeRadius.ShapeS),
                contentAlignment = Alignment.Center
            ) {
                Icon(FmIcons.Shield, contentDescription = null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(20.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = approval.title,
                    fontSize = ForgeType.Body,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = approval.toolName,
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (queueSize > 1) {
                ForgeBadge(
                    text = stringResource(R.string.agent_approval_queue_fmt, queueSize),
                    color = ForgeColors.AccentAmber
                )
            }
        }
        if (inOtherChat) {
            Text(
                text = stringResource(R.string.agent_approval_other_chat),
                color = ForgeColors.AccentAmber,
                fontSize = ForgeType.Caption
            )
        }
        val showStaticDetails = approval.details.isNotBlank() &&
            (onEditArguments == null || approval.details.trim() != approval.argumentsJson.trim())
        if (showStaticDetails) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 132.dp)
                    .clip(ForgeRadius.ShapeS)
                    .background(ForgeColors.BgDeep)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(
                    text = approval.details,
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Meta,
                    lineHeight = 19.sp,
                    color = ForgeColors.TextPrimary
                )
            }
        }
        if (onEditArguments != null) {
            OutlinedTextField(approval.editedArguments, onEditArguments, enabled = approval.countdown == null,
                label = { Text(stringResource(R.string.chat_approval_args_json)) }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
        }
        approval.error?.let { Text(it, color = ForgeColors.DangerRed) }
        approval.countdown?.let { Text(stringResource(R.string.chat_approval_countdown_fmt, it), color = ForgeColors.AccentAmber) }
        if (approval.canRemember && onRemember != null && approval.countdown == null)
            TextButton(onClick = onRemember) { Text(stringResource(R.string.chat_approval_remember)) }
        if (!approval.diffPreview.isNullOrBlank()) {
            Box(modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
                UnifiedDiffView(diffText = approval.diffPreview)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (inOtherChat && onOpenChat != null) {
                ForgeActionPill(
                    text = stringResource(R.string.fallback_open_chat),
                    onClick = onOpenChat,
                    fontSize = ForgeType.Meta,
                    minHeight = 44.dp,
                    modifier = Modifier.weight(1f)
                )
            }
            ForgeActionPill(
                text = stringResource(R.string.action_deny),
                onClick = onDeny,
                fontSize = ForgeType.Body,
                minHeight = 44.dp,
                modifier = Modifier.weight(1f)
            )
            ForgeFilledButton(
                text = stringResource(R.string.action_allow),
                onClick = onAllow,
                enabled = approval.countdown == null,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** Small 44 dp action used under messages (copy, speak, regenerate, edit). */
@Composable
private fun MessageActionIcon(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    active: Boolean = false,
    tint: Color = ForgeColors.TextSecondary
) {
    ForgeIconButton(
        icon = icon,
        contentDescription = description,
        onClick = onClick,
        active = active,
        tint = if (active) ForgeColors.AccentText else tint,
        size = 44.dp,
        iconSize = 18.dp
    )
}

@Composable
private fun BranchSwitcher(
    branchSwitch: BranchSwitchInfo,
    onSelectBranch: (String, String) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ForgeIconButton(
            icon = FmIcons.ChevronLeft,
            contentDescription = stringResource(R.string.branch_prev),
            onClick = { branchSwitch.prevChildId?.let { onSelectBranch(branchSwitch.parentKey, it) } },
            enabled = branchSwitch.prevChildId != null,
            size = 36.dp,
            iconSize = 18.dp
        )
        Text(
            text = "${branchSwitch.currentIndex + 1}/${branchSwitch.totalCount}",
            fontFamily = MonoFont,
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextSecondary
        )
        ForgeIconButton(
            icon = FmIcons.ChevronRight,
            contentDescription = stringResource(R.string.branch_next),
            onClick = { branchSwitch.nextChildId?.let { onSelectBranch(branchSwitch.parentKey, it) } },
            enabled = branchSwitch.nextChildId != null,
            size = 36.dp,
            iconSize = 18.dp
        )
    }
}

/**
 * One chat message (redesign).
 * User: right-aligned bubble with visible Copy / Edit / Retry under it.
 * Assistant: no bubble, signed with the model's own name and provider (never "ForgeMind"),
 * thinking row, grouped tool actions, markdown, attachments, then a visible action row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatMessageBubble(
    message: ChatMessageEntity,
    isSpeakingThis: Boolean,
    canRetry: Boolean = false,
    canEdit: Boolean = false,
    branchSwitch: BranchSwitchInfo? = null,
    showActions: Boolean = true,
    isLastAssistant: Boolean = false,
    providerLabel: String? = null,
    onChangeModel: () -> Unit = {},
    onOpenApiJournal: (() -> Unit)? = null,
    usageRecords: List<com.forgemind.app.data.usage.UsageAttemptRecord> = emptyList(),
    onOpenUsage: () -> Unit = {},
    onSelectBranch: (String, String) -> Unit = { _, _ -> },
    onRetryClick: () -> Unit = {},
    onEditClick: () -> Unit = {},
    onBranchText: (String) -> Unit = {},
    onQuoteText: (String) -> Unit = {},
    onExcludeContext: (() -> Unit)? = null,
    onOpenThinking: (() -> Unit)? = null,
    onSpeakClick: () -> Unit,
    onCopyText: (String) -> Unit,
    onSaveAttachment: (ChatAttachment) -> Unit,
    onRestoreSnapshot: (String) -> Unit,
    onError: (String) -> Unit,
    onOpenSourceSession: ((String) -> Unit)? = null,
    onToolQuickJump: ((ToolQuickJump) -> Unit)? = null,
    preambleContent: String = ""
) {
    val context = LocalContext.current
    val searchFocus = com.forgemind.app.ui.screens.chat.LocalChatSearchFocus.current
    var showMessageMenu by remember(message.id) { mutableStateOf(false) }
    val contextAction: @Composable () -> Unit = {
        if (onExcludeContext != null) Box {
            ForgeIconButton(
                icon = FmIcons.More,
                contentDescription = stringResource(R.string.chat_more),
                onClick = { showMessageMenu = true },
                size = 40.dp,
                iconSize = 20.dp
            )
            DropdownMenu(expanded = showMessageMenu, onDismissRequest = { showMessageMenu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.chat_msg_quote_ask)) }, onClick = { showMessageMenu = false; onQuoteText(message.content) })
                if (message.content.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.frag_branch_from_msg)) },
                        onClick = { showMessageMenu = false; onBranchText(message.content) }
                    )
                }
                DropdownMenuItem(text = { Text(stringResource(if (message.excludedFromContext) R.string.chat_msg_restore_context else R.string.chat_msg_exclude_context)) },
                    onClick = { showMessageMenu = false; onExcludeContext() })
            }
        }
    }
    if (message.role == LlmRole.SYSTEM.name && message.toolName == com.forgemind.app.agent.ModelHandoffPolicy.EVENT_TOOL_NAME) {
        ModelHandoffCard(message, onCopyText)
        return
    }
    if (message.role == LlmRole.SYSTEM.name &&
        message.toolName in com.forgemind.app.agent.ModelFallbackSequence.UI_EVENT_TOOL_NAMES) {
        Text(
            message.content, color = ForgeColors.AccentAmber, fontSize = ForgeType.Caption,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)
        )
        return
    }
    val isUser = message.role == LlmRole.USER.name
    val cards = remember(message.toolCardsJson) { decodeToolCards(message.toolCardsJson) }
    val attachments = remember(message.attachmentsJson) {
        decodeAttachments(message.attachmentsJson).filterNot { it.hiddenFromChatUi }
    }
    var previewAttachment by remember(message.sessionId, message.id) { mutableStateOf<ChatAttachment?>(null) }
    var showThinking by remember(message.sessionId, message.id) { mutableStateOf(false) }
    var justCopied by remember(message.id) { mutableStateOf(false) }

    LaunchedEffect(justCopied) {
        if (justCopied) {
            delay(1400L)
            justCopied = false
        }
    }
    val copyMessage: () -> Unit = {
        runCatching { copyToClipboard(context, "ForgeMind", message.content) }
            .onSuccess {
                justCopied = true
                onCopyText(context.getString(R.string.copied_to_clipboard))
            }
            .onFailure { onError(context.getString(R.string.chat_msg_copy_failed)) }
    }
    val hasBranch = branchSwitch != null && branchSwitch.totalCount > 1
    val copyDesc = stringResource(if (justCopied) R.string.action_copied else R.string.action_copy)

    val handoffMeta = remember(message.id, message.toolName, message.toolCallId, message.content) {
        com.forgemind.app.data.history.ChatLineagePolicy.parseHandoffCard(message)
    }
    if (handoffMeta != null) {
        HandoffContextCard(
            meta = handoffMeta,
            onOpenSource = handoffMeta.sourceSessionId?.let { srcId ->
                onOpenSourceSession?.let { opener -> { opener(srcId) } }
            },
            onCopy = copyMessage,
            justCopied = justCopied,
            contextAction = contextAction,
            showActions = showActions
        )
        return
    }

    if (isUser) {
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            if (message.content.isNotBlank()) {
                com.forgemind.app.ui.screens.chat.BranchableSelection(onBranchText, onQuoteText) {
                    val bubbleShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp)
                    if(searchFocus != null) com.forgemind.app.ui.screens.chat.SearchFocusedText(message.content, searchFocus.offset,
                        Modifier.widthIn(max = 300.dp).clip(bubbleShape).background(ForgeColors.UserBubbleBg).border(1.dp, ForgeColors.AccentText.copy(alpha = 0.24f), bubbleShape).padding(horizontal = 14.dp, vertical = 10.dp))
                    else Text(
                        text = com.forgemind.app.ui.screens.chat.highlightChatText(AnnotatedString(message.content)),
                        fontSize = ForgeType.Body,
                        lineHeight = 22.sp,
                        color = ForgeColors.TextPrimary,
                        modifier = Modifier
                            .widthIn(max = 300.dp)
                            .clip(bubbleShape)
                            .background(ForgeColors.UserBubbleBg)
                            .border(1.dp, ForgeColors.AccentText.copy(alpha = 0.24f), bubbleShape)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
            if (attachments.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                ChatAttachmentStrip(
                    attachments = attachments,
                    alignEnd = true,
                    onOpen = { previewAttachment = it },
                    onSave = onSaveAttachment,
                    onShare = { shareAttachmentExternally(context, it, onError) }
                )
            }
            if (showActions) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.offset(x = 10.dp)
                ) {
                    contextAction()
                    if (hasBranch && branchSwitch != null) BranchSwitcher(branchSwitch, onSelectBranch)
                    if (canRetry) {
                        MessageActionIcon(FmIcons.Refresh, stringResource(R.string.action_retry), onRetryClick)
                    }
                    if (canEdit) {
                        MessageActionIcon(FmIcons.Edit, stringResource(R.string.action_edit), onEditClick)
                    }
                    if (message.content.isNotBlank()) {
                        MessageActionIcon(
                            icon = if (justCopied) FmIcons.Check else FmIcons.Copy,
                            description = copyDesc,
                            onClick = copyMessage,
                            tint = if (justCopied) ForgeColors.AccentEmerald else ForgeColors.TextSecondary
                        )
                    }
                }
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Signed with the model's own name — the app never speaks as "ForgeMind".
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .background(ForgeColors.SurfaceElevated, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(FmIcons.AiSpark, contentDescription = null, tint = ForgeColors.TextSecondary, modifier = Modifier.size(12.dp))
                }
                Text(
                    text = (message.modelId?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "AI").let { name ->
                        when {
                            com.forgemind.app.voice.realtime.VoiceMessagePolicy.isDelegation(message) -> stringResource(R.string.voice_message_handoff_fmt, name)
                            com.forgemind.app.voice.realtime.VoiceMessagePolicy.isVoice(message) -> stringResource(R.string.voice_message_transcript_fmt, name)
                            else -> name
                        }
                    },
                    fontSize = ForgeType.Meta,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!providerLabel.isNullOrBlank()) {
                    Text(
                        text = providerLabel,
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (message.isStreaming) {
                    val streamTransition = rememberInfiniteTransition(label = "streamPulse")
                    val pulseAlpha by streamTransition.animateFloat(
                        initialValue = 0.35f,
                        targetValue = 1.0f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(650, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "streamAlpha"
                    )
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .graphicsLayer { alpha = pulseAlpha }
                            .background(ForgeColors.AccentText, CircleShape)
                    )
                }
            }

            if (message.thinking.isNotBlank()) {
                if(searchFocus?.inThinking == true) {
                    Text(stringResource(R.string.chat_msg_thinking_search), color = ForgeColors.AccentAmber)
                    com.forgemind.app.ui.screens.chat.BranchableSelection(onBranchText, onQuoteText) {
                        com.forgemind.app.ui.screens.chat.SearchFocusedText(message.thinking, searchFocus.offset)
                    }
                } else ThinkingAccordion(thinkingText = message.thinking)
            }

            if (cards.isNotEmpty()) {
                ToolCardsGroup(cards = cards, onRestoreSnapshot = onRestoreSnapshot, onToolQuickJump = onToolQuickJump)
            }

            if (preambleContent.isNotBlank() && message.isError && searchFocus == null) {
                com.forgemind.app.ui.screens.chat.BranchableSelection(onBranchText, onQuoteText) {
                    RichMarkdownText(
                        markdown = preambleContent,
                        onCopyCode = { code ->
                            runCatching { copyToClipboard(context, "Code", code) }
                                .onSuccess { onCopyText(context.getString(R.string.code_copied)) }
                                .onFailure { onError(context.getString(R.string.chat_msg_copy_failed)) }
                        },
                        onFeedback = onCopyText
                    )
                }
            }

            if (message.isError && searchFocus == null) {
                MessageErrorBlock(
                    details = message.content,
                    canRetry = canRetry,
                    onRetry = onRetryClick,
                    onChangeModel = onChangeModel,
                    onOpenApiJournal = onOpenApiJournal
                )
            } else if (message.content.isNotBlank()) {
                com.forgemind.app.ui.screens.chat.BranchableSelection(onBranchText, onQuoteText) {
                    if(searchFocus != null && !searchFocus.inThinking) com.forgemind.app.ui.screens.chat.SearchFocusedText(message.content, searchFocus.offset)
                    else RichMarkdownText(
                        markdown = message.content,
                        onCopyCode = { code ->
                            runCatching { copyToClipboard(context, "Code", code) }
                                .onSuccess { onCopyText(context.getString(R.string.code_copied)) }
                                .onFailure { onError(context.getString(R.string.chat_msg_copy_failed)) }
                        },
                        onFeedback = onCopyText
                    )
                }
            }

            if (attachments.isNotEmpty()) {
                ChatAttachmentStrip(
                    attachments = attachments,
                    alignEnd = false,
                    onOpen = { previewAttachment = it },
                    onSave = onSaveAttachment,
                    onShare = { shareAttachmentExternally(context, it, onError) }
                )
            }

            MessageUsageLabel(usageRecords,onOpenUsage)
            val hasTokens = message.promptTokens > 0 || message.completionTokens > 0
            if (showActions && (message.content.isNotBlank() || message.thinking.isNotBlank() || hasBranch || (canRetry && !message.isError) || hasTokens)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                    ) {
                        if (message.content.isNotBlank() && !message.isError) {
                            MessageActionIcon(
                                icon = if (justCopied) FmIcons.Check else FmIcons.Copy,
                                description = copyDesc,
                                onClick = copyMessage,
                                tint = if (justCopied) ForgeColors.AccentEmerald else ForgeColors.TextSecondary
                            )
                            MessageActionIcon(
                                icon = if (isSpeakingThis) FmIcons.Stop else FmIcons.Speaker,
                                description = stringResource(if (isSpeakingThis) R.string.tts_stop_speaking else R.string.tts_speak),
                                onClick = onSpeakClick,
                                active = isSpeakingThis
                            )
                        }
                        contextAction()
                        if (canEdit) MessageActionIcon(FmIcons.Edit, stringResource(R.string.action_edit), onEditClick)
                        if (message.thinking.isNotBlank()) TextButton(
                            onClick = {
                                if (onOpenThinking != null) onOpenThinking() else showThinking = true
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                        ) {
                            Text(stringResource(R.string.chat_msg_thoughts), maxLines = 1)
                        }
                        if (message.content.isNotBlank()) TextButton(
                            onClick = { onBranchText(message.content) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                        ) {
                            Text(stringResource(R.string.selection_branch), maxLines = 1)
                        }
                        if (canRetry && !message.isError) {
                            MessageActionIcon(FmIcons.Refresh, stringResource(R.string.action_regenerate), onRetryClick)
                        }
                        if (hasBranch && branchSwitch != null) BranchSwitcher(branchSwitch, onSelectBranch)
                    }
                    if (hasTokens) {
                        Text(
                            text = "${formatCompactCount(message.promptTokens)} → ${formatCompactCount(message.completionTokens)}",
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextTertiary,
                            modifier = Modifier.padding(start = 8.dp, end = 10.dp)
                        )
                    }
                }
            }
        }
    }

    if (showThinking && message.thinking.isNotBlank()) MessageThinkingDialog(
        text = message.thinking,
        onClose = { showThinking = false },
        onCopy = {
            runCatching {copyToClipboard(context, "Thinking", message.thinking)}
                .onSuccess {onCopyText(context.getString(R.string.copied_to_clipboard))}
                .onFailure {onError(context.getString(R.string.chat_msg_copy_failed))}
        }
    )
    previewAttachment?.let { att ->
        if (att.isChatImage()) {
            val batch = chatAttachmentBatch(attachments,att)
            FullscreenChatImageDialog(
                imageSource = att.localPath,
                title = att.name,
                onDismiss = { previewAttachment = null },
                onFeedback = onError,
                images = batch.filter { it.isChatImage() }.map { ChatImagePreview(it.localPath, it.name) }
            )
        } else InAppAttachmentViewerDialog(
            attachment = att,
            onDismiss = { previewAttachment = null },
            onSave = { onSaveAttachment(att) },
            onShare = { shareAttachmentExternally(context, att, onError) },
            onError = onError
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageErrorBlock(
    details: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onChangeModel: () -> Unit,
    onOpenApiJournal: (() -> Unit)?
) {
    val cleaned = remember(details) {
        details.trim().removePrefix("⚠️").removePrefix("⚠").trim()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeM)
            .background(ForgeColors.DangerRed.copy(alpha = 0.08f))
            .padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(FmIcons.Error, contentDescription = null, tint = ForgeColors.DangerRed, modifier = Modifier.size(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.msg_error_title),
                    fontSize = ForgeType.Body,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary
                )
                if (cleaned.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            text = cleaned,
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption,
                            lineHeight = 17.sp,
                            color = ForgeColors.TextSecondary
                        )
                    }
                }
            }
        }
        FlowRow(
            modifier = Modifier.padding(start = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (canRetry) {
                ForgeFilledButton(
                    text = stringResource(R.string.action_retry),
                    onClick = onRetry,
                    icon = FmIcons.Refresh
                )
            }
            ForgeActionPill(
                text = stringResource(R.string.action_change_model),
                onClick = onChangeModel,
                fontSize = ForgeType.Body,
                minHeight = 44.dp
            )
            if (onOpenApiJournal != null) ForgeActionPill(
                text = stringResource(R.string.api_journal_title), onClick = onOpenApiJournal,
                fontSize = ForgeType.Body, minHeight = 44.dp
            )
        }
    }
}

@Composable
private fun ThinkingAccordion(thinkingText: String) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .offset(x = (-8).dp)
                .heightIn(min = 36.dp)
                .clip(ForgeRadius.ShapeL)
                .clickable { expanded = !expanded }
                .padding(start = 8.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(FmIcons.Thinking, contentDescription = null, tint = ForgeColors.TextSecondary, modifier = Modifier.size(16.dp))
            Text(
                text = stringResource(R.string.thinking_card_header, thinkingText.length),
                fontSize = ForgeType.Meta,
                color = ForgeColors.TextSecondary
            )
            Icon(
                imageVector = if (expanded) FmIcons.ChevronUp else FmIcons.ChevronDown,
                contentDescription = null,
                tint = ForgeColors.TextSecondary,
                modifier = Modifier.size(16.dp)
            )
        }
        if (expanded) {
            SelectionContainer {
                Text(
                    text = thinkingText.trim(),
                    fontSize = ForgeType.Meta,
                    lineHeight = 19.sp,
                    color = ForgeColors.TextSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .clip(ForgeRadius.ShapeS)
                        .background(ForgeColors.AiBubbleBg)
                        .padding(12.dp)
                )
            }
        }
    }
}

/** All tool calls of one answer in a single block: "Actions: N · time", each row expands. */
@Composable
private fun ToolCardsGroup(
    cards: List<ToolExecutionCard>,
    onRestoreSnapshot: (String) -> Unit,
    onToolQuickJump: ((ToolQuickJump) -> Unit)? = null
) {
    val owner = cards.firstOrNull()?.callId
    var groupOpen by remember(owner) { mutableStateOf(false) }
    val blocks = remember(cards) { groupToolActions(cards) }
    val openSubgroups = remember(owner) { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    val expandedTools = remember(owner) { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    val subgroupScroll = remember(owner) { mutableMapOf<String, androidx.compose.foundation.lazy.LazyListState>() }
    val totalMs = remember(cards) { cards.sumOf { it.durationMs } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeM)
            .background(ForgeColors.AiBubbleBg)
            .padding(vertical = 4.dp)
    ) {
        if (cards.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .clickable { groupOpen = !groupOpen }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val time = formatToolDuration(totalMs)
                Text(
                    text = stringResource(R.string.tool_group_fmt, cards.size) + if (time.isNotEmpty()) " · $time" else "",
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary,
                    modifier = Modifier.weight(1f)
                )
                if (cards.any { it.status == ToolExecutionStatus.NEEDS_APPROVAL }) {
                    Icon(FmIcons.Hourglass, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                } else if (cards.any { it.status == ToolExecutionStatus.RUNNING }) {
                    CircularProgressIndicator(Modifier.size(14.dp), color = ForgeColors.AccentText, strokeWidth = 1.5.dp)
                    Spacer(Modifier.width(8.dp))
                }
                val errorCount = cards.count { it.status == ToolExecutionStatus.ERROR || it.status == ToolExecutionStatus.DENIED }
                if (errorCount > 0) {
                    Text(stringResource(R.string.tool_action_errors_fmt, errorCount), color = ForgeColors.DangerRed, fontSize = ForgeType.Caption)
                    Spacer(Modifier.width(8.dp))
                }
                Icon(
                    imageVector = if (groupOpen) FmIcons.ChevronUp else FmIcons.ChevronDown,
                    contentDescription = null,
                    tint = ForgeColors.TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        if (groupOpen || cards.size == 1) {
            androidx.compose.foundation.lazy.LazyColumn(
                state = androidx.compose.foundation.lazy.rememberLazyListState(),
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
            ) {
              items(count = blocks.size, key = { blocks[it].key }) { index ->
                val block = blocks[index]
                key(block.key) {
                    if (block.cards.size > 1 && block.target != null) {
                        val open = openSubgroups.getOrPut(block.key) {
                            block.cards.indices.any { expandedTools[toolActionStateKey(block.cards[it], block.startIndex + it)] == true }
                        }
                        ToolActionGroupView(
                            block = block, open = open, onToggle = { openSubgroups[block.key] = !open },
                            scrollState = subgroupScroll.getOrPut(block.key) { androidx.compose.foundation.lazy.LazyListState() },
                            expandedTools = expandedTools, onRestoreSnapshot = onRestoreSnapshot, onToolQuickJump = onToolQuickJump
                        )
                    } else {
                        val card = block.cards.single()
                        val cardKey = toolActionStateKey(card, block.startIndex)
                        ToolExecutionCardView(
                            card = card, onRestoreSnapshot = onRestoreSnapshot, onToolQuickJump = onToolQuickJump, inGroup = true,
                            expandedOverride = expandedTools[cardKey] ?: false, onExpandedChange = { expandedTools[cardKey] = it }
                        )
                    }
                }
              }
            }
        }
    }
}

@Composable
fun ToolExecutionCardView(
    card: ToolExecutionCard,
    onRestoreSnapshot: (String) -> Unit,
    inGroup: Boolean = false,
    onToolQuickJump: ((ToolQuickJump) -> Unit)? = null,
    expandedOverride: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null
) {
    var localExpanded by remember(card.callId) { mutableStateOf(false) }
    val expanded = expandedOverride ?: localExpanded
    val presentation = remember(card.toolName, card.argumentsJson, card.resultPreview, card.status, card.mcpServerName) {
        ToolCardPresentationFormatter.format(card)
    }
    val statusColor = when (card.status) {
        ToolExecutionStatus.RUNNING -> ForgeColors.AccentText
        ToolExecutionStatus.SUCCESS -> ForgeColors.AccentEmerald
        ToolExecutionStatus.ERROR, ToolExecutionStatus.DENIED -> ForgeColors.DangerRed
        ToolExecutionStatus.NEEDS_APPROVAL -> ForgeColors.AccentAmber
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (inGroup) Modifier
                else Modifier.clip(ForgeRadius.ShapeM).background(ForgeColors.AiBubbleBg)
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .clickable { val next = !expanded; localExpanded = next; onExpandedChange?.invoke(next) }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (card.status) {
                ToolExecutionStatus.RUNNING -> CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.6.dp,
                    color = statusColor
                )
                ToolExecutionStatus.SUCCESS -> Icon(FmIcons.CheckCircle, null, tint = statusColor, modifier = Modifier.size(15.dp))
                ToolExecutionStatus.ERROR, ToolExecutionStatus.DENIED -> Icon(FmIcons.Error, null, tint = statusColor, modifier = Modifier.size(15.dp))
                ToolExecutionStatus.NEEDS_APPROVAL -> Icon(FmIcons.Hourglass, null, tint = statusColor, modifier = Modifier.size(15.dp))
            }
            Surface(
                color = presentation.accentColor.copy(alpha = 0.14f),
                shape = ForgeRadius.ShapeXS
            ) {
                Text(
                    text = presentation.areaLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = presentation.accentColor,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = card.toolName,
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption,
                    fontWeight = FontWeight.Medium,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (presentation.targetSummary.isNotBlank()) {
                    Text(
                        text = presentation.targetSummary,
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        color = ForgeColors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (presentation.outcomeBadge.isNotBlank() && presentation.outcomeBadge != "…") {
                Surface(
                    color = statusColor.copy(alpha = 0.12f),
                    shape = ForgeRadius.ShapeXS
                ) {
                    Text(
                        text = presentation.outcomeBadge,
                        fontFamily = MonoFont,
                        fontSize = 10.sp,
                        color = statusColor,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
            val duration = if (card.status == ToolExecutionStatus.NEEDS_APPROVAL) "" else formatToolDuration(card.durationMs)
            if (duration.isNotEmpty()) {
                Text(duration, fontSize = 11.sp, color = ForgeColors.TextTertiary)
            }
            Icon(
                imageVector = if (expanded) FmIcons.ChevronUp else FmIcons.ChevronDown,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = ForgeColors.TextSecondary
            )
        }

        if (expanded) {
            Column(
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = stringResource(R.string.tool_args_prefix, card.argumentsJson),
                        fontFamily = MonoFont,
                        fontSize = ForgeType.Caption,
                        lineHeight = 17.sp,
                        color = ForgeColors.TextSecondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ForgeRadius.ShapeS)
                            .background(ForgeColors.BgDeep)
                            .padding(10.dp)
                    )
                }
                if (card.resultPreview.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            text = card.resultPreview,
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption,
                            lineHeight = 17.sp,
                            color = ForgeColors.TextPrimary,
                            maxLines = 14,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ForgeRadius.ShapeS)
                                .background(ForgeColors.BgDeep)
                                .padding(10.dp)
                        )
                    }
                }
                if (!card.diffText.isNullOrBlank()) {
                    UnifiedDiffView(diffText = card.diffText)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (presentation.quickJump != ToolQuickJump.NONE && onToolQuickJump != null) {
                        ForgeActionPill(
                            text = stringResource(R.string.chat_tool_jump_open),
                            onClick = { onToolQuickJump(presentation.quickJump) },
                            icon = FmIcons.OpenExternal,
                            accentColor = presentation.accentColor,
                            minHeight = 36.dp
                        )
                    }
                    if (!card.snapshotId.isNullOrBlank()) {
                        ForgeActionPill(
                            text = stringResource(R.string.action_revert_change),
                            onClick = { onRestoreSnapshot(card.snapshotId) },
                            icon = FmIcons.Restore,
                            containerColor = Color.Transparent,
                            contentColor = ForgeColors.AccentText,
                            accentColor = ForgeColors.AccentText,
                            fontSize = ForgeType.Meta,
                            minHeight = 36.dp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HandoffContextCard(
    meta: com.forgemind.app.data.history.HandoffCardMeta,
    onOpenSource: (() -> Unit)?,
    onCopy: () -> Unit,
    justCopied: Boolean,
    contextAction: @Composable () -> Unit,
    showActions: Boolean
) {
    var expanded by remember(meta.sourceSessionId, meta.body.length) { mutableStateOf(false) }
    val accent = if (meta.isContinue) ForgeColors.AccentEmerald else Color(0xFFA78BFA)
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = if (meta.isContinue) FmIcons.Forward else FmIcons.Layers,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(if (meta.isContinue) R.string.handoff_card_continue_title else R.string.handoff_card_merge_title),
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary
                    )
                    if (meta.sourceTitle.isNotBlank()) {
                        Text(
                            text = meta.sourceTitle,
                            fontSize = ForgeType.Caption,
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Surface(color = accent.copy(alpha = 0.14f), shape = ForgeRadius.ShapeXS) {
                    Text(
                        text = stringResource(if (meta.modeLabel == "summary") R.string.handoff_card_mode_summary else R.string.handoff_card_mode_full),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            if (expanded) {
                SelectionContainer {
                    Text(
                        text = meta.body,
                        fontSize = ForgeType.Caption,
                        lineHeight = 18.sp,
                        color = ForgeColors.TextSecondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ForgeRadius.ShapeS)
                            .background(ForgeColors.BgDeep)
                            .padding(10.dp)
                    )
                }
            } else {
                val preview = remember(meta.body) {
                    meta.body.lines().filter { it.isNotBlank() }.take(3).joinToString(" · ").take(180)
                }
                if (preview.isNotBlank()) {
                    Text(
                        text = preview,
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = stringResource(if (expanded) R.string.handoff_card_collapse else R.string.handoff_card_expand),
                        fontSize = ForgeType.Caption,
                        color = accent
                    )
                }
                if (onOpenSource != null) {
                    TextButton(
                        onClick = onOpenSource,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.handoff_card_open_source),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.AccentBlue
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (showActions) {
                    MessageActionIcon(
                        icon = if (justCopied) FmIcons.Check else FmIcons.Copy,
                        description = stringResource(if (justCopied) R.string.action_copied else R.string.action_copy),
                        onClick = onCopy
                    )
                    contextAction()
                }
            }
        }
    }
}

@Composable
fun UnifiedDiffView(diffText: String) {
    val scroll = rememberScrollState()
    val lines = remember(diffText) { diffText.lines().take(60) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeS)
            .background(ForgeColors.BgDeep)
    ) {
        Column(
            modifier = Modifier
                .horizontalScroll(scroll)
                .padding(vertical = 6.dp)
        ) {
            lines.forEach { line ->
                val bg = when {
                    line.startsWith("+") && !line.startsWith("+++") -> ForgeColors.DiffAddBg
                    line.startsWith("-") && !line.startsWith("---") -> ForgeColors.DiffDelBg
                    else -> Color.Transparent
                }
                val fg = when {
                    line.startsWith("+") && !line.startsWith("+++") -> ForgeColors.DiffAddText
                    line.startsWith("-") && !line.startsWith("---") -> ForgeColors.DiffDelText
                    line.startsWith("@@") -> ForgeColors.TextTertiary
                    else -> ForgeColors.TextSecondary
                }
                Text(
                    text = line,
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption,
                    lineHeight = 19.sp,
                    color = fg,
                    softWrap = false,
                    modifier = Modifier
                        .background(bg)
                        .padding(horizontal = 10.dp)
                )
            }
        }
    }
}

@Composable
fun ChatAttachmentCard(
    attachment: ChatAttachment,
    onImageClick: () -> Unit,
    onSaveClick: () -> Unit,
    onOpenClick: () -> Unit,
    onShareClick: () -> Unit,
    modifier: Modifier = Modifier.widthIn(min = 160.dp, max = 280.dp),
    inGallery: Boolean = false
) {
    Surface(
        color = ForgeColors.SurfaceElevated,
        shape = ForgeRadius.ShapeS,
        border = if (inGallery) null else androidx.compose.foundation.BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = modifier
    ) {
        val hasExistingImageFile by produceState(initialValue = false, attachment.localPath, attachment.kind) {
            value = attachment.isChatImage() && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                File(attachment.localPath).exists()
            }
        }
        Column(modifier = Modifier.padding(8.dp)) {
            if (hasExistingImageFile || (inGallery && attachment.isChatImage())) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (inGallery) 200.dp else 160.dp)
                        .clip(ForgeRadius.ShapeS)
                        .clickable { onImageClick() }
                ) {
                    if (hasExistingImageFile) AsyncImage(
                        model = File(attachment.localPath),
                        contentDescription = attachment.name,
                        contentScale = if (inGallery) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    ) else Text(
                        text = stringResource(R.string.file_not_found_name, attachment.name),
                        color = ForgeColors.TextSecondary,
                        fontSize = ForgeType.Caption,
                        modifier = Modifier.align(Alignment.Center).padding(12.dp)
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(28.dp)
                            .background(Color.Black.copy(alpha = 0.68f), CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = FmIcons.Expand,
                            contentDescription = stringResource(R.string.image_fullscreen_desc),
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            val fromAiTag = stringResource(R.string.tag_from_ai)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ForgeRadius.ShapeS)
                    .clickable { onOpenClick() }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val icon = when (attachment.kind) {
                    AttachmentKind.PDF -> FmIcons.FilePdf
                    AttachmentKind.AUDIO -> FmIcons.FileAudio
                    AttachmentKind.VIDEO -> FmIcons.FileVideo
                    AttachmentKind.CODE_TEXT -> FmIcons.FileCode
                    AttachmentKind.IMAGE -> FmIcons.Attach
                    AttachmentKind.BINARY -> FmIcons.Archive
                }
                Icon(icon, null, tint = ForgeColors.AccentBlue, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = attachment.name,
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.Medium,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(formatBytes(attachment.sizeBytes))
                            if (attachment.isFromAssistant) append(fromAiTag)
                        },
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ForgeIconButton(
                    icon = FmIcons.Download,
                    contentDescription = stringResource(R.string.action_save),
                    onClick = onSaveClick,
                    tint = ForgeColors.AccentEmerald,
                    containerColor = ForgeColors.SurfaceDark,
                    size = 30.dp,
                    iconSize = 15.dp,
                    cornerRadius = 8.dp
                )
                ForgeIconButton(
                    icon = FmIcons.OpenExternal,
                    contentDescription = stringResource(R.string.action_open),
                    onClick = onOpenClick,
                    tint = ForgeColors.TextPrimary,
                    containerColor = ForgeColors.SurfaceDark,
                    size = 30.dp,
                    iconSize = 15.dp,
                    cornerRadius = 8.dp
                )
                ForgeIconButton(
                    icon = FmIcons.Share,
                    contentDescription = stringResource(R.string.action_share),
                    onClick = onShareClick,
                    tint = ForgeColors.AccentBlue,
                    containerColor = ForgeColors.SurfaceDark,
                    size = 30.dp,
                    iconSize = 15.dp,
                    cornerRadius = 8.dp
                )
            }
        }
    }
}

internal sealed interface MdSegment {
    data class TextBlock(val text: String) : MdSegment
    data class CodeBlock(val lang: String, val code: String) : MdSegment
}

internal sealed interface MdRenderBlock {
    data class Heading(val level: Int, val text: AnnotatedString) : MdRenderBlock
    data object Divider : MdRenderBlock
    data class Paragraph(val text: AnnotatedString) : MdRenderBlock
    data class Table(val headers: List<AnnotatedString>, val rows: List<List<AnnotatedString>>) : MdRenderBlock
    data class Image(val alt: String, val source: String) : MdRenderBlock
    data class CodeBlock(val lang: String, val code: String) : MdRenderBlock
}

@Composable
fun RichMarkdownText(
    markdown: String,
    onCopyCode: (String) -> Unit,
    onFeedback: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val blocks = remember(markdown) { buildRichMarkdownBlocks(markdown) }
    var activeFullscreenImage by remember { mutableStateOf<MdRenderBlock.Image?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEachIndexed { blockIdx, block ->
            key("$blockIdx:${block::class.simpleName}") {
            when (block) {
                is MdRenderBlock.CodeBlock -> CodeSnippetCard(
                    lang = block.lang,
                    code = block.code,
                    onCopy = { onCopyCode(block.code) }
                )
                is MdRenderBlock.Table -> MarkdownTableView(
                    headers = block.headers,
                    rows = block.rows
                )
                is MdRenderBlock.Image -> ChatInlineImageCard(
                    alt = block.alt,
                    source = block.source,
                    onOpenFullscreen = { activeFullscreenImage = block },
                    onDownloadClick = {
                        ChatImageGalleryHelper.triggerDownloadWithToast(
                            context = context,
                            scope = scope,
                            source = block.source,
                            suggestedName = block.alt,
                            onFeedback = onFeedback
                        )
                    }
                )
                is MdRenderBlock.Heading -> {
                    val fontSize = when (block.level) {
                        1 -> 17.sp
                        2 -> 16.sp
                        else -> 15.sp
                    }
                    Text(
                        text = com.forgemind.app.ui.screens.chat.highlightChatText(block.text),
                        fontSize = fontSize,
                        fontWeight = FontWeight.Bold,
                        color = ForgeColors.TextPrimary
                    )
                }
                MdRenderBlock.Divider -> {
                    HorizontalDivider(color = ForgeColors.BorderSubtle, modifier = Modifier.padding(vertical = 2.dp))
                }
                is MdRenderBlock.Paragraph -> Text(
                    text = com.forgemind.app.ui.screens.chat.highlightChatText(block.text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ForgeColors.TextPrimary
                )
            }
            }
        }
    }

    activeFullscreenImage?.let { img ->
        FullscreenChatImageDialog(
            imageSource = img.source,
            title = img.alt.ifBlank { img.source.substringAfterLast('/').substringBefore('?').ifBlank { "Image" } },
            onDismiss = { activeFullscreenImage = null },
            onFeedback = { msg ->
                if (onFeedback != null) onFeedback(msg)
                else android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun ChatInlineImageCard(
    alt: String,
    source: String,
    onOpenFullscreen: () -> Unit,
    onDownloadClick: () -> Unit
) {
    val coilModel = remember(source) { ChatImageGalleryHelper.resolveCoilModel(source) }
    Surface(
        color = ForgeColors.SurfaceElevated,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = Modifier.widthIn(min = 160.dp, max = 320.dp)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 96.dp, max = 280.dp)
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = if (alt.isBlank()) 12.dp else 0.dp, bottomEnd = if (alt.isBlank()) 12.dp else 0.dp))
                    .background(ForgeColors.BgDeep)
                    .clickable { onOpenFullscreen() },
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = coilModel,
                    contentDescription = alt.ifBlank { "Image" },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = onDownloadClick,
                        modifier = Modifier
                            .size(32.dp)
                            .background(Color.Black.copy(alpha = 0.72f), CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                    ) {
                        Icon(
                            imageVector = FmIcons.Download,
                            contentDescription = stringResource(R.string.image_download_btn),
                            tint = ForgeColors.AccentEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = onOpenFullscreen,
                        modifier = Modifier
                            .size(32.dp)
                            .background(Color.Black.copy(alpha = 0.72f), CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                    ) {
                        Icon(
                            imageVector = FmIcons.Expand,
                            contentDescription = stringResource(R.string.image_fullscreen_desc),
                            tint = Color.White,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }
            if (alt.isNotBlank()) {
                Text(
                    text = alt,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun MarkdownTableView(
    headers: List<AnnotatedString>,
    rows: List<List<AnnotatedString>>
) {
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    if (colCount == 0) return
    val hScroll = rememberScrollState()
    val colWidths = remember(headers, rows) {
        (0 until colCount).map { col ->
            val hLen = headers.getOrNull(col)?.text?.length ?: 4
            val rLen = rows.maxOfOrNull { it.getOrNull(col)?.text?.length ?: 0 } ?: 0
            val maxChars = maxOf(hLen, rLen)
            (maxChars * 7 + 26).coerceIn(84, 240).dp
        }
    }

    Surface(
        color = ForgeColors.SurfaceDark,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle)
    ) {
        Column(modifier = Modifier.horizontalScroll(hScroll)) {
            Row(
                modifier = Modifier
                    .background(ForgeColors.SurfaceElevated)
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (c in 0 until colCount) {
                    Text(
                        text = com.forgemind.app.ui.screens.chat.highlightChatText(headers.getOrNull(c) ?: AnnotatedString("")),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.Bold,
                        color = ForgeColors.AccentBlue,
                        modifier = Modifier
                            .width(colWidths[c])
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            HorizontalDivider(color = ForgeColors.BorderSubtle)
            rows.forEachIndexed { rIdx, row ->
                val rowBg = if (rIdx % 2 == 1) ForgeColors.SurfaceCard else Color.Transparent
                Row(
                    modifier = Modifier
                        .background(rowBg)
                        .padding(vertical = 5.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    for (c in 0 until colCount) {
                        Text(
                            text = com.forgemind.app.ui.screens.chat.highlightChatText(row.getOrNull(c) ?: AnnotatedString("")),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextPrimary,
                            modifier = Modifier
                                .width(colWidths[c])
                                .padding(horizontal = 8.dp, vertical = 1.dp)
                        )
                    }
                }
                if (rIdx < rows.lastIndex) {
                    HorizontalDivider(color = ForgeColors.BorderSubtle.copy(alpha = 0.45f))
                }
            }
        }
    }
}

@Composable
private fun CodeSnippetCard(
    lang: String,
    code: String,
    onCopy: () -> Unit
) {
    val hScroll = rememberScrollState()
    var justCopied by remember(code) { mutableStateOf(false) }
    var showLivePreview by remember { mutableStateOf(false) }
    val normLang = lang.trim().lowercase()
    val canLivePreview = remember(normLang, code) {
        normLang in setOf("html", "htm", "svg") ||
            (normLang in setOf("xml", "") && (code.contains("<svg", ignoreCase = true) || code.contains("<!doctype html", ignoreCase = true) || code.contains("<html", ignoreCase = true)))
    }
    LaunchedEffect(justCopied) {
        if (justCopied) {
            delay(1400L)
            justCopied = false
        }
    }
    Surface(
        color = ForgeColors.SurfaceDark,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.Divider),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ForgeColors.SurfaceElevated)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = FmIcons.FileCode,
                        contentDescription = null,
                        tint = ForgeColors.AccentBlue,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = lang.ifBlank { "code" },
                        fontFamily = MonoFont,
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentBlue,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (canLivePreview) {
                        Row(
                            modifier = Modifier
                                .clip(ForgeRadius.ShapeXS)
                                .background(ForgeColors.AccentEmerald.copy(alpha = 0.16f))
                                .border(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.55f), ForgeRadius.ShapeXS)
                                .clickable { showLivePreview = true }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = FmIcons.Play,
                                contentDescription = null,
                                tint = ForgeColors.AccentEmerald,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = stringResource(R.string.action_live_preview),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.AccentEmerald,
                                maxLines = 1
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .clip(ForgeRadius.ShapeXS)
                            .background(ForgeColors.SurfaceDark)
                            .border(1.dp, ForgeColors.BorderHighlight.copy(alpha = 0.7f), ForgeRadius.ShapeXS)
                            .clickable {
                                onCopy()
                                justCopied = true
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (justCopied) FmIcons.Check else FmIcons.Copy,
                            contentDescription = null,
                            tint = if (justCopied) ForgeColors.AccentEmerald else ForgeColors.TextPrimary,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (justCopied) stringResource(R.string.action_copied) else stringResource(R.string.action_copy),
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.Medium,
                            color = if (justCopied) ForgeColors.AccentEmerald else ForgeColors.TextPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(hScroll)
                    .padding(10.dp)
            ) {
                Text(
                    text = com.forgemind.app.ui.screens.chat.highlightChatText(AnnotatedString(code)),
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption,
                    lineHeight = 16.sp,
                    color = ForgeColors.TextPrimary
                )
            }
        }
    }

    if (showLivePreview) {
        HtmlLivePreviewDialog(
            lang = normLang,
            code = code,
            onDismiss = { showLivePreview = false }
        )
    }
}

@Suppress("SetJavaScriptEnabled")
@Composable
private fun HtmlLivePreviewDialog(
    lang: String,
    code: String,
    onDismiss: () -> Unit
) {
    var lightBg by remember { mutableStateOf(false) }
    val isFullDoc = remember(code) {
        code.contains("<html", ignoreCase = true) || code.contains("<!doctype", ignoreCase = true)
    }
    val htmlPayload = remember(lang, code, lightBg, isFullDoc) {
        if (isFullDoc) {
            code
        } else {
            val bg = if (lightBg) "#FFFFFF" else "#0F172A"
            val fg = if (lightBg) "#0F172A" else "#E2E8F0"
            """
            <!DOCTYPE html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <style>
                body { margin: 12px; background: $bg; color: $fg; font-family: system-ui, sans-serif; }
                svg { max-width: 100%; height: auto; }
              </style>
            </head>
            <body>
            $code
            </body>
            </html>
            """.trimIndent()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = ForgeColors.SurfaceDark,
            shape = ForgeRadius.ShapeM,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(min = 320.dp, max = 660.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ForgeColors.SurfaceElevated)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.live_preview_title_fmt, lang.ifBlank { "html" }.uppercase()),
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.Bold,
                        color = ForgeColors.TextPrimary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!isFullDoc) {
                            IconButton(
                                onClick = { lightBg = !lightBg },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = if (lightBg) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                                    contentDescription = stringResource(R.string.settings_tab_theme),
                                    tint = ForgeColors.AccentBlue,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                            Icon(FmIcons.Close, stringResource(R.string.action_close), tint = ForgeColors.TextSecondary)
                        }
                    }
                }
                HorizontalDivider(color = ForgeColors.BorderSubtle)
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                        }
                    },
                    update = { webView ->
                        if (webView.tag != htmlPayload) {
                            webView.tag = htmlPayload
                            webView.loadDataWithBaseURL("https://preview.local/", htmlPayload, "text/html", "UTF-8", null)
                        }
                    },
                    onRelease = { webView ->
                        webView.stopLoading()
                        webView.loadUrl("about:blank")
                        webView.destroy()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            }
        }
    }
}

internal fun splitMarkdownSegments(raw: String): List<MdSegment> {
    val result = mutableListOf<MdSegment>()
    val lines = raw.lines()
    val textBuf = StringBuilder()
    var inCode = false
    var fenceLen = 0
    var codeLang = ""
    val codeBuf = StringBuilder()

    for (line in lines) {
        val trimmed = line.trimStart()
        val backtickCount = trimmed.takeWhile { it == '`' }.length
        if (!inCode && backtickCount >= 3) {
            if (textBuf.isNotEmpty()) {
                result += MdSegment.TextBlock(textBuf.toString().trimEnd())
                textBuf.clear()
            }
            inCode = true
            fenceLen = backtickCount
            codeLang = trimmed.drop(backtickCount).trim()
            codeBuf.clear()
        } else if (inCode && backtickCount >= fenceLen && trimmed.drop(backtickCount).isBlank()) {
            result += MdSegment.CodeBlock(codeLang, codeBuf.toString().trimEnd())
            inCode = false
            fenceLen = 0
            codeLang = ""
            codeBuf.clear()
        } else if (inCode) {
            if (codeBuf.isNotEmpty()) codeBuf.append('\n')
            codeBuf.append(line)
        } else {
            if (textBuf.isNotEmpty()) textBuf.append('\n')
            textBuf.append(line)
        }
    }

    if (inCode) {
        result += MdSegment.CodeBlock(codeLang, codeBuf.toString())
    } else if (textBuf.isNotEmpty()) {
        result += MdSegment.TextBlock(textBuf.toString())
    }
    return result
}

private val INLINE_MARKERS = charArrayOf('*', '`', '[')

private fun parseMarkdownLinkAt(text: String, startIndex: Int): Triple<String, String, Int>? {
    if (startIndex >= text.length || text[startIndex] != '[') return null
    val closeBracket = text.indexOf(']', startIndex + 1)
    if (closeBracket <= startIndex + 1 || closeBracket + 1 >= text.length) return null
    if (text[closeBracket + 1] != '(') return null
    val label = text.substring(startIndex + 1, closeBracket)
    if (label.contains('\n') || label.contains('[')) return null
    var depth = 1
    var j = closeBracket + 2
    while (j < text.length && depth > 0) {
        when (text[j]) {
            '(' -> depth++
            ')' -> depth--
            '\n', '\r' -> return null
        }
        if (depth > 0) j++
    }
    if (depth != 0 || j <= closeBracket + 2) return null
    var url = text.substring(closeBracket + 2, j).trim()
    if (url.startsWith('<') && url.endsWith('>') && url.length > 2) {
        url = url.substring(1, url.length - 1).trim()
    }
    val quoteIdx = url.indexOfFirst { it == '"' || it == '\'' }
    if (quoteIdx > 0 && url[quoteIdx - 1].isWhitespace()) {
        url = url.substring(0, quoteIdx).trim()
    }
    val safeScheme = url.startsWith("https://", ignoreCase = true) ||
        url.startsWith("http://", ignoreCase = true) ||
        url.startsWith("mailto:", ignoreCase = true)
    if (!safeScheme) return null
    return Triple(label, url, j + 1)
}

private fun isTableSeparatorRow(line: String): Boolean {
    val t = line.trim()
    if (!t.contains('|') || !t.contains('-')) return false
    val cells = t.trim('|').split('|').map { it.trim() }
    return cells.isNotEmpty() && cells.all { cell ->
        cell.isNotEmpty() && cell.all { ch -> ch == '-' || ch == ':' || ch == ' ' } && cell.contains('-')
    }
}

private fun parseTableCells(line: String): List<AnnotatedString> =
    line.trim().trim('|').split('|').map { parseInlineMarkdown(it.trim()) }

private val MD_INLINE_IMAGE_REGEX = Regex(
    """(?:\[\s*)?!\[([^\]]*)\]\(([^)]+)\)(?:\s*\]\([^)]*\))?"""
)

private fun cleanMarkdownImageTarget(rawTarget: String): String {
    var s = rawTarget.trim()
    if (s.startsWith('<') && s.endsWith('>') && s.length > 2) {
        s = s.substring(1, s.length - 1).trim()
    }
    if (!s.startsWith("data:", ignoreCase = true)) {
        val quoteIdx = s.indexOfFirst { it == '"' || it == '\'' }
        if (quoteIdx > 0 && s[quoteIdx - 1].isWhitespace()) {
            s = s.substring(0, quoteIdx).trim()
        }
    }
    return s
}

internal fun buildRichMarkdownBlocks(markdown: String): List<MdRenderBlock> {
    val segments = splitMarkdownSegments(markdown)
    val blocks = ArrayList<MdRenderBlock>(segments.size * 2)
    val pendingLines = ArrayList<String>()

    fun flushPending() {
        if (pendingLines.isEmpty()) return
        val nonBlankCheck = pendingLines.any { it.isNotBlank() }
        if (!nonBlankCheck) {
            pendingLines.clear()
            return
        }
        val annotated = buildAnnotatedString {
            pendingLines.forEachIndexed { idx, l ->
                if (idx > 0) append('\n')
                appendInlineMarkdown(this, l)
            }
        }
        blocks += MdRenderBlock.Paragraph(annotated)
        pendingLines.clear()
    }

    for (seg in segments) {
        when (seg) {
            is MdSegment.CodeBlock -> {
                flushPending()
                blocks += MdRenderBlock.CodeBlock(seg.lang, seg.code)
            }
            is MdSegment.TextBlock -> {
                val lines = seg.text.lines()
                var idx = 0
                while (idx < lines.size) {
                    val line = lines[idx]
                    val nextLine = lines.getOrNull(idx + 1)
                    if (line.trim().contains('|') && nextLine != null && isTableSeparatorRow(nextLine)) {
                        flushPending()
                        val headers = parseTableCells(line)
                        val rows = mutableListOf<List<AnnotatedString>>()
                        idx += 2
                        while (idx < lines.size && lines[idx].trim().contains('|') && lines[idx].trim().isNotEmpty()) {
                            if (!isTableSeparatorRow(lines[idx])) {
                                rows += parseTableCells(lines[idx])
                            }
                            idx++
                        }
                        blocks += MdRenderBlock.Table(headers, rows)
                        continue
                    }
                    when {
                        line.startsWith("### ") -> {
                            flushPending()
                            blocks += MdRenderBlock.Heading(3, parseInlineMarkdown(line.removePrefix("### ")))
                        }
                        line.startsWith("## ") -> {
                            flushPending()
                            blocks += MdRenderBlock.Heading(2, parseInlineMarkdown(line.removePrefix("## ")))
                        }
                        line.startsWith("# ") -> {
                            flushPending()
                            blocks += MdRenderBlock.Heading(1, parseInlineMarkdown(line.removePrefix("# ")))
                        }
                        line.startsWith("---") && line.trim().all { it == '-' } -> {
                            flushPending()
                            blocks += MdRenderBlock.Divider
                        }
                        line.contains("![") && MD_INLINE_IMAGE_REGEX.containsMatchIn(line) -> {
                            var cursor = 0
                            for (match in MD_INLINE_IMAGE_REGEX.findAll(line)) {
                                val before = line.substring(cursor, match.range.first).trim()
                                if (before.isNotEmpty()) {
                                    pendingLines += before
                                }
                                val alt = match.groupValues[1].trim()
                                val target = cleanMarkdownImageTarget(match.groupValues[2])
                                if (target.isNotEmpty()) {
                                    flushPending()
                                    blocks += MdRenderBlock.Image(alt = alt, source = target)
                                }
                                cursor = match.range.last + 1
                            }
                            val after = line.substring(cursor).trim()
                            if (after.isNotEmpty()) {
                                pendingLines += after
                            }
                        }
                        else -> pendingLines += line
                    }
                    idx++
                }
                flushPending()
            }
        }
    }
    return blocks
}

private fun parseInlineMarkdown(line: String): AnnotatedString = buildAnnotatedString {
    appendInlineMarkdown(this, line)
}

private fun appendInlineMarkdown(builder: AnnotatedString.Builder, line: String) {
    val cleanLine = when {
        line.startsWith("- ") -> "• " + line.drop(2)
        line.startsWith("* ") -> "• " + line.drop(2)
        else -> line
    }
    var i = 0
    val len = cleanLine.length
    while (i < len) {
        val next = cleanLine.indexOfAny(INLINE_MARKERS, startIndex = i)
        if (next < 0) {
            builder.append(cleanLine, i, len)
            break
        }
        if (next > i) {
            builder.append(cleanLine, i, next)
            i = next
        }
        when {
            cleanLine.startsWith("**", i) -> {
                val end = cleanLine.indexOf("**", i + 2)
                if (end > i + 2) {
                    builder.withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(cleanLine, i + 2, end)
                    }
                    i = end + 2
                } else {
                    builder.append("**")
                    i += 2
                }
            }
            cleanLine[i] == '`' -> {
                val end = cleanLine.indexOf('`', i + 1)
                if (end > i + 1) {
                    builder.withStyle(
                        SpanStyle(
                            fontFamily = MonoFont,
                            background = ForgeColors.SurfaceElevated,
                            color = ForgeColors.TextPrimary,
                            fontSize = ForgeType.Meta
                        )
                    ) {
                        append(cleanLine, i + 1, end)
                    }
                    i = end + 1
                } else {
                    builder.append('`')
                    i++
                }
            }
            cleanLine[i] == '[' -> {
                val parsed = parseMarkdownLinkAt(cleanLine, i)
                if (parsed != null) {
                    val (label, url, nextIdx) = parsed
                    builder.withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = TextLinkStyles(
                                style = SpanStyle(
                                    color = ForgeColors.AccentBlue,
                                    textDecoration = TextDecoration.Underline
                                )
                            )
                        )
                    ) {
                        append(label)
                    }
                    i = nextIdx
                } else {
                    builder.append('[')
                    i++
                }
            }
            cleanLine[i] == '*' && (i + 1 < len && !cleanLine[i + 1].isWhitespace()) -> {
                val end = cleanLine.indexOf('*', i + 1)
                if (end > i + 1) {
                    builder.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(cleanLine, i + 1, end)
                    }
                    i = end + 1
                } else {
                    builder.append('*')
                    i++
                }
            }
            else -> {
                builder.append(cleanLine[i])
                i++
            }
        }
    }
}
