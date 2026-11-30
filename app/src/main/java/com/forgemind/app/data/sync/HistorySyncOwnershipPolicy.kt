package com.forgemind.app.data.sync

import com.forgemind.app.data.db.MemoryNoteEntity
import com.forgemind.app.data.db.MemoryProposalEntity

/** Existing IDs cannot acquire another chat/user scope. Historical inactive demotions remain legal. */
object HistorySyncOwnershipPolicy {
    private fun sameScope(oldType:String,oldKey:String,newType:String,newKey:String):Boolean =
        oldType==newType && oldKey==newKey ||
            oldType=="GLOBAL" && newType=="GLOBAL" && oldKey.isEmpty() && newKey=="@user-profile" ||
            oldType in setOf("FOLDER","ASSISTANT") && newType=="LEGACY_"+oldType && oldKey==newKey
    fun note(before:MemoryNoteEntity,after:MemoryNoteEntity):Boolean {
        if(before.id!=after.id || !sameScope(before.scopeType,before.scopeKey,after.scopeType,after.scopeKey))return false
        return if(before.scopeType in setOf("FOLDER","ASSISTANT") && after.scopeType=="LEGACY_"+before.scopeType)
            before.chatId==null && after.chatId==null && after.folderId==null
        else before.chatId==after.chatId && before.folderId==after.folderId
    }
    fun proposal(before:MemoryProposalEntity,after:MemoryProposalEntity):Boolean =
        before.id==after.id && before.sourceSessionId==after.sourceSessionId &&
            sameScope(before.scopeType,before.scopeKey,after.scopeType,after.scopeKey)
}
