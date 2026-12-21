package com.forgemind.app

import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SparkVoiceOriginTests {
    @get:Rule val temp = TemporaryFolder()
    private fun plainFile(file: File) = object : VoiceTranscriptJournalFile {
        override fun read() = file.readBytes()
        override fun write(data: ByteArray) { file.parentFile?.mkdirs(); file.writeBytes(data) }
        override fun delete() { file.delete() }
    }
    @Test fun hiddenMiniChatKeepsCommandsPrivateButPublishesGeneratedFilesUnderModelIdentity() {
        val job=VoiceApplicationJob("job","owner-chat","target-chat","mcp_call_tool",
            actorProvider="provider",actorModel="live-model")
        assertTrue(VoiceApplicationHistory.messages(job,ToolRunOutput("Internal command confirmation")).isEmpty())
        val image=ChatAttachment("image","result.png","image/png","/generated/result.png",kind=AttachmentKind.IMAGE,isFromAssistant=true)
        val output=ToolRunOutput("Internal command confirmation",outgoingAttachments=listOf(image))
        val visible=VoiceApplicationHistory.messages(job,output).single()
        assertEquals("ASSISTANT",visible.role);assertEquals("live-model",visible.modelId)
        assertEquals("owner-chat",visible.sessionId);assertTrue(visible.content.isEmpty())
        assertEquals("[]",visible.toolCallsJson);assertEquals("[]",visible.toolCardsJson)
        assertEquals(listOf(image),Json.decodeFromString<List<ChatAttachment>>(visible.attachmentsJson))
        assertEquals(visible.id,VoiceApplicationHistory.messages(job,output).single().id)
    }
    @Test fun independentSparkStillPublishesItsActionsAndFullToolResultWithoutAnyHumanTurn() {
        val job=VoiceApplicationJob("job","spark","target","file_read",actorModel="live-model",publishHistory=true)
        val output=ToolRunOutput("Full original output",true,errorCode="synthetic_failure")
        val visible=VoiceApplicationHistory.messages(job,output)
        assertEquals(listOf("ASSISTANT","TOOL"),visible.map {it.role})
        assertTrue(visible.last().content.contains("Full original output"))
        assertTrue(visible.last().isError)
        assertTrue(visible.first().toolCardsJson.contains("ERROR"))
    }
    @Test fun internalClarificationsNeverAppearInTheHumanQueueOrRecoveryAsHumanConfirmations() {
        val source=VoiceParticipant("owner","voice-chat","provider","model")
        val voice=com.forgemind.app.agent.QueuedUserInput(sessionId="target",text="Internal clarification",
            voiceSource=source,voiceRunId="run")
        val human=com.forgemind.app.agent.QueuedUserInput(sessionId="target",text="Actual user request")
        val orphan=voice.copy(voiceSource=null)
        assertEquals(listOf(human),listOf(voice,human,orphan).filter {it.isHumanAuthored})
        val recovered=voice.recoveryRecord()
        assertEquals("ASSISTANT",recovered["role"]!!.jsonPrimitive.content)
        assertEquals("model",recovered["model_id"]!!.jsonPrimitive.content)
        assertEquals("voice-chat",recovered["voice_session_id"]!!.jsonPrimitive.content)
        assertEquals("run",recovered["voice_run_id"]!!.jsonPrimitive.content)
        assertEquals("USER",human.recoveryRecord()["role"]!!.jsonPrimitive.content)
        assertEquals("Internal clarification",recovered["text"]!!.jsonPrimitive.content)
    }
    @Test fun completionEventsAndRecoveryNeverUseTheGeminiMicrophoneTextStream() {
        for(protocol in RealtimeVoiceProtocol.entries) for(respond in listOf(false,true)) {
            val wire=RealtimeWire(RealtimeVoiceProfile(protocol=protocol))
            val frames=wire.context("Task failed; read its result",requestResponse=respond)
            assertFalse(frames.any {it["realtimeInput"]!=null})
            if(protocol==RealtimeVoiceProtocol.GEMINI_LIVE) {
                val content=frames.single()["clientContent"]!!.jsonObject
                assertEquals(respond,content["turnComplete"]!!.jsonPrimitive.boolean)
                assertTrue(content.toString().contains(VoiceInternalInput.MARKER))
            } else {
                assertEquals("system",frames.first()["item"]!!.jsonObject["role"]!!.jsonPrimitive.content)
                assertEquals(respond,frames.any {it["type"]?.jsonPrimitive?.content=="response.create"})
            }
        }
    }
    @Test fun echoedInternalContextNeverBecomesAHumanCaptionButOrdinarySpeechStillDoes() {
        val wire=RealtimeWire(RealtimeVoiceProfile(protocol=RealtimeVoiceProtocol.GEMINI_LIVE))
        val frame=wire.context("Read the task result").single()["clientContent"]!!.jsonObject
        val text=frame["turns"]!!.jsonArray.single().jsonObject["parts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
        fun input(value:String) = buildJsonObject {put("serverContent",buildJsonObject {
            put("inputTranscription",buildJsonObject {put("text",value);put("finished",true)})
        })}.toString()
        assertTrue(wire.decode(input(text)).isEmpty())
        val speech=wire.decode(input("I want to check the task")).single() as VoiceEvent.Transcript
        assertTrue(speech.user);assertEquals("I want to check the task",speech.text)
    }
    @Test fun splitInternalEchoIsCorrelatedWithoutComparingToAssistantSpeech() {
        val guard=VoiceInternalInput()
        guard.remember(VoiceInternalInput.MARKER+"\nTask complete")
        assertTrue(guard.consumes("[FORGEMIND_INTERNAL_",false))
        assertTrue(guard.consumes("NOTIFICATION]",false))
        assertTrue(guard.consumes("Task complete",true))
        // A human can repeat exactly what the model said. Never delete it based on text similarity.
        assertFalse(guard.consumes("Task complete",true))
    }
    @Test fun uncorrelatedMarkersAndExpiredNotificationsAreNotSilentlyDropped() {
        var clock=0L;val guard=VoiceInternalInput {clock}
        assertFalse(guard.consumes(VoiceInternalInput.MARKER+"unknown",true))
        val text=VoiceInternalInput.MARKER+"expired";guard.remember(text)
        clock=60_001
        assertFalse(guard.consumes(text,true))
    }
    @Test fun mixedOrDifferentInputIsPreservedInsteadOfGuessedToBeAnEcho() {
        val guard=VoiceInternalInput();guard.remember(VoiceInternalInput.MARKER+"result")
        assertFalse(guard.consumes(VoiceInternalInput.MARKER+"result and my next request",true))
        assertFalse(guard.consumes("yes",true))
    }
    @Test fun typedHumanInputRemainsSeparateAndModelSpeechRetainsItsActualAuthor() {
        val wire=RealtimeWire(RealtimeVoiceProfile(protocol=RealtimeVoiceProtocol.GEMINI_LIVE))
        assertNotNull(wire.userText("Human request").single()["realtimeInput"])
        wire.context("private command")
        val events=wire.decode("""{"serverContent":{"inputTranscription":{"text":"Human request","finished":true},"outputTranscription":{"text":"I will check","finished":true},"turnComplete":true}}""")
        val buffer=VoiceTranscriptBuffer("chat","provider","model",ownDialogue=true)
        events.filterIsInstance<VoiceEvent.Transcript>().forEach {buffer.accept(it)}
        buffer.complete(buffer.endTurn().assistantIds)
        assertEquals(listOf("USER","ASSISTANT"),buffer.snapshot().map {it.role})
        assertEquals(listOf("Human request","I will check"),buffer.snapshot().map {it.content})
    }
    @Test fun jsonObjectAndEncodedObjectUseIdenticalArgumentsButMalformedInputCannotExecute() {
        val expected=buildJsonObject {put("code","return 1;")}
        assertEquals(expected,VoiceToolArguments.decode(expected))
        assertEquals(expected,VoiceToolArguments.decode(JsonPrimitive(expected.toString())))
        for(value in listOf(null,JsonNull,JsonPrimitive(1),JsonPrimitive("{"),JsonPrimitive("[]"),JsonArray(emptyList())))
            assertNull(VoiceToolArguments.decode(value))
    }
    @Test fun miniChatToolResultsRemainDurableAndPrivateAcrossRestart()=runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default);val folder=temp.newFolder()
        try {
            val jobs=VoiceApplicationJobs(scope,folder,fileFactory=::plainFile)
            var executions=0
            val job=jobs.start("bound-chat","target","file_read") {executions++;ToolRunOutput("Complete original output")}
            withTimeout(5000) {jobs.state.first {it[job.id]?.resultAvailable==true}}
            assertFalse(jobs.status(job.id)!!.publishHistory)
            jobs.historyRecorded(job.id)
            val restored=VoiceApplicationJobs(scope,folder,fileFactory=::plainFile)
            assertFalse(restored.status(job.id)!!.publishHistory)
            assertEquals("Complete original output",restored.result(job.id)!!.text)
            assertEquals(1,executions)
        } finally {scope.coroutineContext[Job]!!.cancelAndJoin()}
    }
    @Test fun sparkCanPublishToolActionsAsItsOwnWithoutImpersonatingHuman()=runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val jobs=VoiceApplicationJobs(scope,temp.newFolder(),fileFactory=::plainFile)
            val participant=VoiceParticipant("owner","spark","provider","model",ownDialogue=true)
            val job=jobs.start("spark","target","file_read",publishHistory=participant.ownDialogue) {ToolRunOutput("result")}
            withTimeout(5000) {jobs.state.first {it[job.id]?.resultAvailable==true}}
            assertTrue(jobs.status(job.id)!!.publishHistory)
            val handoff=VoiceMessagePolicy.delegation(participant,"run","Task for another model")
            assertEquals("ASSISTANT",handoff.role)
            assertEquals("model",handoff.modelId)
            assertTrue(VoiceMessagePolicy.contextContent(handoff).contains("voice_participant"))
        } finally {scope.coroutineContext[Job]!!.cancelAndJoin()}
    }
}
