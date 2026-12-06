package com.forgemind.app.ui.components

import androidx.compose.ui.graphics.Color
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.data.model.ToolExecutionCard
import com.forgemind.app.data.model.ToolExecutionStatus
import com.forgemind.app.ui.theme.ForgeColors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * Work Modes act purely as prompt lenses & starter guidance — NEVER as feature toggles or capability locks.
 * 100% Play-safe and compatible with all 81 built-in tools.
 */
enum class ChatWorkMode(val id: String) {
    DEFAULT("default"),
    RESEARCH("research"),
    CODER("coder"),
    AUTOMATION("automation"),
    PURE_CHAT("pure_chat");

    fun promptLensInstruction(): String = when (this) {
        DEFAULT -> ""
        RESEARCH -> "Active work mode: RESEARCH. Prefer deep parallel web/browser/memory/knowledge investigation, verify facts from sources, and save clean structured Markdown summaries when helpful."
        CODER -> "Active work mode: CODER. Prefer inspecting real files (`search_codebase`, `file_read`), making minimal verified edits with snapshots, and running tests/builds before reporting completion."
        AUTOMATION -> "Active work mode: AUTOMATION. Prefer composing multi-step workflows via `codemode_execute`, parallel agent browser tabs, scheduled prompts, and active connected device/MCP tools."
        PURE_CHAT -> "Active work mode: PURE CHAT. Reply directly as a conversational partner without invoking external tools unless the user explicitly asks to run a tool or inspect files/web."
    }
}

enum class SlashCommandAction {
    OPEN_STATUS_DASHBOARD,
    OPEN_CONTINUE_PROJECT,
    EXPORT_MARKDOWN,
    INSERT_PROMPT,
    INSERT_TERM_COMMAND
}

data class ChatSlashCommand(
    val command: String,
    val area: String,
    val titleResKey: String,
    val action: SlashCommandAction,
    val starterTemplateEn: String = "",
    val starterTemplateRu: String = "",
    val requiresAccessibility: Boolean = false
)

object ChatSlashCommandRegistry {
    val all: List<ChatSlashCommand> = listOf(
        ChatSlashCommand(
            command = "/status",
            area = "environment",
            titleResKey = "status",
            action = SlashCommandAction.OPEN_STATUS_DASHBOARD
        ),
        ChatSlashCommand(
            command = "/continue",
            area = "chat",
            titleResKey = "continue",
            action = SlashCommandAction.OPEN_CONTINUE_PROJECT
        ),
        ChatSlashCommand(
            command = "/capabilities",
            area = "environment",
            titleResKey = "capabilities",
            action = SlashCommandAction.INSERT_PROMPT,
            starterTemplateEn = "Show me what tools and connected environments are active right now via capabilities_catalog({}).",
            starterTemplateRu = "Покажи через capabilities_catalog({}), какие инструменты и подключённые среды сейчас активны."
        ),
        ChatSlashCommand(
            command = "/browser",
            area = "browser",
            titleResKey = "browser",
            action = SlashCommandAction.INSERT_PROMPT,
            starterTemplateEn = "Using the agent browser, open and analyze: ",
            starterTemplateRu = "Через агентный браузер открой и разбери: "
        ),
        ChatSlashCommand(
            command = "/files",
            area = "files",
            titleResKey = "files",
            action = SlashCommandAction.INSERT_PROMPT,
            starterTemplateEn = "Inspect files / search the codebase for: ",
            starterTemplateRu = "Проверь файлы / найди в коде: "
        ),
        ChatSlashCommand(
            command = "/terminal",
            area = "terminal",
            titleResKey = "terminal",
            action = SlashCommandAction.INSERT_PROMPT,
            starterTemplateEn = "Run in terminal and inspect the output: ",
            starterTemplateRu = "Выполни в терминале и проверь вывод: "
        ),
        ChatSlashCommand(
            command = "/term",
            area = "terminal",
            titleResKey = "term_direct",
            action = SlashCommandAction.INSERT_TERM_COMMAND,
            starterTemplateEn = "/term ",
            starterTemplateRu = "/term "
        ),
        ChatSlashCommand(
            command = "/screen",
            area = "screen",
            titleResKey = "screen",
            action = SlashCommandAction.INSERT_PROMPT,
            starterTemplateEn = "Read the active Android screen windows and help me with: ",
            starterTemplateRu = "Прочитай текущие окна экрана Android и помоги с: ",
            requiresAccessibility = true
        ),
        ChatSlashCommand(
            command = "/memory",
            area = "memory",
            titleResKey = "memory",
            action = SlashCommandAction.INSERT_PROMPT,
            starterTemplateEn = "Search my memory & knowledge base for: ",
            starterTemplateRu = "Найди в моей памяти и базе знаний: "
        ),
        ChatSlashCommand(
            command = "/plan",
            area = "chat",
            titleResKey = "plan",
            action = SlashCommandAction.INSERT_PROMPT,
            starterTemplateEn = "Enable a step-by-step task plan for: ",
            starterTemplateRu = "Включи пошаговый план задачи для: "
        ),
        ChatSlashCommand(
            command = "/export",
            area = "chat",
            titleResKey = "export",
            action = SlashCommandAction.EXPORT_MARKDOWN
        )
    )

