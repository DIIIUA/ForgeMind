package com.forgemind.app.quickcontrols

import com.forgemind.app.AppContainer
import com.forgemind.app.agent.ToolPermissionPolicy
import com.forgemind.app.agent.ToolPermissionGroup
import com.forgemind.app.data.model.*
import com.forgemind.app.localai.LocalAiSettings
import kotlinx.serialization.json.*

private inline fun <reified T> settingDocument(value: T) = QuickSettingSchema.json.encodeToJsonElement(value).jsonObject
private inline fun <reified T> decode(value: JsonObject): T = QuickSettingSchema.json.decodeFromJsonElement(value)

class ApplicationQuickSettings(private val app: AppContainer) : QuickSettingBackend {
    private val repo get() = app.settingsRepo
    val store = QuickSettingStore(this)
    private val mcpSwitch = McpQuickSwitch(object : McpQuickSwitchBackend {
        override suspend fun read(id: String) = app.db.mcpServerDao().getById(id)
        override suspend fun save(server: com.forgemind.app.data.db.McpServerEntity) { app.mcpManager.saveServer(server) }
        override fun resetSession(id: String) { app.mcpManager.resetServerSession(id) }
    })
    suspend fun setMcpServer(id: String, enabled: Boolean? = null) = mcpSwitch.set(id, enabled)
    private fun providerId(target: String?) = target ?: repo.activeProviderId.value
    override fun display(spec: QuickSettingSpec, document: JsonObject): JsonElement {
        if (spec.family == QuickSettingFamily.AGENT && QuickPermissionControl.group(spec.path) != null) {
            val settings = decode<AgentSettings>(document)
            val raw = QuickSettingSchema.read(document, spec).jsonPrimitive.boolean
            return JsonPrimitive(QuickPermissionControl.effective(settings, spec.path, raw))
        }
        return QuickSettingSchema.read(document, spec)
    }
    override fun read(family: QuickSettingFamily, targetId: String?): JsonObject? = when (family) {
        QuickSettingFamily.AGENT -> settingDocument(repo.agentSettings.value)
        QuickSettingFamily.VOICE -> settingDocument(repo.voiceSettings.value)
        QuickSettingFamily.SEARCH -> settingDocument(repo.searchSettings.value)
        QuickSettingFamily.THEME -> settingDocument(repo.uiThemeSettings.value)
        QuickSettingFamily.EDGE -> settingDocument(repo.edgeWorkspaceConfig.value)
        QuickSettingFamily.MCP_HOST -> settingDocument(repo.mcpHostSettings.value)
        QuickSettingFamily.ARCHIVE -> settingDocument(repo.chatArchiveSettings.value)
        QuickSettingFamily.LOCAL_AI -> settingDocument(repo.localAiSettings.value)
        QuickSettingFamily.PROVIDER -> repo.providerConfigs.value[providerId(targetId)]?.let { settingDocument(it) }
    }
    override suspend fun write(spec: QuickSettingSpec, targetId: String?, document: JsonObject) {
        when (spec.family) {
            QuickSettingFamily.AGENT -> {
                fun change(current: AgentSettings): AgentSettings {
                    val value = QuickSettingSchema.read(document, spec)
                    if (spec.kind == QuickSettingKind.BOOLEAN) QuickPermissionControl.apply(current, spec.path, value.jsonPrimitive.boolean)?.let { return it }
                    return decode(QuickSettingSchema.patch(settingDocument(current), spec.id, value))
                }
                val next = change(repo.agentSettings.value)
                val changed = ToolPermissionPolicy.changedCommands(repo.agentSettings.value, next,
                    app.conversationFeatures.grants.value.map { it.toolName }.toSet())
                if (spec.path == "autoApproveAll") app.conversationFeatures.clearToolGrants()
                else if (changed.isNotEmpty()) app.conversationFeatures.clearToolGrants(changed)
                // The grant store can suspend. Reapply only this field to the freshest settings.
                repo.saveAgentSettings(change(repo.agentSettings.value))
            }
            QuickSettingFamily.VOICE -> repo.saveVoiceSettings(decode(document))
            QuickSettingFamily.SEARCH -> repo.saveSearchSettings(decode(document))
            QuickSettingFamily.THEME -> {
                var next = decode<UiThemeSettings>(document)
                if (spec.path == "presetId") next = applyQuickThemePreset(next.presetId, next)
                else if (!spec.path.startsWith("terminal")) next = next.copy(presetId = "custom")
                repo.saveUiThemeSettings(next)
            }
            QuickSettingFamily.EDGE -> repo.updateEdgeWorkspaceConfig { latest ->
                decode(QuickSettingSchema.patch(settingDocument(latest), spec.id, QuickSettingSchema.read(document, spec)))
            }
            QuickSettingFamily.MCP_HOST -> repo.saveMcpHostSettings(decode(document))
            QuickSettingFamily.ARCHIVE -> repo.saveChatArchiveSettings(decode(document))
            QuickSettingFamily.LOCAL_AI -> repo.saveLocalAiSettings(decode(document))
            QuickSettingFamily.PROVIDER -> {
                val id = providerId(targetId)
                require(id in repo.providerConfigs.value) { "Provider is no longer available" }
                var next = decode<ProviderConfig>(document)
                require(next.providerId == id)
                if (spec.path == "contextWindow") next = next.copy(autoContextWindow = false,
                    modelContextOverrides = next.modelContextOverrides + (next.modelId to next.contextWindow))
                if (spec.path == "customHeadersJson") require(QuickSettingSchema.json.parseToJsonElement(next.customHeadersJson) is JsonObject)
                if (spec.path == "extraBodyJson") require(QuickSettingSchema.json.parseToJsonElement(next.extraBodyJson) is JsonObject)
                repo.saveProviderConfig(next)
            }
        }
    }
}
