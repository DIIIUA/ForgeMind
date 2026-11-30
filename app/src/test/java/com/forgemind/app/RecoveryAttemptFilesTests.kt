package com.forgemind.app

import com.forgemind.app.data.recovery.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.UUID

@Serializable private data class LegacyAttemptWire(val version:Int,val id:String,val original:String,
    val source:DatabaseChoice?,val sourceFingerprint:String?,val archiveSha256:String,val createdAt:Long,
    val phase:RecoveryAttemptPhase,val databaseVersion:Int,val targetFiles:List<PreservedDatabaseFile>,
    val forensicId:String?,val captures:List<String>)
class RecoveryAttemptFilesTests {
    @get:Rule val temp=TemporaryFolder()
    private val db get()=File(temp.root,"databases").apply{mkdirs()}
    private val root get()=File(temp.root,"recovery")
    private val routing get()=File(temp.root,"routing")
    private val markers get()=File(routing,"recovery-attempts")
    private fun selection(sync:(File)->Unit = {})=DatabaseSelectionFiles(routing,db,sync)
    private fun store(sync:(File)->Unit = {})=RecoveryAttemptFiles(root,db,sync,routingRoot=markers)
    private fun creating(queued:String="QUEUED_END"):RecoveryAttemptRecord {
        val route=selection()
        if(runCatching{route.read()}.isFailure){File(db,"forgemind.db").writeText("ORIGINAL_END");route.initialize(true)}
        val source=temp.newFile().apply{writeText("verified ZIP fixture bytes")}
        return store().create(source,store().digest(source),"forgemind.db",route.read(),route.rawFingerprint(),queued,"FEATURE_STATE_END")
    }
    private fun prepared():RecoveryAttemptRecord {
        val record=creating();File(db,record.target).writeText("native-checked fixture bytes")
        File(db,record.target+"-wal").writeText("WAL_END")
        return store().prepared(record,UUID.randomUUID().toString(),emptyList())
    }
    @Test fun journalInputAndCompleteUnicodeCapturedTextSurviveRecreation() {
        val body="x".repeat(8191)+"Текст🧠世界".repeat(50_000)+"QUEUE_TAIL_END"
        val record=creating(body);assertEquals(record,store().read(record.id))
        assertEquals(body,store().file(record.id,"queued-inputs.json").readText())
        assertEquals("FEATURE_STATE_END",store().file(record.id,"previous-feature-state.json").readText())
        assertEquals(record.archiveSha256,store().digest(store().file(record.id,"input.zip")))
        assertTrue(store().pending(record.target));assertEquals(RecoveryStorageBinding(record.target,1,record.id),store().binding(record.target))
    }
    @Test fun targetCannotBecomePreparedBeforeItsFileExists() {
        val record=creating()
        assertThrows(IllegalStateException::class.java){store().prepared(record,UUID.randomUUID().toString(),emptyList())}
        assertEquals(record,store().read(record.id));assertEquals("ORIGINAL_END",File(db,"forgemind.db").readText())
    }
    @Test fun preparedTargetIncludesSidecarsAndChangedOrNewSidecarsAreRejected() {
        val record=prepared();store().verifyPrepared(record)
        assertEquals(2,record.targetFiles.size)
        File(db,record.target+"-wal").appendText("CHANGED")
        assertThrows(IllegalStateException::class.java){store().verifyPrepared(record)}
        File(db,record.target+"-wal").writeText("WAL_END");File(db,record.target+"-journal").writeText("NEW_JOURNAL")
        assertThrows(IllegalStateException::class.java){store().verifyPrepared(record)}
        assertTrue(File(db,record.target+"-journal").exists())
    }
    @Test fun changedArchiveAndCorruptJournalFailClosedWithoutDeletingPayloads() {
        val record=prepared();val input=store().file(record.id,"input.zip");input.appendText("bad")
        assertThrows(IllegalStateException::class.java){store().verifyPrepared(record)}
        store().file(record.id,"attempt.json").writeText("{damaged journal")
        assertTrue(store().pending(record.target));assertTrue(input.exists());assertTrue(File(db,record.target).exists())
        assertThrows(Exception::class.java){store().forTarget(record.target)}
    }
    @Test fun staleTransitionsCannotRewriteASelectedOrCompletedAttempt() {
        val ready=prepared();val selected=store().selected(ready)
        assertThrows(IllegalStateException::class.java){store().selected(ready)}
        val complete=store().completed(selected);assertFalse(store().pending(complete.target))
        assertThrows(IllegalStateException::class.java){store().completed(selected)}
        assertEquals(complete,store().read(complete.id));assertTrue(store().file(complete.id,"input.zip").exists())
    }
    @Test fun cancellationRetainsPartialSourceAndReleasesOwnedLease() {
        val source=temp.newFile().apply{writeBytes(ByteArray(300_000){42})}
        var calls=0
        assertThrows(IOException::class.java){store().create(source,store().digest(source),"forgemind.db",null,null,"q","f") {
            if(++calls==3)throw IOException("synthetic cancellation")
        }}
        val id=store().ids().single();assertTrue(store().file(id,"input.partial").length()>0)
        assertFalse(store().isLive("forgemind-recovered-$id.db"));assertEquals(300_000L,source.length())
    }
    @Test fun leaseBelongsToOneInvocationAcrossStoreInstancesAndIsIdempotent() {
        val record=creating();val old=store().lease(record.id)
        assertTrue(store().isLive(record.target));assertThrows(IllegalStateException::class.java){store().lease(record.id)}
        old.close();store().lease(record.id).use{old.close();assertTrue(store().isLive(record.target))}
        assertFalse(store().isLive(record.target))
    }
    @Test fun routeMarkerDetectsMissingNonPortableJournalAfterTransfer() {
        val record=prepared()
        val transferred=RecoveryAttemptFiles(File(temp.root,"empty-device-no-backup"),db,{},routingRoot=markers)
        assertTrue(transferred.pending(record.target));assertNull(transferred.forTarget(record.target))
        assertEquals(RecoveryStorageBinding(record.target,1,record.id),transferred.binding(record.target))
    }
    @Test fun completeJournalCanRepairRetainedPendingMarkerWithoutReplayingData() {
        val record=prepared();val before=File(markers,"${record.id}.json").readBytes()
        val complete=store().completed(store().selected(record));assertFalse(store().pending(record.target))
        File(markers,"${record.id}.json").writeBytes(before)
        assertTrue(store().pending(record.target));assertEquals(RecoveryAttemptPhase.COMPLETED,store().read(record.id).phase)
        store().repairCompletion(complete);assertFalse(store().pending(record.target))
    }
    @Test fun malformedTransferredMarkerDoesNotPermitAnUnconfirmedOpen() {
        val record=creating();File(markers,"${record.id}.json").writeText("{bad route marker")
        assertTrue(store().pending(record.target));assertThrows(Exception::class.java){store().binding(record.target)}
        assertTrue(store().file(record.id,"queued-inputs.json").exists())
    }
    @Test fun invalidPathsAndSourceIdentityAreRejectedBeforeDatabaseWork() {
        assertThrows(IllegalArgumentException::class.java){store().database("../outside.db")}
        assertThrows(IllegalArgumentException::class.java){store().read("../outside")}
        val input=temp.newFile().apply{writeText("source")}
        assertThrows(IllegalArgumentException::class.java){store().create(input,store().digest(input),"forgemind.db",
            DatabaseChoice(revision=Long.MAX_VALUE),"0".repeat(64),"q","f")}
        assertFalse(File(db,"forgemind.db").exists())
    }
    @Test fun sourceSelectionChangePreventsPostSelectionConfigurationWrites()=runBlocking {
        val record=prepared();val route=selection();val other="forgemind-recovered-${UUID.randomUUID()}.db"
        File(db,other).writeText("other");route.selectRestored(other,0)
        var finishCalls=0;var selectedCalls=0
        assertThrows(IllegalStateException::class.java){runBlocking{RecoveryAttemptCommit(route).publish(record,
            verify={store().verifyPrepared(record)},onSelected={selectedCalls++},finish={finishCalls++})}}
        assertEquals(0,finishCalls);assertEquals(0,selectedCalls);assertEquals(other,route.read().active)
        assertEquals("FEATURE_STATE_END",store().file(record.id,"previous-feature-state.json").readText())
    }
    @Test fun postSelectionFailureLeavesAResumableJournalAndAllOriginalData()=runBlocking {
        val record=prepared();val route=selection();var selectedCalls=0
        assertThrows(IOException::class.java){runBlocking{RecoveryAttemptCommit(route).publish(record,
            verify={store().verifyPrepared(record)},onSelected={selectedCalls++},finish={throw IOException("post-selection settings failed")})}}
        assertTrue(record.matchesSelected(route.read()));assertEquals(1,selectedCalls)
        assertEquals(RecoveryAttemptPhase.PREPARED,store().read(record.id).phase)
        var finished=false
        RecoveryAttemptCommit(route).publish(store().read(record.id),verify={store().verifyPrepared(record)},onSelected={},finish={
            assertEquals(record.target,route.read().active);store().completed(store().selected(record));finished=true
        })
        assertTrue(finished);assertEquals("ORIGINAL_END",File(db,"forgemind.db").readText())
    }
    @Test fun directoryBarrierFailureAfterPointerRenameUsesObservedSelection()=runBlocking {
        val record=prepared();lateinit var route:DatabaseSelectionFiles
        route=selection {if(runCatching{route.read().active==record.target}.getOrDefault(false))throw IOException("barrier")}
        var finished=false
        val selected=RecoveryAttemptCommit(route).publish(record,verify={store().verifyPrepared(record)},onSelected={},finish={finished=true})
        assertTrue(record.matchesSelected(selected));assertTrue(finished)
        assertEquals("ORIGINAL_END",File(db,"forgemind.db").readText())
    }

