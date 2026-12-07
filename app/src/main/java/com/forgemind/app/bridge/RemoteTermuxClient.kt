package com.forgemind.app.bridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.forgemind.app.BuildConfig
import com.forgemind.app.R
import com.forgemind.termuxbridge.api.ITermuxBridge
import com.termux.terminal.RemotePty
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** ForgeMind keeps its own UID. Only explicit IPC crosses into Termux. */
class RemoteTermuxClient private constructor(private val context: Context) {
    companion object {
        const val PACKAGE = "com.forgemind.termuxbridge"
        const val TERMUX_CERT = "b6da01480eefd5fbf2cd3771b8d1021ec791304bdd6c4bf41d3faabad48ee5e1"
        const val HOME = "/data/data/com.termux/files/home"
        fun canonicalTaskId(rawId: String): String {
            val trimmed = rawId.trim()
            return when {
                trimmed.startsWith("task-") -> trimmed
                trimmed.startsWith("bridge:") -> "task-" + trimmed.removePrefix("bridge:")
                else -> "task-$trimmed"
            }
        }
        @Volatile private var instance: RemoteTermuxClient? = null
        fun get(context: Context): RemoteTermuxClient = instance ?: synchronized(this) {
            instance ?: RemoteTermuxClient(context.applicationContext).also { instance = it }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    @Volatile private var api: ITermuxBridge? = null
    private var binding: ServiceConnection? = null
    private fun l10n(): Context = com.forgemind.app.i18n.LocaleHelper.wrapContext(context)
    private val _connected = MutableStateFlow(false)
    val connected = _connected.asStateFlow()
    private val _status = MutableStateFlow(l10n().getString(R.string.remote_bridge_disconnected))
    val status = _status.asStateFlow()

    fun installationStatus(): String = runCatching {
        if (TermuxDaemonApi.configured(context)) return "available"
        // Demo must configure its own helper namespace; never attach a full edition's legacy APK bridge.
        if (BuildConfig.DEMO_BUILD) return l10n().getString(R.string.conn_termux_shared_setup)
        val pm = context.packageManager
        val termux = pm.getApplicationInfo("com.termux", 0)
        val cert = TERMUX_CERT.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (!pm.hasSigningCertificate("com.termux", cert, PackageManager.CERT_INPUT_SHA256))
            return l10n().getString(R.string.remote_bridge_different_sig)
        val bridge = runCatching { pm.getApplicationInfo(PACKAGE, 0) }.getOrNull()
            ?: return l10n().getString(R.string.remote_bridge_not_installed)
        if (bridge.uid != termux.uid || !pm.hasSigningCertificate(PACKAGE, cert, PackageManager.CERT_INPUT_SHA256))
            return l10n().getString(R.string.remote_bridge_sig_mismatch)
        if (bridge.uid == context.applicationInfo.uid) return l10n().getString(R.string.remote_bridge_separate_uid)
        "available"
    }.getOrElse { l10n().getString(R.string.remote_bridge_termux_not_installed) }
    fun installed(): Boolean = installationStatus() == "available"

    suspend fun connect(): ITermuxBridge = withContext(Dispatchers.IO) { mutex.withLock {
        if (TermuxDaemonApi.configured(context)) {
            val daemon = TermuxDaemonApi(TermuxDaemonApi.config(context))
            try {
                val info = daemon.info()
                check(info.getInt("protocol") == 1 && info.getBoolean("termuxReady"))
                _connected.value = true
                _status.value = "Termux " + info.getString("version")
                return@withLock daemon
            } catch (failure: Exception) {
                _connected.value = false
                _status.value = l10n().getString(R.string.remote_bridge_helper_disconnected)
                throw failure
            }
        }
        check(!BuildConfig.DEMO_BUILD) { l10n().getString(R.string.conn_termux_shared_setup) }
        api?.takeIf { it.asBinder().isBinderAlive }?.let {
            _connected.value = true
            return@withLock it
        }
        val state = installationStatus()
        check(state == "available") { state }
        binding?.let { runCatching { context.unbindService(it) } }
        val ready = CompletableDeferred<ITermuxBridge>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                ready.complete(ITermuxBridge.Stub.asInterface(binder))
            }
            override fun onServiceDisconnected(name: ComponentName) {
                api = null
                _connected.value = false
                _status.value = l10n().getString(R.string.remote_bridge_connection_lost)
            }
            override fun onBindingDied(name: ComponentName) {
                api = null
                _connected.value = false
                _status.value = l10n().getString(R.string.remote_bridge_updated_reconnect)
            }
            override fun onNullBinding(name: ComponentName) { ready.completeExceptionally(IllegalStateException("Bridge rejected binding")) }
        }
        binding = connection
        try {
            check(context.bindService(Intent().setClassName(PACKAGE, "$PACKAGE.TermuxBridgeService"), connection, Context.BIND_AUTO_CREATE))
            val service = withTimeout(5_000) { ready.await() }
            val info = service.info()
            check(info.getInt("protocol") == 1 && info.getBoolean("termuxReady")) { "Open Termux and complete shell setup" }
            check(BuildConfig.DEBUG || !info.getBoolean("debug")) { "Release ForgeMind requires a release bridge" }
            service.asBinder().linkToDeath({
                api = null
                _connected.value = false
                _status.value = l10n().getString(R.string.remote_bridge_connection_lost)
            }, 0)
            api = service
            _connected.value = true
            _status.value = "Termux " + info.getString("version") +
                if (info.getBoolean("tmuxReady")) "" else l10n().getString(R.string.remote_bridge_tmux_missing_suffix)
            service
        } catch (failure: Exception) {
            runCatching { context.unbindService(connection) }; binding = null
            _connected.value = false
            _status.value = failure.message ?: l10n().getString(R.string.remote_bridge_unavailable)
            throw failure
        }
    } }

