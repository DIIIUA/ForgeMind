package com.forgemind.app

import com.forgemind.app.data.recovery.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class DatabaseSelectionFilesTests {
    @get:Rule val temp=TemporaryFolder()
    private val db get()=File(temp.root,"databases").apply{mkdirs()}
    private val state get()=File(temp.root,"routing")
    private fun store()=DatabaseSelectionFiles(state,db,{})
    private fun target()="forgemind-recovered-${UUID.randomUUID()}.db".also{File(db,it).writeText("prepared native fixture")}
    @Test fun fingerprintDetectsSameRevisionChangeIncludingInitializedFlag() {
        val route=store();val before=route.initialize(false);val fingerprint=route.rawFingerprint()
        File(db,"forgemind.db").writeText("newly initialized DB");route.markInitialized(before)
        assertEquals(0L,route.read().revision)
        assertThrows(IllegalStateException::class.java){route.selectRestored(target(),0,fingerprint)}
        assertEquals("forgemind.db",route.read().active)
    }
    @Test fun matchingCompleteSourceFingerprintAllowsOneSelectionAndRejectsAStaleRetry() {
        File(db,"forgemind.db").writeText("original");val route=store();route.initialize(true)
        val fingerprint=route.rawFingerprint();val next=target();assertEquals(next,route.selectRestored(next,0,fingerprint).active)
        assertThrows(IllegalStateException::class.java){route.selectRestored(target(),0,fingerprint)}
        assertEquals(next,route.read().active);assertEquals("original",File(db,"forgemind.db").readText())
    }
    @Test fun incorrectFingerprintCannotChangeRoutingOrItsPriorCopy() {
        File(db,"forgemind.db").writeText("original");val route=store();route.initialize(true)
        val bytes=File(state,"database-choice.json").readBytes()
        assertThrows(IllegalStateException::class.java){route.selectRestored(target(),0,"0".repeat(64))}
        assertArrayEquals(bytes,File(state,"database-choice.json").readBytes());assertFalse(File(state,"database-choice.previous.json").exists())
    }

    @Test fun planningIsReadOnlyAndPredictsTheExactPublishedFingerprint() {
        File(db,"forgemind.db").writeText("ORIGINAL_END");val route=store();val old=route.initialize(true)
        val bytes=File(state,"database-choice.json").readBytes();val plan=route.planRestored(target(),old.revision,route.rawFingerprint())
        assertEquals(old,route.read());assertArrayEquals(bytes,File(state,"database-choice.json").readBytes())
        assertFalse(File(state,"database-choice.previous.json").exists())
        assertEquals(plan.selected,route.publishPlan(plan));assertEquals(plan.selectedFingerprint,route.rawFingerprint())
        assertArrayEquals(bytes,File(state,"database-choice.previous.json").readBytes());assertEquals("ORIGINAL_END",File(db,"forgemind.db").readText())
    }
    @Test fun exactPlanCanResumeWithoutIncreasingRevisionOrRewritingHistory() {
        File(db,"forgemind.db").writeText("original");val route=store();val old=route.initialize(true)
        val plan=route.planRestored(target(),old.revision);route.publishPlan(plan)
        val previous=File(state,"database-choice.previous.json").readBytes();val selected=File(state,"database-choice.json").readBytes()
        assertEquals(plan.selected,store().publishPlan(plan))
        assertArrayEquals(previous,File(state,"database-choice.previous.json").readBytes())
        assertArrayEquals(selected,File(state,"database-choice.json").readBytes());assertEquals(1L,route.read().revision)
    }
    @Test fun stalePlanCannotPublishOverASameRevisionInitializationChange() {
        val route=store();val old=route.initialize(false);val plan=route.planRestored(target(),old.revision)
        File(db,"forgemind.db").writeText("initialized");route.markInitialized(old)
        assertThrows(IllegalStateException::class.java){route.publishPlan(plan)}
        assertEquals("forgemind.db",route.read().active);assertTrue(route.read().initialized)
    }
    @Test fun anotherChosenTargetInvalidatesAnEarlierPlanWithoutChangingEitherDatabase() {
        File(db,"forgemind.db").writeText("original");val route=store();route.initialize(true)
        val first=route.planRestored(target(),0);val second=route.planRestored(target(),0)
        route.publishPlan(first)
        assertThrows(IllegalStateException::class.java){route.publishPlan(second)}
        assertEquals(first.selected,route.read());assertTrue(File(db,second.selected.active).isFile)
    }
    @Test fun aMissingTargetCannotTurnAPlanIntoAnEmptySelectedDatabase() {
        File(db,"forgemind.db").writeText("original");val route=store();val old=route.initialize(true)
        val plan=route.planRestored(target(),0);check(File(db,plan.selected.active).delete())
        assertThrows(IllegalStateException::class.java){route.publishPlan(plan)};assertEquals(old,route.read())
    }
    @Test fun repairPlanPreservesTheDamagedRouteAndPredictsItsReplacement() {
        File(db,"forgemind.db").writeText("original");val route=store();route.initialize(true)
        val damaged="damaged routing metadata";File(state,"database-choice.json").writeText(damaged)
        val source=route.rawFingerprint();val plan=route.planRepairRestored(target(),source)
        assertNull(plan.source);assertTrue(plan.repair);assertEquals(damaged,File(state,"database-choice.json").readText())
        route.publishPlan(plan);assertEquals(plan.selectedFingerprint,route.rawFingerprint())
        assertEquals(damaged,File(state,"database-choice.previous.json").readText());assertTrue("forgemind.db" in route.read().previous)
    }
    @Test fun missingRouteRepairPlanDoesNotGuessThatAnExistingDatabaseIsEmpty() {
        File(db,"forgemind.db").writeText("original");val route=store();val plan=route.planRepairRestored(target(),null)
        assertFalse(File(state,"database-choice.json").exists());assertNull(plan.sourceFingerprint)
        route.publishPlan(plan);assertEquals(plan.selected,route.read());assertEquals(plan.selectedFingerprint,route.rawFingerprint())
        assertTrue("forgemind.db" in route.read().previous);assertEquals("original",File(db,"forgemind.db").readText())
    }
    @Test fun alteredPlanFingerprintIsRejectedBeforeWritingRoutingOrItsBackup() {
        File(db,"forgemind.db").writeText("original");val route=store();val old=route.initialize(true)
        val plan=route.planRestored(target(),0).copy(selectedFingerprint="0".repeat(64))
        assertThrows(IllegalArgumentException::class.java){route.publishPlan(plan)}
        assertEquals(old,route.read());assertFalse(File(state,"database-choice.previous.json").exists())
    }
    @Test fun equalSelectedValuesWithDifferentBytesDoNotAuthorizeAStaleBinding() {
        File(db,"forgemind.db").writeText("original");val route=store();route.initialize(true)
        val plan=route.planRestored(target(),0);route.publishPlan(plan)
        val file=File(state,"database-choice.json");file.writeText(" "+file.readText())
        assertEquals(plan.selected,route.read());assertNotEquals(plan.selectedFingerprint,route.rawFingerprint())
        assertThrows(IllegalStateException::class.java){route.publishPlan(plan)}
    }
    @Test fun uncertainSelectionBarrierResumesTheSameExactPlan() {
        File(db,"forgemind.db").writeText("original");var armed=false;lateinit var route:DatabaseSelectionFiles
        val name="forgemind-recovered-${UUID.randomUUID()}.db"
        route=DatabaseSelectionFiles(state,db,{if(armed && runCatching{route.read().active==name}.getOrDefault(false)){armed=false;throw java.io.IOException("synthetic selection sync failure")}})
        route.initialize(true);File(db,name).writeText("prepared native fixture")
        val plan=route.planRestored(name,0);armed=true
        assertThrows(java.io.IOException::class.java){route.publishPlan(plan)}
        assertEquals(plan.selected,route.read());assertEquals(plan.selected,route.publishPlan(plan));assertEquals(1L,route.read().revision)
    }
}
