# Conversation features in 0.2.72-alpha

Spark conversations support realtime voice and typed input with their own provider/model, context settings and saved history. A voice assistant can discover application tools, create an ordinary task chat with a text-model selection, and inspect task status. A queued clarification is delivered on the next available agent step; it is not an immediate interruption. Task cancellation is explicit.

The direct Demo and SF1-unlocked edition share these chat controls; workspace capacity limits still apply.

## Finding the controls

| Feature | Location |
| --- | --- |
| Answer start, follow mode, previous/next message | Reading controls at the lower left of the chat; “Чтение” opens the options |
| Copy conversation | Chat overflow → “Копировать весь чат”; copies the active visible user/assistant branch |
| Copy reasoning | Reasoning action beside an assistant message |
| Edit assistant answer | Edit action on a completed final answer without tool calls; creates an alternate answer |
| Regenerate | Retry action; confirmation first, then an option to return to the old branch |
| Branch from a fragment | Select message text → “Ветка”; a separate numbered chat starts from that excerpt |
| Model capabilities | Model selector rows; metadata supplied by the provider, with “?” for unknown support |
| Context warning and compaction log | Context indicator and chat overflow → “История сжатия” |
| Stream speech | Chat overflow → “Потоковая озвучка”; emits completed phrases, skips code/tool markup |
| Scheduled prompts | Chat overflow → “Расписания”; once or daily, with an explicit time zone |
| Generation preset | Chat overflow → assistant profiles → create/edit; blank parameter fields inherit provider values |
| Tool grants | Approval card → allow for this chat; chat overflow → “Разрешения инструментов” revokes grants |
| Compare archive before import | ZIP import opens a comparison dialog; applying it produces a report |

## Approval visibility

`agent_workspace_status(sections=["approvals"])` shows only pending approvals in the calling chat, with redacted arguments and elapsed/remaining wait. `session_audit_log(category="approval")` records the decision lifecycle separately from execution results. Normal waits expire after five minutes; Code Mode keeps its existing separate budget. Scheduled-record mutations require the revision returned by `schedule_manage(action="list")` and recheck it after owner approval.

## Behavior

- Reading upward disables following; the bottom button resumes it. Pinning a new answer and following at the bottom are separate options.
- Editing an answer and regenerating preserve previous variants. A fragment branch contains the selected excerpt and its origin; it does not copy unrelated history.
- Sending “Сейчас” while a tool approval is waiting declines that pending call and delivers the new user input. It never approves the call on the user's behalf.
- Voice input from the floating ticker is sent immediately, independently of the normal voice auto-send preference. A running generation is cancelled and its partial history saved before the voice turn starts. Delayed inputs remain queued after that turn. A newer explicit Stop takes precedence; a failed send preserves the recognised text in the input field.
- Profile temperature, output token cap, and reasoning mode apply to model requests, including fallback requests. An explicit output cap also bounds the thinking budget. Provider APIs may support only some parameters.
- Edited approval arguments are validated and frozen when accepted. The reviewed arguments are used in execution and in the saved call record. Destructive operations have a cancellable three-second grace period.
- Remembered grants are scoped to a chat, workspace and tool identity/schema/app version. A grant cannot bypass Termux deletion or schedule confirmation, or the dangerous-command check. Existing explicit full-autopilot settings keep their own policy. Revocation applies to future calls.
- `schedule_manage` exposes the same task registry to the agent. Mutations require owner approval. Tasks use their chat's model and instructions. An interrupted task with an unknown outcome is paused instead of replayed. `run_now` preserves the original task and creates a separate once task.
- Scheduling uses WorkManager. Network availability, Android battery restrictions, foreground-service limits and user force-stop can delay or prevent a run. It is not an exact alarm service. Pending approvals still require the owner to return to the chat.
- Archive format 4 includes generation presets and schedules; older formats remain readable. Existing profiles and memory notes win on ID collisions. Imported schedules are disabled. Existing attachment files are preserved; restored files use an isolated import directory.
- Archive preview binds to the staged bytes and current database state. A changed archive or changed data requires a fresh preview. Chat data is transactional; schedule import failures are included in the result as warnings.

## Compatibility

Room schema 9 adds `assistant_profiles.generationConfigJson`, default `{}`; existing profiles inherit provider settings. A source-code rollback does not downgrade an already migrated database. Export data before installing an older application version.

See the [feature guide](FEATURES.md) for navigation and [localization notes](SECURITY_AND_CI.md) for remaining translation work.

## Edge quick buttons

Use Settings → Edge workspace → Add quick button to select a supported action or setting. The picker separates Buttons / Settings, supports groups and search, and lists saved MCP connections by name. Long-press supported chat action tiles to pin them. Chat actions use the active chat unless a fixed chat is explicitly selected; this does not create per-chat MCP settings. MCP switches remain global. Internal API keys and transport parameters are configured on their normal settings pages.

Reconnect stack uses the existing connection runner. In normal mode, attached buttons move along their chosen edge. In the full layout editor, dragging can select another edge or leave a button free in the middle.

## Hands-free and realtime voice

In a regular chat, choose standard speech or a Live connection. Spark always uses Live. A Spark text turn can open a connection with the microphone off. Retries and scheduled requests use the same chat’s Live profile. Voice models can read permitted history and use the app tool catalog directly. Delegated work keeps the target chat’s permissions. A new work chat uses the selected text model or its configured default.

Open the context ring to inspect the last Live request. The startup budget controls how much history is sent at connection time. During a conversation, the model can process further audio, messages and tool results. [Gemini Live metadata](https://ai.google.dev/api/live#LiveUsageMetadata) describes request usage. For Gemini, the ring waits for a second similar in-range reading when usage rises by more than one eighth of the nominal window. Out-of-range samples remain visible in the details. A decrease takes effect immediately. The ring never triggers compression. The separate [sliding window setting](https://ai.google.dev/gemini-api/docs/live-session#context-window-compression) delegates that to the provider. Saved originals remain available.

Human audio transcription is USER content. Voice output and task handoffs are ASSISTANT content attributed to the voice model. Final transcripts are imported after the provider ends the turn and queued audio drains; incomplete text is retained on interruption/disconnection. When the primary chat is busy, an atomic local journal retains transcripts until it can import them without changing the running task's branch. A voice transcript is kept separate from the primary assistant's response bubble. Audio packet timing is provider-dependent; interrupted transcripts can contain generated text that was not heard in full.

OpenAI/Gemini/Grok and compatible custom protocol adapters are available, not a universal adapter for every vendor. Model lists come from the configured endpoint. Voice lists use provider discovery where available or documented built-ins otherwise, with manual IDs always available. No paid API access is bundled.

## Chat switcher and MCP work

The chat switcher is always available. Manually pinned chats persist; automatically added chats expire after five inactive minutes once generation stops. MCP enabled-state switches only change enabled state. Protected-header errors never silently turn into a legacy credential write. Explicit no-auth settings remain distinct from missing credentials.

MCP transport has no fixed 60-second HTTP read cutoff. Existing command controls accept `call_id` for state/wait/cancel. Background MCP work must be explicitly requested and is not automatically replayed after an uncertain process restart. These controls cannot guarantee cancellation on a remote server that does not support it.
