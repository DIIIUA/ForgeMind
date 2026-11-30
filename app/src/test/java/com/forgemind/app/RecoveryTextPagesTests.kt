package com.forgemind.app

import com.forgemind.app.data.recovery.RecoveryTextPages
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RecoveryTextPagesTests {
    @get:Rule val temp=TemporaryFolder()
    private fun file(text:String)=temp.newFile().apply{writeText(text)}
    @Test fun pagesReassembleCompleteLongAnswerAndThinkingWithoutSplittingSurrogates() {
        val text="x".repeat(11_999)+"🧠世界".repeat(30_000)+"LONG_THINKING_END"
        val source=file(text);val result=StringBuilder();var offset=0L
        do {val page=RecoveryTextPages.read(source,offset);assertFalse(page.text.firstOrNull()?.isLowSurrogate()==true)
            assertFalse(page.text.lastOrNull()?.isHighSurrogate()==true);result.append(page.text);offset=page.nextOffset?:-1L
        } while(offset>=0)
        assertEquals(text,result.toString());assertEquals(text,source.readText())
    }
    @Test fun emptyAndExactBoundaryPagesHaveNoPhantomNextPage() {
        assertNull(RecoveryTextPages.read(file("")).nextOffset)
        assertNull(RecoveryTextPages.read(file("x".repeat(12_000))).nextOffset)
        val source=file("x".repeat(12_000)+"END");val first=RecoveryTextPages.read(source)
        assertEquals(12_000L,first.nextOffset);assertEquals("END",RecoveryTextPages.read(source,first.nextOffset!!).text)
    }
    @Test fun malformedUtf8AndInvalidOffsetsAreReportedWithoutChangingSource() {
        val source=temp.newFile().apply{writeBytes(byteArrayOf(0xC3.toByte(),0x28))}
        assertThrows(java.nio.charset.MalformedInputException::class.java){RecoveryTextPages.read(source)}
        assertEquals(2L,source.length());assertThrows(IllegalArgumentException::class.java){RecoveryTextPages.read(file("ok"),9)}
    }
    @Test fun readableEngineEnvelopeKeepsExactTextThinkingAndUnknownRecordFields() {
        val content="ANSWER\n"+"Ответ🧠".repeat(10_000)+"ANSWER_END"
        val thinking="THINKING\n"+"世界".repeat(10_000)+"THINKING_END"
        val raw=buildJsonObject{put("version",1);putJsonArray("queued_inputs"){add(buildJsonObject{put("text","QUEUE_END");put("future_field","FUTURE_END")})}
            putJsonObject("live_message"){put("content",content);put("thinking",thinking)}}.toString()
        val source=file(raw);val view=temp.newFile();assertTrue(RecoveryTextPages.render(source,view))
        val text=view.readText();assertTrue(text.contains(content));assertTrue(text.contains(thinking));assertTrue(text.contains("FUTURE_END"));assertEquals(raw,source.readText())
    }
    @Test fun legacyMergedUnknownAndEmptyEnvelopesFallBackToExactOriginal() {
        for(raw in listOf("{\"captured_before_restart\":{\"text\":\"OLD_END\"}}","{\"version\":2,\"text\":\"FUTURE_END\"}",
            "{\"version\":1,\"queued_inputs\":[]}","{partially written JSON")) {
            val source=file(raw);val view=temp.newFile();assertFalse(RecoveryTextPages.render(source,view));assertArrayEquals(source.readBytes(),view.readBytes())
        }
    }
    @Test fun malformedRecordOrUnpairedDecodedSurrogateRetainsRawJson() {
        for(raw in listOf("{\"version\":1,\"queued_inputs\":[7]}","{\"version\":1,\"live_message\":{\"text\":\"\\uD800\"}}")) {
            val source=file(raw);val view=temp.newFile();assertFalse(RecoveryTextPages.render(source,view));assertEquals(raw,view.readText())
        }
    }
    @Test fun cancellationPropagatesAndNeverModifiesOriginal() {
        val source=file("original");assertThrows(IOException::class.java){RecoveryTextPages.read(source){throw IOException("cancel")}}
        assertEquals("original",source.readText())
    }
}
