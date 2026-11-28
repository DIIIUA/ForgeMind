# Current ForgeMind functionality / Актуальная карта функций

Snapshot: **2026-11-28**. **Play Closed Alpha: 0.2.14-alpha (16)**. The public source baseline is `90fd088`; this dated inventory also covers later local development. It does not claim that later Code Mode/local-generation changes have shipped in Play. No new app binary is published with this documentation update.

Снимок охватывает релизную основу и текущую разработку. Статический граф подтверждает структуру исходников, а не испытание каждой функции на телефоне. 76 — количество инструментов, не всех возможностей приложения.

**Runtime catalogue:** 76 tools / 12 areas; default Code Mode surface: `codemode_search`, `codemode_execute`. **Graphify:** 4610 nodes / 9942 clustered links / 315 source files / 266 communities. **JVM:** 425 tests, 0 failures, 0 errors, 0 skipped.

| Area / область | Capability and boundaries | Source files in the development snapshot |
| --- | --- | --- |
| Chat | Streaming, reasoning, attachments, branches, search and folders; send follow-ups, intervene or Stop. | `AgentEngine.kt`, `ChatComponents.kt`, `ChatScreen.kt` |
| Context | History limits, manual/automatic compaction, checkpoints, fallback models and context budget overrides. | `ModelFallbackSequence.kt`, `ContextControlsDialog.kt` |
| Instructions | Base, global, chat and assistant instructions are composed at the system level; actual adherence depends on the model. | `AgentEngine.kt`, `AssistantProfilesDialog.kt` |
| Assistants | Create, edit, categorize and apply profiles with instructions and optional provider/model. | `AssistantProfilesDialog.kt` |
| Memory | Scoped notes and explicit approval of proposals; revision checks and bounded prompt inclusion. | `MemoryManagerDialog.kt` |
| Semantic search | Optional multilingual ONNX embeddings, vector cache, text/semantic modes and visible fallback. | `LocalSemanticSearch.kt`, `SemanticModelDialog.kt` |
| Providers | OpenAI Chat/Responses, Anthropic, Gemini, Ollama; custom gateways, headers, keys and discovery. | `ModelSelectorButton.kt` |
| Agent tools | 76 runtime-registered built-ins in 12 areas, with per-tool permissions and approval policies. | `AgentTools.kt`, `AppLeverTools.kt`, `ToolCatalog.kt` |
| Code Mode (development) | codemode_search discovers schemas; codemode_execute executes a JavaScript plan over tools. Default model surface uses these two meta-tools. | `AgentEngine.kt`, `CodeModeEngine.kt` |
| Text tool calling | Explicit XML/JSON envelopes for models without native calls. Inline or fenced examples remain ordinary chat text. | `AgentEngine.kt` |
| Terminal | Local Android shell, SSH and Termux PTY tabs, resize, Ctrl+C and four arrow keys; explicit /term command confirmation. | `TerminalSessionManager.kt`, `TerminalScreen.kt` |
| Termux helper | Own app UID and signing, RUN_COMMAND bootstrap, token-authenticated loopback and separate tmux server. Native user sessions and servers are outside its session lifecycle. | `forgemind_helper.py`, `RemoteTermuxClient.kt`, `TermuxBridge.kt` |
| Tasks | Durable command IDs, status, output and cancellation; unknown outcomes are not automatically replayed. | `AgentTools.kt` |
| SSH/SFTP | Password/key connections, remote files and Cloudflare Access WebSocket transport. | `WorkspaceManager.kt` |
| Files | App/shared/SAF/SFTP environments, dual panes, search, archive transfer and sending files to chat. | `AppLeverTools.kt`, `WorkspaceManager.kt`, `FilesScreen.kt` |
| Editor and rollback | Sora/TextMate editing, patches and pre-edit snapshots; snapshot listing and restore. | `AppLeverTools.kt`, `FileBrowserControls.kt` |
| User browser | A separate browser surface for the user; navigation should not own the running agent lifecycle. | `MainViewModel.kt`, `PreviewScreen.kt` |
| Agent browser | Tabs, DOM inspection, navigation, actions, batches, JavaScript, screenshots and resource filtering. | `AppLeverTools.kt`, `AgentBrowserController.kt` |
| Network diagnostics (development) | Agent browser request logs and workspace status connect browser state to the agent tools. | `AppLeverTools.kt`, `AgentBrowserController.kt` |
| Preview | Loopback preview server and reverse-proxy routes for local workspaces. | `LocalPreviewServer.kt` |
| Web search | Search backends, downloads and single-page/site extraction. | `AgentTools.kt` |
| Screen control | Optional Accessibility window trees, tagged controls, actions and batches; screenshots on supported Android versions. | `ForgeAccessibilityService.kt`, `ForgeOverlayShield.kt` |
| MCP client | Streamable HTTP, SSE and SSH stdio connections, resource reads and image forwarding. | `AgentTools.kt` |
| MCP host | Optional authenticated phone-side host; tool selection plus shell/write controls. Code Mode and direct tool views share the underlying registry. | `ForgeMcpHostServer.kt` |
| Speech input | Android/Groq/OpenAI/custom Whisper input and barge-in; row-mode voice can send straight to the model. | `EdgeWorkspaceService.kt`, `FloatingChatService.kt` |
| Speech output | Android/Edge/OpenAI/XTTS output, pause/resume and prefetched chunks; availability depends on engine configuration. | `MicrosoftEdgeTtsClient.kt`, `TtsManager.kt` |
| Classic interface | Chat, files, terminal, browser and settings with shared app state. | `MainActivity.kt`, `SettingsScreen.kt` |
| Edge interface | Floating workspace windows, edge controls, designer and voice ticker; main agent state is shared. | `EdgeWorkspaceActivity.kt`, `EdgeWorkspaceService.kt`, `EdgeWorkspaceScreen.kt` |
| Floating chat | Bubble, card and ticker modes, editable input and direct voice dispatch. | `FloatingChatService.kt` |
| Schedules | One-time/daily prompts, network constraints and pause on uncertain interrupted outcomes. | `ScheduledPromptWorker.kt`, `SchedulesDialog.kt` |
| Setup and permissions | Resumable first-run/reopenable guide; manual/automatic Termux setup and optional embedded wireless ADB pairing. | `AdbPairingService.kt`, `LocalAdbSetupCard.kt`, `SetupWizardScreen.kt` |
| Local generation (development) | LiteRT-LM model catalogue/download/runtime integration, CPU/OpenCL fallback, memory guard, sessions and comparison diagnostics. Device/model compatibility remains hardware-specific. | `LocalAiCatalog.kt`, `LocalAiModelManager.kt`, `LocalAiSettingsPane.kt` |
| Temporary storage (development) | Temporary-path visibility, storage controls and Termux package inventory. | `TempStorageManager.kt`, `TermuxPackageInventoryManager.kt`, `TempStorageSettingsPane.kt` |
| Backup and settings | Full/selected-chat archives, settings import confirmation and encrypted settings backups; migration-aware restore. | `SettingsTransferControls.kt` |
| Localization | 13 resource-language sets; technical tool output and diagnostics can remain English. | `SettingsRepository.kt` |
| Licensing | Ed25519 SF1 verification, optional online verification, expiry and persisted activation. Play and direct licenses are separate; feature gates are not wired yet. | `LicenseManager.kt`, `LicenseVerifier.kt`, `LicenseSettingsPane.kt` |

