package com.forgemind.app

import com.forgemind.app.data.config.ConfigurationWriteGate
import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.UUID

class ConfigurationSyncTransactionTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString();private val binding="a".repeat(64)
    private class Schedules:HistorySyncScheduleStore {
        override var gate=ConfigurationWriteGate();var tasks=emptyList<ScheduledPrompt>()
        override fun capture()=HistorySyncSchedulePolicy.capture(tasks)
        override fun replace(before:List<ScheduledPrompt>,after:List<ScheduledPrompt>){gate.requireOwnership();check(tasks==before || tasks==after);tasks=after}
    }
    private class Target:ConfigurationSyncParticipant {
        override var gate=ConfigurationWriteGate();override val schedules=Schedules()
        var value=ConfigurationSyncFixture.native();var database="1".repeat(64);var selection="a".repeat(64)
        var owned=false;var uncertainCommit=false;var failPart:ConfigurationSyncPart?=null;var failRefresh=false
        var coldOnly=false;var warmCaptures=0;var warmRefreshes=0;var coldRefreshes=0
        var sessions=setOf("session")
        override fun binding()=selection
        override suspend fun capture(scopes:Set<ConfigurationSyncScope>,cold:Boolean,providers:Set<String>,ssh:Set<String>):ConfigurationSyncNativeValues {
            gate.requireOwnership();if(!cold){check(!coldOnly);warmCaptures++};return value.copy(scopes=scopes,credentialTargets=emptySet())
        }
        override suspend fun databaseFingerprint()=database
        override suspend fun scheduleSessions(ids:Set<String>)=ids.intersect(sessions)
        override suspend fun <T> databaseGuard(action:suspend()->T):T {
            gate.requireOwnership();check(!owned);owned=true;val old=database;val mcp=value.mcp;val ssh=value.ssh;var committed=false
            return try{val result=action();committed=true;if(uncertainCommit){uncertainCommit=false;throw IOException("uncertain commit")};result}
            catch(error:Throwable){if(!committed){database=old;value=value.copy(mcp=mcp,ssh=ssh)};throw error}finally{owned=false}
        }
        override suspend fun matches(part:ConfigurationSyncPart,expected:ConfigurationSyncNativeValues,other:ConfigurationSyncNativeValues)=when(part) {
            ConfigurationSyncPart.CONNECTIONS->value.mcp==expected.mcp && value.ssh==expected.ssh
            ConfigurationSyncPart.PROXY->value.settings.proxySecrets==expected.settings.proxySecrets
            ConfigurationSyncPart.SECRETS->value.settings.secrets==expected.settings.secrets
            ConfigurationSyncPart.PREFERENCES->ConfigurationSyncPreferences.ordinary(value.settings)==ConfigurationSyncPreferences.ordinary(expected.settings)
            ConfigurationSyncPart.LANGUAGE->value.language==expected.language
        }
        override suspend fun apply(part:ConfigurationSyncPart,before:ConfigurationSyncNativeValues,after:ConfigurationSyncNativeValues) {
            gate.requireOwnership();schedules.gate.requireOwnership()
            value=when(part) {
                ConfigurationSyncPart.CONNECTIONS->{check(owned);value.copy(mcp=after.mcp,ssh=after.ssh)}
                ConfigurationSyncPart.PROXY->value.copy(settings=value.settings.copy(proxySecrets=after.settings.proxySecrets))
                ConfigurationSyncPart.SECRETS->value.copy(settings=value.settings.copy(secrets=after.settings.secrets))
                ConfigurationSyncPart.PREFERENCES->value.copy(settings=ConfigurationSyncPreferences.apply(ConfigurationSyncPreferences.ordinary(value.settings),
                    ConfigurationSyncPreferences.ordinary(before.settings),ConfigurationSyncPreferences.ordinary(after.settings)).copy(
                    secrets=value.settings.secrets,proxySecrets=value.settings.proxySecrets))
                ConfigurationSyncPart.LANGUAGE->value.copy(language=after.language)
            }
            if(failPart==part){failPart=null;throw IOException("uncertain native component")}
        }
        override suspend fun refresh(cold:Boolean){if(cold)coldRefreshes++ else {warmRefreshes++;if(failRefresh){failRefresh=false;throw IOException("cache refresh")}}}
        fun restart(){gate=ConfigurationWriteGate();schedules.gate=ConfigurationWriteGate();coldOnly=true}
    }
    private fun files(key:HistorySyncKey)=ConfigurationSyncTransactionJournal(temp.newFolder(),temp.newFolder(),workspace,binding,key,{})
    private fun transaction(files:ConfigurationSyncTransactionJournal,target:Target,blocked:()->Unit={})=
        ConfigurationSyncTransaction(files,target,{action->action()},{},blocked)
    private suspend fun apply(tx:ConfigurationSyncTransaction,target:Target,schedules:List<ScheduledPrompt> = emptyList(),database:suspend()->Unit={target.database="2".repeat(64)}):ConfigurationSyncIntent {
        val expected=ConfigurationSyncFixture.native().wireState();val merged=ConfigurationSyncFixture.native("light").wireState()
        return tx.apply(expected.scopes,expected,merged,schedules,HistorySyncDatabaseChange("1".repeat(64),"2".repeat(64),"3".repeat(64)),database)
    }
    @Test fun completeProtocolRunsOneDatabaseActionAndVerifiesNativeState()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target();var calls=0
            val result=apply(transaction(files,target),target){calls++;target.database="2".repeat(64)}
            assertEquals(1,calls);assertEquals(ConfigurationSyncPhase.COMPLETE,result.phase);assertEquals("light",target.value.settings.strings["dark_mode"])
            assertEquals(result.after.fingerprint(),target.value.fingerprint());assertFalse(target.gate.frozen);assertFalse(target.schedules.gate.frozen)
            assertEquals(1,target.warmRefreshes);assertEquals(result,files.current())}
    }
    @Test fun knownRolledBackDatabaseAbortsWithoutTouchingPreferences()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target()
            try{apply(transaction(files,target),target){throw IOException("rollback")};fail()}catch(_:IOException){}
            assertEquals(ConfigurationSyncPhase.ABORTED,files.current()!!.phase);assertEquals("dark",target.value.settings.strings["dark_mode"])
            assertFalse(target.gate.frozen);assertFalse(target.schedules.gate.frozen)}
    }
    @Test fun uncertainCommittedDatabaseFinishesAfterColdRestartWithoutReplayingDatabaseAction()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target();var calls=0;var blocked=0;target.uncertainCommit=true
            try{apply(transaction(files,target){blocked++},target){calls++;target.database="2".repeat(64)};fail()}catch(_:IOException){}
            assertEquals(ConfigurationSyncPhase.PREPARED,files.current()!!.phase);assertTrue(target.gate.frozen);assertTrue(blocked>0)
            target.restart();transaction(files,target).startup()
            assertEquals(1,calls);assertEquals(ConfigurationSyncPhase.COMPLETE,files.current()!!.phase)
            assertEquals("light",target.value.settings.strings["dark_mode"]);assertTrue(target.coldRefreshes>0);assertFalse(target.gate.frozen)}
    }
    @Test fun interruptedPreferencesCommitRetriesOnlyAuthenticatedNativeComponents()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target();target.failPart=ConfigurationSyncPart.PREFERENCES;var calls=0
            try{apply(transaction(files,target),target){calls++;target.database="2".repeat(64)};fail()}catch(_:IOException){}
            assertEquals("light",target.value.settings.strings["dark_mode"]);assertTrue(files.current()!!.phase.pending)
            target.restart();transaction(files,target).startup();assertEquals(1,calls);assertEquals(ConfigurationSyncPhase.COMPLETE,files.current()!!.phase)}
    }
    @Test fun thirdExternalValueBlocksRecoveryAndKeepsCompleteRetainedInput()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target();target.failPart=ConfigurationSyncPart.PREFERENCES
            try{apply(transaction(files,target),target);fail()}catch(_:IOException){}
            val retained=files.current()!!;target.value=target.value.copy(settings=target.value.settings.copy(strings=target.value.settings.strings+("dark_mode" to "THIRD")))
            target.restart();var blocked=false;try{transaction(files,target){blocked=true}.startup();fail()}catch(_:IllegalStateException){}
            assertTrue(blocked);assertEquals(retained,files.current());assertEquals("THIRD",target.value.settings.strings["dark_mode"]);assertTrue(target.gate.frozen)}
    }
    @Test fun selectionChangeCannotReplayAValidJournalIntoAnotherDatabase()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target();target.uncertainCommit=true
            try{apply(transaction(files,target),target);fail()}catch(_:IOException){}
            target.restart();target.selection="b".repeat(64);try{transaction(files,target).startup();fail()}catch(_:IllegalStateException){}
            assertEquals("dark",target.value.settings.strings["dark_mode"]);assertTrue(files.current()!!.phase.pending)}
    }
    @Test fun unselectedLocalEditDuringUploadIsPreservedInFreshJournalPreimage()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target()
            target.value=target.value.copy(settings=target.value.settings.copy(strings=target.value.settings.strings+("future_setting" to "NEW_LOCAL")))
            val record=apply(transaction(files,target),target)
            assertEquals("NEW_LOCAL",record.before.settings.strings["future_setting"]);assertEquals("NEW_LOCAL",target.value.settings.strings["future_setting"])}
    }
    @Test fun selectedLocalEditDuringUploadRejectsBeforeCreatingAnyOperation()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target()
            target.value=target.value.copy(settings=target.value.settings.copy(strings=target.value.settings.strings+("dark_mode" to "LOCAL_EDIT")))
            try{apply(transaction(files,target),target);fail()}catch(_:IllegalStateException){}
            assertNull(files.current());assertFalse(target.gate.frozen);assertFalse(target.schedules.gate.frozen)}
    }
    @Test fun cacheRefreshFailureRemainsPendingAndColdRecoveryDoesNotRequireWarmInitialization()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target();target.failRefresh=true
            try{apply(transaction(files,target),target);fail()}catch(_:IOException){}
            assertEquals(ConfigurationSyncPhase.LANGUAGE_APPLIED,files.current()!!.phase)
            target.restart();transaction(files,target).startup();assertEquals(ConfigurationSyncPhase.COMPLETE,files.current()!!.phase);assertEquals(1,target.warmCaptures)}
    }
    @Test fun newSchedulesStayDisabledAndCompletedJournalNeverReplaysThem()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target()
            val task=HistorySyncSchedulePolicy.wire(ScheduledPrompt("task","session","Task","Prompt",dateTime="2030-01-01T10:00:00",enabled=true,nextRunAt=123))
            apply(transaction(files,target),target,listOf(task));assertFalse(target.schedules.tasks.single().enabled);assertEquals(0L,target.schedules.tasks.single().nextRunAt)
            val modified=target.schedules.tasks.single().copy(prompt="NEW_LOCAL_PROMPT")
            target.schedules.tasks=listOf(modified);target.restart();transaction(files,target).startup();assertEquals(listOf(modified),target.schedules.tasks)}
    }
    @Test fun missingNewScheduleReferenceRollsBackDatabaseBeforePreferences()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->val files=files(key);val target=Target();target.sessions=emptySet()
            val task=HistorySyncSchedulePolicy.wire(ScheduledPrompt("task","missing","Task","Prompt",dateTime="2030-01-01T10:00:00"))
            try{apply(transaction(files,target),target,listOf(task));fail()}catch(_:IllegalStateException){}
            assertEquals("1".repeat(64),target.database);assertEquals("dark",target.value.settings.strings["dark_mode"])
            assertEquals(ConfigurationSyncPhase.ABORTED,files.current()!!.phase)}
    }
    @Test fun unreadableJournalBlocksBeforeAnyNativeCapture()=runBlocking {
        val root=temp.newFolder();val metadata=temp.newFolder()
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->ConfigurationSyncTransactionJournal(root,metadata,workspace,binding,key,{}).prepare(ConfigurationSyncFixture.intent(workspace,binding))}
        HistorySyncKey.fromMaterial(ByteArray(32){7}).use{wrong->val files=ConfigurationSyncTransactionJournal(root,metadata,workspace,binding,wrong,{});val target=Target();var blocked=false
            try{transaction(files,target){blocked=true}.startup();fail()}catch(_:Exception){}
            assertTrue(blocked);assertEquals(0,target.warmCaptures);assertEquals("dark",target.value.settings.strings["dark_mode"])}
    }
}
