# ForgeMind tool protocol

The app provides built-in tools for chat, files, terminal, browser and connected services. The running registry is authoritative: `capabilities_catalog({})` gives the compact overview; Code Mode discovery returns current descriptions and schemas. Use `codemode_search(format="json")` for structured results. `tools.raw` returns a nonthrowing result envelope; the shorter `tools.*` form returns documented data/text and throws a structured ToolError on failure. Internal function maps are maintained outside this repository.

## Calling tools

Use native provider tool calling where supported. Text-only models can use the explicit XML/JSON protocol supported by the app. Plain chat text and fenced code examples are not terminal commands. An explicit `/term <command>` request opens a separate target/command confirmation.

Code Mode exposes `codemode_search` and `codemode_execute`; each inner call obeys the current chat's permissions and edition capacity. Human confirmation waits inside `codemode_execute` pause the JS execution countdown and use a separate approval wait budget (`approval_wait_ms`, `execution_ms`, `max_approval_wait_ms`). An omitted chat ID means the calling chat, never the chat that happens to be visible in another window. An explicit ID selects another stored chat.

`agent_workspace_status(sections=["approvals"])` is a fast, read-only view of the calling chat's `pending_approvals`. It reports tool identity, redacted argument metadata, request/expiry times, elapsed/remaining wait and `mutation_started=false`. Do not repeat a pending mutation. Ordinary approval waits expire after five minutes with `APPROVAL_TIMEOUT`; Code Mode retains its separate bounded approval wait. Late decisions do not dispatch a tool. `session_audit_log(category="approval")` reports approval lifecycle events and wait duration separately from execution results; prompts, file paths and credentials are excluded from this diagnostic lane.

For existing schedules, `schedule_manage` mutations require the `expected_revision` returned by `action="list"`. Validation runs before approval, the revision is rechecked after approval, and the saved change is atomic. A stale record returns `SCHEDULE_REVISION_CONFLICT`; reread it before requesting a fresh approval.

`file_read` on PDF files reports extraction provenance (`extraction_method`, `text_layer_present`, `ocr_used`, `page_count`, `empty_pages`, and scanned/empty-page warnings). `file_info` returns unified `Type`, `Size`, `SHA-256`, `Lines`, `Items inside`, and `Modified` fields across internal workspaces and `termux_ssh`. `agent_workspace_status` exposes ForgeMind process identity (`app_pid`, `app_started_at_ms`) alongside Termux helper identity.

API media generation endpoints configured in Settings → Image & Video API are callable directly by the chat text model via `media_endpoints` (`action="list"|"discover"` for live auto-tracing and image/video model capability analysis), `media_generate_image`, and `media_generate_video` (saving outputs to `internal/_temp/media/` and attaching to chat by default, honoring `localOnlyMode`), and via authenticated local loopback HTTP (`/api/media/endpoints`, `/api/media/discover`, `/api/media/generate-image`, `/api/media/generate-video`, `/v1/images/generations`) when the built-in MCP Host is enabled. Overlapping scheduled tasks enter a persistent FIFO queue (`QUEUED` with live `queuePosition`/`queuedCount`) and execute automatically once the active run finishes.

## Browsing several pages

`browser_agent_screenshot` captures the loaded viewport, including background tabs, with bounded dimensions and waiting. Protected input fields are masked; capture failures return an error instead of a successful placeholder. Page loading, unsupported surfaces and provider/network behavior remain separate from a successful capture.

- `browser_agent_tabs(action="open_parallel", urls=[...], tab_ids=[...])` loads pages concurrently. Full allows at most 20 live AI tabs and up to 20 concurrent loads. Existing IDs are reused. A capacity failure creates no tabs and never silently closes an existing page. Demo keeps its own lower capacity.
- `browser_agent_tabs(action="inspect_all"|"markdown_all", tab_ids?)` reads all or selected pages.
- `browser_agent_tabs(action="search_all", query="literal text", tab_ids?)` searches loaded main-document text. `queries` accepts up to 10 terms; matches include offsets and continuation. It does not search unloaded pages or cross-origin frames.
- `browser_agent_batch(parallel=true, steps=[{tab_id:"docs",action:"inspect"},...])` runs independent tab lanes concurrently, preserving each lane's order. The total packet limit is 100 actions. In parallel mode `stop_on_error` stops that lane; other lanes finish. Cross-tab dependencies use the default sequential mode. `switch_tab` and anonymous `new_tab` are rejected in parallel packets.

