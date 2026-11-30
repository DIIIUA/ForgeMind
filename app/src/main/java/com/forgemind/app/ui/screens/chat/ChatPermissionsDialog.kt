package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.CompactFeatureDialog
import com.forgemind.app.ui.components.PermissionPolicyEditor
import com.forgemind.app.ui.theme.ForgeColors

@Composable
fun ChatPermissionsDialog(vm: MainViewModel, sessionId: String, onClose: () -> Unit) {
    val global by vm.agentSettings.collectAsState()
    val overrides by vm.chatPermissionOverrides.collectAsState()
    val grants by vm.toolGrants.collectAsState()
    val tools=remember(vm) {vm.permissionTools()}
    var globalScope by remember(sessionId) {mutableStateOf(false)}
    CompactFeatureDialog(stringResource(R.string.chat_perms_title),onClose) {
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(selected=!globalScope,onClick={globalScope=false},label={Text(stringResource(R.string.chat_permission_scope_chat))})
            FilterChip(selected=globalScope,onClick={globalScope=true},label={Text(stringResource(R.string.chat_permission_scope_global))})
        }
        if(vm.chatPermissionsLoadFailed) Text(stringResource(R.string.chat_permission_load_error),color=ForgeColors.DangerRed)
        if(globalScope) {
            Text(stringResource(R.string.chat_permission_global_hint),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
            key("global") {PermissionPolicyEditor(global,tools,vm::applyPermissionPreset,vm::applyPermissionGroup,vm::setToolApproval)}
        } else {
            val own=overrides[sessionId]
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Text(stringResource(R.string.chat_permission_custom),Modifier.weight(1f))
                Switch(own!=null,onCheckedChange={vm.useChatPermissionOverride(sessionId,it)},enabled=!vm.chatPermissionsLoadFailed)
            }
            if(own==null) Text(stringResource(R.string.chat_permission_inherit_hint),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
            else key(sessionId) {PermissionPolicyEditor(own.applyTo(global),tools,
                {vm.applyChatPermissionPreset(sessionId,it)},
                {group,allowed->vm.applyChatPermissionGroup(sessionId,group,allowed)},
                {name,choice->vm.setChatToolApproval(sessionId,name,choice)})}
        }
        HorizontalDivider()
        val ownGrants=grants.filter {it.sessionId==sessionId}
        var showGrants by remember(sessionId) {mutableStateOf(false)}
        TextButton(onClick={showGrants=!showGrants}) {Text(stringResource(R.string.chat_permission_remembered,ownGrants.size))}
        if(showGrants) {
            if(ownGrants.isEmpty()) Text(stringResource(R.string.chat_perms_empty),style=MaterialTheme.typography.bodySmall)
            ownGrants.forEach {grant ->
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    Text(grant.toolName,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={vm.revokeToolGrant(sessionId,grant.toolName)}) {Text(stringResource(R.string.chat_perms_revoke))}
                }
            }
            if(ownGrants.isNotEmpty()) TextButton(onClick={vm.clearToolGrants(sessionId)}) {Text(stringResource(R.string.chat_perms_revoke_all))}
        }
    }
}