    /** Returns matching commands only when the composer starts with `/` (single token prefix). */
    fun match(
        composerText: String,
        playStoreBuild: Boolean = false,
        accessibilityConnected: Boolean = true
    ): List<ChatSlashCommand> {
        if (!composerText.startsWith("/")) return emptyList()
        if (composerText.contains('\n')) return emptyList()
        val firstSpace = composerText.indexOf(' ')
        if (firstSpace > 0) return emptyList()
        val prefix = composerText.trim().lowercase()
        return all.filter { item ->
            if (playStoreBuild && item.requiresAccessibility && !accessibilityConnected) return@filter false
            item.command.startsWith(prefix) ||
                (prefix == "/dashboard" && item.command == "/status") ||
                (prefix.length >= 2 && item.area.startsWith(prefix.removePrefix("/")))
        }
    }
}

enum class ToolQuickJump {
    NONE,
    OPEN_FILES,
    OPEN_BROWSER,
    OPEN_TERMINAL
}

data class ToolCardPresentation(
    val area: String,
    val areaLabel: String,
    val accentColor: Color,
    val targetSummary: String,
    val outcomeBadge: String,
    val quickJump: ToolQuickJump
)

/** Deterministic scannable summary for ToolExecutionCard so users learn capabilities from live tool calls. */
object ToolCardPresentationFormatter {
    private val json = Json { ignoreUnknownKeys = true }

