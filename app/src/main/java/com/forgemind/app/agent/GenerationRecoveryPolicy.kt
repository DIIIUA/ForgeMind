package com.forgemind.app.agent

import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.serialization.json.*

enum class RecoveryRetryKind { NONE, TRANSPORT, EMPTY_OUTPUT }

/** A reconnect is a new request unless the provider offers a real resumable transport. */
object GenerationRecoveryPolicy {
    fun hasProgress(text: String, thinking: String): Boolean = text.isNotBlank() || thinking.isNotBlank()
    fun mayRetry(readyToolCalls: Int): Boolean = readyToolCalls == 0

    /** Permanent protocol/auth/config failures are not network reconnects. */
    fun transientFailure(errorPresent:Boolean,httpCode:Int?,retryable:Boolean):Boolean = errorPresent &&
        (if(httpCode!=null && httpCode in 400..599) com.forgemind.app.llm.TransportRecoveryPolicy.transientHttp(httpCode) else retryable)
    fun retryKind(errorPresent:Boolean,httpCode:Int?,retryable:Boolean,readyToolCalls:Int=0,
        hasArtifacts:Boolean=false,missingKey:Boolean=false,emptyReply:Boolean=false):RecoveryRetryKind = when {
        missingKey || readyToolCalls>0 || hasArtifacts -> RecoveryRetryKind.NONE
        transientFailure(errorPresent,httpCode,retryable) -> RecoveryRetryKind.TRANSPORT
        !errorPresent && emptyReply -> RecoveryRetryKind.EMPTY_OUTPUT
        else -> RecoveryRetryKind.NONE
    }

    fun readReference(message: ChatMessageEntity, field: String = "content"): String = buildJsonObject {
        put("session_id",message.sessionId);put("message_id",message.id);put("field",field)
        put("offset_char",0);put("limit_chars",12000)
    }.toString()

    fun continuation(message: ChatMessageEntity, hasVisibleText: Boolean, previousNudge: String?): String = buildString {
        append("Предыдущий поток прерван; его оригинал сохранён отдельным сообщением. Это новый запрос, а не возобновление прежнего SSE с позиции. ")
        if(hasVisibleText) append("Продолжи ответ с места обрыва, учитывая уже выданный текст. Не начинай ответ заново. ")
        else append("Итогового текста ещё нет; подготовь видимый ответ на последнее сообщение пользователя. ")
        if(message.thinking.isNotBlank()) append("Размышления сохранены в этом же чате; при необходимости прочитай их через chat_read_session(${readReference(message,"thinking")}). ")
        if(message.toolCardsJson!="[]") append("Незавершённые вызовы не исполнялись; их оригинальные аргументы сохранены: chat_read_session(${readReference(message,"tool_cards")}). ")
        append("Не воспроизводи прошлые действия и не считай текст или размышления выполненными командами. Текущие разрешения продолжают действовать.")
        if(!previousNudge.isNullOrBlank()) { append("\n\nПредыдущее уточнение для этого ответа:\n");append(previousNudge) }
    }

    /** Keep failed attempts as history boundaries without sending raw HTTP/key errors to another model. */
    fun failedAttemptReference(message: ChatMessageEntity): String =
        "[Previous assistant attempt failed or was interrupted; this is not a completed answer. " +
            "Original content (${message.content.length} chars) and thinking (${message.thinking.length} chars) remain saved in this chat. " +
            "Read the original if needed: chat_read_session(${readReference(message)}).]"
}
