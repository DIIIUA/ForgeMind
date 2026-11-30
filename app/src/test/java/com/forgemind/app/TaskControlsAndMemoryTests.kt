package com.forgemind.app

import com.forgemind.app.agent.tasks.*
import com.forgemind.app.data.memory.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TaskControlsAndMemoryTests {
    private class Store(initial: String = "{}") : TaskPlanStorage {
        private val mutex = Mutex()
        private val value = MutableStateFlow<String?>(initial)
        override fun observe(sessionId: String): Flow<String?> = value
        override suspend fun read(sessionId: String) = value.value
        override suspend fun update(sessionId: String, transform: (String) -> String) = mutex.withLock {
            transform(requireNotNull(value.value)).also { value.value = it }
        }
    }

    @Test fun ordinaryChatCannotSilentlyEnterTaskMode() = runTest {
        val repo = TaskPlanRepository(Store(), "p")
        val args = buildJsonObject {
            put("action", "plan_set"); put("expected_revision", 0)
            put("plan", buildJsonObject { put("goal", "Unrequested plan") })
        }
        assertTrue(runCatching { repo.manage("c", args) }.isFailure)
        assertFalse(repo.get("c").planningEnabled)
        assertEquals("", TaskPlanPolicy.prompt(repo.get("c")))
    }

    @Test fun modelCanEnablePlanOnlyAfterFreshOwnerDecision() = runTest {
        val repo = TaskPlanRepository(Store(), "p")
        val args = buildJsonObject { put("action", "plan_enable"); put("goal", "Requested goal"); put("expected_revision", 0) }
        assertTrue(runCatching { repo.manage("c", args, ownerConfirmed = false) }.isFailure)
        repo.manage("c", args, ownerConfirmed = true)
        assertTrue(repo.get("c").planningEnabled)
        assertEquals("Requested goal", repo.get("c").plan.goal)
    }

    @Test fun leavingTaskModeKeepsPlanButRemovesItFromUnrelatedRequests() = runTest {
        val repo = TaskPlanRepository(Store(), "p")
        repo.enablePlanning("c", "Preserved goal")
        val disabled = repo.disablePlanning("c")
        assertEquals("Preserved goal", disabled.plan.goal)
        assertFalse(disabled.planningEnabled)
        assertEquals("", TaskPlanPolicy.prompt(disabled))
        assertFalse(TaskContinuationBudget(0).shouldContinue(disabled))
    }

    @Test fun legacyPlansKeepTheirTextWithoutInventingOwnerOptIn() {
        val saved = """{"version":1,"plan":{"goal":"Original"},"status":"WAITING_CONTINUATION"}"""
        assertFalse(TaskPlanCodec.decode(saved).planningEnabled)
        assertFalse(TaskPlanCodec.decode(saved.replace("WAITING_CONTINUATION", "COMPLETED")).planningEnabled)
        assertEquals("Original", TaskPlanCodec.decode(saved).plan.goal)
    }

    @Test fun completedToolRunDoesNotLatchRecoveryOnEveryFollowingTurn() = runTest {
        val repo = TaskPlanRepository(Store(), "p")
        try {
            repo.beginRun("c", "first"); repo.checkpoint("c", "first", TaskPhase.TOOLS, "m")
            assertFalse(repo.finish("c", "first", TaskRunStatus.COMPLETED).recoveryGuard)
            assertFalse(repo.beginRun("c", "second").recoveryGuard)
        } finally { repo.finish("c", "second", TaskRunStatus.COMPLETED) }
    }

    @Test fun oldCompletedLatchedGuardIsClearedAtNextRun() = runTest {
        val old = TaskPlanState(runId = "old", processId = "p", status = TaskRunStatus.COMPLETED,
            phase = TaskPhase.TOOLS, recoveryGuard = true)
        val repo = TaskPlanRepository(Store(TaskPlanCodec.encode(old)), "p")
        try { assertFalse(repo.beginRun("c", "new").recoveryGuard) }
        finally { repo.finish("c", "new", TaskRunStatus.COMPLETED) }
    }

    @Test fun recoveryIsAnOutcomeNoticeDuringExecutionAndApproval() = runTest {
        val repo = TaskPlanRepository(Store(), "p")
        try {
            repo.beginRun("c", "old"); repo.checkpoint("c", "old", TaskPhase.TOOLS, "m")
            assertTrue(repo.finish("c", "old", TaskRunStatus.STOPPED).recoveryGuard)
            assertTrue(repo.beginRun("c", "new").recoveryGuard)
            repo.checkpoint("c", "new", TaskPhase.TOOLS, "m")
            val reviewed = repo.confirmExternalActions("c")
            assertFalse(reviewed.recoveryGuard)
            assertEquals(TaskPhase.TOOLS, reviewed.phase)
            assertEquals(TaskRunStatus.RUNNING, reviewed.status)
            assertEquals("new", reviewed.runId)
            repo.checkpoint("c", "new", TaskPhase.APPROVAL, "m")
            assertEquals(TaskPhase.APPROVAL, repo.confirmExternalActions("c").phase)
        } finally { repo.finish("c", "new", TaskRunStatus.COMPLETED) }
    }

    private val context = MemoryContext("a", "same-folder", "provider", "model", "same-assistant")
    @Test fun sameFolderModelAndAssistantNeverExposeAnotherChatNote() {
        val note = MemoryPolicy.note(context, MemoryScope.CHAT, "Chat", "PRIVATE_CHAT_MARKER")
        assertFalse(context.copy(chatId = "b").allows(note))
        assertTrue(context.copy(modelId = "changed", folderId = null, assistantId = null).allows(note))
    }

    @Test fun onlyNewExplicitProfileMarkerIsVisibleAcrossChats() {
        val profile = MemoryPolicy.note(context, MemoryScope.GLOBAL, "Profile", "Owner fact")
        assertEquals(MemoryPolicy.USER_PROFILE_KEY, profile.scopeKey)
        assertTrue(context.copy(chatId = "b").allows(profile))
        val legacy = profile.copy(scopeKey = "")
        MemoryPolicy.validateStored(legacy)
        assertTrue(MemoryPolicy.needsOwnerReview(legacy))
        assertFalse(context.allows(legacy))
        assertFalse(MemoryPolicy.requestBlock(listOf(legacy), 1, 2048).contains("Owner fact"))
    }

    @Test fun detachedFolderNoteRetainsItsTextWithoutBecomingGlobal() {
        val note = MemoryPolicy.note(context, MemoryScope.CHAT, "Saved", "UNCHANGED_TEXT").copy(
            scopeType = "LEGACY_FOLDER", scopeKey = "deleted-folder", chatId = null, folderId = null)
        MemoryPolicy.validateStored(note)
        assertEquals("UNCHANGED_TEXT", note.content)
        assertFalse(context.allows(note))
        assertTrue(MemoryPolicy.needsOwnerReview(note))
    }

    @Test fun promptNamesProfileAndChatNotesSeparatelyFromConversationContext() {
        val notes = listOf(MemoryPolicy.note(context, MemoryScope.CHAT, "Chat", "chat fact"),
            MemoryPolicy.note(context, MemoryScope.GLOBAL, "Profile", "profile fact"))
        val block = MemoryPolicy.requestBlock(notes, 2, 2048)
        val kinds = block.lineSequence().filter { it.startsWith("{") }.map {
            Json.parseToJsonElement(it).jsonObject.getValue("kind").jsonPrimitive.content
        }.toSet()
        assertEquals(setOf("THIS_CHAT_NOTE", "USER_PROFILE"), kinds)
        assertTrue(block.contains("chat_read_session"))
    }
}
