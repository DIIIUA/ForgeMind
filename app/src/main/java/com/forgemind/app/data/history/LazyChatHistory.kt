package com.forgemind.app.data.history

import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.ChatContentSearch
import com.forgemind.app.data.model.ChatSearchHit
import com.forgemind.app.data.model.ConversationActions
import com.forgemind.app.data.model.ConversationBranching
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface LazyHistorySource {
    suspend fun snapshot(sessionId:String):ChatHistorySnapshot?
    suspend fun hydrate(headers:List<HistoryMessageHeader>):List<ChatMessageEntity>
    fun observe(sessionId:String):Flow<ChatHistorySnapshot?>
}
/** A write/deletion won the gap between the header and body transactions, not a storage failure. */
class StaleHistorySnapshotException : IllegalStateException("History source changed; refresh the current branch")

/** One owner/window cache; switching chats never reuses another chat's bodies or errors. */
class LazyChatHistory(private val source:LazyHistorySource) {
    private val lock=Mutex()
    private var owner=""
    private var cache=emptyMap<String,Pair<HistoryMessageHeader,ChatMessageEntity>>()
    suspend fun load(snapshot:ChatHistorySnapshot,window:HistoryWindow):HistoryPage=lock.withLock {
        val page=ChatHistoryPaging.select(snapshot,window)
        if(owner!=snapshot.session.id) {cache=emptyMap();owner=snapshot.session.id}
        val needed=page.headers.filter {cache[it.graph.id]?.first!=it}
        val restored=source.hydrate(needed).associateBy {it.id}
        val next=page.headers.associate {h ->h.graph.id to (h to (restored[h.graph.id] ?: cache[h.graph.id]?.second ?: error("History body missing")))}
        cache=next
        page.copy(messages=page.viewRows.subList(page.start,page.end).map {next.getValue(it.id).second})
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(window:HistoryWindow):Flow<HistoryPage> = source.observe(window.sessionId).mapLatest { snapshot ->
        // A failed body read must not complete the Room invalidation subscription. The next save
        // can recover this same owner without a manual reload or a switch to a different chat.
        try {
            withContext(Dispatchers.IO) {
                var fresh=snapshot
                var page:HistoryPage?=null
                for(attempt in 0..2) {
                    val current=fresh ?: return@withContext HistoryPage(window.sessionId)
                    try {page=load(current,window);break} catch(stale:StaleHistorySnapshotException) {
                        if(attempt==2) throw stale
                        yield()
                        fresh=source.snapshot(window.sessionId)
                    }
                }
                checkNotNull(page)
            }
        } catch(cancelled:CancellationException) {throw cancelled}
        catch(_:Exception) {HistoryPage(window.sessionId,error=true)}
    }.onStart {emit(HistoryPage(window.sessionId,loading=true))}.catch {error ->
        if(error is CancellationException) throw error
        emit(HistoryPage(window.sessionId,error=true))
    }
    /** Explicit search scans one original at a time, including thinking; opening a chat never calls this. */
    suspend fun search(snapshot:ChatHistorySnapshot,query:String):List<ChatSearchHit> {
        if(query.isBlank()) return emptyList()
        val graph=ConversationBranching.resolve(snapshot.headers.map {it.graph},snapshot.session.branchSelectionsJson)
        val headers=snapshot.headers.associateBy {it.graph.id};val result=mutableListOf<ChatSearchHit>()
        for(row in graph.activeMessages) {
            currentCoroutineContext().ensureActive()
            if(row.role !in setOf("USER","ASSISTANT")) continue
            val original=source.hydrate(listOf(headers.getValue(row.id))).single()
            result+=ChatContentSearch.matchingMessages(listOf(original),query).take(1000-result.size)
            if(result.size>=1000) break
        }
        return result
    }
    /** Whole-chat actions explicitly read the whole selected branch; a page is never passed off as a full copy. */
    suspend fun copy(snapshot:ChatHistorySnapshot):String {
        val graph=ConversationBranching.resolve(snapshot.headers.map {it.graph},snapshot.session.branchSelectionsJson)
        val byId=snapshot.headers.associateBy {it.graph.id}
        return ConversationActions.copyConversation(source.hydrate(graph.activeMessages.filter {it.role in setOf("USER","ASSISTANT")}.map {byId.getValue(it.id)}))
    }
}
