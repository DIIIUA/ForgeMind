package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.scheduling.SchedulePolicy
import com.forgemind.app.scheduling.ScheduledPrompt
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeType
import java.text.DateFormat
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Date
import java.util.UUID

private data class ScheduleEditorState(
    val task: ScheduledPrompt,
    val isNew: Boolean,
    val forceEnableOnSave: Boolean = false
)

@Composable
private fun localizedScheduleStatus(raw: String): String = when (raw.trim()) {
    SchedulePolicy.STATUS_WAITING, "Ожидает" -> stringResource(R.string.sched_status_waiting)
    SchedulePolicy.STATUS_QUEUED, "В очереди" -> stringResource(R.string.sched_status_queued)
    SchedulePolicy.STATUS_DISABLED, "Отключено" -> stringResource(R.string.sched_status_disabled)
    SchedulePolicy.STATUS_RUNNING, "Выполняется" -> stringResource(R.string.sched_status_running)
    SchedulePolicy.STATUS_DONE, "Выполнено" -> stringResource(R.string.sched_status_done)
    SchedulePolicy.STATUS_FAILED, "Ошибка" -> stringResource(R.string.sched_status_failed)
    SchedulePolicy.STATUS_NEEDS_REVIEW, "Нужна проверка" -> stringResource(R.string.sched_status_needs_review)
    SchedulePolicy.STATUS_INTERRUPTED, "Прервано" -> stringResource(R.string.sched_status_interrupted)
    "Получено при синхронизации: отключено" -> stringResource(R.string.sched_status_synced_disabled)
    "" -> stringResource(R.string.sched_status_disabled)
    else -> raw
}

private fun extractTimeOrDefault(raw: String, fallback: String = "09:00"): String {
    val t = raw.trim()
    runCatching { LocalTime.parse(SchedulePolicy.normalizeDailyTime(t)) }.getOrNull()?.let {
        return "%02d:%02d".format(it.hour, it.minute)
    }
    runCatching { OffsetDateTime.parse(t).toLocalTime() }.getOrNull()?.let {
        return "%02d:%02d".format(it.hour, it.minute)
    }
    runCatching { LocalDateTime.parse(t).toLocalTime() }.getOrNull()?.let {
        return "%02d:%02d".format(it.hour, it.minute)
    }
    return fallback
}

