package com.forgemind.app

import com.forgemind.app.agent.tasks.*
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.ChatSessionEntity
import java.io.ByteArrayOutputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class TaskPlanArchiveTests {
    private fun bytes(raw: String, version: Int = 9): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            val writer = ArchiveZipCodec.Writer(zip)
            writer.manifest(ChatArchiveBundle(formatVersion = version, sessions = listOf(ChatSessionEntity("chat", "Plan", agentTaskJson = raw))))
            writer.finish()
        }
    }.toByteArray()

    @Test fun largeSavedPlanAndPausedCheckpointSurviveVerifiedArchiveExactly() {
        val note = "Доказательство🚀世界".repeat(80_000) + "EVIDENCE_END"
        val state = TaskPlanState(plan = PlanDefinition("Task", listOf(PlanStep("a", "Work", note = note))),
            runId = "previous-run", processId = "previous-process", status = TaskRunStatus.PAUSED,
            phase = TaskPhase.TOOLS, checkpointMessageId = "message", checkpointSequence = 42)
        val raw = TaskPlanCodec.encode(state)
        val restored = ArchivePreviewReader.inspectDetailed(bytes(raw).inputStream())
        assertTrue(restored.integrityVerified)
        assertEquals(raw, restored.bundle.sessions.single().agentTaskJson)
        val view = TaskPlanCodec.view(restored.bundle.sessions.single().agentTaskJson, "new-process")
        assertEquals(TaskRunStatus.INTERRUPTED, view.status)
        assertTrue(view.recoveryGuard)
        assertEquals(note, view.plan.steps.single().note)
    }

    @Test fun invalidPlanIsRejectedBeforeArchiveCanBeCommitted() {
        val invalid = TaskPlanState(plan = PlanDefinition(steps = listOf(PlanStep("a", "Work", dependsOn = listOf("missing")))))
        assertTrue(runCatching { ArchivePreviewReader.inspectDetailed(bytes(TaskPlanCodec.encode(invalid)).inputStream()) }.isFailure)
    }
    @Test fun previousIntegrityFormatSixIsStillReadable() {
        assertEquals("{}", ArchivePreviewReader.inspectDetailed(bytes("{}", 6).inputStream()).bundle.sessions.single().agentTaskJson)
    }
    @Test fun unknownFutureFormatIsNotSilentlyDowngraded() {
        assertTrue(runCatching { ArchivePreviewReader.inspectDetailed(bytes("{}", 11).inputStream()) }.isFailure)
    }
}
