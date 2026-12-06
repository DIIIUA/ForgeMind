package com.forgemind.app.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.forgemind.app.BuildConfig
import com.forgemind.app.R
import com.forgemind.app.license.WorkspaceCapacity
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.screens.settings.LicenseSettingsPane
import com.forgemind.app.ui.theme.ForgeColors

@Composable
fun EditionSummaryCard(vm: MainViewModel, onActivate: () -> Unit) {
    if (!BuildConfig.DEMO_BUILD || BuildConfig.PLAY_STORE_BUILD) return
    val state by vm.licenseState.collectAsState()
    val unlocked = state.isActive && !vm.editionAccess.isLimited
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (unlocked) R.string.demo_unlocked else R.string.demo_title), color = ForgeColors.TextPrimary)
            Text(stringResource(if (unlocked) R.string.demo_unlocked_body else R.string.demo_limits_summary), color = ForgeColors.TextSecondary)
            if (!unlocked) TextButton(onClick = onActivate) { Text(stringResource(R.string.demo_activate)) }
        }
    }
}

/** Shown only by the resumed activity, so Classic and Edge do not show duplicate dialogs. */
@Composable
fun EditionAccessDialog(vm: MainViewModel) {
    if (BuildConfig.PLAY_STORE_BUILD) return
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val notice by vm.editionAccess.notice.collectAsState()
    val showLicense by vm.editionAccess.activationRequested.collectAsState()
    val context = LocalContext.current
    if (lifecycle != Lifecycle.State.RESUMED) return

    if (showLicense) {
        Dialog(onDismissRequest = vm.editionAccess::dismissActivation) {
            Surface(color = ForgeColors.SurfaceCard, shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Text(stringResource(R.string.demo_activate), style = MaterialTheme.typography.titleLarge, color = ForgeColors.TextPrimary)
                    Text(stringResource(R.string.demo_unlock_body), color = ForgeColors.TextSecondary)
                    Spacer(Modifier.height(12.dp))
                    LicenseSettingsPane(vm)
                    TextButton(onClick = vm.editionAccess::dismissActivation) { Text(stringResource(R.string.action_close)) }
                }
            }
        }
        return
    }
    val n = notice ?: return
    val label = when(n.capacity) {
        WorkspaceCapacity.TERMINALS -> R.string.nav_terminal
        WorkspaceCapacity.BROWSER_TABS -> R.string.nav_browser
        WorkspaceCapacity.EDITOR_TABS -> R.string.nav_files
        WorkspaceCapacity.MCP_CONNECTIONS -> R.string.settings_tab_mcp
        WorkspaceCapacity.ACTIVE_SCHEDULES -> R.string.chat_menu_schedules
        WorkspaceCapacity.IMAGE_BATCH -> R.string.settings_tab_local_ai
        WorkspaceCapacity.EDGE_WINDOWS -> R.string.settings_tab_edge_workspace
    }
    AlertDialog(
        onDismissRequest = vm.editionAccess::dismissNotice,
        containerColor = ForgeColors.SurfaceCard,
        title = { Text(stringResource(R.string.demo_limit_title), color = ForgeColors.TextPrimary) },
        text = {
            val body = when(n.capacity) {
                WorkspaceCapacity.IMAGE_BATCH -> stringResource(R.string.demo_image_limit_body)
                WorkspaceCapacity.MCP_CONNECTIONS -> stringResource(R.string.demo_mcp_limit_body)
                WorkspaceCapacity.ACTIVE_SCHEDULES -> stringResource(R.string.demo_schedule_limit_body)
                else -> stringResource(R.string.demo_limit_body, stringResource(label), n.limit)
            }
            Text(body, color = ForgeColors.TextSecondary)
        },
        confirmButton = { TextButton(onClick = { vm.editionAccess.dismissNotice(); vm.editionAccess.requestActivation() }) { Text(stringResource(R.string.demo_activate)) } },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://silentfish.dev/buy")))
                    }
                }) { Text(stringResource(R.string.demo_get_full)) }
                TextButton(onClick = vm.editionAccess::dismissNotice) { Text(stringResource(R.string.action_cancel)) }
            }
        }
    )
}
