"""Rebuild source inventories from an actual Graphify graph and runtime tool catalogue.

python docs/rebuild_catalogs.py --graph <graphify-out/graph.json>
Tool schemas are exported by DocumentationCatalogContractTest in the development tree.
AST references and UI call sites are evidence of source structure, not runtime UI tests.
"""
import argparse
import collections
import hashlib
import json
import pathlib
import re
import shutil
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
DOCS = ROOT / 'docs'
parser = argparse.ArgumentParser()
parser.add_argument('--graph', type=pathlib.Path, required=True)
args = parser.parse_args()
graph = json.loads(args.graph.read_text(encoding='utf-8'))
nodes = graph['nodes']
edges = graph.get('links', graph.get('edges', []))
files = sorted({n['source_file'].replace('\\', '/') for n in nodes if n.get('source_file')})
assert not any(f.startswith('docs/') or '/build/' in f for f in files)
tools = json.loads((DOCS / 'data/tools.json').read_text(encoding='utf-8'))
assert len(tools) == 76 and len({t['name'] for t in tools}) == 76
tests = collections.Counter()
suites = list((ROOT / 'app/build/test-results/testDebugUnitTest').glob('TEST-*.xml'))
for p in suites:
    x = ET.parse(p).getroot()
    for k in ['tests', 'failures', 'errors', 'skipped']:
        tests[k] += int(x.get(k, 0))

