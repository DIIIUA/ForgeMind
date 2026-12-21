package com.forgemind.app.media

import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.DiscoveredMediaModel
import com.forgemind.app.data.model.MediaApiProtocol
import com.forgemind.app.data.model.MediaDiscoveryResult
import com.forgemind.app.data.model.MediaEndpointConfig
import com.forgemind.app.data.model.MediaEndpointKind
import com.forgemind.app.data.model.MediaGenerationSettings
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderProxyConfig
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.llm.ProviderLocalityPolicy
import com.forgemind.app.llm.RequestBinding
import com.forgemind.app.llm.RequestDiagnostics
import com.forgemind.app.llm.RequestDiagnosticsHub
import com.forgemind.app.llm.RequestLabels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

data class ImageGenerationRequest(
    val prompt: String,
    val endpointQuery: String? = null,
    val modelOverride: String? = null,
    val negativePrompt: String? = null,
    val size: String? = null,
    val aspectRatio: String? = null,
    val count: Int = 1,
    val quality: String? = null,
    val style: String? = null,
    val seed: Long? = null,
    val sourceImageBytes: ByteArray? = null,
    val sourceImageMime: String = "image/png",
    val sourceImageName: String = "source.png",
    val saveToPath: String? = null,
    val targetEnv: WorkspaceEnvType = WorkspaceEnvType.INTERNAL,
    val internalProject: String = "default",
    val sshServer: String? = null,
    val attachToChat: Boolean = true,
    val sessionId: String = ""
)

data class VideoGenerationRequest(
    val prompt: String = "",
    val endpointQuery: String? = null,
    val modelOverride: String? = null,
    val negativePrompt: String? = null,
    val aspectRatio: String? = null,
    val durationSeconds: Int? = null,
    val resolution: String? = null,
    val audio: Boolean? = null,
    val seed: Long? = null,
    val sourceImageBytes: ByteArray? = null,
    val sourceImageMime: String = "image/png",
    val sourceImageName: String = "source.png",
    val saveToPath: String? = null,
    val targetEnv: WorkspaceEnvType = WorkspaceEnvType.INTERNAL,
    val internalProject: String = "default",
    val sshServer: String? = null,
    val attachToChat: Boolean = true,
    val waitTimeoutSeconds: Int = DEFAULT_VIDEO_WAIT_TIMEOUT_SECONDS,
    val pollOnlyJobId: String? = null,
    val sessionId: String = ""
) {
    companion object {
        /** Default wait per call (3 min, configurable 10..600 s). Inside Code Mode, automatically yields 10 s before script timeout with IN_PROGRESS + job_id. */
        const val DEFAULT_VIDEO_WAIT_TIMEOUT_SECONDS = 180
        const val CODE_MODE_DEADLINE_BUFFER_MS = 10_000L
    }
}

data class GeneratedMediaFile(
    val workspacePath: String,
    val targetEnv: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val attachment: ChatAttachment? = null
)

data class MediaGenerationResult(
    val ok: Boolean,
    val status: String, // COMPLETED | IN_PROGRESS | ERROR
    val endpointId: String = "",
    val endpointName: String = "",
    val protocol: String = "",
    val model: String = "",
    val jobId: String? = null,
    val revisedPrompt: String? = null,
    val files: List<GeneratedMediaFile> = emptyList(),
    val errorCode: String? = null,
    val error: String? = null,
    val elapsedMs: Long = 0L
) {
    fun toStructuredJson(): JsonObject = buildJsonObject {
        put("ok", JsonPrimitive(ok))
        put("status", JsonPrimitive(status))
        if (endpointId.isNotBlank()) put("endpoint_id", JsonPrimitive(endpointId))
        if (endpointName.isNotBlank()) put("endpoint_name", JsonPrimitive(endpointName))
        if (protocol.isNotBlank()) put("protocol", JsonPrimitive(protocol))
        if (model.isNotBlank()) put("model", JsonPrimitive(model))
        jobId?.takeIf { it.isNotBlank() }?.let { put("job_id", JsonPrimitive(it)) }
        revisedPrompt?.takeIf { it.isNotBlank() }?.let { put("revised_prompt", JsonPrimitive(it)) }
        put("elapsed_ms", JsonPrimitive(elapsedMs))
        put("files", buildJsonArray {
            files.forEach { f ->
                add(buildJsonObject {
                    put("path", JsonPrimitive(f.workspacePath))
                    put("env", JsonPrimitive(f.targetEnv))
                    put("mime_type", JsonPrimitive(f.mimeType))
                    put("size_bytes", JsonPrimitive(f.sizeBytes))
                    put("sha256", JsonPrimitive(f.sha256))
                    put("attached_to_chat", JsonPrimitive(f.attachment != null))
                })
            }
        })
        errorCode?.let { put("error_code", JsonPrimitive(it)) }
        error?.let { put("error", JsonPrimitive(it)) }
    }
}

private data class DecodedMediaPayload(
    val bytes: ByteArray,
    val mimeType: String
)

