package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.UUID
import java.util.concurrent.CancellationException

class HistorySyncIntentBundleTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString();private val binding="b".repeat(64);private val slot="a".repeat(64)
    private val clients by lazy{temp.newFolder("clients")};private val scratch by lazy{temp.newFolder("scratch")}
    private val root by lazy{File(clients,"$slot/$binding/schedules").apply{check(mkdirs())}}
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    private fun record():HistorySyncScheduleIntent {
        val task=ScheduledPrompt("task","s","Before","Сохрани🙂".repeat(2000)+"BEFORE_END","once","2099-01-01T00:00:00Z","UTC",
            enabled=true,nextRunAt=123,lastStatus="BEFORE_STATUS_END",lastError="BEFORE_ERROR_END",lastRunAt=42)
        val before=listOf(task);val after=HistorySyncSchedulePolicy.after(before,listOf(HistorySyncSchedulePolicy.wire(task.copy(name="After",
            prompt="После🧠".repeat(2000)+"AFTER_END",revision=2))))
        return HistorySyncScheduleIntent(id=UUID.randomUUID().toString(),workspace=workspace,binding=binding,beforeDatabase="c".repeat(64),
            afterDatabase="d".repeat(64),expectedLocal="e".repeat(64),before=before,after=after)
    }
    private fun source(file:File)=HistorySyncOwnerFiles(clients).pin(HistorySyncOwnerFiles(clients).list(mapOf(slot to workspace)).single{it.id==file.nameWithoutExtension})
    private fun save(key:HistorySyncKey):Pair<HistorySyncScheduleIntent,HistorySyncOwnerSource> {
        val value=record();HistorySyncScheduleJournal(root,workspace,binding,key,{}).prepare(value)
        return value to source(root.listFiles()!!.single{it.extension=="intent"})
    }
    private fun encode(source:HistorySyncOwnerSource)=ByteArrayOutputStream().also{HistorySyncIntentBundle.write(source,it)}.toByteArray()
    private fun decode(bytes:ByteArray,key:HistorySyncKey):HistorySyncScheduleIntent=HistorySyncIntentBundle.read(bytes.inputStream(),scratch).use{
        HistorySyncIntentBundle.open(it,workspace,key,scratch)}
    private fun rejected(block:()->Unit){try{block();fail("Invalid intent accepted")}catch(error:Exception){assertFalse(error is CancellationException)}}
    @Test fun portableOriginalCipherReopensWithOwnerPasswordAndEveryBeforeAfterField() {
        val password="portable-owner-password".toCharArray()
        val saved=HistorySyncKey.fromPassword(workspace,password).use{save(it)};val original=saved.second.file.readBytes();val bytes=encode(saved.second)
        HistorySyncKey.fromPassword(workspace,password).use{assertEquals(saved.first,decode(bytes,it))}
        assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("BEFORE_END"));assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("AFTER_END"))
        assertArrayEquals(original,saved.second.file.readBytes());assertTrue(scratch.listFiles()!!.isEmpty());password.fill('\u0000')
    }
    @Test fun physicalFileIdDiffersFromLogicalOperationAndEveryRetainedPhaseRemainsReadableWithoutPointer() {
        key().use{key->val (first,original)=save(key);assertNotEquals(first.id,original.token.id)
            val journal=HistorySyncScheduleJournal(root,workspace,binding,key,{})
            var current=journal.advance(first,HistorySyncSchedulePhase.DATABASE_APPLIED)
            current=journal.advance(current,HistorySyncSchedulePhase.PREFERENCES_APPLIED);journal.advance(current,HistorySyncSchedulePhase.COMPLETE)
            val aborted=record();journal.prepare(aborted);journal.advance(aborted,HistorySyncSchedulePhase.ABORTED)
            check(File(root,"schedule-journal.json").delete())
            val files=root.listFiles()!!.filter{it.extension=="intent"};assertEquals(6,files.size)
            val values=files.map{decode(encode(source(it)),key)}
            assertEquals(HistorySyncSchedulePhase.entries.toSet(),values.map{it.phase}.toSet())
            assertEquals(setOf(first.id,aborted.id),values.map{it.id}.toSet());assertFalse(File(root,"schedule-journal.json").exists())
        }
    }
    @Test fun wrongKeyNeverReturnsAnEmptyOperationOrModifiesItsSource() {
        key().use{key->val (_,source)=save(key);val bytes=encode(source);val original=source.file.readBytes()
            HistorySyncKey.fromMaterial(ByteArray(32){99}).use{wrong->rejected{decode(bytes,wrong)}}
            assertArrayEquals(original,source.file.readBytes());assertTrue(scratch.listFiles()!!.isEmpty())}
    }
    @Test fun workspaceBindingRoleAndPhysicalFileIdentityCannotBeChangedByAnOuterHeader() {
        key().use{key->val (_,source)=save(key)
            HistorySyncIntentBundle.read(encode(source).inputStream(),scratch).use{pack->
                for(token in listOf(pack.header.source.copy(binding="f".repeat(64)),pack.header.source.copy(id=UUID.randomUUID().toString()),
                    pack.header.source.copy(role=HistorySyncOwnerRole.BEFORE))) {
                    val borrowed=HistorySyncIntentPackage(pack.header.copy(source=token),pack.ciphertext)
                    rejected{HistorySyncIntentBundle.open(borrowed,workspace,key,scratch)}
                }
                rejected{HistorySyncIntentBundle.open(pack,UUID.randomUUID().toString(),key,scratch)}
            };assertTrue(source.file.isFile);assertTrue(scratch.listFiles()!!.isEmpty())}
    }
    @Test fun truncatedChangedOrTrailingPackagesNeverYieldAnExtractedIntent() {
        key().use{key->val (_,source)=save(key);val bytes=encode(source);val changed=bytes.copyOf().also{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()}
            for(bad in listOf(bytes.copyOf(3),bytes.copyOf(bytes.size-9),changed,bytes+byteArrayOf(0))) {
                rejected{HistorySyncIntentBundle.read(bad.inputStream(),scratch).close()};assertTrue(scratch.listFiles()!!.isEmpty())}
            assertTrue(source.file.isFile)}
    }
    @Test fun damagedInnerCipherCanBeCopiedCompletelyButNeverInspectedAsAnEmptyTaskList() {
        key().use{key->val (_,original)=save(key);original.file.writeText("DAMAGED_ORIGINAL_CIPHER")
            val current=source(original.file);val bytes=encode(current)
            HistorySyncIntentBundle.read(bytes.inputStream(),scratch).use{assertEquals("DAMAGED_ORIGINAL_CIPHER",it.ciphertext.readText())
                rejected{HistorySyncIntentBundle.open(it,workspace,key,scratch)}}
            assertEquals("DAMAGED_ORIGINAL_CIPHER",original.file.readText());assertTrue(scratch.listFiles()!!.isEmpty())}
    }
    @Test fun cancellationDuringExtractionOrAuthenticatedDecodeKeepsOriginalAndCleansOnlyTemporaryCopies() {
        key().use{key->val (_,source)=save(key);val bytes=encode(source);val original=source.file.readBytes()
            try{HistorySyncIntentBundle.read(bytes.inputStream(),scratch){throw CancellationException()}.close();fail()}catch(_:CancellationException){}
            assertTrue(scratch.listFiles()!!.isEmpty())
            HistorySyncIntentBundle.read(bytes.inputStream(),scratch).use{pack->
                try{HistorySyncIntentBundle.open(pack,workspace,key,scratch){throw CancellationException()};fail()}catch(_:CancellationException){}}
            assertTrue(scratch.listFiles()!!.isEmpty());assertArrayEquals(original,source.file.readBytes())}
    }
    private fun syntheticCipher(key:HistorySyncKey,text:String):HistorySyncOwnerSource {
        val id=UUID.randomUUID().toString();val file=File(root,id+".intent")
        FileOutputStream(file).use{out->HistorySyncCipher.encrypt(text.byteInputStream(),out,key,"$workspace/schedule-journal/$id")}
        return source(file)
    }
    @Test fun authenticatedPayloadStillRequiresValidTransitionAndMatchingWorkspace() {
        key().use{key->val value=record();val json=Json{encodeDefaults=true}
            for(bad in listOf(value.copy(workspace=UUID.randomUUID().toString()),value.copy(after=value.after.map{it.copy(enabled=true)}))) {
                val source=syntheticCipher(key,json.encodeToString(bad));rejected{decode(encode(source),key)};assertTrue(source.file.isFile)}
            assertTrue(scratch.listFiles()!!.isEmpty())}
    }
    @Test fun multipleJsonValuesAfterAuthenticatedIntentAreRejectedRatherThanIgnored() {
        key().use{key->val source=syntheticCipher(key,Json{encodeDefaults=true}.encodeToString(record())+"{}")
            rejected{decode(encode(source),key)};assertTrue(source.file.isFile);assertTrue(scratch.listFiles()!!.isEmpty())}
    }
    @Test fun historySnapshotAndScheduleIntentFormatsCannotBeConfused() {
        key().use{key->val (_,source)=save(key);val intent=encode(source)
            rejected{HistorySyncOwnerBundle.read(intent.inputStream(),scratch).close()}
            val before=source.copy(token=source.token.copy(role=HistorySyncOwnerRole.BEFORE))
            val history=ByteArrayOutputStream().also{HistorySyncOwnerBundle.write(before,it)}.toByteArray()
            rejected{HistorySyncIntentBundle.read(history.inputStream(),scratch).close()}
            rejected{HistorySyncOwnerPackageHeader(source=source.token).validate()}
            assertTrue(source.file.isFile);assertTrue(scratch.listFiles()!!.isEmpty())}
    }
    @Test fun excessiveHeaderLengthAndUnsupportedRoleAreRejectedBeforeCreatingTempFiles() {
        val out=ByteArrayOutputStream();DataOutputStream(out).use{it.write("FMSINT01".toByteArray());it.writeInt(Int.MAX_VALUE)}
        rejected{HistorySyncIntentBundle.read(out.toByteArray().inputStream(),scratch).close()}
        assertTrue(scratch.listFiles()!!.isEmpty())
    }
    @Test fun retainedIntentsInDifferentNamespacesRemainDistinctAndNeverIncludeJobKeyFiles() {
        key().use{key->val (_,source)=save(key);val namespace=UUID.randomUUID().toString();val branch=temp.newFolder("branch")
            val copied=File(branch,"$slot/$binding/schedules/${source.file.name}").also{check(it.parentFile!!.mkdirs());source.file.copyTo(it)}
            File(copied.parentFile,"${UUID.randomUUID()}.job").writeText("DO_NOT_EXPORT_KEY")
            val files=HistorySyncOwnerFiles(clients,mapOf(namespace to branch));val entries=files.list(mapOf(slot to workspace)).filter{it.role==HistorySyncOwnerRole.INTENT}
            assertEquals(setOf(null,namespace),entries.map{it.namespace}.toSet());assertEquals(2,entries.size)
            entries.forEach{val selected=files.pin(it);assertEquals(record().before.single().prompt,decode(encode(selected),key).before.single().prompt)}
        }
    }
}
