package com.forgemind.app.data.knowledge

/** Shared with migration verification. FTS content-sync triggers are installed by Room. */
object KnowledgeSql {
    val schema = listOf(
        "CREATE TABLE IF NOT EXISTS knowledge_documents (id TEXT NOT NULL, scopeType TEXT NOT NULL, scopeKey TEXT NOT NULL, chatId TEXT, folderId TEXT, assistantId TEXT, title TEXT NOT NULL, sourceName TEXT NOT NULL, sourceRef TEXT NOT NULL, sourceHash TEXT NOT NULL, textHash TEXT NOT NULL, sourceBytes INTEGER NOT NULL, textChars INTEGER NOT NULL, chunkCount INTEGER NOT NULL, revision INTEGER NOT NULL, enabled INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(chatId) REFERENCES chat_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(folderId) REFERENCES chat_folders(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(assistantId) REFERENCES assistant_profiles(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
        "CREATE INDEX IF NOT EXISTS index_knowledge_documents_chatId ON knowledge_documents(chatId)",
        "CREATE INDEX IF NOT EXISTS index_knowledge_documents_folderId ON knowledge_documents(folderId)",
        "CREATE INDEX IF NOT EXISTS index_knowledge_documents_assistantId ON knowledge_documents(assistantId)",
        "CREATE INDEX IF NOT EXISTS index_knowledge_documents_scopeType_scopeKey ON knowledge_documents(scopeType,scopeKey)",
        "CREATE INDEX IF NOT EXISTS index_knowledge_documents_sourceHash ON knowledge_documents(sourceHash)",
        "CREATE TABLE IF NOT EXISTS knowledge_chunks (rowid INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, documentId TEXT NOT NULL, ordinal INTEGER NOT NULL, startChar INTEGER NOT NULL, endChar INTEGER NOT NULL, startLine INTEGER NOT NULL, endLine INTEGER NOT NULL, title TEXT NOT NULL, text TEXT NOT NULL, FOREIGN KEY(documentId) REFERENCES knowledge_documents(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
        "CREATE UNIQUE INDEX IF NOT EXISTS index_knowledge_chunks_documentId_ordinal ON knowledge_chunks(documentId,ordinal)",
        "CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_fts USING FTS4(title TEXT NOT NULL, text TEXT NOT NULL, content=`knowledge_chunks`, tokenize=unicode61)"
    )
    const val VISIBLE = "((scopeType = 'GLOBAL' AND scopeKey = '') OR (scopeType = 'CHAT' AND scopeKey = :chat) OR (scopeType = 'FOLDER' AND scopeKey = :folder) OR (scopeType = 'ASSISTANT' AND scopeKey = :assistant) OR (scopeType = 'MODEL' AND scopeKey = :model))"
    const val SEARCH = "SELECT c.rowid, matchinfo(knowledge_fts, 'pcxn') FROM knowledge_fts JOIN knowledge_chunks c ON c.rowid = knowledge_fts.docid JOIN knowledge_documents d ON d.id = c.documentId WHERE knowledge_fts MATCH ? AND d.enabled = 1 AND ((d.scopeType = 'GLOBAL' AND d.scopeKey = '') OR (d.scopeType = 'CHAT' AND d.scopeKey = ?) OR (d.scopeType = 'FOLDER' AND d.scopeKey = ?) OR (d.scopeType = 'ASSISTANT' AND d.scopeKey = ?) OR (d.scopeType = 'MODEL' AND d.scopeKey = ?)) AND (? IS NULL OR d.id = ?)"
}
