package com.forgemind.app

import com.forgemind.app.data.archive.ArchiveJsonStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.CancellationException

class ArchiveJsonStreamTests {
    private fun parse(text:String, fields:MutableMap<String,String> = linkedMapOf(), records:MutableList<String> = mutableListOf()):ArchiveJsonStream =
        ArchiveJsonStream(text.byteInputStream(),setOf("messages"),setOf("version")).also {
            it.visit({name,raw->fields[name]=raw},{_,raw->records+=raw})
        }
    private fun fails(text:String) { assertTrue("Accepted malformed JSON: ${text.take(70)}",runCatching { parse(text) }.isFailure) }

    @Test fun quotedDelimitersEscapesAndUnicodeKeepEveryCharacter() {
        val text="Привет🚀世界\u0000\n\r\t\b\u000c / \\ \" {} [] : ,".repeat(1000)+"EXACT_END"
        val records=mutableListOf<String>();val raw=Json.encodeToString(text)
        parse("{\"messages\":[$raw,\"\\uD83D\\uDE80\"]}",records=records)
        assertEquals(text,Json.decodeFromString<String>(records[0]));assertEquals("🚀",Json.decodeFromString<String>(records[1]))
    }
    @Test fun arbitraryOrderBomAndJsonWhitespaceAreAccepted() {
        val fields=linkedMapOf<String,String>();val records=mutableListOf<String>()
        val parser=parse("\uFEFF {\n\"messages\" : [ { \"a\" : [true, false, null] } ], \"version\": 10 } \r\n",fields,records)
        assertEquals("10",fields["version"]);assertEquals(1L,parser.records)
        assertEquals("{\"a\":[true,false,null]}",records.single())
    }
    @Test fun unknownLargeValuesAreSkippedWithoutRecordCapture() {
        val parser=parse("{\"future\":{\"large\":\"${"x".repeat(2_000_000)}\",\"nested\":[null,{\"n\":-1.2e+10}]},\"messages\":[\"tail\"]}")
        assertEquals(6,parser.maxCapturedChars);assertEquals(1L,parser.records)
    }
    @Test fun readBoundariesInsideUtf8EscapesAndNumbersAreSafe() {
        val source="{\"messages\":[\"🚀\\u0041\\\\\",-12.25e-6,0,true]}".byteInputStream()
        val tiny=object:FilterInputStream(source) {override fun read(b:ByteArray,off:Int,len:Int)=super.read(b,off,minOf(1,len))}
        val records=mutableListOf<String>()
        ArchiveJsonStream(tiny,setOf("messages"),emptySet()).visit({_,_->},{_,r->records+=r})
        assertEquals(listOf("\"🚀\\u0041\\\\\"","-12.25e-6","0","true"),records)
    }
    @Test fun validNumberGrammarIsNotRestrictedToIntegers() {
        val values=listOf("0","-0","1","-10","0.125","-2.5","1e5","1E+5","1e-5")
        val records=mutableListOf<String>();parse("{\"messages\":[${values.joinToString(",")}]}",records=records)
        assertEquals(values,records)
    }
    @Test fun malformedNumbersAreRejectedInRecordsAndUnknownFields() {
        listOf("+1","01","-01","-","1.",".2","1e","1e+","NaN","Infinity","1_000").forEach {
            fails("{\"messages\":[$it]}");fails("{\"unknown\":$it}")
        }
    }
    @Test fun brokenDelimitersAndTrailingDataAreNeverClipped() {
        listOf("", "[]", "{", "{\"messages\":[1,]}","{\"messages\":[}","{\"messages\" [1]}",
            "{\"messages\":[{}]", "{\"messages\":[{\"a\":1,}]} ","{}{}","{}garbage","{\"a\":tru}","{,}").forEach(::fails)
    }
    @Test fun invalidEscapesControlCharactersAndTruncatedUtf8AreRejected() {
        listOf("\"\\x\"","\"\\u12G4\"","\"\\u123\"","\"unclosed","\"line\nfeed\"").forEach { fails("{\"messages\":[$it]}") }
        val malformed="{\"messages\":[\"".toByteArray()+byteArrayOf(0xf0.toByte(),0x9f.toByte())
        assertTrue(runCatching { ArchiveJsonStream(malformed.inputStream(),setOf("messages"),emptySet()).visit({_,_->},{_,_->}) }.isFailure)
    }
    @Test fun duplicateDecodedTopLevelKeysAreRejected() {
        fails("{\"messages\":[],\"messages\":[]}")
        fails("{\"messages\":[],\"mess\\u0061ges\":[]}")
    }
    @Test fun excessiveDepthAndNamesFailExplicitly() {
        fails("{\"future\":"+"[".repeat(258)+"0"+"]".repeat(258)+"}")
        fails("{\"${"x".repeat(4096)}\":0}")
        fails((0..256).joinToString(",","{","}"){"\"f$it\":0"})
    }
    @Test fun emptyArraysAndEmptyDocumentHaveNoInventedRecords() {
        assertEquals(0L,parse("{\"messages\":[]}").records);assertEquals(0L,parse("{}").records)
    }
    @Test fun cancellationInterruptsARecordAndAnUnknownLargeString() {
        for(key in listOf("messages","unknown")) {
            val source=if(key=="messages")"{\"messages\":[\"${"x".repeat(100_000)}\"]}" else "{\"unknown\":\"${"x".repeat(100_000)}\"}"
            var checks=0;var delivered=0
            val parser=ArchiveJsonStream(source.byteInputStream(),setOf("messages"),emptySet()) {
                if(++checks==4)throw CancellationException("explicit test cancellation")
            }
            assertThrows(CancellationException::class.java) { parser.visit({_,_->},{_,_->delivered++}) }
            assertEquals(0,delivered)
        }
    }
    @Test fun maximumCaptureTracksLargestRecordRatherThanWholeArray() {
        val records=List(500){Json.encodeToString("x".repeat(4096)+"TAIL$it")};var count=0
        val parser=ArchiveJsonStream(records.joinToString(",","{\"messages\":[","]}").byteInputStream(),setOf("messages"),emptySet())
        parser.visit({_,_->},{_,raw->assertTrue(Json.decodeFromString<String>(raw).endsWith("TAIL$count"));count++})
        assertEquals(500,count);assertEquals(records.maxOf{it.length},parser.maxCapturedChars)
    }
}
