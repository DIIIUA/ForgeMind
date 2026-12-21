package com.forgemind.app.agent

import com.forgemind.app.data.model.AgentSettings
import kotlinx.serialization.json.*

enum class ToolPermissionGroup { READ, WRITE, DELETE, TERMINAL, BROWSER, BROWSER_JS, MCP, CHAT }

/** Shared by group controls, per-command exceptions, and actual approval decisions. */
object ToolPermissionPolicy {
    private val commands = setOf("run_command", "run_command_async", "check_command_status", "kill_command", "list_command_tasks", "wait_command_tasks")
    private val writes = setOf("file_write", "file_edit", "file_patch", "file_append", "file_move", "create_folder", "archive_create", "archive_extract", "transfer_file", "snapshot_restore", "web_download")
    private val chatReads = setOf("chat_list_sessions", "chat_read_session", "chat_search_history", "chat_read_instructions", "session_audit_log")
    private val terminalReads = setOf("terminal_list_tabs", "check_command_status", "list_command_tasks", "wait_command_tasks")

    fun groups(toolName: String): Set<ToolPermissionGroup> {
        val name = toolName.trim().lowercase()
        return when {
            name == "file_delete" -> setOf(ToolPermissionGroup.DELETE)
            name in writes -> setOf(ToolPermissionGroup.WRITE)
            name in terminalReads -> setOf(ToolPermissionGroup.READ, ToolPermissionGroup.TERMINAL)
            name.startsWith("terminal_") || name in commands -> setOf(ToolPermissionGroup.TERMINAL)
            name == "browser_agent_eval_js" -> setOf(ToolPermissionGroup.BROWSER, ToolPermissionGroup.BROWSER_JS)
            name in setOf("screen_read_windows", "web_search", "web_scrape", "web_scrape_site") -> setOf(ToolPermissionGroup.READ, ToolPermissionGroup.BROWSER)
            name=="credential_manager" || name.startsWith("browser_") || name.startsWith("web_") || name.startsWith("screen_") -> setOf(ToolPermissionGroup.BROWSER)
            name == "mcp_list_servers" -> setOf(ToolPermissionGroup.READ, ToolPermissionGroup.MCP)
            name.startsWith("mcp_") || name.startsWith("mcp:") -> setOf(ToolPermissionGroup.MCP)
            name == "skill_manage" -> setOf(ToolPermissionGroup.READ, ToolPermissionGroup.BROWSER)
            name == "agent_team" -> setOf(ToolPermissionGroup.READ, ToolPermissionGroup.CHAT)
            name in chatReads -> setOf(ToolPermissionGroup.READ, ToolPermissionGroup.CHAT)
            name == "device_clipboard" -> setOf(ToolPermissionGroup.READ, ToolPermissionGroup.CHAT)
            name == "report_tool_issue" -> setOf(ToolPermissionGroup.WRITE)
            name in setOf("notify_user", "memory_propose", "knowledge_manage", "schedule_manage") -> setOf(ToolPermissionGroup.CHAT)
            name.startsWith("chat_") || name in setOf("context_compact", "voice_speak", "preview_server_control", "app_navigate") -> setOf(ToolPermissionGroup.CHAT)
            name == "media_endpoints" -> setOf(ToolPermissionGroup.READ)
            name in setOf("media_generate_image", "media_generate_video") -> setOf(ToolPermissionGroup.CHAT, ToolPermissionGroup.WRITE)
            name == "editor_list_tabs" -> setOf(ToolPermissionGroup.READ, ToolPermissionGroup.CHAT)
            name.startsWith("editor_") -> setOf(ToolPermissionGroup.CHAT)
            else -> setOf(ToolPermissionGroup.READ)
        }
    }

    fun enabled(settings: AgentSettings, group: ToolPermissionGroup): Boolean = when (group) {
        ToolPermissionGroup.READ -> settings.autoApproveRead
        ToolPermissionGroup.WRITE -> settings.autoApproveFileWrite
        ToolPermissionGroup.DELETE -> settings.autoApproveFileDelete
        ToolPermissionGroup.TERMINAL -> settings.autoApproveShell
        ToolPermissionGroup.BROWSER -> settings.autoApproveBrowser
        ToolPermissionGroup.BROWSER_JS -> settings.autoApproveBrowserJs
        ToolPermissionGroup.MCP -> settings.autoApproveMcp
        ToolPermissionGroup.CHAT -> settings.autoApproveChatManage
    }

    fun allowsByGroup(settings: AgentSettings, name: String): Boolean =
        if (name.trim().equals("browser_agent_eval_js", ignoreCase = true)) settings.autoApproveBrowserJs
        else groups(name).any { enabled(settings,it) }

