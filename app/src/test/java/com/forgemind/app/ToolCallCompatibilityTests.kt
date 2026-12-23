package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.llm.LlmToolSpec
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ToolCallCompatibilityTests {
    private fun spec(name:String="file_write",schema:String="""{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"},"expected_sha256":{"type":"string"}},"required":["path","content"]}""") =
        LlmToolSpec(name,"",Json.parseToJsonElement(schema).jsonObject)
    private val adapter=ToolCallCompatibility(listOf(spec()))
    private fun error(code:String,block:()->Unit) {val e=assertThrows(ToolSyntaxException::class.java,block);assertEquals(code,e.code)}
    @Test fun `known syntax variants always use one canonical handler`() {
        for(name in listOf("file_write","fileWrite","FileWrite","FILE_WRITE","write_file","writeFile","tools.writeFile","functions.file_write"))
            assertEquals("file_write",adapter.normalize(name,"""{"filePath":"a.txt","text":"unchanged"}""").name)
    }
    @Test fun `file list alias points to the existing list files dispatcher only`() {
        val a = ToolCallCompatibility(listOf(spec("list_files")))
        for (name in listOf("file_list", "fileList", "tools.file_list", "list_files"))
            assertEquals("list_files", a.resolveName(name))
        assertEquals("list_files", a.javascriptBindings()["fileList"])
        assertNull(ToolCallCompatibility(listOf(spec("list_files")), nativeAliases = false).resolveName("file_list"))
        assertEquals("file_list", ToolCallCompatibility(listOf(spec("list_files"), spec("file_list"))).resolveName("file_list"))
    }
    @Test fun `file aliases and values normalize without changing text or path`() {
        val call=adapter.normalize("write_file","""{"filePath":"../x","text":"Hi\nthere","expectedSha256":"absent"}""")
        val obj=Json.parseToJsonElement(call.arguments).jsonObject
        assertEquals("../x",obj["path"]!!.jsonPrimitive.content)
        assertEquals("Hi\nthere",obj["content"]!!.jsonPrimitive.content)
        assertEquals("absent",obj["expected_sha256"]!!.jsonPrimitive.content)
    }
    @Test fun `no vague operation names or fuzzy spelling execute`() {
        for(name in listOf("write","read","search","open","filewrit","create_file","fs.writeFile","../../file_write"))
            assertNull(name,adapter.resolveName(name))
    }
    @Test fun `canonical names win and ambiguous spellings fail`() {
        val a=ToolCallCompatibility(listOf(spec("a_b"),spec("ab")))
        assertEquals("ab",a.resolveName("ab"));assertEquals("a_b",a.resolveName("a_b"))
        error("AMBIGUOUS_TOOL_NAME") {a.resolveName("aB")}
        val canonical=ToolCallCompatibility(listOf(spec(),spec("write_file")))
        assertEquals("write_file",canonical.resolveName("write_file"))
    }
    @Test fun `conflicting spellings fail before dispatch and equal duplicates coalesce`() {
        error("CONFLICTING_ARGUMENTS") {adapter.normalize("file_write","""{"path":"a","filePath":"b","content":"x"}""")}
        error("CONFLICTING_ARGUMENTS") {adapter.normalize("file_write","""{"path":"a","content":"x","text":"y"}""")}
        assertEquals(2,Json.parseToJsonElement(adapter.normalize("file_write","""{"path":"a","filePath":"a","content":"x"}""").arguments).jsonObject.size)
    }
    @Test fun `positional arguments use only ordered required schema and optional object`() {
        assertEquals("""{"path":"a","content":"x","expected_sha256":"absent"}""",
            adapter.normalize("writeFile","""["a","x",{"expectedSha256":"absent"}]""",true).arguments)
        error("INVALID_ARGUMENTS") {adapter.normalize("file_write","""["a","x"]""")}
        error("INVALID_ARGUMENTS") {adapter.normalize("file_write","""["a"]""",true)}
        error("CONFLICTING_ARGUMENTS") {adapter.normalize("file_write","""["a","x",{"path":"b"}]""",true)}
    }
    @Test fun `schema types and unknown fields are retained for existing validator`() {
        val obj=Json.parseToJsonElement(adapter.normalize("fileWrite","""{"path":true,"content":42,"other":false}""").arguments).jsonObject
        assertEquals(JsonPrimitive(true),obj["path"]);assertEquals(JsonPrimitive(42),obj["content"])
        assertEquals(JsonPrimitive(false),obj["other"])
    }
    @Test fun `MCP variants use its own schema without native semantic aliases`() {
        val a=ToolCallCompatibility(listOf(spec()),nativeAliases=false)
        assertEquals("file_write",a.resolveName("fileWrite"));assertNull(a.resolveName("write_file"))
        assertTrue(Json.parseToJsonElement(a.normalize("fileWrite","""{"filePath":"a","text":"x"}""").arguments).jsonObject.containsKey("filePath"))
    }
    @Test fun `nested schema keys normalize but arbitrary dictionary keys remain literal`() {
        val a=ToolCallCompatibility(listOf(spec("batch_act","""{"properties":{"steps":{"type":"array","items":{"type":"object","properties":{"duration_ms":{"type":"integer"}}}},"labels":{"type":"object"}}}""")))
        val obj=Json.parseToJsonElement(a.normalize("batchAct","""{"steps":[{"durationMs":12}],"labels":{"filePath":"keep"}}""").arguments).jsonObject
        assertEquals(12,obj["steps"]!!.jsonArray[0].jsonObject["duration_ms"]!!.jsonPrimitive.int)
        assertEquals("keep",obj["labels"]!!.jsonObject["filePath"]!!.jsonPrimitive.content)
    }
    @Test fun `JSON envelopes are explicit and do not coerce arbitrary fields`() {
        val a=ToolCallCompatibility(listOf(spec("mcp_call_tool","""{"properties":{"arguments_json":{"type":"string"},"name":{"type":"string"}}}""")))
        val obj=Json.parseToJsonElement(a.normalize("mcpCallTool","""{"argumentsJson":{"a":true},"name":7}""").arguments).jsonObject
        assertEquals("{\"a\":true}",obj["arguments_json"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(7),obj["name"])
    }
    @Test fun `lexical bindings never expose denied tools or reserved names`() {
        assertTrue(adapter.javascriptBindings(emptySet()).isEmpty())
        assertEquals("file_write",adapter.javascriptBindings()["writeFile"])
        val a=ToolCallCompatibility(listOf(spec("search"),spec("JSON"),spec("functions"),spec("file_write")))
        assertFalse(a.javascriptBindings().keys.any {it in setOf("search","JSON","functions")})
    }
}
