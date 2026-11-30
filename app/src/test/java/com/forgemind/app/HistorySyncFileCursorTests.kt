package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.db.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

class HistorySyncFileCursorTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    private fun ref(generation:Long=0)=HistorySyncRevisionRef(HistorySyncObjectRef(UUID.randomUUID().toString()+".revision","a".repeat(64),100),generation)
    private fun snapshot(body:String="PRIVATE_BODY_END"):File {
        val file=File(temp.root,"snapshot-"+UUID.randomUUID()+".zip")
        HistorySyncSnapshot.capture(workspace,temp.root){it.session(ChatSessionEntity("s","Title",createdAt=1,updatedAt=1))
            it.message(ChatMessageEntity("m","s",0,"ASSISTANT",body,"PRIVATE_THINK_END",createdAt=1))}.use{it.write(file)}
        return file
    }
    private fun cursor(root:File,key:HistorySyncKey,binding:String="b".repeat(64),sync:(File)->Unit={})=
        HistorySyncFileCursor(root,temp.root,workspace,binding,key,sync)
    @Test fun actualEncryptedCursorAndPreimageReopenWithFullDataAndNoPlaintextRoot()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->val c=cursor(root,key);assertNull(c.load())
            val file=snapshot("世界🙂".repeat(100000)+"PRIVATE_BODY_END");c.retainLocalSnapshot(file)
            val revision=ref();c.commit(revision,file)
            cursor(root,key).load()!!.snapshot.use{assertTrue(it.get(ArchiveKind.Messages,"m")!!.content.endsWith("PRIVATE_BODY_END"));assertEquals("PRIVATE_THINK_END",it.get(ArchiveKind.Messages,"m")!!.thinking)}
            assertTrue(root.listFiles()!!.any{it.extension=="before"})
            root.listFiles()!!.filter{it.isFile}.forEach{assertFalse(it.readBytes().toString(Charsets.ISO_8859_1).contains("PRIVATE_BODY_END"))}
        }
    }
    @Test fun staleIndependentWriterCannotReplaceANewerSelectedCursor()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->val a=cursor(root,key);val b=cursor(root,key);a.load();b.load()
            val first=ref();a.commit(first,snapshot())
            try{b.commit(ref(1),snapshot("Changed"));fail()}catch(_:IllegalStateException){}
            val current=cursor(root,key).load()!!;assertEquals(first,current.revision);current.snapshot.close()
        }
    }
    @Test fun databaseSelectionChangeRefusesOldCursorWithoutResettingItsRoute()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->val c=cursor(root,key);c.load();c.commit(ref(),snapshot())
            val before=File(root,"cursor.json").readBytes()
            try{cursor(root,key,"c".repeat(64)).load();fail()}catch(_:IllegalArgumentException){}
            assertArrayEquals(before,File(root,"cursor.json").readBytes())
        }
    }
    @Test fun wrongKeyAndChangedCiphertextDoNotReturnAnEmptyBase()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->val c=cursor(root,key);c.load();c.commit(ref(),snapshot())
            val route=File(root,"cursor.json").readBytes()
            HistorySyncKey.fromMaterial(ByteArray(32){99}).use{wrong->try{cursor(root,wrong).load();fail()}catch(_:Exception){}}
            assertArrayEquals(route,File(root,"cursor.json").readBytes())
            root.listFiles()!!.single{it.extension=="cursor"}.appendText("corruption")
            try{cursor(root,key).load();fail()}catch(_:IllegalStateException){}
            assertArrayEquals(route,File(root,"cursor.json").readBytes())
        }
    }
    @Test fun missingPointerWithRetainedHistoryFailsInsteadOfStartingOver()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->val c=cursor(root,key);c.load();c.commit(ref(),snapshot())
            check(File(root,"cursor.json").delete())
            try{cursor(root,key).load();fail()}catch(_:IllegalStateException){}
            assertTrue(root.listFiles()!!.any{it.extension=="cursor"});assertFalse(File(root,"cursor.json").exists())
        }
    }
    @Test fun failedCandidateBarrierKeepsThePreviousInitializedEmptyRoute()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->var fail=false;val c=cursor(root,key,sync={if(fail)throw IOException("synthetic fsync")})
            c.load();val before=File(root,"cursor.json").readBytes();fail=true
            try{c.commit(ref(),snapshot());fail()}catch(_:IOException){}
            assertArrayEquals(before,File(root,"cursor.json").readBytes());assertNull(cursor(root,key).load())
        }
    }
    @Test fun failedBarrierAfterAtomicPublicationReopensTheExactSelectedCandidate()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->var fail=false
            val c=cursor(root,key,sync={if(fail && Json.parseToJsonElement(File(root,"cursor.json").readText()).jsonObject["id"]!=JsonNull)throw IOException("uncertain route barrier")})
            c.load();fail=true;val revision=ref()
            try{c.commit(revision,snapshot());fail()}catch(_:IOException){}
            val loaded=cursor(root,key).load()!!;assertEquals(revision,loaded.revision);assertEquals("PRIVATE_BODY_END",loaded.snapshot.get(ArchiveKind.Messages,"m")!!.content);loaded.snapshot.close()
        }
    }
    @Test fun sameRevisionCannotBeReboundToDifferentLogicalData()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->val c=cursor(root,key);c.load();val revision=ref();c.commit(revision,snapshot())
            val before=File(root,"cursor.json").readBytes()
            try{c.commit(revision,snapshot("OTHER"));fail()}catch(_:IllegalStateException){}
            assertArrayEquals(before,File(root,"cursor.json").readBytes())
        }
    }
    @Test fun repeatingSameLogicalCommitDoesNotCreateAnotherCursorOrRevision()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->val c=cursor(root,key);c.load();val revision=ref();c.commit(revision,snapshot())
            val before=File(root,"cursor.json").readBytes();val count=root.listFiles()!!.size;c.commit(revision,snapshot())
            assertArrayEquals(before,File(root,"cursor.json").readBytes());assertEquals(count,root.listFiles()!!.size)
        }
    }
    @Test fun olderOrSameGenerationForkDoesNotOverwriteTheEstablishedBase()=runBlocking<Unit> {
        val root=temp.newFolder();key().use{key->val c=cursor(root,key);c.load();c.commit(ref(2),snapshot())
            val before=File(root,"cursor.json").readBytes()
            for(revision in listOf(ref(1),ref(2)))try{c.commit(revision,snapshot());fail()}catch(_:IllegalStateException){}
            assertArrayEquals(before,File(root,"cursor.json").readBytes())
        }
    }
}
