package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ContextArchiveModeTests {
    private val rows=listOf(ChatMessageEntity("u","s",0,"USER",content="Question",createdAt=0),
        ChatMessageEntity("a","s",1,"ASSISTANT",content="Answer",thinking="Reasoning",parentMessageId="u",createdAt=1))
    private val ref=ChatContextArchiveReference("checkpoint","a",2)
    private val summary=ChatContextArchivePolicy.encode(ref)
    private val session=ChatSessionEntity("s","Title",compactedSummary=summary,compactedUpToOrder=2,createdAt=0,updatedAt=0)
    private val proof=ArchiveCheckpointProof("checkpoint","s",summary,2,false)
    private fun state(chat:ChatSessionEntity=session,p:ArchiveCheckpointProof?=proof,branch:List<ChatMessageEntity> = rows)=
        ChatContextArchivePolicy.context(chat,p,branch)
    private fun checkpoint(id:String="checkpoint",applied:String=summary,cutoff:Int=2,previous:String="",previousCutoff:Int=0)=
        CompactionCheckpointEntity(id=id,sessionId="s",previousSummary=previous,previousUpToOrder=previousCutoff,
            previousTokens=100,appliedSummary=applied,appliedUpToOrder=cutoff,createdAt=1)

    @Test fun aHostCheckpointAndCurrentBranchAuthorizeTheDatabaseBoundary() {
        assertTrue(state().databaseMode);assertEquals(2,state().upToOrder);assertEquals(summary,state().summary)
        assertEquals(ref,ChatContextArchivePolicy.reference(summary))
    }
    @Test fun aModelCopyingAnOldPointerCannotEnableDatabaseModeWithANewCheckpoint() {
        val forged=state(p=proof.copy(id="new-llm-checkpoint"))
        assertFalse(forged.databaseMode);assertEquals(0,forged.upToOrder);assertEquals("",forged.summary)
    }
    @Test fun aDifferentOwnerOrBranchCannotHideItsHistoryBehindThisReference() {
        assertEquals(0,state(chat=session.copy(id="other")).upToOrder)
        assertEquals(0,state(branch=rows.map {it.copy(sessionId="other")}).upToOrder)
        assertEquals(0,state(branch=listOf(rows.first(),rows.last().copy(id="another-answer"))).upToOrder)
    }
    @Test fun missingRestoredOrMismatchedCheckpointProofsRestoreFullContext() {
        for(p in listOf(null,proof.copy(restored=true),proof.copy(sessionId="other"),proof.copy(summary="changed"),proof.copy(upToOrder=3))) {
            assertFalse(state(p=p).databaseMode);assertEquals(0,state(p=p).upToOrder)
        }
        assertEquals(0,state(chat=session.copy(compactedUpToOrder=3)).upToOrder)
        assertEquals(0,state(branch=rows.map {it.copy(isStreaming=true)}).upToOrder)
    }
    @Test fun ordinarySummariesRetainTheirExistingBehaviorAndAreNotParsedAsModeSettings() {
        val normal=session.copy(compactedSummary="A normal summary",compactedUpToOrder=1)
        val value=state(chat=normal,p=null)
        assertFalse(value.databaseMode);assertEquals(1,value.upToOrder);assertEquals(normal.compactedSummary,value.summary)
        assertEquals(normal.compactedSummary,ChatContextArchivePolicy.remap(normal.compactedSummary,{"x"},{"y"}))
    }
    @Test fun corruptedReferenceTextNeverCreatesASilentGap() {
        for(raw in listOf(summary+" changed",summary.replace("\"version\":1","\"version\":2"),"[FORGEMIND_CHAT_DATABASE_V1]broken")) {
            assertNull(ChatContextArchivePolicy.reference(raw))
            assertEquals(0,state(chat=session.copy(compactedSummary=raw)).upToOrder)
        }
    }
    @Test fun copyingAChatRemapsBothItsArchiveProofAndItsAnchorWithoutChangingOriginalTexts() {
        val originalRows=rows.map {it.copy(thinking="  Мысли 🧭\n".repeat(10000)+it.id)}
        val original=ChatArchiveBundle(exportedAt=0,sessions=listOf(session),messages=originalRows,compactionCheckpoints=listOf(checkpoint()))
        val copy=ArchiveCopyPlanner.plan(original,"00000000-0000-0000-0000-000000000011").bundle
        val chat=copy.sessions.single();val cp=copy.compactionCheckpoints.single()
        val reference=ChatContextArchivePolicy.reference(chat.compactedSummary)!!
        assertNotEquals(session.id,chat.id);assertNotEquals(ref.checkpointId,reference.checkpointId)
        assertEquals(cp.id,reference.checkpointId)
        assertTrue(copy.messages.any {it.id==reference.anchorMessageId})
        val copiedProof=ArchiveCheckpointProof(cp.id,cp.sessionId,cp.appliedSummary,cp.appliedUpToOrder,cp.restored)
        assertTrue(state(chat,copiedProof,ConversationBranching.resolve(copy.messages,chat.branchSelectionsJson).activeMessages).databaseMode)
        assertEquals(originalRows.map {it.content},copy.messages.map {it.content})
        assertEquals(originalRows.map {it.thinking},copy.messages.map {it.thinking})
    }
    @Test fun copyingPreservesThePreviousArchiveReferenceNeededByUndo() {
        val later=rows+listOf(ChatMessageEntity("u2","s",2,"USER",content="Next",parentMessageId="a",createdAt=2),
            ChatMessageEntity("a2","s",3,"ASSISTANT",content="Later",parentMessageId="u2",createdAt=3))
        val second=ChatContextArchivePolicy.encode(ChatContextArchiveReference("checkpoint2","a2",4))
        val original=ChatArchiveBundle(exportedAt=0,sessions=listOf(session.copy(compactedSummary=second,compactedUpToOrder=4)),messages=later,
            compactionCheckpoints=listOf(checkpoint(),checkpoint("checkpoint2",second,4,summary,2)))
        val copy=ArchiveCopyPlanner.plan(original,"00000000-0000-0000-0000-000000000012").bundle
        val last=copy.compactionCheckpoints.first {it.appliedUpToOrder==4}
        val earlier=copy.compactionCheckpoints.first {it.appliedUpToOrder==2}
        val undone=copy.sessions.single().copy(compactedSummary=last.previousSummary,compactedUpToOrder=last.previousUpToOrder)
        assertEquals(earlier.appliedSummary,undone.compactedSummary)
        assertTrue(state(undone,ArchiveCheckpointProof(earlier.id,earlier.sessionId,earlier.appliedSummary,2,false),copy.messages).databaseMode)
    }
    @Test fun exportImportRoundTripPreservesTheModeAndCompleteOriginalThinking() {
        val bundle=ChatArchiveBundle(exportedAt=0,sessions=listOf(session),messages=rows.map {it.copy(thinking="Размышление\n".repeat(12000))},
            compactionCheckpoints=listOf(checkpoint()))
        val imported=Json.decodeFromString<ChatArchiveBundle>(Json.encodeToString(bundle))
        assertEquals(bundle,imported)
        val cp=imported.compactionCheckpoints.single()
        assertTrue(state(imported.sessions.single(),ArchiveCheckpointProof(cp.id,cp.sessionId,cp.appliedSummary,cp.appliedUpToOrder,cp.restored),imported.messages).databaseMode)
    }
    @Test fun switchingToAModelSummaryAfterDatabaseArchiveNeverRecompactsArchivedPrefix()=runBlocking {
        val originals=(0 until 110).map {ChatMessageEntity("m$it","s",it,if(it%2==0) "USER" else "ASSISTANT",content="original $it " + "x".repeat(80),createdAt=it.toLong())}
        val old=ChatContextArchivePolicy.encode(ChatContextArchiveReference("old","m99",100))
        val archivedSession=session.copy(compactedSummary=old,compactedUpToOrder=100)
        val verifiedArchive=ChatContextArchivePolicy.context(
            archivedSession,
            ArchiveCheckpointProof("old","s",old,100,false),
            originals
        )
        assertTrue(verifiedArchive.databaseMode)
        val source=ChatContextArchivePolicy.summarySource(archivedSession,originals,verifiedArchive)
        // Messages 0..99 already folded into the chat database MUST NOT be sent back for re-compaction.
        assertEquals("",source.previousSummary)
        assertEquals(100,source.preservedDatabaseUpToOrder)
        assertEquals(10,source.messages.size)
        assertTrue(source.messages.all {it.orderIndex>=100})

        val calls=mutableListOf<String>()
        val compactor=ContextCompactor(LlmRouter()) {_,_,input->calls+=input;Result.success("Summary of 100..103")}
        val outcome=compactor.compactMessages(ProviderConfig(ProviderType.OPENAI.id,contextWindow=64000,maxTokens=2048),
            source.previousSummary,source.messages.take(4))
        assertTrue(calls.any {it.contains("original 100") && it.contains("original 103")})
        assertFalse(calls.any {it.contains("original 0") || it.contains("original 99")})
        assertFalse(calls.any {it.contains("FORGEMIND_CHAT_DATABASE")})
        assertEquals(104,outcome.compactedUpToOrder)
        assertEquals(6,originals.filter {it.orderIndex>=outcome.compactedUpToOrder}.size)

        val wrapped=ChatContextArchivePolicy.withPreservedDatabaseNote(outcome.newSummary,source.preservedDatabaseUpToOrder)
        assertTrue(ChatContextArchivePolicy.hasPreservedDatabaseNote(wrapped))
        assertTrue(wrapped.contains("order < 100"))
        assertTrue(wrapped.contains("Summary of 100..103"))

        // Corrupted database reference still falls back to full branch so no originals can ever be silently hidden.
        val corruptedSource=ChatContextArchivePolicy.summarySource(
            session.copy(compactedSummary="[FORGEMIND_CHAT_DATABASE_V1]broken",compactedUpToOrder=100),
            originals
        )
        assertEquals(0,corruptedSource.preservedDatabaseUpToOrder)
        assertEquals(110,corruptedSource.messages.size)
    }
    @Test fun ordinaryModelCompactionStillUsesItsSummaryAndOnlyTheUnsummarizedMessages() {
        val normal=session.copy(compactedSummary="Summary",compactedUpToOrder=1)
        val source=ChatContextArchivePolicy.summarySource(normal,rows)
        assertEquals("Summary",source.previousSummary);assertEquals(listOf(rows.last()),source.messages)
    }
    @Test fun databaseRecallGetsABoundedBudgetEvenWhenOptionalRecallWasDisabled() {
        assertTrue(ChatContextArchivePolicy.recallBudget(0,8000)>0)
        assertTrue(ChatContextArchivePolicy.recallBudget(0,8000)<=1000)
        assertEquals(64,ChatContextArchivePolicy.recallBudget(64,8000))
        assertTrue(ChatContextArchivePolicy.recallBudget(0,64)<=8)
    }
    @Test fun outgoingArchiveContextIsLabelledAsThisChatDatabaseRatherThanUserProfileMemory() {
        val wire=AgentEngine.buildWireHistory("System",summary,emptyList()).joinToString {it.content.orEmpty()}
        assertTrue(wire.contains("[БАЗА ЭТОГО ЧАТА]"))
        assertFalse(wire.contains("[СЖАТАЯ ПАМЯТЬ ПРЕДЫДУЩЕГО ДИАЛОГА]"))
    }
}
