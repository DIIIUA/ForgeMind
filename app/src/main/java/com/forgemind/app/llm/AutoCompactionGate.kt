package com.forgemind.app.llm

/** Retain structured failure information after the HTTP client's own bounded retries. */
class AuxiliaryCompletionException(message: String, val httpCode: Int?, val retryable: Boolean) : IllegalStateException(message)

/** No nested HTTP retry storm: a future agent step can retry after a cooldown, at most three cycles. */
class AutoCompactionGate {
    private var identity = ""
    private var failures = 0
    private var nextAt = 0L
    private var permanent = false
    private fun select(key: String) {
        if (key != identity) { identity = key; failures = 0; nextAt = 0; permanent = false }
    }
    fun canAttempt(key: String, nowMs: Long): Boolean {
        select(key)
        return !permanent && failures < 3 && nowMs >= nextAt
    }
    fun success(key: String) { select(key); failures = 0; nextAt = 0; permanent = false }
    fun failed(key: String, nowMs: Long, failure: Throwable) {
        select(key); failures++
        permanent = !transient(failure)
        nextAt = nowMs + 30_000L * failures
    }
    companion object {
        fun transient(failure: Throwable): Boolean = generateSequence(failure) { it.cause }.take(8).any {
            it is AuxiliaryCompletionException && (it.retryable || it.httpCode in setOf(408, 429, 500, 502, 503, 504, 520, 524, 529)) ||
                it is java.io.IOException
        }
    }
}
