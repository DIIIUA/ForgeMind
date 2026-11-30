package com.forgemind.app.data.config

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.archive.SettingsBackupCipher
import com.forgemind.app.data.credentials.ProtectedStoreGenerations
import com.forgemind.app.data.credentials.ProtectedStoreRecovery
import com.forgemind.app.data.credentials.ProtectedStoreRecoveryPreview
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.UUID

/** One-use authenticated owner capability. Passwords never enter fields or saved state. */
internal class ConfigurationOwnerReview private constructor(val original:ConfigurationJournal,val rollback:Boolean,
    private var before:ConfigurationDocument?,private var after:ConfigurationDocument?,private var source:ByteArray?,
    private var seeds:ProtectedStoreRecoveryPreview?,private var writer:SettingsBackupCipher.Writer?):Closeable {
    @Synchronized fun prepare(factory:(ConfigurationCipher)->ConfigurationJournalFiles,
        generations:ProtectedStoreGenerations):ConfigurationOwnerRestoreIntent {
        val passwordWriter=checkNotNull(writer){"Owner review was closed or consumed"};writer=null
        return passwordWriter.use{sealWriter->
            val before=checkNotNull(before);val after=checkNotNull(after);val source=checkNotNull(source).copyOf()
            var key:ByteArray?=null
            try {
                val values=checkNotNull(seeds).values();check(values.keys==ProtectedStoreGenerations.STORES)
                key=Base64.getDecoder().decode(checkNotNull(values[ProtectedStoreGenerations.CONFIGURATION_KEY]?.get("records")))
                val id=UUID.randomUUID().toString()
                ConfigurationLocalKeyCipher(checkNotNull(key)).use{cipher->
                    val files=factory(cipher);check(files.current()==original)
                    val candidate=ConfigurationOwnerCopies.seal(id,original.binding,before,after,sealWriter).use{copies->
                        files.stageCandidate(id,original.binding,before,after,source,original,copies,
                            if(rollback)ConfigurationPhase.ROLLING_BACK else ConfigurationPhase.APPLYING)
                    }
                    val protectedCandidate=generations.stageCandidate(UUID.randomUUID().toString(),original.binding,values,source,"settings")
                    ConfigurationOwnerRestoreIntent(original,candidate,protectedCandidate,rollback).also{it.validate()}
                }
            }finally{key?.fill(0);source.fill(0)}
        }
    }
    @Synchronized override fun close(){before=null;after=null;source?.fill(0);source=null;seeds?.close();seeds=null;writer?.close();writer=null}
    override fun toString()="ConfigurationOwnerReview(id=${original.id}, rollback=$rollback, values=redacted)"
    companion object {
        fun create(original:ConfigurationJournal,before:ByteArray,after:ByteArray,source:ByteArray,password:CharArray,
            rollback:Boolean,validateSettings:(PortableSettings)->Unit):ConfigurationOwnerReview {
            var seeds:ProtectedStoreRecoveryPreview?=null;var writer:SettingsBackupCipher.Writer?=null;var transferred=false
            try {
                original.validate();require(original.pending && original.ownerBefore!=null && original.ownerAfter!=null)
                require(ConfigurationJournalFiles.hash(before)==original.ownerBefore && ConfigurationJournalFiles.hash(after)==original.ownerAfter)
                require(ConfigurationJournalFiles.hash(source)==original.source)
                fun decode(encrypted:ByteArray,role:ConfigurationOwnerRole):ConfigurationOwnerSnapshot {
                    val plain=SettingsBackupCipher.decrypt(encrypted,password)
                    try {
                        val text=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(plain)).toString()
                        val snapshot=ConfigurationDocuments.json.decodeFromString<ConfigurationOwnerSnapshot>(text).also{it.validate()}
                        require(snapshot.id==original.id && snapshot.binding==original.binding && snapshot.role==role)
                        val doc=snapshot.document
                        require(doc.version==4 && doc.credentials!=null && doc.skills!=null && doc.settings.proxySecrets!=null)
                        validateSettings(doc.settings);return snapshot
                    }finally{plain.fill(0)}
                }
                val first=decode(before,ConfigurationOwnerRole.BEFORE);val second=decode(after,ConfigurationOwnerRole.AFTER)
                require(first.createdAt==second.createdAt)
                val originalPlain=SettingsBackupCipher.decrypt(source,password)
                try{validateSettings(ConfigurationDocuments.decode(originalPlain).settings)}finally{originalPlain.fill(0)}
                // Keep the exact authenticated documents: after is already normalized, before is never fabricated.
                seeds=ProtectedStoreRecovery.preview(if(rollback)before else after,password,validateSettings)
                require(seeds.values().keys==ProtectedStoreGenerations.STORES)
                writer=SettingsBackupCipher.writer(password)
                return ConfigurationOwnerReview(original,rollback,first.document,second.document,source.copyOf(),seeds,writer).also{transferred=true}
            }catch(_:Exception){throw IllegalArgumentException("Owner snapshots unavailable or authentication failed")}
            finally{if(!transferred){seeds?.close();writer?.close()}}
        }
    }
}
