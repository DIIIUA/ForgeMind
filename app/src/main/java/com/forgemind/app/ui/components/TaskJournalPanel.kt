package com.forgemind.app.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.data.history.*
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.TaskJournalPanel(vm: MainViewModel, sessionId: String, checkpoint: Long) {
    var onlyErrors by remember(sessionId) { mutableStateOf(false) }
    var category by remember(sessionId) { mutableStateOf("all") }
    var cursors by remember(sessionId, onlyErrors, category) { mutableStateOf(listOf<String?>(null)) }
    val before = cursors.last()
    var refresh by remember(sessionId) { mutableLongStateOf(0) }
    var page by remember(sessionId, before, onlyErrors, category) { mutableStateOf<ActionJournalPage?>(null) }
    var loading by remember(sessionId, before, onlyErrors, category) { mutableStateOf(false) }
    var error by remember(sessionId, before, onlyErrors, category) { mutableStateOf<String?>(null) }
    var selected by remember(sessionId) { mutableStateOf<ActionJournalRow?>(null) }

    LaunchedEffect(sessionId, before, onlyErrors, category, refresh, if (before == null) checkpoint else 0L) {
        loading = true; error = null
        try {
            val loaded = vm.taskJournalPage(sessionId, before, onlyErrors, category)
            currentCoroutineContext().ensureActive(); page = loaded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message.orEmpty()
        } finally {
            if (currentCoroutineContext().isActive) loading = false
        }
    }

    Text(
        text = stringResource(R.string.task_journal_scope),
        fontSize = ForgeType.Caption,
        lineHeight = 16.sp,
        color = ForgeColors.TextSecondary
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        ForgeActionPill(
            text = stringResource(R.string.task_journal_errors),
            icon = FmIcons.Warning,
            active = onlyErrors,
            accentColor = ForgeColors.DangerRed,
            borderColor = if (onlyErrors) ForgeColors.DangerRed.copy(alpha = 0.45f) else ForgeColors.BorderSubtle,
            fontSize = ForgeType.Caption,
            minHeight = 32.dp,
            horizontalPadding = 10.dp,
            onClick = { onlyErrors = !onlyErrors }
        )
        ForgeActionPill(
            text = stringResource(R.string.task_journal_refresh),
            icon = FmIcons.Refresh,
            enabled = !loading,
            borderColor = ForgeColors.BorderSubtle,
            fontSize = ForgeType.Caption,
            minHeight = 32.dp,
            horizontalPadding = 10.dp,
            onClick = { cursors = listOf(null); refresh++ }
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        listOf(
            "all" to R.string.task_journal_cat_all,
            "files" to R.string.task_journal_cat_files,
            "commands" to R.string.task_journal_cat_commands,
            "browser" to R.string.task_journal_cat_browser,
            "codemode" to R.string.task_journal_cat_codemode,
            "local_ai" to R.string.task_journal_cat_local_ai,
            "other" to R.string.task_journal_cat_other
        ).forEach { (catId, labelRes) ->
            val selectedCat = category == catId
            ForgeActionPill(
                text = stringResource(labelRes),
                active = selectedCat,
                borderColor = if (selectedCat) ForgeColors.AccentText.copy(alpha = 0.45f) else ForgeColors.BorderSubtle,
                fontSize = ForgeType.Caption,
                minHeight = 30.dp,
                horizontalPadding = 10.dp,
                verticalPadding = 4.dp,
                onClick = { category = catId }
            )
        }
    }

    if (loading) {
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = ForgeColors.AccentText,
            trackColor = ForgeColors.SurfaceElevated
        )
    }
    error?.let {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = ForgeRadius.ShapeS,
            color = ForgeColors.DangerRed.copy(alpha = 0.12f),
            border = BorderStroke(1.dp, ForgeColors.DangerRed.copy(alpha = 0.4f))
        ) {
            Text(
                text = stringResource(R.string.task_journal_load_error) + "\n" + it,
                fontSize = ForgeType.Caption,
                color = ForgeColors.DangerRed,
                modifier = Modifier.padding(10.dp)
            )
        }
    }

    val rows = page?.takeIf { it.sessionId == sessionId }?.rows.orEmpty()
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    LazyColumn(
        modifier = Modifier
            .weight(1f, fill = false)
            .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (rows.isEmpty() && !loading && error == null) {
            item {
                Text(
                    text = stringResource(R.string.task_journal_empty),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
        }
        items(rows, key = { it.messageId }) { row ->
            val badgeColor = if (row.isError) ForgeColors.DangerRed else ForgeColors.AccentEmerald
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = ForgeRadius.ShapeM,
                color = ForgeColors.SurfaceElevated,
                border = BorderStroke(
                    1.dp,
                    if (row.isError) ForgeColors.DangerRed.copy(alpha = 0.35f) else ForgeColors.BorderSubtle.copy(alpha = 0.7f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = row.tool,
                            fontSize = ForgeType.Meta,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        ForgeBadge(
                            text = stringResource(if (row.isError) R.string.task_journal_failed else R.string.task_journal_ok),
                            color = badgeColor
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = dateFmt.format(Date(row.createdAt)),
                            fontSize = 11.sp,
                            color = ForgeColors.TextTertiary
                        )
                        ForgeActionPill(
                            text = stringResource(R.string.task_journal_result),
                            borderColor = ForgeColors.BorderSubtle,
                            fontSize = ForgeType.Caption,
                            minHeight = 30.dp,
                            horizontalPadding = 10.dp,
                            verticalPadding = 3.dp,
                            onClick = { selected = row }
                        )
                    }
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        ForgeActionPill(
            text = stringResource(R.string.task_journal_newer),
            enabled = cursors.size > 1 && !loading,
            borderColor = ForgeColors.BorderSubtle,
            fontSize = ForgeType.Caption,
            minHeight = 34.dp,
            horizontalPadding = 12.dp,
            onClick = { cursors = cursors.dropLast(1) }
        )
        ForgeActionPill(
            text = stringResource(R.string.task_journal_older),
            enabled = page?.nextBeforeId != null && !loading,
            borderColor = ForgeColors.BorderSubtle,
            fontSize = ForgeType.Caption,
            minHeight = 34.dp,
            horizontalPadding = 12.dp,
            onClick = { page?.nextBeforeId?.let { cursors = cursors + it } }
        )
    }

    selected?.takeIf { it.sessionId == sessionId }?.let { row ->
        TaskJournalResultDialog(vm, row) { selected = null }
    }
}

@Composable
private fun TaskJournalResultDialog(vm: MainViewModel, row: ActionJournalRow, onClose: () -> Unit) {
    var loaded by remember(row.sessionId, row.messageId) { mutableStateOf<ActionJournalResult?>(null) }
    var error by remember(row.sessionId, row.messageId) { mutableStateOf<String?>(null) }
    var retry by remember(row.sessionId, row.messageId) { mutableLongStateOf(0) }
    LaunchedEffect(row.sessionId, row.messageId, retry) {
        error = null
        try {
            val result = vm.taskJournalResult(row.sessionId, row.messageId)
            currentCoroutineContext().ensureActive(); loaded = result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message.orEmpty()
        }
    }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copyError = stringResource(R.string.task_journal_copy_error)
    val result = loaded?.takeIf { it.row.sessionId == row.sessionId && it.row.messageId == row.messageId }
    if (result != null) {
        FullTextDialog(row.tool, result.text, onClose) {
            try {
                clipboard.setText(AnnotatedString(result.text))
                vm.showToast(context.getString(R.string.copied_to_clipboard))
            } catch (_: Exception) {
                Toast.makeText(context, copyError, Toast.LENGTH_LONG).show()
            }
        }
    } else {
        CompactFeatureDialog(row.tool, onClose) {
            if (error == null) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = ForgeColors.AccentText,
                    trackColor = ForgeColors.SurfaceElevated
                )
            } else {
                Text(stringResource(R.string.task_journal_load_error) + "\n" + error, color = ForgeColors.DangerRed)
                ForgeActionPill(
                    text = stringResource(R.string.task_journal_refresh),
                    icon = FmIcons.Refresh,
                    onClick = { retry++ },
                    minHeight = 36.dp
                )
            }
        }
    }
}
