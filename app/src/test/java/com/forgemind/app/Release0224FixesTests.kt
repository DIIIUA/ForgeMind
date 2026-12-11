package com.forgemind.app

import android.content.ContextWrapper
import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.FolderRecallHit
import com.forgemind.app.agent.FolderSharedContextPolicy
import com.forgemind.app.agent.ToolCatalog
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.db.LargeTextSqlite
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.ChatArchiveSettings
import com.forgemind.app.data.model.ChatAutoArchivePolicy
import com.forgemind.app.data.model.FolderArchiveMode
import com.forgemind.app.data.model.FolderArchiveOverride
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.WebScraperEngine
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Discriminating regression tests for ForgeMind 0.2.24-alpha:
 * 1. Separate unfiled vs folder auto-archiving rules + per-folder overrides (NEVER, CUSTOM, FOLDER_DATABASE) + protections.
 * 2. Folder Shared Context & Archive Database formatting (active + archived, categorized by title & session_id, bounded).
 * 3. Self-reported capabilities (`capabilities_catalog`, 81 tools / 12 areas, `chat_search_history(scope=folder)`,
 *    `chat_list_sessions` folder database stats, `context_compact(mode=database)`).
 * 4. Read-only trigger check in `ForgeMindDatabase.ensureTriggersInstalled` avoids redundant DDL writes on warm opens.
 */
class Release0224FixesTests {

    private val dayMs = 86_400_000L

    private fun session(
        id: String,
        title: String = id,
        folderId: String? = null,
        daysAgo: Int = 0,
        nowMs: Long = 1_800_000_000_000L,
        pinned: Boolean = false,
        archived: Boolean = false
    ) = ChatSessionEntity(
        id = id,
        title = title,
        folderId = folderId,
        updatedAt = nowMs - daysAgo * dayMs,
        createdAt = nowMs - daysAgo * dayMs,
        isPinned = pinned,
        isArchived = archived
    )

    @Test
    fun `unfiled and folder auto-archive rules operate independently with per-folder overrides and protections`() {
        val now = 1_800_000_000_000L
        val settings = ChatArchiveSettings(
            // Unfiled: archive after 10 days OR keep only 1 active unpinned chat
            unfiledAutoArchiveDays = 10,
            unfiledKeepActiveCount = 1,
            // Folders default: archive after 60 days, unlimited count
            folderDefaultAutoArchiveDays = 60,
            folderDefaultKeepActiveCount = 0,
            folderOverrides = mapOf(
                "f-never" to FolderArchiveOverride(mode = FolderArchiveMode.NEVER),
                "f-custom" to FolderArchiveOverride(mode = FolderArchiveMode.CUSTOM, archiveAfterDays = 7),
                "f-db" to FolderArchiveOverride(mode = FolderArchiveMode.FOLDER_DATABASE, keepActiveCount = 2)
            )
        )

        val sessions = listOf(
            // Unfiled bucket
            session("u-newest", folderId = null, daysAgo = 1, nowMs = now),
            session("u-over-count", folderId = null, daysAgo = 2, nowMs = now),
            session("u-old-pinned", folderId = null, daysAgo = 200, nowMs = now, pinned = true),
            session("u-old-protected", folderId = null, daysAgo = 200, nowMs = now),
            session("u-already-arch", folderId = null, daysAgo = 200, nowMs = now, archived = true),

            // Folder inheriting folders default (60d): 20-day chat MUST NOT be archived by unfiled's 10d rule!
            session("fd-20d", folderId = "f-default", daysAgo = 20, nowMs = now),
            session("fd-90d", folderId = "f-default", daysAgo = 90, nowMs = now),

            // Folder with NEVER override: 200-day chat MUST stay active
            session("fn-200d", folderId = "f-never", daysAgo = 200, nowMs = now),

            // Folder with CUSTOM 7d override
            session("fc-3d", folderId = "f-custom", daysAgo = 3, nowMs = now),
            session("fc-10d", folderId = "f-custom", daysAgo = 10, nowMs = now),

            // Folder with FOLDER_DATABASE keepActiveCount=2: keeps newest 2 unpinned + pinned, archives older 3
            session("db-pin", folderId = "f-db", daysAgo = 100, nowMs = now, pinned = true),
            session("db-1", folderId = "f-db", daysAgo = 1, nowMs = now),
            session("db-2", folderId = "f-db", daysAgo = 2, nowMs = now),
            session("db-3", folderId = "f-db", daysAgo = 3, nowMs = now),
            session("db-4", folderId = "f-db", daysAgo = 4, nowMs = now),
            session("db-5-running", folderId = "f-db", daysAgo = 5, nowMs = now)
        )

        val toArchive = ChatAutoArchivePolicy.selectSessionsToArchive(
            sessions = sessions,
            settings = settings,
            nowMs = now,
            protectedSessionIds = setOf("u-old-protected", "db-5-running")
        ).toSet()

        assertEquals(
            setOf("u-over-count", "fd-90d", "fc-10d", "db-3", "db-4"),
            toArchive
        )
        assertFalse("Unfiled rule must never leak into default folder", "fd-20d" in toArchive)
        assertFalse("NEVER override must protect old folder chats", "fn-200d" in toArchive)
        assertFalse("Pinned chats must never be auto-archived", "u-old-pinned" in toArchive || "db-pin" in toArchive)
        assertFalse("Protected open/running chats must never be auto-archived", "u-old-protected" in toArchive || "db-5-running" in toArchive)
    }

