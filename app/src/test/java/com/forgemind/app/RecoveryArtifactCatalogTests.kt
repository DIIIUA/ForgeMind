package com.forgemind.app

import com.forgemind.app.data.archive.ArchiveImportActivity
import com.forgemind.app.data.recovery.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.UUID
import java.util.zip.ZipInputStream

class RecoveryArtifactCatalogTests {
    @get:Rule val temp=TemporaryFolder()
    private val imports get()=File(temp.root,"imports").apply{mkdirs()}
    private val legacy get()=File(temp.root,"volatile-state.json")
    private val snapshots get()=VolatileRecoveryFiles(File(temp.root,"volatile"),{})
    private val archives get()=RecoveryArchiveFiles(File(temp.root,"databases").apply{mkdirs()},File(temp.root,"preserved"),{})
    private val catalog get()=RecoveryArtifactCatalog(archives,snapshots,legacy,imports)
    private fun incoming(body:String="ZIP placeholder")=File(imports,"incoming-12345.zip").apply{writeText(body)}
    @Test fun closingAnOldLeaseTwiceCannotExposeANewerLiveImport() {
        val file=incoming();val first=ArchiveImportActivity.begin(file);first.close()
        ArchiveImportActivity.begin(file).use {first.close();assertTrue(ArchiveImportActivity.isActive(file));assertTrue(catalog.list().isEmpty())}
        assertFalse(ArchiveImportActivity.isActive(file))
    }
    @Test fun liveImportIsHiddenAndCannotUseAPreviouslyListedToken() {
        val file=incoming();val token=catalog.list().single().token
        ArchiveImportActivity.begin(file).use {
            assertTrue(catalog.list().isEmpty())
            assertThrows(IllegalStateException::class.java){catalog.export(token,ByteArrayOutputStream())}
        }
        val out=ByteArrayOutputStream();catalog.export(token,out);assertEquals("ZIP placeholder",out.toString("UTF-8"))
    }
    @Test fun abandonedImportRemainsUnclassifiedAndCanBeExportedWithoutAnyDeletion() {
        val file=incoming("ABANDONED_END");val artifact=catalog.list().single()
        assertFalse(artifact.classified);assertTrue(artifact.canPreviewImport)
        val out=ByteArrayOutputStream();catalog.export(artifact.token,out)
        assertEquals("ABANDONED_END",out.toString("UTF-8"));assertTrue(file.isFile)
    }
    @Test fun staleSelectionCannotExportAnotherVersionOfTheFile() {
        val file=incoming();val token=catalog.list().single().token;file.appendText("changed")
        val out=ByteArrayOutputStream();assertThrows(IllegalStateException::class.java){catalog.export(token,out)}
        assertEquals(0,out.size());assertTrue(file.readText().endsWith("changed"))
    }
    @Test fun checksumMismatchBlocksImportPreparationButRawOriginalCanStillBeSaved() {
        val file=incoming();File(imports,file.name+".uncertain.json").writeText(buildJsonObject {
            put("version",1);put("kind","uncertain-import");put("source_file",file.name);put("sha256","0".repeat(64))
        }.toString())
        val item=catalog.list().single{it.canPreviewImport};assertTrue(item.classified)
        assertThrows(IllegalStateException::class.java){catalog.export(item.token,ByteArrayOutputStream(),verifyProvenance=true)}
        val out=ByteArrayOutputStream();catalog.export(item.token,out);assertEquals(file.readText(),out.toString("UTF-8"))
    }
    @Test fun legacyAndPartialSnapshotsStayReadableButNeverGainADatabaseScope() {
        legacy.writeText("LEGACY_END")
        val id=UUID.randomUUID().toString();val folder=File(temp.root,"volatile/$id").apply{mkdirs()}
        File(folder,"payload.partial").writeText("PARTIAL_END")
        val items=catalog.list();assertEquals(2,items.size);assertTrue(items.all{!it.classified && it.database==null})
        items.forEach{val out=ByteArrayOutputStream();catalog.export(it.token,out);assertTrue(out.toString("UTF-8").endsWith("_END"))}
        assertTrue(snapshots.eligible(RecoveryDatabaseScope("forgemind.db",0)).isEmpty())
    }
    @Test fun damagedCapturedBodyRemainsExportableForManualRecovery() {
        val receipt=snapshots.capture(RecoveryDatabaseScope("forgemind.db",0),"original")
        snapshots.payload(receipt.id).writeText("DAMAGED_BUT_AVAILABLE_END")
        val out=ByteArrayOutputStream();catalog.export(catalog.list().single().token,out)
        assertEquals("DAMAGED_BUT_AVAILABLE_END",out.toString("UTF-8"))
    }
    @Test fun savedDirectoryExportNeverFallsBackToAnActiveDatabaseFile() {
        val db=File(temp.root,"databases").apply{mkdirs()};File(db,"forgemind.db").writeText("ACTIVE_DB_DO_NOT_READ")
        val receipt=archives.prepare("forgemind.db","forgemind-recovered-${UUID.randomUUID()}.db",0,"SETTINGS_END")
        archives.saveQueuedInputs(receipt.id,"QUEUE_END")
        val item=catalog.list().single{it.token.kind==RecoveryArtifactKind.DATABASE}
        val out=ByteArrayOutputStream();catalog.export(item.token,out)
        val entries=mutableMapOf<String,String>();ZipInputStream(out.toByteArray().inputStream()).use {zip->while(true){val e=zip.nextEntry?:break;entries[e.name]=zip.readBytes().toString(Charsets.UTF_8)}}
        assertFalse(entries.containsKey("forgemind.db"));assertTrue(entries.getValue("preserved-export.json").contains("not_in_saved_directory"))
        assertEquals("QUEUE_END",entries["queued-inputs.json"]);assertEquals("ACTIVE_DB_DO_NOT_READ",File(db,"forgemind.db").readText())
    }
    @Test fun cancellationPreservesSourceAndForeignTokenIsRejected() {
        val file=incoming("original");val token=catalog.list().single().token
        assertThrows(IOException::class.java){catalog.export(token,ByteArrayOutputStream()){throw IOException("cancel")}}
        assertTrue(file.isFile)
        assertThrows(IllegalStateException::class.java){catalog.export(token.copy(id="../other.zip"),ByteArrayOutputStream())}
    }
    @Test fun evenAnOrphanReceiptCanBeReadAndExportedButIsHiddenDuringItsLiveImport() {
        val file=File(imports,"incoming-orphan.zip.uncertain.json").apply{writeText("{partial receipt text END")}
        val item=catalog.list().single();assertEquals(RecoveryArtifactKind.IMPORT_RECEIPT,item.token.kind)
        assertFalse(item.classified);assertFalse(item.canPreviewImport);assertFalse(item.isZip)
        val out=ByteArrayOutputStream();catalog.export(item.token,out);assertEquals(file.readText(),out.toString("UTF-8"))
        ArchiveImportActivity.begin(File(imports,"incoming-orphan.zip")).use{assertTrue(catalog.list().isEmpty())}
        assertTrue(file.isFile)
    }
}
