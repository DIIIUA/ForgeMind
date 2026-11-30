package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.db.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** Actual loopback HTTP/cipher/snapshot verification; no real provider or user endpoint. */
class HistorySyncRemoteVerificationTests {
    @get:Rule val temp=TemporaryFolder()
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    private fun snapshot(workspace:String,parent:String?=null):File {
        val file=File(temp.root,UUID.randomUUID().toString()+".zip")
        HistorySyncSnapshot.capture(workspace,temp.root){it.session(ChatSessionEntity("s","Remote",createdAt=1,updatedAt=1))
            it.message(ChatMessageEntity("m","s",0,"ASSISTANT","世界🙂".repeat(10000)+"ANSWER_END","Мысли🧠".repeat(10000)+"THINKING_END",parentMessageId=parent,createdAt=1))}.use{it.write(file)}
        return file
    }
    private suspend fun publish(remote:SyncTestRemote,key:HistorySyncKey,file:File):HistorySyncObservedHead {
        val protocol=remote.protocol(temp.newFolder(),key);val staged=protocol.stageSnapshot(file)
        return try{protocol.publish(staged,protocol.current())}finally{staged.file.delete()}
    }
    @Test fun verifiesFullRemoteTextAndThinkingWithGetOnlyAndLeavesNoDecodedFiles()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->val head=publish(remote,key,snapshot(remote.workspace))
            val before=remote.objects.mapValues{it.value.toList()};val scratch=temp.newFolder()
            HistorySyncRemoteVerification.read(remote.protocol(scratch,key),remote.workspace,scratch).use{verified->
                assertEquals(head,verified.head);assertTrue(verified.snapshot.get(ArchiveKind.Messages,"m")!!.content.endsWith("ANSWER_END"))
                assertTrue(verified.snapshot.get(ArchiveKind.Messages,"m")!!.thinking.endsWith("THINKING_END"))}
            assertEquals(before,remote.objects.mapValues{it.value.toList()});assertTrue(scratch.listFiles()!!.isEmpty())}}
    }
    @Test fun reachableEmptyServerDoesNotCreateACollectionOrAnyRemoteObject()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->val scratch=temp.newFolder()
            HistorySyncRemoteVerification.read(remote.protocol(scratch,key),remote.workspace,scratch).use{assertNull(it.head);assertTrue(it.snapshot.index().isEmpty())}
            assertFalse(remote.collection);assertTrue(remote.objects.isEmpty());assertTrue(scratch.listFiles()!!.isEmpty())}}
    }
    @Test fun wrongOwnerKeyFailsRatherThanReturningAnEmptyRemoteOrChangingItsRoot()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->publish(remote,key,snapshot(remote.workspace));val before=remote.objects.mapValues{it.value.toList()}
            HistorySyncKey.fromMaterial(ByteArray(32){99}).use{wrong->val scratch=temp.newFolder()
                try{HistorySyncRemoteVerification.read(remote.protocol(scratch,wrong),remote.workspace,scratch).close();fail()}catch(_:javax.crypto.BadPaddingException){}
                assertTrue(scratch.listFiles()!!.isEmpty())}
            assertEquals(before,remote.objects.mapValues{it.value.toList()})}}
    }
    @Test fun authenticatedCipherContainingAnIncompleteArchiveIsStillRejected()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->val bad=temp.newFile().also{it.writeText("NOT_A_SNAPSHOT")};publish(remote,key,bad)
            val before=remote.objects.mapValues{it.value.toList()};val scratch=temp.newFolder()
            try{HistorySyncRemoteVerification.read(remote.protocol(scratch,key),remote.workspace,scratch).close();fail()}catch(_:Exception){}
            assertEquals(before,remote.objects.mapValues{it.value.toList()});assertTrue(scratch.listFiles()!!.isEmpty())}}
    }
    @Test fun aRemoteHierarchyDefectCannotAuthorizeLocalCredentialPublication()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->publish(remote,key,snapshot(remote.workspace,parent="m"));val scratch=temp.newFolder()
            try{HistorySyncRemoteVerification.read(remote.protocol(scratch,key),remote.workspace,scratch).close();fail()}catch(_:HistorySyncGraphInvalid){}
            assertTrue(scratch.listFiles()!!.isEmpty())}}
    }
    @Test fun changedEtagDuringFullReadbackRefusesTheStaleRemoteProof()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->publish(remote,key,snapshot(remote.workspace))
            val original=remote.server.dispatcher
            remote.server.dispatcher=object:Dispatcher(){override fun dispatch(request:RecordedRequest):MockResponse {
                val response=original.dispatch(request)
                if(request.method=="GET" && request.path!!.endsWith(".snapshot"))synchronized(remote.objects){remote.serial++}
                return response}}
            val scratch=temp.newFolder()
            try{HistorySyncRemoteVerification.read(remote.protocol(scratch,key),remote.workspace,scratch).close();fail()}catch(_:HistorySyncHeadChanged){}
            assertTrue(scratch.listFiles()!!.isEmpty())}}
    }
    @Test fun confirmationRejectsANewerHeadAfterAnOtherwiseValidPreview()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->val file=snapshot(remote.workspace);publish(remote,key,file);val scratch=temp.newFolder()
            val protocol=remote.protocol(scratch,key)
            HistorySyncRemoteVerification.read(protocol,remote.workspace,scratch).use{verified->
                publish(remote,key,file)
                try{HistorySyncRemoteVerification.requireSame(protocol,verified.head);fail()}catch(_:HistorySyncHeadChanged){}}
            assertTrue(scratch.listFiles()!!.isEmpty())}}
    }
}
