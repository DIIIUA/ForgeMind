package com.forgemind.app.agent.team

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Deliberately sequential: each next participant prepares its request after the preceding publication. */
object GroupRoundRunner {
    suspend fun run(participants: List<GroupParticipant>, before: suspend (GroupParticipant) -> Unit,
        execute: suspend (GroupParticipant) -> AgentTeamResult,
        publish: suspend (GroupParticipant, AgentTeamResult?) -> Unit): List<AgentTeamResult> {
        require(participants.size in 2..4)
        val results = mutableListOf<AgentTeamResult>()
        for (participant in participants) {
            currentCoroutineContext().ensureActive()
            before(participant)
            var result: AgentTeamResult? = null
            try {
                val completed = execute(participant)
                result = completed
                results += completed
            } catch (cancelled: CancellationException) { throw cancelled } catch (failure: Exception) {
                val failed = AgentTeamResult(participant.role, null, AgentTeamOutcome.FAILED,
                    error = "Participant could not start (${failure.javaClass.simpleName}); no completion claimed")
                result = failed
                results += failed
            } finally {
                // Worker teardown persists its partial result before this publication, including Stop.
                withContext(NonCancellable) { publish(participant, result) }
            }
        }
        return results
    }
}
