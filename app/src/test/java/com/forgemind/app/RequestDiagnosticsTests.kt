package com.forgemind.app

import com.forgemind.app.data.db.ApiRequestLogDao
import com.forgemind.app.data.db.ApiRequestLogEntity
import com.forgemind.app.data.diagnostics.ApiJournal
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.WireProtocol
import com.forgemind.app.llm.*
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RequestDiagnosticsTests {
    private fun config() = ProviderConfig("custom_fixture", apiKeysRaw = "synthetic-private-key",
        modelId = "fixture-model", isUserCreated = true, authMode = ProviderAuthMode.NONE,
        wireProtocolOverride = WireProtocol.OPENAI_COMPAT)
    private fun client(config: ProviderConfig = config()) = LlmHttpFactory.clientForConfig(config,
        OkHttpClient.Builder().retryOnConnectionFailure(false).build())

    @Test fun timeoutRangeIsNotSilentlyReducedAndNoTotalGenerationLimit() {
        for (seconds in listOf(-1, 10, 180, 900, 1000)) {
            val configured = LlmHttpFactory.clientForConfig(config().copy(readTimeoutSec = seconds))
            assertEquals(RequestTimeoutPolicy.normalize(seconds) * 1000, configured.readTimeoutMillis)
            assertEquals(0, configured.callTimeoutMillis)
        }
    }

    @Test fun customClientAlsoGetsInstrumentationAndDefaultReadTimeout() {
        val c = client()
        assertEquals(180_000, c.readTimeoutMillis)
        assertEquals(1, c.interceptors.count { it === RequestDiagnostics.bodyInterceptor })
        assertEquals(1, LlmHttpFactory.clientForConfig(config(), c).interceptors.count { it === RequestDiagnostics.bodyInterceptor })
    }

    @Test fun bodyAndCredentialsNeverEnterPersistedMetadata() = runBlocking {
        val server = MockWebServer()
        try {
            server.start()
            server.enqueue(MockResponse().setBody("synthetic-private-body"))
            val rows = Collections.synchronizedList(mutableListOf<ApiRequestRecord>())
            val hub = RequestDiagnosticsHub(rows::add)
            withContext(RequestDiagnostics.binding.asContextElement(RequestBinding(hub, RequestLabels(config()), "chat-id", "chat"))) {
                val request = Request.Builder().url(server.url("/private-path?key=synthetic-private-key"))
                    .header("Authorization", "Bearer synthetic-private-key").build()
                client().newCall(request).execute().use { assertEquals("synthetic-private-body", it.body!!.string()) }
            }
            assertEquals(2, rows.size)
            val row = rows.last()
            assertEquals("SUCCEEDED", row.outcome)
            assertEquals(200, row.httpCode)
            assertEquals(22L, row.bytesRead)
            assertEquals("chat-id", row.sessionId)
            assertTrue(hub.active.value.isEmpty())
            for (privateText in listOf("synthetic-private-key", "synthetic-private-body", "/private-path", "?key", "Authorization")) {
                assertFalse(privateText, rows.toString().contains(privateText))
            }
        } finally { server.shutdown() }
    }

    @Test fun labelsRedactCredentialsEvenWhenRepeatedInModelOrProviderName() {
        val labels = RequestLabels(config().copy(modelId = "synthetic-private-key model", customHeadersJson = """{"X-Custom":"header-secret"}"""))
        assertEquals("[redacted] model", labels.model)
        assertEquals("[redacted]", labels.clean("header-secret"))
    }

    @Test fun routerBindingSurvivesFlowOnAndEachCollectionHasANewGroup() = runBlocking {
        val server = MockWebServer()
        try {
            server.start()
            repeat(2) { server.enqueue(MockResponse().setBody("data: {\"choices\":[{\"delta\":{\"content\":\"OK\"}}]}\n\ndata: [DONE]\n\n")) }
            val rows = Collections.synchronizedList(mutableListOf<ApiRequestRecord>())
            val router = LlmRouter(diagnostics = RequestDiagnosticsHub(rows::add))
            val flow = router.streamChat(config().copy(baseUrl = server.url("/v1").toString()),
                listOf(LlmWireMessage(LlmRole.USER, "synthetic-private-prompt")), emptyList())
            repeat(2) {
                val events = withContext(RequestSessionContext("test-chat")) { flow.toList() }
                assertTrue(events.toString(), events.any { it is LlmStreamEvent.TextDelta && it.text == "OK" })
            }
            val finished = rows.filter { it.outcome != "RUNNING" }
            assertEquals(2, finished.size)
            assertEquals(2, finished.map { it.groupId }.distinct().size)
            assertTrue(finished.all { it.sessionId == "test-chat" })
            assertFalse(rows.toString().contains("synthetic-private-prompt"))
        } finally { server.shutdown() }
    }

    @Test fun httpFailuresHaveSafeCategoriesWithoutReadingErrorBodiesIntoLog() = runBlocking {
        val server = MockWebServer()
        try {
            server.start()
            val rows = mutableListOf<ApiRequestRecord>()
            val binding = RequestBinding(RequestDiagnosticsHub(rows::add), RequestLabels(config()), "", "connection_test")
            for ((code, kind) in listOf(401 to "auth", 429 to "rate_limit", 503 to "server", 400 to "request")) {
                server.enqueue(MockResponse().setResponseCode(code).setBody("private error text"))
                withContext(RequestDiagnostics.binding.asContextElement(binding)) {
                    client().newCall(Request.Builder().url(server.url("/")).build()).execute().use { it.body!!.string() }
                }
                assertEquals(kind, rows.last().failure)
                assertEquals("FAILED", rows.last().outcome)
            }
            assertFalse(rows.toString().contains("private error text"))
        } finally { server.shutdown() }
    }

    @Test fun cancellingNetworkCallRemovesActiveTimerAndMarksItCancelled() = runBlocking {
        val server = MockWebServer()
        try {
            server.start()
            server.enqueue(MockResponse().setBody("delayed").setBodyDelay(3, TimeUnit.SECONDS))
            val rows = Collections.synchronizedList(mutableListOf<ApiRequestRecord>())
            val hub = RequestDiagnosticsHub(rows::add)
            val call = withContext(RequestDiagnostics.binding.asContextElement(RequestBinding(hub, RequestLabels(config()), "c", "chat"))) {
                client().newCall(Request.Builder().url(server.url("/")).build())
            }
            val reading = async(Dispatchers.IO) { runCatching { call.execute().use { it.body!!.string() } } }
            withTimeout(2000) { hub.active.first { it.isNotEmpty() } }
            call.cancel()
            reading.await()
            assertEquals("CANCELLED", rows.last().outcome)
            assertTrue(hub.active.value.isEmpty())
        } finally { server.shutdown() }
    }

    @Test fun countdownUsesNetworkActivityNotTotalGenerationLength() {
        val active = ActiveApiRequest(record(), 0, 890_000_000_000L, 180)
        assertEquals(900L, active.elapsedSeconds(900_000_000_000L))
        assertEquals(170L, active.idleRemainingSeconds(900_000_000_000L))
        assertEquals(0L, active.idleRemainingSeconds(2000_000_000_000L))
    }

    @Test fun networkBytesRefreshLiveActivityBeforeAnySemanticAnswer() = runBlocking {
        val server = MockWebServer()
        try {
            server.start()
            server.enqueue(MockResponse().setBody(": keepalive only\n\n".repeat(2)).throttleBody(1, 50, TimeUnit.MILLISECONDS))
            val hub = RequestDiagnosticsHub()
            val reading = async(Dispatchers.IO + RequestDiagnostics.binding.asContextElement(
                RequestBinding(hub, RequestLabels(config()), "chat", "chat"))) {
                client().newCall(Request.Builder().url(server.url("/")).build()).execute().use { it.body!!.string() }
            }
            val live = withTimeout(3000) { hub.active.first { it.firstOrNull()?.record?.bytesRead?.let { count -> count >= 2 } == true }.first() }
            assertTrue(live.lastActivityNanos > live.startedNanos)
            assertTrue(live.idleRemainingSeconds(System.nanoTime()) >= 179)
            reading.await()
            assertTrue(hub.active.value.isEmpty())
        } finally { server.shutdown() }
    }

    @Test fun socketReadTimeoutIsAnErrorWithoutSavingExceptionText() = runBlocking {
        val server = MockWebServer()
        try {
            server.start()
            server.enqueue(MockResponse().setBody("secret delayed reply").setBodyDelay(1, TimeUnit.SECONDS))
            val rows = Collections.synchronizedList(mutableListOf<ApiRequestRecord>())
            withContext(RequestDiagnostics.binding.asContextElement(RequestBinding(RequestDiagnosticsHub(rows::add), RequestLabels(config()), "chat", "chat"))) {
                val short = client().newBuilder().readTimeout(100, TimeUnit.MILLISECONDS).build()
                runCatching { short.newCall(Request.Builder().url(server.url("/secret-path")).build()).execute().use { it.body!!.string() } }
            }
            assertEquals("timeout", rows.last().failure)
            assertEquals("FAILED", rows.last().outcome)
            assertFalse(rows.toString().contains("secret"))
        } finally { server.shutdown() }
    }

    @Test fun parallelRequestsKeepProviderAndSessionBindingsSeparate() = runBlocking {
        val server = MockWebServer()
        try {
            server.start()
            repeat(2) { server.enqueue(MockResponse().setBody("OK")) }
            val rows = Collections.synchronizedList(mutableListOf<ApiRequestRecord>())
            val hub = RequestDiagnosticsHub(rows::add)
            listOf("alpha", "beta").map { label -> async(Dispatchers.IO + RequestDiagnostics.binding.asContextElement(
                RequestBinding(hub, RequestLabels(config().copy(modelId = label)), label, "chat"))) {
                client().newCall(Request.Builder().url(server.url("/")).build()).execute().use { it.body!!.string() }
            } }.awaitAll()
            val done = rows.filter { it.outcome != "RUNNING" }
            assertEquals(2, done.size)
            assertTrue(done.all { it.model == it.sessionId })
            assertTrue(hub.active.value.isEmpty())
        } finally { server.shutdown() }
    }

    @Test fun disabledLoggingStillProvidesLiveTimerAndNoHistory() = runTest {
        val dao = MemoryLogDao()
        val journal = ApiJournal(dao, backgroundScope, initiallyEnabled = false)
        val row = record()
        journal.hub.updateForTest(row)
        runCurrent()
        assertTrue(dao.rows.isEmpty())
        assertEquals(1, journal.hub.active.value.size)
    }

    @Test fun clearDuringAnActiveRequestPreventsItsFinalEntryFromReappearing() = runTest {
        val dao = MemoryLogDao()
        val journal = ApiJournal(dao, backgroundScope)
        val row = record()
        journal.hub.updateForTest(row); runCurrent()
        assertEquals(1, dao.rows.size)
        journal.clear(); runCurrent()
        journal.hub.updateForTest(row.copy(outcome = "SUCCEEDED")); runCurrent()
        assertTrue(dao.rows.isEmpty())
        journal.hub.updateForTest(record("new")); runCurrent()
        assertEquals(listOf("new"), dao.rows.keys.toList())
    }

    @Test fun disablingAndEnablingDoesNotResaveAnOldInFlightRequest() = runTest {
        val dao = MemoryLogDao()
        val journal = ApiJournal(dao, backgroundScope)
        val row = record()
        journal.hub.updateForTest(row); runCurrent()
        journal.setEnabled(false); runCurrent()
        assertEquals("UNTRACKED", dao.rows[row.id]?.outcome)
        journal.setEnabled(true)
        journal.hub.updateForTest(row.copy(outcome = "SUCCEEDED")); runCurrent()
        assertEquals("UNTRACKED", dao.rows[row.id]?.outcome)
    }

    @Test fun failedJournalWritesNeverAbortGenerationAndAreVisible() = runTest {
        val dao = object : MemoryLogDao() { override suspend fun upsert(row: ApiRequestLogEntity) { error("storage full") } }
        val journal = ApiJournal(dao, backgroundScope)
        journal.hub.updateForTest(record()); runCurrent()
        assertTrue(journal.storageError.value)
        assertEquals(1, journal.hub.active.value.size)
    }

    @Test fun startupMarksStaleRequestsInterruptedAndBoundsRetention() = runTest {
        val dao = MemoryLogDao()
        dao.upsert(ApiRequestLogEntity.from(record("stale")))
        val journal = ApiJournal(dao, backgroundScope)
        runCurrent()
        assertEquals("INTERRUPTED", dao.rows["stale"]?.outcome)
        repeat(1005) { n -> journal.hub.updateForTest(record("r$n").copy(startedAt = n.toLong())); runCurrent() }
        assertEquals(1000, dao.rows.size)
        assertFalse(dao.rows.containsKey("r0"))
        assertTrue(dao.rows.containsKey("r1004"))
    }

    @Test fun burstOver1000RotatesOldestWithoutOverflowError() = runTest {
        val dao = MemoryLogDao()
        val journal = ApiJournal(dao, backgroundScope)
        runCurrent()
        // Burst 1200 distinct requests before draining the writer coroutine — oldest pending entries rotate out cleanly.
        repeat(1200) { n ->
            journal.hub.updateForTest(record("burst_$n").copy(startedAt = n.toLong()))
        }
        runCurrent()
        assertFalse("Burst rotation must not flag storage error", journal.storageError.value)
        assertEquals(1000, dao.rows.size)
        assertFalse("Oldest entries should be evicted", dao.rows.containsKey("burst_0"))
        assertTrue("Newest entry must be retained", dao.rows.containsKey("burst_1199"))
    }

    @Test fun formatApiJournalRecordLinesIncludesCopyableMetadata() {
        val rec = ApiRequestRecord(
            id = "req-42",
            groupId = "grp-1",
            sessionId = "chat-1",
            purpose = "chat",
            provider = "openai",
            model = "gpt-5",
            origin = "https://api.openai.com:443",
            startedAt = 1_700_000_000_000L,
            durationMs = 1450L,
            firstByteMs = 320L,
            bytesRead = 4096L,
            httpCode = 200,
            exchanges = 1,
            outcome = "SUCCEEDED",
            failure = ""
        )
        val formatted = com.forgemind.app.ui.components.formatApiJournalRecordLines(
            row = rec,
            nowMs = 1_700_000_005_000L,
            formattedTimestamp = "12:00:00",
            stateLabel = "HTTP completed",
            firstByteLabel = "First body data: 320 ms"
        )
        assertTrue(formatted.contains("openai · gpt-5"))
        assertTrue(formatted.contains("HTTP 200"))
        assertTrue(formatted.contains("1450 ms"))
        assertTrue(formatted.contains("First body data: 320 ms"))
        assertTrue(formatted.contains("https://api.openai.com:443"))
        assertTrue(formatted.contains("ID: req-42"))
    }

    private fun RequestDiagnosticsHub.updateForTest(row: ApiRequestRecord) =
        update(ActiveApiRequest(row, 0, 0, 180), persist = true)
    private fun record(id: String = "r") = ApiRequestRecord(id, "g", "chat", "chat", "provider", "model", "http://localhost:80", 0)
    private open class MemoryLogDao : ApiRequestLogDao {
        val rows = linkedMapOf<String, ApiRequestLogEntity>()
        val state = MutableStateFlow<List<ApiRequestLogEntity>>(emptyList())
        override fun observe(): Flow<List<ApiRequestLogEntity>> = state
        override suspend fun upsert(row: ApiRequestLogEntity) { rows[row.id] = row; state.value = rows.values.toList() }
        override suspend fun prune() {
            val keep = rows.values.sortedWith(compareByDescending<ApiRequestLogEntity> { it.startedAt }.thenByDescending { it.id }).take(1000).map { it.id }.toSet()
            rows.keys.retainAll(keep); state.value = rows.values.toList()
        }
        override suspend fun clear() { rows.clear(); state.value = emptyList() }
        override suspend fun interruptStale() {
            rows.replaceAll { _, row -> if (row.outcome == "RUNNING") row.copy(outcome = "INTERRUPTED", failure = "process_interrupted") else row }
            state.value = rows.values.toList()
        }
        override suspend fun stopTracking() {
            rows.replaceAll { _, row -> if (row.outcome == "RUNNING") row.copy(outcome = "UNTRACKED", failure = "logging_disabled") else row }
            state.value = rows.values.toList()
        }
    }
}
