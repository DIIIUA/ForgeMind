package com.forgemind.app.data.history

import com.forgemind.app.data.memory.SemanticMath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs

/** Fixed little-endian private cache format, not a chat/archive serialization. */
object HistoryVectorCodec {
    const val DIMENSIONS=512
    const val MAX_CHUNKS=32 // A history fragment is <=1800 UTF-16 chars, <=17 WordPiece windows.
    private const val MAGIC=0x464d4856
    fun encode(vectors:List<FloatArray>):ByteArray {
        require(vectors.size in 1..MAX_CHUNKS)
        val b=ByteBuffer.allocate(16+vectors.size*DIMENSIONS*4).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(MAGIC).putInt(1).putInt(DIMENSIONS).putInt(vectors.size)
        for(v in vectors) {
            require(v.size==DIMENSIONS)
            for(x in SemanticMath.normalize(v)) b.putFloat(x)
        }
        return b.array()+MessageDigest.getInstance("SHA-256").digest(b.array())
    }
    fun decode(bytes:ByteArray):List<FloatArray>?=runCatching {
        require(bytes.size in (16+DIMENSIONS*4+32)..(16+MAX_CHUNKS*DIMENSIONS*4+32))
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.int==MAGIC && b.int==1 && b.int==DIMENSIONS)
        val n=b.int;require(n in 1..MAX_CHUNKS && bytes.size==16+n*DIMENSIONS*4+32)
        require(MessageDigest.isEqual(bytes.copyOfRange(bytes.size-32,bytes.size),
            MessageDigest.getInstance("SHA-256").digest(bytes.copyOf(bytes.size-32))))
        List(n) {FloatArray(DIMENSIONS) {b.float}.also {v ->
            require(v.all(Float::isFinite) && abs(v.sumOf {it.toDouble()*it}-1.0)<0.002)
        }}
    }.getOrNull()
}
