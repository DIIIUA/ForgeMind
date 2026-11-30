package com.forgemind.app.agent

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.LlmStreamEvent
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Partial arguments are source data only. They never enter native tool_calls or the executor. */
class StreamToolDrafts {
    private data class Draft(var id:String="",var name:String="",val args:StringBuilder=StringBuilder())
    private val drafts=linkedMapOf<String,Draft>()
    private val artifacts=linkedMapOf<String,ToolExecutionCard>()
    fun receivedArtifact(key:String,dataOrUrl:String,mimeType:String) {
        artifacts[key]=ToolExecutionCard(key,"Сохранение изображения",ToolExecutionStatus.ERROR,
            "Изображение получено; локальное сохранение не подтверждено",
            buildJsonObject {put("data_or_url",dataOrUrl);put("mime_type",mimeType)}.toString(),
            "Сохранение прервано или не удалось. Исходные данные оставлены здесь; генерация модели автоматически не повторяется.")
    }
    fun savedArtifact(key:String) {artifacts.remove(key)}
    fun accept(event:LlmStreamEvent.ToolCallDraft) {
        val d=drafts.getOrPut(event.key) {Draft()}
        if(event.callId.isNotBlank()) d.id=event.callId
        if(event.name.isNotBlank()) d.name=event.name
        if(event.replaceArguments) d.args.clear()
        d.args.append(event.argumentsDelta)
    }
    fun completed(event:LlmStreamEvent.ToolCallReady) {
        event.draftKey?.let(drafts::remove)
        drafts.entries.removeAll {it.value.id==event.toolCall.id && it.value.id.isNotBlank()}
    }
    fun hasDrafts()=drafts.isNotEmpty()
    fun cardsJson(ready:List<ToolCallInfo> = emptyList(),interrupted:Boolean=true):String {
        val cards=drafts.map {(key,d)->ToolExecutionCard(d.id.ifBlank {"draft:$key"},d.name.ifBlank {"Незавершённый вызов"},
            if(interrupted) ToolExecutionStatus.ERROR else ToolExecutionStatus.RUNNING,
            if(interrupted) "Вызов не выполнялся: поток прерван" else "Получаются аргументы; вызов ещё не выполнялся",d.args.toString(),
            "Сохранён незавершённый черновик аргументов. Он не исполнялся.") }+
            ready.map {call->ToolExecutionCard(call.id,call.name,if(interrupted) ToolExecutionStatus.ERROR else ToolExecutionStatus.RUNNING,
                if(interrupted) "Вызов не выполнялся: ответ прерван" else "Ожидается завершение ответа; вызов ещё не выполнялся",call.argumentsJson,"Вызов получен, но не отправлен исполнителю.")}+artifacts.values
        return Json.encodeToString(cards)
    }
}
