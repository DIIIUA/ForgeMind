package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.data.db.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class HistorySyncNativeGraphTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    @Test fun completeLongMessageGraphPassesTheRealStreamingArchiveValidator()=runBlocking<Unit> {
        HistorySyncSnapshot.capture(workspace,temp.root){it.session(ChatSessionEntity("s","Title",createdAt=1,updatedAt=1))
            it.message(ChatMessageEntity("m","s",0,"ASSISTANT","Ответ🙂".repeat(50000)+"CONTENT_END","Думаю🧠".repeat(50000)+"THINK_END",createdAt=1))}.use {
            HistorySyncNativeGraph.validate(it,temp.root)
        }
    }
    @Test fun messageWithoutItsParentChatIsRejectedBeforeNativeMutation()=runBlocking<Unit> {
        HistorySyncSnapshot.capture(workspace,temp.root){it.message(ChatMessageEntity("m","missing",0,"ASSISTANT","BODY"))}.use {
            try{HistorySyncNativeGraph.validate(it,temp.root);fail()}catch(_:Exception){}
        }
    }
    @Test fun unknownRemoteNativeAttachmentPathIsRejectedBeforeAnyFilesystemOpen()=runBlocking<Unit> {
        HistorySyncSnapshot.capture(workspace,temp.root){it.session(ChatSessionEntity("s","Title"))
            it.message(ChatMessageEntity("m","s",0,"ASSISTANT",attachmentsJson="[{\"id\":\"a\",\"name\":\"x\",\"mimeType\":\"text/plain\",\"localPath\":\"/data/private/secret\"}]"))}.use {
            try{HistorySyncNativeGraph.validate(it,temp.root);fail()}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun nativeValidationRejectsAnAssignedMissingAssistantBeforeRoomOrRemotePublication()=runBlocking<Unit> {
        HistorySyncSnapshot.capture(workspace,temp.root){it.session(ChatSessionEntity("s","Title",assistantId="missing"))}.use {
            try{HistorySyncNativeGraph.validate(it,temp.root);fail()}catch(_:HistorySyncGraphInvalid){}
        }
    }
    @Test fun nativeValidationRejectsCrossChatBranchPointersAndPreservesTheirOriginalText()=runBlocking<Unit> {
        HistorySyncSnapshot.capture(workspace,temp.root){it.session(ChatSessionEntity("s","One"));it.session(ChatSessionEntity("other","Two"))
            it.message(ChatMessageEntity("parent","other",0,"ASSISTANT","FOREIGN_END"))
            it.message(ChatMessageEntity("child","s",0,"ASSISTANT","LOCAL_END",parentMessageId="parent"))}.use {
            try{HistorySyncNativeGraph.validate(it,temp.root);fail()}catch(_:HistorySyncGraphInvalid){}
            assertEquals("LOCAL_END",it.get(com.forgemind.app.data.archive.ArchiveKind.Messages,"child")!!.content)
        }
    }
}