    @Test fun ordinaryJournalWireStillDecodesWithTheStrictLegacySchema() {
        val ready=prepared()
        val outer=Json.parseToJsonElement(store().file(ready.id,"attempt.json").readText()).jsonObject
        val payload=outer.getValue("payload").jsonPrimitive.content
        assertFalse("configuration" in Json.parseToJsonElement(payload).jsonObject)
        val legacy=Json{ignoreUnknownKeys=false}.decodeFromString<LegacyAttemptWire>(payload)
        assertEquals(1,legacy.version);assertEquals(ready.id,legacy.id);assertEquals(ready.targetFiles,legacy.targetFiles)
    }
    @Test fun companionAndItsExactSelectionPlanSurviveEveryJournalTransition() {
        val record=creating();File(db,record.target).writeText("checked candidate")
        val plan=selection().planRestored(record.target,record.source!!.revision,record.sourceFingerprint)
        val companion=RecoveryConfigurationCompanion(UUID.randomUUID().toString(),"c".repeat(64),plan)
        val ready=store().preparedWithConfiguration(record,UUID.randomUUID().toString(),emptyList(),companion)
        assertEquals(2,ready.version);assertEquals(companion,store().read(record.id).configuration)
        val selected=store().selected(ready);val complete=store().completed(selected)
        assertEquals(companion,store().read(record.id).configuration);assertEquals(complete,store().read(record.id))
        assertTrue(complete.matchesSelected(plan.selected));assertFalse(complete.matchesSelected(plan.selected.copy(previous=emptyList())))
        assertEquals("QUEUED_END",store().file(record.id,"queued-inputs.json").readText())
    }
    @Test fun mismatchedCompanionCannotAdvanceTheCreatingJournal() {
        val record=creating();File(db,record.target).writeText("checked candidate")
        val route=selection();val plan=route.planRestored(record.target,record.source!!.revision,record.sourceFingerprint)
        val other="forgemind-recovered-${UUID.randomUUID()}.db";File(db,other).writeText("other")
        val wrong=listOf(
            RecoveryConfigurationCompanion(UUID.randomUUID().toString(),"not-a-digest",plan),
            RecoveryConfigurationCompanion(UUID.randomUUID().toString(),"c".repeat(64),plan.copy(sourceFingerprint="d".repeat(64))),
            RecoveryConfigurationCompanion(UUID.randomUUID().toString(),"c".repeat(64),route.planRestored(other,checkNotNull(record.source).revision,record.sourceFingerprint))
        )
        for(companion in wrong) {
            assertThrows(IllegalArgumentException::class.java){store().preparedWithConfiguration(record,UUID.randomUUID().toString(),emptyList(),companion)}
            assertEquals(record,store().read(record.id));assertEquals(record.source,route.read())
        }
    }
    @Test fun versionTwoWithoutACompanionIsRejectedBeforeVerificationOrSelection()=runBlocking {
        val ready=prepared().copy(version=2);val route=selection();val source=route.read();var verified=false
        try{RecoveryAttemptCommit(route).publish(ready,verify={verified=true},onSelected={},finish={});fail()}catch(_:IllegalArgumentException){}
        assertFalse(verified);assertEquals(source,route.read())
    }

    @Test fun ordinarySelectedRecoveryDoesNotInheritTheCompanionShmException() {
        val ready=prepared();val selected=store().selected(ready)
        File(db,ready.target+"-shm").writeText("new shared memory file")
        assertThrows(IllegalStateException::class.java){store().verifyPrepared(selected)}
    }
    @Test fun companionPreparationRequiresACheckpointedCandidateWithoutPersistentWal() {
        val record=creating();File(db,record.target).writeText("checked candidate")
        File(db,record.target+"-wal").writeText("UNCOMMITTED_WAL")
        val plan=selection().planRestored(record.target,checkNotNull(record.source).revision,record.sourceFingerprint)
        val companion=RecoveryConfigurationCompanion(UUID.randomUUID().toString(),"c".repeat(64),plan)
        assertThrows(IllegalArgumentException::class.java){store().preparedWithConfiguration(record,UUID.randomUUID().toString(),emptyList(),companion)}
        assertEquals(record,store().read(record.id));assertTrue(File(db,record.target+"-wal").isFile)
    }
}
