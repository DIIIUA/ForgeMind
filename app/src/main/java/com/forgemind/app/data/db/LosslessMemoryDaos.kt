package com.forgemind.app.data.db

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest

internal class LosslessMemoryDao(private val raw: MemoryDao,private val text: LargeTextStorage) : MemoryDao by raw {
    override suspend fun byIds(ids: List<String>) = text.read { raw.byIds(ids).map { text.restore(it) } }
    override fun observeByIds(ids: List<String>) = raw.observeByIds(ids).map { byIds(ids) }
    override suspend fun note(id: String) = text.read { raw.note(id)?.let { text.restore(it) } }
    override suspend fun allNotes() = text.read { raw.allNotes().map { text.restore(it) } }
    override suspend fun insert(note: MemoryNoteEntity) = text.write("memory_notes",note.id,note.texts()) { raw.insert(note.withTexts(it)) }
    override suspend fun importNote(note: MemoryNoteEntity) = text.write("memory_notes",note.id,note.texts(),accepted={ it: Long -> it != -1L }) { raw.importNote(note.withTexts(it)) }
    override suspend fun update(note: MemoryNoteEntity) = text.write("memory_notes",note.id,note.texts()) { raw.update(note.withTexts(it)) }
    override suspend fun proposal(id: String) = text.read { raw.proposal(id)?.let { text.restore(it) } }
    override suspend fun allProposals() = text.read { raw.allProposals().map { text.restore(it) } }
    override fun observeProposals(chat: String) = raw.observeProposals(chat).map { allProposals().filter { it.sourceSessionId == chat } }
    override suspend fun insertProposal(proposal: MemoryProposalEntity) = text.write("memory_proposals",proposal.id,proposal.texts(),accepted={ it: Long -> it != -1L }) { raw.insertProposal(proposal.withTexts(it)) }

    private suspend fun visitVisible(chat: String,folder: String?,model: String,query: String,includeDisabled: Boolean,assistant: String?,visit: (MemoryNoteEntity) -> Boolean) {
        var offset=0
        while(true) {
            // Filtering the inline placeholder in SQL would hide hits in long note text.
            val page=raw.visible(chat,folder,model,"",includeDisabled,128,offset,assistant)
            for(row in page) {
                val restored=text.restore(row)
                if(restored.searchText.contains(query) && !visit(restored)) return
            }
            if(page.size < 128) return
            offset += page.size
        }
    }
    override suspend fun visible(chat: String,folder: String?,model: String,query: String,includeDisabled: Boolean,limit: Int,offset: Int,assistant: String?): List<MemoryNoteEntity> = text.read {
        if(limit <= 0) return@read emptyList()
        if(query.isEmpty()) return@read raw.visible(chat,folder,model,"",includeDisabled,limit,offset,assistant).map { text.restore(it) }
        val result=mutableListOf<MemoryNoteEntity>();var skipped=0
        visitVisible(chat,folder,model,query,includeDisabled,assistant) { row ->
            if(skipped++ >= offset) result.add(row)
            result.size < limit
        }
        result
    }
    override fun observeVisible(chat: String,folder: String?,model: String,query: String,includeDisabled: Boolean,limit: Int,offset: Int,assistant: String?) =
        raw.observeVisible(chat,folder,model,"",includeDisabled,1,0,assistant).map { visible(chat,folder,model,query,includeDisabled,limit,offset,assistant) }
    override suspend fun countVisible(chat: String,folder: String?,model: String,query: String,includeDisabled: Boolean,assistant: String?): Int = text.read {
        if(query.isEmpty()) return@read raw.countVisible(chat,folder,model,"",includeDisabled,assistant)
        var count=0
        visitVisible(chat,folder,model,query,includeDisabled,assistant) { count++;true }
        count
    }
}

internal class LosslessAssistantProfileDao(private val raw: AssistantProfileDao,private val text: LargeTextStorage) : AssistantProfileDao by raw {
    override suspend fun all() = text.read { raw.all().map { text.restore(it) } }
    override suspend fun get(id: String) = text.read { raw.get(id)?.let { text.restore(it) } }
    override fun observeAll() = raw.observeAll().map { all() }
    override suspend fun insert(profile: AssistantProfileEntity) = text.write("assistant_profiles",profile.id,profile.texts()) { raw.insert(profile.withTexts(it)) }
    override suspend fun update(profile: AssistantProfileEntity) = text.write("assistant_profiles",profile.id,profile.texts()) { raw.update(profile.withTexts(it)) }
    override suspend fun importProfile(profile: AssistantProfileEntity) = text.write("assistant_profiles",profile.id,profile.texts(),accepted={ it: Long -> it != -1L }) { raw.importProfile(profile.withTexts(it)) }
}

internal class LosslessMcpServerDao(private val raw: McpServerDao,private val text: LargeTextStorage) : McpServerDao by raw {
    override suspend fun getAll() = text.read { raw.getAll().map { text.restore(it) } }
    override suspend fun getEnabled() = text.read { raw.getEnabled().map { text.restore(it) } }
    override suspend fun getById(id: String) = text.read { raw.getById(id)?.let { text.restore(it) } }
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeAll() = raw.observeAll()
        .conflate()
        .mapLatest { rows ->
            if (rows.isEmpty()) return@mapLatest emptyList()
            val externalKeys = text.externalFieldKeysReadOnly("mcp_servers")
            val needsRestore = externalKeys.isNotEmpty() && rows.any { row ->
                (row.id to "cachedToolsJson") in externalKeys ||
                    (row.id to "instructions") in externalKeys ||
                    (row.id to "headersJson") in externalKeys
            }
            if (!needsRestore) rows else getAll()
        }
        .flowOn(Dispatchers.IO)
    override suspend fun upsert(server: McpServerEntity) = text.write("mcp_servers",server.id,server.texts()) { raw.upsert(server.withTexts(it)) }
}
