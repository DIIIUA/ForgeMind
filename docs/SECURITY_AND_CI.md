# Security and CI checks

## Release signing

`app:verifyOwnerReleaseSigning` checks that `storeFile`, `storePassword`, `keyAlias`
and `keyPassword` are configured and that the keystore file exists. Release APK
and AAB packaging depend on this check. Debug, source compilation and lint remain
available without the owner's signing key.

The private properties file is selected with
`-PforgemindReleaseSigning=/private/release-signing.properties`. Its contents and
the keystore belong outside the checkout. Successful preflight checks the
configuration; the Android signing task and APK signature verification check the
actual key and signature.

The **Signed Demo release build** workflow is manual and restricted to `main`.
Configure the `release-signing` environment and its branch/reviewer protections
in GitHub before use. The workflow expects these environment secrets:

- `FORGEMIND_RELEASE_KEYSTORE_B64`
- `FORGEMIND_RELEASE_STORE_PASSWORD`
- `FORGEMIND_RELEASE_KEY_ALIAS`
- `FORGEMIND_RELEASE_KEY_PASSWORD`

The workflow references secret names; it does not configure or upload their values.
Missing secrets fail the job. Signing material is written to a fresh runner-temp
directory, outside the checkout, and removed on exit. Configuration-cache and the
Gradle Actions cache are disabled for the signing job. The script redacts signing
inputs from the saved log. Only a non-debuggable **Demo** with the expected release
certificate and valid ZIP/native 16 KB alignment is uploaded. This workflow uploads
an Actions artifact; publishing a GitHub Release or updating the website is a
separate operation.

The optional bridge uses the upstream Termux test fixture. Supply its password in
`TERMUX_TEST_SIGNING_PASSWORD` or the Gradle user property `termuxTestSigningPassword`.
Pass the external keystore with `-PtermuxBridgeKeystore=/path/to/test-fixture.jks`.
The main app has separate signing material.

## Termux process boundary

