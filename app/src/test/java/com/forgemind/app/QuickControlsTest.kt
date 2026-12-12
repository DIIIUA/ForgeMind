package com.forgemind.app

import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.edge.EdgeWindowMotion
import com.forgemind.app.localai.LocalAiSettings
import com.forgemind.app.quickcontrols.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class QuickControlsTest {
    private val json = QuickSettingSchema.json
    private inline fun <reified T> obj(value: T) = json.encodeToJsonElement(value).jsonObject
    private fun defaults(family: QuickSettingFamily): JsonObject = when (family) {
        QuickSettingFamily.AGENT -> obj(AgentSettings())
        QuickSettingFamily.VOICE -> obj(VoiceSettings())
        QuickSettingFamily.SEARCH -> obj(SearchSettings())
        QuickSettingFamily.THEME -> obj(UiThemeSettings())
        QuickSettingFamily.EDGE -> obj(EdgeWorkspaceConfig())
        QuickSettingFamily.MCP_HOST -> obj(McpHostSettings())
        QuickSettingFamily.ARCHIVE -> obj(ChatArchiveSettings())
        QuickSettingFamily.LOCAL_AI -> obj(LocalAiSettings())
        QuickSettingFamily.PROVIDER -> obj(ProviderConfig("openrouter"))
    }

    @Test fun `every catalog address is unique labeled and roundtrips through its real serializer`() {
        val fields = QuickSettingSchema.fields
        assertTrue(fields.size > 100)
        assertEquals(fields.size, fields.map { it.id }.distinct().size)
        for (spec in fields) {
            assertTrue("Missing human label: ${spec.id}", spec.path.substringAfterLast('.') in QuickControlLabels.russian)
            val document = defaults(spec.family)
            val value = QuickSettingSchema.read(document, spec)
            assertEquals(spec.id, document, QuickSettingSchema.patch(document, spec.id, value))
        }
    }

    @Test fun `credentials transports addresses and internal migration flags are not buttons`() {
        val blocked = listOf("setting:voice:sttApiKey", "setting:voice:sttBaseUrl", "setting:mcp_host:port",
            "setting:mcp_host:authToken", "setting:mcp_host:requireAuth", "setting:provider:proxy.mode",
            "setting:provider:authMode", "setting:provider:apiKeysRaw", "setting:provider:customHeadersJson",
            "setting:agent:autoApproveSafe", "setting:agent:permissionPolicyVersion", "setting:edge:triggers", "setting:theme:themeVersion")
        blocked.forEach { assertNull(it, QuickSettingSchema.find(it)) }
        assertNotNull(QuickSettingSchema.find("setting:mcp_host:enabled"))
        assertTrue(QuickSettingSchema.fields.none { it.kind == QuickSettingKind.SECRET })
    }

    @Test fun `patching one voice parameter retains connection credentials and all other fields`() {
        val before = obj(VoiceSettings(sttApiKey = "unit-test-sentinel", ttsSpeed = 1f))
        val after = QuickSettingSchema.patch(before, "setting:voice:ttsSpeed", JsonPrimitive(1.25))
        assertEquals(JsonPrimitive("unit-test-sentinel"), after["sttApiKey"])
        assertEquals(before.filterKeys { it != "ttsSpeed" }, after.filterKeys { it != "ttsSpeed" })
    }

    @Test fun `invalid types enums and nonfinite output are rejected before saving`() {
        assertThrows(IllegalArgumentException::class.java) {
            QuickSettingSchema.patch(defaults(QuickSettingFamily.AGENT), "setting:agent:enableTools", JsonPrimitive("true"))
        }
        assertThrows(Exception::class.java) {
            QuickSettingSchema.patch(defaults(QuickSettingFamily.VOICE), "setting:voice:ttsProvider", JsonPrimitive("UNAVAILABLE_PROVIDER"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuickSettingSchema.fromInput(QuickSettingSchema.find("setting:voice:ttsSpeed")!!, "NaN")
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuickSettingSchema.patch(defaults(QuickSettingFamily.AGENT), "setting:agent:maxParallelChats", JsonPrimitive(0))
        }
    }

    @Test fun `unknown and nonpinnable field addresses cannot mutate a document`() {
        for (id in listOf("setting:agent:notAField", "setting:mcp_host:authToken", "../settings")) {
            assertThrows(IllegalArgumentException::class.java) { QuickSettingSchema.patch(defaults(QuickSettingFamily.AGENT), id, JsonPrimitive(true)) }
        }
    }

    @Test fun `string lists are edited as lines without losing unrelated settings`() {
        val spec = QuickSettingSchema.find("setting:agent:allowedTools")!!
        val input = QuickSettingSchema.fromInput(spec, "files_read\n\nfiles_read\nchat_read_session")
        val after = QuickSettingSchema.patch(defaults(QuickSettingFamily.AGENT), spec.id, input)
        assertEquals(listOf("files_read", "chat_read_session"), after["allowedTools"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("files_read\nchat_read_session", QuickSettingSchema.inputText(spec, input))
    }

    private class MemoryBackend(var value: JsonObject?) : QuickSettingBackend {
        var writes = 0
        val targets = mutableListOf<String?>()
        override fun read(family: QuickSettingFamily, targetId: String?): JsonObject? { targets += targetId; return value }
        override suspend fun write(spec: QuickSettingSpec, targetId: String?, document: JsonObject) {
            delay(1); value = document; writes++
        }
    }

    @Test fun `rapid toggles from several windows use the latest value and do not lose updates`() = runTest {
        val backend = MemoryBackend(obj(AgentSettings(memoryEnabled = false)))
        val store = QuickSettingStore(backend)
        val binding = QuickControlBinding("setting:agent:knowledgeEnabled")
        coroutineScope { repeat(50) { launch { store.toggle(binding) } } }
        assertEquals(50, backend.writes)
        assertEquals(JsonPrimitive(true), store.read(binding))
        assertEquals(JsonPrimitive(false), backend.value!!["memoryEnabled"])
    }

    @Test fun `fixed target is passed unchanged and a deleted target never falls back`() = runTest {
        val backend = MemoryBackend(null)
        val store = QuickSettingStore(backend)
        val binding = QuickControlBinding("setting:provider:enableThinking", "deleted-provider")
        try { store.toggle(binding); fail("Deleted target must fail") } catch (_: IllegalArgumentException) { }
        assertEquals(listOf("deleted-provider"), backend.targets)
        assertEquals(0, backend.writes)
    }

    @Test fun `stored edge bindings include addresses only and survive old and new config roundtrips`() {
        val binding = QuickControlBinding("setting:voice:ttsSpeed")
        val trigger = QuickControlActions.newTrigger(binding, "Скорость озвучки")
        val config = EdgeWorkspaceConfig(triggers = listOf(trigger.copy(customControls = listOf(binding, binding)))).normalized()
        val encoded = json.encodeToString(config)
        val loaded = json.decodeFromString<EdgeWorkspaceConfig>(encoded)
        assertEquals(binding, loaded.triggers.first { it.id == trigger.id }.quickControl)
        assertEquals(listOf(binding), loaded.triggers.first { it.id == trigger.id }.customControls)
        assertFalse(encoded.contains("unit-test-sentinel"))
        assertNull(json.decodeFromString<EdgeTriggerConfig>("{}").quickControl)
        assertTrue(json.decodeFromString<EdgeTriggerConfig>("{}").customControls.isEmpty())
    }

    @Test fun `legacy reconnect button keeps the exact all stack action instead of inventing a new runner`() {
        assertEquals(EdgeQuickAction.RECONNECT_ALL_STACK, QuickControlActions.legacy("action:RECONNECT_ALL_STACK"))
        assertTrue(QuickControlActions.isKnown("action:RECONNECT_ALL_STACK"))
        assertEquals(EdgeQuickAction.RECONNECT_CODING_STACK, QuickControlActions.legacy("action:RECONNECT_CODING_STACK"))
        assertNull(QuickControlActions.legacy("action:not-a-command"))
    }

    @Test fun `MCP controls address an individual stable ID including custom servers`() {
        assertEquals("custom-server-17", QuickControlActions.mcpServerId("mcp:custom-server-17"))
        assertNull(QuickControlActions.mcpServerId("mcp:"))
        assertEquals("mcp:custom-server-17", QuickControlBinding(" mcp:custom-server-17 ").normalized().id)
    }

    private class McpBackend : McpQuickSwitchBackend {
        val rows = linkedMapOf("custom" to McpServerEntity("custom", "Мой MCP", endpoint = "https://example.invalid/mcp"))
        val resets = mutableListOf<String>()
        override suspend fun read(id: String) = rows[id]
        override suspend fun save(server: McpServerEntity) { delay(1); rows[server.id] = server }
        override fun resetSession(id: String) { resets += id }
    }

    @Test fun `MCP switch changes only enabled resets disabled sessions and never edits connection details`() = runTest {
        val backend = McpBackend(); val switch = McpQuickSwitch(backend); val original = backend.rows.getValue("custom")
        switch.set("custom")
        assertEquals(original.copy(enabled = false), backend.rows["custom"])
        assertEquals(listOf("custom"), backend.resets)
        switch.set("custom")
        assertEquals(original, backend.rows["custom"])
        assertEquals(1, backend.resets.size)
    }

    @Test fun `concurrent MCP toggles are lossless and missing servers do not affect another server`() = runTest {
        val backend = McpBackend(); val switch = McpQuickSwitch(backend)
        coroutineScope { repeat(20) { launch { switch.set("custom") } } }
        assertTrue(backend.rows.getValue("custom").enabled)
        assertEquals(10, backend.resets.size)
        try { switch.set("deleted"); fail("Missing MCP must fail") } catch (_: IllegalArgumentException) { }
        assertTrue(backend.rows.getValue("custom").enabled)
    }

    @Test fun `window exits retain the same keys while front ordering changes and disappear after retention`() {
        assertEquals(listOf("closed", "back", "front"), EdgeWindowMotion.renderedIds(listOf("front", "closed", "back"), listOf("back", "front")))
        assertEquals(listOf("a"), EdgeWindowMotion.renderedIds(listOf("a"), emptyList()))
        assertTrue(EdgeWindowMotion.renderedIds(emptyList(), emptyList()).isEmpty())
        assertEquals(listOf("a"), EdgeWindowMotion.renderedIds(listOf("a"), listOf("a")))
    }
    @Test fun `instant settings MCP and actions never become extra windows in layout edit mode`() {
        for (id in listOf("setting:agent:knowledgeEnabled", "mcp:custom", "chat:instructions", "action:RECONNECT_ALL_STACK")) {
            assertFalse(id, QuickControlActions.opensOwnWindow(QuickControlActions.newTrigger(QuickControlBinding(id), id)))
        }
        assertTrue(QuickControlActions.opensOwnWindow(QuickControlActions.newTrigger(QuickControlBinding("setting:voice:ttsSpeed"), "Speed")))
        assertTrue(QuickControlActions.opensOwnWindow(EdgeTriggerConfig()))
    }

    @Test fun `master dock cannot be replaced by an imported direct control binding`() {
        val corrupt = EdgeWorkspaceConfig.defaultMasterDockTrigger().copy(quickControl = QuickControlBinding("mcp:custom"))
        val loaded = EdgeWorkspaceConfig(triggers = listOf(corrupt)).normalized().triggers.first()
        assertTrue(loaded.isMasterDock())
        assertNull(loaded.quickControl)
        assertEquals(EdgeQuickAction.TOGGLE_DOCK_BUTTONS, loaded.quickAction)
    }

    @Test fun `permission buttons clear conflicting tool exceptions like the existing permission page`() {
        val before = AgentSettings(autoApproveAll = true, autoApproveBrowser = true,
            blockedTools = listOf("screen_act_tag"), memoryBudgetTokens = 777)
        assertFalse(QuickPermissionControl.effective(before, "autoApproveBrowser", true))
        val enabled = QuickPermissionControl.apply(before, "autoApproveBrowser", true)!!
        assertTrue(enabled.blockedTools.isEmpty())
        assertTrue(QuickPermissionControl.effective(enabled, "autoApproveBrowser", true))
        val disabled = QuickPermissionControl.apply(enabled, "autoApproveBrowser", false)!!
        assertFalse(disabled.autoApproveAll)
        assertFalse(disabled.autoApproveBrowser)
        assertFalse(disabled.autoApproveBrowserJs)
        assertEquals(777, disabled.memoryBudgetTokens)
    }

    @Test fun `fixed chat and provider targets remain separate after panel save and reload`() {
        val a = QuickControlBinding("chat:instructions", "chat-a")
        val b = QuickControlBinding("chat:instructions", "chat-b")
        val trigger = EdgeTriggerConfig(customControls = listOf(a, b, a)).normalized()
        val loaded = json.decodeFromString<EdgeTriggerConfig>(json.encodeToString(trigger))
        assertEquals(listOf(a, b), loaded.customControls)
    }

    @Test fun `pending chat commands run only in the intended chat and top window surface`() {
        val request = QuickChatRequest(1, QuickChatAction.INSTRUCTIONS, "a", true)
        assertTrue(QuickChatDispatch.matches(request, "a", true, true))
        assertFalse(QuickChatDispatch.matches(request, "b", true, true))
        assertFalse(QuickChatDispatch.matches(request, "a", false, true))
        assertFalse(QuickChatDispatch.matches(request, "a", true, false))
        assertTrue(QuickChatDispatch.stillRelevant("a", "a", "a"))
        assertFalse(QuickChatDispatch.stillRelevant("a", "b", "a"))
        assertTrue(QuickChatDispatch.stillRelevant("b", "a", "a"))
        assertFalse(QuickChatDispatch.stillRelevant("b", "c", "a"))
    }

    @Test fun `new button panels keep the existing reconnect all shortcut`() {
        assertTrue(EdgeQuickAction.RECONNECT_ALL_STACK in EdgeTriggerConfig().customButtons)
        assertTrue(EdgeQuickAction.RECONNECT_ALL_STACK in EdgeTriggerConfig.functionButtonPanelTemplate(0).customButtons)
    }

}
