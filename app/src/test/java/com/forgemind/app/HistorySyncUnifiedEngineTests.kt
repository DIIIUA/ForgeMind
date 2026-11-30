package com.forgemind.app

import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.config.ConfigurationWriteGate
import com.forgemind.app.data.db.*
import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** Real HTTP/crypto/merge/encrypted cursors/reviews. Native adapters below are synthetic, not Room/Keystore. */
class HistorySyncUnifiedEngineTests {
    @get:Rule val temp=TemporaryFolder()
    private val prefs=ConfigurationSyncScope.SETTINGS
    private val secrets=ConfigurationSyncScope.SECRETS
    private val dark=ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"dark_mode")
    private val secret=ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"api_key_probe")
    private inner class Local(val workspace:String,val root:File):HistorySyncLocalTarget {
        override var configurationScopes=setOf(prefs)
        val values=linkedMapOf<ConfigurationSyncKey,JsonElement>()
        val sessions=linkedMapOf<String,ChatSessionEntity>();val messages=linkedMapOf<String,ChatMessageEntity>()
        var applies=0;var ignoreConfiguration=false;var invalid=false
        fun chat(id:String,title:String=id){sessions[id]=ChatSessionEntity(id,title,createdAt=1,updatedAt=1)}
        fun message(body:String){messages["m"]=ChatMessageEntity("m","s",0,"ASSISTANT",body,"THINKING_END",createdAt=1)}
        fun setting(key:ConfigurationSyncKey,value:String){values[key]=JsonPrimitive(value)}
        fun configuration()=if(configurationScopes.isEmpty())null else ConfigurationSyncState(scopes=configurationScopes,
            rows=values.filterKeys{it.kind.scope in configurationScopes}.map{ConfigurationSyncRow(it.key,it.value)})
        fun snapshot()=HistorySyncSnapshot.captureWithConfiguration(workspace,root,configuration=configuration()){sink->
            sessions.values.forEach{sink.accept(ArchiveKind.Sessions,it)};messages.values.forEach{sink.accept(ArchiveKind.Messages,it)}}
        override suspend fun capture()=snapshot()
        override suspend fun validate(merged:HistorySyncSnapshot){check(!invalid);HistorySyncNativeGraph.validate(merged,root)}
        override suspend fun apply(expectedFingerprint:String,merged:HistorySyncSnapshot) {
            snapshot().use{check(it.fingerprint()==expectedFingerprint)}
            sessions.clear();sessions.putAll(merged.rows(ArchiveKind.Sessions).associateBy{it.id})
            messages.clear();messages.putAll(merged.rows(ArchiveKind.Messages).associateBy{it.id})
            if(!ignoreConfiguration) {
                values.keys.filter{it.kind.scope in configurationScopes}.toList().forEach(values::remove)
                merged.configuration?.rows?.filter{it.key.kind.scope in configurationScopes}?.forEach{values[it.key]=it.value}
            }
            applies++
        }
    }
    private inner class Client(val remote:SyncTestRemote):AutoCloseable {
        val root=temp.newFolder();val local=Local(remote.workspace,root)
        val key=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()});val protocol=remote.protocol(root,key)
        fun cursor(supported:Boolean=true)=HistorySyncFileCursor(File(root,"cursor"),root,remote.workspace,"a".repeat(64),key,{},supported)
        fun review()=HistorySyncReviewStore(File(root,"reviews"),root,HistorySyncReviewScope("b".repeat(64),remote.workspace,"a".repeat(64),1),{},true)
        fun engine(supported:Boolean=true)=HistorySyncEngine(remote.workspace,protocol,local,cursor(supported),root,
            configurationSupported=supported,configurationReview={token,history,config,left,right->
                review().saveWithConfiguration(token,history,config,left,right,key);Unit},
            review={token,history,left,right->review().save(token,history,left,right,key);Unit})
        suspend fun revision()=cursor().load()?.let{try{it.revision}finally{it.snapshot.close()}}
        override fun close()=key.close()
    }
    private suspend fun remote(client:Client):HistorySyncSnapshot {
        val head=checkNotNull(client.protocol.current());val file=client.protocol.downloadSnapshot(head.pointer.current)
        return try{HistorySyncSnapshot.readWithConfiguration(file,client.root,client.remote.workspace,ConfigurationSyncScope.entries.toSet())}finally{file.delete()}
    }
    private suspend fun conflict(client:Client):HistorySyncConflicts = try{client.engine().synchronize();error("Expected conflicts")}catch(error:HistorySyncConflicts){error}

    @Test fun twoDevicesExchangeCompleteHistoryAndSettingsUsingColdEncryptedCursors()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            val tail="Полный ответ🙂".repeat(9000)+"RESPONSE_TAIL"
            a.local.chat("s");a.local.message(tail);a.local.setting(dark,"dark");a.engine().synchronize()
            b.local.chat("b");b.engine().synchronize();a.engine().synchronize()
            assertEquals(a.local.sessions,b.local.sessions);assertEquals(tail,b.local.messages.getValue("m").content)
            assertEquals("THINKING_END",b.local.messages.getValue("m").thinking)
            assertEquals(JsonPrimitive("dark"),b.local.values[dark]);assertEquals(a.revision(),b.revision())
            val result=b.engine().synchronize();assertFalse(result.published)
        }}}
    }
    @Test fun aConfigurationOnlyEditPublishesANewRemoteRevision()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.setting(dark,"dark");a.engine().synchronize();b.engine().synchronize()
            val previous=a.revision();a.local.setting(dark,"light");val next=a.engine().synchronize()
            assertTrue(next.published);assertNotEquals(previous,next.revision)
            b.engine().synchronize();assertEquals(JsonPrimitive("light"),b.local.values[dark]);assertEquals(next.revision,b.revision())
        }}}
    }
    @Test fun failedConfigurationReadbackCannotAdvanceTheLocalCursor()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.chat("s");a.local.setting(dark,"dark");a.engine().synchronize();b.local.ignoreConfiguration=true
            try{b.engine().synchronize();fail()}catch(_:IllegalStateException){}
            assertNull(b.revision());assertEquals(1,b.local.applies);assertNull(b.local.values[dark]);assertTrue(b.local.sessions.containsKey("s"))
        }}}
    }
    @Test fun unselectedSecretsStayOnServerAndDoNotReplaceLocalSecrets()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.configurationScopes=setOf(prefs,secrets);a.local.setting(dark,"dark");a.local.setting(secret,"REMOTE_SECRET_TAIL");a.engine().synchronize()
            b.local.setting(secret,"LOCAL_SECRET_TAIL");b.local.chat("b");b.engine().synchronize()
            assertEquals(JsonPrimitive("LOCAL_SECRET_TAIL"),b.local.values[secret])
            remote(b).use{assertEquals(JsonPrimitive("REMOTE_SECRET_TAIL"),it.configuration!!.rows.single{row->row.key==secret}.value)}
            b.cursor().load()!!.snapshot.use{assertTrue(secrets in it.configuration!!.scopes)}
        }}}
    }
    @Test fun optingOutOfAllConfigurationStillSynchronizesHistoryAndPreservesTheTransportUnion()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.setting(dark,"dark");a.local.chat("s");a.engine().synchronize();b.engine().synchronize()
            b.local.configurationScopes=emptySet();b.local.setting(dark,"LOCAL_UNSELECTED");b.local.chat("b");b.engine().synchronize()
            assertEquals(JsonPrimitive("LOCAL_UNSELECTED"),b.local.values[dark])
            remote(b).use{assertEquals(JsonPrimitive("dark"),it.configuration!!.rows.single().value);assertTrue("b" in it.ids(ArchiveKind.Sessions))}
            assertFalse(b.engine().synchronize().published)
        }}}
    }
    @Test fun observedEmptyConfigurationDeletesOnlyAgainstTheSharedBase()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.setting(dark,"dark");a.engine().synchronize();b.engine().synchronize()
            a.local.values.remove(dark);a.engine().synchronize();b.engine().synchronize()
            assertFalse(dark in b.local.values);remote(b).use{assertEquals(setOf(prefs),it.configuration!!.scopes);assertTrue(it.configuration!!.rows.isEmpty())}
        }}}
    }
    @Test fun configurationConflictsPersistFullUnicodePagesAndResolveAfterColdReopen()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.setting(dark,"dark");a.engine().synchronize();b.engine().synchronize()
            val left="Локальная🙂".repeat(4000)+"LOCAL_TAIL";val right="Удалённая🧠".repeat(4000)+"REMOTE_TAIL"
            a.local.setting(dark,right);b.local.setting(dark,left);a.engine().synchronize()
            val error=conflict(b);assertTrue(error.conflicts.isEmpty());assertEquals(1,error.count)
            val review=checkNotNull(b.review().current(b.key));assertEquals(1,review.count)
            val legacy=HistorySyncReviewStore(File(b.root,"reviews"),b.root,review.scope,{})
            assertThrows(IllegalStateException::class.java){legacy.current(b.key)}
            assertThrows(IllegalStateException::class.java){legacy.open(review,b.key)}
            b.review().open(review,b.key).use{reader->
                val text=StringBuilder();var offset=0L
                while(true){val page=reader.configurationPage(dark,HistorySyncSide.LOCAL,offset,211);text.append(page.text);offset=page.nextOffset?:break}
                assertEquals(left,Json.parseToJsonElement(text.toString()).jsonObject.getValue("value").jsonPrimitive.content)
            }
            val choice=b.review().decisionsWithConfiguration(review,emptyMap(),mapOf(dark to HistorySyncSide.REMOTE),b.key)
            b.engine().synchronize(b.review().resolution(choice,b.key));assertEquals(JsonPrimitive(right),b.local.values[dark])
        }}}
    }
    @Test fun mixedHistoryAndConfigurationConflictsRequireCompleteIndependentChoices()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.chat("s");a.local.message("BASE");a.local.setting(dark,"dark");a.engine().synchronize();b.engine().synchronize()
            a.local.message("REMOTE_MESSAGE");a.local.setting(dark,"light");a.engine().synchronize()
            b.local.message("LOCAL_MESSAGE");b.local.setting(dark,"local");assertEquals(2,conflict(b).count)
            val review=checkNotNull(b.review().current(b.key));val history=mapOf(HistorySyncRecordKey("messages","m") to HistorySyncSide.LOCAL)
            try{b.review().decisions(review,history,b.key);fail()}catch(_:IllegalArgumentException){}
            try{b.review().decisionsWithConfiguration(review,emptyMap(),mapOf(dark to HistorySyncSide.REMOTE),b.key);fail()}catch(_:IllegalArgumentException){}
            val choice=b.review().decisionsWithConfiguration(review,history,mapOf(dark to HistorySyncSide.REMOTE),b.key)
            b.engine().synchronize(b.review().resolution(choice,b.key))
            assertEquals("LOCAL_MESSAGE",b.local.messages.getValue("m").content);assertEquals(JsonPrimitive("light"),b.local.values[dark])
        }}}
    }
    @Test fun aConfigurationEditInvalidatesAnOldCombinedReviewBeforeNativeWrites()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.setting(dark,"base");a.engine().synchronize();b.engine().synchronize()
            a.local.setting(dark,"remote");b.local.setting(dark,"local");a.engine().synchronize();val old=conflict(b)
            val applies=b.local.applies;val revision=b.revision();b.local.setting(dark,"NEW_LOCAL")
            try{b.engine().synchronize(HistorySyncResolution(old.previewToken,emptyMap(),mapOf(dark to HistorySyncSide.REMOTE)));fail()}
            catch(_:HistorySyncStalePreview){}
            assertEquals(applies,b.local.applies);assertEquals(revision,b.revision());assertEquals(JsonPrimitive("NEW_LOCAL"),b.local.values[dark])
        }}}
    }
    @Test fun legacyClientsRejectHybridRemoteAndHybridLocalCursorsWithoutApplying()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.setting(dark,"dark");a.engine().synchronize();b.local.configurationScopes=emptySet()
            try{b.engine(false).synchronize();fail()}catch(_:IllegalStateException){}
            assertEquals(0,b.local.applies)
            try{a.cursor(false).load();fail()}catch(_:IllegalStateException){}
            a.cursor().load()!!.snapshot.use{assertEquals(JsonPrimitive("dark"),it.configuration!!.rows.single().value)}
        }}}
    }
    @Test fun encryptedHistoryPreimageRetainsConfigurationAndNeverStoresPlainSecretTails()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->
            a.local.configurationScopes=setOf(prefs,secrets);a.local.setting(secret,"ENCRYPTED_SECRET_TAIL");a.local.setting(dark,"dark");a.engine().synchronize()
            val before=File(a.root,"cursor").listFiles()!!.single{it.extension=="before"}
            a.cursor().retainedBefore(before.nameWithoutExtension,HistorySyncHashes.file(before)).use{snapshot->
                assertEquals(JsonPrimitive("ENCRYPTED_SECRET_TAIL"),snapshot.configuration!!.rows.single{it.key==secret}.value)}
            File(a.root,"cursor").listFiles()!!.filter{it.extension in setOf("before","cursor")}.forEach{
                assertFalse(it.readBytes().toString(Charsets.ISO_8859_1).contains("ENCRYPTED_SECRET_TAIL"))}
        }}
    }
    @Test fun nativeValidationFailurePrecedesPreimageAndRemotePublicationForHybridData()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->
            a.local.setting(dark,"dark");a.local.invalid=true
            try{a.engine().synchronize();fail()}catch(_:IllegalStateException){}
            assertNull(a.protocol.current());assertNull(a.revision());assertEquals(0,a.local.applies)
            assertTrue(File(a.root,"cursor").listFiles()!!.none{it.extension=="before"})
        }}
    }
    @Test fun anEditDuringRemotePublicationLeavesTheOldCursorAndRequiresFreshReview()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->
            a.local.setting(dark,"dark");server.beforeHeadPut={a.local.setting(dark,"NEW_LOCAL")}
            try{a.engine().synchronize();fail()}catch(_:IllegalStateException){}
            assertNull(a.revision());assertEquals(JsonPrimitive("NEW_LOCAL"),a.local.values[dark]);assertEquals(0,a.local.applies)
            assertEquals(1,conflict(a).configurationConflicts.size)
        }}
    }
    @Test fun aNewClientCanAddConfigurationToAnExistingVersionOneHistoryWorkspace()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.configurationScopes=emptySet();a.local.chat("s");a.engine(false).synchronize()
            b.local.setting(dark,"dark");val next=b.engine().synchronize();assertTrue(next.published)
            remote(b).use{assertEquals(setOf("s"),it.ids(ArchiveKind.Sessions));assertEquals(JsonPrimitive("dark"),it.configuration!!.rows.single().value)}
        }}}
    }
    @Test fun unconflictedConfigurationKeysCannotBeInjectedThroughAResolution()=runBlocking {
        SyncTestRemote().use{server->Client(server).use{a->Client(server).use{b->
            a.local.setting(dark,"base");a.engine().synchronize();b.engine().synchronize()
            a.local.setting(dark,"remote");b.local.setting(dark,"local");a.engine().synchronize()
            val conflict=conflict(b);val revision=b.revision();val applies=b.local.applies
            try{b.engine().synchronize(HistorySyncResolution(conflict.previewToken,emptyMap(),
                mapOf(dark to HistorySyncSide.REMOTE,secret to HistorySyncSide.REMOTE)));fail()}
            catch(_:IllegalArgumentException){}
            assertEquals(revision,b.revision());assertEquals(applies,b.local.applies)
        }}}
    }

    private class ScheduleStore:HistorySyncScheduleStore {
        override val gate=ConfigurationWriteGate();var tasks=emptyList<ScheduledPrompt>()
        override fun capture()=HistorySyncSchedulePolicy.capture(tasks)
        override fun replace(before:List<ScheduledPrompt>,after:List<ScheduledPrompt>){gate.requireOwnership();check(tasks==before || tasks==after);tasks=after}
    }
    private class Native:ConfigurationSyncParticipant {
        override val gate=ConfigurationWriteGate();override val schedules=ScheduleStore()
        var value=ConfigurationSyncFixture.native();var history="1".repeat(64)
        override fun binding()="a".repeat(64)
        override suspend fun capture(scopes:Set<ConfigurationSyncScope>,cold:Boolean,providers:Set<String>,ssh:Set<String>):ConfigurationSyncNativeValues {
            gate.requireOwnership();return value.copy(scopes=scopes)
        }
        override suspend fun databaseFingerprint()=value.databaseFingerprint(history)
        override suspend fun scheduleSessions(ids:Set<String>)=emptySet<String>()
        override suspend fun <T> databaseGuard(action:suspend()->T):T {gate.requireOwnership();return action()}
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
                ConfigurationSyncPart.CONNECTIONS->value.copy(mcp=after.mcp,ssh=after.ssh)
                ConfigurationSyncPart.PROXY->value.copy(settings=value.settings.copy(proxySecrets=after.settings.proxySecrets))
                ConfigurationSyncPart.SECRETS->value.copy(settings=value.settings.copy(secrets=after.settings.secrets))
                ConfigurationSyncPart.PREFERENCES->value.copy(settings=ConfigurationSyncPreferences.apply(ConfigurationSyncPreferences.ordinary(value.settings),
                    ConfigurationSyncPreferences.ordinary(before.settings),ConfigurationSyncPreferences.ordinary(after.settings)).copy(secrets=value.settings.secrets,proxySecrets=value.settings.proxySecrets))
                ConfigurationSyncPart.LANGUAGE->value.copy(language=after.language)
            }
        }
        override suspend fun refresh(cold:Boolean){}
    }
    @Test fun historyConfigurationBridgeUsesTheCombinedDatabaseIdentityAndOneCallback()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->
            val native=Native();val workspace=UUID.randomUUID().toString();val journal=ConfigurationSyncTransactionJournal(temp.newFolder(),temp.newFolder(),workspace,native.binding(),key,{})
            val bridge=HistorySyncConfigurationCommit(journal,native,setOf(prefs),{it()},{},{error("Unexpected block")})
            bridge.capture{HistorySyncSnapshot.captureWithConfiguration(workspace,temp.newFolder(),configuration=it){}}.use{before->
                val merged=ConfigurationSyncFixture.native("light").copy(scopes=setOf(prefs)).wireState()
                bridge.validate(merged);var calls=0
                bridge.apply(merged,emptyList(),HistorySyncDatabaseChange("1".repeat(64),"2".repeat(64),before.fingerprint())){calls++;native.history="2".repeat(64)}
                bridge.startup();assertEquals(1,calls);assertEquals("light",native.value.settings.strings["dark_mode"])
                assertEquals(ConfigurationSyncPhase.COMPLETE,journal.current()!!.phase);assertFalse(native.gate.frozen)
            }
        }
    }
    @Test fun historyConfigurationBridgeRejectsStaleSelectedValuesBeforePreparingAnIntent()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->
            val native=Native();val workspace=UUID.randomUUID().toString();val journal=ConfigurationSyncTransactionJournal(temp.newFolder(),temp.newFolder(),workspace,native.binding(),key,{})
            val bridge=HistorySyncConfigurationCommit(journal,native,setOf(prefs),{it()},{},{})
            bridge.capture{HistorySyncSnapshot.captureWithConfiguration(workspace,temp.newFolder(),configuration=it){}}.close()
            native.value=ConfigurationSyncFixture.native("light")
            try{bridge.validate(ConfigurationSyncFixture.native().copy(scopes=setOf(prefs)).wireState());fail()}catch(_:IllegalStateException){}
            assertNull(journal.current());assertFalse(native.gate.frozen);assertFalse(native.schedules.gate.frozen)
        }
    }
    @Test fun historyConfigurationBridgeRetainsFreshUnselectedPreferencesInItsNativeJournal()=runBlocking {
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->
            val native=Native();val workspace=UUID.randomUUID().toString();val journal=ConfigurationSyncTransactionJournal(temp.newFolder(),temp.newFolder(),workspace,native.binding(),key,{})
            val bridge=HistorySyncConfigurationCommit(journal,native,setOf(prefs),{it()},{},{error("Unexpected block")})
            bridge.capture{HistorySyncSnapshot.captureWithConfiguration(workspace,temp.newFolder(),configuration=it){}}.use{before->
                native.value=native.value.copy(settings=native.value.settings.copy(strings=native.value.settings.strings+("future_local" to "LATEST_LOCAL")))
                bridge.apply(ConfigurationSyncFixture.native("light").copy(scopes=setOf(prefs)).wireState(),emptyList(),
                    HistorySyncDatabaseChange("1".repeat(64),"2".repeat(64),before.fingerprint())){native.history="2".repeat(64)}
                assertEquals("LATEST_LOCAL",native.value.settings.strings["future_local"])
                assertEquals("LATEST_LOCAL",journal.current()!!.before.settings.strings["future_local"])
            }
        }
    }
}
