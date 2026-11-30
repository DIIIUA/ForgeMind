package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import androidx.room.Room
import com.forgemind.app.agent.tasks.*
import com.forgemind.app.agent.team.*
import com.forgemind.app.data.archive.ArchiveSelection
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.ConversationBranching
import com.forgemind.app.data.model.ProviderConfig
import kotlinx.coroutines.runBlocking
import java.io.File

/** Explicit -e groupConversation true. Emulator only, synthetic in-memory DB, no network or tools. */
object GroupConversationScenario {
    fun run(test: Instrumentation) {
        val checks=mutableListOf<String>();var failure: Throwable?=null
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")) { "Emulator only" }
            runBlocking {
                val db=Room.inMemoryDatabaseBuilder(test.targetContext,ForgeMindDatabase::class.java)
                    .addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                val rootRun1="group-test-root-1";val rootRun2="group-test-root-2"
                val aliceRun1="group-test-alice-1";val aliceRun2="group-test-alice-2";val bobRun1="group-test-bob-1";val bobRun2="group-test-bob-2"
                try {
                    val groups=RoomGroupConversationStore(db);val workers=RoomAgentTeamStore(db)
                    val plans=TaskPlanRepository(RoomTaskPlanStorage(db))
                    db.sessionDao().upsert(ChatSessionEntity("source","Unrelated source"))
                    db.messageDao().upsert(ChatMessageEntity("private-source","source",0,"USER","DO_NOT_SHARE_SOURCE_HISTORY"))
                    val members=listOf(GroupParticipant("alice","Reviewer","test","model-a"),GroupParticipant("bob","Critic","test","model-b"))
                    val root=groups.create("source",members,"Synthetic group")
                    val initial=groups.load(root)!!
                    check(db.messageDao().getForSession(root).none { it.content.contains("DO_NOT_SHARE_SOURCE_HISTORY") })
                    checks+="create_group_does_not_copy_source_chat_history=PASS"
                    suspend fun turn(question: String,invocation: String,parent: String) {
                        db.messageDao().upsert(ChatMessageEntity(question,root,db.messageDao().getMaxOrderIndex(root)+1,"USER",question,parentMessageId=parent))
                        db.messageDao().upsert(ChatMessageEntity(invocation,root,db.messageDao().getMaxOrderIndex(root)+1,"ASSISTANT","Round",
                            toolName=GroupConversationPolicy.ROUND,excludedFromContext=true,parentMessageId=question))
                    }
                    turn("q1","invoke1",ConversationBranching.ROOT_KEY);plans.beginRun(root,rootRun1)
                    suspend fun call(member: GroupParticipant,invocation: String,run: String,workerRun: String,resume: String?=null): AgentTeamCall {
                        val state=groups.load(root)!!;val actual=state.participants.single { it.childSessionId==member.childSessionId }
                        val delta=groups.delta(state,actual)
                        return AgentTeamCall(AgentTeamRecord(groupId=state.groupId,parentSessionId=root,parentMessageId=invocation,parentRunId=run,
                            childSessionId=member.childSessionId,answerMessageId="answer:$workerRun",role=member.role,providerId=member.providerId,
                            modelId=member.modelId,createdAt=10,workerRunId=workerRun),"Synthetic group",ProviderConfig("test",modelId=member.modelId),
                            "Synthetic system","Respond to owner",resumeFromAnswerId=resume,groupRevision=state.revision,
                            sharedRows=delta.rows,sharedThroughMessageId=delta.throughMessageId)
                    }
                    val alice=workers.create(call(members[0],"invoke1",rootRun1,aliceRun1))
                    check(groups.load(root)!!.participants[0].started)
                    check(groups.load(root)!!.participants[0].seenThroughMessageId=="invoke1")
                    check(db.messageDao().getForSession("alice").any { it.content.contains("q1") })
                    checks+="child_shared_input_and_cursor_commit_together=PASS"
                    val answer="Ответ🚀".repeat(100_000)+"ANSWER_END  \n"
                    val thought="PRIVATE_THINKING🧠".repeat(60_000)+"THINKING_END"
                    val transcript=AgentTeamTranscript(answer,thought,finishReason="stop")
                    workers.finish(alice,AgentTeamOutcome.COMPLETED,transcript,null)
                    groups.publish(initial,"invoke1",rootRun1,members[0],AgentTeamResult(members[0].role,"alice",AgentTeamOutcome.COMPLETED,transcript,persisted=true))
                    val peerDelta=groups.delta(groups.load(root)!!,members[1])
                    check(peerDelta.rows.any { it.content.endsWith("ANSWER_END  \n") })
                    check(peerDelta.rows.flatMap(GroupConversationPolicy::referenceParts).none { it.contains("PRIVATE_THINKING") })
                    check(db.messageDao().getMessage("alice",alice.record.answerMessageId)!!.thinking==thought)
                    checks+="full_peer_answer_shared_but_private_thinking_not_in_reference_input=PASS"
                    val bob=workers.create(call(members[1],"invoke1",rootRun1,bobRun1))
                    val critic=AgentTeamTranscript("Critic answer",finishReason="stop")
                    workers.finish(bob,AgentTeamOutcome.COMPLETED,critic,null)
                    groups.publish(initial,"invoke1",rootRun1,members[1],AgentTeamResult(members[1].role,"bob",AgentTeamOutcome.COMPLETED,critic,persisted=true))
                    plans.finish(root,rootRun1,TaskRunStatus.COMPLETED)
                    val path=ConversationBranching.resolve(db.messageDao().getForSession(root),db.sessionDao().getById(root)!!.branchSelectionsJson).activeMessages
                    turn("q2","invoke2",path.last().id);plans.beginRun(root,rootRun2)
                    val secondDelta=groups.delta(groups.load(root)!!,members[0])
                    check(secondDelta.rows.any { it.id=="q2" } && secondDelta.rows.any { it.content.contains("Critic answer") })
                    check(secondDelta.rows.none { it.id=="q1" || it.toolCallId=="alice" })
                    val again=workers.create(call(members[0],"invoke2",rootRun2,aliceRun2,alice.record.answerMessageId))
                    check(again.record.childSessionId==alice.record.childSessionId)
                    check(db.messageDao().getMessage("alice",alice.record.answerMessageId)!!.content==answer)
                    checks+="next_round_reuses_child_and_reads_only_unseen_peer_messages=PASS"
                    var rejected=false
                    try { workers.finish(alice,AgentTeamOutcome.STOPPED,AgentTeamTranscript("SHOULD_NOT_OVERWRITE"),"Old cleanup") }
                    catch(_: AgentTeamSuperseded) { rejected=true }
                    check(rejected && TaskProcessIdentity.isLive(aliceRun2,plans.processId))
                    check(ArchiveSelection.record(db.messageDao().getMessage("alice",AgentTeamPolicy.metadataId("alice"))!!)!!.workerRunId==aliceRun2)
                    check(db.messageDao().getMessage("alice",alice.record.answerMessageId)!!.content==answer)
                    checks+="old_run_teardown_cannot_change_new_worker_record_or_live_identity=PASS"
                    val bobRows=db.messageDao().getForSession("bob")
                    val bobMeta=db.messageDao().getMessage("bob",AgentTeamPolicy.metadataId("bob"))!!
                    val attempted=call(members[1],"invoke2",rootRun2,bobRun2,bob.record.answerMessageId)
                    groups.leave(root,initial.revision)
                    check(runCatching { workers.create(attempted) }.isFailure)
                    check(db.messageDao().getForSession("bob")==bobRows)
                    check(db.messageDao().getMessage("bob",AgentTeamPolicy.metadataId("bob"))==bobMeta)
                    check(!TaskProcessIdentity.isLive(bobRun2,plans.processId))
                    checks+="failed_group_ack_rolls_back_child_input_metadata_and_task=PASS"
                    db.sessionDao().deleteById("alice")
                    check(runCatching { workers.finish(again,AgentTeamOutcome.STOPPED,AgentTeamTranscript("partial"),null) }.exceptionOrNull() is AgentTeamChatDeleted)
                    check(db.sessionDao().getById("alice")==null)
                    checks+="deleted_child_is_not_resurrected_by_final_checkpoint=PASS"
                    check(groups.load(root)!!.enabled==false && groups.load(root)!!.participants.size==2)
                    check(db.messageDao().getForSession(root).any { it.content.endsWith("ANSWER_END  \n") && it.thinking==thought })
                    checks+="leave_group_keeps_lossless_root_answers_and_participant_roster=PASS"
                } finally {
                    listOf(rootRun1,rootRun2,aliceRun1,aliceRun2,bobRun1,bobRun2).forEach(TaskProcessIdentity::deactivate)
                    db.close()
                }
            }
        } catch(error: Throwable) { failure=error }
        val report=checks.joinToString("\n")+(failure?.let { "\nFAIL: "+it.stackTraceToString() } ?: "\nALL_PASS")
        File(test.targetContext.filesDir,"group-conversation-report.txt").writeText(report)
        test.finish(if(failure==null) Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply { putString("stream",report) })
    }
}
