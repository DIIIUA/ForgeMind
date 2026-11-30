package com.forgemind.app.data.db

import kotlinx.serialization.json.*

/** Called inside the same transaction that commits the checkpoint and summary. */
object CompactionOwnership {
    fun requireCurrent(current: ChatSessionEntity,checkpoint: CompactionCheckpointEntity,branch: String,runId: String?) {
        check(current.id==checkpoint.sessionId && current.branchSelectionsJson==branch &&
            current.compactedSummary==checkpoint.previousSummary && current.compactedUpToOrder==checkpoint.previousUpToOrder) {
            "Context or branch changed during compaction; originals and current summary were kept"
        }
        if(runId!=null) {
            val actual=runCatching { Json.parseToJsonElement(current.agentTaskJson).jsonObject["runId"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            check(actual==runId) { "Run changed during compaction; current context was kept" }
        }
    }
}
