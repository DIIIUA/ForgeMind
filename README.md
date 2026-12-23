# ForgeMind

**[Buy ForgeMind Full with PayPal for ₪30](https://forgemind-pay.diua-il.workers.dev/)** · One-time payment. The SF1 key unlocks the Demo from GitHub.

**An Android AI workspace: chat, assistants, memory, tools, terminal, files and browser.**

[Русский](README.ru.md) · [Feature guide](docs/FEATURES.md) · [Download Demo](https://github.com/DIIIUA/ForgeMind/releases/download/v0.2.72-alpha-demo/ForgeMind-0.2.72-alpha-demo.apk) · [Release notes](https://github.com/DIIIUA/ForgeMind/releases/tag/v0.2.72-alpha-demo) · [Installation](docs/INSTALL.md) · [Changelog](CHANGELOG.md)

[![Android CI](https://img.shields.io/github/actions/workflow/status/DIIIUA/ForgeMind/android-ci.yml?branch=main)](https://github.com/DIIIUA/ForgeMind/actions/workflows/android-ci.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

ForgeMind is a native Kotlin / Jetpack Compose app for Android 10+. Connect your own cloud APIs, self-hosted endpoints or compatible on-device models. No model account, private preset or API credit is bundled.

## Get the app

- **Direct Demo: 0.2.72-alpha-demo, code 76.** The release contains one signed, optimized Demo APK. [Download](https://github.com/DIIIUA/ForgeMind/releases/download/v0.2.72-alpha-demo/ForgeMind-0.2.72-alpha-demo.apk) or read the [release notes](https://github.com/DIIIUA/ForgeMind/releases/tag/v0.2.72-alpha-demo).
- **Google Play Closed Alpha.** [Opt into testing](https://play.google.com/apps/testing/com.forgemind.app) / [store page](https://play.google.com/store/apps/details?id=com.forgemind.app). This is a separate distribution channel.
- A direct **SF1 license unlocks Full capacity in the same Demo installation**. Your chats and settings remain there. A Play purchase or Play redeem code does not activate the direct APK. [Pay once with PayPal](https://forgemind-pay.diua-il.workers.dev/). After payment is confirmed, return to the same browser, copy the key and paste it into ForgeMind’s license settings. Keep a private copy of your key.

## What you can do

| Area | Capabilities |
|---|---|
| Chat and context | Streaming responses/reasoning, attachments, branches, folders, search, follow-up queue, immediate intervention, Stop, context controls, compaction and checkpoint restoration |
| Models and assistants | OpenAI Chat/Responses, Anthropic, Gemini, Ollama and custom gateways; live model discovery, manual context settings, assistant profiles, Image & Video API endpoints with auto-tracing/discovery, and additive global/chat instructions |
| Memory and retrieval | Approved global user facts, isolated chat memory/context, local document knowledge base (RAG), semantic/text search and optional on-device ONNX reranking |
| Agent tools | Built-in tools for chat, files, terminal and browser; Code Mode discovery/execution, native calling and explicit XML/JSON calling for compatible text-only models; per-tool approval controls |
| Terminal and Termux | Android shell, SSH and live Termux PTYs, separate managed sessions, Ctrl+C/four arrows, confirmed `/term` chat commands and durable command tasks |
| Files and editor | App/shared/SAF/SFTP workspaces, dual panes, Sora editor, search, patches, pre-edit snapshots, archives and document text extraction |
| Browser and screen | Separate user/agent browsers; up to 20 AI tabs and 20 parallel page loads in Full; all-page literal search, parallel per-tab action lanes, DOM, screenshots, JavaScript and optional Android Accessibility actions |
| MCP | HTTP/SSE and SSH stdio clients; authenticated on-device MCP host with controlled tools and shell/file permissions |
| Voice and windows | Android/Edge/OpenAI/XTTS output, speech input, pause/Stop/barge-in; Classic, floating chat and Edge windows; ticker voice can send directly |
| On-device models | LiteRT-LM catalogue/downloads, supported local text/image analysis, CPU/OpenCL options, memory checks and diagnostics |
| Tasks and portability | Owner-enabled task plans, dependencies, pause/resume and saved action-result journal; model comparisons and group conversations; scheduled prompts, lossless export, encrypted backups and experimental opt-in history/settings sync |

Model adherence, tool support, network latency, Android background limits and local-model compatibility vary by provider/device. Microsoft speech may pause before returning its first audio packet. A GGUF used by an external server is not automatically supported by LiteRT-LM. Long messages, reasoning and tool results are kept in chunked storage; context compaction does not delete their originals. Keep regular exports/backups.

See [tool protocol](docs/TOOLS.md), [Termux setup](docs/TERMUX_SETUP.md), [conversation features](docs/conversation-features.md) and [chat controls](docs/chat-content-controls.md).

## Highlights in 0.2.72

[Explore 23 feature groups](docs/FEATURES.md) · [Speech connections](docs/SPEECH_CONNECTIONS.md) · [Build timeline](docs/VERSION_HISTORY.md)

| Goal | Where to start |
| --- | --- |
| Talk or type | Use Spark for a Live conversation with text, voice, scheduled requests and retries. Regular chats also offer dictation and read-aloud. |
| Read long answers | Collapse code or reasoning from the pinned row. New text follows attachments. Leaving a chat cancels its automatic read-aloud. |
| Choose a voice | Discovery separates speech recognition, speech synthesis and conversation models. Supported connections include streaming playback, voice IDs and Inworld speech through OpenRouter. |
| Understand context | Open the Spark ring to compare the last request with the startup budget and configure automatic window management. |
| Use tools | Discover commands, see pending approvals and check job outcomes. This update also covers chat file access, Android pairing and terminal cleanup. |

ForgeMind includes 13 locales. Some labels still fall back to English in 11 of them. See the [translation baseline](docs/SECURITY_AND_CI.md).

## In 0.2.60 — browser capture and visible approval waits

- Agent-browser screenshots capture the live viewport in foreground and background tabs, preserve scrolling and mask protected inputs.
- Workspace status shows chat-scoped pending approvals and remaining wait; the audit separates approval events from tool results. Late approvals expire without execution.
- Schedule edits require the reviewed revision and reject concurrent changes after approval. Demo limits and SF1 licensing are unchanged.

## Since 0.2.59 — Spark, voice connections and tool reliability

- Spark provides independent realtime conversations with typed messages, preserved model identity, context controls and application tools. Voice assistants can create ordinary task chats with a selected text provider/model and observe their work directly.
- Saved speech connections support model/voice discovery, explicit authorization and response formats, and HTTP or supported WebSocket adapters. Endpoint compatibility still depends on the service's actual API.
- Dictation controls, compact action groups and image galleries have been refined. Code Mode adds schema-based syntax adapters, machine-readable discovery and structured error/budget information, with normal permissions retained.
- Voice tool recipes explain file environments, attachments, task dispatch and the difference between queued clarification and interruption. Pause/resume now protects microphone reads crossing a recorder restart; device-specific voice acceptance remains necessary.

## In 0.2.37 — safer MCP reconnects and reliable window visibility

Reconnecting a saved MCP server reuses its existing authentication and connection settings. Empty headers from an agent no longer clear your credentials; changes to saved authorization stay in Settings. Screen captures restore your window visibility even if capture is interrupted or hiding a surface fails.

### Voice in your chat and long-running work

- **Hands-free in the chat:** keep the conversation, attachments and tools visible. Choose ordinary streaming speech or a separate realtime voice participant using OpenAI Realtime, Gemini Live, Grok Voice or a compatible custom endpoint. Protocol-specific settings include OpenAI current/legacy, Azure, Gemini and Grok adapters; compatibility still depends on the endpoint.
- **Models and voices:** refresh the available model catalogue and the provider's voice list where the API offers one, search the list, or enter an ID manually. Documented built-in voices are used where the provider has no voice-list API. Voice and primary chat models can differ; provider accounts and API charges are your own.
- **Clear conversation roles:** completed voice transcripts appear on the assistant side under the voice model's name after a turn and playback finish. Real human speech remains on the user side. Delegated tasks are visible in the same chat; the primary model executes them with normal permissions. Interrupted/unfinished transcripts are retained, and a durable local journal delays import while the chat agent is busy. Media playback uses the media volume channel.
- **Keep chosen chats close:** the switcher stays available. Manually pinned chats remain until removed; automatically added active chats remain for five minutes of inactivity after answering.
- **Long MCP calls:** no hidden 60-second HTTP read cutoff. Inspect, wait for or cancel individual calls by `call_id`; explicitly start long MCP work in the background and retrieve its result without automatically replaying an uncertain operation after a restart. Server-side cancellation depends on the MCP server.
- **Safer connection settings:** disabling MCP does not rewrite authentication headers. A failed protected-storage read is reported without replacing a key with legacy data. Empty no-auth settings remain intentional. Existing backup/restore formats are preserved.
- **Small everyday improvements:** remove stale favourites even after a model disappears from its endpoint; import instruction/profile text from a file; faster initial TTS chunks and bounded speech batches.

Realtime audio routing, voice availability, recognition and interruption depend on the provider and device. This remains an alpha; API compatibility tests do not replace a live conversation on every supported service. Google Play remains a separate closed-testing channel while production access is unavailable.

## In 0.2.31 — including changes since the previous public 0.2.27

- **Quick buttons for your workspace:** pin individual supported switches and settings, chat actions, and each saved MCP connection to the edge of the screen. The picker separates Buttons and Settings, supports search and groups, and keeps connection secrets out of shortcuts. MCP switches change the selected connection globally; chat actions normally address the active chat.
- **Reconnect the stack:** pin the existing one-tap Termux / SSH / services reconnect action. Existing Termux server sessions stay outside the managed terminal-tab lifecycle.
- **Window and reading improvements:** animated Edge window opening and closing; edge buttons stay attached to their selected side during normal dragging, while the full editor can change sides or leave them floating. Manual chat scrolling takes priority over answer following.
- **Readable themes:** ten familiar light/dark theme families with contrast correction, distinct surfaces and matching terminal palettes; existing palette identifiers and custom colours remain compatible.
- **Parallel chats and context reliability:** run up to eight chats, stop or pause each independently, review spend budgets, and use incremental Map-Reduce summaries that preserve Chat Database boundaries and original messages. Includes Gemini's 0.2.28–0.2.30 stability and task/media changes.

Demo retains the existing capacity limits below. An SF1 license unlocks those capacities in place; no private provider keys or model credits are included. This remains an alpha release.

## In 0.2.27

- **Automatic endpoint tracing & model discovery for Image & Video APIs:** added `MediaModelScanner` mirroring `ModelScanner` — auto-traces candidate catalog endpoints across **OpenAI**, **OpenRouter**, **Venice.ai**, **Google Gemini (Imagen/Veo)**, **Automatic1111/Forge**, **ComfyUI**, and custom/LAN gateways, classifies models into Image / Video / Edit with pricing & tags, and displays both a filterable visual **Models** catalog and an expandable step-by-step **Discovery Trace** in **Settings → Image & Video API** (plus `media_endpoints(action="discover")` and `POST /api/media/discover`).
- **Fixed rapid double model-switch / double handoff infinite error loop:** serialized model switching in `MainViewModel`, collapsed back-to-back unanswered `model_handoff` chains (`A → B → C` → `A → C`; `A → B → A` unwinds cleanly), rolled back zero-progress failed attempts before switch/fallback retries, capped consecutive recovery retries, and merged consecutive plain `ASSISTANT` wire messages so OpenRouter/Anthropic/Gemini/Venice never enter repeating HTTP 400 loops.
- **Schedules FIFO queue UI & 13-locale polish:** `SchedulesDialog` now shows live `Queued` status and exact FIFO queue position (`#1`, `#2`, …); the 0.2.27 update covered 2,724 translatable keys across 13 locales.

## In 0.2.26

- **API Image & Video generation endpoints for chat models & local HTTP:** connect cloud or LAN image/video APIs (**OpenAI Images & Edits**, **OpenAI Sora Videos**, **OpenRouter Image**, **Venice Image & Video**, **Google Imagen & Veo**, and **Custom / LAN HTTP + async polling**) in **Settings → Image & Video API** (reusing existing provider keys/proxies or dedicated encrypted keys, with strict `localOnlyMode` isolation). Exposed as built-in **`media_endpoints`**, **`media_generate_image`**, and **`media_generate_video`** tools (Built-in tools for chat, files, terminal and browser) so any text model in chat can generate images/videos directly into the conversation, plus loopback HTTP routes (`/api/media/endpoints`, `/api/media/generate-image`, `/api/media/generate-video`, `/v1/images/generations`) when MCP Host is enabled.
- **Persistent FIFO queue for overlapping scheduled tasks:** scheduled runs overlapping with an active agent turn are queued persistently (`STATUS_QUEUED` with `queuePosition`/`queuedCount`) instead of being cancelled or stalled on WorkManager backoff, and execute automatically in strict FIFO order the instant the active run finishes (with WorkManager crash/Doze backup and atomic deduplication).

## In 0.2.25

- **Redesigned Memory Hub, entry points & actionable notifications:** unified 3-tab Memory UI (`Notes` with scope filters, `Proposals` with inline content/diff previews and 1-tap/bulk Approve & Reject, `Settings`) embedded inline in Settings → Memory and in the Chat Memory dialog; added an actionable inline proposal banner in Chat and Edge Memory, amber pending badges on the chat `⋮` button, chat menu, and Settings Hub, plus scenario-first Setup Wizard ordering and a live connected-stack status pill on the empty chat screen.
- **Audit-hardened tools & runtime contracts:** structured PDF provenance in `file_read` (`extraction_method`, `text_layer_present`, `ocr_used`, `page_count`, `empty_pages`, scanned-PDF warning), unified `file_info` metadata parity (`SHA-256`, `Lines`, `Type`, `Size`, `Modified`) for `termux_ssh`, separate Code Mode human approval wait budget (`approval_wait_ms` vs `execution_ms`), ForgeMind process lifecycle identity (`app_pid`, `app_started_at_ms`) in `agent_workspace_status`, blank-frame retry protection in browser screenshots, synchronized `ToolCatalog`, and 13-locale parity (24 new keys).

## In 0.2.24

- **Fast cold-start & tiered lazy chat loading:** deferred heavy DB maintenance off `onOpen(db)` and startup, added lightweight header projections that keep unopened chat context blobs and archived chats completely out of RAM until opened, staged active chat list loading (top 30 immediate + background backfill), and hooked Android `onTrimMemory` into `LazyChatHistory`.
- **Hybrid semi-archive / shared-database folders & separate archiving policies:** independent auto-archiving rules for unfiled chats vs folders default plus per-folder overrides (`Folder DB` / `Custom` / `Never`), inline lazy **`Folder archive · N`** spoiler inside folders, and folder-scoped shared context across all active and archived sibling chats strictly categorized by title & `session_id` (plus `chat_search_history(scope="folder")` and updated `capabilities_catalog` metadata across all 13 locales).

## In 0.2.23

- **Compaction 404 recovery, Chat Database tool mode & 2M/16M context support:** OpenRouter compaction automatically falls back to `PROVIDER_DEFAULT` on HTTP 404 parameter-routing rejections; `context_compact` exposes `mode="database"` for zero-LLM mid-turn lossless archiving even if summary compaction failed; `ContextCompactor` scales chunk limits up to `500K` chars on `1M+` windows with `2M` presets and `16M` cap parity.
- **Exclusion-safe model handoffs:** excluding a message or merged multi-step assistant bubble excludes all paired tool steps, invalidates stale `model_handoff` packets, and filters handoff prompt references strictly to currently eligible messages so removed context never reappears on model switch.
- **Freeze, RAM & folder new-chat fixes:** batched `large_text_fields` reads and conflated IO-bound Room flows, added a `4M`-char LRU RAM cache cap to `LazyChatHistory`, offloaded heavy ViewModel pipelines, and coalesced rapid folder New Chat taps with immediate frame-0 switching.

## In 0.2.22

- **Recents visibility & complete swipe-away shutdown:** ForgeMind stays visible as a single Android Recents card across Classic, Edge-only, and Both modes; swiping it away cleanly terminates Edge windows, floating chat, active agent runs, voice/TTS, Preview server, MCP Host, and the unified notification (`AppShutdownCoordinator`).
- **Safer MCP Host defaults & session context:** `McpHostSettings` defaults to `requireAuth = true` and `exposeShellAndWriteTools = false`; chat-scoped tools over MCP return structured `MCP_SESSION_CONTEXT_REQUIRED` guidance and support explicit `session_id` (including Knowledge and Memory tools).
- **Browser, shell, KB & UI precision:** explicit `UNSUPPORTED_URL_SCHEME` rejection for `data:`/`javascript:`/`file:`/`content:` URLs, multi-tab `tab_ids` close in `browser_agent_tabs`, accurate OS exit codes in `EmbeddedAiShell` after direct `exit N`, local-file staleness flags in `knowledge_search`, `operation_ok`/`command_succeeded` in `kill_command`/`check_command_status`, and updated provider badge & Code Mode copy across all 13 locales.

## In 0.2.21

- **Strict local-only mode & unified Stop notification:** hard router-level cloud killswitch (`localOnlyMode`) blocking fallback/compaction to cloud endpoints when local/LAN models fail, and a single consolidated ForgeMind status notification showing live Agent, Edge, Floating Chat, Termux, Preview and MCP state with direct Stop actions.
- **Context & compaction integrity:** strict validation preventing hidden initial context on blank summaries or overlapping full+compacted payloads, mid-turn `autoCompactionSplitIndex` preserving the live prompt window, and summary deduplication across `ModelHandoff` and branch merges.
- **Task plan family orchestration, atomic `operation_id` & UI polish:** owner-approved `plan_reset` and cross-branch/child chat planning (`plan_list_family`), race-free concurrent `operation_id` idempotency (`withOperationIdLock` + `OPERATION_ID_CONFLICT`), compact `agent_workspace_status` projections (`compact`, `sections`), and compact windowed/internal layouts.

## In 0.2.20

- **Instant chat switching, exact Edge drag & unified voice:** tail-first chat loading (12 latest messages immediately + background backfill), exact raw-coordinate Edge window/ticker drop without spring-back, landscape Edge layout math, and a unified `VoiceCaptureCoordinator` synchronizing microphone state across main chat, floating overlay, ticker and Edge windows.
- **Termux Helper `v1.0.7` & structured agent tooling:** live helper handshake (PID + SHA-256 auto-upgrade), single-process chronological `stdout`/`stderr` event stream, clean `CANCELLED`/`exit_code=130` contract, `operation_id` idempotency, conflict-guarded file restore, structured `file_read` pagination, scoped search, preflight browser batch cap, atomic Code Mode timeout cancellation, disabled Knowledge inspection, and schedule run observability.
- **Provider polish, API Journal & stability:** JSON/cURL provider importer, multi-line headers, Ollama context discovery, OpenAI `prompt_cache_key`, API Journal copy + 1000-entry FIFO ring buffer, encrypted MCP custom headers, and Code Mode / Local AI OOM deadlock fixes.

## In 0.2.19

- **Connection Center & one-tap combo shortcuts:** live subsystem diagnostics and safe reconnect stacks (`All Stack`, `Termux + SSH + MCP`, `SSH + MCP`, `Screen + Edge`, `After Reboot`, plus custom shortcuts) following the strict Termux order (install/connect helper → reconnect → test SSH) while leaving user Termux sessions and active agent MCP sessions untouched.
- **Permissions & OEM Recovery:** tracks permissions explicitly granted by the owner, detects Android/OEM revocations (with cold-start Accessibility protection), and supports guided step-by-step recovery or optional Android 11+ Local ADB restore.
- **Settings Hub, deep search & Edge pinning:** deep search across settings, one-tap pin-to-Edge for any settings section as an isolated floating window, adaptive Setup Wizard profiles, full 13-language localization for all new UX, and strict Play vs direct SF1 licensing isolation.

## In 0.2.18

- Long chat/reasoning storage and recovery, stable chat ownership in floating windows, full-text thought/result viewers and persistent usage estimates.
- Per-chat/inherited approval rules and reusable custom instruction presets.
- Context compaction failure pause, explicit retry, and a chat-database mode that keeps originals available to read/search tools.
- `browser_agent_tabs(action="search_all")` and `browser_agent_batch(parallel=true)`. A packet has up to 100 actions total; actions within a tab keep their order. Full allows at most 20 AI tabs; capacity errors preserve existing pages. Demo retains its 2-tab cap.
- Compact task, action-journal and API dialogs. A normal chat does not enter planned-task mode without owner opt-in.

## Demo capacity

Chat, history, memory, profiles, voice, your keys, export and Stop have no message quota. Complete a real single-workspace task before deciding whether you need Full.

| Managed resource | Demo | Full activation |
|---|---:|---|
| Manual terminal tabs | 1 | Demo cap removed |
| Tabs in each browser | 2 | Demo cap removed |
| Editor files | 2 | Demo cap removed |
| Enabled MCP connections | 1 | Demo cap removed |
| Enabled schedules | 1 | Demo cap removed |
| Images per local-analysis call | 1 | Image batches |
| Edge workspace windows | 1 | Demo cap removed |

The separate agent-monitor terminal does not consume a manual tab. Saved configurations/work are retained; close or pause a resource to free its slot. These are managed workspace limits, not a limit on arbitrary shell commands. Full remains subject to Android, hardware and model limits.

## Source, tags and building

One GPL-3.0 codebase builds both editions. The tags `v0.2.20-alpha` (full-source reference) and `v0.2.20-alpha-demo` (Demo release reference) share the same production code. The full-source tag defaults to Full; the Demo tag and public main branch default to Demo. Either can explicitly select the edition with the build flag. GitHub generates source ZIP/tar archives for tags; the only uploaded release binary is the Demo APK. Source users can modify/build the application under GPL-3.0; paid activation is not claimed to prevent that.

Android application IDs differ: **`com.forgemind.app`** for Full/Play and **`com.forgemind.app.demo`** for Demo. The Kotlin namespace is shared. Activated Demo keeps its own app ID/data. Helper directories and default MCP-host ports are separate, allowing coexistence.

Requirements: JDK 21+ (LiteRT-LM 0.19.1 contains Java 21 classes), Android SDK 36, NDK 28.2.13676358. The app still targets Java 17 bytecode. Run with your platform's Gradle wrapper (`gradlew.bat` on Windows):

```sh
# Demo QA
./gradlew :app:testDebugUnitTest :termux-bridge:testDebugUnitTest -PforgemindDemo=true
./gradlew :app:assembleDebug -PforgemindDemo=true

# Signed, optimized Demo; signing file stays outside the repository
./gradlew :app:compileReleaseKotlin -PforgemindDemo=true -PforgemindReleaseSigning=/private/release-signing.properties
./gradlew :app:minifyReleaseWithR8 -PforgemindDemo=true -PforgemindReleaseSigning=/private/release-signing.properties
./gradlew :app:assembleRelease -PforgemindDemo=true -PforgemindReleaseSigning=/private/release-signing.properties

# Full source build (not a public release APK)
./gradlew :app:assembleDebug -PforgemindDemo=false
```

Signing properties: `storeFile`, `storePassword`, `keyAlias`, `keyPassword`. Never commit the file or keystore. Release packaging fails if owner signing configuration is missing or incomplete; compile and lint tasks remain usable without the private key. CI tests both source configurations and uploads only a clearly labelled Demo Debug QA artifact; official Releases contain the optimized owner-signed Demo.

See [Security and CI checks](docs/SECURITY_AND_CI.md) for signed CI setup, coverage, isolated Android scenarios and the opt-in Termux bridge job.

## License and contributions

[GPL-3.0](LICENSE). Third-party notices are under `app/src/main/assets/licenses` and module license files. Bug reports should include app version, provider/model and reproducible steps; redact keys and private content. Use [GitHub Issues](https://github.com/DIIIUA/ForgeMind/issues).