rows = [
 ('Chat', 'Streaming, reasoning, attachments, branches, search and folders; send follow-ups, intervene or Stop.', ['ChatScreen.kt','ChatComponents.kt','AgentEngine.kt']),
 ('Context', 'History limits, manual/automatic compaction, checkpoints, fallback models and context budget overrides.', ['ContextControlsDialog.kt','ChatCompactor.kt','ModelFallbackSequence.kt']),
 ('Instructions', 'Base, global, chat and assistant instructions are composed at the system level; actual adherence depends on the model.', ['AgentEngine.kt','AssistantProfilesDialog.kt']),
 ('Assistants', 'Create, edit, categorize and apply profiles with instructions and optional provider/model.', ['AssistantProfilesDialog.kt','AssistantProfileManager.kt']),
 ('Memory', 'Scoped notes and explicit approval of proposals; revision checks and bounded prompt inclusion.', ['MemoryManager.kt','MemoryManagerDialog.kt']),
 ('Semantic search', 'Optional multilingual ONNX embeddings, vector cache, text/semantic modes and visible fallback.', ['LocalSemanticSearch.kt','SemanticModelDialog.kt']),
 ('Providers', 'OpenAI Chat/Responses, Anthropic, Gemini, Ollama; custom gateways, headers, keys and discovery.', ['ModelGateway.kt','ModelDiscovery.kt','ModelSelectorButton.kt']),
 ('Agent tools', '76 runtime-registered built-ins in 12 areas, with per-tool permissions and approval policies.', ['AgentTools.kt','AppLeverTools.kt','ToolCatalog.kt']),
 ('Code Mode (development)', 'codemode_search discovers schemas; codemode_execute executes a JavaScript plan over tools. Default model surface uses these two meta-tools.', ['CodeModeEngine.kt','CodeModeCatalog.kt','AgentEngine.kt']),
 ('Text tool calling', 'Explicit XML/JSON envelopes for models without native calls. Inline or fenced examples remain ordinary chat text.', ['TextToolCallParser.kt','AgentEngine.kt']),
 ('Terminal', 'Local Android shell, SSH and Termux PTY tabs, resize, Ctrl+C and four arrow keys; explicit /term command confirmation.', ['TerminalScreen.kt','TerminalSessionManager.kt','ChatCommandParser.kt']),
 ('Termux helper', 'Own app UID and signing, RUN_COMMAND bootstrap, token-authenticated loopback and separate tmux server. Native user sessions and servers are outside its session lifecycle.', ['RemoteTermuxClient.kt','TermuxBridge.kt','forgemind_helper.py']),
 ('Tasks', 'Durable command IDs, status, output and cancellation; unknown outcomes are not automatically replayed.', ['CommandTaskManager.kt','AgentTools.kt']),
 ('SSH/SFTP', 'Password/key connections, remote files and Cloudflare Access WebSocket transport.', ['SshManager.kt','WorkspaceManager.kt']),
 ('Files', 'App/shared/SAF/SFTP environments, dual panes, search, archive transfer and sending files to chat.', ['FilesScreen.kt','WorkspaceManager.kt','AppLeverTools.kt']),
 ('Editor and rollback', 'Sora/TextMate editing, patches and pre-edit snapshots; snapshot listing and restore.', ['FileBrowserControls.kt','SnapshotManager.kt','AppLeverTools.kt']),
 ('User browser', 'A separate browser surface for the user; navigation should not own the running agent lifecycle.', ['PreviewScreen.kt','MainViewModel.kt']),
 ('Agent browser', 'Tabs, DOM inspection, navigation, actions, batches, JavaScript, screenshots and resource filtering.', ['AgentBrowserController.kt','AppLeverTools.kt']),
 ('Network diagnostics (development)', 'Agent browser request logs and workspace status connect browser state to the agent tools.', ['AgentBrowserController.kt','AppLeverTools.kt']),
 ('Preview', 'Loopback preview server and reverse-proxy routes for local workspaces.', ['LocalPreviewServer.kt']),
 ('Web search', 'Search backends, downloads and single-page/site extraction.', ['AgentTools.kt','WebSearchClient.kt']),
 ('Screen control', 'Optional Accessibility window trees, tagged controls, actions and batches; screenshots on supported Android versions.', ['ForgeAccessibilityService.kt','ForgeOverlayShield.kt']),
 ('MCP client', 'Streamable HTTP, SSE and SSH stdio connections, resource reads and image forwarding.', ['McpClient.kt','AgentTools.kt']),
 ('MCP host', 'Optional authenticated phone-side host; tool selection plus shell/write controls. Code Mode and direct tool views share the underlying registry.', ['ForgeMcpHostServer.kt']),
 ('Speech input', 'Android/Groq/OpenAI/custom Whisper input and barge-in; row-mode voice can send straight to the model.', ['SpeechInputManager.kt','FloatingChatService.kt','EdgeWorkspaceService.kt']),
 ('Speech output', 'Android/Edge/OpenAI/XTTS output, pause/resume and prefetched chunks; availability depends on engine configuration.', ['TtsManager.kt','MicrosoftEdgeTtsClient.kt']),
 ('Classic interface', 'Chat, files, terminal, browser and settings with shared app state.', ['MainActivity.kt','SettingsScreen.kt']),
 ('Edge interface', 'Floating workspace windows, edge controls, designer and voice ticker; main agent state is shared.', ['EdgeWorkspaceActivity.kt','EdgeWorkspaceScreen.kt','EdgeWorkspaceService.kt']),
 ('Floating chat', 'Bubble, card and ticker modes, editable input and direct voice dispatch.', ['FloatingChatService.kt']),
 ('Schedules', 'One-time/daily prompts, network constraints and pause on uncertain interrupted outcomes.', ['ScheduledPromptWorker.kt','SchedulesDialog.kt']),
 ('Setup and permissions', 'Resumable first-run/reopenable guide; manual/automatic Termux setup and optional embedded wireless ADB pairing.', ['SetupWizardScreen.kt','LocalAdbSetupCard.kt','AdbPairingService.kt']),
 ('Local generation (development)', 'LiteRT-LM model catalogue/download/runtime integration, CPU/OpenCL fallback, memory guard, sessions and comparison diagnostics. Device/model compatibility remains hardware-specific.', ['LocalAiModelManager.kt','LocalAiCatalog.kt','LocalAiSettingsPane.kt']),
 ('Temporary storage (development)', 'Temporary-path visibility, storage controls and Termux package inventory.', ['TempStorageManager.kt','TempStorageSettingsPane.kt','TermuxPackageInventoryManager.kt']),
 ('Backup and settings', 'Full/selected-chat archives, settings import confirmation and encrypted settings backups; migration-aware restore.', ['ArchiveManager.kt','SettingsTransferControls.kt']),
 ('Localization', '13 resource-language sets; technical tool output and diagnostics can remain English.', ['SettingsRepository.kt']),
 ('Licensing', 'Ed25519 SF1 verification, optional online verification, expiry and persisted activation. Play and direct licenses are separate; feature gates are not wired yet.', ['LicenseVerifier.kt','LicenseManager.kt','LicenseSettingsPane.kt']),
]
inventory = []
for title, description, wanted in rows:
    matches = [f for f in files if pathlib.PurePosixPath(f).name in wanted]
    inventory.append({'area':title,'description':description,'source_files':matches,
                      'evidence':'source inspection + Graphify AST; not a device test'})

