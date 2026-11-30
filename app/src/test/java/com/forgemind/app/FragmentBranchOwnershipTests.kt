package com.forgemind.app

import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.history.*
import com.forgemind.app.data.model.FragmentBranchFactory
import org.junit.Assert.*
import org.junit.Test

class FragmentBranchOwnershipTests {
    private fun ready():Pair<FragmentBranchOwnership,FragmentBranchRequest> {
        val owner=FragmentBranchOwnership();owner.select("a");owner.prepare("a","message-a","Original excerpt")
        return owner to checkNotNull(owner.pending.value)
    }
    @Test fun switchingChatDismissesItsDialogAndRejectsAnOldConfirm() {
        val (owner,request)=ready();owner.select("b")
        assertNull(owner.pending.value);assertNull(owner.claim(request,"Edited excerpt"))
    }
    @Test fun anOldWindowCannotOpenItsFragmentOverAnotherChat() {
        val (owner,_)=ready();owner.select("b");owner.prepare("b","message-b","B excerpt")
        val current=owner.pending.value
        owner.prepare("a","message-a","Stale A excerpt")
        assertSame(current,owner.pending.value)
    }
    @Test fun anOldDismissCannotCloseANewerIdenticalDialog() {
        val (owner,old)=ready();owner.prepare("a","message-a","Original excerpt")
        val fresh=checkNotNull(owner.pending.value)
        assertNotEquals(old.id,fresh.id);assertFalse(owner.dismiss(old))
        assertEquals(fresh,owner.pending.value);assertNull(owner.claim(old,"Old confirm"))
        assertNotNull(owner.claim(fresh,"Fresh confirm"))
    }
    @Test fun doubleConfirmCreatesOnlyOneClaim() {
        val (owner,request)=ready()
        assertNotNull(owner.claim(request,"Edited excerpt"));assertNull(owner.claim(request,"Edited excerpt"))
    }
    @Test fun concurrentConfirmCallbacksCannotBothClaimTheSameRequest() {
        val (owner,request)=ready();val start=java.util.concurrent.CountDownLatch(1)
        val executor=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val calls=(1..2).map {executor.submit<Boolean> {start.await();owner.claim(request,"Excerpt")!=null}}
            start.countDown();assertEquals(1,calls.count {it.get(5,java.util.concurrent.TimeUnit.SECONDS)})
        } finally {executor.shutdownNow()}
    }
    @Test fun anAsyncCompletionCannotStealFocusAfterSwitchingAwayAndBack() {
        val (owner,request)=ready();val claim=checkNotNull(owner.claim(request,"Excerpt"))
        assertTrue(owner.maySelect(claim));owner.select("b");owner.select("a")
        assertFalse(owner.maySelect(claim))
    }
    @Test fun anAsyncCompletionCannotStealFocusAfterANewerDialogWasCancelled() {
        val (owner,request)=ready();val claim=checkNotNull(owner.claim(request,"Excerpt"))
        owner.prepare("a","another-message","Another excerpt")
        owner.dismiss(checkNotNull(owner.pending.value))
        assertFalse(owner.maySelect(claim))
    }
    @Test fun blankConfirmationDoesNotLoseTheEditableRequest() {
        val (owner,request)=ready();assertNull(owner.claim(request," \n "))
        assertEquals(request,owner.pending.value);assertNotNull(owner.claim(request,"Fixed text"))
    }
    @Test fun aFreshBranchUsesOnlyTheSourceSettingsAndClearsContextTaskAndArchiveState() {
        val (owner,request)=ready();val claim=checkNotNull(owner.claim(request,"Edited excerpt"))
        val source=ChatSessionEntity("a","Origin",folderId="folder-a",isArchived=true,isPinned=true,
            providerId="provider-a",modelId="model-a",customSystemPrompt="SOURCE_SETTINGS",
            historyMessageLimit=25,assistantId="assistant-a",workspaceEnv="termux",workspacePath="workspace-a",
            compactedSummary="PRIVATE_CHAT_MEMORY",compactedUpToOrder=50,estimatedContextTokens=5000,
            branchSelectionsJson="{\"old\":\"branch\"}",agentTaskJson="{\"active\":true}",createdAt=1,updatedAt=2)
        val draft=FragmentBranchFactory.create(source,claim,"Origin (1)","new","new-message",100) {title,id,text->"$title|$id|$text"}
        assertEquals("provider-a",draft.session.providerId);assertEquals("model-a",draft.session.modelId)
        assertEquals("folder-a",draft.session.folderId);assertEquals("assistant-a",draft.session.assistantId)
        assertEquals("SOURCE_SETTINGS",draft.session.customSystemPrompt);assertEquals(25,draft.session.historyMessageLimit)
        assertEquals("termux",draft.session.workspaceEnv);assertEquals("workspace-a",draft.session.workspacePath)
        assertEquals("",draft.session.compactedSummary);assertEquals(0,draft.session.compactedUpToOrder)
        assertEquals("{}",draft.session.agentTaskJson);assertEquals("{}",draft.session.branchSelectionsJson)
        assertEquals(0,draft.session.estimatedContextTokens);assertFalse(draft.session.isArchived);assertFalse(draft.session.isPinned)
        assertEquals(100L,draft.session.createdAt);assertEquals(100L,draft.session.updatedAt)
        assertEquals("new",draft.message.sessionId);assertEquals("USER",draft.message.role)
        assertEquals("Origin|message-a|Edited excerpt",draft.message.content)
        assertEquals("PRIVATE_CHAT_MEMORY",source.compactedSummary);assertEquals(1L,source.createdAt)
    }
    @Test fun anotherChatCannotSupplySettingsForAnOldFragment() {
        val (owner,request)=ready();val claim=checkNotNull(owner.claim(request,"Excerpt"))
        val wrong=ChatSessionEntity("b","Wrong",customSystemPrompt="FOREIGN_SETTINGS")
        assertTrue(runCatching {FragmentBranchFactory.create(wrong,claim,"Title","new","new-message",100) {_,_,t->t}}.isFailure)
    }
    @Test fun quotedUnicodeTextAndItsLongTailArePreservedExactly() {
        val (owner,request)=ready();val text="  Строка世界🙂\n".repeat(20_000)+"EXCERPT_END  "
        val claim=checkNotNull(owner.claim(request,text))
        val draft=FragmentBranchFactory.create(ChatSessionEntity("a","Origin"),claim,"New","new","new-message",100) {_,_,t->t}
        assertEquals(text,draft.message.content);assertEquals("",draft.message.thinking);assertNull(draft.message.parentMessageId)
    }
    @Test fun branchIdentityCannotOverwriteTheSourceSessionOrMessage() {
        val (owner,request)=ready();val claim=checkNotNull(owner.claim(request,"Excerpt"));val source=ChatSessionEntity("a","Origin")
        assertTrue(runCatching {FragmentBranchFactory.create(source,claim,"New","a","new-message",100) {_,_,t->t}}.isFailure)
        assertTrue(runCatching {FragmentBranchFactory.create(source,claim,"New","new","message-a",100) {_,_,t->t}}.isFailure)
    }
}