private fun buildOnceFromTime(rawTime: String): String {
    val parsed = runCatching { LocalTime.parse(SchedulePolicy.normalizeDailyTime(rawTime)) }.getOrNull()
    val now = LocalDateTime.now().withSecond(0).withNano(0)
    if (parsed == null) return now.plusMinutes(5).toString()
    val todayCandidate = now.toLocalDate().atTime(parsed.hour, parsed.minute)
    return (if (todayCandidate.isAfter(now)) todayCandidate else todayCandidate.plusDays(1)).toString()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SchedulesDialog(vm: MainViewModel) {
    val tasks by vm.scheduledPrompts.collectAsState()
    val pendingQueue by vm.pendingScheduleQueue.collectAsState()
    val session by vm.currentSession.collectAsState()
    val activeSessions by vm.activeSessions.collectAsState()
    val archivedSessions by vm.archivedSessions.collectAsState()
    val error by vm.scheduleError.collectAsState()
    var editor by remember { mutableStateOf<ScheduleEditorState?>(null) }
    var deleting by remember { mutableStateOf<ScheduledPrompt?>(null) }

    val sessionTitles = remember(activeSessions, archivedSessions) {
        buildMap {
            activeSessions.forEach { put(it.id, it.title) }
            archivedSessions.forEach { put(it.id, it.title) }
        }
    }
    val dateFormatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    LaunchedEffect(Unit) { vm.clearScheduleError() }
    DisposableEffect(Unit) { onDispose { vm.clearScheduleError() } }

    AlertDialog(
        onDismissRequest = {
            vm.clearScheduleError()
            vm.showSchedules.value = false
        },
        containerColor = ForgeColors.SurfaceCard,
        titleContentColor = ForgeColors.TextPrimary,
        textContentColor = ForgeColors.TextPrimary,
        title = { Text(stringResource(R.string.chat_menu_schedules), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    stringResource(R.string.sched_desc),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary
                )
                if (editor == null) {
                    error?.let { Text(it, color = ForgeColors.DangerRed, fontSize = ForgeType.Meta) }
                }
                TextButton(
                    enabled = session != null,
                    onClick = {
                        val s = session ?: return@TextButton
                        vm.clearScheduleError()
                        editor = ScheduleEditorState(
                            task = ScheduledPrompt(
                                id = UUID.randomUUID().toString(),
                                sessionId = s.id,
                                name = "",
                                prompt = "",
                                dateTime = LocalDateTime.now().plusMinutes(5).withSecond(0).withNano(0).toString()
                            ),
                            isNew = true
                        )
                    }
                ) { Text(stringResource(R.string.sched_create_for_chat)) }

                if (tasks.isEmpty()) {
                    Text(
                        stringResource(R.string.sched_empty_state),
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextSecondary,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }

                tasks.forEach { task ->
                    val chatTitle = sessionTitles[task.sessionId]
                    val kindLabel = stringResource(if (task.kind == "daily") R.string.sched_kind_daily else R.string.sched_kind_once)
                    val queuePos = remember(pendingQueue, task.id) {
                        val idx = pendingQueue.indexOfFirst { it.taskId == task.id }
                        if (idx >= 0) idx + 1 else 0
                    }
                    val statusLabel = if (queuePos > 0) {
                        stringResource(R.string.sched_status_queued_pos_fmt, queuePos)
                    } else {
                        localizedScheduleStatus(task.lastStatus)
                    }
                    OutlinedCard(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.outlinedCardColors(containerColor = ForgeColors.SurfaceElevated)
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(task.name, fontSize = ForgeType.Body, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                            Text(
                                text = if (chatTitle != null) {
                                    stringResource(R.string.sched_chat_prefix_fmt, chatTitle)
                                } else {
                                    stringResource(R.string.sched_chat_deleted)
                                },
                                fontSize = ForgeType.Caption,
                                color = if (chatTitle != null) ForgeColors.TextSecondary else ForgeColors.DangerRed
                            )
                            Text(
                                "$kindLabel: ${task.dateTime} · ${task.timeZone}",
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                            if (task.enabled && task.nextRunAt > 0L) {
                                Text(
                                    stringResource(R.string.sched_next_run_fmt, dateFormatter.format(Date(task.nextRunAt))),
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextSecondary
                                )
                            }
                            if (task.lastRunAt > 0L) {
                                Text(
                                    stringResource(R.string.sched_last_run_fmt, dateFormatter.format(Date(task.lastRunAt))),
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextSecondary
                                )
                            }
                            Text(
                                statusLabel + if (task.lastError.isNotBlank()) ": ${task.lastError}" else "",
                                fontSize = ForgeType.Caption,
                                color = when {
                                    task.lastError.isNotBlank() -> ForgeColors.DangerRed
                                    queuePos > 0 || task.lastStatus == SchedulePolicy.STATUS_QUEUED -> ForgeColors.AccentAmber
                                    else -> ForgeColors.TextSecondary
                                }
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(0.dp)
                            ) {
                                TextButton(onClick = {
                                    vm.clearScheduleError()
                                    editor = ScheduleEditorState(task = task, isNew = false)
                                }) { Text(stringResource(R.string.action_edit)) }
                                TextButton(onClick = {
                                    vm.clearScheduleError()
                                    if (!task.enabled && task.kind == "once" &&
                                        runCatching { SchedulePolicy.next(task.copy(enabled = true), System.currentTimeMillis()) }.isFailure
                                    ) {
                                        editor = ScheduleEditorState(
                                            task = task.copy(
                                                dateTime = LocalDateTime.now().plusMinutes(5).withSecond(0).withNano(0).toString()
                                            ),
                                            isNew = false,
                                            forceEnableOnSave = true
                                        )
                                    } else {
                                        vm.saveSchedule(task.copy(enabled = !task.enabled))
                                    }
                                }) {
                                    Text(stringResource(if (task.enabled) R.string.sched_disable else R.string.sched_enable))
                                }
                                TextButton(onClick = {
                                    vm.clearScheduleError()
                                    deleting = task
                                }) { Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.clearScheduleError()
                vm.showSchedules.value = false
            }) { Text(stringResource(R.string.action_close)) }
        }
    )

    editor?.let { state ->
        val task = state.task
        var name by remember(state) { mutableStateOf(task.name) }
        var prompt by remember(state) { mutableStateOf(task.prompt) }
        var daily by remember(state) { mutableStateOf(task.kind == "daily") }
        var time by remember(state) { mutableStateOf(task.dateTime) }
        var zone by remember(state) { mutableStateOf(task.timeZone) }
        AlertDialog(
            onDismissRequest = {
                vm.clearScheduleError()
                editor = null
            },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.sched_editor_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(
                    Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    error?.let { Text(it, color = ForgeColors.DangerRed, fontSize = ForgeType.Meta) }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.sched_name_label)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        label = { Text(stringResource(R.string.sched_prompt_label)) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val toggleDaily: (Boolean) -> Unit = { nextDaily ->
                        daily = nextDaily
                        time = if (nextDaily) {
                            extractTimeOrDefault(time, "09:00")
                        } else {
                            buildOnceFromTime(time)
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = daily, role = Role.Checkbox, onValueChange = toggleDaily)
                            .padding(vertical = 4.dp)
                    ) {
                        Checkbox(checked = daily, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.sched_daily), fontSize = ForgeType.Body)
                    }
                    OutlinedTextField(
                        value = time,
                        onValueChange = { time = it },
                        singleLine = true,
                        label = { Text(stringResource(if (daily) R.string.sched_time_daily_label else R.string.sched_time_once_label)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = zone,
                        onValueChange = { zone = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.sched_timezone_label)) },
                        supportingText = { Text(stringResource(R.string.sched_timezone_example_fmt, ZoneId.systemDefault().id)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank() && prompt.isNotBlank(),
                    onClick = {
                        val trimmedTime = time.trim()
                        val normalizedTime = if (daily) SchedulePolicy.normalizeDailyTime(trimmedTime) else trimmedTime
                        val keepEnabled = when {
                            state.isNew -> true
                            state.forceEnableOnSave -> true
                            else -> task.enabled
                        }
                        vm.saveSchedule(
                            task.copy(
                                name = name.trim(),
                                prompt = prompt.trim(),
                                kind = if (daily) "daily" else "once",
                                dateTime = normalizedTime,
                                timeZone = zone.trim(),
                                enabled = keepEnabled
                            )
                        ) {
                            vm.clearScheduleError()
                            editor = null
                        }
                    }
                ) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    vm.clearScheduleError()
                    editor = null
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    deleting?.let { task ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.sched_delete_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    stringResource(R.string.sched_delete_body_fmt, task.name),
                    fontSize = ForgeType.Body,
                    color = ForgeColors.TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.deleteSchedule(task.id); deleting = null }) {
                    Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}
