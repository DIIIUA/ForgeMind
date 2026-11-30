package com.forgemind.app.ui.components

/** Bounded text layouts; ranges retain every UTF-16 unit, including paragraph breaks and emoji. */
object LongTextChunks {
    fun ranges(text:String,limit:Int=4096):List<IntRange> {
        require(limit>=2)
        val result=ArrayList<IntRange>()
        var start=0
        while(start<text.length) {
            var end=minOf(start.toLong()+limit,text.length.toLong()).toInt()
            if(end<text.length) {
                // Search only inside this block: a single enormous paragraph must stay linear-time.
                for(i in end-1 downTo start+limit/2) if(text[i]=='\n') {end=i+1;break}
                if(Character.isHighSurrogate(text[end-1]) && Character.isLowSurrogate(text[end])) end--
                if(text[end-1]=='\r' && text[end]=='\n') end++
            }
            result+=start until end
            start=end
        }
        return result
    }
}
