package com.forgemind.app.voice

import kotlinx.serialization.json.*

enum class SpeechTimingSource { SERVICE, FORCED_ALIGNMENT }
data class SpeechWordTiming(val textStart: Int, val textEnd: Int, val startUs: Long, val endUs: Long,
    val source: SpeechTimingSource)
data class SpeechPlaybackProgress(val phase: SpeechPlaybackPhase = SpeechPlaybackPhase.FINISHED,
    val spokenText: String = "", val currentWord: String = "", val word: SpeechWordTiming? = null,
    val operationId: String = "", val chunk: Int = 0)

/** Formats are converted to media-time microseconds and verified offsets in this exact speech text.
 * Missing/mismatched labels are omitted, never invented from character count or another synthesis. */
object SpeechTimings {
    fun parse(root: JsonElement, text: String, path: String = ""): List<SpeechWordTiming> {
        val obj = root as? JsonObject ?: return emptyList()
        if(path.isBlank()) {
            for(key in listOf("alignment","normalized_alignment")) {
                val alignment = obj[key] as? JsonObject ?: continue
                characterTimings(alignment,text).takeIf {it.isNotEmpty()}?.let {return it}
            }
        }
        val selected = if(path.isNotBlank()) SpeechHttpRequest.at(root,path) else obj["segments"] ?: obj["words"]
        if(selected == null || selected == JsonNull) return emptyList()
        val rate = (obj["sample_rate"] as? JsonPrimitive)?.intOrNull?.takeIf {it in 8000..192000}
        val source = if((obj["alignment"] as? JsonPrimitive)?.contentOrNull?.contains("forced")==true)
            SpeechTimingSource.FORCED_ALIGNMENT else SpeechTimingSource.SERVICE
        val nodes = mutableListOf<JsonObject>();var visited=0
        fun walk(value: JsonElement, depth: Int) {
            if(depth>5 || visited++>=100000) return
            when(value) {
                is JsonArray -> value.take(100000-nodes.size).forEach {walk(it,depth+1)}
                is JsonObject -> if(value["words"] is JsonArray) walk(value.getValue("words"),depth+1) else nodes.add(value)
                else -> Unit
            }
        }
        walk(selected,0)
        val result = mutableListOf<SpeechWordTiming>(); var cursor = 0; var previousTime = 0L
        for(node in nodes) {
            val token = (node["text"] ?: node["word"])?.let {(it as? JsonPrimitive)?.contentOrNull}?.trim().orEmpty()
            if(token.isEmpty()) continue
            fun number(key:String)=(node[key] as? JsonPrimitive)?.doubleOrNull?.takeIf {it.isFinite() && it>=0}
            val start = when {
                number("start_us")!=null -> number("start_us")!!
                number("start_ms")!=null -> number("start_ms")!!*1000
                number("start_sample")!=null && rate!=null -> number("start_sample")!!*1_000_000/rate
                number("start")!=null -> number("start")!!*1_000_000
                else -> continue
            }
            val end = when {
                number("end_us")!=null -> number("end_us")!!
                number("end_ms")!=null -> number("end_ms")!!*1000
                number("end_sample")!=null && rate!=null -> number("end_sample")!!*1_000_000/rate
                number("end")!=null -> number("end")!!*1_000_000
                else -> continue
            }
            if(start<previousTime || end<=start || end>86_400_000_000.0) continue
            // A service may use offsets local to a segment: verify them or find the next exact word.
            val provided = (node["char_start"] ?: node["text_start"])?.let {(it as? JsonPrimitive)?.intOrNull}
            val begin = provided?.takeIf {it>=cursor && it<=text.length-token.length && text.startsWith(token,it)}
                ?: text.indexOf(token,cursor).takeIf {it>=0} ?: continue
            val finish = begin+token.length
            result += SpeechWordTiming(begin,finish,start.toLong(),end.toLong(),source)
            cursor=finish;previousTime=end.toLong()
        }
        return result
    }
    private fun characterTimings(node:JsonObject,text:String):List<SpeechWordTiming> {
        val chars = node["characters"] as? JsonArray ?: return emptyList()
        val starts = node["character_start_times_seconds"] as? JsonArray ?: return emptyList()
        val ends = node["character_end_times_seconds"] as? JsonArray ?: return emptyList()
        if(chars.size!=starts.size || chars.size!=ends.size || chars.size>100000) return emptyList()
        val values=chars.map {(it as? JsonPrimitive)?.contentOrNull ?: return emptyList()}
        if(values.joinToString("")!=text) return emptyList()
        val offsets=mutableListOf<Int>();var offset=0
        for(value in values) {offsets+=offset;offset+=value.length}
        val result=mutableListOf<SpeechWordTiming>();var previousEnd=0L;var index=0
        for(match in Regex("\\S+").findAll(text)) {
            while(index<offsets.size && offsets[index]+values[index].length<=match.range.first) index++
            if(index>=offsets.size) break
            val first=index
            while(index+1<offsets.size && offsets[index+1]<match.range.last+1) index++
            val last=index++
            val start=(starts[first] as? JsonPrimitive)?.doubleOrNull ?: continue
            val end=(ends[last] as? JsonPrimitive)?.doubleOrNull ?: continue
            if(!start.isFinite() || !end.isFinite() || start<0 || end<=start || end>86400) continue
            val from=(start*1_000_000).toLong();val to=(end*1_000_000).toLong()
            if(from<previousEnd) continue
            result+=SpeechWordTiming(match.range.first,match.range.last+1,from,to,SpeechTimingSource.SERVICE)
            previousEnd=to
        }
        return result
    }
    fun current(words:List<SpeechWordTiming>,positionUs:Long):SpeechWordTiming? {
        var low=0;var high=words.lastIndex;var found=-1
        while(low<=high) {val mid=(low+high) ushr 1;if(words[mid].startUs<=positionUs) {found=mid;low=mid+1} else high=mid-1}
        return words.getOrNull(found)?.takeIf {positionUs<it.endUs}
    }
}
