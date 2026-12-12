package com.forgemind.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.web.BrowserCookieCodec

/** Human-in-the-loop banner shown when an agent browser tab hits a human verification gate. */
@Composable
fun BrowserHumanActionBanner(
    vm: MainViewModel,
    onOpenTab: ((String) -> Unit)? = null
) {
    val notice by vm.browserHumanActionNeeded.collectAsState()
    val current = notice ?: return
    val host = remember(current.url) {
        BrowserCookieCodec.extractHost(current.url).ifBlank { current.url.take(40) }
    }
    Surface(
        color = ForgeColors.AccentAmber.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.55f)),
        shape = ForgeRadius.ShapeS,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                FmIcons.Warning,
                contentDescription = null,
                tint = ForgeColors.AccentAmber,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.browser_human_action_title),
                    fontSize = ForgeType.Caption,
                    fontWeight = FontWeight.Bold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "[${current.tabId}] $host · ${current.reason}",
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = {
                    if (onOpenTab != null) {
                        onOpenTab(current.tabId)
                    } else {
                        vm.openAgentBrowserForHumanAction(current.tabId)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ForgeColors.AccentAmber,
                    contentColor = Color(0xFF1A1200)
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 36.dp)
            ) {
                Text(
                    text = stringResource(R.string.browser_human_action_open_tab),
                    fontSize = ForgeType.Caption,
                    fontWeight = FontWeight.Bold
                )
            }
            IconButton(
                onClick = { vm.dismissBrowserHumanAction() },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    FmIcons.Close,
                    contentDescription = stringResource(R.string.action_cancel),
                    tint = ForgeColors.TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/** The run belongs to the application; waiting for approval must be visible in every section. */
@Composable
fun AgentRunPanel(vm: MainViewModel) {
    val taskPause by vm.taskPauseState.collectAsState()
    val requests by vm.activeApiRequests.collectAsState()
    val runningSessionId by vm.runningAgentSessionId.collectAsState()
    val runningIds by vm.runningAgentSessionIds.collectAsState()
    val running = runningIds.isNotEmpty()
    val banner by vm.agentStatusBanner.collectAsState()
    val message by vm.runningAgentMessage.collectAsState()
    val approvals by vm.pendingApprovals.collectAsState()
    val fallback by vm.pendingModelFallback.collectAsState()
    var expanded by remember { mutableStateOf(false) }

    if (running || approvals.isNotEmpty() || fallback != null) {
        val statusColor = when {
            approvals.isNotEmpty() || fallback != null -> ForgeColors.AccentAmber
            taskPause == com.forgemind.app.agent.tasks.TaskPauseState.PAUSED -> ForgeColors.AccentAmber
            else -> ForgeColors.AccentEmerald
        }
        val statusText = when {
            taskPause == com.forgemind.app.agent.tasks.TaskPauseState.PAUSED -> stringResource(R.string.task_status_paused)
            approvals.isNotEmpty() -> stringResource(R.string.agent_panel_waiting_approval)
            fallback != null -> stringResource(R.string.agent_panel_waiting_fallback)
            message?.thinking?.isNotBlank() == true && message?.content.isNullOrBlank() -> stringResource(R.string.agent_panel_thinking)
            else -> banner ?: stringResource(R.string.agent_panel_working)
        }
        Surface(
            color = ForgeColors.SurfaceCard,
            border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f)),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 340.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        onClick = { expanded = !expanded },
                        shape = ForgeRadius.ShapeFull,
                        color = ForgeColors.SurfaceElevated,
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 34.dp)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            StatusDot(color = statusColor, size = 7.dp)
                            if (runningIds.size > 1) {
                                ForgeBadge(text = "${runningIds.size}", color = ForgeColors.AccentEmerald)
                            }
                            Text(
                                text = statusText,
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.Medium,
                                color = ForgeColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (expanded) FmIcons.ChevronUp else FmIcons.ChevronDown,
                                contentDescription = null,
                                tint = ForgeColors.TextTertiary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    ForgeActionPill(
                        text = stringResource(R.string.agent_panel_to_chat),
                        icon = FmIcons.Chat,
                        onClick = vm::openRunningAgentChat,
                        borderColor = ForgeColors.BorderSubtle,
                        fontSize = ForgeType.Caption,
                        minHeight = 34.dp,
                        horizontalPadding = 10.dp
                    )
                    ForgeActionPill(
                        text = stringResource(R.string.action_stop),
                        icon = FmIcons.Stop,
                        onClick = { vm.stopAgent(runningSessionId) },
                        accentColor = ForgeColors.DangerRed,
                        contentColor = ForgeColors.DangerRed,
                        containerColor = ForgeColors.DangerRed.copy(alpha = 0.14f),
                        borderColor = ForgeColors.DangerRed.copy(alpha = 0.35f),
                        fontSize = ForgeType.Caption,
                        minHeight = 34.dp,
                        horizontalPadding = 10.dp
                    )
                }

                TaskPlanStrip(vm, forRunningChat = true)

                if (running) requests.lastOrNull { it.record.sessionId == runningSessionId }?.let { request ->
                    var now by remember(request.record.id) { mutableLongStateOf(System.nanoTime()) }
                    LaunchedEffect(request.record.id) { while (true) { now = System.nanoTime(); kotlinx.coroutines.delay(250) } }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (request.phase in setOf("connecting", "sending"))
                                stringResource(R.string.api_request_sending_timer, request.elapsedSeconds(now))
                            else stringResource(R.string.api_request_timer, request.elapsedSeconds(now), request.idleRemainingSeconds(now)),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        ForgeActionPill(
                            text = stringResource(R.string.api_journal_title),
                            onClick = { vm.openApiJournal(request.record.sessionId.takeIf { it.isNotBlank() }) },
                            borderColor = ForgeColors.BorderSubtle,
                            fontSize = ForgeType.Caption,
                            minHeight = 28.dp,
                            horizontalPadding = 9.dp,
                            verticalPadding = 3.dp
                        )
                    }
                }

                if (expanded) {
                    Text(
                        text = stringResource(
                            R.string.agent_execution_budgets,
                            com.forgemind.app.agent.codemode.CodeModeEngine.MAX_CALLS_PER_SCRIPT,
                            com.forgemind.app.web.AgentBrowserController.BATCH_STEP_LIMIT
                        ),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextTertiary,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    val previewText = message?.thinking?.takeLast(1200)?.takeIf { it.isNotBlank() }
                        ?: message?.content?.takeLast(1200).orEmpty()
                    if (previewText.isNotBlank()) {
                        Surface(
                            shape = ForgeRadius.ShapeS,
                            color = ForgeColors.BgDeep.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp)
                        ) {
                            Text(
                                text = previewText,
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }

                approvals.firstOrNull()?.let {
                    PendingApprovalBanner(
                        it,
                        onAllow = { vm.resolveApproval(it.id, true) },
                        onDeny = { vm.resolveApproval(it.id, false) },
                        onEditArguments = { value -> vm.updateApprovalArguments(it.id, value) },
                        onRemember = { vm.rememberApproval(it.id) },
                        queueSize = approvals.size,
                        inOtherChat = true,
                        onOpenChat = vm::openRunningAgentChat
                    )
                }
                fallback?.let {
                    ModelFallbackBanner(
                        it,
                        onSwitch = { vm.resolveModelFallback(it.id, true) },
                        onCancel = { vm.resolveModelFallback(it.id, false) },
                        inOtherChat = true,
                        onOpenChat = vm::openRunningAgentChat
                    )
                }
            }
        }
    }
}
