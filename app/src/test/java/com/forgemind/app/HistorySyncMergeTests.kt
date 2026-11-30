package com.forgemind.app

import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Test

class HistorySyncMergeTests {
    private val key=HistorySyncRecordKey("messages","m")
    private val a="a".repeat(64);private val b="b".repeat(64);private val c="c".repeat(64)
    private fun index(hash:String?)=if(hash==null)emptyMap() else mapOf(key to hash)
    @Test fun exhaustiveThreeWayTruthTablePreservesConcurrentEditsAndIntentionalDeletions() {
        for(base in listOf(null,a,b,c))for(local in listOf(null,a,b,c))for(remote in listOf(null,a,b,c)) {
            val plan=HistorySyncMerge.plan(index(base),index(local),index(remote))
            val expected=when{local==remote->local;local==base->remote;remote==base->local;else->null}
            val conflict=local!=remote && local!=base && remote!=base
            assertEquals(conflict,plan.conflicts.isNotEmpty())
            if(!conflict){assertEquals(expected,plan.rows[key]?.hash);assertEquals(expected==null && (base!=null || local!=null || remote!=null),key in plan.deleted)}
        }
    }
    @Test fun independentChatEditsAreMergedInsteadOfChoosingOneDeviceSnapshot() {
        val second=key.copy(id="n");val plan=HistorySyncMerge.plan(mapOf(key to a,second to a),mapOf(key to b,second to a),mapOf(key to a,second to c))
        assertEquals(b,plan.rows[key]?.hash);assertEquals(c,plan.rows[second]?.hash);plan.requireResolved()
    }
    @Test fun deletionVersusConcurrentEditIsAnExplicitConflict() {
        val plan=HistorySyncMerge.plan(index(a),emptyMap(),index(b));assertEquals(listOf(HistorySyncConflict(key,a,null,b)),plan.conflicts)
        try{plan.requireResolved();fail()}catch(_:IllegalStateException){}
    }
    @Test fun reviewedDeletionAndEditedVersionCanEachBeSelectedWithoutChangingTheIds() {
        val local=HistorySyncMerge.plan(index(a),emptyMap(),index(b),mapOf(key to HistorySyncSide.LOCAL))
        assertTrue(key in local.deleted)
        val remote=HistorySyncMerge.plan(index(a),emptyMap(),index(b),mapOf(key to HistorySyncSide.REMOTE))
        assertEquals(HistorySyncPick(HistorySyncSide.REMOTE,b),remote.rows[key])
    }
    @Test fun staleOrUnrelatedResolutionsAreRefused() {
        for(resolutions in listOf(mapOf(key to HistorySyncSide.LOCAL),mapOf(key.copy(id="other") to HistorySyncSide.REMOTE))) {
            try{HistorySyncMerge.plan(index(a),index(b),index(a),resolutions);fail()}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun deletedParentWithNewLocalChildIsDetectedBeforeNativeApply() {
        val parent=HistorySyncRecordKey("sessions","s")
        val plan=HistorySyncMerge.plan(mapOf(parent to a),mapOf(parent to a,key to b),emptyMap())
        assertEquals(listOf(HistorySyncDependency(key,parent)),plan.missingParents(sequenceOf(HistorySyncDependency(key,parent))))
    }
    @Test fun unrelatedMemoryScopesAndRecordFamiliesNeverShareAHashSlot() {
        val keys=listOf(HistorySyncRecordKey("memoryNotes","global"),HistorySyncRecordKey("memoryNotes","chat"),HistorySyncRecordKey("sessions","chat"))
        val plan=HistorySyncMerge.plan(emptyMap(),keys.associateWith{a},emptyMap());assertEquals(3,plan.rows.size)
    }
    @Test fun malformedRecordKeysHashesAndUnknownFamiliesFailBeforePlanning() {
        for(k in listOf(key.copy(kind="future-secret"),key.copy(id=""),key.copy(id="x\u0000y")))try{HistorySyncMerge.plan(emptyMap(),mapOf(k to a),emptyMap());fail()}catch(_:IllegalArgumentException){}
        try{HistorySyncMerge.plan(emptyMap(),mapOf(key to "short"),emptyMap());fail()}catch(_:IllegalArgumentException){}
    }
}
