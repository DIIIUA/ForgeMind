package com.forgemind.app.web

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** One packet owns at most 20 independent lanes; order within a lane is never parallelized. */
internal object BrowserParallelWork {
    const val TAB_LIMIT = 20
    const val STEP_LIMIT = 100
    data class OpenPlan(val targets: List<String?>, val additionalTabs: Int)
    data class Lane(val tabId: String, val steps: List<IndexedValue<BrowserBatchStep>>)

    fun openPlan(existing: Set<String>, singleBlankId: String?, urls: List<String>, ids: List<String>?): OpenPlan {
        require(urls.isNotEmpty() && urls.size <= TAB_LIMIT) { "Pass 1..$TAB_LIMIT URLs; no URLs were opened." }
        require(urls.all { it.isNotBlank() }) { "URLs must not be blank; no URLs were opened." }
        require(ids == null || ids.size == urls.size) { "tab_ids must have exactly one ID per URL." }
        val targets = ids?.map { requireId(it) } ?: urls.indices.map { if (it == 0) singleBlankId else null }
        val named = targets.filterNotNull()
        require(named.distinct().size == named.size) { "Each URL needs a distinct tab_id." }
        val additional = targets.count { it == null || it !in existing }
        require(existing.size + additional <= TAB_LIMIT) {
            "Agent Browser allows $TAB_LIMIT tabs total (${existing.size} open, $additional new). Reuse tab_ids or explicitly close unused tabs. Nothing was closed or opened."
        }
        return OpenPlan(targets, additional)
    }

    fun lanes(steps: List<BrowserBatchStep>, defaultTabId: String?): List<Lane> {
        require(steps.isNotEmpty()) { "steps list is empty" }
        val grouped = linkedMapOf<String, MutableList<IndexedValue<BrowserBatchStep>>>()
        for ((index, step) in steps.take(STEP_LIMIT).withIndex()) {
            require(!step.action.trim().equals("switch_tab", true)) { "parallel=true uses explicit tab_id, not switch_tab (step ${index+1})." }
            require(!step.newTab || step.tabId != null) { "A parallel new_tab step needs a named tab_id (step ${index+1}). Use open_parallel for anonymous tabs." }
            val id = requireId(step.tabId ?: defaultTabId.orEmpty())
            grouped.getOrPut(id) { mutableListOf() }.add(IndexedValue(index, step.copy(tabId=id, newTab=false)))
        }
        require(grouped.size <= TAB_LIMIT) { "At most $TAB_LIMIT tab lanes per packet." }
        return grouped.map { Lane(it.key, it.value) }
    }

    fun requireId(raw: String): String {
        val id = raw.trim()
        require(id.isNotEmpty() && id.length <= 24 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }) {
            "Invalid tab_id: use 1..24 ASCII letters, digits, '_' or '-'."
        }
        return id
    }

    /** Fit an overview of EVERY tab ahead of verbose bodies and the model's result truncation. */
    fun overview(items: List<Pair<String,String>>): String {
        if (items.isEmpty()) return "No tabs."
        val perTab = (10_000 / items.size).coerceAtMost(1000)
        return items.joinToString("\n") { (id, summary) -> "[$id]: ${summary.replace('\n',' ').take(perTab)}" }
    }

    fun screenshotName(tabId: String, requested: String?): String {
        val basename = requested?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() }
            ?: "screenshot.png"
        return "${tabId}_${java.util.UUID.randomUUID()}_$basename"
    }

    suspend fun <T,R> map(items: List<T>, block: suspend (T)->R): List<R> = coroutineScope {
        require(items.size <= TAB_LIMIT) { "At most $TAB_LIMIT parallel tabs." }
        val gate = Semaphore(TAB_LIMIT)
        items.map { item -> async { gate.withPermit { block(item) } } }.awaitAll()
    }

    suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    fun <T> propagateCancellation(result: Result<T>): Result<T> {
        (result.exceptionOrNull() as? CancellationException)?.let { throw it }
        return result
    }
}
