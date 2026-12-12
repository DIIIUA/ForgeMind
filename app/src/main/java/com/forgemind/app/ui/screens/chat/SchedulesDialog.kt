package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.scheduling.SchedulePolicy
import com.forgemind.app.scheduling.ScheduledPrompt
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.CompactFeatureDialog
import com.forgemind.app.ui.components.ForgeActionPill
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.components.ForgeFilledButton
import com.forgemind.app.ui.components.StatusDot
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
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
    LaunchedEffect(Unit) { vm.clearScheduleError() }
    DisposableEffect(Unit) { onDispose { vm.clearScheduleError() } }
    CompactFeatureDialog(
        title = stringResource(R.string.chat_menu_schedules),
        onClose = {
            vm.clearScheduleError()
            vm.showSchedules.value = false
        },
        scrollable = true
    ) {
        SchedulesContent(vm = vm, embedded = false)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SchedulesContent(vm: MainViewModel, embedded: Boolean = false) {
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

    if (embedded) {
        LaunchedEffect(Unit) { vm.clearScheduleError() }
        DisposableEffect(Unit) { onDispose { vm.clearScheduleError() } }
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.sched_desc),
                    fontSize = ForgeType.Caption,
                    lineHeight = 17.sp,
                    color = ForgeColors.TextSecondary
                )
                if (editor == null) {
                    error?.let {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = ForgeRadius.ShapeS,
                            color = ForgeColors.DangerRed.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, ForgeColors.DangerRed.copy(alpha = 0.38f))
                        ) {
                            Text(it, color = ForgeColors.DangerRed, fontSize = ForgeType.Caption, modifier = Modifier.padding(10.dp))
                        }
                    }
                }
                ForgeFilledButton(
                    text = stringResource(R.string.sched_create_for_chat),
                    icon = FmIcons.Add,
                    enabled = session != null,
                    height = 38.dp,
                    horizontalPadding = 14.dp,
                    onClick = {
                        val s = session ?: return@ForgeFilledButton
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
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (tasks.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = ForgeRadius.ShapeM,
                        color = ForgeColors.SurfaceElevated,
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle)
                    ) {
                        Text(
                            stringResource(R.string.sched_empty_state),
                            fontSize = ForgeType.Meta,
                            lineHeight = 18.sp,
                            color = ForgeColors.TextSecondary,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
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
                    val statusColor = when {
                        task.lastError.isNotBlank() || task.lastStatus == SchedulePolicy.STATUS_FAILED -> ForgeColors.DangerRed
                        task.lastStatus == SchedulePolicy.STATUS_RUNNING -> ForgeColors.AccentText
                        task.lastStatus == SchedulePolicy.STATUS_DONE -> ForgeColors.AccentEmerald
                        queuePos > 0 || task.lastStatus == SchedulePolicy.STATUS_QUEUED -> ForgeColors.AccentAmber
                        task.enabled -> ForgeColors.AccentText
                        else -> ForgeColors.TextTertiary
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = ForgeRadius.ShapeM,
                        color = ForgeColors.SurfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (task.enabled) statusColor.copy(alpha = 0.35f) else ForgeColors.BorderSubtle.copy(alpha = 0.7f)
                        )
                    ) {
                        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                StatusDot(color = statusColor, hollow = !task.enabled, size = 7.dp)
                                Text(
                                    text = task.name,
                                    fontSize = ForgeType.Meta,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ForgeColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                ForgeBadge(text = statusLabel, color = statusColor)
                            }
                            Text(
                                text = if (chatTitle != null) {
                                    stringResource(R.string.sched_chat_prefix_fmt, chatTitle)
                                } else {
                                    stringResource(R.string.sched_chat_deleted)
                                },
                                fontSize = ForgeType.Caption,
                                color = if (chatTitle != null) ForgeColors.TextSecondary else ForgeColors.DangerRed,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "$kindLabel · ${task.dateTime} · ${task.timeZone}",
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                            if (task.enabled && task.nextRunAt > 0L) {
                                Text(
                                    stringResource(R.string.sched_next_run_fmt, dateFormatter.format(Date(task.nextRunAt))),
                                    fontSize = 11.sp,
                                    color = ForgeColors.TextTertiary
                                )
                            }
                            if (task.lastRunAt > 0L) {
                                Text(
                                    stringResource(R.string.sched_last_run_fmt, dateFormatter.format(Date(task.lastRunAt))),
                                    fontSize = 11.sp,
                                    color = ForgeColors.TextTertiary
                                )
                            }
                            if (task.lastError.isNotBlank()) {
                                Text(
                                    text = task.lastError,
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.DangerRed,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ForgeActionPill(
                                    text = stringResource(R.string.action_edit),
                                    icon = FmIcons.Edit,
                                    borderColor = ForgeColors.BorderSubtle,
                                    fontSize = ForgeType.Caption,
                                    minHeight = 32.dp,
                                    horizontalPadding = 10.dp,
                                    verticalPadding = 4.dp,
                                    onClick = {
                                        vm.clearScheduleError()
                                        editor = ScheduleEditorState(task = task, isNew = false)
                                    }
                                )
                                ForgeActionPill(
                                    text = stringResource(if (task.enabled) R.string.sched_disable else R.string.sched_enable),
                                    active = task.enabled,
                                    borderColor = if (task.enabled) ForgeColors.AccentText.copy(alpha = 0.4f) else ForgeColors.BorderSubtle,
                                    fontSize = ForgeType.Caption,
                                    minHeight = 32.dp,
                                    horizontalPadding = 10.dp,
                                    verticalPadding = 4.dp,
                                    onClick = {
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
                                    }
                                )
                                ForgeActionPill(
                                    text = stringResource(R.string.action_delete),
                                    icon = FmIcons.Delete,
                                    accentColor = ForgeColors.DangerRed,
                                    contentColor = ForgeColors.DangerRed,
                                    containerColor = ForgeColors.DangerRed.copy(alpha = 0.12f),
                                    borderColor = ForgeColors.DangerRed.copy(alpha = 0.35f),
                                    fontSize = ForgeType.Caption,
                                    minHeight = 32.dp,
                                    horizontalPadding = 10.dp,
                                    verticalPadding = 4.dp,
                                    onClick = {
                                        vm.clearScheduleError()
                                        deleting = task
                                    }
                                )
                            }
                        }
                    }
                }
    }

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
