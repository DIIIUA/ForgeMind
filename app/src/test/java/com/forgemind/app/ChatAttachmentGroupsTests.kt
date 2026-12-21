package com.forgemind.app

import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.ui.components.groupChatAttachments
import com.forgemind.app.ui.components.chatAttachmentBatch
import com.forgemind.app.ui.components.isChatImage
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.encodeToString
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.ui.components.AssistantTurnGrouping

class ChatAttachmentGroupsTests {
    private fun file(id: String, mime: String = "image/png", kind: AttachmentKind = AttachmentKind.IMAGE,
                     name: String = "$id.png", hidden: Boolean = false) =
        ChatAttachment(id, name, mime, "/missing/$name", kind = kind, hiddenFromChatUi = hidden)

    @Test fun `mixed image formats form one batch without dropping duplicates`() {
        val a = file("a")
        val input = listOf(a, file("b", "image/jpeg", name = "b.jpg"), a)
        val groups = groupChatAttachments(input)
        assertEquals(1, groups.size)
        assertEquals(input, groups.single())
        assertSame(a, groups.single().last())
    }
    @Test fun `same type documents are paged without mixing unrelated files`() {
        val input = listOf(file("a", "application/pdf", AttachmentKind.PDF, "a.pdf"),
            file("b", "application/pdf; charset=utf-8", AttachmentKind.PDF, "b.pdf"),
            file("c", "audio/mpeg", AttachmentKind.AUDIO, "c.mp3"))
        assertEquals(listOf(2, 1), groupChatAttachments(input).map { it.size })
    }
    @Test fun `interleaved files do not split a message image gallery`() {
        val input = listOf(file("a"), file("b", "application/pdf", AttachmentKind.PDF, "b.pdf"), file("c"))
        val groups = groupChatAttachments(input)
        assertEquals(listOf(2, 1), groups.map { it.size })
        assertEquals(listOf(input[0],input[2]), groups[0])
        assertEquals(listOf(input[1]), groups[1])
        assertEquals(input.toSet(),groups.flatten().toSet())
    }
    @Test fun `hidden tool files stay hidden without affecting stored input`() {
        val input = listOf(file("a"), file("private", hidden = true), file("b"))
        assertEquals(listOf("a", "b"), groupChatAttachments(input).single().map { it.id })
        assertEquals(3, input.size)
        assertTrue(input[1].hiddenFromChatUi)
    }
    @Test fun `incomplete metadata still recognizes image previews`() {
        val byMime = file("a", "IMAGE/WEBP", AttachmentKind.BINARY, "image")
        val byName = file("b", "application/octet-stream", AttachmentKind.BINARY, "B.AVIF")
        assertTrue(byMime.isChatImage())
        assertTrue(byName.isChatImage())
        assertEquals(1, groupChatAttachments(listOf(byMime, byName)).size)
    }
    @Test fun `generic binary types do not combine different formats`() {
        val input = listOf(file("a", "application/octet-stream", AttachmentKind.BINARY, "a.zip"),
            file("b", "", AttachmentKind.BINARY, "b.ZIP"),
            file("c", "application/octet-stream", AttachmentKind.BINARY, "c.docx"))
        assertEquals(listOf(2, 1), groupChatAttachments(input).map { it.size })
    }
    @Test fun `empty and single attachment remain valid`() {
        assertTrue(groupChatAttachments(emptyList()).isEmpty())
        val one = file("one")
        assertEquals(listOf(listOf(one)), groupChatAttachments(listOf(one)))
    }
    @Test fun `streaming append keeps all earlier files and their batch order`() {
        val before = (0..19).map { file("$it") }
        val after = before + file("20")
        assertEquals(before, groupChatAttachments(after).single().dropLast(1))
        assertEquals(21, groupChatAttachments(after).single().size)
    }
    @Test fun `missing local files are not removed from the gallery`() {
        val input = listOf(file("absent-a"), file("absent-b"))
        assertEquals(input, groupChatAttachments(input).single())
    }
    @Test fun `multiple steps of one answer share gallery but another user turn stays separate`() {
        val one=listOf(file("a"),file("b"))
        val doc=file("doc","text/plain",AttachmentKind.BINARY,"report.txt")
        fun message(id:String,order:Int,files:List<ChatAttachment>,role:String="ASSISTANT") = ChatMessageEntity(
            id,"chat",order,role,attachmentsJson=LlmHttpFactory.json.encodeToString(files),providerId="test",modelId="test")
        val original=listOf(message("step1",1,one),message("step2",2,listOf(doc)),message("step3",3,listOf(file("c"))),
            message("human",4,emptyList(),"USER"),message("next",5,listOf(file("d"))))
        val turns=AssistantTurnGrouping.group(original)
        assertEquals(3,turns.size)
        val files=LlmHttpFactory.json.decodeFromString<List<ChatAttachment>>(turns.first().displayMessage.attachmentsJson)
        assertEquals(listOf("a","b","c"),groupChatAttachments(files).first().map {it.id})
        assertEquals(listOf("doc"),groupChatAttachments(files)[1].map {it.id})
        assertEquals(one,LlmHttpFactory.json.decodeFromString<List<ChatAttachment>>(original[0].attachmentsJson))
    }
    @Test fun `open fullscreen gallery survives freshly decoded objects and a later image`() {
        val selected=file("a")
        val refreshed=listOf(selected.copy(),file("doc","text/plain",AttachmentKind.BINARY,"note.txt"),file("b"))
        assertNotSame(selected,refreshed.first())
        assertEquals(listOf("a","b"),chatAttachmentBatch(refreshed,selected).map {it.id})
    }
}
