package com.forgemind.app.data.model

import com.forgemind.app.llm.ProviderLocalityPolicy
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class MediaEndpointKind {
    IMAGE,
    VIDEO
}

@Serializable
enum class MediaApiProtocol(
    val kind: MediaEndpointKind,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val displayName: String
) {
    OPENAI_IMAGES(
        kind = MediaEndpointKind.IMAGE,
        defaultBaseUrl = "https://api.openai.com/v1/images/generations",
        defaultModel = "gpt-image-1",
        displayName = "OpenAI Images (/v1/images/generations)"
    ),
    OPENROUTER_CHAT_IMAGE(
        kind = MediaEndpointKind.IMAGE,
        defaultBaseUrl = "https://openrouter.ai/api/v1/chat/completions",
        defaultModel = "google/gemini-2.5-flash-image-preview",
        displayName = "OpenRouter Image (chat/completions modalities)"
    ),
    VENICE_IMAGE(
        kind = MediaEndpointKind.IMAGE,
        defaultBaseUrl = "https://api.venice.ai/api/v1/image/generate",
        defaultModel = "fluently-xl",
        displayName = "Venice.ai Image (/api/v1/image/generate)"
    ),
    GEMINI_IMAGEN(
        kind = MediaEndpointKind.IMAGE,
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "imagen-3.0-generate-002",
        displayName = "Google Gemini / Imagen"
    ),
    CUSTOM_IMAGE_HTTP(
        kind = MediaEndpointKind.IMAGE,
        defaultBaseUrl = "http://127.0.0.1:7860/sdapi/v1/txt2img",
        defaultModel = "",
        displayName = "Custom / LAN Image HTTP JSON"
    ),
    OPENAI_VIDEOS(
        kind = MediaEndpointKind.VIDEO,
        defaultBaseUrl = "https://api.openai.com/v1/videos",
        defaultModel = "sora-2",
        displayName = "OpenAI Videos / Sora (/v1/videos)"
    ),
    VENICE_VIDEO(
        kind = MediaEndpointKind.VIDEO,
        defaultBaseUrl = "https://api.venice.ai/api/v1/video/queue",
        defaultModel = "wan-2.5-preview-text-to-video",
        displayName = "Venice.ai Video (/api/v1/video/queue + retrieve)"
    ),
    GEMINI_VEO(
        kind = MediaEndpointKind.VIDEO,
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "veo-2.0-generate-001",
        displayName = "Google Gemini Veo"
    ),
    CUSTOM_VIDEO_ASYNC(
        kind = MediaEndpointKind.VIDEO,
        defaultBaseUrl = "http://127.0.0.1:8188/api/video/generate",
        defaultModel = "",
        displayName = "Custom / LAN Video HTTP (+ async poll)"
    )
}

