package com.forgemind.app.voice.realtime

import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.ConversationBranching

object SparkRetryPolicy {
    fun prefix(active: List<ChatMessageEntity>, parent: String): List<ChatMessageEntity> {
        if (parent == ConversationBranching.ROOT_KEY) return emptyList()
        val index = active.indexOfFirst { it.id == parent }
        check(index >= 0) { "voice_retry_anchor_missing" }
        return active.take(index + 1)
    }

    const val NOTICE = "[FORGEMIND_OWNER_RETRY: internal application control, not new human speech.] " +
        "The owner requested a replacement response at the end of the supplied chat history. " +
        "Answer the existing user turn there; do not create another user message or another model. " +
        "Preserve verified tool outcomes. Do not repeat completed or uncertain mutations merely because this is a retry; " +
        "inspect the original tool results and current state first."
}
