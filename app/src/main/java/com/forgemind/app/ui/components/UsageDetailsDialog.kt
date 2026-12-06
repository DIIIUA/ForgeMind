package com.forgemind.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.forgemind.app.R
import com.forgemind.app.data.usage.*
import com.forgemind.app.ui.MainViewModel
import java.math.BigDecimal
import java.time.ZoneId
import java.time.YearMonth
import java.text.DateFormat
import java.util.Date

@Composable
fun UsageSummaryText(rows:List<UsageAttemptRecord>):String {
    if(rows.isEmpty()) return stringResource(R.string.usage_no_records)
    return TokenAccounting.totals(rows).map { UsageTotalText(it) }.joinToString(" · ")
}

@Composable
private fun UsageTotalText(total:TokenAccounting.Total):String = if(!total.hasDisplayableAmount)
    stringResource(R.string.usage_amount_unknown,total.unknownAttempts)
else (if(total.unknownAttempts>0) "≥ " else "")+TokenAccounting.money(total.known)+" "+total.currency+
    if(total.unknownAttempts>0) " (+${total.unknownAttempts} ?)" else ""

@Composable
private fun UsageEstimateText(rows:List<UsageAttemptRecord>):String {
    val tokens=TokenAccounting.estimatedTokens(rows)
    val text=stringResource(R.string.usage_estimated_tokens,tokens.input.toString(),tokens.output.toString())
    val estimates=rows.distinctBy {it.chargeId}.mapNotNull {TokenAccounting.liveEstimate(it)}
    if(estimates.size!=rows.distinctBy {it.chargeId}.size) return text
    val amounts=estimates.groupBy {it.currency}.map { (currency,items) ->
        "≈ "+TokenAccounting.money(items.fold(BigDecimal.ZERO) {total,cost->total+cost.knownTotal})+" "+currency
    }
    return text+" · "+amounts.joinToString(" · ")
}

