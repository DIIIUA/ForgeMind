package com.forgemind.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ChatFolderEntity::class,
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        McpServerEntity::class,
        SshProfileEntity::class,
        FileSnapshotEntity::class,
        CompactionCheckpointEntity::class,
        MemoryNoteEntity::class,
        MemoryProposalEntity::class,
        AssistantProfileEntity::class,
        LargeTextFieldEntity::class,
        LargeTextChunkEntity::class,
        ApiRequestLogEntity::class,
        UsageAttemptEntity::class,
        MessageReadMetadataEntity::class,
        com.forgemind.app.data.knowledge.KnowledgeDocumentEntity::class,
        com.forgemind.app.data.knowledge.KnowledgeChunkEntity::class,
        com.forgemind.app.data.knowledge.KnowledgeFtsEntity::class
    ],
    version = 18,
    exportSchema = true
)
abstract class ForgeMindDatabase : RoomDatabase() {
    protected abstract fun rawFolderDao(): ChatFolderDao
    protected abstract fun rawSessionDao(): ChatSessionDao
    protected abstract fun rawMessageDao(): ChatMessageDao
    protected abstract fun rawMcpServerDao(): McpServerDao
    abstract fun knowledgeDao(): com.forgemind.app.data.knowledge.KnowledgeDao
    abstract fun apiRequestLogDao(): ApiRequestLogDao
    abstract fun usageLedgerDao(): UsageLedgerDao
    abstract fun chatSwitcherDao(): ChatSwitcherDao
    protected abstract fun rawSshProfileDao(): SshProfileDao
    protected abstract fun rawSnapshotDao(): FileSnapshotDao

    protected abstract fun rawMemoryDao(): MemoryDao
    protected abstract fun rawAssistantDao(): AssistantProfileDao
    protected abstract fun rawArchiveExportDao(): ArchiveExportDao

    private var configurationGate=com.forgemind.app.data.config.ConfigurationWriteGate()
    private val safeSsh by lazy{ConfigurationSshDao(rawSshProfileDao(),configurationGate)}
    fun sshProfileDao():SshProfileDao=safeSsh
    private val largeTextStorage by lazy { LargeTextStorage(this) }
    private val safeFolders by lazy { HierarchicalFolderDao(this, rawFolderDao()) }
    private val safeSessions by lazy { LosslessChatSessionDao(this,rawSessionDao(),largeTextStorage) }
    private val safeMessages by lazy { LosslessChatMessageDao(this,rawMessageDao(),largeTextStorage) }
    private val safeMcpServers by lazy { ConfigurationMcpDao(LosslessMcpServerDao(rawMcpServerDao(),largeTextStorage),configurationGate) }
    private val safeSnapshots by lazy { LosslessFileSnapshotDao(rawSnapshotDao(),largeTextStorage) }
    private val safeMemory by lazy { LosslessMemoryDao(rawMemoryDao(),largeTextStorage) }
    private val safeAssistants by lazy { LosslessAssistantProfileDao(rawAssistantDao(),largeTextStorage) }

    fun folderDao(): ChatFolderDao = safeFolders
    fun sessionDao(): ChatSessionDao = safeSessions
    fun messageDao(): ChatMessageDao = safeMessages
    fun mcpServerDao(): McpServerDao = safeMcpServers
    fun snapshotDao(): FileSnapshotDao = safeSnapshots
    fun memoryDao(): MemoryDao = safeMemory
    fun assistantDao(): AssistantProfileDao = safeAssistants
    internal suspend fun rawGetMessage(sessionId: String, messageId: String): ChatMessageEntity? =
        rawMessageDao().getMessage(sessionId, messageId)
    suspend fun archiveCheckpoint(id:String):CompactionCheckpointEntity? = largeTextStorage.read {
        rawArchiveExportDao().checkpoint(id)?.let {largeTextStorage.restore(it)}
    }

    fun repairOversizedRows(): Int =
        LargeTextSqlite.spillOversizedRows(openHelper.writableDatabase)

