package com.forgemind.app.media

import com.forgemind.app.data.model.DiscoveredMediaModel
import com.forgemind.app.data.model.MediaApiProtocol
import com.forgemind.app.data.model.MediaDiscoveryResult
import com.forgemind.app.data.model.MediaDiscoveryTraceStep
import com.forgemind.app.data.model.MediaEndpointConfig
import com.forgemind.app.data.model.MediaEndpointKind
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.llm.CustomHeadersParser
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.llm.ProviderLocalityPolicy
import com.forgemind.app.llm.cancelCallWithCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Automatic endpoint tracing and live model capability analyzer for Image & Video API endpoints.
 *
 * Mirrors [com.forgemind.app.llm.ModelScanner] for media generation APIs:
 * - Derives candidate catalog URLs from any generation endpoint (OpenAI, OpenRouter, Venice,
 *   Google Gemini Imagen/Veo, Automatic1111/Forge WebUI, ComfyUI, Cloudflare Workers / custom LAN).
 * - Probes candidates in priority order while recording a full redacted [MediaDiscoveryTraceStep] trace.
 * - Parses and classifies models into IMAGE / VIDEO (+ EDIT) using explicit provider metadata first
 *   (`output_modalities`, `supportedGenerationMethods`, Venice `type`/`model_spec`, ComfyUI/SD checkpoints)
 *   and curated model-family heuristics as fallback.
 * - Strictly enforces `localOnlyMode` (0 external requests when enabled) and never leaks API keys.
 */
