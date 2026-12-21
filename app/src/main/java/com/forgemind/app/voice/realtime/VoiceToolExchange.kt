package com.forgemind.app.voice.realtime

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Catch inside async, before an exception can cancel the surrounding Live conversation. */
internal suspend fun isolatedVoiceTool(action: suspend () -> JsonObject): JsonObject = try {
    action()
} catch (cancelled: CancellationException) { throw cancelled }
catch (_: Exception) { buildJsonObject { put("status", "failed"); put("error_code", "voice_tool_failed") } }

/** Used under the socket response lock. Replayed/cancelled IDs cannot produce a second result. */
class VoiceToolExchange {
    private val seen = HashSet<String>()
    private val pending = HashSet<String>()
    val hasPending: Boolean get() = pending.isNotEmpty()
    fun register(id: String): Boolean {
        if (id.isBlank() || !seen.add(id)) return false
        pending.add(id)
        return true
    }
    fun complete(id: String) = pending.remove(id)
    fun cancel(ids: List<String>) { ids.forEach { seen.add(it); pending.remove(it) } }
}
