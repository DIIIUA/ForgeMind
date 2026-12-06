package com.forgemind.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.agent.ToolPermissionGroup
import com.forgemind.app.agent.ToolPermissionPolicy
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.llm.LlmToolSpec
import com.forgemind.app.ui.theme.ForgeColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PermissionPolicyEditor(settings: AgentSettings, tools: List<LlmToolSpec>,
    onPreset: (String) -> Unit, onGroup: (ToolPermissionGroup,Boolean) -> Unit,
    onTool: (String,String) -> Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        TextButton(onClick={onPreset("ASK")}) { Text(stringResource(R.string.settings_perm_preset_ask)) }
        TextButton(onClick={onPreset("STANDARD")}) { Text(stringResource(R.string.settings_perm_preset_standard)) }
        FilledTonalButton(onClick={onPreset("ALL")}) { Text(stringResource(R.string.permissions_allow_all)) }
    }
    Text(stringResource(R.string.permissions_groups_explanation),style=MaterialTheme.typography.bodySmall,
        color=ForgeColors.TextSecondary)
    var showGroups by remember {mutableStateOf(false)}
    TextButton(onClick={showGroups=!showGroups}) {Text(stringResource(R.string.settings_perm_more,8))}
    if(showGroups) {
        val groups=listOf(ToolPermissionGroup.READ to R.string.settings_perm_read,
            ToolPermissionGroup.WRITE to R.string.settings_perm_write,ToolPermissionGroup.DELETE to R.string.settings_perm_delete,
            ToolPermissionGroup.TERMINAL to R.string.settings_perm_shell,ToolPermissionGroup.BROWSER to R.string.settings_perm_browser,
            ToolPermissionGroup.BROWSER_JS to R.string.settings_perm_browser_js,ToolPermissionGroup.MCP to R.string.settings_perm_mcp,
            ToolPermissionGroup.CHAT to R.string.settings_perm_chat)
        groups.forEach {(group,label) ->
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(label),style=MaterialTheme.typography.bodyMedium)
                    if (group == ToolPermissionGroup.BROWSER && !settings.autoApproveAll &&
                        settings.autoApproveBrowser && !settings.autoApproveBrowserJs) {
                        Text(
                            stringResource(R.string.settings_perm_browser_js_asks_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = ForgeColors.TextSecondary
                        )
                    }
                }
                val enabled = ToolPermissionPolicy.enabled(settings, group)
                Switch(checked=(settings.autoApproveAll || enabled) &&
                    !ToolPermissionPolicy.hasAskExceptions(settings,group),onCheckedChange={onGroup(group,it)})
            }
        }
    }
    var showTools by remember {mutableStateOf(false)}
    TextButton(onClick={showTools=!showTools}) {
        Text(stringResource(if(showTools) R.string.permissions_hide_tools else R.string.permissions_show_tools,tools.size))
    }
    if(showTools) {
        var query by remember {mutableStateOf("")}
        OutlinedTextField(query,{query=it},label={Text(stringResource(R.string.permissions_filter_tools))},
            singleLine=true,modifier=Modifier.fillMaxWidth())
        tools.filter {query.isBlank() || it.name.contains(query,true) || it.description.contains(query,true)}.forEach {tool ->
            HorizontalDivider()
            Text(tool.name,style=MaterialTheme.typography.titleSmall)
            Text(tool.description,style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
            val choice=when {
                settings.blockedTools.any {it.equals(tool.name,true)} -> "ASK"
                settings.allowedTools.any {it.equals(tool.name,true)} -> "ALLOW"
                else -> "DEFAULT"
            }
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                listOf("DEFAULT" to R.string.permissions_choice_default,"ALLOW" to R.string.permissions_choice_allow,
                    "ASK" to R.string.permissions_choice_ask).forEach {(value,label) ->
                    FilterChip(selected=choice==value,onClick={onTool(tool.name,value)},label={Text(stringResource(label))})
                }
            }
        }
    }
}
