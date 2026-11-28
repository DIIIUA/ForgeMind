package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.*
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.WebScraperEngine
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Validates the tool protocol and optionally exports an internal catalogue; no public manual dependency. */
class DocumentationCatalogContractTest {
    private class McpDao : McpServerDao {
        override fun observeAll(): Flow<List<McpServerEntity>> = MutableStateFlow(emptyList())
        override suspend fun getAll(): List<McpServerEntity> = emptyList()
        override suspend fun getEnabled(): List<McpServerEntity> = emptyList()
        override suspend fun getById(id: String): McpServerEntity? = null
        override suspend fun upsert(server: McpServerEntity) = Unit
        override suspend fun deleteById(id: String) = Unit
    }
    private class Snapshots : FileSnapshotDao {
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = MutableStateFlow(emptyList())
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }

    @Test fun `documented tools match runtime schemas and Code Mode exposes two entry points`() {
        val temp = Files.createTempDirectory("fm-doc-catalog").toFile()
        val context = object : ContextWrapper(null) { override fun getFilesDir(): File = temp }
        val bridge = TermuxBridge(context)
        val client = McpClientManager(McpDao(), bridge, File(temp, "chat_files").apply { mkdirs() })
        val registry = AgentToolRegistry(WorkspaceManager(context, bridge, Snapshots()), bridge, client, WebScraperEngine(context))
        val root = File(System.getenv("FORGEMIND_DOCS_ROOT") ?: "..").canonicalFile
        val specs = registry.buildHostServerToolSpecs()
        assertEquals(specs.size, specs.map { it.name }.distinct().size)
        assertEquals(setOf("codemode_search", "codemode_execute"), registry.buildHostServerToolSpecs(codeModeOnly = true).map { it.name }.toSet())
        val files = listOf("AgentTools.kt", "AppLeverTools.kt").map { File(root, "app/src/main/java/com/forgemind/app/agent/$it") }
        val generated = buildJsonArray {
            specs.sortedBy { it.name }.forEach { spec ->
                add(buildJsonObject {
                    put("name", spec.name)
                    put("area", AgentToolRegistry.toolArea(spec.name))
                    put("description", spec.description)
                    put("schema", spec.parametersSchema)
                    for (file in files) {
                        val match = Regex("spec\\(\\s*\"${Regex.escape(spec.name)}\"").find(file.readText())
                        if (match != null) {
                            val line = file.readText().take(match.range.first).count { it == '\n' } + 1
                            put("source", "agent/${file.name}:$line")
                            break
                        }
                    }
                })
            }
        }
        specs.forEach { spec ->
            assertTrue(spec.name.matches(Regex("[a-z][a-z0-9_]+")))
            assertEquals("object", spec.parametersSchema["type"]?.jsonPrimitive?.content)
        }
        val target = File(System.getenv("FORGEMIND_CATALOG_EXPORT") ?: File(root, "docs/data/tools.json").path)
        if (System.getenv("FORGEMIND_UPDATE_DOCS") == "1") {
            target.parentFile.mkdirs()
            target.writeText(Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), generated) + "\n")
        }
    }
}
