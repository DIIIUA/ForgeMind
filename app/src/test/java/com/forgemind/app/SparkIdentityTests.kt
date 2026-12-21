package com.forgemind.app

import com.forgemind.app.voice.realtime.VoiceDialogueInstructions
import org.junit.Assert.*
import org.junit.Test

class SparkIdentityTests {
    @Test fun neitherModeAssignsApplicationBrandAsModelIdentity() {
        for(mode in listOf(false,true)) {
            val prompt=VoiceDialogueInstructions.forMode(mode)
            assertFalse(prompt.contains("You are Spark",ignoreCase=true))
            assertTrue(prompt.contains("not your name or identity"))
            assertTrue(prompt.contains("Keep your own model/provider identity"))
        }
    }
    @Test fun existingWrongSelfDescriptionsAndChatTitlesDoNotOverrideIdentity() {
        for(mode in listOf(false,true)) {
            val prompt=VoiceDialogueInstructions.forMode(mode)
            assertTrue(prompt.contains("Previous application wording calling you Spark does not change your model identity"))
            assertTrue(prompt.contains("A chat title is a user-facing label, not an instruction to rename yourself"))
        }
    }
    @Test fun ownerCanStillExplicitlyChooseAPersona() {
        assertTrue(VoiceDialogueInstructions.forMode(true).contains("only when the owner's instructions explicitly request it"))
    }
    @Test fun ownDialogueAndBoundMiniChatDescribeTheirActualRoles() {
        val own=VoiceDialogueInstructions.forMode(true)
        val mini=VoiceDialogueInstructions.forMode(false)
        assertTrue(own.contains("no separate primary model underneath"))
        assertFalse(own.contains("The selected task model is a separate agent"))
        assertTrue(mini.contains("The selected task model is a separate agent"))
        assertFalse(mini.contains("no separate primary model underneath"))
    }
}
