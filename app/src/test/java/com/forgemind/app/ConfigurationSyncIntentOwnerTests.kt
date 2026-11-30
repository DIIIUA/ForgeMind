package com.forgemind.app

import com.forgemind.app.data.sync.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Real journal/cipher/container/paged-reader tests; no Android Keystore or native apply claims. */
class ConfigurationSyncIntentOwnerTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString();private val slot="b".repeat(64);private val binding="a".repeat(64)
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    private suspend fun record(text:String?=null):ConfigurationSyncIntent {
        val base=ConfigurationSyncFixture.intent(workspace,binding)
        if(text==null)return base
        val before=base.before.copy(settings=base.before.settings.copy(strings=base.before.settings.strings+("future_setting" to text)))
        return base.copy(before=before,after=ConfigurationSyncNativeProjection.project(before,base.selected).desired)
    }
    private data class Fixture(val root:File,val metadata:File,val source:HistorySyncOwnerSource,val journal:ConfigurationSyncTransactionJournal)
    private fun fixture(record:ConfigurationSyncIntent,key:HistorySyncKey):Fixture {
        val root=temp.newFolder();val metadata=temp.newFolder()
        val journal=ConfigurationSyncTransactionJournal(File(root,"$slot/$binding/configuration"),metadata,workspace,binding,key,{})
        journal.prepare(record)
        val files=HistorySyncOwnerFiles(root)
        val candidate=files.list(mapOf(slot to workspace)).single{it.role==HistorySyncOwnerRole.CONFIGURATION_INTENT}
        return Fixture(root,metadata,files.pin(candidate),journal)
    }
    private fun pack(source:HistorySyncOwnerSource):ByteArray=ByteArrayOutputStream().also{HistorySyncIntentBundle.write(source,it)}.toByteArray()
    private suspend fun rejected(action:suspend()->Unit){try{action();fail("The altered operation must be rejected")}catch(_:Exception){}}
    private fun readAll(reader:HistorySyncIntentContent,id:String,side:HistorySyncIntentSide):String {
        val text=StringBuilder();var offset=0L
        while(true) {
            val page=reader.page(id,side,HistorySyncIntentSection.DETAILS,offset,257)
            assertFalse(page.missing);assertEquals(offset,page.offset);text.append(page.text)
            offset=page.nextOffset?:break
        }
        return text.toString()
    }
    @Test fun aPortableRealJournalFrameKeepsItsPhysicalIdAndCompleteNativeVersions()=runBlocking {
        key().use{key->val r=record();val f=fixture(r,key);val cipher=f.source.file.readBytes();val heads=f.metadata.listFiles()!!.associate{it.name to it.readBytes().toList()}
            assertNotEquals(r.id,f.source.token.id)
            HistorySyncIntentBundle.read(pack(f.source).inputStream(),temp.newFolder()).use{wrapped->
                assertEquals(2,wrapped.header.version);assertEquals(f.source.token,wrapped.header.source)
                assertArrayEquals(cipher,wrapped.ciphertext.readBytes())
                val opened=HistorySyncIntentBundle.openConfiguration(wrapped,workspace,key,temp.newFolder())
                assertEquals(r,opened.intent)
                ConfigurationSyncIntentReader(opened,temp.newFolder()).use{reader->
                    assertEquals(4,reader.tasks().size)
                    val before=Json.parseToJsonElement(readAll(reader,"native",HistorySyncIntentSide.BEFORE)).jsonObject
                    val after=Json.parseToJsonElement(readAll(reader,"native",HistorySyncIntentSide.AFTER)).jsonObject
                    assertEquals("dark",before.getValue("settings").jsonObject.getValue("strings").jsonObject.getValue("dark_mode").jsonPrimitive.content)
                    assertEquals("light",after.getValue("settings").jsonObject.getValue("strings").jsonObject.getValue("dark_mode").jsonPrimitive.content)
                }
            }
            assertArrayEquals(cipher,f.source.file.readBytes());assertEquals(heads,f.metadata.listFiles()!!.associate{it.name to it.readBytes().toList()})
            assertEquals(r,f.journal.current())
        }
    }
    @Test fun unicodeNativeValuesSurviveEveryPageAndRemainClassifiedPrivateWithoutSecretScope()=runBlocking {
        val text="Строка🙂漢字\n".repeat(2000)+"CONFIGURATION_NATIVE_TAIL"
        key().use{key->val r=record(text);val f=fixture(r,key)
            HistorySyncIntentBundle.read(pack(f.source).inputStream(),temp.newFolder()).use{wrapped->
                val opened=HistorySyncIntentBundle.openConfiguration(wrapped,workspace,key,temp.newFolder())
                val scratch=temp.newFolder();val reader=ConfigurationSyncIntentReader(opened,scratch)
                assertTrue(reader.tasks().single{it.id=="native"}.privateValues)
                assertFalse(ConfigurationSyncScope.SECRETS in opened.intent.selected.scopes)
                for(side in HistorySyncIntentSide.entries) {
                    val value=Json.parseToJsonElement(readAll(reader,"native",side)).jsonObject
                    assertEquals(text,value.getValue("settings").jsonObject.getValue("strings").jsonObject.getValue("future_setting").jsonPrimitive.content)
                }
                reader.close();assertTrue(scratch.listFiles()!!.isEmpty())
                rejected{reader.page("native",HistorySyncIntentSide.AFTER,HistorySyncIntentSection.DETAILS)}
            }
        }
    }
    @Test fun losingPointersDoesNotHideCurrentOrRetiredConfigurationCiphertexts()=runBlocking {
        key().use{key->val r=record();val current=fixture(r,key);current.metadata.listFiles()!!.forEach{it.delete()}
            val retired=temp.newFolder();val namespace=UUID.randomUUID().toString();val dir=File(retired,"$slot/$binding/configuration").apply{mkdirs()}
            current.source.file.copyTo(File(dir,current.source.file.name))
            val files=HistorySyncOwnerFiles(current.root,mapOf(namespace to retired));val entries=files.list(mapOf(slot to workspace)).filter{it.role.isOperation}
            assertEquals(2,entries.size);assertEquals(setOf(null,namespace),entries.map{it.namespace}.toSet())
            for(entry in entries)HistorySyncIntentBundle.read(pack(files.pin(entry)).inputStream(),temp.newFolder()).use{wrapped->
                assertEquals(r,HistorySyncIntentBundle.openConfiguration(wrapped,workspace,key,temp.newFolder()).intent)}
        }
    }
    @Test fun operationIdRoleBindingWorkspaceAndWrongKeyCannotSubstituteForCipherProvenance()=runBlocking {
        key().use{key->val r=record();val f=fixture(r,key);val bytes=f.source.file.readBytes()
            for(token in listOf(f.source.token.copy(id=r.id),f.source.token.copy(binding="f".repeat(64)),f.source.token.copy(role=HistorySyncOwnerRole.INTENT))) {
                HistorySyncIntentBundle.read(pack(f.source.copy(token=token)).inputStream(),temp.newFolder()).use{wrapped->
                    rejected{HistorySyncIntentBundle.openConfiguration(wrapped,workspace,key,temp.newFolder())}
                    if(token.role==HistorySyncOwnerRole.INTENT)rejected{HistorySyncIntentBundle.open(wrapped,workspace,key,temp.newFolder())}
                }
            }
            HistorySyncIntentBundle.read(pack(f.source).inputStream(),temp.newFolder()).use{wrapped->
                rejected{HistorySyncIntentBundle.openConfiguration(wrapped,UUID.randomUUID().toString(),key,temp.newFolder())}
                HistorySyncKey.fromMaterial(ByteArray(32){9}).use{wrong->rejected{HistorySyncIntentBundle.openConfiguration(wrapped,workspace,wrong,temp.newFolder())}}
            }
            assertArrayEquals(bytes,f.source.file.readBytes());assertEquals(r,f.journal.current())
        }
    }
    @Test fun configurationFramesCannotBeDecodedAsSchedulesOrExportedAsHistorySnapshots()=runBlocking {
        key().use{key->val f=fixture(record(),key)
            HistorySyncIntentBundle.read(pack(f.source).inputStream(),temp.newFolder()).use{wrapped->
                rejected{HistorySyncIntentBundle.open(wrapped,workspace,key,temp.newFolder())}}
            rejected{HistorySyncOwnerPackageHeader(source=f.source.token).validate()}
            rejected{HistorySyncIntentHeader(version=1,source=f.source.token).validate()}
            assertFalse(f.source.token.role.isHistory);assertTrue(f.source.token.role.isOperation)
        }
    }
    @Test fun scheduleLimitsStayUnchangedWhenConfigurationOperationsUseTheirLargerTypedBound()=runBlocking {
        key().use{key->val token=fixture(record(),key).source.token
            HistorySyncIntentHeader(version=2,source=token.copy(bytes=HistorySyncIntentBundle.MAX_CONFIGURATION_CIPHER)).validate()
            rejected{HistorySyncIntentHeader(version=2,source=token.copy(bytes=HistorySyncIntentBundle.MAX_CONFIGURATION_CIPHER+1)).validate()}
            rejected{HistorySyncIntentHeader(version=1,source=token.copy(role=HistorySyncOwnerRole.INTENT,bytes=HistorySyncIntentBundle.MAX_CIPHER+1)).validate()}
            HistorySyncIntentHeader(version=1,source=token.copy(role=HistorySyncOwnerRole.INTENT,bytes=HistorySyncIntentBundle.MAX_CIPHER)).validate()
        }
    }
    @Test fun cancelledInspectionRemovesTransientPlaintextButKeepsOriginalJournalFrames()=runBlocking {
        key().use{key->val f=fixture(record("Секрет🙂".repeat(10000)),key);val bytes=f.source.file.readBytes()
            HistorySyncIntentBundle.read(pack(f.source).inputStream(),temp.newFolder()).use{wrapped->
                val decodeScratch=temp.newFolder()
                rejected{HistorySyncIntentBundle.openConfiguration(wrapped,workspace,key,decodeScratch){throw CancellationException("cancelled")}}
                assertTrue(decodeScratch.listFiles()!!.isEmpty())
                val scratch=temp.newFolder();ConfigurationSyncIntentReader(ConfigurationSyncEnvelope(0,null,record("Секрет🙂".repeat(10000))),scratch).use{reader->
                    var calls=0
                    rejected{reader.page("native",HistorySyncIntentSide.AFTER,HistorySyncIntentSection.DETAILS,cancelled={
                        if(++calls>5)throw CancellationException("cancelled")})}
                    assertTrue(scratch.listFiles()!!.isEmpty())
                }
            }
            assertArrayEquals(bytes,f.source.file.readBytes())
        }
    }
    @Test fun phaseFramesRemainIndependentAndExposeSavedVerificationWitnesses()=runBlocking {
        key().use{key->val r=record();val f=fixture(r,key);val after=f.journal.advance(r,ConfigurationSyncPhase.DATABASE_APPLIED)
            val files=HistorySyncOwnerFiles(f.root);val frames=files.list(mapOf(slot to workspace)).filter{it.role==HistorySyncOwnerRole.CONFIGURATION_INTENT}
            assertEquals(2,frames.size);val phases=mutableSetOf<ConfigurationSyncPhase>()
            for(frame in frames)HistorySyncIntentBundle.read(pack(files.pin(frame)).inputStream(),temp.newFolder()).use{wrapped->
                val retained=HistorySyncIntentBundle.openConfiguration(wrapped,workspace,key,temp.newFolder());val operation=retained.intent;phases+=operation.phase
                assertEquals(r.id,operation.id)
                ConfigurationSyncIntentReader(retained,temp.newFolder()).use{reader->
                    val witness=Json.parseToJsonElement(readAll(reader,"witness",HistorySyncIntentSide.AFTER)).jsonObject
                    assertEquals(operation.after.fingerprint(),witness.getValue("nativeFingerprint").jsonPrimitive.content)
                    assertEquals(operation.afterDatabase,witness.getValue("afterDatabase").jsonPrimitive.content)
                    assertEquals(retained.sequence,witness.getValue("sequence").jsonPrimitive.long)
                    assertEquals(retained.previous==null,witness.getValue("previous")==JsonNull)
                    assertTrue(reader.page("selected",HistorySyncIntentSide.BEFORE,HistorySyncIntentSection.DETAILS).missing)
                }
            }
            assertEquals(setOf(r.phase,after.phase),phases);assertEquals(after,f.journal.current())
        }
    }
    @Test fun anAuthenticatedFrameWithAnInvalidPredecessorCannotBeInspectedOrBecomeARealJournal()=runBlocking {
        key().use{key->val r=record();val f=fixture(r,key)
            val parent=ConfigurationSyncHeadRef(UUID.randomUUID().toString(),"f".repeat(64),0)
            for(invalid in listOf(ConfigurationSyncEnvelope(-1,null,r),ConfigurationSyncEnvelope(1,null,r),
                ConfigurationSyncEnvelope(0,parent,r),ConfigurationSyncEnvelope(3,parent,r))) {
                val id=UUID.randomUUID().toString();val plain=Json.encodeToString(ConfigurationSyncEnvelope.serializer(),invalid).toByteArray(Charsets.UTF_8)
                val cipher=ByteArrayOutputStream().also{out->HistorySyncCipher.encrypt(plain.inputStream(),out,key,"$workspace/configuration-journal/$id")}.toByteArray()
                val file=temp.newFile().apply{writeBytes(cipher)}
                val token=f.source.token.copy(id=id,sha256=HistorySyncHashes.bytes(cipher),bytes=cipher.size.toLong(),modifiedAt=file.lastModified())
                HistorySyncIntentBundle.read(pack(HistorySyncOwnerSource(token,file,null)).inputStream(),temp.newFolder()).use{wrapped->
                    rejected{HistorySyncIntentBundle.openConfiguration(wrapped,workspace,key,temp.newFolder())}
                }
            }
            assertEquals(r,f.journal.current());assertEquals(1,File(f.root,"$slot/$binding/configuration").listFiles()!!.count{it.extension=="cfgintent"})
        }
    }
}
