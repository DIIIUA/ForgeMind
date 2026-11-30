package com.forgemind.app.agent.team

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

data class TeamComparisonTarget(val role: String,val providerId: String,val modelId: String,val profileId: String?=null)
data class TeamWorkspaceEntry(val record: AgentTeamRecord,val status: String,val preview: String,
    val contentBytes: Long,val thinkingBytes: Long,val questionPreview: String="")
data class TeamWorkspacePage(val entries: List<TeamWorkspaceEntry> = emptyList(),val offset: Int=0,
    val hasNext: Boolean=false,val invalidRecords: Int=0,val parentSessionId: String="")

object TeamWorkspacePolicy {
    fun visiblePage(page: TeamWorkspacePage,parentId: String): TeamWorkspacePage =
        if(page.parentSessionId==parentId) page else TeamWorkspacePage(parentSessionId=parentId)
    fun tasks(question: String,targets: List<TeamComparisonTarget>,useTools: Boolean=false): List<AgentTeamTask> {
        require(targets.size in 2..4) { "Select 2..4 participants" }
        require(targets.distinctBy { Triple(it.profileId,it.providerId,it.modelId) }.size==targets.size) { "Select different models or assistant profiles" }
        require(targets.all { it.providerId.isNotBlank() && it.modelId.isNotBlank() }) { "Choose a provider and model for every participant" }
        val tasks=targets.map { AgentTeamTask(it.role,question,profileId=it.profileId,providerId=it.providerId,modelId=it.modelId,
            mode=if(useTools) "agent" else "review") }
        AgentTeamPolicy.validate(tasks)
        return tasks
    }

    /** A bounded UI preview only. Full reads retain canonical integrity checks and UTF-16 pagination. */
    fun preview(inline: String,firstChunk: ByteArray?): String {
        val text=if(firstChunk==null) inline else Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.IGNORE).onUnmappableCharacter(CodingErrorAction.IGNORE)
            .decode(ByteBuffer.wrap(firstChunk)).toString()
        return AgentTeamPolicy.page(text,0,1200).second
    }
}
