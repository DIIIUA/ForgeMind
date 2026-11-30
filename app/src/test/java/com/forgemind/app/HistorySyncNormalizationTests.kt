package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HistorySyncNormalizationTests {
    @get:Rule val temp=TemporaryFolder()
    private fun message(path:String)=ChatMessageEntity("m","s",0,"ASSISTANT","CONTENT_END","THINK_END",createdAt=1,attachmentsJson=
        JsonArray(listOf(JsonObject(mapOf("id" to JsonPrimitive("a"),"name" to JsonPrimitive("same.bin"),"mimeType" to JsonPrimitive("application/octet-stream"),
            "localPath" to JsonPrimitive(path),"future_provider" to JsonObject(mapOf("nested" to JsonPrimitive("KEEP_END"))))))).toString())
    @Test fun identicalBytesOnDifferentDevicesHaveTheSameWireRecordAndPreserveUnknownMetadata() {
        val a=temp.newFile().also{it.writeText("same bytes")};val b=temp.newFile().also{it.writeText("same bytes")}
        val ca=HistorySyncBlobCollector({if(it==a.path)a else null});val cb=HistorySyncBlobCollector({if(it==b.path)b else null})
        val ma=ca.message(message(a.path));val mb=cb.message(message(b.path));assertEquals(ma,mb);assertEquals(1L,ma.createdAt)
        assertTrue(ma.attachmentsJson.contains("KEEP_END"));assertEquals("CONTENT_END",ma.content);assertEquals("THINK_END",ma.thinking)
    }
    @Test fun sameFilenameWithDifferentBytesRemainsTwoDifferentBlobs() {
        val a=File(temp.newFolder(),"same.bin").also{it.writeText("one")};val b=File(temp.newFolder(),"same.bin").also{it.writeText("two")}
        val collector=HistorySyncBlobCollector({File(it)})
        val ma=collector.message(message(a.path));val mb=collector.message(message(b.path))
        assertNotEquals(ma.attachmentsJson,mb.attachmentsJson);assertEquals(2,collector.blobs.size)
    }
    @Test fun missingUnknownLocalPathIsNotSilentlyReplacedOrRemoved() {
        val collector=HistorySyncBlobCollector({null})
        try{collector.message(message("/unknown/private/path"));fail()}catch(_:IllegalArgumentException){}
        assertTrue(collector.blobs.isEmpty())
    }
    @Test fun missingKnownInstalledBlobCanUseTheVerifiedRetainedCopy() {
        val source=temp.newFile().also{it.writeText("retained")};val hash=HistorySyncHashes.file(source)
        val collector=HistorySyncBlobCollector({null},{if(it=="/installed/"+hash)hash else null},mapOf(hash to source))
        val wire=collector.message(message("/installed/"+hash));assertTrue(wire.attachmentsJson.contains("blob:"+hash));assertEquals(source,collector.blobs[hash])
    }
    @Test fun rawRemoteNativePathNeverInvokesTheInstaller() {
        var invoked=false
        try{HistorySyncNormalization.materializeMessage(message("/data/private/secret"),emptyMap()){_,_->invoked=true;"path"};fail()}catch(_:IllegalArgumentException){}
        assertFalse(invoked)
    }
    @Test fun materializationChangesOnlyTheContentAddressedLocalPath() {
        val source=temp.newFile().also{it.writeText("blob")};val hash=HistorySyncHashes.file(source)
        val wire=message("blob:"+hash)
        val restored=HistorySyncNormalization.materializeMessage(wire,mapOf(hash to source)){id,file->assertEquals(hash,id);assertEquals(source,file);"/owned/"+id}
        val expected=Json.parseToJsonElement(wire.attachmentsJson).jsonArray[0].jsonObject.toMutableMap()
        expected["localPath"]=JsonPrimitive("/owned/"+hash)
        assertEquals(JsonArray(listOf(JsonObject(expected))).toString(),restored.attachmentsJson)
        assertEquals(wire.copy(attachmentsJson=restored.attachmentsJson),restored)
    }
    @Test fun changedVerifiedBlobPreventsNativeInstallation() {
        val source=temp.newFile().also{it.writeText("original")};val hash=HistorySyncHashes.file(source);source.writeText("changed");var invoked=false
        try{HistorySyncNormalization.materializeMessage(message("blob:"+hash),mapOf(hash to source)){_,_->invoked=true;"path"};fail()}catch(_:IllegalStateException){}
        assertFalse(invoked)
    }
}
