package com.forgemind.app.data.model

import kotlinx.serialization.Serializable

/** Approval rules only. A chat override must never replace model/context/memory settings. */
@Serializable
data class ToolApprovalOverride(
    val all: Boolean = false, val safe: Boolean = false, val read: Boolean = false,
    val write: Boolean = false, val delete: Boolean = false, val terminal: Boolean = false,
    val browser: Boolean = false, val browserJs: Boolean = false, val mcp: Boolean = false,
    val chat: Boolean = false, val allowed: List<String> = emptyList(), val ask: List<String> = emptyList()
) {
    fun applyTo(base: AgentSettings) = base.copy(autoApproveAll=all, autoApproveSafe=safe,
        autoApproveRead=read, autoApproveFileWrite=write, autoApproveFileDelete=delete,
        autoApproveShell=terminal, autoApproveBrowser=browser, autoApproveBrowserJs=browserJs,
        autoApproveMcp=mcp, autoApproveChatManage=chat, allowedTools=allowed, blockedTools=ask)

    companion object {
        fun from(settings: AgentSettings) = with(settings) {
            ToolApprovalOverride(autoApproveAll,autoApproveSafe,autoApproveRead,autoApproveFileWrite,
                autoApproveFileDelete,autoApproveShell,autoApproveBrowser,autoApproveBrowserJs,
                autoApproveMcp,autoApproveChatManage,allowedTools.toList(),blockedTools.toList())
        }
    }
}
