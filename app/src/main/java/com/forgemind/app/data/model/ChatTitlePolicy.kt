package com.forgemind.app.data.model

/**
 * Recognizes untitled default chat titles across all 13 bundled app locales so auto-titling
 * and dynamic language switching stay consistent even after the user changes UI language.
 */
object DefaultChatTitles {
    private val KNOWN_DEFAULTS: Set<String> = setOf(
        "",
        "new chat",
        "новый чат",
        "новий чат",
        "neuer chat",
        "nuevo chat",
        "nouveau chat",
        "novo chat",
        "yeni sohbet",
        "محادثة جديدة",
        "नई चैट",
        "新しいチャット",
        "새 채팅",
        "新对话"
    )

    fun isDefault(title: String?, currentLocalizedDefault: String? = null): Boolean {
        val norm = title.orEmpty().trim().lowercase()
        if (norm in KNOWN_DEFAULTS) return true
        val localNorm = currentLocalizedDefault?.trim()?.lowercase()
        return !localNorm.isNullOrEmpty() && norm == localNorm
    }
}
