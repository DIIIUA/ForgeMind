package com.forgemind.app

import com.forgemind.app.data.recovery.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.UUID

class VolatileRecoveryFilesTests {
    @get:Rule val temp=TemporaryFolder()
    private val root get()=File(temp.root,"volatile")
    private val scope=RecoveryDatabaseScope("forgemind.db",2)
    private fun store(sync:(File)->Unit = {})=VolatileRecoveryFiles(root,sync)
    @Test fun exactUnicodeAndLongTailSurviveWriterBufferBoundaries() {
        val body="x".repeat(8191)+"🧠世界".repeat(90_000)+"TAIL_END"
        val receipt=store().capture(scope,body);val out=ByteArrayOutputStream()
        assertEquals(receipt,store().copyVerified(receipt.id,out));assertEquals(body,out.toString("UTF-8"))
        assertEquals(body.toByteArray().size.toLong(),receipt.bytes)
    }
    @Test fun databaseRevisionAndUnknownSourceCannotJoinAnotherEpisode() {
        val current=store().capture(scope,"current")
        store().capture(scope.copy(revision=3),"different revision")
        store().capture(RecoveryDatabaseScope("forgemind-recovered-${UUID.randomUUID()}.db",2),"different database")
        store().capture(null,"unknown")
        assertEquals(listOf(current),store().eligible(scope));assertEquals(4,store().list().size)
    }
    @Test fun resolvedEpisodeNeverLeaksIntoLaterFailureOfTheSameDatabase() {
        val first=store().capture(scope,"first");store().resolve(scope)
        assertTrue(store().eligible(scope).isEmpty())
        val second=store().capture(scope,"second")
        assertNotEquals(first.episode,second.episode);assertEquals(listOf(second),store().eligible(scope));assertEquals(2,store().list().size)
    }
    @Test fun snapshotsInOneFailureAreImmutableAndClaimedOnlyExplicitly() {
        val first=store().capture(scope,"one");val second=store().capture(scope,"two")
        assertEquals(first.episode,second.episode);assertNotEquals(first.id,second.id)
        val archive=UUID.randomUUID().toString();store().claim(first.id,archive)
        assertEquals(listOf(second),store().eligible(scope));assertEquals(archive,store().receipt(first.id).claimedBy)
        assertEquals("one",store().payload(first.id).readText())
        assertThrows(IllegalArgumentException::class.java){store().claim(first.id,UUID.randomUUID().toString())}
    }
    @Test fun changedBodyCannotBeAttachedAsVerifiedSnapshot() {
        val first=store().capture(scope,"original");store().payload(first.id).writeText("changed")
        assertThrows(IllegalArgumentException::class.java){store().copyVerified(first.id,ByteArrayOutputStream())}
        assertEquals("changed",store().payload(first.id).readText())
    }
    @Test fun failedDirectoryBarrierKeepsAvailableTextWithoutInventingReceipt() {
        assertThrows(IOException::class.java){store{throw IOException("synthetic barrier failure")}.capture(scope,"AVAILABLE_END")}
        val retained=store().list().single();assertNull(retained.receipt)
        assertEquals("AVAILABLE_END",store().payload(retained.id).readText());assertTrue(store().eligible(scope).isEmpty())
    }
    @Test fun malformedUtf16IsReportedAndPartialTextIsRetained() {
        assertThrows(java.nio.charset.MalformedInputException::class.java){store().capture(scope,"available".repeat(2000)+"\uD800")}
        val retained=store().list().single();assertNull(retained.receipt)
        assertEquals("payload.partial",store().payload(retained.id).name);assertTrue(store().payload(retained.id).length()>0)
    }
    @Test fun corruptEpisodePointerIsPreservedAndCannotSelectOlderCaptures() {
        val first=store().capture(scope,"one")
        File(root,"episodes").listFiles()!!.single().writeText("{broken")
        val second=store().capture(scope,"two")
        assertNotEquals(first.episode,second.episode);assertEquals(listOf(second),store().eligible(scope))
        assertTrue(File(root,"episodes").listFiles()!!.any{it.name.startsWith("unclassified-")})
    }
    @Test fun traversalAndForeignDatabaseNamesAreRejected() {
        for(id in listOf("../outside","/absolute","bad"))assertThrows(IllegalArgumentException::class.java){store().payload(id)}
        assertThrows(IllegalArgumentException::class.java){store().capture(RecoveryDatabaseScope("../other.db",0),"body")}
        assertThrows(IllegalArgumentException::class.java){store().capture(scope.copy(revision=-1),"body")}
    }
}
