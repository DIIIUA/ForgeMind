package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.model.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProviderProxyFields(proxy: ProviderProxyConfig,portText: String,onPortChange: (String)->Unit,onChange: (ProviderProxyConfig)->Unit) {
    Text(stringResource(R.string.proxy_title),style=MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.proxy_scope_hint),style=MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        ProviderProxyMode.entries.forEach { mode ->
            val label=when(mode) {
                ProviderProxyMode.SYSTEM -> R.string.proxy_system
                ProviderProxyMode.DIRECT -> R.string.proxy_direct
                ProviderProxyMode.HTTP -> R.string.proxy_http
                ProviderProxyMode.SOCKS5 -> R.string.proxy_socks
            }
            FilterChip(selected=proxy.mode==mode,onClick={onChange(proxy.copy(mode=mode,authEnabled=proxy.authEnabled && mode==ProviderProxyMode.HTTP))},label={Text(stringResource(label))})
        }
    }
    if(proxy.mode in setOf(ProviderProxyMode.HTTP,ProviderProxyMode.SOCKS5)) {
        OutlinedTextField(value=proxy.host,onValueChange={onChange(proxy.copy(host=it))},label={Text(stringResource(R.string.proxy_host))},
            placeholder={Text("127.0.0.1")},singleLine=true,modifier=Modifier.fillMaxWidth())
        OutlinedTextField(value=portText,onValueChange={onPortChange(it.filter(Char::isDigit).take(5))},label={Text(stringResource(R.string.proxy_port))},
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true,modifier=Modifier.fillMaxWidth())
        if(proxy.mode==ProviderProxyMode.HTTP) {
            Row {
                Checkbox(checked=proxy.authEnabled,onCheckedChange={onChange(proxy.copy(authEnabled=it))})
                Text(stringResource(R.string.proxy_auth))
            }
            if(proxy.authEnabled) {
                OutlinedTextField(value=proxy.username,onValueChange={onChange(proxy.copy(username=it))},
                    label={Text(stringResource(R.string.proxy_username))},singleLine=true,modifier=Modifier.fillMaxWidth())
                OutlinedTextField(value=proxy.password,onValueChange={onChange(proxy.copy(password=it,credentialsAvailable=true))},
                    label={Text(stringResource(R.string.proxy_password))},singleLine=true,visualTransformation=PasswordVisualTransformation(),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),modifier=Modifier.fillMaxWidth())
                Text(stringResource(R.string.proxy_secret_hint),style=MaterialTheme.typography.bodySmall)
                if(!proxy.credentialsAvailable) Text(stringResource(R.string.proxy_secret_unavailable),color=MaterialTheme.colorScheme.error)
            }
        } else Text(stringResource(R.string.proxy_socks_hint),style=MaterialTheme.typography.bodySmall)
        val valid=runCatching { proxy.copy(port=portText.toIntOrNull() ?: 0).normalized().validate() }.isSuccess
        if(!valid) Text(stringResource(R.string.proxy_invalid),color=MaterialTheme.colorScheme.error)
    }
}
