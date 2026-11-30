package com.forgemind.app

import com.forgemind.app.ui.components.LongTextChunks
import org.junit.Assert.*
import org.junit.Test

class LongThinkingTextTests {
    private fun restore(text:String,limit:Int)=LongTextChunks.ranges(text,limit).joinToString("") {text.substring(it)}
    @Test fun paragraphBoundariesRetainEveryOriginalCharacter() {
        val text="a".repeat(9)+"\n"+"b".repeat(20)+"\n\n\r\n  "
        val ranges=LongTextChunks.ranges(text,16)
        assertEquals("a".repeat(9)+"\n",text.substring(ranges.first()))
        assertEquals(text,restore(text,16));assertTrue(LongTextChunks.ranges("").isEmpty())
    }
    @Test fun validSurrogatePairsAndCrLfAreNotSplitBetweenLayouts() {
        val text="x🙂A\r\nБ🧭\r\n".repeat(17)
        for(limit in 2..11) {
            val chunks=LongTextChunks.ranges(text,limit).map {text.substring(it)}
            assertEquals(text,chunks.joinToString(""))
            chunks.forEach {assertFalse(Character.isLowSurrogate(it.first()));assertFalse(Character.isHighSurrogate(it.last()))}
            chunks.zipWithNext().forEach {(a,b)->assertFalse(a.endsWith('\r') && b.startsWith('\n'))}
        }
    }
    @Test fun aMillionCharacterSingleParagraphUsesBoundedLayoutsWithoutDroppingItsTail() {
        val text="абвгд".repeat(200_000)+" LAST 🧭"
        val ranges=LongTextChunks.ranges(text)
        assertTrue(ranges.size>200);assertEquals(0,ranges.first().first)
        assertEquals(text.lastIndex,ranges.last().last)
        assertTrue(ranges.all {it.last-it.first+1<=4097})
        assertEquals(text,ranges.joinToString("") {text.substring(it)})
    }
    @Test fun evenTheSmallestSupportedLayoutAlwaysMakesProgress() {
        val text="🙂🧭\r\nx\n".repeat(100)
        assertEquals(text,restore(text,2))
        assertTrue(runCatching {LongTextChunks.ranges(text,1)}.isFailure)
    }
}