@Serializable
data class MediaEndpointConfig(
    val id: String = "media_${UUID.randomUUID().toString().take(8)}",
    val name: String = "",
    val kind: MediaEndpointKind = MediaEndpointKind.IMAGE,
    val protocol: MediaApiProtocol = MediaApiProtocol.OPENAI_IMAGES,
    val enabled: Boolean = true,
    val isDefault: Boolean = false,
    /** Optional ID of an existing ProviderConfig (e.g. "openai", "openrouter", "venice", "gemini") to reuse its key/proxy/headers. */
    val linkedProviderId: String = "",
    val baseUrl: String = "",
    /** Optional explicit catalog URL for auto-discovering available image/video models (e.g. `https://api.example.com/v1/models`). */
    val modelsEndpointUrl: String = "",
    /** For CUSTOM_VIDEO_ASYNC: polling URL template containing `{id}`, e.g. `https://api.example.com/v1/jobs/{id}`. */
    val statusUrlTemplate: String = "",
    /** Dedicated secret API key — hydrated from EncryptedSharedPreferences only; always empty in DataStore JSON. */
    val apiKey: String = "",
    val authMode: ProviderAuthMode = ProviderAuthMode.AUTO,
    val customAuthHeader: String = "Authorization",
    val customAuthPrefix: String = "Bearer ",
    val modelId: String = "",
    val savedModels: List<String> = emptyList(),
    val defaultSize: String = "1024x1024",
    val defaultAspectRatio: String = "1:1",
    /** Per-endpoint maximum number of images allowed per request (default 4 for classic APIs; configurable up to 100 for bridges/gateways). */
    val maxImagesPerRequest: Int = DEFAULT_MAX_IMAGES_PER_REQUEST,
    val defaultDurationSeconds: Int = 5,
    val defaultResolution: String = "720p",
    val customHeadersJson: String = "{}",
    val extraBodyJson: String = "{}",
    /** Optional dot-path in JSON response pointing to image/video URL or base64 (e.g. `images.0.url`, `data.0.b64_json`). */
    val outputJsonPath: String = "",
    /** Optional dot-path in JSON submit response pointing to async job ID (e.g. `id`, `request_id`, `queue_id`). */
    val jobIdJsonPath: String = "",
    val allowInsecureSsl: Boolean = false,
    val timeoutSeconds: Int = 240
) {
    fun normalized(): MediaEndpointConfig {
        val cleanProtocol = protocol
        val cleanKind = cleanProtocol.kind
        val cleanId = id.trim().ifBlank { "media_${UUID.randomUUID().toString().take(8)}" }
        return copy(
            id = cleanId,
            name = name.trim().ifBlank { cleanProtocol.displayName.substringBefore(" (") },
            kind = cleanKind,
            linkedProviderId = linkedProviderId.trim(),
            baseUrl = baseUrl.trim(),
            modelsEndpointUrl = modelsEndpointUrl.trim(),
            statusUrlTemplate = statusUrlTemplate.trim(),
            modelId = modelId.trim(),
            savedModels = savedModels.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            defaultSize = defaultSize.trim().ifBlank { "1024x1024" },
            defaultAspectRatio = defaultAspectRatio.trim().ifBlank { if (cleanKind == MediaEndpointKind.VIDEO) "16:9" else "1:1" },
            maxImagesPerRequest = maxImagesPerRequest.coerceIn(1, HARD_MAX_IMAGES_PER_REQUEST),
            defaultDurationSeconds = defaultDurationSeconds.coerceIn(1, 60),
            defaultResolution = defaultResolution.trim().ifBlank { "720p" },
            customHeadersJson = customHeadersJson.trim().ifBlank { "{}" },
            extraBodyJson = extraBodyJson.trim().ifBlank { "{}" },
            outputJsonPath = outputJsonPath.trim(),
            jobIdJsonPath = jobIdJsonPath.trim(),
            timeoutSeconds = timeoutSeconds.coerceIn(15, 600)
        )
    }

    fun resolvedUrl(providers: Map<String, ProviderConfig> = emptyMap()): String {
        if (baseUrl.isNotBlank()) return baseUrl.trim()
        val linked = linkedProviderId.takeIf { it.isNotBlank() }?.let { providers[it] }
        val linkedBase = linked?.baseUrl?.trim()?.trimEnd('/').orEmpty()
        return when (protocol) {
            MediaApiProtocol.OPENAI_IMAGES -> if (linkedBase.isNotBlank()) {
                when {
                    linkedBase.endsWith("/images/generations") -> linkedBase
                    linkedBase.endsWith("/chat/completions") -> linkedBase.removeSuffix("/chat/completions") + "/images/generations"
                    linkedBase.endsWith("/v1") -> "$linkedBase/images/generations"
                    else -> "$linkedBase/v1/images/generations"
                }
            } else protocol.defaultBaseUrl
            MediaApiProtocol.OPENROUTER_CHAT_IMAGE -> if (linkedBase.isNotBlank()) {
                if (linkedBase.endsWith("/chat/completions")) linkedBase else "$linkedBase/chat/completions"
            } else protocol.defaultBaseUrl
            MediaApiProtocol.VENICE_IMAGE -> if (linkedBase.isNotBlank()) {
                when {
                    linkedBase.endsWith("/image/generate") -> linkedBase
                    linkedBase.endsWith("/v1") -> "$linkedBase/image/generate"
                    else -> "$linkedBase/api/v1/image/generate"
                }
            } else protocol.defaultBaseUrl
            MediaApiProtocol.VENICE_VIDEO -> if (linkedBase.isNotBlank()) {
                when {
                    linkedBase.endsWith("/video/queue") -> linkedBase
                    linkedBase.endsWith("/v1") -> "$linkedBase/video/queue"
                    else -> "$linkedBase/api/v1/video/queue"
                }
            } else protocol.defaultBaseUrl
            MediaApiProtocol.OPENAI_VIDEOS -> if (linkedBase.isNotBlank()) {
                when {
                    linkedBase.endsWith("/videos") -> linkedBase
                    linkedBase.endsWith("/v1") -> "$linkedBase/videos"
                    else -> "$linkedBase/v1/videos"
                }
            } else protocol.defaultBaseUrl
            MediaApiProtocol.GEMINI_IMAGEN, MediaApiProtocol.GEMINI_VEO ->
                linkedBase.ifBlank { protocol.defaultBaseUrl }
            MediaApiProtocol.CUSTOM_IMAGE_HTTP, MediaApiProtocol.CUSTOM_VIDEO_ASYNC ->
                protocol.defaultBaseUrl
        }
    }

    fun resolvedModel(): String = modelId.ifBlank { protocol.defaultModel }

    fun resolvedApiKey(providers: Map<String, ProviderConfig> = emptyMap()): String {
        val own = apiKey.trim()
        if (own.isNotEmpty()) return own
        val linked = linkedProviderId.takeIf { it.isNotBlank() }?.let { providers[it] } ?: return ""
        return linked.parsedKeys().firstOrNull().orEmpty()
    }

    fun isLocalOrPrivate(providers: Map<String, ProviderConfig> = emptyMap()): Boolean {
        val linked = linkedProviderId.takeIf { it.isNotBlank() }?.let { providers[it] }
        if (linked != null && ProviderLocalityPolicy.hasExternalProxy(linked.proxy)) return false
        return ProviderLocalityPolicy.isStrictlyLocalHost(resolvedUrl(providers))
    }

    fun requiresApiKey(providers: Map<String, ProviderConfig> = emptyMap()): Boolean {
        if (authMode == ProviderAuthMode.NONE) return false
        if (isLocalOrPrivate(providers)) return false
        return protocol != MediaApiProtocol.CUSTOM_IMAGE_HTTP && protocol != MediaApiProtocol.CUSTOM_VIDEO_ASYNC
    }

    fun isReady(providers: Map<String, ProviderConfig> = emptyMap(), localOnlyMode: Boolean = false): Boolean {
        if (!enabled) return false
        val url = resolvedUrl(providers)
        if (url.isBlank()) return false
        if (localOnlyMode && !isLocalOrPrivate(providers)) return false
        if (requiresApiKey(providers) && resolvedApiKey(providers).isBlank()) return false
        return true
    }

    fun resolvedMaxImages(): Int = maxImagesPerRequest.coerceIn(1, HARD_MAX_IMAGES_PER_REQUEST)

    companion object {
        const val DEFAULT_MAX_IMAGES_PER_REQUEST = 4
        const val HARD_MAX_IMAGES_PER_REQUEST = 100

        fun preset(protocol: MediaApiProtocol): MediaEndpointConfig = when (protocol) {
            MediaApiProtocol.OPENAI_IMAGES -> MediaEndpointConfig(
                name = "OpenAI Images",
                kind = MediaEndpointKind.IMAGE,
                protocol = protocol,
                linkedProviderId = ProviderType.OPENAI.id,
                baseUrl = protocol.defaultBaseUrl,
                modelId = "gpt-image-1",
                defaultSize = "1024x1024",
                defaultAspectRatio = "1:1"
            )
            MediaApiProtocol.OPENROUTER_CHAT_IMAGE -> MediaEndpointConfig(
                name = "OpenRouter Image",
                kind = MediaEndpointKind.IMAGE,
                protocol = protocol,
                linkedProviderId = ProviderType.OPENROUTER.id,
                baseUrl = protocol.defaultBaseUrl,
                modelId = "google/gemini-2.5-flash-image-preview",
                defaultAspectRatio = "1:1"
            )
            MediaApiProtocol.VENICE_IMAGE -> MediaEndpointConfig(
                name = "Venice Image",
                kind = MediaEndpointKind.IMAGE,
                protocol = protocol,
                linkedProviderId = ProviderType.VENICE.id,
                baseUrl = protocol.defaultBaseUrl,
                modelId = "fluently-xl",
                defaultSize = "1024x1024",
                defaultAspectRatio = "1:1"
            )
            MediaApiProtocol.GEMINI_IMAGEN -> MediaEndpointConfig(
                name = "Google Imagen",
                kind = MediaEndpointKind.IMAGE,
                protocol = protocol,
                linkedProviderId = ProviderType.GEMINI.id,
                baseUrl = protocol.defaultBaseUrl,
                modelId = "imagen-3.0-generate-002",
                defaultAspectRatio = "1:1"
            )
            MediaApiProtocol.CUSTOM_IMAGE_HTTP -> MediaEndpointConfig(
                name = "LAN / Custom Image",
                kind = MediaEndpointKind.IMAGE,
                protocol = protocol,
                baseUrl = protocol.defaultBaseUrl,
                modelId = "",
                defaultSize = "1024x1024",
                defaultAspectRatio = "1:1"
            )
            MediaApiProtocol.OPENAI_VIDEOS -> MediaEndpointConfig(
                name = "OpenAI Sora Video",
                kind = MediaEndpointKind.VIDEO,
                protocol = protocol,
                linkedProviderId = ProviderType.OPENAI.id,
                baseUrl = protocol.defaultBaseUrl,
                modelId = "sora-2",
                defaultAspectRatio = "16:9",
                defaultDurationSeconds = 5,
                defaultResolution = "720p"
            )
            MediaApiProtocol.VENICE_VIDEO -> MediaEndpointConfig(
                name = "Venice Video",
                kind = MediaEndpointKind.VIDEO,
                protocol = protocol,
                linkedProviderId = ProviderType.VENICE.id,
                baseUrl = protocol.defaultBaseUrl,
                modelId = "wan-2.5-preview-text-to-video",
                defaultAspectRatio = "16:9",
                defaultDurationSeconds = 5,
                defaultResolution = "720p"
            )
            MediaApiProtocol.GEMINI_VEO -> MediaEndpointConfig(
                name = "Google Veo Video",
                kind = MediaEndpointKind.VIDEO,
                protocol = protocol,
                linkedProviderId = ProviderType.GEMINI.id,
                baseUrl = protocol.defaultBaseUrl,
                modelId = "veo-2.0-generate-001",
                defaultAspectRatio = "16:9",
                defaultDurationSeconds = 5,
                defaultResolution = "720p"
            )
            MediaApiProtocol.CUSTOM_VIDEO_ASYNC -> MediaEndpointConfig(
                name = "Custom / LAN Video",
                kind = MediaEndpointKind.VIDEO,
                protocol = protocol,
                baseUrl = protocol.defaultBaseUrl,
                statusUrlTemplate = "http://127.0.0.1:8188/api/video/status/{id}",
                modelId = "",
                defaultAspectRatio = "16:9",
                defaultDurationSeconds = 5,
                defaultResolution = "720p"
            )
        }
    }
}