## What is not established

- JVM tests and AST extraction do not prove every device, model, server or Android background lifecycle works.
- Model RAM guards are protective checks, not a promise that an oversized model runs on every phone.
- Database row bounding currently trims oversized message/thinking/JSON fields and can discard oversized snapshots. Do not describe all compaction/storage paths as lossless.
- SF1 signature validation exists, but `hasLicenseFeature` has no production consumers yet. Three seats are license metadata, not enforced device registration. A demo needs one shared entitlement policy for UI, tools, Code Mode and MCP.
- Play builds hide direct-license settings. SF1 keys and Play redeem codes are not interchangeable. The main public install route is the Play closed test; compatible direct-build distribution needs to be settled before promising direct activation to every visitor.
- A real PayPal charge and resulting activation on a phone have not been performed in this audit.

## Navigation and reproducibility

[Master map](FORGEMIND_MASTER_MAP.md) · [Graphify](GRAPHIFY_ARCHITECTURE.md) · [Interactive tree](GRAPHIFY_TREE.html) · [Tool protocol](TOOLS.md) · [Runtime schemas](data/tools.json) · [UI source candidates](UI_BUTTONS_AND_SCREENS_MAP.md) · [Install/backup](INSTALL.md) · [Termux](TERMUX_SETUP.md) · [Demo proposal](DEMO_PROPOSAL.md).

Machine-readable facts: [current-facts.json](data/current-facts.json); thematic inventory: [features.json](data/features.json).
