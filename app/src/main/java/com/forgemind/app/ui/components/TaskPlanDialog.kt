package com.forgemind.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.agent.tasks.*
import com.forgemind.app.ui.MainViewModel

@OptIn(ExperimentalLayoutApi::class)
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
    Surface(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium, tonalElevation = 2.dp) {
    FlowRow(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = { vm.openTaskPlan(sid) }) {
            Text(stringResource(R.string.task_plan_title) + (task?.plan?.steps?.takeIf { it.isNotEmpty() }?.let {
                " ${it.count { step -> step.status == PlanStepStatus.DONE }}/${it.size}"
            } ?: ""))
        }
        task?.plan?.steps?.firstOrNull { it.status == PlanStepStatus.RUNNING }?.let {
            Box(Modifier.heightIn(min = 40.dp).widthIn(max = 200.dp), contentAlignment = androidx.compose.ui.Alignment.CenterStart) {
                Text(it.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (live) {
            when (pause) {
                TaskPauseState.IDLE -> OutlinedButton(onClick = { vm.requestTaskPause() }) { Text(stringResource(R.string.task_pause_button)) }
                TaskPauseState.REQUESTED -> OutlinedButton(onClick = { vm.resumeLiveTask() }) { Text(stringResource(R.string.task_cancel_pause)) }
                TaskPauseState.PAUSED -> Button(onClick = { vm.resumeLiveTask() }) { Text(stringResource(R.string.task_resume)) }
            }
        } else task?.let {
            Box(Modifier.heightIn(min = 40.dp), contentAlignment = androidx.compose.ui.Alignment.CenterStart) {
                Text(stringResource(taskStatusLabel(it.status)), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    val live = busy && running == sessionId
    CompactFeatureDialog(stringResource(R.string.task_plan_title), vm::closeTaskPlan, scrollable=false) {
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    FilterChip(!showActions,{showActions=false},{Text(stringResource(R.string.task_plan_title))})
                    FilterChip(showActions,{showActions=true},{Text(stringResource(R.string.task_journal_title))})
                }
                if(showActions) TaskJournalPanel(vm,sessionId,task?.checkpointSequence ?: 0) else {
                val state = task
                if (state == null) Text(stringResource(R.string.task_loading)) else {
                    Text(stringResource(if (live && pause == TaskPauseState.PAUSED) R.string.task_status_paused else taskStatusLabel(state.status)))
                    if (live && pause == TaskPauseState.REQUESTED) Text(stringResource(R.string.task_pause_explanation))
                    if (state.status == TaskRunStatus.CORRUPT) Text(stringResource(R.string.task_corrupt), color = MaterialTheme.colorScheme.error)
                    Text(stringResource(R.string.task_checkpoint, state.checkpointSequence) + " · " + stringResource(when (state.phase) {
                        TaskPhase.READY -> R.string.task_phase_ready
                        TaskPhase.MODEL -> R.string.task_phase_model
                        TaskPhase.TOOLS -> R.string.task_phase_tools
                        TaskPhase.APPROVAL -> R.string.task_phase_approval
                    }), style = MaterialTheme.typography.bodySmall)
                    if (state.recoveryGuard) {
                        Text(stringResource(R.string.task_recovery_warning), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { vm.confirmExternalTaskActions(sessionId) }) {
                            Text(stringResource(R.string.task_recovery_verified))
                        }
                    }
                    if ((!state.planningEnabled || !state.hasPlan) && state.status != TaskRunStatus.CORRUPT) {
                        Text(stringResource(R.string.task_mode_description), style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(goal, { goal = it }, label = { Text(stringResource(R.string.task_goal)) }, modifier = Modifier.fillMaxWidth(), maxLines = 5)
                        Button(
                            onClick = { vm.startPlannedTask(sessionId, goal.ifBlank { state.plan.goal }) },
                            enabled = goal.ifBlank { state.plan.goal }.isNotBlank() && !busy
                        ) {
                            Text(stringResource(R.string.task_start_goal))
                        }
                    }
                    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (state.plan.goal.isNotBlank()) item { Text(state.plan.goal, style = MaterialTheme.typography.titleMedium) }
                        items(state.plan.steps, key = { it.id }) { step ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(step.title, style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(when (step.status) {
                                    PlanStepStatus.PENDING -> R.string.task_step_pending
                                    PlanStepStatus.RUNNING -> R.string.task_step_running
                                    PlanStepStatus.DONE -> R.string.task_step_done
                                    PlanStepStatus.BLOCKED -> R.string.task_step_blocked
                                    PlanStepStatus.SKIPPED -> R.string.task_step_skipped
                                }), style = MaterialTheme.typography.labelSmall)
                                if (step.dependsOn.isNotEmpty()) Text(stringResource(R.string.task_dependencies,
                                    step.dependsOn.joinToString { id -> state.plan.steps.firstOrNull { it.id == id }?.title ?: id }), style = MaterialTheme.typography.bodySmall)
                                if (step.note.isNotBlank()) Text(step.note, style = MaterialTheme.typography.bodySmall)
                                HorizontalDivider()
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (live) {
                            if (pause == TaskPauseState.IDLE) OutlinedButton(onClick = { vm.requestTaskPause() }) { Text(stringResource(R.string.task_pause_button)) }
                            else FilledTonalButton(onClick = { vm.resumeLiveTask() }) { Text(stringResource(if (pause == TaskPauseState.PAUSED) R.string.task_resume else R.string.task_cancel_pause)) }
                            OutlinedButton(onClick = vm::stopAgent) { Text(stringResource(R.string.action_stop)) }
                        } else if ((!state.hasPlan || state.planningEnabled) && state.status in setOf(TaskRunStatus.PAUSED, TaskRunStatus.INTERRUPTED, TaskRunStatus.WAITING_CONTINUATION, TaskRunStatus.STOPPED, TaskRunStatus.FAILED)) {
                            Button(onClick = { vm.resumeSavedTask(sessionId) }, enabled = !busy) {
                                Text(stringResource(R.string.task_resume))
                            }
                        }
                        OutlinedButton(onClick = { vm.openApiJournal(sessionId) }) { Text(stringResource(R.string.api_journal_title)) }
                        if (state.planningEnabled && !busy) OutlinedButton(onClick = { vm.leaveTaskMode(sessionId) }) {
                            Text(stringResource(R.string.task_leave_mode))
                        }
                    }
                    Text(stringResource(R.string.agent_execution_budgets,
                        com.forgemind.app.agent.codemode.CodeModeEngine.MAX_CALLS_PER_SCRIPT,
                        com.forgemind.app.web.AgentBrowserController.BATCH_STEP_LIMIT), style = MaterialTheme.typography.bodySmall)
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
