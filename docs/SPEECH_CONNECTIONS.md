# Speech connection catalogs, transcription and synthesis

## Pick the right connection

| What you want | Where to configure it |
| --- | --- |
| Speak into the message field | Speech recognition (STT), including supported streaming transcription |
| Hear a written reply | Speech synthesis (TTS), including compatible streaming audio |
| Have a two-way conversation | Hands-free with a conversational Live model. Spark uses this mode for voice and typed turns. |

A streaming speech model can handle only one direction. Check the input and output modalities when choosing a model. For a custom endpoint, verify the catalog paths, synthesis path, authorization type, voice ID and response format separately. Raw PCM requires the server’s actual sample rate and channel count. For JSON with encoded audio, supply the field containing the audio. HTTP 402 and 429 can indicate different account, request or capacity limits. Check the specific service response before retrying.

## OpenRouter

An OpenRouter connection can keep its existing HTTPS base URL, key and OpenAI
catalog format. Refresh the model list, then select the exact model variant. The
STT selector obtains and merges these catalogs:

- `/api/v1/audio/transcriptions/models` for HTTP transcription.
- `/api/v1/models?output_modalities=transcription` for the full transcription list,
  including variants absent from the shorter task-specific list.
- `/api/alpha/realtime/models` for realtime models available to the configured key.

The standard legacy catalog paths are treated as defaults, without rewriting the
saved settings. A nonstandard custom catalog path remains explicit. Realtime STT
entries are filtered by supported `event_schema`, currently `inworld_stt`. An
unimplemented native wire is not silently sent as OpenAI Realtime events. Selecting
an HTTP or supported WebSocket entry updates the existing transport setting.

The model ID retains its complete suffix, including `:free`. No model or free
variant is fabricated, and a missing free variant is never replaced with its paid
counterpart. A denied realtime catalog reports its HTTP status while retaining
successful HTTP catalog results. Availability depends on the account, key, region
and provider; OpenRouter's realtime API is currently alpha.

## Inworld STT over WebSocket

OpenRouter routes this native protocol at `/api/alpha/realtime?model=...` using the
existing Bearer authorization. The model belongs in the relay URL, not in the
initial `transcribeConfig` frame. A direct Inworld-compatible endpoint uses its
configured address/authorization and includes `modelId` in that frame. No separate
server profile or new credential store is created by this support.

The implementation uses the existing recorded dictation after capture stops. It
does not introduce another microphone controller or claim to display partial
transcripts while the user is still recording. The file's PCM16 mono sample rate
is validated from its WAV header, and only raw PCM is sent. It is not resampled by
changing a number. Audio is sent with bounded WebSocket backpressure after the
native config frame. This is a transcription connection: no assistant responses,
chat turns, function declarations or model tools are requested.

Interim transcripts replace the interim for their turn; final turns are collected
once. Sending `closeStream` flushes pending audio. The client keeps reading until a
normal server close, including final transcripts and usage; a final turn alone is
not completion. Abnormal closure, trailing interim or timeout is an incomplete
result. Cancellation closes the connection without replaying the recording.

The transport exposes finite error codes and HTTP status numbers. It does not
log or return upstream error text, URLs, headers, credentials or transcripts as
diagnostics. The existing protected STT key storage, backup format and recording
cleanup remain in use.

Protocol references:
[OpenRouter realtime catalog and native Inworld notes](https://openrouter.ai/docs/guides/overview/multimodal/realtime),
[Inworld WebSocket frames and shutdown](https://docs.inworld.ai/api-reference/sttAPI/speechtotext/transcribe-stream-websocket).

## OpenRouter speech synthesis

The TTS selector merges the speech catalog, the general catalog filtered to speech,
and supported native TTS entries from the realtime catalog. Ordinary conversational
voice models and transcription-only models are not TTS engines. The exact model
ID, including `:free`, is retained for generation.

Voices are requested from the selected model's detail endpoint. Selecting another
model reloads that model's voices. On a model change, when a voice list is
published and the previous voice is absent, the editor selects the first published
voice and displays it before Save. A manual voice can still be entered. An
unpublished list is explicitly identified; the app does not fabricate voice IDs or
forward an OpenRouter key to the upstream vendor's voice API.

Playback resolves the saved model's capabilities with a same-origin metadata GET;
metadata is cached in memory, keyed by a credential digest. There is no automatic
retry of a speech-generation POST. Supported output formats drive negotiation:
prefer MP3 when available, otherwise WAV or PCM. Explicit unsupported advanced
format parameters fail before generation. The response media type selects the
decoder. PCM requires the correct clock and channel count; the file fallback
wraps raw PCM in a WAV container. A JSON document, signed download URL or SSE
response is not passed to the audio decoder as compressed audio. Buffered inline
audio with word timestamps is supported separately from raw byte streaming.

For the 2026-12-23 public catalog snapshots, Fish S3 Pro free supports MP3/PCM but
does not publish a voice enumeration. HeyGen Voice Turbo free publishes ten voices
and returns PCM at 44.1 kHz mono. HeyGen has no server-side speed control; the
playback speed control is applied locally. Catalog contents and account access
can change; these are snapshots, not guaranteed availability or free pricing.

## Native Inworld realtime TTS

Supported TTS entries with `event_schema: inworld_tts` use the existing speech
WebSocket transport and audio pipe/player with a native wire adapter. It reads
text supplied by the current chat; it is not a second reasoning agent. Existing
STT, model, chat permissions and credentials remain separate.

One utterance uses one context: `create`, bounded `sendText` frames, then
`closeContext`. The 2,000-character limit applies to a network frame, preserving
Unicode surrogate pairs; it does not force a new connection for every frame.
Audio is played as it arrives. A `flushCompleted` event ends a batch, while
`contextClosed` is terminal. Other contexts are ignored. Status errors,
incomplete closure, malformed frames and truncated PCM fail instead of reporting
a complete utterance. Cancellation sends `cancelContext`, stops local playback,
and bounds the close handshake.

The supported native output choices are raw PCM16 mono and MP3. The app requests
`PCM` for raw samples, not `LINEAR16`, whose Inworld chunks contain WAV headers.
OpenRouter chooses the model in its relay URL; a direct compatible service uses
the configured endpoint/authentication and `modelId` in `create`. No personal
server profile or extra credential store is created.

References: [OpenRouter speech contracts and model-specific formats](https://openrouter.ai/docs/guides/overview/multimodal/tts),
[Inworld native synthesis frames](https://docs.inworld.ai/api-reference/ttsAPI/texttospeech/synthesize-speech-websocket).
