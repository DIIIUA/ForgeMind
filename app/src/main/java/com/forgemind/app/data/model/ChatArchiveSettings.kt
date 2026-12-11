package com.forgemind.app.data.model

import com.forgemind.app.data.db.ChatSessionEntity
import kotlinx.serialization.Serializable

/** Per-folder auto-archiving mode. */
@Serializable
enum class FolderArchiveMode {
    /** Inherit the global "Folders (default)" archiving rule. */
    INHERIT_FOLDERS_DEFAULT,
    /** Never auto-archive chats inside this folder. */
    NEVER,
    /** Use custom age / active-count limits for this folder. */
    CUSTOM,
    /** Semi-archive / folder database mode: keep only recent active chats and archive the rest inside the folder while keeping shared context active. */
    FOLDER_DATABASE
}

/** Per-folder customization stored inside [ChatArchiveSettings.folderOverrides]. */
@Serializable
data class FolderArchiveOverride(
    val mode: FolderArchiveMode = FolderArchiveMode.INHERIT_FOLDERS_DEFAULT,
    /** Days of inactivity before auto-archiving (0 = disabled). Used for CUSTOM and optional for FOLDER_DATABASE. */
    val archiveAfterDays: Int = 0,
    /** Max non-pinned active chats to keep before archiving older ones (0 = unlimited). Defaults to 5 in FOLDER_DATABASE mode when <= 0. */
    val keepActiveCount: Int = 0,
    /** Null inherits [ChatArchiveSettings.folderShowArchiveInlineDefault]. */
    val showArchiveInline: Boolean? = null,
    /** Null inherits [ChatArchiveSettings.folderSharedContextDefault]. */
    val sharedContextEnabled: Boolean? = null,
    /** Null inherits [ChatArchiveSettings.folderIncludeSubfoldersDefault]. */
    val includeSubfolders: Boolean? = null
) {
    fun normalized(): FolderArchiveOverride = copy(
        archiveAfterDays = archiveAfterDays.coerceIn(0, 3650),
        keepActiveCount = keepActiveCount.coerceIn(0, 500)
    )
}

/** Effective resolved policy for a specific folder. */
data class EffectiveFolderArchivePolicy(
    val folderId: String,
    val mode: FolderArchiveMode,
    val archiveAfterDays: Int,
    val keepActiveCount: Int,
    val showArchiveInline: Boolean,
    val sharedContextEnabled: Boolean,
    val includeSubfolders: Boolean
)

/**
 * Separate archiving & shared-context settings:
 * - Unfiled chats (`folderId == null`) have their own independent rules.
 * - Folders (`folderId != null`) have their own default rules AND optional per-folder overrides.
 */
@Serializable
data class ChatArchiveSettings(
    // ---- Unfiled chats (outside folders) ----
    val unfiledAutoArchiveDays: Int = 0,
    val unfiledKeepActiveCount: Int = 0,

    // ---- Folders (default for all folders unless overridden) ----
    val folderDefaultAutoArchiveDays: Int = 0,
    val folderDefaultKeepActiveCount: Int = 0,
    val folderShowArchiveInlineDefault: Boolean = true,
    val folderSharedContextDefault: Boolean = true,
    val folderIncludeSubfoldersDefault: Boolean = false,

    // ---- Per-folder overrides keyed by folderId ----
    val folderOverrides: Map<String, FolderArchiveOverride> = emptyMap()
) {
    fun normalized(): ChatArchiveSettings = copy(
        unfiledAutoArchiveDays = unfiledAutoArchiveDays.coerceIn(0, 3650),
        unfiledKeepActiveCount = unfiledKeepActiveCount.coerceIn(0, 500),
        folderDefaultAutoArchiveDays = folderDefaultAutoArchiveDays.coerceIn(0, 3650),
        folderDefaultKeepActiveCount = folderDefaultKeepActiveCount.coerceIn(0, 500),
        folderOverrides = folderOverrides
            .filterKeys { it.isNotBlank() }
            .mapValues { (_, ov) -> ov.normalized() }
    )

    fun effectiveFolderPolicy(folderId: String): EffectiveFolderArchivePolicy {
        val ov = folderOverrides[folderId]?.normalized()
        val mode = ov?.mode ?: FolderArchiveMode.INHERIT_FOLDERS_DEFAULT
        val archiveDays = when (mode) {
            FolderArchiveMode.INHERIT_FOLDERS_DEFAULT -> folderDefaultAutoArchiveDays
            FolderArchiveMode.NEVER -> 0
            FolderArchiveMode.CUSTOM -> ov?.archiveAfterDays ?: 0
            FolderArchiveMode.FOLDER_DATABASE -> ov?.archiveAfterDays ?: 0
        }.coerceIn(0, 3650)
        val keepActive = when (mode) {
            FolderArchiveMode.INHERIT_FOLDERS_DEFAULT -> folderDefaultKeepActiveCount
            FolderArchiveMode.NEVER -> 0
            FolderArchiveMode.CUSTOM -> ov?.keepActiveCount ?: 0
            FolderArchiveMode.FOLDER_DATABASE -> (ov?.keepActiveCount ?: 0).let { if (it > 0) it else DEFAULT_DATABASE_KEEP_ACTIVE }
        }.coerceIn(0, 500)
        val showInline = ov?.showArchiveInline ?: when (mode) {
            FolderArchiveMode.FOLDER_DATABASE -> true
            else -> folderShowArchiveInlineDefault
        }
        val sharedContext = ov?.sharedContextEnabled ?: when (mode) {
            FolderArchiveMode.FOLDER_DATABASE -> true
            else -> folderSharedContextDefault
        }
        val includeSubfolders = ov?.includeSubfolders ?: folderIncludeSubfoldersDefault
        return EffectiveFolderArchivePolicy(
            folderId = folderId,
            mode = mode,
            archiveAfterDays = archiveDays,
            keepActiveCount = keepActive,
            showArchiveInline = showInline,
            sharedContextEnabled = sharedContext,
            includeSubfolders = includeSubfolders
        )
    }

    fun withFolderOverride(folderId: String, override: FolderArchiveOverride?): ChatArchiveSettings {
        val cleanId = folderId.trim()
        if (cleanId.isEmpty()) return this
        val next = folderOverrides.toMutableMap()
        if (override == null || isPureDefaultOverride(override)) {
            next.remove(cleanId)
        } else {
            next[cleanId] = override.normalized()
        }
        return copy(folderOverrides = next).normalized()
    }

    private fun isPureDefaultOverride(ov: FolderArchiveOverride): Boolean =
        ov.mode == FolderArchiveMode.INHERIT_FOLDERS_DEFAULT &&
            ov.archiveAfterDays == 0 &&
            ov.keepActiveCount == 0 &&
            ov.showArchiveInline == null &&
            ov.sharedContextEnabled == null &&
            ov.includeSubfolders == null

    companion object {
        const val DEFAULT_DATABASE_KEEP_ACTIVE = 5
    }
}

