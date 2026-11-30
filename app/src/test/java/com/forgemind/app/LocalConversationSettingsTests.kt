package com.forgemind.app

import com.forgemind.app.agent.ToolPermissionGroup
import com.forgemind.app.agent.ToolPermissionPolicy
import com.forgemind.app.data.model.*
import com.forgemind.app.data.prefs.*
import org.junit.Assert.*
import org.junit.Test

class LocalConversationSettingsTests {
    private class Disk(var raw:String?=null):LocalFeaturePersistence {
        var writable=true
        override fun read()=raw
        override fun write(value:String):Boolean {if(!writable)return false;raw=value;return true}
    }
    private fun all()=ToolPermissionPolicy.preset(AgentSettings(),"ALL")
    private fun ask()=ToolPermissionPolicy.preset(AgentSettings(),"ASK")
    @Test fun inheritedPermissionsFollowLiveGlobalChanges() {
        val store=ChatPermissionStore(Disk())
        assertTrue(store.effective("a",all()).autoApproveAll)
        assertFalse(store.effective("a",ask()).autoApproveAll)
    }
    @Test fun anOverrideBelongsOnlyToItsOwnerAndSurvivesRestart() {
        val disk=Disk();val first=ChatPermissionStore(disk)
        first.set("a",ToolApprovalOverride.from(ask()))
        assertFalse(first.effective("a",all()).autoApproveAll)
        assertTrue(first.effective("b",all()).autoApproveAll)
        val restarted=ChatPermissionStore(disk)
        assertFalse(restarted.effective("a",all()).autoApproveBrowser)
        assertTrue(restarted.effective("b",all()).autoApproveBrowser)
    }
    @Test fun approvalOverridesCannotChangeContextMemoryOrAgentCapabilities() {
        val global=AgentSettings(autoCompactContext=true,compactKeepMessages=19,memoryEnabled=true,codeModeTools=true)
        val applied=ToolApprovalOverride.from(ask()).applyTo(global)
        assertEquals(global.copy(autoApproveAll=applied.autoApproveAll,autoApproveSafe=applied.autoApproveSafe,
            autoApproveRead=applied.autoApproveRead,autoApproveFileWrite=applied.autoApproveFileWrite,
            autoApproveFileDelete=applied.autoApproveFileDelete,autoApproveShell=applied.autoApproveShell,
            autoApproveBrowser=applied.autoApproveBrowser,autoApproveBrowserJs=applied.autoApproveBrowserJs,
            autoApproveMcp=applied.autoApproveMcp,autoApproveChatManage=applied.autoApproveChatManage,
            allowedTools=applied.allowedTools,blockedTools=applied.blockedTools),applied)
    }
    @Test fun returningOneChatToSharedRulesDoesNotEraseAnotherOverride() {
        val store=ChatPermissionStore(Disk());store.set("a",ToolApprovalOverride());store.set("b",ToolApprovalOverride())
        store.set("a",null)
        assertTrue(store.effective("a",all()).autoApproveAll)
        assertFalse(store.effective("b",all()).autoApproveAll)
    }
    @Test fun categoryAllowancesAndPerToolExceptionsUseTheSameRulesInAChat() {
        val store=ChatPermissionStore(Disk())
        val browser=ToolPermissionPolicy.setGroup(ask().copy(blockedTools=listOf("screen_act_tag")),ToolPermissionGroup.BROWSER,true)
        store.set("owner",ToolApprovalOverride.from(browser))
        val effective=store.effective("owner",ask())
        assertTrue(ToolPermissionPolicy.allowsByGroup(effective,"screen_act_tag"))
        assertTrue(ToolPermissionPolicy.allowsByGroup(effective,"browser_agent_eval_js"))
        assertTrue(effective.blockedTools.isEmpty())
        assertFalse(ToolPermissionPolicy.allowsByGroup(store.effective("other",ask()),"screen_act_tag"))
    }
    @Test fun aFailedPermissionCommitKeepsBothTheOldPolicyAndTheOldDisk() {
        val disk=Disk();val store=ChatPermissionStore(disk);store.set("a",ToolApprovalOverride())
        val old=disk.raw;disk.writable=false
        assertTrue(runCatching {store.set("a",ToolApprovalOverride.from(all()))}.isFailure)
        assertFalse(store.effective("a",all()).autoApproveAll);assertEquals(old,disk.raw)
    }
    @Test fun corruptPermissionSettingsCannotSilentlyEnableAutopilotOrBeOverwritten() {
        val disk=Disk("broken settings");val store=ChatPermissionStore(disk)
        assertTrue(store.loadFailed);assertFalse(store.effective("a",all()).autoApproveAll)
        assertTrue(runCatching {store.set("a",null)}.isFailure);assertEquals("broken settings",disk.raw)
    }
    @Test fun longUnicodeInstructionPresetsPersistWithoutTrimmingOrTruncation() {
        val disk=Disk();val store=InstructionPresetStore(disk)
        val text="  Привет\n"+"Длинная инструкция 🧭\n".repeat(6000)+"\n  "
        val saved=store.save(null,"My instructions",text)
        assertEquals(text,InstructionPresetStore(disk).presets.value.single().text)
        assertEquals(saved.id,store.presets.value.single().id)
    }
    @Test fun editingAndRenamingAPresetKeepsItsIdentityAndExistingAppliedSnapshots() {
        val store=InstructionPresetStore(Disk());val saved=store.save(null,"Original","Old exact text")
        val updated=store.save(saved.id,"Renamed","New exact text")
        assertEquals(saved.id,updated.id);assertEquals("Renamed",updated.name)
        assertEquals("Old exact text",saved.text)
        assertEquals(1,store.presets.value.size)
    }
    @Test fun duplicateNamesAndStaleEditsCannotOverwriteAnotherPreset() {
        val store=InstructionPresetStore(Disk());val a=store.save(null,"Senior Engineer","First")
        assertTrue(runCatching {store.save(null,"  SENIOR   engineer  ","Second")}.isFailure)
        store.delete(a.id);val b=store.save(null,"Another","Third")
        assertTrue(runCatching {store.save(a.id,"Another","Wrong target")}.isFailure)
        assertEquals(listOf(b),store.presets.value)
    }
    @Test fun failedPresetWritesOrDeletesDoNotChangeTheLibrary() {
        val disk=Disk();val store=InstructionPresetStore(disk);val saved=store.save(null,"Name","Original")
        val old=disk.raw;disk.writable=false
        assertTrue(runCatching {store.save(saved.id,"Name","New")}.isFailure)
        assertTrue(runCatching {store.delete(saved.id)}.isFailure)
        assertEquals(listOf(saved),store.presets.value);assertEquals(old,disk.raw)
    }
    @Test fun corruptPresetStorageIsPreservedAndEmptyInstructionsAreRejected() {
        val disk=Disk("broken library");val store=InstructionPresetStore(disk)
        assertTrue(store.loadFailed);assertTrue(runCatching {store.save(null,"Name","Text")}.isFailure)
        assertEquals("broken library",disk.raw)
        assertTrue(runCatching {InstructionPresetStore(Disk()).save(null,"Name","   ")}.isFailure)
    }
}