    @Test
    fun `ChatArchiveSettings serializes cleanly and resolves FOLDER_DATABASE default keepActiveCount`() {
        val cfg = ChatArchiveSettings(
            unfiledAutoArchiveDays = 30,
            folderDefaultKeepActiveCount = 12,
            folderOverrides = mapOf(
                "f-db" to FolderArchiveOverride(mode = FolderArchiveMode.FOLDER_DATABASE)
            )
        )
        val encoded = Json.encodeToString(ChatArchiveSettings.serializer(), cfg)
        val decoded = Json.decodeFromString(ChatArchiveSettings.serializer(), encoded)
        assertEquals(cfg, decoded)

        val pol = decoded.effectiveFolderPolicy("f-db")
        assertEquals(ChatArchiveSettings.DEFAULT_DATABASE_KEEP_ACTIVE, pol.keepActiveCount)
        assertTrue(pol.showArchiveInline)
        assertTrue(pol.sharedContextEnabled)

        val cleaned = decoded.withFolderOverride("f-db", null)
        assertTrue(cleaned.folderOverrides.isEmpty())
    }

    @Test
    fun `FolderSharedContextPolicy groups active and archived chats by title and session_id within budget`() {
        val now = 1_800_000_000_000L
        assertEquals(
            "",
            FolderSharedContextPolicy.buildBlock(
                folderName = "Solo",
                folderId = "f-solo",
                includeSubfolders = false,
                siblingSessions = emptyList(),
                hits = emptyList(),
                contextWindow = 32_000
            )
        )

        val siblings = listOf(
            session("s-act", title = "API Server", folderId = "f-proj", daysAgo = 1, nowMs = now, archived = false),
            session("s-arch-1", title = "Architecture Spec", folderId = "f-proj", daysAgo = 40, nowMs = now, archived = true),
            session("s-arch-2", title = "Release Checklist", folderId = "f-proj", daysAgo = 80, nowMs = now, archived = true)
        )
        val hits = listOf(
            FolderRecallHit("s-arch-1", "Architecture Spec", true, "m-101", "ASSISTANT", 0, "Database stays at Room v17.", 3.5),
            FolderRecallHit("s-act", "API Server", false, "m-202", "USER", 12, "Port defaults to 8765 on loopback.", 2.1)
        )
        val block = FolderSharedContextPolicy.buildBlock(
            folderName = "ForgeMind Core",
            folderId = "f-proj",
            includeSubfolders = false,
            siblingSessions = siblings,
            hits = hits,
            contextWindow = 16_384
        )

        assertTrue(block.contains("[FOLDER SHARED CONTEXT & ARCHIVE DATABASE]"))
        assertTrue(block.contains("sibling_active=1, sibling_archived=2"))
        assertTrue(block.contains("[ACTIVE] \"API Server\" | session_id=s-act"))
        assertTrue(block.contains("[ARCHIVED] \"Architecture Spec\" | session_id=s-arch-1"))
        assertTrue(block.contains("### Chat: \"Architecture Spec\" | session_id=s-arch-1 | status=ARCHIVED"))
        assertTrue(block.contains("[msg=m-101, role=ASSISTANT, offset=0]: Database stays at Room v17."))
        assertTrue(block.contains("### Chat: \"API Server\" | session_id=s-act | status=ACTIVE"))
        assertTrue(block.contains("scope=\"folder\""))

        // Budget enforcement with 60 siblings and huge hit text
        val hugeSiblings = (1..60).map { i ->
            session("s-$i", title = "Long Folder Chat Number $i", folderId = "f-big", daysAgo = i, nowMs = now, archived = i > 5)
        }
        val hugeHits = (1..12).map { i ->
            FolderRecallHit("s-$i", "Long Folder Chat Number $i", i > 5, "m-$i", "ASSISTANT", 0, "X".repeat(2000), 10.0 - i)
        }
        val bounded = FolderSharedContextPolicy.buildBlock("Big", "f-big", true, hugeSiblings, hugeHits, contextWindow = 8192)
        val expectedCap = (FolderSharedContextPolicy.recallBudgetTokens(8192) * 3.5).toInt().coerceIn(1400, 6400)
        assertTrue("Expected bounded length <= ${expectedCap + 128}, got ${bounded.length}", bounded.length <= expectedCap + 128)
        assertTrue(bounded.contains("more chats in this folder"))
    }

