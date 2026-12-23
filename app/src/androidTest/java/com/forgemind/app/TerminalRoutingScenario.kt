package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

/** Exercise the real tool dispatcher from a worker, with no Termux or external model required. */
object TerminalRoutingScenario {
    fun run(test: Instrumentation) {
        val results = mutableListOf<String>()
        var failure: Throwable? = null
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) { "Emulator only" }
            val container = (test.targetContext.applicationContext as ForgeMindApp).container
            val manager = container.terminalManager
            val alice = io.github.muntashirakon.crypto.spake2.Spake2Context(
                io.github.muntashirakon.crypto.spake2.Spake2Role.Alice, "alice".toByteArray(), "bob".toByteArray())
            val bob = io.github.muntashirakon.crypto.spake2.Spake2Context(
                io.github.muntashirakon.crypto.spake2.Spake2Role.Bob, "bob".toByteArray(), "alice".toByteArray())
            try {
                val aliceMessage = alice.generateMessage("pairing-fixture".toByteArray())
                val fresh = io.github.muntashirakon.crypto.spake2.Spake2Context(
                    io.github.muntashirakon.crypto.spake2.Spake2Role.Alice, "alice".toByteArray(), "bob".toByteArray())
                try {
                    check(!aliceMessage.contentEquals(fresh.generateMessage("pairing-fixture".toByteArray())))
                    check(runCatching { fresh.processMessage(byteArrayOf()) }.exceptionOrNull() is IllegalStateException)
                    check(fresh.isDestroyed)
                    check(runCatching { fresh.processMessage(byteArrayOf()) }.exceptionOrNull() is IllegalStateException)
                } finally {
                    fresh.destroy()
                    fresh.destroy()
                }
                results += "pairing_freshness_and_idempotent_cleanup=PASS"
                val bobMessage = bob.generateMessage("pairing-fixture".toByteArray())
                val aliceKey = alice.processMessage(bobMessage)
                val bobKey = bob.processMessage(aliceMessage)
                check(aliceKey.isNotEmpty() && aliceKey.contentEquals(bobKey)) { "SPAKE2 native handshake mismatch" }
                results += "rebuilt_spake2_native_peers_agree_on_key=PASS"
            } finally {
                alice.destroy()
                bob.destroy()
            }
            val created = mutableListOf<String>()
            runBlocking {
                suspend fun call(name: String, json: String) = withContext(Dispatchers.Default) {
                    container.toolRegistry.execute(name, json, WorkspaceEnvType.INTERNAL,
                        "terminal-routing-check", "terminal-routing-check", "terminal-routing-check",
                        AgentSettings(), SearchSettings(), userConfirmed = true)
                }
                try {
                    val opened = call("terminal_open_tab", """{"mode":"local","title":"Routing regression"}""")
                    check(!opened.isError) { opened.text }
                    val id = manager.tabs.value.single { it.title == "Routing regression" }.id
                    created += id
                    results += "worker_opens_native_local_pty_without_looper_failure=PASS"
                    val output = call("terminal_send", """{"tab_id":"$id","command":"printf 'FM_LOCAL_%s\\n' OK","wait_ms":4000}""")
                    check(!output.isError && output.text.contains("FM_LOCAL_OK")) { output.text }
                    results += "interactive_tool_command_has_observed_output=PASS"
                    val unknown = call("terminal_send", """{"tab_id":"missing-routing-tab","command":"echo SHOULD_NOT_RUN"}""")
                    check(unknown.isError && unknown.text.contains("does not exist")) { unknown.text }
                    results += "unknown_tab_is_error_not_false_settled_success=PASS"
                    val embedded = call("terminal_send", """{"tab_id":"embedded","command":"printf 'FM_EMBEDDED_%s\\n' OK; id -u"}""")
                    check(!embedded.isError && embedded.text.contains("FM_EMBEDDED_OK") &&
                        embedded.text.contains(test.targetContext.applicationInfo.uid.toString())) { embedded.text }
                    results += "embedded_id_executes_in_actual_app_uid=PASS"
                    val invalid = call("terminal_open_tab", """{"mode":"invalid"}""")
                    check(invalid.isError && invalid.text.contains("Unknown terminal mode")) { invalid.text }
                    results += "unknown_terminal_mode_rejected=PASS"
                    val signal = call("terminal_send", """{"tab_id":"embedded","signal":"tab"}""")
                    check(signal.isError && signal.text.contains("interactive")) { signal.text }
                    results += "embedded_control_keys_not_silently_dropped=PASS"
                } finally {
                    withContext(Dispatchers.Main) { created.forEach(manager::closeTab) }
                }
            }
        } catch (error: Throwable) {
            failure = error
            results += "FAIL=" + error.stackTraceToString()
        }
        val text = results.joinToString("\n")
        File(test.targetContext.filesDir, "terminal-routing-result.txt").writeText(text)
        test.finish(if (failure == null) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", text + "\n"); putBoolean("passed", failure == null) })
    }
}
