package com.forgemind.app.voice.realtime

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Mic, typed input and reload share the same startup boundary for a chat. */
class SparkConnectionGate {
    private val locks = ConcurrentHashMap<String, Mutex>()
    suspend fun <T> withSession(sessionId: String, block: suspend () -> T): T =
        locks.computeIfAbsent(sessionId) { Mutex() }.withLock { block() }
}
