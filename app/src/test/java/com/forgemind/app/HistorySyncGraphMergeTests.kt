package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID
import java.util.concurrent.CancellationException

class HistorySyncGraphMergeTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private val chatKey=HistorySyncRecordKey("sessions","s")
    private val messageKey=HistorySyncRecordKey("messages","m")
    private fun chat()=ChatSessionEntity("s","Chat",createdAt=1,updatedAt=1)
    private fun message(id:String="m",text:String="BODY_END",parent:String?=null)=ChatMessageEntity(id,"s",0,"ASSISTANT",text,"THINK_END",parentMessageId=parent,createdAt=1)
    private fun snapshot(block:(ArchiveRecordSink)->Unit)=HistorySyncSnapshot.capture(workspace,temp.root,capture=block)
    private fun choices(plan:HistorySyncGraphMerge,side:HistorySyncSide)=plan.conflicts.associate{it.key to side}
    private fun invalid(plan:HistorySyncGraphMerge,choices:Map<HistorySyncRecordKey,HistorySyncSide>) {
        try{plan.requireValid(plan.plan(choices));fail()}catch(_:HistorySyncGraphInvalid){}
    }
    @Test fun singletonSelfParentKeepsAReviewableConflictWithNoRelatedRecord() {
        snapshot{it.session(chat());it.message(message())}.use{base->
            snapshot{it.session(chat());it.message(message(parent="m"))}.use{local->
                snapshot{it.session(chat());it.message(message())}.use{remote->
                    val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote);val conflict=graph.conflicts.single()
                    assertEquals(messageKey,conflict.key);assertEquals(HistorySyncConflictReason.HIERARCHY,conflict.reason);assertTrue(conflict.related.isEmpty())
                    invalid(graph,mapOf(messageKey to HistorySyncSide.LOCAL));graph.requireValid(graph.plan(mapOf(messageKey to HistorySyncSide.REMOTE)))
                }
            }
        }
    }
    @Test fun parentDeletionVersusNewChildCreatesAnExplicitReviewForBothOriginalRecords() {
        snapshot{it.session(chat())}.use{base->snapshot{it.session(chat());it.message(message())}.use{local->snapshot{}.use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote)
            assertEquals(setOf(chatKey,messageKey),graph.conflicts.map{it.key}.toSet())
            assertTrue(graph.conflicts.all{it.reason==HistorySyncConflictReason.DEPENDENCY})
            assertTrue(graph.plan().conflicts.isNotEmpty())
            val keep=graph.plan(choices(graph,HistorySyncSide.LOCAL));graph.requireValid(keep)
            HistorySyncSnapshot.merge(temp.root,local,remote,keep).use{assertEquals("BODY_END",it.get(ArchiveKind.Messages,"m")!!.content)}
            val remove=graph.plan(choices(graph,HistorySyncSide.REMOTE));graph.requireValid(remove);assertTrue(remove.rows.isEmpty())
            invalid(graph,mapOf(chatKey to HistorySyncSide.REMOTE,messageKey to HistorySyncSide.LOCAL))
        }}}
    }
    @Test fun changedChildAndDeletedParentExpandTheExistingDirectRowConflict() {
        snapshot{it.session(chat());it.message(message())}.use{base->snapshot{it.session(chat());it.message(message(text="EDITED_END"))}.use{local->snapshot{}.use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote)
            assertEquals(HistorySyncConflictReason.ROW,graph.conflicts.single{it.key==messageKey}.reason)
            assertEquals(HistorySyncConflictReason.DEPENDENCY,graph.conflicts.single{it.key==chatKey}.reason)
            graph.requireValid(graph.plan(choices(graph,HistorySyncSide.LOCAL)))
        }}}
    }
    @Test fun aBodyConflictDoesNotPullInUnrelatedMessagesOrTheEntireChat() {
        snapshot{it.session(chat());it.message(message())}.use{base->snapshot{it.session(chat());it.message(message(text="LOCAL"))}.use{local->
            snapshot{it.session(chat());it.message(message(text="REMOTE"));it.message(message("new","INDEPENDENT_END"))}.use{remote->
                val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote)
                assertEquals(listOf(messageKey),graph.conflicts.map{it.key});assertTrue(graph.conflicts.single().related.isEmpty())
                val plan=graph.plan(choices(graph,HistorySyncSide.LOCAL));graph.requireValid(plan)
                HistorySyncSnapshot.merge(temp.root,local,remote,plan).use{assertEquals("INDEPENDENT_END",it.get(ArchiveKind.Messages,"new")!!.content)}
            }
        }}
    }
    @Test fun independentEditsInsideTheSameChatStillMergeAutomatically() {
        fun rows(a:String,b:String)=snapshot{it.session(chat());it.message(message(text=a));it.message(message("second",b))}
        rows("A","B").use{base->rows("A_LOCAL","B").use{local->rows("A","B_REMOTE").use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote);assertTrue(graph.conflicts.isEmpty())
            graph.requireValid(graph.plan());HistorySyncSnapshot.merge(temp.root,local,remote,graph.plan()).use{
                assertEquals("A_LOCAL",it.get(ArchiveKind.Messages,"m")!!.content);assertEquals("B_REMOTE",it.get(ArchiveKind.Messages,"second")!!.content)}
        }}}
    }
    @Test fun independentlyValidFolderMovesThatCombineIntoACycleRequireReview() {
        fun folders(a:String?,b:String?)=snapshot{it.folder(ChatFolderEntity("a","A",parentId=a,createdAt=1));it.folder(ChatFolderEntity("b","B",parentId=b,createdAt=1))}
        folders(null,null).use{base->folders("b",null).use{local->folders(null,"a").use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote);assertEquals(setOf("a","b"),graph.conflicts.map{it.key.id}.toSet())
            assertTrue(graph.conflicts.all{it.reason==HistorySyncConflictReason.HIERARCHY})
            graph.requireValid(graph.plan(choices(graph,HistorySyncSide.LOCAL)));graph.requireValid(graph.plan(choices(graph,HistorySyncSide.REMOTE)))
            invalid(graph,mapOf(HistorySyncRecordKey("folders","a") to HistorySyncSide.LOCAL,HistorySyncRecordKey("folders","b") to HistorySyncSide.REMOTE))
        }}}
    }
    @Test fun combinedFolderDepthIncludesUnchangedContextWithoutAuthorizingItsReplacement() {
        fun folders(a:String?,b:String?,c:String?)=snapshot{it.folder(ChatFolderEntity("a","A",parentId=a,createdAt=1));it.folder(ChatFolderEntity("b","B",parentId=b,createdAt=1))
            it.folder(ChatFolderEntity("c","C",parentId=c,createdAt=1));it.folder(ChatFolderEntity("d","D",createdAt=1))}
        folders(null,null,null).use{base->folders("b","c",null).use{local->folders(null,null,"d").use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote)
            assertEquals(setOf("a","b","c"),graph.conflicts.map{it.key.id}.toSet());val context=HistorySyncRecordKey("folders","d")
            assertTrue(graph.conflicts.any{context in it.related});graph.requireValid(graph.plan(choices(graph,HistorySyncSide.LOCAL)))
            try{graph.plan(choices(graph,HistorySyncSide.LOCAL)+(context to HistorySyncSide.REMOTE));fail()}catch(_:IllegalArgumentException){}
        }}}
    }
    @Test fun chatMemoryConflictNeverPullsTheGlobalUserProfileIntoTheReview() {
        val global=MemoryNoteEntity("g","GLOBAL","@user-profile",title="Owner",content="GLOBAL_ONLY",searchText="owner",createdAt=1)
        val note=MemoryNoteEntity("n","CHAT","s",chatId="s",title="Chat",content="CHAT_ONLY",searchText="chat",createdAt=1)
        snapshot{it.session(chat());it.note(global)}.use{base->snapshot{it.session(chat());it.note(global);it.note(note)}.use{local->snapshot{it.note(global)}.use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote);assertEquals(setOf("s","n"),graph.conflicts.map{it.key.id}.toSet())
            val plan=graph.plan(choices(graph,HistorySyncSide.LOCAL));graph.requireValid(plan)
            HistorySyncSnapshot.merge(temp.root,local,remote,plan).use{assertEquals(global,it.get(ArchiveKind.Notes,"g"));assertEquals("s",it.get(ArchiveKind.Notes,"n")!!.chatId)}
        }}}
    }
    @Test fun newProposalAgainstARemotelyDeletedNoteReviewsTheTargetAndTheProposalTogether() {
        val note=MemoryNoteEntity("n","CHAT","s",chatId="s",title="Chat",content="Old",searchText="chat",createdAt=1)
        val proposal=MemoryProposalEntity("p","s","update","CHAT","s","n",1,title="Change",content="New",createdAt=1)
        snapshot{it.session(chat());it.note(note)}.use{base->snapshot{it.session(chat());it.note(note);it.proposal(proposal)}.use{local->snapshot{it.session(chat())}.use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote);assertEquals(setOf("n","p"),graph.conflicts.map{it.key.id}.toSet())
            graph.requireValid(graph.plan(choices(graph,HistorySyncSide.LOCAL)));graph.requireValid(graph.plan(choices(graph,HistorySyncSide.REMOTE)))
        }}}
    }
    @Test fun excessMergedScheduleCapacityRequiresExplicitOriginalRecordChoices() {
        fun schedules(prefix:String,count:Int)=snapshot{sink->sink.session(chat());repeat(count){i->val id=prefix+i
            sink.schedule(ScheduledPrompt(id,"s",id,"No automatic execution","once","2099-01-01T00:00:00Z","UTC",enabled=false))}}
        schedules("",0).use{base->schedules("l",100).use{local->schedules("r",100).use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote);assertEquals(200,graph.conflicts.size)
            assertTrue(graph.conflicts.all{it.reason==HistorySyncConflictReason.CAPACITY && it.key.kind=="schedules"})
            graph.requireValid(graph.plan(choices(graph,HistorySyncSide.LOCAL)));graph.requireValid(graph.plan(choices(graph,HistorySyncSide.REMOTE)))
            invalid(graph,graph.conflicts.associate{it.key to if(it.local!=null)HistorySyncSide.LOCAL else HistorySyncSide.REMOTE})
        }}}
    }
    @Test fun ordinaryWholeSubtreeDeletionStillPropagatesWithoutResurrectionOrReview() {
        snapshot{it.session(chat());it.message(message())}.use{base->snapshot{it.session(chat());it.message(message())}.use{local->snapshot{}.use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote);assertTrue(graph.conflicts.isEmpty())
            assertTrue(graph.plan().rows.isEmpty());graph.requireValid(graph.plan())
        }}}
    }
    @Test fun independentlyValidMessageReparentsCannotSilentlyCreateACycle() {
        fun rows(a:String?,b:String?)=snapshot{it.session(chat());it.message(message("a",parent=a));it.message(message("b",parent=b))}
        rows(null,null).use{base->rows("b",null).use{local->rows(null,"a").use{remote->
            val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote);assertEquals(setOf("a","b"),graph.conflicts.map{it.key.id}.toSet())
            graph.requireValid(graph.plan(choices(graph,HistorySyncSide.LOCAL)));graph.requireValid(graph.plan(choices(graph,HistorySyncSide.REMOTE)))
            invalid(graph,mapOf(HistorySyncRecordKey("messages","a") to HistorySyncSide.LOCAL,HistorySyncRecordKey("messages","b") to HistorySyncSide.REMOTE))
        }}}
    }
    @Test fun cancellationStopsPotentialConstraintExpansionWithoutTouchingEitherSnapshot() {
        snapshot{it.session(chat())}.use{local->snapshot{}.use{remote->val fingerprint=local.fingerprint()
            try{HistorySyncGraphMerge.prepare(emptyMap(),local,remote){throw CancellationException()};fail()}catch(_:CancellationException){}
            assertEquals(fingerprint,local.fingerprint());assertTrue(remote.index().isEmpty())
        }}
    }
}