# An explicitly approximate source call-site list, not a claim of clickable UI coverage.
widget = re.compile(r'\b(Button|OutlinedButton|TextButton|IconButton|FloatingActionButton|Switch|Checkbox|RadioButton|Slider|RangeSlider|DropdownMenuItem|FilterChip|InputChip|AssistChip|NavigationBarItem|NavigationRailItem|SegmentedButton|OutlinedTextField|TextField|ForgeBottomNav|clickable|combinedClickable)\s*\(')
controls = []
for p in sorted((ROOT/'app/src/main/java/com/forgemind/app').rglob('*.kt')):
    text = p.read_text(encoding='utf-8')
    for m in widget.finditer(text):
        controls.append({'file':p.relative_to(ROOT).as_posix(),'line':text.count('\n',0,m.start())+1,'widget':m[1]})
ui_files = len({c['file'] for c in controls})

def dump(name, value):
    p=DOCS/name;p.parent.mkdir(parents=True,exist_ok=True)
    p.write_text(json.dumps(value,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')

facts = {'snapshot_date':'2026-11-28','published_play':{'versionName':'0.2.14-alpha','versionCode':16},
         'source_baseline':'90fd088','scope':'local development working tree; later changes not yet a Play release',
         'tools':len(tools),'tool_areas':len({t['area'] for t in tools}),
         'code_mode_entry_points':['codemode_search','codemode_execute'],
         'graph':{'nodes':len(nodes),'links':len(edges),'source_files':len(files),
                  'production_files':sum('/src/main/' in f for f in files),
                  'test_files':sum('/src/test/' in f or '/src/androidTest/' in f for f in files),
                  'communities':len({n.get('community') for n in nodes}),
                  'sha256':hashlib.sha256(args.graph.read_bytes()).hexdigest(),
                  'method':'Graphify AST only; docs, schemas and build outputs excluded; clustered links collapse same-endpoint relations'},
         'ui':{'source_call_sites':len(controls),'files':ui_files,'method':'regex call-site candidates, not runtime clickable-element coverage'},
         'jvm_tests':dict(tests),'jvm_suites':len(suites)}
dump('data/current-facts.json',facts)
dump('data/features.json',inventory)
dump('data/ui_controls.json',{'method':facts['ui']['method'],'total_controls':len(controls),'files_scanned':ui_files,'controls':controls})

dest=DOCS/'graphify';dest.mkdir(exist_ok=True)
for name in ['graph.json','GRAPH_REPORT.md','graph.html','manifest.json']:
    src=args.graph.parent/name
    if src.exists():shutil.copy2(src,dest/name)

head = '''# Current ForgeMind functionality / Актуальная карта функций

Snapshot: **2026-11-28**. **Play Closed Alpha: 0.2.14-alpha (16)**. The public source baseline is `90fd088`; this dated inventory also covers later local development. It does not claim that later Code Mode/local-generation changes have shipped in Play. No new app binary is published with this documentation update.

Снимок охватывает релизную основу и текущую разработку. Статический граф подтверждает структуру исходников, а не испытание каждой функции на телефоне. 76 — количество инструментов, не всех возможностей приложения.

'''
metrics = f"**Runtime catalogue:** {len(tools)} tools / {facts['tool_areas']} areas; default Code Mode surface: `codemode_search`, `codemode_execute`. **Graphify:** {len(nodes)} nodes / {len(edges)} clustered links / {len(files)} source files / {facts['graph']['communities']} communities. **JVM:** {tests['tests']} tests, {tests['failures']} failures, {tests['errors']} errors, {tests['skipped']} skipped.\n\n"
table='| Area / область | Capability and boundaries | Source files in the development snapshot |\n| --- | --- | --- |\n'
for x in inventory:
    table+='| '+x['area']+' | '+x['description']+' | '+', '.join('`'+pathlib.PurePosixPath(f).name+'`' for f in x['source_files'])+' |\n'
tail='''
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
'''
(DOCS/'CURRENT_FUNCTIONALITY.md').write_text(head+metrics+table+tail,encoding='utf-8')
(DOCS/'FORGEMIND_MASTER_MAP.md').write_text('''# ForgeMind — единая карта

Актуальная карта функций, релизных границ и проверок: [CURRENT_FUNCTIONALITY.md](CURRENT_FUNCTIONALITY.md). Дата: **28.11.2026**. Номер 0.2.15 ранее был указан ошибочно: `build.gradle.kts` по-прежнему задаёт **0.2.14-alpha / 16**. Изменение описаний не создаёт новый релиз.

```mermaid
flowchart TB
  UI[Classic / Edge / Floating chat] --> VM[Shared MainViewModel]
  VM --> Agent[AgentEngine + instructions + context]
  Agent --> Models[Cloud / self-hosted / local development runtime]
  Agent --> Tools[AgentToolRegistry: 76 tools]
  Code[Code Mode: search / execute] --> Tools
  MCP[MCP host and remote clients] --> Tools
  Tools --> Work[Files / editor / browser / screen / schedules]
  Tools --> Shell[App UID shell / SSH]
  Tools --> Helper[Termux helper: separate UID and tmux server]
  VM --> Store[Room v10 / settings / scoped memory / archives]
  Setup[Setup guide / optional wireless ADB UID 2000] --> UI
```

ForgeMind и Termux сохраняют разные UID и подписи. Основное подключение — RUN_COMMAND для установки помощника и loopback-протокол с токеном; общий sharedUserId не требуется. Модуль старого APK-моста остаётся в дереве для совместимости, это не рекомендуемый путь настройки. Родные серверные сессии Termux не принадлежат жизненному циклу вкладок ForgeMind.

Шесть стандартных Gradle-модулей: `app`, `termux-bridge-api`, `termux-bridge`, `terminal-emulator-remote`, `spake2-android`, `local-ai-bridge`; `termux-bridge-test-client` подключается отдельно через `-PbridgeTests=true`. Android 10+, compile/target SDK 36; Room schema 10. Наличие модуля не означает обязательную установку отдельного APK.

Голос, фоновые службы, Accessibility, локальные модели и сетевые провайдеры имеют внешние ограничения. Карта и тесты описывают проверенную область, а не гарантируют работу любого устройства.

'''+metrics+table+tail,encoding='utf-8')
(DOCS/'GRAPHIFY_ARCHITECTURE.md').write_text('''# Graphify — current source graph

Date: 2026-11-28. Deterministic AST extraction only; no LLM labeling, no model inference. The graph covers the local development tree, including unit/instrumentation test sources; it is not a graph of the Play APK alone.

'''+metrics+f"Production source files represented: {facts['graph']['production_files']}; JVM/instrumentation test files: {facts['graph']['test_files']}. Files with no extracted nodes and unsupported formats (including Android XML and AIDL) are not inferred as covered. External-name stub nodes can have an empty source path.\n\n"+'''## Rebuild

```sh
graphify extract . --code-only --max-workers 2 --no-cluster --exclude 'docs/**' --exclude '**/schemas/**' --out <output>
graphify cluster-only <output> --no-label
graphify tree --graph <output>/graphify-out/graph.json --output docs/GRAPHIFY_TREE.html --root . --label ForgeMind
python docs/rebuild_catalogs.py --graph <output>/graphify-out/graph.json
```

Keep raw extraction separately when comparing edge totals. Graphify clustering converts structural edges into its graph representation and can collapse multiple same-endpoint relations; do not compare raw and clustered link counts as if they were the same metric. The old graph counted 3,466 nodes from a narrower scope; growth is not a feature-completion percentage.

[Interactive tree](GRAPHIFY_TREE.html) · [Interactive graph](graphify/graph.html) · [Graph report](graphify/GRAPH_REPORT.md) · [JSON](graphify/graph.json) · [Feature inventory](CURRENT_FUNCTIONALITY.md).

The graph establishes source relationships, not end-to-end behavior. `graph_coverage.py` only checks identifier mentions in documentation; passing it is not a functional completeness test.
''',encoding='utf-8')
ui='# UI source call-site inventory\n\n'+f'Date: 2026-11-28. **{len(controls)} candidate call sites in {ui_files} files**, extracted with an explicit widget-name regex. This is not a count of runtime-visible buttons; reusable widgets, comments, alternate UI modes and conditional code can affect it. Android resources, gestures and custom View listeners are not comprehensively parsed.\n\n[JSON](data/ui_controls.json) · [Functional map](CURRENT_FUNCTIONALITY.md).\n\n| Source | Line | Candidate widget |\n| --- | --- | --- |\n'
for c in controls:
    ui+=f"| [{c['file']}]({('../'+c['file'])}) | {c['line']} | `{c['widget']}` |\n"
(DOCS/'UI_BUTTONS_AND_SCREENS_MAP.md').write_text(ui,encoding='utf-8')
print(json.dumps(facts,ensure_ascii=False,indent=2))
