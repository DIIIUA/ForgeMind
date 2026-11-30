package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import org.junit.Assert.*
import org.junit.Test

internal fun syncTask(id:String="task",prompt:String="Owner prompt",enabled:Boolean=true)=
    ScheduledPrompt(id,"s","Task",prompt,"once","2099-01-01T00:00:00Z","UTC",enabled=enabled,
        revision=2,nextRunAt=123,lastStatus="Local",lastError="Old error",lastRunAt=44)

class HistorySyncSchedulePolicyTests {
    @Test fun unchangedLocalActivationAndRuntimeStateArePreservedExactly() {
        val local=syncTask();assertEquals(listOf(local),HistorySyncSchedulePolicy.after(listOf(local),listOf(HistorySyncSchedulePolicy.wire(local))))
    }
    @Test fun changedAndNewRemoteTasksCannotEnableOrRunOnThisDevice() {
        val local=syncTask()
        val after=HistorySyncSchedulePolicy.after(listOf(local),listOf(
            HistorySyncSchedulePolicy.wire(local.copy(prompt="Remote changed")),HistorySyncSchedulePolicy.wire(syncTask("new"))))
        assertTrue(after.all{!it.enabled && it.nextRunAt==0L && it.lastRunAt==0L})
        assertEquals("Remote changed",after.single{it.id=="task"}.prompt)
        assertEquals(listOf("new","task"),after.map{it.id})
    }
    @Test fun remoteDeletionDoesNotInventAnEmptyReplacementOrChangeAnotherTask() {
        val keep=syncTask("keep");val remove=syncTask("remove")
        assertEquals(listOf(keep),HistorySyncSchedulePolicy.after(listOf(keep,remove),listOf(HistorySyncSchedulePolicy.wire(keep))))
    }
    @Test fun executableStateInWireInputIsRejectedRatherThanHonoured() {
        try{HistorySyncSchedulePolicy.after(emptyList(),listOf(syncTask()));fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun exactNativeFingerprintIncludesActivationButLogicalWireDoesNot() {
        val before=syncTask();val toggled=before.copy(enabled=false,nextRunAt=0)
        assertNotEquals(HistorySyncSchedulePolicy.fingerprint(listOf(before)),HistorySyncSchedulePolicy.fingerprint(listOf(toggled)))
        assertEquals(HistorySyncSchedulePolicy.wire(before),HistorySyncSchedulePolicy.wire(toggled))
    }
    @Test fun duplicateIdsAndOversizedListsAreRejectedBeforeStaging() {
        for(tasks in listOf(listOf(syncTask(),syncTask()),(0..100).map{syncTask(it.toString())})) {
            try{HistorySyncSchedulePolicy.validate(tasks);fail()}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun fingerprintIsOrderIndependentWithoutDroppingTheCompletePrompt() {
        val a=syncTask("a","世界🙂".repeat(5000)+"PROMPT_END");val b=syncTask("b")
        assertEquals(HistorySyncSchedulePolicy.fingerprint(listOf(a,b)),HistorySyncSchedulePolicy.fingerprint(listOf(b,a)))
        assertNotEquals(HistorySyncSchedulePolicy.fingerprint(listOf(a,b)),HistorySyncSchedulePolicy.fingerprint(listOf(a.copy(prompt=a.prompt+"x"),b)))
    }
    @Test fun retainedIntentCanUseAnOlderTranslatedLabelWithoutChangingExecutableState() {
        val before=listOf(syncTask())
        val after=HistorySyncSchedulePolicy.after(before,listOf(HistorySyncSchedulePolicy.wire(syncTask(prompt="Changed"))))
            .map{it.copy(lastStatus="Received from sync: disabled")}
        HistorySyncSchedulePolicy.validateTransition(before,after)
        try{HistorySyncSchedulePolicy.validateTransition(before,after.map{it.copy(enabled=true)});fail()}catch(_:IllegalArgumentException){}
    }
}