@Serializable
data class MediaGenerationSettings(
    val endpoints: List<MediaEndpointConfig> = emptyList()
) {
    fun normalized(): MediaGenerationSettings {
        val clean = endpoints
            .map { it.normalized() }
            .distinctBy { it.id }
            .take(40)
        // Ensure at most one default per kind; if an enabled endpoint exists and none is default, pick first enabled.
        val fixed = clean.toMutableList()
        for (kind in MediaEndpointKind.entries) {
            val indices = fixed.indices.filter { fixed[it].kind == kind }
            if (indices.isEmpty()) continue
            var chosen = indices.firstOrNull { fixed[it].isDefault && fixed[it].enabled }
                ?: indices.firstOrNull { fixed[it].enabled }
                ?: indices.first()
            for (idx in indices) {
                fixed[idx] = fixed[idx].copy(isDefault = idx == chosen)
            }
        }
        return copy(endpoints = fixed)
    }

    fun sanitizedForDataStore(): MediaGenerationSettings =
        normalized().copy(endpoints = normalized().endpoints.map { it.copy(apiKey = "") })

    fun resolveEndpoint(
        kind: MediaEndpointKind,
        query: String? = null
    ): MediaEndpointConfig? {
        val ofKind = endpoints.filter { it.kind == kind }
        val q = query?.trim().orEmpty()
        if (q.isNotEmpty()) {
            return ofKind.firstOrNull { it.id.equals(q, ignoreCase = true) }
                ?: ofKind.firstOrNull { it.name.equals(q, ignoreCase = true) }
                ?: ofKind.firstOrNull { it.name.contains(q, ignoreCase = true) || it.modelId.equals(q, ignoreCase = true) }
        }
        return ofKind.firstOrNull { it.enabled && it.isDefault }
            ?: ofKind.firstOrNull { it.enabled }
    }

    fun resolveAnyEndpoint(query: String? = null): MediaEndpointConfig? {
        val q = query?.trim().orEmpty()
        if (q.isEmpty()) {
            return endpoints.firstOrNull { it.enabled && it.isDefault }
                ?: endpoints.firstOrNull { it.enabled }
                ?: endpoints.firstOrNull()
        }
        return endpoints.firstOrNull { it.id.equals(q, ignoreCase = true) }
            ?: endpoints.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: endpoints.firstOrNull { it.name.contains(q, ignoreCase = true) || it.modelId.equals(q, ignoreCase = true) }
    }
}

