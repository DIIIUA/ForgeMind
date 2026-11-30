package com.forgemind.app.data.recovery

import com.forgemind.app.data.archive.ArchiveJsonStream
import kotlinx.serialization.json.*
import java.io.*
import java.nio.charset.CodingErrorAction

data class RecoveryTextPage(val text:String,val offset:Long,val nextOffset:Long?)

/** Pages are a display limit only. The raw file export and rendered source retain every character. */
object RecoveryTextPages {
    private fun reader(file:File)=PushbackReader(InputStreamReader(file.inputStream(),Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)),2)
    fun read(file:File,offset:Long=0,limit:Int=12_000,cancelled:()->Unit = {}):RecoveryTextPage {
        require(offset>=0 && limit in 2..100_000)
        return reader(file).use {input->
            val buffer=CharArray(8192);var remaining=offset
            while(remaining>0){cancelled();val count=input.read(buffer,0,minOf(remaining,buffer.size.toLong()).toInt());require(count>0){"Page offset is outside the file"};remaining-=count}
            val text=StringBuilder(limit+1)
            while(text.length<limit){cancelled();val value=input.read();if(value<0)break;text.append(value.toChar())}
            // Include the low half with its high half; the next page never begins inside a pair.
            if(text.lastOrNull()?.isHighSurrogate()==true){val value=input.read();require(value>=0 && value.toChar().isLowSurrogate());text.append(value.toChar())}
            val hasMore=input.read()>=0
            RecoveryTextPage(text.toString(),offset,if(hasMore)offset+text.length else null)
        }
    }
    /** Known engine envelopes become readable text, one queued record at a time. Unknown formats remain raw. */
    fun render(source:File,destination:File,cancelled:()->Unit = {}):Boolean {
        var version:Int?=null
        val recognized=runCatching{source.inputStream().use {ArchiveJsonStream(it,emptySet(),setOf("version"),cancelled)
            .visit({key,value->if(key=="version")version=Json.parseToJsonElement(value).jsonPrimitive.intOrNull},{_,_->})};version==1}.getOrDefault(false)
        if(!recognized){copy(source,destination,cancelled);return false}
        var records=0
        try {
            OutputStreamWriter(destination.outputStream(),Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)).buffered().use {out->
                source.inputStream().use {ArchiveJsonStream(it,setOf("queued_inputs"),setOf("live_message"),cancelled).visit(
                    {_,raw->if(raw!="null"){writeRecord("live_message",raw,out);records++}},
                    {_,raw->writeRecord("queued_inputs",raw,out);records++})}
            }
        } catch(error:Exception) {
            // Cancellation remains cancellation; a malformed/legacy envelope is still available as exact raw bytes.
            cancelled();copy(source,destination,cancelled);return false
        }
        if(records==0){copy(source,destination,cancelled);return false}
        return true
    }
    private fun writeRecord(kind:String,raw:String,out:Writer) {
        val obj=Json.parseToJsonElement(raw).jsonObject
        out.write("[$kind]\n")
        // Every field is retained, including unknown future fields and attachment metadata.
        obj.forEach{(key,value)->out.write("$key:\n");out.write((value as? JsonPrimitive)?.takeIf{it.isString}?.content?:value.toString());out.write("\n\n")}
    }
    private fun copy(from:File,to:File,cancelled:()->Unit) {
        from.inputStream().use {input->to.outputStream().use{out->val buf=ByteArray(65_536);while(true){cancelled();val n=input.read(buf);if(n<0)break;out.write(buf,0,n)}}}
    }
}
