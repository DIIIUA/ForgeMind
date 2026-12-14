package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.model.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class ToolCallRegistryTests {
    @get:Rule val temp = TemporaryFolder()
    private val json = Json { encodeDefaults = true }
    private fun id(output: ToolRunOutput) = output.structuredData!!.getValue("call_id").jsonPrimitive.content
    private suspend fun settled(registry: ToolCallRegistry, id: String, chat: String = "chat"): JsonObject = withTimeout(3000) {
        while (registry.snapshot(id, chat)?.get("state")?.jsonPrimitive?.content in setOf("RUNNING", "CANCEL_REQUESTED")) delay(5)
        registry.snapshot(id, chat)!!
    }

    @Test fun `model cancels one child while sibling and caller remain alive`() = runBlocking<Unit> {
        val registry = ToolCallRegistry()
        val started = CompletableDeferred<Unit>()
        val first = async { registry.track("slow", "chat", "message") { started.complete(Unit); awaitCancellation() } }
        started.await()
        val sibling = async { registry.track("fast", "other", "other-message") { delay(50); ToolRunOutput("ok") } }
        val target = registry.list("chat").single().callId
        assertFalse(registry.cancel(target, "chat").isError)
        val output = withTimeout(1000) { first.await() }
        assertEquals("TOOL_CALL_CANCELLED", output.errorCode)
        assertEquals(false, output.retryable)
        assertTrue(currentCoroutineContext().isActive)
        assertEquals("ok", sibling.await().text)
        assertEquals("CANCELLED", registry.snapshot(target, "chat")!!["state"]!!.jsonPrimitive.content)
    }

    @Test fun `parent cancellation propagates and unsolicited cancellation is not reported as a model stop`() = runBlocking<Unit> {
        val registry = ToolCallRegistry()
        val parent = launch { registry.track("slow", "chat", "m") { awaitCancellation() } }
        yield(); parent.cancelAndJoin()
        assertTrue(parent.isCancelled)
        var caught = false
        try { registry.track("self", "chat", "m") { throw CancellationException("remote cancelled") } }
        catch (_: CancellationException) { caught = true }
        assertTrue(caught)
        assertTrue(currentCoroutineContext().isActive)
    }

    @Test fun `other chat cannot list read or cancel a call`() = runBlocking<Unit> {
        val registry = ToolCallRegistry()
        val start = registry.startBackground("mcp:image", "chat", "m", "image-1", "hash") { awaitCancellation() }
        val callId = id(start)
        assertTrue(registry.list("other").isEmpty())
        assertNull(registry.snapshot(callId, "other"))
        assertEquals("CALL_NOT_FOUND", registry.status(callId, "other").errorCode)
        assertEquals("CALL_NOT_FOUND", registry.cancel(callId, "other").errorCode)
        assertEquals("RUNNING", registry.snapshot(callId, "chat")!!["state"]!!.jsonPrimitive.content)
        registry.cancel(callId, "chat"); settled(registry, callId)
    }

    @Test fun `enclosing Code Mode can be cancelled from its own child without joining itself`() = runBlocking<Unit> {
        val registry = ToolCallRegistry()
        val output = withTimeout(1000) {
            registry.track("codemode_execute", "chat", "m") {
                val enclosing = registry.list("chat").first { it.toolName == "codemode_execute" }.callId
                registry.cancel(enclosing, "chat")
                yield()
                ToolRunOutput("should not finish")
            }
        }
        assertEquals("TOOL_CALL_CANCELLED", output.errorCode)
    }

    @Test fun `background result retains all text structured data and attachments after registry restart`() = runBlocking<Unit> {
        val dir = temp.newFolder()
        val registry = ToolCallRegistry(dir)
        val huge = "thought and result\n".repeat(20_000)
        val attachment = ChatAttachment("image", "render.png", "image/png", File(temp.root, "render.png").absolutePath, kind = AttachmentKind.IMAGE)
        val output = ToolRunOutput(huge, outgoingAttachments = listOf(attachment), mcpServerName = "image server", structuredData = buildJsonObject { put("whole", huge) })
        val callId = id(registry.startBackground("mcp:image", "chat", "m", "saved", "hash") { output })
        settled(registry, callId)
        val restarted = ToolCallRegistry(dir)
        val restored = restarted.status(callId, "chat")
        assertFalse(restored.isError)
        assertEquals(huge, restored.structuredData!!["result"]!!.jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(huge, restored.structuredData!!["result"]!!.jsonObject["structuredData"]!!.jsonObject["whole"]!!.jsonPrimitive.content)
        assertEquals(listOf(attachment), restored.outgoingAttachments)
        assertFalse(restored.text.contains("\"fingerprint\""))
    }

    @Test fun `same operation ID does not dispatch twice and changed arguments fail before dispatch`() = runBlocking<Unit> {
        val registry = ToolCallRegistry(temp.newFolder())
        val count = AtomicInteger()
        val first = registry.startBackground("image", "chat", "m", "same", "a") { count.incrementAndGet(); ToolRunOutput("ok") }
        settled(registry, id(first))
        val again = registry.startBackground("image", "chat", "m2", "same", "a") { count.incrementAndGet(); ToolRunOutput("duplicate") }
        assertEquals(id(first), id(again))
        assertTrue(again.structuredData!!["reused"]!!.jsonPrimitive.boolean)
        try {
            registry.startBackground("image", "chat", "m2", "same", "b") { count.incrementAndGet(); ToolRunOutput("bad") }
            fail("operation conflict must reject")
        } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("OPERATION_ID_CONFLICT")) }
        assertEquals(1, count.get())
        assertFalse(registry.cancel(id(first), "chat").isError)
    }

    @Test fun `interrupted paid call becomes LOST without replay and partial result commit is recoverable`() = runBlocking<Unit> {
        val dir = temp.newFolder()
        val lostId = "call_${UUID.randomUUID()}"
        val saved = TrackedToolCall(lostId, "mcp:image", "chat", "m", 10, background = true, operationId = "lost", fingerprint = "a")
        File(dir, "$lostId.json").writeText(json.encodeToString(saved))
        val registry = ToolCallRegistry(dir)
        assertEquals("CALL_PROCESS_RESTARTED", registry.status(lostId, "chat").errorCode)
        var launched = false
        val reused = registry.startBackground("mcp:image", "chat", "m", "lost", "a") { launched = true; ToolRunOutput("bad") }
        assertTrue(reused.isError); assertFalse(launched)
        val recoveredId = "call_${UUID.randomUUID()}"
        File(dir, "$recoveredId.json").writeText(json.encodeToString(saved.copy(callId = recoveredId)))
        File(dir, "$recoveredId.result.json").writeText(json.encodeToString(ToolRunOutput("paid result")))
        val recovered = ToolCallRegistry(dir).status(recoveredId, "chat")
        assertFalse(recovered.isError)
        assertEquals("paid result", recovered.structuredData!!["result"]!!.jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test fun `session stop cancels its background work while another chat continues`() = runBlocking<Unit> {
        val registry = ToolCallRegistry()
        val release = CompletableDeferred<Unit>()
        val first = id(registry.startBackground("image", "chat", "m", null, "a") { awaitCancellation() })
        val second = id(registry.startBackground("image", "other", "m", null, "b") { release.await(); ToolRunOutput("ok") })
        registry.cancelForSession("chat")
        assertEquals("CANCELLED", settled(registry, first)["state"]!!.jsonPrimitive.content)
        assertEquals("RUNNING", registry.snapshot(second, "other")!!["state"]!!.jsonPrimitive.content)
        release.complete(Unit)
        assertEquals("COMPLETED", settled(registry, second, "other")["state"]!!.jsonPrimitive.content)
    }

    @Test fun `corrupt idempotency journal fails closed and unsafe IDs cannot escape storage`() = runBlocking<Unit> {
        val dir = temp.newFolder()
        File(dir, "call_${UUID.randomUUID()}.json").writeText("broken")
        var launched = false
        try { ToolCallRegistry(dir).startBackground("image", "chat", "m", "once", "hash") { launched = true; ToolRunOutput("bad") }; fail("corrupt journal") }
        catch (_: kotlinx.serialization.SerializationException) { }
        assertFalse(launched)
        try { ToolCallRegistry(dir).status("../../outside", "chat"); fail("unsafe ID") }
        catch (_: IllegalArgumentException) { }
    }
}
