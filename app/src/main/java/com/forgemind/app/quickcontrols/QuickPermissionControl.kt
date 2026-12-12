package com.forgemind.app.quickcontrols

import com.forgemind.app.agent.ToolPermissionGroup
import com.forgemind.app.agent.ToolPermissionPolicy
import com.forgemind.app.data.model.AgentSettings

/** Exactly the normal permission page's group and preset behavior, including per-tool exceptions. */
object QuickPermissionControl {
    fun group(path: String): ToolPermissionGroup? = when (path) {
        "autoApproveRead" -> ToolPermissionGroup.READ
        "autoApproveFileWrite" -> ToolPermissionGroup.WRITE
        "autoApproveFileDelete" -> ToolPermissionGroup.DELETE
        "autoApproveShell" -> ToolPermissionGroup.TERMINAL
        "autoApproveBrowser" -> ToolPermissionGroup.BROWSER
        "autoApproveBrowserJs" -> ToolPermissionGroup.BROWSER_JS
        "autoApproveMcp" -> ToolPermissionGroup.MCP
        "autoApproveChatManage" -> ToolPermissionGroup.CHAT
        else -> null
    }
    fun effective(settings: AgentSettings, path: String, raw: Boolean): Boolean =
        group(path)?.let { (settings.autoApproveAll || raw) && !ToolPermissionPolicy.hasAskExceptions(settings, it) } ?: raw
    fun apply(settings: AgentSettings, path: String, value: Boolean): AgentSettings? =
        group(path)?.let { ToolPermissionPolicy.setGroup(settings, it, value) }
            ?: if (path == "autoApproveAll") ToolPermissionPolicy.preset(settings, if (value) "ALL" else "STANDARD") else null
}
