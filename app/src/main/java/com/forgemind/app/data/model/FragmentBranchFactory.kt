package com.forgemind.app.data.model

import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.history.FragmentBranchClaim

data class FragmentBranchDraft(val session:ChatSessionEntity,val message:ChatMessageEntity)

object FragmentBranchFactory {
    fun create(source:ChatSessionEntity,claim:FragmentBranchClaim,title:String,sessionId:String,messageId:String,
        now:Long,render:(String,String,String)->String):FragmentBranchDraft {
        require(source.id==claim.request.sessionId) {"Fragment source owner changed"}
        require(sessionId.isNotBlank() && sessionId!=source.id && messageId.isNotBlank() && messageId!=claim.request.messageId)
        require(claim.text.isNotBlank())
        val session=source.copy(id=sessionId,title=title,isArchived=false,isPinned=false,
            compactedSummary="",compactedUpToOrder=0,estimatedContextTokens=0,branchSelectionsJson="{}",
            agentTaskJson="{}",createdAt=now,updatedAt=now)
        val message=ChatMessageEntity(messageId,sessionId,0,"USER",render(source.title,claim.request.messageId,claim.text),createdAt=now)
        return FragmentBranchDraft(session,message)
    }
}
