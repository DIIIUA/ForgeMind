package com.forgemind.app.data.history

/** A view of canonical tool messages. No new event log, plan inference, or replay of commands. */
data class ActionJournalRow(val sessionId:String,val messageId:String,val orderIndex:Int,
    val createdAt:Long,val tool:String,val isError:Boolean)
data class ActionJournalPage(val sessionId:String,val rows:List<ActionJournalRow>,val nextBeforeId:String?)
data class ActionJournalResult(val row:ActionJournalRow,val text:String)
data class ActionJournalSnapshot(val id:String,val createdAt:Long,val envType:String,val filePath:String,val fileExistedBefore:Boolean,val restored:Boolean)
data class ActionAuditEntry(val time:Long,val order:Int,val id:String,val text:String,val messageId:String?)
data class ActionAuditView(val rows:List<ActionAuditEntry>,val hasMoreTools:Boolean,val nextBeforeId:String?)

object ActionAuditPaging {
    fun merge(page:ActionJournalPage?,events:List<ActionAuditEntry>,limit:Int):ActionAuditView {
        val sourceIds=page?.rows.orEmpty().map {it.messageId}.toSet()
        check(events.all {it.messageId==null || it.messageId in sourceIds}) {"An audit entry is outside this journal page"}
        val shown=events.sortedWith(compareBy<ActionAuditEntry> {it.time}.thenBy {it.order}.thenBy {it.id})
            .takeLast(limit.coerceIn(1,100))
        val toolIds=shown.mapNotNull {it.messageId}
        val more=page!=null && (page.nextBeforeId!=null || toolIds.size<page.rows.size)
        // If snapshots filled the entire page, continue from the first tool page without snapshots.
        return ActionAuditView(shown,more,toolIds.firstOrNull().takeIf {more})
    }
}

interface ActionJournalStore {
    suspend fun page(sessionId:String,beforeId:String?,limit:Int,onlyErrors:Boolean,category:String):ActionJournalPage
    suspend fun result(sessionId:String,messageId:String):ActionJournalResult
    suspend fun preview(sessionId:String,messageId:String):String
}

class SessionActionJournal(private val store:ActionJournalStore) {
    suspend fun page(sessionId:String,beforeId:String?=null,limit:Int=30,onlyErrors:Boolean=false,category:String="all"):ActionJournalPage {
        require(sessionId.isNotBlank()) { "A chat ID is required; no other chat was selected." }
        require(beforeId == null || beforeId.isNotBlank()) { "before_message_id must not be blank" }
        require(category in ActionJournalSql.categories) { "Unknown journal category" }
        return store.page(sessionId,beforeId,limit.coerceIn(1,100),onlyErrors,category).also { page ->
            check(page.sessionId == sessionId && page.rows.all { it.sessionId == sessionId }) { "Journal owner changed" }
            check(page.rows.map { it.messageId }.distinct().size==page.rows.size) { "Duplicate journal entry" }
        }
    }
    suspend fun result(sessionId:String,messageId:String):ActionJournalResult = store.result(sessionId,messageId).also {
        check(it.row.sessionId==sessionId && it.row.messageId==messageId) { "Journal result belongs to another chat or message" }
    }
    suspend fun preview(sessionId:String,messageId:String):String = store.preview(sessionId,messageId)
}

/** Fixed SQL fragments; values and cursor components are always bound, never interpolated. */
object ActionJournalSql {
    val categories=setOf("all","files","commands","browser","codemode","local_ai","other","approval")
    const val CATEGORY="""CASE WHEN toolName GLOB 'codemode_*' THEN 'codemode'
        WHEN toolName GLOB 'local_*' THEN 'local_ai'
        WHEN toolName GLOB 'file_*' OR toolName GLOB 'archive_*' OR toolName GLOB 'snapshot_*'
          OR toolName IN ('transfer_file','create_folder','send_file_to_chat','list_files','search_files','search_codebase') THEN 'files'
        WHEN toolName GLOB 'run_command*' OR toolName GLOB 'terminal_*'
          OR toolName IN ('kill_command','check_command_status','wait_command_tasks','list_command_tasks') THEN 'commands'
        WHEN toolName GLOB 'browser_*' OR toolName GLOB 'web_*' OR toolName GLOB 'screen_*' THEN 'browser'
        ELSE 'other' END"""
    const val COLUMNS="id,orderIndex,createdAt,toolName,isError"
    const val CURSOR="SELECT $COLUMNS FROM chat_messages WHERE sessionId=? AND id=? AND role='TOOL'"
    const val SNAPSHOTS="SELECT id,createdAt,envType,filePath,fileExistedBefore,restored FROM file_snapshots WHERE sessionId=? ORDER BY createdAt DESC,id DESC LIMIT ?"
    const val PAGE="""SELECT $COLUMNS FROM chat_messages WHERE sessionId=? AND role='TOOL'
        AND (?=0 OR isError=1) AND (?='all' OR ($CATEGORY)=?)
        AND (?=0 OR createdAt<? OR (createdAt=? AND (orderIndex<? OR (orderIndex=? AND id<?))))
        ORDER BY createdAt DESC,orderIndex DESC,id DESC LIMIT ?"""
}