    fun format(card: ToolExecutionCard): ToolCardPresentation {
        val area = AgentToolRegistry.toolArea(card.toolName)
        val args = runCatching { json.parseToJsonElement(card.argumentsJson) as? JsonObject }.getOrNull()
        fun arg(vararg keys: String): String {
            for (k in keys) {
                val v = (args?.get(k) as? JsonPrimitive)?.contentOrNull?.trim()
                if (!v.isNullOrBlank()) return v
            }
            return ""
        }

        val target = when {
            !card.mcpServerName.isNullOrBlank() -> "MCP:${card.mcpServerName}"
            card.toolName == "codemode_execute" -> {
                val code = arg("code")
                val firstCall = Regex("""(?:tools|mcp)\.([a-zA-Z0-9_]+)""").find(code)?.groupValues?.getOrNull(1)
                if (!firstCall.isNullOrBlank()) "JS → $firstCall…" else "JS sandbox"
            }
            card.toolName == "codemode_search" -> arg("query", "area", "name", "server").ifBlank { "catalog" }
            area == "files" || area == "editor" -> arg("path", "dest_path", "pattern", "query", "folder").take(54)
            area == "terminal" -> arg("command", "task_id", "tab_id").replace('\n', ' ').take(54)
            area == "browser" -> {
                val raw = arg("url", "query", "tab_id", "domain")
                raw.removePrefix("https://").removePrefix("http://").take(54)
            }
            area == "screen" -> arg("tag", "text", "action").take(40)
            area == "chat" -> arg("action", "query", "session_id").take(44)
            area == "memory" -> arg("query", "title", "action").take(44)
            else -> arg("query", "path", "url", "name", "action").take(48)
        }.ifBlank {
            card.argumentsJson
                .replace(Regex("[{}\"\\n]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(48)
        }

        val outcome = extractOutcomeBadge(card)

        val purple = Color(0xFFA78BFA)
        val (label, color, jump) = when (area) {
            "files", "editor" -> Triple("FILES", ForgeColors.AccentBlue, ToolQuickJump.OPEN_FILES)
            "terminal" -> Triple("TERM", ForgeColors.AccentAmber, ToolQuickJump.OPEN_TERMINAL)
            "browser" -> Triple("WEB", ForgeColors.AccentCyan, ToolQuickJump.OPEN_BROWSER)
            "screen" -> Triple("SCREEN", purple, ToolQuickJump.NONE)
            "mcp" -> Triple("MCP", ForgeColors.AccentEmerald, ToolQuickJump.NONE)
            "memory" -> Triple("MEM", purple, ToolQuickJump.NONE)
            "local_ai" -> Triple("LOCAL AI", ForgeColors.AccentEmerald, ToolQuickJump.NONE)
            "chat" -> Triple("CHAT", ForgeColors.AccentBlue, ToolQuickJump.NONE)
            "schedules" -> Triple("SCHED", ForgeColors.AccentAmber, ToolQuickJump.NONE)
            else -> Triple(
                if (card.toolName.startsWith("codemode_")) "CODE" else "SYS",
                ForgeColors.AccentText,
                ToolQuickJump.NONE
            )
        }

        return ToolCardPresentation(
            area = area,
            areaLabel = label,
            accentColor = color,
            targetSummary = target,
            outcomeBadge = outcome,
            quickJump = if (card.status == ToolExecutionStatus.SUCCESS) jump else ToolQuickJump.NONE
        )
    }

    private fun extractOutcomeBadge(card: ToolExecutionCard): String {
        if (card.status == ToolExecutionStatus.RUNNING) return "…"
        if (card.status == ToolExecutionStatus.NEEDS_APPROVAL) return "?"
        val preview = card.resultPreview
        if (preview.isBlank()) return ""
        Regex("""(?i)exit(?:_code|\s+code)?\s*[:=]\s*(-?\d+)""").find(preview)?.let {
            return "exit ${it.groupValues[1]}"
        }
        Regex("""(?i)(\d+)\s+(?:pages?|стр\.?|files?|matches?|tabs?|steps?|passed)""").find(preview)?.let {
            return it.value.trim().take(18)
        }
        Regex("""(?i)(\d+(?:\.\d+)?\s*(?:KB|MB|B|байт))""").find(preview)?.let {
            return it.groupValues[1].trim()
        }
        return ""
    }
}

/** Optional workspace project profile reader (`.forgemind/profile.json`) for explicit "Continue Project" ritual. */
object ProjectProfileReader {
    private const val MAX_BYTES = 8 * 1024

    fun readProfileText(workspaceDir: File?): String {
        if (workspaceDir == null) return ""
        val file = File(File(workspaceDir, ".forgemind"), "profile.json")
        if (!file.isFile || !file.canRead()) return ""
        return runCatching {
            val bytes = file.inputStream().use { input ->
                val buf = ByteArray(MAX_BYTES)
                val n = input.read(buf)
                if (n <= 0) ByteArray(0) else buf.copyOf(n)
            }
            bytes.toString(Charsets.UTF_8).trim()
        }.getOrDefault("")
    }
}
