package com.forgemind.app

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

internal object ConfigurationSyncFixture {
    fun native(dark:String="dark")=ConfigurationSyncNativeValues(setOf(ConfigurationSyncScope.SETTINGS),
        PortableSettings(strings=mapOf("dark_mode" to dark,"future_setting" to "UNCHANGED_LOCAL_VALUE")),emptyList(),emptyList(),"ru")
    suspend fun intent(workspace:String,binding:String,beforeDb:String="1".repeat(64),afterDb:String="2".repeat(64)):ConfigurationSyncIntent {
        val before=native();val selected=native("light").wireState();val after=ConfigurationSyncNativeProjection.project(before,selected).desired
        return ConfigurationSyncIntent(id=UUID.randomUUID().toString(),workspace=workspace,binding=binding,beforeDatabase=beforeDb,
            afterDatabase=afterDb,expectedLocal="3".repeat(64),before=before,after=after,selected=selected,beforeSchedules=emptyList(),afterSchedules=emptyList())
    }
}
class ConfigurationSyncTransactionJournalTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString();private val binding="a".repeat(64)
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    private fun journal(root:File,meta:File,key:HistorySyncKey,sync:(File)->Unit={})=ConfigurationSyncTransactionJournal(root,meta,workspace,binding,key,sync)
    private fun reject(action:()->Unit){try{action();fail()}catch(_:Exception){}}
    @Test fun realEncryptedJournalRetainsEveryPhaseWithoutPlainNativeValues()=runBlocking {
        val root=temp.newFolder();val meta=temp.newFolder();key().use{key->val files=journal(root,meta,key);var state=ConfigurationSyncFixture.intent(workspace,binding)
            files.prepare(state);assertEquals(state,files.current())
            for(phase in ConfigurationSyncPhase.entries.filter{it !in setOf(ConfigurationSyncPhase.PREPARED,ConfigurationSyncPhase.ABORTED)})state=files.advance(state,phase)
            assertEquals(ConfigurationSyncPhase.COMPLETE,journal(root,meta,key).current()!!.phase)
            assertEquals(8,root.listFiles()!!.count{it.extension=="cfgintent"});assertEquals(8,meta.listFiles()!!.count{it.extension=="head"})
            for(file in root.listFiles()!!+meta.listFiles()!!)if(file.isFile)assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("UNCHANGED_LOCAL_VALUE"))
        }
    }
    @Test fun rolledBackSelectorCannotHideNewerRetainedHead()=runBlocking {
        val root=temp.newFolder();val meta=temp.newFolder();key().use{key->val files=journal(root,meta,key);val record=ConfigurationSyncFixture.intent(workspace,binding)
            files.prepare(record);val old=File(meta,"transaction.json").readBytes();val advanced=files.advance(record,ConfigurationSyncPhase.DATABASE_APPLIED)
            File(meta,"transaction.json").writeBytes(old);assertEquals(advanced,journal(root,meta,key).current())}
    }
    @Test fun interruptedSelectorWriteRecoversDurableAuthenticatedHead()=runBlocking {
        val root=temp.newFolder();val meta=temp.newFolder();var fail=false
        key().use{key->val files=journal(root,meta,key){dir->if(fail && dir==meta){fail=false;throw java.io.IOException("synthetic")}}
            val record=ConfigurationSyncFixture.intent(workspace,binding);files.prepare(record);fail=true
            reject{files.advance(record,ConfigurationSyncPhase.DATABASE_APPLIED)}
            assertEquals(ConfigurationSyncPhase.DATABASE_APPLIED,journal(root,meta,key).current()!!.phase)}
    }
    @Test fun missingCipherWrongKeyTamperAndMissingAncestorNeverBecomeEmpty()=runBlocking {
        for(mode in listOf("missing","wrong-key","tamper","ancestor")) {
            val root=temp.newFolder();val meta=temp.newFolder();key().use{key->val files=journal(root,meta,key);val record=ConfigurationSyncFixture.intent(workspace,binding)
                files.prepare(record);files.advance(record,ConfigurationSyncPhase.DATABASE_APPLIED)
                val ciphers=root.listFiles()!!.filter{it.extension=="cfgintent"}
                when(mode){"missing"->ciphers.forEach{it.delete()};"tamper"->ciphers.forEach{f->val b=f.readBytes();b[b.lastIndex]=(b.last().toInt() xor 1).toByte();f.writeBytes(b)}
                    "ancestor"->{val oldest=meta.listFiles()!!.filter{it.extension=="head"}.minBy{it.lastModified()};oldest.delete()}}
                if(mode=="wrong-key")HistorySyncKey.fromMaterial(ByteArray(32){9}).use{wrong->reject{journal(root,meta,wrong).current()}}
                else reject{files.current()}
            }
        }
    }
    @Test fun lostMetadataTreeIsDetectedFromRetainedCiphertext()=runBlocking {
        val root=temp.newFolder();val meta=temp.newFolder();key().use{key->val files=journal(root,meta,key);files.prepare(ConfigurationSyncFixture.intent(workspace,binding))
            meta.listFiles()!!.forEach{it.delete()};reject{files.current()};assertTrue(root.listFiles()!!.any{it.extension=="cfgintent"})}
    }
    @Test fun staleAdvancePendingReplacementAndInvalidTransitionAreRejected()=runBlocking {
        val root=temp.newFolder();val meta=temp.newFolder();key().use{key->val files=journal(root,meta,key);val record=ConfigurationSyncFixture.intent(workspace,binding)
            files.prepare(record);reject{files.advance(record,ConfigurationSyncPhase.COMPLETE)}
            val next=files.advance(record,ConfigurationSyncPhase.DATABASE_APPLIED);reject{files.advance(record,ConfigurationSyncPhase.DATABASE_APPLIED)}
            val another=ConfigurationSyncFixture.intent(workspace,binding);reject{files.prepare(another)};assertEquals(next,files.current())}
    }
    @Test fun completedOperationsDoNotPreventAnotherOperationAndOldCiphertextsRemain()=runBlocking {
        val root=temp.newFolder();val meta=temp.newFolder();key().use{key->val files=journal(root,meta,key);val one=ConfigurationSyncFixture.intent(workspace,binding)
            files.prepare(one);files.advance(one,ConfigurationSyncPhase.ABORTED);val old=root.listFiles()!!.filter{it.extension=="cfgintent"}.associate{it.name to it.readBytes()}
            val next=ConfigurationSyncFixture.intent(workspace,binding);files.prepare(next);assertEquals(next,files.current())
            old.forEach{(name,bytes)->assertArrayEquals(bytes,File(root,name).readBytes())}}
    }
    @Test fun metadataAndCipherRolesCannotBeOpenedUnderAnotherWorkspace()=runBlocking {
        val root=temp.newFolder();val meta=temp.newFolder();key().use{key->val files=journal(root,meta,key);files.prepare(ConfigurationSyncFixture.intent(workspace,binding))
            reject{ConfigurationSyncTransactionJournal(root,meta,UUID.randomUUID().toString(),binding,key,{}).current()}}
    }
}
