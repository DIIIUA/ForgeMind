package com.forgemind.app.llm

import com.forgemind.app.data.model.ContextWindowResolver
import com.forgemind.app.data.model.ModelInfo
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderCategory
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.WireProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ModelScanner(
    private val client: OkHttpClient = LlmHttpFactory.streamingClient
) {
    suspend fun probeReachability(config: ProviderConfig): Boolean = withContext(Dispatchers.IO) {
        val rawBase = config.baseUrl.trim()
        if (rawBase.isBlank() || rawBase.contains("api.example.com", ignoreCase = true)) {
            return@withContext false
        }
        val firstKey = config.parsedKeys().firstOrNull().orEmpty()
        if (config.requiresApiKey() && firstKey.isBlank()) {
            return@withContext false
        }
        val isLocal = config.effectiveCategory() == ProviderCategory.LOCAL_LAN ||
            LlmHttpFactory.isLocalOrPrivateHost(rawBase)
        val fastClient = runCatching { LlmHttpFactory.clientForConfig(config, client) }.getOrElse { return@withContext false }.newBuilder()
            .connectTimeout(if (isLocal) 2500 else 4000, TimeUnit.MILLISECONDS)
            .readTimeout(if (isLocal) 3500 else 6500, TimeUnit.MILLISECONDS)
            .callTimeout(if (isLocal) 4500 else 8500, TimeUnit.MILLISECONDS)
            .build()

        val proto = config.effectiveWireProtocol()
        val type = ProviderType.fromId(config.providerId)

        if (config.modelsEndpointUrl.isNotBlank()) {
            val url = LlmHttpFactory.normalizeBaseUrl(config.modelsEndpointUrl, rawBase)
            val defaultAuth = when (proto) {
                WireProtocol.ANTHROPIC -> ProviderAuthMode.X_API_KEY
                WireProtocol.GEMINI -> ProviderAuthMode.QUERY_KEY
                else -> ProviderAuthMode.BEARER
            }
            return@withContext probeAuthedEndpoint(fastClient, url, config, firstKey, defaultAuth)
        }

        if (config.rawEndpointUrl || rawBase.endsWith("#")) {
            return@withContext try {
                val exactUrl = rawBase.removeSuffix("#").trim()
                val reqBuilder = Request.Builder().url(exactUrl).get()
                val defaultAuth = when (proto) {
                    WireProtocol.ANTHROPIC -> ProviderAuthMode.X_API_KEY
                    WireProtocol.GEMINI -> ProviderAuthMode.QUERY_KEY
                    else -> ProviderAuthMode.BEARER
                }
                val finalUrl = LlmHttpFactory.applyProviderAuth(reqBuilder, exactUrl, config, firstKey, defaultAuth)
                reqBuilder.url(finalUrl)
                LlmHttpFactory.applyCustomHeaders(reqBuilder, config.customHeadersJson)
                val call = fastClient.newCall(reqBuilder.build())
                val cancelHook = cancelCallWithCoroutine(call)
                try {
                    call.execute().use { r ->
                        r.code in 200..299 || r.code == 400 || r.code == 405 || r.code == 429
                    }
                } finally {
                    cancelHook.dispose()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                false
            }
        }

        when (proto) {
            WireProtocol.ANTHROPIC -> try {
                val base = LlmHttpFactory.normalizeBaseUrl(rawBase, ProviderType.ANTHROPIC.defaultBaseUrl)
                    .removeSuffix("/v1/messages")
                val modelsUrl = if (base.endsWith("/v1")) "$base/models" else "$base/v1/models"
                val reqBuilder = Request.Builder()
                    .url(modelsUrl)
                    .header("anthropic-version", "2023-06-01")
                    .get()
                val finalUrl = LlmHttpFactory.applyProviderAuth(
                    reqBuilder = reqBuilder,
                    endpointUrl = modelsUrl,
                    config = config,
                    apiKey = firstKey,
                    defaultMode = ProviderAuthMode.X_API_KEY
                )
                reqBuilder.url(finalUrl)
                LlmHttpFactory.applyCustomHeaders(reqBuilder, config.customHeadersJson)
                val call = fastClient.newCall(reqBuilder.build())
                val cancelHook = cancelCallWithCoroutine(call)
                try {
                    call.execute().use { it.isSuccessful || it.code == 429 }
                } finally {
                    cancelHook.dispose()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                false
            }

            WireProtocol.GEMINI -> {
                val base = LlmHttpFactory.normalizeBaseUrl(rawBase, ProviderType.GEMINI.defaultBaseUrl)
                    .removeSuffix("/v1beta")
                probeAuthedEndpoint(fastClient, "$base/v1beta/models", config, firstKey, ProviderAuthMode.QUERY_KEY)
            }

            WireProtocol.OLLAMA_NATIVE -> try {
                val base = LlmHttpFactory.normalizeBaseUrl(rawBase, ProviderType.OLLAMA.defaultBaseUrl)
                    .removeSuffix("/v1/chat/completions")
                    .removeSuffix("/chat/completions")
                    .removeSuffix("/api/chat")
                    .removeSuffix("/api")
                    .removeSuffix("/v1")
                if (probeAuthedEndpoint(fastClient, "$base/api/tags", config, firstKey, ProviderAuthMode.BEARER)) {
                    true
                } else {
                    probeOpenAiReachability(fastClient, config, type, firstKey)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                false
            }

            WireProtocol.OPENAI_COMPAT, WireProtocol.OPENAI_RESPONSES -> try {
                if (probeOpenAiReachability(fastClient, config, type, firstKey)) {
                    true
                } else if (isLocal) {
                    probeLocalFallbackModels(fastClient, config, firstKey) != null
                } else {
                    false
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                false
            }
        }
    }

    private suspend fun probeOpenAiReachability(
        httpClient: OkHttpClient,
        config: ProviderConfig,
        type: ProviderType,
        firstKey: String
    ): Boolean {
        val base = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, type.defaultBaseUrl)
            .removeSuffix("/chat/completions")
            .removeSuffix("/responses")
        // OpenRouter's /models catalog is ~1.5-2 MB; check lightweight /auth/key (~200 bytes) first
        // so health dots never falsely turn red on mobile/slow connections.
        if (type == ProviderType.OPENROUTER || base.contains("openrouter.ai", ignoreCase = true)) {
            val authUrl = when {
                base.endsWith("/api/v1") -> "$base/auth/key"
                base.endsWith("/v1") -> "$base/auth/key"
                else -> "$base/api/v1/auth/key"
            }
            if (probeAuthedEndpoint(httpClient, authUrl, config, firstKey, ProviderAuthMode.BEARER)) {
                return true
            }
        }
        val baseModelsUrl = buildOpenAiModelsBaseUrl(base)
        val targetUrl = buildOpenAiModelsQueryUrl(baseModelsUrl, type)
        if (probeAuthedEndpoint(httpClient, targetUrl, config, firstKey, ProviderAuthMode.BEARER)) {
            return true
        }
        return targetUrl != baseModelsUrl &&
            probeAuthedEndpoint(httpClient, baseModelsUrl, config, firstKey, ProviderAuthMode.BEARER)
    }

    private suspend fun probeAuthedEndpoint(
        httpClient: OkHttpClient,
        rawUrl: String,
        config: ProviderConfig,
        firstKey: String,
        defaultAuthMode: ProviderAuthMode
    ): Boolean = try {
        val reqBuilder = Request.Builder()
            .url(rawUrl)
            .get()
        val finalUrl = LlmHttpFactory.applyProviderAuth(
            reqBuilder = reqBuilder,
            endpointUrl = rawUrl,
            config = config,
            apiKey = firstKey,
            defaultMode = defaultAuthMode
        )
        reqBuilder.url(finalUrl)
        LlmHttpFactory.applyCustomHeaders(reqBuilder, config.customHeadersJson)
        // Check status headers only — closing immediately avoids downloading multi-megabyte model lists.
        val call = httpClient.newCall(reqBuilder.build())
        val cancelHook = cancelCallWithCoroutine(call)
        try {
            call.execute().use { r ->
                r.isSuccessful || r.code == 429
            }
        } finally {
            cancelHook.dispose()
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        false
    }

    suspend fun scanModels(config: ProviderConfig): Result<List<ModelInfo>> = try {
        scanModelsInternal(config).fold(
            onSuccess = { Result.success(it) },
            onFailure = { failure ->
                if (failure is CancellationException) throw failure
                Result.failure(
                    IllegalStateException(
                        redactSecrets(config, failure.message ?: "Model discovery failed")
                    )
                )
            }
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(
            IllegalStateException(
                redactSecrets(config, failure.message ?: "Model discovery failed")
            )
        )
    }

    private suspend fun scanModelsInternal(config: ProviderConfig): Result<List<ModelInfo>> = withContext(Dispatchers.IO) {
        val type = ProviderType.fromId(config.providerId)
        val proto = config.effectiveWireProtocol()
        val firstKey = config.parsedKeys().firstOrNull().orEmpty()
        val httpClient = LlmHttpFactory.clientForConfig(config, client).newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()

        // 1) Explicit custom models endpoint override
        if (config.modelsEndpointUrl.isNotBlank()) {
            return@withContext runCatching {
                val rawUrl = LlmHttpFactory.normalizeBaseUrl(config.modelsEndpointUrl, config.baseUrl)
                val defaultAuth = when (proto) {
                    WireProtocol.ANTHROPIC -> ProviderAuthMode.X_API_KEY
                    WireProtocol.GEMINI -> ProviderAuthMode.QUERY_KEY
                    else -> ProviderAuthMode.BEARER
                }
                val body = executeAuthedGet(httpClient, rawUrl, config, firstKey, defaultAuth)
                mergeSavedModels(parseFlexibleModelsPayload(body, type, rawUrl.substringBefore('?')), config)
            }
        }

        // 2) Route by effectiveWireProtocol
        when (proto) {
            WireProtocol.ANTHROPIC -> {
                val defaultAnthropicPresets = listOf(
                    ModelInfo("claude-sonnet-4-6", "Claude Sonnet 4.6", 200_000),
                    ModelInfo("claude-opus-4-6", "Claude Opus 4.6", 200_000),
                    ModelInfo("claude-haiku-4-5", "Claude Haiku 4.5", 200_000),
                    ModelInfo("claude-3-7-sonnet-latest", "Claude 3.7 Sonnet", 200_000)
                )
                if (firstKey.isBlank() && config.isBuiltInProvider()) {
                    return@withContext Result.success(mergeSavedModels(defaultAnthropicPresets, config))
                }
                return@withContext runCatching {
                    val base = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, ProviderType.ANTHROPIC.defaultBaseUrl)
                        .removeSuffix("/v1/messages")
                    val rawModelsUrl = if (base.endsWith("/v1")) "$base/models" else "$base/v1/models"
                    val modelsUrl = if ("limit=" in rawModelsUrl) rawModelsUrl else "$rawModelsUrl?limit=1000"
                    val reqBuilder = Request.Builder()
                        .url(modelsUrl)
                        .header("anthropic-version", "2023-06-01")
                        .get()
                    val finalUrl = LlmHttpFactory.applyProviderAuth(
                        reqBuilder = reqBuilder,
                        endpointUrl = modelsUrl,
                        config = config,
                        apiKey = firstKey,
                        defaultMode = ProviderAuthMode.X_API_KEY
                    )
                    reqBuilder.url(finalUrl)
                    LlmHttpFactory.applyCustomHeaders(reqBuilder, config.customHeadersJson)
                    val call = httpClient.newCall(reqBuilder.build())
                    val cancelHook = cancelCallWithCoroutine(call)
                    val live = try {
                        call.execute().use { resp ->
                            if (!resp.isSuccessful) {
                                if (resp.code in setOf(404, 405, 501)) {
                                    null
                                } else {
                                    val detail = LlmHttpFactory.extractReadableError(resp.body?.string().orEmpty(), 300)
                                    error(if (detail.isNotBlank()) "HTTP ${resp.code}: $detail" else "HTTP ${resp.code}")
                                }
                            } else {
                                parseFlexibleModelsPayload(resp.body?.string().orEmpty(), type, rawModelsUrl)
                            }
                        }
                    } finally {
                        cancelHook.dispose()
                    }
                    mergeSavedModels(live?.takeIf { it.isNotEmpty() } ?: defaultAnthropicPresets, config)
                }
            }

            WireProtocol.GEMINI -> {
                if (firstKey.isBlank() && config.requiresApiKey()) {
                    return@withContext Result.success(mergeSavedModels(defaultPresets(type), config))
                }
                return@withContext runCatching {
                    val base = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, ProviderType.GEMINI.defaultBaseUrl)
                        .removeSuffix("/v1beta")
                        .removeSuffix("/v1")
                    val rawUrl = "$base/v1beta/models?pageSize=1000"
                    val body = executeAuthedGet(httpClient, rawUrl, config, firstKey, ProviderAuthMode.QUERY_KEY)
                    val obj = LlmHttpFactory.json.parseToJsonElement(body) as? JsonObject
                        ?: return@runCatching mergeSavedModels(defaultPresets(type), config)
                    val arr = obj["models"] as? JsonArray ?: return@runCatching mergeSavedModels(defaultPresets(type), config)
                    val models = arr.mapNotNull { el ->
                        val m = el as? JsonObject ?: return@mapNotNull null
                        val id = (m["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/") ?: return@mapNotNull null
                        val methods = (m["supportedGenerationMethods"] as? JsonArray)
                            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        if (methods != null && methods.isNotEmpty() && "generateContent" !in methods) return@mapNotNull null
                        ModelInfo(
                            id = id,
                            name = (m["displayName"] as? JsonPrimitive)?.contentOrNull ?: id,
                            contextLength = (m["inputTokenLimit"] as? JsonPrimitive)?.intOrNull
                        )
                    }.sortedBy { it.id }
                    mergeSavedModels(models, config)
                }
            }

            WireProtocol.OLLAMA_NATIVE -> {
                return@withContext runCatching {
                    val base = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, ProviderType.OLLAMA.defaultBaseUrl)
                        .removeSuffix("/v1/chat/completions")
                        .removeSuffix("/chat/completions")
                        .removeSuffix("/api/chat")
                        .removeSuffix("/api")
                        .removeSuffix("/v1")
                    val tagsResult = runCatching {
                        val body = executeAuthedGet(httpClient, "$base/api/tags", config, firstKey, ProviderAuthMode.BEARER)
                        parseOllamaTagsModels(body)
                    }
                    val list = tagsResult.getOrElse { err ->
                        if (err is CancellationException) throw err
                        scanOpenAiModels(httpClient, config, type, firstKey)
                    }
                    mergeSavedModels(list, config)
                }
            }

            WireProtocol.OPENAI_COMPAT, WireProtocol.OPENAI_RESPONSES -> {
                return@withContext runCatching {
                    val list = try {
                        scanOpenAiModels(httpClient, config, type, firstKey)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (primaryErr: Exception) {
                        // LAN fallback for KoboldCpp `/api/v1/model` or Ollama `/api/tags` when user pasted bare host:port
                        if (config.effectiveCategory() == ProviderCategory.LOCAL_LAN ||
                            LlmHttpFactory.isLocalOrPrivateHost(config.baseUrl)
                        ) {
                            probeLocalFallbackModels(httpClient, config, firstKey) ?: throw primaryErr
                        } else {
                            throw primaryErr
                        }
                    }
                    mergeSavedModels(list, config)
                }
            }
        }
    }

    private suspend fun scanOpenAiModels(
        httpClient: OkHttpClient,
        config: ProviderConfig,
        type: ProviderType,
        firstKey: String
    ): List<ModelInfo> {
        val base = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, type.defaultBaseUrl)
            .removeSuffix("/chat/completions")
            .removeSuffix("/responses")
        val baseModelsUrl = buildOpenAiModelsBaseUrl(base)
        val targetUrl = buildOpenAiModelsQueryUrl(baseModelsUrl, type)

        val primaryResult = runCatching {
            executeAuthedGet(httpClient, targetUrl, config, firstKey, ProviderAuthMode.BEARER)
        }
        primaryResult.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        val rawJson = if (primaryResult.isSuccess) {
            primaryResult.getOrThrow()
        } else if (targetUrl != baseModelsUrl) {
            runCatching {
                executeAuthedGet(httpClient, baseModelsUrl, config, firstKey, ProviderAuthMode.BEARER)
            }.getOrElse { secondaryErr ->
                if (secondaryErr is CancellationException) throw secondaryErr
                throw primaryResult.exceptionOrNull()!!
            }
        } else {
            throw primaryResult.exceptionOrNull()!!
        }

        var enriched = parseOpenAiModelsJson(rawJson, type, targetUrl.substringBefore('?'))
        if ((config.effectiveCategory() == ProviderCategory.LOCAL_LAN || LlmHttpFactory.isLocalOrPrivateHost(config.baseUrl)) &&
            enriched.size <= 250 &&
            enriched.any { it.contextLength == null || it.contextLength <= 0 }
        ) {
            val localCtxMap = probeLocalExtraContextMap(httpClient, config, firstKey)
            if (localCtxMap.isNotEmpty()) {
                enriched = deduplicateModels(
                    enriched.map { m ->
                        val liveCtx = localCtxMap[m.id] ?: localCtxMap["*"]
                        if (liveCtx != null && (m.contextLength == null || m.contextLength <= 0)) {
                            m.copy(contextLength = liveCtx)
                        } else {
                            m
                        }
                    }
                )
            }
        }
        if ((config.effectiveCategory() == ProviderCategory.CUSTOM ||
                config.effectiveCategory() == ProviderCategory.LOCAL_LAN ||
                LlmHttpFactory.isLocalOrPrivateHost(config.baseUrl)) &&
            enriched.size in 1..30 &&
            enriched.any { it.contextLength == null || it.contextLength <= 0 }
        ) {
            // Ollama exposed via OpenAI-compatible `/v1` (local or Cloudflare Tunnel) omits
            // `context_length` in `/v1/models` while exposing full metadata in `/api/tags`.
            val ollamaRoot = base.removeSuffix("/v1").removeSuffix("/api/v1").removeSuffix("/api")
            val tagsModels = runCatching {
                val tagsBody = executeAuthedGet(httpClient, "$ollamaRoot/api/tags", config, firstKey, ProviderAuthMode.BEARER)
                parseOllamaTagsModels(tagsBody)
            }.getOrNull().orEmpty()
            if (tagsModels.isNotEmpty()) {
                val byId = tagsModels.associateBy { it.id }
                enriched = deduplicateModels(
                    enriched.map { m ->
                        val match = byId[m.id]
                        if (match != null) {
                            m.copy(
                                contextLength = m.contextLength ?: match.contextLength,
                                pricingHint = m.pricingHint ?: match.pricingHint
                            )
                        } else m
                    }
                )
            }
        }
        return enriched
    }

    suspend fun probeModelContextLength(config: ProviderConfig, modelId: String): Int? = withContext(Dispatchers.IO) {
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) return@withContext null
        val firstKey = config.parsedKeys().firstOrNull().orEmpty()
        val fastClient = runCatching { LlmHttpFactory.clientForConfig(config, client) }.getOrElse { return@withContext null }.newBuilder()
            .connectTimeout(2000, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(3500, TimeUnit.MILLISECONDS)
            .build()

        when (config.effectiveWireProtocol()) {
            WireProtocol.OLLAMA_NATIVE -> probeOllamaShowContextLength(fastClient, config, firstKey, cleanModel)

            WireProtocol.OPENAI_COMPAT, WireProtocol.OPENAI_RESPONSES -> {
                val category = config.effectiveCategory()
                if (category == ProviderCategory.LOCAL_LAN) {
                    val map = probeLocalExtraContextMap(fastClient, config, firstKey)
                    (map[cleanModel] ?: map["*"])
                        ?: probeOpenAiModelDetailContextLength(fastClient, config, firstKey, cleanModel)
                        ?: probeOllamaShowContextLength(fastClient, config, firstKey, cleanModel)
                } else {
                    probeOpenAiModelDetailContextLength(fastClient, config, firstKey, cleanModel)
                        ?: if (category == ProviderCategory.CUSTOM || LlmHttpFactory.isLocalOrPrivateHost(config.baseUrl)) {
                            val map = probeLocalExtraContextMap(fastClient, config, firstKey)
                            (map[cleanModel] ?: map["*"])
                                ?: probeOllamaShowContextLength(fastClient, config, firstKey, cleanModel)
                        } else {
                            null
                        }
                }
            }

            WireProtocol.GEMINI -> try {
                val base = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, ProviderType.GEMINI.defaultBaseUrl)
                    .removeSuffix("/")
                val cleanPath = cleanModel.removePrefix("models/")
                val encodedId = runCatching { URLEncoder.encode(cleanPath, "UTF-8").replace("+", "%20") }.getOrDefault(cleanPath)
                val detailUrl = "$base/models/$encodedId"
                val body = executeAuthedGet(fastClient, detailUrl, config, firstKey, ProviderAuthMode.QUERY_KEY)
                val obj = LlmHttpFactory.json.parseToJsonElement(body) as? JsonObject ?: return@withContext null
                extractContextLength(obj)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }

            else -> null
        }
    }

    private suspend fun probeOllamaShowContextLength(
        httpClient: OkHttpClient,
        config: ProviderConfig,
        firstKey: String,
        modelId: String
    ): Int? = try {
        val base = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, ProviderType.OLLAMA.defaultBaseUrl)
            .removeSuffix("/chat/completions")
            .removeSuffix("/responses")
            .removeSuffix("/api/chat")
            .removeSuffix("/api/v1")
            .removeSuffix("/api")
            .removeSuffix("/v1")
        val payload = buildJsonObject {
            put("model", JsonPrimitive(modelId))
        }.toString()
        val reqBuilder = Request.Builder()
            .url("$base/api/show")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
        val finalUrl = LlmHttpFactory.applyProviderAuth(reqBuilder, "$base/api/show", config, firstKey, ProviderAuthMode.BEARER)
        reqBuilder.url(finalUrl)
        LlmHttpFactory.applyCustomHeaders(reqBuilder, config.customHeadersJson)
        val call = httpClient.newCall(reqBuilder.build())
        val cancelHook = cancelCallWithCoroutine(call)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                parseOllamaShowContextLength(resp.body?.string().orEmpty())
            }
        } finally {
            cancelHook.dispose()
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

    private suspend fun probeOpenAiModelDetailContextLength(
        httpClient: OkHttpClient,
        config: ProviderConfig,
        firstKey: String,
        modelId: String
    ): Int? {
        val type = ProviderType.fromId(config.providerId)
        val base = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, type.defaultBaseUrl)
            .removeSuffix("/chat/completions")
            .removeSuffix("/responses")
        val modelsBase = buildOpenAiModelsBaseUrl(base)
        val encodedId = runCatching { URLEncoder.encode(modelId, "UTF-8").replace("+", "%20") }.getOrDefault(modelId)
        val detailUrl = "$modelsBase/$encodedId"
        return try {
            val body = executeAuthedGet(httpClient, detailUrl, config, firstKey, ProviderAuthMode.BEARER)
            val obj = LlmHttpFactory.json.parseToJsonElement(body) as? JsonObject ?: return null
            extractContextLength(obj)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun probeLocalExtraContextMap(
        httpClient: OkHttpClient,
        config: ProviderConfig,
        firstKey: String
    ): Map<String, Int> {
        val root = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, "http://127.0.0.1:1234")
            .removeSuffix("/chat/completions")
            .removeSuffix("/responses")
            .removeSuffix("/v1")
            .removeSuffix("/api/v1")
        val map = LinkedHashMap<String, Int>()
        // 1) LM Studio / Quintessentia `/api/v0/models` (reports loaded_context_length, max_context_length, native_context_length)
        try {
            val body = executeAuthedGet(httpClient, "$root/api/v0/models", config, firstKey, ProviderAuthMode.BEARER)
            val arr = (LlmHttpFactory.json.parseToJsonElement(body) as? JsonObject)?.get("data") as? JsonArray
            arr?.forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val ctx = (obj["loaded_context_length"] as? JsonPrimitive)?.intOrNull
                    ?: (obj["max_context_length"] as? JsonPrimitive)?.intOrNull
                    ?: (obj["native_context_length"] as? JsonPrimitive)?.intOrNull
                if (id.isNotEmpty() && ctx != null && ctx >= 1024) {
                    map[id] = ctx
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (failed: Exception) { android.util.Log.d("ForgeMindCatalog", "Optional metadata 1 unavailable: ${failed.javaClass.simpleName}") }
        // 2) llama.cpp `/props` (reports default_generation_settings.n_ctx)
        if (map.isEmpty()) {
            try {
                val body = executeAuthedGet(httpClient, "$root/props", config, firstKey, ProviderAuthMode.BEARER)
                val obj = LlmHttpFactory.json.parseToJsonElement(body) as? JsonObject
                val nCtx = ((obj?.get("default_generation_settings") as? JsonObject)?.get("n_ctx") as? JsonPrimitive)?.intOrNull
                    ?: (obj?.get("n_ctx") as? JsonPrimitive)?.intOrNull
                    ?: (obj?.get("native_context_length") as? JsonPrimitive)?.intOrNull
                if (nCtx != null && nCtx >= 1024) {
                    map["*"] = nCtx
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (failed: Exception) { android.util.Log.d("ForgeMindCatalog", "Optional metadata 2 unavailable: ${failed.javaClass.simpleName}") }
        }
        // 3) KoboldCpp / Quintessentia `/api/extra/true_max_context_length`
        if (map.isEmpty()) {
            try {
                val body = executeAuthedGet(httpClient, "$root/api/extra/true_max_context_length", config, firstKey, ProviderAuthMode.BEARER)
                val obj = LlmHttpFactory.json.parseToJsonElement(body) as? JsonObject
                val v = (obj?.get("value") as? JsonPrimitive)?.intOrNull
                    ?: (obj?.get("native_context_length") as? JsonPrimitive)?.intOrNull
                if (v != null && v >= 1024) {
                    map["*"] = v
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (failed: Exception) { android.util.Log.d("ForgeMindCatalog", "Optional metadata 3 unavailable: ${failed.javaClass.simpleName}") }
        }
        return map
    }

    private suspend fun probeLocalFallbackModels(
        httpClient: OkHttpClient,
        config: ProviderConfig,
        firstKey: String
    ): List<ModelInfo>? {
        val root = LlmHttpFactory.normalizeBaseUrl(config.baseUrl, "http://127.0.0.1:8080")
            .removeSuffix("/v1")
            .removeSuffix("/api/v1")
        // Try KoboldCpp `/api/v1/model`
        try {
            val body = executeAuthedGet(httpClient, "$root/api/v1/model", config, firstKey, ProviderAuthMode.BEARER)
            val obj = LlmHttpFactory.json.parseToJsonElement(body) as? JsonObject
            val modelName = (obj?.get("result") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "ReadOnly" }
            if (modelName != null) return listOf(ModelInfo(id = modelName, name = modelName, pricingHint = "KoboldCpp"))
        } catch (ce: CancellationException) {
            throw ce
        } catch (failed: Exception) { android.util.Log.d("ForgeMindCatalog", "Optional metadata 4 unavailable: ${failed.javaClass.simpleName}") }
        // Try Ollama `/api/tags`
        try {
            val body = executeAuthedGet(httpClient, "$root/api/tags", config, firstKey, ProviderAuthMode.BEARER)
            val obj = LlmHttpFactory.json.parseToJsonElement(body) as? JsonObject
            val arr = obj?.get("models") as? JsonArray
            if (arr != null) {
                return deduplicateModels(
                    arr.mapNotNull { el ->
                        val name = ((el as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                        ModelInfo(id = name, name = name, pricingHint = "Ollama")
                    }
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (failed: Exception) { android.util.Log.d("ForgeMindCatalog", "Optional metadata 5 unavailable: ${failed.javaClass.simpleName}") }
        return null
    }

    private suspend fun executeAuthedGet(
        httpClient: OkHttpClient,
        rawUrl: String,
        config: ProviderConfig,
        firstKey: String,
        defaultAuthMode: ProviderAuthMode
    ): String {
        val safeUrl = rawUrl.substringBefore('?')
        val reqBuilder = Request.Builder()
            .url(rawUrl)
            .get()
        val finalUrl = LlmHttpFactory.applyProviderAuth(
            reqBuilder = reqBuilder,
            endpointUrl = rawUrl,
            config = config,
            apiKey = firstKey,
            defaultMode = defaultAuthMode
        )
        reqBuilder.url(finalUrl)
        LlmHttpFactory.applyCustomHeaders(reqBuilder, config.customHeadersJson)
        val call = httpClient.newCall(reqBuilder.build())
        val cancelHook = cancelCallWithCoroutine(call)
        val resp = try {
            call.execute()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (call.isCanceled()) throw CancellationException("Model discovery cancelled")
            error("Network error ($safeUrl): ${e.message ?: e::class.java.simpleName}")
        } finally {
            cancelHook.dispose()
        }
        return resp.use { r ->
            val bodyText = r.body?.string().orEmpty()
            val contentType = r.header("Content-Type").orEmpty()
            if (isCloudflareAccessHtmlGate(r.code, contentType, bodyText)) {
                error("Cloudflare Access blocked the request ($safeUrl). Add valid CF-Access-Client-Id and CF-Access-Client-Secret headers.")
            }
            if (!r.isSuccessful) {
                val detail = LlmHttpFactory.extractReadableError(bodyText, 300)
                error(if (detail.isNotBlank()) "HTTP ${r.code} ($safeUrl): $detail" else "HTTP ${r.code} ($safeUrl)")
            }
            bodyText
        }
    }

    companion object {
        private val OLLAMA_NUM_CTX_REGEX = Regex("""(?m)^\s*num_ctx\s+(\d+)""")

        internal fun parseOllamaTagsModels(body: String): List<ModelInfo> {
            val obj = LlmHttpFactory.json.parseToJsonElement(body) as? JsonObject
                ?: error("Invalid Ollama tags payload")
            val arr = obj["models"] as? JsonArray ?: error("Missing models array")
            return arr.mapNotNull { el ->
                val m = el as? JsonObject ?: return@mapNotNull null
                val name = (m["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val details = m["details"] as? JsonObject
                val paramSize = (details?.get("parameter_size") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                val quant = (details?.get("quantization_level") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                val ctxLen = (details?.get("context_length") as? JsonPrimitive)?.intOrNull?.takeIf { it >= 1024 }
                    ?: (m["context_length"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 1024 }
                val hint = listOfNotNull(paramSize, quant).joinToString(" · ").takeIf { it.isNotBlank() }
                ModelInfo(id = name, name = name, contextLength = ctxLen, pricingHint = hint)
            }
        }

        internal fun isCloudflareAccessHtmlGate(code: Int, contentType: String, body: String): Boolean {
            val looksHtml = contentType.contains("text/html", ignoreCase = true) ||
                body.trimStart().startsWith("<!DOCTYPE html", ignoreCase = true) ||
                body.trimStart().startsWith("<html", ignoreCase = true)
            if (!looksHtml) return false
            val low = body.lowercase()
            return low.contains("cloudflareaccess.com") ||
                low.contains("cloudflare access") ||
                (code in setOf(401, 403) && low.contains("cloudflare"))
        }

        fun redactSecrets(config: ProviderConfig, text: String): String {
            var out = ProviderProxyPolicy.redact(config.proxy, text)
            val headerSecrets = CustomHeadersParser.parse(config.customHeadersJson).headers
                .filter { (k, v) -> CustomHeadersParser.isSensitiveHeader(k) && v.length >= 6 }
                .values
            val secrets = (config.parsedKeys() + headerSecrets)
                .filter { it.isNotBlank() }
                .flatMap { key ->
                    val encoded = runCatching { URLEncoder.encode(key, "UTF-8") }.getOrDefault(key)
                    listOf(key, encoded)
                }
                .distinct()
                .sortedByDescending { it.length }
            for (secret in secrets) {
                out = out.replace(secret, "[redacted]")
            }
            return out
        }

        fun parseOllamaShowContextLength(raw: String): Int? = runCatching {
            val obj = LlmHttpFactory.json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
            // 1) Explicit Modelfile `num_ctx` override in `parameters` string
            val paramsText = (obj["parameters"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val explicitNumCtx = OLLAMA_NUM_CTX_REGEX.find(paramsText)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (explicitNumCtx != null && explicitNumCtx >= 1024) return@runCatching explicitNumCtx

            // 2) Architecture `*.context_length` inside `model_info` (e.g. "qwen2.context_length", "llama.context_length")
            val info = obj["model_info"] as? JsonObject
            if (info != null) {
                for ((k, v) in info) {
                    if (k.endsWith("context_length", ignoreCase = true)) {
                        val n = (v as? JsonPrimitive)?.intOrNull
                        if (n != null && n >= 1024) return@runCatching n
                    }
                }
            }
            null
        }.getOrNull()

        private const val MAX_MODEL_DISPLAY_NAME_LEN = 180
        private const val MAX_PRICING_HINT_LEN = 64

        private fun mergeCapabilityFlag(first: Boolean?, second: Boolean?): Boolean? = when {
            first == true || second == true -> true
            first != null -> first
            else -> second
        }

        private fun mergeCapabilities(first: ModelCapabilities, second: ModelCapabilities): ModelCapabilities =
            ModelCapabilities(
                vision = mergeCapabilityFlag(first.vision, second.vision),
                tools = mergeCapabilityFlag(first.tools, second.tools),
                reasoning = mergeCapabilityFlag(first.reasoning, second.reasoning)
            )

        /**
         * Guarantees strictly unique, non-blank trimmed `id` values across arbitrarily large
         * aggregator catalogs (1,000–15,000+ models) so Compose `LazyColumn` keys never collide,
         * while merging context lengths, display names, capabilities, and modality hints from duplicate entries.
         */
        fun deduplicateModels(models: Iterable<ModelInfo>): List<ModelInfo> {
            val map = LinkedHashMap<String, ModelInfo>()
            for (raw in models) {
                val cleanId = raw.id.trim()
                if (cleanId.isEmpty()) continue
                val cleanName = raw.name.trim().ifEmpty { cleanId }.take(MAX_MODEL_DISPLAY_NAME_LEN)
                val cleanCtx = raw.contextLength?.takeIf { it > 0 }
                val cleanHint = raw.pricingHint?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_PRICING_HINT_LEN)

                val existing = map[cleanId]
                if (existing == null) {
                    map[cleanId] = ModelInfo(
                        id = cleanId,
                        name = cleanName,
                        contextLength = cleanCtx,
                        pricingHint = cleanHint,
                        capabilities = raw.capabilities
                    )
                } else {
                    val mergedName = if (existing.name != cleanId && existing.name.isNotBlank()) {
                        existing.name
                    } else {
                        cleanName
                    }
                    val mergedCtx = when {
                        existing.contextLength != null && cleanCtx != null -> maxOf(existing.contextLength, cleanCtx)
                        existing.contextLength != null -> existing.contextLength
                        else -> cleanCtx
                    }
                    val mergedHint = mergeHintTokens(existing.pricingHint, cleanHint)
                    map[cleanId] = existing.copy(
                        name = mergedName,
                        contextLength = mergedCtx,
                        pricingHint = mergedHint,
                        capabilities = mergeCapabilities(existing.capabilities, raw.capabilities)
                    )
                }
            }
            return ArrayList(map.values)
        }

        private fun mergeHintTokens(first: String?, second: String?): String? {
            if (first.isNullOrBlank()) return second?.take(MAX_PRICING_HINT_LEN)
            if (second.isNullOrBlank() || first.equals(second, ignoreCase = true)) return first.take(MAX_PRICING_HINT_LEN)
            val seenLower = HashSet<String>()
            val tokens = ArrayList<String>(4)
            for (src in listOf(first, second)) {
                for (part in src.split("·")) {
                    val t = part.trim()
                    if (t.isNotEmpty() && seenLower.add(t.lowercase())) {
                        tokens.add(t)
                        if (tokens.size >= 4) break
                    }
                }
                if (tokens.size >= 4) break
            }
            return tokens.joinToString(" · ").take(MAX_PRICING_HINT_LEN).takeIf { it.isNotBlank() }
        }

        fun mergeSavedModels(scanned: List<ModelInfo>, config: ProviderConfig): List<ModelInfo> {
            val cleanScanned = deduplicateModels(scanned)
            if (config.savedModels.isEmpty()) return cleanScanned
            val existingIds = cleanScanned.mapTo(HashSet(cleanScanned.size * 2)) { it.id }
            val seenPinned = HashSet<String>()
            val pinned = config.savedModels.mapNotNull { raw ->
                val id = raw.trim()
                if (id.isNotEmpty() && id !in existingIds && seenPinned.add(id)) {
                    ModelInfo(id = id, name = id, pricingHint = "PINNED")
                } else {
                    null
                }
            }
            return if (pinned.isEmpty()) cleanScanned else pinned + cleanScanned
        }

        fun buildOpenAiModelsBaseUrl(normalizedBase: String): String = when {
            normalizedBase.endsWith("/models") -> normalizedBase
            normalizedBase.endsWith("/v1") || normalizedBase.endsWith("/api/v1") || normalizedBase.endsWith("/ai/v1") -> "$normalizedBase/models"
            else -> "$normalizedBase/v1/models"
        }

        fun buildOpenAiModelsQueryUrl(modelsUrl: String, type: ProviderType): String {
            val isVenice = type == ProviderType.VENICE || modelsUrl.contains("venice.ai", ignoreCase = true)
            if (!isVenice || modelsUrl.contains("type=", ignoreCase = true)) return modelsUrl
            val sep = if ('?' in modelsUrl) '&' else '?'
            return "${modelsUrl}${sep}type=all"
        }

        fun parseFlexibleModelsPayload(raw: String, type: ProviderType, sourceUrl: String = "models"): List<ModelInfo> {
            val element = runCatching { LlmHttpFactory.json.parseToJsonElement(raw) }
                .getOrElse { error("Invalid JSON from $sourceUrl: ${raw.take(200)}") }
            if (element is JsonArray) {
                return deduplicateModels(
                    element.mapNotNull { item ->
                        when (item) {
                            is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { ModelInfo(it, it) }
                            is JsonObject -> {
                                val id = ((item["id"] as? JsonPrimitive)?.contentOrNull
                                    ?: (item["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/"))
                                    ?.trim()
                                    ?.takeIf { it.isNotEmpty() }
                                    ?: return@mapNotNull null
                                val name = (item["display_name"] as? JsonPrimitive)?.contentOrNull
                                    ?: (item["displayName"] as? JsonPrimitive)?.contentOrNull
                                    ?: (item["name"] as? JsonPrimitive)?.contentOrNull
                                    ?: id
                                ModelInfo(
                                    id = id,
                                    name = name,
                                    contextLength = extractContextLength(item),
                                    capabilities = ModelCapabilities.fromCatalog(item)
                                )
                            }
                            else -> null
                        }
                    }
                )
            }
            val obj = element as? JsonObject ?: return defaultPresets(type)
            if ("data" in obj) return parseOpenAiModelsJson(raw, type, sourceUrl)
            val modelsArr = obj["models"] as? JsonArray
            if (modelsArr != null) {
                return deduplicateModels(
                    modelsArr.mapNotNull { el ->
                        val m = el as? JsonObject ?: return@mapNotNull null
                        val id = ((m["id"] as? JsonPrimitive)?.contentOrNull
                            ?: (m["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/"))
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?: return@mapNotNull null
                        val name = (m["displayName"] as? JsonPrimitive)?.contentOrNull
                            ?: (m["display_name"] as? JsonPrimitive)?.contentOrNull
                            ?: id
                        ModelInfo(
                            id = id,
                            name = name,
                            contextLength = extractContextLength(m),
                            capabilities = ModelCapabilities.fromCatalog(m)
                        )
                    }
                )
            }
            return defaultPresets(type)
        }

        fun extractContextLength(obj: JsonObject): Int? {
            fun JsonObject?.intField(vararg keys: String): Int? {
                if (this == null) return null
                for (k in keys) {
                    val v = (this[k] as? JsonPrimitive)?.intOrNull
                    if (v != null && v >= 1024) return v
                }
                return null
            }
            obj.intField(
                "loaded_context_length",
                "context_length",
                "context_window",
                "max_model_len",
                "max_context_length",
                "native_context_length",
                "n_ctx",
                "num_ctx",
                "max_input_tokens",
                "input_token_limit",
                "inputTokenLimit",
                "max_context_tokens",
                "max_prompt_tokens",
                "context_size",
                "max_seq_len"
            )?.let { return it }

            val spec = obj["model_spec"] as? JsonObject
            spec.intField("availableContextTokens", "maxInputTokens", "context_length", "context_window")?.let { return it }

            val topProvider = obj["top_provider"] as? JsonObject
            topProvider.intField("context_length", "context_window", "max_input_tokens")?.let { return it }

            val arch = obj["architecture"] as? JsonObject
            arch.intField("context_length", "context_window")?.let { return it }

            val limits = obj["limits"] as? JsonObject
            limits.intField(
                "context",
                "context_window",
                "context_length",
                "max_input_tokens",
                "max_context_window_tokens",
                "max_prompt_tokens"
            )?.let { return it }

            val capLimits = (obj["capabilities"] as? JsonObject)?.get("limits") as? JsonObject
            capLimits.intField(
                "max_context_window_tokens",
                "max_prompt_tokens",
                "max_input_tokens",
                "context_window",
                "context_length"
            )?.let { return it }

            return null
        }

        fun parseOpenAiModelsJson(raw: String, type: ProviderType, sourceUrl: String = "models"): List<ModelInfo> {
            val root = runCatching { LlmHttpFactory.json.parseToJsonElement(raw) as? JsonObject }
                .getOrNull()
                ?: error("Invalid JSON from $sourceUrl: ${raw.take(200)}")
            val data = root["data"] as? JsonArray ?: return defaultPresets(type)
            val parsed = ArrayList<Triple<Int, Boolean, ModelInfo>>(data.size)
            for (el in data) {
                val obj = el as? JsonObject ?: continue
                val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val spec = obj["model_spec"] as? JsonObject
                val ctx = extractContextLength(obj)
                val name = (obj["display_name"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["name"] as? JsonPrimitive)?.contentOrNull
                    ?: (spec?.get("name") as? JsonPrimitive)?.contentOrNull
                    ?: id
                val modelType = (obj["type"] as? JsonPrimitive)?.contentOrNull
                    ?.trim()
                    ?.lowercase()
                    ?.takeIf { it.length in 1..24 && it != "model" }
                val isBeta = (spec?.get("betaModel") as? JsonPrimitive)?.booleanOrNull == true
                val isOffline = (spec?.get("offline") as? JsonPrimitive)?.booleanOrNull == true
                val isFree = id.endsWith(":free")

                val hint = buildList {
                    if (isFree) add("FREE")
                    if (modelType != null) add(modelType)
                    if (isBeta) add("beta")
                    if (isOffline) add("offline")
                }.joinToString(" · ").takeIf { it.isNotBlank() }

                val typePriority = when (modelType) {
                    null, "text", "chat", "code" -> 0
                    "embedding", "asr", "tts" -> 1
                    else -> 2
                }

                parsed.add(
                    Triple(
                        typePriority,
                        isFree,
                        ModelInfo(
                            id = id,
                            name = name,
                            contextLength = ctx,
                            pricingHint = hint,
                            capabilities = ModelCapabilities.fromCatalog(obj)
                        )
                    )
                )
            }
            parsed.sortWith(
                compareByDescending<Triple<Int, Boolean, ModelInfo>> { it.second }
                    .thenBy { it.first }
                    .thenBy { it.third.id }
            )
            return deduplicateModels(parsed.map { it.third })
        }

        fun defaultPresets(type: ProviderType): List<ModelInfo> = when (type) {
            ProviderType.OPENAI -> listOf(
                ModelInfo("gpt-5.4", "GPT-5.4", 1_050_000),
                ModelInfo("gpt-5", "GPT-5", 400_000),
                ModelInfo("gpt-4.1", "GPT-4.1", 1_000_000),
                ModelInfo("gpt-4o", "GPT-4o", 128_000),
                ModelInfo("o3-mini", "o3-mini", 200_000)
            )
            ProviderType.GEMINI -> listOf(
                ModelInfo("gemini-2.5-flash", "Gemini 2.5 Flash", 1_000_000),
                ModelInfo("gemini-2.5-pro", "Gemini 2.5 Pro", 1_000_000)
            )
            ProviderType.XAI_GROK -> listOf(
                ModelInfo("grok-3-latest", "Grok 3", 131_072),
                ModelInfo("grok-3-mini-latest", "Grok 3 Mini", 131_072)
            )
            ProviderType.GROQ -> listOf(
                ModelInfo("llama-3.3-70b-versatile", "Llama 3.3 70B", 128_000),
                ModelInfo("qwen/qwen3-32b", "Qwen 3 32B", 128_000)
            )
            ProviderType.VENICE -> listOf(
                ModelInfo("llama-3.3-70b", "Llama 3.3 70B", 128_000),
                ModelInfo("deepseek-r1-671b", "DeepSeek R1", 128_000)
            )
            ProviderType.OLLAMA -> listOf(
                ModelInfo("qwen2.5-coder:7b", "Qwen 2.5 Coder 7B", 32_768),
                ModelInfo("qwen3:8b", "Qwen 3 8B", 32_768),
                ModelInfo("llama3.2:3b", "Llama 3.2 3B", 32_768),
                ModelInfo("deepseek-r1:8b", "DeepSeek R1 8B", 32_768)
            )
            else -> listOf(ModelInfo(type.defaultModel, type.defaultModel, type.defaultContextWindow))
        }
    }
}