class MediaGenerationEngine(
    private val workspaceManager: WorkspaceManager,
    private val mediaSettingsProvider: () -> MediaGenerationSettings,
    private val providerConfigsProvider: () -> Map<String, ProviderConfig>,
    private val isLocalOnlyMode: () -> Boolean = { false },
    private val diagnostics: RequestDiagnosticsHub? = null,
    private val localHttpBaseUrlProvider: () -> String? = { null },
    private val baseHttpClient: OkHttpClient = LlmHttpFactory.streamingClient
) {
    private val modelScanner = MediaModelScanner(baseHttpClient)

    suspend fun discoverModels(endpoint: MediaEndpointConfig): MediaDiscoveryResult {
        val providers = providerConfigsProvider()
        val clean = endpoint.normalized()
        return withEndpointDiagnostics(clean, providers, clean.resolvedModel(), "", "media_discover") { client ->
            modelScanner.discoverModels(
                endpoint = clean,
                providers = providers,
                localOnlyMode = isLocalOnlyMode(),
                httpClientOverride = client
            )
        }
    }

    suspend fun discoverModelsByQuery(endpointQuery: String? = null): MediaDiscoveryResult {
        val settings = mediaSettingsProvider().normalized()
        val ep = settings.resolveAnyEndpoint(endpointQuery)
            ?: return MediaDiscoveryResult(
                ok = false,
                endpointId = "",
                endpointName = endpointQuery.orEmpty(),
                errorCode = "NO_MEDIA_ENDPOINT",
                error = if (endpointQuery.isNullOrBlank()) {
                    "No media generation endpoints configured. Add one in Settings -> Image & Video API."
                } else {
                    "No media endpoint matching '$endpointQuery'."
                }
            )
        return discoverModels(ep)
    }

    fun buildDiscoveryJson(
        result: MediaDiscoveryResult,
        kindFilter: String = "all",
        query: String = "",
        limit: Int = 50
    ): JsonObject {
        val normKind = kindFilter.trim().lowercase()
        val q = query.trim()
        val filtered = result.models.filter { m ->
            val kindOk = when (normKind) {
                "image", "images" -> m.supportsImage
                "video", "videos" -> m.supportsVideo
                else -> true
            }
            val queryOk = q.isEmpty() ||
                m.id.contains(q, ignoreCase = true) ||
                m.name.contains(q, ignoreCase = true) ||
                m.description.contains(q, ignoreCase = true) ||
                m.tags.any { it.contains(q, ignoreCase = true) }
            kindOk && queryOk
        }
        val capped = filtered.take(limit.coerceIn(1, 200))
        return buildJsonObject {
            put("ok", JsonPrimitive(result.ok))
            put("endpoint_id", JsonPrimitive(result.endpointId))
            put("endpoint_name", JsonPrimitive(result.endpointName))
            if (result.resolvedCatalogUrl.isNotBlank()) put("resolved_catalog_url", JsonPrimitive(result.resolvedCatalogUrl))
            put("total_raw_models", JsonPrimitive(result.totalRawModels))
            put("matched_total", JsonPrimitive(filtered.size))
            put("returned_count", JsonPrimitive(capped.size))
            put("image_count", JsonPrimitive(result.imageCount))
            put("video_count", JsonPrimitive(result.videoCount))
            put("models", buildJsonArray {
                capped.forEach { m ->
                    add(buildJsonObject {
                        put("id", JsonPrimitive(m.id))
                        put("name", JsonPrimitive(m.name))
                        put("kind", JsonPrimitive(m.kind.name.lowercase()))
                        put("supports_image", JsonPrimitive(m.supportsImage))
                        put("supports_video", JsonPrimitive(m.supportsVideo))
                        put("supports_edit", JsonPrimitive(m.supportsEdit))
                        put("confidence", JsonPrimitive(m.confidence))
                        if (m.sourceFormat.isNotBlank()) put("source_format", JsonPrimitive(m.sourceFormat))
                        if (m.pricingHint.isNotBlank()) put("pricing_hint", JsonPrimitive(m.pricingHint))
                        if (m.description.isNotBlank()) put("description", JsonPrimitive(m.description))
                        m.suggestedProtocol?.let { put("suggested_protocol", JsonPrimitive(it.name)) }
                        if (m.tags.isNotEmpty()) {
                            put("tags", buildJsonArray { m.tags.forEach { add(JsonPrimitive(it)) } })
                        }
                    })
                }
            })
            put("trace", buildJsonArray {
                result.trace.forEach { step ->
                    add(buildJsonObject {
                        put("url", JsonPrimitive(step.url))
                        put("method", JsonPrimitive(step.method))
                        step.httpCode?.let { put("http_code", JsonPrimitive(it)) }
                        put("latency_ms", JsonPrimitive(step.latencyMs))
                        put("status", JsonPrimitive(step.status))
                        if (step.detectedFormat.isNotBlank()) put("detected_format", JsonPrimitive(step.detectedFormat))
                        put("raw_entries", JsonPrimitive(step.rawEntriesCount))
                        put("matched_images", JsonPrimitive(step.matchedImageCount))
                        put("matched_videos", JsonPrimitive(step.matchedVideoCount))
                        if (step.detail.isNotBlank()) put("detail", JsonPrimitive(step.detail))
                    })
                }
            })
            result.errorCode?.let { put("error_code", JsonPrimitive(it)) }
            result.error?.let { put("error", JsonPrimitive(it)) }
        }
    }

    companion object {
        const val MAX_IMAGE_DOWNLOAD_BYTES = 32L * 1024 * 1024
        const val MAX_VIDEO_DOWNLOAD_BYTES = 150L * 1024 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val DATA_URI_REGEX = Regex("""data:((?:image|video)/[a-zA-Z0-9.+-]+);base64,([A-Za-z0-9+/=\s]+)""")

        internal fun appendPathSegmentsPreservingQuery(rawUrl: String, vararg segments: String): String {
            val parsed = rawUrl.trim().toHttpUrlOrNull()
            if (parsed != null) {
                val b = parsed.newBuilder()
                segments.forEach { seg -> if (seg.isNotBlank()) b.addPathSegment(seg) }
                return b.build().toString()
            }
            val clean = rawUrl.trim().trimEnd('/')
            val encoded = segments.filter { it.isNotBlank() }.joinToString("/") { URLEncoder.encode(it, "UTF-8") }
            return if (encoded.isEmpty()) clean else "$clean/$encoded"
        }

        internal fun replaceOrAppendVeniceRetrieve(rawUrl: String): String {
            val parsed = rawUrl.trim().toHttpUrlOrNull()
            if (parsed != null) {
                val segs = parsed.pathSegments.filter { it.isNotEmpty() }
                val b = parsed.newBuilder()
                if (segs.lastOrNull() == "queue") {
                    val lastIdx = parsed.pathSegments.indexOfLast { it == "queue" }
                    if (lastIdx >= 0) {
                        b.setPathSegment(lastIdx, "retrieve")
                        return b.build().toString()
                    }
                }
                return b.addPathSegment("retrieve").build().toString()
            }
            val clean = rawUrl.trim().trimEnd('/')
            return if (clean.endsWith("/queue")) clean.removeSuffix("/queue") + "/retrieve" else "$clean/retrieve"
        }

        /** Dot-separated path extractor supporting object keys and numeric array indices, e.g. `data.0.b64_json`. */
        fun extractJsonPath(root: JsonElement, path: String): JsonElement? {
            if (path.isBlank()) return null
            var current: JsonElement = root
            for (seg in path.split('.').map { it.trim() }.filter { it.isNotEmpty() }) {
                current = when (current) {
                    is JsonObject -> current[seg] ?: return null
                    is JsonArray -> {
                        val idx = seg.toIntOrNull() ?: return null
                        current.getOrNull(idx) ?: return null
                    }
                    else -> return null
                }
            }
            return current
        }

        fun parseSizeWidthHeight(size: String?): Pair<Int, Int>? {
            val clean = size?.trim()?.lowercase() ?: return null
            val parts = clean.split('x')
            if (parts.size != 2) return null
            val w = parts[0].toIntOrNull()?.coerceIn(64, 4096) ?: return null
            val h = parts[1].toIntOrNull()?.coerceIn(64, 4096) ?: return null
            return w to h
        }

        fun extensionForMime(mime: String, fallbackExt: String): String = when (mime.lowercase().substringBefore(';').trim()) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            else -> fallbackExt
        }

        fun sniffMimeFromBytes(bytes: ByteArray, defaultMime: String): String {
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
            ) return "image/png"
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
            ) return "image/jpeg"
            if (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
            ) return "image/webp"
            if (bytes.size >= 12 &&
                bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
                bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
            ) return "video/mp4"
            if (bytes.size >= 4 &&
                bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
                bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()
            ) return "video/webm"
            return defaultMime
        }

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun buildEndpointsStatusJson(): JsonObject {
        val settings = mediaSettingsProvider().normalized()
        val providers = providerConfigsProvider()
        val localOnly = isLocalOnlyMode()
        val localBase = localHttpBaseUrlProvider()

        val readyImages = settings.endpoints.count { it.kind == MediaEndpointKind.IMAGE && it.isReady(providers, localOnly) }
        val readyVideos = settings.endpoints.count { it.kind == MediaEndpointKind.VIDEO && it.isReady(providers, localOnly) }

        return buildJsonObject {
            put("ok", JsonPrimitive(true))
            put("local_only_mode", JsonPrimitive(localOnly))
            put("readiness_scope", "configuration_only")
            put("network_reachability", "not_probed")
            put("configured_image_endpoints", readyImages)
            put("configured_video_endpoints", readyVideos)
            put("ready_image_endpoints", JsonPrimitive(readyImages))
            put("ready_video_endpoints", JsonPrimitive(readyVideos))
            if (!localBase.isNullOrBlank()) {
                put("local_http_endpoints", buildJsonObject {
                    put("endpoints", JsonPrimitive("$localBase/api/media/endpoints"))
                    put("discover_models", JsonPrimitive("$localBase/api/media/discover"))
                    put("generate_image", JsonPrimitive("$localBase/api/media/generate-image"))
                    put("generate_video", JsonPrimitive("$localBase/api/media/generate-video"))
                    put("openai_images", JsonPrimitive("$localBase/v1/images/generations"))
                })
            }
            put("endpoints", buildJsonArray {
                settings.endpoints.forEach { ep ->
                    val isLocal = ep.isLocalOrPrivate(providers)
                    val ready = ep.isReady(providers, localOnly)
                    val hasKey = ep.resolvedApiKey(providers).isNotBlank()
                    val reason = when {
                        !ep.enabled -> "disabled"
                        localOnly && !isLocal -> "blocked_by_local_only_mode"
                        ep.resolvedUrl(providers).isBlank() -> "missing_url"
                        ep.requiresApiKey(providers) && !hasKey -> "missing_api_key"
                        else -> "ready"
                    }
                    add(buildJsonObject {
                        put("id", JsonPrimitive(ep.id))
                        put("name", JsonPrimitive(ep.name))
                        put("kind", JsonPrimitive(ep.kind.name.lowercase()))
                        put("protocol", JsonPrimitive(ep.protocol.name))
                        put("model", JsonPrimitive(ep.resolvedModel()))
                        put("enabled", JsonPrimitive(ep.enabled))
                        put("is_default", JsonPrimitive(ep.isDefault))
                        put("linked_provider_id", JsonPrimitive(ep.linkedProviderId))
                        put("locality", JsonPrimitive(if (isLocal) "local_lan" else "cloud"))
                        put("ready", JsonPrimitive(ready))
                        put("configured", ready)
                        put("network_reachability", "not_probed")
                        put("status", JsonPrimitive(reason))
                        put("default_size", JsonPrimitive(ep.defaultSize))
                        put("default_aspect_ratio", JsonPrimitive(ep.defaultAspectRatio))
                        if (ep.kind == MediaEndpointKind.IMAGE) {
                            put("max_images_per_request", JsonPrimitive(ep.resolvedMaxImages()))
                        }
                        if (ep.kind == MediaEndpointKind.VIDEO) {
                            put("default_duration_seconds", JsonPrimitive(ep.defaultDurationSeconds))
                            put("default_resolution", JsonPrimitive(ep.defaultResolution))
                        }
                    })
                }
            })
        }
    }

    suspend fun generateImage(request: ImageGenerationRequest): MediaGenerationResult = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        if (request.prompt.isBlank()) {
            return@withContext MediaGenerationResult(
                ok = false,
                status = "ERROR",
                errorCode = "MISSING_PROMPT",
                error = "Prompt cannot be empty."
            )
        }
        val settings = mediaSettingsProvider().normalized()
        val providers = providerConfigsProvider()
        val ep = settings.resolveEndpoint(MediaEndpointKind.IMAGE, request.endpointQuery)
            ?: return@withContext MediaGenerationResult(
                ok = false,
                status = "ERROR",
                errorCode = "NO_IMAGE_ENDPOINT",
                error = "No enabled image generation endpoint configured. Add one in Settings -> Image & Video API."
            )
        val guardErr = validateEndpointForExecution(ep, providers)
        if (guardErr != null) {
            return@withContext guardErr.copy(elapsedMs = System.currentTimeMillis() - startedAt)
        }

        val model = request.modelOverride?.trim()?.takeIf { it.isNotEmpty() } ?: ep.resolvedModel()
        val url = ep.resolvedUrl(providers)
        val apiKey = ep.resolvedApiKey(providers)
        val count = request.count.coerceIn(1, ep.resolvedMaxImages())

        try {
            val (payloads, revisedPrompt) = withEndpointDiagnostics(ep, providers, model, request.sessionId, "media_image") { client ->
                when (ep.protocol) {
                    MediaApiProtocol.OPENAI_IMAGES -> executeOpenAiImage(client, ep, providers, url, apiKey, model, request, count)
                    MediaApiProtocol.OPENROUTER_CHAT_IMAGE -> executeOpenRouterChatImage(client, ep, providers, url, apiKey, model, request)
                    MediaApiProtocol.VENICE_IMAGE -> executeVeniceImage(client, ep, providers, url, apiKey, model, request)
                    MediaApiProtocol.GEMINI_IMAGEN -> executeGeminiImage(client, ep, providers, url, apiKey, model, request, count)
                    MediaApiProtocol.CUSTOM_IMAGE_HTTP -> executeCustomImage(client, ep, providers, url, apiKey, model, request, count)
                    else -> error("Protocol ${ep.protocol.name} is not an image protocol")
                }
            }
            if (payloads.isEmpty()) {
                return@withContext MediaGenerationResult(
                    ok = false,
                    status = "ERROR",
                    endpointId = ep.id,
                    endpointName = ep.name,
                    protocol = ep.protocol.name,
                    model = model,
                    errorCode = "EMPTY_MEDIA_RESPONSE",
                    error = "Endpoint returned HTTP 200 but no image bytes or image URL could be extracted.",
                    elapsedMs = System.currentTimeMillis() - startedAt
                )
            }
            val savedFiles = saveGeneratedOutputs(
                payloads = payloads,
                kind = MediaEndpointKind.IMAGE,
                saveToPath = request.saveToPath,
                targetEnv = request.targetEnv,
                internalProject = request.internalProject,
                sshServer = request.sshServer,
                attachToChat = request.attachToChat
            )
            MediaGenerationResult(
                ok = true,
                status = "COMPLETED",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                model = model,
                revisedPrompt = revisedPrompt,
                files = savedFiles,
                elapsedMs = System.currentTimeMillis() - startedAt
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (blocked: LocalOnlyBlockedException) {
            MediaGenerationResult(
                ok = false,
                status = "ERROR",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                model = model,
                errorCode = "LOCAL_ONLY_BLOCKED",
                error = blocked.message ?: "Blocked by local-only mode.",
                elapsedMs = System.currentTimeMillis() - startedAt
            )
        } catch (e: Exception) {
            MediaGenerationResult(
                ok = false,
                status = "ERROR",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                model = model,
                errorCode = "IMAGE_GENERATION_FAILED",
                error = e.message?.take(600) ?: e::class.java.simpleName,
                elapsedMs = System.currentTimeMillis() - startedAt
            )
        }
    }

    suspend fun generateVideo(request: VideoGenerationRequest): MediaGenerationResult = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val pollJobId = request.pollOnlyJobId?.trim()?.takeIf { it.isNotEmpty() }
        if (pollJobId == null && request.prompt.isBlank()) {
            return@withContext MediaGenerationResult(
                ok = false,
                status = "ERROR",
                errorCode = "MISSING_PROMPT",
                error = "Provide either prompt (to generate a video) or poll_only_job_id (to resume polling an existing job)."
            )
        }
        val settings = mediaSettingsProvider().normalized()
        val providers = providerConfigsProvider()
        val ep = settings.resolveEndpoint(MediaEndpointKind.VIDEO, request.endpointQuery)
            ?: return@withContext MediaGenerationResult(
                ok = false,
                status = "ERROR",
                errorCode = "NO_VIDEO_ENDPOINT",
                error = "No enabled video generation endpoint configured. Add one in Settings -> Image & Video API."
            )
        val guardErr = validateEndpointForExecution(ep, providers)
        if (guardErr != null) {
            return@withContext guardErr.copy(elapsedMs = System.currentTimeMillis() - startedAt)
        }

        val model = request.modelOverride?.trim()?.takeIf { it.isNotEmpty() } ?: ep.resolvedModel()
        val url = ep.resolvedUrl(providers)
        val apiKey = ep.resolvedApiKey(providers)
        val requestedWaitBudgetMs = request.waitTimeoutSeconds.coerceIn(10, 600) * 1000L
        val codeModeDeadlineMs = currentCoroutineContext()[com.forgemind.app.agent.codemode.CodeModeDeadlineContext]?.deadlineMs
        val waitBudgetMs = if (codeModeDeadlineMs != null) {
            val remainingBeforeBuffer = codeModeDeadlineMs - System.currentTimeMillis() - VideoGenerationRequest.CODE_MODE_DEADLINE_BUFFER_MS
            remainingBeforeBuffer.coerceIn(1_000L, requestedWaitBudgetMs)
        } else {
            requestedWaitBudgetMs
        }

        try {
            val outcome = withEndpointDiagnostics(ep, providers, model, request.sessionId, "media_video") { client ->
                when (ep.protocol) {
                    MediaApiProtocol.OPENAI_VIDEOS -> executeOpenAiVideo(client, ep, providers, url, apiKey, model, request, pollJobId, waitBudgetMs)
                    MediaApiProtocol.VENICE_VIDEO -> executeVeniceVideo(client, ep, providers, url, apiKey, model, request, pollJobId, waitBudgetMs)
                    MediaApiProtocol.GEMINI_VEO -> executeGeminiVeo(client, ep, providers, url, apiKey, model, request, pollJobId, waitBudgetMs)
                    MediaApiProtocol.CUSTOM_VIDEO_ASYNC -> executeCustomVideo(client, ep, providers, url, apiKey, model, request, pollJobId, waitBudgetMs)
                    else -> error("Protocol ${ep.protocol.name} is not a video protocol")
                }
            }
            if (!outcome.completed) {
                val detailMsg = if (outcome.statusLabel == "paused_in_progress") {
                    "Task pause requested while video job is rendering on '${ep.name}'. Job preserved: resume polling with poll_only_job_id='${outcome.jobId}' and endpoint='${ep.id}'."
                } else {
                    "Video job is still rendering (${outcome.statusLabel}). Resume polling with poll_only_job_id='${outcome.jobId}' and endpoint='${ep.id}'."
                }
                return@withContext MediaGenerationResult(
                    ok = true,
                    status = "IN_PROGRESS",
                    endpointId = ep.id,
                    endpointName = ep.name,
                    protocol = ep.protocol.name,
                    model = model,
                    jobId = outcome.jobId,
                    error = detailMsg,
                    elapsedMs = System.currentTimeMillis() - startedAt
                )
            }
            val payloads = outcome.payloads
            if (payloads.isEmpty()) {
                return@withContext MediaGenerationResult(
                    ok = false,
                    status = "ERROR",
                    endpointId = ep.id,
                    endpointName = ep.name,
                    protocol = ep.protocol.name,
                    model = model,
                    jobId = outcome.jobId,
                    errorCode = "EMPTY_MEDIA_RESPONSE",
                    error = "Video endpoint completed but returned no video bytes or downloadable URL.",
                    elapsedMs = System.currentTimeMillis() - startedAt
                )
            }
            val savedFiles = saveGeneratedOutputs(
                payloads = payloads,
                kind = MediaEndpointKind.VIDEO,
                saveToPath = request.saveToPath,
                targetEnv = request.targetEnv,
                internalProject = request.internalProject,
                sshServer = request.sshServer,
                attachToChat = request.attachToChat
            )
            MediaGenerationResult(
                ok = true,
                status = "COMPLETED",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                model = model,
                jobId = outcome.jobId,
                files = savedFiles,
                elapsedMs = System.currentTimeMillis() - startedAt
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (blocked: LocalOnlyBlockedException) {
            MediaGenerationResult(
                ok = false,
                status = "ERROR",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                model = model,
                errorCode = "LOCAL_ONLY_BLOCKED",
                error = blocked.message ?: "Blocked by local-only mode.",
                elapsedMs = System.currentTimeMillis() - startedAt
            )
        } catch (e: Exception) {
            MediaGenerationResult(
                ok = false,
                status = "ERROR",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                model = model,
                errorCode = "VIDEO_GENERATION_FAILED",
                error = e.message?.take(600) ?: e::class.java.simpleName,
                elapsedMs = System.currentTimeMillis() - startedAt
            )
        }
    }

    private class LocalOnlyBlockedException(msg: String) : RuntimeException(msg)

    private data class VideoExecutionOutcome(
        val completed: Boolean,
        val jobId: String?,
        val statusLabel: String = "",
        val payloads: List<DecodedMediaPayload> = emptyList()
    )

    private fun validateEndpointForExecution(
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>
    ): MediaGenerationResult? {
        if (!ep.enabled) {
            return MediaGenerationResult(
                ok = false,
                status = "ERROR",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                errorCode = "ENDPOINT_DISABLED",
                error = "Media endpoint '${ep.name}' is disabled in Settings -> Image & Video API."
            )
        }
        val url = ep.resolvedUrl(providers)
        if (url.isBlank()) {
            return MediaGenerationResult(
                ok = false,
                status = "ERROR",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                errorCode = "MISSING_URL",
                error = "Media endpoint '${ep.name}' has no URL configured."
            )
        }
        if (isLocalOnlyMode() && !ep.isLocalOrPrivate(providers)) {
            return MediaGenerationResult(
                ok = false,
                status = "ERROR",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                errorCode = "LOCAL_ONLY_BLOCKED",
                error = "Local-only mode blocked external media endpoint '${ep.name}' ($url) (0 requests sent)."
            )
        }
        if (ep.requiresApiKey(providers) && ep.resolvedApiKey(providers).isBlank()) {
            return MediaGenerationResult(
                ok = false,
                status = "ERROR",
                endpointId = ep.id,
                endpointName = ep.name,
                protocol = ep.protocol.name,
                errorCode = "MISSING_API_KEY",
                error = "Media endpoint '${ep.name}' requires an API key (either dedicated or via linked provider '${ep.linkedProviderId}')."
            )
        }
        return null
    }

    private fun syntheticProviderConfig(
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        model: String
    ): ProviderConfig {
        val linked = ep.linkedProviderId.takeIf { it.isNotBlank() }?.let { providers[it] }
        return ProviderConfig(
            providerId = "media:${ep.id}",
            baseUrl = ep.resolvedUrl(providers),
            apiKeysRaw = ep.resolvedApiKey(providers),
            modelId = model,
            authMode = ep.authMode,
            customAuthHeader = ep.customAuthHeader,
            customAuthPrefix = ep.customAuthPrefix,
            customHeadersJson = mergeHeadersJson(linked?.customHeadersJson.orEmpty(), ep.customHeadersJson),
            allowInsecureSsl = ep.allowInsecureSsl || (linked?.allowInsecureSsl == true),
            readTimeoutSec = ep.timeoutSeconds,
            proxy = linked?.proxy ?: ProviderProxyConfig()
        )
    }

    private fun mergeHeadersJson(baseJson: String, overrideJson: String): String {
        val a = runCatching { LlmHttpFactory.json.parseToJsonElement(baseJson.ifBlank { "{}" }).jsonObject }.getOrNull()
        val b = runCatching { LlmHttpFactory.json.parseToJsonElement(overrideJson.ifBlank { "{}" }).jsonObject }.getOrNull()
        if (a == null || a.isEmpty()) return overrideJson.ifBlank { "{}" }
        if (b == null || b.isEmpty()) return baseJson.ifBlank { "{}" }
        return buildJsonObject {
            a.forEach { (k, v) -> put(k, v) }
            b.forEach { (k, v) -> put(k, v) }
        }.toString()
    }

    private suspend fun <T> withEndpointDiagnostics(
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        model: String,
        sessionId: String,
        purpose: String,
        block: suspend (OkHttpClient) -> T
    ): T {
        val synth = syntheticProviderConfig(ep, providers, model)
        val client = LlmHttpFactory.clientForConfig(synth, baseHttpClient)
        val hub = diagnostics
        if (hub == null) return block(client)
        return kotlinx.coroutines.withContext(
            RequestDiagnostics.binding.asContextElement(
                RequestBinding(
                    hub = hub,
                    labels = RequestLabels(synth),
                    sessionId = sessionId,
                    purpose = purpose
                )
            )
        ) {
            block(client)
        }
    }

    private fun buildAuthorizedRequest(
        url: String,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        apiKey: String,
        defaultAuthMode: ProviderAuthMode
    ): Request.Builder {
        if (isLocalOnlyMode() && !ProviderLocalityPolicy.isStrictlyLocalHost(url)) {
            throw LocalOnlyBlockedException("Local-only mode blocked external URL '$url' (0 requests sent).")
        }
        val synth = syntheticProviderConfig(ep, providers, ep.resolvedModel())
        val builder = Request.Builder()
        val finalUrl = LlmHttpFactory.applyProviderAuth(builder, url, synth, apiKey, defaultAuthMode)
        builder.url(finalUrl)
        LlmHttpFactory.applyCustomHeaders(builder, synth.customHeadersJson)
        return builder
    }

    private suspend fun isTaskPauseRequested(): Boolean =
        currentCoroutineContext()[com.forgemind.app.agent.tasks.TaskRunContext]?.gate?.shouldSkipPendingTool() == true

    private suspend fun delayOrPause(ms: Long): Boolean {
        val gate = currentCoroutineContext()[com.forgemind.app.agent.tasks.TaskRunContext]?.gate
        if (gate == null) {
            delay(ms)
            return false
        }
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            currentCoroutineContext().ensureActive()
            if (gate.shouldSkipPendingTool()) return true
            delay(minOf(200L, (end - System.currentTimeMillis()).coerceAtLeast(1L)))
        }
        return gate.shouldSkipPendingTool()
    }

    private suspend fun <T> executeCancellable(
        client: OkHttpClient,
        req: Request,
        onResponse: (okhttp3.Response, okhttp3.Call) -> T
    ): T = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (cont.isActive) {
                    if (call.isCanceled()) cont.cancel(CancellationException("Media HTTP request cancelled", e))
                    else cont.resumeWith(Result.failure(e))
                }
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                try {
                    val result = response.use { onResponse(it, call) }
                    if (cont.isActive) cont.resumeWith(Result.success(result))
                } catch (ce: CancellationException) {
                    if (cont.isActive) cont.cancel(ce)
                } catch (e: java.io.IOException) {
                    if (cont.isActive) {
                        if (call.isCanceled()) cont.cancel(CancellationException("Media HTTP stream cancelled", e))
                        else cont.resumeWith(Result.failure(e))
                    }
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWith(Result.failure(t))
                }
            }
        })
    }

    private suspend fun executeJsonPost(
        client: OkHttpClient,
        url: String,
        body: JsonObject,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        apiKey: String,
        defaultAuthMode: ProviderAuthMode = ProviderAuthMode.BEARER
    ): Pair<String, ByteArray> {
        val merged = LlmHttpFactory.mergeExtraBody(body, ep.extraBodyJson)
        val req = buildAuthorizedRequest(url, ep, providers, apiKey, defaultAuthMode)
            .post(merged.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return executeCancellable(client, req) { resp, _ ->
            val rawBytes = resp.body?.bytes() ?: ByteArray(0)
            val contentType = resp.header("Content-Type").orEmpty()
            if (!resp.isSuccessful) {
                val snippet = rawBytes.toString(Charsets.UTF_8).take(500)
                error("HTTP ${resp.code} from ${ep.name}: $snippet")
            }
            contentType to rawBytes
        }
    }

    private suspend fun executeAuthorizedGet(
        client: OkHttpClient,
        url: String,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        apiKey: String,
        defaultAuthMode: ProviderAuthMode = ProviderAuthMode.BEARER,
        maxBytes: Long = MAX_VIDEO_DOWNLOAD_BYTES
    ): Pair<String, ByteArray> {
        val req = buildAuthorizedRequest(url, ep, providers, apiKey, defaultAuthMode).get().build()
        return executeDownloadCall(client, req, ep.name, maxBytes)
    }

    private suspend fun downloadMediaUrl(
        client: OkHttpClient,
        url: String,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        apiKey: String,
        withAuth: Boolean,
        defaultAuthMode: ProviderAuthMode,
        maxBytes: Long
    ): DecodedMediaPayload {
        if (isLocalOnlyMode() && !ProviderLocalityPolicy.isStrictlyLocalHost(url)) {
            throw LocalOnlyBlockedException("Local-only mode blocked downloading external media URL '$url'.")
        }
        val req = if (withAuth) {
            buildAuthorizedRequest(url, ep, providers, apiKey, defaultAuthMode).get().build()
        } else {
            Request.Builder().url(url).get().build()
        }
        val (ct, bytes) = executeDownloadCall(client, req, ep.name, maxBytes)
        val mime = ct.substringBefore(';').trim().takeIf { it.startsWith("image/") || it.startsWith("video/") }
            ?: sniffMimeFromBytes(bytes, if (maxBytes == MAX_IMAGE_DOWNLOAD_BYTES) "image/png" else "video/mp4")
        return DecodedMediaPayload(bytes, mime)
    }

    private suspend fun executeDownloadCall(
        client: OkHttpClient,
        req: Request,
        label: String,
        maxBytes: Long
    ): Pair<String, ByteArray> = executeCancellable(client, req) { resp, call ->
        val ct = resp.header("Content-Type").orEmpty()
        if (!resp.isSuccessful) {
            val snippet = resp.body?.string().orEmpty().take(500)
            error("HTTP ${resp.code} downloading media from $label: $snippet")
        }
        val body = resp.body ?: error("Empty response body from $label")
        val contentLen = body.contentLength()
        if (contentLen > maxBytes) {
            error("Media response ($contentLen bytes) exceeds limit (${maxBytes / (1024 * 1024)} MiB).")
        }
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16_384)
        var total = 0L
        body.byteStream().use { stream ->
            while (true) {
                if (call.isCanceled()) throw CancellationException("Media download cancelled")
                val read = stream.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    error("Media stream exceeded limit (${maxBytes / (1024 * 1024)} MiB).")
                }
                out.write(buf, 0, read)
            }
        }
        ct to out.toByteArray()
    }

    // =========================================================================
    // IMAGE PROTOCOLS
    // =========================================================================

    private suspend fun executeOpenAiImage(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        url: String,
        apiKey: String,
        model: String,
        req: ImageGenerationRequest,
        count: Int
    ): Pair<List<DecodedMediaPayload>, String?> {
        val (ct, rawBytes) = if (req.sourceImageBytes != null) {
            val editUrl = when {
                url.endsWith("/images/generations") -> url.removeSuffix("/images/generations") + "/images/edits"
                url.endsWith("/images/edits") -> url
                else -> url
            }
            val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("prompt", req.prompt)
                .addFormDataPart("n", count.toString())
                .addFormDataPart(
                    "image",
                    req.sourceImageName.ifBlank { "source.png" },
                    req.sourceImageBytes.toRequestBody(req.sourceImageMime.toMediaType())
                )
            if (model.isNotBlank()) mp.addFormDataPart("model", model)
            (req.size ?: ep.defaultSize).takeIf { it.isNotBlank() }?.let { mp.addFormDataPart("size", it) }
            req.quality?.takeIf { it.isNotBlank() }?.let { mp.addFormDataPart("quality", it) }
            val httpReq = buildAuthorizedRequest(editUrl, ep, providers, apiKey, ProviderAuthMode.BEARER)
                .post(mp.build())
                .build()
            executeCancellable(client, httpReq) { resp, _ ->
                val b = resp.body?.bytes() ?: ByteArray(0)
                if (!resp.isSuccessful) error("HTTP ${resp.code} from ${ep.name}: ${b.toString(Charsets.UTF_8).take(500)}")
                resp.header("Content-Type").orEmpty() to b
            }
        } else {
            val body = buildJsonObject {
                if (model.isNotBlank()) put("model", JsonPrimitive(model))
                put("prompt", JsonPrimitive(req.prompt))
                put("n", JsonPrimitive(count))
                val sz = req.size?.takeIf { it.isNotBlank() } ?: ep.defaultSize.takeIf { it.isNotBlank() }
                if (sz != null) put("size", JsonPrimitive(sz))
                req.quality?.takeIf { it.isNotBlank() }?.let { put("quality", JsonPrimitive(it)) }
                req.style?.takeIf { it.isNotBlank() }?.let { put("style", JsonPrimitive(it)) }
            }
            executeJsonPost(client, url, body, ep, providers, apiKey, ProviderAuthMode.BEARER)
        }
        return parseImageResponse(client, ep, providers, apiKey, ct, rawBytes, defaultAuthMode = ProviderAuthMode.BEARER)
    }

    private suspend fun executeOpenRouterChatImage(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        url: String,
        apiKey: String,
        model: String,
        req: ImageGenerationRequest
    ): Pair<List<DecodedMediaPayload>, String?> {
        val userContent: JsonElement = if (req.sourceImageBytes != null) {
            val b64 = Base64.getEncoder().encodeToString(req.sourceImageBytes)
            buildJsonArray {
                add(buildJsonObject {
                    put("type", JsonPrimitive("text"))
                    put("text", JsonPrimitive(req.prompt))
                })
                add(buildJsonObject {
                    put("type", JsonPrimitive("image_url"))
                    put("image_url", buildJsonObject {
                        put("url", JsonPrimitive("data:${req.sourceImageMime};base64,$b64"))
                    })
                })
            }
        } else {
            JsonPrimitive(req.prompt)
        }
        val body = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("modalities", buildJsonArray {
                add(JsonPrimitive("image"))
                add(JsonPrimitive("text"))
            })
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", JsonPrimitive("user"))
                    put("content", userContent)
                })
            })
            val aspect = req.aspectRatio?.takeIf { it.isNotBlank() } ?: ep.defaultAspectRatio.takeIf { it.isNotBlank() }
            if (aspect != null) {
                put("image_config", buildJsonObject {
                    put("aspect_ratio", JsonPrimitive(aspect))
                })
            }
        }
        val (ct, rawBytes) = executeJsonPost(client, url, body, ep, providers, apiKey, ProviderAuthMode.BEARER)
        return parseImageResponse(client, ep, providers, apiKey, ct, rawBytes, defaultAuthMode = ProviderAuthMode.BEARER)
    }

    private suspend fun executeVeniceImage(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        url: String,
        apiKey: String,
        model: String,
        req: ImageGenerationRequest
    ): Pair<List<DecodedMediaPayload>, String?> {
        val wh = parseSizeWidthHeight(req.size ?: ep.defaultSize)
        val body = buildJsonObject {
            if (model.isNotBlank()) put("model", JsonPrimitive(model))
            put("prompt", JsonPrimitive(req.prompt))
            req.negativePrompt?.takeIf { it.isNotBlank() }?.let { put("negative_prompt", JsonPrimitive(it)) }
            if (wh != null) {
                put("width", JsonPrimitive(wh.first))
                put("height", JsonPrimitive(wh.second))
            }
            req.seed?.let { put("seed", JsonPrimitive(it)) }
            put("format", JsonPrimitive("png"))
            put("hide_watermark", JsonPrimitive(true))
            put("safe_mode", JsonPrimitive(false))
        }
        val (ct, rawBytes) = executeJsonPost(client, url, body, ep, providers, apiKey, ProviderAuthMode.BEARER)
        return parseImageResponse(client, ep, providers, apiKey, ct, rawBytes, defaultAuthMode = ProviderAuthMode.BEARER)
    }

    private suspend fun executeGeminiImage(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        baseUrl: String,
        apiKey: String,
        model: String,
        req: ImageGenerationRequest,
        count: Int
    ): Pair<List<DecodedMediaPayload>, String?> {
        val cleanBase = baseUrl.trimEnd('/')
        val cleanModel = model.removePrefix("models/")
        val isImagenPredict = cleanModel.startsWith("imagen", ignoreCase = true) && req.sourceImageBytes == null
        val (endpointUrl, body) = if (isImagenPredict) {
            val targetUrl = if (cleanBase.contains(":predict")) cleanBase else "$cleanBase/models/$cleanModel:predict"
            val payload = buildJsonObject {
                put("instances", buildJsonArray {
                    add(buildJsonObject { put("prompt", JsonPrimitive(req.prompt)) })
                })
                put("parameters", buildJsonObject {
                    put("sampleCount", JsonPrimitive(count))
                    val aspect = req.aspectRatio?.takeIf { it.isNotBlank() } ?: ep.defaultAspectRatio.takeIf { it.isNotBlank() }
                    if (aspect != null) put("aspectRatio", JsonPrimitive(aspect))
                })
            }
            targetUrl to payload
        } else {
            val targetUrl = if (cleanBase.contains(":generateContent")) cleanBase else "$cleanBase/models/$cleanModel:generateContent"
            val parts = buildJsonArray {
                add(buildJsonObject { put("text", JsonPrimitive(req.prompt)) })
                if (req.sourceImageBytes != null) {
                    add(buildJsonObject {
                        put("inlineData", buildJsonObject {
                            put("mimeType", JsonPrimitive(req.sourceImageMime))
                            put("data", JsonPrimitive(Base64.getEncoder().encodeToString(req.sourceImageBytes)))
                        })
                    })
                }
            }
            val payload = buildJsonObject {
                put("contents", buildJsonArray {
                    add(buildJsonObject { put("parts", parts) })
                })
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray {
                        add(JsonPrimitive("IMAGE"))
                        add(JsonPrimitive("TEXT"))
                    })
                })
            }
            targetUrl to payload
        }
        val reqBuilder = buildAuthorizedRequest(endpointUrl, ep, providers, apiKey, ProviderAuthMode.NONE)
        if (ep.authMode == ProviderAuthMode.AUTO && apiKey.isNotBlank()) {
            reqBuilder.header("x-goog-api-key", apiKey)
        }
        val merged = LlmHttpFactory.mergeExtraBody(body, ep.extraBodyJson)
        val httpReq = reqBuilder.post(merged.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
        val (ct, rawBytes) = executeCancellable(client, httpReq) { resp, _ ->
            val b = resp.body?.bytes() ?: ByteArray(0)
            if (!resp.isSuccessful) error("HTTP ${resp.code} from ${ep.name}: ${b.toString(Charsets.UTF_8).take(500)}")
            resp.header("Content-Type").orEmpty() to b
        }
        return parseImageResponse(client, ep, providers, apiKey, ct, rawBytes, defaultAuthMode = ProviderAuthMode.NONE)
    }

    private suspend fun executeCustomImage(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        url: String,
        apiKey: String,
        model: String,
        req: ImageGenerationRequest,
        count: Int
    ): Pair<List<DecodedMediaPayload>, String?> {
        val wh = parseSizeWidthHeight(req.size ?: ep.defaultSize)
        val body = buildJsonObject {
            put("prompt", JsonPrimitive(req.prompt))
            if (model.isNotBlank()) put("model", JsonPrimitive(model))
            req.negativePrompt?.takeIf { it.isNotBlank() }?.let { put("negative_prompt", JsonPrimitive(it)) }
            if (count > 1) put("n", JsonPrimitive(count))
            val sz = req.size?.takeIf { it.isNotBlank() } ?: ep.defaultSize.takeIf { it.isNotBlank() }
            if (sz != null) put("size", JsonPrimitive(sz))
            if (wh != null) {
                put("width", JsonPrimitive(wh.first))
                put("height", JsonPrimitive(wh.second))
            }
            val aspect = req.aspectRatio?.takeIf { it.isNotBlank() } ?: ep.defaultAspectRatio.takeIf { it.isNotBlank() }
            if (aspect != null) put("aspect_ratio", JsonPrimitive(aspect))
            req.seed?.let { put("seed", JsonPrimitive(it)) }
            if (req.sourceImageBytes != null) {
                val b64 = Base64.getEncoder().encodeToString(req.sourceImageBytes)
                put("image_base64", JsonPrimitive(b64))
                put("init_images", buildJsonArray { add(JsonPrimitive("data:${req.sourceImageMime};base64,$b64")) })
            }
        }
        val defaultAuth = if (apiKey.isNotBlank()) ProviderAuthMode.BEARER else ProviderAuthMode.NONE
        val (ct, rawBytes) = executeJsonPost(client, url, body, ep, providers, apiKey, defaultAuth)
        return parseImageResponse(client, ep, providers, apiKey, ct, rawBytes, defaultAuthMode = defaultAuth)
    }

    private suspend fun parseImageResponse(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        apiKey: String,
        contentType: String,
        rawBytes: ByteArray,
        defaultAuthMode: ProviderAuthMode
    ): Pair<List<DecodedMediaPayload>, String?> {
        if (contentType.lowercase().startsWith("image/")) {
            val mime = contentType.substringBefore(';').trim()
            return listOf(DecodedMediaPayload(rawBytes, mime)) to null
        }
        val root = runCatching { LlmHttpFactory.json.parseToJsonElement(rawBytes.toString(Charsets.UTF_8)) }.getOrNull()
            ?: error("Non-JSON response from ${ep.name}: ${rawBytes.toString(Charsets.UTF_8).take(300)}")
        val results = mutableListOf<DecodedMediaPayload>()
        var revisedPrompt: String? = null

        suspend fun addFromStringValue(rawVal: String, defaultMime: String = "image/png") {
            val s = rawVal.trim()
            if (s.isEmpty()) return
            val dataMatch = DATA_URI_REGEX.find(s)
            if (dataMatch != null) {
                val mime = dataMatch.groupValues[1]
                val b64 = dataMatch.groupValues[2].replace(Regex("\\s+"), "")
                val decoded = Base64.getDecoder().decode(b64)
                results += DecodedMediaPayload(decoded, sniffMimeFromBytes(decoded, mime))
                return
            }
            if (s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)) {
                results += downloadMediaUrl(client, s, ep, providers, apiKey, withAuth = false, defaultAuthMode = defaultAuthMode, maxBytes = MAX_IMAGE_DOWNLOAD_BYTES)
                return
            }
            // Pure base64 image string (e.g. OpenAI b64_json, Venice images[], A1111 images[], Imagen bytesBase64Encoded)
            if (s.length >= 64) {
                runCatching {
                    val decoded = Base64.getDecoder().decode(s.replace(Regex("\\s+"), ""))
                    if (decoded.isNotEmpty()) {
                        results += DecodedMediaPayload(decoded, sniffMimeFromBytes(decoded, defaultMime))
                    }
                }
            }
        }

        // 1. User-specified custom outputJsonPath takes priority
        if (ep.outputJsonPath.isNotBlank()) {
            val hit = extractJsonPath(root, ep.outputJsonPath)
            when (hit) {
                is JsonPrimitive -> hit.contentOrNull?.let { addFromStringValue(it) }
                is JsonArray -> hit.forEach { el -> (el as? JsonPrimitive)?.contentOrNull?.let { addFromStringValue(it) } }
                else -> {}
            }
            if (results.isNotEmpty()) return results to revisedPrompt
        }

        val obj = root as? JsonObject ?: return results to revisedPrompt

        // 2. OpenAI Images format: data: [{b64_json | url, revised_prompt}]
        (obj["data"] as? JsonArray)?.forEach { item ->
            val o = item as? JsonObject ?: return@forEach
            if (revisedPrompt == null) revisedPrompt = o["revised_prompt"]?.jsonPrimitive?.contentOrNull
            o["b64_json"]?.jsonPrimitive?.contentOrNull?.let { addFromStringValue(it) }
                ?: o["url"]?.jsonPrimitive?.contentOrNull?.let { addFromStringValue(it) }
        }

        // 3. Venice / A1111 / fal / generic format: images: ["base64" | {url | b64_json}]
        if (results.isEmpty()) {
            (obj["images"] as? JsonArray)?.forEach { item ->
                when (item) {
                    is JsonPrimitive -> item.contentOrNull?.let { addFromStringValue(it) }
                    is JsonObject -> {
                        item["b64_json"]?.jsonPrimitive?.contentOrNull?.let { addFromStringValue(it) }
                            ?: item["base64"]?.jsonPrimitive?.contentOrNull?.let { addFromStringValue(it) }
                            ?: item["url"]?.jsonPrimitive?.contentOrNull?.let { addFromStringValue(it) }
                    }
                    else -> {}
                }
            }
        }

        // 4. OpenRouter chat/completions image format: choices[].message.images[] / choices[].message.content[]
        if (results.isEmpty()) {
            (obj["choices"] as? JsonArray)?.forEach { ch ->
                val msg = (ch as? JsonObject)?.get("message") as? JsonObject ?: return@forEach
                (msg["images"] as? JsonArray)?.forEach { imgEl ->
                    when (imgEl) {
                        is JsonPrimitive -> imgEl.contentOrNull?.let { addFromStringValue(it) }
                        is JsonObject -> {
                            val nestedUrl = (imgEl["image_url"] as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull
                                ?: imgEl["url"]?.jsonPrimitive?.contentOrNull
                                ?: imgEl["b64_json"]?.jsonPrimitive?.contentOrNull
                            nestedUrl?.let { addFromStringValue(it) }
                        }
                        else -> {}
                    }
                }
                when (val contentEl = msg["content"]) {
                    is JsonArray -> contentEl.forEach { part ->
                        val pObj = part as? JsonObject ?: return@forEach
                        val partUrl = (pObj["image_url"] as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull
                            ?: pObj["url"]?.jsonPrimitive?.contentOrNull
                        partUrl?.let { addFromStringValue(it) }
                    }
                    is JsonPrimitive -> {
                        val txt = contentEl.contentOrNull.orEmpty()
                        if (txt.isNotBlank() && revisedPrompt == null) revisedPrompt = txt.take(400)
                        DATA_URI_REGEX.findAll(txt).forEach { m -> addFromStringValue(m.value) }
                    }
                    else -> {}
                }
            }
        }

        // 5. Google Imagen predict format: predictions[].bytesBase64Encoded
        if (results.isEmpty()) {
            (obj["predictions"] as? JsonArray)?.forEach { pred ->
                val pObj = pred as? JsonObject ?: return@forEach
                val mime = pObj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/png"
                pObj["bytesBase64Encoded"]?.jsonPrimitive?.contentOrNull?.let { addFromStringValue(it, mime) }
            }
        }

        // 6. Google Gemini generateContent format: candidates[].content.parts[].inlineData
        if (results.isEmpty()) {
            (obj["candidates"] as? JsonArray)?.forEach { cand ->
                val parts = ((cand as? JsonObject)?.get("content") as? JsonObject)?.get("parts") as? JsonArray ?: return@forEach
                parts.forEach { part ->
                    val pObj = part as? JsonObject ?: return@forEach
                    val inline = (pObj["inlineData"] ?: pObj["inline_data"]) as? JsonObject
                    if (inline != null) {
                        val mime = inline["mimeType"]?.jsonPrimitive?.contentOrNull
                            ?: inline["mime_type"]?.jsonPrimitive?.contentOrNull ?: "image/png"
                        inline["data"]?.jsonPrimitive?.contentOrNull?.let { addFromStringValue(it, mime) }
                    } else if (revisedPrompt == null) {
                        pObj["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { revisedPrompt = it.take(400) }
                    }
                }
            }
        }

        // 7. Generic fallback keys: image, url, output, b64_json
        if (results.isEmpty()) {
            listOf("image", "b64_json", "url", "output").forEach { key ->
                when (val v = obj[key]) {
                    is JsonPrimitive -> v.contentOrNull?.let { addFromStringValue(it) }
                    is JsonArray -> v.forEach { el -> (el as? JsonPrimitive)?.contentOrNull?.let { addFromStringValue(it) } }
                    else -> {}
                }
            }
        }

        return results to revisedPrompt
    }

    // =========================================================================
    // VIDEO PROTOCOLS (SUBMIT + POLL + DOWNLOAD)
    // =========================================================================

    private suspend fun executeOpenAiVideo(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        url: String,
        apiKey: String,
        model: String,
        req: VideoGenerationRequest,
        pollOnlyJobId: String?,
        waitBudgetMs: Long
    ): VideoExecutionOutcome {
        val baseUrl = url.trimEnd('/')
        val jobId = pollOnlyJobId ?: run {
            val body = buildJsonObject {
                if (model.isNotBlank()) put("model", JsonPrimitive(model))
                put("prompt", JsonPrimitive(req.prompt))
                val dur = (req.durationSeconds ?: ep.defaultDurationSeconds).coerceIn(1, 60)
                put("seconds", JsonPrimitive(dur.toString()))
                val res = req.resolution?.takeIf { it.isNotBlank() } ?: ep.defaultResolution.takeIf { it.isNotBlank() }
                if (res != null) put("size", JsonPrimitive(mapAspectResolutionToSize(req.aspectRatio ?: ep.defaultAspectRatio, res)))
                if (req.sourceImageBytes != null) {
                    val b64 = Base64.getEncoder().encodeToString(req.sourceImageBytes)
                    put("input_reference", JsonPrimitive("data:${req.sourceImageMime};base64,$b64"))
                }
            }
            val (_, rawBytes) = executeJsonPost(client, baseUrl, body, ep, providers, apiKey, ProviderAuthMode.BEARER)
            val root = LlmHttpFactory.json.parseToJsonElement(rawBytes.toString(Charsets.UTF_8)).jsonObject
            root["id"]?.jsonPrimitive?.contentOrNull ?: error("OpenAI video submit returned no job id: ${rawBytes.toString(Charsets.UTF_8).take(300)}")
        }

        val deadline = System.currentTimeMillis() + waitBudgetMs
        var lastStatus = "queued"
        while (true) {
            currentCoroutineContext().ensureActive()
            val statusUrl = appendPathSegmentsPreservingQuery(baseUrl, jobId)
            val (_, rawBytes) = executeAuthorizedGet(client, statusUrl, ep, providers, apiKey, ProviderAuthMode.BEARER, MAX_IMAGE_DOWNLOAD_BYTES)
            val obj = LlmHttpFactory.json.parseToJsonElement(rawBytes.toString(Charsets.UTF_8)).jsonObject
            lastStatus = obj["status"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            when (lastStatus) {
                "completed", "succeeded", "done" -> {
                    val directUrl = obj["url"]?.jsonPrimitive?.contentOrNull
                        ?: obj["video_url"]?.jsonPrimitive?.contentOrNull
                        ?: obj["download_url"]?.jsonPrimitive?.contentOrNull
                    val payload = if (!directUrl.isNullOrBlank()) {
                        downloadMediaUrl(client, directUrl, ep, providers, apiKey, withAuth = false, defaultAuthMode = ProviderAuthMode.BEARER, maxBytes = MAX_VIDEO_DOWNLOAD_BYTES)
                    } else {
                        val contentUrl = appendPathSegmentsPreservingQuery(statusUrl, "content")
                        downloadMediaUrl(client, contentUrl, ep, providers, apiKey, withAuth = true, defaultAuthMode = ProviderAuthMode.BEARER, maxBytes = MAX_VIDEO_DOWNLOAD_BYTES)
                    }
                    return VideoExecutionOutcome(completed = true, jobId = jobId, statusLabel = lastStatus, payloads = listOf(payload))
                }
                "failed", "error", "cancelled", "canceled" -> {
                    val errText = obj["error"]?.toString()?.take(400) ?: "Video job failed with status '$lastStatus'"
                    error(errText)
                }
            }
            if (isTaskPauseRequested()) {
                return VideoExecutionOutcome(completed = false, jobId = jobId, statusLabel = "paused_in_progress")
            }
            if (System.currentTimeMillis() >= deadline) {
                return VideoExecutionOutcome(completed = false, jobId = jobId, statusLabel = lastStatus.ifBlank { "in_progress" })
            }
            if (delayOrPause(pollIntervalMs(waitBudgetMs))) {
                return VideoExecutionOutcome(completed = false, jobId = jobId, statusLabel = "paused_in_progress")
            }
        }
    }

    private suspend fun executeVeniceVideo(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        url: String,
        apiKey: String,
        model: String,
        req: VideoGenerationRequest,
        pollOnlyJobId: String?,
        waitBudgetMs: Long
    ): VideoExecutionOutcome {
        val queueUrl = url.trimEnd('/')
        val retrieveUrl = replaceOrAppendVeniceRetrieve(queueUrl)
        val queueId = pollOnlyJobId ?: run {
            val dur = (req.durationSeconds ?: ep.defaultDurationSeconds).coerceIn(1, 60)
            val body = buildJsonObject {
                if (model.isNotBlank()) put("model", JsonPrimitive(model))
                put("prompt", JsonPrimitive(req.prompt))
                req.negativePrompt?.takeIf { it.isNotBlank() }?.let { put("negative_prompt", JsonPrimitive(it)) }
                put("duration", JsonPrimitive("${dur}s"))
                val aspect = req.aspectRatio?.takeIf { it.isNotBlank() } ?: ep.defaultAspectRatio.takeIf { it.isNotBlank() }
                if (aspect != null) put("aspect_ratio", JsonPrimitive(aspect))
                val res = req.resolution?.takeIf { it.isNotBlank() } ?: ep.defaultResolution.takeIf { it.isNotBlank() }
                if (res != null) put("resolution", JsonPrimitive(res))
                req.audio?.let { put("audio", JsonPrimitive(it)) }
                if (req.sourceImageBytes != null) {
                    val b64 = Base64.getEncoder().encodeToString(req.sourceImageBytes)
                    put("image_url", JsonPrimitive("data:${req.sourceImageMime};base64,$b64"))
                }
            }
            val (_, rawBytes) = executeJsonPost(client, queueUrl, body, ep, providers, apiKey, ProviderAuthMode.BEARER)
            val root = LlmHttpFactory.json.parseToJsonElement(rawBytes.toString(Charsets.UTF_8)).jsonObject
            root["queue_id"]?.jsonPrimitive?.contentOrNull
                ?: root["id"]?.jsonPrimitive?.contentOrNull
                ?: error("Venice video queue returned no queue_id: ${rawBytes.toString(Charsets.UTF_8).take(300)}")
        }

        val deadline = System.currentTimeMillis() + waitBudgetMs
        var lastStatus = "PROCESSING"
        while (true) {
            currentCoroutineContext().ensureActive()
            val pollBody = buildJsonObject {
                if (model.isNotBlank()) put("model", JsonPrimitive(model))
                put("queue_id", JsonPrimitive(queueId))
                put("delete_media_on_completion", JsonPrimitive(true))
            }
            val (ct, rawBytes) = executeJsonPost(client, retrieveUrl, pollBody, ep, providers, apiKey, ProviderAuthMode.BEARER)
            if (ct.lowercase().startsWith("video/") || ct.lowercase().startsWith("application/octet-stream")) {
                val mime = ct.substringBefore(';').trim().takeIf { it.startsWith("video/") }
                    ?: sniffMimeFromBytes(rawBytes, "video/mp4")
                return VideoExecutionOutcome(completed = true, jobId = queueId, statusLabel = "completed", payloads = listOf(DecodedMediaPayload(rawBytes, mime)))
            }
            val obj = runCatching { LlmHttpFactory.json.parseToJsonElement(rawBytes.toString(Charsets.UTF_8)).jsonObject }.getOrNull()
            if (obj != null) {
                lastStatus = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val directUrl = obj["url"]?.jsonPrimitive?.contentOrNull
                    ?: obj["video_url"]?.jsonPrimitive?.contentOrNull
                    ?: (obj["video"] as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull
                if (!directUrl.isNullOrBlank()) {
                    val payload = downloadMediaUrl(client, directUrl, ep, providers, apiKey, withAuth = false, defaultAuthMode = ProviderAuthMode.BEARER, maxBytes = MAX_VIDEO_DOWNLOAD_BYTES)
                    return VideoExecutionOutcome(completed = true, jobId = queueId, statusLabel = "completed", payloads = listOf(payload))
                }
                if (lastStatus.equals("FAILED", ignoreCase = true) || lastStatus.equals("ERROR", ignoreCase = true)) {
                    error(obj["error"]?.toString()?.take(400) ?: "Venice video generation failed")
                }
            }
            if (isTaskPauseRequested()) {
                return VideoExecutionOutcome(completed = false, jobId = queueId, statusLabel = "paused_in_progress")
            }
            if (System.currentTimeMillis() >= deadline) {
                return VideoExecutionOutcome(completed = false, jobId = queueId, statusLabel = lastStatus.ifBlank { "PROCESSING" })
            }
            if (delayOrPause(pollIntervalMs(waitBudgetMs))) {
                return VideoExecutionOutcome(completed = false, jobId = queueId, statusLabel = "paused_in_progress")
            }
        }
    }

    private suspend fun executeGeminiVeo(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        baseUrl: String,
        apiKey: String,
        model: String,
        req: VideoGenerationRequest,
        pollOnlyJobId: String?,
        waitBudgetMs: Long
    ): VideoExecutionOutcome {
        val cleanBase = baseUrl.trimEnd('/')
        val cleanModel = model.removePrefix("models/")
        val opName = pollOnlyJobId ?: run {
            val submitUrl = if (cleanBase.contains(":predictLongRunning")) cleanBase else "$cleanBase/models/$cleanModel:predictLongRunning"
            val instance = buildJsonObject {
                put("prompt", JsonPrimitive(req.prompt))
                if (req.sourceImageBytes != null) {
                    put("image", buildJsonObject {
                        put("bytesBase64Encoded", JsonPrimitive(Base64.getEncoder().encodeToString(req.sourceImageBytes)))
                        put("mimeType", JsonPrimitive(req.sourceImageMime))
                    })
                }
            }
            val body = buildJsonObject {
                put("instances", buildJsonArray { add(instance) })
                put("parameters", buildJsonObject {
                    val aspect = req.aspectRatio?.takeIf { it.isNotBlank() } ?: ep.defaultAspectRatio.takeIf { it.isNotBlank() }
                    if (aspect != null) put("aspectRatio", JsonPrimitive(aspect))
                    req.durationSeconds?.let { put("durationSeconds", JsonPrimitive(it.coerceIn(1, 60))) }
                    req.negativePrompt?.takeIf { it.isNotBlank() }?.let { put("negativePrompt", JsonPrimitive(it)) }
                })
            }
            val merged = LlmHttpFactory.mergeExtraBody(body, ep.extraBodyJson)
            val httpReq = buildAuthorizedRequest(submitUrl, ep, providers, apiKey, ProviderAuthMode.NONE).apply {
                if (ep.authMode == ProviderAuthMode.AUTO && apiKey.isNotBlank()) header("x-goog-api-key", apiKey)
            }.post(merged.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
            val raw = executeCancellable(client, httpReq) { resp, _ ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code} from ${ep.name}: ${txt.take(500)}")
                txt
            }
            LlmHttpFactory.json.parseToJsonElement(raw).jsonObject["name"]?.jsonPrimitive?.contentOrNull
                ?: error("Gemini Veo returned no operation name: ${raw.take(300)}")
        }

        val deadline = System.currentTimeMillis() + waitBudgetMs
        while (true) {
            currentCoroutineContext().ensureActive()
            val pollUrl = if (opName.startsWith("http://") || opName.startsWith("https://")) opName else "$cleanBase/${opName.trimStart('/')}"
            val pollReq = buildAuthorizedRequest(pollUrl, ep, providers, apiKey, ProviderAuthMode.NONE).apply {
                if (ep.authMode == ProviderAuthMode.AUTO && apiKey.isNotBlank()) header("x-goog-api-key", apiKey)
            }.get().build()
            val raw = executeCancellable(client, pollReq) { resp, _ ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code} polling ${ep.name}: ${txt.take(500)}")
                txt
            }
            val obj = LlmHttpFactory.json.parseToJsonElement(raw).jsonObject
            val done = obj["done"]?.jsonPrimitive?.contentOrNull?.equals("true", ignoreCase = true) == true
            if (done) {
                obj["error"]?.let { errEl -> error("Gemini Veo failed: ${errEl.toString().take(400)}") }
                val videoUri = extractJsonPath(obj, "response.generateVideoResponse.generatedSamples.0.video.uri")?.jsonPrimitive?.contentOrNull
                    ?: extractJsonPath(obj, "response.generatedVideos.0.video.uri")?.jsonPrimitive?.contentOrNull
                    ?: extractJsonPath(obj, "response.predictions.0.videoUri")?.jsonPrimitive?.contentOrNull
                val videoB64 = extractJsonPath(obj, "response.predictions.0.bytesBase64Encoded")?.jsonPrimitive?.contentOrNull
                val payloads = mutableListOf<DecodedMediaPayload>()
                if (!videoUri.isNullOrBlank()) {
                    if (isLocalOnlyMode() && !ProviderLocalityPolicy.isStrictlyLocalHost(videoUri)) {
                        throw LocalOnlyBlockedException("Local-only mode blocked external video download '$videoUri'.")
                    }
                    val dlReq = Request.Builder().url(videoUri).apply {
                        if (apiKey.isNotBlank()) header("x-goog-api-key", apiKey)
                    }.get().build()
                    val (ct, bytes) = executeDownloadCall(client, dlReq, ep.name, MAX_VIDEO_DOWNLOAD_BYTES)
                    val mime = ct.substringBefore(';').trim().takeIf { it.startsWith("video/") } ?: sniffMimeFromBytes(bytes, "video/mp4")
                    payloads += DecodedMediaPayload(bytes, mime)
                } else if (!videoB64.isNullOrBlank()) {
                    val bytes = Base64.getDecoder().decode(videoB64.replace(Regex("\\s+"), ""))
                    payloads += DecodedMediaPayload(bytes, sniffMimeFromBytes(bytes, "video/mp4"))
                }
                return VideoExecutionOutcome(completed = true, jobId = opName, statusLabel = "done", payloads = payloads)
            }
            if (isTaskPauseRequested()) {
                return VideoExecutionOutcome(completed = false, jobId = opName, statusLabel = "paused_in_progress")
            }
            if (System.currentTimeMillis() >= deadline) {
                return VideoExecutionOutcome(completed = false, jobId = opName, statusLabel = "running")
            }
            if (delayOrPause(pollIntervalMs(waitBudgetMs))) {
                return VideoExecutionOutcome(completed = false, jobId = opName, statusLabel = "paused_in_progress")
            }
        }
    }

    private suspend fun executeCustomVideo(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        url: String,
        apiKey: String,
        model: String,
        req: VideoGenerationRequest,
        pollOnlyJobId: String?,
        waitBudgetMs: Long
    ): VideoExecutionOutcome {
        val defaultAuth = if (apiKey.isNotBlank()) ProviderAuthMode.BEARER else ProviderAuthMode.NONE
        var currentJobId = pollOnlyJobId

        if (currentJobId == null) {
            val body = buildJsonObject {
                put("prompt", JsonPrimitive(req.prompt))
                if (model.isNotBlank()) put("model", JsonPrimitive(model))
                req.negativePrompt?.takeIf { it.isNotBlank() }?.let { put("negative_prompt", JsonPrimitive(it)) }
                val dur = (req.durationSeconds ?: ep.defaultDurationSeconds).coerceIn(1, 60)
                put("duration", JsonPrimitive(dur))
                val aspect = req.aspectRatio?.takeIf { it.isNotBlank() } ?: ep.defaultAspectRatio.takeIf { it.isNotBlank() }
                if (aspect != null) put("aspect_ratio", JsonPrimitive(aspect))
                val res = req.resolution?.takeIf { it.isNotBlank() } ?: ep.defaultResolution.takeIf { it.isNotBlank() }
                if (res != null) put("resolution", JsonPrimitive(res))
                req.seed?.let { put("seed", JsonPrimitive(it)) }
                if (req.sourceImageBytes != null) {
                    val b64 = Base64.getEncoder().encodeToString(req.sourceImageBytes)
                    put("image_url", JsonPrimitive("data:${req.sourceImageMime};base64,$b64"))
                }
            }
            val (ct, rawBytes) = executeJsonPost(client, url, body, ep, providers, apiKey, defaultAuth)
            if (ct.lowercase().startsWith("video/")) {
                return VideoExecutionOutcome(
                    completed = true,
                    jobId = null,
                    statusLabel = "completed",
                    payloads = listOf(DecodedMediaPayload(rawBytes, ct.substringBefore(';').trim()))
                )
            }
            val root = LlmHttpFactory.json.parseToJsonElement(rawBytes.toString(Charsets.UTF_8))
            val immediate = extractVideoFromJson(client, ep, providers, apiKey, root, defaultAuth)
            if (immediate.isNotEmpty()) {
                return VideoExecutionOutcome(completed = true, jobId = null, statusLabel = "completed", payloads = immediate)
            }
            val obj = root as? JsonObject ?: error("Unexpected non-object response from ${ep.name}")
            currentJobId = (if (ep.jobIdJsonPath.isNotBlank()) extractJsonPath(root, ep.jobIdJsonPath)?.jsonPrimitive?.contentOrNull else null)
                ?: obj["id"]?.jsonPrimitive?.contentOrNull
                ?: obj["job_id"]?.jsonPrimitive?.contentOrNull
                ?: obj["request_id"]?.jsonPrimitive?.contentOrNull
                ?: obj["queue_id"]?.jsonPrimitive?.contentOrNull
                ?: error("Custom video submit returned neither media nor job id: ${rawBytes.toString(Charsets.UTF_8).take(300)}")
        }

        val tpl = ep.statusUrlTemplate.takeIf { it.isNotBlank() }
            ?: "${url.trimEnd('/')}/{id}"
        val deadline = System.currentTimeMillis() + waitBudgetMs
        var lastStatus = "processing"
        while (true) {
            currentCoroutineContext().ensureActive()
            val pollUrl = if ("{id}" in tpl) tpl.replace("{id}", URLEncoder.encode(currentJobId, "UTF-8")) else "$tpl/$currentJobId"
            val (ct, rawBytes) = executeAuthorizedGet(client, pollUrl, ep, providers, apiKey, defaultAuth, MAX_VIDEO_DOWNLOAD_BYTES)
            if (ct.lowercase().startsWith("video/")) {
                return VideoExecutionOutcome(
                    completed = true,
                    jobId = currentJobId,
                    statusLabel = "completed",
                    payloads = listOf(DecodedMediaPayload(rawBytes, ct.substringBefore(';').trim()))
                )
            }
            val root = LlmHttpFactory.json.parseToJsonElement(rawBytes.toString(Charsets.UTF_8))
            val obj = root as? JsonObject
            lastStatus = obj?.get("status")?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            if (lastStatus in setOf("failed", "error", "cancelled", "canceled")) {
                error(obj?.get("error")?.toString()?.take(400) ?: "Video job '$currentJobId' failed with status '$lastStatus'")
            }
            val extracted = extractVideoFromJson(client, ep, providers, apiKey, root, defaultAuth)
            if (extracted.isNotEmpty()) {
                return VideoExecutionOutcome(completed = true, jobId = currentJobId, statusLabel = lastStatus.ifBlank { "completed" }, payloads = extracted)
            }
            if (isTaskPauseRequested()) {
                return VideoExecutionOutcome(completed = false, jobId = currentJobId, statusLabel = "paused_in_progress")
            }
            if (System.currentTimeMillis() >= deadline) {
                return VideoExecutionOutcome(completed = false, jobId = currentJobId, statusLabel = lastStatus.ifBlank { "processing" })
            }
            if (delayOrPause(pollIntervalMs(waitBudgetMs))) {
                return VideoExecutionOutcome(completed = false, jobId = currentJobId, statusLabel = "paused_in_progress")
            }
        }
    }

    private suspend fun extractVideoFromJson(
        client: OkHttpClient,
        ep: MediaEndpointConfig,
        providers: Map<String, ProviderConfig>,
        apiKey: String,
        root: JsonElement,
        defaultAuthMode: ProviderAuthMode
    ): List<DecodedMediaPayload> {
        val out = mutableListOf<DecodedMediaPayload>()
        suspend fun accept(raw: String) {
            val s = raw.trim()
            if (s.isEmpty()) return
            val dataMatch = DATA_URI_REGEX.find(s)
            if (dataMatch != null) {
                val decoded = Base64.getDecoder().decode(dataMatch.groupValues[2].replace(Regex("\\s+"), ""))
                out += DecodedMediaPayload(decoded, sniffMimeFromBytes(decoded, dataMatch.groupValues[1]))
            } else if (s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)) {
                out += downloadMediaUrl(client, s, ep, providers, apiKey, withAuth = false, defaultAuthMode = defaultAuthMode, maxBytes = MAX_VIDEO_DOWNLOAD_BYTES)
            } else if (s.length >= 128) {
                runCatching {
                    val decoded = Base64.getDecoder().decode(s.replace(Regex("\\s+"), ""))
                    if (decoded.isNotEmpty()) out += DecodedMediaPayload(decoded, sniffMimeFromBytes(decoded, "video/mp4"))
                }
            }
        }
        if (ep.outputJsonPath.isNotBlank()) {
            val hit = extractJsonPath(root, ep.outputJsonPath)
            if (hit is JsonPrimitive) hit.contentOrNull?.let { accept(it) }
            else if (hit is JsonArray) hit.forEach { el -> (el as? JsonPrimitive)?.contentOrNull?.let { accept(it) } }
            if (out.isNotEmpty()) return out
        }
        val candidates = listOf(
            "video_url", "video.url", "url", "download_url", "output", "output.0",
            "result.video_url", "result.url", "data.0.url", "video_base64", "b64_json"
        )
        for (path in candidates) {
            val el = extractJsonPath(root, path)
            if (el is JsonPrimitive) el.contentOrNull?.let { accept(it) }
            if (out.isNotEmpty()) break
        }
        return out
    }

    private fun pollIntervalMs(waitBudgetMs: Long): Long =
        if (waitBudgetMs <= 15_000L) 350L else 3_000L

    private fun mapAspectResolutionToSize(aspect: String, resolution: String): String {
        val high = resolution.contains("1080")
        return when (aspect.trim()) {
            "9:16" -> if (high) "1080x1920" else "720x1280"
            "1:1" -> if (high) "1024x1024" else "720x720"
            else -> if (high) "1920x1080" else "1280x720"
        }
    }

    // =========================================================================
    // PERSISTENCE & CHAT ATTACHMENT PACKAGING
    // =========================================================================

    private suspend fun saveGeneratedOutputs(
        payloads: List<DecodedMediaPayload>,
        kind: MediaEndpointKind,
        saveToPath: String?,
        targetEnv: WorkspaceEnvType,
        internalProject: String,
        sshServer: String?,
        attachToChat: Boolean
    ): List<GeneratedMediaFile> {
        val ts = System.currentTimeMillis()
        val prefix = if (kind == MediaEndpointKind.IMAGE) "img" else "vid"
        val fallbackExt = if (kind == MediaEndpointKind.IMAGE) "png" else "mp4"
        val attKind = if (kind == MediaEndpointKind.IMAGE) AttachmentKind.IMAGE else AttachmentKind.VIDEO

        return payloads.mapIndexed { idx, payload ->
            val ext = extensionForMime(payload.mimeType, fallbackExt)
            val resolvedPath = resolveOutputPath(saveToPath, prefix, ts, idx, payloads.size, ext)
            workspaceManager.writeRawBytes(
                env = targetEnv,
                path = resolvedPath,
                bytes = payload.bytes,
                internalProject = internalProject,
                sshServer = sshServer
            ).getOrThrow()

            val fileName = resolvedPath.substringAfterLast('/').ifBlank { "${prefix}_${ts}.$ext" }
            val attachment = if (attachToChat) {
                val chatFile = File(workspaceManager.chatFilesDir, "ai_${ts}_${idx}_${fileName.replace("..", "_")}")
                chatFile.parentFile?.mkdirs()
                chatFile.writeBytes(payload.bytes)
                ChatAttachment(
                    id = UUID.randomUUID().toString(),
                    name = fileName,
                    mimeType = payload.mimeType,
                    localPath = chatFile.absolutePath,
                    sizeBytes = payload.bytes.size.toLong(),
                    kind = attKind,
                    isFromAssistant = true
                )
            } else {
                null
            }
            GeneratedMediaFile(
                workspacePath = resolvedPath,
                targetEnv = targetEnv.id,
                mimeType = payload.mimeType,
                sizeBytes = payload.bytes.size.toLong(),
                sha256 = sha256Hex(payload.bytes),
                attachment = attachment
            )
        }
    }

    private fun resolveOutputPath(
        requested: String?,
        prefix: String,
        ts: Long,
        index: Int,
        total: Int,
        ext: String
    ): String {
        val clean = requested?.trim()?.takeIf { it.isNotEmpty() && !it.equals("auto", ignoreCase = true) }
        if (clean == null) {
            val suffix = if (total > 1) "_${index + 1}" else ""
            return "_temp/media/${prefix}_${ts}${suffix}.$ext"
        }
        if (clean.endsWith("/")) {
            val suffix = if (total > 1) "_${index + 1}" else ""
            return "${clean}${prefix}_${ts}${suffix}.$ext"
        }
        if (total == 1) return clean
        val dot = clean.lastIndexOf('.')
        return if (dot > clean.lastIndexOf('/')) {
            "${clean.substring(0, dot)}_${index + 1}${clean.substring(dot)}"
        } else {
            "${clean}_${index + 1}.$ext"
        }
    }
}
