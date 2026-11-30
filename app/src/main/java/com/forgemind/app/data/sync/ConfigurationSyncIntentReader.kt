package com.forgemind.app.data.sync

import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import java.io.File
import java.io.FilterOutputStream
import java.util.UUID

/** Read-only native before/after inspection. Local flags remain historical data, never permissions. */
@OptIn(ExperimentalSerializationApi::class)
internal class ConfigurationSyncIntentReader(val retained:ConfigurationSyncEnvelope,private val scratch:File):HistorySyncIntentContent {
    val record get()=retained.intent
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val rendered=mutableMapOf<Pair<String,HistorySyncIntentSide>,File>()
    private var closed=false
    init{retained.validate();check(scratch.isDirectory || scratch.mkdirs())}
    @Synchronized override fun tasks():List<HistorySyncIntentTask> {
        check(!closed)
        return listOf(
            HistorySyncIntentTask("native","native",HistorySyncIntentItemKind.CONFIGURATION_NATIVE,privateValues=true),
            HistorySyncIntentTask("selected","selected",HistorySyncIntentItemKind.CONFIGURATION_SELECTED,
                privateValues=ConfigurationSyncScope.SECRETS in record.selected.scopes),
            HistorySyncIntentTask("schedules","schedules",HistorySyncIntentItemKind.CONFIGURATION_SCHEDULES,privateValues=true),
            HistorySyncIntentTask("witness","witness",HistorySyncIntentItemKind.CONFIGURATION_WITNESS))
    }
    @Synchronized override fun page(id:String,side:HistorySyncIntentSide,section:HistorySyncIntentSection,offset:Long,limit:Int,
        cancelled:()->Unit):HistorySyncReviewPage {
        check(!closed);require(section==HistorySyncIntentSection.DETAILS && id in tasks().map{it.id});cancelled()
        if(id=="selected" && side==HistorySyncIntentSide.BEFORE)return HistorySyncReviewPage("",0,null,missing=true)
        val native=if(side==HistorySyncIntentSide.BEFORE)record.before else record.after
        val key=id to side
        val file=rendered[key]?:File(scratch,"configuration-intent-text-"+UUID.randomUUID()+".txt").also{file->
            try {
                file.outputStream().use{stream->
                    val checked=object:FilterOutputStream(stream) {
                        private var bytes=0L
                        override fun write(value:Int){cancelled();require(bytes<HistorySyncIntentBundle.MAX_CONFIGURATION_PLAIN);out.write(value);bytes++}
                        override fun write(value:ByteArray,offset:Int,length:Int){cancelled()
                            require(length<=HistorySyncIntentBundle.MAX_CONFIGURATION_PLAIN-bytes);out.write(value,offset,length);bytes+=length}
                    }
                    when(id) {
                        "native"->json.encodeToStream(ConfigurationSyncNativeValues.serializer(),native,checked)
                        "selected"->json.encodeToStream(ConfigurationSyncState.serializer(),record.selected,checked)
                        "schedules"->json.encodeToStream(ListSerializer(ScheduledPrompt.serializer()),
                            if(side==HistorySyncIntentSide.BEFORE)record.beforeSchedules else record.afterSchedules,checked)
                        "witness"->json.encodeToStream(JsonObject.serializer(),buildJsonObject {
                            put("operationId",record.id);put("workspace",record.workspace);put("binding",record.binding)
                            put("phase",record.phase.name);put("beforeDatabase",record.beforeDatabase);put("afterDatabase",record.afterDatabase)
                            put("expectedLocal",record.expectedLocal);put("nativeFingerprint",native.fingerprint())
                            put("sequence",retained.sequence)
                            put("previous",retained.previous?.let{json.encodeToJsonElement(ConfigurationSyncHeadRef.serializer(),it)}?:JsonNull)
                        },checked)
                    }
                }
                cancelled();rendered[key]=file
            }catch(error:Throwable){file.delete();throw error}
        }
        return HistorySyncReviewPages.read(file,offset,limit,cancelled)
    }
    @Synchronized override fun close(){if(closed)return;closed=true;rendered.values.forEach{it.delete()};rendered.clear()}
}
