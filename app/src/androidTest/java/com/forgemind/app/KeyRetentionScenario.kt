package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.mcp.McpClientManager
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** Synthetic keys, isolated paths and explicit emulator/package guards. Never run on the owner's app. */
class KeyRetentionScenarioRunner : Instrumentation() {
    private var phase = "check"
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); phase = arguments?.getString("phase") ?: "check"; start() }
    override fun onStart() {
        val report = Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) { "Emulator only" }
            check(targetContext.packageName.endsWith(".keyqa")) { "Dedicated QA package only" }
            runBlocking(Dispatchers.IO) { runScenario(report) }
            report.putString("phase", phase)
            finish(Activity.RESULT_OK, report)
        } catch (error: Throwable) {
            report.putString("failure", error.javaClass.simpleName + ": " + error.message.orEmpty())
            finish(Activity.RESULT_CANCELED, report)
        }
    }
    private fun isolated(root: File, prefix: String): Context = object : ContextWrapper(targetContext) {
        override fun getApplicationContext(): Context = this
        override fun getApplicationInfo() = ApplicationInfo(super.getApplicationInfo()).apply { dataDir = root.absolutePath }
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getNoBackupFilesDir() = File(root, "noBackup").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int) = targetContext.getSharedPreferences("$prefix-$name", mode)
    }
    private fun digest(values: Map<String, String>): String {
        val sorted: Map<String, String> = values.toSortedMap()
        return MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(sorted).toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
    private suspend fun runScenario(report: Bundle) {
        val root = File(targetContext.noBackupFilesDir, "key-retention-v1")
        if (phase == "seed") check(root.mkdirs()) { "QA seed already exists" } else check(root.isDirectory) { "No persisted QA data" }
        val ctx = isolated(root, "qa-key-retention-v1")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val prefs = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(ctx.filesDir, "prefs.preferences_pb") })
        val repo = SettingsRepository(ctx, prefs)
        val db = ForgeMindDatabase.build(ctx)
        val keyA = "synthetic-provider-current-世界"
        val keyB = "synthetic-provider-custom-current"
        val headers = """{"Authorization":"Bearer synthetic-mcp-only"}"""
        try {
            repo.loadAll()
            if (phase == "seed") {
                repo.saveProviderConfig(repo.getProviderConfig("openrouter").copy(apiKeysRaw = "synthetic-provider-previous"))
                repo.saveProviderConfig(repo.getProviderConfig("openrouter").copy(apiKeysRaw = keyA))
                repo.saveProviderConfig(ProviderConfig("qa-custom", apiKeysRaw = keyB, baseUrl = "http://127.0.0.1:9/v1", isUserCreated = true))
                repo.saveMcpServerHeaders("qa-mcp", headers)
                repo.protectedSecrets.edit().putString("voice_stt_key", "synthetic-voice-key").putString("search_tavily", "synthetic-search-key").commit()
                db.mcpServerDao().upsert(McpServerEntity("qa-mcp", "QA MCP", endpoint = "http://127.0.0.1:9/mcp", headersJson = "{}"))
            }
            check(repo.getProviderConfig("openrouter").apiKeysRaw == keyA) { "Built-in provider key changed" }
            check(repo.getProviderConfig("qa-custom").apiKeysRaw == keyB) { "Custom provider key changed" }
            check(repo.getMcpServerHeaders("qa-mcp") == headers) { "MCP header changed" }
            val before = repo.protectedSecrets.all
            val manager = McpClientManager(db.mcpServerDao(), TermuxBridge(ctx), File(ctx.filesDir, "mcp-files").apply { mkdirs() },
                readSecretHeaders = repo::getMcpServerHeaders, writeSecretHeaders = repo::saveMcpServerHeaders,
                deleteSecretHeaders = repo::deleteMcpServerHeaders, stripRoomHeaders = true)
            repeat(5) {
                manager.setServerEnabled("qa-mcp", false)
                repo.saveAgentSettings(repo.agentSettings.value.copy(enableTools = false, codeModeTools = false))
                repo.loadAll()
                check(repo.protectedSecrets.all == before) { "Disable modified protected values/history" }
                manager.setServerEnabled("qa-mcp", true)
                repo.saveAgentSettings(repo.agentSettings.value.copy(enableTools = true, codeModeTools = true))
                repo.loadAll()
                check(repo.protectedSecrets.all == before) { "Enable modified protected values/history" }
            }
            check(db.mcpServerDao().getById("qa-mcp")!!.headersJson == "{}") { "Secrets escaped into Room" }
            check(manager.getAllServers().single().headersJson == headers) { "Hydrated MCP key differs" }
            val gate = com.forgemind.app.data.config.AndroidConfigurationStore.gate(ctx)
            val owner = "qa-toggle-during-restore"
            gate.freeze(owner)
            val pending = CoroutineScope(currentCoroutineContext()).async { manager.setServerEnabled("qa-mcp", false) }
            val restoredName = "Restored QA " + System.nanoTime()
            try {
                delay(100)
                check(pending.isActive) { "Toggle bypassed exclusive recovery" }
                gate.owned(owner) {
                    val original = db.mcpServerDao().getById("qa-mcp")!!
                    db.mcpServerDao().upsert(original.copy(name = restoredName, endpoint = "http://127.0.0.1:9/restored"))
                }
            } finally { gate.release(owner) }
            pending.await()
            val afterRestore = db.mcpServerDao().getById("qa-mcp")!!
            check(afterRestore.name == restoredName && afterRestore.endpoint.endsWith("/restored") && !afterRestore.enabled) { "Toggle overwrote restored configuration" }
            check(repo.protectedSecrets.all == before) { "Restore boundary touched keys/history" }
            report.putBoolean("toggle_during_restore_preserves_configuration", true)
            report.putBoolean("provider_and_custom_api_keys", true)
            report.putBoolean("mcp_and_other_api_keys", true)
            report.putBoolean("toggles_preserve_entire_secret_history", true)

            val password = "synthetic-roundtrip-password".toCharArray()
            try {
                val bytes = ProtectedSecretBackup.export(repo.protectedSecrets, password, false)
                check(!bytes.toString(Charsets.ISO_8859_1).contains("synthetic-provider"))
                val restoreRoot = File(root, "restored").apply { mkdirs() }
                val restored = AndroidProviderSecrets.create(isolated(restoreRoot, "qa-key-retention-restored"))
                ProtectedSecretBackup.preview(bytes, password, restored).use { it.apply(restored) }
                check(restored.getString("api_key_openrouter") == keyA)
                check(restored.getString("api_key_qa-custom") == keyB)
                check(restored.getString("mcp_headers_qa-mcp") == headers)
                check(restored.inspect().versions.any { it.key == "api_key_openrouter" && it.origin == SecretVersionOrigin.PREVIOUS })
                check(repo.protectedSecrets.all == before) { "Backup export modified source" }
                report.putBoolean("existing_encrypted_backup_restore", true)
                report.putBoolean("previous_key_versions_retained", true)
            } finally { password.fill('\u0000') }
            val secretXml = File(targetContext.applicationInfo.dataDir, "shared_prefs/qa-key-retention-v1-forgemind_secrets.xml")
            check(secretXml.isFile && !secretXml.readText().contains("synthetic-provider") && !secretXml.readText().contains("synthetic-mcp"))
            report.putBoolean("encrypted_at_rest", true)
            val fingerprint = File(root, "protected-state.sha256")
            val hash = digest(repo.protectedSecrets.all)
            if (phase == "seed") fingerprint.writeText(hash) else check(fingerprint.readText() == hash) { "Keys/history changed across process or APK update" }
            report.putBoolean("persistent_state_matches", true)
        } finally {
            db.close()
            scope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }
}