    @Test
    fun `capabilities_catalog and tool schemas report 81 tools with folder search and database compact contracts`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm-0224-catalog-test").toFile()
        try {
            val fakeCtx = object : ContextWrapper(null) {
                override fun getFilesDir(): File = tempDir
                override fun getApplicationContext() = this
            }
            val bridge = TermuxBridge(fakeCtx)
            val mcpDao = object : McpServerDao {
                private val flow = MutableStateFlow<List<McpServerEntity>>(emptyList())
                override fun observeAll(): Flow<List<McpServerEntity>> = flow
                override suspend fun getAll(): List<McpServerEntity> = emptyList()
                override suspend fun getEnabled(): List<McpServerEntity> = emptyList()
                override suspend fun getById(id: String): McpServerEntity? = null
                override suspend fun upsert(server: McpServerEntity) = Unit
                override suspend fun deleteById(id: String) = Unit
            }
            val snapDao = object : FileSnapshotDao {
                private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
                override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
                override suspend fun getById(id: String): FileSnapshotEntity? = null
                override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
                override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
                override suspend fun markRestored(id: String) = Unit
            }
            val registry = AgentToolRegistry(
                workspaceManager = WorkspaceManager(fakeCtx, bridge, snapDao),
                termuxBridge = bridge,
                mcpManager = McpClientManager(mcpDao, bridge, File(tempDir, "chat_files").apply { mkdirs() }),
                webScraper = WebScraperEngine(fakeCtx)
            )
            val settings = AgentSettings(autoApproveAll = true)
            val specs = registry.buildToolSpecs(settings)
            assertEquals(84, specs.size)
            assertEquals(13, AgentToolRegistry.AREA_TITLES.size)

            val searchSpec = specs.first { it.name == "chat_search_history" }
            val searchProps = searchSpec.parametersSchema["properties"]!!.jsonObject
            assertTrue(searchProps.containsKey("scope"))
            assertTrue(searchProps.containsKey("folder_id"))
            assertTrue(searchProps.containsKey("include_subfolders"))
            assertTrue(searchSpec.description.contains("scope=folder"))

            val searchCatalog = Json.parseToJsonElement(
                ToolCatalog.render(specs, emptyMap(), name = "chat_search_history")
            ).jsonObject
            assertTrue(searchCatalog["result_contract"]!!.jsonPrimitive.content.contains("scope=folder"))
            assertTrue(searchCatalog["result_contract"]!!.jsonPrimitive.content.contains("is_archived"))

            val listCatalog = Json.parseToJsonElement(
                ToolCatalog.render(specs, emptyMap(), name = "chat_list_sessions")
            ).jsonObject
            assertTrue(listCatalog["result_contract"]!!.jsonPrimitive.content.contains("archived_count"))
            assertTrue(listCatalog["result_contract"]!!.jsonPrimitive.content.contains("shared_context_enabled"))

            val compactCatalog = Json.parseToJsonElement(
                ToolCatalog.render(specs, emptyMap(), name = "context_compact")
            ).jsonObject
            assertTrue(compactCatalog["result_contract"]!!.jsonPrimitive.content.contains("mode=database"))

            val chatArea = Json.parseToJsonElement(
                ToolCatalog.render(specs, emptyMap(), area = "chat")
            ).jsonObject
            assertTrue(chatArea["title"]!!.jsonPrimitive.content.contains("папки-базы"))

            // MCP Host guard: scope=folder without folder_id must return MCP_SESSION_CONTEXT_REQUIRED (not crash)
            val mcpFolderNoId = registry.execute(
                toolName = "chat_search_history",
                argsJson = """{"query":"hello","scope":"folder"}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = ForgeMcpHostServer.MCP_HOST_SESSION_ID,
                messageId = "m-mcp",
                agentSettings = settings,
                searchSettings = SearchSettings()
            )
            assertTrue(mcpFolderNoId.isError)
            assertEquals(ForgeMcpHostServer.ERROR_MCP_SESSION_CONTEXT_REQUIRED, mcpFolderNoId.errorCode)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `ensureTriggersInstalled skips DDL when all expected triggers already exist`() {
        fun makeCursor(rows: List<Pair<String, String>>): Cursor {
            var pos = -1
            val loader = Cursor::class.java.classLoader
            return Proxy.newProxyInstance(loader, arrayOf(Cursor::class.java)) { _, method, args ->
                when (method.name) {
                    "moveToNext" -> {
                        pos++
                        pos < rows.size
                    }
                    "getString" -> {
                        val col = (args?.firstOrNull() as? Int) ?: 0
                        if (col == 0) rows[pos].first else rows[pos].second
                    }
                    "close" -> null
                    else -> null
                }
            } as Cursor
        }

        fun makeFakeDb(existingTriggers: Map<String, String>, executed: MutableList<String>): SupportSQLiteDatabase {
            val loader = SupportSQLiteDatabase::class.java.classLoader
            val rows = existingTriggers.entries.map { it.key to it.value }
            return Proxy.newProxyInstance(loader, arrayOf(SupportSQLiteDatabase::class.java)) { _, method, args ->
                when (method.name) {
                    "query" -> makeCursor(rows)
                    "execSQL" -> {
                        executed += args?.firstOrNull()?.toString().orEmpty()
                        null
                    }
                    "isReadOnly" -> false
                    else -> null
                }
            } as SupportSQLiteDatabase
        }

        // Case 1: Fresh DB with 0 triggers -> MUST install cleanup + metadata triggers
        val coldExecuted = mutableListOf<String>()
        ForgeMindDatabase.ensureTriggersInstalled(makeFakeDb(emptyMap(), coldExecuted))
        assertTrue("Fresh DB must install cleanup triggers", coldExecuted.any { it.contains("large_text_delete_") })
        assertTrue("Fresh DB must install message_metadata_update", coldExecuted.any { it.contains("message_metadata_update") })

        // Case 2: Warm DB where all expected triggers already exist -> MUST execute ZERO DDL writes!
        val completeTriggers = buildMap {
            LargeTextSqlite.managedFields.keys.forEach { tbl ->
                put("large_text_delete_$tbl", "CREATE TRIGGER large_text_delete_$tbl AFTER DELETE ON `$tbl` BEGIN END")
            }
            put(
                "message_metadata_update",
                "CREATE TRIGGER message_metadata_update AFTER UPDATE OF content,excludedFromContext,parentMessageId ON chat_messages BEGIN END"
            )
            for (tbl in listOf("large_text_fields", "large_text_chunks")) {
                for (act in listOf("insert", "update", "delete")) {
                    put("message_metadata_${tbl}_$act", "CREATE TRIGGER message_metadata_${tbl}_$act AFTER $act ON $tbl BEGIN END")
                }
            }
        }
        val warmExecuted = mutableListOf<String>()
        ForgeMindDatabase.ensureTriggersInstalled(makeFakeDb(completeTriggers, warmExecuted))
        assertTrue("Warm DB with matching triggers must execute 0 DDL statements, got: $warmExecuted", warmExecuted.isEmpty())
    }
}
