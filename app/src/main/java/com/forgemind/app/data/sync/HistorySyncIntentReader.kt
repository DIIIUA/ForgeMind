package com.forgemind.app.data.sync

import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.serialization.json.*
import java.io.Closeable
import java.io.File
import java.io.OutputStreamWriter
import java.nio.charset.CodingErrorAction
import java.util.UUID

enum class HistorySyncIntentSide { BEFORE,AFTER }
enum class HistorySyncIntentSection { PROMPT,DETAILS }
enum class HistorySyncIntentItemKind { TASK,CONFIGURATION_NATIVE,CONFIGURATION_SELECTED,CONFIGURATION_SCHEDULES,CONFIGURATION_WITNESS }
data class HistorySyncIntentTask(val id:String,val name:String,val kind:HistorySyncIntentItemKind=HistorySyncIntentItemKind.TASK,
    val privateValues:Boolean=false)
data class HistorySyncIntentCurrent(val binding:String,val fingerprint:String)
enum class HistorySyncIntentMatch { BEFORE,AFTER,BOTH,OTHER,DIFFERENT_SELECTION,UNAVAILABLE }

/** Read-only, full text/field access. There is deliberately no execute/resume/apply method. */
interface HistorySyncIntentContent:Closeable {
    fun tasks():List<HistorySyncIntentTask>
    fun page(id:String,side:HistorySyncIntentSide,section:HistorySyncIntentSection,offset:Long=0,limit:Int=12000,
        cancelled:()->Unit={}):HistorySyncReviewPage
}
class HistorySyncIntentReader(val record:HistorySyncScheduleIntent,private val scratch:File):HistorySyncIntentContent {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val rendered=mutableMapOf<Triple<String,HistorySyncIntentSide,HistorySyncIntentSection>,File>()
    private val before=record.before.associateBy{it.id};private val after=record.after.associateBy{it.id}
    private var closed=false
    init{record.validate();check(scratch.isDirectory || scratch.mkdirs())}
    @Synchronized override fun tasks():List<HistorySyncIntentTask> {
        check(!closed);return (before.keys+after.keys).distinct().map{id->HistorySyncIntentTask(id,(before[id]?:after.getValue(id)).name)}
    }
    @Synchronized fun currentMatch(current:HistorySyncIntentCurrent?):HistorySyncIntentMatch {
        check(!closed);if(current==null)return HistorySyncIntentMatch.UNAVAILABLE
        require(HistorySyncMerge.hash(current.binding) && HistorySyncMerge.hash(current.fingerprint))
        if(current.binding!=record.binding)return HistorySyncIntentMatch.DIFFERENT_SELECTION
        val b=current.fingerprint==record.beforeDatabase;val a=current.fingerprint==record.afterDatabase
        return when{b&&a->HistorySyncIntentMatch.BOTH;b->HistorySyncIntentMatch.BEFORE;a->HistorySyncIntentMatch.AFTER;else->HistorySyncIntentMatch.OTHER}
    }
    @Synchronized override fun page(id:String,side:HistorySyncIntentSide,section:HistorySyncIntentSection,offset:Long,limit:Int,
        cancelled:()->Unit):HistorySyncReviewPage {
        check(!closed);require(id in before || id in after);cancelled()
        val task=(if(side==HistorySyncIntentSide.BEFORE)before else after)[id]?:return HistorySyncReviewPage("",0,null,missing=true)
        val key=Triple(id,side,section)
        val file=rendered[key]?:File(scratch,"intent-text-"+UUID.randomUUID()+".txt").also{file->
            try{
                OutputStreamWriter(file.outputStream(),Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)).buffered().use{out->
                    fun write(text:String){var at=0;while(at<text.length){cancelled();var end=minOf(at+8192,text.length)
                        if(end<text.length && text[end-1].isHighSurrogate())end++;out.write(text,at,end-at);at=end}}
                    if(section==HistorySyncIntentSection.PROMPT)write(task.prompt)
                    else json.encodeToJsonElement(ScheduledPrompt.serializer(),task).jsonObject.forEach{(name,value)->
                        write(name+":\n");write((value as? JsonPrimitive)?.takeIf{it.isString}?.content?:value.toString());write("\n\n")}
                };rendered[key]=file
            }catch(error:Throwable){file.delete();throw error}
        }
        return HistorySyncReviewPages.read(file,offset,limit,cancelled)
    }
    @Synchronized override fun close(){if(closed)return;closed=true;rendered.values.forEach{it.delete()};rendered.clear()}
}
