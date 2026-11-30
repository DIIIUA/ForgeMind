package com.forgemind.app

import com.forgemind.app.data.recovery.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipInputStream

class RecoveryArchiveFilesTests {
    @get:Rule val temp=TemporaryFolder()
    private val db get()=File(temp.root,"databases").apply{mkdirs()}
    private val preserved get()=File(temp.root,"no-backup/preserved")
    private val name="forgemind.db"
    private val next="forgemind-recovered-${UUID.randomUUID()}.db"
    private fun writeOriginals():Map<String,ByteArray> = listOf("","-wal","-shm","-journal").associate { suffix->
        val key=name+suffix;val bytes=("original $suffix bytes 世界".repeat(2000)).toByteArray()
        File(db,key).writeBytes(bytes);key to bytes
    }.also {File(db,next).writeText("verified restored file")}
    private fun repository(move:(File,File)->Unit={a,b->Files.move(a.toPath(),b.toPath(),StandardCopyOption.ATOMIC_MOVE);Unit})=
        RecoveryArchiveFiles(db,preserved,{},move)
    private fun entries(bytes:ByteArray)=linkedMapOf<String,ByteArray>().also { entries->
        ZipInputStream(bytes.inputStream()).use { zip->while(true){val item=zip.nextEntry?:break;entries[item.name]=zip.readBytes();zip.closeEntry()} }
    }
    @Test fun preparationPreservesAllOriginalLocationsAndFeatureState() {
        val originals=writeOriginals();val repo=repository();val receipt=repo.prepare(name,next,0,"{original feature state}")
        assertEquals(4,receipt.files.size);assertFalse(receipt.retired)
        originals.forEach{(key,bytes)->assertArrayEquals(bytes,File(db,key).readBytes())}
        assertEquals(receipt,repo.read(receipt.id))
        assertEquals("{original feature state}",File(preserved,"${receipt.id}/previous-feature-state.json").readText())
    }
    @Test fun anActiveOrUnselectedDatabaseCannotBeMoved() {
        val originals=writeOriginals();val repo=repository();val receipt=repo.prepare(name,next,0,"{}")
        assertThrows(IllegalStateException::class.java){repo.retire(receipt,DatabaseChoice())}
        originals.forEach{(key,bytes)->assertArrayEquals(bytes,File(db,key).readBytes())}
    }
    @Test fun originalWalAndDatabaseAreRetiredTogetherWithoutChangingBytes() {
        val originals=writeOriginals();val repo=repository();val receipt=repo.prepare(name,next,0,"{}")
        val completed=repo.retire(receipt,DatabaseChoice(active=next,revision=1,previous=listOf(name)))
        assertTrue(completed.retired)
        originals.forEach{(key,bytes)->assertFalse(File(db,key).exists());assertArrayEquals(bytes,File(preserved,"${receipt.id}/$key").readBytes())}
        assertTrue(File(db,next).isFile)
    }
    @Test fun interruptionAfterOneMoveKeepsEveryOriginalAvailableAndCanResume() {
        val originals=writeOriginals();var moved=0
        val repo=repository { a,b->if(moved++==1)throw IOException("synthetic interruption") else{Files.move(a.toPath(),b.toPath(),StandardCopyOption.ATOMIC_MOVE);Unit} }
        val receipt=repo.prepare(name,next,0,"{}")
        assertThrows(IOException::class.java){repo.retire(receipt,DatabaseChoice(active=next,revision=1))}
        originals.forEach{(key,bytes)->val target=File(preserved,"${receipt.id}/$key");assertArrayEquals(bytes,(if(target.isFile)target else File(db,key)).readBytes())}
        assertTrue(repository().retire(receipt,DatabaseChoice(active=next,revision=1)).retired)
    }
    @Test fun aChangedOriginalIsNeverRemovedOrOverwritten() {
        writeOriginals();val repo=repository();val receipt=repo.prepare(name,next,0,"{}")
        File(db,name).writeText("changed after preparation")
        assertThrows(IllegalStateException::class.java){repo.retire(receipt,DatabaseChoice(active=next,revision=1))}
        assertEquals("changed after preparation",File(db,name).readText())
    }
    @Test fun forensicExportRetainsExactBytesAndQueuedInputWithoutExecutingIt() {
        val originals=writeOriginals();val repo=repository();val receipt=repo.prepare(name,next,0,"{feature state}")
        val queued="{\"text\":\""+"Несохранённый текст🧠".repeat(20_000)+"QUEUE_END\"}"
        repo.saveQueuedInputs(receipt.id,queued)
        val out=ByteArrayOutputStream();repo.export(receipt,out);val entries=entries(out.toByteArray())
        originals.forEach{(key,bytes)->assertArrayEquals(bytes,entries[key])}
        assertEquals(queued,entries.getValue("queued-inputs.json").toString(Charsets.UTF_8))
        assertEquals("{feature state}",entries.getValue("previous-feature-state.json").toString(Charsets.UTF_8))
    }
    @Test fun corruptOrForeignReceiptPathsAreRejected() {
        val repo=repository()
        for(id in listOf("../escape","/absolute","not-a-uuid"))assertThrows(IllegalArgumentException::class.java){repo.read(id)}
    }
    @Test fun onlyVerifiedSnapshotsFromTheMatchingFailureEpisodeAreAttachedAndSourcesStayUnclaimed() {
        writeOriginals();val repo=repository();val receipt=repo.prepare(name,next,2,"{}")
        val store=VolatileRecoveryFiles(File(temp.root,"volatile"),{});val scope=RecoveryDatabaseScope(name,2)
        val old=store.capture(scope,"OLD_END");store.resolve(scope)
        val current=store.capture(scope,"CURRENT_END");store.capture(scope.copy(revision=3),"FOREIGN_END");store.capture(null,"UNKNOWN_END")
        assertEquals(listOf(current.id),repo.attachSnapshots(receipt.id,store,scope))
        assertEquals("CURRENT_END",File(preserved,"${receipt.id}/captured-${current.id}.json").readText())
        assertFalse(File(preserved,"${receipt.id}/captured-${old.id}.json").exists());assertNull(store.receipt(current.id).claimedBy)
        assertThrows(IllegalArgumentException::class.java){repo.attachSnapshots(receipt.id,store,scope.copy(revision=3))}
    }
    @Test fun failedAttachmentKeepsPartialBytesAndImmutableSource() {
        writeOriginals();val repo=repository();val receipt=repo.prepare(name,next,0,"{}")
        val store=VolatileRecoveryFiles(File(temp.root,"volatile"),{});val scope=RecoveryDatabaseScope(name,0)
        val snapshot=store.capture(scope,"BODY_END".repeat(20_000));var calls=0
        assertThrows(IOException::class.java){repo.attachSnapshots(receipt.id,store,scope){if(++calls==4)throw IOException("interruption")}}
        assertTrue(File(preserved,"${receipt.id}/captured-${snapshot.id}.json.partial").isFile)
        assertTrue(store.payload(snapshot.id).isFile);assertNull(store.receipt(snapshot.id).claimedBy)
    }
    @Test fun damagedRetainedDatabaseBytesAreExportedWithAnHonestObservedManifest() {
        writeOriginals();val repo=repository();val receipt=repo.prepare(name,next,0,"{}")
        repo.retire(receipt,DatabaseChoice(active=next,revision=1))
        File(preserved,"${receipt.id}/$name").writeText("DAMAGED_BUT_AVAILABLE_END")
        val out=ByteArrayOutputStream();repo.exportPreserved(receipt.id,out)
        val files=entries(out.toByteArray());assertEquals("DAMAGED_BUT_AVAILABLE_END",files.getValue(name).toString(Charsets.UTF_8))
        assertTrue(files.getValue("preserved-export.json").toString(Charsets.UTF_8).contains("\"matches_original\":false"))
    }
    @Test fun invalidReceiptDoesNotHideAvailableSavedFilesOrTouchCurrentDatabase() {
        val originals=writeOriginals();val repo=repository();val receipt=repo.prepare(name,next,0,"{}")
        File(preserved,"${receipt.id}/receipt.json").writeText("{damaged metadata")
        val out=ByteArrayOutputStream();repo.exportPreserved(receipt.id,out)
        val files=entries(out.toByteArray());assertEquals("{damaged metadata",files.getValue("receipt.json").toString(Charsets.UTF_8))
        assertTrue(files.getValue("preserved-export.json").toString(Charsets.UTF_8).contains("\"receipt_valid\":false"))
        originals.forEach{(key,bytes)->assertArrayEquals(bytes,File(db,key).readBytes())}
    }
}
