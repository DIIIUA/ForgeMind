package com.forgemind.app.voice.realtime

import com.forgemind.app.agent.ToolResultFormatter
import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Visible deliverables are distinct from the mini-chat's private command/approval dialogue. */
internal object VoiceApplicationHistory {
    fun messages(record: VoiceApplicationJob, output: ToolRunOutput): List<ChatMessageEntity> {
        val attachments = Json.encodeToString(output.outgoingAttachments)
        if(!record.publishHistory) return if(output.outgoingAttachments.isEmpty()) emptyList() else listOf(
            ChatMessageEntity("voice-app-files-${record.id}",record.ownerChatId,0,"ASSISTANT",
                providerId=record.actorProvider,modelId=record.actorModel,createdAt=record.updatedAt,
                attachmentsJson=attachments,isError=output.isError))
        val call=ToolCallInfo(record.id,record.tool,"{}")
        val card=ToolExecutionCard(record.id,record.tool,
            status=if(output.isError) ToolExecutionStatus.ERROR else ToolExecutionStatus.SUCCESS,
            resultPreview=output.text.take(800),actionTarget=record.actionTarget)
        return listOf(
            ChatMessageEntity("voice-app-result-${record.id}",record.ownerChatId,0,"ASSISTANT",
                providerId=record.actorProvider,modelId=record.actorModel,createdAt=record.updatedAt,
                toolName="voice_application",toolCallsJson=Json.encodeToString(listOf(call)),
                toolCardsJson=Json.encodeToString(listOf(card)),attachmentsJson=attachments),
            ChatMessageEntity("voice-app-output-${record.id}",record.ownerChatId,0,"TOOL",
                content=ToolResultFormatter.forHistory(record.tool,output),toolName=record.tool,toolCallId=record.id,
                isError=output.isError,createdAt=record.updatedAt+1))
    }
}
