# Contributing to ForgeMind

Use JDK 21+ and Android SDK 36 (minimum device API 29). LiteRT-LM 0.19.1 contains Java 21 classes; the app's own bytecode target remains Java 17. Configure SDK location locally; never commit `local.properties`, keys, signing stores, APKs, personal endpoints or device exports.

## Build and checks

```sh
./gradlew :app:testDebugUnitTest :termux-bridge:testDebugUnitTest :app:assembleDebug
# Android instrumentation requires a suitable emulator/device:
./gradlew :app:connectedDebugAndroidTest
```

Read the JUnit XML under each module’s `build/test-results` for the selected variant. Report tests executed, failures, errors and skipped tests. For the optional IPC client add `-PbridgeTests=true :termux-bridge-test-client:compileDebugJavaWithJavac`. See [CI and signing](docs/SECURITY_AND_CI.md). Android instrumentation and native semantic inference are separate checks; when reporting results, identify the package/build variant and actual device coverage. On memory-constrained hosts, run Gradle and the emulator sequentially and limit workers/heap.

Building the optional Termux bridge APK requires the public GitHub Termux test keystore outside the repository. Supply the fixture password via `TERMUX_TEST_SIGNING_PASSWORD` or a private Gradle user property `termuxTestSigningPassword`. Pass its path as `-PtermuxBridgeKeystore=/path/to/app_dev_keystore.jks` to `:termux-bridge:assembleRelease`. The signing task verifies the certificate fingerprint. Debug bridge clients require an explicit SHA-256 certificate property, `-PbridgeDebugCertificate=<64-hex-digits>`; release bridges never enable this debug allowance. The synthetic bridge test client is included only with `-PbridgeTests=true` and must only be used on an emulator, never included in release assets. The main app's ordinary build and bridge JVM tests do not need this keystore.

## Source map

Keep the [English](docs/FEATURES.md) and [Russian](docs/FEATURES.ru.md) feature guides in sync. Record public milestones and intermediate builds separately in the [timeline](docs/VERSION_HISTORY.md).

- [Tool list](docs/TOOLS.md), [installation/signing](docs/INSTALL.md).
- `llm/`: OpenAI Chat, OpenAI Responses, Anthropic, Gemini, Ollama clients and discovery.
- `agent/`: execution loop, complete tool schemas, prompt composition, approval and text-call guards.
- `data/db`, `data/memory`, `data/archive`: schema migrations, profiles, scoped memory, semantic retrieval and backup.
- `bridge/`: shell/task/session ownership, SSH/SFTP and workspace editing.
- `ui/`, `web/`, `accessibility/`, `mcp/`, `voice/`: Android presentation and integrations.

## Release practice

Publish exactly one owner-signed Demo APK per official GitHub release: `ForgeMind-<version>-demo.apk`, package `com.forgemind.app.demo`, built with `-PforgemindDemo=true`. The bundled Python helper ships inside this APK. Do not attach Full/Play/personal APKs, the experimental companion `com.forgemind.termuxbridge`, signing material or test clients. Full source remains available through its source tag; public main defaults to Demo. GitHub automatically provides source ZIP/tar archives.

CI runs unit tests for both source configurations and builds only a Demo Debug QA artifact on main/PRs. It does **not** upload release APKs: ephemeral runner debug keys caused incompatible signatures in earlier releases. Release assets are built locally with `assembleRelease`, signed with the release key kept outside the repository (see `app/build.gradle.kts`), and verified by the maintainer with explicit package IDs, certificate fingerprints and SHA256SUMS. Do not publish a CI artifact over a stable-signature asset.

Before publishing, scan the complete public source and APK contents for private data/credentials, inspect new binary assets and licensing, verify version/package/signature, and update both READMEs, the bilingual portal, changelog and release notes. Keep credentials and private signing material outside git. Do not use a shared-UID Termux build as the ordinary public APK.

## Pull requests

Keep changes focused. Add meaningful regression coverage for parser/state/ownership changes and migration checks for schema changes. Preserve explicit memory approval, scope filtering and inert code examples. Describe verified behavior and remaining device/provider limitations.

Contributions follow the [GPL-3.0 license](LICENSE). See [License and contributions](README.md#license-and-contributions) for third-party notices and reporting guidelines.
