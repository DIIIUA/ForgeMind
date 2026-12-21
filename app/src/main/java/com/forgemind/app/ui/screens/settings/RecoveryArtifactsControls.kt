package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.R
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.recovery.RecoveryArtifactsDialog

@Composable
internal fun RecoveryArtifactsControls(vm:MainViewModel) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.recovery_artifacts_title), initiallyExpanded = false) {

    val context=LocalContext.current
    val recovery=remember(context){(context.applicationContext as ForgeMindApp).container.databaseRecovery}
    var open by remember{mutableStateOf(false)}
    val restoring by vm.archiveBusy.collectAsState()
    Surface(Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.medium) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.recovery_artifacts_title),style=MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.recovery_artifacts_description),style=MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled=!restoring,onClick={open=true}) {Text(stringResource(R.string.recovery_artifacts_open))}
        }
    }
    if(open)RecoveryArtifactsDialog(recovery,onDismiss={open=false},onRestore={token->
        open=false;vm.previewRecoveryArtifact(token)
    })

    }
}
