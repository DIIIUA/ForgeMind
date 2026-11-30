package com.forgemind.app

import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Real discovery/files/crypto/owner/HTTP contracts. Android manager startup is a separate compile-only scenario. */
class ConfigurationSyncRuntimeTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private val client=HistorySyncClient("a".repeat(64),workspace,"b".repeat(64))
    private fun paths()=HistorySyncStoragePaths(null,temp.newFolder(),temp.newFolder())
    private fun clients(paths:HistorySyncStoragePaths)=HistorySyncClients(paths.clients,paths.clientRoute,{})
    private fun location(paths:HistorySyncStoragePaths,who:HistorySyncClient=client)=ConfigurationSyncLocations.forClient(paths,who)
    private fun head(location:ConfigurationSyncLocation) {
        check(location.metadata.mkdirs());File(location.metadata,UUID.randomUUID().toString()+".head").writeText("structural discovery fixture, not authenticated")
    }
    private fun cipher(location:ConfigurationSyncLocation) {
        check(location.ciphertext.mkdirs());File(location.ciphertext,UUID.randomUUID().toString()+".cfgintent").writeText("retained ciphertext fixture")
    }
    @Test fun emptyRootsDoNotCreateAClientOrJournal() {
        val paths=paths();assertTrue(ConfigurationSyncLocations.list(paths,{}).isEmpty())
        assertFalse(paths.clients.exists());assertFalse(paths.clientRoute.exists());assertFalse(File(paths.metadata,"configuration").exists())
    }
    @Test fun aLegacyHistoryClientDoesNotRequireAConfigurationKey() {
        val paths=paths();clients(paths).register(client)
        assertTrue(ConfigurationSyncLocations.list(paths,{}).isEmpty());assertFalse(location(paths).ciphertext.exists())
    }
    @Test fun regularMetadataDiscoversAJournalWhenTheNoBackupSideIsMissing() {
        val paths=paths();clients(paths).register(client);val location=location(paths);head(location)
        val found=ConfigurationSyncLocations.list(paths,{}).single()
        assertEquals(location,found);assertFalse(found.ciphertext.exists());assertTrue(found.metadata.isDirectory)
    }
    @Test fun aCiphertextWithoutMetadataIsDiscoveredAndCannotBecomeAnEmptyJournal() {
        val paths=paths();clients(paths).register(client);val location=location(paths);cipher(location)
        assertEquals(location,ConfigurationSyncLocations.list(paths,{}).single())
        HistorySyncKey.fromMaterial(ByteArray(32)).use{key->
            val journal=ConfigurationSyncTransactionJournal(location.ciphertext,location.metadata,workspace,client.binding,key,{})
            assertThrows(IllegalStateException::class.java){journal.current()}
        }
        assertTrue(location.ciphertext.listFiles()!!.any{it.extension=="cfgintent"})
    }
    @Test fun orphanMetadataIsNotAcceptedAsANewRegisteredClient() {
        val paths=paths();val location=location(paths);head(location)
        assertThrows(IllegalStateException::class.java){ConfigurationSyncLocations.list(paths,{})}
        assertTrue(location.metadata.listFiles()!!.any{it.extension=="head"});assertFalse(paths.clientRoute.exists())
    }
    @Test fun losingTheClientWitnessDoesNotHideRetainedPrivateConfiguration() {
        val paths=paths();clients(paths).register(client);val location=location(paths);cipher(location)
        check(paths.clientRoute.renameTo(File(paths.metadata,"retained-old-client-route.json")))
        assertThrows(IllegalStateException::class.java){ConfigurationSyncLocations.list(paths,{})}
        assertTrue(location.ciphertext.listFiles()!!.any{it.extension=="cfgintent"})
    }
    @Test fun differentDatabaseBindingsAreNeverCollapsedIntoOneOperation() {
        val paths=paths();clients(paths).register(client);val second=client.copy(binding="c".repeat(64));clients(paths).register(second)
        head(location(paths));cipher(location(paths,second))
        val found=ConfigurationSyncLocations.list(paths,{})
        assertEquals(setOf(client,second),found.map{it.client}.toSet());assertEquals(2,found.map{it.metadata.canonicalPath}.toSet().size)
    }
    @Test fun bothBackupRootsContributeRetiredNamespacesWithoutActivatingOne() {
        val metadata=temp.newFolder();val privateRoot=temp.newFolder();val storage=HistorySyncStorageSelection(metadata,privateRoot,{})
        val a=UUID.randomUUID().toString();val b=UUID.randomUUID().toString()
        check(File(metadata,"reconnects/$a").mkdirs());check(File(privateRoot,"reconnects/$b").mkdirs())
        assertEquals(setOf(null,a,b),storage.retainedPaths().map{it.epoch}.toSet())
        assertFalse(File(metadata,"connection-selection.json").exists())
    }
    @Test fun invalidRetiredNamespacesAndInvalidConfigurationSlotsAreRejected() {
        val metadata=temp.newFolder();val privateRoot=temp.newFolder();val storage=HistorySyncStorageSelection(metadata,privateRoot,{})
        check(File(metadata,"reconnects/not-an-epoch").mkdirs())
        assertThrows(IllegalArgumentException::class.java){storage.retainedPaths()}
        val paths=paths();check(File(paths.metadata,"configuration/not-a-slot").mkdirs())
        assertThrows(IllegalArgumentException::class.java){ConfigurationSyncLocations.list(paths,{})}
    }
    @Test fun nestedOrUnknownArtifactsArePreservedAndRejected() {
        val paths=paths();clients(paths).register(client);val location=location(paths)
        check(location.metadata.mkdirs());val unknown=File(location.metadata,"future-format.data").apply{writeText("KEEP")}
        assertThrows(IllegalArgumentException::class.java){ConfigurationSyncLocations.list(paths,{})};assertEquals("KEEP",unknown.readText())
        check(unknown.renameTo(File(temp.newFolder(),"retained-future-format.data")))
        check(File(location.metadata,"unexpected-directory").mkdir())
        assertThrows(IllegalStateException::class.java){ConfigurationSyncLocations.list(paths,{})}
    }
    @Test fun emptyLocksAndUnpublishedPartialsDoNotInventAnOperationOrRequireAKey() {
        val paths=paths();clients(paths).register(client);val location=location(paths)
        check(location.metadata.mkdirs());check(location.ciphertext.mkdirs())
        File(location.ciphertext,"transaction.lock").writeText("")
        File(location.metadata,"."+UUID.randomUUID()+".partial").writeText("unpublished metadata")
        assertTrue(ConfigurationSyncLocations.list(paths,{}).isEmpty())
    }
    @Test fun currentAndRetiredCopiesWithTheSameSlotKeepDistinctPaths() {
        val metadata=temp.newFolder();val privateRoot=temp.newFolder();val storage=HistorySyncStorageSelection(metadata,privateRoot,{})
        val first=storage.paths(null);val second=storage.paths(UUID.randomUUID().toString())
        clients(first).register(client);clients(second).register(client);head(location(first));head(location(second))
        val found=storage.retainedPaths().flatMap{ConfigurationSyncLocations.list(it,{})}
        assertEquals(2,found.size);assertEquals(setOf(first.epoch,second.epoch),found.map{it.paths.epoch}.toSet())
        assertEquals(2,found.map{it.metadata.canonicalPath}.toSet().size)
    }
    private fun snapshot(root:File)=HistorySyncSnapshot.captureWithConfiguration(workspace,root,
        configuration=ConfigurationSyncState(scopes=setOf(ConfigurationSyncScope.SETTINGS),rows=listOf(
            ConfigurationSyncRow(ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"dark_mode"),JsonPrimitive("dark"))))){sink->
        sink.accept(ArchiveKind.Sessions,ChatSessionEntity("s","RETAINED_HISTORY_TAIL",createdAt=1,updatedAt=1))}
    @Test fun ownerBundleAndIndependentReaderForkKeepTheEntireHybridSnapshot()=runBlocking {
        val root=temp.newFolder();val scratch=temp.newFolder();HistorySyncKey.fromMaterial(ByteArray(32)).use{key->
            val cursor=HistorySyncFileCursor(root,scratch,workspace,client.binding,key,{},true)
            assertNull(cursor.load());val zip=File(scratch,"source.zip")
            snapshot(scratch).use{it.write(zip)};cursor.retainLocalSnapshot(zip)
            val before=root.listFiles()!!.single{it.extension=="before"}
            val token=HistorySyncOwnerToken(client.slot,client.binding,before.nameWithoutExtension,HistorySyncOwnerRole.BEFORE,
                HistorySyncHashes.file(before),before.length(),before.lastModified(),workspace)
            val source=HistorySyncOwnerSource(token,before,null);val bytes=ByteArrayOutputStream()
            HistorySyncOwnerBundle.write(source,bytes)
            HistorySyncOwnerBundle.read(bytes.toByteArray().inputStream(),scratch).use{bundle->
                assertThrows(IllegalStateException::class.java){HistorySyncOwnerBundle.open(bundle,workspace,key,scratch)}
                val opened=HistorySyncOwnerBundle.openWithConfiguration(bundle,workspace,key,scratch)
                assertTrue(opened.originVerified)
                val reader=HistorySyncSnapshotReader(opened.snapshot,scratch)
                val fork=reader.fork(temp.newFolder());reader.close()
                fork.use{assertEquals(JsonPrimitive("dark"),it.configuration!!.rows.single().value)
                    assertEquals("RETAINED_HISTORY_TAIL",it.get(ArchiveKind.Sessions,"s")!!.title)}
            }
        }
    }
    @Test fun remoteVerificationSupportsHybridOnlyThroughAnExplicitCapability()=runBlocking {
        SyncTestRemote().use{server->val root=temp.newFolder();HistorySyncKey.fromMaterial(ByteArray(32)).use{key->
            val protocol=server.protocol(root,key);val zip=File(root,"hybrid.zip")
            HistorySyncSnapshot.captureWithConfiguration(server.workspace,root,configuration=ConfigurationSyncState(
                scopes=setOf(ConfigurationSyncScope.SETTINGS),rows=emptyList())){}.use{it.write(zip)}
            val staged=protocol.stageSnapshot(zip);try{protocol.publish(staged,null)}finally{staged.file.delete()}
            var rejected=false;try{HistorySyncRemoteVerification.read(protocol,server.workspace,root).close()}catch(_:IllegalStateException){rejected=true}
            assertTrue(rejected)
            val count=server.objects.size
            HistorySyncRemoteVerification.read(protocol,server.workspace,root,configurationSupported=true).use{
                assertEquals(setOf(ConfigurationSyncScope.SETTINGS),it.snapshot.configuration!!.scopes)}
            assertEquals(count,server.objects.size)
        }}
    }
}
