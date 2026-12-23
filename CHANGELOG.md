# Changelog

This page highlights selected milestones. The [build timeline](docs/VERSION_HISTORY.md) covers the intervening builds, including the changes between 0.2.37 and 0.2.59. Use [GitHub Releases](https://github.com/DIIIUA/ForgeMind/releases) to check which versions have downloadable APKs.

## 0.2.72-alpha / 0.2.72-alpha-demo (76)

Changes since the public 0.2.60 demo include the following.

- **Spark and voice.** Send text, dictated messages, scheduled prompts and retries through the selected Live connection. A scheduled request can open Live without turning on the microphone. Spark exposes the scheduling tool and an index of available app commands. A retry preserves the earlier response branch.
- **Chat isolation.** Leaving a chat cancels its automatic read-aloud, including audio still being prepared. Voice task updates and playback acknowledgements stay separate from user messages. The context indicator keeps its last Gemini reading through reconnection and identifies a pending first measurement. The detailed view keeps the raw request count while the ring confirms sudden increases.
- **Speech connections.** Stream supported speech responses, batch text to the configured or known service limit, and use verified word timings when available. Discover transcription, synthesis and conversational models separately. OpenRouter supports dedicated Inworld speech adapters, model-specific voices and manual voice IDs. Speech errors distinguish billing, rate limits and missing voice selection.
- **Reading and tools.** Read new text below attachments and collapse long code or reasoning from the pinned row. Read supported chat files without a shell copy. Code Mode recognises the `file_list` alias and explains conflicts with the built-in `tools` name.
- **Android integration.** Improve local ADB pairing and Termux session handling. Update translations and add a feature guide in [English](docs/FEATURES.md) and [Russian](docs/FEATURES.ru.md).

See the [0.2.61–0.2.71 timeline](docs/VERSION_HISTORY.md#speech-and-spark) for the individual changes. Model availability, voice options and usage limits depend on the connected service.

## 0.2.60-alpha / 0.2.60-alpha-demo (64) — 2026-12-21

- Capture the live agent-browser viewport in foreground and background tabs instead of returning a gray placeholder. Preserve the scrolled viewport, bound capture size and waiting, restore the original WebView parent, release private-display resources and mask protected input fields. Failed capture returns a specific error.
- Expose chat-scoped `pending_approvals` in `agent_workspace_status`, including a fast `sections=["approvals"]` view, redacted arguments and remaining wait time. Record requested/approved/denied/expired/cancelled states in the `approval` audit category without recording secrets or message text. Waiting for approval does not mean the operation completed.
- Bound ordinary approval waits to five minutes and reject late decisions; retain Code Mode's existing separate approval budget. Validate knowledge and schedule mutations before asking the owner. Existing schedule changes require `expected_revision`, checked again after approval and atomically on commit.
- Retain Demo capacity limits, SF1 licensing, application IDs, Room schema and backup formats. External media-server/tunnel availability remains separate from configured endpoint readiness. Google Play is unchanged.

## 0.2.59-alpha / 0.2.59-alpha-demo (63) — 2026-12-21

- File deletion supports a real `dry_run=true` preview. Unknown flags are rejected before dispatch for file_write, file_edit, file_patch, file_append, file_move, archive_extract, transfer_file and snapshot_restore.
- Tool catalogs honor `limit` and `offset` with `next_offset`; browser batches preserve zero-based `tag` targets and reject conflicting indices.
- Invalid memory proposals return validation errors; missing snapshots return `SNAPSHOT_NOT_FOUND`. Partial image/video availability no longer disables all media, and endpoint readiness explicitly describes configuration rather than network reachability.

- Add independent Spark realtime conversations with typed input, provider/model identity boundaries, saved conversation context and shared application-tool access. Keep the bound hands-free mini-chat separate from user-authored instructions and visible task handoffs.
- Expand saved TTS/STT/realtime connection setup, model and voice discovery, authorization fields and supported HTTP/WebSocket adapters. Preserve existing saved credentials and the established backup/recovery mechanisms.
- Improve dictation controls, compact same-target action groups, cross-step image galleries, quick-button toggles and editors, and windowed chat navigation and lifetime handling.
- Create ordinary task chats with an explicit text provider/model or configured new-chat defaults instead of inheriting a Spark Live model. Add registry-backed syntax adapters, structured Code Mode search and errors, partial results and budget receipts; negotiate supported MCP protocol versions and separate cached catalogues from verified execution.
- Add basic voice-tool recipes and protect microphone capture against reads spanning pause/resume. The cause of the owner's intermittent device closure remains unconfirmed; hardware and live API acceptance are separate from JVM tests.
- Keep existing Demo capacity limits, SF1 licensing and separate Android app IDs. Publish only the optimized Demo APK; Full is unlocked in place on the direct distribution. Google Play is unchanged by this release.


## 0.2.37-alpha / 0.2.37-alpha-demo (41) — 2026-12-15

- Preserve saved MCP authentication and connection metadata when an agent reconnects with omitted or empty headers. Reject silent replacement of existing headers, transport changes and reusing a saved name for another endpoint. Deliberate edits and clearing in Settings remain available.
- Restore Edge/windowed overlay visibility if a screen capture is cancelled while returning from the UI dispatcher, hiding a later surface fails, or no overlay was visible at the start. Preserve serialized capture and ordinary screen-action protections.
- Add regression coverage for successful and failed authenticated reconnects, unavailable protected storage, saved-target protection and interrupted overlay capture. Keep Demo limits, licensing, backup/restore and database format unchanged.

## 0.2.36-alpha / 0.2.36-alpha-demo (40) — 2026-12-14

- Added hands-free controls inside the existing chat, with standard streaming speech or a realtime voice frontend for OpenAI, Gemini, Grok and compatible custom endpoints, including current/legacy OpenAI and Azure adapters.
- Discover available realtime models and voices where supported, with documented built-in voices, search and manual selection. Keep credentials in existing protected provider connections.
- Save full voice transcripts after turn completion and audio playout, retain unfinished text, and journal pending imports atomically while the main agent is busy. Preserve genuine USER speech; attribute voice output and visible task handoffs to the voice ASSISTANT. Mark voice context for normal and group chat agents; retain normal task permissions.
- Use media volume for realtime voice playback. Improve TTS start latency and speech batching; allow instruction/profile imports from files and removal of stale favourite models.
- Include the chat switcher, long-running MCP controls and live tool-access updates introduced in the locally prepared 0.2.32 work below.
- Prevent protected MCP read failures from silently falling back to stale plaintext and overwriting authentication; preserve intentional no-auth entries and report failed saves. MCP toggles never rewrite keys. Backup formats remain compatible.
- Keep 84 built-in tools in 13 areas. Realtime frontend delegation tools are a separate internal voice interface. No provider credits or hosted models are included. Google Play production availability is independent of this direct Demo release.

## 0.2.32-alpha / 0.2.32-alpha-demo (36) — prepared 2026-12-13

- Made the chat switcher permanently available. Manually pinned chats stay until removed; automatic entries remain while answering and for five minutes of inactivity. Opening, typing and manual reading refresh that lifetime without treating automatic scrolling as user activity.
- Removed the hidden 60-second MCP HTTP read cutoff and the legacy SSE 25-second reply cutoff. Connection/initialization budgets remain bounded; HTTP waits are cancellable and SSE returns the matching result without waiting for the stream to close.
- Extended existing command controls with `call_id`: inspect, list, wait for or cancel an individual tool call. Long MCP work can return immediately with `background=true` and a caller `operation_id`, retain its complete result and attachments, and avoid automatic replay after an uncertain process restart. Remote cancellation depends on server support.
- Refresh tool availability for the next model request in an already-running chat and check live access flags before dispatch. Distinguish the two built-in Code Mode entrypoints from enabled external MCP servers and cached tools on disabled connections.
- Fixed MCP switches clearing protected authentication headers when a redacted database row was saved as a complete connection. Switches now update only enabled state, without writing secret storage or secret history.
- Serialize the enabled-state update with existing configuration recovery and a fresh database transaction, so a queued switch does not overwrite restored connection fields or resurrect a deleted connection. Existing encrypted backup/restore formats and Android Keystore aliases remain unchanged.
- Keep 84 built-in tools, 13 tool areas, all 13 languages, Room schema 17 and chat archive format 10. This version is prepared locally; publication and download links are separate release steps.

## 0.2.31-alpha / 0.2.31-alpha-demo (35) — 2026-12-12

- Added typed, persisted quick-control bindings for supported individual settings, MCP connection switches, provider parameters and chat actions. The native picker groups Buttons / Settings with search; compact editors preserve the latest underlying settings and exclude credentials / connection plumbing.
- Exposed the existing reconnect-all-stack action prominently and in new panel defaults; retained existing Termux, SSH and MCP reconnection behavior. MCP switches use stable saved IDs and the existing edition-aware manager; disabling clears only ForgeMind's MCP protocol session.
- Added Edge window entrance/exit motion without remounting chat content on focus changes. Corrected side anchoring, rotated-shape bounds and edit-mode snapping; cancelled drags are not saved.
- Added contrast-corrected familiar light/dark palettes, improved surface separation and readable controls while preserving old/custom palette values.
- Gave manual chat reading priority over generation following, stabilized the pinned-answer spacer, and guarded deferred quick chat actions against stale navigation.
- Includes all previously unpublished 0.2.28–0.2.30 changes, including parallel chats, spend budgets, task/media compatibility and incremental Map-Reduce compaction. Chat Database originals and already-generated summaries are retained.
- Direct Demo keeps its separate package and existing capacity policy; valid direct SF1 licensing unlocks Full in place. GitHub release assets contain only the signed optimized Demo APK.

## 0.2.30-alpha / 0.2.30-alpha-demo (34) — 2026-12-12

- **Parallel chats (multiple models simultaneously):** refactored `AgentEngine` from a single global run slot to per-session `ActiveRunSlot` concurrency (`maxParallelChats` in `AgentSettings`, default `3`, configurable `1..8` in **Settings → Agent → Permissions & Limits**) with per-session `runningSessionIds`, `liveStreamingMessages`, `statusBannersBySession`, `taskPauseStatesBySession`, targeted `cancelRun(sessionId)` / `requestTaskPause(sessionId)` / `resumeLiveTask(sessionId)`, focus-aware streaming TTS so background chats never talk over the open chat, `screenActionMutex` serializing Accessibility screen taps across concurrent chats, and `AgentForegroundService` / `onRunBecameIdle` lifecycle waiting until the last active chat finishes.
- **Parallel-chat UI (`ChatScreen`, `ChatDrawerPanel`, `MainViewModel`):** decoupled current-chat running state (`isRunningHere`), live streaming overlay, retry/edit/compaction locks, and Stop button (`vm.stopAgent(session.id)`) from background chats; added live green running-chats pill (`● N`) in the top bar opening an interactive Running Chats dialog (jump to any chat, stop individually, or Stop all), and updated `ChatDrawerPanel` to highlight every active chat simultaneously.
- **Visual design & curated theme palettes:** added 7 high-craft dark studio themes (`Obsidian Indigo`, `Midnight Emerald`, `Royal Amethyst`, `Copper Espresso`, `Nordic Frost`, `Rose Quartz`, updated `AMOLED Pitch`) with harmonious primary + secondary (`AccentCyan`) accents, dynamic `AccentGlow` and `Divider` tokens, and matching terminal palettes while preserving all existing comfort presets; replaced compact theme chips in **Settings → Theme** with a 2-column visual **Theme Gallery** of mini-UI preview cards; refined `ForgeKit` card borders and accent-tinted `ForgeNavRow` icon tiles, added subtle accent rims on user bubbles, ambient glow on the empty chat hero, and active focus framing on the top Edge window.
- **13-locale parity & tests:** added 5 localized strings across all 13 bundled locales (2763 translatable keys, 100% parity) and added `Release0230ParallelAndThemeTests`.

## 0.2.29-alpha / 0.2.29-alpha-demo (33) — 2026-12-12

- **Floating Chat strictly Classic-only:** restricted `FloatingChatService` and the Floating Chat top-bar toggle exclusively to `AppInterfaceMode.CLASSIC` (`ChatScreen.showFloatingChatButton`, `EdgeWorkspaceModules`, `MainActivity`); switching to `EDGE_WIDGETS` or `BOTH` hides the Floating Chat button and stops `FloatingChatService` automatically so Edge remains the clean windowed overlay experience.
- **Spend & Usage Dashboard + Hard USD Budget Guard:** added **Settings → Spend & Budget** (`UsageBudgetSettingsPane`, pinnable to Edge and searchable via `SettingsSearchCatalog`) displaying rolling Today / 7-day / 30-day USD spend, request & token totals, daily budget progress bar, monthly per-model breakdown, and configurable Daily / Per-Run hard USD spend caps (`AgentSettings.dailySpendLimitUsd`, `AgentSettings.perRunSpendLimitUsd`) enforced before every turn in `AgentEngine.checkSpendBudgetExceeded` (`TokenAccounting.evaluateSpendBudget`).
- **Unified Settings Polish & Embedded Edge Portals:** replaced placeholder stub pages for `SettingsTab.ASSISTANTS`, `SettingsTab.SCHEDULES`, and `SettingsTab.API_JOURNAL` with full inline embedded composables (`AssistantProfilesContent`, `SchedulesContent`, `ApiJournalContent`) usable directly in Settings and pinned Edge windows; introduced unified `SecretOutlinedTextField` (masked by default with eye toggle) and `ForgeTextSetting(secret = true)` across Providers, Media API, Web Search, Proxy, WebDAV, SSH PEM keys, and Credentials Vault (keeping non-secret identity fields like `username` readable); added `UnsavedChangesBanner` + `UnsavedChangesConfirmDialog` switch protection in Providers, SSH Environments, and Voice panes.
- **Hands-Free Voice Conversation Mode (over STT + VAD + Chat + TTS):** added `VoiceSilenceDetector` end-of-speech auto-stop to `AudioRecorder.startRecording` (backward-compatible default `0L` for push-to-talk), continuous hands-free conversation controller in `MainViewModel` working with any configured STT provider (Groq Whisper / OpenAI / Custom / Android STT), any active chat model with all 84 tools, and streaming/after-reply TTS with acoustic echo settle, plus full-screen `HandsFreeVoiceDialog` with amplitude-reactive pulsing orb, tap-to-send / tap-to-interrupt barge-in, Pause/Resume, and safe cleanup, launched from Chat `⋮` → **Hands-Free Voice**.
- **Per-endpoint maximum images per request (`MediaEndpointConfig.maxImagesPerRequest`):** replaced the hardcoded `1..4` clamp in `MediaGenerationEngine.generateImage` with an individual per-endpoint limit (default `4` for classic APIs, configurable `1..100` in **Settings → Image & Video API** with `1`/`4`/`10`/`20`/`30` presets, card `max N` badge, classic-API warning when set above `4`, and `max_images_per_request` surfaced in `media_endpoints(action="list")`).
- **13-locale parity & tests:** added 34 localized strings across all 13 bundled locales (2758 translatable keys, 100% parity) and unit test coverage in `Release0229FeaturesTests` and `Release0226FixesTests`.

## 0.2.28-alpha / 0.2.28-alpha-demo (32) — 2026-12-12

- **Landscape top-edge dragging for ticker & Edge/Floating buttons:** added `fitInsetsTypes = 0` + `isFitInsetsIgnoringVisibility = false` on Android 11+ `TYPE_APPLICATION_OVERLAY` params (`EdgeWorkspaceService`, `FloatingChatService`), added `EdgeTriggerLayoutMath.resolveOverlaySafeInsets` so landscape mode ignores invisible/phantom top status-bar insets (`top = cutout.top == 0`) and removes the `20dp` top non-flush wall in landscape, and adapted `InAppAiTickerOverlay` vertical safe margins for compact/landscape viewports.
- **Edge windows, Floating Chat, Voice & Notifications polish:** prevented `FloatingChatService` startup crash when overlay permission is missing, added `onConfigurationChanged` live re-clamping on rotation, synced Floating Chat mic/transcribing state with shared `AudioRecorder`/`SttManager`/`VoiceCaptureCoordinator`, fixed typed Floating Chat replies skipping Auto-Speak TTS and status banners erasing the `"🔊"` stop-TTS badge, wired `AudioRecorder.onUnexpectedStop` to release `TtsManager.micSuppressionCount`, mounted `ArchiveImportDialog` inside `EdgeWorkspaceActivity`, added `RestoreDialogDensity` + `.imePadding()` + `LocalEdgeWindowIsTop` Back-button gating across Edge/Chat/Settings/Preview modals, updated multi-window Z-order on content tap (`PointerEventPass.Initial`), added frameless corner pill clearance, fixed `UnifiedStatusNotification` tap in `EDGE_WIDGETS` mode and `lock` synchronization, made `AgentForegroundService` `ACTION_STOP_AGENT` stop immediately, and made `AppShutdownCoordinator` flush drafts synchronously (`flushNowSync`) and call `ttsManager.shutdown()`.
- **Chat, Dialogs, Viewer, Preview, Terminal & Settings polish:** added `statusBarsPadding()`/`navigationBarsPadding()` + loading spinner to `InAppAttachmentViewerDialog`, eliminated `PreviewScreen` URL flicker on Go, made `TerminalScreen` mode chips horizontally scrollable, added copy toast feedback in `TaskJournalResultDialog` and `KnowledgeManagerDialog`, added `Reject all` confirmation and non-clipping buttons in `MemoryManagerDialog`, fixed `ProvidersSettingsPane` manual `contextWin` validation, separated `XTTS_V2` vs `XTTS_EXTERNAL` voice cache, scoped SSH test busy/result state per profile + delete confirmation, added Edge preset overwrite confirmation + `FlowRow` color swatches, added URL/JSON validation & delete confirmation in `MediaEndpointsSettingsPane`, filtered irrelevant `SetupReview` warnings for `CHAT_ONLY`/`CLASSIC` users, trimmed Skill URLs and fixed Edit dialog title, fixed Temp Storage `Clear All` enabled guard + busy indicator, guarded License clipboard paste (`itemCount > 0` + `.trim()`), surfaced `mcpHostRuntime.lastError` in `LocalAiSettingsPane`, and preserved Local ADB pairing code until pairing succeeds.
- **Core reliability & safety:** replaced TOCTOU schedule run release+claim with atomic `ConversationFeatureStore.claimOrPromoteQueuedRun`, wrapped `MediaGenerationEngine` diagnostics with `RequestDiagnostics.binding.asContextElement(...)`, preserved query strings in OpenAI/Venice video poll/retrieve URLs, marked HTTP 200 HTML portals as `non_json` (`ok = false`) and URL-encoded `QUERY_KEY` in `MediaModelScanner`, fixed `Long` overflow check in `ForgeMcpHostServer.readChunkedBody`, preserved existing MCP cached tools/metadata on failed reconnect in `McpClientManager`, scrubbed `browser_agent_tabs(action="cookies_export")` via `CredentialPrivacy`, and rethrew `CancellationException` cleanly across ViewModel & Schedule paths.

## 0.2.27-alpha / 0.2.27-alpha-demo (31) — 2026-12-12

- **Automatic endpoint tracing & model capability analysis for Image & Video APIs:** added `MediaModelScanner` mirroring `ModelScanner` for media endpoints — auto-derives and traces candidate catalog URLs across **OpenAI (`/v1/models`)**, **OpenRouter (`architecture.output_modalities`)**, **Venice.ai (`?type=image` & `?type=video`)**, **Google Gemini (`v1beta/models` `supportedGenerationMethods`)**, **Automatic1111 / Forge (`/sdapi/v1/sd-models`)**, **ComfyUI (`/object_info/CheckpointLoaderSimple`, `/models/checkpoints`)**, and custom/LAN gateways (`/api/models`, `/api/v1/models`) while strictly enforcing `localOnlyMode` and redacting secrets.
- **Visual media model browser, discovery trace & programmatic access:** upgraded **Settings → Image & Video API** with **Scan & trace** inside the endpoint editor (works on unsaved drafts), a dedicated **Models** browser dialog on every endpoint card (filter pills All / Image / Video, search, `IMAGE`/`VIDEO`/`EDIT` capability & pricing badges, 1-tap selection, saved/pinned model chips, optional Models catalog URL override, and expandable step-by-step Discovery Trace showing URL, HTTP status, latency, format, and match counts); extended `media_endpoints(action="discover", endpoint?, kind?, query?, limit?)` and added Bearer-authenticated `POST /api/media/discover` on `ForgeMcpHostServer`.
- **Fixed rapid double model-switch / double handoff infinite error loop:** serialized `MainViewModel.updateSessionModel` (`modelSwitchSeq` + job cancellation) so concurrent taps never overwrite the DB out of order; updated `AgentEngine.prepareModelHandoff` to read fresh session state and collapse back-to-back unanswered `model_handoff` chains (`A → B → C` cleanly becomes `A → C`, `A → B → A` unwinds without looping); rolled back zero-progress failed branches before model-switch/fallback retries, fixed the `updateModelIfMatches` CAS mutation order, added a hard `MAX_CONSECUTIVE_RECOVERY_CONTINUES` cap, and added `appendOrMergeAssistant` in `buildWireHistoryInternal` so consecutive `ASSISTANT` turns never poison OpenRouter/Anthropic/Gemini/Venice requests with repeating HTTP 400 errors.
- **Schedules FIFO queue UI & 13-locale polish:** updated `SchedulesDialog` to display live `Queued` status and exact FIFO queue position (`#1`, `#2`, …) from `pendingScheduleQueue`, and added 18 localized strings across all 13 bundled locales (2724 translatable keys, 100% parity).

## 0.2.26-alpha / 0.2.26-alpha-demo (30) — 2026-12-11

- **Persistent FIFO queue for overlapping scheduled tasks & immediate post-run handoff:** when a scheduled prompt or `run_now` overlaps with an active `AgentEngine` run, it is never cancelled or dropped; it is persisted into `ConversationFeatureStore.pendingScheduleQueue` (`STATUS_QUEUED`, `blockedReason="queued_after_active_run"`, with live `queuePosition` and `queuedCount` in `schedule_manage(action="list")`) and dispatched automatically in strict FIFO order the moment `AgentEngine` becomes idle (`onRunBecameIdle` → `ScheduleService.onAgentIdle`), sharing a single atomic `claimRun(occurrence)` execution path with `ScheduledPromptWorker` so WorkManager remains a crash/Doze safety net with zero duplicate runs, and cancellation before start never disables the schedule.
- **API Image & Video generation model endpoints (callable directly by the chat text model & via local HTTP):** added `MediaEndpointConfig` / `MediaGenerationSettings` (with encrypted dedicated keys in `EncryptedSharedPreferences` or 1-tap reuse of existing provider keys/proxies, strict `localOnlyMode` enforcement on both API URLs and downloaded media URLs, and API Journal logging) and `MediaGenerationEngine` supporting **OpenAI Images (`/v1/images/generations` & multipart `/v1/images/edits`)**, **OpenRouter Image (`chat/completions` `modalities=["image","text"]`)**, **Venice Image (`/api/v1/image/generate`)**, **Google Gemini Imagen / Native Image**, **Custom / LAN Image HTTP JSON**, **OpenAI Videos / Sora (`/v1/videos`)**, **Venice Video (`/api/v1/video/queue` + `/retrieve`)**, **Google Gemini Veo (`predictLongRunning`)**, and **Custom / LAN Async Video HTTP + polling** (with `poll_only_job_id` resumption).
- **3 new built-in `media` tools (84 tools / 13 areas) & local HTTP endpoints:** exposed `media_endpoints`, `media_generate_image`, and `media_generate_video` to the active chat model (Classic, XML/JSON, and Code Mode; saving outputs to `internal/_temp/media/` and attaching images/videos directly to the chat message by default), wired `LiveCapabilityAvailability` and `ToolPermissionPolicy` (`READ` for `media_endpoints`; `CHAT`/`WRITE` + MCP fail-closed guard for generation), exposed loopback HTTP routes (`GET /api/media/endpoints`, `POST /api/media/generate-image`, `POST /api/media/generate-video`, OpenAI-compatible `POST /v1/images/generations`) on `ForgeMcpHostServer`, added the dedicated **Settings → Image & Video API** pane (with quick-add presets, inline Test dialog, deep search & Pin-to-Edge), and added 45 localized strings across all 13 bundled locales (2706 translatable keys, 100% parity).

## 0.2.25-alpha / 0.2.25-alpha-demo (29) — 2026-12-11

- **Redesigned Memory Hub, entry points & actionable notifications:** replaced the broken Settings → Memory empty-screen popup hack with an inline 3-tab `MemoryManagerContent` (`Notes` with scope filter chips `All`/`This chat`/`Profile`/`Legacy`, keyword/semantic chips and search; `Proposals` with inline content/diff previews, 1-tap Approve/Reject and bulk Approve All/Reject All; `Settings` with toggles, sliders, Knowledge & semantic model controls and legend); upgraded Chat and Edge Memory with a rich inline `MemoryProposalNotificationBanner` supporting instant 1-tap Approve/Reject + Details without modal hunting, amber pending-proposal indicator dot on the chat `⋮` button, and elevated `Memory (+N)` / `Knowledge Base` entries with live counts in Settings Hub and Chat `⋮` menu.
- **Setup Wizard scenario-first onboarding & empty-chat stack status:** moved the scenario selector (`Chat Only` / `Files & Browser` / `Coding & Termux` / `Full Stack`) above the interface-mode cards in `SetupWizardScreen`, and added a live connected-stack pill (`Connected now: ...`) to the empty chat screen.
- **PDF extraction provenance & unified Termux `file_info` parity:** `InAppDocumentParser.parsePdf` and `WorkspaceManager.extractPdfDetailed` now scan per-page text layers and return `extraction_method="pdfbox_text_layer"`, `text_layer_present`, `ocr_used=false`, `page_count`, `empty_pages`, and an explicit scanned/empty-page warning in `file_read`; `WorkspaceManager.fileInfo` for `termux_ssh` now outputs unified `Absolute path`, `Type`, `Size`, `SHA-256`, `Lines`, `Items inside`, and `Modified` metadata matching internal files.
- **Separate Code Mode approval wait budget & process identity:** `CodeModeApprovalTracker` and `AndroidWebViewCodeModeRuntime` now pause the JS execution countdown while waiting for owner confirmation (`approval_wait_ms`, `execution_ms`, `max_approval_wait_ms`, `registered_at_ms`, `expires_at_ms`) with a separate human-approval ceiling (`300s`) instead of burning short script timeouts; `agent_workspace_status` now exposes `app_pid` and `app_started_at_ms` (`ForgeMindApp.PROCESS_STARTED_AT_MS`).
- **Browser screenshot frame readiness, catalog sync & 13-locale parity:** added `isSolidColorBitmap` single-retry blank-frame protection and frame-invalidate wait (`450ms`/`600ms`) in `AgentBrowserController.captureScreenshotSessionUnlocked`, updated `ToolCatalog` / tool schemas (`81` tools / `12` areas), and added 24 localized strings across all 13 bundled locales with 100% parity.

## 0.2.24-alpha / 0.2.24-alpha-demo (28) — 2026-12-11

- **Fast cold-start & tiered lightweight chat-list loading:** moved synchronous 22-table `spillOversizedRows` / `repairMissing` maintenance and stale-state startup scans completely off `onOpen(db)` and `MainViewModel.init` into deferred background maintenance; added read-only `sqlite_master` trigger verification (`ensureTriggersInstalled`), safe WAL pragmas (`synchronous=NORMAL`, `temp_store=MEMORY`, `cache_size=-8000`), and lightweight `ChatSessionDao` header projections (`observeLightByArchive`, `observeLightArchivedInFolder`, `observeCountByArchive`, `observeArchivedCountsByFolder`, `getLightAll`) that skip `compactedSummary`/`branchSelectionsJson`/`agentTaskJson` and `large_text_chunks` SHA-256 reads. Stage 1 immediately loads the top 30 active headers and restores the open chat; Stage 2 backfills remaining active headers in the background; unopened chats never hydrate context blobs until opened; Archive rows stay unloaded until the Archive tab or an inline folder archive spoiler is opened; `ChatLineageResolver` scopes queries to active session IDs; and `ForgeMindApp.onTrimMemory` trims `LazyChatHistory`.
- **Separate auto-archiving rules for unfiled chats vs folders:** new `ChatArchiveSettings` and `ChatAutoArchivePolicy` (stored in DataStore with zero Room schema changes) configure independent age/active-count rules for unfiled chats (`folderId == null`) and folders default (`folderId != null`), plus per-folder overrides (`INHERIT_FOLDERS_DEFAULT`, `NEVER`, `CUSTOM`, `FOLDER_DATABASE`) in `FolderEditorDialog` and Settings → Agent → Context & History with an on-demand **"Apply archiving rules now"** sweep. Pinned, open, running, and scheduled chats are strictly protected, and archived folder chats preserve their `folderId`.
- **Hybrid semi-archive / shared-database folders:** folders now display a collapsible inline **`Folder archive · N`** spoiler with lazy pagination (`ChatDrawerPanel`); any chat inside a folder with shared context enabled automatically receives a compact token-bounded Folder Directory and verified on-demand excerpts across **all active AND archived** sibling chats (`FolderSharedContextPolicy` + `HistoryRecallIndex.searchSessions` + bounded fallback), strictly categorized by chat title, `session_id`, and `ACTIVE`/`ARCHIVED` status while enforcing `ContextExclusionPolicy`.
- **Updated tool protocol & self-reported capabilities (`capabilities_catalog`):** upgraded `chat_search_history` with `scope="folder"`, `folder_id`, `include_subfolders`, `is_archived`, and excluded-message filtering; enriched `chat_list_sessions` folder metadata with `active_count`, `archived_count`, `archive_mode`, and `shared_context_enabled`; and synchronized `ToolCatalog`, `AgentEngine` ecosystem prompts, `CodeModeEngine`, and all 13 bundled locales (24 new keys, 100% parity).

## 0.2.23-alpha / 0.2.23-alpha-demo (27) — 2026-12-11

- **Provider compaction HTTP 404 recovery & large-context scaling:** `AuxiliaryCompletionPolicy` now retries OpenRouter compaction with `Reasoning.PROVIDER_DEFAULT` (removing injected `reasoning` parameters) when a preset or reasoning-strict model responds with HTTP 404 (`No endpoints found that can handle the requested parameters`) or 400/422 parameter errors, handles blank `extraBodyJson` safely, scales `ContextCompactor` chunk ceilings up to `500K` chars on `1M+` windows with `(providerId/modelId)` failure diagnostics, adds the `2M` preset, and unifies manual/suffix context caps up to `16M` tokens.
- **Model access to Chat Database compaction (`context_compact`):** exposed `mode` (`auto` | `database` | `summary`), `keep_messages`, and `session_id` (with `MCP_SESSION_CONTEXT_REQUIRED` guard) on `context_compact`; `mode="database"` folds older turns into the lossless Chat Database with zero LLM call, works mid-turn while preserving the active live turn, and remains available even when LLM summary compaction is paused after an error.
- **Zero excluded-context leaks across model switches (`ModelHandoff`):** `MainViewModel.setMessageExclusion` now excludes all steps and paired tool outputs of a merged visual assistant turn (`ContextExclusionPolicy.affectedGroup`) and invalidates existing `model_handoff` packets on the active branch; `AgentEngine.prepareModelHandoff` rejects stale packets (`ModelHandoffPolicy.isStaleForBranch`), and `ModelHandoffPolicy.prompt` filters references strictly by `eligibleMessageIds` so excluded/deleted text is never re-injected when switching models.
- **UI freeze, RAM cache cap & folder new-chat race fixes:** eliminated Room transaction storms and N+1 `large_text_fields` reads across `LosslessChatDaos`, `LargeTextStorage`, `LargeTextEntities`, and `ChatHistorySource`; bounded `LazyChatHistory` by explicit total (`4M` chars) and per-session (`1.5M` chars) LRU RAM budgets with `trimMemory`; added `SessionCreationGuard` coalescing with immediate frame-0 chat switching and folder auto-expansion (`ChatDrawerPanel`) so tapping New Chat inside a folder never freezes or spawns duplicate chats; and offloaded `historyPresentation`, `mcpServers`, `chatLineageGraph` (structurally deduplicated), and `currentSnapshots` (`WhileSubscribed`).

## 0.2.22-alpha / 0.2.22-alpha-demo (26) — 2026-12-11

- **Recents visibility & complete swipe-away shutdown across all window modes:** `MainActivity` stays parked in Android Recents (`moveTaskToBack`) instead of removing its task in `EDGE_WIDGETS` / `BOTH` modes, so ForgeMind always appears as a single card in Android Recents; swiping it away triggers `AppShutdownCoordinator.shutdownAll` via `onTaskRemoved` across `EdgeWorkspaceService`, `FloatingChatService`, and `AgentForegroundService` (`START_NOT_STICKY`), closing Edge windows, floating chat, active agent runs, voice/TTS, Preview server, MCP Host, and unified status notification cleanly.
- **MCP Host security defaults & explicit session context:** changed `McpHostSettings` defaults to `requireAuth = true` (with auto-generated token) and `exposeShellAndWriteTools = false`; added structured `MCP_SESSION_CONTEXT_REQUIRED` errors with guidance (`chat_list_sessions` + explicit `session_id`, or `scope="all"` for `chat_search_history`) across `chat_read_session`, `chat_search_history`, `chat_export_markdown`, `chat_manage`, `session_audit_log`, `knowledge_*`, and `memory_*`, plus `session_id` parameter support for Knowledge and Memory tools over MCP.
- **Browser scheme validation, multi-tab close & embedded shell exit code:** rejected unsupported URL schemes (`data:`, `javascript:`, `file:`, `content:`, `blob:`, `ftp:`, `intent:`, etc.) with `UNSUPPORTED_URL_SCHEME` before URL normalization or tab allocation; added `tab_ids` array support to `browser_agent_tabs(action="close")`; and preserved the real OS process exit code (instead of `-1`) in `EmbeddedAiShell` when a command such as `exit 7` terminates the persistent shell before emitting the completion sentinel.
- **Knowledge staleness diagnostics, command-status clarity & 13-locale polish:** added live local-file staleness fields (`source_status`, `source_stale`, `current_source_hash`, `reindex_hint`, `has_stale_sources`) to `knowledge_search(action="list"|"search")`; added explicit `operation_ok` and `command_succeeded` fields plus `operation_id` schema support to `kill_command` / `check_command_status`; replaced misleading `"Active in Chat"` with `"Selected in Chat"` (`prov_active_badge`) and removed stale `"74"` tool-count copy from `mcp_host_code_mode_sub` / `settings_code_mode_tools_sub` across all 13 bundled locales.

## 0.2.21-alpha / 0.2.21-alpha-demo (25) — 2026-12-09

- **Strict local-only privacy isolation:** new `localOnlyMode` toggle enforced at `ProviderLocalityPolicy`, `ModelFallbackSequence`, `AgentEngine`, and a hard `LlmRouter` killswitch preventing automatic cloud fallback, compaction, or auxiliary model requests when local/LAN endpoints fail.
- **Unified ForgeMind status notification with Stop controls:** consolidated Agent, Edge Workspace, Floating Chat, Termux helper, Preview server, and MCP host into one HyperOS-safe notification (`forgemind_status`) with direct Stop actions for every active background service (plus Stop on scheduled runs), localized across all 13 bundled languages.
- **Context compaction & handoff integrity:** hardened `ChatContextArchivePolicy` so a missing/blank summary never hides initial messages behind a stale cutoff and a mismatched cutoff never double-sends both full history and summary; added `autoCompactionSplitIndex` so mid-turn auto-compaction never empties the outgoing prompt window; eliminated duplicate/stale summaries in `ModelHandoffPolicy` and `BranchMergeRepository`.
- **Task plan lifecycle & cross-chat family orchestration:** added owner-confirmed `plan_reset`, automatic reset of completed plans on new goals (`reset_completed`), actionable revision-conflict diagnostics, tree-wide `chat_manage` planning across main chat, branches, siblings and child chats (`plan_list_family`), and default lineage linking in `create_session`.
- **Concurrent `operation_id` atomicity, compact workspace projections & UI polish:** serialized concurrent `run_command_async` calls per `operation_id` (`withOperationIdLock` + `OPERATION_ID_CONFLICT`) to eliminate parallel duplicate launches; added `compact`, `sections`, `max_tasks`, `max_snapshots` projections and `counts` to `agent_workspace_status`; and compacted windowed/internal dialogs (`TaskPlanStrip`, `TaskPlanDialog`, `TaskJournalPanel`, `ApiJournalDialog`, `MemoryManagerDialog`, `SkillsSettingsPane`, `TempStorageSettingsPane`, `EdgeWorkspaceScreen`).

## 0.2.20-alpha / 0.2.20-alpha-demo (24) — 2026-12-07

- **Instant tail-first chat switching & storage reliability:** two-stage tail-first history loading (last 12 messages on frame 0 from an isolated 6-chat LRU cache, followed by background backfill), read-first snapshots avoiding blocking write locks, and fixes for stale history projection crashes and backup DB contention.
- **Exact Edge window/ticker positioning & unified microphone:** converted Edge window dragging and corner resizing to raw screen coordinates without spring-back on release, added landscape Edge trigger layout math, and unified microphone capture (`VoiceCaptureCoordinator`) across main chat, floating overlay, ticker, and Edge windows with consistent Android 14+ microphone FGS handling.
- **Termux Helper `v1.0.7` & unambiguous agent state:** live helper handshake with PID, start time and script SHA-256 for automatic stale-daemon upgrades; single-process `select`-based task runner preserving chronological `stdout`/`stderr` order and UTF-8 boundaries; consistent `CANCELLED` (`exit_code=130`, `SIGINT`) contract; `operation_id` idempotency/lookup across local and remote tasks; stripped internal exit markers from embedded shell logs; and terminal tab close support.
- **Safer file, browser, Code Mode, knowledge & schedule tools:** editor-to-disk synchronization, conflict-guarded file restores (`RESTORE_CONFLICT` + automatic pre-force backup), structured `file_read` pagination with SHA-256, project-scoped search with cursors, browser batch preflight rejecting >100 steps before execution, atomic cancellation of pending approvals on Code Mode timeout (`CODEMODE_APPROVAL_TIMEOUT`), paginated Code Mode child audit, inspection/revision reporting for disabled Knowledge documents, and live schedule run observability (`run_id`, `blocked_reason`, `recentRuns`).
- **Provider UX, API Journal & security:** multi-line custom headers paste, JSON/cURL connection importer, Ollama context-window discovery, OpenAI `prompt_cache_key` and auto-context fixes, copy button and 1000-entry FIFO ring buffer in API Journal, encrypted MCP custom headers, and resolved Code Mode / Local AI OOM deadlocks.

## 0.2.19-alpha / 0.2.19-alpha-demo (23) — 2026-12-03

- **Quick Reconnect & Connection Center:** one-tap reconnect hero card in Settings, dedicated Connection Center screen and Edge module, 5 built-in combo shortcuts (All Stack, Coding Termux+MCP, Remote SSH+MCP, Screen+Edge, After Reboot) and user-created custom combo shortcuts preserved under R8.
- **Strict safe Termux connect sequence:** follows 1. Install / connect Termux helper → 2. Reconnect bridge → 3. Test SSH across Connection Center, Termux setup card and Environments bridge card, never restarting user Termux sessions/servers and preserving active MCP sessions while the agent is running. Fixed Termux helper version formatting (`%1$s`) across all 13 locales.
- **Manual Permission Tracking & OEM Recovery:** new Permissions & Recovery pane tracks owner-granted permissions, detects OEM/Android revocations (with cold-start Accessibility protection and per-grant Dismiss), and offers guided step-by-step recovery or optional Android 11+ Local ADB restore strictly for previously owner-granted permissions.
- **Settings Hub, Deep Search & Pin Any Setting to Edge:** deep synonym search across settings, one-tap pin-to-Edge for any settings section with isolated pinned Edge windows (27 portal sections), and adaptive Setup Wizard profiles (`Chat Only`, `Files & Browser`, `Coding & Termux`, `Full Stack`).
- **13-language parity for all new UX & strict channel isolation:** all 129 new strings localized across all 13 bundled languages; reinforced Play Store isolation (`PLAY_STORE_BUILD` blocks every route to third-party SF1 activation including restored Edge shortcuts) and enforced Demo capacity limits (`WorkspaceCapacity`, including MCP and Edge windows) inside Connection Center.

## 0.2.18-alpha / 0.2.18-alpha-demo (22) — 2026-11-30

- Chunked lossless chat/reasoning/tool-result storage, streaming import/export, recovery and scoped chat-history reads.
- Local document RAG, semantic search, assistant profiles, model comparisons and group conversations.
- Owner-enabled plans, pause/resume and a paged canonical action journal with full result viewers; no inferred assignment of commands to plan steps.
- Per-chat/inherited approvals, grouped tool controls and named custom instruction presets.
- Compaction retries that preserve originals, a persistent pause after failures, and chat-database context mode.
- Up to 20 concurrent AI page loads in Full, a 20-tab hard cap without silent eviction, all-page search and parallel per-tab batches (100 actions total). Demo capacity limits remain.
- Floating chat ownership/scroll fixes, compact dialogs, full thought viewing, theme/rounded-corner improvements, continuous ticker motion and usage estimates.
- Signed, non-debuggable, R8/resource-shrunk Demo APK; Full/Play build stays separate. Existing native alignment checks and additional query tests are included in release verification.


## 0.2.15-alpha-demo — 2026-11-28

- First direct Demo APK, separate Android package and Termux helper namespace; verified SF1 activation unlocks managed workspace capacity in place.
- Shared admission checks for terminal/browser/editor capacity, MCP connections, schedules, local image batches and Edge windows; existing work is retained.
- Current Code Mode and on-device LiteRT-LM source, model catalogue and storage controls; 76 registered tools.
- Earlier speech chunks and idle flush; first Edge request is kept small instead of merged back into a large request. Upstream speech latency can still vary.
- Terminal creation/replacement reserves capacity before remote side effects; CI uploads only Demo QA binaries.

That release distributed only the Demo APK. Full source was available; the Play channel at that time was 0.2.14-alpha/16.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [0.2.10-alpha] - 2026-11-19

### Added
- Real-time TTS **Pause / Resume** (`⏸ / ▶`) across all 4 engines (XTTS-v2, Microsoft Edge Neural, OpenAI TTS, Android TTS) with paused status bar in chat.
- **Voice barge-in** (`onUserMicStarted` / `onUserMicFinished`): tapping the microphone in chat or floating overlay (card/ticker) or pressing Stop immediately silences AI speech and suppresses auto-TTS during voice capture.
- Unified 3-mode auto-speak selector (`Off` / `After reply` / `Streaming`) synchronized between Chat `⋮` menu and Voice settings, plus XTTS/Android TTS language selector and instant auto-save on Voice toggles.
- Offline **Ed25519 `SF1` license key verification** (`LicenseVerifier`, `LicenseManager`, Settings → License pane, optional online check against `silentfish.dev`, encrypted `.fms` export inclusion; public key only).
- Direct Settings entries for **Assistants, Memory, Schedules**, unified **Backups & transfer** tab (ZIP + `.fms`), 3-tier tool approval presets with collapsible category toggles, and chat reading switches in Agent & Web.
- Complete **13-language localization** (`en`, `ru`, `uk`, `es`, `de`, `fr`, `pt`, `tr`, `zh-CN`, `ja`, `ko`, `hi`, `ar`): extracted 233 hardcoded Russian UI strings from 19 screens/dialogs/services and achieved 100% key parity (`1085 / 1085` translatable keys) across every locale.

### Changed & Fixed
- Rebuilt TTS playback and streaming on a unified Producer–Consumer prefetch pipeline (`3`-chunk lookahead for XTTS/Edge, `2`-chunk for OpenAI), enlarged chunk budgets (`Edge 420→1500` with fast `520`-char opener, `XTTS 155→220`, `Android 600→1000`, `OpenAI 900/3800`), coalesced short streaming fragments, and increased streaming queue capacity to `1024` so pause never drops queued speech.
- Fixed markdown speech cleanup (`cleanSpeechMarkdown`) so bold/code markers no longer leave stray spaces before punctuation (`**word**,` → `word,`), stripped invisible Unicode spaces, fixed URL-in-parentheses stripping, and added `trimPcm16Silence` to trim excessive leading/trailing silence between XTTS chunks.
- Cleaned Chat `⋮` menu (removed duplicate Search, Turbo, and separate Compaction History), merged compaction history into Context & Compaction dialog, made compaction banner dismissible, replaced always-on 48dp Chat/Command switcher with a compact Terminal icon button, styled all newer dialogs with `ForgeColors.SurfaceCard`, removed duplicate `.fms` controls from Setup Wizard Step 9, and added STT hallucination filtering in FloatingChatService + append behavior for Android STT.

## [0.2.9-alpha] - 2026-11-18

### Fixed
- Model-specific manual context is retained and used by requests; removed hidden output halving.
- Exact server budget rejections can be retried once with a smaller answer cap before streaming, without replaying completed tools.

### Added
- Reading controls, answer variants and fragment branches; immediate ticker voice input.
- Streaming speech, presets, schedules, editable approvals and scoped tool grants.
- Archive comparison and reporting, persistent per-chat drafts, quote actions, exact content search and reversible context exclusions.

Room10 and ZIP5 preserve older data via migrations and archive readers. One public release APK.

## [0.2.6-alpha] - 2026-11-18

### Added
- First-run setup guide with manual/automatic modes, saved progress and re-entry from Settings.
- Bundled Termux helper for authenticated local PTY, files and durable command tasks. The main app keeps its own UID and release certificate; no extra APK or Termux reinstallation is required.
- Android 11+ local ADB pairing through a notification, separate manual pairing/connection ports, and selected permission grants with actual readback checks.

### Changed
- ForgeMind terminals use a dedicated tmux server and owned sessions. Creating/replacing/closing them does not select native Termux server sessions. Retained sessions survive replacement.
- Lost command replies keep a stable task ID for inspection rather than automatic replay. File deletion requires explicit confirmation, including when agent autopilot is enabled.
- Automatic Termux preparation installs only missing Python/tmux and stops if existing packages need upgrading/removal. Existing SSH credentials and servers are preserved.
- Updated the bilingual website, READMEs and installation/setup guides. The release distributes exactly one main public APK.

See [setup](docs/TERMUX_SETUP.md) and [release validation](docs/releases/v0.2.6-alpha.md).

## [0.2.5-alpha] - 2026-11-17

### Security
- Release APKs are now **release builds** (not debuggable) signed with the dedicated ForgeMind release key, SHA-256 `7ced078e33f7bf877763312f4992608dc183f82df3dfc3c09f288032eeb18ba8`. The key is kept outside the repository.
- **v0.2.4-alpha was withdrawn.** It was a debuggable build signed with a local debug certificate: anyone with USB-debugging access to a phone could read its app data. Users of 0.2.4 (and earlier GitHub APKs) should export their data, uninstall, install 0.2.5 and import (see [INSTALL](docs/INSTALL.md)).

### Changed
- `capabilities_catalog` describes ForgeMind's own tools in one compact call: every built-in tool by area, `area` for details, `name` for the full schema of one tool. Tools of MCP servers are described by those servers through MCP. Results follow the normal size limits.
- A failed automatic context compaction no longer stops the chat: the run continues without compaction, nothing is deleted, and the chat shows a notice with the available options.

### Removed
- Build-internals documentation (architecture graph pages and the coverage script).

## [0.2.4-alpha] - 2026-11-17 — withdrawn

This public release collects work since 0.2.1-alpha; intermediate version numbers were not published as GitHub releases.

### Added
- Assistant profiles with instructions, categories, optional model defaults and history limits.
- Scoped memory (chat, assistant, folder, provider/model, global), mandatory approval of agent proposals, revision checks and archive transfer.
- Optional on-device multilingual semantic search for memory and tools using ONNX CPU embeddings, with cached vectors and explicit text fallback.
- Complete 66-tool catalog, guarded XML/JSON tool calls, confirmed `/term` chat commands and async command task list/status/wait/cancel.
- Compaction controls/checkpoints, model fallback approval, encrypted settings transfer and Room migrations through schema 8.

### Fixed and improved
- Browser blank-page/recreation behavior and generation continuity when changing screens; browser agent/approval panel.
- Queued/intervening input, stopping during reasoning, context preservation and instruction composition.
- Managed terminal session ownership, cleanup/numbering and four-direction controls; Accessibility connection recovery.
- Tool image forwarding, tolerant file editing/patches and backup compatibility.

### Documentation and distribution
- The release distributes exactly one public APK: `ForgeMind-v0.2.4-alpha.apk`.
- Rewrote English/Russian feature descriptions, website, tool catalog, source map and install/rollback guidance.
- CI no longer uploads release assets with a new runner debug key. **The old v0.2.1 GitHub certificate differs from this release**; export and verify a usable backup before reinstalling.
- 241 public JVM tests; Android 10+, versionCode 6. [Detailed release notes](docs/releases/v0.2.4-alpha.md), [package/signature guide](docs/INSTALL.md).

## [0.2.1-alpha] - 2026-11-14

### Fixed
- **1,000+ Model Aggregator Catalog Crash Fix (Chat & Settings):** Fixed `IllegalArgumentException: Key "..." was already used` in Compose `LazyColumn` when opening model pickers for OpenAI-compatible aggregator gateways returning >1,000 models or duplicate model IDs (e.g., `aimlapi/dynamic-router`).
- **Category Chip Overflow Protection:** Replaced uncapped eager horizontal rows with virtualized `LazyRow` chips capped at the top 20 model categories by frequency, preventing `Constraints` width overflow on massive catalogs.

### Improved
- **Zero-Lag 4,000+ Model Search & Virtualization:** Added `PreparedModelCatalog` with `O(1)` ID lookups, pre-indexed lowercase search blobs, `LazyColumn` `contentType` reuse, filtered/total model count badges, and capped saved-model chip previews (`24` + expand) in Settings.
- **Large Catalog Network Probe Guard:** Skipped redundant 3x local context-window HTTP fallback probes when `/v1/models` returns more than 250 models.
- **Automated Regression Suite:** Added `LargeModelCatalogTests` verifying duplicate-ID merging, whitespace normalization, category capping, favorite sorting, and `<250ms` search filtering across 3,500–4,000 model catalogs.

## [0.2.0-alpha] - 2026-11-14

### Added
- **Universal GGUF & Local Model Tool-Calling Engine:** Automatic compact core toolset for local/`<=32B` models, parser for 7 inline tool-call syntaxes (`<tool_call>`, native DeepSeek `<｜tool▁calls▁begin｜>`, DSML, `<function=...>`, `<invoke>`, `[TOOL_CALLS]`, Pythonic calls), loose dictionary repair, automatic wire-history downgrade on `HTTP 400/422/500`, and unexecuted shell-block nudging.
- **Live Context Window Auto-Detection & 1-Tap Override:** Automatic loaded KV context probing for LM Studio (`/api/v0/models`), `llama.cpp` (`/props`), Ollama (`/api/show`), and `/v1/models`, plus instant `Auto | 4K | 8K | 16K | 32K | 64K | 128K | 1M` chips in the model switcher.
- **Targeted 1-Second Host Connect + `/24` LAN Scanner:** Direct `IP:port` / Tailscale / hostname probing alongside parallel subnet discovery for Ollama, LM Studio, `llama.cpp`, KoboldCpp, vLLM, Jan, OpenWebUI, and LiteLLM.
- **Live UI Theme Designer & Vertical Browser Tabs:** Per-component color/opacity customization, terminal color palettes, and vertical tab drawer for the 8-window `⚡ Turbo` agent browser.

## [0.1.0-alpha] - 2026-11-13

### Added
- Initial open-source release of **ForgeMind** (`GPL-3.0`): native Kotlin + Jetpack Compose autonomous AI workspace for Android.
- **External Contour:** 13+ cloud providers across 5 native wire protocols, arbitrary custom HTTP gateways (6 auth modes, custom headers, DNS-over-HTTPS), remote SSH/SFTP, Cloudflare Access Zero-Trust WebSocket SSH (`wss://`), and external MCP Client (`Streamable HTTP`, `SSE`, `SSH stdio`).
- **Internal Contour:** 4 file environments (App Sandbox, Phone Storage, Android SAF, SFTP) in a dual-pane manager, Sora code editor with unified diffs and automatic rollback snapshots, persistent `/system/bin/sh`, Termux SSH integration, built-in Android MCP Host (`:8765`), 8-window `⚡ Turbo` agent browser + whole-site Markdown scraper, Accessibility Window-Tag `[#N]` screen navigation, floating overlay chat, and free Microsoft Edge Neural TTS.
