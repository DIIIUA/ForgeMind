package com.forgemind.app

import com.forgemind.app.agent.ToolPermissionGroup
import com.forgemind.app.agent.ToolPermissionPolicy
import com.forgemind.app.agent.ToolArgumentValidator
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.prefs.SettingsRepository
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ToolPermissionPolicyTests {
    @Test fun allowAllRemovesOldAskOverridesAndEnablesEveryGroup() {
        val old = AgentSettings(autoApproveSafe = false, blockedTools = listOf("screen_act_tag", "codemode_execute"),
            allowedTools = listOf("file_read"))
        val next = ToolPermissionPolicy.preset(old, "ALL")
        assertTrue(next.autoApproveAll)
        assertTrue(next.blockedTools.isEmpty() && next.allowedTools.isEmpty())
        ToolPermissionGroup.entries.forEach { assertTrue(it.name, ToolPermissionPolicy.enabled(next, it)) }
    }

    @Test fun browserGroupIncludesScreenAndJavaScriptAndClearsTheirExceptions() {
        val old = AgentSettings(blockedTools = listOf("screen_act_tag", "browser_agent_eval_js", "run_command"))
        val next = ToolPermissionPolicy.setGroup(old, ToolPermissionGroup.BROWSER, true)
        assertEquals(listOf("run_command"), next.blockedTools)
        for (name in listOf("screen_act_tag", "screen_act_batch", "browser_agent_eval_js", "web_search"))
            assertTrue(name, ToolPermissionPolicy.allowsByGroup(next, name))
    }

    @Test fun groupDenialDisablesAutopilotButPreservesUnrelatedGroups() {
        val all = ToolPermissionPolicy.preset(AgentSettings(), "ALL")
        val changed = ToolPermissionPolicy.setGroup(all, ToolPermissionGroup.TERMINAL, false)
        assertFalse(changed.autoApproveAll)
        assertFalse(ToolPermissionPolicy.allowsByGroup(changed, "terminal_send"))
        assertFalse(ToolPermissionPolicy.allowsByGroup(changed, "run_command"))
        assertTrue(ToolPermissionPolicy.allowsByGroup(changed, "screen_act_tag"))
    }

    @Test fun askPresetClearsRememberedPerCommandOverrides() {
        val ask = ToolPermissionPolicy.preset(AgentSettings(allowedTools = listOf("run_command")), "ASK")
        assertTrue(ask.allowedTools.isEmpty())
        ToolPermissionGroup.entries.forEach { assertFalse(ToolPermissionPolicy.enabled(ask, it)) }
    }

    @Test fun groupDoesNotHaveAnInvisibleSafeMasterVeto() {
        val settings = ToolPermissionPolicy.preset(AgentSettings(), "ASK").copy(autoApproveBrowser = true)
        assertFalse(settings.autoApproveSafe)
        assertTrue(ToolPermissionPolicy.allowsByGroup(settings, "screen_act_tag"))
        assertFalse(ToolPermissionPolicy.allowsByGroup(settings, "run_command"))
    }

    @Test fun delayedNonPermissionEditKeepsLatestPermissionChoice() {
        val before = AgentSettings()
        val latest = ToolPermissionPolicy.preset(before, "ALL")
        val merged = ToolPermissionPolicy.mergeEdit(before, before.copy(maxTurns = 73), latest)
        assertEquals(73, merged.maxTurns)
        assertTrue(merged.autoApproveAll && merged.autoApproveShell)
        assertEquals(latest.blockedTools, merged.blockedTools)
    }

    @Test fun onlyAffectedPermissionChangesRevokeRememberedToolGrants() {
        val before = ToolPermissionPolicy.preset(AgentSettings(), "STANDARD")
        val names = setOf("run_command", "screen_act_tag", "file_read")
        assertTrue(ToolPermissionPolicy.changedCommands(before, before.copy(maxTurns = 12), names).isEmpty())
        val changed = ToolPermissionPolicy.changedCommands(before, before.copy(autoApproveShell = true), names)
        assertEquals(setOf("run_command"), changed)
    }

    @Test fun legacyStrictSettingsDoNotGainNewPermissionsDuringMigration() {
        val old = SettingsRepository.decodeAgentSettings("""{"autoApproveSafe":false,"autoApproveAll":false,"autoApproveShell":false}""")
        assertEquals(2, old.permissionPolicyVersion)
        assertFalse(old.autoApproveRead || old.autoApproveBrowser || old.autoApproveFileWrite || old.autoApproveChatManage)
        val explicit = SettingsRepository.decodeAgentSettings("""{"permissionPolicyVersion":2,"autoApproveSafe":false,"autoApproveBrowser":true}""")
        assertTrue(explicit.autoApproveBrowser)
    }

    @Test fun arrayBoundsAndFractionalPhysicalCoordinatesFollowSchema() {
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("steps", buildJsonObject {
                put("type", "array"); put("minItems", 1); put("maxItems", 2)
                put("items", buildJsonObject { put("type", "number") })
            }) })
        }
        assertNull(ToolArgumentValidator.validate("""{"steps":[80.5,250]}""", schema))
        assertNotNull(ToolArgumentValidator.validate("""{"steps":[]}""", schema))
        assertNotNull(ToolArgumentValidator.validate("""{"steps":[1,2,3]}""", schema))
        assertNotNull(ToolArgumentValidator.validate("""{"steps":["80.5"]}""", schema))
    }

    @Test fun browserBatchCannotEraseExplicitJsRuleAndAllStillWorks() {
        val all = ToolPermissionPolicy.preset(AgentSettings(),"ALL")
        assertFalse(ToolPermissionPolicy.batchJsRequiresApproval(all))
        assertTrue(ToolPermissionPolicy.batchJsRequiresApproval(all.copy(blockedTools=listOf("browser_agent_eval_js"))))
        val ask = ToolPermissionPolicy.preset(all,"ASK").copy(allowedTools=listOf("browser_agent_batch"))
        assertTrue(ToolPermissionPolicy.batchJsRequiresApproval(ask))
        assertFalse(ToolPermissionPolicy.batchJsRequiresApproval(ask.copy(allowedTools=ask.allowedTools+"browser_agent_eval_js")))
        assertEquals(setOf("browser_agent_batch"),ToolPermissionPolicy.changedCommands(all,all.copy(autoApproveBrowserJs=false),setOf("browser_agent_batch","file_read")))
    }

    @Test fun malformedBrowserBatchDoesNotSilentlyDropOrRenumberSteps() {
        for (raw in listOf("""[{"action":"navigate"},17]""", """[{"action":"navigate"},{}]""")) {
            assertTrue(runCatching {
                com.forgemind.app.agent.AppLeverTools.parseBrowserBatchSteps(Json.parseToJsonElement(raw).jsonArray)
            }.isFailure)
        }
        val valid = com.forgemind.app.agent.AppLeverTools.parseBrowserBatchSteps(
            Json.parseToJsonElement("""[{"action":"navigate","url":"https://example.org"},{"action":"wait_text","text":"Ready"}]""").jsonArray)
        assertEquals(listOf("navigate", "wait_text"), valid.map { it.action })
    }

    @Test fun browserBatchPreservesZeroAndMissingTagsAndRejectsConflictingTargetsBeforeExecution() {
        val parsed=com.forgemind.app.agent.AppLeverTools.parseBrowserBatchSteps(
            Json.parseToJsonElement("""[{"action":"tap","tag":0},{"action":"tap","tag":99}]""").jsonArray)
        assertEquals(listOf("click","click"),parsed.map {it.action})
        assertEquals(listOf(0,99),parsed.map {it.index})
        for(raw in listOf("""[{"action":"tap","tag":0,"index":99}]""",
            """[{"action":"tap","tag":-1}]""", """[{"action":"tap","tag":"0"}]""")) {
            val error=runCatching {com.forgemind.app.agent.AppLeverTools.parseBrowserBatchSteps(Json.parseToJsonElement(raw).jsonArray)}.exceptionOrNull()
            assertTrue(error is IllegalArgumentException);assertTrue(error!!.message!!.contains("step 1"))
        }
    }

}
