package com.forgemind.app

import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException

class HistorySyncReviewStoreTests {
    @get:Rule val temp=TemporaryFolder()
    private val scope=HistorySyncReviewScope("a".repeat(64),UUID.randomUUID().toString(),"b".repeat(64),1)
    private val message=HistorySyncRecordKey("messages","m")
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    private fun store(root:File,scratch:File,revision:Long=1,sync:(File)->Unit={})=
        HistorySyncReviewStore(root,scratch,scope.copy(revision=revision),sync)
    private fun save(store:HistorySyncReviewStore,key:HistorySyncKey,localText:String="LOCAL_END",
        remoteText:String="REMOTE_END",localDeleted:Boolean=false,blob:File?=null,
        cancelled:()->Unit={}):HistorySyncReview {
        val blobs=blob?.let{mapOf(HistorySyncHashes.file(it) to it)}.orEmpty()
        fun snapshot(text:String,deleted:Boolean)=HistorySyncSnapshot.capture(scope.workspace,temp.root,blobs) {
            it.session(ChatSessionEntity("s","Human title",createdAt=1,updatedAt=1))
            if(!deleted)it.message(ChatMessageEntity("m","s",0,"ASSISTANT",text,"THINK_"+text,
                attachmentsJson="[{\"future\":{\"note\":\"UNKNOWN_METADATA_END\"}}]",createdAt=1))
        }
        snapshot(localText,localDeleted).use{local->snapshot(remoteText,false).use{remote->
            val conflicts=listOf(HistorySyncConflict(message,"0".repeat(64),local.index()[message],remote.index()[message]))
            return store.save(HistorySyncHashes.bytes(UUID.randomUUID().toString().toByteArray()),conflicts,local,remote,key,cancelled)
        }}
    }
    private fun text(reader:HistorySyncReviewReader,side:HistorySyncSide,section:HistorySyncReviewSection):String {
        val result=StringBuilder();var offset=0L
        do{val page=reader.page(message,side,section,offset,limit=4097);result.append(page.text);offset=page.nextOffset?:break}while(true)
        return result.toString()
    }
    @Test fun completeVersionsReasoningUnknownMetadataAndBlobsSurviveAColdReopenEncrypted() {
        val root=temp.newFolder();val scratch=temp.newFolder();val blob=temp.newFile().also{it.writeBytes(ByteArray(140000){it.toByte()})}
        val local="世界🙂".repeat(20000)+"LOCAL_TAIL";val remote="Удалённый🧠".repeat(10000)+"REMOTE_TAIL"
        key().use{key->val review=save(store(root,scratch),key,local,remote,blob=blob)
            assertTrue(store(root,scratch).pending());assertEquals(review,store(root,scratch).current(key))
            store(root,scratch).open(review,key).use{reader->
                assertEquals(local,text(reader,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT))
                assertEquals(remote,text(reader,HistorySyncSide.REMOTE,HistorySyncReviewSection.TEXT))
                assertEquals("THINK_"+remote,text(reader,HistorySyncSide.REMOTE,HistorySyncReviewSection.THINKING))
                assertTrue(text(reader,HistorySyncSide.LOCAL,HistorySyncReviewSection.DETAILS).contains("UNKNOWN_METADATA_END"))
            }
            val plain=temp.newFile()
            File(root,review.id+".local").inputStream().use{input->plain.outputStream().use{out->
                HistorySyncCipher.decrypt(input,out,key,scope.workspace+"/comparison/"+review.id+"/local")}}
            HistorySyncSnapshot.read(plain,temp.root,scope.workspace).use{snapshot->
                assertEquals(local,snapshot.get(ArchiveKind.Messages,"m")!!.content)
                assertArrayEquals(blob.readBytes(),snapshot.blobs.getValue(HistorySyncHashes.file(blob)).readBytes())
            }
            root.listFiles()!!.filter{it.isFile}.forEach {
                val raw=it.readBytes().toString(Charsets.ISO_8859_1)
                assertFalse(raw.contains("LOCAL_TAIL"));assertFalse(raw.contains("REMOTE_TAIL"));assertFalse(raw.contains("UNKNOWN_METADATA_END"))
            }
            assertTrue(scratch.listFiles()!!.isEmpty())
        }
    }
    @Test fun everyConflictRequiresAnExplicitChoiceAndOnlyThatReviewCanAuthorizeIt() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val review=save(store,key)
            try{store.decisions(review,emptyMap(),key);fail()}catch(_:IllegalArgumentException){}
            val foreign=HistorySyncRecordKey("messages","another")
            try{store.decisions(review,mapOf(foreign to HistorySyncSide.LOCAL),key);fail()}catch(_:IllegalArgumentException){}
            val choices=mapOf(message to HistorySyncSide.REMOTE);val decision=store.decisions(review,choices,key)
            assertEquals(HistorySyncResolution(review.token,choices),store(root,scratch).resolution(decision,key))
            assertTrue(scratch.listFiles()!!.isEmpty())
        }
    }
    @Test fun deletionIsAnExplicitChoiceRatherThanAnEmptyMessage() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val review=save(store,key,localDeleted=true)
            store.open(review,key).use{reader->assertTrue(reader.page(message,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT).missing)
                assertFalse(reader.page(message,HistorySyncSide.REMOTE,HistorySyncReviewSection.TEXT).missing)}
            val choice=store.decisions(review,mapOf(message to HistorySyncSide.LOCAL),key)
            assertEquals(HistorySyncSide.LOCAL,store.resolution(choice,key).choices[message])
        }
    }
    @Test fun aNewComparisonInvalidatesOldChoicesAndKeepsBothHistoricalSnapshots() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val old=save(store,key)
            val choice=store.decisions(old,mapOf(message to HistorySyncSide.REMOTE),key)
            val fresh=save(store,key,"NEW_LOCAL_END")
            try{store.resolution(choice,key);fail()}catch(_:HistorySyncStalePreview){}
            try{store.decisions(old,mapOf(message to HistorySyncSide.LOCAL),key);fail()}catch(_:HistorySyncStalePreview){}
            assertEquals(fresh,store.current(key));assertTrue(File(root,old.id+".local").isFile)
        }
    }
    @Test fun changedConnectionRevisionAllowsReadOnlyReviewButNeverReusesItsDecisions() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val first=store(root,scratch);val review=save(first,key)
            val choice=first.decisions(review,mapOf(message to HistorySyncSide.LOCAL),key)
            val next=store(root,scratch,revision=2);assertEquals(review,next.current(key))
            try{next.decisions(review,mapOf(message to HistorySyncSide.LOCAL),key);fail()}catch(_:HistorySyncStalePreview){}
            try{next.resolution(choice,key);fail()}catch(_:HistorySyncStalePreview){}
        }
    }
    @Test fun wrongKeyAndCorruptVersionNeverChangeTheSelectedComparison() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val review=save(store,key);val route=File(root,"comparison.json").readBytes()
            HistorySyncKey.fromMaterial(ByteArray(32){99}).use{wrong->try{store.current(wrong);fail()}catch(_:Exception){}}
            assertArrayEquals(route,File(root,"comparison.json").readBytes())
            File(root,review.id+".remote").appendText("corruption")
            try{store.open(review,key).close();fail()}catch(_:Exception){}
            assertArrayEquals(route,File(root,"comparison.json").readBytes());assertTrue(store.pending())
            assertTrue(scratch.listFiles()!!.isEmpty())
        }
    }
    @Test fun encryptedVersionsCannotBeSwappedBetweenLocalAndRemoteRoles() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val review=save(store,key)
            val a=File(root,review.id+".local");val b=File(root,review.id+".remote");val saved=a.readBytes()
            a.writeBytes(b.readBytes());b.writeBytes(saved)
            try{store.open(review.copy(local=review.remote,remote=review.local),key).close();fail()}catch(_:Exception){}
            assertTrue(scratch.listFiles()!!.isEmpty());assertTrue(store.pending())
        }
    }
    @Test fun aDecisionDigestAndItsCurrentReviewAreBothAuthenticated() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val review=save(store,key)
            val choice=store.decisions(review,mapOf(message to HistorySyncSide.LOCAL),key)
            try{store.resolution(choice.copy(sha256="f".repeat(64)),key);fail()}catch(_:Exception){}
            File(root,choice.id+".choice").appendText("corruption")
            try{store.resolution(choice,key);fail()}catch(_:Exception){}
            assertEquals(review,store.current(key))
        }
    }
    @Test fun missingPointerNeverPretendsThereWereNoRetainedVersionsAndManualRebuildKeepsThem() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val previous=save(store,key)
            check(File(root,"comparison.json").delete())
            try{store(root,scratch).pending();fail()}catch(_:IllegalStateException){}
            val rebuilt=save(store(root,scratch),key,"REBUILT_END")
            assertEquals(rebuilt,store.current(key));assertTrue(File(root,previous.id+".remote").exists())
        }
    }
    @Test fun resolvingAnOlderComparisonCannotHideTheLatestOneAndResolvedDataIsKept() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val old=save(store,key);val fresh=save(store,key,"FRESH_END")
            store.resolved(old.id);assertTrue(store.pending());assertEquals(fresh,store.current(key))
            val choice=store.decisions(fresh,mapOf(message to HistorySyncSide.LOCAL),key)
            store.resolved(fresh.id);assertFalse(store.pending());assertNull(store.current(key))
            try{store.resolution(choice,key);fail()}catch(_:HistorySyncStalePreview){}
            assertTrue(File(root,fresh.id+".local").isFile);assertTrue(File(root,old.id+".remote").isFile)
        }
    }
    @Test fun failedDurabilityBarrierKeepsTheOldPointerAndAllExistingVersions() {
        val root=temp.newFolder();val scratch=temp.newFolder();var fails=false
        key().use{key->val store=store(root,scratch,sync={if(fails)throw IOException("synthetic barrier")})
            val old=save(store,key);val route=File(root,"comparison.json").readBytes();fails=true
            try{save(store,key,"NEW_END");fail()}catch(_:IOException){}
            assertArrayEquals(route,File(root,"comparison.json").readBytes())
            assertEquals(old,store(root,scratch).current(key));assertTrue(scratch.listFiles()!!.isEmpty())
        }
    }
    @Test fun cancellationDuringSavingCannotPublishAReplacementComparison() {
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val old=save(store,key);val route=File(root,"comparison.json").readBytes()
            try{save(store,key,"CANCELLED_END",cancelled={throw CancellationException()});fail()}catch(_:CancellationException){}
            assertArrayEquals(route,File(root,"comparison.json").readBytes());assertEquals(old,store.current(key))
            assertTrue(scratch.listFiles()!!.isEmpty())
        }
    }
    @Test fun oneSidedDependencyChangesReopenWithBothCompleteVersionsAndRequireEveryChoice() {
        val root=temp.newFolder();val scratch=temp.newFolder();val chat=HistorySyncRecordKey("sessions","s")
        key().use{key->run {
            HistorySyncSnapshot.capture(scope.workspace,temp.root){it.session(ChatSessionEntity("s","Chat",createdAt=1,updatedAt=1))}.use{base->
                HistorySyncSnapshot.capture(scope.workspace,temp.root){it.session(ChatSessionEntity("s","Chat",createdAt=1,updatedAt=1))
                    it.message(ChatMessageEntity("m","s",0,"ASSISTANT","FULL_CHILD_END","FULL_THINK_END",createdAt=1))}.use{local->
                    HistorySyncSnapshot.capture(scope.workspace,temp.root){}.use{remote->
                        val graph=HistorySyncGraphMerge.prepare(base.index(),local,remote);val store=store(root,scratch)
                        val review=store.save("f".repeat(64),graph.conflicts,local,remote,key)
                        assertEquals(review,store(root,scratch).current(key))
                        store(root,scratch).open(review,key).use{reader->
                            assertEquals("FULL_CHILD_END",reader.page(message,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT).text)
                            assertEquals("FULL_THINK_END",reader.page(message,HistorySyncSide.LOCAL,HistorySyncReviewSection.THINKING).text)
                            assertTrue(reader.page(chat,HistorySyncSide.REMOTE,HistorySyncReviewSection.DETAILS).missing)
                        }
                        try{store.decisions(review,mapOf(chat to HistorySyncSide.LOCAL),key);fail()}catch(_:IllegalArgumentException){}
                        val choices=graph.conflicts.associate{it.key to HistorySyncSide.LOCAL}
                        assertEquals(choices,store(root,scratch).resolution(store.decisions(review,choices,key),key).choices)
                    }
                }
            }
        }}
    }
    @Test fun oldRowConflictMetadataDefaultsRemainStrictAndForgedRelatedChoicesAreRefused() {
        val old="{\"key\":{\"kind\":\"messages\",\"id\":\"m\"},\"base\":\""+"a".repeat(64)+"\",\"local\":\""+"b".repeat(64)+"\",\"remote\":\""+"c".repeat(64)+"\"}"
        val decoded=kotlinx.serialization.json.Json.decodeFromString<HistorySyncConflict>(old)
        assertEquals(HistorySyncConflictReason.ROW,decoded.reason);assertTrue(decoded.related.isEmpty())
        val root=temp.newFolder();val scratch=temp.newFolder()
        key().use{key->val store=store(root,scratch);val review=save(store,key)
            val forged=review.copy(conflicts=review.conflicts.map{it.copy(reason=HistorySyncConflictReason.DEPENDENCY,
                related=listOf(HistorySyncRecordKey("sessions","s")))})
            try{store.decisions(forged,mapOf(message to HistorySyncSide.LOCAL),key);fail()}catch(_:HistorySyncStalePreview){}
            assertEquals(review,store.current(key))
        }
    }
}