    /** Safe fallback is allowed here: no user operation has been sent yet. */
    suspend fun available(forCommands: Boolean = false): Boolean = try {
        val connection = connect()
        !forCommands || withContext(Dispatchers.IO) { connection.info().getBoolean("tmuxReady") }
    }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }

    /** Returns live handshake metadata (version, pid, scriptSha256, startedAtMs) of the running helper daemon. */
    suspend fun infoOrNull(): Bundle? = withContext(Dispatchers.IO) {
        try {
            connect().info()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun start(
        command: String,
        cwd: String,
        env: Map<String, String> = emptyMap(),
        recordTask: Boolean = true,
        operationId: String? = null,
        commandFingerprint: String? = null
    ): AsyncCommandStart {
        val service = connect()
        val id = UUID.randomUUID().toString()
        if (recordTask) {
            CommandTaskStore(java.io.File(context.filesDir, "command-tasks")).create(
                backend = CommandTaskBackend.REMOTE_BRIDGE,
                pid = "bridge:$id",
                logFile = "bridge:$id",
                workDir = cwd.ifBlank { HOME },
                operationId = operationId,
                commandFingerprint = commandFingerprint
            )
        }
        val request = Bundle().apply {
            putString("action", "start"); putString("id", id); putString("command", command); putString("cwd", cwd)
            putBundle("env", Bundle().apply { env.forEach { (k,v) -> putString(k,v) } })
        }
        try { withContext(Dispatchers.IO) { service.tasks(request) } }
        catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { service.tasks(Bundle().apply { putString("action","cancel"); putString("id",id) }) } }
            throw cancelled
        }
        catch (failure: android.os.RemoteException) {
            // Persist this handle in CommandTaskStore even if the start response was lost.
            _status.value = l10n().getString(R.string.remote_bridge_launch_lost_fmt, canonicalTaskId(id))
        }
        catch (failure: Exception) {
            val taskId = canonicalTaskId(id)
            throw AsyncCommandLaunchUncertain("Bridge task $taskId was submitted. Inspect its status with check_command_status(task_id='$taskId') before retrying. " + failure.message)
        }
        return AsyncCommandStart("bridge:$id", "bridge:$id", cwd.ifBlank { HOME }, backend = CommandTaskBackend.REMOTE_BRIDGE)
    }

    suspend fun task(
        id: String,
        action: String = "status",
        stdoutOffset: Long? = null,
        stderrOffset: Long? = null,
        eventOffset: Int? = null
    ): Bundle = withContext(Dispatchers.IO) {
        val rawId = id.removePrefix("bridge:").removePrefix("task-")
        connect().tasks(Bundle().apply {
            putString("action", action)
            putString("id", rawId)
            stdoutOffset?.let { putLong("stdoutOffset", it.coerceAtLeast(0L)) }
            stderrOffset?.let { putLong("stderrOffset", it.coerceAtLeast(0L)) }
            eventOffset?.let { putInt("eventOffset", it.coerceAtLeast(0)) }
        })
    }
    suspend fun execute(command: String, cwd: String, timeoutSeconds: Int, recordTask: Boolean = true): CommandExecResult {
        val started = start(command, cwd, recordTask = recordTask)
        val taskId = canonicalTaskId(started.pid)
        try {
            val end = System.currentTimeMillis() + timeoutSeconds.coerceIn(1,600) * 1000L
            while (true) {
                val result = task(started.pid)
                when (result.getString("state")) {
                    "COMPLETED", "CANCELLED" -> return CommandExecResult(result.getString("stdout").orEmpty(), result.getString("stderr").orEmpty(), result.getInt("exitCode", -1),
                        outputTruncated = result.getBoolean("outputTruncated"))
                    "UNKNOWN", "LOST" -> return CommandExecResult(result.getString("stdout").orEmpty(), result.getString("stderr").orEmpty(), -1,
                        error = "Task $taskId: " + (result.getString("error") ?: result.getString("state")))
                }
                if (System.currentTimeMillis() >= end) {
                    val resultAfterStop = task(started.pid, "cancel")
                    return CommandExecResult(resultAfterStop.getString("stdout").orEmpty(), resultAfterStop.getString("stderr").orEmpty(), 124, timedOut = true)
                }
                delay(100)
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { runCatching { task(started.pid, "cancel") } }
            throw cancelled
        } catch (failure: Exception) {
            return CommandExecResult("", "", -1, error = "Bridge task $taskId outcome is unknown. Inspect it with check_command_status(task_id='$taskId') before retrying. " + failure.message)
        }
    }

    suspend fun sessions(action: String, session: ManagedTermuxSession? = null, keep: Boolean = false): Bundle =
        withContext(Dispatchers.IO) {
            if (action == "open" && TermuxDaemonApi.configured(context)) {
                val name = session?.name ?: error("Session required")
                require(name.matches(Regex("(forgemind-|fm-agent-)[a-f0-9-]{36}")))
                val socketName = connect().info().getString("socket") ?: error("Helper socket unavailable")
                require(socketName.matches(Regex("fm-[a-f0-9]{20}")))
                context.startForegroundService(Intent("com.termux.RUN_COMMAND").apply {
                    setClassName("com.termux", "com.termux.app.RunCommandService")
                    putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/tmux")
                    putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-L", socketName, "attach-session", "-t", "=$name"))
                    putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
                    putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
                    putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
                })
                return@withContext Bundle()
            }
            connect().sessions(Bundle().apply {
            putString("action", action); putString("id", session?.id); putString("name", session?.name); putBoolean("keep", keep)
        }) }
    fun session(bundle: Bundle) = ManagedTermuxSession(bundle.getString("id")!!, bundle.getString("name")!!, bundle.getInt("number"), bundle.getBoolean("keep"))
    @Suppress("DEPRECATION")
    suspend fun listSessions(): List<ManagedTermuxSession> =
        sessions("list").getParcelableArrayList<Bundle>("sessions").orEmpty().map(::session)

    suspend fun files(action: String, path: String, target: String? = null, confirmed: Boolean = false, offset: Int = 0): Bundle =
        withContext(Dispatchers.IO) { connect().files(Bundle().apply {
            putString("action", action); putString("path", path); putString("destination", target)
            putBoolean("userConfirmed", confirmed); putInt("offset", offset)
        }) }
    suspend fun file(path: String, mode: String): ParcelFileDescriptor =
        withContext(Dispatchers.IO) { connect().openFile(path, mode) }

    suspend fun writeFile(path: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val service = connect()
        if (service is TermuxDaemonApi) service.writeFile(path, bytes)
        else ParcelFileDescriptor.AutoCloseOutputStream(service.openFile(path, "wt")).use { it.write(bytes) }
    }

    suspend fun writeStream(path: String, input: java.io.InputStream): Long = withContext(Dispatchers.IO) {
        val service = connect()
        if (service is TermuxDaemonApi) service.writeFileStream(path, input)
        else ParcelFileDescriptor.AutoCloseOutputStream(service.openFile(path, "wt")).use { out ->
            input.copyTo(out, 64 * 1024)
        }
    }

    suspend fun openPty(name: String, env: Map<String,String> = emptyMap()): RemotePty = withContext(Dispatchers.IO) {
        require(name.matches(Regex("(forgemind-|fm-agent-)[a-f0-9-]{36}")))
        val service = connect()
        val lease = Binder()
        val result = service.openPty(Bundle().apply {
            putStringArray("argv", arrayOf("/data/data/com.termux/files/usr/bin/tmux", "attach-session", "-t", "=$name"))
            putString("cwd", HOME); putInt("rows", 24); putInt("columns", 80); putBinder("lease", lease)
            putBundle("env", Bundle().apply { env.forEach { (k,v) -> putString(k,v) } })
        })
        val id = result.getString("id")!!
        @Suppress("DEPRECATION") val descriptor = result.getParcelable<ParcelFileDescriptor>("descriptor")!!
        object : RemotePty {
            private val closed = AtomicBoolean(false)
            private val lifetime = lease
            private val sizes = kotlinx.coroutines.channels.Channel<Pair<Int,Int>>(kotlinx.coroutines.channels.Channel.CONFLATED)
            private val resizeWorker = scope.launch {
                for ((columns,rows) in sizes) if (!closed.get()) runCatching { service.resizePty(id, rows, columns) }
            }
            override fun descriptor() = descriptor
            override fun pid() = result.getInt("pid")
            override fun resize(columns: Int, rows: Int, cellWidth: Int, cellHeight: Int) {
                if (!closed.get()) sizes.trySend(columns to rows)
            }
            override fun waitForExit(): Int {
                var consecutiveErrors = 0
                while (!closed.get()) {
                    val result = runCatching { service.waitForPty(id, 1000) }
                    if (result.isFailure) {
                        if (++consecutiveErrors >= 3) {
                            close()
                            return -1
                        }
                        try { Thread.sleep(250L * consecutiveErrors) } catch (_: InterruptedException) { break }
                        continue
                    }
                    consecutiveErrors = 0
                    val state = result.getOrThrow()
                    if (!state.getBoolean("running")) return state.getInt("exitCode", -1)
                }
                return -1
            }
            override fun close() {
                if (!closed.compareAndSet(false,true)) return
                sizes.close()
                resizeWorker.cancel()
                runCatching { descriptor.close() }
                scope.launch { runCatching { service.closePty(id) } }
            }
        }
    }
}