    /** Non-blocking background DB hygiene invoked after initial UI/chat load. */
    fun runDeferredMaintenance(): Pair<Int, Int> {
        val db = openHelper.writableDatabase
        if (db.isReadOnly) return 0 to 0
        val spilled = LargeTextSqlite.spillOversizedRows(db)
        val repaired = MessageReadMetadataSql.repairMissing(db)
        return spilled to repaired
    }

    companion object {
        const val SCHEMA_VERSION = 18
        val MIGRATION_17_18 = object : androidx.room.migration.Migration(17,18) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN chatMode TEXT NOT NULL DEFAULT 'chat'")
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN sparkConfigJson TEXT NOT NULL DEFAULT '{}'")
            }
        }
        val MIGRATION_16_17 = object : androidx.room.migration.Migration(16,17) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(MessageReadMetadataSql.CREATE)
                db.execSQL(MessageReadMetadataSql.GRAPH_INDEX)
                MessageReadMetadataSql.installTriggers(db)
                MessageReadMetadataSql.repairMissing(db)
            }
        }
        val MIGRATION_15_16 = object : androidx.room.migration.Migration(15,16) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                UsageLedgerSql.schema.forEach { db.execSQL(it) }
            }
        }
        val MIGRATION_14_15 = object : androidx.room.migration.Migration(14, 15) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                com.forgemind.app.data.knowledge.KnowledgeSql.schema.forEach { db.execSQL(it) }
            }
        }
        val MIGRATION_13_14 = object : androidx.room.migration.Migration(13, 14) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN agentTaskJson TEXT NOT NULL DEFAULT '{}'")
            }
        }

        val MIGRATION_12_13 = object : androidx.room.migration.Migration(12, 13) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS api_request_log (id TEXT NOT NULL, groupId TEXT NOT NULL, sessionId TEXT NOT NULL, purpose TEXT NOT NULL, provider TEXT NOT NULL, model TEXT NOT NULL, origin TEXT NOT NULL, startedAt INTEGER NOT NULL, durationMs INTEGER NOT NULL, firstByteMs INTEGER, bytesRead INTEGER NOT NULL, httpCode INTEGER, exchanges INTEGER NOT NULL, outcome TEXT NOT NULL, failure TEXT NOT NULL, PRIMARY KEY(id))")
            }
        }

        val MIGRATION_11_12 = object : androidx.room.migration.Migration(11, 12) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_folders ADD COLUMN parentId TEXT DEFAULT NULL REFERENCES chat_folders(id) ON UPDATE NO ACTION ON DELETE SET NULL")
                db.execSQL("ALTER TABLE chat_folders ADD COLUMN colorHex TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chat_folders_parentId ON chat_folders(parentId)")
            }
        }
        val MIGRATION_10_11 = object : androidx.room.migration.Migration(10, 11) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                LargeTextSqlite.createSchema(db)
                LargeTextSqlite.spillOversizedRows(db)
            }
        }

        val LOSSLESS_STORAGE_CALLBACK = object : RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                LargeTextSqlite.installCleanupTriggers(db)
                MessageReadMetadataSql.installTriggers(db)
            }
            override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                if (!db.isReadOnly) {
                    // Safe WAL runtime pragmas for responsive streaming & drawer loads.
                    runCatching { db.query("PRAGMA synchronous = NORMAL").use {} }
                    runCatching { db.query("PRAGMA temp_store = MEMORY").use {} }
                    runCatching { db.query("PRAGMA cache_size = -8000").use {} }
                    ensureTriggersInstalled(db)
                }
            }
        }

        internal fun ensureTriggersInstalled(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            val existing = HashMap<String, String>()
            db.query("SELECT name, COALESCE(sql, '') FROM sqlite_master WHERE type = 'trigger'").use { c ->
                while (c.moveToNext()) existing[c.getString(0)] = c.getString(1)
            }
            val missingCleanup = LargeTextSqlite.managedFields.keys.any { table ->
                "large_text_delete_$table" !in existing
            }
            if (missingCleanup) {
                LargeTextSqlite.installCleanupTriggers(db)
            }
            val updateSql = existing["message_metadata_update"].orEmpty()
            val needsMetadataTriggers = updateSql.isEmpty() ||
                !updateSql.contains("excludedFromContext") ||
                !updateSql.contains("parentMessageId") ||
                listOf("large_text_fields", "large_text_chunks").any { tbl ->
                    listOf("insert", "update", "delete").any { act ->
                        "message_metadata_${tbl}_$act" !in existing
                    }
                }
            if (needsMetadataTriggers) {
                MessageReadMetadataSql.installTriggers(db)
            }
        }
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ssh_profiles ADD COLUMN enabled INTEGER NOT NULL DEFAULT 1")
            }
        }

        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ssh_profiles ADD COLUMN useCloudflareAccess INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE ssh_profiles ADD COLUMN cfAccessClientId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE ssh_profiles ADD COLUMN cfAccessClientSecret TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE mcp_servers ADD COLUMN instructions TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN branchSelectionsJson TEXT NOT NULL DEFAULT '{}'")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN parentMessageId TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN historyMessageLimit INTEGER NOT NULL DEFAULT -1")
                db.execSQL("CREATE TABLE IF NOT EXISTS compaction_checkpoints (id TEXT NOT NULL, sessionId TEXT NOT NULL, previousSummary TEXT NOT NULL, previousUpToOrder INTEGER NOT NULL, previousTokens INTEGER NOT NULL, appliedSummary TEXT NOT NULL, appliedUpToOrder INTEGER NOT NULL, createdAt INTEGER NOT NULL, restored INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(sessionId) REFERENCES chat_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_compaction_checkpoints_sessionId ON compaction_checkpoints(sessionId)")
            }
        }

        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS memory_notes (id TEXT NOT NULL, scopeType TEXT NOT NULL, scopeKey TEXT NOT NULL, chatId TEXT, folderId TEXT, title TEXT NOT NULL, content TEXT NOT NULL, searchText TEXT NOT NULL, enabled INTEGER NOT NULL, revision INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(chatId) REFERENCES chat_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(folderId) REFERENCES chat_folders(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_notes_chatId ON memory_notes(chatId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_notes_folderId ON memory_notes(folderId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_notes_scopeType_scopeKey ON memory_notes(scopeType, scopeKey)")
                db.execSQL("CREATE TABLE IF NOT EXISTS memory_proposals (id TEXT NOT NULL, sourceSessionId TEXT NOT NULL, action TEXT NOT NULL, scopeType TEXT NOT NULL, scopeKey TEXT NOT NULL, targetNoteId TEXT, expectedRevision INTEGER, previousTitle TEXT NOT NULL, previousContent TEXT NOT NULL, title TEXT NOT NULL, content TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(sourceSessionId) REFERENCES chat_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(targetNoteId) REFERENCES memory_notes(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_proposals_sourceSessionId ON memory_proposals(sourceSessionId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_proposals_targetNoteId ON memory_proposals(targetNoteId)")
            }
        }

        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS assistant_profiles (id TEXT NOT NULL, name TEXT NOT NULL, category TEXT NOT NULL, instructions TEXT NOT NULL, defaultProviderId TEXT NOT NULL, defaultModelId TEXT NOT NULL, historyMessageLimit INTEGER NOT NULL, revision INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN assistantId TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN assistantId TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE assistant_profiles ADD COLUMN generationConfigJson TEXT NOT NULL DEFAULT '{}'")
            }
        }

        val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN excludedFromContext INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun build(context: Context, name: String = "forgemind.db",
            factory: androidx.sqlite.db.SupportSQLiteOpenHelper.Factory? = null): ForgeMindDatabase {
            val builder = Room.databaseBuilder(
                context.applicationContext,
                ForgeMindDatabase::class.java,
                name
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18)
                .addCallback(LOSSLESS_STORAGE_CALLBACK)
            if (factory != null) builder.openHelperFactory(factory)
            if (factory is com.forgemind.app.data.recovery.PreservingSQLiteFactory) {
                builder.setQueryCoroutineContext(com.forgemind.app.data.recovery.preservingRoomQueryContext())
            }
            return builder.build().also{it.configurationGate=com.forgemind.app.data.config.AndroidConfigurationStore.gate(context)}
        }
    }
}