The optional bridge runs under the Termux shared UID. Each Binder operation checks
the caller package and certificate before clearing Binder identity. A blanket
[signature permission](https://developer.android.com/guide/topics/manifest/permission-element)
would require matching signing identities. The main app and this companion use
different ones. The API library only supplies the IPC contract.
Path checks restrict bridge file operations. A shell still runs with its own
environment’s access rights. The bridge filters inherited variables and reserves
its runtime paths. Long work should use asynchronous tasks to avoid occupying
[Binder threads](https://developer.android.com/develop/background-work/services/aidl).
See the [Parcel exception contract](https://developer.android.com/reference/android/os/Parcel#writeException(java.lang.Exception)).


## CI scope

The Android CI workflow contains:

- Demo and Full-source JVM tests, Android lint, and XML/HTML unit coverage reports.
- A separate `-PbridgeTests=true` job that tests bridge JVM contracts and compiles
  the optional test client and main-app instrumentation runner.
- Browser screenshot and silent streaming-audio instrumentation on fresh CI
  emulators, using fixed isolated QA package IDs.
- PR dependency review and submission of the resolved Gradle dependency graph on
  trusted pushes to `main`.

Actions are pinned to commit IDs. PR jobs have read-only repository permissions;
release credentials are confined to the manual signing job. Dependency submission
has the write permission required by GitHub and is restricted to a push to `main`.
The dependency graph/Dependabot settings must be enabled in the repository.
Dependency review concerns the dependency revisions available to GitHub; it is not
a proof that every existing dependency is vulnerability-free. In particular, a
fork PR may need a head-revision snapshot before its transitive changes can be
fully reviewed.

Unit coverage is an opt-in Gradle init script, so ordinary local unit tests do not
load a coverage agent:

```sh
./gradlew :app:testDebugUnitTest :app:ciUnitCoverageReport \
  --init-script ci/coverage.init.gradle
```

Reports are written under `build/reports/coverage/debug/` in each covered module.
Coverage percentages describe the executed test scope; no arbitrary acceptance
threshold has been invented.

The exact `app/lint-baseline.xml` records 209 existing `MissingTranslation`
issues (some feature strings fall back to English in eleven locales). It is a
visible translation backlog, not a claim of completed localization. New lint
errors remain blocking; API, lifecycle and network checks are not disabled
globally. The new inline expand/collapse labels are supplied in every existing
locale and are not part of this baseline. Two narrowly scoped lifecycle lint
suppressions document Compose effect ownership: `onResume` can initialize the
composition, while `LaunchedEffect`/`produceState` own and cancel the observers.

### Android scenarios and the bridge flag

Most files in `app/src/androidTest` implement `android.app.Instrumentation`
directly. They report `Activity.RESULT_OK` or `RESULT_CANCELED`, rather than using
a JUnit discovery runner. A generic `connectedCheck` is not evidence that all of
these scenarios ran.

CI first builds the isolated app/test APK pair with `appIdOverride` and
`forgemindTestRunner`, then calls the actual scenario through `am instrument`.
`ci/run_android_scenario.py` checks emulator identity, the fixed QA package, the
instrumentation result code and the scenario success marker. A zero ADB process
exit code alone is insufficient. The helper does not operate on physical phones,
clear application data, uninstall packages, or alter system volume.

The browser and voice scenarios retain their dedicated Instrumentation runners.
The inline scenario instead uses `AndroidJUnitRunner` with an explicit
`InlineCollapseUiTests` class filter: four real touch tests of the shared code and
thought components, in classic and small clipped viewports with light/dark themes.
Its success contract requires all four tests and rejects failure status codes.
This tests the shared UI component, not the floating service lifecycle. Test
content is synthetic; no chat database, keys or microphone are needed.

The bridge opt-in CI job is explicitly **JVM + compilation**, not full bridge
device acceptance. `BridgeClientScenario` additionally needs an isolated emulator
with the matching upstream Termux installation, its initialized home/bootstrap,
the matching signed bridge and the separate probe client. These fixtures are not
silently substituted with the owner's phone or credentials. The existing runner
is selected with `-PbridgeTests=true`; its ordinary production build exclusion
remains deliberate.

## Android permission inventory

| Capability | Manifest permissions/settings | Purpose and user control |
| --- | --- | --- |
| Dictation and live voice | `RECORD_AUDIO`, foreground microphone | Microphone capture, system recognition and hands-free voice. Runtime authorization is separate from ordinary text chat. |
| Floating/edge windows | `SYSTEM_ALERT_WINDOW`, foreground special-use | Windows above other apps and their foreground lifetime. Android overlay authorization is checked separately. |
| Phone file access | `MANAGE_EXTERNAL_STORAGE`, older read/write permissions with SDK limits | Optional full-storage tools and file browser. Internal project/chat files and user-selected SAF access are separate routes. |
| Legacy Android 10 file access | `requestLegacyExternalStorage=true` | Compatibility on the supported API 29 floor. Newer Android storage enforcement still applies; the flag does not grant all-files access. |
| Optional local-ADB setup/recovery | `WRITE_SECURE_SETTINGS` | Protected, opt-in capability. It is not a normal runtime permission or a requirement for text chat. |
| Background agents/transfers | foreground service/data-sync, notifications, wake lock | Existing running work and its visible status. These permissions do not replace command approvals. |

Code entry points: `setup/PermissionAuthorizationRegistry.kt`,
`quickcontrols/QuickPermissionControl.kt`, `ui/screens/settings/PermissionsRecoveryPane.kt`,
`floating/FloatingChatService.kt`, `edge/EdgeWorkspaceService.kt`, and the voice
controllers. Previously authorized permission recovery is distinct from granting
a new permission. Keep the permission inventory tied to real features instead of
removing declarations by name alone.

## Network policy review

Owner choice: **HTTPS by default; retain HTTP for local and explicitly configured
servers**. AI-provider URL normalization selects HTTPS for public hosts when no
scheme is supplied, and preserves an explicit scheme. Local classification checks
literal IPv4 ranges and IPv6 ULA/link-local ranges; a name such as
`192.168.external.example` is not a private address. Explicit HTTPS for a LAN host
also remains HTTPS. No automatic fallback from a failed TLS connection to HTTP is
introduced.

The shared HTTP clients (AI, MCP, speech and scraping), model/file downloads,
semantic-model downloads and licensing reject an HTTPS-initiated call's redirect
to HTTP through `HttpsRedirectPolicy`. The code reports only
`HTTPS_DOWNGRADE_BLOCKED`, without quoting the endpoint or credentials. Realtime
voice sockets do not follow redirects. Existing speech, backup and history-sync
transports already have stricter redirect rules.

The Android platform cleartext flag remains enabled deliberately: a static NSC
domain list cannot enumerate arbitrary servers added after installation. Replacing
it with a localhost-only NSC would contradict the selected product policy. This is
not a platform-wide HTTP allowlist or proof that every WebView/third-party client
enforces the shared OkHttp redirect policy. The browser continues to support
explicit HTTP navigation. A stricter platform-wide restriction remains a separate
compatibility change. TLS trust settings and saved endpoints/credentials are not
modified by this work.

Platform references: [Android network security configuration](https://developer.android.com/privacy-and-security/security-config),
[scoped-storage compatibility](https://developer.android.com/about/versions/11/privacy/storage),
[GitHub secrets](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets),
[Gradle dependency submission](https://github.com/gradle/actions/blob/main/docs/dependency-submission.md).
