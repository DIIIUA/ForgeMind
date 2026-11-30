package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException

class HistorySyncIntentReaderTests {
    @get:Rule val temp=TemporaryFolder()
    private val body="Полный запрос世界🙂".repeat(1400)+"PROMPT_END"
    private fun task(id:String="task",text:String=body)=ScheduledPrompt(id,"s","Имя задачи",text,"once","2099-01-01T00:00:00Z","UTC",
        enabled=true,nextRunAt=987,lastStatus="STATUS_END",lastError="ERROR_END",lastRunAt=123)
    private fun record(before:List<ScheduledPrompt> = listOf(task()),after:List<ScheduledPrompt> = listOf(task()))=
        HistorySyncScheduleIntent(id=UUID.randomUUID().toString(),workspace=UUID.randomUUID().toString(),binding="b".repeat(64),
            beforeDatabase="c".repeat(64),afterDatabase="d".repeat(64),expectedLocal="e".repeat(64),before=before,after=after)
    private fun full(reader:HistorySyncIntentReader,side:HistorySyncIntentSide,section:HistorySyncIntentSection):String {
        val result=StringBuilder();var at=0L;var count=0
        while(true){val page=reader.page("task",side,section,at,limit=19);assertFalse(page.missing);assertEquals(at,page.offset)
            result.append(page.text);assertTrue(++count<20000);val next=page.nextOffset?:break;assertTrue(next>at);at=next}
        return result.toString()
    }
    @Test fun promptPagesPreserveEveryUnicodeCharacterAndTheCompleteTailOnBothSides() {
        HistorySyncIntentReader(record(),temp.root).use{assertEquals(body,full(it,HistorySyncIntentSide.BEFORE,HistorySyncIntentSection.PROMPT))
            assertEquals(body,full(it,HistorySyncIntentSide.AFTER,HistorySyncIntentSection.PROMPT))}
    }
    @Test fun allFieldsIncludeActivationRunStateAndErrorWithoutAnyExecution() {
        HistorySyncIntentReader(record(),temp.root).use{reader->val details=full(reader,HistorySyncIntentSide.BEFORE,HistorySyncIntentSection.DETAILS)
            for(value in listOf("PROMPT_END","enabled:\ntrue","nextRunAt:\n987","STATUS_END","ERROR_END","lastRunAt:\n123"))assertTrue(value,details.contains(value))
            assertEquals(listOf(HistorySyncIntentTask("task","Имя задачи")),reader.tasks())}
    }
    @Test fun addedAndRemovedTasksRemainDistinctFromAnExistingEmptySection() {
        val removed=task("removed");val added=HistorySyncSchedulePolicy.wire(task("added"))
        HistorySyncIntentReader(record(listOf(removed),listOf(added)),temp.root).use{reader->
            assertEquals(setOf("removed","added"),reader.tasks().map{it.id}.toSet())
            assertTrue(reader.page("removed",HistorySyncIntentSide.AFTER,HistorySyncIntentSection.PROMPT).missing)
            assertTrue(reader.page("added",HistorySyncIntentSide.BEFORE,HistorySyncIntentSection.PROMPT).missing)
            assertFalse(reader.page("added",HistorySyncIntentSide.AFTER,HistorySyncIntentSection.PROMPT).missing)}
    }
    @Test fun equalHistoryHashesInAnotherDatabaseSelectionNeverAuthorizeReplay() {
        val value=record();HistorySyncIntentReader(value,temp.root).use{reader->
            assertEquals(HistorySyncIntentMatch.BEFORE,reader.currentMatch(HistorySyncIntentCurrent(value.binding,value.beforeDatabase)))
            assertEquals(HistorySyncIntentMatch.AFTER,reader.currentMatch(HistorySyncIntentCurrent(value.binding,value.afterDatabase)))
            assertEquals(HistorySyncIntentMatch.OTHER,reader.currentMatch(HistorySyncIntentCurrent(value.binding,"f".repeat(64))))
            assertEquals(HistorySyncIntentMatch.DIFFERENT_SELECTION,reader.currentMatch(HistorySyncIntentCurrent("a".repeat(64),value.afterDatabase)))
            assertEquals(HistorySyncIntentMatch.UNAVAILABLE,reader.currentMatch(null))}
        HistorySyncIntentReader(value.copy(afterDatabase=value.beforeDatabase),temp.root).use{
            assertEquals(HistorySyncIntentMatch.BOTH,it.currentMatch(HistorySyncIntentCurrent(value.binding,value.beforeDatabase)))}
    }
    @Test fun cancellationUnknownIdAndCloseKeepAllUnrelatedFiles() {
        val original=File(temp.root,"retained-original").also{it.writeText("KEEP")};val reader=HistorySyncIntentReader(record(),temp.root)
        try{reader.page("task",HistorySyncIntentSide.BEFORE,HistorySyncIntentSection.PROMPT,cancelled={throw CancellationException()});fail()}catch(_:CancellationException){}
        try{reader.page("foreign",HistorySyncIntentSide.BEFORE,HistorySyncIntentSection.DETAILS);fail()}catch(_:IllegalArgumentException){}
        reader.page("task",HistorySyncIntentSide.AFTER,HistorySyncIntentSection.DETAILS);reader.close();reader.close()
        assertEquals(listOf(original.name),temp.root.listFiles()!!.map{it.name})
        try{reader.tasks();fail()}catch(_:IllegalStateException){}
    }
    @Test fun aLegitimateEmptyScheduleSetStillExposesOperationPhaseAndScopeWithoutInventingTasks() {
        val value=record(emptyList(),emptyList());HistorySyncIntentReader(value,temp.root).use{
            assertTrue(it.tasks().isEmpty());assertEquals(value.id,it.record.id);assertEquals(value.binding,it.record.binding)
            assertEquals(HistorySyncSchedulePhase.PREPARED,it.record.phase)}
    }
}
