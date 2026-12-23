# What you can do in ForgeMind

[Project](../README.md) · [Русский](FEATURES.ru.md) · [Install](INSTALL.md) · [What's changed](../CHANGELOG.md)

Start with a single chat. Connect a model, attach a document, ask a question and check the sources. Add a voice, terminal, browser or external tools only when you need them. You choose which services receive your requests.

| I want to… | Start here |
| --- | --- |
| Ask a follow-up without losing the original answer | [Chats, messages and context](#chats-messages-and-context) |
| Dictate, listen or talk to a live model | [Voice and Spark](#voice-and-spark) |
| Run a task, review permissions or connect tools | [Agents and connections](#agents-and-connections) |
| Work with files, websites, images or Android windows | [Your workspace](#your-workspace) |
| Keep an eye on usage, back up a project or compare editions | [Settings and continuity](#settings-and-continuity) |

## Chats, messages and context

### 1. Organize and revisit chats

Rename, move and archive conversations in nested folders. Pin a chat in the switcher to keep it there until you remove it. Chats added automatically stay while the model works and for five minutes of inactivity afterward.

Select a passage and branch from it to explore another direction. You can also continue in a new chat, merge branches with their origins, copy the visible conversation or export it as Markdown.

### 2. Read, respond and follow progress

- Attach files or images. A quote goes into your draft for review. Each chat keeps its own draft.
- Send a follow-up for the next step, intervene now, or stop the run. Retry an answer and revisit earlier variants.
- Scroll back during a reply. Use the bottom control to follow it again. Collapse long code and reasoning from within the expanded block. The model must expose reasoning for that section to appear.
- Images in a single answer can share a gallery across tool steps. Open it full screen to swipe. New text continues below attachments. Expand a group of related actions to inspect individual calls.
- Use the magnifier for the active branch or search the chat list across conversations, including archived chats.

[Reading and search controls](chat-content-controls.md) · [Conversation actions](conversation-features.md)

### 3. Choose a model

Add a saved service from a template or configure a compatible endpoint. Options include OpenAI Chat and Responses, Anthropic, Gemini and Ollama. Search a provider's catalog, enter a model ID or remove an outdated favorite. Set defaults for new chats and save generation presets. Compare models, run a group conversation or arrange fallback models. Available tools and input formats vary by model.

### 4. Decide what a model sees

Combine shared instructions with chat-specific instructions and reusable presets. Import instructions from a file. Ask the model to reread the current instructions after an edit.

Tap the context indicator to review usage. Exclude a message or turn from future prompts, restore it later or compact long history. Incremental summaries process the new portion of a conversation. Stored originals remain available. Enable shared folder context only for chats you want to make searchable together.

### 5. Reuse facts and documents

Keep a fact in one chat or review a proposed profile entry for use across chats. Index documents and find relevant passages by text or meaning. Optional local models can rank matches on the device. Check the document and scope behind a match before relying on it.

## Voice and Spark

| Control | What it does |
| --- | --- |
| Microphone | Converts speech into a draft or a message. |
| Read aloud | Speaks a written answer, while it arrives or after completion. |
| Hands-free | Runs a voice conversation inside the current chat. |
| Create Spark | Opens an independent conversation with a realtime model. |

### 6. Dictate a message

In the chat menu choose **Microphone mode**. With **Tap to record**, tap again to finish. With **Hold to speak**, release to finish. Choose automatic sending separately for each mode. Leave it off to review the transcript, or use **Send** while recording to finish and submit it directly.

### 7. Listen to replies

Choose Android speech, Microsoft Edge or a saved speech service. Pick the model first, then a voice. If the service omits its voice list, enter an ID it accepts. Pause, resume or stop playback. Automatic reading follows the active conversation.

A compatible audio stream can start playing before the complete file arrives. ForgeMind batches available text within the provider's limits and buffers incoming audio. Word highlighting depends on usable timing information. For custom services, match the response format, sampling rate and channels to what the server sends.

### 8. Talk hands-free or create a Spark

**Inside an ordinary chat**, standard Hands-free combines recognition, the chat model and speech output. With a realtime connection, the voice model has a private working conversation tied to that chat. It can check the task, queue a clarification or request a stop. The transcript keeps user and model turns distinct.

**In Spark**, select a realtime connection, model and voice. Each Spark has its own name, instructions, history and context. Speak or type to the same live model. Ask it to inspect another chat, create an ordinary text-model task chat or follow the result. Access still depends on permissions. A queued clarification reaches the agent at an available step.

The startup budget limits the history sent at connection time. The context ring tracks usage of the model window. With Gemini Live, a previous count can remain visible until the new connection reports usage.

OpenAI Realtime, Gemini Live, Grok and compatible custom connections have different protocols. A realtime speech recognizer or synthesizer handles only one direction. To have a conversation, choose a model that supports dialogue. [Speech connections and OpenRouter](SPEECH_CONNECTIONS.md)

## Agents and connections

### 9. Plan, approve and stop work

Enable a task plan to track steps and dependencies. Pause or resume it, then expand **Actions** to inspect results. Review a call's arguments before approving or declining. Configure permissions for groups, individual tools and chats. Create and run reusable skills. If an interrupted action has an unknown outcome, check the result before retrying.

### 10. Combine tools in Code Mode

A model can search the current tool catalog, read argument schemas and run several calls in a script. Each call follows the chat's permissions. The trace shows time, call budget and partial results. Approval waits have a separate budget. [Tool discovery and examples](TOOLS.md)

### 11. Connect MCP services

Save servers individually and toggle each one, including custom servers. Supported connections include HTTP, SSE and remote standard input/output through SSH. A cached tool list can remain after disconnection. Check live status before a long task. Inspect or cancel a call by ID when supported by the remote server.

The optional MCP host exposes selected phone tools to authorized clients. Review file and shell access separately before enabling it.

### 12. Schedule a prompt

Choose a target chat, time zone and one-time or daily run. A busy chat can queue the next run. Spark prompts use its live connection. Inspect the run history and disable unwanted schedules. Android power, network and background restrictions can delay a run. Changes requested by an agent need your confirmation.

## Your workspace

### 13. Edit files and preview changes

Work in app storage, shared phone storage, a folder you grant through Android or a remote SFTP workspace. Browse two panes, search file contents, open documents and edit code in tabs. Preview a local project, apply a patch, inspect a pre-edit snapshot or restore it. Pack and extract archives or send a file to chat.

### 14. Open a terminal

Choose the Android shell, a managed Termux session or an SSH profile. Use tabs, arrow keys and Ctrl+C. Run a background command and return to its output later. A script saved in app storage may need transferring to the selected shell's workspace. Confirm the target before using `/term` in chat.

The setup wizard helps connect the optional Termux helper and pair local wireless ADB on Android 11+. The connection panel can reconnect your configured services in sequence. [Termux setup](TERMUX_SETUP.md)

### 15. Research in the browser

Browse your own tabs while the agent opens separate pages. Search loaded tabs together, inspect text, links and tables, capture a viewport or combine actions on independent tabs. Turbo can reduce page loading overhead. Some sites need their blocked resources, so retry in normal mode if content is missing.

### 16. Work with Android apps

With your explicit Android Accessibility permission, supported tools can inspect visible windows, identify elements, enter text, tap or swipe. Review permissions before using them. Protected screens and system consent dialogs can restrict access.

### 17. Generate images and video

Save a media service, discover its supported models and choose generation settings. Attach the result to a chat or open the saved file. A configured endpoint can still be offline. Availability and cancellation depend on the service.

### 18. Run models on the phone

Download a compatible LiteRT-LM model and check memory requirements before loading it. Select a supported CPU or OpenCL backend. Some models can inspect images. Local inference depends on hardware, model format and available memory.

### 19. Keep controls at the edge

Open **Settings → Edge Widgets & Panels** and choose **Quick button**. Look under actions or settings for a window, service switch or shortcut. Try a single MCP server, a saved voice connection or reconnecting the stack.

- Tap a window button again to close its window. Hold a button to edit or remove it.
- A docked button slides along its edge. In the layout editor, drag it to a different edge or leave it free in the middle.
- Resize a panel, adjust transparency or use the scrolling status strip to open the corresponding connection settings. System overlay permission is required for windows above other apps.

## Settings and continuity

### 20. Personalize the interface

Reopen the setup wizard, search settings in English or Russian and expand just the section you need. Choose a light or dark palette, text size, spacing, corner shape and transparency. Some translated interfaces fall back to English for newer labels.

### 21. Back up and restore

Export conversations with attachments and export settings separately. Review the import comparison before applying changes. Imported schedules start disabled. Keep a separate backup before switching app packages. Local and WebDAV backup options are available. Optional history and configuration sync is experimental. Check which items you include and resolve conflicts before continuing.

### 22. Track usage and troubleshoot

Review token counts, response speed and estimated spending by period. Set budget warnings. Use the API journal for requests and the action history for tool calls, approval decisions and waits. Check speech diagnostics for startup and buffering problems. Before reporting an issue, remove credentials and personal content.

### 23. Check capacity

Demo limits concurrent workspaces. You can chat, keep history and export without an app message quota. Model providers can set their own limits.

| Demo resource | Capacity |
| --- | ---: |
| Manual terminal tabs | 1 |
| Tabs in each browser | 2 |
| Open editor files | 2 |
| Enabled MCP connections | 1 |
| Enabled schedules | 1 |
| Images per local analysis call | 1 |
| Edge windows | 1 |

Close a tab or disable a connection to free a slot. Full removes these Demo caps. Device and provider constraints still apply. [Installation and editions](INSTALL.md) · [Permissions and checks](SECURITY_AND_CI.md)
