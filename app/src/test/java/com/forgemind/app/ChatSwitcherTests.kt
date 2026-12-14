package com.forgemind.app

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.forgemind.app.data.prefs.ChatSwitcherState
import com.forgemind.app.data.prefs.ChatSwitcherStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import okio.Path.Companion.toPath

class ChatSwitcherTests {
    // Android's default FileStorage cannot replace an existing file on this Windows JVM host.
    // Keep the real Preferences protobuf serializer + DataStore transactions, with NIO atomic moves.
    private fun dataStore(file: File, scope: CoroutineScope): androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
        @Suppress("UNCHECKED_CAST")
        val serializer = Class.forName("androidx.datastore.preferences.core.PreferencesSerializer").getField("INSTANCE").get(null)
            as androidx.datastore.core.okio.OkioSerializer<androidx.datastore.preferences.core.Preferences>
        return PreferenceDataStoreFactory.create(storage = androidx.datastore.core.okio.OkioStorage(
            fileSystem = okio.FileSystem.SYSTEM, serializer = serializer, producePath = { file.absolutePath.toPath() }), scope = scope)
    }

    @get:Rule val temp = TemporaryFolder()
    private val start = 1_000_000L
    private val ttl = ChatSwitcherState.IDLE_TIMEOUT_MS

    @Test fun `automatic chats expire exactly five minutes after activity`() {
        val value = ChatSwitcherState().automaticActivity("auto", start, start)
        assertEquals(listOf("auto"), value.visibleIds(emptySet(), start + ttl - 1))
        assertTrue(value.visibleIds(emptySet(), start + ttl).isEmpty())
    }
    @Test fun `manual chats never expire and stay in selected order`() {
        val value = ChatSwitcherState().addManual("b", start).addManual("a", start).automaticActivity("b", start + 1, start + 1)
        assertEquals(listOf("b", "a"), value.visibleIds(emptySet(), start + 100 * ttl))
        assertTrue(value.automaticActivityAt.isEmpty())
    }
    @Test fun `long replies remain visible and finishing gives a fresh five minutes`() {
        val value = ChatSwitcherState().automaticActivity("slow", start, start)
        val finished = start + 10 * ttl
        assertEquals(listOf("slow"), value.visibleIds(setOf("slow"), finished))
        val after = value.automaticActivity("slow", finished, finished)
        assertEquals(listOf("slow"), after.visibleIds(emptySet(), finished + ttl - 1))
        assertTrue(after.visibleIds(emptySet(), finished + ttl).isEmpty())
    }
    @Test fun `opening an automatic chat extends its idle interval`() {
        val before = ChatSwitcherState().automaticActivity("a", start, start)
        val after = before.touchExisting("a", start + ttl - 1)
        assertEquals(listOf("a"), after.visibleIds(emptySet(), start + ttl + 1))
        assertTrue(after.visibleIds(emptySet(), start + 2 * ttl - 1).isEmpty())
    }
    @Test fun `manual pin converts an automatic chat and explicit removal clears both kinds`() {
        val pinned = ChatSwitcherState().automaticActivity("a", start, start).addManual("a", start + 1)
        assertEquals(listOf("a"), pinned.manualIds)
        assertFalse(pinned.automaticActivityAt.containsKey("a"))
        assertTrue(pinned.remove("a", start + 2).visibleIds(emptySet(), start + 3).isEmpty())
    }
    @Test fun `out of order background lifecycle writes never shorten the completion deadline`() {
        val finished = ChatSwitcherState().automaticActivity("a", start + 5000, start + 5000)
        val lateStart = finished.automaticActivity("a", start, start + 6000)
        assertEquals(start + 5000, lateStart.automaticActivityAt.getValue("a"))
    }
    @Test fun `late completion cannot undo removal but a new run can add the chat again`() {
        val removed = ChatSwitcherState().automaticActivity("a", start, start).remove("a", start + 5)
        assertTrue(removed.automaticActivity("a", start + 4, start + 10).visibleIds(emptySet(), start + 10).isEmpty())
        assertEquals(listOf("a"), removed.automaticActivity("a", start + 20, start + 20).visibleIds(emptySet(), start + 20))
    }
    @Test fun `invalid and future clocks do not make automatic membership permanent`() {
        val value = ChatSwitcherState(manualIds = listOf(" ", "a", "a"), automaticActivityAt = mapOf("bad" to Long.MIN_VALUE, "future" to Long.MAX_VALUE))
        assertEquals(listOf("a"), value.normalized(start).visibleIds(emptySet(), start))
    }
    @Test fun `only chats which already participated are refreshed by navigation`() {
        assertEquals(ChatSwitcherState(), ChatSwitcherState().touchExisting("unrelated", start))
    }
    @Test fun `opening an expired entry does not bring it back without a new run or manual pin`() {
        val value = ChatSwitcherState().automaticActivity("old", start, start)
        assertTrue(value.touchExisting("old", start + ttl).visibleIds(emptySet(), start + ttl).isEmpty())
    }
    @Test fun `serialization preserves manual and automatic lifetimes independently`() {
        val value = ChatSwitcherState().addManual("manual", start).automaticActivity("auto", start, start)
        val restored = Json.decodeFromString<ChatSwitcherState>(Json.encodeToString(value))
        assertEquals(listOf("manual", "auto"), restored.visibleIds(emptySet(), start + 1))
        assertEquals(listOf("manual"), restored.visibleIds(emptySet(), start + ttl))
    }
    @Test fun `real preference restart preserves pins without refreshing automatic timestamps`() = runBlocking {
        val file = File(temp.root, "restart.preferences_pb")
        var now = start
        suspend fun inStore(block: suspend (ChatSwitcherStore) -> Unit) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try { block(ChatSwitcherStore(dataStore(file, scope)) { now }) }
            finally { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
        inStore { it.setManual("manual", true); it.recordAutomaticActivity("auto", now) }
        now += ttl
        inStore { assertEquals(listOf("manual"), it.state.first().visibleIds(emptySet(), now)) }
    }
    @Test fun `concurrent manual and automatic changes preserve every selection and other preferences`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val data = dataStore(File(temp.root, "concurrent.preferences_pb"), scope)
        try {
            val other = stringPreferencesKey("unrelated")
            data.edit { it[other] = "kept" }
            val store = ChatSwitcherStore(data) { start }
            coroutineScope { repeat(50) { i -> launch(Dispatchers.IO) { store.setManual("m$i", true); store.recordAutomaticActivity("a$i", start) } } }
            val state = store.state.first()
            assertEquals(50, state.manualIds.size)
            assertEquals(50, state.automaticActivityAt.size)
            assertEquals("kept", data.data.first()[other])
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin() }
    }
    @Test fun `runtime completion retains a long running chat before the preference write arrives`() {
        val startState = com.forgemind.app.data.prefs.ChatSwitcherRuntimeState().update(setOf("a"), start)
        val finished = startState.update(emptySet(), start + ttl * 2)
        val staleDisk = ChatSwitcherState().automaticActivity("a", start, start)
        assertEquals(listOf("a"), finished.merge(staleDisk, start + ttl * 2).visibleIds(emptySet(), start + ttl * 2))
        assertTrue(finished.merge(staleDisk, start + ttl * 3).visibleIds(emptySet(), start + ttl * 3).isEmpty())
    }
    @Test fun `runtime grace cannot undo a later manual removal`() {
        val finished = com.forgemind.app.data.prefs.ChatSwitcherRuntimeState().update(setOf("a"), start).update(emptySet(), start + 10)
        val removed = ChatSwitcherState().remove("a", start + 20)
        assertTrue(finished.merge(removed, start + 21).visibleIds(emptySet(), start + 21).isEmpty())
    }

}
