# ForgeMind

**Native Android AI workspace: chat, assistants, memory, terminal, files, browser, voice and MCP.**

[Русский](README.ru.md) · [Website](https://silentfish.dev/) · [Capabilities](docs/CURRENT_FUNCTIONALITY.md) · [Changelog](CHANGELOG.md)

ForgeMind connects your own cloud providers and self-hosted models to an Android workspace. It is written in Kotlin / Jetpack Compose. The public app does not include a connected provider account or free model credits.

## Release status

**Google Play Closed Alpha: 0.2.14-alpha (version code 16)**, Android 10+, package `com.forgemind.app`. The main source baseline is `90fd088`. The dated [development inventory](docs/CURRENT_FUNCTIONALITY.md) covers subsequent work, including **76 registered tools in 12 areas**, Code Mode and on-device generative-model integration. These later changes are not represented as a new published Play release. The version string in the development build has not been incremented; the earlier documentation label 0.2.15 was incorrect.

The 28 November development test run passed **425 JVM tests, 0 failures/errors/skips**. This is a source-test result, not a claim that every function was tested on every phone or that the development snapshot is the current Play binary.

## Install and join testing

1. [Join the tester group](https://groups.google.com/g/forgemind-testers) with your Google Play account.
2. [Opt in to closed testing](https://play.google.com/apps/testing/com.forgemind.app).
3. Request a free single-use Google Play key at **SilentFishDev@proton.me** or [Issue #6](https://github.com/DIIIUA/ForgeMind/issues/6), or buy the app in Google Play (₪30; local store pricing may differ).
4. [Install from Google Play](https://play.google.com/store/apps/details?id=com.forgemind.app), use it and report honest feedback. Please stay opted in and keep it installed during the 14-day closed test. A redeemed complimentary key grants permanent access; 14 days is not a license expiry. No public rating is required.

**Direct licensing is separate:** an Ed25519 `SF1` key from [the website](https://silentfish.dev/buy) is for a compatible non-Play build with License settings. It is not a Play promo code and does not purchase the Play edition. The main public install route is currently the Play closed test. Confirm compatible build availability before paying directly. The direct license states one person, up to three devices, no expiry; three-device registration is not technically enforced by the current app.

Before replacing an old sideloaded build, export chats and attachments outside app storage and check the archive. Android cannot update across different signing certificates. Uninstalling deletes local data. See [installation and rollback](docs/INSTALL.md).

## Workspace capabilities

| Area | Capabilities |
| --- | --- |
| Chat and assistants | Streaming/reasoning, attachments, folders, branches, search, assistant profiles, additive base/global/chat instructions; queued follow-ups, immediate intervention and Stop. |
| Context and memory | Configurable history, compaction/checkpoints, provider fallback, scoped notes and approval of memory changes; optional on-device semantic embeddings with text fallback. |
| Providers | OpenAI Chat/Responses, Anthropic, Gemini and Ollama wire protocols; custom endpoints, authentication, model discovery and manual context overrides. |
| Terminal and SSH | App shell, SSH/SFTP and live Termux PTY tabs, four arrows and Ctrl+C, tracked command tasks, confirmed `/term` chat commands. |
| Files and editor | Local/shared/SAF/SFTP environments, dual panes, Sora editor, search, patches, pre-edit snapshots, archives and file-to-chat. |
| Browser and screen | Separate user/agent browser surfaces, DOM/actions/JavaScript/screenshots, previews and resource filtering; optional Android Accessibility window controls and screenshots. |
| MCP and tools | Remote MCP clients and optional authenticated phone-side host; native calls or explicit XML/JSON tool envelopes, with configurable permissions and approvals. |
| Voice and interface | Speech input/output and barge-in, classic workspace, Edge windows and floating chat; row-mode voice can send directly to the model. |
| Automation and backup | Scheduled prompts, chat/settings archives, encrypted settings backup, import confirmation and rollback snapshots. |
| Later development | Code Mode discovery/execution, local LiteRT-LM generation with RAM checks and diagnostics, agent workspace status, browser network logs, temporary-storage/package controls. See the dated map for scope. |

Termux setup uses `RUN_COMMAND` to install a helper into its own directory, then an authenticated loopback connection and a separate tmux server. **ForgeMind and Termux retain separate UIDs and signing keys.** Normal setup does not require a bridge APK or takeover of existing Termux server sessions. The guide supports manual/automatic setup and optional embedded wireless-ADB pairing. Ordinary Termux permission does not give the app Android shell privileges. [Termux guide](docs/TERMUX_SETUP.md).

## Documentation and limits

[Complete dated map](docs/CURRENT_FUNCTIONALITY.md) · [Tool protocol](docs/TOOLS.md) · [Runtime tool schemas](docs/data/tools.json) · [Graphify architecture](docs/GRAPHIFY_ARCHITECTURE.md) · [Interactive code tree](docs/GRAPHIFY_TREE.html) · [UI source inventory](docs/UI_BUTTONS_AND_SCREENS_MAP.md) · [Demo proposal](docs/DEMO_PROPOSAL.md).

- Source graphs and widget call sites are structural evidence, not end-to-end verification. The map distinguishes production sources, tests and inferred external symbols.
- Android/OEM background and Accessibility restrictions still apply. Model tool use, vision, instruction adherence and context capacity depend on the model/server. Local generation depends on available memory and runtime/device support.
- Semantic search is optional; it is not unlimited recall. Compaction summarizes. Oversized database rows currently bound message/thinking/JSON content and may drop oversized snapshots; do not rely on a blanket lossless-storage guarantee.
- SF1 signature verification exists; a common feature-entitlement policy for a future demo is still to be implemented. The current full app is not silently restricted by this documentation update. Public source remains GPL-3.0.

## Build

```sh
./gradlew :app:testDebugUnitTest :termux-bridge:testDebugUnitTest :app:assembleDebug
```

JDK 17+, Android SDK 36, Kotlin 2.2.21, Jetpack Compose/Material 3, Room schema 10. Development adds the optional `local-ai-bridge` module; model weights are not committed. [Contributing](CONTRIBUTING.md).

## License & Commercial Rights


Copyright © 2026 **DIIIUA**.

- **Open-Source License (`GPL-3.0`):** This public repository is free and open-source software licensed under the [**GNU General Public License v3.0**](LICENSE) (OSI & FSF approved). Anyone may inspect, build, modify, and redistribute derivative works under the terms of `GPL-3.0`.
- **Commercial Dual-Licensing & Store Distribution:** As the original copyright holder, **DIIIUA** retains the full right to distribute official builds of **ForgeMind** (including paid tiers, proprietary plugins, or store-compliant packages on Google Play, Apple App Store, Galaxy Store, and enterprise channels) under separate commercial terms.
- **Contributor License Grant:** By submitting a pull request or contribution to this repository, you grant **DIIIUA** a perpetual, worldwide, non-exclusive, royalty-free, irrevocable license to use, modify, and distribute your contribution under both `GPL-3.0` and commercial / app-store licenses, while retaining your own copyright. The **ForgeMind** name and branding remain the property of **DIIIUA**.
