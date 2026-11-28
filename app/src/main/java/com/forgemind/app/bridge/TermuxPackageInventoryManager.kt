package com.forgemind.app.bridge

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class TermuxPackageRawCapture(
    val route: String,
    val stdout: String,
    val stderr: String = "",
    val exitCode: Int = 0,
    val error: String? = null
)

data class ParsedTermuxInventory(
    val meta: Map<String, String>,
    val aptPackages: List<String>,
    val pipPackages: List<String>,
    val npmPackages: List<String>,
    val binaries: List<String>
)

data class TermuxPackageSnapshotSummary(
    val filePath: String,
    val relativePath: String = WorkspaceManager.TEMP_TERMUX_PACKAGES_REL,
    val route: String,
    val reason: String,
    val updatedAtMs: Long,
    val updatedAtIso: String,
    val aptCount: Int,
    val pipCount: Int,
    val npmCount: Int,
    val binCount: Int,
    val ok: Boolean,
    val error: String? = null
)

/**
 * Automatically snapshots installed Termux packages (dpkg/apt, pip, global npm, binaries) into
 * `internal/_temp/termux_packages.txt` on app launch and whenever Termux connects or refreshes,
 * so the AI agent can inspect available Termux packages directly without running discovery commands.
 */
class TermuxPackageInventoryManager(
    private val workspaceManager: WorkspaceManager,
    private val termuxBridge: TermuxBridge,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val commandRunner: (suspend () -> TermuxPackageRawCapture?)? = null
) {
    private val refreshMutex = Mutex()
    private val _latestSnapshot = MutableStateFlow<TermuxPackageSnapshotSummary?>(null)
    val latestSnapshot: StateFlow<TermuxPackageSnapshotSummary?> = _latestSnapshot.asStateFlow()

    @Volatile
    private var lastSuccessAtMs: Long = 0L

    @Volatile
    private var lastAttemptAtMs: Long = 0L

    fun snapshotFile(internalProject: String = "default"): File =
        workspaceManager.termuxPackagesFile(internalProject)

    fun refreshAsync(
        scope: CoroutineScope,
        reason: String,
        force: Boolean = false,
        internalProject: String = "default"
    ) {
        scope.launch(Dispatchers.IO) {
            runCatching { refresh(reason = reason, force = force, internalProject = internalProject) }
        }
    }

    suspend fun refresh(
        reason: String = "manual",
        force: Boolean = false,
        internalProject: String = "default"
    ): TermuxPackageSnapshotSummary = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            val target = snapshotFile(internalProject)
            val now = clockMs()
            val cached = _latestSnapshot.value
            if (!force && cached != null) {
                if (cached.ok && target.exists() &&
                    lastSuccessAtMs > 0L && (now - lastSuccessAtMs) < DEFAULT_COOLDOWN_MS
                ) {
                    return@withLock cached
                }
                if (!cached.ok &&
                    lastAttemptAtMs > 0L && (now - lastAttemptAtMs) < ERROR_COOLDOWN_MS
                ) {
                    return@withLock cached
                }
            }
            lastAttemptAtMs = now

            val capture = try {
                if (commandRunner != null) {
                    commandRunner.invoke()
                } else {
                    captureFromTermux()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                TermuxPackageRawCapture(
                    route = "error",
                    stdout = "",
                    error = t.message ?: t::class.java.simpleName,
                    exitCode = -1
                )
            }

            val iso = formatUtcIso(now)
            if (capture == null) {
                val msg = "Termux is not connected or no local Termux bridge/SSH route is ready yet."
                // Keep any previously captured valid file intact; only write an explanatory stub if missing.
                if (!target.exists()) {
                    writeAtomically(
                        target,
                        buildUnavailableFileContent(iso = iso, reason = reason, detail = msg)
                    )
                }
                val summary = TermuxPackageSnapshotSummary(
                    filePath = target.absolutePath,
                    route = "unavailable",
                    reason = reason,
                    updatedAtMs = now,
                    updatedAtIso = iso,
                    aptCount = cached?.aptCount ?: 0,
                    pipCount = cached?.pipCount ?: 0,
                    npmCount = cached?.npmCount ?: 0,
                    binCount = cached?.binCount ?: 0,
                    ok = false,
                    error = msg
                )
                _latestSnapshot.value = summary
                return@withLock summary
            }

            val parsed = parseCapture(capture.stdout)
            val hasData = parsed.aptPackages.isNotEmpty() ||
                parsed.pipPackages.isNotEmpty() ||
                parsed.npmPackages.isNotEmpty() ||
                parsed.binaries.isNotEmpty() ||
                parsed.meta.isNotEmpty()

            if (!hasData && (capture.error != null || capture.exitCode != 0)) {
                val errText = capture.error
                    ?: capture.stderr.trim().take(300).ifBlank { "exitCode=${capture.exitCode}" }
                if (!target.exists()) {
                    writeAtomically(
                        target,
                        buildUnavailableFileContent(iso = iso, reason = reason, detail = errText)
                    )
                }
                val summary = TermuxPackageSnapshotSummary(
                    filePath = target.absolutePath,
                    route = capture.route,
                    reason = reason,
                    updatedAtMs = now,
                    updatedAtIso = iso,
                    aptCount = cached?.aptCount ?: 0,
                    pipCount = cached?.pipCount ?: 0,
                    npmCount = cached?.npmCount ?: 0,
                    binCount = cached?.binCount ?: 0,
                    ok = false,
                    error = errText
                )
                _latestSnapshot.value = summary
                return@withLock summary
            }

            val content = renderSnapshotFile(
                parsed = parsed,
                route = capture.route,
                reason = reason,
                updatedAtIso = iso
            )
            writeAtomically(target, content)
            lastSuccessAtMs = now

            val summary = TermuxPackageSnapshotSummary(
                filePath = target.absolutePath,
                route = capture.route,
                reason = reason,
                updatedAtMs = now,
                updatedAtIso = iso,
                aptCount = parsed.aptPackages.size,
                pipCount = parsed.pipPackages.size,
                npmCount = parsed.npmPackages.size,
                binCount = parsed.binaries.size,
                ok = true,
                error = null
            )
            _latestSnapshot.value = summary
            summary
        }
    }

    fun formatStatusLine(internalProject: String = "default"): String {
        val file = snapshotFile(internalProject)
        val snap = _latestSnapshot.value
        val rel = "internal/${WorkspaceManager.TEMP_TERMUX_PACKAGES_REL}"
        return when {
            snap != null && snap.ok && file.exists() ->
                "$rel [свежий, ${snap.updatedAtIso}, route=${snap.route}: apt=${snap.aptCount}, pip=${snap.pipCount}, npm=${snap.npmCount}, bin=${snap.binCount}]"
            snap != null && !snap.ok && file.exists() ->
                "$rel [кэш с прошлой проверки; последнее обновление не удалось: ${snap.error?.take(120) ?: "недоступно"}]"
            file.exists() ->
                "$rel [существует на диске (${file.length()} Б)]"
            else ->
                "$rel [ещё не собран — появится автоматически при подключении Termux]"
        }
    }

    private suspend fun captureFromTermux(): TermuxPackageRawCapture? {
        if (termuxBridge.remote.installed() && termuxBridge.remote.available(forCommands = true)) {
            val res = termuxBridge.remote.execute(COLLECT_SCRIPT, RemoteTermuxClient.HOME, 25, recordTask = false)
            return TermuxPackageRawCapture(
                route = "termux_bridge",
                stdout = res.stdout,
                stderr = res.stderr,
                exitCode = res.exitCode,
                error = if (res.timedOut) "timeout (25s)" else res.error
            )
        }
        if (termuxBridge.hasUnifiedTermux()) {
            val res = termuxBridge.runCommand(COLLECT_SCRIPT, workDir = null, timeoutSeconds = 25, serverHint = "default_termux")
            return TermuxPackageRawCapture(
                route = "termux_unified",
                stdout = res.stdout,
                stderr = res.stderr,
                exitCode = res.exitCode,
                error = if (res.timedOut) "timeout (25s)" else res.error
            )
        }
        val localProfile = termuxBridge.getAllProfiles().firstOrNull { p ->
            p.enabled &&
                p.username.isNotBlank() &&
                (p.id == "default_termux" ||
                    p.host == "127.0.0.1" ||
                    p.host.equals("localhost", ignoreCase = true))
        }
        if (localProfile != null) {
            val res = termuxBridge.runCommand(COLLECT_SCRIPT, workDir = null, timeoutSeconds = 25, serverHint = localProfile.id)
            return TermuxPackageRawCapture(
                route = "termux_ssh:${localProfile.id}",
                stdout = res.stdout,
                stderr = res.stderr,
                exitCode = res.exitCode,
                error = if (res.timedOut) "timeout (25s)" else res.error
            )
        }
        return null
    }

    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        runCatching {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        }.onFailure {
            runCatching {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }.onFailure {
                target.writeText(content, Charsets.UTF_8)
                runCatching { tmp.delete() }
            }
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 15_000L
        const val ERROR_COOLDOWN_MS = 90_000L

        const val COLLECT_SCRIPT =
            "printf '===SECTION:META===\\n'\n" +
                "printf 'prefix=%s\\n' \"\${PREFIX:-}\"\n" +
                "printf 'home=%s\\n' \"\${HOME:-}\"\n" +
                "printf 'uid=%s\\n' \"\$(id -u 2>/dev/null || echo unknown)\"\n" +
                "printf 'arch=%s\\n' \"\$(uname -m 2>/dev/null || echo unknown)\"\n" +
                "printf '===SECTION:APT===\\n'\n" +
                "if command -v dpkg-query >/dev/null 2>&1; then\n" +
                "  dpkg-query -W -f='\${Package}\\t\${Version}\\n' 2>/dev/null | LC_ALL=C sort\n" +
                "elif command -v pkg >/dev/null 2>&1; then\n" +
                "  pkg list-installed 2>/dev/null | LC_ALL=C sort\n" +
                "fi\n" +
                "printf '===SECTION:PIP===\\n'\n" +
                "if command -v python3 >/dev/null 2>&1; then\n" +
                "  (command -v timeout >/dev/null 2>&1 && timeout 6 python3 -c \"import importlib.metadata as m; print('\\n'.join(sorted(set(f\\\"{d.metadata['Name']}=={d.version}\\\" for d in m.distributions() if d.metadata and d.metadata['Name']))))\" 2>/dev/null) || " +
                "(python3 -c \"import importlib.metadata as m; print('\\n'.join(sorted(set(f\\\"{d.metadata['Name']}=={d.version}\\\" for d in m.distributions() if d.metadata and d.metadata['Name']))))\" 2>/dev/null) || true\n" +
                "fi\n" +
                "printf '===SECTION:NPM===\\n'\n" +
                "if [ -n \"\${PREFIX:-}\" ] && [ -d \"\$PREFIX/lib/node_modules\" ]; then\n" +
                "  for d in \"\$PREFIX/lib/node_modules\"/*; do\n" +
                "    [ -d \"\$d\" ] || continue\n" +
                "    b=\$(basename \"\$d\")\n" +
                "    case \"\$b\" in\n" +
                "      .*|npm) ;;\n" +
                "      @*) for sd in \"\$d\"/*; do [ -d \"\$sd\" ] && printf '%s/%s\\n' \"\$b\" \"\$(basename \"\$sd\")\"; done ;;\n" +
                "      *) printf '%s\\n' \"\$b\" ;;\n" +
                "    esac\n" +
                "  done | LC_ALL=C sort -u\n" +
                "fi\n" +
                "printf '===SECTION:BIN===\\n'\n" +
                "{ [ -d \"\$HOME/.local/bin\" ] && ls -1 \"\$HOME/.local/bin\" 2>/dev/null; " +
                "[ -n \"\${PREFIX:-}\" ] && [ -d \"\$PREFIX/bin\" ] && ls -1 \"\$PREFIX/bin\" 2>/dev/null; } | LC_ALL=C sort -u\n"

        fun parseCapture(stdout: String): ParsedTermuxInventory {
            val meta = linkedMapOf<String, String>()
            val apt = mutableListOf<String>()
            val pip = mutableListOf<String>()
            val npm = mutableListOf<String>()
            val bin = mutableListOf<String>()
            var section = ""

            for (rawLine in stdout.lineSequence()) {
                val line = rawLine.trimEnd('\r').trim()
                if (line.isEmpty()) continue
                when (line) {
                    "===SECTION:META===" -> { section = "META"; continue }
                    "===SECTION:APT===" -> { section = "APT"; continue }
                    "===SECTION:PIP===" -> { section = "PIP"; continue }
                    "===SECTION:NPM===" -> { section = "NPM"; continue }
                    "===SECTION:BIN===" -> { section = "BIN"; continue }
                }
                when (section) {
                    "META" -> {
                        val eq = line.indexOf('=')
                        if (eq > 0) meta[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
                    }
                    "APT" -> {
                        if (!line.startsWith("Listing", ignoreCase = true) &&
                            !line.startsWith("WARNING:", ignoreCase = true)
                        ) {
                            apt += line
                        }
                    }
                    "PIP" -> {
                        if (!line.startsWith("WARNING:", ignoreCase = true) && !line.startsWith("Package ")) {
                            pip += line
                        }
                    }
                    "NPM" -> {
                        if (!line.startsWith("npm ", ignoreCase = true)) {
                            npm += line
                        }
                    }
                    "BIN" -> bin += line
                }
            }

            return ParsedTermuxInventory(
                meta = meta,
                aptPackages = apt.distinct(),
                pipPackages = pip.distinct(),
                npmPackages = npm.distinct(),
                binaries = bin.distinct()
            )
        }

        fun renderSnapshotFile(
            parsed: ParsedTermuxInventory,
            route: String,
            reason: String,
            updatedAtIso: String
        ): String = buildString {
            appendLine("# Termux Installed Packages Snapshot (auto-refreshed by ForgeMind)")
            appendLine("updated_at_utc: $updatedAtIso")
            appendLine("route: $route")
            appendLine("trigger: $reason")
            if (parsed.meta.isNotEmpty()) {
                appendLine(
                    "env: " + parsed.meta.entries.joinToString(", ") { "${it.key}=${it.value}" }
                )
            }
            appendLine(
                "counts: apt=${parsed.aptPackages.size}, pip=${parsed.pipPackages.size}, " +
                    "npm=${parsed.npmPackages.size}, bin=${parsed.binaries.size}"
            )
            appendLine()
            appendLine("[APT / DPKG PACKAGES (${parsed.aptPackages.size})]")
            if (parsed.aptPackages.isEmpty()) appendLine("(none)") else parsed.aptPackages.forEach { appendLine(it) }
            appendLine()
            appendLine("[PYTHON PIP PACKAGES (${parsed.pipPackages.size})]")
            if (parsed.pipPackages.isEmpty()) appendLine("(none)") else parsed.pipPackages.forEach { appendLine(it) }
            appendLine()
            appendLine("[NPM GLOBAL PACKAGES (${parsed.npmPackages.size})]")
            if (parsed.npmPackages.isEmpty()) appendLine("(none)") else parsed.npmPackages.forEach { appendLine(it) }
            appendLine()
            appendLine("[USER & PREFIX BINARIES (${parsed.binaries.size})]")
            if (parsed.binaries.isEmpty()) appendLine("(none)") else parsed.binaries.forEach { appendLine(it) }
        }

        fun buildUnavailableFileContent(iso: String, reason: String, detail: String): String = buildString {
            appendLine("# Termux Installed Packages Snapshot (auto-refreshed by ForgeMind)")
            appendLine("status: unavailable")
            appendLine("updated_at_utc: $iso")
            appendLine("trigger: $reason")
            appendLine("detail: $detail")
        }

        private fun formatUtcIso(epochMs: Long): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(Date(epochMs))
        }
    }
}
