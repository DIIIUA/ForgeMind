package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.usage.TokenAccounting
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.components.ForgeCard
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeSpace
import com.forgemind.app.ui.theme.ForgeType
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UsageBudgetSettingsPane(
    vm: MainViewModel,
    onOpenApiJournal: () -> Unit = {}
) {
    val context = LocalContext.current
    val settings by vm.agentSettings.collectAsState()
    val rolling30d by vm.usageRolling30dRecords.collectAsState()
    val month by vm.usageMonth.collectAsState()
    val monthly by vm.usageMonthRecords.collectAsState()
    val storageError by vm.usageStorageError.collectAsState()

    val zone = remember { ZoneId.systemDefault() }
    val todayStartMs = remember(rolling30d.size) {
        LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
    }
    val weekStartMs = remember(rolling30d.size) {
        LocalDate.now(zone).minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    val todayRows = remember(rolling30d, todayStartMs) { rolling30d.filter { it.startedAt >= todayStartMs } }
    val weekRows = remember(rolling30d, weekStartMs) { rolling30d.filter { it.startedAt >= weekStartMs } }

    val todayUsd = remember(todayRows) { TokenAccounting.knownUsdTotal(todayRows) }
    val weekUsd = remember(weekRows) { TokenAccounting.knownUsdTotal(weekRows) }
    val month30Usd = remember(rolling30d) { TokenAccounting.knownUsdTotal(rolling30d) }
    val todayTok = remember(todayRows) { TokenAccounting.estimatedTokens(todayRows) }
    val weekTok = remember(weekRows) { TokenAccounting.estimatedTokens(weekRows) }
    val month30Tok = remember(rolling30d) { TokenAccounting.estimatedTokens(rolling30d) }

    var dailyInput by remember(settings.dailySpendLimitUsd) {
        mutableStateOf(if (settings.dailySpendLimitUsd > 0.0) formatUsdInput(settings.dailySpendLimitUsd) else "")
    }
    var perRunInput by remember(settings.perRunSpendLimitUsd) {
        mutableStateOf(if (settings.perRunSpendLimitUsd > 0.0) formatUsdInput(settings.perRunSpendLimitUsd) else "")
    }

    val dailyParsed = dailyInput.trim().replace(',', '.').let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() }
    val perRunParsed = perRunInput.trim().replace(',', '.').let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() }
    val dailyInvalid = dailyParsed == null || dailyParsed < 0.0
    val perRunInvalid = perRunParsed == null || perRunParsed < 0.0
    val isDirty = !dailyInvalid && !perRunInvalid && (
        kotlin.math.abs((dailyParsed ?: 0.0) - settings.dailySpendLimitUsd) > 1e-6 ||
            kotlin.math.abs((perRunParsed ?: 0.0) - settings.perRunSpendLimitUsd) > 1e-6
        )

    if (storageError) {
        Surface(
            color = ForgeColors.DangerRed.copy(alpha = 0.14f),
            shape = ForgeRadius.ShapeM,
            border = BorderStroke(1.dp, ForgeColors.DangerRed.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = stringResource(R.string.usage_storage_error),
                color = ForgeColors.DangerRed,
                fontSize = ForgeType.Meta,
                modifier = Modifier.padding(12.dp)
            )
        }
    }

    // 1. Summary KPI Row: Today / 7 Days / 30 Days
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SpendKpiCard(
            title = stringResource(R.string.budget_period_today),
            usd = todayUsd,
            requests = todayRows.distinctBy { it.chargeId }.size,
            tokens = todayTok.input + todayTok.output,
            accent = if (settings.dailySpendLimitUsd > 0.0 && todayUsd >= BigDecimal.valueOf(settings.dailySpendLimitUsd)) {
                ForgeColors.DangerRed
            } else ForgeColors.AccentEmerald,
            modifier = Modifier.weight(1f)
        )
        SpendKpiCard(
            title = stringResource(R.string.budget_period_7d),
            usd = weekUsd,
            requests = weekRows.distinctBy { it.chargeId }.size,
            tokens = weekTok.input + weekTok.output,
            accent = ForgeColors.AccentBlue,
            modifier = Modifier.weight(1f)
        )
        SpendKpiCard(
            title = stringResource(R.string.budget_period_30d),
            usd = month30Usd,
            requests = rolling30d.distinctBy { it.chargeId }.size,
            tokens = month30Tok.input + month30Tok.output,
            accent = ForgeColors.AccentAmber,
            modifier = Modifier.weight(1f)
        )
    }

    // Daily budget progress bar when a limit is active
    if (settings.dailySpendLimitUsd > 0.0) {
        val limitBd = BigDecimal.valueOf(settings.dailySpendLimitUsd)
        val ratio = if (limitBd.signum() > 0) {
            todayUsd.divide(limitBd, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f)
        } else 0f
        val barColor = when {
            ratio >= 1f -> ForgeColors.DangerRed
            ratio >= 0.8f -> ForgeColors.AccentAmber
            else -> ForgeColors.AccentEmerald
        }
        com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.budget_daily_progress_title)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "\$${formatUsdDisplay(todayUsd)} / \$${formatUsdInput(settings.dailySpendLimitUsd)}",
                    fontSize = ForgeType.Body,
                    fontWeight = FontWeight.SemiBold,
                    color = barColor
                )
                ForgeBadge(text = "${(ratio * 100f).toInt()}%", color = barColor)
            }
            LinearProgressIndicator(
                progress = { ratio },
                color = barColor,
                trackColor = ForgeColors.BorderSubtle,
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
            )
        }
    }

    // 2. Hard Spend Limits Guard
    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.budget_limits_card_title)) {
        Text(
            text = stringResource(R.string.budget_limits_desc),
            fontSize = ForgeType.Meta,
            color = ForgeColors.TextSecondary
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = dailyInput,
                onValueChange = { dailyInput = it },
                label = { Text(stringResource(R.string.budget_daily_limit_label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                placeholder = { Text("0 = ∞") },
                isError = dailyInvalid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = perRunInput,
                onValueChange = { perRunInput = it },
                label = { Text(stringResource(R.string.budget_per_run_limit_label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                placeholder = { Text("0 = ∞") },
                isError = perRunInvalid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(0.0 to stringResource(R.string.budget_preset_off), 0.5 to "\$0.50", 1.0 to "\$1", 5.0 to "\$5", 10.0 to "\$10").forEach { (preset, label) ->
                FilterChip(
                    selected = kotlin.math.abs((dailyParsed ?: -1.0) - preset) < 1e-6,
                    onClick = { dailyInput = if (preset == 0.0) "" else formatUsdInput(preset) },
                    label = { Text(label, fontSize = ForgeType.Caption) }
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = onOpenApiJournal) {
                Icon(FmIcons.Terminal, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.api_journal_title), fontSize = ForgeType.Caption)
            }
            Button(
                enabled = isDirty,
                onClick = {
                    val d = (dailyParsed ?: 0.0).coerceAtLeast(0.0)
                    val r = (perRunParsed ?: 0.0).coerceAtLeast(0.0)
                    vm.saveAgentSettings(settings.copy(dailySpendLimitUsd = d, perRunSpendLimitUsd = r))
                    vm.showToast(context.getString(R.string.budget_saved_toast))
                }
            ) {
                Text(stringResource(R.string.action_save), fontSize = ForgeType.Caption)
            }
        }
    }

    // 3. Monthly Breakdown by Model & Day
    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.budget_monthly_breakdown_title)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = { vm.usageMonth.value = month.minusMonths(1) }) {
                Text("‹", fontSize = ForgeType.Title, color = ForgeColors.TextPrimary)
            }
            Text(
                text = month.toString(),
                fontSize = ForgeType.Body,
                fontWeight = FontWeight.SemiBold,
                color = ForgeColors.TextPrimary
            )
            IconButton(
                enabled = month < YearMonth.now(),
                onClick = { vm.usageMonth.value = month.plusMonths(1) }
            ) {
                Text(
                    "›",
                    fontSize = ForgeType.Title,
                    color = if (month < YearMonth.now()) ForgeColors.TextPrimary else ForgeColors.TextTertiary
                )
            }
        }

        val perModel = remember(monthly) {
            TokenAccounting.perModel(monthly)
                .entries
                .sortedByDescending { entry ->
                    entry.value.fold(BigDecimal.ZERO) { acc, t -> acc + t.known }
                }
        }
        if (perModel.isEmpty()) {
            Text(
                text = stringResource(R.string.usage_no_records),
                fontSize = ForgeType.Meta,
                color = ForgeColors.TextSecondary
            )
        } else {
            val maxKnown = perModel.maxOfOrNull { entry ->
                entry.value.fold(BigDecimal.ZERO) { acc, t -> acc + t.known }
            } ?: BigDecimal.ZERO
            perModel.take(15).forEachIndexed { idx, (key, totals) ->
                if (idx > 0) HorizontalDivider(color = ForgeColors.Divider)
                val knownSum = totals.fold(BigDecimal.ZERO) { acc, t -> acc + t.known }
                val attempts = totals.sumOf { it.attempts }
                val unknown = totals.sumOf { it.unknownAttempts }
                val barFraction = if (maxKnown.signum() > 0) {
                    knownSum.divide(maxKnown, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f)
                } else 0f
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${key.first} / ${key.second}",
                            fontSize = ForgeType.Meta,
                            fontWeight = FontWeight.Medium,
                            color = ForgeColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (knownSum.signum() > 0 || unknown == 0) {
                                "\$${formatUsdDisplay(knownSum)} · $attempts"
                            } else {
                                "? · $attempts"
                            },
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.AccentText
                        )
                    }
                    if (barFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(ForgeColors.BorderSubtle)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(barFraction)
                                    .fillMaxHeight()
                                    .background(ForgeColors.AccentBlue)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpendKpiCard(
    title: String,
    usd: BigDecimal,
    requests: Int,
    tokens: Long,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(title, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = "\$${formatUsdDisplay(usd)}",
                fontSize = ForgeType.Title,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${formatCompactCount(tokens)} tok · $requests",
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatUsdInput(v: Double): String =
    String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

private fun formatUsdDisplay(v: BigDecimal): String {
    if (v.signum() == 0) return "0.00"
    val d = v.toDouble()
    return when {
        d < 0.01 -> String.format(Locale.US, "%.4f", d)
        else -> String.format(Locale.US, "%.2f", d)
    }
}

private fun formatCompactCount(n: Long): String = when {
    n >= 1_000_000L -> String.format(Locale.US, "%.1fM", n / 1_000_000.0)
    n >= 1_000L -> String.format(Locale.US, "%.1fK", n / 1_000.0)
    else -> n.toString()
}
