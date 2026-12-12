package com.forgemind.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.agent.tasks.*
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType

@Composable
fun TaskPlanStrip(vm: MainViewModel, forRunningChat: Boolean = false) {
    val ownedTask by (if (forRunningChat) vm.runningTaskPlan else vm.currentTaskPlan).collectAsState()
    val current by vm.currentSessionId.collectAsState()
    val runningFocus by vm.runningAgentSessionId.collectAsState()
    val runningIds by vm.runningAgentSessionIds.collectAsState()
    val pausesBySession by vm.taskPauseStatesBySession.collectAsState()
    val sid = (if (forRunningChat) runningFocus else current) ?: return
    val task = ownedTask?.forSession(sid)
    val live = sid in runningIds
    val pause = pausesBySession[sid] ?: TaskPauseState.IDLE
    if (task?.planningEnabled != true) return

    val steps = task.plan.steps
    val doneCount = steps.count { it.status == PlanStepStatus.DONE }
    val progressRatio = if (steps.isNotEmpty()) doneCount.toFloat() / steps.size.toFloat() else null
    val progressSuffix = steps.takeIf { it.isNotEmpty() }?.let { "$doneCount/${it.size}" }
    val activeStepTitle = steps.firstOrNull { it.status == PlanStepStatus.RUNNING }?.title
    val statusColor = taskStatusColor(task.status, live, pause)
    val statusFallback = stringResource(
        if (live && pause == TaskPauseState.PAUSED) R.string.task_status_paused else taskStatusLabel(task.status)
    )
    val summaryText = activeStepTitle ?: task.plan.goal.takeIf { it.isNotBlank() } ?: statusFallback

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 3.dp),
        shape = ForgeRadius.ShapeM,
        color = ForgeColors.SurfaceCard,
        border = BorderStroke(
            1.dp,
            if (live) statusColor.copy(alpha = 0.42f) else ForgeColors.BorderHighlight.copy(alpha = 0.55f)
        ),
        tonalElevation = 1.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                val compactControls = maxWidth < 460.dp
                val ultraNarrow = maxWidth < 290.dp
                val planLabel = when {
                    ultraNarrow && progressSuffix != null -> progressSuffix
                    progressSuffix != null -> "${stringResource(R.string.task_plan_title)} $progressSuffix"
                    else -> stringResource(R.string.task_plan_title)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Surface(
                        onClick = { vm.openTaskPlan(sid) },
                        shape = ForgeRadius.ShapeFull,
                        color = statusColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.32f)),
                        contentColor = ForgeColors.TextPrimary
                    ) {
                        Row(
                            modifier = Modifier
                                .height(28.dp)
                                .padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                FmIcons.Checklist,
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = planLabel,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Text(
                        text = summaryText,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { vm.openTaskPlan(sid) }
                            .padding(horizontal = 2.dp, vertical = 4.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 12.sp,
                        color = if (activeStepTitle != null) ForgeColors.TextPrimary else ForgeColors.TextSecondary
                    )

                    if (live) {
                        val actionDesc = stringResource(
                            when (pause) {
                                TaskPauseState.IDLE -> R.string.task_pause_button
                                TaskPauseState.REQUESTED -> R.string.task_cancel_pause
                                TaskPauseState.PAUSED -> R.string.task_resume
                            }
                        )
                        val actionIcon = when (pause) {
                            TaskPauseState.IDLE -> FmIcons.Pause
                            TaskPauseState.REQUESTED -> FmIcons.Close
                            TaskPauseState.PAUSED -> FmIcons.Play
                        }
                        val actionTint = when (pause) {
                            TaskPauseState.IDLE -> ForgeColors.TextPrimary
                            TaskPauseState.REQUESTED -> ForgeColors.AccentAmber
                            TaskPauseState.PAUSED -> ForgeColors.AccentText
                        }
                        val actionBg = when (pause) {
                            TaskPauseState.IDLE -> ForgeColors.SurfaceElevated
                            TaskPauseState.REQUESTED -> ForgeColors.AccentAmber.copy(alpha = 0.18f)
                            TaskPauseState.PAUSED -> ForgeColors.AccentFill.copy(alpha = 0.22f)
                        }
                        val actionBorder = when (pause) {
                            TaskPauseState.IDLE -> BorderStroke(1.dp, ForgeColors.BorderSubtle)
                            TaskPauseState.REQUESTED -> BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.45f))
                            TaskPauseState.PAUSED -> BorderStroke(1.dp, ForgeColors.AccentText.copy(alpha = 0.5f))
                        }
                        val onAction: () -> Unit = when (pause) {
                            TaskPauseState.IDLE -> ({ vm.requestTaskPause(sid) })
                            TaskPauseState.REQUESTED, TaskPauseState.PAUSED -> ({ vm.resumeLiveTask(sid) })
                        }

                        Surface(
                            onClick = onAction,
                            shape = ForgeRadius.ShapeFull,
                            color = actionBg,
                            border = actionBorder,
                            contentColor = actionTint
                        ) {
                            Row(
                                modifier = Modifier
                                    .height(28.dp)
                                    .padding(horizontal = if (compactControls) 9.dp else 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    actionIcon,
                                    contentDescription = actionDesc,
                                    tint = actionTint,
                                    modifier = Modifier.size(14.dp)
                                )
                                if (!compactControls) {
                                    Text(
                                        text = actionDesc,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (progressRatio != null) {
                LinearProgressIndicator(
                    progress = { progressRatio.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = if (doneCount == steps.size) ForgeColors.AccentEmerald else statusColor,
                    trackColor = ForgeColors.BorderSubtle.copy(alpha = 0.35f)
                )
            }
        }
    }
}

@Composable
fun TaskPlanDialog(vm: MainViewModel) {
    val sid by vm.taskPlanDialogSession.collectAsState()
    val sessionId = sid ?: return
    val ownedTask by vm.taskPlanDialogState.collectAsState()
    val task = ownedTask?.forSession(sessionId)
    val runningIds by vm.runningAgentSessionIds.collectAsState()
    val pausesBySession by vm.taskPauseStatesBySession.collectAsState()
    var goal by remember(sessionId) { mutableStateOf("") }
    var showActions by remember(sessionId) { mutableStateOf(false) }
    var goalExpanded by remember(sessionId) { mutableStateOf(false) }
    var newGoalFormOpen by remember(sessionId) { mutableStateOf(false) }
    val live = sessionId in runningIds
    val pause = pausesBySession[sessionId] ?: TaskPauseState.IDLE

    CompactFeatureDialog(stringResource(R.string.task_plan_title), vm::closeTaskPlan, scrollable = false) {
        ForgeSegmented(
            options = listOf(
                false to stringResource(R.string.task_plan_title),
                true to stringResource(R.string.task_journal_title)
            ),
            selected = showActions,
            onSelect = { showActions = it }
        )

        if (showActions) {
            TaskJournalPanel(vm, sessionId, task?.checkpointSequence ?: 0)
        } else {
            val state = task
            if (state == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        stringResource(R.string.task_loading),
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextSecondary
                    )
                }
            } else {
                val steps = state.plan.steps
                val doneSteps = steps.count { it.status == PlanStepStatus.DONE }
                val statusColor = taskStatusColor(state.status, live, pause)
                val statusLabel = stringResource(
                    if (live && pause == TaskPauseState.PAUSED) R.string.task_status_paused else taskStatusLabel(state.status)
                )
                val phaseLabel = stringResource(
                    when (state.phase) {
                        TaskPhase.READY -> R.string.task_phase_ready
                        TaskPhase.MODEL -> R.string.task_phase_model
                        TaskPhase.TOOLS -> R.string.task_phase_tools
                        TaskPhase.APPROVAL -> R.string.task_phase_approval
                    }
                )
                val hasExistingPlan = steps.isNotEmpty() || state.plan.goal.isNotBlank()
                val canStartGoal = (!state.planningEnabled || !state.hasPlan) && state.status != TaskRunStatus.CORRUPT
                val showingGoalEditor = canStartGoal && (!hasExistingPlan || newGoalFormOpen)

                // Unified header card shared by both user-created goals and AI-populated task plans
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = ForgeRadius.ShapeM,
                    color = ForgeColors.SurfaceElevated,
                    border = BorderStroke(
                        1.dp,
                        if (live) statusColor.copy(alpha = 0.45f) else ForgeColors.BorderSubtle
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                StatusDot(color = statusColor, size = 8.dp)
                                ForgeBadge(text = statusLabel, color = statusColor)
                                if (steps.isNotEmpty()) {
                                    ForgeBadge(
                                        text = "$doneSteps/${steps.size}",
                                        color = if (doneSteps == steps.size) ForgeColors.AccentEmerald else ForgeColors.AccentText
                                    )
                                }
                            }
                            if (canStartGoal && hasExistingPlan && !newGoalFormOpen) {
                                ForgeActionPill(
                                    text = stringResource(R.string.task_start_goal),
                                    icon = FmIcons.Add,
                                    onClick = { newGoalFormOpen = true },
                                    active = true,
                                    fontSize = ForgeType.Caption,
                                    minHeight = 30.dp,
                                    horizontalPadding = 10.dp,
                                    verticalPadding = 4.dp
                                )
                            }
                        }

                        Text(
                            text = "${stringResource(R.string.task_checkpoint, state.checkpointSequence)} · $phaseLabel",
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        if (steps.isNotEmpty()) {
                            LinearProgressIndicator(
                                progress = { (doneSteps.toFloat() / steps.size.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(ForgeRadius.ShapeFull),
                                color = if (doneSteps == steps.size) ForgeColors.AccentEmerald else statusColor,
                                trackColor = ForgeColors.BgDeep
                            )
                        }

                        // Goal block (view or create inside the exact same card hierarchy)
                        if (showingGoalEditor) {
                            if (!hasExistingPlan) {
                                Text(
                                    text = stringResource(R.string.task_mode_description),
                                    fontSize = ForgeType.Caption,
                                    lineHeight = 17.sp,
                                    color = ForgeColors.TextSecondary
                                )
                            }
                            OutlinedTextField(
                                value = goal,
                                onValueChange = { goal = it },
                                label = { Text(stringResource(R.string.task_goal), fontSize = ForgeType.Caption) },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 2,
                                maxLines = 4,
                                shape = ForgeRadius.ShapeS,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = ForgeColors.AccentText,
                                    unfocusedBorderColor = ForgeColors.BorderSubtle,
                                    focusedLabelColor = ForgeColors.AccentText,
                                    unfocusedLabelColor = ForgeColors.TextSecondary,
                                    cursorColor = ForgeColors.AccentText
                                )
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ForgeFilledButton(
                                    text = stringResource(R.string.task_start_goal),
                                    icon = FmIcons.Play,
                                    enabled = goal.ifBlank { state.plan.goal }.isNotBlank() && !live,
                                    height = 38.dp,
                                    horizontalPadding = 14.dp,
                                    onClick = {
                                        val effectiveGoal = goal.ifBlank { state.plan.goal }.trim()
                                        if (effectiveGoal.isNotBlank()) {
                                            newGoalFormOpen = false
                                            goal = ""
                                            vm.startPlannedTask(sessionId, effectiveGoal)
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                if (hasExistingPlan) {
                                    ForgeActionPill(
                                        text = stringResource(R.string.action_cancel),
                                        onClick = { newGoalFormOpen = false },
                                        minHeight = 38.dp
                                    )
                                }
                            }
                        } else if (state.plan.goal.isNotBlank()) {
                            Surface(
                                onClick = { goalExpanded = !goalExpanded },
                                shape = ForgeRadius.ShapeS,
                                color = ForgeColors.BgDeep.copy(alpha = 0.65f),
                                border = BorderStroke(1.dp, ForgeColors.BorderSubtle.copy(alpha = 0.6f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.task_goal),
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ForgeColors.AccentText
                                    )
                                    Text(
                                        text = state.plan.goal,
                                        fontSize = ForgeType.Meta,
                                        lineHeight = 18.sp,
                                        color = ForgeColors.TextPrimary,
                                        maxLines = if (goalExpanded) Int.MAX_VALUE else 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                // Inline status notices (pause requested, corrupt state, recovery guard)
                if (live && pause == TaskPauseState.REQUESTED) {
                    TaskNoticeCard(
                        text = stringResource(R.string.task_pause_explanation),
                        accent = ForgeColors.AccentAmber
                    )
                }
                if (state.status == TaskRunStatus.CORRUPT) {
                    TaskNoticeCard(
                        text = stringResource(R.string.task_corrupt),
                        accent = ForgeColors.DangerRed
                    )
                }
                if (state.recoveryGuard) {
                    TaskNoticeCard(
                        text = stringResource(R.string.task_recovery_warning),
                        accent = ForgeColors.AccentAmber,
                        actionLabel = stringResource(R.string.task_recovery_verified),
                        onAction = { vm.confirmExternalTaskActions(sessionId) }
                    )
                }

                // Unified Step Cards List
                if (steps.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(steps, key = { _, step -> step.id }) { index, step ->
                            TaskPlanStepCard(
                                index = index + 1,
                                step = step,
                                allSteps = steps
                            )
                        }
                    }
                }

                // Unified Action Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (live) {
                        if (pause == TaskPauseState.IDLE) {
                            ForgeActionPill(
                                text = stringResource(R.string.task_pause_button),
                                icon = FmIcons.Pause,
                                onClick = { vm.requestTaskPause(sessionId) },
                                borderColor = ForgeColors.BorderSubtle,
                                fontSize = ForgeType.Caption,
                                minHeight = 36.dp,
                                horizontalPadding = 12.dp
                            )
                        } else {
                            ForgeFilledButton(
                                text = stringResource(if (pause == TaskPauseState.PAUSED) R.string.task_resume else R.string.task_cancel_pause),
                                icon = if (pause == TaskPauseState.PAUSED) FmIcons.Play else FmIcons.Close,
                                onClick = { vm.resumeLiveTask(sessionId) },
                                containerColor = if (pause == TaskPauseState.PAUSED) ForgeColors.AccentFill else ForgeColors.AccentAmber,
                                contentColor = ForgeColors.contentOn(if (pause == TaskPauseState.PAUSED) ForgeColors.AccentFill else ForgeColors.AccentAmber),
                                height = 36.dp,
                                horizontalPadding = 12.dp
                            )
                        }
                        ForgeActionPill(
                            text = stringResource(R.string.action_stop),
                            icon = FmIcons.Stop,
                            onClick = { vm.stopAgent(sessionId) },
                            accentColor = ForgeColors.DangerRed,
                            contentColor = ForgeColors.DangerRed,
                            containerColor = ForgeColors.DangerRed.copy(alpha = 0.14f),
                            borderColor = ForgeColors.DangerRed.copy(alpha = 0.35f),
                            fontSize = ForgeType.Caption,
                            minHeight = 36.dp,
                            horizontalPadding = 12.dp
                        )
                    } else if ((!state.hasPlan || state.planningEnabled) && state.status in setOf(
                            TaskRunStatus.PAUSED,
                            TaskRunStatus.INTERRUPTED,
                            TaskRunStatus.WAITING_CONTINUATION,
                            TaskRunStatus.STOPPED,
                            TaskRunStatus.FAILED
                        )
                    ) {
                        ForgeFilledButton(
                            text = stringResource(R.string.task_resume),
                            icon = FmIcons.Play,
                            onClick = { vm.resumeSavedTask(sessionId) },
                            enabled = !live,
                            height = 36.dp,
                            horizontalPadding = 14.dp
                        )
                    }

                    ForgeActionPill(
                        text = stringResource(R.string.api_journal_title),
                        icon = FmIcons.FileDoc,
                        onClick = { vm.openApiJournal(sessionId) },
                        borderColor = ForgeColors.BorderSubtle,
                        fontSize = ForgeType.Caption,
                        minHeight = 36.dp,
                        horizontalPadding = 12.dp
                    )

                    if (state.planningEnabled && !live) {
                        ForgeActionPill(
                            text = stringResource(R.string.task_leave_mode),
                            icon = FmIcons.Close,
                            onClick = { vm.leaveTaskMode(sessionId) },
                            borderColor = ForgeColors.BorderSubtle,
                            fontSize = ForgeType.Caption,
                            minHeight = 36.dp,
                            horizontalPadding = 12.dp
                        )
                    }
                }

                Text(
                    text = stringResource(
                        R.string.agent_execution_budgets,
                        com.forgemind.app.agent.codemode.CodeModeEngine.MAX_CALLS_PER_SCRIPT,
                        com.forgemind.app.web.AgentBrowserController.BATCH_STEP_LIMIT
                    ),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = ForgeColors.TextTertiary
                )
            }
        }
    }
}

@Composable
private fun TaskNoticeCard(
    text: String,
    accent: Color,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = ForgeRadius.ShapeS,
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.38f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = text,
                fontSize = ForgeType.Caption,
                lineHeight = 17.sp,
                color = ForgeColors.TextPrimary
            )
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                ForgeActionPill(
                    text = actionLabel,
                    onClick = onAction,
                    active = true,
                    accentColor = accent,
                    fontSize = ForgeType.Caption,
                    minHeight = 32.dp,
                    horizontalPadding = 10.dp
                )
            }
        }
    }
}

@Composable
private fun TaskPlanStepCard(
    index: Int,
    step: PlanStep,
    allSteps: List<PlanStep>
) {
    val stepColor = when (step.status) {
        PlanStepStatus.RUNNING -> ForgeColors.AccentText
        PlanStepStatus.DONE -> ForgeColors.AccentEmerald
        PlanStepStatus.BLOCKED -> ForgeColors.AccentAmber
        PlanStepStatus.SKIPPED -> ForgeColors.TextTertiary
        PlanStepStatus.PENDING -> ForgeColors.TextSecondary
    }
    val stepStatusLabel = stringResource(
        when (step.status) {
            PlanStepStatus.PENDING -> R.string.task_step_pending
            PlanStepStatus.RUNNING -> R.string.task_step_running
            PlanStepStatus.DONE -> R.string.task_step_done
            PlanStepStatus.BLOCKED -> R.string.task_step_blocked
            PlanStepStatus.SKIPPED -> R.string.task_step_skipped
        }
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = ForgeRadius.ShapeM,
        color = if (step.status == PlanStepStatus.RUNNING) ForgeColors.AccentText.copy(alpha = 0.12f) else ForgeColors.SurfaceElevated,
        border = BorderStroke(
            1.dp,
            if (step.status == PlanStepStatus.RUNNING || step.status == PlanStepStatus.BLOCKED) {
                stepColor.copy(alpha = 0.48f)
            } else {
                ForgeColors.BorderSubtle.copy(alpha = 0.7f)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(stepColor.copy(alpha = 0.16f))
                    .border(1.dp, stepColor.copy(alpha = 0.4f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                when (step.status) {
                    PlanStepStatus.DONE -> Icon(FmIcons.Check, null, tint = stepColor, modifier = Modifier.size(14.dp))
                    PlanStepStatus.RUNNING -> Icon(FmIcons.Play, null, tint = stepColor, modifier = Modifier.size(13.dp))
                    PlanStepStatus.BLOCKED -> Icon(FmIcons.Warning, null, tint = stepColor, modifier = Modifier.size(13.dp))
                    else -> Text(
                        text = index.toString(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = stepColor
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = step.title,
                        fontSize = ForgeType.Meta,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (step.status == PlanStepStatus.SKIPPED) ForgeColors.TextSecondary else ForgeColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    ForgeBadge(text = stepStatusLabel, color = stepColor)
                }

                if (step.dependsOn.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.task_dependencies,
                            step.dependsOn.joinToString { id -> allSteps.firstOrNull { it.id == id }?.title ?: id }
                        ),
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = ForgeColors.TextTertiary
                    )
                }
                if (step.note.isNotBlank()) {
                    Text(
                        text = step.note,
                        fontSize = ForgeType.Caption,
                        lineHeight = 17.sp,
                        color = ForgeColors.TextSecondary
                    )
                }
            }
        }
    }
}

private fun taskStatusColor(status: TaskRunStatus, live: Boolean, pause: TaskPauseState): Color = when {
    live && pause == TaskPauseState.PAUSED -> ForgeColors.AccentAmber
    live && pause == TaskPauseState.REQUESTED -> ForgeColors.AccentAmber
    live || status == TaskRunStatus.RUNNING -> ForgeColors.AccentText
    status == TaskRunStatus.COMPLETED -> ForgeColors.AccentEmerald
    status == TaskRunStatus.PAUSED || status == TaskRunStatus.WAITING_CONTINUATION -> ForgeColors.AccentAmber
    status == TaskRunStatus.FAILED || status == TaskRunStatus.CORRUPT || status == TaskRunStatus.INTERRUPTED -> ForgeColors.DangerRed
    else -> ForgeColors.TextSecondary
}

private fun taskStatusLabel(status: TaskRunStatus): Int = when (status) {
    TaskRunStatus.IDLE -> R.string.task_status_idle
    TaskRunStatus.RUNNING -> R.string.task_status_running
    TaskRunStatus.PAUSED -> R.string.task_status_paused
    TaskRunStatus.INTERRUPTED -> R.string.task_status_interrupted
    TaskRunStatus.WAITING_CONTINUATION -> R.string.task_status_waiting
    TaskRunStatus.COMPLETED -> R.string.task_status_completed
    TaskRunStatus.FAILED -> R.string.task_status_failed
    TaskRunStatus.STOPPED -> R.string.task_status_stopped
    TaskRunStatus.CORRUPT -> R.string.task_corrupt
}
