package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.usage.ModelTokenPricing

@Composable
fun ProviderPricingFields(modelId:String,pricing:ModelTokenPricing?,onChange:(ModelTokenPricing?)->Unit) {
    val p=pricing ?: ModelTokenPricing()
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.usage_model_tariff,modelId),style=MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.usage_tariff_help),style=MaterialTheme.typography.bodySmall)
        OutlinedTextField(p.currency,{onChange(p.copy(currency=it.take(12)))},label={Text(stringResource(R.string.usage_currency))},singleLine=true)
        @Composable fun rate(value:String?,label:Int,change:(String?)->ModelTokenPricing) {
            OutlinedTextField(value.orEmpty(),{onChange(change(it.trim().ifEmpty { null }))},label={Text(stringResource(label))},
                singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),modifier=Modifier.fillMaxWidth())
        }
        rate(p.input,R.string.usage_price_input) {p.copy(input=it)}
        rate(p.cachedInput,R.string.usage_price_cache) {p.copy(cachedInput=it)}
        rate(p.output,R.string.usage_price_output) {p.copy(output=it)}
        rate(p.cacheWrite,R.string.usage_price_write) {p.copy(cacheWrite=it)}
        rate(p.cacheWrite5m,R.string.usage_price_write5) {p.copy(cacheWrite5m=it)}
        rate(p.cacheWrite1h,R.string.usage_price_write60) {p.copy(cacheWrite1h=it)}
        if(runCatching { p.validate() }.isFailure) Text(stringResource(R.string.usage_invalid_price),color=MaterialTheme.colorScheme.error)
        TextButton(onClick={onChange(null)}) {Text(stringResource(R.string.usage_remove_tariff))}
    }
}
