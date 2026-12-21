package com.forgemind.app.quickcontrols

import com.forgemind.app.data.model.*

enum class QuickChatAction(val titleRu: String, val titleEn: String) {
    NEW_SPARK("Новый Спарк", "New Spark"), SPARK_PROFILE("Настройки Спарка", "Spark settings"),
    INSTRUCTIONS("Инструкции чата", "Chat instructions"), MEMORY("Память", "Memory"),
    KNOWLEDGE("База знаний", "Knowledge base"), ASSISTANTS("Профили ассистентов", "Assistant profiles"),
    TEAM("Команда ИИ", "AI team"), CONTEXT("Контекст и сжатие", "Context and compaction"),
    TASK_PLAN("План задачи", "Task plan"), SCHEDULES("Расписание", "Schedules"),
    PERMISSIONS("Разрешения чата", "Chat permissions"), USAGE("Токены и расходы", "Tokens and cost"),
    HISTORY_SYNC("Синхронизировать историю", "Sync history"), HISTORY_SYNC_SETTINGS("Настройки синхронизации", "Sync settings"),
    MERGE_BRANCH("Объединить ветки", "Merge branches"), CONTINUE_CHAT("Продолжить в новом чате", "Continue in a new chat"),
    COPY_CHAT("Копировать чат", "Copy chat"), EXPORT_CHAT("Экспорт чата", "Export chat"),
    SEARCH("Поиск по чату", "Search this chat"), MODELS("Выбрать модель", "Choose model"),
    HANDS_FREE("Без рук", "Hands-free"),
    HANDS_FREE_PAUSE("Без рук: пауза / продолжить", "Hands-free: pause / resume"),
    HANDS_FREE_END("Завершить разговор", "End voice conversation"),
    HANDS_FREE_SETTINGS("Без рук: настройки", "Hands-free: settings"), PAUSE("Пауза задачи", "Pause task"),
    RESUME("Продолжить задачу", "Resume task"), API_JOURNAL("Журнал API", "API journal");
    val id: String get() = "chat:${name.lowercase()}"
    companion object { fun fromId(id: String) = entries.firstOrNull { it.id == id } }
}

data class QuickChatRequest(val requestId: Long, val action: QuickChatAction, val sessionId: String, val windowed: Boolean)

object QuickControlActions {
    fun opensOwnWindow(trigger: EdgeTriggerConfig): Boolean {
        if (trigger.quickAction != null) return false
        val binding = trigger.quickControl ?: return true
        if(SpeechQuickField.parse(binding.id)!=null) return true
        val spec = QuickSettingSchema.find(binding.id) ?: return false
        return spec.kind != QuickSettingKind.BOOLEAN
    }
    fun legacy(id: String): EdgeQuickAction? = EdgeQuickAction.entries.firstOrNull { id == "action:${it.name}" }
    fun mcpServerId(id: String): String? = id.takeIf { it.startsWith("mcp:") }?.removePrefix("mcp:")?.takeIf { it.isNotBlank() }
    fun speechConnectionId(id: String): String? = id.takeIf { it.startsWith("speech:") }?.removePrefix("speech:")?.takeIf { Regex("[A-Za-z0-9_-]{1,80}").matches(it) }
    fun newTrigger(binding: QuickControlBinding, title: String) = EdgeTriggerConfig(
        title = title, iconId = "settings", shape = TriggerShape.ROUNDED_SQUARE,
        widthDp = 38, heightDp = 38, quickControl = binding,
        modules = listOf(EdgeModuleType.APP_SCREEN_PORTAL), portalSection = "QUICK_CONTROL",
        presentation = WindowPresentation.FLOATING_WINDOW, windowWidthPercent = 74, windowHeightPercent = 36,
        windowCornerRadiusDp = 20, frameless = false
    ).normalized()
    fun isKnown(id: String): Boolean = QuickSettingSchema.find(id) != null || QuickChatAction.fromId(id) != null || legacy(id) != null || mcpServerId(id) != null || speechConnectionId(id) != null || SpeechQuickField.parse(id)!=null
}