    fun setGroup(settings: AgentSettings, group: ToolPermissionGroup, enabled: Boolean): AgentSettings {
        val base = settings.copy(autoApproveAll = settings.autoApproveAll && enabled,
            allowedTools = settings.allowedTools.filterNot { group in groups(it) },
            blockedTools = settings.blockedTools.filterNot { group in groups(it) })
        return when (group) {
            ToolPermissionGroup.READ -> base.copy(autoApproveRead=enabled)
            ToolPermissionGroup.WRITE -> base.copy(autoApproveFileWrite=enabled)
            ToolPermissionGroup.DELETE -> base.copy(autoApproveFileDelete=enabled)
            ToolPermissionGroup.TERMINAL -> base.copy(autoApproveShell=enabled)
            ToolPermissionGroup.BROWSER -> base.copy(autoApproveBrowser=enabled,autoApproveBrowserJs=enabled)
            ToolPermissionGroup.BROWSER_JS -> base.copy(autoApproveBrowserJs=enabled)
            ToolPermissionGroup.MCP -> base.copy(autoApproveMcp=enabled)
            ToolPermissionGroup.CHAT -> base.copy(autoApproveChatManage=enabled)
        }
    }

    /** A deliberate preset replaces old per-command exceptions rather than silently retaining them. */
    fun preset(settings: AgentSettings, mode: String): AgentSettings {
        val cleared = settings.copy(allowedTools=emptyList(),blockedTools=emptyList())
        return when (mode) {
            "ALL" -> cleared.copy(autoApproveAll=true,autoApproveSafe=true,autoApproveRead=true,
                autoApproveFileWrite=true,autoApproveFileDelete=true,autoApproveShell=true,autoApproveBrowser=true,
                autoApproveBrowserJs=true,autoApproveMcp=true,autoApproveChatManage=true)
            "ASK" -> cleared.copy(autoApproveAll=false,autoApproveSafe=false,autoApproveRead=false,
                autoApproveFileWrite=false,autoApproveFileDelete=false,autoApproveShell=false,autoApproveBrowser=false,
                autoApproveBrowserJs=false,autoApproveMcp=false,autoApproveChatManage=false)
            "STANDARD" -> cleared.copy(autoApproveAll=false,autoApproveSafe=true,autoApproveRead=true,
                autoApproveFileWrite=true,autoApproveFileDelete=false,autoApproveShell=false,autoApproveBrowser=true,
                autoApproveBrowserJs=false,autoApproveMcp=false,autoApproveChatManage=true)
            else -> error("Unknown permission preset")
        }
    }

    /** Rebase only keys changed by this UI edit; a delayed write cannot undo another control. */
    fun mergeEdit(before: AgentSettings, requested: AgentSettings, latest: AgentSettings): AgentSettings {
        val json = Json { encodeDefaults = true }
        val old = json.encodeToJsonElement(before).jsonObject
        val edited = json.encodeToJsonElement(requested).jsonObject
        val current = json.encodeToJsonElement(latest).jsonObject.toMutableMap()
        edited.forEach { (key,value) -> if (old[key] != value) current[key] = value }
        return json.decodeFromJsonElement(JsonObject(current))
    }

    fun hasAskExceptions(settings: AgentSettings, group: ToolPermissionGroup): Boolean =
        settings.blockedTools.any { group in groups(it) }

    /** A wrapper does not erase the user's explicit JavaScript rule. ALL still permits JS. */
    fun batchJsRequiresApproval(settings: AgentSettings): Boolean =
        settings.blockedTools.any { it.equals("browser_agent_eval_js", true) } ||
            (!settings.autoApproveAll && !settings.autoApproveBrowserJs &&
                settings.allowedTools.none { it.equals("browser_agent_eval_js", true) })

    /** Only relevant permission changes revoke a remembered chat grant. Non-permission edits do not. */
    fun changedCommands(old: AgentSettings, next: AgentSettings, names: Set<String>): Set<String> = names.filterTo(mutableSetOf()) { name ->
        old.autoApproveAll != next.autoApproveAll ||
            old.allowedTools.any { it.equals(name,true) } != next.allowedTools.any { it.equals(name,true) } ||
            old.blockedTools.any { it.equals(name,true) } != next.blockedTools.any { it.equals(name,true) } ||
            groups(name).any { enabled(old,it) != enabled(next,it) } ||
            (name.trim().equals("browser_agent_batch", ignoreCase = true) && (
                old.autoApproveBrowserJs != next.autoApproveBrowserJs ||
                    old.allowedTools.any { it.equals("browser_agent_eval_js",true) } != next.allowedTools.any { it.equals("browser_agent_eval_js",true) } ||
                    old.blockedTools.any { it.equals("browser_agent_eval_js",true) } != next.blockedTools.any { it.equals("browser_agent_eval_js",true) }))
    }
}
