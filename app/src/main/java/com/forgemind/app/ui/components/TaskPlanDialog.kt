package com.forgemind.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

@Composable
fun TaskPlanStrip(vm: MainViewModel, forRunningChat: Boolean = false) {
    val ownedTask by (if (forRunningChat) vm.runningTaskPlan else vm.currentTaskPlan).collectAsState()
    val current by vm.currentSessionId.collectAsState()
    val running by vm.runningAgentSessionId.collectAsState()
    val busy by vm.isAgentRunning.collectAsState()
    val pause by vm.taskPauseState.collectAsState()
    val sid = (if (forRunningChat) running else current) ?: return
    val task = ownedTask?.forSession(sid)
    val live = busy && sid == running
    if (task?.planningEnabled != true) return

    val steps = task.plan.steps
    val progressSuffix = steps.takeIf { it.isNotEmpty() }?.let {
        "${it.count { step -> step.status == PlanStepStatus.DONE }}/${it.size}"
    }
    val activeStepTitle = steps.firstOrNull { it.status == PlanStepStatus.RUNNING }?.title
    val statusFallback = stringResource(
        if (live && pause == TaskPauseState.PAUSED) R.string.task_status_paused else taskStatusLabel(task.status)
    )
    val summaryText = activeStepTitle ?: statusFallback

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp),
        shape = ForgeRadius.ShapeM,
        color = ForgeColors.SurfaceCard,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        tonalElevation = 1.dp
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp)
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
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    onClick = { vm.openTaskPlan(sid) },
                    shape = ForgeRadius.ShapeS,
                    color = ForgeColors.AccentBlue.copy(alpha = 0.16f),
                    contentColor = ForgeColors.TextPrimary
                ) {
                    Row(
                        modifier = Modifier
                            .height(28.dp)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            FmIcons.Checklist,
                            contentDescription = null,
                            tint = ForgeColors.AccentBlue,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = planLabel,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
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
                    fontSize = 11.5.sp,
                    color = if (activeStepTitle != null) ForgeColors.TextSecondary else ForgeColors.TextTertiary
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
                    val actionBg = when (pause) {
                        TaskPauseState.IDLE -> ForgeColors.SurfaceElevated
                        TaskPauseState.REQUESTED -> ForgeColors.AccentAmber.copy(alpha = 0.18f)
                        TaskPauseState.PAUSED -> ForgeColors.AccentBlue.copy(alpha = 0.22f)
                    }
                    val actionTint = when (pause) {
                        TaskPauseState.IDLE -> ForgeColors.TextPrimary
                        TaskPauseState.REQUESTED -> ForgeColors.AccentAmber
                        TaskPauseState.PAUSED -> ForgeColors.AccentBlue
                    }
                    val actionBorder = when (pause) {
                        TaskPauseState.IDLE -> BorderStroke(1.dp, ForgeColors.BorderSubtle)
                        TaskPauseState.REQUESTED -> BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.45f))
                        TaskPauseState.PAUSED -> BorderStroke(1.dp, ForgeColors.AccentBlue.copy(alpha = 0.5f))
                    }
                    val onAction: () -> Unit = when (pause) {
                        TaskPauseState.IDLE -> ({ vm.requestTaskPause() })
                        TaskPauseState.REQUESTED, TaskPauseState.PAUSED -> ({ vm.resumeLiveTask() })
                    }

                    Surface(
                        onClick = onAction,
                        shape = ForgeRadius.ShapeS,
                        color = actionBg,
                        border = actionBorder,
                        contentColor = actionTint
                    ) {
                        Row(
                            modifier = Modifier
                                .height(28.dp)
                                .padding(horizontal = if (compactControls) 8.dp else 10.dp),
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
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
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
    val running by vm.runningAgentSessionId.collectAsState()
    val busy by vm.isAgentRunning.collectAsState()
    val pause by vm.taskPauseState.collectAsState()
    var goal by remember(sessionId) { mutableStateOf("") }
    var showActions by remember(sessionId) { mutableStateOf(false) }
    var goalExpanded by remember(sessionId) { mutableStateOf(false) }
    var newGoalFormOpen by remember(sessionId) { mutableStateOf(false) }
    val live = busy && running == sessionId
    CompactFeatureDialog(stringResource(R.string.task_plan_title), vm::closeTaskPlan, scrollable = false) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = !showActions,
                onClick = { showActions = false },
                label = { Text(stringResource(R.string.task_plan_title), fontSize = 12.sp, maxLines = 1) }
            )
            FilterChip(
                selected = showActions,
                onClick = { showActions = true },
                label = { Text(stringResource(R.string.task_journal_title), fontSize = 12.sp, maxLines = 1) }
            )
        }
        if (showActions) TaskJournalPanel(vm, sessionId, task?.checkpointSequence ?: 0) else {
            val state = task
            if (state == null) Text(stringResource(R.string.task_loading)) else {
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
                Text(
                    text = "$statusLabel · ${stringResource(R.string.task_checkpoint, state.checkpointSequence)} · $phaseLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = ForgeColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (live && pause == TaskPauseState.REQUESTED) {
                    Text(stringResource(R.string.task_pause_explanation), style = MaterialTheme.typography.bodySmall, color = ForgeColors.AccentAmber)
                }
                if (state.status == TaskRunStatus.CORRUPT) {
                    Text(stringResource(R.string.task_corrupt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (state.recoveryGuard) {
                    Text(stringResource(R.string.task_recovery_warning), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { vm.confirmExternalTaskActions(sessionId) }) {
                        Text(stringResource(R.string.task_recovery_verified))
                    }
                }
                val hasExistingPlan = state.plan.steps.isNotEmpty() || state.plan.goal.isNotBlank()
                if ((!state.planningEnabled || !state.hasPlan) && state.status != TaskRunStatus.CORRUPT) {
                    if (hasExistingPlan && !newGoalFormOpen) {
                        OutlinedButton(
                            onClick = { newGoalFormOpen = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 32.dp)
                        ) {
                            Text(
                                stringResource(R.string.task_start_goal),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        }
                    } else {
                        if (!hasExistingPlan) {
                            Text(stringResource(R.string.task_mode_description), style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedTextField(
                            goal,
                            { goal = it },
                            label = { Text(stringResource(R.string.task_goal)) },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 3
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    newGoalFormOpen = false
                                    vm.startPlannedTask(sessionId, goal.ifBlank { state.plan.goal })
                                },
                                enabled = goal.ifBlank { state.plan.goal }.isNotBlank() && !busy
                            ) {
                                Text(stringResource(R.string.task_start_goal))
                            }
                            if (hasExistingPlan) {
                                TextButton(onClick = { newGoalFormOpen = false }) {
                                    Text(stringResource(R.string.action_cancel))
                                }
                            }
                        }
                    }
                }
                if (state.plan.goal.isNotBlank()) {
                    Surface(
                        onClick = { goalExpanded = !goalExpanded },
                        shape = ForgeRadius.ShapeS,
                        color = ForgeColors.SurfaceElevated,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.plan.goal,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = ForgeColors.TextPrimary,
                            maxLines = if (goalExpanded) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                LazyColumn(
                    Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(state.plan.steps, key = { it.id }) { step ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(step.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                stringResource(
                                    when (step.status) {
                                        PlanStepStatus.PENDING -> R.string.task_step_pending
                                        PlanStepStatus.RUNNING -> R.string.task_step_running
                                        PlanStepStatus.DONE -> R.string.task_step_done
                                        PlanStepStatus.BLOCKED -> R.string.task_step_blocked
                                        PlanStepStatus.SKIPPED -> R.string.task_step_skipped
                                    }
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = when (step.status) {
                                    PlanStepStatus.RUNNING -> ForgeColors.AccentBlue
                                    PlanStepStatus.DONE -> ForgeColors.AccentEmerald
                                    PlanStepStatus.BLOCKED -> ForgeColors.AccentAmber
                                    else -> ForgeColors.TextSecondary
                                }
                            )
                            if (step.dependsOn.isNotEmpty()) {
                                Text(
                                    stringResource(
                                        R.string.task_dependencies,
                                        step.dependsOn.joinToString { id -> state.plan.steps.firstOrNull { it.id == id }?.title ?: id }
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ForgeColors.TextTertiary
                                )
                            }
                            if (step.note.isNotBlank()) {
                                Text(step.note, style = MaterialTheme.typography.bodySmall, color = ForgeColors.TextSecondary)
                            }
                            HorizontalDivider(color = ForgeColors.Divider)
                        }
                    }
                }
                val compactBtnPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (live) {
                        if (pause == TaskPauseState.IDLE) {
                            OutlinedButton(
                                onClick = { vm.requestTaskPause() },
                                contentPadding = compactBtnPadding,
                                modifier = Modifier.height(34.dp)
                            ) { Text(stringResource(R.string.task_pause_button), fontSize = 12.sp, maxLines = 1) }
                        } else {
                            FilledTonalButton(
                                onClick = { vm.resumeLiveTask() },
                                contentPadding = compactBtnPadding,
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text(
                                    stringResource(if (pause == TaskPauseState.PAUSED) R.string.task_resume else R.string.task_cancel_pause),
                                    fontSize = 12.sp,
                                    maxLines = 1
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = vm::stopAgent,
                            contentPadding = compactBtnPadding,
                            modifier = Modifier.height(34.dp)
                        ) { Text(stringResource(R.string.action_stop), fontSize = 12.sp, maxLines = 1) }
                    } else if ((!state.hasPlan || state.planningEnabled) && state.status in setOf(
                            TaskRunStatus.PAUSED,
                            TaskRunStatus.INTERRUPTED,
                            TaskRunStatus.WAITING_CONTINUATION,
                            TaskRunStatus.STOPPED,
                            TaskRunStatus.FAILED
                        )
                    ) {
                        Button(
                            onClick = { vm.resumeSavedTask(sessionId) },
                            enabled = !busy,
                            contentPadding = compactBtnPadding,
                            modifier = Modifier.height(34.dp)
                        ) { Text(stringResource(R.string.task_resume), fontSize = 12.sp, maxLines = 1) }
                    }
                    OutlinedButton(
                        onClick = { vm.openApiJournal(sessionId) },
                        contentPadding = compactBtnPadding,
                        modifier = Modifier.height(34.dp)
                    ) { Text(stringResource(R.string.api_journal_title), fontSize = 12.sp, maxLines = 1) }
                    if (state.planningEnabled && !busy) {
                        OutlinedButton(
                            onClick = { vm.leaveTaskMode(sessionId) },
                            contentPadding = compactBtnPadding,
                            modifier = Modifier.height(34.dp)
                        ) { Text(stringResource(R.string.task_leave_mode), fontSize = 12.sp, maxLines = 1) }
                    }
                }
                Text(
                    stringResource(
                        R.string.agent_execution_budgets,
                        com.forgemind.app.agent.codemode.CodeModeEngine.MAX_CALLS_PER_SCRIPT,
                        com.forgemind.app.web.AgentBrowserController.BATCH_STEP_LIMIT
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = ForgeColors.TextTertiary
                )
            }
        }
    }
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
