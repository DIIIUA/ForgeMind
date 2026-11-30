package com.forgemind.app

import com.forgemind.app.data.history.HistoryVectorCodec
import org.junit.Assert.*
import org.junit.Test

class HistoryVectorCodecTests {
    private fun vector(axis:Int)=FloatArray(512) {if(it==axis) 3f else 0f}
    @Test fun roundtripRetainsAllChunksAndNormalizesEachOne() {
        val restored=HistoryVectorCodec.decode(HistoryVectorCodec.encode(listOf(vector(0),vector(511))))!!
        assertEquals(2,restored.size);assertEquals(1f,restored[0][0],0f);assertEquals(1f,restored[1][511],0f)
    }
    @Test fun wrongDimensionsEmptyZeroOrNonfiniteVectorsAreRejected() {
        for(vectors in listOf(emptyList(),listOf(FloatArray(2)),listOf(FloatArray(512)),listOf(FloatArray(512) {Float.NaN})))
            assertTrue(runCatching {HistoryVectorCodec.encode(vectors)}.isFailure)
    }
    @Test fun payloadAndDigestCorruptionAreDetected() {
        val bytes=HistoryVectorCodec.encode(listOf(vector(0)))
        for(at in listOf(0,12,18,bytes.lastIndex)) {
            val changed=bytes.copyOf();changed[at]=(changed[at].toInt() xor 1).toByte();assertNull(HistoryVectorCodec.decode(changed))
        }
    }
    @Test fun truncatedOrAppendedDataNeverBecomesAValidVector() {
        val bytes=HistoryVectorCodec.encode(listOf(vector(0)))
        assertNull(HistoryVectorCodec.decode(bytes.dropLast(1).toByteArray()));assertNull(HistoryVectorCodec.decode(bytes+byteArrayOf(0)))
        assertNull(HistoryVectorCodec.decode(byteArrayOf()))
    }
    @Test fun impossibleChunkCountCannotAllocateUnboundedMemory() {
        val bytes=HistoryVectorCodec.encode(listOf(vector(0)));java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(12,Int.MAX_VALUE)
        assertNull(HistoryVectorCodec.decode(bytes))
    }
    @Test fun allHistoryFragmentWindowsFitTheBoundWithoutTruncatingTheTail() {
        val vectors=List(32) {vector(it)};assertEquals(32,HistoryVectorCodec.decode(HistoryVectorCodec.encode(vectors))!!.size)
        assertTrue(runCatching {HistoryVectorCodec.encode(vectors+vector(33))}.isFailure)
    }
}