@Composable
fun MessageUsageLabel(rows:List<UsageAttemptRecord>,onOpen:()->Unit) {
    if(rows.isEmpty()) return
    TextButton(onClick=onOpen,modifier=Modifier.fillMaxWidth(),
        shape=androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        contentPadding=PaddingValues(horizontal=10.dp,vertical=6.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.usage_title)+": "+UsageSummaryText(rows),style=MaterialTheme.typography.labelSmall)
            // Kept on completed and stopped messages too, so a fast reply cannot hide the estimate.
            Text(stringResource(R.string.usage_live_estimate)+": "+UsageEstimateText(rows),style=MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
fun UsageDetailsDialog(vm:MainViewModel,messageId:String?,onDismiss:()->Unit) {
    val chat by vm.usageChatRecords.collectAsState()
    val month by vm.usageMonth.collectAsState()
    val monthly by vm.usageMonthRecords.collectAsState()
    val storageError by vm.usageStorageError.collectAsState()
    var global by remember { mutableStateOf(false) }
    val owner by vm.currentSessionId.collectAsState()
    val owned=chat.filter {it.sessionId==owner || it.rootSessionId==owner}
    val zone=ZoneId.systemDefault()
    val start=month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val end=month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val rows=if(global) monthly.filter {it.startedAt>=start && it.startedAt<end}
        else if(messageId==null) owned else owned.filter {it.messageId==messageId}
    var shown by remember(messageId,global) { mutableIntStateOf(40) }
    CompactFeatureDialog(stringResource(R.string.usage_title),onDismiss) {
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected=!global,onClick={global=false},label={Text(stringResource(if(messageId==null) R.string.usage_chat else R.string.usage_message))})
                    FilterChip(selected=global,onClick={global=true},label={Text(stringResource(R.string.usage_global))})
                }
                Text(stringResource(R.string.usage_accounting_help),style=MaterialTheme.typography.bodySmall)
                if(storageError) Text(stringResource(R.string.usage_storage_error),color=MaterialTheme.colorScheme.error)
                if(global) {
                    Row {
                        TextButton(onClick={vm.usageMonth.value=month.minusMonths(1)}) {Text("‹")}
                        Text(month.toString(),Modifier.weight(1f))
                        TextButton(onClick={vm.usageMonth.value=month.plusMonths(1)},enabled=month<YearMonth.now()) {Text("›")}
                    }
                    Text(UsageSummaryText(rows.filter { it.countInGlobal }.distinctBy { it.chargeId }))
                    Text(stringResource(R.string.usage_by_model),style=MaterialTheme.typography.titleSmall)
                    val modelTotals=remember(rows) {TokenAccounting.perModel(rows)}
                    val maxima=modelTotals.values.flatten().groupBy { it.currency }.mapValues { it.value.fold(BigDecimal.ZERO) { sum,t -> sum+t.known } }
                    modelTotals.forEach { (key,totals) ->
                        Text(key.first+" / "+key.second,style=MaterialTheme.typography.bodySmall)
                        totals.forEach { total ->
                            Text(UsageTotalText(total)+" · ${total.attempts}",style=MaterialTheme.typography.bodySmall)
                            val max=maxima[total.currency] ?: BigDecimal.ZERO
                            if(max.signum()>0) LinearProgressIndicator(progress={total.known.divide(max,6,java.math.RoundingMode.HALF_UP).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                        }
                    }
                    Text(stringResource(R.string.usage_daily),style=MaterialTheme.typography.titleSmall)
                    UsageDailyChart(rows,month)
                    TokenAccounting.daily(rows,ZoneId.systemDefault()).forEach { (day,totals) ->
                        Text(day+" · "+totals.map {UsageTotalText(it)}.joinToString(" · "),style=MaterialTheme.typography.bodySmall)
                    }
                } else {
                    Text(UsageSummaryText(rows))
                    if(messageId==null) rows.groupBy { it.turnId }.forEach { (turn,items) ->
                        Text(stringResource(R.string.usage_turn)+" "+turn.take(8)+": "+UsageSummaryText(items),style=MaterialTheme.typography.bodySmall)
                    }
                    // Explicit paging keeps every attempt accessible without composing the entire history.
                    rows.take(shown).forEach { row ->
                        HorizontalDivider()
                        Text("${row.providerId} / ${row.modelId}",style=MaterialTheme.typography.titleSmall)
                        Text("${DateFormat.getDateTimeInstance().format(Date(row.startedAt))} · ${row.purpose} · ${row.outcome}",style=MaterialTheme.typography.bodySmall)
                        val u=row.usage
                        Text(stringResource(R.string.usage_token_detail,u.input?.toString() ?: "?",u.cachedInput?.toString() ?: "?",
                            u.output?.toString() ?: "?",u.reasoning?.toString() ?: "?"),style=MaterialTheme.typography.bodySmall)
                        val cost=TokenAccounting.cost(row)
                        val costText=cost?.takeIf {it.complete || it.knownTotal.signum()!=0}?.let { c -> c.components.entries.joinToString(" + ") { it.key+" "+TokenAccounting.money(it.value) }+
                            " ${c.currency}"+if(c.reported) " · "+stringResource(R.string.usage_provider_reported) else " · "+stringResource(R.string.usage_tariff_estimate)
                        }
                        Text(costText ?: stringResource(R.string.usage_unknown),style=MaterialTheme.typography.bodySmall)
                        if(!row.usageReported && costText!=null) Text(stringResource(R.string.usage_unknown),style=MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.usage_live_estimate)+": "+UsageEstimateText(listOf(row)),style=MaterialTheme.typography.bodySmall)
                        if(TokenAccounting.liveEstimate(row)==null) Text(stringResource(R.string.usage_estimate_no_price),style=MaterialTheme.typography.bodySmall)
                        row.pricing?.let { price -> Text(stringResource(R.string.usage_price_snapshot,
                            price.input ?: "?",price.cachedInput ?: "?",price.output ?: "?",price.currency),style=MaterialTheme.typography.bodySmall) }
                    }
                    if(rows.size>shown) TextButton(onClick={shown+=40}) {Text(stringResource(R.string.usage_more,rows.size-shown))}
                }
    }
}

@Composable
private fun UsageDailyChart(rows:List<UsageAttemptRecord>,month:YearMonth) {
    val daily=remember(rows) {TokenAccounting.daily(rows,ZoneId.systemDefault())}
    val currencies=remember(daily) {daily.values.flatten().map {it.currency}.distinct().filter {it!="?"}}
    val color=MaterialTheme.colorScheme.primary
    currencies.forEach { currency ->
        val points=(1..month.lengthOfMonth()).map { day ->
            val total=daily[month.atDay(day).toString()]?.firstOrNull {it.currency==currency}
            if(total==null) 0.0 else if(total.unknownAttempts>0) null else total.known.toDouble()
        }
        val max=points.filterNotNull().maxOrNull()?.takeIf {it>0} ?: 1.0
        Text(currency,style=MaterialTheme.typography.labelSmall)
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(90.dp)) {
            fun point(index:Int,value:Double)=androidx.compose.ui.geometry.Offset(
                4.dp.toPx()+(size.width-8.dp.toPx())*index/(points.size-1).coerceAtLeast(1),
                size.height-4.dp.toPx()-(size.height-8.dp.toPx())*(value/max).toFloat())
            points.forEachIndexed { index,value -> if(value!=null) {
                val next=points.getOrNull(index+1)
                if(next!=null) drawLine(color,point(index,value),point(index+1,next),2.dp.toPx())
                drawCircle(color,2.dp.toPx(),point(index,value))
            } }
        }
        Row {Text("1",Modifier.weight(1f));Text(month.lengthOfMonth().toString())}
    }
}
