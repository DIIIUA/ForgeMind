package com.forgemind.app

import com.forgemind.app.agent.team.*
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.sync.*
import com.forgemind.app.data.usage.UsageAttemptRecord
import com.forgemind.app.scheduling.ScheduledPrompt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID
import java.util.concurrent.CancellationException

class HistorySyncGraphTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private fun snapshot(block:(ArchiveRecordSink)->Unit)=HistorySyncSnapshot.capture(workspace,temp.root,capture=block)
    private fun chat(id:String="s")=ChatSessionEntity(id,id,createdAt=1,updatedAt=1)
    private fun message(id:String="m",chat:String="s",parent:String?=null)=ChatMessageEntity(id,chat,0,"ASSISTANT","BODY_END","THINK_END",parentMessageId=parent,createdAt=1)
    private fun note(id:String="n",chat:String="s")=MemoryNoteEntity(id,"CHAT",chat,chatId=chat,title="Note",content="PRIVATE_NOTE",searchText="note",createdAt=1)
    private fun task(id:String)=ScheduledPrompt(id,"s",id,"Do not execute","once","2099-01-01T00:00:00Z","UTC",enabled=false)
    private fun invalid(block:(ArchiveRecordSink)->Unit) {
        snapshot(block).use{try{HistorySyncGraph.capture(it).requireValid();fail()}catch(_:HistorySyncGraphInvalid){}}
    }
    @Test fun allRequiredChatReferencesFailBeforeAnyDatabaseWrite() {
        invalid{it.message(message())}
        invalid{it.checkpoint(CompactionCheckpointEntity("cp","s","old",0,0,"new",1,createdAt=1))}
        invalid{it.note(note())}
        invalid{it.proposal(MemoryProposalEntity("p","s","create","GLOBAL","@user-profile",title="Owner",content="Fact",createdAt=1))}
        invalid{it.schedule(task("t"))}
        invalid{it.snapshot(FileSnapshotEntity("f","s","m","internal","x",false,null,"new","diff",createdAt=1))}
    }
    @Test fun assignedAssistantsAndFoldersMustExistButHistoricalMessageProfilesMayBeGone() {
        invalid{it.session(chat().copy(assistantId="gone"))}
        invalid{it.session(chat().copy(folderId="gone"))}
        snapshot{it.session(chat());it.message(message().copy(assistantId="gone"))}.use{HistorySyncGraph.capture(it).requireValid()}
    }
    @Test fun chatAndGlobalMemoryRemainSeparateAndAProposalCannotTargetAnotherChat() {
        invalid{it.session(chat());it.session(chat("other"));it.note(note(chat="other"))
            it.proposal(MemoryProposalEntity("p","s","update","CHAT","s","n",1,title="Change",content="No scope transfer",createdAt=1))}
        snapshot{it.session(chat());it.note(note());it.note(note("g").copy(scopeType="GLOBAL",scopeKey="@user-profile",chatId=null))}
            .use{HistorySyncGraph.capture(it).requireValid()}
    }
    @Test fun missingProposalTargetsAreRequiredByTheActualForeignKey() {
        invalid{it.session(chat());it.proposal(MemoryProposalEntity("p","s","delete","CHAT","s","missing",1,
            title="Delete",content="Old text",createdAt=1))}
    }
    @Test fun legacyFolderAndAssistantMemoryDoesNotRecreateDeletedOwners() {
        snapshot{sink->sink.session(chat())
            for(type in listOf("LEGACY_FOLDER","LEGACY_ASSISTANT")) {
                sink.note(note(type).copy(scopeType=type,scopeKey="deleted",chatId=null))
                sink.proposal(MemoryProposalEntity("p-"+type,"s","create",type,"deleted",title="Review",content="Retained",createdAt=1))
            }
        }.use{HistorySyncGraph.capture(it).requireValid()}
    }
    @Test fun oldAndCanonicalGlobalProfileKeysRemainCompatibleWithoutBecomingChatMemory() {
        snapshot{it.session(chat());it.note(note().copy(scopeType="GLOBAL",scopeKey="@user-profile",chatId=null))
            it.proposal(MemoryProposalEntity("p","s","update","GLOBAL","","n",1,title="Owner",content="Owner fact",createdAt=1))}
            .use{HistorySyncGraph.capture(it).requireValid()}
    }
    @Test fun historicalMissingBranchParentsStayLegalButPresentCrossChatParentsDoNot() {
        snapshot{it.session(chat());it.message(message(parent="already-deleted"))}.use{HistorySyncGraph.capture(it).requireValid()}
        invalid{it.session(chat());it.session(chat("other"));it.message(message("parent","other"));it.message(message(parent="parent"))}
    }
    @Test fun branchSelectionsAndSnapshotReferencesCannotPointIntoAnotherChat() {
        invalid{it.session(chat().copy(branchSelectionsJson="{\"__root__\":\"foreign\"}"));it.session(chat("other"));it.message(message("foreign","other"))}
        invalid{it.session(chat());it.session(chat("other"));it.message(message("foreign","other"))
            it.snapshot(FileSnapshotEntity("f","s","foreign","internal","x",false,null,"new","diff",createdAt=1))}
        snapshot{it.session(chat());it.snapshot(FileSnapshotEntity("f","s","","internal","x",false,null,"new","diff",createdAt=1))}
            .use{HistorySyncGraph.capture(it).requireValid()}
    }
    @Test fun deepConversationChainsUseIterativeTraversalAndCyclesAreRejected() {
        snapshot{sink->sink.session(chat());repeat(20050){n->sink.message(message("m"+n,parent=if(n==0)null else "m"+(n-1)))}}
            .use{HistorySyncGraph.capture(it).requireValid()}
        invalid{it.session(chat());it.message(message("a",parent="b"));it.message(message("b",parent="a"))}
    }
    @Test fun folderCyclesAndExcessDepthFailButThreeLevelsRemainValid() {
        invalid{it.folder(ChatFolderEntity("a","A",parentId="b"));it.folder(ChatFolderEntity("b","B",parentId="a"))}
        invalid{sink->repeat(4){n->sink.folder(ChatFolderEntity("f"+n,"F",parentId=if(n==0)null else "f"+(n-1)))}}
        snapshot{sink->repeat(3){n->sink.folder(ChatFolderEntity("f"+n,"F",parentId=if(n==0)null else "f"+(n-1)))}}
            .use{HistorySyncGraph.capture(it).requireValid()}
    }
    @Test fun scheduleCapacityIsCheckedWithoutRunningOrEnablingAnyTask() {
        snapshot{sink->sink.session(chat());repeat(100){sink.schedule(task("t"+it))}}.use{HistorySyncGraph.capture(it).requireValid()}
        invalid{sink->sink.session(chat());repeat(101){sink.schedule(task("t"+it))}}
    }
    @Test fun unknownGroupMetadataAndUsageForDeletedChatsAreRetainedAsData() {
        snapshot{sink->sink.session(chat());sink.message(ChatMessageEntity(GroupConversationPolicy.rowId("s"),"s",0,"SYSTEM",
            content="{\"version\":99,\"future\":\"KEEP_END\"}",toolName=GroupConversationPolicy.TOOL,parentMessageId="group-detached:s",createdAt=1))
            sink.usage(UsageAttemptRecord("u",sessionId="deleted",messageId="gone",startedAt=1,outcome="SUCCEEDED"))
        }.use{HistorySyncGraph.capture(it).requireValid();assertTrue(it.get(ArchiveKind.Messages,GroupConversationPolicy.rowId("s"))!!.content.contains("KEEP_END"))}
    }
    @Test fun cancellationInterruptsGraphCaptureAndValidationWithoutChangingRows() {
        snapshot{it.session(chat());it.message(message())}.use{snapshot->
            val fingerprint=snapshot.fingerprint()
            try{HistorySyncGraph.capture(snapshot){throw CancellationException()};fail()}catch(_:CancellationException){}
            val graph=HistorySyncGraph.capture(snapshot)
            try{graph.requireValid{throw CancellationException()};fail()}catch(_:CancellationException){}
            assertEquals(fingerprint,snapshot.fingerprint())
        }
    }
    @Test fun everyKnowledgeScopeRequiresItsActualOwnerAndGlobalDocumentsDoNotRequireAChat() {
        val hash=KnowledgePolicy.hash("x");val id="d".repeat(32)
        fun document(type:String,owner:String)=KnowledgeArchiveDocument(KnowledgeDocumentEntity(id,type,owner,
            chatId=if(type=="CHAT")owner else null,folderId=if(type=="FOLDER")owner else null,assistantId=if(type=="ASSISTANT")owner else null,
            title="Document",sourceName="x.txt",sourceRef="synthetic",sourceHash=hash,textHash=hash,sourceBytes=1,textChars=1,chunkCount=1,createdAt=1),
            KnowledgePolicy.chunks(id,"Document","x"))
        for(type in listOf("CHAT","FOLDER","ASSISTANT"))invalid{it.knowledge(document(type,"missing"))}
        snapshot{it.knowledge(document("GLOBAL",""))}.use{HistorySyncGraph.capture(it).requireValid()}
    }
    @Test fun recognizedGroupCursorsCannotReferToAnExistingMessageOfAnotherChat() {
        val state=GroupConversationState(sessionId="s",groupId="g",participants=listOf(
            GroupParticipant("child1","One","synthetic","model",started=true,seenThroughMessageId="foreign"),
            GroupParticipant("child2","Two","synthetic","model")))
        invalid{it.session(chat());it.session(chat("other"));it.message(message("foreign","other"));it.message(GroupConversationPolicy.row(state,1))}
    }
    @Test fun selectiveChildHistoryMayOmitItsParentButExistingWorkerReferencesKeepTheirOwnership() {
        val record=AgentTeamRecord(groupId="g",parentSessionId="parent",parentMessageId="question",parentRunId="run",
            childSessionId="child",answerMessageId="answer",role="Review",providerId="synthetic",modelId="model",createdAt=1)
        val row=ChatMessageEntity(AgentTeamPolicy.metadataId("child"),"child",0,"SYSTEM",
            content=AgentTeamPolicy.json.encodeToString(AgentTeamRecord.serializer(),record),toolCallId="parent",toolName=AgentTeamPolicy.RECORD_TOOL,createdAt=1)
        snapshot{it.session(chat("child"));it.message(row)}.use{HistorySyncGraph.capture(it).requireValid()}
        invalid{it.session(chat("child"));it.session(chat("other"));it.message(message("question","other"));it.message(row)}
    }
}
