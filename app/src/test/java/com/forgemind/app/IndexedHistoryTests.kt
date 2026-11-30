package com.forgemind.app

import com.forgemind.app.agent.HistoryRecallPolicy
import com.forgemind.app.data.db.*
import com.forgemind.app.data.history.*
import com.forgemind.app.data.model.ConversationBranching
import org.junit.Assert.*
import org.junit.Test

class IndexedHistoryTests {
    private fun header(id: String,order: Int,parent: String?,role: String="USER") = HistoryMessageHeader(
        ChatMessageEntity(id,"chat",order,role,parentMessageId=parent,createdAt=order.toLong()),"hash-$id")
    @Test fun `missing parent cannot select a different active path`() {
        val snapshot=ChatHistorySnapshot(ChatSessionEntity("chat","title"),listOf(header("u",0,null)))
        assertTrue(snapshot.branch("missing").isEmpty())
        assertTrue(snapshot.branch(ConversationBranching.ROOT_KEY).isEmpty())
    }
    @Test fun `header graph preserves selected branch without loading message content`() {
        val rows=listOf(header("u",0,ConversationBranching.ROOT_KEY),header("a1",1,"u","ASSISTANT"),header("a2",2,"u","ASSISTANT"))
        val snapshot=ChatHistorySnapshot(ChatSessionEntity("chat","title",branchSelectionsJson="""{"u":"a1"}"""),rows)
        assertEquals(listOf("u","a1"),snapshot.branch().map { it.graph.id })
        assertTrue(snapshot.headers.all { it.graph.content.isEmpty() && it.graph.thinking.isEmpty() })
    }
    @Test fun `excluded response excludes the full tool-call batch in the header graph`() {
        val u=header("u",0,ConversationBranching.ROOT_KEY)
        val a=header("a",1,"u","ASSISTANT").let { it.copy(graph=it.graph.copy(toolCallsJson="""[{"id":"t1"},{"id":"t2"}]""")) }
        val r1=header("r1",2,"a","TOOL").let { it.copy(graph=it.graph.copy(toolCallId="t1",excludedFromContext=true)) }
        val r2=header("r2",3,"r1","TOOL").let { it.copy(graph=it.graph.copy(toolCallId="t2")) }
        assertEquals(listOf("u"),ChatHistorySnapshot(ChatSessionEntity("chat","title"),listOf(u,a,r1,r2)).branch().map { it.graph.id })
    }
    @Test fun `same ID edit and imported reordering invalidate the derived fingerprint`() {
        val old=header("u",0,null)
        assertNotEquals(HistoryRecallIndex.fingerprint(old),HistoryRecallIndex.fingerprint(old.copy(contentHash="changed")))
        assertNotEquals(HistoryRecallIndex.fingerprint(old),HistoryRecallIndex.fingerprint(old.copy(graph=old.graph.copy(orderIndex=9))))
    }
    @Test fun `FTS operators are not accepted as user-supplied query syntax`() {
        val query=HistoryRecallIndex.matchQuery(listOf("pathfinder_config","контекст","OR", "x\" OR *", "--"))
        assertEquals("\"pathfinder_config*\" OR \"контекст*\" OR \"OR*\"",query)
        assertFalse(query.contains("--"))
    }
    @Test fun `fragment offsets retain the tail and never split UTF16 surrogate pairs`() {
        val original="🙂".repeat(5000)+"END_MARKER"
        val fragments=HistoryRecallPolicy.fragments(original).toList()
        assertTrue(fragments.size>5);assertTrue(fragments.last().second.endsWith("END_MARKER"))
        for((offset,text) in fragments) {
            assertEquals(text,original.substring(offset,offset+text.length))
            assertFalse(text.first().isLowSurrogate());assertFalse(text.last().isHighSurrogate())
        }
    }
}
