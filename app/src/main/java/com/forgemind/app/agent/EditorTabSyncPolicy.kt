package com.forgemind.app.agent

import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.ui.OpenEditorTab
import java.util.UUID

/**
 * Deterministic synchronization policy between on-disk files and open code-editor buffers.
 *
 * Rules:
 * - Clean buffers (`!isDirty`) auto-refresh from disk whenever disk content changes.
 * - Dirty buffers (`isDirty`) are NEVER silently overwritten; disk divergence sets `externalChanged = true`
 *   (so `hasConflict = isDirty && externalChanged`) and bumps `diskRevision` while keeping the user's unsaved edits.
 * - Explicit `forceReload = true` adopts the disk version and clears `isDirty` / `externalChanged`.
 */
object EditorTabSyncPolicy {

    enum class SyncOutcome {
        OPENED,
        UPDATED,
        RELOADED,
        CONFLICT,
        DELETED,
        UNCHANGED,
        NOT_OPEN
    }

    data class SyncResult(
        val tabs: List<OpenEditorTab>,
        val outcome: SyncOutcome,
        val tab: OpenEditorTab? = null
    )

    data class CloseResult(
        val tabs: List<OpenEditorTab>,
        val nextActiveTabId: String?,
        val closedTab: OpenEditorTab?
    )

    fun normalizePath(path: String): String {
        val trimmed = path.trim().replace('\\', '/')
        return trimmed.removePrefix("./").trimEnd('/').ifEmpty { trimmed }
    }

    fun matchesTab(
        tab: OpenEditorTab,
        env: WorkspaceEnvType,
        path: String,
        sshServerId: String?
    ): Boolean {
        if (tab.env != env) return false
        val sameServer = tab.sshServerId.orEmpty().trim() == sshServerId.orEmpty().trim()
        if (!sameServer) return false
        return normalizePath(tab.path) == normalizePath(path)
    }

    fun openOrReload(
        tabs: List<OpenEditorTab>,
        env: WorkspaceEnvType,
        path: String,
        content: String,
        diskSha256: String,
        sshServerId: String? = null,
        forceReload: Boolean = false
    ): SyncResult {
        val cleanName = path.substringAfterLast('/').ifBlank { path }
        val existing = tabs.firstOrNull { matchesTab(it, env, path, sshServerId) }
        if (existing == null) {
            val created = OpenEditorTab(
                id = UUID.randomUUID().toString(),
                title = cleanName,
                path = path,
                env = env,
                content = content,
                isDirty = false,
                sshServerId = sshServerId,
                version = 1L,
                sizeBytes = content.toByteArray(Charsets.UTF_8).size.toLong(),
                diskSha256 = diskSha256,
                bufferRevision = 1L,
                diskRevision = 1L,
                externalChanged = false
            )
            return SyncResult(tabs = tabs + created, outcome = SyncOutcome.OPENED, tab = created)
        }
        return syncFromDisk(
            tabs = tabs,
            env = env,
            path = path,
            diskContent = content,
            diskSha256 = diskSha256,
            sshServerId = sshServerId,
            deleted = false,
            forceReload = forceReload
        )
    }

    fun syncFromDisk(
        tabs: List<OpenEditorTab>,
        env: WorkspaceEnvType,
        path: String,
        diskContent: String?,
        diskSha256: String?,
        sshServerId: String? = null,
        deleted: Boolean = false,
        forceReload: Boolean = false
    ): SyncResult {
        val idx = tabs.indexOfFirst { matchesTab(it, env, path, sshServerId) }
        if (idx < 0) return SyncResult(tabs = tabs, outcome = SyncOutcome.NOT_OPEN)
        val existing = tabs[idx]

        if (deleted) {
            if (existing.externalChanged && existing.diskSha256 == null) {
                return SyncResult(tabs = tabs, outcome = SyncOutcome.DELETED, tab = existing)
            }
            val updated = existing.copy(
                diskSha256 = null,
                diskRevision = existing.diskRevision + 1L,
                externalChanged = true
            )
            val next = tabs.toMutableList().apply { this[idx] = updated }
            return SyncResult(tabs = next, outcome = SyncOutcome.DELETED, tab = updated)
        }

        val freshText = diskContent ?: return SyncResult(tabs = tabs, outcome = SyncOutcome.UNCHANGED, tab = existing)
        val freshSha = diskSha256 ?: existing.diskSha256

        if (!existing.isDirty || forceReload) {
            val contentChanged = existing.content != freshText
            val shaChanged = freshSha != null && existing.diskSha256 != freshSha
            val needsClearFlags = existing.isDirty || existing.externalChanged
            if (!contentChanged && !shaChanged && !needsClearFlags) {
                return SyncResult(tabs = tabs, outcome = SyncOutcome.UNCHANGED, tab = existing)
            }
            val updated = existing.copy(
                content = freshText,
                isDirty = false,
                version = existing.version + 1L,
                sizeBytes = freshText.toByteArray(Charsets.UTF_8).size.toLong(),
                diskSha256 = freshSha,
                bufferRevision = existing.bufferRevision + 1L,
                diskRevision = existing.diskRevision + 1L,
                externalChanged = false
            )
            val next = tabs.toMutableList().apply { this[idx] = updated }
            val outcome = if (forceReload && existing.isDirty) SyncOutcome.RELOADED else SyncOutcome.UPDATED
            return SyncResult(tabs = next, outcome = outcome, tab = updated)
        }

        // Dirty buffer: preserve unsaved user edits, surface conflict when disk diverged.
        val diskChanged = freshSha == null || existing.diskSha256 != freshSha
        if (!diskChanged && existing.externalChanged) {
            return SyncResult(tabs = tabs, outcome = SyncOutcome.CONFLICT, tab = existing)
        }
        if (!diskChanged) {
            return SyncResult(tabs = tabs, outcome = SyncOutcome.UNCHANGED, tab = existing)
        }
        val conflicted = existing.copy(
            diskSha256 = freshSha,
            diskRevision = existing.diskRevision + 1L,
            externalChanged = true
        )
        val next = tabs.toMutableList().apply { this[idx] = conflicted }
        return SyncResult(tabs = next, outcome = SyncOutcome.CONFLICT, tab = conflicted)
    }

    fun close(
        tabs: List<OpenEditorTab>,
        activeTabId: String?,
        tabId: String? = null,
        env: WorkspaceEnvType? = null,
        path: String? = null,
        sshServerId: String? = null
    ): CloseResult {
        val target = when {
            !tabId.isNullOrBlank() -> tabs.firstOrNull { it.id == tabId.trim() }
            env != null && !path.isNullOrBlank() -> tabs.firstOrNull { matchesTab(it, env, path, sshServerId) }
            !path.isNullOrBlank() -> {
                val norm = normalizePath(path)
                tabs.firstOrNull { normalizePath(it.path) == norm }
            }
            else -> null
        } ?: return CloseResult(tabs = tabs, nextActiveTabId = activeTabId, closedTab = null)

        val rest = tabs.filterNot { it.id == target.id }
        val nextActive = if (activeTabId == target.id) rest.lastOrNull()?.id else activeTabId
        return CloseResult(tabs = rest, nextActiveTabId = nextActive, closedTab = target)
    }
}
