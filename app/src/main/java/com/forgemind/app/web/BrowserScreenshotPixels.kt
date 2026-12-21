package com.forgemind.app.web

import java.nio.ByteBuffer
import kotlin.math.sqrt

internal object BrowserScreenshotPixels {
    data class Size(val width:Int,val height:Int)
    fun viewport(width:Int,height:Int):Size {
        val w=if(width>0) width else 1080
        val h=if(height>0) height else 1920
        val scale=minOf(1.0,4096.0/w,4096.0/h,sqrt(4_194_304.0/(w.toDouble()*h)))
        return Size((w*scale).toInt().coerceAtLeast(1),(h*scale).toInt().coerceAtLeast(1))
    }
    /** ImageReader rows can be padded. Never copy padding or advance the source's position. */
    fun packedRgba(source:ByteBuffer,width:Int,height:Int,rowStride:Int,pixelStride:Int):ByteBuffer {
        require(width>0 && height>0 && width.toLong()*height<=4_194_304L)
        require(pixelStride>=4 && rowStride.toLong()>=(width-1L)*pixelStride+4)
        val start=source.position()
        require(start.toLong()+(height-1L)*rowStride+(width-1L)*pixelStride+4<=source.limit())
        val result=ByteBuffer.allocateDirect(width*height*4)
        val input=source.duplicate()
        if(pixelStride==4) {
            val row=ByteArray(width*4)
            repeat(height) { y-> input.position(start+y*rowStride);input.get(row);result.put(row) }
        } else repeat(height) {y->repeat(width) {x->
            val offset=start+y*rowStride+x*pixelStride
            repeat(4) {result.put(input.get(offset+it))}
        }}
        result.flip();return result
    }
}
