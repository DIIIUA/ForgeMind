package com.forgemind.app

import com.forgemind.app.data.recovery.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

class DatabaseSelectionTests {
    @get:Rule val temp = TemporaryFolder()
    private val databases get() = File(temp.root,"databases").apply { mkdirs() }
    private val state get() = File(temp.root,"files/routing")
    private fun files(publish:(File,File)->Unit={a,b->Files.move(a.toPath(),b.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);Unit})=
        DatabaseSelectionFiles(state,databases,{},publish)
    private fun restored() = "forgemind-recovered-${UUID.randomUUID()}.db".also { File(databases,it).writeText("verified fixture bytes") }
    @Test fun legacyDatabaseIsAdoptedWithoutChangingItsBytes() {
        val original=File(databases,"forgemind.db").apply {writeText("original bytes")}
        val choice=files().initialize(true)
        assertTrue(choice.initialized);assertEquals("forgemind.db",choice.active);assertEquals("original bytes",original.readText())
    }
    @Test fun aFreshInstallCanCreateOnlyItsFirstDatabase() {
        val files=files();val choice=files.initialize(false);assertFalse(choice.initialized)
        File(databases,choice.active).writeText("new database")
        assertTrue(files.markInitialized(choice).initialized)
        assertTrue(this.files().read().initialized)
    }
    @Test fun missingDatabaseWithHistoryEvidenceNeverBecomesAFreshInstall() {
        assertThrows(DatabaseSelectionUnavailable::class.java){files().initialize(true)}
        assertFalse(File(databases,"forgemind.db").exists())
    }
    @Test fun orphanWalOrRecoveredFilesBlockAmbiguousInitialization() {
        val wal=File(databases,"forgemind.db-wal").apply {writeText("WAL bytes")}
        assertThrows(DatabaseSelectionUnavailable::class.java){files().initialize(false)}
        wal.delete();restored()
        assertThrows(DatabaseSelectionUnavailable::class.java){files().initialize(false)}
    }
    @Test fun atomicSelectionSurvivesReloadAndRetainsThePreviousDatabase() {
        File(databases,"forgemind.db").writeText("old");val store=files();store.initialize(true)
        val name=restored();val next=store.selectRestored(name,0)
        assertEquals(name,files().read().active);assertEquals(1,next.revision)
        assertEquals(listOf("forgemind.db"),next.previous);assertEquals("old",File(databases,"forgemind.db").readText())
    }
    @Test fun staleConcurrentRecoveryCannotReplaceANewerSelection() {
        File(databases,"forgemind.db").writeText("old");val store=files();store.initialize(true)
        val first=restored();store.selectRestored(first,0)
        assertThrows(IllegalStateException::class.java){store.selectRestored(restored(),0)}
        assertEquals(first,store.read().active)
    }
    @Test fun corruptPointerDoesNotSilentlyFallBackToThePreviousRoute() {
        File(databases,"forgemind.db").writeText("old");val store=files();store.initialize(true);store.selectRestored(restored(),0)
        File(state,"database-choice.json").writeText("{broken")
        assertThrows(DatabaseSelectionUnavailable::class.java){files().initialize(true)}
        assertTrue(File(state,"database-choice.previous.json").isFile)
    }
    @Test fun alteredPayloadWithUnchangedChecksumIsRejected() {
        File(databases,"forgemind.db").writeText("old");files().initialize(true)
        val pointer=File(state,"database-choice.json");pointer.writeText(pointer.readText().replace("forgemind.db","forgemindXX.db"))
        assertThrows(DatabaseSelectionUnavailable::class.java){files().read()}
    }
    @Test fun explicitRepairPreservesTheDamagedRouteAndSelectsOnlyANewFile() {
        File(databases,"forgemind.db").writeText("old");val store=files();store.initialize(true)
        File(state,"database-choice.json").writeText("{broken route")
        val fingerprint=store.rawFingerprint();val name=restored()
        assertEquals(name,store.repairRestored(name,fingerprint).active)
        assertEquals("{broken route",File(state,"database-choice.previous.json").readText())
        assertEquals("old",File(databases,"forgemind.db").readText())
    }
    @Test fun repairChecksTheActualDamagedPointerFingerprint() {
        File(databases,"forgemind.db").writeText("old");val store=files();store.initialize(true)
        val fingerprint=store.rawFingerprint();File(state,"database-choice.json").writeText("changed")
        assertThrows(IllegalStateException::class.java){store.repairRestored(restored(),fingerprint)}
        assertEquals("changed",File(state,"database-choice.json").readText())
    }
    @Test fun aFailedPointerPublishRetainsTheOldActiveDatabase() {
        File(databases,"forgemind.db").writeText("old");files().initialize(true)
        val failing=files { from,to -> if(to.name=="database-choice.json")throw IOException("synthetic write failure")
            else {Files.move(from.toPath(),to.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);Unit} }
        assertThrows(IOException::class.java){failing.selectRestored(restored(),0)}
        assertEquals("forgemind.db",files().read().active);assertEquals("old",File(databases,"forgemind.db").readText())
    }
    @Test fun traversalAndForeignDatabaseNamesAreRejected() {
        for(name in listOf("../outside.db","/outside.db","forgemind.db-wal","other.db","forgemind-recovered-not-a-uuid.db")) {
            assertFalse(DatabaseSelectionFiles.validName(name))
            assertThrows(IllegalArgumentException::class.java){files().database(name)}
        }
    }
}