class MediaModelScanner(
    private val baseHttpClient: OkHttpClient = LlmHttpFactory.streamingClient
) {
    private data class CandidateProbe(
        val url: String,
        val hintKind: MediaEndpointKind? = null,
        val defaultAuth: ProviderAuthMode = ProviderAuthMode.BEARER,
        val allowContinueAfterMatch: Boolean = false
    )

    internal data class ParseOutcome(
        val format: String,
        val rawEntriesCount: Int,
        val models: List<DiscoveredMediaModel>
    )

    suspend fun discoverModels(
        endpoint: MediaEndpointConfig,
        providers: Map<String, ProviderConfig> = emptyMap(),
        localOnlyMode: Boolean = false,
        httpClientOverride: OkHttpClient? = null
    ): MediaDiscoveryResult = withContext(Dispatchers.IO) {
        val clean = endpoint.normalized()
        val linked = clean.linkedProviderId.takeIf { it.isNotBlank() }?.let { providers[it] }
        val apiKey = clean.resolvedApiKey(providers)
        val genUrl = clean.resolvedUrl(providers)

        val candidates = buildCandidateProbes(clean, genUrl, providers)
        if (candidates.isEmpty()) {
            return@withContext MediaDiscoveryResult(
                ok = false,
                endpointId = clean.id,
                endpointName = clean.name,
                errorCode = "MISSING_URL",
                error = "Endpoint URL is blank; configure Base URL or Models Catalog URL first."
            )
        }

        // Strict local-only privacy guard before any socket connection is opened.
        if (localOnlyMode) {
            if (linked != null && ProviderLocalityPolicy.hasExternalProxy(linked.proxy)) {
                val redacted = redactUrl(candidates.first().url, apiKey)
                return@withContext MediaDiscoveryResult(
                    ok = false,
                    endpointId = clean.id,
                    endpointName = clean.name,
                    trace = listOf(
                        MediaDiscoveryTraceStep(
                            url = redacted,
                            status = "blocked_local_only",
                            detail = "Blocked by Local-Only mode (linked provider uses external proxy)."
                        )
                    ),
                    errorCode = "LOCAL_ONLY_BLOCKED",
                    error = "Blocked by Local-Only mode: linked provider uses an external proxy."
                )
            }
            val blockedFirst = candidates.firstOrNull { !ProviderLocalityPolicy.isStrictlyLocalHost(it.url) }
            if (blockedFirst != null && candidates.none { ProviderLocalityPolicy.isStrictlyLocalHost(it.url) }) {
                return@withContext MediaDiscoveryResult(
                    ok = false,
                    endpointId = clean.id,
                    endpointName = clean.name,
                    trace = listOf(
                        MediaDiscoveryTraceStep(
                            url = redactUrl(blockedFirst.url, apiKey),
                            status = "blocked_local_only",
                            detail = "Blocked by Local-Only mode: non-local host."
                        )
                    ),
                    errorCode = "LOCAL_ONLY_BLOCKED",
                    error = "Blocked by Local-Only mode: only localhost/LAN media endpoints are allowed."
                )
            }
        }

        val httpClient = httpClientOverride?.newBuilder()
            ?.connectTimeout(12, TimeUnit.SECONDS)
            ?.readTimeout(25, TimeUnit.SECONDS)
            ?.callTimeout(30, TimeUnit.SECONDS)
            ?.build()
            ?: buildHttpClient(clean, linked)
        val trace = mutableListOf<MediaDiscoveryTraceStep>()
        val collected = mutableListOf<DiscoveredMediaModel>()
        var totalRaw = 0
        var firstSuccessUrl = ""
        var lastError: String? = null

        for (probe in candidates) {
            if (localOnlyMode && !ProviderLocalityPolicy.isStrictlyLocalHost(probe.url)) {
                trace += MediaDiscoveryTraceStep(
                    url = redactUrl(probe.url, apiKey),
                    status = "blocked_local_only",
                    detail = "Skipped non-local candidate under Local-Only mode."
                )
                continue
            }

            val startNs = System.nanoTime()
            val reqBuilder = Request.Builder()
                .url(probe.url)
                .header("Accept", "application/json")
                .get()

            val effectiveUrl = applyAuth(reqBuilder, probe.url, clean, apiKey, probe.defaultAuth)
            reqBuilder.url(effectiveUrl)
            applyCustomHeaders(reqBuilder, linked, clean)

            val safeTraceUrl = redactUrl(effectiveUrl, apiKey)

            try {
                val call = httpClient.newCall(reqBuilder.build())
                val cancelHook = cancelCallWithCoroutine(call)
                try {
                    call.execute().use { resp ->
                        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            val errSnippet = LlmHttpFactory.extractReadableError(body, 220)
                                .ifBlank { "HTTP ${resp.code}" }
                            val safeErr = redactSecrets(errSnippet, apiKey)
                            trace += MediaDiscoveryTraceStep(
                                url = safeTraceUrl,
                                httpCode = resp.code,
                                latencyMs = elapsedMs,
                                status = "http_error",
                                detail = safeErr
                            )
                            lastError = "HTTP ${resp.code}: $safeErr"
                        } else {
                            val parsed = parseCatalogResponse(
                                rawBody = body,
                                endpoint = clean,
                                sourceUrl = safeTraceUrl,
                                hintKind = probe.hintKind
                            )
                            val imgCount = parsed.models.count { it.supportsImage }
                            val vidCount = parsed.models.count { it.supportsVideo }
                            val stepStatus = when {
                                parsed.models.isNotEmpty() -> "ok"
                                parsed.format == "non_json" -> "non_json"
                                parsed.format == "unrecognized_json" -> "unrecognized"
                                else -> "empty"
                            }
                            trace += MediaDiscoveryTraceStep(
                                url = safeTraceUrl,
                                httpCode = resp.code,
                                latencyMs = elapsedMs,
                                status = stepStatus,
                                detectedFormat = parsed.format,
                                rawEntriesCount = parsed.rawEntriesCount,
                                matchedImageCount = imgCount,
                                matchedVideoCount = vidCount,
                                detail = when {
                                    parsed.models.isNotEmpty() ->
                                        "Matched ${parsed.models.size} media model(s) (image=$imgCount, video=$vidCount) from ${parsed.rawEntriesCount} raw entries [${parsed.format}]"
                                    parsed.rawEntriesCount > 0 ->
                                        "Parsed ${parsed.rawEntriesCount} raw entries [${parsed.format}], 0 matched image/video filters"
                                    else ->
                                        "200 OK but response did not contain a recognized models array [${parsed.format}]"
                                }
                            )
                            totalRaw += parsed.rawEntriesCount
                            if (parsed.models.isNotEmpty()) {
                                if (firstSuccessUrl.isEmpty()) firstSuccessUrl = safeTraceUrl
                                collected += parsed.models
                                if (!probe.allowContinueAfterMatch) {
                                    break
                                }
                            }
                        }
                    }
                } finally {
                    cancelHook.dispose()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val safeMsg = redactSecrets(e.message ?: e::class.java.simpleName, apiKey)
                trace += MediaDiscoveryTraceStep(
                    url = safeTraceUrl,
                    latencyMs = elapsedMs,
                    status = "network_error",
                    detail = safeMsg
                )
                lastError = safeMsg
            }
        }

        val deduped = deduplicateAndSort(collected, clean.kind)
        val ok = deduped.isNotEmpty() || trace.any { it.status == "ok" || it.status == "empty" }
        MediaDiscoveryResult(
            ok = ok,
            endpointId = clean.id,
            endpointName = clean.name,
            resolvedCatalogUrl = firstSuccessUrl.ifBlank { trace.firstOrNull { it.httpCode in 200..299 }?.url.orEmpty() },
            totalRawModels = totalRaw,
            models = deduped,
            imageCount = deduped.count { it.supportsImage },
            videoCount = deduped.count { it.supportsVideo },
            trace = trace,
            errorCode = if (!ok) "DISCOVERY_FAILED" else null,
            error = if (!ok) (lastError ?: "No reachable model catalog found") else null
        )
    }

    private fun buildCandidateProbes(
        endpoint: MediaEndpointConfig,
        genUrl: String,
        providers: Map<String, ProviderConfig>
    ): List<CandidateProbe> {
        val out = mutableListOf<CandidateProbe>()
        val seen = linkedSetOf<String>()
        fun add(
            url: String,
            hintKind: MediaEndpointKind? = null,
            defaultAuth: ProviderAuthMode = ProviderAuthMode.BEARER,
            allowContinue: Boolean = false
        ) {
            val trimmed = url.trim()
            if (trimmed.isBlank()) return
            if (seen.add(trimmed)) {
                out += CandidateProbe(trimmed, hintKind, defaultAuth, allowContinue)
            }
        }

        // 1) Explicit user override always probed first.
        if (endpoint.modelsEndpointUrl.isNotBlank()) {
            val defaultAuth = when (endpoint.protocol) {
                MediaApiProtocol.GEMINI_IMAGEN, MediaApiProtocol.GEMINI_VEO -> ProviderAuthMode.QUERY_KEY
                else -> ProviderAuthMode.BEARER
            }
            add(endpoint.modelsEndpointUrl, hintKind = null, defaultAuth = defaultAuth, allowContinue = false)
            return out
        }

        if (genUrl.isBlank()) return out
        val cleanGen = genUrl.trim().trimEnd('/')
        val parsed = cleanGen.toHttpUrlOrNull()
        val origin = if (parsed != null) {
            val defaultPort = (parsed.scheme == "http" && parsed.port == 80) || (parsed.scheme == "https" && parsed.port == 443)
            if (defaultPort) "${parsed.scheme}://${parsed.host}" else "${parsed.scheme}://${parsed.host}:${parsed.port}"
        } else ""
        val lowUrl = cleanGen.lowercase()
        val apiBase = deriveApiBase(cleanGen)

        when {
            endpoint.protocol == MediaApiProtocol.VENICE_IMAGE ||
                endpoint.protocol == MediaApiProtocol.VENICE_VIDEO ||
                "venice.ai" in lowUrl -> {
                val base = apiBase.ifBlank { "https://api.venice.ai/api/v1" }
                // Query BOTH typed Venice catalogs so the user sees both image & video capabilities!
                if (endpoint.kind == MediaEndpointKind.VIDEO) {
                    add("$base/models?type=video", hintKind = MediaEndpointKind.VIDEO, allowContinue = true)
                    add("$base/models?type=image", hintKind = MediaEndpointKind.IMAGE, allowContinue = false)
                } else {
                    add("$base/models?type=image", hintKind = MediaEndpointKind.IMAGE, allowContinue = true)
                    add("$base/models?type=video", hintKind = MediaEndpointKind.VIDEO, allowContinue = false)
                }
                add("$base/models?type=all", hintKind = null, allowContinue = false)
                add("$base/models", hintKind = null, allowContinue = false)
            }

            endpoint.protocol == MediaApiProtocol.OPENROUTER_CHAT_IMAGE ||
                "openrouter.ai" in lowUrl -> {
                val base = apiBase.ifBlank { "https://openrouter.ai/api/v1" }
                add("$base/models", hintKind = null, allowContinue = false)
            }

            endpoint.protocol == MediaApiProtocol.GEMINI_IMAGEN ||
                endpoint.protocol == MediaApiProtocol.GEMINI_VEO ||
                "generativelanguage.googleapis.com" in lowUrl -> {
                val base = cleanGen
                    .substringBefore("/models/")
                    .removeSuffix("/v1beta")
                    .removeSuffix("/v1")
                    .ifBlank { "https://generativelanguage.googleapis.com" }
                add("$base/v1beta/models?pageSize=1000", hintKind = null, defaultAuth = ProviderAuthMode.QUERY_KEY, allowContinue = false)
            }

            endpoint.protocol == MediaApiProtocol.OPENAI_IMAGES ||
                endpoint.protocol == MediaApiProtocol.OPENAI_VIDEOS -> {
                if (apiBase.isNotBlank()) add("$apiBase/models")
                if (origin.isNotBlank()) {
                    add("$origin/v1/models")
                    add("$origin/api/v1/models")
                }
            }

            else -> {
                // CUSTOM_IMAGE_HTTP / CUSTOM_VIDEO_ASYNC — auto-trace OpenAI-compat, custom Workers, A1111/Forge, ComfyUI!
                if ("/sdapi/" in lowUrl && origin.isNotBlank()) {
                    add("$origin/sdapi/v1/sd-models", hintKind = MediaEndpointKind.IMAGE)
                }
                if (apiBase.isNotBlank()) add("$apiBase/models")
                if (origin.isNotBlank()) {
                    add("$origin/v1/models")
                    add("$origin/api/models")
                    add("$origin/api/v1/models")
                    add("$origin/models")
                    add("$origin/sdapi/v1/sd-models", hintKind = MediaEndpointKind.IMAGE)
                    add("$origin/object_info/CheckpointLoaderSimple", hintKind = MediaEndpointKind.IMAGE)
                    add("$origin/models/checkpoints", hintKind = MediaEndpointKind.IMAGE)
                }
            }
        }
        return out
    }

    internal fun deriveApiBase(genUrl: String): String {
        val noQuery = genUrl.substringBefore('?').trimEnd('/')
        val suffixes = listOf(
            "/images/generations",
            "/images/edits",
            "/image/generate",
            "/video/queue",
            "/video/retrieve",
            "/videos",
            "/chat/completions",
            "/responses",
            "/sdapi/v1/txt2img",
            "/sdapi/v1/img2img",
            "/api/video/generate",
            "/api/image/generate",
            "/generate",
            "/prompt"
        )
        for (s in suffixes) {
            if (noQuery.endsWith(s, ignoreCase = true)) {
                return noQuery.dropLast(s.length).trimEnd('/')
            }
        }
        return noQuery
    }

    internal fun parseCatalogResponse(
        rawBody: String,
        endpoint: MediaEndpointConfig,
        sourceUrl: String,
        hintKind: MediaEndpointKind?
    ): ParseOutcome {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ParseOutcome("empty", 0, emptyList())
        val root = runCatching { LlmHttpFactory.json.parseToJsonElement(trimmed) }.getOrNull()
            ?: return ParseOutcome("non_json", 0, emptyList())

        // 1) ComfyUI `/object_info/CheckpointLoaderSimple`
        if (root is JsonObject && root["CheckpointLoaderSimple"] is JsonObject) {
            val node = root["CheckpointLoaderSimple"] as JsonObject
            val ckpts = ((((node["input"] as? JsonObject)?.get("required") as? JsonObject)
                ?.get("ckpt_name") as? JsonArray)?.firstOrNull() as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()
            val models = ckpts.map { id ->
                DiscoveredMediaModel(
                    id = id,
                    name = id.substringAfterLast('/').substringAfterLast('\\'),
                    kind = MediaEndpointKind.IMAGE,
                    supportsImage = true,
                    supportsVideo = false,
                    confidence = "endpoint_default",
                    sourceFormat = "comfyui",
                    tags = listOf("IMAGE", "COMFYUI", "CHECKPOINT"),
                    suggestedProtocol = MediaApiProtocol.CUSTOM_IMAGE_HTTP
                )
            }
            return ParseOutcome("comfyui_object_info", ckpts.size, models)
        }

        // 2) Google Gemini `/v1beta/models`
        if (root is JsonObject && root["models"] is JsonArray &&
            (sourceUrl.contains("v1beta", ignoreCase = true) ||
                (root["models"] as JsonArray).firstOrNull()?.let { (it as? JsonObject)?.containsKey("supportedGenerationMethods") == true } == true)
        ) {
            val arr = root["models"] as JsonArray
            val models = mutableListOf<DiscoveredMediaModel>()
            for (el in arr) {
                val obj = el as? JsonObject ?: continue
                val id = (obj["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/")?.trim()
                    ?: continue
                val displayName = (obj["displayName"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { id }
                val desc = (obj["description"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().take(180)
                val methods = (obj["supportedGenerationMethods"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                    .orEmpty()
                val lowId = id.lowercase()
                val isVideo = "predictLongRunning" in methods ||
                    "generateVideos" in methods ||
                    lowId.startsWith("veo") ||
                    lowId.contains("-veo")
                val isImage = !isVideo && (
                    "predict" in methods ||
                        "generateImages" in methods ||
                        lowId.startsWith("imagen") ||
                        (lowId.contains("gemini") && lowId.contains("image"))
                    )
                if (!isImage && !isVideo) continue
                val kind = if (isVideo) MediaEndpointKind.VIDEO else MediaEndpointKind.IMAGE
                val tags = buildList {
                    if (isImage) add("IMAGE")
                    if (isVideo) add("VIDEO")
                    if (lowId.contains("gemini") && lowId.contains("image")) add("EDIT")
                    methods.take(2).forEach { add(it) }
                }
                models += DiscoveredMediaModel(
                    id = id,
                    name = displayName,
                    kind = kind,
                    supportsImage = isImage,
                    supportsVideo = isVideo,
                    supportsEdit = lowId.contains("gemini") && lowId.contains("image"),
                    confidence = "explicit",
                    sourceFormat = "gemini",
                    description = desc,
                    tags = tags,
                    suggestedProtocol = if (isVideo) MediaApiProtocol.GEMINI_VEO else MediaApiProtocol.GEMINI_IMAGEN
                )
            }
            return ParseOutcome("gemini_v1beta", arr.size, models)
        }

        // 3) Automatic1111 / Forge `/sdapi/v1/sd-models` OR bare JSON array of strings/objects
        if (root is JsonArray) {
            val isSdWebUi = sourceUrl.contains("sd-models", ignoreCase = true) ||
                root.firstOrNull()?.let { (it as? JsonObject)?.containsKey("model_name") == true } == true
            val models = mutableListOf<DiscoveredMediaModel>()
            for (el in root) {
                when (el) {
                    is JsonPrimitive -> {
                        val id = el.contentOrNull?.trim().orEmpty()
                        if (id.isNotBlank()) {
                            val kind = classifyBareId(id, hintKind ?: endpoint.kind)
                            models += DiscoveredMediaModel(
                                id = id,
                                name = id.substringAfterLast('/').substringAfterLast('\\'),
                                kind = kind,
                                supportsImage = kind == MediaEndpointKind.IMAGE,
                                supportsVideo = kind == MediaEndpointKind.VIDEO,
                                confidence = "endpoint_default",
                                sourceFormat = if (sourceUrl.contains("checkpoints", true)) "comfyui" else "json_array",
                                tags = listOf(kind.name),
                                suggestedProtocol = endpoint.protocol
                            )
                        }
                    }
                    is JsonObject -> {
                        if (isSdWebUi) {
                            val title = (el["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                            val modelName = (el["model_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                            val id = modelName.ifBlank { title }
                            if (id.isNotBlank()) {
                                models += DiscoveredMediaModel(
                                    id = id,
                                    name = title.ifBlank { id },
                                    kind = MediaEndpointKind.IMAGE,
                                    supportsImage = true,
                                    supportsVideo = false,
                                    confidence = "endpoint_default",
                                    sourceFormat = "sd_webui",
                                    tags = listOf("IMAGE", "SD_WEBUI"),
                                    suggestedProtocol = MediaApiProtocol.CUSTOM_IMAGE_HTTP
                                )
                            }
                        } else {
                            classifyGenericModelObject(el, endpoint, sourceUrl, hintKind)?.let { models += it }
                        }
                    }
                    else -> Unit
                }
            }
            return ParseOutcome(if (isSdWebUi) "sd_webui" else "json_array", root.size, models)
        }

        // 4) Object containers: OpenAI / OpenRouter / Venice `{ data: [...] }` or custom `{ models/checkpoints/images/videos: [...] }`
        if (root is JsonObject) {
            val listKey = listOf("data", "models", "checkpoints", "images", "videos", "items")
                .firstOrNull { root[it] is JsonArray }
            if (listKey != null) {
                val arr = root[listKey] as JsonArray
                val inferredHint = when (listKey) {
                    "images", "checkpoints" -> MediaEndpointKind.IMAGE
                    "videos" -> MediaEndpointKind.VIDEO
                    else -> hintKind
                }
                val isVenice = sourceUrl.contains("venice.ai", ignoreCase = true) ||
                    endpoint.protocol == MediaApiProtocol.VENICE_IMAGE ||
                    endpoint.protocol == MediaApiProtocol.VENICE_VIDEO
                val isOpenRouter = sourceUrl.contains("openrouter.ai", ignoreCase = true) ||
                    endpoint.protocol == MediaApiProtocol.OPENROUTER_CHAT_IMAGE
                val fmt = when {
                    isVenice -> "venice"
                    isOpenRouter -> "openrouter"
                    listKey == "checkpoints" -> "checkpoints"
                    listKey == "data" -> "openai_compat"
                    else -> "custom_$listKey"
                }
                val models = mutableListOf<DiscoveredMediaModel>()
                for (el in arr) {
                    when (el) {
                        is JsonPrimitive -> {
                            val id = el.contentOrNull?.trim().orEmpty()
                            if (id.isNotBlank()) {
                                val kind = classifyBareId(id, inferredHint ?: endpoint.kind)
                                models += DiscoveredMediaModel(
                                    id = id,
                                    name = id,
                                    kind = kind,
                                    supportsImage = kind == MediaEndpointKind.IMAGE,
                                    supportsVideo = kind == MediaEndpointKind.VIDEO,
                                    confidence = "endpoint_default",
                                    sourceFormat = fmt,
                                    tags = listOf(kind.name),
                                    suggestedProtocol = endpoint.protocol
                                )
                            }
                        }
                        is JsonObject -> {
                            classifyGenericModelObject(el, endpoint, sourceUrl, inferredHint, fmt)?.let { models += it }
                        }
                        else -> Unit
                    }
                }
                return ParseOutcome(fmt, arr.size, models)
            }
        }

        return ParseOutcome("unrecognized_json", 0, emptyList())
    }

    private fun classifyGenericModelObject(
        obj: JsonObject,
        endpoint: MediaEndpointConfig,
        sourceUrl: String,
        hintKind: MediaEndpointKind?,
        formatHint: String = "openai_compat"
    ): DiscoveredMediaModel? {
        val id = firstString(obj, "id", "model", "model_id", "name", "slug") ?: return null
        val displayName = firstString(obj, "name", "display_name", "displayName", "title")
            ?.takeIf { it.isNotBlank() } ?: id
        val desc = firstString(obj, "description", "summary").orEmpty().take(180)
        val rawType = firstString(obj, "type", "task", "pipeline_tag", "category", "mode").orEmpty().lowercase()

        // Explicit modality fields (OpenRouter `architecture.output_modalities`, OpenAI/custom `output_modalities` / `modalities`)
        val arch = obj["architecture"] as? JsonObject
        val outputModalities = buildList {
            (arch?.get("output_modalities") as? JsonArray)?.forEach {
                (it as? JsonPrimitive)?.contentOrNull?.lowercase()?.let(::add)
            }
            (obj["output_modalities"] as? JsonArray)?.forEach {
                (it as? JsonPrimitive)?.contentOrNull?.lowercase()?.let(::add)
            }
            (obj["modalities"] as? JsonArray)?.forEach {
                (it as? JsonPrimitive)?.contentOrNull?.lowercase()?.let(::add)
            }
        }
        val modalityStr = (arch?.get("modality") as? JsonPrimitive)?.contentOrNull?.lowercase().orEmpty()
        val outputPart = modalityStr.substringAfter("->", "")

        // Venice `model_spec`
        val spec = obj["model_spec"] as? JsonObject
        val specCaps = spec?.get("capabilities") as? JsonObject
        val specTraits = (spec?.get("traits") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            .orEmpty()

        val explicitImage = rawType in setOf("image", "images", "text-to-image", "image-generation", "image-to-image", "inpaint") ||
            "image" in outputModalities ||
            "image" in outputPart ||
            (specCaps?.get("supportsImageGeneration") as? JsonPrimitive)?.booleanOrNull == true
        val explicitVideo = rawType in setOf("video", "videos", "text-to-video", "image-to-video", "video-generation") ||
            "video" in outputModalities ||
            "video" in outputPart ||
            (specCaps?.get("supportsVideoGeneration") as? JsonPrimitive)?.booleanOrNull == true
        val explicitEdit = rawType in setOf("image-to-image", "inpaint", "edit") ||
            (specCaps?.get("supportsInpainting") as? JsonPrimitive)?.booleanOrNull == true ||
            (specCaps?.get("supportsEditing") as? JsonPrimitive)?.booleanOrNull == true ||
            specTraits.any { it.contains("inpaint", true) || it.contains("edit", true) }

        val lowId = id.lowercase()
        val idIsVideo = isLikelyVideoModelId(lowId)
        val idIsImage = !idIsVideo && isLikelyImageModelId(lowId)

        val supportsImage: Boolean
        val supportsVideo: Boolean
        val confidence: String

        when {
            explicitImage || explicitVideo -> {
                supportsImage = explicitImage
                supportsVideo = explicitVideo
                confidence = "explicit"
            }
            hintKind != null -> {
                // Typed endpoint (e.g. Venice `?type=image` / `?type=video`, or `/images`, `/videos`)
                supportsImage = hintKind == MediaEndpointKind.IMAGE
                supportsVideo = hintKind == MediaEndpointKind.VIDEO
                confidence = "explicit"
            }
            idIsVideo || idIsImage -> {
                supportsImage = idIsImage
                supportsVideo = idIsVideo
                confidence = "inferred"
            }
            // For custom/LAN single-purpose media gateways whose `/models` ONLY lists checkpoints/models
            (endpoint.protocol == MediaApiProtocol.CUSTOM_IMAGE_HTTP || endpoint.protocol == MediaApiProtocol.CUSTOM_VIDEO_ASYNC) &&
                !isObviouslyTextOnlyModelId(lowId) -> {
                supportsImage = endpoint.kind == MediaEndpointKind.IMAGE
                supportsVideo = endpoint.kind == MediaEndpointKind.VIDEO
                confidence = "endpoint_default"
            }
            else -> return null
        }

        val kind = when {
            supportsVideo && !supportsImage -> MediaEndpointKind.VIDEO
            supportsImage && !supportsVideo -> MediaEndpointKind.IMAGE
            endpoint.kind == MediaEndpointKind.VIDEO -> MediaEndpointKind.VIDEO
            else -> MediaEndpointKind.IMAGE
        }

        val pricingHint = extractPricingHint(obj, spec)
        val isEdit = explicitEdit || (supportsImage && (lowId.contains("edit") || lowId.contains("gpt-image") || lowId.contains("kontext")))
        val suggestedProto = suggestProtocol(endpoint, sourceUrl, kind, formatHint)

        val tags = buildList {
            if (supportsImage) add("IMAGE")
            if (supportsVideo) add("VIDEO")
            if (isEdit) add("EDIT")
            if (confidence == "explicit") add("API")
            specTraits.take(2).forEach { if (it.isNotBlank() && it.length <= 24) add(it) }
        }.distinct()

        return DiscoveredMediaModel(
            id = id,
            name = displayName,
            kind = kind,
            supportsImage = supportsImage,
            supportsVideo = supportsVideo,
            supportsEdit = isEdit,
            confidence = confidence,
            sourceFormat = formatHint,
            description = desc,
            pricingHint = pricingHint,
            tags = tags,
            suggestedProtocol = suggestedProto
        )
    }

    private fun suggestProtocol(
        endpoint: MediaEndpointConfig,
        sourceUrl: String,
        kind: MediaEndpointKind,
        formatHint: String
    ): MediaApiProtocol {
        val low = sourceUrl.lowercase()
        return when {
            formatHint == "venice" || "venice.ai" in low ->
                if (kind == MediaEndpointKind.VIDEO) MediaApiProtocol.VENICE_VIDEO else MediaApiProtocol.VENICE_IMAGE
            formatHint == "openrouter" || "openrouter.ai" in low ->
                if (kind == MediaEndpointKind.VIDEO) endpoint.protocol else MediaApiProtocol.OPENROUTER_CHAT_IMAGE
            formatHint == "gemini" || "generativelanguage.googleapis.com" in low ->
                if (kind == MediaEndpointKind.VIDEO) MediaApiProtocol.GEMINI_VEO else MediaApiProtocol.GEMINI_IMAGEN
            "api.openai.com" in low ->
                if (kind == MediaEndpointKind.VIDEO) MediaApiProtocol.OPENAI_VIDEOS else MediaApiProtocol.OPENAI_IMAGES
            else -> endpoint.protocol
        }
    }

    private fun classifyBareId(id: String, fallback: MediaEndpointKind): MediaEndpointKind {
        val low = id.lowercase()
        return when {
            isLikelyVideoModelId(low) -> MediaEndpointKind.VIDEO
            isLikelyImageModelId(low) -> MediaEndpointKind.IMAGE
            else -> fallback
        }
    }

    private fun extractPricingHint(obj: JsonObject, spec: JsonObject?): String {
        val pricing = (obj["pricing"] as? JsonObject) ?: (spec?.get("pricing") as? JsonObject) ?: return ""
        val imgPrice = (pricing["image"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
            ?: ((pricing["generation"] as? JsonObject)?.get("usd") as? JsonPrimitive)?.doubleOrNull
        if (imgPrice != null && imgPrice > 0.0) {
            return if (imgPrice >= 0.01) "$${String.format(java.util.Locale.US, "%.3f", imgPrice)}/gen"
            else "$${String.format(java.util.Locale.US, "%.5f", imgPrice)}/gen"
        }
        val perSec = ((pricing["per_second"] as? JsonObject)?.get("usd") as? JsonPrimitive)?.doubleOrNull
        if (perSec != null && perSec > 0.0) {
            return "$${String.format(java.util.Locale.US, "%.3f", perSec)}/s"
        }
        return ""
    }

    private fun deduplicateAndSort(
        items: List<DiscoveredMediaModel>,
        preferredKind: MediaEndpointKind
    ): List<DiscoveredMediaModel> {
        val merged = linkedMapOf<String, DiscoveredMediaModel>()
        for (m in items) {
            val key = m.id.lowercase()
            val prev = merged[key]
            if (prev == null) {
                merged[key] = m
            } else {
                val bothImg = prev.supportsImage || m.supportsImage
                val bothVid = prev.supportsVideo || m.supportsVideo
                merged[key] = prev.copy(
                    supportsImage = bothImg,
                    supportsVideo = bothVid,
                    supportsEdit = prev.supportsEdit || m.supportsEdit,
                    kind = if (preferredKind == MediaEndpointKind.VIDEO && bothVid) MediaEndpointKind.VIDEO
                    else if (preferredKind == MediaEndpointKind.IMAGE && bothImg) MediaEndpointKind.IMAGE
                    else prev.kind,
                    description = prev.description.ifBlank { m.description },
                    pricingHint = prev.pricingHint.ifBlank { m.pricingHint },
                    tags = (prev.tags + m.tags).distinct()
                )
            }
        }
        return merged.values.sortedWith(
            compareByDescending<DiscoveredMediaModel> {
                (preferredKind == MediaEndpointKind.IMAGE && it.supportsImage) ||
                    (preferredKind == MediaEndpointKind.VIDEO && it.supportsVideo)
            }.thenByDescending { it.confidence == "explicit" }
                .thenBy { it.id.lowercase() }
        )
    }

    private fun buildHttpClient(endpoint: MediaEndpointConfig, linked: ProviderConfig?): OkHttpClient {
        val base = if (linked != null) {
            runCatching { LlmHttpFactory.clientForConfig(linked, baseHttpClient) }.getOrDefault(baseHttpClient)
        } else if (endpoint.allowInsecureSsl) {
            runCatching {
                LlmHttpFactory.clientForConfig(
                    ProviderConfig(providerId = endpoint.id, allowInsecureSsl = true),
                    baseHttpClient
                )
            }.getOrDefault(baseHttpClient)
        } else {
            baseHttpClient
        }
        return base.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun applyAuth(
        reqBuilder: Request.Builder,
        rawUrl: String,
        endpoint: MediaEndpointConfig,
        apiKey: String,
        defaultMode: ProviderAuthMode
    ): String {
        if (apiKey.isBlank()) return rawUrl
        val mode = if (endpoint.authMode == ProviderAuthMode.AUTO) defaultMode else endpoint.authMode
        return when (mode) {
            ProviderAuthMode.NONE -> rawUrl
            ProviderAuthMode.BEARER, ProviderAuthMode.AUTO -> {
                reqBuilder.header("Authorization", "Bearer $apiKey")
                rawUrl
            }
            ProviderAuthMode.X_API_KEY -> {
                reqBuilder.header("x-api-key", apiKey)
                rawUrl
            }
            ProviderAuthMode.QUERY_KEY -> {
                if (rawUrl.contains("key=", ignoreCase = true)) rawUrl
                else {
                    val encoded = java.net.URLEncoder.encode(apiKey, "UTF-8")
                    if ('?' in rawUrl) "$rawUrl&key=$encoded" else "$rawUrl?key=$encoded"
                }
            }
            ProviderAuthMode.CUSTOM_HEADER -> {
                val hdr = endpoint.customAuthHeader.trim().ifBlank { "Authorization" }
                reqBuilder.header(hdr, "${endpoint.customAuthPrefix}$apiKey")
                rawUrl
            }
        }
    }

    private fun applyCustomHeaders(
        reqBuilder: Request.Builder,
        linked: ProviderConfig?,
        endpoint: MediaEndpointConfig
    ) {
        if (linked != null && linked.customHeadersJson.isNotBlank() && linked.customHeadersJson != "{}") {
            LlmHttpFactory.applyCustomHeaders(reqBuilder, linked.customHeadersJson)
        }
        if (endpoint.customHeadersJson.isNotBlank() && endpoint.customHeadersJson != "{}") {
            val parsed = CustomHeadersParser.parse(endpoint.customHeadersJson)
            parsed.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        }
    }

    private fun redactUrl(url: String, apiKey: String): String {
        var safe = url.replace(Regex("([?&]key=)[^&]+", RegexOption.IGNORE_CASE), "$1***")
        if (apiKey.length >= 6) safe = safe.replace(apiKey, "***")
        return safe
    }

    private fun redactSecrets(text: String, apiKey: String): String {
        var safe = text.replace(Regex("([?&]key=)[^&\\s]+", RegexOption.IGNORE_CASE), "$1***")
        if (apiKey.length >= 6) safe = safe.replace(apiKey, "***")
        return safe
    }

    private fun firstString(obj: JsonObject, vararg keys: String): String? {
        for (k in keys) {
            val v = (obj[k] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!v.isNullOrEmpty()) return v
        }
        return null
    }

    companion object {
        private val VIDEO_PATTERNS = listOf(
            "sora", "veo", "kling", "runway", "gen-3", "gen-4", "gen3", "gen4",
            "luma", "ray-2", "ray2", "hailuo", "minimax-video", "pika", "wan-2", "wan2",
            "hunyuan-video", "cogvideo", "ltx-video", "ltx2", "ltx-", "mochi", "seedance",
            "vidu", "pixverse", "skyreels", "text-to-video", "image-to-video", "-t2v", "-i2v", "video"
        )
        private val IMAGE_PATTERNS = listOf(
            "gpt-image", "dall-e", "dalle", "imagen", "flux", "sdxl", "sd3", "sd-3", "stable-diffusion",
            "ideogram", "recraft", "midjourney", "hidream", "qwen-image", "kolors", "z-image",
            "seedream", "nano-banana", "fluently", "lustify", "pony", "juggernaut", "illustrious",
            "dreamshaper", "realvis", "kandinsky", "playground-v", "aurora", "grok-2-image",
            "text-to-image", "image-generation", "-image", "img2img", "txt2img", ".safetensors", ".ckpt"
        )
        private val TEXT_ONLY_HINTS = listOf(
            "whisper", "tts-", "text-embedding", "embedding", "moderation", "babbage", "davinci",
            "omni-moderation", "realtime", "transcribe", "rerank"
        )

        fun isLikelyVideoModelId(lowId: String): Boolean {
            if (TEXT_ONLY_HINTS.any { it in lowId }) return false
            return VIDEO_PATTERNS.any { it in lowId }
        }

        fun isLikelyImageModelId(lowId: String): Boolean {
            if (TEXT_ONLY_HINTS.any { it in lowId }) return false
            if (isLikelyVideoModelId(lowId)) return false
            return IMAGE_PATTERNS.any { it in lowId }
        }

        private fun isObviouslyTextOnlyModelId(lowId: String): Boolean =
            TEXT_ONLY_HINTS.any { it in lowId }
    }
}
