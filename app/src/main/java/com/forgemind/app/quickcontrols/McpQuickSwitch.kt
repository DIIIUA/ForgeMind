package com.forgemind.app.quickcontrols

import com.forgemind.app.data.db.McpServerEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface McpQuickSwitchBackend {
    suspend fun read(id: String): McpServerEntity?
    suspend fun save(server: McpServerEntity)
    fun resetSession(id: String)
}

/** Only enabled changes. No index fallback, connection probe, transport edit or server launch. */
class McpQuickSwitch(private val backend: McpQuickSwitchBackend) {
    private val mutex = Mutex()
    suspend fun set(id: String, enabled: Boolean? = null) = mutex.withLock {
        val server = requireNotNull(backend.read(id)) { "MCP server is unavailable" }
        val next = enabled ?: !server.enabled
        backend.save(server.copy(enabled = next))
        if (!next) backend.resetSession(id)
    }
}
