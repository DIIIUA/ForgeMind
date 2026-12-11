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

/**
 * Per-session isolated LRU body & latest-page cache with two-stage tail-first hydration.
 *
 * - Warm chat switch: immediately serves the last cached page for [window.sessionId] on frame 0
 *   while quietly revalidating against Room in the background (0 body re-reads when unchanged).
 * - Cold long chat switch: hydrates and emits the latest [tailFirstLimit] messages immediately so
 *   recent context renders at once, then lazily backfills the rest of the 60-message window
 *   (reusing the already-hydrated tail) and cancels cleanly if the user switches away.
 * - Strict isolation: caches are keyed by sessionId; switching chats never reuses another chat's
 *   bodies or errors even when message IDs collide.
 */
class LazyChatHistory(
    private val source: LazyHistorySource,
    private val maxCachedSessions: Int = DEFAULT_MAX_CACHED_SESSIONS,
    private val maxTotalCachedChars: Int = DEFAULT_MAX_TOTAL_CACHED_CHARS,
    private val maxSingleSessionCachedChars: Int = DEFAULT_MAX_SINGLE_SESSION_CACHED_CHARS
) {
    private val lock = Mutex()
    private val cacheGuard = Any()
    private val sessionBodyCaches = object : LinkedHashMap<String, Map<String, Pair<HistoryMessageHeader, ChatMessageEntity>>>(
        maxCachedSessions + 1, 0.75f, true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Map<String, Pair<HistoryMessageHeader, ChatMessageEntity>>>?
        ): Boolean = size > maxCachedSessions.coerceAtLeast(1)
    }
    private val sessionCharSizes = HashMap<String, Int>()
    private val recentLatestPages = object : LinkedHashMap<String, HistoryPage>(
        maxCachedSessions + 1, 0.75f, true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HistoryPage>?): Boolean =
            size > maxCachedSessions.coerceAtLeast(1)
    }

    fun peekCachedLatestPage(sessionId: String): HistoryPage? = synchronized(cacheGuard) {
        recentLatestPages[sessionId]
    }

    fun evictSession(sessionId: String) {
        synchronized(cacheGuard) {
            sessionBodyCaches.remove(sessionId)
            sessionCharSizes.remove(sessionId)
            recentLatestPages.remove(sessionId)
        }
    }

    fun trimMemory(keepSessionId: String? = null) {
        synchronized(cacheGuard) {
            if (keepSessionId == null) {
                sessionBodyCaches.clear()
                sessionCharSizes.clear()
                recentLatestPages.clear()
            } else {
                val toDrop = (sessionBodyCaches.keys + recentLatestPages.keys).filter { it != keepSessionId }
                for (id in toDrop) {
                    sessionBodyCaches.remove(id)
                    sessionCharSizes.remove(id)
                    recentLatestPages.remove(id)
                }
            }
        }
    }

    fun cachedCharCount(): Int = synchronized(cacheGuard) {
        sessionCharSizes.values.sum()
    }

    private fun messageCharCost(m: ChatMessageEntity): Int =
        m.content.length + m.thinking.length + m.toolCallsJson.length + m.toolCardsJson.length + m.attachmentsJson.length + 128

    private fun evictOldestIfOverBudgetLocked(activeSessionId: String) {
        val totalBudget = maxTotalCachedChars.coerceAtLeast(64_000)
        // Reconcile char sizes with LinkedHashMap automatic eldest eviction
        sessionCharSizes.keys.retainAll(sessionBodyCaches.keys)
        var total = sessionCharSizes.values.sum()
        while (total > totalBudget && sessionBodyCaches.size > 1) {
            val victim = sessionBodyCaches.keys.firstOrNull { it != activeSessionId } ?: break
            sessionBodyCaches.remove(victim)
            total -= (sessionCharSizes.remove(victim) ?: 0)
            recentLatestPages.remove(victim)
        }
    }

    suspend fun load(snapshot: ChatHistorySnapshot, window: HistoryWindow): HistoryPage = lock.withLock {
        val sessionId = snapshot.session.id
        val page = ChatHistoryPaging.select(snapshot, window)
        val existingCache = synchronized(cacheGuard) { sessionBodyCaches[sessionId].orEmpty() }
        val needed = page.headers.filter { existingCache[it.graph.id]?.first != it }
        val restored = if (needed.isEmpty()) emptyMap() else source.hydrate(needed).associateBy { it.id }
        val next = LinkedHashMap<String, Pair<HistoryMessageHeader, ChatMessageEntity>>(page.headers.size)
        for (h in page.headers) {
            val body = restored[h.graph.id] ?: existingCache[h.graph.id]?.second ?: error("History body missing")
            next[h.graph.id] = h to body
        }
        val hydratedPage = page.copy(messages = page.viewRows.subList(page.start, page.end).map { next.getValue(it.id).second })
        synchronized(cacheGuard) {
            // Merge so tail-first followed by full-window backfill retains hydrated rows up to
            // both MAX_WINDOW and the per-session / global RAM character budgets.
            val singleBudget = maxSingleSessionCachedChars.coerceAtLeast(32_000)
            val merged = LinkedHashMap<String, Pair<HistoryMessageHeader, ChatMessageEntity>>(existingCache.size + next.size)
            var sessionChars = 0
            // Prioritize the newly hydrated current-window entries from tail backwards so recent context stays warm.
            val nextEntries = next.entries.toList()
            val keptNext = ArrayList<Map.Entry<String, Pair<HistoryMessageHeader, ChatMessageEntity>>>(nextEntries.size)
            for (i in nextEntries.lastIndex downTo 0) {
                val entry = nextEntries[i]
                val cost = messageCharCost(entry.value.second)
                if (sessionChars + cost <= singleBudget || keptNext.isEmpty()) {
                    keptNext.add(entry)
                    sessionChars += cost
                }
            }
            for (i in keptNext.lastIndex downTo 0) {
                val entry = keptNext[i]
                merged[entry.key] = entry.value
            }
            for ((k, v) in existingCache) {
                if (k in merged) continue
                if (merged.size >= ChatHistoryPaging.MAX_WINDOW) break
                val cost = messageCharCost(v.second)
                if (sessionChars + cost <= singleBudget) {
                    merged[k] = v
                    sessionChars += cost
                }
            }
            sessionBodyCaches[sessionId] = merged
            sessionCharSizes[sessionId] = sessionChars
            val pageChars = hydratedPage.messages.sumOf { messageCharCost(it) }
            if (window.latest && window.anchorId == null && pageChars <= singleBudget) {
                recentLatestPages[sessionId] = hydratedPage
            } else if (window.latest && window.anchorId == null) {
                recentLatestPages.remove(sessionId)
            }
            evictOldestIfOverBudgetLocked(sessionId)
        }
        hydratedPage
    }

    private suspend fun loadWithStaleRetry(
        initial: ChatHistorySnapshot?,
        window: HistoryWindow
    ): Pair<ChatHistorySnapshot?, HistoryPage> {
        var fresh = initial
        for (attempt in 0..2) {
            val current = fresh ?: return null to HistoryPage(window.sessionId)
            try {
                return current to load(current, window)
            } catch (stale: StaleHistorySnapshotException) {
                if (attempt == 2) throw stale
                yield()
                fresh = source.snapshot(window.sessionId)
            }
        }
        error("Unreachable stale retry state")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(
        window: HistoryWindow,
        tailFirstLimit: Int = ChatHistoryPaging.INITIAL_TAIL_STEP
    ): Flow<HistoryPage> = source.observe(window.sessionId).transformLatest { snapshot ->
        // A failed body read must not complete the Room invalidation subscription. The next save
        // can recover this same owner without a manual reload or a switch to a different chat.
        try {
            val shouldStageTailFirst = window.latest &&
                window.anchorId == null &&
                tailFirstLimit in 1 until window.limit &&
                peekCachedLatestPage(window.sessionId) == null
            if (shouldStageTailFirst && snapshot != null) {
                val fullPreview = ChatHistoryPaging.select(snapshot, window)
                if (fullPreview.headers.size > tailFirstLimit) {
                    val tailWindow = window.copy(limit = tailFirstLimit)
                    val (afterTailSnap, tailPage) = withContext(Dispatchers.IO) {
                        loadWithStaleRetry(snapshot, tailWindow)
                    }
                    emit(tailPage.copy(loading = true))
                    val (_, fullPage) = withContext(Dispatchers.IO) {
                        loadWithStaleRetry(afterTailSnap, window)
                    }
                    emit(fullPage)
                    return@transformLatest
                }
            }
            val (_, page) = withContext(Dispatchers.IO) {
                loadWithStaleRetry(snapshot, window)
            }
            emit(page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emit(HistoryPage(window.sessionId, error = true))
        }
    }.onStart {
        val warm = if (window.latest && window.anchorId == null) peekCachedLatestPage(window.sessionId) else null
        emit(warm?.copy(loading = true, error = false) ?: HistoryPage(window.sessionId, loading = true))
    }.catch { error ->
        if (error is CancellationException) throw error
        emit(HistoryPage(window.sessionId, error = true))
    }

    companion object {
        const val DEFAULT_MAX_CACHED_SESSIONS = 6
        const val DEFAULT_MAX_TOTAL_CACHED_CHARS = 4_000_000
        const val DEFAULT_MAX_SINGLE_SESSION_CACHED_CHARS = 1_500_000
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
