package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.ui.components.groupToolActions
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors

class ToolActionGroupingTests {
    private val json = LlmHttpFactory.json
    private fun args(path: String, offset: Int = 1, env: String? = null, server: String? = null) = buildJsonObject {
        put("path",path);put("offset_line",offset);env?.let {put("target_env",it)};server?.let {put("server",it)}
    }.toString()
    private fun card(id: String, path: String = "src/large.kt", offset: Int = 1, status: ToolExecutionStatus = ToolExecutionStatus.SUCCESS,
                     tool: String = "file_read") = ToolExecutionCard(id,tool,status,argumentsJson=args(path,offset))
    private fun code(id: String, source: String) = ToolExecutionCard(id,"codemode_execute",ToolExecutionStatus.SUCCESS,
        argumentsJson=buildJsonObject {put("code",source)}.toString())

    @Test fun `paged reads form one group without changing any card or payload`() {
        val input=(0..39).map {card("$it",offset=it*300+1).copy(resultPreview="Текст 🙂".repeat(1000),snapshotId="snapshot-$it")}
        val groups=groupToolActions(input)
        assertEquals(1,groups.size);assertEquals(40,groups.single().completed)
        input.zip(groups.single().cards).forEach {(a,b)->assertSame(a,b);assertEquals(a.resultPreview,b.resultPreview);assertEquals(a.snapshotId,b.snapshotId)}
    }
    @Test fun `interleaved objects retain exact command order`() {
        val input=listOf(card("1","a"),card("2","a"),card("3","b"),card("4","a"))
        val groups=groupToolActions(input)
        assertEquals(listOf(2,1,1),groups.map {it.cards.size});assertEquals(input,groups.flatMap {it.cards})
    }
    @Test fun `different operations on one file are separate groups`() {
        val input=listOf(card("r1"),card("r2"),card("w1",tool="file_write"),card("w2",tool="file_patch"),card("r3"))
        assertEquals(listOf(2,2,1),groupToolActions(input).map {it.cards.size})
    }
    @Test fun `same basename never merges files from different directories`() {
        assertEquals(2,groupToolActions(listOf(card("1","src/A.kt"),card("2","tests/A.kt"))).size)
    }
    @Test fun `environment server and device qualifiers are part of identity`() {
        val base=ToolActionTargets.forTool("file_read",args("same",env="internal"))!!
        assertNotEquals(base.key,ToolActionTargets.forTool("file_read",args("same",env="termux_ssh",server="a"))!!.key)
        assertNotEquals(ToolActionTargets.forTool("file_read",args("same",env="termux_ssh",server="a"))!!.key,
            ToolActionTargets.forTool("file_read",args("same",env="termux_ssh",server="b"))!!.key)
        assertNotEquals(ToolActionTargets.forTool("file_read","""{"path":"same","device_id":"a"}""")!!.key,
            ToolActionTargets.forTool("file_read","""{"path":"same","device_id":"b"}""")!!.key)
    }
    @Test fun `distinct workspace roots do not merge relative paths`() {
        assertNotEquals(ToolActionTargets.forTool("file_read",args("a"),"internal","root1")!!.key,
            ToolActionTargets.forTool("file_read",args("a"),"internal","root2")!!.key)
    }
    @Test fun `explicit environment and the resolved same default identify one file`() {
        val implicit=ToolActionTargets.forTool("file_read",args("same"),"internal","root")!!
        val explicit=ToolActionTargets.forTool("file_read",args("same",env="internal"),"internal","root")!!
        assertEquals(implicit.key,explicit.key)
    }
    @Test fun `URI credentials and query values are absent from stored display metadata`() {
        val input="""{"url":"https://user:secret@example.org/private?api_key=secret#private"}"""
        val target=ToolActionTargets.forTool("browser_open",input)!!
        val encoded=json.encodeToString(target)
        assertEquals("example.org",target.label);assertEquals(64,target.key.length)
        assertFalse(encoded.contains("secret"));assertFalse(encoded.contains("user:"));assertFalse(encoded.contains("api_key"))
    }
    @Test fun `Windows separators and drive case are normalized without folding file case`() {
        val a=ToolActionTargets.forTool("file_read",args("c:\\src\\File.kt"))!!
        val b=ToolActionTargets.forTool("file_read",args("C:/src/File.kt"))!!
        assertEquals(a.key,b.key)
        assertNotEquals(b.key,ToolActionTargets.forTool("file_read",args("C:/src/file.kt"))!!.key)
    }
    @Test fun `unknown malformed and objectless calls stay individually visible`() {
        val calls=listOf(ToolExecutionCard("a","run_command",argumentsJson="{bad"),ToolExecutionCard("b","run_command"),ToolExecutionCard("c","run_command"))
        assertEquals(3,groupToolActions(calls).size)
    }
    @Test fun `duplicate IDs are preserved instead of deduplicated`() {
        val a=card("same");val b=card("same").copy(resultPreview="другой результат")
        assertEquals(listOf(a,b),groupToolActions(listOf(a,b)).single().cards)
    }
    @Test fun `progress distinguishes running approval success and failure without hiding them`() {
        val calls=listOf(card("1"),card("2",status=ToolExecutionStatus.ERROR),card("3",status=ToolExecutionStatus.DENIED),
            card("4",status=ToolExecutionStatus.RUNNING),card("5",status=ToolExecutionStatus.NEEDS_APPROVAL))
        val group=groupToolActions(calls).single()
        assertEquals(3,group.completed);assertEquals(2,group.errors);assertTrue(group.running);assertTrue(group.needsApproval)
        assertEquals(calls,group.cards)
    }
    @Test fun `runtime target works with dynamic JS arguments and survives storage roundtrip`() {
        val hint=ToolActionTargets.forTool("file_read",args("real/path"),"internal","project")!!
        val a=code("1","const p = pickPath(); return await tools.file_read({path:p});").copy(actionTarget=hint)
        val b=code("2","return await readNext();").copy(actionTarget=hint)
        val restored=json.decodeFromString<List<ToolExecutionCard>>(json.encodeToString(listOf(a,b)))
        assertEquals(listOf(a,b),restored);assertEquals(2,groupToolActions(restored).single().cards.size)
    }
    @Test fun `explicit mixed runtime evidence cannot be overridden by legacy source guessing`() {
        val a=code("1","return tools.file_read({path:'a'});").copy(actionTarget=ToolActionTargets.UNGROUPED)
        assertEquals(2,groupToolActions(listOf(a,a.copy(callId="2"))).size)
    }
    @Test fun `older card JSON does not gain new default fields or lose data`() {
        val old=card("one").copy(diffText="diff",snapshotId="snapshot")
        val encoded=json.encodeToString(old)
        assertFalse(json.parseToJsonElement(encoded).jsonObject.containsKey("actionTarget"))
        assertEquals(old,json.decodeFromString<ToolExecutionCard>(encoded))
    }
    @Test fun `MCP file reads require both server and exact object identity`() {
        fun mcp(id:String,server:String,path:String)=ToolExecutionCard(id,"mcp_call_tool",ToolExecutionStatus.SUCCESS,
            argumentsJson=buildJsonObject {put("server",server);put("tool_name","read_file");put("arguments_json",args(path))}.toString())
        assertEquals(listOf(2,1),groupToolActions(listOf(mcp("1","a","x"),mcp("2","a","x"),mcp("3","b","x"))).map {it.cards.size})
    }
    @Test fun `legacy literal JS recognizes quotes pagination and comments without evaluating code`() {
        val a=code("1","// tools.file_read({path:'wrong'})\nconst offset_line=3; return tools.file_read({path:'docs/large.md',offset_line});")
        val b=code("2","const x=await tools.file_read({path:\"docs/large.md\", offset_line:301}); console.log(x);")
        assertEquals(2,groupToolActions(listOf(a,b)).single().cards.size)
    }
    @Test fun `literal braces and escaped Unicode in filenames do not confuse legacy parsing`() {
        val a=code("1","return tools.file_read({path:'docs/}.md'});")
        val b=code("2","return tools.file_read({path:'docs/\\u007d.md'});")
        assertEquals(1,groupToolActions(listOf(a,b)).size)
    }
    @Test fun `legacy strings regex dynamic spread and concatenation are not executed or guessed`() {
        val sources=listOf("console.log(\"tools.file_read({path:'a'})\");", "return /tools.file_read/;",
            "return tools.file_read({path:p});", "return tools.file_read({path:'a',...extra});",
            "return tools.file_read({path:'a'+suffix});", "return tools.file_read({path:'a'} && other);",
            "const t=tools; return t.file_read({path:'a'});", "return other.tools.file_read({path:'a'});")
        for(source in sources) assertEquals(source,2,groupToolActions(listOf(code("1",source),code("2",source))).size)
    }
    @Test fun `legacy scripts with different real targets remain separate`() {
        val source="await tools.file_read({path:'a'}); return tools.file_read({path:'b'});"
        assertEquals(2,groupToolActions(listOf(code("1",source),code("2",source))).size)
    }
    @Test fun `legacy code with huge embedded text takes the bounded fallback path`() {
        val a=code("1","/*"+"x".repeat(150000)+"*/return tools.file_read({path:'a'});")
        assertEquals(2,groupToolActions(listOf(a,a.copy(callId="2"))).size)
    }
    @Test fun `pending unknown or mixed real child calls prevent false homogeneous grouping`() {
        val trace=ToolActionTargetTrace();val hint=ToolActionTargets.forTool("file_read",args("a"))!!
        trace.register()(hint);val pending=trace.register()
        assertEquals(ToolActionTargets.UNGROUPED,trace.result());pending(hint);assertEquals(hint,trace.result())
        trace.register()(ToolActionTargets.forTool("file_read",args("b")))
        assertEquals(ToolActionTargets.UNGROUPED,trace.result())
    }
    @Test fun `parallel child observations retain the final pending attempt`() {
        val trace=ToolActionTargetTrace();val hint=ToolActionTargets.forTool("file_read",args("a"))!!
        val callbacks=(1..100).map {trace.register()};val pending=trace.register();val pool=Executors.newFixedThreadPool(4)
        try {callbacks.map { callback->pool.submit {callback(hint)} }.forEach {it.get()}}finally{pool.shutdownNow()}
        assertEquals(ToolActionTargets.UNGROUPED,trace.result());pending(hint);assertEquals(hint,trace.result())
    }
    @Test fun `many paged calls stay complete and append to the same stable group`() {
        val before=(1..10000).map {card("$it",offset=it)}
        val first=groupToolActions(before).single();val after=groupToolActions(before+card("next",offset=10001)).single()
        assertEquals(first.key,after.key);assertEquals(10001,after.cards.size);assertEquals(before,after.cards.dropLast(1))
    }
    @Test fun `empty input remains empty`() {assertTrue(groupToolActions(emptyList()).isEmpty())}
}
