package com.forgemind.app

import com.forgemind.app.data.sync.HistorySyncOwnershipPolicy
import com.forgemind.app.data.db.*
import org.junit.Assert.*
import org.junit.Test

class HistorySyncOwnershipPolicyTests {
    private fun note(type:String="CHAT",key:String="s")=MemoryNoteEntity("n",type,key,
        chatId=key.takeIf{type=="CHAT"},folderId=key.takeIf{type=="FOLDER"},
        title="Title",content="Content",searchText="search",createdAt=1,updatedAt=1)
    @Test fun ordinaryContentUpdateKeepsTheSameChatOwner() {
        val old=note();assertTrue(HistorySyncOwnershipPolicy.note(old,old.copy(content="Edited",revision=2)))
    }
    @Test fun chatToAnotherChatOrGlobalProfileIsRefused() {
        val old=note();assertFalse(HistorySyncOwnershipPolicy.note(old,note(key="other")))
        assertFalse(HistorySyncOwnershipPolicy.note(old,note("GLOBAL","@user-profile")))
    }
    @Test fun userProfileCannotBeSilentlyMovedIntoAChat() {
        assertFalse(HistorySyncOwnershipPolicy.note(note("GLOBAL","@user-profile"),note()))
    }
    @Test fun deletedHistoricalFolderMayDemoteItsNotesWithoutMakingThemGlobal() {
        val old=note("FOLDER","folder")
        assertTrue(HistorySyncOwnershipPolicy.note(old,old.copy(scopeType="LEGACY_FOLDER",folderId=null)))
        assertFalse(HistorySyncOwnershipPolicy.note(old,old.copy(scopeType="LEGACY_FOLDER",scopeKey="other",folderId=null)))
    }
    @Test fun deletedHistoricalAssistantMayDemoteItsNotesButCannotPromoteThem() {
        val old=note("ASSISTANT","assistant");val legacy=old.copy(scopeType="LEGACY_ASSISTANT")
        assertTrue(HistorySyncOwnershipPolicy.note(old,legacy))
        assertFalse(HistorySyncOwnershipPolicy.note(legacy,note("GLOBAL","@user-profile")))
        assertFalse(HistorySyncOwnershipPolicy.note(legacy,old))
    }
    @Test fun canonicalUserProfileKeyMigrationDoesNotCreateAnotherMemoryScope() {
        assertTrue(HistorySyncOwnershipPolicy.note(note("GLOBAL",""),note("GLOBAL","@user-profile")))
        assertFalse(HistorySyncOwnershipPolicy.note(note("GLOBAL","@user-profile"),note("GLOBAL","")))
    }
    @Test fun differentRecordIdsCannotUseTheOwnershipException() {
        assertFalse(HistorySyncOwnershipPolicy.note(note(),note().copy(id="different")))
    }
    @Test fun proposalDemotionPreservesItsSourceChatAndLegacyOwner() {
        val before=MemoryProposalEntity("p","s","create","FOLDER","folder",title="Title",content="Content",createdAt=1)
        assertTrue(HistorySyncOwnershipPolicy.proposal(before,before.copy(scopeType="LEGACY_FOLDER")))
        assertFalse(HistorySyncOwnershipPolicy.proposal(before,before.copy(scopeType="LEGACY_FOLDER",sourceSessionId="other")))
        assertFalse(HistorySyncOwnershipPolicy.proposal(before,before.copy(scopeType="GLOBAL",scopeKey="@user-profile")))
    }
}
