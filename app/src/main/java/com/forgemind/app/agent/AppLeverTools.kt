package com.forgemind.app.agent

import com.forgemind.app.bridge.TerminalMode
import com.forgemind.app.bridge.TerminalSessionManager
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.archive.ChatArchiveManager
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.llm.LlmToolSpec
import com.forgemind.app.voice.TtsManager
import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.BrowserBatchStep
import com.forgemind.app.web.LocalPreviewServer
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class EditorTabSnapshot(
    val id: String,
    val title: String,
    val path: String,
    val env: WorkspaceEnvType,
    val isDirty: Boolean,
    val isActive: Boolean,
    val content: String
)

internal class AppLeverTools(
    private val workspaceManager: WorkspaceManager,
    private val browserController: AgentBrowserController?,
    private val localPreviewServer: LocalPreviewServer?,
    private val terminalManager: TerminalSessionManager?,
    private val archiveManager: ChatArchiveManager?,
    private val db: ForgeMindDatabase?,
    private val settingsRepo: SettingsRepository?,
    private val ttsManager: TtsManager?,
    private val termuxBridge: com.forgemind.app.bridge.TermuxBridge,
    private val onNavigateSection: (String) -> Boolean,
    private val onOpenEditorTab: (WorkspaceEnvType, String, String, String?) -> String,
    private val onListEditorTabs: () -> List<EditorTabSnapshot>,
    private val onPreviewPortChanged: (Int) -> Unit,
    private val onCompactContext: suspend (String) -> Result<String>,
    private val onManageSchedule: suspend (String, JsonObject) -> String = { _, _ -> error("Schedules unavailable") },
    private val mcpManager: com.forgemind.app.mcp.McpClientManager? = null,
    private val termuxPackageInventory: com.forgemind.app.bridge.TermuxPackageInventoryManager? = null,
    private val summarizeCommandTasks: suspend (Int) -> List<String> = { emptyList() }
) {

    /** Current text of a terminal tab; native PTY tabs are read straight from the emulator on the main thread. */
    private suspend fun terminalSnapshot(tm: com.forgemind.app.bridge.TerminalSessionManager, tabId: String): String {
        val tab = tm.tabs.value.firstOrNull { it.id == tabId } ?: return ""
        val native = tab.nativeSession ?: return tab.output
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            native.emulator?.screen?.transcriptText.orEmpty()
        }
    }

    fun safeApprovalTools(): Set<String> = setOf("file_move", "snapshot_restore", "terminal_send", "browser_agent_eval_js")

    fun specs(): List<LlmToolSpec> = listOf(
        spec("schedule_manage", "List or manage scheduled prompts in existing chats. Uses Android WorkManager with NetworkType.CONNECTED + 30s backoff: if the device is offline or in Doze at scheduled time, the task is deferred and runs once network returns (not skipped, and unknown outcomes after interruption are not auto-duplicated). Writes always require owner confirmation.",
            objSchema(mapOf(
                "action" to strProp("list/create/update/pause/enable/delete/run_now"),
                "id" to strProp("Schedule ID for update/pause/enable/delete/run_now"),
                "session_id" to strProp("Existing target chat; defaults to current chat"),
                "name" to strProp("Schedule title"), "prompt" to strProp("User task to execute"),
                "kind" to strProp("once or daily"),
                "date_time" to strProp("ISO date-time for once; HH:mm for daily"),
                "time_zone" to strProp("IANA timezone such as Europe/London")),listOf("action"))),
        spec(
            "file_info",
            "Get detailed metadata for a file or folder (type, size, line count, last modified time).",
            objSchema(
                mapOf(
                    "path" to strProp("Path to the file or folder"),
                    "target_env" to envProp(),
                    "server" to strProp("SSH server name or ID (for termux_ssh)")
                ),
                listOf("path")
            )
        ),
        spec(
            "file_move",
            "Rename or move a file or folder inside the workspace environment.",
            objSchema(
                mapOf(
                    "source_path" to strProp("Source path"),
                    "target_path" to strProp("Destination path"),
                    "target_env" to envProp(),
                    "server" to strProp("SSH server name or ID (for termux_ssh)")
                ),
                listOf("source_path", "target_path")
            )
        ),
        spec(
            "snapshot_list",
            "List saved file rollback snapshots in the current session, with optional diff previews.",
            objSchema(
                mapOf(
                    "limit" to intProp("Maximum entries (default 20)"),
                    "include_diff" to boolProp("Include a compact unified diff preview for each snapshot (default false)")
                )
            )
        ),
        spec(
            "snapshot_restore",
            "Restore one file (snapshot_id) or a batch (snapshot_ids), or preview diffs with dry_run=true. Batch snapshot_ids execute strictly in the given order, NOT atomically (each ID reports its own ok/error status; one failure does not roll back others).",
            objSchema(
                mapOf(
                    "snapshot_id" to strProp("Single snapshot ID from snapshot_list"),
                    "snapshot_ids" to strArrayProp("Array of snapshot IDs executed strictly in given order (non-atomic; per-ID status returned)"),
                    "dry_run" to boolProp("Preview exact diff of what restore would change without touching any files (default false; read-only)")
                )
            )
        ),
        spec(
            "editor_open_file",
            "Open a file in the built-in code editor background buffer (does not switch the user's screen or disturb their active tab).",
            objSchema(
                mapOf(
                    "path" to strProp("Path to the text file"),
                    "target_env" to envProp(),
                    "server" to strProp("SSH server name or ID (for termux_ssh)")
                ),
                listOf("path")
            )
        ),
        spec(
            "editor_list_tabs",
            "List currently open code editor tabs and (optionally) their unsaved buffer text.",
            objSchema(mapOf("include_content" to boolProp("Include open tab text content (default false)")))
        ),
        spec(
            "preview_server_control",
            "Control the built-in local HTTP preview server for 'internal' with loopback reverse-proxy routes. Binds a random free port on 127.0.0.1 until stop (returned by start/status) and supports any number of concurrent proxy routes (longest prefix wins; targets restricted strictly to 127.0.0.1/localhost).",
            objSchema(
                mapOf(
                    "action" to strProp("start | stop | status | add_proxy | remove_proxy | clear_proxies"),
                    "open_in_browser" to boolProp("Immediately open the local URL in the background Agent Browser (default true on start)"),
                    "proxy_prefix" to strProp("URL path prefix to proxy, e.g. '/api' (multiple concurrent prefixes supported; longest prefix wins)"),
                    "proxy_target" to strProp("Loopback backend base URL, e.g. 'http://127.0.0.1:3000' (strictly 127.0.0.1 or localhost)"),
                    "strip_prefix" to boolProp("Strip proxy_prefix before forwarding to proxy_target (default false)")
                ),
                listOf("action")
            )
        ),
        spec(
            "browser_agent_tabs",
            "AGENT BROWSER (MULTI-TAB PARALLEL BACKGROUND MODE): open multiple websites concurrently in background WebViews (up to 20 live windows), list all open AI windows, dump unified inspect/Markdown across all windows at once, switch the active window, export/import/clear tab cookies (JSON/Netscape), or close unused windows. Open windows persist across app restarts and updates (use action='close_all' to clear all windows).",
            objSchema(
                mapOf(
                    "action" to strProp("open_parallel | list | new | switch | inspect_all | markdown_all | close | close_others | close_all | cookies_export | cookies_import | cookies_clear"),
                    "urls" to strArrayProp("Array of URLs to open simultaneously in the background when action='open_parallel' (up to 20 sites at once)"),
                    "tab_ids" to strArrayProp("Optional readable window IDs for open_parallel (e.g. ['docs', 'pricing', 'github'])"),
                    "tab_id" to strProp("Window ID (e.g. 'tab_1' or 'docs') for new / switch / close / close_others / cookies_*"),
                    "url" to strProp("Optional URL to open when action='new' or domain URL override for cookies_*"),
                    "turbo" to boolProp("Optionally toggle shared ⚡ Turbo mode (true = ON with visible badge for user, false = OFF; omit to keep current choice)"),
                    "return_inspect" to boolProp("For open_parallel: immediately return indexed interactive elements [0..N] for each opened site (default true)"),
                    "return_markdown" to boolProp("For open_parallel: immediately return GFM Markdown layout for each opened site (default false)"),
                    "max_chars_per_tab" to intProp("Total character budget per window (min 120; caps both text/Markdown and interactive elements list, default 3500)"),
                    "wait_seconds" to intProp("Load wait timeout in seconds (1..30, default 15)"),
                    "format" to strProp("For cookies_export/cookies_import: 'json' | 'netscape' | 'auto'"),
                    "cookies_data" to strProp("For cookies_import: cookie payload in JSON (Cookie-Editor/Playwright) or Netscape cookies.txt format"),
                    "reload" to boolProp("For cookies_import: reload the target tab after applying cookies (default false)")
                ),
                listOf("action")
            )
        ),
        spec(
            "browser_agent_cookies",
            "AGENT BROWSER COOKIES: export, import, or clear cookies in JSON or Netscape cookies.txt format. Netscape import expects tab-separated lines with >=6 columns (domain, includeSubdomains, path, secure, expiry, name[, value]); domain (or url fallback) and name are required, #HttpOnly_ prefix is supported, and # comments are skipped. Pass save_to_path='auto' to save to 'internal/_temp/browser/'.",
            objSchema(
                mapOf(
                    "action" to strProp("export | import | clear"),
                    "tab_id" to strProp("Background AI window ID (defaults to active window)"),
                    "url" to strProp("Optional target URL/domain override (e.g. 'https://example.com')"),
                    "format" to strProp("Format: 'json' | 'netscape' (export default 'json'; import default 'auto')"),
                    "cookies_data" to strProp("Cookie payload to import (JSON array/object, Netscape cookies.txt with >=6 tab-separated columns, or Cookie header)"),
                    "load_from_path" to strProp("Optional workspace file path to read cookies_data from during import"),
                    "save_to_path" to strProp("Optional workspace file path to save exported cookies ('auto' saves to 'internal/_temp/browser/cookies_<ts>.json|.txt')"),
                    "reload" to boolProp("Reload target tab after importing cookies (default false)"),
                    "all_domains" to boolProp("For action='clear': clear cookies for all domains instead of only the tab domain (default false)"),
                    "target_env" to envProp(),
                    "server" to strProp("SSH server name or ID (when using load_from_path / save_to_path with termux_ssh)")
                ),
                listOf("action")
            )
        ),
        spec(
            "browser_agent_navigate",
            "AGENT BROWSER (dedicated background AI window pool, never touches the user's Regular Browser): open a URL in the target or new background window tab_id, wait for load, and optionally return the interactive element map [0..N] or structured Markdown in one shot.",
            objSchema(
                mapOf(
                    "url" to strProp("Website URL or search query"),
                    "tab_id" to strProp("Background AI window ID (defaults to active window; creates a new window if an unused ID is given)"),
                    "new_tab" to boolProp("Open URL in a new background AI window without closing existing pages (default false)"),
                    "wait_seconds" to intProp("Load wait timeout in seconds (1..30, default 15)"),
                    "turbo" to boolProp("Optionally toggle shared ⚡ Turbo mode (true = enable, false = disable; omit to keep current mode)"),
                    "return_inspect" to boolProp("Immediately return indexed interactive elements [0..N] after navigation (default false)"),
                    "return_markdown" to boolProp("Immediately return clean GFM Markdown of the loaded page (default false)"),
                    "max_chars" to intProp("Character limit when return_inspect / return_markdown is true (default 6000)")
                ),
                listOf("url")
            )
        ),
        spec(
            "browser_agent_inspect",
            "AGENT BROWSER: read the live page state in window tab_id (URL, title, scroll, indexed interactive elements [0..N], visible text or Markdown, and JS console errors).",
            objSchema(
                mapOf(
                    "tab_id" to strProp("Background AI window ID (defaults to active window)"),
                    "max_chars" to intProp("Maximum text/Markdown characters (default 5500)"),
                    "format" to strProp("default (elements + visible text) | markdown (rich GFM Markdown layout + elements)")
                )
            )
        ),
        spec(
            "browser_agent_markdown",
            "AGENT BROWSER: export the rendered live page of window tab_id into structured GFM Markdown. Pass save_to_path='auto' to save into 'internal/_temp/scraped/page_<ts>.md'.",
            objSchema(
                mapOf(
                    "tab_id" to strProp("Background AI window ID (defaults to active window)"),
                    "max_chars" to intProp("Maximum Markdown characters (default 18000)"),
                    "selector" to strProp("Optional CSS selector of root container (defaults to main/article/body)"),
                    "include_interactive" to boolProp("Append indexed interactive elements [0..N] at the end (default true)"),
                    "save_to_path" to strProp("Optional workspace file path to save .md ('auto' saves to 'internal/_temp/scraped/page_<ts>.md')"),
                    "target_env" to envProp(),
                    "server" to strProp("SSH server name or ID (when saving save_to_path into termux_ssh)")
                )
            )
        ),
        spec(
            "browser_agent_act",
            "AGENT BROWSER: perform an interactive action on the live page of window tab_id (click, type, scroll, Enter, select, back/forward/reload/wait). Automatically re-indexes fresh [0..N] elements on click/submit.",
            objSchema(
                mapOf(
                    "action" to strProp("click | type | scroll | press_enter | select | back | forward | reload | wait"),
                    "tab_id" to strProp("Background AI window ID (defaults to active window)"),
                    "element_index" to intProp("Element index [N] from the latest inspect/act of that window"),
                    "selector" to strProp("CSS selector (when element_index is omitted)"),
                    "text" to strProp("Find element by visible text, placeholder, or aria-label"),
                    "value" to strProp("Text for type/select, scroll direction (down | up | top | bottom | pixels), or wait milliseconds"),
                    "auto_inspect" to boolProp("Re-index and return fresh [0..N] elements right after the action (default true for click/press_enter/select)")
                ),
                listOf("action")
            )
        ),
        spec(
            "browser_agent_batch",
            "AGENT BROWSER (HIGH SPEED + MULTI-WINDOW): execute up to 60 sequential actions in one burst with zero LLM round-trip delay. If >60 steps are passed, executes the first 60 and prompts to continue from step 61; no hard overall batch timeout (per-step timeouts apply, eval_js=10s); screenshot steps save to 'internal/_temp/browser/'.",
            objSchema(
                mapOf(
                    "steps" to buildJsonObject {
                        put("type", JsonPrimitive("array"))
                        put(
                            "description",
                            JsonPrimitive("Array of up to 60 steps: [{action: 'navigate'|'switch_tab'|'click'|'type'|'fill_form'|'select'|'press_enter'|'scroll'|'wait_selector'|'wait_text'|'wait'|'eval_js'|'extract_markdown'|'screenshot', tab_id?, new_tab?, url?, index?/element_index?, selector?, text?, value?, fields?, submit?, timeout_ms?, filename?}]")
                        )
                        put("items", buildJsonObject { put("type", JsonPrimitive("object")) })
                    },
                    "tab_id" to strProp("Initial background AI window ID (defaults to active window; each step can also pass its own tab_id or new_tab=true)"),
                    "turbo" to boolProp("Optionally toggle shared ⚡ Turbo mode (true = enable, false = disable; omit to keep current AI/user choice)"),
                    "stop_on_error" to boolProp("Stop batch on first step error (default true)"),
                    "return_inspect" to boolProp("Return fresh interactive elements [0..N] at the end (default true)"),
                    "return_markdown" to boolProp("Return full GFM Markdown of the final page at the end (default false)"),
                    "max_chars" to intProp("Character limit for the final snapshot/Markdown (default 8000)")
                ),
                listOf("steps")
            )
        ),
        spec(
            "browser_agent_eval_js",
            "AGENT BROWSER: execute custom JavaScript on window tab_id and return the JSON-encoded result (10s timeout, 16,000-char cap). Supports primitives, arrays, and nested objects (use JSON.stringify(obj) for reliable complex structures).",
            objSchema(
                mapOf(
                    "script" to strProp("JavaScript expression or IIFE; returns JSON-encoded primitives, arrays, or objects (10s timeout, 16k chars max)"),
                    "tab_id" to strProp("Background AI window ID (defaults to active window)")
                ),
                listOf("script")
            )
        ),
        spec(
            "browser_agent_screenshot",
            "AGENT BROWSER: capture a full PNG screenshot of window tab_id into 'internal/_temp/browser/'. Automatically loads images even when ⚡ Turbo is ON and optionally attaches to chat.",
            objSchema(
                mapOf(
                    "tab_id" to strProp("Background AI window ID (defaults to active window)"),
                    "filename" to strProp("File name saved inside 'internal/_temp/browser/' (default browser_<ts>.png)"),
                    "attach_to_chat" to boolProp("Attach screenshot directly to the chat message (default true)")
                )
            )
        ),
        spec(
            "browser_agent_mode",
            "AGENT BROWSER (background): check all open windows & ⚡ Turbo status, toggle shared high-speed mode (turbo_on / turbo_off), read action logs (logs), inspect captured HTTP/network requests, errors & Turbo blocks (network), or reset a window (home).",
            objSchema(
                mapOf(
                    "action" to strProp("status | logs | network | home | turbo_on | turbo_off"),
                    "tab_id" to strProp("Optional window ID for action='home' or action='network' (defaults to active window)"),
                    "filter" to strProp("Optional substring filter on URL/method/error for action='network'"),
                    "limit" to intProp("Maximum network log entries to return (1..200, default 60)"),
                    "only_errors" to boolProp("For action='network': show only HTTP 4xx/5xx, network errors, and Turbo-blocked requests (default false)"),
                    "clear" to boolProp("For action='network': clear the captured network log buffer after reading (default false)")
                ),
                listOf("action")
            )
        ),
        spec(
            "terminal_list_tabs",
            "List the embedded physical AI shell state and open terminal tabs (Local Shell / SSH) along with recent output.",
            objSchema(mapOf(
                "tail_chars" to intProp("Number of trailing output characters to include (default 3500)"),
                "tab_id" to strProp("Tab ID whose output to show (defaults to the active tab)")
            ))
        ),
        spec(
            "terminal_open_tab",
            "Open a new independent background terminal tab without switching the user's screen. Defaults to the connected local Termux bridge; local explicitly selects the app's private Android shell.",
            objSchema(
                mapOf(
                    "mode" to strProp("termux | local | ssh. Default: an independent Termux session when the direct bridge is ready, otherwise local. Existing server sessions are never reused."),
                    "server" to strProp("Existing SSH profile name or ID (when mode='ssh')"),
                    "title" to strProp("Optional tab title")
                )
            )
        ),
        spec(
            "terminal_send",
            "Send input or control signals (Ctrl+C, Tab, Esc, clear) to an interactive terminal tab. Use ONLY for interactive REPL/TUI programs (python, node, ssh, vim, password prompts, control keys); for one-off commands needing an exit_code always prefer run_command / run_command_async.",
            objSchema(
                mapOf(
                    "command" to strProp("Command line (without trailing \\n)"),
                    "signal" to strProp("ctrl_c | tab | esc | clear (when sending a control signal instead of a command)"),
                    "tab_id" to strProp("Existing tab ID (defaults to active tab); embedded explicitly executes a non-interactive command in the app's private Android shell"),
                    "wait_ms" to intProp("Maximum wait for output in ms (default 4000; returns earlier once output is unchanged for 0.5 s)")
                )
            )
        ),
        spec(
            "chat_list_sessions",
            "List saved chat sessions and folders in the app.",
            objSchema(
                mapOf(
                    "include_archived" to boolProp("Include archived sessions (default false)"),
                    "folder_id" to strProp("Optional folder ID filter")
                )
            )
        ),
        spec(
            "chat_search_history",
            "Search across titles and message contents in all past chat sessions.",
            objSchema(
                mapOf(
                    "query" to strProp("Search phrase"),
                    "limit" to intProp("Maximum matches (default 15)")
                ),
                listOf("query")
            )
        ),
        spec(
            "chat_read_session",
            "Read recent chat messages; message_id reads the original message, including folded tool output, with offset_char/limit_chars.",
            objSchema(
                mapOf(
                    "session_id" to strProp("Session ID from chat_list_sessions or chat_search_history"),
                    "limit_messages" to intProp("Number of recent messages to read (default 20)"),
                    "message_id" to strProp("Exact message ID to retrieve the original text"),
                    "offset_char" to intProp("Character offset in original text; default 0"),
                    "limit_chars" to intProp("Characters to read: 1..12000; default 12000")
                ),
                listOf("session_id")
            )
        ),
        spec(
            "chat_manage",
            "Organize chat sessions and folders (create session/folder, rename, pin/unpin, assign folder; non-destructive).",
            objSchema(
                mapOf(
                    "action" to strProp("create_session | rename_session | create_folder | assign_folder | pin | unpin"),
                    "session_id" to strProp("Session ID (defaults to current session)"),
                    "title" to strProp("New session or folder title"),
                    "folder_id" to strProp("Folder ID (for assign_folder / create_session)")
                ),
                listOf("action")
            )
        ),
        spec(
            "chat_export_markdown",
            "Export a chat session as Markdown (.md) into 'internal/_temp/exports/' (by default) and optionally attach it to chat.",
            objSchema(
                mapOf(
                    "session_id" to strProp("Session ID (defaults to current session)"),
                    "filename" to strProp("Optional .md path inside 'internal' (defaults to '_temp/exports/chat_<id>.md')"),
                    "attach_to_chat" to boolProp("Attach exported file to chat (default true)")
                )
            )
        ),
        spec(
            "context_compact",
            "Compact earlier conversation turns into compactedSummary to save tokens without deleting DB originals. Original messages and full tool results remain persisted in Room DB (readable via chat_read_session(message_id=...) or restorable via Undo compaction), the last 3 user turns stay pinned verbatim, and the post-compaction prefix stays KV-cache stable.",
            emptyObjSchema()
        ),
        spec(
            "app_navigate",
            "Switch the active app tab ONLY on an explicit user request. A direct text request from the user in chat (e.g. 'open terminal', 'go to settings') is sufficient; never call proactively without the user asking.",
            objSchema(
                mapOf("section" to strProp("chat | files | terminal | preview | settings")),
                listOf("section")
            )
        ),
        spec(
            "voice_speak",
            "Speak text aloud via the configured TTS engine, stop speech playback, or inspect current voice status.",
            objSchema(
                mapOf(
                    "action" to strProp("speak | stop | status"),
                    "text" to strProp("Text to speak aloud (when action='speak')")
                ),
                listOf("action")
            )
        ),
        spec(
            "agent_workspace_status",
            "Live real-time snapshot (never cached) of the entire isolated agent workspace in one call. Reads current file environments & '_temp/' paths, Termux bridge, terminal tabs, background command tasks, editor buffers, Agent Browser tabs & network log counts, preview server & proxy routes, session snapshots, MCP servers, and Window-Tag DOM status.",
            objSchema(
                mapOf(
                    "include_editor_content" to boolProp("Include short text snippets of open editor buffers (default false)")
                )
            )
        ),
        spec(
            "session_audit_log",
            "Chronological audit log of agent actions in the current session, persisted across app restarts. Built from persisted Room DB (TOOL calls, file rollback snapshots) and persisted background command_tasks.",
            objSchema(
                mapOf(
                    "limit" to intProp("Maximum audit entries to show (1..100, default 40)"),
                    "category" to strProp("all | files | commands | browser | codemode | local_ai | snapshots (default all)")
                )
            )
        )
    )

    suspend fun executeIfHandled(
        toolName: String,
        args: JsonObject,
        defaultEnv: WorkspaceEnvType,
        internalProject: String,
        sessionId: String,
        userConfirmed: Boolean = false
    ): ToolRunOutput? {
        fun str(key: String): String? = when (val v = args[key]) {
            is JsonPrimitive -> v.contentOrNull
            is JsonObject, is JsonArray -> v.toString()
            else -> null
        }
        fun int(key: String, def: Int): Int = (args[key] as? JsonPrimitive)?.intOrNull ?: def
        fun bool(key: String, def: Boolean): Boolean = (args[key] as? JsonPrimitive)?.booleanOrNull ?: def
        fun resolveEnv(): WorkspaceEnvType = str("target_env")?.let { WorkspaceEnvType.fromId(it) } ?: defaultEnv

        return when (toolName) {
            "schedule_manage" -> {
                val action = str("action")?.trim()?.lowercase().orEmpty()
                if (action.isEmpty()) {
                    ToolRunOutput(
                        "Missing required parameter: action for schedule_manage (expected: list | create | update | pause | enable | delete | run_now).",
                        isError = true
                    )
                } else if (action != "list" && !userConfirmed) {
                    ToolRunOutput("Owner confirmation required for schedule changes", isError = true)
                } else {
                    runCatching { onManageSchedule(sessionId, args) }.fold(
                        onSuccess = { ToolRunOutput(it) },
                        onFailure = { ToolRunOutput(it.message.orEmpty(), isError = true) }
                    )
                }
            }
            "file_info" -> {
                val path = str("path") ?: return ToolRunOutput("Missing required parameter: path", isError = true)
                workspaceManager.getFileInfo(resolveEnv(), path, internalProject, str("server")).fold(
                    onSuccess = { ToolRunOutput(it) },
                    onFailure = { ToolRunOutput("file_info error: ${it.message}", isError = true) }
                )
            }

            "file_move" -> {
                val src = str("source_path") ?: return ToolRunOutput("Missing required parameter: source_path", isError = true)
                val dst = str("target_path") ?: return ToolRunOutput("Missing required parameter: target_path", isError = true)
                workspaceManager.moveOrRenameFile(resolveEnv(), src, dst, internalProject, str("server")).fold(
                    onSuccess = { ToolRunOutput(it) },
                    onFailure = { ToolRunOutput("file_move error: ${it.message}", isError = true) }
                )
            }

            "snapshot_list" -> {
                val limit = int("limit", 20).coerceIn(1, 50)
                val includeDiff = bool("include_diff", false)
                val list = workspaceManager.listSessionSnapshots(sessionId, limit)
                if (list.isEmpty()) {
                    ToolRunOutput("No rollback snapshots have been created in this session yet.")
                } else {
                    val fmt = SimpleDateFormat("HH:mm:ss dd.MM", Locale.getDefault())
                    val text = buildString {
                        list.forEach { s ->
                            val state = if (s.restored) "[restored]" else "[ready]"
                            appendLine("- id=${s.id} | ${s.envType}:${s.filePath} | existedBefore=${s.fileExistedBefore} | ${fmt.format(Date(s.createdAt))} $state")
                            if (includeDiff && s.diffPreview.isNotBlank()) {
                                appendLine("```diff\n${s.diffPreview.take(900)}\n```")
                            }
                        }
                    }.trimEnd()
                    ToolRunOutput(text)
                }
            }

            "snapshot_restore" -> {
                val dryRun = bool("dry_run", false)
                val batchIds = parseStringListArg(args["snapshot_ids"])
                val singleId = str("snapshot_id")?.trim()?.takeIf { it.isNotEmpty() }
                val targetIds = if (batchIds.isNotEmpty()) batchIds else listOfNotNull(singleId)
                if (targetIds.isEmpty()) {
                    return ToolRunOutput("Missing required parameter: snapshot_id or snapshot_ids", isError = true)
                }
                val result = if (targetIds.size == 1) {
                    if (dryRun) {
                        workspaceManager.previewSnapshotRestore(targetIds.first(), internalProject)
                    } else {
                        workspaceManager.restoreSnapshot(targetIds.first(), internalProject, userConfirmed)
                    }
                } else {
                    workspaceManager.restoreSnapshotsBatch(targetIds, internalProject, userConfirmed, dryRun)
                }
                result.fold(
                    onSuccess = { ToolRunOutput(it) },
                    onFailure = { ToolRunOutput("snapshot_restore error: ${it.message}", isError = true) }
                )
            }

            "editor_open_file" -> {
                val path = str("path") ?: return ToolRunOutput("Missing required parameter: path", isError = true)
                val env = resolveEnv()
                val server = str("server")
                workspaceManager.readRawBytes(env, path, internalProject, server).fold(
                    onSuccess = { bytes ->
                        if (WorkspaceManager.looksBinaryBytes(bytes)) {
                            return ToolRunOutput("File '$path' is binary (${bytes.size} B) and cannot be opened as text.", isError = true)
                        }
                        val title = onOpenEditorTab(env, path, bytes.toString(Charsets.UTF_8), server)
                        ToolRunOutput("File '$title' (${env.id}:$path) opened in the background editor buffer (without switching the user's screen).")
                    },
                    onFailure = { ToolRunOutput("editor_open_file error: ${it.message}", isError = true) }
                )
            }

            "editor_list_tabs" -> {
                val includeContent = bool("include_content", false)
                val tabs = onListEditorTabs()
                if (tabs.isEmpty()) {
                    ToolRunOutput("No editor tabs are currently open.")
                } else {
                    val out = buildString {
                        tabs.forEach { t ->
                            val flags = listOfNotNull(
                                if (t.isActive) "ACTIVE" else null,
                                if (t.isDirty) "UNSAVED" else null
                            ).joinToString(", ")
                            appendLine("- [${t.id}] ${t.title} (${t.env.id}:${t.path}) ${if (flags.isNotBlank()) "[$flags]" else ""}")
                            if (includeContent) {
                                appendLine("```text\n${t.content.take(4000)}\n```")
                            }
                        }
                    }
                    ToolRunOutput(out.trimEnd())
                }
            }

            "preview_server_control" -> {
                val srv = localPreviewServer ?: return ToolRunOutput("Local preview server is unavailable", isError = true)
                val act = str("action")?.lowercase() ?: "status"
                fun formatProxies(): String {
                    val routes = srv.listProxyRoutes()
                    if (routes.isEmpty()) return "Proxy routes: none"
                    return "Proxy routes:\n" + routes.joinToString("\n") { r ->
                        "- ${r.prefix} -> ${r.targetBaseUrl}" + if (r.stripPrefix) " (strip_prefix=true)" else ""
                    }
                }
                when (act) {
                    "start" -> {
                        val proxyPrefix = str("proxy_prefix")?.trim()?.takeIf { it.isNotEmpty() }
                        val proxyTarget = str("proxy_target")?.trim()?.takeIf { it.isNotEmpty() }
                        if (proxyPrefix != null && proxyTarget != null) {
                            runCatching { srv.setProxyRoute(proxyPrefix, proxyTarget, bool("strip_prefix", false)) }
                                .onFailure { return ToolRunOutput("preview_server_control proxy error: ${it.message}", isError = true) }
                        }
                        val dir = workspaceManager.getInternalProjectDir(internalProject)
                        val port = srv.start(dir)
                        onPreviewPortChanged(port)
                        val url = "http://127.0.0.1:$port/"
                        if (bool("open_in_browser", true)) {
                            browserController?.navigate(url, enableAgentMode = false, waitFinishMs = 6000L)
                        }
                        ToolRunOutput("Local HTTP server started over ${dir.name}: $url\n${formatProxies()}")
                    }
                    "add_proxy" -> {
                        val proxyPrefix = str("proxy_prefix")
                            ?: return ToolRunOutput("Missing required parameter: proxy_prefix (e.g. '/api')", isError = true)
                        val proxyTarget = str("proxy_target")
                            ?: return ToolRunOutput("Missing required parameter: proxy_target (e.g. 'http://127.0.0.1:3000')", isError = true)
                        runCatching { srv.setProxyRoute(proxyPrefix, proxyTarget, bool("strip_prefix", false)) }.fold(
                            onSuccess = { route ->
                                val baseInfo = if (srv.port > 0) "http://127.0.0.1:${srv.port}${route.prefix}" else "(server currently stopped; call action='start')"
                                ToolRunOutput("Reverse proxy added: ${route.prefix} -> ${route.targetBaseUrl} (strip_prefix=${route.stripPrefix}). Endpoint: $baseInfo")
                            },
                            onFailure = { ToolRunOutput("add_proxy error: ${it.message}", isError = true) }
                        )
                    }
                    "remove_proxy" -> {
                        val proxyPrefix = str("proxy_prefix")
                            ?: return ToolRunOutput("Missing required parameter: proxy_prefix", isError = true)
                        val removed = runCatching { srv.removeProxyRoute(proxyPrefix) }.getOrDefault(false)
                        ToolRunOutput(
                            if (removed) "Removed reverse proxy route '$proxyPrefix'.\n${formatProxies()}"
                            else "Proxy route '$proxyPrefix' was not found.\n${formatProxies()}"
                        )
                    }
                    "clear_proxies" -> {
                        srv.clearProxyRoutes()
                        ToolRunOutput("Cleared all reverse proxy routes.")
                    }
                    "stop" -> {
                        srv.stop()
                        onPreviewPortChanged(0)
                        ToolRunOutput("Local HTTP preview server stopped.")
                    }
                    else -> {
                        val port = srv.port
                        ToolRunOutput(
                            (if (port > 0) "Local HTTP server is active: http://127.0.0.1:$port/"
                            else "Local HTTP server is stopped.") + "\n${formatProxies()}"
                        )
                    }
                }
            }

            "browser_agent_tabs" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val act = str("action")?.trim()?.lowercase()
                    ?: return ToolRunOutput("Missing required parameter: action for browser_agent_tabs", isError = true)
                val turboOpt = (args["turbo"] as? JsonPrimitive)?.booleanOrNull
                if (turboOpt != null) {
                    ctrl.setTurboMode(turboOpt)
                }
                when (act) {
                    "list", "status" -> ToolRunOutput(ctrl.listTabsSummary())

                    "open_parallel" -> {
                        val urlsList = parseStringListArg(args["urls"])
                            .ifEmpty { str("url")?.let { listOf(it) }.orEmpty() }
                        if (urlsList.isEmpty()) {
                            return ToolRunOutput("Pass a non-empty 'urls' array for action='open_parallel'", isError = true)
                        }
                        val tabIdsList = parseStringListArg(args["tab_ids"]).takeIf { it.isNotEmpty() }
                        val waitSec = int("wait_seconds", 15).coerceIn(1, 30)
                        val retInspect = bool("return_inspect", true)
                        val retMd = bool("return_markdown", false)
                        val maxPerTab = int("max_chars_per_tab", 3500)
                        ctrl.openParallelTabs(
                            urls = urlsList,
                            tabIds = tabIdsList,
                            waitFinishMs = waitSec * 1000L,
                            turbo = null,
                            includeInspect = retInspect,
                            includeMarkdown = retMd,
                            maxCharsPerTab = maxPerTab
                        ).fold(
                            onSuccess = { ToolRunOutput(it) },
                            onFailure = { ToolRunOutput("open_parallel error: ${it.message}", isError = true) }
                        )
                    }

                    "new", "open" -> {
                        val reqId = str("tab_id")
                        val initUrl = str("url")?.trim().orEmpty()
                        val createdId = ctrl.createOrSelectTab(requestedTabId = reqId, initialUrl = "", makeActive = true)
                        if (initUrl.isNotEmpty()) {
                            val waitSec = int("wait_seconds", 15).coerceIn(1, 30)
                            ctrl.navigate(
                                rawUrl = initUrl,
                                enableAgentMode = false,
                                waitFinishMs = waitSec * 1000L,
                                turbo = null,
                                includeInspect = bool("return_inspect", true),
                                includeMarkdown = bool("return_markdown", false),
                                maxChars = int("max_chars_per_tab", 5000),
                                tabId = createdId,
                                newTab = false
                            ).fold(
                                onSuccess = { ToolRunOutput(it) },
                                onFailure = { ToolRunOutput("Failed to open window [$createdId]: ${it.message}", isError = true) }
                            )
                        } else {
                            ToolRunOutput("Opened new background window [$createdId].\n${ctrl.listTabsSummary()}")
                        }
                    }

                    "switch", "select" -> {
                        val tid = str("tab_id") ?: return ToolRunOutput("Specify tab_id to switch windows", isError = true)
                        if (ctrl.switchAgentTab(tid)) {
                            ToolRunOutput("Switched active AI window to [$tid].\n${ctrl.listTabsSummary()}")
                        } else {
                            ToolRunOutput("Window '$tid' not found.\n${ctrl.listTabsSummary()}", isError = true)
                        }
                    }

                    "inspect_all" -> {
                        val maxPerTab = int("max_chars_per_tab", 3500)
                        ctrl.inspectAllTabs(format = "default", maxCharsPerTab = maxPerTab).fold(
                            onSuccess = { ToolRunOutput(it) },
                            onFailure = { ToolRunOutput("inspect_all error: ${it.message}", isError = true) }
                        )
                    }

                    "markdown_all" -> {
                        val maxPerTab = int("max_chars_per_tab", 4500)
                        ctrl.inspectAllTabs(format = "markdown", maxCharsPerTab = maxPerTab).fold(
                            onSuccess = { ToolRunOutput(it) },
                            onFailure = { ToolRunOutput("markdown_all error: ${it.message}", isError = true) }
                        )
                    }

                    "close" -> {
                        val tid = str("tab_id") ?: ctrl.activeAgentTabId.value
                        ctrl.closeAgentTab(tid).fold(
                            onSuccess = { ToolRunOutput("$it\n${ctrl.listTabsSummary()}") },
                            onFailure = { ToolRunOutput("Failed to close window: ${it.message}", isError = true) }
                        )
                    }

                    "close_others" -> {
                        val msg = ctrl.closeOtherAgentTabs(str("tab_id"))
                        ToolRunOutput("$msg\n${ctrl.listTabsSummary()}")
                    }

                    "close_all" -> {
                        val msg = ctrl.closeAllAgentTabs()
                        ToolRunOutput("$msg\n${ctrl.listTabsSummary()}")
                    }

                    "cookies_export" -> {
                        val fmt = str("format") ?: "json"
                        ctrl.exportCookies(
                            forAgent = true,
                            tabId = str("tab_id"),
                            urlOverride = str("url"),
                            format = fmt
                        ).fold(
                            onSuccess = { res ->
                                ToolRunOutput(
                                    "Exported ${res.count} cookie(s) [${res.format}] for tab [${res.tabId ?: "?"}] (${res.url}):\n" +
                                        "Note: ${res.sharedJarNote}\n\n${res.data}"
                                )
                            },
                            onFailure = { ToolRunOutput("cookies_export error: ${it.message}", isError = true) }
                        )
                    }

                    "cookies_import" -> {
                        val payload = str("cookies_data")
                            ?: return ToolRunOutput("Pass 'cookies_data' for action='cookies_import'", isError = true)
                        ctrl.importCookies(
                            rawData = payload,
                            forAgent = true,
                            tabId = str("tab_id"),
                            urlOverride = str("url"),
                            format = str("format") ?: "auto",
                            reloadTab = bool("reload", false)
                        ).fold(
                            onSuccess = { res ->
                                ToolRunOutput(
                                    "Imported ${res.importedCount} cookie(s) for domains [${res.domains.joinToString(", ")}] " +
                                        "(tab [${res.tabId ?: "?"}], reloaded=${res.reloaded})."
                                )
                            },
                            onFailure = { ToolRunOutput("cookies_import error: ${it.message}", isError = true) }
                        )
                    }

                    "cookies_clear" -> {
                        ctrl.clearCookies(
                            forAgent = true,
                            tabId = str("tab_id"),
                            urlOverride = str("url"),
                            clearAllDomains = bool("all_domains", false)
                        ).fold(
                            onSuccess = { ToolRunOutput(it) },
                            onFailure = { ToolRunOutput("cookies_clear error: ${it.message}", isError = true) }
                        )
                    }

                    else -> ToolRunOutput(
                        "Unknown browser_agent_tabs action: '$act'. Valid actions: open_parallel, list, new, switch, inspect_all, markdown_all, close, close_others, close_all, cookies_export, cookies_import, cookies_clear.",
                        isError = true
                    )
                }
            }

            "browser_agent_cookies" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val act = str("action")?.trim()?.lowercase()
                    ?: return ToolRunOutput("Missing required parameter: action (export | import | clear)", isError = true)
                val tabId = str("tab_id")
                val urlOverride = str("url")
                when (act) {
                    "export", "get", "list" -> {
                        val fmt = str("format") ?: "json"
                        val rawSavePath = str("save_to_path")?.trim()?.takeIf { it.isNotEmpty() }
                        val savePath = when {
                            rawSavePath == null -> null
                            rawSavePath.equals("auto", ignoreCase = true) ||
                                rawSavePath.equals("temp", ignoreCase = true) ||
                                rawSavePath.equals(WorkspaceManager.TEMP_ROOT_REL, ignoreCase = true) -> {
                                val ext = if (fmt.equals("netscape", ignoreCase = true)) "txt" else "json"
                                "${WorkspaceManager.TEMP_BROWSER_REL}/cookies_${System.currentTimeMillis()}.$ext"
                            }
                            else -> rawSavePath
                        }
                        ctrl.exportCookies(
                            forAgent = true,
                            tabId = tabId,
                            urlOverride = urlOverride,
                            format = fmt
                        ).fold(
                            onSuccess = { res ->
                                val savedNote = if (savePath != null) {
                                    workspaceManager.writeFile(
                                        env = resolveEnv(),
                                        path = savePath,
                                        content = res.data,
                                        sessionId = sessionId,
                                        messageId = "browser_cookies",
                                        saveSnapshot = false,
                                        internalProject = internalProject,
                                        sshServer = str("server")
                                    ).fold(
                                        onSuccess = { "\n[Saved cookies to: $savePath]" },
                                        onFailure = { "\n[Failed to save cookies to $savePath: ${it.message}]" }
                                    )
                                } else ""
                                ToolRunOutput(
                                    "Exported ${res.count} cookie(s) [${res.format}] for tab [${res.tabId ?: "?"}] (${res.url})\n" +
                                        "Note: ${res.sharedJarNote}$savedNote\n\n${res.data}"
                                )
                            },
                            onFailure = { ToolRunOutput("browser_agent_cookies export error: ${it.message}", isError = true) }
                        )
                    }

                    "import", "set" -> {
                        val loadPath = str("load_from_path")?.trim()?.takeIf { it.isNotEmpty() }
                        val rawPayload = str("cookies_data")?.takeIf { it.isNotBlank() } ?: if (loadPath != null) {
                            workspaceManager.readRawBytes(resolveEnv(), loadPath, internalProject, str("server")).fold(
                                onSuccess = { it.toString(Charsets.UTF_8) },
                                onFailure = {
                                    return ToolRunOutput("Failed to read load_from_path '$loadPath': ${it.message}", isError = true)
                                }
                            )
                        } else {
                            return ToolRunOutput("Provide 'cookies_data' or 'load_from_path' for action='import'", isError = true)
                        }
                        ctrl.importCookies(
                            rawData = rawPayload,
                            forAgent = true,
                            tabId = tabId,
                            urlOverride = urlOverride,
                            format = str("format") ?: "auto",
                            reloadTab = bool("reload", false)
                        ).fold(
                            onSuccess = { res ->
                                ToolRunOutput(
                                    "Imported ${res.importedCount} cookie(s) for domains [${res.domains.joinToString(", ")}] " +
                                        "(tab [${res.tabId ?: "?"}], reloaded=${res.reloaded})."
                                )
                            },
                            onFailure = { ToolRunOutput("browser_agent_cookies import error: ${it.message}", isError = true) }
                        )
                    }

                    "clear", "delete" -> {
                        ctrl.clearCookies(
                            forAgent = true,
                            tabId = tabId,
                            urlOverride = urlOverride,
                            clearAllDomains = bool("all_domains", false)
                        ).fold(
                            onSuccess = { ToolRunOutput(it) },
                            onFailure = { ToolRunOutput("browser_agent_cookies clear error: ${it.message}", isError = true) }
                        )
                    }

                    else -> ToolRunOutput(
                        "Unknown browser_agent_cookies action: '$act'. Valid actions: export, import, clear.",
                        isError = true
                    )
                }
            }

            "browser_agent_navigate" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val rawUrl = str("url") ?: return ToolRunOutput("Missing required parameter: url", isError = true)
                val waitSec = int("wait_seconds", 15).coerceIn(1, 30)
                val turboOpt = (args["turbo"] as? JsonPrimitive)?.booleanOrNull
                val retInspect = bool("return_inspect", false)
                val retMd = bool("return_markdown", false)
                val maxChars = int("max_chars", 6000)
                val tabId = str("tab_id")
                val newTab = bool("new_tab", false)
                ctrl.navigate(
                    rawUrl = rawUrl,
                    enableAgentMode = false,
                    waitFinishMs = waitSec * 1000L,
                    turbo = turboOpt,
                    includeInspect = retInspect,
                    includeMarkdown = retMd,
                    maxChars = maxChars,
                    tabId = tabId,
                    newTab = newTab
                ).fold(
                    onSuccess = { ToolRunOutput(it) },
                    onFailure = { ToolRunOutput("browser_agent_navigate error: ${it.message}", isError = true) }
                )
            }

            "browser_agent_inspect" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val maxChars = int("max_chars", 5500)
                val fmt = str("format") ?: "default"
                val tabId = str("tab_id")
                ctrl.inspect(maxChars, fmt, tabId = tabId).fold(
                    onSuccess = { ToolRunOutput(it) },
                    onFailure = { ToolRunOutput("browser_agent_inspect error: ${it.message}", isError = true) }
                )
            }

            "browser_agent_markdown" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val maxChars = int("max_chars", 18_000)
                val sel = str("selector")
                val withInteractive = bool("include_interactive", true)
                val rawSavePath = str("save_to_path")?.trim()?.takeIf { it.isNotEmpty() }
                val savePath = when {
                    rawSavePath == null -> null
                    rawSavePath.equals("auto", ignoreCase = true) ||
                        rawSavePath.equals("temp", ignoreCase = true) ||
                        rawSavePath.equals(WorkspaceManager.TEMP_ROOT_REL, ignoreCase = true) ->
                        "${WorkspaceManager.TEMP_SCRAPED_REL}/page_${System.currentTimeMillis()}.md"
                    else -> rawSavePath
                }
                val tabId = str("tab_id")
                ctrl.extractMarkdown(maxChars, sel, withInteractive, tabId = tabId).fold(
                    onSuccess = { md ->
                        val savedNote = if (savePath != null) {
                            workspaceManager.writeFile(
                                env = resolveEnv(),
                                path = savePath,
                                content = md,
                                sessionId = sessionId,
                                messageId = "browser_md",
                                saveSnapshot = false,
                                internalProject = internalProject,
                                sshServer = str("server")
                            ).fold(
                                onSuccess = { "\n\n[Saved to file: $savePath]" },
                                onFailure = { "\n\n[Failed to save to $savePath: ${it.message}]" }
                            )
                        } else ""
                        ToolRunOutput(md + savedNote)
                    },
                    onFailure = { ToolRunOutput("browser_agent_markdown error: ${it.message}", isError = true) }
                )
            }

            "browser_agent_act" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val actName = str("action") ?: return ToolRunOutput("Missing required parameter: action", isError = true)
                val idx = (args["element_index"] as? JsonPrimitive)?.intOrNull
                val defaultAutoInspect = actName.trim().lowercase() in setOf("click", "press_enter", "select")
                val autoInspect = bool("auto_inspect", defaultAutoInspect)
                val tabId = str("tab_id")
                ctrl.act(
                    action = actName,
                    selector = str("selector"),
                    elementIndex = idx,
                    textMatch = str("text"),
                    value = str("value"),
                    autoInspect = autoInspect,
                    tabId = tabId
                ).fold(
                    onSuccess = { ToolRunOutput(it) },
                    onFailure = { ToolRunOutput("browser_agent_act error: ${it.message}", isError = true) }
                )
            }

            "browser_agent_batch" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val stepsArr = args["steps"] as? JsonArray
                    ?: return ToolRunOutput("Missing required parameter: steps array", isError = true)
                val parsedSteps = parseBrowserBatchSteps(stepsArr)
                if (parsedSteps.isEmpty()) {
                    return ToolRunOutput("Parameter 'steps' is empty or contains no valid actions", isError = true)
                }
                val turboOpt = (args["turbo"] as? JsonPrimitive)?.booleanOrNull
                val stopOnErr = bool("stop_on_error", true)
                val retInspect = bool("return_inspect", true)
                val retMd = bool("return_markdown", false)
                val maxChars = int("max_chars", 8000)
                val tabId = str("tab_id")

                ctrl.executeBatch(
                    steps = parsedSteps,
                    turbo = turboOpt,
                    stopOnError = stopOnErr,
                    returnInspect = retInspect,
                    returnMarkdown = retMd,
                    maxChars = maxChars,
                    tabId = tabId,
                    screenshotFileResolver = { rawName ->
                        val clean = (rawName?.trim()?.ifBlank { null } ?: "browser_${System.currentTimeMillis()}.png")
                            .substringAfterLast('/').substringAfterLast('\\').replace("..", "_")
                            .ifBlank { "browser_${System.currentTimeMillis()}.png" }
                        File(workspaceManager.tempBrowserDir(internalProject), clean)
                    }
                ).fold(
                    onSuccess = { outcome ->
                        val atts = outcome.capturedFiles
                            .filter { (file, attach) -> attach && file.exists() }
                            .map { (file, _) -> workspaceManager.buildAttachmentFromLocalFile(file, isFromAssistant = true) }
                        val limit = com.forgemind.app.web.AgentBrowserController.BATCH_STEP_LIMIT
                        val cutNote = if (parsedSteps.size > limit) {
                            "\n\n[НЕ ВЫПОЛНЕНО: выполнено $limit из ${parsedSteps.size} шагов (лимит пакета $limit). Продолжи со шага ${limit + 1} следующим вызовом browser_agent_batch.]"
                        } else ""
                        ToolRunOutput(
                            text = outcome.summaryText + cutNote,
                            isError = outcome.hadError && stopOnErr,
                            outgoingAttachments = atts
                        )
                    },
                    onFailure = { ToolRunOutput("browser_agent_batch error: ${it.message}", isError = true) }
                )
            }

            "browser_agent_eval_js" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val script = str("script") ?: return ToolRunOutput("Missing required parameter: script", isError = true)
                val tabId = str("tab_id")
                ctrl.evalJs(script, tabId = tabId).fold(
                    onSuccess = { ToolRunOutput(it.take(16_000)) },
                    onFailure = { ToolRunOutput("browser_agent_eval_js error: ${it.message}", isError = true) }
                )
            }

            "browser_agent_screenshot" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val rawName = (str("filename")?.trim()?.ifBlank { null }
                    ?: "browser_${System.currentTimeMillis()}.png")
                val safeName = rawName.substringAfterLast('/').substringAfterLast('\\').replace("..", "_")
                    .ifBlank { "browser_${System.currentTimeMillis()}.png" }
                val outFile = File(workspaceManager.tempBrowserDir(internalProject), safeName)
                val tabId = str("tab_id")
                ctrl.captureScreenshot(outFile, tabId = tabId).fold(
                    onSuccess = { saved ->
                        val attach = bool("attach_to_chat", true)
                        val atts = if (attach) listOf(workspaceManager.buildAttachmentFromLocalFile(saved, isFromAssistant = true)) else emptyList()
                        ToolRunOutput(
                            text = "Agent Browser [${tabId ?: ctrl.activeAgentTabId.value}] screenshot saved to '${WorkspaceManager.TEMP_BROWSER_REL}/${saved.name}' (${saved.length()} bytes)" +
                                if (attach) " and attached to chat." else ".",
                            outgoingAttachments = atts
                        )
                    },
                    onFailure = { ToolRunOutput("browser_agent_screenshot error: ${it.message}", isError = true) }
                )
            }

            "browser_agent_mode" -> {
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                when (str("action")?.lowercase() ?: "status") {
                    "home", "reset" -> {
                        val tid = str("tab_id")
                        ctrl.resetAgentBrowser(tid)
                        ToolRunOutput("Background Agent Browser window [${tid ?: ctrl.activeAgentTabId.value}] reset to start page (user's Regular Browser was not touched).")
                    }
                    "turbo_on" -> {
                        ctrl.setTurboMode(true)
                        ToolRunOutput("⚡ Agent Browser shared Turbo mode ENABLED (visible ⚡ Turbo badge is now shown to the user: ad/tracker/font/heavy-media blocking, 0ms CSS transitions, and early DOM-ready return).")
                    }
                    "turbo_off" -> {
                        ctrl.setTurboMode(false)
                        ToolRunOutput("Agent Browser shared Turbo mode DISABLED (⚡ Turbo badge hidden; full fonts, images, and media loading restored).")
                    }
                    "logs" -> {
                        val logs = ctrl.actionLog.value.takeLast(35)
                        ToolRunOutput(
                            if (logs.isEmpty()) "Agent Browser action log is empty."
                            else logs.joinToString("\n")
                        )
                    }
                    "network" -> {
                        val tid = str("tab_id")
                        val filter = str("filter")
                        val limit = int("limit", 60).coerceIn(1, 200)
                        val onlyErrors = bool("only_errors", false)
                        val clear = bool("clear", false)
                        ToolRunOutput(
                            ctrl.getNetworkLog(
                                tabId = tid,
                                filter = filter,
                                limit = limit,
                                onlyErrorsOrBlocked = onlyErrors,
                                clear = clear
                            )
                        )
                    }
                    else -> {
                        ToolRunOutput(
                            "User view mode: ${if (ctrl.agentModeEnabled.value) "Watching Agent (Live)" else "In Regular Browser"}\n" +
                                "Shared high-speed mode (⚡ Turbo): ${if (ctrl.turboModeEnabled.value) "ON (⚡ Turbo badge visible to user)" else "off"}\n" +
                                "Captured network requests across tabs: ${ctrl.totalNetworkLogCount()}\n" +
                                "${ctrl.listTabsSummary()}\n" +
                                "Last agent action: ${ctrl.lastActionBanner.value ?: "none"}"
                        )
                    }
                }
            }

            "terminal_list_tabs" -> {
                val tm = terminalManager ?: return ToolRunOutput("Terminal manager is unavailable", isError = true)
                val tabs = tm.tabs.value
                val aiState = tm.aiTerminalState.value
                val tailChars = int("tail_chars", 3500).coerceIn(200, 12_000)
                val activeId = tm.activeTabId.value
                val shownId = str("tab_id")?.takeIf { id -> tabs.any { it.id == id } } ?: activeId
                val text = buildString {
                    appendLine("=== [AI EMBEDDED PHYSICAL SHELL] (id=embedded, route=Android app UID, alive=${aiState.isAlive}, pid=${aiState.pid ?: "?"}, cwd=${aiState.workDir}, running=${aiState.isRunningCommand}) ===")
                    appendLine("terminal_send(tab_id=\"embedded\", command=...) executes here; this is separate from the default Termux command route. Control-key input requires a real interactive tab.")
                    if (aiState.outputLog.isNotBlank()) {
                        appendLine(aiState.outputLog.takeLast(minOf(tailChars, 2500)))
                    }
                    if (tabs.isEmpty()) {
                        appendLine("No manual terminal tabs are open yet (use terminal_open_tab to open one).")
                    } else {
                        tabs.forEach { t ->
                            val marker = if (t.id == activeId) " [ACTIVE]" else ""
                            appendLine("=== ${t.title} (id=${t.id}, mode=${t.mode.name}, alive=${t.isAlive}, dir=${t.workDir})$marker ===")
                            if (t.id == shownId || tabs.size == 1) {
                                appendLine(terminalSnapshot(tm, t.id).takeLast(tailChars))
                            } else {
                                appendLine("(output hidden: terminal_list_tabs(tab_id=\"${t.id}\"))")
                            }
                        }
                    }
                }
                ToolRunOutput(text.trimEnd())
            }

            "terminal_open_tab" -> {
                val tm = terminalManager ?: return ToolRunOutput("Terminal manager is unavailable", isError = true)
                val defaultMode = when {
                    defaultEnv == WorkspaceEnvType.TERMUX_SSH ->
                        if (termuxBridge.isLocalSshTarget(str("server")) && termuxBridge.hasDirectTerminal()) "termux" else "ssh"
                    termuxBridge.hasUnifiedTermux() ||
                        (termuxBridge.remote.installed() && termuxBridge.remote.available(forCommands = true)) -> "termux"
                    else -> "local"
                }
                val modeStr = str("mode")?.lowercase() ?: defaultMode
                if (modeStr !in setOf("termux", "local", "ssh")) {
                    return ToolRunOutput("Unknown terminal mode '$modeStr'; use termux, local or ssh.", isError = true)
                }
                val title = str("title")
                val tabId = if (modeStr == "termux") {
                    tm.openManagedTermux(newSession = true)
                } else if (modeStr == "ssh") {
                    val hint = str("server")
                    val profiles = termuxBridge.getAllProfiles()
                    val profile = if (!hint.isNullOrBlank()) {
                        profiles.firstOrNull {
                            it.id.equals(hint, ignoreCase = true) || it.name.equals(hint, ignoreCase = true)
                        } ?: return ToolRunOutput("SSH profile '$hint' was not found among configured profiles.", isError = true)
                    } else {
                        termuxBridge.activeProfile
                    }
                    tm.openSshTerminal(profile, title ?: profile.name)
                } else {
                    val dir = workspaceManager.getInternalProjectDir(internalProject)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        tm.openLocalShell(dir, title ?: "Local Shell")
                    }
                }
                delay(350)
                ToolRunOutput("Opened background terminal tab id=$tabId (mode=$modeStr).")
            }

            "terminal_send" -> {
                val tm = terminalManager ?: return ToolRunOutput("Terminal manager is unavailable", isError = true)
                val tabId = str("tab_id") ?: tm.activeTabId.value ?: tm.tabs.value.lastOrNull()?.id
                    ?: return ToolRunOutput("No terminal tab is open — call terminal_open_tab first.", isError = true)
                val signal = str("signal")?.lowercase()
                val cmd = str("command")
                val maxWaitMs = int("wait_ms", 4000).coerceIn(100, 30_000)
                if (tabId == "embedded") {
                    if (signal == "clear") {
                        tm.clearAiTerminalLog()
                        return ToolRunOutput("Cleared the embedded shell log.")
                    }
                    if (signal != null) {
                        return ToolRunOutput("Control keys require an interactive tab. Open one with terminal_open_tab(mode=\"local\") or use run_command for a tracked command.", isError = true)
                    }
                    val command = cmd?.takeIf { it.isNotBlank() }
                        ?: return ToolRunOutput("Missing non-empty command", isError = true)
                    val result = tm.embeddedAiShell.execute(command, sourceTag = "terminal_send embedded")
                    return ToolRunOutput(
                        "Route: Embedded Android shell (app UID)\nWorkdir: ${result.workDir}\nExit Code: ${result.exitCode}" +
                            (if (result.timedOut) " (TIMEOUT)" else "") + "\n" + result.stdout.takeLast(6000),
                        isError = result.timedOut || result.exitCode != 0
                    )
                }
                val target = tm.tabs.value.firstOrNull { it.id == tabId }
                    ?: return ToolRunOutput("Terminal tab '$tabId' does not exist; call terminal_list_tabs for current IDs. No input was sent.", isError = true)
                if (!target.isAlive) return ToolRunOutput("Terminal tab '$tabId' has exited. No input was sent.", isError = true)
                if (signal != null && signal !in setOf("ctrl_c", "tab", "esc", "clear")) {
                    return ToolRunOutput("Unknown terminal signal '$signal'. No input was sent.", isError = true)
                }
                val before = terminalSnapshot(tm, tabId)

                when (signal) {
                    "ctrl_c" -> tm.sendCtrlC(tabId)
                    "tab" -> tm.sendTab(tabId)
                    "esc" -> tm.sendEsc(tabId)
                    "clear" -> tm.clearOutput(tabId)
                    else -> {
                        val c = cmd ?: return ToolRunOutput("Specify either command or signal", isError = true)
                        tm.sendLine(tabId, c)
                    }
                }
                // Wait until the output stops changing (or the limit), then return only what is new.
                val started = System.currentTimeMillis()
                var last = terminalSnapshot(tm, tabId)
                var lastChange = started
                while (System.currentTimeMillis() - started < maxWaitMs) {
                    delay(100)
                    val now = System.currentTimeMillis()
                    val current = terminalSnapshot(tm, tabId)
                    if (current != last) {
                        last = current
                        lastChange = now
                    } else if (last != before && now - lastChange >= 500 && now - started >= 300) break
                }
                val settled = last != before && System.currentTimeMillis() - lastChange >= 500
                val waited = System.currentTimeMillis() - started
                val updated = tm.tabs.value.firstOrNull { it.id == tabId }
                val closedErr = updated != null && !updated.isAlive && signal == null
                val fresh = if (last.startsWith(before)) last.substring(before.length) else last
                ToolRunOutput(
                    text = "[tab $tabId · waited $waited ms · " +
                        (if (last == before) "no output observed; completion unknown, inspect this tab before retrying"
                        else if (settled) "output settled; this is not an exit-code confirmation"
                        else "output still changing; call terminal_list_tabs(tab_id=\"$tabId\") later") + "]\n" +
                        fresh.takeLast(6000).ifBlank { "(no new output observed; command completion is not confirmed, do not replay automatically)" },
                    isError = closedErr
                )
            }

            "chat_list_sessions" -> {
                val database = db ?: return ToolRunOutput("Database is unavailable", isError = true)
                val includeArchived = bool("include_archived", false)
                val folderFilter = str("folder_id")
                val folders = database.folderDao().getAll().associateBy { it.id }
                val allSessions = database.sessionDao().getAll()
                    .filter { includeArchived || !it.isArchived }
                    .filter { folderFilter == null || it.folderId == folderFilter }
                val out = buildString {
                    if (folders.isNotEmpty()) {
                        appendLine("Folders:")
                        folders.values.forEach { appendLine("  - ${it.name} (id=${it.id})") }
                    }
                    appendLine("Sessions (${allSessions.size}):")
                    val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
                    allSessions.take(40).forEach { s ->
                        val curTag = if (s.id == sessionId) " [CURRENT]" else ""
                        val pinTag = if (s.isPinned) " [PINNED]" else ""
                        val fName = s.folderId?.let { folders[it]?.name }?.let { " | folder=$it" }.orEmpty()
                        appendLine("- id=${s.id} | \"${s.title}\" | env=${s.workspaceEnv}$fName | upd=${fmt.format(Date(s.updatedAt))}$curTag$pinTag")
                    }
                }
                ToolRunOutput(out.trimEnd())
            }

            "chat_search_history" -> {
                val database = db ?: return ToolRunOutput("Database is unavailable", isError = true)
                val query = str("query")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return ToolRunOutput("Missing required parameter: query", isError = true)
                val limit = int("limit", 15).coerceIn(1, 40)
                val sessionsById = database.sessionDao().getAll().associateBy { it.id }
                val msgs = database.messageDao().searchMessages(query, limit)
                if (msgs.isEmpty()) {
                    ToolRunOutput("No matches found in chat history for \"$query\".")
                } else {
                    val out = msgs.joinToString("\n\n") { m ->
                        val sTitle = sessionsById[m.sessionId]?.title ?: m.sessionId
                        val snippet = m.content.replace('\n', ' ').trim().take(240)
                        "[session: \"$sTitle\", session_id=${m.sessionId}] (${m.role}): $snippet"
                    }
                    ToolRunOutput(out)
                }
            }

            "chat_read_session" -> {
                val database = db ?: return ToolRunOutput("Database is unavailable", isError = true)
                val sid = str("session_id") ?: return ToolRunOutput("Missing required parameter: session_id", isError = true)
                val limit = int("limit_messages", 20).coerceIn(1, 60)
                val s = database.sessionDao().getById(sid)
                    ?: return ToolRunOutput("Chat session '$sid' not found", isError = true)
                val messageId = str("message_id")?.takeIf { it.isNotBlank() }
                if (messageId != null) {
                    val message = database.messageDao().getMessage(sid, messageId)
                        ?: return ToolRunOutput("Сообщение не найдено в указанном чате", isError = true)
                    val offset = int("offset_char", 0).coerceIn(0, message.content.length)
                    val count = int("limit_chars", 12000).coerceIn(1, 12000)
                    val end = (offset.toLong() + count).coerceAtMost(message.content.length.toLong()).toInt()
                    return ToolRunOutput("message_id=$messageId; role=${message.role}; chars=${message.content.length}; offset=$offset; next_offset=${if (end < message.content.length) end.toString() else "none"}\n" + message.content.substring(offset, end))
                }
                val msgs = database.messageDao().getForSession(sid)
                    .filter { it.role != LlmRole.SYSTEM.name }
                    .takeLast(limit)
                val out = buildString {
                    appendLine("Session \"${s.title}\" (env=${s.workspaceEnv}, messages=${msgs.size}):")
                    if (s.compactedSummary.isNotBlank()) {
                        appendLine("[Summary]: ${s.compactedSummary.take(800)}\n")
                    }
                    msgs.forEach { m ->
                        val body = if (m.role == LlmRole.TOOL.name) m.content.take(400) else m.content.take(1500)
                        appendLine("${m.role}: $body")
                    }
                }
                ToolRunOutput(out.trimEnd())
            }

            "chat_manage" -> {
                val database = db ?: return ToolRunOutput("Database is unavailable", isError = true)
                val act = str("action")?.lowercase() ?: return ToolRunOutput("Missing required parameter: action", isError = true)
                val targetSid = str("session_id") ?: sessionId
                when (act) {
                    "create_folder" -> {
                        val name = str("title")?.trim()?.takeIf { it.isNotEmpty() }
                            ?: return ToolRunOutput("Specify title for the folder", isError = true)
                        val folder = ChatFolderEntity(id = UUID.randomUUID().toString(), name = name)
                        database.folderDao().upsert(folder)
                        ToolRunOutput("Folder \"$name\" created (folder_id=${folder.id}).")
                    }
                    "create_session" -> {
                        val title = str("title")?.trim()?.ifBlank { "New Chat" } ?: "New Chat"
                        val folderId = str("folder_id")
                        val cur = database.sessionDao().getById(sessionId)
                        val newSess = ChatSessionEntity(
                            id = UUID.randomUUID().toString(),
                            title = title,
                            folderId = folderId,
                            providerId = cur?.providerId ?: settingsRepo?.activeProviderId?.value ?: "openrouter",
                            modelId = cur?.modelId ?: ""
                        )
                        database.sessionDao().upsert(newSess)
                        ToolRunOutput("Created session \"$title\" (session_id=${newSess.id}).")
                    }
                    "rename_session" -> {
                        val title = str("title")?.trim()?.takeIf { it.isNotEmpty() }
                            ?: return ToolRunOutput("Specify title", isError = true)
                        database.sessionDao().updateTitle(targetSid, title)
                        ToolRunOutput("Session $targetSid renamed to \"$title\".")
                    }
                    "assign_folder" -> {
                        val s = database.sessionDao().getById(targetSid)
                            ?: return ToolRunOutput("Session '$targetSid' not found", isError = true)
                        val fid = str("folder_id")?.takeIf { it.isNotBlank() }
                        database.sessionDao().upsert(s.copy(folderId = fid, updatedAt = System.currentTimeMillis()))
                        ToolRunOutput("Session \"${s.title}\" moved to folder ${fid ?: "unassigned"}.")
                    }
                    "pin", "unpin" -> {
                        database.sessionDao().setPinned(targetSid, act == "pin")
                        ToolRunOutput(if (act == "pin") "Session $targetSid pinned." else "Session $targetSid unpinned.")
                    }
                    else -> ToolRunOutput("Unknown chat_manage action: $act", isError = true)
                }
            }

            "chat_export_markdown" -> {
                val database = db ?: return ToolRunOutput("Database is unavailable", isError = true)
                val am = archiveManager ?: return ToolRunOutput("ArchiveManager is unavailable", isError = true)
                val sid = str("session_id") ?: sessionId
                val s = database.sessionDao().getById(sid)
                    ?: return ToolRunOutput("Session '$sid' not found", isError = true)
                val msgs = database.messageDao().getForSession(sid)
                val md = am.exportSessionToMarkdown(s, msgs)
                val safeName = (str("filename")?.trim()?.ifBlank { null }
                    ?: "${WorkspaceManager.TEMP_EXPORTS_REL}/chat_${s.id.take(8)}.md")
                    .replace("..", "_")
                workspaceManager.writeFile(
                    env = WorkspaceEnvType.INTERNAL,
                    path = safeName,
                    content = md,
                    saveSnapshot = false,
                    internalProject = internalProject
                ).fold(
                    onSuccess = {
                        val attach = bool("attach_to_chat", true)
                        val atts = if (attach) {
                            listOfNotNull(
                                workspaceManager.prepareAssistantOutgoingFile(
                                    WorkspaceEnvType.INTERNAL, safeName, internalProject
                                ).getOrNull()
                            )
                        } else emptyList()
                        ToolRunOutput(
                            text = "Session \"${s.title}\" exported to $safeName (${md.length} chars).",
                            outgoingAttachments = atts
                        )
                    },
                    onFailure = { ToolRunOutput("Export error: ${it.message}", isError = true) }
                )
            }

            "context_compact" -> {
                onCompactContext(sessionId).fold(
                    onSuccess = { ToolRunOutput(it) },
                    onFailure = { ToolRunOutput("Failed to compact context: ${it.message}", isError = true) }
                )
            }

            "app_navigate" -> {
                val sec = str("section") ?: return ToolRunOutput("Missing required parameter: section", isError = true)
                if (onNavigateSection(sec)) {
                    ToolRunOutput("Switched active screen to tab '$sec'.")
                } else {
                    ToolRunOutput("Unknown tab '$sec'. Valid sections: chat, files, terminal, preview, settings.", isError = true)
                }
            }

            "voice_speak" -> {
                val tts = ttsManager ?: return ToolRunOutput("TTS is unavailable", isError = true)
                val v = settingsRepo?.voiceSettings?.value
                    ?: return ToolRunOutput("Voice settings are unavailable", isError = true)
                when (str("action")?.lowercase() ?: "status") {
                    "speak" -> {
                        val txt = str("text")?.trim()?.takeIf { it.isNotEmpty() }
                            ?: return ToolRunOutput("Specify text to speak", isError = true)
                        tts.speak(null, txt, v)
                        ToolRunOutput("Started TTS playback (${txt.length} chars, engine: ${v.ttsProvider.label}).")
                    }
                    "stop" -> {
                        tts.stop()
                        ToolRunOutput("Stopped TTS playback.")
                    }
                    else -> {
                        ToolRunOutput(
                            "TTS status: speaking=${tts.isSpeaking.value}, engine=${v.ttsProvider.label}, " +
                                "speed=${v.ttsSpeed}x, autoSpeak=${v.autoSpeakReplies}, " +
                                "STT=${v.sttProvider.label} (autoFallback=${v.sttAutoFallback})"
                        )
                    }
                }
            }

            "agent_workspace_status" -> {
                val includeEditorContent = bool("include_editor_content", false)
                val internalDir = workspaceManager.getInternalProjectDir(internalProject).absolutePath
                val bridgeReady = termuxBridge.isTermuxInstalled() && termuxBridge.remote.installed() && termuxBridge.remote.available(forCommands = true)
                val tabs = onListEditorTabs()
                val snapshots = workspaceManager.listSessionSnapshots(sessionId, 8)
                val savedTasks = runCatching { summarizeCommandTasks(10) }.getOrDefault(emptyList())
                val mcpServers = runCatching { mcpManager?.getAllServers().orEmpty() }.getOrDefault(emptyList())
                val a11yActive = com.forgemind.app.accessibility.ForgeAccessibilityService.ensureConnectedOrSelfHeal() != null
                val out = buildString {
                    appendLine("=== UNIFIED AGENT WORKSPACE STATUS ===")
                    appendLine("Environments: default=${defaultEnv.id}, internal=$internalDir, temp_folder=$internalDir/${WorkspaceManager.TEMP_ROOT_REL} (browser/scraped/images/downloads/exports), device_storage=${if (workspaceManager.hasFullDeviceStorageAccess()) "full" else "limited"}, saf=${if (workspaceManager.safRootUri != null) "selected" else "not_selected"}, termux_bridge=${if (bridgeReady) "connected" else "off"}")
                    termuxPackageInventory?.let { inv ->
                        appendLine("Termux packages snapshot: ${inv.formatStatusLine(internalProject)}")
                    }
                    appendLine("Window-Tag DOM (Accessibility): ${if (a11yActive) "ACTIVE (ForgeMind windows hidden by default via include_self=false)" else "OFF"}")
                    appendLine()
                    appendLine("-- Terminal & Background Tasks --")
                    val tm = terminalManager
                    if (tm != null) {
                        val ai = tm.aiTerminalState.value
                        appendLine("Embedded AI shell: alive=${ai.isAlive}, pid=${ai.pid ?: "?"}, cwd=${ai.workDir}, running=${ai.isRunningCommand}")
                        val tTabs = tm.tabs.value
                        if (tTabs.isEmpty()) {
                            appendLine("Interactive terminal tabs: none")
                        } else {
                            tTabs.forEach { t ->
                                val act = if (t.id == tm.activeTabId.value) " *ACTIVE*" else ""
                                appendLine("  - [${t.id}$act] ${t.title} (${t.mode.name}, alive=${t.isAlive}, dir=${t.workDir})")
                            }
                        }
                    } else {
                        appendLine("Terminal manager: unavailable")
                    }
                    if (savedTasks.isEmpty()) {
                        appendLine("Saved async command tasks: none")
                    } else {
                        appendLine("Saved async command tasks (${savedTasks.size}):")
                        savedTasks.forEach { appendLine("  - $it") }
                    }
                    appendLine()
                    appendLine("-- Background Code Editor (${tabs.size} tabs) --")
                    if (tabs.isEmpty()) {
                        appendLine("No editor tabs open.")
                    } else {
                        tabs.forEach { t ->
                            val flags = listOfNotNull(if (t.isActive) "ACTIVE" else null, if (t.isDirty) "UNSAVED" else null).joinToString(",")
                            appendLine("  - [${t.id}] ${t.title} (${t.env.id}:${t.path}) ${if (flags.isNotBlank()) "[$flags]" else ""}")
                            if (includeEditorContent) {
                                appendLine("    preview: ${t.content.take(300).replace('\n', ' ')}")
                            }
                        }
                    }
                    appendLine()
                    appendLine("-- Agent Browser --")
                    val ctrl = browserController
                    if (ctrl != null) {
                        appendLine(ctrl.listTabsSummary())
                        appendLine("Captured network log entries across tabs: ${ctrl.totalNetworkLogCount()}")
                    } else {
                        appendLine("Browser controller: unavailable")
                    }
                    appendLine()
                    appendLine("-- Local HTTP Preview Server --")
                    val srv = localPreviewServer
                    if (srv != null && srv.port > 0) {
                        appendLine("Active: http://127.0.0.1:${srv.port}/")
                    } else {
                        appendLine("Stopped")
                    }
                    val proxies = srv?.listProxyRoutes().orEmpty()
                    if (proxies.isNotEmpty()) {
                        proxies.forEach { r -> appendLine("  proxy: ${r.prefix} -> ${r.targetBaseUrl} (strip_prefix=${r.stripPrefix})") }
                    }
                    appendLine()
                    appendLine("-- Session Snapshots (recent ${snapshots.size}) --")
                    if (snapshots.isEmpty()) {
                        appendLine("None in this session.")
                    } else {
                        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                        snapshots.forEach { s ->
                            val st = if (s.restored) "restored" else "ready"
                            appendLine("  - id=${s.id} | ${s.envType}:${s.filePath} | ${fmt.format(Date(s.createdAt))} [$st]")
                        }
                    }
                    appendLine()
                    appendLine("-- Connected MCP Servers (${mcpServers.size}) --")
                    if (mcpServers.isEmpty()) {
                        appendLine("None configured.")
                    } else {
                        mcpServers.forEach { s ->
                            val st = when {
                                !s.enabled -> "disabled"
                                !s.lastError.isNullOrBlank() -> "error: ${s.lastError.take(60)}"
                                else -> "enabled"
                            }
                            appendLine("  - ${s.name} (id=${s.id}, transport=${s.transport}, $st)")
                        }
                    }
                }.trimEnd()
                ToolRunOutput(out)
            }

            "session_audit_log" -> {
                val limit = int("limit", 40).coerceIn(1, 100)
                val category = (str("category") ?: "all").trim().lowercase()
                val fmt = SimpleDateFormat("HH:mm:ss dd.MM", Locale.getDefault())
                val events = mutableListOf<Pair<Long, String>>()

                val database = db
                if (database != null && category in setOf("all", "files", "commands", "browser", "codemode", "local_ai")) {
                    val msgs = database.messageDao().getForSession(sessionId)
                    for (m in msgs) {
                        if (m.role != LlmRole.TOOL.name) continue
                        val tool = m.toolName.orEmpty().ifBlank { "tool" }
                        val cat = classifyAuditTool(tool)
                        if (category != "all" && cat != category) continue
                        val status = if (m.isError) "ERR" else "OK"
                        val snippet = formatAuditSnippet(tool, m.content)
                        events += m.createdAt to "[${fmt.format(Date(m.createdAt))}] [$cat/$status] $tool -> $snippet"
                    }
                }
                if (category in setOf("all", "snapshots", "files")) {
                    val snaps = workspaceManager.listSessionSnapshots(sessionId, limit)
                    for (s in snaps) {
                        val st = if (s.restored) "restored" else "ready"
                        events += s.createdAt to "[${fmt.format(Date(s.createdAt))}] [snapshot/$st] id=${s.id} ${s.envType}:${s.filePath} (existedBefore=${s.fileExistedBefore})"
                    }
                }
                if (category in setOf("all", "commands")) {
                    val tasks = runCatching { summarizeCommandTasks(15) }.getOrDefault(emptyList())
                    if (tasks.isNotEmpty()) {
                        events += Long.MAX_VALUE to "Saved async command tasks:\n" + tasks.joinToString("\n") { "  - $it" }
                    }
                }
                val sorted = events.sortedBy { it.first }.takeLast(limit)
                if (sorted.isEmpty()) {
                    ToolRunOutput("Session audit log is empty for category='$category'.")
                } else {
                    ToolRunOutput(
                        "=== SESSION AUDIT LOG (category=$category, entries=${sorted.size}) ===\n" +
                            sorted.joinToString("\n") { it.second }
                    )
                }
            }

            else -> null
        }
    }

    private fun spec(name: String, description: String, schema: JsonObject) =
        LlmToolSpec(name = name, description = description, parametersSchema = schema)

    private fun emptyObjSchema(): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("object"))
        put("properties", buildJsonObject {})
    }

    private fun objSchema(props: Map<String, JsonObject>, required: List<String> = emptyList()): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("properties", buildJsonObject {
                props.forEach { (k, v) -> put(k, v) }
            })
            if (required.isNotEmpty()) {
                put("required", buildJsonArray {
                    required.forEach { add(JsonPrimitive(it)) }
                })
            }
        }

    private fun strProp(desc: String): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("string"))
        put("description", JsonPrimitive(desc))
    }

    private fun intProp(desc: String): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("integer"))
        put("description", JsonPrimitive(desc))
    }

    private fun boolProp(desc: String): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("boolean"))
        put("description", JsonPrimitive(desc))
    }

    private fun strArrayProp(desc: String): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("array"))
        put("description", JsonPrimitive(desc))
        put("items", buildJsonObject { put("type", JsonPrimitive("string")) })
    }

    private fun envProp(): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("string"))
        put("enum", buildJsonArray {
            add(JsonPrimitive("internal"))
            add(JsonPrimitive("device_storage"))
            add(JsonPrimitive("termux_ssh"))
            add(JsonPrimitive("saf"))
        })
        put(
            "description",
            JsonPrimitive("Target environment: 'internal' (AI Home sandbox), 'device_storage' (Phone Storage), 'termux_ssh' (Linux/SSH), or 'saf' (Android SAF folder). Defaults to the session's active environment.")
        )
    }

    companion object {
        internal fun classifyAuditTool(tool: String): String = when {
            tool.startsWith("codemode_") -> "codemode"
            tool.startsWith("local_") -> "local_ai"
            tool.startsWith("file_") || tool.startsWith("archive_") || tool.startsWith("snapshot_") ||
                tool in setOf("transfer_file", "create_folder", "send_file_to_chat", "list_files", "search_files", "search_codebase") -> "files"
            tool.startsWith("run_command") || tool.startsWith("terminal_") ||
                tool in setOf("kill_command", "check_command_status", "wait_command_tasks", "list_command_tasks") -> "commands"
            tool.startsWith("browser_") || tool.startsWith("web_") || tool.startsWith("screen_") -> "browser"
            else -> "other"
        }

        internal fun formatAuditSnippet(tool: String, content: String): String {
            val firstLine = content.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(120)
            if (tool == "codemode_execute") {
                val traceTargets = content.lineSequence()
                    .filter { it.startsWith("#") && it.contains("] ") }
                    .mapNotNull { line -> line.substringAfter("] ", "").trim().takeIf { it.isNotEmpty() } }
                    .take(6)
                    .toList()
                if (traceTargets.isNotEmpty()) {
                    val callsSummary = "calls=[${traceTargets.joinToString(", ")}]"
                    return "$callsSummary | ${firstLine.take(90)}"
                }
            }
            return firstLine.take(140)
        }

        internal fun parseStringListArg(raw: kotlinx.serialization.json.JsonElement?): List<String> = when (raw) {
            is JsonArray -> raw.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            is JsonPrimitive -> {
                val txt = raw.contentOrNull?.trim().orEmpty()
                if (txt.startsWith("[")) {
                    runCatching {
                        (com.forgemind.app.llm.LlmHttpFactory.json.parseToJsonElement(txt) as? JsonArray)
                            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    }.getOrNull() ?: emptyList()
                } else if (txt.isNotEmpty()) {
                    txt.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                } else emptyList()
            }
            else -> emptyList()
        }

        internal fun parseBrowserBatchSteps(stepsArr: JsonArray): List<BrowserBatchStep> {
            val out = mutableListOf<BrowserBatchStep>()
            for (item in stepsArr) {
                val o = item as? JsonObject ?: continue
                val act = (o["action"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (act.isEmpty()) continue
                val idx = (o["index"] as? JsonPrimitive)?.intOrNull
                    ?: (o["element_index"] as? JsonPrimitive)?.intOrNull
                val fieldsObj = o["fields"] as? JsonObject
                val fieldsMap = fieldsObj?.entries?.associate { (k, v) ->
                    k to ((v as? JsonPrimitive)?.contentOrNull ?: v.toString())
                }
                val timeout = (o["timeout_ms"] as? JsonPrimitive)?.longOrNull
                    ?: (o["wait_ms"] as? JsonPrimitive)?.longOrNull
                out += BrowserBatchStep(
                    action = act,
                    url = (o["url"] as? JsonPrimitive)?.contentOrNull,
                    index = idx,
                    selector = (o["selector"] as? JsonPrimitive)?.contentOrNull,
                    text = (o["text"] as? JsonPrimitive)?.contentOrNull
                        ?: (o["label"] as? JsonPrimitive)?.contentOrNull,
                    value = (o["value"] as? JsonPrimitive)?.contentOrNull,
                    script = (o["script"] as? JsonPrimitive)?.contentOrNull,
                    fields = fieldsMap,
                    submit = (o["submit"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    timeoutMs = timeout,
                    filename = (o["filename"] as? JsonPrimitive)?.contentOrNull,
                    attachToChat = (o["attach_to_chat"] as? JsonPrimitive)?.booleanOrNull ?: true,
                    tabId = (o["tab_id"] as? JsonPrimitive)?.contentOrNull,
                    newTab = (o["new_tab"] as? JsonPrimitive)?.booleanOrNull ?: false
                )
            }
            return out
        }
    }
}
