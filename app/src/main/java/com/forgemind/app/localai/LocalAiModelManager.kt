package com.forgemind.app.localai

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.llm.cancelCallWithCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Manages on-device Vision & Text LiteRT-LM models:
 * - Downloads public `.litertlm` weights with Range resume & SHA-256 verification into `noBackupFilesDir`.
 * - Imports user-selected `.litertlm` files via Android SAF without broad storage permissions.
 * - Executes local image and text analysis through [LiteRtLmBridge] with GPU->CPU fallback and idle RAM unload.
 */
class LocalAiModelManager(
    private val context: Context,
    private val settingsRepo: SettingsRepository,
    private val editionAccess: com.forgemind.app.license.EditionAccessPolicy = com.forgemind.app.license.EditionAccessPolicy()
) {
    val modelsDir: File = File(context.noBackupFilesDir, "local-ai-models")
    private val runtimeCacheDir: File = File(context.cacheDir, "local-ai-cache")
    private val customRegistryFile: File = File(modelsDir, "custom_models.json")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val httpClient = OkHttpClient.Builder()
        .addNetworkInterceptor(com.forgemind.app.llm.HttpsRedirectPolicy)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val downloadMutex = Mutex()
    private val inferenceMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val openEngineExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ForgeMind-LiteRT-Open").apply { isDaemon = true }
    }
    private val inFlightEngineOpen = AtomicReference<CompletableDeferred<Unit>?>(null)

    @Volatile
    private var activeDownloadJob: Job? = null
    private var idleUnloadJob: Job? = null

    private data class LoadedEngine(
        val modelId: String,
        val modelPath: String,
        val visionEnabled: Boolean,
        val backendPref: LocalAiBackendPref,
        val handle: LiteRtLmBridge.EngineHandle
    )

    private data class ActiveLocalSession(
        val sessionId: String,
        val modelId: String,
        val backend: String,
        val handle: LiteRtLmBridge.ConversationHandle,
        var turnCount: Int = 0,
        val createdAtMs: Long = System.currentTimeMillis(),
        var lastUsedAtMs: Long = System.currentTimeMillis()
    )

    data class ActiveSessionInfo(
        val sessionId: String,
        val modelId: String,
        val backend: String,
        val turnCount: Int
    )

    @Volatile
    private var loadedEngine: LoadedEngine? = null
    private val activeSessions = LinkedHashMap<String, ActiveLocalSession>(8, 0.75f, true)
    @Volatile
    private var activeSessionsSnapshot: List<ActiveSessionInfo> = emptyList()

    private val _state = MutableStateFlow(LocalAiRuntimeState())
    val state: StateFlow<LocalAiRuntimeState> = _state.asStateFlow()

    init {
        refreshState()
    }

    fun allSpecs(): List<LocalAiModelSpec> {
        val builtIns = LocalAiCatalog.BUILTIN_MODELS
        val customRecords = loadCustomModels()
        val knownFiles = HashSet<String>(builtIns.size + customRecords.size).apply {
            builtIns.forEach { add(it.fileName) }
            customRecords.forEach { add(it.fileName) }
        }
        val customSpecs = customRecords.map { rec ->
            LocalAiModelSpec(
                id = rec.id,
                title = rec.title,
                kind = rec.kind,
                supportsVision = rec.kind == LocalAiTaskKind.VISION,
                supportsText = true,
                fileName = rec.fileName,
                downloadUrl = "",
                sizeBytes = rec.sizeBytes,
                sha256 = "",
                minRamGb = 4,
                defaultMaxTokens = 2048,
                summaryEn = "Imported custom .litertlm model (${formatSizeMb(rec.sizeBytes)})",
                summaryRu = "Импортированная пользовательская модель .litertlm (${formatSizeMb(rec.sizeBytes)})",
                isCustom = true
            )
        }
        // Preserve any previously downloaded .litertlm files still on disk after catalog updates
        // so the user can keep using them or delete them cleanly from Settings.
        val legacySpecs = modelsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) && it.name !in knownFiles }
            ?.sortedBy { it.name.lowercase() }
            ?.map { file ->
                val lower = file.name.lowercase()
                val looksVision = lower.contains("vlm") || lower.contains("-vl") || lower.contains("_vl") ||
                    lower.contains("vision") || lower.contains("ocr") || lower.contains("gemma-4") || lower.contains("gemma4")
                val kind = if (looksVision) LocalAiTaskKind.VISION else LocalAiTaskKind.TEXT
                val baseTitle = file.name.removeSuffix(".litertlm")
                val slug = baseTitle.lowercase().replace(Regex("[^a-z0-9._-]+"), "-")
                LocalAiModelSpec(
                    id = "local_$slug",
                    title = "$baseTitle (Local)",
                    kind = kind,
                    supportsVision = looksVision,
                    supportsText = true,
                    fileName = file.name,
                    downloadUrl = "",
                    sizeBytes = file.length(),
                    sha256 = "",
                    minRamGb = 4,
                    defaultMaxTokens = 2048,
                    summaryEn = "Saved local .litertlm model on device (${formatSizeMb(file.length())}).",
                    summaryRu = "Сохранённая локальная модель .litertlm на устройстве (${formatSizeMb(file.length())}).",
                    isCustom = true
                )
            }
            .orEmpty()
        return builtIns + customSpecs + legacySpecs
    }

    fun modelFileFor(spec: LocalAiModelSpec): File = File(modelsDir, spec.fileName)

    fun isInstalled(spec: LocalAiModelSpec): Boolean {
        val file = modelFileFor(spec)
        if (!file.isFile) return false
        return if (spec.isCustom || spec.sizeBytes <= 0L) {
            file.length() > 1024L * 1024L
        } else {
            file.length() == spec.sizeBytes
        }
    }

    fun refreshState(statusOverride: String? = null, errorOverride: String? = null) {
        val cfg = settingsRepo.localAiSettings.value
        val specs = allSpecs()
        val cur = _state.value
        val activeVision = resolveActiveModelId(specs, cfg.activeVisionModelId, requireVision = true)
        val activeText = resolveActiveModelId(specs, cfg.activeTextModelId, requireVision = false)
        var totalBytes = 0L
        val entries = specs.map { spec ->
            val file = modelFileFor(spec)
            val installed = isInstalled(spec)
            val bytes = if (installed) file.length() else 0L
            val partFile = File(modelsDir, "${spec.fileName}.part")
            val partial = if (!installed && partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
            totalBytes += bytes + partial
            LocalAiModelEntryState(
                spec = spec,
                installed = installed,
                installedBytes = bytes,
                isActiveForVision = installed && spec.id == activeVision && spec.supportsVision,
                isActiveForText = installed && spec.id == activeText && spec.supportsText,
                isLoadedInRam = loadedEngine?.modelId == spec.id,
                isDownloading = cur.downloadingModelId == spec.id,
                downloadPercent = if (cur.downloadingModelId == spec.id) cur.downloadPercent else 0,
                partialBytes = partial
            )
        }
        val (totalRam, availRam) = readDeviceMemoryInfo()
        _state.value = cur.copy(
            entries = entries,
            activeVisionModelId = activeVision,
            activeTextModelId = activeText,
            backendPref = cfg.backendPref,
            enforceRamGuard = cfg.enforceRamGuard,
            deviceTotalRamBytes = totalRam,
            deviceAvailableRamBytes = availRam,
            loadedModelId = loadedEngine?.modelId,
            loadedBackend = loadedEngine?.handle?.actualBackend,
            statusText = statusOverride ?: cur.statusText,
            lastError = errorOverride,
            totalStorageBytes = totalBytes
        )
    }

    suspend fun setEnforceRamGuard(enabled: Boolean) {
        val cur = settingsRepo.localAiSettings.value
        if (cur.enforceRamGuard != enabled) {
            settingsRepo.saveLocalAiSettings(cur.copy(enforceRamGuard = enabled))
        }
        refreshState(errorOverride = null)
    }

    fun readDeviceMemoryInfo(): Pair<Long, Long> = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return@runCatching 0L to 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        info.totalMem.coerceAtLeast(0L) to info.availMem.coerceAtLeast(0L)
    }.getOrDefault(0L to 0L)

    suspend fun setActiveModel(modelId: String, kind: LocalAiTaskKind) {
        val spec = allSpecs().firstOrNull { it.id == modelId } ?: return
        if (!isInstalled(spec)) return
        val cur = settingsRepo.localAiSettings.value
        val updated = when (kind) {
            LocalAiTaskKind.VISION -> if (spec.supportsVision) cur.copy(activeVisionModelId = spec.id) else cur
            LocalAiTaskKind.TEXT -> if (spec.supportsText) cur.copy(activeTextModelId = spec.id) else cur
        }
        settingsRepo.saveLocalAiSettings(updated)
        refreshState(errorOverride = null)
    }

    suspend fun setBackendPref(pref: LocalAiBackendPref) {
        val cur = settingsRepo.localAiSettings.value
        if (cur.backendPref != pref) {
            settingsRepo.saveLocalAiSettings(cur.copy(backendPref = pref))
            releaseRuntimeAndWait()
        }
        refreshState(errorOverride = null)
    }

    suspend fun discardPartialDownload(modelId: String) = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            if (_state.value.downloadingModelId == modelId) return@withLock
            val spec = allSpecs().firstOrNull { it.id == modelId } ?: return@withLock
            val part = File(modelsDir, "${spec.fileName}.part")
            if (part.isFile) {
                part.delete()
                refreshState(statusOverride = "Cleared partial download for ${spec.title}", errorOverride = null)
            }
        }
    }

    fun startDownload(modelId: String) {
        val spec = LocalAiCatalog.byId(modelId) ?: return
        if (activeDownloadJob?.isActive == true) return
        activeDownloadJob = scope.launch {
            runCatching { downloadCatalogModel(spec) }
        }
    }

    fun cancelDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
    }

    suspend fun downloadCatalogModel(spec: LocalAiModelSpec): Result<File> = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            runCatching {
                modelsDir.mkdirs()
                val dest = modelFileFor(spec)
                val part = File(modelsDir, "${spec.fileName}.part")

                if (dest.isFile && dest.length() == spec.sizeBytes && (spec.sha256.isBlank() || sha256File(dest).equals(spec.sha256, ignoreCase = true))) {
                    autoSelectIfEmpty(spec)
                    refreshState(statusOverride = "${spec.title}: verified", errorOverride = null)
                    return@runCatching dest
                }

                _state.value = _state.value.copy(
                    downloadingModelId = spec.id,
                    downloadPercent = 0,
                    downloadedBytes = part.takeIf { it.isFile }?.length() ?: 0L,
                    totalDownloadBytes = spec.sizeBytes,
                    busy = true,
                    statusText = "Downloading ${spec.title}...",
                    lastError = null
                )
                refreshState()

                var existingBytes = if (part.isFile) part.length() else 0L
                if (spec.sizeBytes > 0L && existingBytes > spec.sizeBytes) {
                    part.delete()
                    existingBytes = 0L
                }
                val alreadyFullPart = spec.sizeBytes > 0L && existingBytes == spec.sizeBytes
                if (!alreadyFullPart) {
                    val remainingNeeded = (spec.sizeBytes - existingBytes).coerceAtLeast(0L)
                    val usableBytes = modelsDir.usableSpace
                    val safetyMargin = 256L * 1024L * 1024L
                    if (remainingNeeded > 0L && usableBytes > 0L && usableBytes < remainingNeeded + safetyMargin) {
                        error(
                            "Not enough free storage for ${spec.title}: need ${formatSizeMb(remainingNeeded + safetyMargin)}, available ${formatSizeMb(usableBytes)}"
                        )
                    }

                    val reqBuilder = Request.Builder()
                        .url(spec.downloadUrl)
                        .header("User-Agent", "ForgeMind-Android/1.0")
                    if (existingBytes > 0L) {
                        reqBuilder.header("Range", "bytes=$existingBytes-")
                    }

                    val call = httpClient.newCall(reqBuilder.build())
                    val cancelHook = cancelCallWithCoroutine(call)
                    try {
                        call.execute().use { resp ->
                            if (resp.code == 416) {
                                part.delete()
                                error("HTTP 416 (invalid resume range) for ${spec.title}; partial file cleared, retry download")
                            }
                            if (!resp.isSuccessful && resp.code != 206) {
                                error("HTTP ${resp.code} while downloading ${spec.title}")
                            }
                            val appendMode = resp.code == 206 && existingBytes > 0L
                            if (!appendMode && existingBytes > 0L) {
                                part.delete()
                                existingBytes = 0L
                            }
                            val body = resp.body ?: error("Empty HTTP body")
                            val expectedTotal = if (spec.sizeBytes > 0L) {
                                spec.sizeBytes
                            } else {
                                val contentLen = body.contentLength()
                                if (contentLen > 0L) existingBytes + contentLen else 0L
                            }

                            var exceededSize = false
                            body.byteStream().use { input ->
                                FileOutputStream(part, appendMode).use { output ->
                                    val buf = ByteArray(512 * 1024)
                                    var written = existingBytes
                                    var lastUiEmitMs = 0L
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        written += n
                                        if (spec.sizeBytes > 0L && written > spec.sizeBytes + 4096L) {
                                            exceededSize = true
                                            break
                                        }
                                        output.write(buf, 0, n)
                                        val now = System.currentTimeMillis()
                                        if (now - lastUiEmitMs >= 250L || (expectedTotal > 0L && written >= expectedTotal)) {
                                            lastUiEmitMs = now
                                            val pct = if (expectedTotal > 0L) {
                                                ((written * 100L) / expectedTotal).toInt().coerceIn(0, 99)
                                            } else 0
                                            _state.value = _state.value.copy(
                                                downloadingModelId = spec.id,
                                                downloadPercent = pct,
                                                downloadedBytes = written,
                                                totalDownloadBytes = expectedTotal,
                                                statusText = "${spec.title}: $pct% (${formatSizeMb(written)} / ${formatSizeMb(expectedTotal)})"
                                            )
                                        }
                                    }
                                    output.flush()
                                }
                            }
                            if (exceededSize) {
                                part.delete()
                                error("Downloaded file exceeded expected model size; partial file cleared")
                            }
                        }
                    } finally {
                        cancelHook.dispose()
                    }
                }

                if (spec.sizeBytes > 0L && part.length() != spec.sizeBytes) {
                    error("Incomplete download (${part.length()} / ${spec.sizeBytes} bytes)")
                }
                if (spec.sha256.isNotBlank()) {
                    _state.value = _state.value.copy(
                        downloadPercent = 99,
                        statusText = "Verifying SHA-256: ${spec.title}..."
                    )
                    val digest = sha256File(part)
                    if (!digest.equals(spec.sha256, ignoreCase = true)) {
                        part.delete()
                        error("SHA-256 mismatch for ${spec.fileName}; corrupted file removed")
                    }
                }

                java.nio.file.Files.move(
                    part.toPath(),
                    dest.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
                autoSelectIfEmpty(spec)
                dest
            }.onSuccess {
                _state.value = _state.value.copy(
                    downloadingModelId = null,
                    downloadPercent = 100,
                    downloadedBytes = 0L,
                    totalDownloadBytes = 0L,
                    busy = false
                )
                refreshState(statusOverride = "${spec.title} ready", errorOverride = null)
            }.onFailure { err ->
                _state.value = _state.value.copy(
                    downloadingModelId = null,
                    downloadPercent = 0,
                    downloadedBytes = 0L,
                    totalDownloadBytes = 0L,
                    busy = false
                )
                val msg = if (err is CancellationException) "Download cancelled" else (err.message ?: err::class.java.simpleName)
                refreshState(statusOverride = msg, errorOverride = if (err is CancellationException) null else msg)
                if (err is CancellationException) throw err
            }
        }
    }

    suspend fun importCustomModelFromUri(uri: Uri, kind: LocalAiTaskKind): Result<LocalAiModelSpec> = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            runCatching {
                modelsDir.mkdirs()
                val displayName = resolveDisplayName(uri) ?: "custom_${System.currentTimeMillis()}.litertlm"
                require(displayName.endsWith(".litertlm", ignoreCase = true)) {
                    "Unsupported file '$displayName'. Please select a .litertlm model file."
                }
                val id = "custom_${kind.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"
                val safeFileName = "${id}.litertlm"
                val dest = File(modelsDir, safeFileName)
                val part = File(modelsDir, "${safeFileName}.part")

                _state.value = _state.value.copy(
                    downloadingModelId = id,
                    downloadPercent = 0,
                    busy = true,
                    statusText = "Importing $displayName...",
                    lastError = null
                )

                val resolver = context.contentResolver
                val expectedSize = resolveFileSize(uri)
                val usableBytes = modelsDir.usableSpace
                val safetyMargin = 128L * 1024L * 1024L
                if (expectedSize > 0L && usableBytes > 0L && usableBytes < expectedSize + safetyMargin) {
                    error(
                        "Not enough free storage to import $displayName: need ${formatSizeMb(expectedSize + safetyMargin)}, available ${formatSizeMb(usableBytes)}"
                    )
                }
                var totalWritten = 0L
                try {
                    resolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(part).use { out ->
                            val buf = ByteArray(128 * 1024)
                            var lastEmit = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                totalWritten += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 250L) {
                                    lastEmit = now
                                    val pct = if (expectedSize > 0L) ((totalWritten * 100L) / expectedSize).toInt().coerceIn(0, 99) else 50
                                    _state.value = _state.value.copy(
                                        downloadPercent = pct,
                                        downloadedBytes = totalWritten,
                                        totalDownloadBytes = expectedSize,
                                        statusText = "Importing $displayName (${formatSizeMb(totalWritten)})..."
                                    )
                                }
                            }
                            out.flush()
                        }
                    } ?: error("Cannot read selected file")
                    require(totalWritten >= 1024L * 1024L) { "Model file is too small (${totalWritten} bytes)" }
                    java.nio.file.Files.move(part.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    part.delete()
                }

                val title = displayName.removeSuffix(".litertlm").replace('_', ' ').trim().ifBlank { id }
                val rec = CustomLocalAiModelRecord(
                    id = id,
                    title = title,
                    kind = kind,
                    fileName = safeFileName,
                    sizeBytes = totalWritten
                )
                saveCustomModels(loadCustomModels() + rec)
                val spec = allSpecs().first { it.id == id }
                autoSelectIfEmpty(spec, forceSelect = true)
                spec
            }.onSuccess { spec ->
                _state.value = _state.value.copy(downloadingModelId = null, downloadPercent = 100, busy = false)
                refreshState(statusOverride = "Imported ${spec.title}", errorOverride = null)
            }.onFailure { err ->
                _state.value = _state.value.copy(downloadingModelId = null, downloadPercent = 0, busy = false)
                val msg = if (err is CancellationException) "Import cancelled" else (err.message ?: err::class.java.simpleName)
                refreshState(statusOverride = msg, errorOverride = if (err is CancellationException) null else msg)
                if (err is CancellationException) throw err
            }
        }
    }

    suspend fun deleteModel(modelId: String) = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            inferenceMutex.withLock {
                if (loadedEngine?.modelId == modelId) {
                    closeLoadedEngineLocked()
                }
            }
            val spec = allSpecs().firstOrNull { it.id == modelId } ?: return@withLock
            modelFileFor(spec).delete()
            File(modelsDir, "${spec.fileName}.part").delete()
            if (spec.isCustom) {
                saveCustomModels(loadCustomModels().filterNot { it.id == modelId })
            }
            val cur = settingsRepo.localAiSettings.value
            val updated = cur.copy(
                activeVisionModelId = if (cur.activeVisionModelId == modelId) "" else cur.activeVisionModelId,
                activeTextModelId = if (cur.activeTextModelId == modelId) "" else cur.activeTextModelId
            )
            if (updated != cur) {
                settingsRepo.saveLocalAiSettings(updated)
            }
            refreshState(statusOverride = "Removed ${spec.title}", errorOverride = null)
        }
    }

    fun releaseRuntime() {
        scope.launch {
            releaseRuntimeAndWait()
        }
    }

    suspend fun releaseRuntimeAndWait() {
        inferenceMutex.withLock {
            closeLoadedEngineLocked()
        }
        refreshState(statusOverride = "Local AI unloaded from RAM", errorOverride = null)
    }

    fun cancelActiveInference() {
        loadedEngine?.handle?.cancelActive()
    }

    private suspend fun <T> runCancellableNative(engine: LoadedEngine, block: () -> T): T {
        val hook = coroutineContext[Job]?.invokeOnCompletion {
            engine.handle.cancelActive()
        }
        return try {
            block()
        } finally {
            hook?.dispose()
        }
    }

    suspend fun analyzeImage(
        imageBytes: ByteArray? = null,
        imageFilePath: String? = null,
        prompt: String,
        systemPrompt: String? = null,
        maxOutputTokens: Int = 512,
        temperature: Double = 0.0,
        preferredModelId: String? = null,
        cropBox: String? = null,
        maxEdge: Int = DEFAULT_VLM_IMAGE_EDGE,
        sessionId: String? = null,
        resetSession: Boolean = false
    ): LocalAiInferenceResult = withContext(Dispatchers.Default) {
        val started = System.currentTimeMillis()
        val cleanSession = normalizeSessionId(sessionId)
        val existingSessionModel = if (cleanSession != null && !resetSession) {
            findActiveSessionModelId(cleanSession)
        } else null
        val hasImageInput = (imageBytes != null && imageBytes.isNotEmpty()) || !imageFilePath.isNullOrBlank()

        if (!hasImageInput) {
            if (cleanSession == null || resetSession || existingSessionModel == null) {
                return@withContext LocalAiInferenceResult(
                    ok = false,
                    text = "",
                    modelId = "",
                    modelTitle = "",
                    backend = "NONE",
                    durationMs = 0L,
                    error = if (cleanSession != null && !resetSession) {
                        "Local AI session '$cleanSession' is not active in RAM (unloaded or not created yet). Pass an image path/image_base64 to start it."
                    } else {
                        "Either path or image_base64 is required (or pass an active session_id for a follow-up question)."
                    }
                )
            }
        }

        val spec = resolveSpecForInference(
            requireVision = hasImageInput,
            preferredModelId = preferredModelId ?: existingSessionModel
        ) ?: return@withContext LocalAiInferenceResult(
            ok = false,
            text = "",
            modelId = "",
            modelTitle = "",
            backend = "NONE",
            durationMs = 0L,
            error = "No local Vision model installed. Install a Vision+Text model in Settings -> Local AI Models."
        )

        val effectiveMaxEdge = maxEdge.coerceIn(MIN_VLM_IMAGE_EDGE, MAX_VLM_IMAGE_EDGE_CAP)
        val prepared = if (hasImageInput) {
            try {
                prepareImageForVlm(imageBytes, imageFilePath, cropBox, effectiveMaxEdge)
            } catch (e: Exception) {
                return@withContext LocalAiInferenceResult(
                    ok = false,
                    text = "",
                    modelId = spec.id,
                    modelTitle = spec.title,
                    backend = "NONE",
                    durationMs = System.currentTimeMillis() - started,
                    error = "Image preparation failed: ${e.message}"
                )
            }
        } else null

        val cleanPrompt = prompt.trim().ifBlank { "Describe this image accurately, including any visible text." }
        val sys = systemPrompt?.trim()?.takeIf { it.isNotBlank() } ?: DEFAULT_VISION_SYSTEM_PROMPT

        val res = runInferenceWithEngine(
            spec = spec,
            enableVision = hasImageInput || (loadedEngine?.modelId == spec.id && loadedEngine?.visionEnabled == true),
            systemPrompt = sys,
            userPrompt = cleanPrompt,
            imageBytes = prepared?.encodedBytes,
            maxOutputTokens = maxOutputTokens,
            temperature = temperature,
            startedMs = started,
            sessionId = cleanSession,
            resetSession = resetSession
        )
        res.copy(
            imageWidth = prepared?.sourceWidth ?: 0,
            imageHeight = prepared?.sourceHeight ?: 0,
            imageBytes = prepared?.sourceSizeBytes ?: 0L,
            imageSha256 = prepared?.sourceSha256.orEmpty(),
            maxEdgeUsed = if (prepared != null) effectiveMaxEdge else 0
        )
    }

    suspend fun analyzeImages(
        items: List<LocalAiBatchItemInput>,
        sharedPrompt: String,
        mode: String = "per_image",
        systemPrompt: String? = null,
        maxEdge: Int? = null,
        maxOutputTokens: Int? = null,
        temperature: Double = 0.0,
        preferredModelId: String? = null,
        continueOnError: Boolean = true,
        sessionId: String? = null,
        resetSession: Boolean = false
    ): LocalAiBatchResult = withContext(Dispatchers.Default) {
        editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.IMAGE_BATCH, 0, items.size)
        val started = System.currentTimeMillis()
        val normalizedMode = when (mode.trim().lowercase()) {
            "compare", "compare_grid", "grid" -> "compare_grid"
            else -> "per_image"
        }
        val effectiveMaxEdge = (
            maxEdge ?: if (normalizedMode == "compare_grid") DEFAULT_VLM_IMAGE_EDGE else DEFAULT_BATCH_VLM_IMAGE_EDGE
            ).coerceIn(MIN_VLM_IMAGE_EDGE, MAX_VLM_IMAGE_EDGE_CAP)
        val effectiveMaxTokens = (
            maxOutputTokens ?: if (normalizedMode == "compare_grid") 768 else 320
            ).coerceIn(64, 2048)

        if (items.isEmpty()) {
            return@withContext LocalAiBatchResult(
                ok = false,
                mode = normalizedMode,
                modelId = "",
                modelTitle = "",
                backend = "NONE",
                totalDurationMs = 0L,
                maxEdge = effectiveMaxEdge,
                totalCount = 0,
                succeededCount = 0,
                failedCount = 0,
                error = "At least one image path is required."
            )
        }
        if (normalizedMode == "compare_grid" && (items.size < 2 || items.size > MAX_COMPARE_GRID_IMAGES)) {
            return@withContext LocalAiBatchResult(
                ok = false,
                mode = normalizedMode,
                modelId = "",
                modelTitle = "",
                backend = "NONE",
                totalDurationMs = 0L,
                maxEdge = effectiveMaxEdge,
                totalCount = items.size,
                succeededCount = 0,
                failedCount = items.size,
                error = "mode='compare_grid' requires between 2 and $MAX_COMPARE_GRID_IMAGES images (got ${items.size}). Use mode='per_image' for 1..$MAX_BATCH_IMAGES images."
            )
        }
        if (items.size > MAX_BATCH_IMAGES) {
            return@withContext LocalAiBatchResult(
                ok = false,
                mode = normalizedMode,
                modelId = "",
                modelTitle = "",
                backend = "NONE",
                totalDurationMs = 0L,
                maxEdge = effectiveMaxEdge,
                totalCount = items.size,
                succeededCount = 0,
                failedCount = items.size,
                error = "Too many images (${items.size}). Maximum is $MAX_BATCH_IMAGES images per batch."
            )
        }

        val spec = resolveSpecForInference(requireVision = true, preferredModelId = preferredModelId)
            ?: return@withContext LocalAiBatchResult(
                ok = false,
                mode = normalizedMode,
                modelId = "",
                modelTitle = "",
                backend = "NONE",
                totalDurationMs = 0L,
                maxEdge = effectiveMaxEdge,
                totalCount = items.size,
                succeededCount = 0,
                failedCount = items.size,
                error = "No local Vision model installed. Install a Vision+Text model in Settings -> Local AI Models."
            )

        val cleanSharedPrompt = sharedPrompt.trim().ifBlank {
            if (normalizedMode == "compare_grid") {
                "Compare these numbered images (#1..#${items.size}): describe each frame briefly, highlight key differences, and state which frame best matches the goal."
            } else {
                "Describe what is visible in this image concisely: subject, pose/composition, lighting, key objects, and any text."
            }
        }
        val sys = systemPrompt?.trim()?.takeIf { it.isNotBlank() } ?: DEFAULT_VISION_SYSTEM_PROMPT

        if (normalizedMode == "compare_grid") {
            val grid = try {
                buildContactSheetGrid(items, effectiveMaxEdge)
            } catch (e: Exception) {
                return@withContext LocalAiBatchResult(
                    ok = false,
                    mode = normalizedMode,
                    modelId = spec.id,
                    modelTitle = spec.title,
                    backend = "NONE",
                    totalDurationMs = System.currentTimeMillis() - started,
                    maxEdge = effectiveMaxEdge,
                    totalCount = items.size,
                    succeededCount = 0,
                    failedCount = items.size,
                    error = "Failed to build comparison contact sheet: ${e.message}"
                )
            }
            val legend = items.mapIndexed { idx, item ->
                val hint = item.prompt?.trim()?.takeIf { it.isNotEmpty() }?.let { " — $it" }.orEmpty()
                "#${idx + 1}: ${item.path.substringAfterLast('/')}$hint"
            }.joinToString("\n")
            val fullPrompt = "This image is a numbered contact sheet containing ${items.size} frames labeled #1..#${items.size} in their top-left corners:\n$legend\n\n$cleanSharedPrompt"
            val res = runInferenceWithEngine(
                spec = spec,
                enableVision = true,
                systemPrompt = sys,
                userPrompt = fullPrompt,
                imageBytes = grid.gridJpegBytes,
                maxOutputTokens = effectiveMaxTokens,
                temperature = temperature,
                startedMs = started,
                sessionId = normalizeSessionId(sessionId),
                resetSession = resetSession
            )
            val metaItems = grid.itemInfos.mapIndexed { idx, info ->
                LocalAiBatchItemResult(
                    index = idx,
                    path = items[idx].path,
                    ok = res.ok,
                    durationMs = 0L,
                    imageWidth = info.sourceWidth,
                    imageHeight = info.sourceHeight,
                    imageBytes = info.sourceSizeBytes,
                    imageSha256 = info.sourceSha256,
                    error = if (res.ok) null else res.error
                )
            }
            return@withContext LocalAiBatchResult(
                ok = res.ok,
                mode = normalizedMode,
                modelId = res.modelId,
                modelTitle = res.modelTitle,
                backend = res.backend,
                totalDurationMs = System.currentTimeMillis() - started,
                maxEdge = effectiveMaxEdge,
                totalCount = items.size,
                succeededCount = if (res.ok) items.size else 0,
                failedCount = if (res.ok) 0 else items.size,
                results = metaItems,
                comparisonText = if (res.ok) res.text else null,
                sessionId = res.sessionId,
                turnCount = res.turnCount,
                error = res.error
            )
        }

        // mode == "per_image": keep the engine loaded hot in RAM across all items, fresh Conversation per image
        inferenceMutex.withLock {
            idleUnloadJob?.cancel()
            idleUnloadJob = null
            _state.value = _state.value.copy(busy = true, lastError = null, statusText = "Batch vision (0/${items.size})...")
            val results = mutableListOf<LocalAiBatchItemResult>()
            var activeBackend = "NONE"
            try {
                val (loaded, blockedErr) = ensureEngineLocked(spec = spec, enableVision = true, startedMs = started)
                if (blockedErr != null || loaded == null) {
                    val errMsg = blockedErr?.error ?: "Failed to load local Vision model."
                    return@withLock LocalAiBatchResult(
                        ok = false,
                        mode = normalizedMode,
                        modelId = spec.id,
                        modelTitle = spec.title,
                        backend = blockedErr?.backend ?: "ERROR",
                        totalDurationMs = System.currentTimeMillis() - started,
                        maxEdge = effectiveMaxEdge,
                        totalCount = items.size,
                        succeededCount = 0,
                        failedCount = items.size,
                        error = errMsg
                    )
                }
                var active: LoadedEngine = loaded
                activeBackend = active.handle.actualBackend

                for ((index, item) in items.withIndex()) {
                    coroutineContext.ensureActive()
                    val itemStart = System.currentTimeMillis()
                    _state.value = _state.value.copy(
                        loadedModelId = active.modelId,
                        loadedBackend = active.handle.actualBackend,
                        statusText = "Batch vision ${index + 1}/${items.size} (${active.handle.actualBackend})..."
                    )
                    val prepared = try {
                        prepareImageForVlm(item.imageBytes, item.imageFilePath, item.cropBox, effectiveMaxEdge)
                    } catch (e: Exception) {
                        results += LocalAiBatchItemResult(
                            index = index,
                            path = item.path,
                            ok = false,
                            durationMs = System.currentTimeMillis() - itemStart,
                            error = "Image preparation failed: ${e.message}"
                        )
                        if (!continueOnError) break
                        continue
                    }
                    val itemPrompt = item.prompt?.trim()?.takeIf { it.isNotEmpty() } ?: cleanSharedPrompt
                    try {
                        var reply: String
                        while (true) {
                            try {
                                reply = runCancellableNative(active) {
                                    active.handle.runPrompt(
                                        sys,
                                        itemPrompt,
                                        prepared.encodedBytes,
                                        null,
                                        effectiveMaxTokens,
                                        temperature.coerceIn(0.0, 1.5)
                                    )
                                }
                                break
                            } catch (gpuRunErr: Throwable) {
                                coroutineContext.ensureActive()
                                if (gpuRunErr is CancellationException || !active.handle.actualBackend.startsWith("GPU")) {
                                    throw gpuRunErr
                                }
                                active = fallbackEngineAfterGpuErrorLocked(spec, enableVision = true, previousBackend = active.handle.actualBackend)
                                activeBackend = active.handle.actualBackend
                            }
                        }
                        results += LocalAiBatchItemResult(
                            index = index,
                            path = item.path,
                            ok = true,
                            analysis = reply,
                            durationMs = System.currentTimeMillis() - itemStart,
                            imageWidth = prepared.sourceWidth,
                            imageHeight = prepared.sourceHeight,
                            imageBytes = prepared.sourceSizeBytes,
                            imageSha256 = prepared.sourceSha256
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        results += LocalAiBatchItemResult(
                            index = index,
                            path = item.path,
                            ok = false,
                            durationMs = System.currentTimeMillis() - itemStart,
                            error = err.message ?: err::class.java.simpleName,
                            imageWidth = prepared.sourceWidth,
                            imageHeight = prepared.sourceHeight,
                            imageBytes = prepared.sourceSizeBytes,
                            imageSha256 = prepared.sourceSha256
                        )
                        if (!continueOnError) break
                    }
                }

                scheduleIdleUnloadLocked()
                val elapsed = System.currentTimeMillis() - started
                val succeeded = results.count { it.ok }
                val failed = items.size - succeeded
                _state.value = _state.value.copy(busy = false)
                refreshState(
                    statusOverride = "Batch vision $succeeded/${items.size} ($activeBackend) • ${elapsed} ms",
                    errorOverride = null
                )
                LocalAiBatchResult(
                    ok = succeeded > 0,
                    mode = normalizedMode,
                    modelId = spec.id,
                    modelTitle = spec.title,
                    backend = activeBackend,
                    totalDurationMs = elapsed,
                    maxEdge = effectiveMaxEdge,
                    totalCount = items.size,
                    succeededCount = succeeded,
                    failedCount = failed,
                    results = results,
                    error = if (succeeded == 0) results.firstOrNull { !it.ok }?.error ?: "All batch items failed" else null
                )
            } catch (cancelled: CancellationException) {
                _state.value = _state.value.copy(busy = false)
                refreshState(statusOverride = "Batch vision cancelled", errorOverride = null)
                throw cancelled
            } catch (err: Throwable) {
                closeLoadedEngineLocked()
                if (isOomOrCacheFailure(err)) {
                    clearRuntimeCacheLocked()
                }
                val msg = formatLocalAiError(spec.title, err)
                _state.value = _state.value.copy(busy = false)
                refreshState(statusOverride = "Error: $msg", errorOverride = msg)
                LocalAiBatchResult(
                    ok = false,
                    mode = normalizedMode,
                    modelId = spec.id,
                    modelTitle = spec.title,
                    backend = "ERROR",
                    totalDurationMs = System.currentTimeMillis() - started,
                    maxEdge = effectiveMaxEdge,
                    totalCount = items.size,
                    succeededCount = results.count { it.ok },
                    failedCount = items.size - results.count { it.ok },
                    results = results,
                    error = msg
                )
            }
        }
    }

    suspend fun analyzeText(
        text: String,
        instruction: String,
        systemPrompt: String? = null,
        maxOutputTokens: Int = 768,
        temperature: Double = 0.1,
        preferredModelId: String? = null,
        sessionId: String? = null,
        resetSession: Boolean = false
    ): LocalAiInferenceResult = withContext(Dispatchers.Default) {
        val started = System.currentTimeMillis()
        val cleanSession = normalizeSessionId(sessionId)
        val existingSessionModel = if (cleanSession != null && !resetSession && preferredModelId.isNullOrBlank()) {
            findActiveSessionModelId(cleanSession)
        } else null

        val spec = resolveSpecForInference(
            requireVision = false,
            preferredModelId = preferredModelId ?: existingSessionModel
        ) ?: return@withContext LocalAiInferenceResult(
            ok = false,
            text = "",
            modelId = "",
            modelTitle = "",
            backend = "NONE",
            durationMs = 0L,
            error = "No local Text or Vision+Text model installed. Install a local model in Settings -> Local AI Models."
        )

        val cleanInstr = instruction.trim().ifBlank { "Analyze and summarize the following text clearly." }
        val boundedText = if (text.length > MAX_TEXT_INPUT_CHARS) {
            text.take(MAX_TEXT_INPUT_CHARS) + "\n...[truncated]"
        } else {
            text
        }
        val combinedPrompt = if (boundedText.isBlank()) {
            cleanInstr
        } else {
            "$cleanInstr\n\n---\n$boundedText"
        }
        val sys = systemPrompt?.trim()?.takeIf { it.isNotBlank() }
            ?: "You are an accurate local on-device text analyst. Follow the user's analysis instruction precisely."

        runInferenceWithEngine(
            spec = spec,
            enableVision = spec.supportsVision && loadedEngine?.modelId == spec.id && loadedEngine?.visionEnabled == true,
            systemPrompt = sys,
            userPrompt = combinedPrompt,
            imageBytes = null,
            maxOutputTokens = maxOutputTokens,
            temperature = temperature,
            startedMs = started,
            sessionId = cleanSession,
            resetSession = resetSession
        )
    }

    suspend fun closeSession(sessionId: String): Boolean = inferenceMutex.withLock {
        val clean = normalizeSessionId(sessionId) ?: return@withLock false
        val removed = activeSessions.remove(clean) ?: return@withLock false
        runCatching { removed.handle.close() }
        publishSessionsSnapshotLocked()
        true
    }

    /**
     * OpenAI-compatible `/v1/chat/completions` runner supporting both plain text messages
     * and multimodal `content` arrays containing `text` and `image_url` (`data:image/...;base64,...`).
     */
    suspend fun runOpenAiChatCompletion(
        messages: JsonArray,
        requestedModel: String? = null,
        maxTokens: Int = 768,
        temperature: Double = 0.2
    ): LocalAiInferenceResult {
        val systemParts = mutableListOf<String>()
        val conversationLines = mutableListOf<String>()
        var extractedImageBytes: ByteArray? = null
        var extractedImagePath: String? = null

        for (el in messages) {
            val msgObj = el as? JsonObject ?: continue
            val role = msgObj["role"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val contentEl = msgObj["content"]
            val textBuf = StringBuilder()

            when (contentEl) {
                is JsonPrimitive -> {
                    textBuf.append(contentEl.contentOrNull.orEmpty())
                }
                is JsonArray -> {
                    for (part in contentEl) {
                        val pObj = part as? JsonObject ?: continue
                        val pType = pObj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        when (pType) {
                            "text", "input_text" -> {
                                val t = pObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (t.isNotBlank()) {
                                    if (textBuf.isNotEmpty()) textBuf.append('\n')
                                    textBuf.append(t)
                                }
                            }
                            "image_url", "input_image" -> {
                                val rawUrl = when (val iu = pObj["image_url"]) {
                                    is JsonObject -> iu["url"]?.jsonPrimitive?.contentOrNull
                                    is JsonPrimitive -> iu.contentOrNull
                                    else -> pObj["url"]?.jsonPrimitive?.contentOrNull
                                }.orEmpty().trim()
                                if (rawUrl.startsWith("data:", ignoreCase = true) && rawUrl.contains("base64,", ignoreCase = true)) {
                                    val b64 = rawUrl.substringAfter("base64,").trim()
                                    extractedImageBytes = runCatching { Base64.getMimeDecoder().decode(b64) }.getOrNull()
                                } else if (rawUrl.startsWith("file://")) {
                                    extractedImagePath = rawUrl.removePrefix("file://")
                                }
                            }
                        }
                    }
                }
                else -> Unit
            }

            val lineText = textBuf.toString().trim()
            if (lineText.isEmpty()) continue
            when (role) {
                "system", "developer" -> systemParts += lineText
                "assistant" -> conversationLines += "Assistant: $lineText"
                else -> conversationLines += if (messages.size <= 2) lineText else "User: $lineText"
            }
        }

        val systemPrompt = systemParts.joinToString("\n").ifBlank { null }
        val userPrompt = conversationLines.joinToString("\n\n").ifBlank { "Analyze the input." }
        val modelHint = requestedModel?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("local-vision", true) && !it.equals("local-text", true) && !it.equals("auto", true)
        }

        return if (extractedImageBytes != null || extractedImagePath != null) {
            analyzeImage(
                imageBytes = extractedImageBytes,
                imageFilePath = extractedImagePath,
                prompt = userPrompt,
                systemPrompt = systemPrompt,
                maxOutputTokens = maxTokens,
                temperature = temperature,
                preferredModelId = modelHint
            )
        } else {
            analyzeText(
                text = "",
                instruction = userPrompt,
                systemPrompt = systemPrompt,
                maxOutputTokens = maxTokens,
                temperature = temperature,
                preferredModelId = modelHint
            )
        }
    }

    fun buildStatusJson(endpointBaseUrl: String? = null): JsonObject {
        refreshState()
        val st = _state.value
        val activeVision = st.entries.firstOrNull { it.isActiveForVision }
            ?: st.entries.firstOrNull { it.installed && it.spec.supportsVision }
        val activeText = st.entries.firstOrNull { it.isActiveForText }
            ?: st.entries.firstOrNull { it.installed && it.spec.supportsText }

        return buildJsonObject {
            put("ok", JsonPrimitive(true))
            put("engine", JsonPrimitive("Google LiteRT-LM 0.19.1 (on-device)"))
            put("vision_ready", JsonPrimitive(activeVision != null))
            put("text_ready", JsonPrimitive(activeText != null))
            put("active_vision_model", JsonPrimitive(activeVision?.spec?.id.orEmpty()))
            put("active_text_model", JsonPrimitive(activeText?.spec?.id.orEmpty()))
            put("backend_pref", JsonPrimitive(st.backendPref.name))
            put("enforce_ram_guard", JsonPrimitive(st.enforceRamGuard))
            put("device_total_ram_bytes", JsonPrimitive(st.deviceTotalRamBytes))
            put("device_available_ram_bytes", JsonPrimitive(st.deviceAvailableRamBytes))
            put("loaded_in_ram_model", JsonPrimitive(st.loadedModelId.orEmpty()))
            put("loaded_in_ram_backend", JsonPrimitive(st.loadedBackend.orEmpty()))
            put("total_storage_bytes", JsonPrimitive(st.totalStorageBytes))
            if (!endpointBaseUrl.isNullOrBlank()) {
                put("endpoints", buildJsonObject {
                    put("status", JsonPrimitive("$endpointBaseUrl/api/local-ai/status"))
                    put("analyze_image", JsonPrimitive("$endpointBaseUrl/api/local-ai/analyze-image"))
                    put("analyze_images", JsonPrimitive("$endpointBaseUrl/api/local-ai/analyze-images"))
                    put("analyze_text", JsonPrimitive("$endpointBaseUrl/api/local-ai/analyze-text"))
                    put("openai_chat_completions", JsonPrimitive("$endpointBaseUrl/v1/chat/completions"))
                    put("openai_models", JsonPrimitive("$endpointBaseUrl/v1/models"))
                })
            }
            val sessions = activeSessionsSnapshot
            put("active_sessions", buildJsonArray {
                sessions.forEach { s ->
                    add(buildJsonObject {
                        put("session_id", JsonPrimitive(s.sessionId))
                        put("model_id", JsonPrimitive(s.modelId))
                        put("backend", JsonPrimitive(s.backend))
                        put("turn_count", JsonPrimitive(s.turnCount))
                    })
                }
            })
            put("installed_models", buildJsonArray {
                st.entries.filter { it.installed }.forEach { entry ->
                    add(buildJsonObject {
                        put("id", JsonPrimitive(entry.spec.id))
                        put("title", JsonPrimitive(entry.spec.title))
                        put("kind", JsonPrimitive(entry.spec.kind.name))
                        put("supports_vision", JsonPrimitive(entry.spec.supportsVision))
                        put("supports_text", JsonPrimitive(entry.spec.supportsText))
                        put("size_bytes", JsonPrimitive(entry.installedBytes))
                        put("active_vision", JsonPrimitive(entry.isActiveForVision))
                        put("active_text", JsonPrimitive(entry.isActiveForText))
                    })
                }
            })
        }
    }

    private suspend fun openEngineCancellable(
        modelPath: String,
        preferGpu: Boolean,
        enableVision: Boolean,
        preferCpuVision: Boolean,
        maxEngineTokens: Int,
        cacheDir: String
    ): LiteRtLmBridge.EngineHandle {
        coroutineContext.ensureActive()
        val previous = inFlightEngineOpen.get()
        if (previous != null && !previous.isCompleted) {
            val finished = withTimeoutOrNull(PREVIOUS_ENGINE_OPEN_WAIT_MS) {
                previous.await()
                true
            } ?: false
            if (!finished) {
                error("Previous local AI model initialization is still unwinding in background. Wait a moment or unload Local AI in Settings.")
            }
        }
        coroutineContext.ensureActive()
        val doneSignal = CompletableDeferred<Unit>()
        val resultDeferred = CompletableDeferred<LiteRtLmBridge.EngineHandle>()
        val discarded = AtomicBoolean(false)
        inFlightEngineOpen.set(doneSignal)
        try {
            openEngineExecutor.execute {
                try {
                    val handle = LiteRtLmBridge.openEngine(
                        modelPath,
                        preferGpu,
                        enableVision,
                        preferCpuVision,
                        maxEngineTokens,
                        cacheDir
                    )
                    if (discarded.get() || !resultDeferred.complete(handle)) {
                        runCatching { handle.close() }
                    }
                } catch (err: Throwable) {
                    if (isOomOrCacheFailure(err)) {
                        runCatching { LiteRtLmBridge.clearCacheFiles(cacheDir) }
                    }
                    resultDeferred.completeExceptionally(err)
                } finally {
                    doneSignal.complete(Unit)
                    inFlightEngineOpen.compareAndSet(doneSignal, null)
                }
            }
            return try {
                withTimeout(ENGINE_LOAD_TIMEOUT_MS) {
                    resultDeferred.await()
                }
            } catch (timeout: TimeoutCancellationException) {
                discarded.set(true)
                runCatching { LiteRtLmBridge.clearCacheFiles(cacheDir) }
                error("Local AI model initialization timed out after ${ENGINE_LOAD_TIMEOUT_MS / 1000}s (OpenCL/GPU init may have stalled). Try switching Local AI backend to CPU in Settings.")
            } catch (ce: CancellationException) {
                discarded.set(true)
                throw ce
            }
        } catch (err: Throwable) {
            discarded.set(true)
            if (err !is CancellationException && resultDeferred.isCompleted && !resultDeferred.isCancelled) {
                runCatching { resultDeferred.getCompleted().close() }
            }
            throw err
        }
    }

    private suspend fun ensureEngineLocked(
        spec: LocalAiModelSpec,
        enableVision: Boolean,
        startedMs: Long
    ): Pair<LoadedEngine?, LocalAiInferenceResult?> {
        coroutineContext.ensureActive()
        val cfg = settingsRepo.localAiSettings.value
        val modelFile = modelFileFor(spec)
        check(modelFile.isFile) { "Model file missing: ${modelFile.name}" }
        runtimeCacheDir.mkdirs()

        val needReload = loadedEngine == null ||
            loadedEngine?.modelId != spec.id ||
            loadedEngine?.backendPref != cfg.backendPref ||
            (enableVision && loadedEngine?.visionEnabled != true)

        val (totalRam, availRam) = readDeviceMemoryInfo()
        val visionRequested = enableVision && spec.supportsVision
        val maxEngineTokens = resolveSafeMaxTokens(
            specDefaultMaxTokens = spec.defaultMaxTokens,
            cfgMaxTokens = cfg.maxTokens,
            totalRamBytes = totalRam,
            visionEnabled = visionRequested
        )
        if (needReload && cfg.enforceRamGuard && totalRam > 0L) {
            val ramCheck = evaluateRamSafety(
                fileSizeBytes = modelFile.length(),
                visionEnabled = visionRequested,
                totalRamBytes = totalRam,
                availRamBytes = availRam
            )
            if (!ramCheck.allowed) {
                val msg = ramCheck.reason ?: "Model exceeds safe device RAM budget."
                _state.value = _state.value.copy(
                    busy = false,
                    lastError = msg,
                    statusText = "Blocked by RAM guard",
                    deviceTotalRamBytes = totalRam,
                    deviceAvailableRamBytes = availRam
                )
                return null to LocalAiInferenceResult(
                    ok = false,
                    text = "",
                    modelId = spec.id,
                    modelTitle = spec.title,
                    backend = "BLOCKED_RAM",
                    durationMs = System.currentTimeMillis() - startedMs,
                    error = msg
                )
            }
        }
        val active = if (!needReload) {
            loadedEngine!!
        } else {
            closeLoadedEngineLocked()
            _state.value = _state.value.copy(statusText = "Loading ${spec.title} into RAM...")
            val handle = openEngineCancellable(
                modelPath = modelFile.absolutePath,
                preferGpu = cfg.backendPref == LocalAiBackendPref.AUTO_GPU,
                enableVision = visionRequested,
                preferCpuVision = spec.preferCpuVision,
                maxEngineTokens = maxEngineTokens,
                cacheDir = runtimeCacheDir.absolutePath
            )
            coroutineContext.ensureActive()
            LoadedEngine(
                modelId = spec.id,
                modelPath = modelFile.absolutePath,
                visionEnabled = visionRequested,
                backendPref = cfg.backendPref,
                handle = handle
            ).also { loadedEngine = it }
        }
        return active to null
    }

    private suspend fun fallbackEngineAfterGpuErrorLocked(
        spec: LocalAiModelSpec,
        enableVision: Boolean,
        previousBackend: String
    ): LoadedEngine {
        coroutineContext.ensureActive()
        val cfg = settingsRepo.localAiSettings.value
        val modelFile = modelFileFor(spec)
        val (totalRam, _) = readDeviceMemoryInfo()
        val visionRequested = enableVision && spec.supportsVision
        val maxEngineTokens = resolveSafeMaxTokens(
            specDefaultMaxTokens = spec.defaultMaxTokens,
            cfgMaxTokens = cfg.maxTokens,
            totalRamBytes = totalRam,
            visionEnabled = visionRequested
        )
        closeLoadedEngineLocked()
        clearRuntimeCacheLocked()
        // If full GPU vision failed, first try hybrid GPU text + CPU vision before falling back to full CPU.
        val tryHybridFirst = previousBackend == "GPU" && visionRequested && cfg.backendPref == LocalAiBackendPref.AUTO_GPU
        _state.value = _state.value.copy(
            loadedModelId = spec.id,
            loadedBackend = if (tryHybridFirst) "GPU+CPU_VIS" else "CPU",
            statusText = if (tryHybridFirst) {
                "GPU vision unavailable, switching to hybrid GPU text + CPU vision for ${spec.title}..."
            } else {
                "GPU delegate unavailable, falling back to CPU for ${spec.title}..."
            }
        )
        val fallbackHandle = openEngineCancellable(
            modelPath = modelFile.absolutePath,
            preferGpu = tryHybridFirst,
            enableVision = visionRequested,
            preferCpuVision = true,
            maxEngineTokens = maxEngineTokens,
            cacheDir = runtimeCacheDir.absolutePath
        )
        return LoadedEngine(
            modelId = spec.id,
            modelPath = modelFile.absolutePath,
            visionEnabled = visionRequested,
            backendPref = cfg.backendPref,
            handle = fallbackHandle
        ).also { loadedEngine = it }
    }

    private fun getOrCreateSessionLocked(
        active: LoadedEngine,
        sessionId: String,
        resetSession: Boolean,
        systemPrompt: String,
        maxOutputTokens: Int,
        temperature: Double
    ): ActiveLocalSession {
        val existing = activeSessions[sessionId]
        if (existing != null && !resetSession && existing.modelId == active.modelId) {
            return existing
        }
        if (existing != null) {
            activeSessions.remove(sessionId)
            runCatching { existing.handle.close() }
        }
        while (activeSessions.size >= MAX_ACTIVE_SESSIONS) {
            val oldestKey = activeSessions.keys.firstOrNull() ?: break
            val evicted = activeSessions.remove(oldestKey)
            if (evicted != null) runCatching { evicted.handle.close() }
        }
        val convHandle = active.handle.createConversation(
            systemPrompt,
            maxOutputTokens.coerceIn(64, 2048),
            temperature.coerceIn(0.0, 1.5)
        )
        val created = ActiveLocalSession(
            sessionId = sessionId,
            modelId = active.modelId,
            backend = active.handle.actualBackend,
            handle = convHandle,
            turnCount = 0
        )
        activeSessions[sessionId] = created
        publishSessionsSnapshotLocked()
        return created
    }

    private suspend fun runInferenceWithEngine(
        spec: LocalAiModelSpec,
        enableVision: Boolean,
        systemPrompt: String,
        userPrompt: String,
        imageBytes: ByteArray?,
        maxOutputTokens: Int,
        temperature: Double,
        startedMs: Long,
        sessionId: String? = null,
        resetSession: Boolean = false
    ): LocalAiInferenceResult = inferenceMutex.withLock {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        _state.value = _state.value.copy(busy = true, lastError = null, statusText = "Running ${spec.title}...")
        try {
            val (loaded, blockedErr) = ensureEngineLocked(spec = spec, enableVision = enableVision, startedMs = startedMs)
            if (blockedErr != null || loaded == null) {
                return@withLock blockedErr ?: LocalAiInferenceResult(
                    ok = false,
                    text = "",
                    modelId = spec.id,
                    modelTitle = spec.title,
                    backend = "ERROR",
                    durationMs = System.currentTimeMillis() - startedMs,
                    error = "Failed to load local model."
                )
            }
            var active: LoadedEngine = loaded

            _state.value = _state.value.copy(
                loadedModelId = active.modelId,
                loadedBackend = active.handle.actualBackend,
                statusText = "Analyzing with ${spec.title} (${active.handle.actualBackend})..."
            )
            var resultingTurnCount = 1
            val reply = if (sessionId != null) {
                var session = getOrCreateSessionLocked(
                    active = active,
                    sessionId = sessionId,
                    resetSession = resetSession,
                    systemPrompt = systemPrompt,
                    maxOutputTokens = maxOutputTokens,
                    temperature = temperature
                )
                val wasFreshTurn = session.turnCount == 0
                var textOut: String
                while (true) {
                    try {
                        textOut = runCancellableNative(active) {
                            session.handle.sendMessage(userPrompt, imageBytes, null)
                        }
                        session.turnCount += 1
                        session.lastUsedAtMs = System.currentTimeMillis()
                        resultingTurnCount = session.turnCount
                        publishSessionsSnapshotLocked()
                        break
                    } catch (gpuRunErr: Throwable) {
                        coroutineContext.ensureActive()
                        if (gpuRunErr is CancellationException) throw gpuRunErr
                        if (wasFreshTurn && active.handle.actualBackend.startsWith("GPU")) {
                            active = fallbackEngineAfterGpuErrorLocked(spec, enableVision = enableVision, previousBackend = active.handle.actualBackend)
                            session = getOrCreateSessionLocked(
                                active = active,
                                sessionId = sessionId,
                                resetSession = true,
                                systemPrompt = systemPrompt,
                                maxOutputTokens = maxOutputTokens,
                                temperature = temperature
                            )
                        } else {
                            // Drop broken/full session cleanly without tearing down the healthy engine
                            activeSessions.remove(sessionId)?.let { runCatching { it.handle.close() } }
                            publishSessionsSnapshotLocked()
                            val elapsed = System.currentTimeMillis() - startedMs
                            val msg = "Session '$sessionId' failed (${gpuRunErr.message ?: gpuRunErr::class.java.simpleName}). " +
                                "If context limit was reached, retry with reset_session=true or a new session_id."
                            _state.value = _state.value.copy(busy = false)
                            refreshState(statusOverride = "Session error: ${gpuRunErr.message}", errorOverride = msg)
                            return@withLock LocalAiInferenceResult(
                                ok = false,
                                text = "",
                                modelId = spec.id,
                                modelTitle = spec.title,
                                backend = active.handle.actualBackend,
                                durationMs = elapsed,
                                error = msg,
                                sessionId = sessionId,
                                turnCount = 0
                            )
                        }
                    }
                }
                textOut
            } else {
                var textOut: String
                while (true) {
                    try {
                        textOut = runCancellableNative(active) {
                            active.handle.runPrompt(
                                systemPrompt,
                                userPrompt,
                                imageBytes,
                                null,
                                maxOutputTokens.coerceIn(64, 2048),
                                temperature.coerceIn(0.0, 1.5)
                            )
                        }
                        break
                    } catch (gpuRunErr: Throwable) {
                        coroutineContext.ensureActive()
                        if (gpuRunErr is CancellationException || !active.handle.actualBackend.startsWith("GPU")) {
                            throw gpuRunErr
                        }
                        // LiteRT-LM initializes GPU delegates lazily on some devices and throws OpenCL/GPU errors
                        // only inside nativeSendMessage. Retry transparently: GPU -> GPU+CPU_VIS -> CPU XNNPACK.
                        active = fallbackEngineAfterGpuErrorLocked(spec, enableVision = enableVision, previousBackend = active.handle.actualBackend)
                    }
                }
                textOut
            }
            scheduleIdleUnloadLocked()
            val elapsed = System.currentTimeMillis() - startedMs
            _state.value = _state.value.copy(busy = false)
            refreshState(statusOverride = "${spec.title} (${active.handle.actualBackend}) • ${elapsed} ms", errorOverride = null)
            LocalAiInferenceResult(
                ok = true,
                text = reply,
                modelId = spec.id,
                modelTitle = spec.title,
                backend = active.handle.actualBackend,
                durationMs = elapsed,
                sessionId = sessionId.orEmpty(),
                turnCount = resultingTurnCount
            )
        } catch (cancelled: CancellationException) {
            _state.value = _state.value.copy(busy = false)
            refreshState(statusOverride = "Inference cancelled", errorOverride = null)
            throw cancelled
        } catch (err: Throwable) {
            closeLoadedEngineLocked()
            if (isOomOrCacheFailure(err)) {
                clearRuntimeCacheLocked()
            }
            val msg = formatLocalAiError(spec.title, err)
            _state.value = _state.value.copy(busy = false)
            refreshState(statusOverride = "Error: $msg", errorOverride = msg)
            LocalAiInferenceResult(
                ok = false,
                text = "",
                modelId = spec.id,
                modelTitle = spec.title,
                backend = "ERROR",
                durationMs = System.currentTimeMillis() - startedMs,
                error = msg
            )
        }
    }

    private data class PreparedVlmImage(
        val encodedBytes: ByteArray,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val sourceSizeBytes: Long,
        val sourceSha256: String
    )

    private data class PreparedContactSheet(
        val gridJpegBytes: ByteArray,
        val itemInfos: List<PreparedVlmImage>
    )

    private fun prepareImageForVlm(
        imageBytes: ByteArray?,
        imageFilePath: String?,
        cropBox: String? = null,
        maxEdge: Int = DEFAULT_VLM_IMAGE_EDGE
    ): PreparedVlmImage {
        val raw = when {
            imageBytes != null && imageBytes.isNotEmpty() -> {
                require(imageBytes.size.toLong() <= MAX_RAW_IMAGE_BYTES) { "Image payload too large (> 25 MB)" }
                imageBytes
            }
            !imageFilePath.isNullOrBlank() -> {
                val f = File(imageFilePath)
                require(f.isFile) { "Image file not found: $imageFilePath" }
                require(f.length() <= MAX_RAW_IMAGE_BYTES) { "Image file too large (> 25 MB)" }
                f.readBytes()
            }
            else -> throw IllegalArgumentException("Either image_base64 or image path is required")
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) {
            return PreparedVlmImage(raw, 0, 0, raw.size.toLong(), sha)
        }

        val exifOrientation = runCatching {
            ExifInterface(ByteArrayInputStream(raw)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val swapsAxes = exifOrientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            exifOrientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSVERSE
        val w = if (swapsAxes) rawH else rawW
        val h = if (swapsAxes) rawW else rawH

        val parsedCrop = parseCropBox(cropBox, w, h)
        val clampedMaxEdge = maxEdge.coerceIn(MIN_VLM_IMAGE_EDGE, MAX_VLM_IMAGE_EDGE_CAP)
        val sample = if (parsedCrop != null) {
            1
        } else {
            var s = 1
            while (max(rawW / s, rawH / s) > clampedMaxEdge * 2) s *= 2
            s
        }
        val decodedRaw = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return PreparedVlmImage(raw, w, h, raw.size.toLong(), sha)

        val decoded = applyExifOrientation(decodedRaw, exifOrientation)

        val cropped = if (parsedCrop != null) {
            val (cx, cy, cw, ch) = parsedCrop
            Bitmap.createBitmap(
                decoded,
                cx.coerceIn(0, decoded.width - 1),
                cy.coerceIn(0, decoded.height - 1),
                cw.coerceIn(1, decoded.width - cx.coerceIn(0, decoded.width - 1)),
                ch.coerceIn(1, decoded.height - cy.coerceIn(0, decoded.height - 1))
            )
        } else {
            decoded
        }

        val scaled = try {
            val curMax = max(cropped.width, cropped.height)
            if (curMax > clampedMaxEdge) {
                val ratio = clampedMaxEdge.toFloat() / curMax.toFloat()
                Bitmap.createScaledBitmap(
                    cropped,
                    (cropped.width * ratio).roundToInt().coerceAtLeast(1),
                    (cropped.height * ratio).roundToInt().coerceAtLeast(1),
                    true
                )
            } else {
                cropped
            }
        } catch (_: Throwable) {
            cropped
        }
        val encoded = try {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 92, out)
            out.toByteArray()
        } finally {
            if (scaled !== cropped) scaled.recycle()
            if (cropped !== decoded) cropped.recycle()
            if (decoded !== decodedRaw) decoded.recycle()
            decodedRaw.recycle()
        }
        return PreparedVlmImage(encoded, w, h, raw.size.toLong(), sha)
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                m.setRotate(180f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.setRotate(90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.setRotate(-90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(-90f)
            else -> return bitmap
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        }.getOrDefault(bitmap)
    }

    /**
     * Stitches 2..6 images into a numbered contact sheet (#1..#N) bounded by [targetMaxEdge]
     * so single-image LiteRT-LM vision engines (`maxImages=1`) can compare multiple frames in one pass
     * without increasing vision encoder RAM usage.
     */
    private fun buildContactSheetGrid(
        items: List<LocalAiBatchItemInput>,
        targetMaxEdge: Int
    ): PreparedContactSheet {
        val count = items.size
        val cols = when {
            count <= 2 -> 2
            count <= 4 -> 2
            else -> 3
        }
        val rows = (count + cols - 1) / cols
        val gap = 8
        val clampedTotal = targetMaxEdge.coerceIn(512, MAX_VLM_IMAGE_EDGE_CAP)
        val cellSize = ((clampedTotal - gap * (max(cols, rows) + 1)) / max(cols, rows)).coerceIn(180, 640)
        val canvasW = cols * cellSize + gap * (cols + 1)
        val canvasH = rows * cellSize + gap * (rows + 1)

        val infos = mutableListOf<PreparedVlmImage>()
        val sheet = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(sheet)
            canvas.drawColor(Color.rgb(20, 22, 26))
            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 0, 0, 0) }
            val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = (cellSize * 0.11f).coerceIn(18f, 36f)
                isFakeBoldText = true
            }

            items.forEachIndexed { idx, item ->
                val prepared = prepareImageForVlm(item.imageBytes, item.imageFilePath, item.cropBox, cellSize)
                infos += prepared
                val tileBmp = BitmapFactory.decodeByteArray(prepared.encodedBytes, 0, prepared.encodedBytes.size)
                    ?: error("Cannot decode image #${idx + 1} (${item.path})")
                try {
                    val col = idx % cols
                    val row = idx / cols
                    val left = gap + col * (cellSize + gap)
                    val top = gap + row * (cellSize + gap)
                    val scale = minOf(
                        cellSize.toFloat() / tileBmp.width.coerceAtLeast(1),
                        cellSize.toFloat() / tileBmp.height.coerceAtLeast(1)
                    )
                    val dstW = (tileBmp.width * scale).roundToInt().coerceAtLeast(1)
                    val dstH = (tileBmp.height * scale).roundToInt().coerceAtLeast(1)
                    val dx = left + (cellSize - dstW) / 2
                    val dy = top + (cellSize - dstH) / 2
                    canvas.drawBitmap(
                        tileBmp,
                        Rect(0, 0, tileBmp.width, tileBmp.height),
                        Rect(dx, dy, dx + dstW, dy + dstH),
                        imgPaint
                    )
                    val label = "#${idx + 1}"
                    val textW = badgeText.measureText(label)
                    val padH = 8f
                    val padV = 6f
                    val fm = badgeText.fontMetrics
                    val boxH = (fm.descent - fm.ascent) + padV * 2
                    val boxW = textW + padH * 2
                    canvas.drawRoundRect(
                        RectF(left + 4f, top + 4f, left + 4f + boxW, top + 4f + boxH),
                        8f,
                        8f,
                        badgeBg
                    )
                    canvas.drawText(label, left + 4f + padH, top + 4f + padV - fm.ascent, badgeText)
                } finally {
                    tileBmp.recycle()
                }
            }
            val out = ByteArrayOutputStream()
            sheet.compress(Bitmap.CompressFormat.JPEG, 92, out)
            return PreparedContactSheet(out.toByteArray(), infos)
        } finally {
            sheet.recycle()
        }
    }

    private fun findActiveSessionModelId(sessionId: String): String? =
        activeSessionsSnapshot.firstOrNull { it.sessionId == sessionId }?.modelId

    private fun publishSessionsSnapshotLocked() {
        activeSessionsSnapshot = activeSessions.values.map { s ->
            ActiveSessionInfo(
                sessionId = s.sessionId,
                modelId = s.modelId,
                backend = s.backend,
                turnCount = s.turnCount
            )
        }
    }

    private fun parseCropBox(raw: String?, imgW: Int, imgH: Int): IntArray? {
        if (raw.isNullOrBlank()) return null
        val nums = raw.split(',', ';', ' ').mapNotNull { it.trim().toIntOrNull() }
        require(nums.size == 4) { "crop_box must be 'x,y,width,height'" }
        val (x, y, cw, ch) = nums
        require(x >= 0 && y >= 0 && cw > 0 && ch > 0 && x + cw <= imgW && y + ch <= imgH) {
            "crop_box ($x,$y,$cw,$ch) is outside image bounds (${imgW}x${imgH})"
        }
        return intArrayOf(x, y, cw, ch)
    }

    private fun resolveSpecForInference(requireVision: Boolean, preferredModelId: String?): LocalAiModelSpec? {
        val specs = allSpecs()
        if (!preferredModelId.isNullOrBlank()) {
            val exact = specs.firstOrNull {
                it.id.equals(preferredModelId, ignoreCase = true) &&
                    isInstalled(it) &&
                    (!requireVision || it.supportsVision)
            }
            if (exact != null) return exact
        }
        val cfg = settingsRepo.localAiSettings.value
        val activeId = resolveActiveModelId(specs, if (requireVision) cfg.activeVisionModelId else cfg.activeTextModelId, requireVision)
        return specs.firstOrNull { it.id == activeId && isInstalled(it) }
    }

    private fun resolveActiveModelId(
        specs: List<LocalAiModelSpec>,
        configuredId: String,
        requireVision: Boolean
    ): String {
        val eligible = specs.filter { isInstalled(it) && (if (requireVision) it.supportsVision else it.supportsText) }
        if (eligible.isEmpty()) return ""
        if (configuredId.isNotBlank() && eligible.any { it.id == configuredId }) return configuredId
        return if (requireVision) {
            eligible.first().id
        } else {
            eligible.firstOrNull { it.kind == LocalAiTaskKind.TEXT }?.id ?: eligible.first().id
        }
    }

    private suspend fun autoSelectIfEmpty(spec: LocalAiModelSpec, forceSelect: Boolean = false) {
        val cur = settingsRepo.localAiSettings.value
        val specs = allSpecs()
        val hasActiveVision = cur.activeVisionModelId.isNotBlank() && specs.any { it.id == cur.activeVisionModelId && isInstalled(it) }
        val hasActiveText = cur.activeTextModelId.isNotBlank() && specs.any { it.id == cur.activeTextModelId && isInstalled(it) }
        var next = cur
        if (spec.supportsVision && (forceSelect || !hasActiveVision)) {
            next = next.copy(activeVisionModelId = spec.id)
        }
        if (spec.supportsText && (forceSelect || !hasActiveText || (spec.kind == LocalAiTaskKind.TEXT && specs.firstOrNull { it.id == cur.activeTextModelId }?.kind != LocalAiTaskKind.TEXT))) {
            next = next.copy(activeTextModelId = spec.id)
        }
        if (next != cur) {
            settingsRepo.saveLocalAiSettings(next)
        }
    }

    private fun closeLoadedEngineLocked() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        activeSessions.values.forEach { s -> runCatching { s.handle.close() } }
        activeSessions.clear()
        publishSessionsSnapshotLocked()
        loadedEngine?.handle?.close()
        loadedEngine = null
    }

    private fun clearRuntimeCacheLocked() {
        runCatching { LiteRtLmBridge.clearCacheFiles(runtimeCacheDir.absolutePath) }
    }

    private fun isOomOrCacheFailure(err: Throwable): Boolean {
        var cur: Throwable? = err
        var depth = 0
        while (cur != null && depth++ < 8) {
            if (cur is OutOfMemoryError) return true
            val low = cur.message?.lowercase().orEmpty()
            if (low.contains("out of memory") || low.contains("out_of_memory") ||
                low.contains("resource_exhausted") || low.contains("data_loss") ||
                low.contains("deserialization failed") || low.contains("oom")
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun formatLocalAiError(modelTitle: String, err: Throwable): String {
        val isOom = generateSequence(err) { it.cause }.take(8).any { t ->
            t is OutOfMemoryError || t.message?.lowercase()?.let {
                it.contains("out of memory") || it.contains("out_of_memory") || it.contains("resource_exhausted")
            } == true
        }
        return if (isOom) {
            "Local AI ran out of memory (OOM) while running $modelTitle. Close heavy apps, switch Local AI backend to CPU, or pick a smaller model in Settings -> Local AI Models."
        } else {
            err.message ?: err::class.java.simpleName
        }
    }

    private fun scheduleIdleUnloadLocked() {
        idleUnloadJob?.cancel()
        idleUnloadJob = scope.launch {
            delay(IDLE_UNLOAD_MS)
            inferenceMutex.withLock {
                closeLoadedEngineLocked()
            }
            refreshState()
        }
    }

    private fun loadCustomModels(): List<CustomLocalAiModelRecord> {
        if (!customRegistryFile.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<List<CustomLocalAiModelRecord>>(customRegistryFile.readText())
                .filter { File(modelsDir, it.fileName).isFile }
        }.getOrDefault(emptyList())
    }

    private fun saveCustomModels(records: List<CustomLocalAiModelRecord>) {
        modelsDir.mkdirs()
        customRegistryFile.writeText(json.encodeToString(records))
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    private fun resolveFileSize(uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        } ?: 0L
    }.getOrDefault(0L)

    private suspend fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    data class RamSafetyResult(
        val allowed: Boolean,
        val estimatedPeakBytes: Long,
        val safeBudgetBytes: Long,
        val reason: String? = null
    )

    companion object {
        private const val IDLE_UNLOAD_MS = 3 * 60_000L
        private const val ENGINE_LOAD_TIMEOUT_MS = 90_000L
        private const val PREVIOUS_ENGINE_OPEN_WAIT_MS = 5_000L
        const val DEFAULT_VISION_SYSTEM_PROMPT =
            "You are a precise, strictly factual on-device vision analyzer. Report ONLY what is clearly and unmistakably visible in the image. Never invent, guess, or embellish details (hair, clothing, background, objects, or text) that are blurry or absent; if something is unclear, say so explicitly. Write clean, grammatically correct prose in the language of the user's request."
        const val DEFAULT_VLM_IMAGE_EDGE = 1024
        const val DEFAULT_BATCH_VLM_IMAGE_EDGE = 512
        const val MIN_VLM_IMAGE_EDGE = 256
        const val MAX_VLM_IMAGE_EDGE_CAP = 1536
        const val MAX_ACTIVE_SESSIONS = 4
        const val MAX_BATCH_IMAGES = 20
        const val MAX_COMPARE_GRID_IMAGES = 6
        private const val MAX_RAW_IMAGE_BYTES = 25 * 1024 * 1024L
        private const val MAX_TEXT_INPUT_CHARS = 18_000
        private const val GIB = 1024L * 1024L * 1024L
        private const val MIB = 1024L * 1024L

        fun normalizeSessionId(raw: String?): String? {
            val cleaned = raw?.trim()?.replace(Regex("[^A-Za-z0-9._:@/-]"), "_")?.take(64).orEmpty()
            return cleaned.ifBlank { null }
        }

        fun resolveSafeMaxTokens(
            specDefaultMaxTokens: Int,
            cfgMaxTokens: Int,
            totalRamBytes: Long,
            visionEnabled: Boolean
        ): Int {
            val base = max(specDefaultMaxTokens, cfgMaxTokens).coerceIn(1024, 4096)
            if (totalRamBytes in 1L..(9L * GIB)) {
                val cap = if (visionEnabled) 1536 else 2048
                return minOf(base, cap)
            }
            return base
        }

        /**
         * Prevents Android LMKD thrashing and SystemUI/launcher crashes when a model's weights + KV cache
         * cannot physically fit in device RAM.
         */
        fun evaluateRamSafety(
            fileSizeBytes: Long,
            visionEnabled: Boolean,
            totalRamBytes: Long,
            availRamBytes: Long
        ): RamSafetyResult {
            if (totalRamBytes <= 0L || fileSizeBytes <= 0L) {
                return RamSafetyResult(true, fileSizeBytes, totalRamBytes)
            }
            val overhead = if (visionEnabled) 512L * MIB else 256L * MIB
            val estimatedPeak = (fileSizeBytes * 1.15).toLong() + overhead
            val safeTotalBudget = (totalRamBytes * 0.72).toLong()
            val hardFileLimit = (totalRamBytes * 0.65).toLong()
            if (fileSizeBytes > hardFileLimit || estimatedPeak > safeTotalBudget) {
                val msg = "Model weights (${formatSizeMb(fileSizeBytes)}, est. RAM ~${formatSizeMb(estimatedPeak)}) " +
                    "exceed safe budget (${formatSizeMb(safeTotalBudget)}) for this device " +
                    "(total RAM ${formatSizeMb(totalRamBytes)}, available ${formatSizeMb(availRamBytes)}). " +
                    "Loading it would trigger Android LMK thrashing and crash SystemUI/launcher. " +
                    "Use a compact model (e.g. InternVL3.5 1B, Qwen3.5 0.8B VL, MiniCPM-V 4.7 1B, Gemma 4 E2B, or Qwen3 0.6B/1.7B), or disable RAM Guard in Local AI settings at your own risk."
                return RamSafetyResult(false, estimatedPeak, safeTotalBudget, msg)
            }
            if (availRamBytes in 1L until (512L * MIB)) {
                val msg = "Critically low available RAM (${formatSizeMb(availRamBytes)} free of ${formatSizeMb(totalRamBytes)}). " +
                    "Close background apps before loading local model (${formatSizeMb(fileSizeBytes)})."
                return RamSafetyResult(false, estimatedPeak, safeTotalBudget, msg)
            }
            return RamSafetyResult(true, estimatedPeak, safeTotalBudget, null)
        }

        fun formatSizeMb(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1024.0) {
                String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
            } else {
                String.format(java.util.Locale.US, "%.0f MB", mb)
            }
        }
    }
}
