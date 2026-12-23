package com.forgemind.app

import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SparkCorePolicyTests {
    private fun settings(): VoiceSettings = VoiceSettings(sttApiKey = "PRIVATE_CANARY_NOT_COPIED",
        speechConnections = listOf(SpeechConnection("live-shared", "Live", SpeechConnectionKind.REALTIME,
            realtimeProvider = RealtimeVoiceProvider.GEMINI, realtime = RealtimeVoiceProfile(
                protocol = RealtimeVoiceProtocol.GEMINI_LIVE, endpoint = "wss://voice.example/live", model = "default-live",
                voice = "voice-default", credentialSource = RealtimeCredentialSource.INDEPENDENT))))

    @Test fun twoSparksKeepIndependentModelAndVoiceWithoutChangingSharedConnection() {
        val original = settings()
        val a = SparkChatConfig("live-shared", "voice-a").resolve(original, "model-a")!!
        val b = SparkChatConfig("live-shared", "voice-b").resolve(original, "model-b")!!
        assertEquals("model-a", a.realtimeProfile().model); assertEquals("voice-a", a.realtimeProfile().voice)
        assertEquals("model-b", b.realtimeProfile().model); assertEquals("voice-b", b.realtimeProfile().voice)
        assertEquals("default-live", original.speechConnections.single().realtime!!.model)
        assertEquals("PRIVATE_CANARY_NOT_COPIED", a.sttApiKey)
        assertEquals("speech_live-shared", a.effectiveRealtimeProfile().connectionId)
        assertEquals(original, settings())
    }
    @Test fun sparkMetadataContainsOnlyReferenceAndVoiceNoCopiedCredentials() {
        val config = SparkChatConfig("live-shared", "voice-a")
        assertEquals(config, SparkChatConfig.decode(config.encode()))
        val text = config.encode()
        for(value in listOf("PRIVATE_CANARY", "apiKey", "cfSecret", "endpoint", "password")) assertFalse(text.contains(value))
    }
    @Test fun deletedOrWrongConnectionDoesNotFallBackToAnotherAccount() {
        assertNull(SparkChatConfig("missing").resolve(settings(), "model"))
        val wrong = settings().copy(speechConnections = listOf(SpeechConnection("live-shared", "TTS", SpeechConnectionKind.TTS)))
        assertNull(SparkChatConfig("live-shared").resolve(wrong, "model"))
        assertNull(SparkChatConfig("live-shared").resolve(settings().copy(speechConnections = listOf(
            SpeechConnection("live-shared", "Broken", SpeechConnectionKind.REALTIME))), "model"))
    }
    @Test fun malformedMetadataIsRecoverableAndLegacyChatsRemainOrdinary() {
        assertEquals(SparkChatConfig(), SparkChatConfig.decode("not json"))
        val old = Json.decodeFromString<ChatSessionEntity>("""{"id":"old","title":"History"}""")
        assertFalse(old.isSparkDialogue()); assertEquals("{}", old.sparkConfigJson)
    }
    @Test fun sparkChatModeAndConfigurationSurviveEntitySerialization() {
        val a = ChatSessionEntity("a", "Spark A", modelId = "model-a", chatMode = ChatDialogueMode.SPARK.id,
            createdAt = 100L, updatedAt = 110L,
            sparkConfigJson = SparkChatConfig("live-shared", "voice-a").encode())
        val b = a.copy(id = "b", title = "Spark B", modelId = "model-b")
        assertTrue(a.isSparkDialogue()); assertEquals(a, Json.decodeFromString<ChatSessionEntity>(Json.encodeToString(a)))
        assertEquals("model-a", a.modelId); assertEquals("model-b", b.modelId)
    }
    private fun run(id: String, status: String, at: Long = 110, chat: String = "a") = VoiceChatRun(chat, id, status, updatedAt = at)
    @Test fun completionArrivingDuringSpeechWaitsInInboxUntilDelivered() {
        val inbox = VoiceCompletionInbox(100) { it == "a" }
        assertTrue(inbox.offer(run("r1", "completed")))
        assertEquals(listOf("r1"), inbox.peek().map { it.runId })
        assertEquals(listOf("r1"), inbox.peek().map { it.runId })
        inbox.delivered(listOf("r1")); assertTrue(inbox.peek().isEmpty())
        assertFalse(inbox.offer(run("r1", "completed", 120)))
    }
    @Test fun oldCompletionAndRunningOrIdleNeverAnnounceSuccess() {
        val inbox = VoiceCompletionInbox(100) { true }
        assertFalse(inbox.offer(run("old", "completed", 99)))
        assertFalse(inbox.offer(run("r", "running")))
        assertFalse(inbox.offer(run("r", "idle")))
        assertTrue(inbox.peek().isEmpty())
    }
    @Test fun failedAndCancelledKeepTheirActualOutcome() {
        val inbox = VoiceCompletionInbox(100) { true }
        assertTrue(inbox.offer(run("r1", "failed"))); assertTrue(inbox.offer(run("r2", "cancelled")))
        assertEquals(listOf("failed", "cancelled"), inbox.peek().map { it.status })
    }
    @Test fun laterTaskDoesNotOverwriteEarlierUndeliveredResult() {
        val inbox = VoiceCompletionInbox(100) { true }
        inbox.offer(run("r1", "completed")); inbox.offer(run("r2", "completed", 120))
        assertEquals(listOf("r1", "r2"), inbox.peek().map { it.runId })
    }
    @Test fun statusAlreadyReportedByToolSuppressesLaterDuplicatePush() {
        val inbox = VoiceCompletionInbox(100) { true }
        inbox.delivered(listOf("r1")); assertFalse(inbox.offer(run("r1", "completed")))
    }
    @Test fun closingVoiceDiscardsPendingAndRejectsFutureEvents() {
        val inbox = VoiceCompletionInbox(100) { true }
        inbox.offer(run("r1", "completed")); inbox.close()
        assertTrue(inbox.peek().isEmpty()); assertFalse(inbox.offer(run("r2", "completed")))
    }
    @Test fun terminalApplicationResultReadSuppressesAnAlreadyQueuedAndFutureDuplicate() {
        val inbox=VoiceCompletionInbox(100) {true}
        assertTrue(inbox.offer(run("application-job1","completed")))
        inbox.applicationResultRead("job1","completed")
        assertTrue(inbox.peek().isEmpty())
        assertFalse(inbox.offer(run("application-job1","completed",120)))
        inbox.applicationResultRead("job2","failed")
        assertFalse(inbox.offer(run("application-job2","failed",120)))
    }
    @Test fun pollingARunningApplicationJobDoesNotLoseItsLaterCompletion() {
        val inbox=VoiceCompletionInbox(100) {true}
        inbox.applicationResultRead("job1","running")
        assertTrue(inbox.offer(run("application-job1","completed",120)))
    }
    @Test fun rejectedResultReadsCannotAcknowledgeAnotherJob() {
        val inbox=VoiceCompletionInbox(100) {true}
        for(status in listOf("different_conversation","unknown_job","tools_disabled_or_voice_closed",null))
            inbox.applicationResultRead("job1",status)
        inbox.applicationResultRead("","completed")
        assertTrue(inbox.offer(run("application-job1","completed",120)))
        assertEquals(1,inbox.peek().size)
    }
    @Test fun subscriptionsAndBatchLimitsAreRespected() {
        val inbox = VoiceCompletionInbox(100) { it == "a" }
        assertFalse(inbox.offer(run("foreign", "completed", chat = "b")))
        repeat(10) { inbox.offer(run("r$it", "completed")) }
        assertEquals(8, inbox.peek().size); assertEquals(1, inbox.peek(1).size)
    }
}
