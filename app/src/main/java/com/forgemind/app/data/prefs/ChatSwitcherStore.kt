package com.forgemind.app.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Manual membership is independent of agent lifecycle. Only automatic entries expire. */
@Serializable
data class ChatSwitcherState(
    val manualIds: List<String> = emptyList(),
    val automaticActivityAt: Map<String, Long> = emptyMap(),
    val removedAt: Map<String, Long> = emptyMap()
) {
    fun visibleIds(runningIds: Set<String>, now: Long): List<String> =
        (manualIds + automaticActivityAt.filterValues { recent(it, now) }.keys + runningIds)
            .filter(String::isNotBlank).distinct()

    fun normalized(now: Long): ChatSwitcherState {
        val manual = manualIds.map(String::trim).filter(String::isNotEmpty).distinct()
        return copy(
            manualIds = manual,
            automaticActivityAt = automaticActivityAt.filter { (id, at) -> id.isNotBlank() && id !in manual && recent(at, now) },
            removedAt = removedAt.filter { (id, at) -> id.isNotBlank() && id !in manual && recent(at, now) }
        )
    }

    fun addManual(id: String, now: Long): ChatSwitcherState {
        val clean = id.trim()
        if (clean.isEmpty()) return this
        return copy(manualIds = (manualIds + clean).distinct(), automaticActivityAt = automaticActivityAt - clean,
            removedAt = removedAt - clean).normalized(now)
    }

    fun remove(id: String, now: Long): ChatSwitcherState = copy(
        manualIds = manualIds - id, automaticActivityAt = automaticActivityAt - id,
        removedAt = removedAt + (id to now)
    ).normalized(now)

    /** Event time is captured before dispatch so delayed completion/start writes cannot regress it. */
    fun automaticActivity(id: String, eventAt: Long, now: Long): ChatSwitcherState {
        if (id.isBlank() || id in manualIds || !recent(eventAt, now) || (removedAt[id] ?: Long.MIN_VALUE) >= eventAt) return normalized(now)
        return copy(automaticActivityAt = automaticActivityAt + (id to maxOf(automaticActivityAt[id] ?: eventAt, eventAt)))
            .normalized(now)
    }

    fun touchExisting(id: String, now: Long): ChatSwitcherState =
        if (automaticActivityAt[id]?.let { recent(it, now) } == true) automaticActivity(id, now, now) else normalized(now)

    companion object {
        const val IDLE_TIMEOUT_MS = 5 * 60 * 1000L
        private fun recent(at: Long, now: Long) = at >= 0 && at <= now && now - at < IDLE_TIMEOUT_MS
    }
}

/** One atomic runtime snapshot bridges the gap between run completion and durable preference writes. */
data class ChatSwitcherRuntimeState(
    val runningIds: Set<String> = emptySet(),
    val activity: ChatSwitcherState = ChatSwitcherState()
) {
    fun update(running: Set<String>, now: Long): ChatSwitcherRuntimeState {
        val changed = (runningIds - running) + (running - runningIds)
        return ChatSwitcherRuntimeState(running, changed.fold(activity.normalized(now)) { state, id -> state.automaticActivity(id, now, now) })
    }
    fun merge(saved: ChatSwitcherState, now: Long): ChatSwitcherState =
        activity.automaticActivityAt.entries.fold(saved) { state, (id, at) -> state.automaticActivity(id, at, now) }
}

class ChatSwitcherStore(private val dataStore: DataStore<Preferences>, private val clock: () -> Long = System::currentTimeMillis) {
    private val key = stringPreferencesKey("chat_switcher_state_json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun decode(raw: String?) = raw?.let { runCatching { json.decodeFromString<ChatSwitcherState>(it) }.getOrNull() } ?: ChatSwitcherState()
    val state = dataStore.data.map { decode(it[key]) }.distinctUntilChanged()

    private suspend fun update(transform: (ChatSwitcherState, Long) -> ChatSwitcherState) {
        dataStore.edit { prefs ->
            val next = transform(decode(prefs[key]), clock())
            val encoded = json.encodeToString(next)
            if (prefs[key] != encoded) prefs[key] = encoded
        }
    }
    suspend fun setManual(id: String, selected: Boolean) = update { value, now ->
        if (selected) value.addManual(id, now) else value.remove(id, now)
    }
    suspend fun recordAutomaticActivity(id: String, eventAt: Long) = update { value, now -> value.automaticActivity(id, eventAt, now) }
    suspend fun touchExisting(id: String) = update { value, now -> value.touchExisting(id, now) }
    suspend fun remove(ids: Set<String>) = update { value, now -> ids.fold(value) { current, id -> current.remove(id, now) } }
}