@Serializable
data class DiscoveredMediaModel(
    val id: String,
    val name: String = id,
    val kind: MediaEndpointKind = MediaEndpointKind.IMAGE,
    val supportsImage: Boolean = kind == MediaEndpointKind.IMAGE,
    val supportsVideo: Boolean = kind == MediaEndpointKind.VIDEO,
    val supportsEdit: Boolean = false,
    /** `"explicit"` when provider metadata declares modality/method, `"inferred"` when classified by ID/model family, `"endpoint_default"` for ComfyUI/SD checkpoints. */
    val confidence: String = "explicit",
    val sourceFormat: String = "",
    val description: String = "",
    val pricingHint: String = "",
    val tags: List<String> = emptyList(),
    val suggestedProtocol: MediaApiProtocol? = null
)

@Serializable
data class MediaDiscoveryTraceStep(
    val url: String,
    val method: String = "GET",
    val httpCode: Int? = null,
    val latencyMs: Long = 0L,
    /** `"ok"`, `"empty"`, `"http_error"`, `"network_error"`, `"blocked_local_only"`, `"skipped"`. */
    val status: String,
    val detectedFormat: String = "",
    val rawEntriesCount: Int = 0,
    val matchedImageCount: Int = 0,
    val matchedVideoCount: Int = 0,
    val detail: String = ""
)

@Serializable
data class MediaDiscoveryResult(
    val ok: Boolean,
    val endpointId: String,
    val endpointName: String,
    val resolvedCatalogUrl: String = "",
    val totalRawModels: Int = 0,
    val models: List<DiscoveredMediaModel> = emptyList(),
    val imageCount: Int = models.count { it.supportsImage },
    val videoCount: Int = models.count { it.supportsVideo },
    val trace: List<MediaDiscoveryTraceStep> = emptyList(),
    val errorCode: String? = null,
    val error: String? = null,
    val scannedAtMs: Long = System.currentTimeMillis()
)
