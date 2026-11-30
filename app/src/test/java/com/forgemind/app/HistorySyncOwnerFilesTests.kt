package com.forgemind.app

import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CancellationException

class HistorySyncOwnerFilesTests {
    @get:Rule val temp=TemporaryFolder()
    private val slot="a".repeat(64)
    private val binding="b".repeat(64)
    private val workspace=UUID.randomUUID().toString()
    private val id=UUID.randomUUID().toString()
    private fun source(role:HistorySyncOwnerRole=HistorySyncOwnerRole.BEFORE):File=
        File(temp.root,"$slot/$binding/${role.directory}/$id.${role.suffix}").also{check(it.parentFile!!.isDirectory || it.parentFile!!.mkdirs());it.writeText("ORIGINAL")}
    @Test fun inventoriesOnlyHistoryWithoutInitializingRoutesOrRequiringJobKeys() {
        val original=source();File(original.parentFile,"cursor.json").writeText("DAMAGED_ROUTE")
        File(original.parentFile,"$id.job").writeText("DO_NOT_EXPORT_KEY")
        val before=temp.root.walkTopDown().filter{it.isFile}.associate{it.relativeTo(temp.root).path to it.readBytes().toList()}
        val inventory=HistorySyncOwnerFiles(temp.root).list(mapOf(slot to workspace))
        assertEquals(1,inventory.size);assertEquals(workspace,inventory.single().workspace)
        assertEquals(HistorySyncOwnerRole.BEFORE,inventory.single().role)
        assertEquals(before,temp.root.walkTopDown().filter{it.isFile}.associate{it.relativeTo(temp.root).path to it.readBytes().toList()})
    }
    @Test fun pinRefusesAChangedCandidateAndExactHashRefusesSameSizeInPlaceDamage() {
        val original=source();val files=HistorySyncOwnerFiles(temp.root);val candidate=files.list().single()
        val pinned=files.pin(candidate);val modified=original.lastModified()
        original.writeText("MODIFIED");check(original.setLastModified(modified))
        assertEquals(candidate.bytes,original.length())
        try{files.current(pinned.token);fail()}catch(_:HistorySyncOwnerChanged){}
        original.appendText("LONGER")
        try{files.pin(candidate);fail()}catch(_:HistorySyncOwnerChanged){}
        assertEquals("MODIFIEDLONGER",original.readText())
    }
    @Test fun unsafeIdentityCannotSelectAFileOutsideInventory() {
        val original=source();val files=HistorySyncOwnerFiles(temp.root);val candidate=files.list().single()
        for(changed in listOf(candidate.copy(slot="../"),candidate.copy(binding="../"),candidate.copy(id="../../other"))) {
            try{files.pin(changed);fail()}catch(_:IllegalArgumentException){}
        }
        assertEquals("ORIGINAL",original.readText())
    }
    @Test fun orphanComparisonIsAccessibleWithoutPointerOrMetadata() {
        val original=source(HistorySyncOwnerRole.LOCAL);val files=HistorySyncOwnerFiles(temp.root)
        val pinned=files.pin(files.list().single());assertNull(pinned.review)
        assertEquals(original,pinned.file);assertFalse(File(original.parentFile,"comparison.json").exists())
    }
    @Test fun cancellationKeepsOriginalAndEmptyDamagedCipherCanStillBeCopied() {
        val original=source();val files=HistorySyncOwnerFiles(temp.root)
        try{files.list(cancelled={throw CancellationException()});fail()}catch(_:CancellationException){}
        assertEquals("ORIGINAL",original.readText());original.writeBytes(byteArrayOf())
        val pinned=files.pin(files.list().single());assertEquals(0L,pinned.token.bytes)
        assertEquals(HistorySyncHashes.bytes(byteArrayOf()),pinned.token.sha256)
    }
    @Test fun oneOversizedDamagedFileDoesNotHideOtherRetainedSnapshots() {
        source();val damaged=source(HistorySyncOwnerRole.CURSOR)
        RandomAccessFile(damaged,"rw").use{it.setLength(HistorySyncCipher.MAX_CIPHER+1)}
        val files=HistorySyncOwnerFiles(temp.root);val candidates=files.list()
        assertEquals(2,candidates.size);assertNotNull(files.pin(candidates.single{it.role==HistorySyncOwnerRole.BEFORE}))
        try{files.pin(candidates.single{it.role==HistorySyncOwnerRole.CURSOR});fail()}catch(_:IllegalArgumentException){}
        assertEquals(HistorySyncCipher.MAX_CIPHER+1,damaged.length())
    }
}
