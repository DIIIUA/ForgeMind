package com.forgemind.app

import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.db.*
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.UUID
import java.util.concurrent.CancellationException

class HistorySyncOwnerBundleTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private val slot="a".repeat(64)
    private val binding="b".repeat(64)
    private val clients by lazy{temp.newFolder("clients")}
    private val scratch by lazy{temp.newFolder("scratch")}
    private val body="Полный ответ世界🙂".repeat(1000)+"ANSWER_END"
    private val thinking="Рассуждения🧠".repeat(1000)+"THINKING_END"
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    private fun snapshot(text:String=body,blob:File?=null)=HistorySyncSnapshot.capture(workspace,scratch,
        blob?.let{mapOf(HistorySyncHashes.file(it) to it)}.orEmpty()){
        it.session(ChatSessionEntity("s","Owner history",createdAt=1,updatedAt=1))
        it.message(ChatMessageEntity("m","s",0,"ASSISTANT",text,thinking,createdAt=1))}
    private suspend fun retained(key:HistorySyncKey,role:HistorySyncOwnerRole=HistorySyncOwnerRole.BEFORE,blob:File?=null):HistorySyncOwnerSource {
        val root=File(clients,"$slot/$binding/${role.directory}").apply{check(isDirectory || mkdirs())}
        if(role in setOf(HistorySyncOwnerRole.BEFORE,HistorySyncOwnerRole.CURSOR)) {
            val input=File(temp.root,"cursor-input-"+UUID.randomUUID()+".zip");snapshot(blob=blob).use{it.write(input)}
            val cursor=HistorySyncFileCursor(root,scratch,workspace,binding,key,{})
            cursor.load()
            if(role==HistorySyncOwnerRole.BEFORE)cursor.retainLocalSnapshot(input)
            else cursor.commit(HistorySyncRevisionRef(HistorySyncObjectRef(UUID.randomUUID().toString()+".revision","c".repeat(64),100),0),input)
        }else {
            val store=HistorySyncReviewStore(root,scratch,HistorySyncReviewScope(slot,workspace,binding,1),{})
            snapshot(blob=blob).use{local->snapshot("REMOTE_END",blob).use{remote->
                val record=HistorySyncRecordKey("messages","m")
                store.save("d".repeat(64),listOf(HistorySyncConflict(record,"0".repeat(64),local.index()[record],remote.index()[record])),local,remote,key)
            }}
        }
        val files=HistorySyncOwnerFiles(clients)
        return files.pin(files.list(mapOf(slot to workspace)).last{it.role==role})
    }
    private fun encode(source:HistorySyncOwnerSource)=ByteArrayOutputStream().also{HistorySyncOwnerBundle.write(source,it)}.toByteArray()
    private fun rejected(block:()->Unit) {try{block();fail("Invalid owner data was accepted")}catch(error:Exception){assertFalse(error is CancellationException)}}
    @Test fun originalBeforeCipherIsPortableWithOwnerPasswordAndAllTextAndBlobBytes()=runBlocking<Unit> {
        val password="owner-password-for-test".toCharArray()
        val blob=temp.newFile().also{it.writeBytes(ByteArray(140000){it.toByte()})};val hash=HistorySyncHashes.file(blob)
        val source=HistorySyncKey.fromPassword(workspace,password).use{retained(it,blob=blob)}
        val original=source.file.readBytes();val bytes=encode(source);val second=temp.newFolder("second-device")
        HistorySyncKey.fromPassword(workspace,password).use{key->
            HistorySyncOwnerBundle.read(bytes.inputStream(),second).use{pack->
                assertArrayEquals(original,pack.ciphertext.readBytes())
                HistorySyncOwnerBundle.open(pack,workspace,key,second).use{opened->
                    assertTrue(opened.originVerified);assertEquals(body,opened.snapshot.get(ArchiveKind.Messages,"m")!!.content)
                    assertEquals(thinking,opened.snapshot.get(ArchiveKind.Messages,"m")!!.thinking)
                    assertArrayEquals(blob.readBytes(),opened.snapshot.blobs.getValue(hash).readBytes())}
            }
        }
        assertTrue(second.listFiles()!!.isEmpty());assertArrayEquals(original,source.file.readBytes());password.fill('\u0000')
    }
    @Test fun savedCursorCanBeViewedAfterItsReplaceablePointerIsLost()=runBlocking<Unit> {
        key().use{key->val source=retained(key,HistorySyncOwnerRole.CURSOR)
            check(File(source.file.parentFile,"cursor.json").delete())
            HistorySyncOwnerBundle.read(encode(source).inputStream(),scratch).use{pack->
                HistorySyncOwnerBundle.open(pack,workspace,key,scratch).use{assertTrue(it.originVerified);assertEquals(body,it.snapshot.get(ArchiveKind.Messages,"m")!!.content)}}
            assertFalse(File(source.file.parentFile,"cursor.json").exists());assertTrue(source.file.isFile)}
    }
    @Test fun bothRealComparisonVersionsCarryAuthenticatedOriginAndFullContents()=runBlocking<Unit> {
        key().use{key->val source=retained(key,HistorySyncOwnerRole.LOCAL);val files=HistorySyncOwnerFiles(clients)
            for(role in listOf(HistorySyncOwnerRole.LOCAL,HistorySyncOwnerRole.REMOTE)) {
                val selected=files.pin(files.list().single{it.role==role})
                HistorySyncOwnerBundle.read(encode(selected).inputStream(),scratch).use{pack->HistorySyncOwnerBundle.open(pack,workspace,key,scratch).use{opened->
                    assertTrue(opened.originVerified);assertEquals(if(role==HistorySyncOwnerRole.LOCAL)body else "REMOTE_END",opened.snapshot.get(ArchiveKind.Messages,"m")!!.content)
                    assertEquals(thinking,opened.snapshot.get(ArchiveKind.Messages,"m")!!.thinking)}}
            }
            assertTrue(checkNotNull(source.review).isFile)}
    }
    @Test fun missingOrBrokenReviewMetadataDoesNotPreventAuthenticatedContentInspection()=runBlocking<Unit> {
        key().use{key->val source=retained(key,HistorySyncOwnerRole.LOCAL)
            for(metadata in listOf<File?>(null,checkNotNull(source.review).also{it.writeText("BROKEN_METADATA")})) {
                HistorySyncOwnerBundle.read(encode(source.copy(review=metadata)).inputStream(),scratch).use{pack->
                    HistorySyncOwnerBundle.open(pack,workspace,key,scratch).use{assertFalse(it.originVerified);assertEquals(body,it.snapshot.get(ArchiveKind.Messages,"m")!!.content)}}
            }
            assertTrue(source.file.isFile);assertEquals("BROKEN_METADATA",checkNotNull(source.review).readText())}
    }
    @Test fun wrongKeyOrWorkspaceCannotProduceAPreviewOrMutateOriginal()=runBlocking<Unit> {
        key().use{key->val source=retained(key);val before=source.file.readBytes()
            HistorySyncOwnerBundle.read(encode(source).inputStream(),scratch).use{pack->
                HistorySyncKey.fromMaterial(ByteArray(32){99}).use{wrong->rejected{HistorySyncOwnerBundle.open(pack,workspace,wrong,scratch).close()}}
                rejected{HistorySyncOwnerBundle.open(pack,UUID.randomUUID().toString(),key,scratch).close()}}
            assertArrayEquals(before,source.file.readBytes());assertTrue(scratch.listFiles()!!.isEmpty())}
    }
    @Test fun outerMetadataCannotChangeAuthenticatedRoleIdentityOrDatabaseBinding()=runBlocking<Unit> {
        key().use{key->val source=retained(key)
            HistorySyncOwnerBundle.read(encode(source).inputStream(),scratch).use{pack->
                val token=pack.header.source
                for(changed in listOf(token.copy(role=HistorySyncOwnerRole.CURSOR),token.copy(id=UUID.randomUUID().toString()),token.copy(binding="e".repeat(64)))) {
                    val untrusted=HistorySyncOwnerPackage(pack.header.copy(source=changed),pack.ciphertext,pack.metadata)
                    rejected{HistorySyncOwnerBundle.open(untrusted,workspace,key,scratch).close()}
                }
            };assertTrue(source.file.isFile);assertTrue(scratch.listFiles()!!.isEmpty())}
    }
    @Test fun incompleteChangedOrTrailingPackageNeverReturnsAnExtractedCopy()=runBlocking<Unit> {
        key().use{key->val source=retained(key);val good=encode(source)
            val changed=good.copyOf().also{it[it.size-1]=(it.last().toInt() xor 1).toByte()}
            for(bad in listOf(good.copyOf(3),good.copyOf(good.size-10),changed,good+byteArrayOf(1))) {
                rejected{HistorySyncOwnerBundle.read(bad.inputStream(),scratch).close()};assertTrue(scratch.listFiles()!!.isEmpty())
            };assertTrue(source.file.isFile)}
    }
    @Test fun validCopyChecksumDoesNotMakeDamagedInnerCipherRestorable()=runBlocking<Unit> {
        key().use{key->val source=retained(key);source.file.writeText("DAMAGED_ORIGINAL")
            val files=HistorySyncOwnerFiles(clients);val damaged=files.pin(files.list().single())
            HistorySyncOwnerBundle.read(encode(damaged).inputStream(),scratch).use{pack->
                assertEquals("DAMAGED_ORIGINAL",pack.ciphertext.readText())
                rejected{HistorySyncOwnerBundle.open(pack,workspace,key,scratch).close()}}
            assertEquals("DAMAGED_ORIGINAL",source.file.readText());assertTrue(scratch.listFiles()!!.isEmpty())}
    }
    @Test fun cancellationRemovesOnlyDecodedTemporaryFilesAndRetainsSourceCipher()=runBlocking<Unit> {
        key().use{key->val source=retained(key);val original=source.file.readBytes();val bytes=encode(source)
            try{HistorySyncOwnerBundle.read(bytes.inputStream(),scratch){throw CancellationException()}.close();fail()}catch(_:CancellationException){}
            assertTrue(scratch.listFiles()!!.isEmpty())
            HistorySyncOwnerBundle.read(bytes.inputStream(),scratch).use{pack->
                try{HistorySyncOwnerBundle.open(pack,workspace,key,scratch){throw CancellationException()}.close();fail()}catch(_:CancellationException){}
            }
            assertTrue(scratch.listFiles()!!.isEmpty());assertArrayEquals(original,source.file.readBytes())}
    }
    @Test fun headerParserRejectsExcessiveOrIncompleteHeaderWithoutCreatingFiles() {
        val out=ByteArrayOutputStream();DataOutputStream(out).use{it.write("FMSOWN01".toByteArray());it.writeInt(Int.MAX_VALUE)}
        rejected{HistorySyncOwnerBundle.read(out.toByteArray().inputStream(),scratch).close()}
        assertTrue(scratch.listFiles()!!.isEmpty())
    }
}
