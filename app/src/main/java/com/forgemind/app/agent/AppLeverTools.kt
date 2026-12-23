package com.forgemind.app.agent

import androidx.room.withTransaction

import com.forgemind.app.bridge.TerminalMode
import com.forgemind.app.bridge.TerminalSessionManager
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.archive.ChatArchiveManager
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.llm.LlmToolSpec
import com.forgemind.app.data.model.ConversationBranching
import com.forgemind.app.data.model.NewChatModelPolicy
import kotlinx.serialization.json.put
import com.forgemind.app.voice.TtsManager
import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.BrowserBatchStep
import com.forgemind.app.web.LocalPreviewServer
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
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
    val content: String,
    val sshServerId: String? = null,
    val diskSha256: String? = null,
    val bufferRevision: Long = 1L,
    val diskRevision: Long = 1L,
    val externalChanged: Boolean = false
) {
    val hasConflict: Boolean get() = isDirty && externalChanged
}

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
    private val onSyncEditorTabFromDisk: (
        env: WorkspaceEnvType,
        path: String,
        diskContent: String?,
        diskSha256: String?,
        sshServerId: String?,
        deleted: Boolean,
        forceReload: Boolean
    ) -> String? = { _, _, _, _, _, _, _ -> null },
    private val onCloseEditorTab: (
        tabId: String?,
        env: WorkspaceEnvType?,
        path: String?,
        sshServerId: String?
    ) -> Boolean = { _, _, _, _ -> false },
    private val onPreviewPortChanged: (Int) -> Unit,
    private val onCompactContext: suspend (sessionId: String, mode: String, keepMessages: Int?) -> Result<String>,
    private val onManageSchedule: suspend (String, JsonObject) -> String = { _, _ -> error("Schedules unavailable") },
    private val mcpManager: com.forgemind.app.mcp.McpClientManager? = null,
    private val termuxPackageInventory: com.forgemind.app.bridge.TermuxPackageInventoryManager? = null,
    private val summarizeCommandTasks: suspend (Int) -> List<String> = { emptyList() },
    private val codeModeAuditStore: com.forgemind.app.agent.codemode.CodeModeAuditStore? = null,
    private val onReadCurrentInstructions: suspend (String, JsonObject) -> JsonObject = { _, _ -> error("Instruction reader unavailable") },
    private val pendingApprovalsProvider: (String) -> JsonArray = { buildJsonArray {} }
) {

    private suspend fun reconcileOpenTabsWithDisk(internalProject: String): List<EditorTabSnapshot> {
        val initialTabs = onListEditorTabs()
        if (initialTabs.isEmpty()) return initialTabs
        for (tab in initialTabs) {
            if (tab.path.isBlank()) continue
            if (tab.env == WorkspaceEnvType.TERMUX_SSH) {
                val sshReachable = runCatching {
                    val targetId = tab.sshServerId ?: termuxBridge.activeProfile.id
                    termuxBridge.isSshConnected(targetId) || termuxBridge.usesRemoteBridge(targetId)
                }.getOrDefault(false)
                if (!sshReachable) continue
            }
            val readRes = runCatching {
                workspaceManager.readRawBytes(
                    env = tab.env,
                    path = tab.path,
                    internalProject = internalProject,
                    sshServer = tab.sshServerId
                )
            }.getOrNull() ?: continue
            readRes.fold(
                onSuccess = { bytes ->
                    if (!WorkspaceManager.looksBinaryBytes(bytes)) {
                        val text = bytes.toString(Charsets.UTF_8)
                        val sha = workspaceManager.sha256Hex(bytes)
                        onSyncEditorTabFromDisk(tab.env, tab.path, text, sha, tab.sshServerId, false, false)
                    }
                },
                onFailure = { err ->
                    val msg = err.message.orEmpty()
                    val looksMissing = msg.contains("не найден", ignoreCase = true) ||
                        msg.contains("not found", ignoreCase = true) ||
                        msg.contains("No such file", ignoreCase = true) ||
                        msg.contains("does not exist", ignoreCase = true)
                    if (looksMissing) {
                        onSyncEditorTabFromDisk(tab.env, tab.path, null, null, tab.sshServerId, true, false)
                    }
                }
            )
        }
        return onListEditorTabs()
    }

    private fun editorTabToJson(t: EditorTabSnapshot, includeContent: Boolean): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(t.id))
        put("title", JsonPrimitive(t.title))
        put("path", JsonPrimitive(t.path))
        put("env", JsonPrimitive(t.env.id))
        t.sshServerId?.let { put("ssh_server_id", JsonPrimitive(it)) }
        put("is_active", JsonPrimitive(t.isActive))
        put("is_dirty", JsonPrimitive(t.isDirty))
        put("external_changed", JsonPrimitive(t.externalChanged))
        put("has_conflict", JsonPrimitive(t.hasConflict))
        put("buffer_revision", JsonPrimitive(t.bufferRevision))
        put("disk_revision", JsonPrimitive(t.diskRevision))
        if (t.diskSha256 != null) put("disk_sha256", JsonPrimitive(t.diskSha256)) else put("disk_sha256", JsonNull)
        put("size_bytes", JsonPrimitive(t.content.toByteArray(Charsets.UTF_8).size.toLong()))
        if (includeContent) {
            put("content", JsonPrimitive(t.content.take(16_000)))
        }
    }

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
        spec("chat_read_instructions", "Reread the current application, model, global, assistant-profile and calling-chat instructions directly from live settings. Use when the user asks to reread instructions or reports an edit. Read all pages of this revision; apply updated editable sections instead of old copies. History and memory are not instructions. Does not run another model.",
            objSchema(mapOf("offset_char" to intProp("UTF-16 offset, default 0"),
                "limit_chars" to intProp("Page characters: 2..12000"),
                "expected_revision" to strProp("Pass the revision from next_cursor; if it changed, restart pagination")))),
        spec("schedule_manage", "List or manage scheduled prompts in existing chats. Uses Android WorkManager with NetworkType.CONNECTED + 30s backoff: if the device is offline or in Doze at scheduled time, the task is deferred and runs once network returns (not skipped, and unknown outcomes after interruption are not auto-duplicated). Writes always require fresh owner confirmation. Read revision with list; every existing-record mutation requires expected_revision, rechecked after approval.",
            objSchema(mapOf(
                "action" to strProp("list/create/update/pause/enable/delete/run_now"),
                "id" to strProp("Schedule ID for update/pause/enable/delete/run_now"),
                "session_id" to strProp("Existing target chat; defaults to current chat"),
                "name" to strProp("Schedule title"), "prompt" to strProp("User task to execute"),
                "kind" to strProp("once or daily"),
                "date_time" to strProp("ISO date-time for once; HH:mm for daily"),
                "time_zone" to strProp("IANA timezone such as Europe/London"),
                "expected_revision" to intProp("Required for update/pause/enable/delete/run_now: exact revision returned by list; rechecked after owner approval")),listOf("action"))),
        spec(
            "file_info",
            "Get detailed metadata for a file or folder (type, size, SHA-256 up to 32 MB, logical line count for text files, items inside for directories, last modified time) in a unified structured format across internal, device_storage, saf, and termux_ssh.",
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
            "Restore one file (snapshot_id) or a batch (snapshot_ids), or preview diffs with dry_run=true. Rejects with RESTORE_CONFLICT if newer edits diverged since the snapshot (or if expected_current_sha256 mismatches) unless force=true. Automatically saves a pre-restore backup snapshot before overwriting. Batch snapshot_ids execute strictly in order (non-atomic).",
            objSchema(
                mapOf(
                    "snapshot_id" to strProp("Single snapshot ID from snapshot_list"),
                    "snapshot_ids" to strArrayProp("Array of snapshot IDs executed strictly in given order (non-atomic; per-ID status returned)"),
                    "expected_current_sha256" to strProp("Optional SHA-256 of the current file on disk (or 'absent') to acknowledge overwriting newer changes"),
                    "force" to boolProp("Explicitly force overwrite even if newer changes exist since the snapshot (default false)"),
                    "dry_run" to boolProp("Preview exact diff and divergence status without touching any files (default false; read-only)")
                )
            )
        ),
        spec(
            "editor_open_file",
            "Open, reload, or close a file tab in the built-in code editor background buffer (does not switch the user's screen or disturb their active tab). Clean buffers auto-refresh on disk changes; dirty buffers preserve unsaved edits and report external_changed/has_conflict unless force_reload=true.",
            objSchema(
                mapOf(
                    "action" to strProp("open (default) | reload | close"),
                    "path" to strProp("Path to the text file (required for open; optional for reload/close if tab_id is given)"),
                    "tab_id" to strProp("Open tab ID from editor_list_tabs (for reload or close)"),
                    "force_reload" to boolProp("For open/reload: discard unsaved edits and replace buffer with latest disk content (default false)"),
                    "target_env" to envProp(),
                    "server" to strProp("SSH server name or ID (for termux_ssh)")
                )
            )
        ),
        spec(
            "editor_list_tabs",
            "List currently open code editor tabs, automatically checking disk sync status (clean tabs auto-refresh; dirty diverged tabs report EXTERNAL_CHANGED/CONFLICT with buffer/disk revisions and disk_sha256) and optionally returning buffer text.",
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
            "AGENT BROWSER (MULTI-TAB PARALLEL BACKGROUND MODE): open up to 20 pages concurrently, with a hard maximum of 20 total AI tabs (never silently evicts pages), list all open AI windows, dump unified inspect/Markdown across all windows at once, switch the active window, export/import/clear tab cookies (JSON/Netscape), or close unused windows. Open windows persist across app restarts and updates (use action='close_all' to clear all windows).",
            objSchema(
                mapOf(
                    "action" to strProp("open_parallel | list | new | switch | inspect_all | markdown_all | search_all | close | close_others | close_all | cookies_export | cookies_import | cookies_clear"),
                    "urls" to strArrayProp("Array of URLs to open simultaneously in the background when action='open_parallel' (up to 20 sites at once)"),
                    "tab_ids" to strArrayProp("For open_parallel: exactly one distinct ID per URL; existing IDs are reused. For close: array of window IDs to close in one call. For search_all/inspect_all/markdown_all: optional subset, omitted means all AI tabs."),
                    "query" to strProp("For search_all: literal text to find across loaded pages (not a web search)"),
                    "queries" to strArrayProp("For search_all: 1..10 literal queries, up to 500 chars each; alternative to query"),
                    "case_sensitive" to boolProp("For search_all: default false"),
                    "max_matches" to intProp("For search_all: matches per query per tab, 1..20, default 5; snippets share max_chars_per_tab"),
                    "start_offset" to intProp("For search_all: UTF-16 offset, default 0. Continue one query using its returned next_start_offset"),
                    "tab_id" to strProp("Window ID (e.g. 'tab_1' or 'docs') for new / switch / close / close_others / cookies_*"),
                    "url" to strProp("Optional URL to open when action='new' or domain URL override for cookies_*"),
                    "turbo" to boolProp("Optionally toggle shared ⚡ Turbo mode (true = ON with visible badge for user, false = OFF; omit to keep current choice)"),
                    "return_inspect" to boolProp("For open_parallel: immediately return indexed interactive elements [0..N] for each opened site (default true)"),
                    "return_markdown" to boolProp("For open_parallel: immediately return GFM Markdown layout for each opened site (default false)"),
                    "max_chars_per_tab" to intProp("Total character budget per window (min 120; caps both text/Markdown and interactive elements list, default 3500)"),
                    "wait_seconds" to intProp("Load wait timeout in seconds (1..30, default 15)"),
                    "format" to strProp("For cookies_export/cookies_import: 'json' | 'netscape' | 'auto'"),
                    "cookies_data" to strProp("For cookies_import: cookie payload in JSON (Cookie-Editor/Playwright) or Netscape cookies.txt format"),
                    "all_domains" to boolProp("For cookies_clear: clear all domains instead of only the target URL (default false)"),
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
            "AGENT BROWSER: perform an interactive action on the live page of window tab_id (click, type, scroll, Enter, select, back/forward/reload/wait). Automatically re-indexes fresh [0..N] elements on click/submit. Optional expected_origin guards against acting on the wrong page.",
            objSchema(
                mapOf(
                    "action" to strProp("click | type | scroll | press_enter | select | back | forward | reload | wait"),
                    "tab_id" to strProp("Background AI window ID (defaults to active window)"),
                    "element_index" to intProp("Element index [N] from the latest inspect/act of that window"),
                    "selector" to strProp("CSS selector (when element_index is omitted)"),
                    "text" to strProp("Find element by visible text, placeholder, or aria-label"),
                    "value" to strProp("Text for type/select, scroll direction (down | up | top | bottom | pixels), or wait milliseconds"),
                    "expected_origin" to strProp("Optional origin precondition (e.g. 'http://127.0.0.1:8080' or 'https://example.com'); rejects with ORIGIN_MISMATCH before acting if the tab is on another origin"),
                    "auto_inspect" to boolProp("Re-index and return fresh [0..N] elements right after the action (default true for click/press_enter/select)")
                ),
                listOf("action")
            )
        ),
        spec(
            "browser_agent_batch",
            "AGENT BROWSER (HIGH SPEED + MULTI-WINDOW): execute up to ${AgentBrowserController.BATCH_STEP_LIMIT} actions per packet with no LLM round trips between steps. parallel=true runs independent named tabs concurrently (up to 20); order is retained within each tab. If >${AgentBrowserController.BATCH_STEP_LIMIT} steps are passed, rejects BEFORE executing any step with BATCH_LIMIT_EXCEEDED unless allow_partial=true is explicitly passed (in which case executes the first ${AgentBrowserController.BATCH_STEP_LIMIT} and returns exact requested/executed/skipped/continuation). Optional expected_origin verifies the active tab origin before starting.",
            objSchema(
                mapOf(
                    "steps" to buildJsonObject {
                        put("type", JsonPrimitive("array"))
                        put(
                            "description",
                            JsonPrimitive("Array of up to ${AgentBrowserController.BATCH_STEP_LIMIT} steps: [{action: 'navigate'|'switch_tab'|'click'|'type'|'fill_form'|'select'|'press_enter'|'scroll'|'wait_selector'|'wait_text'|'wait'|'eval_js'|'extract_markdown'|'screenshot', tab_id?, new_tab?, url?, index?/element_index?/tag?, selector?, text?, value?, fields?, submit?, timeout_ms?, filename?}]")
                        )
                        put("items", buildJsonObject { put("type", JsonPrimitive("object")) })
                    },
                    "tab_id" to strProp("Initial background AI window ID (defaults to active window; each step can also pass its own tab_id or new_tab=true)"),
                    "turbo" to boolProp("Optionally toggle shared ⚡ Turbo mode (true = enable, false = disable; omit to keep current AI/user choice)"),
                    "parallel" to boolProp("Run independent tab lanes concurrently (default false). Give each step tab_id or set the packet tab_id. No switch_tab or anonymous new_tab; cross-tab dependencies require parallel=false."),
                    "stop_on_error" to boolProp("Stop on first step error (default true); in parallel mode stops only that tab, other lanes finish"),
                    "allow_partial" to boolProp("Explicitly allow executing only the first ${AgentBrowserController.BATCH_STEP_LIMIT} steps when steps.length exceeds the limit (default false — rejects before any action)"),
                    "expected_origin" to strProp("Optional origin precondition (e.g. 'http://127.0.0.1:8080') checked before executing any step; rejects with ORIGIN_MISMATCH on mismatch"),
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
            "Open a new independent background terminal tab (action='open', default) or close an existing interactive terminal tab (action='close', tab_id=...) without switching the user's screen. Defaults to the connected local Termux bridge when opening.",
            objSchema(
                mapOf(
                    "action" to strProp("open (default) | close"),
                    "tab_id" to strProp("Interactive terminal tab ID from terminal_list_tabs or terminal_open_tab (required when action='close'; cannot close 'embedded')"),
                    "mode" to strProp("termux | local | ssh (for action='open'). Default: an independent Termux session when the direct bridge is ready, otherwise local."),
                    "server" to strProp("Existing SSH profile name or ID (when mode='ssh')"),
                    "title" to strProp("Optional tab title (for action='open')")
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
            "Return a JSON object with current_session_id, sessions[] and folders[]. Each folder includes active_count, archived_count, archive_mode, and shared_context_enabled so you can inspect folder archive databases. Pages use offset/limit; each session has id/session_id and is_archived. Reading the current chat requires no list call: chat_read_session({}).",
            objSchema(
                mapOf(
                    "include_archived" to boolProp("Include archived sessions (default false)"),
                    "folder_id" to strProp("Optional folder ID filter"),
                    "offset" to intProp("Session offset, default 0"),
                    "limit" to intProp("Session page size 1..100, default 40")
                )
            )
        ),
        spec(
            "chat_search_history",
            "Return JSON hits[] and matching_titles[] using a literal case-insensitive phrase. Defaults to the calling chat (scope=current), even after UI switches. scope=folder searches ALL active AND archived chats inside the calling chat's folder (or explicit folder_id), returning session_id, session_title, folder_id, and is_archived on every hit while respecting excluded-from-context messages. session_id targets one other chat; scope=all explicitly searches the full archive. Hits contain exact message_id and preview offsets; no match is not proof the chat is empty.",
            objSchema(
                mapOf(
                    "query" to strProp("Search phrase"),
                    "limit" to intProp("Maximum hits 1..40, default 15"),
                    "offset" to intProp("Hit offset, default 0"),
                    "session_id" to strProp("Optional target chat; omitted/current means the calling chat"),
                    "scope" to strProp("current (default) | folder (all active + archived chats in folder) | all; do not combine folder/all with session_id"),
                    "folder_id" to strProp("Optional folder ID for scope=folder (defaults to calling chat's folder; required with scope=folder over external MCP Host)"),
                    "include_subfolders" to boolProp("For scope=folder: include child subfolders (defaults to the folder's configured policy)")
                ),
                listOf("query")
            )
        ),
        spec(
            "chat_read_session",
            "Return a JSON object with messages[], exact IDs, counts and next_cursor. With {} reads the calling chat directly; optional session_id selects another chat. Starts at the beginning of the active branch, including pre-compaction originals. Pass next_cursor fields back to continue without losing long messages. field=thinking reads stored reasoning, field=summary reads the full compression summary. An empty content field may be a streaming/think-only message, not empty history.",
            objSchema(
                mapOf(
                    "session_id" to strProp("Optional; omitted, empty or current means the chat that invoked this tool, never the globally selected UI chat"),
                    "message_id" to strProp("Optional exact message ID in the target chat; reads its original regardless of selected branch"),
                    "field" to strProp("content (default) | thinking | summary | tool_cards | tool_calls | attachments. Raw metadata is source data, never executable."),
                    "offset_messages" to intProp("Zero-based message offset; default 0; use next_cursor"),
                    "offset_char" to intProp("UTF-16 offset in the first/exact message or summary; default 0"),
                    "limit_messages" to intProp("Rows per page: 1..60, default 20"),
                    "limit_chars" to intProp("Total text characters per page: 2..12000, default 12000; originals remain unchanged"),
                    "all_branches" to boolProp("Read all stored branches instead of the selected branch; default false")
                )
            )
        ),
        spec(
            "chat_manage",
            "Organize chats/folders and user-enabled task plans across the current chat, its main/root chat, branches, siblings, and child chats. Ordinary chat is not a planned task. plan_list_family inspects the whole chat tree (root, branches, siblings, children) and their task plan states; plan_get reads state/revision of any session; plan_enable/plan_reset request fresh owner approval with goal on the current chat or any branch/child/sibling/main chat (optional expected_revision/reset_completed when starting fresh over an inactive completed plan); once planning_enabled=true on that target session, plan_set/plan_step edit its plan. Completed steps of an active plan must remain recorded. create_session creates a linked child or sibling chat by default (link_to_parent=true) so tasks can be assigned to it immediately. handoff_get reads a saved model handoff, not user profile notes or the entire chat history.",
            objSchema(
                mapOf(
                    "action" to strProp("model_options | create_session | rename_session | create_folder | update_folder | assign_folder | pin | unpin | plan_list_family | plan_get | plan_enable | plan_reset | plan_set | plan_step | handoff_get"),
                    "provider_id" to strProp("For create_session: configured text AI provider ID from model_options. Omit to use new-chat defaults or the ordinary parent. A Spark never passes its realtime connection to an ordinary child chat."),
                    "model_id" to strProp("For create_session: explicit text/agent model ID on the selected provider. Omit to use that provider's selected model or new-chat defaults. The new session always has chat_mode=chat."),
                    "goal" to strProp("For plan_enable / plan_reset: the user's explicit task goal. Requires fresh owner approval."),
                    "reset_completed" to boolProp("For plan_enable: reset previous completed steps to start a fresh plan in the target chat (auto-true when starting a new goal over an inactive completed plan)."),
                    "session_id" to strProp("Target session ID (defaults to current session; can target main/root chat, branches, siblings, or child chats)"),
                    "parent_session_id" to strProp("For create_session: explicit parent session ID to attach the new chat under"),
                    "relation" to strProp("For create_session: child (default, attaches under current chat) | sibling (attaches under current chat's parent/main chat) | standalone"),
                    "link_to_parent" to boolProp("For create_session: link new session into the current chat tree (default true; false creates an unlinked root chat)"),
                    "title" to strProp("New session or folder title"),
                    "folder_id" to strProp("Folder ID (for assign_folder / create_session / update_folder)"),
                    "parent_folder_id" to strProp("Parent for create_folder/update_folder; max 3 levels; empty string moves to root"),
                    "color_hex" to strProp("Folder color #RRGGBB; empty string uses the default color"),
                    "plan" to buildJsonObject {
                        put("type", JsonPrimitive("object"))
                        put("description", JsonPrimitive("For plan_set: complete dependency plan. DONE requires a nonempty evidence note."))
                        put("properties", buildJsonObject {
                            put("goal", strProp("Task goal"))
                            put("steps", buildJsonObject {
                                put("type", JsonPrimitive("array"))
                                put("items", buildJsonObject {
                                    put("type", JsonPrimitive("object"))
                                    put("properties", buildJsonObject {
                                        put("id", strProp("Stable ASCII step ID: 1..128 letters, digits, underscore or hyphen")); put("title", strProp("Step objective"))
                                        put("dependsOn", buildJsonObject { put("type", JsonPrimitive("array")); put("items", buildJsonObject { put("type", JsonPrimitive("string")) }) })
                                        put("status", strProp("PENDING | RUNNING | DONE | BLOCKED | SKIPPED"))
                                        put("note", strProp("Evidence or blocker explanation; required for DONE"))
                                    })
                                    put("required", JsonArray(listOf("id", "title").map(::JsonPrimitive)))
                                })
                            })
                        })
                        put("required", JsonArray(listOf("goal", "steps").map(::JsonPrimitive)))
                    },
                    "plan_json" to strProp("For plan_set: JSON string {goal, steps:[{id,title,dependsOn:[],status:'PENDING'|'RUNNING'|'DONE'|'BLOCKED'|'SKIPPED',note?}]}. Preserve completed steps; dependencies must exist and be acyclic. Start a dependent step only after its prerequisites are DONE."),
                    "expected_revision" to intProp("Required for plan_set/plan_step: revision returned by plan_get"),
                    "step_id" to strProp("For plan_step: existing step ID"),
                    "step_status" to strProp("For plan_step: PENDING | RUNNING | DONE | BLOCKED | SKIPPED"),
                    "note" to strProp("Evidence or explanation of step progress; full text is saved"),
                    "offset" to intProp("For plan_get: step offset. For handoff_get: character offset in packet JSON (default 0)"),
                    "limit" to intProp("For plan_get: steps 1..100 (default 30). For handoff_get: characters 1..12000 (default 4000); follow next_offset")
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
            "Reduce context using either this chat's current mode ('auto'), lossless Chat Database archival ('database' — zero LLM call, folds older turns into the Chat Database and works even if summary compaction failed/paused), or model summary ('summary'). Original messages, reasoning and tool results are never deleted; read them with chat_read_session/chat_search_history. Summary mode pins the last 3 user turns; database mode retains originals for on-demand recall. Failed summary compaction pauses automatic/summary retries until the user retries from the Context menu or changes compaction settings; mode='database' stays available without calling an LLM.",
            objSchema(
                mapOf(
                    "mode" to strProp("Optional: 'auto' (default, chat's current mode) | 'database' (fold older turns into lossless Chat Database with zero LLM call; switches chat to database mode) | 'summary' (model summary; respects failure pause)"),
                    "keep_messages" to intProp("Optional count of recent non-streaming messages to keep uncompacted (0..100). The live active turn is always preserved."),
                    "session_id" to strProp("Optional target chat session ID (defaults to current chat; required via MCP Host)")
                )
            )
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
            "Live real-time snapshot (never cached) of the entire isolated agent workspace in one call. Reports runtime identity (app_version, version_code, app_pid, app_started_at_ms, Termux helper version/PID/started_at_ms/SHA-256), file environments & '_temp/' paths, terminal tabs, background command tasks, editor buffers, Agent Browser tabs & network log counts, preview server & proxy routes, session snapshots, MCP servers, and Window-Tag DOM status. Supports compact/section projections (compact, sections, max_tasks, max_snapshots) and unified cleanup of temporary resources (cleanup_scope inside '_temp/', stop_preview, reset_browser_tabs, close_terminal_tab_ids, cleanup_dry_run).",
            objSchema(
                mapOf(
                    "compact" to boolProp("Compact projection: prints only the active browser tab (with total count) and trims tasks/snapshots lists (default false)"),
                    "sections" to strArrayProp("Optional subset of sections to include: runtime, terminal, tasks, editor, browser, preview, snapshots, mcp, approvals (omit for all); sections=[approvals] is a fast read-only view without helper/network probes"),
                    "max_tasks" to intProp("Maximum saved async command tasks to include (0..50; default 10, or 3 when compact=true)"),
                    "max_snapshots" to intProp("Maximum session snapshots to include (0..50; default 8, or 3 when compact=true)"),
                    "include_editor_content" to boolProp("Include short text snippets of open editor buffers (default false)"),
                    "cleanup_scope" to strProp("Optional relative subfolder under '_temp/' (e.g. 'audit_round2') to remove in one call, or 'all_temp' to empty '_temp/'"),
                    "stop_preview" to boolProp("Stop the local HTTP preview server and clear its proxy routes (default false)"),
                    "reset_browser_tabs" to boolProp("Navigate the active Agent Browser tab to about:blank (default false)"),
                    "close_terminal_tab_ids" to strArrayProp("Optional interactive terminal tab IDs to close (closes managed Termux tmux sessions and local/SSH tabs; never touches 'embedded')"),
                    "cleanup_dry_run" to boolProp("Preview cleanup actions without deleting files or stopping services (default false)")
                )
            )
        ),
        spec(
            "session_audit_log",
            "Chronological audit log of persisted TOOL results, inner Code Mode tool calls (indexed by their true category such as files/browser/commands/local_ai with readable event_id, parent_execution_id and snapshot links), redacted approval lifecycle events (category=approval), and file rollback snapshots in the calling chat. Supports full pagination across both top-level tools and Code Mode child events via next_cursor (before_message_id / before_child_id).",
            objSchema(
                mapOf(
                    "session_id" to strProp("Optional; omitted or current means the calling chat"),
                    "limit" to intProp("Maximum audit entries to show (1..100, default 40)"),
                    "category" to strProp("all | files | commands | browser | codemode | local_ai | media | other | approval | snapshots (default all)"),
                    "only_errors" to boolProp("Return only failed tool calls including handled inner Code Mode errors (default false)"),
                    "include_tools" to boolProp("Include top-level Room TOOL messages on this page (default true; next_cursor sets false when only child events remain)"),
                    "include_approvals" to boolProp("Include redacted approval lifecycle metadata from this chat (default true on first page)"),
                    "include_codemode_children" to boolProp("Include inner tool calls executed inside codemode_execute (default true)"),
                    "before_message_id" to strProp("Continue older top-level TOOL results using next_cursor.before_message_id. Must name a TOOL result in this chat"),
                    "before_child_id" to strProp("Continue older inner Code Mode child events using next_cursor.before_child_id. Must name a child event in this chat"),
                    "include_snapshots" to boolProp("Include latest rollback snapshots on the first page (default true). Continuation cursors read tool/child events only; use category=snapshots for snapshots")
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
        userConfirmed: Boolean = false,
        saveSnapshot: Boolean = false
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
                        onFailure = { err ->
                        if(err is kotlinx.coroutines.CancellationException) throw err
                        val p=(err as? com.forgemind.app.scheduling.ScheduleToolException)?.problem
                        val code=p?.code ?: "SCHEDULE_OPERATION_FAILED"
                        ToolRunOutput("$code: ${p?.message ?: "Schedule operation failed; inspect list before retrying"}",true,
                            errorCode=code,retryable=false,structuredData=buildJsonObject {
                                put("ok",false);put("error_code",code)
                                p?.expectedRevision?.let {put("expected_revision",it)}
                                p?.currentRevision?.let {put("current_revision",it)}
                            })
                    }
                    )
                }
            }
            "file_info" -> {
                val path = str("path") ?: return ToolRunOutput("Missing required parameter: path", isError = true, errorCode = "MISSING_PATH")
                val env = resolveEnv()
                workspaceManager.getFileInfo(env, path, internalProject, str("server")).fold(
                    onSuccess = { infoText ->
                        val parsed = parseFileInfoStructured(infoText, env.id, path)
                        ToolRunOutput(infoText, structuredData = parsed)
                    },
                    onFailure = { ToolRunOutput("file_info error: ${it.message}", isError = true, errorCode = "FILE_INFO_FAILED") }
                )
            }

            "file_move" -> {
                val src = str("source_path") ?: return ToolRunOutput("Missing required parameter: source_path", isError = true, errorCode = "MISSING_SOURCE_PATH")
                val dst = str("target_path") ?: return ToolRunOutput("Missing required parameter: target_path", isError = true, errorCode = "MISSING_TARGET_PATH")
                val env = resolveEnv()
                val server = str("server")
                workspaceManager.moveOrRenameFile(env, src, dst, internalProject, server).fold(
                    onSuccess = { msg ->
                        val openTabs = onListEditorTabs()
                        val srcNorm = EditorTabSyncPolicy.normalizePath(src)
                        val dstNorm = EditorTabSyncPolicy.normalizePath(dst)
                        if (openTabs.any { it.env == env && EditorTabSyncPolicy.normalizePath(it.path) == srcNorm }) {
                            onSyncEditorTabFromDisk(env, src, null, null, server, true, false)
                        }
                        if (openTabs.any { it.env == env && EditorTabSyncPolicy.normalizePath(it.path) == dstNorm }) {
                            workspaceManager.readRawBytes(env, dst, internalProject, server).onSuccess { bytes ->
                                if (!WorkspaceManager.looksBinaryBytes(bytes)) {
                                    onSyncEditorTabFromDisk(env, dst, bytes.toString(Charsets.UTF_8), workspaceManager.sha256Hex(bytes), server, false, false)
                                }
                            }
                        }
                        ToolRunOutput(
                            text = msg,
                            structuredData = buildJsonObject {
                                put("ok", JsonPrimitive(true))
                                put("env", JsonPrimitive(env.id))
                                put("source_path", JsonPrimitive(src))
                                put("target_path", JsonPrimitive(dst))
                            }
                        )
                    },
                    onFailure = { ToolRunOutput("file_move error: ${it.message}", isError = true, errorCode = "FILE_MOVE_FAILED") }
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
                val force = bool("force", false)
                val expectedCurrentSha = str("expected_current_sha256")?.trim()?.takeIf { it.isNotEmpty() }
                val batchIds = parseStringListArg(args["snapshot_ids"])
                val singleId = str("snapshot_id")?.trim()?.takeIf { it.isNotEmpty() }
                val targetIds = if (batchIds.isNotEmpty()) batchIds else listOfNotNull(singleId)
                if (targetIds.isEmpty()) {
                    return ToolRunOutput("Missing required parameter: snapshot_id or snapshot_ids", isError = true, errorCode = "INVALID_ARGUMENTS", retryable = false)
                }
                val result = if (targetIds.size == 1) {
                    if (dryRun) {
                        workspaceManager.previewSnapshotRestore(targetIds.first(), internalProject, requiredSessionId = sessionId)
                    } else {
                        workspaceManager.restoreSnapshot(
                            snapshotId = targetIds.first(),
                            internalProject = internalProject,
                            userConfirmed = userConfirmed,
                            requiredSessionId = sessionId,
                            expectedCurrentSha256 = expectedCurrentSha,
                            force = force,
                            createBackupSnapshot = true
                        )
                    }
                } else {
                    workspaceManager.restoreSnapshotsBatch(
                        snapshotIds = targetIds,
                        internalProject = internalProject,
                        userConfirmed = userConfirmed,
                        dryRun = dryRun,
                        requiredSessionId = sessionId,
                        expectedCurrentSha256 = expectedCurrentSha,
                        force = force,
                        createBackupSnapshot = true
                    )
                }
                result.fold(
                    onSuccess = { msg ->
                        if (!dryRun) {
                            reconcileOpenTabsWithDisk(internalProject)
                        }
                        val preRestoreId = Regex("""pre_restore_snapshot_id=([A-Za-z0-9\-]+)""").find(msg)?.groupValues?.getOrNull(1)
                        ToolRunOutput(
                            text = msg,
                            structuredData = buildJsonObject {
                                put("ok", JsonPrimitive(true))
                                put("dry_run", JsonPrimitive(dryRun))
                                put("force", JsonPrimitive(force))
                                put("snapshot_ids", buildJsonArray { targetIds.forEach { add(JsonPrimitive(it)) } })
                                preRestoreId?.let { put("pre_restore_snapshot_id", JsonPrimitive(it)) }
                            }
                        )
                    },
                    onFailure = { err ->
                        if (err is WorkspaceManager.SnapshotRestoreConflictException) {
                            ToolRunOutput(
                                text = "snapshot_restore conflict: ${err.message}",
                                isError = true,
                                errorCode = "RESTORE_CONFLICT",
                                structuredData = buildJsonObject {
                                    put("ok", JsonPrimitive(false))
                                    put("error_code", JsonPrimitive("RESTORE_CONFLICT"))
                                    put("snapshot_id", JsonPrimitive(err.snapshotId))
                                    put("path", JsonPrimitive(err.filePath))
                                    err.currentSha256?.let { put("current_sha256", JsonPrimitive(it)) }
                                    err.expectedSha256?.let { put("expected_sha256", JsonPrimitive(it)) }
                                    if (err.diffPreview.isNotBlank()) put("diff", JsonPrimitive(err.diffPreview))
                                }
                            )
                        } else {
                            val code = if (err is WorkspaceManager.SnapshotNotFoundException) "SNAPSHOT_NOT_FOUND" else "SNAPSHOT_RESTORE_FAILED"
                            ToolRunOutput("snapshot_restore [$code]: ${err.message}", isError = true, errorCode = code, retryable = false,
                                structuredData = buildJsonObject {
                                    put("ok", false); put("error_code", code); put("tool", "snapshot_restore")
                                    put("dry_run", dryRun)
                                    put("snapshot_ids", buildJsonArray {targetIds.forEach {add(JsonPrimitive(it))}})
                                })
                        }
                    }
                )
            }

            "editor_open_file" -> {
                val act = (str("action") ?: "open").trim().lowercase()
                val tabId = str("tab_id")?.trim()?.takeIf { it.isNotEmpty() }
                val rawPath = str("path")?.trim()?.takeIf { it.isNotEmpty() }
                val server = str("server")
                when (act) {
                    "close" -> {
                        if (tabId == null && rawPath == null) {
                            return ToolRunOutput(
                                "Missing required parameter: tab_id or path for editor_open_file(action='close')",
                                isError = true,
                                errorCode = "MISSING_TARGET"
                            )
                        }
                        val explicitEnv = str("target_env")?.let { WorkspaceEnvType.fromId(it) }
                        var closed = onCloseEditorTab(tabId, explicitEnv ?: if (tabId == null && rawPath != null) resolveEnv() else null, rawPath, server)
                        if (!closed && tabId == null && explicitEnv == null && rawPath != null) {
                            closed = onCloseEditorTab(null, null, rawPath, null)
                        }
                        val remaining = onListEditorTabs().size
                        if (closed) {
                            ToolRunOutput(
                                text = "Editor tab closed (${tabId ?: rawPath}). Remaining open tabs: $remaining.",
                                structuredData = buildJsonObject {
                                    put("action", JsonPrimitive("close"))
                                    put("closed", JsonPrimitive(true))
                                    tabId?.let { put("tab_id", JsonPrimitive(it)) }
                                    rawPath?.let { put("path", JsonPrimitive(it)) }
                                    put("remaining_tabs", JsonPrimitive(remaining))
                                }
                            )
                        } else {
                            ToolRunOutput(
                                text = "Editor tab not found for close (${tabId ?: rawPath}).",
                                isError = true,
                                errorCode = "TAB_NOT_FOUND",
                                structuredData = buildJsonObject {
                                    put("action", JsonPrimitive("close"))
                                    put("closed", JsonPrimitive(false))
                                    tabId?.let { put("tab_id", JsonPrimitive(it)) }
                                    rawPath?.let { put("path", JsonPrimitive(it)) }
                                    put("remaining_tabs", JsonPrimitive(remaining))
                                }
                            )
                        }
                    }
                    "open", "reload" -> {
                        val existingTabs = onListEditorTabs()
                        val existingById = tabId?.let { id -> existingTabs.firstOrNull { it.id == id } }
                        val path = rawPath ?: existingById?.path
                            ?: return ToolRunOutput("Missing required parameter: path", isError = true, errorCode = "MISSING_PATH")
                        val env = if (str("target_env") != null) resolveEnv() else existingById?.env ?: resolveEnv()
                        val effectiveServer = server ?: existingById?.sshServerId
                        val forceReload = bool("force_reload", false)
                        workspaceManager.readRawBytes(env, path, internalProject, effectiveServer).fold(
                            onSuccess = { bytes ->
                                if (WorkspaceManager.looksBinaryBytes(bytes)) {
                                    return ToolRunOutput(
                                        "File '$path' is binary (${bytes.size} B) and cannot be opened as text.",
                                        isError = true,
                                        errorCode = "BINARY_FILE"
                                    )
                                }
                                val text = bytes.toString(Charsets.UTF_8)
                                val sha = workspaceManager.sha256Hex(bytes)
                                val existingMatch = existingById ?: existingTabs.firstOrNull {
                                    it.env == env &&
                                        it.sshServerId.orEmpty().trim() == effectiveServer.orEmpty().trim() &&
                                        EditorTabSyncPolicy.normalizePath(it.path) == EditorTabSyncPolicy.normalizePath(path)
                                }
                                var syncOutcome: String? = null
                                val title = if (existingMatch != null) {
                                    syncOutcome = onSyncEditorTabFromDisk(env, path, text, sha, effectiveServer, false, forceReload)
                                    if (syncOutcome == null) {
                                        onOpenEditorTab(env, path, text, effectiveServer)
                                    } else {
                                        existingMatch.title
                                    }
                                } else {
                                    onOpenEditorTab(env, path, text, effectiveServer)
                                }
                                val finalTab = onListEditorTabs().firstOrNull {
                                    (existingMatch != null && it.id == existingMatch.id) ||
                                        (it.env == env &&
                                            it.sshServerId.orEmpty().trim() == effectiveServer.orEmpty().trim() &&
                                            EditorTabSyncPolicy.normalizePath(it.path) == EditorTabSyncPolicy.normalizePath(path))
                                }
                                val resolvedOutcome = syncOutcome ?: if (existingMatch == null) "opened" else "updated"
                                val warnings = if (resolvedOutcome == "conflict" || finalTab?.hasConflict == true) {
                                    listOf("Open editor buffer has unsaved edits that conflict with disk content; pass force_reload=true to adopt disk content.")
                                } else emptyList()
                                val msg = when (resolvedOutcome) {
                                    "conflict" -> "File '$title' (${env.id}:$path) has unsaved edits in the editor buffer that conflict with newer disk content (sha256=${sha.take(12)}). Buffer kept intact; pass force_reload=true to discard unsaved edits."
                                    "reloaded" -> "File '$title' (${env.id}:$path) force-reloaded from disk in the background editor buffer (sha256=${sha.take(12)})."
                                    "updated" -> "File '$title' (${env.id}:$path) refreshed from disk in the background editor buffer (sha256=${sha.take(12)})."
                                    "unchanged" -> "File '$title' (${env.id}:$path) is already open and up-to-date with disk (sha256=${sha.take(12)})."
                                    else -> "File '$title' (${env.id}:$path) opened in the background editor buffer (without switching the user's screen)."
                                }
                                ToolRunOutput(
                                    text = msg,
                                    warnings = warnings,
                                    structuredData = buildJsonObject {
                                        put("action", JsonPrimitive(act))
                                        put("outcome", JsonPrimitive(resolvedOutcome))
                                        put("title", JsonPrimitive(title))
                                        put("path", JsonPrimitive(path))
                                        put("env", JsonPrimitive(env.id))
                                        put("disk_sha256", JsonPrimitive(sha))
                                        finalTab?.let { put("tab", editorTabToJson(it, includeContent = false)) }
                                    }
                                )
                            },
                            onFailure = { ToolRunOutput("editor_open_file error: ${it.message}", isError = true, errorCode = "EDITOR_OPEN_FAILED") }
                        )
                    }
                    else -> ToolRunOutput(
                        "Unknown editor_open_file action '$act'. Use open, reload, or close.",
                        isError = true,
                        errorCode = "INVALID_ACTION"
                    )
                }
            }

            "editor_list_tabs" -> {
                val includeContent = bool("include_content", false)
                val tabs = reconcileOpenTabsWithDisk(internalProject)
                val data = buildJsonObject {
                    put("count", JsonPrimitive(tabs.size))
                    put("tabs", buildJsonArray { tabs.forEach { add(editorTabToJson(it, includeContent)) } })
                }
                if (tabs.isEmpty()) {
                    ToolRunOutput("No editor tabs are currently open.", structuredData = data)
                } else {
                    val out = buildString {
                        tabs.forEach { t ->
                            val flags = listOfNotNull(
                                if (t.isActive) "ACTIVE" else null,
                                if (t.isDirty) "UNSAVED" else null,
                                if (t.externalChanged) "EXTERNAL_CHANGED" else null,
                                if (t.hasConflict) "CONFLICT" else null
                            ).joinToString(", ")
                            val revInfo = "bufRev=${t.bufferRevision}, diskRev=${t.diskRevision}" +
                                (t.diskSha256?.let { ", diskSha=${it.take(12)}" } ?: ", diskSha=missing")
                            appendLine("- [${t.id}] ${t.title} (${t.env.id}:${t.path}) ($revInfo) ${if (flags.isNotBlank()) "[$flags]" else ""}".trimEnd())
                            if (includeContent) {
                                appendLine("```text\n${t.content.take(4000)}\n```")
                            }
                        }
                    }
                    ToolRunOutput(out.trimEnd(), structuredData = data)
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
                    "status" -> {
                        val port = srv.port
                        ToolRunOutput(
                            (if (port > 0) "Local HTTP server is active: http://127.0.0.1:$port/"
                            else "Local HTTP server is stopped.") + "\n${formatProxies()}"
                        )
                    }
                    else -> ToolRunOutput("Unknown preview action '$act'. Use start, stop, status, add_proxy, remove_proxy or clear_proxies.", isError = true)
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
                        val urlsList = if (args["urls"] == null) listOfNotNull(str("url")) else parseBrowserStringArray(args["urls"], "urls")
                        if (urlsList.isEmpty()) {
                            return ToolRunOutput("Pass a non-empty 'urls' array for action='open_parallel'", isError = true)
                        }
                        val tabIdsList = args["tab_ids"]?.let { parseBrowserStringArray(it, "tab_ids") }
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
                        if (initUrl.isNotEmpty()) {
                            AgentBrowserController.unsupportedSchemeReason(initUrl)?.let { reason ->
                                return ToolRunOutput(
                                    text = reason,
                                    isError = true,
                                    errorCode = AgentBrowserController.ERROR_UNSUPPORTED_URL_SCHEME,
                                    retryable = false
                                )
                            }
                        }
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
                        ctrl.inspectAllTabs(format = "default", maxCharsPerTab = maxPerTab, tabIds = args["tab_ids"]?.let { parseBrowserStringArray(it, "tab_ids") }).fold(
                            onSuccess = { ToolRunOutput(it) },
                            onFailure = { ToolRunOutput("inspect_all error: ${it.message}", isError = true) }
                        )
                    }

                    "markdown_all" -> {
                        val maxPerTab = int("max_chars_per_tab", 4500)
                        ctrl.inspectAllTabs(format = "markdown", maxCharsPerTab = maxPerTab, tabIds = args["tab_ids"]?.let { parseBrowserStringArray(it, "tab_ids") }).fold(
                            onSuccess = { ToolRunOutput(it) },
                            onFailure = { ToolRunOutput("markdown_all error: ${it.message}", isError = true) }
                        )
                    }

                    "search_all" -> {
                        val queries = args["queries"]?.let { parseBrowserStringArray(it, "queries") } ?: listOfNotNull(str("query"))
                        ctrl.searchAllTabs(
                            queries = queries, tabIds = args["tab_ids"]?.let { parseBrowserStringArray(it, "tab_ids") },
                            caseSensitive = bool("case_sensitive", false), maxMatches = int("max_matches", 5),
                            startOffset = int("start_offset", 0), maxCharsPerTab = int("max_chars_per_tab", 3500)
                        ).fold(onSuccess = { ToolRunOutput(it) }, onFailure = { ToolRunOutput("search_all error: ${it.message}", isError = true) })
                    }

                    "close" -> {
                        val rawBatchIds = args["tab_ids"]
                        if (rawBatchIds != null) {
                            val batchIds = parseBrowserStringArray(rawBatchIds, "tab_ids")
                            val extraSingle = str("tab_id")?.trim()?.takeIf { it.isNotEmpty() }
                            val targets = (batchIds + listOfNotNull(extraSingle)).distinct()
                            if (targets.isEmpty()) {
                                return ToolRunOutput("Pass at least one window ID in 'tab_ids' for action='close'", isError = true)
                            }
                            val closed = mutableListOf<String>()
                            val failed = mutableListOf<String>()
                            for (tid in targets) {
                                ctrl.closeAgentTab(tid).fold(
                                    onSuccess = { closed += "$tid ($it)" },
                                    onFailure = { failed += "$tid: ${it.message}" }
                                )
                            }
                            val msg = buildString {
                                if (closed.isNotEmpty()) appendLine("Closed ${closed.size} window(s): ${closed.joinToString("; ")}")
                                if (failed.isNotEmpty()) appendLine("Failed to close ${failed.size} window(s): ${failed.joinToString("; ")}")
                                append(ctrl.listTabsSummary())
                            }
                            ToolRunOutput(msg, isError = closed.isEmpty() && failed.isNotEmpty())
                        } else {
                            val tid = str("tab_id") ?: ctrl.activeAgentTabId.value
                            ctrl.closeAgentTab(tid).fold(
                                onSuccess = { ToolRunOutput("$it\n${ctrl.listTabsSummary()}") },
                                onFailure = { ToolRunOutput("Failed to close window: ${it.message}", isError = true) }
                            )
                        }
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
                                val safeData = com.forgemind.app.data.credentials.CredentialPrivacy.observationEverywhere(res.data)
                                ToolRunOutput(
                                    "Exported ${res.count} cookie(s) [${res.format}] for tab [${res.tabId ?: "?"}] (${res.url}):\n" +
                                        "Note: ${res.sharedJarNote}\n\n$safeData"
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
                        "Unknown browser_agent_tabs action: '$act'. Valid actions: open_parallel, list, new, switch, inspect_all, markdown_all, search_all, close, close_others, close_all, cookies_export, cookies_import, cookies_clear.",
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
                                val scrubbedData = com.forgemind.app.data.credentials.CredentialPrivacy.observationEverywhere(res.data)
                                var saveFailed = false
                                val savedNote = if (savePath != null) {
                                    workspaceManager.writeFile(
                                        env = resolveEnv(),
                                        path = savePath,
                                        content = scrubbedData,
                                        sessionId = sessionId,
                                        messageId = "browser_cookies",
                                        saveSnapshot = saveSnapshot,
                                        internalProject = internalProject,
                                        sshServer = str("server")
                                    ).fold(
                                        onSuccess = { "\n[Saved cookies to: $savePath]" },
                                        onFailure = {
                                            saveFailed = true
                                            "\n[Failed to save cookies to $savePath: ${it.message}]"
                                        }
                                    )
                                } else ""
                                ToolRunOutput(
                                    "Exported ${res.count} cookie(s) [${res.format}] for tab [${res.tabId ?: "?"}] (${res.url})\n" +
                                        "Note: ${res.sharedJarNote}$savedNote\n\n$scrubbedData",
                                    isError = saveFailed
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
                AgentBrowserController.unsupportedSchemeReason(rawUrl)?.let { reason ->
                    return ToolRunOutput(
                        text = reason,
                        isError = true,
                        errorCode = AgentBrowserController.ERROR_UNSUPPORTED_URL_SCHEME,
                        retryable = false
                    )
                }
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
                        val scrubbedMd = com.forgemind.app.data.credentials.CredentialPrivacy.observationEverywhere(md)
                        var saveFailed = false
                        val savedNote = if (savePath != null) {
                            workspaceManager.writeFile(
                                env = resolveEnv(),
                                path = savePath,
                                content = scrubbedMd,
                                sessionId = sessionId,
                                messageId = "browser_md",
                                saveSnapshot = saveSnapshot,
                                internalProject = internalProject,
                                sshServer = str("server")
                            ).fold(
                                onSuccess = { "\n\n[Saved to file: $savePath]" },
                                onFailure = {
                                    saveFailed = true
                                    "\n\n[Failed to save to $savePath: ${it.message}]"
                                }
                            )
                        } else ""
                        ToolRunOutput(scrubbedMd + savedNote, isError = saveFailed)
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
                val expectedOrigin = str("expected_origin")?.trim()?.takeIf { it.isNotEmpty() }
                if (expectedOrigin != null) {
                    val want = com.forgemind.app.web.AgentBrowserController.normalizeOrigin(expectedOrigin)
                    val actual = ctrl.currentTabOrigin(tabId)
                    if (!want.equals(actual, ignoreCase = true)) {
                        return ToolRunOutput(
                            text = "browser_agent_act rejected (ORIGIN_MISMATCH): expected origin '$want', actual '$actual' on tab '${tabId ?: "active"}'.",
                            isError = true,
                            errorCode = "ORIGIN_MISMATCH",
                            structuredData = buildJsonObject {
                                put("ok", JsonPrimitive(false))
                                put("error_code", JsonPrimitive("ORIGIN_MISMATCH"))
                                put("expected_origin", JsonPrimitive(want))
                                put("actual_origin", JsonPrimitive(actual))
                                tabId?.let { put("tab_id", JsonPrimitive(it)) }
                            }
                        )
                    }
                }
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
                val stepsArr = args["steps"] as? JsonArray
                    ?: return ToolRunOutput("Missing required parameter: steps array", isError = true)
                val parsedSteps = parseBrowserBatchSteps(stepsArr)
                if (parsedSteps.isEmpty()) {
                    return ToolRunOutput("Parameter 'steps' is empty or contains no valid actions", isError = true)
                }
                val limit = com.forgemind.app.web.AgentBrowserController.BATCH_STEP_LIMIT
                val requested = parsedSteps.size
                val allowPartial = bool("allow_partial", false)
                val tabId = str("tab_id")
                if (requested > limit && !allowPartial) {
                    return ToolRunOutput(
                        text = "browser_agent_batch rejected before execution: $requested steps exceeds batch limit of $limit (0 steps executed). Split into packets of <= $limit steps or pass allow_partial=true explicitly.",
                        isError = true,
                        errorCode = "BATCH_LIMIT_EXCEEDED",
                        structuredData = buildJsonObject {
                            put("ok", JsonPrimitive(false))
                            put("error_code", JsonPrimitive("BATCH_LIMIT_EXCEEDED"))
                            put("requested", JsonPrimitive(requested))
                            put("limit", JsonPrimitive(limit))
                            put("executed", JsonPrimitive(0))
                            put("succeeded", JsonPrimitive(0))
                            put("failed", JsonPrimitive(0))
                            put("skipped", JsonPrimitive(requested))
                            put("partial", JsonPrimitive(false))
                            put("continuation", buildJsonObject {
                                put("next_step_index", JsonPrimitive(0))
                                put("next_step_number", JsonPrimitive(1))
                                put("remaining_steps", JsonPrimitive(requested))
                            })
                        }
                    )
                }
                val ctrl = browserController ?: return ToolRunOutput("Browser controller is unavailable", isError = true)
                val expectedOrigin = str("expected_origin")?.trim()?.takeIf { it.isNotEmpty() }
                if (expectedOrigin != null) {
                    val want = com.forgemind.app.web.AgentBrowserController.normalizeOrigin(expectedOrigin)
                    val actual = ctrl.currentTabOrigin(tabId)
                    if (!want.equals(actual, ignoreCase = true)) {
                        return ToolRunOutput(
                            text = "browser_agent_batch rejected before execution (ORIGIN_MISMATCH): expected origin '$want', actual '$actual' on tab '${tabId ?: "active"}'.",
                            isError = true,
                            errorCode = "ORIGIN_MISMATCH",
                            structuredData = buildJsonObject {
                                put("ok", JsonPrimitive(false))
                                put("error_code", JsonPrimitive("ORIGIN_MISMATCH"))
                                put("expected_origin", JsonPrimitive(want))
                                put("actual_origin", JsonPrimitive(actual))
                                put("requested", JsonPrimitive(requested))
                                put("executed", JsonPrimitive(0))
                                put("skipped", JsonPrimitive(requested))
                                tabId?.let { put("tab_id", JsonPrimitive(it)) }
                            }
                        )
                    }
                }
                val turboOpt = (args["turbo"] as? JsonPrimitive)?.booleanOrNull
                val stopOnErr = bool("stop_on_error", true)
                val retInspect = bool("return_inspect", true)
                val retMd = bool("return_markdown", false)
                val maxChars = int("max_chars", 8000)

                ctrl.executeBatch(
                    steps = parsedSteps,
                    turbo = turboOpt,
                    stopOnError = stopOnErr,
                    returnInspect = retInspect,
                    returnMarkdown = retMd,
                    maxChars = maxChars,
                    tabId = tabId,
                    parallel = bool("parallel", false),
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
                        val partial = requested > limit
                        val executed = outcome.executedSteps.coerceAtLeast(0)
                        val skipped = (requested - executed).coerceAtLeast(0)
                        val cutNote = if (partial) {
                            "\n\n[PARTIAL EXECUTION (allow_partial=true): executed $executed of $requested requested steps (batch limit is $limit, skipped=$skipped). Continue from step ${limit + 1} in the next browser_agent_batch call.]"
                        } else ""
                        val failedBatch = outcome.hadError && stopOnErr
                        ToolRunOutput(
                            text = outcome.summaryText + cutNote,
                            isError = failedBatch,
                            errorCode = if (failedBatch) "BROWSER_BATCH_STEP_FAILED" else null,
                            outgoingAttachments = atts,
                            structuredData = buildJsonObject {
                                put("ok", JsonPrimitive(!failedBatch))
                                put("requested", JsonPrimitive(requested))
                                put("limit", JsonPrimitive(limit))
                                put("executed", JsonPrimitive(executed))
                                put("succeeded", JsonPrimitive(outcome.succeededSteps))
                                put("failed", JsonPrimitive(outcome.failedSteps))
                                put("skipped", JsonPrimitive(skipped))
                                put("partial", JsonPrimitive(partial))
                                outcome.stoppedAtStep?.let { put("stopped_at", JsonPrimitive(it)) }
                                if (skipped > 0) {
                                    put("continuation", buildJsonObject {
                                        val nextIdx = outcome.stoppedAtStep ?: executed
                                        put("next_step_index", JsonPrimitive(nextIdx))
                                        put("next_step_number", JsonPrimitive(nextIdx + 1))
                                        put("remaining_steps", JsonPrimitive(skipped))
                                    })
                                }
                            }
                        )
                    },
                    onFailure = { ToolRunOutput("browser_agent_batch error: ${it.message}", isError = true, errorCode = "BROWSER_BATCH_ERROR") }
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
                    onFailure = {
                        val code=(it as? com.forgemind.app.web.BrowserScreenshotException)?.code ?: "BROWSER_SCREENSHOT_FAILED"
                        ToolRunOutput("browser_agent_screenshot error: ${it.message}",isError=true,errorCode=code,retryable=false,
                            structuredData=buildJsonObject {put("error_code",code);put("screenshot_saved",false)})
                    }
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
                    "status" -> {
                        ToolRunOutput(
                            "User view mode: ${if (ctrl.agentModeEnabled.value) "Watching Agent (Live)" else "In Regular Browser"}\n" +
                                "Shared high-speed mode (⚡ Turbo): ${if (ctrl.turboModeEnabled.value) "ON (⚡ Turbo badge visible to user)" else "off"}\n" +
                                "Captured network requests across tabs: ${ctrl.totalNetworkLogCount()}\n" +
                                "${ctrl.listTabsSummary()}\n" +
                                "Last agent action: ${ctrl.lastActionBanner.value ?: "none"}"
                        )
                    }
                    else -> ToolRunOutput("Unknown browser mode action. Use status, logs, network, home, turbo_on or turbo_off.", isError = true)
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
                val act = (str("action") ?: "open").trim().lowercase()
                if (act == "close") {
                    val targetTabId = str("tab_id")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return ToolRunOutput("Missing required parameter: tab_id for terminal_open_tab(action='close')", isError = true, errorCode = "MISSING_TAB_ID")
                    if (targetTabId.equals("embedded", ignoreCase = true)) {
                        return ToolRunOutput("Cannot close the built-in 'embedded' AI shell.", isError = true, errorCode = "INVALID_TAB_ID")
                    }
                    val existingTab = tm.tabs.value.firstOrNull { it.id == targetTabId }
                        ?: return ToolRunOutput("Terminal tab '$targetTabId' is not open.", isError = true, errorCode = "TAB_NOT_FOUND")
                    runCatching { tm.closeManagedTermux(targetTabId) }.fold(
                        onSuccess = {
                            val remaining = tm.tabs.value.size
                            ToolRunOutput(
                                text = "Closed interactive terminal tab id=$targetTabId (${existingTab.title}, mode=${existingTab.mode.name}). Remaining tabs: $remaining.",
                                structuredData = buildJsonObject {
                                    put("ok", JsonPrimitive(true))
                                    put("action", JsonPrimitive("close"))
                                    put("closed_tab_id", JsonPrimitive(targetTabId))
                                    put("remaining_tabs", JsonPrimitive(remaining))
                                }
                            )
                        },
                        onFailure = {
                            ToolRunOutput("Failed to close terminal tab '$targetTabId': ${it.message}", isError = true, errorCode = "TERMINAL_CLOSE_FAILED")
                        }
                    )
                } else if (act != "open") {
                    ToolRunOutput("Unknown terminal_open_tab action '$act'. Use 'open' or 'close'.", isError = true, errorCode = "INVALID_ACTION")
                } else {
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
                            val found = profiles.firstOrNull {
                                it.id.equals(hint, ignoreCase = true) || it.name.equals(hint, ignoreCase = true)
                            } ?: return ToolRunOutput("SSH profile '$hint' was not found among configured profiles.", isError = true)
                            if (!found.enabled) {
                                return ToolRunOutput("SSH profile '${found.name}' is disabled in Settings.", isError = true)
                            }
                            found
                        } else {
                            termuxBridge.activeProfile.takeIf { it.enabled }
                                ?: return ToolRunOutput("No enabled SSH profile is available.", isError = true)
                        }
                        tm.openSshTerminal(profile, title ?: profile.name)
                    } else {
                        val dir = workspaceManager.getInternalProjectDir(internalProject)
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            tm.openLocalShell(dir, title ?: "Local Shell")
                        }
                    }
                    delay(350)
                    ToolRunOutput(
                        text = "Opened background terminal tab id=$tabId (mode=$modeStr).",
                        structuredData = buildJsonObject {
                            put("ok", JsonPrimitive(true))
                            put("action", JsonPrimitive("open"))
                            put("tab_id", JsonPrimitive(tabId))
                            put("mode", JsonPrimitive(modeStr))
                        }
                    )
                }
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
                val folderFilter = str("folder_id")?.trim()?.takeIf { it.isNotEmpty() }
                val folders = database.folderDao().getAll()
                val allLight = database.sessionDao().getLightAll()
                val activeByFolder = allLight.filter { !it.isArchived && !it.folderId.isNullOrBlank() }.groupingBy { it.folderId!! }.eachCount()
                val archivedByFolder = allLight.filter { it.isArchived && !it.folderId.isNullOrBlank() }.groupingBy { it.folderId!! }.eachCount()
                val archiveCfg = settingsRepo?.chatArchiveSettings?.value ?: com.forgemind.app.data.model.ChatArchiveSettings()
                val sessions = allLight
                    .filter { includeArchived || !it.isArchived }
                    .filter { folderFilter == null || it.folderId == folderFilter }
                    .sortedWith(compareByDescending<ChatSessionEntity> { it.id == sessionId }
                        .thenByDescending { it.updatedAt }.thenBy { it.id })
                val offset = int("offset", 0).coerceAtLeast(0)
                val page = sessions.drop(offset).take(int("limit", 40).coerceIn(1,100))
                ToolRunOutput(buildJsonObject {
                    put("current_session_id",sessionId.takeIf { it.isNotBlank() }?.let(::JsonPrimitive) ?: JsonNull)
                    put("total_sessions",sessions.size);put("offset",offset)
                    put("next_offset",(offset + page.size).takeIf { it < sessions.size && page.isNotEmpty() }?.let(::JsonPrimitive) ?: JsonNull)
                    put("sessions",buildJsonArray { page.forEach { chat -> add(buildJsonObject {
                        put("id",chat.id);put("session_id",chat.id);put("title",chat.title)
                        put("is_current",chat.id == sessionId);put("is_archived",chat.isArchived)
                        put("is_pinned",chat.isPinned);put("workspace_env",chat.workspaceEnv)
                        put("folder_id",chat.folderId?.let(::JsonPrimitive) ?: JsonNull)
                        put("updated_at_epoch_ms",chat.updatedAt)
                    }) } })
                    put("folders",buildJsonArray { folders.forEach { folder ->
                        val pol = archiveCfg.effectiveFolderPolicy(folder.id)
                        add(buildJsonObject {
                            put("id",folder.id);put("name",folder.name)
                            put("parent_id",folder.parentId?.let(::JsonPrimitive) ?: JsonNull)
                            put("active_count", activeByFolder[folder.id] ?: 0)
                            put("archived_count", archivedByFolder[folder.id] ?: 0)
                            put("archive_mode", pol.mode.name)
                            put("shared_context_enabled", pol.sharedContextEnabled)
                            put("show_archive_inline", pol.showArchiveInline)
                            put("include_subfolders", pol.includeSubfolders)
                        })
                    } })
                    put("usage","chat_read_session({}) reads the calling chat directly. Supply session_id only for another chat. Use chat_search_history(query=..., scope='folder') to search active+archived chats in a folder database.")
                }.toString())
            }

            "chat_search_history" -> {
                val query = str("query")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return ToolRunOutput("Missing required parameter: query", isError = true)
                val scope = str("scope")?.trim()?.lowercase() ?: "current"
                require(scope in setOf("current","folder","all")) { "scope: current | folder | all" }
                require(scope == "current" || str("session_id").isNullOrBlank()) { "Choose scope=folder|all OR a session_id" }
                val explicitFolder = str("folder_id")?.trim()?.takeIf { it.isNotEmpty() }
                val targetSidForCurrent = if (scope == "current") ChatHistoryReadPolicy.target(str("session_id"), sessionId) else null
                if (scope == "current" && targetSidForCurrent == com.forgemind.app.mcp.ForgeMcpHostServer.MCP_HOST_SESSION_ID) {
                    return com.forgemind.app.mcp.ForgeMcpHostServer.missingSessionContextOutput("chat_search_history", allowAllScope = true)
                }
                if (scope == "folder" && explicitFolder == null &&
                    (sessionId == com.forgemind.app.mcp.ForgeMcpHostServer.MCP_HOST_SESSION_ID || sessionId.isBlank())
                ) {
                    return com.forgemind.app.mcp.ForgeMcpHostServer.missingSessionContextOutput("chat_search_history", allowAllScope = true)
                }
                val database = db ?: return ToolRunOutput("Database is unavailable", isError = true)
                val limit = int("limit",15).coerceIn(1,40)
                val offset = int("offset",0)
                require(offset in 0..100000) { "offset: 0..100000" }
                val sessions = database.sessionDao().getLightAll().associateBy { it.id }

                var resolvedSid: String? = null
                var resolvedFolderId: String? = null
                var resolvedFolderName: String? = null
                var folderActiveCount: Int? = null
                var folderArchivedCount: Int? = null

                val candidates: List<ChatMessageEntity>
                val matchingTitles: List<ChatSessionEntity>

                when (scope) {
                    "folder" -> {
                        val targetFolderId = explicitFolder ?: sessions[sessionId]?.folderId?.trim()?.takeIf { it.isNotEmpty() }
                        if (targetFolderId == null) {
                            return ToolRunOutput(
                                "Calling chat is not in a folder; pass folder_id or use scope=all",
                                isError = true,
                                errorCode = "NO_FOLDER_CONTEXT"
                            )
                        }
                        val folders = database.folderDao().getAll()
                        val folder = folders.firstOrNull { it.id == targetFolderId }
                            ?: return ToolRunOutput("Folder '$targetFolderId' not found", isError = true, errorCode = "FOLDER_NOT_FOUND")
                        val archiveCfg = settingsRepo?.chatArchiveSettings?.value ?: com.forgemind.app.data.model.ChatArchiveSettings()
                        val policy = archiveCfg.effectiveFolderPolicy(folder.id)
                        val includeSub = (args["include_subfolders"] as? JsonPrimitive)?.booleanOrNull ?: policy.includeSubfolders
                        val targetFolderIds = if (includeSub) {
                            com.forgemind.app.data.db.FolderHierarchy.descendants(folder.id, folders)
                        } else {
                            setOf(folder.id)
                        }
                        val folderSessions = sessions.values.filter { it.folderId in targetFolderIds }
                        resolvedFolderId = folder.id
                        resolvedFolderName = folder.name
                        folderActiveCount = folderSessions.count { !it.isArchived }
                        folderArchivedCount = folderSessions.count { it.isArchived }
                        val found = mutableListOf<ChatMessageEntity>()
                        for (fs in folderSessions) {
                            val msgs = database.messageDao().getForSession(fs.id)
                            val eligible = ContextExclusionPolicy.eligible(msgs)
                            for (m in eligible) {
                                if (m.role != LlmRole.SYSTEM.name && !m.excludedFromContext && m.content.contains(query, true)) {
                                    found += m
                                }
                            }
                        }
                        candidates = found.sortedWith(compareByDescending<ChatMessageEntity> { it.createdAt }.thenByDescending { it.id })
                        matchingTitles = folderSessions.filter { it.title.contains(query, true) }
                            .sortedWith(compareByDescending<ChatSessionEntity> { it.updatedAt }.thenBy { it.id })
                    }
                    "all" -> {
                        candidates = database.messageDao().searchMessages(query, offset + limit + 1)
                            .filterNot { it.excludedFromContext }
                        matchingTitles = sessions.values.filter { it.title.contains(query, true) }
                            .sortedWith(compareByDescending<ChatSessionEntity> { it.updatedAt }.thenBy { it.id })
                    }
                    else -> {
                        val sid = targetSidForCurrent
                        if (sid != null && database.sessionDao().getById(sid) == null) {
                            return ToolRunOutput("Chat session '$sid' not found", isError = true, errorCode = "SESSION_NOT_FOUND")
                        }
                        resolvedSid = sid
                        candidates = if (sid == null) {
                            database.messageDao().searchMessages(query, offset + limit + 1)
                        } else {
                            database.messageDao().getForSession(sid)
                                .filter { it.role != LlmRole.SYSTEM.name && it.content.contains(query, true) }
                                .sortedWith(compareByDescending<ChatMessageEntity> { it.createdAt }.thenByDescending { it.id })
                        }
                        matchingTitles = sessions.values.filter { (sid == null || it.id == sid) && it.title.contains(query, true) }
                            .sortedWith(compareByDescending<ChatSessionEntity> { it.updatedAt }.thenBy { it.id })
                    }
                }

                val page = candidates.drop(offset).take(limit)
                ToolRunOutput(buildJsonObject {
                    put("scope",scope)
                    put("session_id",resolvedSid?.let(::JsonPrimitive) ?: JsonNull)
                    resolvedFolderId?.let { put("folder_id", it) }
                    resolvedFolderName?.let { put("folder_name", it) }
                    folderActiveCount?.let { put("folder_active_sessions", it) }
                    folderArchivedCount?.let { put("folder_archived_sessions", it) }
                    put("query",query);put("offset",offset);put("returned_hits",page.size)
                    put("next_offset",(offset+page.size).takeIf { it < candidates.size }?.let(::JsonPrimitive) ?: JsonNull)
                    put("hits",buildJsonArray { page.forEach { message -> add(buildJsonObject {
                        val at=message.content.indexOf(query,ignoreCase=true).coerceAtLeast(0)
                        val part=ChatHistoryReadPolicy.slice(message.content,(at-100).coerceAtLeast(0),600)
                        val owner = sessions[message.sessionId]
                        put("session_id",message.sessionId)
                        put("session_title",owner?.title ?: message.sessionId)
                        put("folder_id",owner?.folderId?.let(::JsonPrimitive) ?: JsonNull)
                        put("is_archived",owner?.isArchived == true)
                        put("message_id",message.id);put("role",message.role);put("content_chars",message.content.length)
                        put("match_offset_char",at);put("preview_offset_char",part.offset);put("preview",part.text)
                    }) } })
                    put("matching_titles_total",matchingTitles.size)
                    put("matching_titles_omitted",(matchingTitles.size-40).coerceAtLeast(0))
                    put("matching_titles",buildJsonArray { matchingTitles.take(40).forEach {
                        add(buildJsonObject {
                            put("session_id",it.id);put("title",it.title)
                            put("folder_id",it.folderId?.let(::JsonPrimitive) ?: JsonNull)
                            put("is_archived",it.isArchived)
                        })
                    } })
                    put("usage","Default scope is the calling chat. Use scope=folder for all active+archived chats in the folder (or folder_id=...), scope=all for the entire archive, or session_id for one chat. Read originals with chat_read_session(session_id=..., message_id=...).")
                }.toString())
            }

            "chat_read_session" -> {
                val sid = ChatHistoryReadPolicy.target(str("session_id"),sessionId)
                if (sid == com.forgemind.app.mcp.ForgeMcpHostServer.MCP_HOST_SESSION_ID) {
                    return com.forgemind.app.mcp.ForgeMcpHostServer.missingSessionContextOutput("chat_read_session")
                }
                val database = db ?: return ToolRunOutput("Database is unavailable", isError = true)
                val chat = database.sessionDao().getById(sid)
                    ?: return ToolRunOutput("Chat session '$sid' not found", isError = true, errorCode = "SESSION_NOT_FOUND")
                ToolRunOutput(ChatHistoryReadPolicy.read(chat,database.messageDao().getForSession(sid),sessionId,
                    messageId=str("message_id"),field=str("field") ?: "content",
                    offsetMessages=int("offset_messages",0),offsetChar=int("offset_char",0),
                    limitMessages=int("limit_messages",20),limitChars=int("limit_chars",12000),
                    allBranches=bool("all_branches",false)).toString())
            }

            "chat_read_instructions" -> ToolRunOutput(onReadCurrentInstructions(sessionId, args).toString())

            "chat_manage" -> handleChatManage(args, sessionId, userConfirmed, ::str, ::int, ::bool)

            "chat_export_markdown" -> {
                val sid = ChatHistoryReadPolicy.target(str("session_id"),sessionId)
                if (sid == com.forgemind.app.mcp.ForgeMcpHostServer.MCP_HOST_SESSION_ID) {
                    return com.forgemind.app.mcp.ForgeMcpHostServer.missingSessionContextOutput("chat_export_markdown")
                }
                val database = db ?: return ToolRunOutput("Database is unavailable", isError = true)
                val am = archiveManager ?: return ToolRunOutput("ArchiveManager is unavailable", isError = true)
                val s = database.sessionDao().getById(sid)
                    ?: return ToolRunOutput("Session '$sid' not found", isError = true, errorCode = "SESSION_NOT_FOUND")
                val msgs = database.messageDao().getForSession(sid)
                val md = am.exportSessionToMarkdown(s, msgs)
                val safeName = (str("filename")?.trim()?.ifBlank { null }
                    ?: "${WorkspaceManager.TEMP_EXPORTS_REL}/chat_${s.id.take(8)}.md")
                    .replace("..", "_")
                workspaceManager.writeFile(
                    env = WorkspaceEnvType.INTERNAL,
                    path = safeName,
                    content = md,
                    sessionId = sessionId,
                    messageId = "chat_export",
                    saveSnapshot = saveSnapshot,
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
                val explicitSid = str("session_id")?.trim()?.takeIf { it.isNotEmpty() && !it.equals("current", ignoreCase = true) }
                val targetSid = explicitSid ?: sessionId
                if (targetSid == com.forgemind.app.mcp.ForgeMcpHostServer.MCP_HOST_SESSION_ID) {
                    return com.forgemind.app.mcp.ForgeMcpHostServer.missingSessionContextOutput("context_compact")
                }
                val mode = str("mode")?.trim()?.lowercase()?.ifBlank { "auto" } ?: "auto"
                val keepMessages = (args["keep_messages"] as? JsonPrimitive)?.intOrNull
                onCompactContext(targetSid, mode, keepMessages).fold(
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
                        if (tts.isVoiceInputSuppressingAutoSpeak()) {
                            return ToolRunOutput("Voice input is currently active; skipped TTS playback to avoid interrupting the microphone.")
                        }
                        val txt = str("text")?.trim()?.takeIf { it.isNotEmpty() }
                            ?: return ToolRunOutput("Specify text to speak", isError = true)
                        tts.speak(null, txt, v)
                        ToolRunOutput("Started TTS playback (${txt.length} chars, engine: ${v.ttsProvider.label}).")
                    }
                    "stop" -> {
                        tts.stop()
                        ToolRunOutput("Stopped TTS playback.")
                    }
                    "status" -> {
                        ToolRunOutput(
                            "TTS status: speaking=${tts.isSpeaking.value}, engine=${v.ttsProvider.label}, " +
                                "speed=${v.ttsSpeed}x, autoSpeak=${v.autoSpeakReplies}, " +
                                "STT=${v.sttProvider.label} (autoFallback=${v.sttAutoFallback})",
                            structuredData=buildJsonObject {
                                put("app_package",com.forgemind.app.BuildConfig.APPLICATION_ID)
                                put("app_version_code",com.forgemind.app.BuildConfig.VERSION_CODE)
                                put("live_diagnostics",buildJsonArray {
                                    com.forgemind.app.voice.realtime.VoiceConnectionDiagnostics.snapshot().forEach {add(JsonPrimitive(it))}
                                })
                            }
                        )
                    }
                    else -> ToolRunOutput("Unknown voice action. Use speak, stop or status.", isError = true)
                }
            }

            "agent_workspace_status" -> handleAgentWorkspaceStatus(args, defaultEnv, internalProject, sessionId, ::str, ::int, ::bool)

            "session_audit_log" -> {
                val targetSid = ChatHistoryReadPolicy.target(str("session_id"),sessionId)
                if (targetSid == com.forgemind.app.mcp.ForgeMcpHostServer.MCP_HOST_SESSION_ID) {
                    return com.forgemind.app.mcp.ForgeMcpHostServer.missingSessionContextOutput("session_audit_log")
                }
                val database = db ?: return ToolRunOutput("Database is unavailable", isError = true, errorCode = "DB_UNAVAILABLE")
                if (!database.openHelper.readableDatabase.query("SELECT 1 FROM chat_sessions WHERE id=?",arrayOf(targetSid)).use {it.moveToFirst()})
                    return ToolRunOutput("Chat session '$targetSid' not found", isError = true, errorCode = "SESSION_NOT_FOUND")
                val limit = int("limit", 40).coerceIn(1, 100)
                val category = (str("category") ?: "all").trim().lowercase()
                val onlyErrors = bool("only_errors", false)
                val before = str("before_message_id")?.trim()?.takeIf { it.isNotEmpty() }
                val beforeChild = str("before_child_id")?.trim()?.takeIf { it.isNotEmpty() }
                val hasContinuation = before != null || beforeChild != null
                val includeTools = bool("include_tools", true)
                val includeSnapshots = !hasContinuation && bool("include_snapshots",true)
                val includeCodeModeChildren = bool("include_codemode_children", before == null || beforeChild != null)
                val includeApprovals = bool("include_approvals", !hasContinuation || beforeChild != null)
                require(category in com.forgemind.app.data.history.ActionJournalSql.categories || category=="snapshots") { "Unknown audit category '$category'" }
                require(category!="snapshots" || !hasContinuation) { "before_message_id/before_child_id continues tool/child results, not snapshots" }
                val store=com.forgemind.app.data.history.RoomActionJournalStore(database)
                val journal=com.forgemind.app.data.history.SessionActionJournal(store)
                val page=if(category=="snapshots" || !includeTools) null else journal.page(targetSid,before,limit,onlyErrors=onlyErrors,category=category)
                val fmt = SimpleDateFormat("HH:mm:ss dd.MM", Locale.getDefault())
                val events=mutableListOf<com.forgemind.app.data.history.ActionAuditEntry>()
                val structuredById = linkedMapOf<String, JsonObject>()
                for (row in page?.rows.orEmpty().asReversed()) {
                    val snippet=formatAuditSnippet(row.tool,journal.preview(targetSid,row.messageId))
                    val cat = classifyAuditTool(row.tool)
                    val line = "[${fmt.format(Date(row.createdAt))}] [$cat/${if(row.isError) "ERR" else "OK"}] ${row.tool} event_id=${row.messageId} message_id=${row.messageId} -> $snippet"
                    events+=com.forgemind.app.data.history.ActionAuditEntry(row.createdAt,row.orderIndex,row.messageId,line,row.messageId)
                    structuredById[row.messageId] = buildJsonObject {
                        put("kind", JsonPrimitive("tool"))
                        put("id", JsonPrimitive(row.messageId))
                        put("event_id", JsonPrimitive(row.messageId))
                        put("message_id", JsonPrimitive(row.messageId))
                        put("tool", JsonPrimitive(row.tool))
                        put("category", JsonPrimitive(cat))
                        put("ok", JsonPrimitive(!row.isError))
                        put("is_error", JsonPrimitive(row.isError))
                        put("created_at", JsonPrimitive(row.createdAt))
                        put("preview", JsonPrimitive(snippet))
                    }
                }
                val childPage = if ((includeCodeModeChildren || includeApprovals) && category != "snapshots" && codeModeAuditStore != null) {
                    codeModeAuditStore.queryPage(
                        sessionId = targetSid,
                        category = category,
                        onlyErrors = onlyErrors,
                        limit = limit,
                        beforeChildId = beforeChild,
                        includeApprovals = includeApprovals,
                        includeToolCalls = includeCodeModeChildren
                    )
                } else null
                val pendingApprovalIds=pendingApprovalsProvider(targetSid).mapNotNull {
                    it.jsonObject["approval_id"]?.jsonPrimitive?.contentOrNull}.toSet()
                val childIdsOnPage = HashSet<String>()
                if (childPage != null) {
                    for (ev in childPage.events) {
                        childIdsOnPage += ev.id
                        if (ev.kind == "approval") {
                            val line="[${fmt.format(Date(ev.createdAt))}] [approval/${ev.approvalStatus}] ${ev.toolName} approval_id=${ev.approvalId} wait_ms=${ev.durationMs}"
                            events += com.forgemind.app.data.history.ActionAuditEntry(ev.createdAt,1_000_000+ev.callIndex,ev.id,line,null)
                            structuredById[ev.id]=buildJsonObject {
                                put("kind","approval");put("category","approval");put("event_id",ev.id);put("tool",ev.toolName)
                                put("approval_id",ev.approvalId ?: "");put("status",ev.approvalStatus ?: "unknown")
                                put("created_at",ev.createdAt);put("wait_ms",ev.durationMs);put("is_error",ev.isError)
                                ev.requestedAtMs?.let {put("requested_at_ms",it)}
                                ev.expiresAtMs?.let {put("expires_at_ms",it)}
                                ev.errorCode?.let {put("error_code",it)}
                                put("pending_now",ev.approvalId in pendingApprovalIds)
                                put("execution_result_included",false)
                            }
                            continue
                        }
                        val snapPart = ev.snapshotId?.let { " snapshot=$it" }.orEmpty()
                        val errPart = ev.errorCode?.let { " error_code=$it" }.orEmpty()
                        val line = "[${fmt.format(Date(ev.createdAt))}] [codemode-child/${ev.category}/${if (ev.isError) "ERR" else "OK"}] ${ev.toolName} event_id=${ev.id} parent=${ev.parentExecutionId} call=#${ev.callIndex} (${ev.durationMs}ms)$snapPart$errPart -> ${ev.preview}"
                        events += com.forgemind.app.data.history.ActionAuditEntry(
                            time = ev.createdAt,
                            order = 1_000_000 + ev.callIndex,
                            id = ev.id,
                            text = line,
                            messageId = null
                        )
                        structuredById[ev.id] = buildJsonObject {
                            put("kind", JsonPrimitive("codemode_child"))
                            put("id", JsonPrimitive(ev.id))
                            put("event_id", JsonPrimitive(ev.id))
                            put("parent_execution_id", JsonPrimitive(ev.parentExecutionId))
                            put("call_index", JsonPrimitive(ev.callIndex))
                            put("tool", JsonPrimitive(ev.toolName))
                            put("category", JsonPrimitive(ev.category))
                            put("ok", JsonPrimitive(ev.ok))
                            put("is_error", JsonPrimitive(ev.isError))
                            ev.errorCode?.let { put("error_code", JsonPrimitive(it)) }
                            put("duration_ms", JsonPrimitive(ev.durationMs))
                            put("created_at", JsonPrimitive(ev.createdAt))
                            ev.snapshotId?.let { put("snapshot_id", JsonPrimitive(it)) }
                            put("preview", JsonPrimitive(ev.preview))
                        }
                    }
                }
                if (includeSnapshots && !onlyErrors && category in setOf("all","snapshots","files")) {
                    for (snap in store.snapshotHeaders(targetSid,limit)) {
                        val line = "[${fmt.format(Date(snap.createdAt))}] [snapshot/${if(snap.restored) "restored" else "ready"}] event_id=${snap.id} id=${snap.id} ${snap.envType}:${snap.filePath} (existedBefore=${snap.fileExistedBefore})"
                        events+=com.forgemind.app.data.history.ActionAuditEntry(snap.createdAt,Int.MAX_VALUE,snap.id,line,null)
                        structuredById[snap.id] = buildJsonObject {
                            put("kind", JsonPrimitive("snapshot"))
                            put("id", JsonPrimitive(snap.id))
                            put("event_id", JsonPrimitive(snap.id))
                            put("snapshot_id", JsonPrimitive(snap.id))
                            put("env", JsonPrimitive(snap.envType))
                            put("path", JsonPrimitive(snap.filePath))
                            put("restored", JsonPrimitive(snap.restored))
                            put("existed_before", JsonPrimitive(snap.fileExistedBefore))
                            put("created_at", JsonPrimitive(snap.createdAt))
                        }
                    }
                }
                val view=com.forgemind.app.data.history.ActionAuditPaging.merge(page,events,limit)
                val sorted=view.rows
                val shownChildIds = sorted.mapNotNull { entry -> entry.id.takeIf { it in childIdsOnPage } }
                val hasMoreTools = view.hasMoreTools
                val hasMoreChildren = childPage != null && (childPage.hasMore || shownChildIds.size < childPage.events.size)
                val nextBeforeChildId = when {
                    !hasMoreChildren -> null
                    shownChildIds.isNotEmpty() -> shownChildIds.first()
                    else -> beforeChild
                }
                val nextBeforeMessageId = when {
                    !hasMoreTools -> null
                    view.nextBeforeId != null -> view.nextBeforeId
                    else -> before
                }
                val next=if(!hasMoreTools && !hasMoreChildren) null else buildJsonObject {
                    put("session_id",targetSid);put("category",category);put("limit",limit);put("include_snapshots",false)
                    put("include_tools", hasMoreTools)
                    put("include_codemode_children", hasMoreChildren && includeCodeModeChildren)
                    put("include_approvals", hasMoreChildren && includeApprovals)
                    if (onlyErrors) put("only_errors", true)
                    nextBeforeMessageId?.let { put("before_message_id", it) }
                    nextBeforeChildId?.let { put("before_child_id", it) }
                }
                val structured = buildJsonObject {
                    put("session_id", JsonPrimitive(targetSid))
                    put("category", JsonPrimitive(category))
                    put("only_errors", JsonPrimitive(onlyErrors))
                    put("count", JsonPrimitive(sorted.size))
                    put("has_more", JsonPrimitive(next != null))
                    put("entries", buildJsonArray {
                        sorted.forEach { entry ->
                            structuredById[entry.id]?.let { add(it) }
                        }
                    })
                    if (next != null) put("next_cursor", next) else put("next_cursor", JsonNull)
                }
                ToolRunOutput(buildString {
                    appendLine("=== SESSION AUDIT LOG (session_id=$targetSid, category=$category, entries=${sorted.size}) ===")
                    if(sorted.isEmpty()) appendLine("No stored entries on this page.")
                    sorted.forEach {appendLine(it.text)}
                    appendLine("Tool results are previews; approval entries are lifecycle metadata, not chat messages or completed actions. Read a full tool result with chat_read_session(session_id='$targetSid', message_id=..., field='content').")
                    if(next!=null) appendLine("next_cursor=$next")
                    if(includeSnapshots) appendLine("Rollback snapshots are limited to the latest saved entries; continuation reads older tool/child events only.")
                }.trimEnd(), structuredData = structured)
            }

            else -> null
        }
    }

    private suspend fun handleChatManage(
        args: JsonObject,
        sessionId: String,
        userConfirmed: Boolean,
        str: (String) -> String?,
        int: (String, Int) -> Int,
        bool: (String, Boolean) -> Boolean
    ): ToolRunOutput {
        val act = str("action")?.lowercase() ?: return ToolRunOutput("Missing required parameter: action", isError = true)
        val targetSid = ChatHistoryReadPolicy.target(str("session_id"),sessionId)
        if (targetSid == com.forgemind.app.mcp.ForgeMcpHostServer.MCP_HOST_SESSION_ID &&
            act !in setOf("create_folder", "update_folder", "create_session", "model_options")
        ) {
            return com.forgemind.app.mcp.ForgeMcpHostServer.missingSessionContextOutput("chat_manage")
        }
        val database = db ?: return ToolRunOutput("Database is unavailable", isError = true)
        return when (act) {
            "model_options" -> {
                val settings=settingsRepo ?: return ToolRunOutput("Provider settings unavailable",isError=true)
                val configs=settings.providerConfigs.value
                val favorites=com.forgemind.app.agent.FallbackModel.fromFavorites(settings.favoriteModels.value,configs,settings.agentSettings.value.localOnlyMode)
                val defaults=settings.agentSettings.value
                val data=buildJsonObject {
                    put("active_provider_id",settings.activeProviderId.value)
                    put("default_provider_id",defaults.newChatProviderId);put("default_model_id",defaults.newChatModelId)
                    put("providers",buildJsonArray {configs.values.forEach { cfg -> add(buildJsonObject {
                        put("provider_id",cfg.providerId)
                        put("name",cfg.customDisplayName.ifBlank {com.forgemind.app.data.model.ProviderType.findById(cfg.providerId)?.displayName ?: cfg.providerId})
                        put("selected_model_id",cfg.modelId)
                        put("known_models",buildJsonArray {(listOf(cfg.modelId)+cfg.savedModels+favorites.filter {it.providerId==cfg.providerId}.map {it.modelId})
                            .filter {it.isNotBlank()}.distinct().forEach {add(JsonPrimitive(it))}})
                    })}})
                    put("usage","Choose provider_id and model_id for create_session. known_models is a saved list, not an exhaustive live catalog. Ordinary sessions use text/agent models, never the calling Spark's Live model. Existing failure rotation uses favorite models; no new rotation engine is needed.")
                }
                ToolRunOutput(data.toString(),structuredData=data)
            }
            "handoff_get" -> {
                val chat = database.sessionDao().getById(targetSid)
                    ?: return ToolRunOutput("Chat not found", isError = true)
                val branch = ConversationBranching.resolve(database.messageDao().getForSession(targetSid),
                    chat.branchSelectionsJson).activeMessages
                val selected = com.forgemind.app.agent.HandoffModel(chat.providerId,
                    chat.modelId.ifBlank { settingsRepo?.getProviderConfig(chat.providerId)?.modelId.orEmpty() })
                val saved = com.forgemind.app.agent.ModelHandoffPolicy.latest(branch, selected)
                ToolRunOutput(saved?.let { (event, _) ->
                    val page = ModelHandoffPolicy.page(event.content, int("offset", 0), int("limit", 4000))
                    buildJsonObject {
                        put("message_id", event.id)
                        put("offset", page.offset)
                        put("next_offset", page.nextOffset?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
                        put("total_chars", event.content.length)
                        put("packet_json_slice", page.text)
                        put("usage", "Reassemble packet_json_slice pages, then parse JSON. Read original messages with chat_read_session(message_id=...). This is a snapshot, not permission to replay actions.")
                    }.toString()
                } ?: "No saved handoff for the selected model in this branch")
            }
            "plan_list_family" -> {
                val allSessions = database.sessionDao().getAll()
                val byId = allSessions.associateBy { it.id }
                if (targetSid !in byId) {
                    return ToolRunOutput("Session '$targetSid' not found", isError = true)
                }
                val graph = com.forgemind.app.data.history.ChatLineageResolver.loadFromDb(database, allSessions)
                val rootId = graph.rootOf(targetSid)
                val curParent = graph.lineageOf(targetSid)?.parentSessionId
                val familyIds = graph.familyOf(targetSid)
                val plans = com.forgemind.app.agent.tasks.TaskPlanRepository(com.forgemind.app.agent.tasks.RoomTaskPlanStorage(database))
                val familyPlanStates = familyIds.associateWith { fid ->
                    runCatching { plans.get(fid) }.getOrNull()
                }
                val payload = buildJsonObject {
                    put("current_session_id", JsonPrimitive(sessionId))
                    put("queried_session_id", JsonPrimitive(targetSid))
                    put("root_session_id", JsonPrimitive(rootId))
                    put("sessions", buildJsonArray {
                        for (fid in familyIds) {
                            val sess = byId[fid] ?: continue
                            val lin = graph.lineageOf(fid)
                            val st = familyPlanStates[fid]
                            val doneCount = st?.plan?.steps?.count { it.status == com.forgemind.app.agent.tasks.PlanStepStatus.DONE } ?: 0
                            val totalSteps = st?.plan?.steps?.size ?: 0
                            val relation = when {
                                fid == targetSid -> "self"
                                fid == rootId -> "root"
                                fid == curParent -> "parent"
                                lin?.parentSessionId == targetSid -> "child"
                                curParent != null && lin?.parentSessionId == curParent -> "sibling"
                                else -> "descendant"
                            }
                            add(buildJsonObject {
                                put("session_id", JsonPrimitive(fid))
                                put("title", JsonPrimitive(sess.title))
                                put("relation", JsonPrimitive(relation))
                                lin?.parentSessionId?.let { put("parent_session_id", JsonPrimitive(it)) }
                                lin?.relationKind?.let { put("relation_kind", JsonPrimitive(it.name)) }
                                if (st != null) {
                                    put("planning_enabled", JsonPrimitive(st.planningEnabled))
                                    put("revision", JsonPrimitive(st.revision))
                                    put("run_status", JsonPrimitive(st.status.name))
                                    put("goal", JsonPrimitive(st.plan.goal))
                                    put("completed_steps", JsonPrimitive(doneCount))
                                    put("total_steps", JsonPrimitive(totalSteps))
                                    put("unfinished", JsonPrimitive(st.unfinished))
                                }
                            })
                        }
                    })
                }
                ToolRunOutput(payload.toString(), structuredData = payload)
            }
            "plan_get", "plan_enable", "plan_reset", "plan_set", "plan_step" -> {
                val targetSess = database.sessionDao().getById(targetSid)
                    ?: return ToolRunOutput("Session '$targetSid' not found", isError = true)
                if (act != "plan_get" && targetSid != sessionId) {
                    val allSessions = database.sessionDao().getAll()
                    val graph = com.forgemind.app.data.history.ChatLineageResolver.loadFromDb(database, allSessions)
                    val inFamily = graph.areInSameFamily(sessionId, targetSid)
                    if (!inFamily && act in setOf("plan_set", "plan_step") && !userConfirmed) {
                        return ToolRunOutput(
                            "Session '$targetSid' (${targetSess.title}) is outside this chat's branch/child family; use plan_enable with owner approval or link it under this chat tree first.",
                            isError = true
                        )
                    }
                }
                try {
                    val plans = com.forgemind.app.agent.tasks.TaskPlanRepository(com.forgemind.app.agent.tasks.RoomTaskPlanStorage(database))
                    ToolRunOutput(plans.manage(targetSid, args, ownerConfirmed = userConfirmed))
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (failure: Exception) { ToolRunOutput("Task plan: ${failure.message}", isError = true) }
            }
            "create_folder" -> {
                val name = str("title")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return ToolRunOutput("Specify title for the folder", isError = true)
                val folder = ChatFolderEntity(id = UUID.randomUUID().toString(), name = name,
                    parentId = str("parent_folder_id")?.takeIf { it.isNotBlank() }, colorHex = str("color_hex").orEmpty())
                database.folderDao().upsert(folder)
                ToolRunOutput("Folder \"$name\" created (folder_id=${folder.id}).")
            }
            "update_folder" -> database.withTransaction {
                val id = str("folder_id") ?: return@withTransaction ToolRunOutput("Specify folder_id", isError = true)
                val current = database.folderDao().getById(id) ?: return@withTransaction ToolRunOutput("Folder not found", isError = true)
                val title = str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: current.name
                val parent = if ("parent_folder_id" in args) str("parent_folder_id")?.takeIf { it.isNotBlank() } else current.parentId
                val color = if ("color_hex" in args) str("color_hex").orEmpty() else current.colorHex
                database.folderDao().updateFolder(current.copy(name = title, parentId = parent, colorHex = color))
                ToolRunOutput("Folder updated (folder_id=$id).")
            }
            "create_session" -> {
                val title = str("title")?.trim()?.ifBlank { "New Chat" } ?: "New Chat"
                val cur = database.sessionDao().getById(sessionId)
                val settings=settingsRepo ?: return ToolRunOutput("Provider settings unavailable",isError=true)
                val choice=try { NewChatModelPolicy.resolve(settings.providerConfigs.value,settings.activeProviderId.value,
                    settings.agentSettings.value,cur,str("provider_id"),str("model_id")) }
                    catch(_:IllegalStateException) {return ToolRunOutput("Choose a configured text provider using chat_manage(action=model_options), then supply provider_id and model_id. No session was created.",isError=true)}
                    catch(_:IllegalArgumentException) {return ToolRunOutput("The chosen new-chat model is unavailable under current settings. No session was created.",isError=true)}
                val folderId = str("folder_id")?.takeIf { it.isNotBlank() } ?: cur?.folderId
                val relationArg = str("relation")?.trim()?.lowercase().orEmpty()
                val linkToParent = if (relationArg == "standalone") false else bool("link_to_parent", true)
                val explicitParentId = str("parent_session_id")?.trim()?.takeIf { it.isNotEmpty() }
                val allSessions = if (linkToParent) database.sessionDao().getAll() else emptyList()
                val graph = if (linkToParent) {
                    com.forgemind.app.data.history.ChatLineageResolver.loadFromDb(database, allSessions)
                } else null
                val resolvedParentId = when {
                    !linkToParent -> null
                    explicitParentId != null && database.sessionDao().getById(explicitParentId) != null -> explicitParentId
                    sessionId == com.forgemind.app.mcp.ForgeMcpHostServer.MCP_HOST_SESSION_ID -> null
                    relationArg == "sibling" -> graph?.lineageOf(sessionId)?.parentSessionId ?: sessionId
                    else -> sessionId
                }
                val parentSess = resolvedParentId?.let { database.sessionDao().getById(it) }
                val now = System.currentTimeMillis()
                val newSess = NewChatModelPolicy.ordinary(ChatSessionEntity(
                    id = UUID.randomUUID().toString(),
                    title = title,
                    folderId = folderId,
                    workspaceEnv = cur?.workspaceEnv ?: "internal",
                    workspacePath = cur?.workspacePath ?: "default",
                    createdAt = now,
                    updatedAt = now
                ),choice)
                database.withTransaction {
                    database.sessionDao().upsert(newSess)
                    if (resolvedParentId != null && parentSess != null) {
                        val meta = com.forgemind.app.data.history.ChatOriginMeta(
                            kind = com.forgemind.app.data.history.ChatRelationKind.FRAGMENT_BRANCH.name,
                            parentSessionId = resolvedParentId,
                            parentTitleSnapshot = parentSess?.title.orEmpty(),
                            createdAt = now,
                            mode = if (relationArg == "sibling") "sibling_chat" else "child_chat"
                        )
                        database.messageDao().upsert(
                            com.forgemind.app.data.history.ChatLineagePolicy.originRow(newSess.id, meta, now)
                        )
                    }
                }
                val rootId = if (resolvedParentId != null) graph?.rootOf(resolvedParentId) ?: resolvedParentId else newSess.id
                val data = buildJsonObject {
                    put("ok", JsonPrimitive(true))
                    put("session_id", JsonPrimitive(newSess.id))
                    put("title", JsonPrimitive(title))
                    put("provider_id",newSess.providerId);put("model_id",newSess.modelId);put("chat_mode",newSess.chatMode)
                    put("linked_to_family", JsonPrimitive(resolvedParentId != null))
                    resolvedParentId?.let { put("parent_session_id", JsonPrimitive(it)) }
                    put("root_session_id", JsonPrimitive(rootId))
                }
                ToolRunOutput(
                    text = "Created session \"$title\" (session_id=${newSess.id}" +
                        (resolvedParentId?.let { ", parent_session_id=$it, root_session_id=$rootId" } ?: "") + "). " +
                        "chat_mode=chat, provider_id=${newSess.providerId}, model_id=${newSess.modelId}.",
                    structuredData = data
                )
            }
            "rename_session" -> {
                val title = str("title")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return ToolRunOutput("Specify title", isError = true)
                database.sessionDao().getById(targetSid)
                    ?: return ToolRunOutput("Session '$targetSid' not found", isError = true)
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
                database.sessionDao().getById(targetSid)
                    ?: return ToolRunOutput("Session '$targetSid' not found", isError = true)
                database.sessionDao().setPinned(targetSid, act == "pin")
                ToolRunOutput(if (act == "pin") "Session $targetSid pinned." else "Session $targetSid unpinned.")
            }
            else -> ToolRunOutput("Unknown chat_manage action: $act", isError = true)
        }
    }

    private suspend fun handleAgentWorkspaceStatus(
        args: JsonObject,
        defaultEnv: WorkspaceEnvType,
        internalProject: String,
        sessionId: String,
        str: (String) -> String?,
        int: (String, Int) -> Int,
        bool: (String, Boolean) -> Boolean
    ): ToolRunOutput {
        val compact = bool("compact", false)
        val rawSections = parseStringListArg(args["sections"]).flatMap { it.split(',') }
            .map { it.trim().lowercase() }.filter { it.isNotEmpty() }.map {
                when (it) {
                    "env", "environments", "helper" -> "runtime"
                    "commands", "async_tasks" -> "tasks"
                    "tabs" -> "browser"
                    else -> it
                }
            }.toSet()
        fun includeSection(name: String): Boolean = rawSections.isEmpty() || name in rawSections
        val maxTasks = int("max_tasks", if (compact) 3 else 10).coerceIn(0, 50)
        val maxSnapshots = int("max_snapshots", if (compact) 3 else 8).coerceIn(0, 50)
        val includeEditorContent = bool("include_editor_content", false)
        val cleanupScope = str("cleanup_scope")?.trim()?.takeIf { it.isNotEmpty() }
        val stopPreview = bool("stop_preview", false)
        val resetBrowser = bool("reset_browser_tabs", false)
        val closeTerminalIds = parseStringListArg(args["close_terminal_tab_ids"])
        val cleanupDryRun = bool("cleanup_dry_run", false)
        if (rawSections == setOf("approvals")) {
            if(cleanupScope!=null || stopPreview || resetBrowser || closeTerminalIds.isNotEmpty()) return ToolRunOutput(
                "The approvals projection is read-only; use a separate explicit cleanup request.",true,errorCode="INVALID_ARGUMENTS",retryable=false)
            val pending=pendingApprovalsProvider(sessionId)
            val data=buildJsonObject {
                put("pending_approvals",pending);put("pending_approvals_scope","calling_chat")
                put("captured_at_ms",System.currentTimeMillis())
                put("approval_wait_limit_ms",com.forgemind.app.data.model.PendingApproval.DEFAULT_MAX_APPROVAL_WAIT_MS)
                put("counts",buildJsonObject {put("pending_approvals",pending.size)})
            }
            return ToolRunOutput(data.toString(),structuredData=data)
        }
        val cleanupNotes = mutableListOf<String>()
        var removedTempEntries = 0
        var previewStopped = false
        var browserReset = false
        val closedTerminalTabs = mutableListOf<String>()

        if (cleanupScope != null) {
            val tempRoot = File(workspaceManager.getInternalProjectDir(internalProject), WorkspaceManager.TEMP_ROOT_REL).canonicalFile
            if (cleanupScope.equals("all_temp", ignoreCase = true) || cleanupScope == "*") {
                val children = tempRoot.listFiles().orEmpty()
                removedTempEntries = children.size
                if (!cleanupDryRun) {
                    children.forEach { it.deleteRecursively() }
                }
                cleanupNotes += "${if (cleanupDryRun) "[DRY RUN] would remove" else "removed"} $removedTempEntries item(s) under _temp/"
            } else {
                val normalized = cleanupScope.replace('\\', '/')
                    .removePrefix("${WorkspaceManager.TEMP_ROOT_REL}/")
                    .trim('/')
                if (normalized.isEmpty() || normalized.split('/').any { it == ".." || it == "." }) {
                    return ToolRunOutput(
                        "Invalid cleanup_scope '$cleanupScope': must stay inside '${WorkspaceManager.TEMP_ROOT_REL}/'.",
                        isError = true,
                        errorCode = "INVALID_CLEANUP_SCOPE"
                    )
                }
                val target = File(tempRoot, normalized).canonicalFile
                if (target != tempRoot && !target.path.startsWith(tempRoot.path + File.separator)) {
                    return ToolRunOutput(
                        "Refused cleanup_scope '$cleanupScope': escapes '${WorkspaceManager.TEMP_ROOT_REL}/'.",
                        isError = true,
                        errorCode = "INVALID_CLEANUP_SCOPE"
                    )
                }
                if (target.exists()) {
                    removedTempEntries = if (target.isDirectory) target.walkTopDown().count() else 1
                    if (!cleanupDryRun) {
                        target.deleteRecursively()
                    }
                    cleanupNotes += "${if (cleanupDryRun) "[DRY RUN] would remove" else "removed"} '_temp/$normalized' ($removedTempEntries item(s))"
                } else {
                    cleanupNotes += "'_temp/$normalized' already absent"
                }
            }
        }
        if (stopPreview) {
            val srv = localPreviewServer
            if (srv != null && srv.port > 0) {
                previewStopped = true
                if (!cleanupDryRun) {
                    srv.clearProxyRoutes()
                    srv.stop()
                }
                cleanupNotes += if (cleanupDryRun) "[DRY RUN] would stop preview server" else "stopped preview server & cleared proxy routes"
            } else {
                cleanupNotes += "preview server already stopped"
            }
        }
        if (resetBrowser) {
            val ctrl = browserController
            if (ctrl != null) {
                browserReset = true
                if (!cleanupDryRun) {
                    runCatching { ctrl.navigate("about:blank", waitFinishMs = 2_000L) }
                }
                cleanupNotes += if (cleanupDryRun) "[DRY RUN] would reset active browser tab to about:blank" else "reset active browser tab to about:blank"
            }
        }
        if (closeTerminalIds.isNotEmpty()) {
            val tm = terminalManager
            if (tm != null) {
                val openIds = tm.tabs.value.map { it.id }.toSet()
                for (tid in closeTerminalIds) {
                    if (tid.equals("embedded", ignoreCase = true)) {
                        cleanupNotes += "skipped protected 'embedded' shell"
                        continue
                    }
                    if (tid !in openIds) {
                        cleanupNotes += "terminal tab '$tid' already absent"
                        continue
                    }
                    closedTerminalTabs += tid
                    if (!cleanupDryRun) {
                        runCatching { tm.closeManagedTermux(tid) }
                    }
                    cleanupNotes += if (cleanupDryRun) "[DRY RUN] would close terminal tab '$tid'" else "closed terminal tab '$tid'"
                }
            }
        }

        val internalDir = workspaceManager.getInternalProjectDir(internalProject).absolutePath
        val bridgeReady = termuxBridge.isTermuxInstalled() && termuxBridge.remote.installed() && termuxBridge.remote.available(forCommands = true)
        val helperInfo = if (bridgeReady) runCatching { termuxBridge.remote.infoOrNull() }.getOrNull() else null
        val expectedHelperSha = runCatching { com.forgemind.app.setup.TermuxHelperSetup.expectedScriptSha256(termuxBridge.appContext) }.getOrDefault("")
        val runningHelperVer = helperInfo?.getString("version").orEmpty()
        val runningHelperSha = helperInfo?.getString("scriptSha256").orEmpty()
        val runningHelperPid = helperInfo?.takeIf { it.containsKey("pid") }?.getInt("pid")
        val runningHelperStartedAtMs = helperInfo?.takeIf { it.containsKey("startedAtMs") }?.getLong("startedAtMs")
        val runningHelperPath = helperInfo?.getString("scriptPath").orEmpty()
        val runningHelperRoot = helperInfo?.getString("root").orEmpty()
        val helperUpToDate = helperInfo != null && com.forgemind.app.setup.TermuxHelperSetup.isDaemonUpToDate(helperInfo, expectedHelperSha)
        val appPackageName = runCatching { termuxBridge.appContext.packageName }.getOrDefault("unknown")
        val appPid = runCatching { android.os.Process.myPid() }.getOrDefault(0)
        val appStartedAtMs = com.forgemind.app.ForgeMindApp.PROCESS_STARTED_AT_MS
        val tabs = if (includeSection("editor")) reconcileOpenTabsWithDisk(internalProject) else emptyList()
        val snapshots = if (includeSection("snapshots") && maxSnapshots > 0) workspaceManager.listSessionSnapshots(sessionId, maxSnapshots) else emptyList()
        val savedTasks = if (includeSection("tasks") && maxTasks > 0) runCatching { summarizeCommandTasks(maxTasks) }.getOrDefault(emptyList()) else emptyList()
        val mcpServers = if (includeSection("mcp")) runCatching { mcpManager?.getAllServers().orEmpty() }.getOrDefault(emptyList()) else emptyList()
        val a11yActive = com.forgemind.app.accessibility.ForgeAccessibilityService.isConnected.value
        val pending=pendingApprovalsProvider(sessionId)
        val out = buildString {
            appendLine("Pending owner approvals (calling chat, read-only, arguments redacted): $pending")
            appendLine("Approval wait is separate from execution. Do not repeat a pending mutation; CODEMODE_APPROVAL_TIMEOUT / APPROVAL_TIMEOUT expire the request before dispatch.")
            if (cleanupNotes.isNotEmpty()) {
                appendLine("=== WORKSPACE CLEANUP (${if (cleanupDryRun) "DRY RUN" else "APPLIED"}) ===")
                cleanupNotes.forEach { appendLine("- $it") }
                appendLine()
            }
            appendLine("=== UNIFIED AGENT WORKSPACE STATUS${if (compact) " (COMPACT)" else ""} ===")
            if (includeSection("runtime")) {
                appendLine("Runtime: package=$appPackageName, version=${com.forgemind.app.BuildConfig.VERSION_NAME} (code=${com.forgemind.app.BuildConfig.VERSION_CODE}), app_pid=$appPid, app_started_at_ms=$appStartedAtMs, demo=${com.forgemind.app.BuildConfig.DEMO_BUILD}, play=${com.forgemind.app.BuildConfig.PLAY_STORE_BUILD}")
                appendLine(
                    "Termux helper daemon: expected=${com.forgemind.app.setup.TermuxHelperSetup.VERSION} (sha256=${expectedHelperSha.take(12)}), " +
                        if (helperInfo != null) {
                            "running=${runningHelperVer.ifBlank { "?" }} (pid=${runningHelperPid ?: "?"}, sha256=${runningHelperSha.take(12).ifBlank { "?" }}, started_at_ms=${runningHelperStartedAtMs ?: 0L}, matches_expected=$helperUpToDate)"
                        } else {
                            "running=disconnected"
                        }
                )
                appendLine("Environments: default=${defaultEnv.id}, internal=$internalDir, temp_folder=$internalDir/${WorkspaceManager.TEMP_ROOT_REL} (browser/scraped/images/downloads/exports), device_storage=${if (workspaceManager.hasFullDeviceStorageAccess()) "full" else "limited"}, saf=${if (workspaceManager.safRootUri != null) "selected" else "not_selected"}, termux_bridge=${if (bridgeReady) "connected" else "off"}")
                termuxPackageInventory?.let { inv ->
                    appendLine("Termux packages snapshot: ${inv.formatStatusLine(internalProject)}")
                }
                appendLine("Window-Tag DOM (Accessibility): ${if (a11yActive) "ACTIVE (ForgeMind windows always hidden)" else "OFF"}")
                appendLine()
            }
            if (includeSection("terminal") || includeSection("tasks")) {
                appendLine("-- Terminal & Background Tasks --")
                if (includeSection("terminal")) {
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
                }
                if (includeSection("tasks")) {
                    if (savedTasks.isEmpty()) {
                        appendLine("Saved async command tasks: none")
                    } else {
                        appendLine("Saved async command tasks (${savedTasks.size}, max=$maxTasks):")
                        savedTasks.forEach { appendLine("  - $it") }
                    }
                }
                appendLine()
            }
            if (includeSection("editor")) {
                appendLine("-- Background Code Editor (${tabs.size} tabs) --")
                if (tabs.isEmpty()) {
                    appendLine("No editor tabs open.")
                } else {
                    tabs.forEach { t ->
                        val flags = listOfNotNull(
                            if (t.isActive) "ACTIVE" else null,
                            if (t.isDirty) "UNSAVED" else null,
                            if (t.externalChanged) "EXTERNAL_CHANGED" else null,
                            if (t.hasConflict) "CONFLICT" else null
                        ).joinToString(",")
                        appendLine("  - [${t.id}] ${t.title} (${t.env.id}:${t.path}) (bufRev=${t.bufferRevision},diskRev=${t.diskRevision}) ${if (flags.isNotBlank()) "[$flags]" else ""}".trimEnd())
                        if (includeEditorContent) {
                            appendLine("    preview: ${t.content.take(300).replace('\n', ' ')}")
                        }
                    }
                }
                appendLine()
            }
            if (includeSection("browser")) {
                appendLine("-- Agent Browser --")
                val ctrl = browserController
                if (ctrl != null) {
                    appendLine(ctrl.listTabsSummary(compact = compact))
                    appendLine("Captured network log entries across tabs: ${ctrl.totalNetworkLogCount()}")
                } else {
                    appendLine("Browser controller: unavailable")
                }
                appendLine()
            }
            if (includeSection("preview")) {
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
            }
            if (includeSection("snapshots")) {
                appendLine("-- Session Snapshots (recent ${snapshots.size}, max=$maxSnapshots) --")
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
            }
            if (includeSection("mcp")) {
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
            }
        }.trimEnd()
        return ToolRunOutput(
            text = out,
            structuredData = buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("compact", JsonPrimitive(compact))
                if (rawSections.isNotEmpty()) {
                    put("sections", buildJsonArray { rawSections.sorted().forEach { add(JsonPrimitive(it)) } })
                }
                put("pending_approvals", pending)
                put("pending_approvals_scope", "calling_chat")
                put("approval_wait_limit_ms", com.forgemind.app.data.model.PendingApproval.DEFAULT_MAX_APPROVAL_WAIT_MS)
                put("counts", buildJsonObject {
                    put("editor_tabs", JsonPrimitive(tabs.size))
                    put("saved_tasks", JsonPrimitive(savedTasks.size))
                    put("snapshots", JsonPrimitive(snapshots.size))
                    put("mcp_servers", JsonPrimitive(mcpServers.size))
                    browserController?.let {
                        put("browser_tabs", JsonPrimitive(it.agentTabs.value.size))
                        put("network_log_entries", JsonPrimitive(it.totalNetworkLogCount()))
                    }
                })
                put("runtime_identity", buildJsonObject {
                    put("package_name", JsonPrimitive(appPackageName))
                    put("app_version", JsonPrimitive(com.forgemind.app.BuildConfig.VERSION_NAME))
                    put("version_code", JsonPrimitive(com.forgemind.app.BuildConfig.VERSION_CODE))
                    put("app_pid", JsonPrimitive(appPid))
                    put("app_started_at_ms", JsonPrimitive(appStartedAtMs))
                    put("demo_build", JsonPrimitive(com.forgemind.app.BuildConfig.DEMO_BUILD))
                    put("play_store_build", JsonPrimitive(com.forgemind.app.BuildConfig.PLAY_STORE_BUILD))
                    put("expected_helper_version", JsonPrimitive(com.forgemind.app.setup.TermuxHelperSetup.VERSION))
                    put("expected_helper_sha256", JsonPrimitive(expectedHelperSha))
                    put("running_helper", buildJsonObject {
                        put("connected", JsonPrimitive(helperInfo != null))
                        if (runningHelperVer.isNotBlank()) put("version", JsonPrimitive(runningHelperVer))
                        if (runningHelperSha.isNotBlank()) put("script_sha256", JsonPrimitive(runningHelperSha))
                        runningHelperPid?.let { put("pid", JsonPrimitive(it)) }
                        runningHelperStartedAtMs?.let { put("started_at_ms", JsonPrimitive(it)) }
                        if (runningHelperPath.isNotBlank()) put("script_path", JsonPrimitive(runningHelperPath))
                        if (runningHelperRoot.isNotBlank()) put("root", JsonPrimitive(runningHelperRoot))
                        put("matches_expected", JsonPrimitive(helperUpToDate))
                    })
                })
                if (cleanupNotes.isNotEmpty()) {
                    put("cleanup", buildJsonObject {
                        put("dry_run", JsonPrimitive(cleanupDryRun))
                        cleanupScope?.let { put("scope", JsonPrimitive(it)) }
                        put("removed_temp_entries", JsonPrimitive(removedTempEntries))
                        put("preview_stopped", JsonPrimitive(previewStopped))
                        put("browser_reset", JsonPrimitive(browserReset))
                        put("closed_terminal_tabs", buildJsonArray { closedTerminalTabs.forEach { add(JsonPrimitive(it)) } })
                        put("notes", buildJsonArray { cleanupNotes.forEach { add(JsonPrimitive(it)) } })
                    })
                }
            }
        )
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
        internal fun parseFileInfoStructured(text: String, fallbackEnv: String, fallbackPath: String): JsonObject {
            val fields = linkedMapOf<String, String>()
            for (line in text.lineSequence()) {
                val idx = line.indexOf(':')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim().lowercase()
                    val value = line.substring(idx + 1).trim()
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        fields[key] = value
                    }
                }
            }
            val sizeBytes = fields["size"]?.removeSuffix("bytes")?.trim()?.toLongOrNull()
                ?: fields["bytes"]?.toLongOrNull()
            val linesCount = fields["lines"]?.toIntOrNull()
            val itemsInside = fields["items inside"]?.toIntOrNull()
            val sha = fields["sha-256"]?.takeUnless { it.equals("n/a", ignoreCase = true) }
            val typeStr = fields["type"] ?: when (fields["directory"]?.lowercase()) {
                "true" -> "directory"
                "false" -> "file"
                else -> null
            }
            return buildJsonObject {
                put("env", JsonPrimitive(fields["environment"] ?: fallbackEnv))
                put("path", JsonPrimitive(fields["path"] ?: fallbackPath))
                fields["absolute path"]?.let { put("absolute_path", JsonPrimitive(it)) }
                typeStr?.let { put("type", JsonPrimitive(it)) }
                sizeBytes?.let { put("size_bytes", JsonPrimitive(it)) }
                sha?.let { put("sha256", JsonPrimitive(it)) }
                linesCount?.let { put("lines", JsonPrimitive(it)) }
                itemsInside?.let { put("items_inside", JsonPrimitive(it)) }
                fields["modified"]?.let { put("modified", JsonPrimitive(it)) }
            }
        }

        internal fun classifyAuditTool(tool: String): String = when {
            tool.startsWith("codemode_") -> "codemode"
            tool.startsWith("local_") -> "local_ai"
            tool.startsWith("media_") -> "media"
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

        /** Keep positional URL/ID pairs intact; never discard malformed or empty array entries. */
        internal fun parseBrowserStringArray(raw: kotlinx.serialization.json.JsonElement?, name: String): List<String> {
            val array = raw as? JsonArray ?: error("$name must be an array of strings")
            return array.mapIndexed { index, element ->
                val value = element as? JsonPrimitive
                require(value != null && value.isString && value.content.isNotBlank()) { "$name[${index+1}] must be a non-blank string" }
                value.content.trim()
            }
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
            for ((index, item) in stepsArr.withIndex()) {
                val o = item as? JsonObject ?: throw IllegalArgumentException("Browser step ${index + 1} must be an object; no steps were executed")
                val actionValue = o["action"] as? JsonPrimitive
                require(actionValue != null && actionValue.isString && actionValue.content.isNotBlank()) {
                    "Browser step ${index + 1} requires a non-empty action; no steps were executed"
                }
                val requestedAction = actionValue.content.trim().lowercase()
                val act = if (requestedAction == "tap") "click" else requestedAction
                val indices = listOf("index", "element_index", "tag").filter { o.containsKey(it) }.map { key ->
                    val value = o[key] as? JsonPrimitive
                    require(value != null && !value.isString && value.intOrNull != null && value.int >= 0) {
                        "Browser step ${index + 1}: $key must be a non-negative integer (0 is valid); no steps were executed"
                    }
                    value.int
                }
                require(indices.distinct().size <= 1) {
                    "Browser step ${index + 1}: conflicting index/element_index/tag; no steps were executed"
                }
                val idx = indices.firstOrNull()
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
