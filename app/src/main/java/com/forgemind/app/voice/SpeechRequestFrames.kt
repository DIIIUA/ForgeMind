package com.forgemind.app.voice

/** Split only when the actual encoded protocol frame does not fit; preserve all Unicode scalars. */
object SpeechRequestFrames {
    fun split(text: String, maxBytes: Int, encodedBytes: (String) -> Int): List<String> {
        require(maxBytes > 0)
        var rest=text.trim();val result=mutableListOf<String>()
        while(rest.isNotEmpty()) {
            if(encodedBytes(rest)<=maxBytes) {result+=rest;break}
            var low=0;var high=rest.length
            while(low<high) {val mid=(low+high+1) ushr 1;if(encodedBytes(rest.substring(0,mid))<=maxBytes) low=mid else high=mid-1}
            if(low>0 && low<rest.length && rest[low-1].isHighSurrogate() && rest[low].isLowSurrogate()) low--
            require(low>0) {"Speech protocol frame cannot contain this text"}
            val boundary=rest.lastIndexOf(' ',low).takeIf {it>0} ?: low
            result+=rest.substring(0,boundary).trimEnd();rest=rest.substring(boundary).trimStart()
        }
        return result
    }
}