## History, memory and task results

Original messages, thoughts and tool results are kept in chunked storage. Model request windows and display previews are bounded views; they do not trim the stored originals. `chat_read_session` supports exact message IDs, fields and character continuation.

Global user facts require the owner's memory workflow. Chat memory, summaries and recalled history remain scoped to their chat. Folders with shared context enabled expose a folder-scoped directory and verified excerpts across active and archived sibling chats categorized by chat title and `session_id`, and `chat_search_history(scope="folder", folder_id?)` searches active and archived chats inside a folder while honoring excluded messages. `chat_list_sessions` reports per-folder `active_count`, `archived_count`, `archive_mode`, and `shared_context_enabled`. The document knowledge base has explicit owner-selected scopes and does not replace instructions.

The context dialog and `context_compact(mode="database", keep_messages?)` can create a chat-database checkpoint without a model summary; validated originals remain available to read/search. A failed automatic summary compaction pauses further automatic summary retries for that chat/configuration until a manual retry or relevant configuration change, while `context_compact(mode="database")` remains available without calling an LLM. Originals are retained.

Planned-task mode requires owner opt-in. Its panel contains plan/progress, pause/resume, budgets and an Actions tab backed by stored TOOL results. The action journal includes that chat's earlier tasks and branches; it does not invent a per-step assignment. Full results open separately. HTTP requests remain in the separate API journal.

`session_audit_log(session_id?, category?, limit?, before_message_id?, include_snapshots?)` reads bounded metadata/previews rather than all message bodies. Follow its `next_cursor` for older tool results and use the returned message ID with `chat_read_session` for full text. Snapshot summaries are limited to recent saved snapshots; continuation is for tool results.

Permissions can be inherited or overridden per chat. ALL/group controls and explicit command exceptions share the execution policy, including Code Mode and browser JavaScript. An interrupted-action notice does not add a recovery approval layer. Protected Termux deletions, schedule changes, enabling plans and owner memory decisions retain their specific confirmation rules.

## Distribution

Demo and Full/Play have different Android application IDs. Edition limits are workspace capacity limits, not message quotas. Termux helpers use separate namespaces; setup must preserve existing Termux sessions and servers. See [installation](INSTALL.md) and [Termux setup](TERMUX_SETUP.md).

### Saved MCP connections

`mcp_connect` creates a new connection or reconnects using the saved name, endpoint and transport. For an existing connection, omit `headers_json` or use `{}` to reuse its saved authentication. The tool does not replace existing headers, rename the saved connection or redirect a saved name to another endpoint; edit saved settings deliberately in the app. An unavailable protected store fails without writing empty credentials.

### Safe previews and discovery pages

`file_delete(path=..., dry_run=true)` previews the selected object without deleting it. Real deletion rechecks the path and permissions. Unknown flags are rejected before execution for `file_write`, `file_edit`, `file_patch`, `file_append`, `file_move`, `archive_extract`, `transfer_file` and `snapshot_restore`. Use only the options described in each tool schema.

`capabilities_catalog(area="files", limit=5, offset=0)` returns JSON with `tools`, `returned`, `total`, `has_more` and `next_offset`. Repeat the same filters with `offset=next_offset`. The compact overview also pages if necessary. `codemode_search(format="json")` returns iterable schemas; Markdown remains its default display format.

`browser_agent_batch` accepts zero-based `index`, `element_index` or `tag`; `tap` maps to `click`. Conflicting aliases are rejected before any step executes. `wait_command_tasks` requires 1–8 explicit IDs; an empty list is a validation error, not a request to wait for other chats.

Media endpoint readiness means configuration is present. Network reachability and a successful model switch are separate facts that depend on the server.

## Spark and voice tools

Use `app_tool_catalog` to discover tools allowed in the current session. Inspect a task through `chat_agent_status` or read original messages through `chat_read_session`. A voice handoff can target a different chat only within the applicable scope. Speech events and tool acknowledgements keep their own origins. Scheduled prompts in Spark use the Live transport. See [conversation behavior](conversation-features.md) and the [feature guide](FEATURES.md).
