package com.forgemind.app

import com.forgemind.app.data.db.*
import com.forgemind.app.data.history.*
import com.forgemind.app.agent.*
import com.forgemind.app.data.model.ProviderConfig
import java.io.Reader
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MessageMetadataTests {
    @Test fun toolIdsAreExtractedWithoutTreatingNestedArgumentIdsAsCalls() {
        assertEquals("""[{"id":"a"},{"id":"b"}]""",MessageReadMetadataSql.toolIds(
            """[{"arguments":{"id":"nested","items":[1,true,null,{"id":"also-nested"}]},"id":"a"},{"id":"b"}]"""))
    }
    @Test fun unicodeEscapesAndJsonLookingStringsDoNotChangeIdentity() {
        val raw="""[{"argumentsJson":"{\"id\":\"fake\"}","id":"\u0430\uD83D\uDE80\"\\"}]"""
        assertEquals("а🚀\"\\",Json.parseToJsonElement(MessageReadMetadataSql.toolIds(raw)).jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)
    }
    @Test fun duplicateKeysKeepTheLastValueIncludingNullAndCompoundReplacement() {
        assertEquals("""[{"id":"last"}]""",MessageReadMetadataSql.toolIds("""[{"id":{},"id":"last"}]"""))
        assertEquals("[]",MessageReadMetadataSql.toolIds("""[{"id":"first","id":null}]"""))
        assertEquals("null",MessageReadMetadataSql.toolIds("""[{"id":"first","id":{}}]"""))
    }
    @Test fun malformedArraysCannotBecomePlausibleToolMetadata() {
        for(raw in listOf("", "{}", "[{}]tail", "[{\"id\":\"a\",}]", "[{\"id\":\"a\",\"x\":[1,]}]", "[{\"x\":01}]", "[{\"x\":trueX}]", "[null]"))
            assertEquals(raw,"null",MessageReadMetadataSql.toolIds(raw))
    }
    @Test fun arbitrarilyDeepSkippedArgumentsDoNotUseTheJavaStack() {
        val raw="[{\"arguments\":"+"[".repeat(5000)+"0"+"]".repeat(5000)+",\"id\":\"after-deep-args\"}]"
        assertEquals("""[{"id":"after-deep-args"}]""",MessageReadMetadataSql.toolIds(raw))
    }
    @Test fun giantArgumentStringsAreSkippedByAStreamingReader() {
        val prefix="[{\"argumentsJson\":\"";val suffix="\",\"id\":\"kept\"}]";val size=8_000_000
        var at=0
        val reader=object:Reader() {
            override fun read(out:CharArray,off:Int,len:Int):Int {
                if(at>=prefix.length+size+suffix.length) return -1
                val n=minOf(len,prefix.length+size+suffix.length-at)
                repeat(n) {i -> val p=at+i;out[off+i]=if(p<prefix.length) prefix[p] else if(p<prefix.length+size) 'x' else suffix[p-prefix.length-size]}
                at+=n;return n
            }
            override fun close() {}
        }
        assertEquals("kept",JsonArrayMetadataReader.fields(reader,setOf("id"))!!.single()["id"])
        assertEquals(prefix.length+size+suffix.length,at)
    }
    @Test fun fingerprintsAreStableButAnyNewSaveGetsAFreshRevision() {
        val m=ChatMessageEntity("id","chat",0,"ASSISTANT",content="same",toolCallsJson="[]")
        val a=MessageReadMetadataSql.from(m);val b=MessageReadMetadataSql.from(m.copy(thinking="new private thinking"))
        assertEquals(a.contentHash,b.contentHash);assertNotEquals(a.revision,b.revision)
        assertFalse(a.toString().contains("same"));assertFalse(b.toString().contains("private thinking"))
    }
    @Test fun theLongFlagCountsUtf16CharactersRatherThanUtf8Bytes() {
        assertTrue(MessageReadMetadataSql.from(ChatMessageEntity("a","s",0,"TOOL",content="🚀".repeat(1500))).longContent)
        assertFalse(MessageReadMetadataSql.from(ChatMessageEntity("a","s",0,"TOOL",content="я".repeat(2000))).longContent)
    }
    @Test fun imageProjectionDoesNotCopyAttachmentPathsOrOtherFields() {
        val m=ChatMessageEntity("a","s",0,"USER",attachmentsJson="""[{"kind":"image","mimeType":"image/png","localPath":"synthetic-private-path"}]""")
        val meta=MessageReadMetadataSql.from(m);assertTrue(meta.hasImage);assertFalse(meta.toString().contains("synthetic-private-path"))
        assertEquals("[]",meta.toolIdsJson)
    }
    @Test fun handoffTargetCacheMustBelongToItsOwningChat() {
        val session=ChatSessionEntity("s","chat");val cfg=ProviderConfig("new",modelId="new-model")
        val packet=ModelHandoffPolicy.create(session,cfg,HandoffModel("old","old-model"),emptyList(),null,emptyList())
        val row=ChatMessageEntity("h","s",0,"SYSTEM",content=ModelHandoffPolicy.encode(packet),toolName=ModelHandoffPolicy.EVENT_TOOL_NAME)
        assertEquals("new-model",MessageReadMetadataSql.from(row).handoffModel)
        assertNull(MessageReadMetadataSql.from(row.copy(sessionId="other")).handoffModel)
    }
    @Test fun pcxScoringReadsUnsignedNativeIntegersAndIgnoresOtherChatsFrequencies() {
        fun blob(global:Int)=ByteBuffer.allocate(20).order(ByteOrder.nativeOrder()).putInt(1).putInt(1).putInt(3).putInt(global).putInt(1).array()
        assertTrue(HistoryRecallIndex.matchScore(blob(10))>0)
        assertEquals(HistoryRecallIndex.matchScore(blob(10)),HistoryRecallIndex.matchScore(blob(Int.MAX_VALUE)),0.0)
        assertEquals(0.0,HistoryRecallIndex.matchScore(byteArrayOf(0,0,0)),0.0)
        assertEquals(0.0,HistoryRecallIndex.matchScore(ByteBuffer.allocate(8).putInt(-1).putInt(1).array()),0.0)
    }
    @Test fun handoffReferenceSelectionStaysBoundedAndIncludesUnresolvedCalls() {
        val rows=(0 until 1000).map {i ->ChatMessageEntity("m$i","s",i,if(i%2==0) "USER" else "ASSISTANT",
            toolCallsJson=if(i==1) """[{"id":"unresolved"}]""" else "[]")}
        val ids=ModelHandoffPolicy.referenceIds(rows)
        assertTrue("m1" in ids);assertTrue("m998" in ids);assertTrue(ids.size<=20)
    }
    @Test fun realSqlProbeUsesProductionProjectionDdlAndFtsQuery() {
        val msg=ChatMessageEntity("fixture","chat",0,"ASSISTANT",content="preserved",toolCallsJson="""[{"id":"call-A","argumentsJson":"NEVER_IN_METADATA"}]""")
        val meta=MessageReadMetadataSql.from(msg)
        assertFalse(meta.toolIdsJson.contains("NEVER_IN_METADATA"))
        val triggers=mutableListOf<String>()
        val sink=java.lang.reflect.Proxy.newProxyInstance(androidx.sqlite.db.SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(androidx.sqlite.db.SupportSQLiteDatabase::class.java)) { _,method,args ->
            if(method.name=="execSQL") {triggers+=args!![0] as String;null} else error("Unexpected SQL fixture call: ${method.name}")
        } as androidx.sqlite.db.SupportSQLiteDatabase
        MessageReadMetadataSql.installTriggers(sink)
        val fixture=buildJsonObject {
            put("metadata_create",MessageReadMetadataSql.CREATE);put("header_sql",ChatHistorySource.HEADER_SQL)
            put("graph_index",MessageReadMetadataSql.GRAPH_INDEX);put("triggers",JsonArray(triggers.map(::JsonPrimitive)))
            put("fts_create",JsonArray(HistoryRecallIndex.CREATE_SQL.map(::JsonPrimitive)));put("fts_match",HistoryRecallIndex.MATCH_SQL)
            put("expected_hash",meta.contentHash);put("tool_ids",meta.toolIdsJson)
        }
        java.io.File("build/qa/lazy-history/production-sql.json").apply {parentFile.mkdirs();writeText(fixture.toString())}
    }
    @Test fun updateTriggerCoversStreamingErrorExclusionAndParentChanges() {
        val statements = mutableListOf<String>()
        val sink = java.lang.reflect.Proxy.newProxyInstance(
            androidx.sqlite.db.SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(androidx.sqlite.db.SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL") { statements += args!![0] as String; null }
            else error("Unexpected SQL call: ${method.name}")
        } as androidx.sqlite.db.SupportSQLiteDatabase
        MessageReadMetadataSql.installTriggers(sink)
        assertTrue(statements.any { it.contains("DROP TRIGGER IF EXISTS message_metadata_update") })
        val createTrigger = statements.first { it.contains("CREATE TRIGGER") && it.contains("message_metadata_update") }
        for (column in listOf("isStreaming", "isError", "excludedFromContext", "parentMessageId")) {
            assertTrue("Trigger must invalidate metadata on $column update", createTrigger.contains(column))
        }
    }
}
