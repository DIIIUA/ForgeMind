package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.agent.skills.*
import com.forgemind.app.agent.codemode.*
import com.forgemind.app.data.skills.*
import com.forgemind.app.data.model.ChatAttachment
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SkillRunnerTests {
    private class RegistryFixture(repo: SkillRepository,runtime: CodeModeJsRuntime) {
        val root=java.nio.file.Files.createTempDirectory("fm-skill-dispatch").toFile()
        private val context=object: android.content.ContextWrapper(null) { override fun getFilesDir()=root }
        private val snapshots=object: com.forgemind.app.data.db.FileSnapshotDao {
            override fun observeForSession(sessionId: String): kotlinx.coroutines.flow.Flow<List<com.forgemind.app.data.db.FileSnapshotEntity>> = kotlinx.coroutines.flow.MutableStateFlow(emptyList())
            override suspend fun getById(id: String): com.forgemind.app.data.db.FileSnapshotEntity?=null
            override suspend fun getRecentForSession(sessionId: String,limit: Int): List<com.forgemind.app.data.db.FileSnapshotEntity> = emptyList()
            override suspend fun upsert(snapshot: com.forgemind.app.data.db.FileSnapshotEntity) = Unit
            override suspend fun markRestored(id: String) = Unit
        }
        private val servers=object: com.forgemind.app.data.db.McpServerDao {
            override fun observeAll(): kotlinx.coroutines.flow.Flow<List<com.forgemind.app.data.db.McpServerEntity>> = kotlinx.coroutines.flow.MutableStateFlow(emptyList())
            override suspend fun getAll(): List<com.forgemind.app.data.db.McpServerEntity> = emptyList()
            override suspend fun getEnabled(): List<com.forgemind.app.data.db.McpServerEntity> = emptyList()
            override suspend fun getById(id: String): com.forgemind.app.data.db.McpServerEntity?=null
            override suspend fun upsert(server: com.forgemind.app.data.db.McpServerEntity) = Unit
            override suspend fun deleteById(id: String) = Unit
        }
        private val bridge=com.forgemind.app.bridge.TermuxBridge(context)
        val registry=AgentToolRegistry(com.forgemind.app.bridge.WorkspaceManager(context,bridge,snapshots),bridge,
            com.forgemind.app.mcp.McpClientManager(servers,bridge,java.io.File(root,"chat_files").apply { mkdirs() }),
            com.forgemind.app.web.WebScraperEngine(context),codeModeJsRuntime=runtime,skillRepository=repo)
        suspend fun execute(args: String,inner: CodeModeInnerToolInvoker?=null,name: String="skill_manage")=registry.execute(name,args,
            com.forgemind.app.data.model.WorkspaceEnvType.INTERNAL,"default","calling-chat","tool-message",
            com.forgemind.app.data.model.AgentSettings(),com.forgemind.app.data.model.SearchSettings(),codeModeInnerInvoker=inner)
        fun close() { root.deleteRecursively() }
    }
    @Test fun registryProposalCannotEnableItselfAndApprovedReadPreservesOriginalPages()=runBlocking {
        val repo=SkillRepository(Memory());val fixture=RegistryFixture(repo,Runtime {error("No execution")})
        try {
            val original="  Body\n"+"🚀".repeat(20)+"\n  "
            val bundle=SkillBundle(name="From chat",instructions=original)
            val proposed=fixture.execute(buildJsonObject {put("action","propose");put("package_json",SkillPolicy.json.encodeToString(SkillBundle.serializer(),bundle))}.toString())
            assertFalse(proposed.isError)
            val record=repo.records.value.single();assertFalse(record.approved)
            val listed=fixture.execute("{}");val metadata=Json.parseToJsonElement(listed.text).jsonObject.getValue("skills").jsonArray.single().jsonObject
            assertFalse(metadata.containsKey("script"));assertFalse(metadata.containsKey("instructions"));assertFalse(metadata.getValue("approved").jsonPrimitive.boolean)
            val pending=fixture.execute("""{"action":"read","skill_id":"${record.id}"}""");assertTrue(pending.isError)
            repo.approve(record.id,record.revision,record.digest,emptyList(),emptySet())
            val read=fixture.execute("""{"action":"read","skill_id":"${record.id}","offset_char":0,"limit_chars":16000}""")
            assertFalse(read.isError);assertEquals(original,Json.parseToJsonElement(read.text).jsonObject.getValue("content").jsonPrimitive.content)
            assertTrue(read.text.contains("third-party reference"))
        } finally { fixture.close() }
    }
    @Test fun registryRunCannotUseAnUnapprovedDirectExecutionFallback()=runBlocking {
        val (repo,r)=approved();var calls=0
        val runtime=Runtime {dispatcher -> assertTrue(dispatcher.dispatch("tool:file_read","{}").ok);CodeModeRunResult(true,valueJson="true")}
        val fixture=RegistryFixture(repo,runtime)
        try {
            val args="""{"action":"run","skill_id":"${r.id}","digest":"${r.digest}","input":{"path":"a.txt"}}"""
            val missing=fixture.execute(args);assertTrue(missing.isError);assertEquals(0,runtime.starts)
            val actual=fixture.execute(args,CodeModeInnerToolInvoker {name,_ ->assertEquals("file_read",name);calls++;ToolRunOutput("ok")})
            assertFalse(actual.isError);assertEquals(1,calls);assertEquals(1,runtime.starts)
        } finally {fixture.close()}
    }
    @Test fun registryRejectsEditedArgumentsUnderLiveSkillGuardBeforeNativeDispatch()=runBlocking {
        val (repo,r)=approved();val fixture=RegistryFixture(repo,Runtime {error("No runtime")})
        try {
            val result=withContext(SkillExecutionContext(r,repo)) {
                fixture.execute("""{"command":"must not run"}""",name="run_command")
            }
            assertTrue(result.isError);assertTrue(result.text.contains("nothing was dispatched"))
            assertTrue("skill_manage" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertTrue(fixture.registry.requiresApproval("skill_manage","{}",com.forgemind.app.data.model.AgentSettings(blockedTools=listOf("skill_manage"))))
            assertFalse(fixture.registry.requiresApproval("skill_manage","""{"action":"run"}""",com.forgemind.app.data.model.AgentSettings()))
        } finally {fixture.close()}
    }

    private class Memory: SkillBackend { var raw: String?=null;override fun read()=raw;override fun write(value: String){raw=value} }
    private class Runtime(private val block: suspend (CodeModeHostDispatcher)->CodeModeRunResult): CodeModeJsRuntime {
        var script="";var starts=0
        override suspend fun execute(code: String,serverSlugs: Map<String,String>,timeoutMs: Long,maxCalls: Int,dispatcher: CodeModeHostDispatcher): CodeModeRunResult {
            assertEquals(emptyMap<String,String>(),serverSlugs);assertEquals(120000L,timeoutMs);assertEquals(40,maxCalls)
            script=code;starts++;return block(dispatcher)
        }
    }
    private suspend fun approved(caps: List<SkillCapability> = listOf(SkillCapability("file_read"))): Pair<SkillRepository,SkillRecord> {
        val repo=SkillRepository(Memory());val r=repo.stage(SkillBundle(name="Workflow",script="return await tools.file_read(input);",capabilities=caps),"owner")
        repo.approve(r.id,r.revision,r.digest,caps,caps.map { it.tool }.toSet());return repo to repo.read(r.id)
    }
    private suspend fun rejected(block: suspend ()->Unit) { try { block() } catch(_: Exception) { return };error("Expected rejection") }
    @Test fun onlySelectedDeclaredToolReachesNormalPermissionInvoker()=runBlocking {
        val (repo,r)=approved();val calls=mutableListOf<String>()
        val runtime=Runtime { dispatcher ->
            assertTrue(dispatcher.dispatch("tool:file_read","{\"path\":\"file.txt\"}").ok)
            assertFalse(dispatcher.dispatch("tool:run_command","{}").ok)
            assertFalse(dispatcher.dispatch("tool:codemode_execute","{}").ok)
            assertFalse(dispatcher.dispatch("codemode:search","{}").ok)
            CodeModeRunResult(true,valueJson="\"complete\"")
        }
        val result=SkillRunner(repo) {runtime}.run(r.id,r.digest,JsonObject(emptyMap()),CodeModeInnerToolInvoker { name,_ ->
            calls+=name;ToolRunOutput("original")
        })
        assertEquals(listOf("file_read"),calls);assertFalse(result.isError)
    }
    @Test fun inputIsJsonQuotedAndOnlyExplicitInputIsShared()=runBlocking {
        val (repo,r)=approved();val runtime=Runtime {CodeModeRunResult(true,valueJson="null")}
        val input=JsonPrimitive("\";globalThis.injected=true;//\n🚀")
        SkillRunner(repo) {runtime}.run(r.id,r.digest,input,CodeModeInnerToolInvoker {_,_->error("No call")})
        assertTrue(runtime.script.startsWith("const input=$input;\n"));assertTrue(runtime.script.endsWith(r.bundle.script))
        assertFalse(runtime.script.contains("chat history"))
    }
    @Test fun pendingDisabledAndChangedDigestCannotStartRuntime()=runBlocking {
        val (repo,r)=approved();val runtime=Runtime {CodeModeRunResult(true)};val runner=SkillRunner(repo){runtime}
        rejected { runner.run(r.id,"wrong",JsonNull,CodeModeInnerToolInvoker {_,_->error("No call")}) }
        repo.disable(r.id,r.revision)
        rejected { runner.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_->error("No call")}) }
        assertEquals(0,runtime.starts)
    }
    @Test fun instructionOnlySkillDoesNotBecomeExecutable()=runBlocking {
        val repo=SkillRepository(Memory());val r=repo.stage(SkillBundle(name="Text",instructions="Do this"),"owner")
        repo.approve(r.id,r.revision,r.digest,emptyList(),emptySet())
        rejected { SkillRunner(repo){error("No runtime")}.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_->error("No call")}) }
    }
    @Test fun exactMcpServerAndCommandAreEnforcedForBothBridgeForms()=runBlocking {
        val (repo,r)=approved(listOf(SkillCapability("mcp_call_tool","server-id","lookup")));var dispatched=0
        val runtime=Runtime {d ->
            assertTrue(d.dispatch("mcp_call:server-id:lookup","{\"q\":1}").ok)
            assertFalse(d.dispatch("mcp_call:server-id:delete","{}").ok)
            assertFalse(d.dispatch("mcp_call:other-id:lookup","{}").ok)
            assertTrue(d.dispatch("tool:mcp_call_tool","{\"server\":\"server-id\",\"tool_name\":\"lookup\"}").ok)
            assertFalse(d.dispatch("tool:mcp_call_tool","{\"server\":\"server name\",\"tool_name\":\"lookup\"}").ok)
            CodeModeRunResult(true)
        }
        SkillRunner(repo){runtime}.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {name,args ->
            assertEquals("mcp_call_tool",name);val a=Json.parseToJsonElement(args).jsonObject
            assertEquals("server-id",a.getValue("server").jsonPrimitive.content);dispatched++;ToolRunOutput("found")
        });assertEquals(2,dispatched)
    }
    @Test fun guardRemainsInCoroutineAfterApprovalArgumentsAreEdited()=runBlocking {
        val (repo,r)=approved(listOf(SkillCapability("mcp_call_tool","server-id","lookup")))
        val runtime=Runtime {d ->
            val out=d.dispatch("mcp_call:server-id:lookup","{}")
            assertFalse(out.ok);CodeModeRunResult(true)
        }
        var editedBlocked=false
        SkillRunner(repo){runtime}.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_ ->
            val guard=currentCoroutineContext()[SkillExecutionContext] ?: error("Missing host guard")
            try {guard.check("mcp_call_tool","{\"server\":\"other\",\"tool_name\":\"lookup\"}")}
            catch(error: Exception) {editedBlocked=true;throw error}
            error("Unreachable")
        });assertTrue(editedBlocked)
    }
    @Test fun nestedSkillAndAgentOrCodeRunnersCannotEscapeCapabilities()=runBlocking {
        val (repo,r)=approved();val runner=SkillRunner(repo){error("Nested runtime must not start")}
        withContext(SkillExecutionContext(r,repo)) {
            rejected {runner.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_->error("No call")})}
            for(tool in listOf("agent_team","codemode_execute","skill_manage")) rejected {currentCoroutineContext()[SkillExecutionContext]!!.check(tool,"{}")}
        }
    }
    @Test fun revocationCancelsPendingInvocationAndJoinsItsCleanup()=runBlocking {
        val (repo,r)=approved();val started=CompletableDeferred<Unit>();val stopped=CompletableDeferred<Unit>()
        val runtime=Runtime {d ->d.dispatch("tool:file_read","{}");CodeModeRunResult(true)}
        val job=async {SkillRunner(repo){runtime}.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_->
            started.complete(Unit);try {awaitCancellation()} finally {stopped.complete(Unit)}
        })}
        withTimeout(3000){started.await();repo.disable(r.id,r.revision);rejected {job.await()};stopped.await()}
        assertTrue(job.isCancelled)
    }
    @Test fun parentStopCancelsRuntimeAndPendingHostWork()=runBlocking {
        val (repo,r)=approved();val started=CompletableDeferred<Unit>();val stopped=CompletableDeferred<Unit>()
        val runtime=Runtime {d ->d.dispatch("tool:file_read","{}");CodeModeRunResult(true)}
        val job=launch {SkillRunner(repo){runtime}.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_->
            started.complete(Unit);try {awaitCancellation()} finally {stopped.complete(Unit)}
        })}
        withTimeout(3000){started.await();job.cancelAndJoin();stopped.await()};assertTrue(job.isCancelled)
    }
    @Test fun ownerPermissionDenialRemainsAnErrorInsideTheScript()=runBlocking {
        val (repo,r)=approved();val runtime=Runtime {d ->
            val out=d.dispatch("tool:file_read","{}");assertFalse(out.ok);assertTrue(out.isError);assertEquals("Denied by owner",out.text)
            CodeModeRunResult(false,errorMessage="Denied by owner")
        }
        val out=SkillRunner(repo){runtime}.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_->ToolRunOutput("Denied by owner",isError=true)})
        assertTrue(out.isError);assertTrue(out.text.contains("Denied by owner"))
    }
    @Test fun outgoingAttachmentsAndExplicitLongResultArePreserved()=runBlocking {
        val (repo,r)=approved();val attachment=ChatAttachment("one","out.txt","text/plain","synthetic/out.txt")
        val original="  "+"🚀".repeat(30000)+"\n  "
        val runtime=Runtime {d ->d.dispatch("tool:file_read","{}");CodeModeRunResult(true,valueJson=JsonPrimitive(original).toString())}
        val out=SkillRunner(repo){runtime}.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_->ToolRunOutput("ok",outgoingAttachments=listOf(attachment))})
        assertEquals(original,Json.parseToJsonElement(out.text).jsonObject.getValue("output_json").jsonPrimitive.content)
        assertEquals(listOf(attachment),out.outgoingAttachments)
    }
    @Test fun actualRuntimePlainStringResultCannotDisappearDuringJsonFormatting()=runBlocking {
        val (repo,r)=approved();val original="  plain output\n🚀  "
        val runtime=Runtime { CodeModeRunResult(true,valueJson=original) }
        val result=SkillRunner(repo){runtime}.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_->error("No tool")})
        val json=Json.parseToJsonElement(result.text).jsonObject
        assertEquals(original,json.getValue("value_text").jsonPrimitive.content)
        assertEquals(original,json.getValue("output_json").jsonPrimitive.content)
    }
    @Test fun missingDeletedAndOversizedInputCannotStartRuntime()=runBlocking {
        val (repo,r)=approved();val runtime=Runtime {error("No call")};val runner=SkillRunner(repo){runtime}
        rejected {runner.run(r.id,r.digest,JsonPrimitive("x".repeat(96001)),CodeModeInnerToolInvoker {_,_->error("No call")})}
        repo.delete(r.id,r.revision)
        rejected {runner.run(r.id,r.digest,JsonNull,CodeModeInnerToolInvoker {_,_->error("No call")})};assertEquals(0,runtime.starts)
    }
}
