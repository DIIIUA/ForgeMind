# ForgeMind build timeline

[Feature guide](FEATURES.md) · [Руководство на русском](FEATURES.ru.md) · [Changelog](../CHANGELOG.md) · [GitHub Releases](https://github.com/DIIIUA/ForgeMind/releases)

Use this timeline to find when a behavior changed. A build number can identify an intermediate Android build, a diagnostic package or a public demo. Only entries with an APK on the [releases page](https://github.com/DIIIUA/ForgeMind/releases) are downloadable there. A GitHub milestone says nothing about availability in Google Play.

## Speech and Spark

The 0.2.72 release notes collect the work after [0.2.60](https://github.com/DIIIUA/ForgeMind/releases/tag/v0.2.60-alpha-demo). The intervening Full builds below were developed and checked separately. Their numbers help identify an older installation.

| Version | What changed |
| --- | --- |
| 0.2.72 | Local ADB pairing, Termux session handling, translations and the feature guide. See the [release summary](../CHANGELOG.md). |
| 0.2.71 | On Gemini Live reconnect, the indicator retains the previous count until a provider measurement arrives. Opening it shows whether the reading is previous, pending or current. A real decrease from the model remains visible. |
| 0.2.70 | The context indicator follows the active Live connection. Startup history has a separate budget. Speech errors distinguish HTTP 402 and 429. Inworld checks for a selected voice before connecting. |
| 0.2.69 | Editing or retrying a Spark reply reuses Live and preserves response variants. Voice, typed input and retries coordinate connection changes within each chat. |
| 0.2.68 | Dictation and older send paths use the Spark controller. Leaving a chat cancels its automatic read-aloud. Reading a completed tool result acknowledges that job and suppresses a duplicate notice. |
| 0.2.67 | Sending while a conversation loads waits for its stored chat type. A new draft survives chat changes. Live connection diagnostics use bounded status information. |
| 0.2.66 | Spark can inspect the app tool index and request schedule changes with approval. Scheduled prompts use Live and can start without microphone access. Voice input checks for echoes of audio being played. |
| 0.2.65 | OpenRouter synthesis gained Inworld streaming TTS, model-specific voice metadata, a manual voice ID field and handling for raw PCM, encoded audio and supported JSON responses. |
| 0.2.64 | Hands-free uses the active Spark connection. Tap again to stop. Conversational model discovery distinguishes voice agents from transcription and synthesis services. |
| 0.2.63 | A compact pinned row lets readers collapse long code or reasoning at any scroll position. Added Inworld streaming transcription, speech response validation and redirect checks. |
| 0.2.62 | New text follows attachments. Added speech catalogue handling, Live usage display, read-only access to chat attachments and Code Mode naming hints. |
| 0.2.61 | A finished reply uses the largest supported text batch. During generation, available text can be grouped before sending. Compatible HTTP and WebSocket connections play audio as it arrives. Word highlighting uses checked timing data. |

For a setup checklist, see [Speech connections](SPEECH_CONNECTIONS.md). Voice availability, speaker lists, quotas and real-world audio quality depend on the device and provider.

## From voice controls to Spark

[0.2.37](https://github.com/DIIIUA/ForgeMind/releases/tag/v0.2.37-alpha-demo) was followed on GitHub by [0.2.59](https://github.com/DIIIUA/ForgeMind/releases/tag/v0.2.59-alpha-demo). The entries below trace development between those releases. Many features changed over several builds.

| Version | What changed |
| --- | --- |
| 0.2.60 | Browser captures use the current viewport. Approval requests show pending status and audit outcomes. Scheduled updates check the current revision. |
| 0.2.59 | File deletion gained a preview. Tool discovery respects pagination and reports partial media availability. Several earlier voice and chat changes reached the public demo together. |
| 0.2.58 | Prepared for release and superseded by 0.2.59 before publication. The available records group the tool and voice changes with 0.2.59. |
| 0.2.57 | Spark creates regular task chats with a selected text provider and model. Code Mode and Spark share command spelling and argument adapters. |
| 0.2.56 | Voice clarifications are routed separately from the user’s queued messages, including during recovery. |
| 0.2.55 | Typed Spark messages use the same Live model. Added controls for conversation context and distinct Spark styling. |
| 0.2.54 | The Spark mode label and chat title are kept separate from the voice model’s identity. |
| 0.2.53 | Introduced separate Spark conversations with their own histories and voice settings. Hands-free inside an existing task chat keeps its private voice conversation bound to that chat. |
| 0.2.52 | Catalogue filtering follows the selected format and respects custom paths. |
| 0.2.51 | A diagnostic build added information about voice and model catalogue loading. |
| 0.2.50 | Added reusable HTTP and configurable WebSocket synthesis connections, with separate fields for bearer, custom-header and Cloudflare Access authentication. |
| 0.2.49 | Edge shortcuts can toggle their windows. The shortcut editor supports removal and the catalogue provides an explicit way to create buttons. |
| 0.2.48 | Speech connections can be named, edited and saved. Legacy profiles, including local providers, can be carried forward. |
| 0.2.47 | New installations use provider templates. A realtime connection can use its own credentials or a linked AI provider. |
| 0.2.46 | The standalone edge microphone has its own interruption rule. Windowed service recovery was revised. |
| 0.2.45 | The Actions panel groups consecutive operations on one target. Different operations and targets retain their chronological order. |
| 0.2.44 | Added continuous dictation on compatible Android 13 and newer recognition services. |
| 0.2.43 | Edge and in-chat microphones share dictation controls. Image batches gained gallery navigation. |
| 0.2.42 | Refined system dictation across pauses and voice task handoffs. |
| 0.2.41 | Voice delegation messages no longer trigger an unrelated chat-model handoff. |
| 0.2.40 | Refined the two-row composer and navigation from connection status buttons. |
| 0.2.39 | Introduced the two-row composer with scrolling connection status. |
| 0.2.38 | Separated hands-free and dictation controls. Added independent send behavior for tap and hold, collapsible settings and refreshed chat instructions. |

## Earlier records

The [changelog](../CHANGELOG.md) documents the earlier milestones, including 0.2.32 as a prepared build. Source history also records the following intermediate changes.

| Version | Recorded work |
| --- | --- |
| 0.2.11 | Accessibility disclosure and foreground-agent notification translations. |
| 0.2.12 | Window controls, a multiline ticker, file filters and native library alignment. |
| 0.2.13 | Dock expansion, window navigation and on-device inference packaging. |
| 0.2.14 | Long conversation histories and more stable model context prefixes. |

The available records do not establish distinct changes for 0.2.2–0.2.3, 0.2.7–0.2.8, 0.2.16–0.2.17 or 0.2.33–0.2.35. A skipped number alone does not establish that an APK was published.
