package com.forgemind.app.quickcontrols

import com.forgemind.app.data.model.*
import com.forgemind.app.localai.LocalAiSettings
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*

enum class QuickSettingFamily(val titleRu: String, val titleEn: String) {
    AGENT("ИИ, память и разрешения", "AI, memory and permissions"),
    VOICE("Голос и озвучка", "Voice and speech"), SEARCH("Поиск в интернете", "Web search"),
    THEME("Оформление", "Appearance"), EDGE("Окна и быстрые кнопки", "Windows and quick buttons"),
    MCP_HOST("Сервер инструментов", "Tool server"), ARCHIVE("Хранение чатов", "Chat storage"),
    LOCAL_AI("Локальные модели", "Local models"), PROVIDER("Модель и подключение", "Model and connection")
}

enum class QuickSettingKind { BOOLEAN, INTEGER, DECIMAL, TEXT, SECRET, CHOICE, STRING_LIST, JSON }

/** Only a stable address is persisted in an edge button, never a copy of its setting or secret. */
data class QuickSettingSpec(
    val family: QuickSettingFamily, val path: String, val kind: QuickSettingKind,
    val nullable: Boolean = false, val choices: List<String> = emptyList()
) {
    val id: String get() = "setting:${family.name.lowercase()}:$path"
}

/** The same serializers as the real settings; no reflection, arbitrary field writes or eval. */
@OptIn(ExperimentalSerializationApi::class)
object QuickSettingSchema {
    val json = Json { encodeDefaults = true; explicitNulls = true }
    private val hidden = setOf("providerId", "isUserCreated", "themeVersion", "permissionPolicyVersion", "autoApproveSafe",
        "approvalAutoOpenMigrated", "triggers", "folderOverrides")
    private val secrets = setOf("apiKeysRaw", "sttApiKey", "xttsCfClientId", "xttsCfClientSecret",
        "xttsBearerToken", "xttsExternalBearerToken", "openAiTtsKey", "tavilyApiKey", "braveApiKey",
        "googleCseKey", "authToken", "password", "username", "customHeadersJson")
    // User-facing behavior belongs in quick buttons; credentials and connection plumbing do not.
    private val useful = mapOf(
        QuickSettingFamily.VOICE to setOf("sttProvider", "sttModel", "sttLanguage", "sttAutoFallback",
            "autoSendAfterVoice", "voiceInterruptMode", "ttsProvider", "edgeTtsVoice", "edgeTtsPitchHz",
            "xttsVoice", "xttsLanguage", "xttsPitch", "xttsKeepTempo", "ttsSpeed", "xttsExternalVoice",
            "openAiTtsModel", "openAiTtsVoice", "autoSpeakReplies", "streamSpeakReplies", "skipCodeInTts",
            "handsFreeBackend", "realtimeProvider", "realtimeOpenAi", "realtimeGemini", "realtimeGrok", "realtimeCustom"),
        QuickSettingFamily.SEARCH to setOf("primaryEngine", "enableJsScrape"),
        QuickSettingFamily.MCP_HOST to setOf("enabled", "visualTouchFeedback"),
        QuickSettingFamily.PROVIDER to setOf("modelId", "systemPrompt", "temperature", "maxTokens", "contextWindow",
            "enableThinking", "thinkingBudget", "savedModels", "autoContextWindow", "modelContextOverrides",
            "historyMessageLimit", "toolCallingMode", "modelPrices")
    )

    fun serializer(family: QuickSettingFamily): KSerializer<out Any> = when (family) {
        QuickSettingFamily.AGENT -> AgentSettings.serializer()
        QuickSettingFamily.VOICE -> VoiceSettings.serializer()
        QuickSettingFamily.SEARCH -> SearchSettings.serializer()
        QuickSettingFamily.THEME -> UiThemeSettings.serializer()
        QuickSettingFamily.EDGE -> EdgeWorkspaceConfig.serializer()
        QuickSettingFamily.MCP_HOST -> McpHostSettings.serializer()
        QuickSettingFamily.ARCHIVE -> ChatArchiveSettings.serializer()
        QuickSettingFamily.LOCAL_AI -> LocalAiSettings.serializer()
        QuickSettingFamily.PROVIDER -> ProviderConfig.serializer()
    }

    val fields: List<QuickSettingSpec> by lazy {
        buildList {
            fun visit(family: QuickSettingFamily, descriptor: SerialDescriptor, prefix: String = "") {
                for (i in 0 until descriptor.elementsCount) {
                    val name = descriptor.getElementName(i)
                    if (prefix.isEmpty() && name in hidden) continue
                    if (prefix.isEmpty() && useful[family]?.let { name !in it } == true) continue
                    if (name in secrets) continue
                    if (family == QuickSettingFamily.VOICE && prefix.startsWith("realtime") && name !in setOf("model", "voice")) continue
                    val child = descriptor.getElementDescriptor(i)
                    val path = if (prefix.isEmpty()) name else "$prefix.$name"
                    if (child.kind == StructureKind.CLASS && !child.isNullable) {
                        visit(family, child, path)
                        continue
                    }
                    val kind = when {
                        name in secrets -> QuickSettingKind.SECRET
                        child.kind == PrimitiveKind.BOOLEAN -> QuickSettingKind.BOOLEAN
                        child.kind in setOf(PrimitiveKind.INT, PrimitiveKind.LONG) -> QuickSettingKind.INTEGER
                        child.kind in setOf(PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE) -> QuickSettingKind.DECIMAL
                        child.kind == PrimitiveKind.STRING -> QuickSettingKind.TEXT
                        child.kind == SerialKind.ENUM -> QuickSettingKind.CHOICE
                        child.kind == StructureKind.LIST && child.getElementDescriptor(0).kind == PrimitiveKind.STRING -> QuickSettingKind.STRING_LIST
                        else -> QuickSettingKind.JSON
                    }
                    add(QuickSettingSpec(family, path, kind, child.isNullable,
                        if (kind == QuickSettingKind.CHOICE) (0 until child.elementsCount).map(child::getElementName) else emptyList()))
                }
            }
            QuickSettingFamily.entries.forEach { visit(it, serializer(it).descriptor) }
        }
    }
    private val byId by lazy { fields.associateBy { it.id } }
    fun find(id: String?): QuickSettingSpec? = byId[id]
    fun read(document: JsonObject, spec: QuickSettingSpec): JsonElement =
        spec.path.split('.').fold(document as JsonElement) { value, key -> (value as? JsonObject)?.get(key) ?: JsonNull }

