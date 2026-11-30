package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.config.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class ConfigurationOwnerFilesTests {
    @get:Rule val temporary=TemporaryFolder()
    private fun source()=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(configuration("source")),ownerPassword())
    private fun stage(root:File,files:ConfigurationOwnerFiles):String {
        val id=UUID.randomUUID().toString();check(File(root,id).mkdir())
        ownerCopies(id).use{files.stage(it,source())};return id
    }
    @Test fun allThreeFilesAreDiscoverableAndExportWithoutALocalCipherOrJournal() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);stage(root,files)
        val artifacts=files.list();assertEquals(ConfigurationOwnerRole.entries.toSet(),artifacts.map{it.token.role}.toSet())
        assertTrue(artifacts.all{it.recordVerified && it.encrypted})
        val before=artifacts.single{it.token.role==ConfigurationOwnerRole.BEFORE}
        val output=ByteArrayOutputStream();assertEquals(before.token.digest,files.export(before.token,output))
        assertEquals(configuration(),ConfigurationDocuments.decode(SettingsBackupCipher.decrypt(output.toByteArray(),ownerPassword())))
    }
    @Test fun ownerFilesAndReceiptNeverContainPlaintextSavedValues() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);stage(root,files)
        root.walkTopDown().filter{it.isFile}.forEach{assertFalse(it.readText(Charsets.ISO_8859_1).contains("PRIVATE_END"))}
    }
    @Test fun missingReceiptStillAllowsOwnerToSaveAndAuthenticateRetainedCiphertext() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);val id=stage(root,files);File(root,"$id/owner-record.json").delete()
        val entry=files.list().single{it.token.role==ConfigurationOwnerRole.BEFORE};assertFalse(entry.recordVerified)
        val output=ByteArrayOutputStream();files.export(entry.token,output)
        assertEquals(configuration(),ConfigurationDocuments.decode(SettingsBackupCipher.decrypt(output.toByteArray(),ownerPassword())))
    }
    @Test fun damagedReceiptDoesNotMakeTheCipherFilesDisappear() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);val id=stage(root,files)
        val receipt=File(root,"$id/owner-record.json")
        val damage=listOf<()->Unit>(
            {receipt.writeText("damaged")},
            {receipt.writeBytes(byteArrayOf())},
            {java.io.RandomAccessFile(receipt,"rw").use{it.setLength(64L*1024*1024+1)}}
        )
        for(applyDamage in damage){
            applyDamage()
            val entries=files.list();assertEquals(3,entries.size);assertTrue(entries.none{it.recordVerified})
            val before=entries.single{it.token.role==ConfigurationOwnerRole.BEFORE}
            val output=ByteArrayOutputStream();files.export(before.token,output)
            assertEquals(configuration(),ConfigurationDocuments.decode(SettingsBackupCipher.decrypt(output.toByteArray(),ownerPassword())))
        }
    }
    @Test fun staleEntryCannotExportAfterTheReceiptChanges() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);val id=stage(root,files)
        val entry=files.list().first();File(root,"$id/owner-record.json").writeText("changed")
        val output=ByteArrayOutputStream();assertThrows(IllegalStateException::class.java){files.export(entry.token,output)}
        assertEquals(0,output.size())
    }
    @Test fun staleEntryCannotCopyATamperedSnapshot() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);val id=stage(root,files)
        val before=files.list().single{it.token.role==ConfigurationOwnerRole.BEFORE};File(root,"$id/owner-before.fms").appendText("changed")
        assertThrows(IllegalStateException::class.java){files.export(before.token,ByteArrayOutputStream())}
    }
    @Test fun plaintextReplacementIsVisibleAsUnrecognizedAndCannotBeExportedAsEncrypted() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);val id=stage(root,files)
        File(root,"$id/owner-before.fms").writeText("PRIVATE_PLAINTEXT")
        val before=files.list().single{it.token.role==ConfigurationOwnerRole.BEFORE};assertFalse(before.encrypted)
        assertThrows(IllegalStateException::class.java){files.export(before.token,ByteArrayOutputStream())}
    }
    @Test fun exportWriteFailureKeepsEverySourceByte() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);val id=stage(root,files)
        val entry=files.list().single{it.token.role==ConfigurationOwnerRole.BEFORE};val before=File(root,"$id/owner-before.fms").readBytes()
        val output=object:java.io.OutputStream(){override fun write(value:Int){throw java.io.IOException("synthetic export failure")}}
        assertThrows(java.io.IOException::class.java){files.export(entry.token,output)}
        assertArrayEquals(before,File(root,"$id/owner-before.fms").readBytes())
    }
    @Test fun unrelatedPathsAndForgedRolesCannotEscapeTheOwnedDirectory() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);stage(root,files)
        val token=files.list().first().token.copy(id="../../elsewhere")
        assertThrows(IllegalArgumentException::class.java){files.export(token,ByteArrayOutputStream())}
    }
    @Test fun historicalSnapshotsRemainAfterAnotherOperationIsStaged() {
        val root=temporary.newFolder();val files=ConfigurationOwnerFiles(root);val first=stage(root,files);val second=stage(root,files)
        assertEquals(setOf(first,second),files.list().map{it.token.id}.toSet());assertEquals(6,files.list().size)
    }
}
