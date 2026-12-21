package com.forgemind.app

import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.agent.ToolCallRegistry
import com.forgemind.app.agent.ApplicationResourceGate
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SparkRuntimeTests {
    @get:Rule val temp=TemporaryFolder()
    private fun plainFile(file: File) = object:VoiceTranscriptJournalFile {
        override fun read()=file.readBytes()
        override fun write(data:ByteArray) { file.parentFile?.mkdirs();file.writeBytes(data) }
        override fun delete() {file.delete()}
    }
    @Test fun longToolResultsSurviveRestartWithoutPreviewTruncation()=runBlocking {
        val root=temp.newFolder();val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val jobs=VoiceApplicationJobs(scope,root,fileFactory=::plainFile)
        val original=ToolRunOutput("思考🚀".repeat(50000)+"FINAL",diffText="full diff",structuredData=buildJsonObject {put("count",50000)})
        val a=jobs.start("spark-a","chat-a","file_read") { original }
        withTimeout(5000) {jobs.state.first {it[a.id]?.status=="completed"}}
        assertEquals(original,jobs.result(a.id));assertTrue(jobs.status(a.id)!!.resultAvailable)
        val restored=VoiceApplicationJobs(scope,root,fileFactory=::plainFile)
        assertEquals(original,restored.result(a.id));assertEquals("spark-a",restored.status(a.id)!!.ownerChatId)
        jobs.update(a.id,"running");assertEquals("completed",jobs.status(a.id)!!.status)
        scope.coroutineContext[Job]!!.cancelAndJoin()
    }
    @Test fun cancellingOneParallelOperationNeverCancelsItsSibling()=runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val jobs=VoiceApplicationJobs(scope,temp.newFolder(),parallelism=2,fileFactory=::plainFile)
            val gate=CompletableDeferred<Unit>()
            val a=jobs.start("spark-a","chat-a","one") {gate.await();ToolRunOutput("a")}
            val b=jobs.start("spark-a","chat-b","two") {gate.await();ToolRunOutput("b")}
            withTimeout(5000){jobs.state.first {it[a.id]?.status=="running" && it[b.id]?.status=="running"}}
            assertTrue(jobs.cancel(a.id));gate.complete(Unit)
            withTimeout(5000){jobs.state.first {it[a.id]?.status=="cancelled" && it[b.id]?.status=="completed"}}
            assertNull(jobs.result(a.id));assertEquals("b",jobs.result(b.id)!!.text)
        } finally {scope.coroutineContext[Job]!!.cancelAndJoin()}
    }
    @Test fun recoveryNeverReplaysAnOperationThatMayHaveHadEffects()=runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default);val root=temp.newFolder()
        try {
            val jobs=VoiceApplicationJobs(scope,root,fileFactory=::plainFile)
            var executions=0
            val a=jobs.start("spark-a","chat-a","slow") {executions++;awaitCancellation()}
            withTimeout(5000){jobs.state.first {it[a.id]?.status=="running"}}
            val recovered=VoiceApplicationJobs(scope,root,fileFactory=::plainFile)
            assertEquals("interrupted",recovered.status(a.id)!!.status)
            assertEquals(1,executions)
        } finally {scope.coroutineContext[Job]!!.cancelAndJoin()}
    }
    @Test fun cancellingAQueuedOperationDoesNotRunItsAction()=runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val jobs=VoiceApplicationJobs(scope,temp.newFolder(),parallelism=1,fileFactory=::plainFile)
            val a=jobs.start("spark-a","a","first") {awaitCancellation()}
            withTimeout(5000){jobs.state.first {it[a.id]?.status=="running"}}
            var executed=false
            val b=jobs.start("spark-a","b","second") {executed=true;ToolRunOutput("never")}
            jobs.cancel(b.id)
            withTimeout(5000){jobs.state.first {it[b.id]?.status=="cancelled"}}
            assertFalse(executed)
        } finally {scope.coroutineContext[Job]!!.cancelAndJoin()}
    }
    @Test fun fullToolOutputMetadataHasLosslessSerialization() {
        val original=ToolRunOutput("text",true,"diff","snapshot",structuredData=buildJsonObject {put("field","value")},
            refreshToolSchemas=true,errorCode="synthetic_error",retryable=false,warnings=listOf("warning"))
        assertEquals(original,Json.decodeFromString<ToolRunOutput>(Json.encodeToString(original)))
    }
    @Test fun explicitCrossChatAddressDoesNotRebindDefaultOrOwnVoiceConversation() {
        val args=buildJsonObject {put("chat_id","b");put("message_id","m")}
        val scoped=VoiceAgentEnvironment.scopedArguments("a","chat_read_session",args,allowOtherChats=true)
        assertEquals("b",scoped["session_id"]!!.jsonPrimitive.content);assertNull(scoped["chat_id"])
        assertEquals("a",VoiceAgentEnvironment.targetSession("a",buildJsonObject {}))
        assertThrows(IllegalArgumentException::class.java) {
            VoiceAgentEnvironment.scopedArguments("a","voice_read_conversation",args,allowOtherChats=true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceAgentEnvironment.targetSession("a",buildJsonObject {put("session_id","a");put("chat_id","b")})
        }
    }
    @Test fun ownSparkTurnsKeepActualRolesAndAttachmentsInsteadOfBecomingMiniChatArchive() {
        val buffer=VoiceTranscriptBuffer("spark-a","connection-a","model-a",ownDialogue=true)
        val human=buffer.accept(VoiceEvent.Transcript("typed-one",true,"Hi",true))!!
        buffer.attach(human.id,"[{\"id\":\"attachment\"}]")
        val reply=buffer.accept(VoiceEvent.Transcript("reply",false,"Hello",true))!!
        val ended=buffer.endTurn();buffer.complete(ended.assistantIds)
        assertEquals(listOf("USER","ASSISTANT"),buffer.snapshot().map {it.role})
        assertTrue(buffer.snapshot().all {it.id.startsWith("voice-spark-") && it.sessionId=="spark-a" && !it.isStreaming})
        assertEquals("Hello",VoiceMessagePolicy.contextContent(reply))
        assertTrue(buffer.snapshot().first().attachmentsJson.contains("attachment"))
    }
    @Test fun ownAndBoundConversationJournalsRemainDistinctAcrossRecovery() {
        val own=VoiceConversationStore(temp.newFolder(),::plainFile)
        val mini=VoiceConversationStore(temp.newFolder(),::plainFile)
        own.begin(VoiceConversationRecord("spark-call","spark-a","connection-a","model-a",1,ownDialogue=true))
        mini.begin(VoiceConversationRecord("mini-call","chat-b","connection-b","model-b",1))
        own.recoverInterrupted(null,2)
        assertTrue(own.pending().single().ownDialogue);assertTrue(mini.pending().isEmpty())
    }
    @Test fun everyProtocolSeparatesHumanInputFromApplicationNotifications() {
        for(protocol in RealtimeVoiceProtocol.entries) {
            val wire=RealtimeWire(RealtimeVoiceProfile(protocol=protocol))
            val typed=wire.userText("Human turn").first()
            if(protocol==RealtimeVoiceProtocol.GEMINI_LIVE) {
                assertEquals("Human turn",typed["realtimeInput"]!!.jsonObject["text"]!!.jsonPrimitive.content)
                assertNull(typed["clientContent"])
            } else assertEquals("user",typed["item"]!!.jsonObject["role"]!!.jsonPrimitive.content)
            assertFalse(wire.context("app event",requestResponse=false).any { it["type"]?.jsonPrimitive?.contentOrNull=="response.create" })
        }
    }
    @Test fun formatElevenRestoresIndependentSparkProfilesAndFullOriginals() {
        val source=ArchiveImportFixtures.bundle()
        val spark=source.sessions.single().copy(chatMode="spark",sparkConfigJson=SparkChatConfig("live-a","voice-a").encode(),modelId="model-a")
        val bundle=source.copy(formatVersion=11,sessions=listOf(spark),messages=source.messages.map {it.copy(content="Full🚀".repeat(50000))})
        val zip=ArchiveImportFixtures.zip(temp.root,bundle)
        ArchiveStreamInput.open(zip,temp.newFolder()).use { input -> assertEquals(bundle,input.records.collectBundle()) }
    }
    @Test fun preSparkFormatKeepsOrdinaryChatDefaults() {
        val old=ArchiveImportFixtures.bundle().copy(formatVersion=10)
        ArchiveStreamInput.open(ArchiveImportFixtures.zip(temp.root,old),temp.newFolder()).use {
            assertFalse(it.records.sessions.single().isSparkDialogue())
        }
    }
    @Test fun stoppedAndFailedTasksNeverBecomeSuccessfulCompletion() {
        val inbox=VoiceCompletionInbox(1){true}
        inbox.offer(VoiceChatRun("a","r1","stopped",updatedAt=2))
        inbox.offer(VoiceChatRun("a","r2","failed",updatedAt=3))
        assertEquals(listOf("stopped","failed"),inbox.peek().map {it.status})
    }
    @Test fun stoppingMainRunPreservesAConcurrentVoiceToolInTheSameTargetChat()=runBlocking {
        val calls=ToolCallRegistry()
        val first=CompletableDeferred<Unit>();val second=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val normal=async {calls.track("file_read","chat-a","normal-answer") {first.complete(Unit);release.await();ToolRunOutput("normal")}}
        val spark=async {calls.track("file_read","chat-a","voice-app-direct") {second.complete(Unit);release.await();ToolRunOutput("spark")}}
        first.await();second.await()
        calls.cancelForSession("chat-a",exceptMessagePrefix="voice-app-")
        assertEquals("TOOL_CALL_CANCELLED",normal.await().errorCode)
        assertTrue(spark.isActive);release.complete(Unit)
        assertEquals("spark",spark.await().text)
    }
    @Test fun twoDifferentFileEditingCommandsOnOneObjectCannotInterleave()=runBlocking {
        val gate=ApplicationResourceGate();val inFlight=java.util.concurrent.atomic.AtomicInteger();val maximum=java.util.concurrent.atomic.AtomicInteger()
        coroutineScope {
            listOf("file_write","file_edit").map { tool -> async(Dispatchers.Default) {
                gate.edit(tool,"""{"path":"/same/file.txt"}""","internal","project") {
                    val active=inFlight.incrementAndGet();maximum.accumulateAndGet(active,::maxOf);delay(30);inFlight.decrementAndGet()
                }
            }}.awaitAll()
        }
        assertEquals(1,maximum.get());assertEquals(0,inFlight.get())
    }
    @Test fun sparkMetadataCannotBeMislabelledAsALegacyArchive() {
        val source=ArchiveImportFixtures.bundle()
        val broken=source.copy(formatVersion=10,sessions=source.sessions.map {it.copy(chatMode="spark")})
        val zip=ArchiveImportFixtures.zip(temp.root,broken)
        assertThrows(IllegalArgumentException::class.java) {ArchiveStreamInput.open(zip,temp.newFolder()).close()}
        assertThrows(IllegalArgumentException::class.java) {zip.inputStream().use {ArchiveZipCodec.inspect(it)}}
    }
}
