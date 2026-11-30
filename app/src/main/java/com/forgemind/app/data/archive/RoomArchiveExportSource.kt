package com.forgemind.app.data.archive

import androidx.room.withTransaction
import com.forgemind.app.agent.team.AgentTeamPolicy
import com.forgemind.app.agent.team.GroupConversationPolicy
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Capture only: ZIP compression and Markdown hydration run after this transaction has returned. */
class RoomArchiveExportSource(private val db:ForgeMindDatabase,requested:Set<String>? = null,
    private val completeState:Boolean=false,private val schedules:()->List<ScheduledPrompt> = {emptyList()}):ArchiveExportSource {
    private val requested=requested?.toSet()
    init {require(!completeState || requested==null){"Canonical state capture cannot be a selected export"}}
    private val tables=setOf("chat_sessions","chat_messages","chat_folders","assistant_profiles","memory_notes",
        "memory_proposals","compaction_checkpoints","file_snapshots","knowledge_documents","usage_attempts")

    /** Keyset pages contain IDs/ownership only; never a cursor window of all full text fields. */
    private suspend fun each(table:String,extra:String="",visit:suspend (List<String?>)->Unit) {
        require(table in tables)
        var after:String?=null
        val coroutine=currentCoroutineContext()
        while(true) {
            coroutine.ensureActive()
            val rows=db.openHelper.writableDatabase.query("SELECT id$extra FROM `$table`"+
                (if(after==null)"" else " WHERE id > ?")+" ORDER BY id LIMIT 64",
                if(after==null)emptyArray() else arrayOf(after)).use { cursor ->
                buildList {while(cursor.moveToNext())add(List(cursor.columnCount){if(cursor.isNull(it))null else cursor.getString(it)})}
            }
            for(row in rows) {coroutine.ensureActive();visit(row)}
            if(rows.size<64)return
            after=requireNotNull(rows.last()[0])
        }
    }
    override suspend fun capture(sink:ArchiveRecordVisitor) = db.withTransaction {
        val available=mutableSetOf<String>();each("chat_sessions"){available+=requireNotNull(it[0])}
        val selected=if(requested==null)available else {
            val edges=mutableMapOf<String,MutableSet<String>>()
            each("chat_messages",",sessionId,role,toolName") { key ->
                if(key[2]=="SYSTEM" && key[3]==AgentTeamPolicy.RECORD_TOOL) {
                    val row=requireNotNull(db.messageDao().getMessage(requireNotNull(key[1]),requireNotNull(key[0])))
                    ArchiveSelection.record(row)?.let { link ->
                        val valid=link.parentSessionId in available && link.childSessionId in available &&
                            db.openHelper.writableDatabase.query("SELECT sessionId,role FROM chat_messages WHERE id = ?",arrayOf(link.parentMessageId)).use {
                                it.moveToFirst() && it.getString(0)==link.parentSessionId && it.getString(1)=="ASSISTANT"
                            }
                        if(valid)edges.getOrPut(link.parentSessionId){mutableSetOf()}.add(link.childSessionId)
                    }
                }
            }
            ArchiveSelection.descendantsFromEdges(requested,available,edges)
        }
        val folders=mutableSetOf<String>();val assistants=mutableSetOf<String>();val memory=mutableSetOf<String>()
        for(id in selected.sorted()) {
            val session=requireNotNull(db.sessionDao().getById(id));sink.session(session)
            session.folderId?.let(folders::add);session.assistantId?.let(assistants::add)
        }
        if(requested!=null) {
            val parents=mutableMapOf<String,String?>();each("chat_folders",",parentId"){parents[requireNotNull(it[0])]=it[1]}
            for(seed in folders.toList()) {var parent=parents[seed];val seen=mutableSetOf(seed)
                while(parent!=null && seen.add(parent)) {folders+=parent;parent=parents[parent]}}
        }
        each("chat_folders"){key->val id=requireNotNull(key[0]);if(requested==null || id in folders)sink.folder(requireNotNull(db.folderDao().getById(id)))}
        each("chat_messages",",sessionId") { key ->
            if(key[1] in selected) {
                val row=requireNotNull(db.messageDao().getMessage(requireNotNull(key[1]),requireNotNull(key[0])))
                row.assistantId?.let(assistants::add)
                if(row.toolName==GroupConversationPolicy.TOOL)runCatching{GroupConversationPolicy.decode(row)}.getOrNull()?.participants
                    ?.mapNotNull{it.profileId}?.let(assistants::addAll)
                sink.message(row)
            }
        }
        each("assistant_profiles"){key->val id=requireNotNull(key[0]);if(requested==null || id in assistants)sink.assistant(requireNotNull(db.assistantDao().get(id)))}
        each("memory_notes",",scopeType,scopeKey") { key ->
            if(requested==null || key[1]=="CHAT" && key[2] in selected) {
                val note=requireNotNull(db.memoryDao().note(requireNotNull(key[0])));sink.note(note);memory+=note.id
            }
        }
        each("memory_proposals",",sourceSessionId,scopeType,scopeKey,targetNoteId") { key ->
            if(completeState || key[1] in selected && (requested==null || key[2]=="CHAT" && key[3] in selected) && (key[4]==null || key[4] in memory))
                sink.proposal(requireNotNull(db.memoryDao().proposal(requireNotNull(key[0]))))
        }
        each("compaction_checkpoints",",sessionId"){key->if(completeState || key[1] in selected)sink.checkpoint(requireNotNull(db.archiveCheckpoint(requireNotNull(key[0]))))}
        each("file_snapshots",",sessionId"){key->if(key[1] in selected)sink.snapshot(requireNotNull(db.snapshotDao().getById(requireNotNull(key[0]))))}
        each("knowledge_documents") {key->
            val doc=requireNotNull(db.knowledgeDao().document(requireNotNull(key[0])))
            if(KnowledgePolicy.includedInExport(doc,if(requested==null)null else selected))
                sink.knowledge(KnowledgeArchiveDocument(doc,db.knowledgeDao().chunks(doc.id).map{it.copy(rowid=0)}))
        }
        each("usage_attempts",",sessionId"){key->if(requested==null || key[1] in selected)sink.usage(requireNotNull(db.usageLedgerDao().get(requireNotNull(key[0]))).record())}
        (if(completeState)schedules().sortedBy{it.id} else schedules().filter{it.sessionId in selected}).forEach(sink::schedule)
    }
}