/**
 * Pure policy deciding which active sessions should be auto-archived.
 * Preserves folder membership (`folderId` is never cleared) and strictly protects:
 * - pinned sessions (`isPinned == true`)
 * - explicitly protected session IDs (currently open chat, running agent chat, scheduled chats).
 */
object ChatAutoArchivePolicy {
    private const val DAY_MS = 86_400_000L

    fun selectSessionsToArchive(
        sessions: List<ChatSessionEntity>,
        settings: ChatArchiveSettings,
        nowMs: Long,
        protectedSessionIds: Set<String> = emptySet()
    ): List<String> {
        val normalized = settings.normalized()
        val active = sessions.filterNot { it.isArchived }
        if (active.isEmpty()) return emptyList()

        val toArchive = LinkedHashSet<String>()

        // 1. Unfiled chats (folderId == null) — strictly governed by unfiled rules only
        val unfiled = active.filter { it.folderId.isNullOrBlank() }
        collectBucketCandidates(
            bucket = unfiled,
            archiveAfterDays = normalized.unfiledAutoArchiveDays,
            keepActiveCount = normalized.unfiledKeepActiveCount,
            nowMs = nowMs,
            protectedSessionIds = protectedSessionIds,
            out = toArchive
        )

        // 2. Folder chats (folderId != null) — strictly governed by folder default or per-folder override
        val byFolder = active
            .filter { !it.folderId.isNullOrBlank() }
            .groupBy { it.folderId!! }
        for ((folderId, folderSessions) in byFolder) {
            val policy = normalized.effectiveFolderPolicy(folderId)
            if (policy.mode == FolderArchiveMode.NEVER) continue
            collectBucketCandidates(
                bucket = folderSessions,
                archiveAfterDays = policy.archiveAfterDays,
                keepActiveCount = policy.keepActiveCount,
                nowMs = nowMs,
                protectedSessionIds = protectedSessionIds,
                out = toArchive
            )
        }

        return toArchive.toList()
    }

    private fun collectBucketCandidates(
        bucket: List<ChatSessionEntity>,
        archiveAfterDays: Int,
        keepActiveCount: Int,
        nowMs: Long,
        protectedSessionIds: Set<String>,
        out: MutableSet<String>
    ) {
        if (bucket.isEmpty()) return
        if (archiveAfterDays <= 0 && keepActiveCount <= 0) return

        // Sort newest-updated first; only non-pinned sessions participate in auto-archiving & count slots.
        val unpinnedSorted = bucket
            .filterNot { it.isPinned }
            .sortedByDescending { it.updatedAt }

        val ageCutoff = if (archiveAfterDays > 0) nowMs - archiveAfterDays.toLong() * DAY_MS else Long.MIN_VALUE

        unpinnedSorted.forEachIndexed { index, session ->
            if (session.id in protectedSessionIds) return@forEachIndexed
            val exceedsAge = archiveAfterDays > 0 && session.updatedAt < ageCutoff
            val exceedsCount = keepActiveCount > 0 && index >= keepActiveCount
            if (exceedsAge || exceedsCount) {
                out += session.id
            }
        }
    }
}