    fun fromInput(spec: QuickSettingSpec, input: String): JsonElement {
        if (spec.nullable && input.isBlank()) return JsonNull
        return when (spec.kind) {
            QuickSettingKind.BOOLEAN -> JsonPrimitive(input.toBooleanStrict())
            QuickSettingKind.INTEGER -> JsonPrimitive(input.trim().toLong())
            QuickSettingKind.DECIMAL -> JsonPrimitive(input.trim().toDouble().also { require(it.isFinite()) })
            QuickSettingKind.TEXT, QuickSettingKind.SECRET, QuickSettingKind.CHOICE -> JsonPrimitive(input)
            QuickSettingKind.STRING_LIST -> JsonArray(input.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().map(::JsonPrimitive).toList())
            QuickSettingKind.JSON -> json.parseToJsonElement(input)
        }
    }

    fun inputText(spec: QuickSettingSpec, value: JsonElement): String = when {
        value == JsonNull -> ""
        spec.kind == QuickSettingKind.STRING_LIST -> (value as JsonArray).joinToString("\n") { it.jsonPrimitive.content }
        value is JsonPrimitive -> value.content
        else -> value.toString()
    }

    /** Patch one field in a fresh document; unrelated values (including secrets) are retained. */
    fun patch(document: JsonObject, id: String, value: JsonElement): JsonObject {
        val spec = requireNotNull(find(id)) { "Unknown quick setting" }
        validateValue(spec, value)
        val parts = spec.path.split('.')
        fun edit(obj: JsonObject, depth: Int): JsonObject = JsonObject(obj.toMutableMap().apply {
            val name = parts[depth]
            require(name in obj) { "Setting is no longer available" }
            this[name] = if (depth == parts.lastIndex) value else edit(obj.getValue(name).jsonObject, depth + 1)
        })
        val result = edit(document, 0)
        json.decodeFromJsonElement(serializer(spec.family), result) // Type, enum and nested shape validation.
        return result
    }

    private fun validateValue(spec: QuickSettingSpec, value: JsonElement) {
        if (value == JsonNull) { require(spec.nullable); return }
        when (spec.kind) {
            QuickSettingKind.BOOLEAN -> require(value is JsonPrimitive && !value.isString && value.booleanOrNull != null)
            QuickSettingKind.INTEGER -> require(value is JsonPrimitive && !value.isString && value.longOrNull != null)
            QuickSettingKind.DECIMAL -> require(value is JsonPrimitive && !value.isString && value.doubleOrNull?.isFinite() == true)
            QuickSettingKind.CHOICE -> require(value is JsonPrimitive && value.isString && value.content in spec.choices)
            QuickSettingKind.TEXT, QuickSettingKind.SECRET -> require(value is JsonPrimitive && value.isString)
            QuickSettingKind.STRING_LIST -> require(value is JsonArray && value.all { it is JsonPrimitive && it.isString })
            QuickSettingKind.JSON -> Unit
        }
        // Match the controls' meaningful ranges. Invalid edits stay in the editor, never silently clamp.
        val number = (value as? JsonPrimitive)?.doubleOrNull ?: return
        val range = when (spec.family to spec.path) {
            QuickSettingFamily.AGENT to "maxParallelChats" -> 1.0..8.0
            QuickSettingFamily.AGENT to "compactThresholdPercent" -> 1.0..100.0
            QuickSettingFamily.AGENT to "compactKeepMessages" -> -1.0..10000.0
            QuickSettingFamily.AGENT to "compactionChunkTokens" -> 0.0..100000000.0
            QuickSettingFamily.AGENT to "maxTurns" -> 1.0..1000000.0
            QuickSettingFamily.VOICE to "ttsSpeed" -> 0.25..4.0
            QuickSettingFamily.VOICE to "edgeTtsPitchHz" -> -100.0..100.0
            QuickSettingFamily.EDGE to "tickerSpeedDpPerSec" -> 20.0..110.0
            QuickSettingFamily.EDGE to "tickerFontSizeSp" -> 9.0..24.0
            QuickSettingFamily.EDGE to "tickerAlpha" -> 0.15..0.88
            QuickSettingFamily.EDGE to "tickerYFraction" -> 0.0..1.0
            QuickSettingFamily.MCP_HOST to "port" -> 1024.0..65535.0
            QuickSettingFamily.PROVIDER to "temperature" -> 0.0..2.0
            QuickSettingFamily.PROVIDER to "contextWindow" -> 1024.0..100000000.0
            QuickSettingFamily.PROVIDER to "readTimeoutSec" -> 1.0..86400.0
            else -> if (spec.path.endsWith("Alpha")) 0.0..1.0 else null
        }
        require(range == null || number in range) { "Value outside allowed range: $range" }
    }
}
