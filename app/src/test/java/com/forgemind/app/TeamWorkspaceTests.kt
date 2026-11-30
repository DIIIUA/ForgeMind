package com.forgemind.app

import com.forgemind.app.agent.team.*
import org.junit.Assert.*
import org.junit.Test

class TeamWorkspaceTests {
    private val targets=listOf(TeamComparisonTarget("one","provider","first"),TeamComparisonTarget("two","provider","second"))
    @Test fun comparisonSharesOnlyTheExplicitQuestionAndDefaultsToReview() {
        val text="original question\n".repeat(1000)
        val tasks=TeamWorkspacePolicy.tasks(text,targets)
        assertTrue(tasks.all { it.task==text && it.context.isEmpty() && it.mode=="review" })
    }
    @Test fun toolModeRequiresAnExplicitChoice() { assertTrue(TeamWorkspacePolicy.tasks("question",targets,true).all { it.mode=="agent" }) }
    @Test fun duplicateTargetsAreRejectedWithoutStartingRequests() {
        try { TeamWorkspacePolicy.tasks("question",listOf(targets[0],targets[0]));fail("Duplicate target") }
        catch(_: IllegalArgumentException) { }
    }
    @Test fun differentAssistantProfilesMayUseTheSameModel() {
        val tasks=TeamWorkspacePolicy.tasks("question",listOf(targets[0].copy(profileId="a"),targets[0].copy(profileId="b")))
        assertEquals(listOf("a","b"),tasks.map { it.profileId })
    }
    @Test fun participantAndQuestionValidationUsesTheSameToolPolicy() {
        try { TeamWorkspacePolicy.tasks("",targets);fail("Empty question") } catch(_: IllegalArgumentException) { }
        try { TeamWorkspacePolicy.tasks("question",listOf(targets[0]));fail("Not a comparison") } catch(_: IllegalArgumentException) { }
    }
    @Test fun previewIsBoundedAndDoesNotBreakSurrogates() {
        val text="🙂".repeat(2000)+"TAIL"
        val preview=TeamWorkspacePolicy.preview(text,null)
        assertEquals(1200,preview.length);assertFalse(preview.last().isHighSurrogate());assertTrue(text.endsWith("TAIL"))
    }
    @Test fun spilledPreviewToleratesAnIncompleteFinalUtf8CodepointWithoutChangingOriginal() {
        val original="hello🙂".toByteArray()
        val chunk=original.copyOf(original.size-1)
        assertEquals("hello",TeamWorkspacePolicy.preview("",chunk))
        assertEquals("hello🙂",String(original,Charsets.UTF_8))
    }
    @Test fun aCachedPageFromAnotherChatIsNotDisplayedDuringSubscriptionSwitch() {
        val old=TeamWorkspacePage(offset=40,hasNext=true,parentSessionId="old-chat")
        val visible=TeamWorkspacePolicy.visiblePage(old,"new-chat")
        assertTrue(visible.entries.isEmpty());assertFalse(visible.hasNext);assertEquals(0,visible.offset)
        assertEquals("new-chat",visible.parentSessionId)
    }
    @Test fun providerErrorRedactsCustomHeaderCredentialsAsWellAsApiKeys() {
        val config=com.forgemind.app.data.model.ProviderConfig("test",apiKeysRaw="key-marker",
            customHeadersJson="""{"Authorization":"Bearer custom/header token"}""")
        val encoded=java.net.URLEncoder.encode("Bearer custom/header token","UTF-8")
        val detail=AgentTeamPolicy.errorDetail("bad key-marker Bearer custom/header token $encoded",config)
        assertFalse(detail.contains("key-marker"));assertFalse(detail.contains("custom/header"));assertFalse(detail.contains(encoded))
        assertTrue(detail.contains("[redacted]"))
    }
}
