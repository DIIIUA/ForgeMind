package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.db.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

/** Real merge/codec/crypto/HTTP, with isolated in-memory native-transaction and cursor adapters. */
class HistorySyncEngineTests {
    @get:Rule val temp=TemporaryFolder()
    private inner class Local(val workspace:String,val root:File):HistorySyncLocalTarget {
        val sessions=linkedMapOf<String,ChatSessionEntity>();val messages=linkedMapOf<String,ChatMessageEntity>()
        var applies=0;var validationFails=false
        private val lock=Any()
        fun chat(id:String,title:String=id)=synchronized(lock){sessions[id]=ChatSessionEntity(id,title,createdAt=1,updatedAt=1)}
        fun message(id:String,session:String,body:String)=synchronized(lock){messages[id]=ChatMessageEntity(id,session,0,"ASSISTANT",body,"THINK_END",createdAt=1)}
        fun removeMessage(id:String)=synchronized(lock){messages.remove(id)}
        fun removeChat(id:String)=synchronized(lock){sessions.remove(id);messages.entries.removeAll{it.value.sessionId==id}}
        fun reparent(id:String,parent:String)=synchronized(lock){messages[id]=messages.getValue(id).copy(parentMessageId=parent)}
        private fun snapshot()=HistorySyncSnapshot.capture(workspace,root){sink->sessions.values.forEach(sink::session);messages.values.forEach(sink::message)}
        override suspend fun capture()=synchronized(lock){snapshot()}
        override suspend fun validate(merged:HistorySyncSnapshot) {
            check(!validationFails)
            val ids=merged.ids(ArchiveKind.Sessions);check(merged.rows(ArchiveKind.Messages).all{it.sessionId in ids})
        }
        override suspend fun apply(expectedFingerprint:String,merged:HistorySyncSnapshot)=synchronized(lock) {
            snapshot().use{check(it.fingerprint()==expectedFingerprint){"Concurrent native edit"}}
            sessions.clear();sessions.putAll(merged.rows(ArchiveKind.Sessions).associateBy{it.id})
            messages.clear();messages.putAll(merged.rows(ArchiveKind.Messages).associateBy{it.id});applies++;Unit
        }
    }
    private inner class Cursor(val workspace:String,val root:File):HistorySyncCursor {
        var revision:HistorySyncRevisionRef?=null;var base:File?=null;var retained=0;var commits=0;var failCommit=false
        override suspend fun load()=revision?.let{HistorySyncBase(it,HistorySyncSnapshot.read(checkNotNull(base),root,workspace))}
        override suspend fun retainLocalSnapshot(plainSnapshot:File) {
            // Fixture only: the real file cursor encrypts these preimages and is tested separately.
            plainSnapshot.copyTo(File(root,"fixture-before-${UUID.randomUUID()}.zip"));retained++
        }
        override suspend fun commit(revision:HistorySyncRevisionRef,plainSnapshot:File) {
            if(failCommit){failCommit=false;throw IOException("Synthetic cursor interruption")}
            val next=File(root,"fixture-base-${UUID.randomUUID()}.zip");plainSnapshot.copyTo(next)
            this.revision=revision;base=next;commits++
        }
    }
    private inner class Client(private val remote:SyncTestRemote) {
        val root=temp.newFolder();val local=Local(remote.workspace,root);val cursor=Cursor(remote.workspace,root)
        val key=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
        val protocol=remote.protocol(root,key)
        var reviewHandler:suspend (String,List<HistorySyncConflict>,HistorySyncSnapshot,HistorySyncSnapshot)->Unit={_,_,_,_->}
        val engine get()=HistorySyncEngine(remote.workspace,protocol,local,cursor,root,review=reviewHandler)
    }
    @Test fun singletonSelfParentIsSavedForOwnerReviewAndHealthyChoiceRestoresBeforePublication()=runBlocking<Unit> {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                a.local.chat("s");a.local.message("m","s","FULL_BODY_END");a.engine.synchronize();b.engine.synchronize()
                b.local.reparent("m","m")
                val root=temp.newFolder();val scratch=temp.newFolder()
                val store=HistorySyncReviewStore(root,scratch,HistorySyncReviewScope("a".repeat(64),remote.workspace,"b".repeat(64),1),{})
                b.reviewHandler={token,conflicts,left,right->store.save(token,conflicts,left,right,b.key);Unit}
                val head=b.protocol.current();val old=b.cursor.revision;val writes=b.local.applies;val retained=b.cursor.retained
                try{b.engine.synchronize();fail()}catch(_:HistorySyncConflicts){}
                assertEquals(head,b.protocol.current());assertEquals(old,b.cursor.revision);assertEquals(writes,b.local.applies);assertEquals(retained,b.cursor.retained)
                val review=checkNotNull(store.current(b.key));val conflict=review.conflicts.single()
                assertEquals(HistorySyncConflictReason.HIERARCHY,conflict.reason);assertTrue(conflict.related.isEmpty())
                store.open(review,b.key).use{reader->assertEquals("FULL_BODY_END",reader.page(conflict.key,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT).text)
                    assertEquals("THINK_END",reader.page(conflict.key,HistorySyncSide.REMOTE,HistorySyncReviewSection.THINKING).text)}
                b.engine.synchronize(store.resolution(store.decisions(review,mapOf(conflict.key to HistorySyncSide.REMOTE),b.key),b.key))
                assertNull(b.local.messages.getValue("m").parentMessageId);assertEquals(a.local.messages,b.local.messages)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun twoDevicesActuallyExchangeIndependentChatsAndFullResponseTails()=runBlocking {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                val body="Приватный полный ответ🙂".repeat(30000)+"RESPONSE_END"
                a.local.chat("a");a.local.message("ma","a",body);a.engine.synchronize()
                b.local.chat("b");b.local.message("mb","b","SECOND_END");b.engine.synchronize();a.engine.synchronize()
                assertEquals(setOf("a","b"),a.local.sessions.keys);assertEquals(a.local.sessions,b.local.sessions)
                assertEquals(body,b.local.messages.getValue("ma").content);assertEquals(a.local.messages,b.local.messages)
                assertEquals(a.cursor.revision,b.cursor.revision)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun deletionPropagatesOnlyFromTheCommonBaseAndDoesNotResurrectOnRetry()=runBlocking {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {a.local.chat("s");a.local.message("m","s","Original");a.engine.synchronize();b.engine.synchronize()
                a.local.removeMessage("m");a.engine.synchronize();b.engine.synchronize();assertFalse("m" in b.local.messages)
                val generation=b.cursor.revision!!.generation;val result=b.engine.synchronize()
                assertFalse(result.published);assertEquals(generation,result.revision.generation);assertFalse("m" in b.local.messages)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun concurrentEditsRequireReviewAndNeverAdvanceTheCursorOrOverwriteLocalData()=runBlocking {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {a.local.chat("s");a.local.message("m","s","Base");a.engine.synchronize();b.engine.synchronize()
                a.local.message("m","s","Device A");b.local.message("m","s","Device B");a.engine.synchronize()
                val previous=b.cursor.revision
                val conflict=try{b.engine.synchronize();error("Expected conflict")}catch(e:HistorySyncConflicts){e}
                assertEquals(previous,b.cursor.revision);assertEquals("Device B",b.local.messages.getValue("m").content)
                val resolution=HistorySyncResolution(conflict.previewToken,mapOf(HistorySyncRecordKey("messages","m") to HistorySyncSide.REMOTE))
                b.engine.synchronize(resolution);assertEquals("Device A",b.local.messages.getValue("m").content)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun staleConflictReviewCannotBeReusedAfterAnotherLocalEdit()=runBlocking {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try{a.local.chat("s");a.local.message("m","s","Base");a.engine.synchronize();b.engine.synchronize()
                a.local.message("m","s","A");b.local.message("m","s","B");a.engine.synchronize()
                val conflict=try{b.engine.synchronize();error("Expected conflict")}catch(e:HistorySyncConflicts){e}
                b.local.message("m","s","B NEW END")
                try{b.engine.synchronize(HistorySyncResolution(conflict.previewToken,mapOf(HistorySyncRecordKey("messages","m") to HistorySyncSide.REMOTE)));fail()}catch(_:HistorySyncStalePreview){}
                assertEquals("B NEW END",b.local.messages.getValue("m").content)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun localEditDuringRemotePublicationLeavesOldBaseForTheNextSafeMerge()=runBlocking {
        SyncTestRemote().use{remote->val a=Client(remote)
            try{a.local.chat("s");a.local.message("m","s","Before upload")
                remote.beforeHeadPut={a.local.message("new","s","NEW_LOCAL_END")}
                try{a.engine.synchronize();fail()}catch(_:IllegalStateException){}
                assertNull(a.cursor.revision);assertEquals("NEW_LOCAL_END",a.local.messages.getValue("new").content)
                assertNotNull(a.protocol.current());a.engine.synchronize()
                assertNotNull(a.cursor.revision);assertEquals("NEW_LOCAL_END",a.local.messages.getValue("new").content)
            }finally{a.key.close()}
        }
    }
    @Test fun crashAfterNativeApplyBeforeCursorCommitReconcilesWithoutExtraRemoteRevision()=runBlocking {
        SyncTestRemote().use{remote->val a=Client(remote)
            try{a.local.chat("s");a.local.message("m","s","COMMITTED_END");a.cursor.failCommit=true
                try{a.engine.synchronize();fail()}catch(_:IOException){}
                val published=checkNotNull(a.protocol.current());assertNull(a.cursor.revision)
                val result=a.engine.synchronize();assertFalse(result.published);assertEquals(published.pointer.current,result.revision)
                assertEquals("COMMITTED_END",a.local.messages.getValue("m").content);assertEquals(1,a.cursor.commits)
            }finally{a.key.close()}
        }
    }
    @Test fun missingRemoteHeadAfterAnEstablishedBaseDoesNotRecreateOrApplyAnEmptyWorkspace()=runBlocking {
        SyncTestRemote().use{remote->val a=Client(remote)
            try{a.local.chat("s");a.local.message("m","s","KEEP_END");a.engine.synchronize();val applies=a.local.applies
                synchronized(remote.objects){remote.objects.remove("index")}
                try{a.engine.synchronize();fail()}catch(_:IllegalStateException){}
                assertEquals(applies,a.local.applies);assertEquals("KEEP_END",a.local.messages.getValue("m").content)
            }finally{a.key.close()}
        }
    }
    @Test fun nativeGraphValidationFailurePrecedesRetentionPublicationAndApply()=runBlocking {
        SyncTestRemote().use{remote->val a=Client(remote)
            try{a.local.chat("s");a.local.validationFails=true
                try{a.engine.synchronize();fail()}catch(_:IllegalStateException){}
                assertEquals(0,a.cursor.retained);assertEquals(0,a.local.applies);assertNull(a.protocol.current())
            }finally{a.key.close()}
        }
    }
    @Test fun aPersistedOwnerChoiceActuallyReconcilesTwoDevicesAfterColdReviewReopen()=runBlocking<Unit> {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                a.local.chat("s");a.local.message("m","s","BASE");a.engine.synchronize();b.engine.synchronize()
                val local="Локальный🙂".repeat(10000)+"LOCAL_TAIL";val online="Удалённый🧠".repeat(10000)+"REMOTE_TAIL"
                a.local.message("m","s",online);b.local.message("m","s",local);a.engine.synchronize()
                val root=temp.newFolder();val scratch=temp.newFolder()
                val scope=HistorySyncReviewScope("a".repeat(64),remote.workspace,"b".repeat(64),1)
                fun store()=HistorySyncReviewStore(root,scratch,scope,{})
                b.reviewHandler={token,conflicts,left,right->store().save(token,conflicts,left,right,b.key);Unit}
                val before=b.local.applies
                try{b.engine.synchronize();fail()}catch(_:HistorySyncConflicts){}
                assertEquals(before,b.local.applies)
                val review=checkNotNull(store().current(b.key));val record=HistorySyncRecordKey("messages","m")
                store().open(review,b.key).use{reader->
                    val result=StringBuilder();var offset=0L
                    while(true){val page=reader.page(record,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT,offset)
                        result.append(page.text);offset=page.nextOffset?:break}
                    assertEquals(local,result.toString())
                    assertEquals("THINK_END",reader.page(record,HistorySyncSide.REMOTE,HistorySyncReviewSection.THINKING).text)
                }
                val choice=store().decisions(review,mapOf(record to HistorySyncSide.REMOTE),b.key)
                b.engine.synchronize(store().resolution(choice,b.key))
                assertEquals(online,b.local.messages.getValue("m").content);assertEquals(a.cursor.revision,b.cursor.revision)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun staleDecisionRebuildsBothVersionsBeforeRefusingAnyLocalOrRemoteWrite()=runBlocking<Unit> {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                a.local.chat("s");a.local.message("m","s","BASE");a.engine.synchronize();b.engine.synchronize()
                a.local.message("m","s","REMOTE");b.local.message("m","s","LOCAL");a.engine.synchronize()
                val root=temp.newFolder();val scratch=temp.newFolder()
                val store=HistorySyncReviewStore(root,scratch,HistorySyncReviewScope("a".repeat(64),remote.workspace,"b".repeat(64),1),{})
                b.reviewHandler={token,conflicts,left,right->store.save(token,conflicts,left,right,b.key);Unit}
                try{b.engine.synchronize();fail()}catch(_:HistorySyncConflicts){}
                val old=checkNotNull(store.current(b.key));val record=HistorySyncRecordKey("messages","m")
                val decision=store.decisions(old,mapOf(record to HistorySyncSide.REMOTE),b.key)
                val resolution=store.resolution(decision,b.key);val head=b.protocol.current();val cursor=b.cursor.revision
                val applies=b.local.applies;val retained=b.cursor.retained
                b.local.message("m","s","NEW_LOCAL_TAIL")
                try{b.engine.synchronize(resolution);fail()}catch(_:HistorySyncStalePreview){}
                assertEquals(applies,b.local.applies);assertEquals(retained,b.cursor.retained);assertEquals(cursor,b.cursor.revision)
                assertEquals(head,b.protocol.current());assertEquals("NEW_LOCAL_TAIL",b.local.messages.getValue("m").content)
                val fresh=checkNotNull(store.current(b.key));assertNotEquals(old.id,fresh.id)
                store.open(fresh,b.key).use{assertEquals("NEW_LOCAL_TAIL",it.page(record,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT).text)}
                try{store.resolution(decision,b.key);fail()}catch(_:HistorySyncStalePreview){}
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun comparisonStorageFailureStopsBeforeRetentionPublicationOrApply()=runBlocking<Unit> {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                a.local.chat("s");a.local.message("m","s","BASE");a.engine.synchronize();b.engine.synchronize()
                a.local.message("m","s","REMOTE");b.local.message("m","s","LOCAL");a.engine.synchronize()
                val head=b.protocol.current();val cursor=b.cursor.revision;val applies=b.local.applies;val retained=b.cursor.retained
                b.reviewHandler={_,_,_,_->throw IOException("synthetic comparison failure")}
                try{b.engine.synchronize();fail()}catch(_:IOException){}
                assertEquals(head,b.protocol.current());assertEquals(cursor,b.cursor.revision)
                assertEquals(applies,b.local.applies);assertEquals(retained,b.cursor.retained)
                assertEquals("LOCAL",b.local.messages.getValue("m").content)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun inconsistentChosenRecordsKeepBothVersionsAndDoNotPublishOrReplaceHistory()=runBlocking<Unit> {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                a.local.chat("s");a.local.message("m","s","BASE");a.engine.synchronize();b.engine.synchronize()
                a.local.message("m","s","REMOTE");b.local.message("m","s","LOCAL");a.engine.synchronize()
                var reviews=0;b.reviewHandler={_,_,left,right->
                    assertEquals("LOCAL",left.get(ArchiveKind.Messages,"m")!!.content)
                    assertEquals("REMOTE",right.get(ArchiveKind.Messages,"m")!!.content);reviews++}
                val conflict=try{b.engine.synchronize();error("Expected conflict")}catch(error:HistorySyncConflicts){error}
                val head=b.protocol.current();val cursor=b.cursor.revision;val applies=b.local.applies;val retained=b.cursor.retained
                b.local.validationFails=true
                try{b.engine.synchronize(HistorySyncResolution(conflict.previewToken,mapOf(HistorySyncRecordKey("messages","m") to HistorySyncSide.REMOTE)));fail()}
                catch(_:HistorySyncInvalidSelection){}
                assertEquals(2,reviews);assertEquals(head,b.protocol.current());assertEquals(cursor,b.cursor.revision)
                assertEquals(applies,b.local.applies);assertEquals(retained,b.cursor.retained)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun parentDeletionAndNewChildCanBeReviewedPersistedAndRestoredAcrossBothDevices()=runBlocking<Unit> {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                a.local.chat("s");a.engine.synchronize();b.engine.synchronize()
                a.local.removeChat("s");a.engine.synchronize();val body="Новая история🙂".repeat(5000)+"NEW_CHILD_END"
                b.local.message("m","s",body)
                val root=temp.newFolder();val scratch=temp.newFolder()
                fun store()=HistorySyncReviewStore(root,scratch,HistorySyncReviewScope("a".repeat(64),remote.workspace,"b".repeat(64),1),{})
                b.reviewHandler={token,conflicts,left,right->store().save(token,conflicts,left,right,b.key);Unit}
                val before=b.local.applies;val cursor=b.cursor.revision;val head=b.protocol.current()
                try{b.engine.synchronize();fail()}catch(_:HistorySyncConflicts){}
                assertEquals(before,b.local.applies);assertEquals(cursor,b.cursor.revision);assertEquals(head,b.protocol.current())
                val review=checkNotNull(store().current(b.key));assertEquals(setOf("s","m"),review.conflicts.map{it.key.id}.toSet())
                val choices=review.conflicts.associate{it.key to HistorySyncSide.LOCAL}
                val decision=store().decisions(review,choices,b.key)
                b.engine.synchronize(store().resolution(decision,b.key));a.engine.synchronize()
                assertEquals(body,a.local.messages.getValue("m").content);assertEquals(a.local.messages,b.local.messages)
                assertEquals(a.local.sessions,b.local.sessions);assertEquals(a.cursor.revision,b.cursor.revision)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun explicitDependencyDeletionRemovesTheNewChildOnlyAfterReviewAndRetainsItsEncryptedVersion()=runBlocking<Unit> {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                a.local.chat("s");a.engine.synchronize();b.engine.synchronize();a.local.removeChat("s");a.engine.synchronize()
                b.local.message("m","s","OWNER_DELETE_REVIEW_END")
                val root=temp.newFolder();val scratch=temp.newFolder()
                val store=HistorySyncReviewStore(root,scratch,HistorySyncReviewScope("a".repeat(64),remote.workspace,"b".repeat(64),1),{})
                b.reviewHandler={token,conflicts,left,right->store.save(token,conflicts,left,right,b.key);Unit}
                try{b.engine.synchronize();fail()}catch(_:HistorySyncConflicts){}
                val review=checkNotNull(store.current(b.key));val choices=review.conflicts.associate{it.key to HistorySyncSide.REMOTE}
                b.engine.synchronize(store.resolution(store.decisions(review,choices,b.key),b.key))
                assertTrue(b.local.sessions.isEmpty());assertTrue(b.local.messages.isEmpty())
                store.open(review,b.key).use{assertEquals("OWNER_DELETE_REVIEW_END",it.page(HistorySyncRecordKey("messages","m"),
                    HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT).text)}
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun inconsistentParentChildChoicesAreRefusedByTheRealGraphBeforePublicationOrApply()=runBlocking<Unit> {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                a.local.chat("s");a.engine.synchronize();b.engine.synchronize();a.local.removeChat("s");a.engine.synchronize()
                b.local.message("m","s","KEEP_LOCAL_END");var reviews=0;b.reviewHandler={_,_,_,_->reviews++}
                val conflict=try{b.engine.synchronize();error("Expected related review")}catch(error:HistorySyncConflicts){error}
                val head=b.protocol.current();val cursor=b.cursor.revision;val applies=b.local.applies;val retained=b.cursor.retained
                try{b.engine.synchronize(HistorySyncResolution(conflict.previewToken,mapOf(
                    HistorySyncRecordKey("sessions","s") to HistorySyncSide.REMOTE,HistorySyncRecordKey("messages","m") to HistorySyncSide.LOCAL)));fail()}
                catch(_:HistorySyncInvalidSelection){}
                assertEquals(2,reviews);assertEquals(head,b.protocol.current());assertEquals(cursor,b.cursor.revision)
                assertEquals(applies,b.local.applies);assertEquals(retained,b.cursor.retained)
                assertEquals("KEEP_LOCAL_END",b.local.messages.getValue("m").content)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun independentlyValidBranchMovesThatCombineIntoACycleUseTheSameOwnerReviewFlow()=runBlocking<Unit> {
        SyncTestRemote().use{remote->val a=Client(remote);val b=Client(remote)
            try {
                a.local.chat("s");a.local.message("one","s","ONE");a.local.message("two","s","TWO")
                a.engine.synchronize();b.engine.synchronize();a.local.reparent("one","two");a.engine.synchronize();b.local.reparent("two","one")
                val conflict=try{b.engine.synchronize();error("Expected branch cycle review")}catch(error:HistorySyncConflicts){error}
                assertEquals(setOf("one","two"),conflict.conflicts.map{it.key.id}.toSet())
                assertTrue(conflict.conflicts.all{it.reason==HistorySyncConflictReason.HIERARCHY})
                b.engine.synchronize(HistorySyncResolution(conflict.previewToken,conflict.conflicts.associate{it.key to HistorySyncSide.REMOTE}))
                assertEquals(a.local.messages,b.local.messages)
            }finally{a.key.close();b.key.close()}
        }
    }
    @Test fun twoClientsUseTheProductionEncryptedCursorAcrossReopenedJobs()=runBlocking<Unit> {
        SyncTestRemote().use{remote->
            val rootA=temp.newFolder();val rootB=temp.newFolder()
            val a=Local(remote.workspace,rootA);val b=Local(remote.workspace,rootB)
            val ka=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()});val kb=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
            fun engine(local:Local,root:File,key:HistorySyncKey)=HistorySyncEngine(remote.workspace,remote.protocol(root,key),local,
                HistorySyncFileCursor(File(root,"noBackup"),root,remote.workspace,"a".repeat(64),key,{}),root)
            try {
                a.chat("a");a.message("ma","a","A_END");engine(a,rootA,ka).synchronize()
                b.chat("b");b.message("mb","b","B_END");engine(b,rootB,kb).synchronize();engine(a,rootA,ka).synchronize()
                assertEquals(a.sessions,b.sessions);assertEquals(a.messages,b.messages)
                val result=engine(a,rootA,ka).synchronize();assertFalse(result.published)
                assertTrue(File(rootA,"noBackup").listFiles()!!.any{it.extension=="before"})
            }finally{ka.close();kb.close()}
        }
    }

}
