package com.forgemind.termuxbridge
import org.junit.Assert.*
import org.junit.Test

class BridgeEnvironmentTest {
    @Test fun ambientVariablesAreNotPassedToChildren() {
        val child = BridgeEnvironment.compose(mapOf("AWS_EXAMPLE" to "sample", "SESSION_TOKEN" to "sample",
            "UNKNOWN" to "not inherited", "ANDROID_ROOT" to "/system"), mapOf("EDITOR" to "vim"), false)
        assertEquals("/system",child["ANDROID_ROOT"])
        assertEquals("vim",child["EDITOR"])
        assertTrue(listOf("AWS_EXAMPLE","SESSION_TOKEN","UNKNOWN").none { it in child })
    }
    @Test fun protectedPathsAndRuntimeAreControlledByBridge() {
        val extra = listOf("PATH","HOME","TMPDIR","PREFIX","LD_PRELOAD","LD_LIBRARY_PATH","ENV","BASH_ENV",
            "TMUX","ANDROID_ROOT").associateWith { "overridden" }
        for (loader in listOf(false,true)) {
            val child = BridgeEnvironment.compose(mapOf("ANDROID_ROOT" to "/system"),extra,loader)
            assertFalse(child.containsValue("overridden"))
            assertEquals(loader, child.containsKey("LD_PRELOAD"))
            assertTrue(child.getValue("PATH").startsWith(TermuxBridgeService.PREFIX + "/bin:"))
        }
    }
    @Test fun completedPtysCanBeWaitedOnWithoutConsumingLiveSlots() {
        val completed = PtyExitHistory(16)
        repeat(16) { completed.put(1,"id$it",it) }
        assertFalse(PtyExitHistory.hasRoom(16))
        assertTrue(PtyExitHistory.hasRoom(0))
        assertEquals(15,completed.get(1,"id15"))
        assertNull(completed.get(2,"id15"))
        completed.put(1,"more",0)
        assertNull(completed.get(1,"id0"))
        completed.remove(1,"id15")
        assertNull(completed.get(1,"id15"))
    }
    @Test fun inheritedTmuxStateIsRemoved() {
        assertEquals(mapOf("EDITOR" to "vim"), BridgeEnvironment.clean(mapOf("TMUX" to "socket", "TMUX_PANE" to "%1", "SHLVL" to "3", "OLDPWD" to "/old", "EDITOR" to "vim")))
    }
    @Test fun numberingRestartsAtTwoWhenAllManagedSessionsAreGone() { assertEquals(2,BridgeTmux.nextNumber(emptyList(),99)) }
    @Test fun retainedSessionsKeepLabelsUnique() { assertEquals(8,BridgeTmux.nextNumber(listOf(2,7),3)) }
    @Test fun foreignSessionNamesAreNotAccepted() { assertFalse(BridgeTmux.validName("server")); assertFalse(BridgeTmux.validName("forgemind-../server")) }
}
