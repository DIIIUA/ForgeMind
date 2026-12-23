package com.forgemind.app.ui

import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.isSparkDialogue

/** A loading UI flow is not an ordinary chat. Await the captured chat's authoritative
 * header before choosing a runtime; never fall back to its legacy text provider. */
object ChatInteractionRouter {
    suspend fun <T> dispatch(sessionId:String,readSession:suspend (String)->ChatSessionEntity?,
        spark:suspend (ChatSessionEntity)->T,ordinary:suspend (ChatSessionEntity)->T):T {
        val target=readSession(sessionId) ?: error("chat_missing")
        check(target.id==sessionId) {"chat_identity_changed"}
        return if(target.isSparkDialogue()) spark(target) else ordinary(target)
    }
}
