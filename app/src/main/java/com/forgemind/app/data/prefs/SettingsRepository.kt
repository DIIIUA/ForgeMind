package com.forgemind.app.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.forgemind.app.accessibility.ForgeAccessibilityService
import com.forgemind.app.data.model.preserveRealtimeFrom
import com.forgemind.app.data.model.realtimeProfile
import com.forgemind.app.data.model.SpeechConnections
import com.forgemind.app.data.model.SpeechConnection
import com.forgemind.app.data.model.SpeechConnectionKind
import com.forgemind.app.data.model.SpeechConnectionCredentials
import com.forgemind.app.data.model.RealtimeVoiceProvider
import com.forgemind.app.data.model.credentialSlot
import com.forgemind.app.data.model.resolveRealtimeConnection
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.ChatArchiveSettings
import com.forgemind.app.data.model.MediaEndpointConfig
import com.forgemind.app.data.model.MediaGenerationSettings
import com.forgemind.app.data.model.EdgeWorkspaceConfig
import com.forgemind.app.data.model.McpHostSettings
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.UiThemeSettings
import com.forgemind.app.data.model.VoiceSettings
import com.forgemind.app.data.model.VoicePreferences
import com.forgemind.app.localai.LocalAiSettings
import com.forgemind.app.ui.theme.ForgeColors
import java.security.SecureRandom
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.rawDataStore by preferencesDataStore(name = "forgemind_prefs")

class SettingsRepository(private val context: Context,
    private val isolatedPreferences:androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>?=null) {
    private val configurationGate=com.forgemind.app.data.config.AndroidConfigurationStore.gate(context)
    private val dataStore=object:androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
        override val data get()=(isolatedPreferences?:context.rawDataStore).data
        override suspend fun updateData(transform:suspend(androidx.datastore.preferences.core.Preferences)->androidx.datastore.preferences.core.Preferences)=
            configurationGate.write{(isolatedPreferences?:context.rawDataStore).updateData(transform)}
    }
    private val _initialization=MutableStateFlow(false)
    val initialization:StateFlow<Boolean> = _initialization.asStateFlow()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    val chatSwitcher by lazy { ChatSwitcherStore(dataStore) }

    val protectedSecrets by lazy {com.forgemind.app.data.credentials.AndroidProviderSecrets.create(context)}
    private val secretPrefs get()=protectedSecrets

    private val proxySecrets by lazy { ProviderProxySecrets(
        com.forgemind.app.data.credentials.AndroidCredentialBackend(context,"forgemind_provider_proxy")) }
    private val providerConfigMutex=Mutex()

    private object Keys {
        val ACTIVE_PROVIDER = stringPreferencesKey("active_provider")
        val ACTIVE_SESSION_ID = stringPreferencesKey("active_session_id")
        val PROVIDER_CONFIGS = stringPreferencesKey("provider_configs_json")
        val HIDDEN_BUILTIN_PROVIDERS = stringPreferencesKey("hidden_builtin_providers_json")
        val VOICE_SETTINGS = stringPreferencesKey("voice_settings_json")
        val SEARCH_SETTINGS = stringPreferencesKey("search_settings_json")
        val AGENT_SETTINGS = stringPreferencesKey("agent_settings_json")
        val MCP_HOST_SETTINGS = stringPreferencesKey("mcp_host_settings_json")
        val LOCAL_AI_SETTINGS = stringPreferencesKey("local_ai_settings_json")
        val CHAT_ARCHIVE_SETTINGS = stringPreferencesKey("chat_archive_settings_json")
        val MEDIA_GEN_SETTINGS = stringPreferencesKey("media_gen_settings_json")
        val UI_THEME_SETTINGS = stringPreferencesKey("ui_theme_settings_json")
        val EDGE_WORKSPACE_CONFIG = stringPreferencesKey("edge_workspace_config_json")
        val CONNECTION_STRIP_EXPANDED = booleanPreferencesKey("connection_strip_expanded")
        val EDITOR_THEME = stringPreferencesKey("editor_theme")
        val DARK_MODE = stringPreferencesKey("dark_mode")
        val SAF_TREE_URI = stringPreferencesKey("saf_tree_uri")
        val FAVORITE_MODELS_JSON = stringPreferencesKey("favorite_models_json")
        val SAVED_SSH_PASSWORD_PREFIX = "ssh_pwd_"
        val SAVED_SSH_KEY_PREFIX = "ssh_key_"
        const val MCP_HEADERS_PREFIX = "mcp_headers_"
        const val MEDIA_KEY_PREFIX = "media_key_"
        const val LICENSE_TOKEN_SF1 = "license_token_sf1"
    }

    fun getLicenseToken(): String? =
        secretPrefs.getString(Keys.LICENSE_TOKEN_SF1, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setLicenseToken(token: String?) {
        val clean = token?.trim().orEmpty()
        secretPrefs.edit().apply {
            if (clean.isEmpty()) remove(Keys.LICENSE_TOKEN_SF1)
            else putString(Keys.LICENSE_TOKEN_SF1, clean)
        }.apply()
    }

    fun saveMcpServerHeaders(serverId: String, headersJson: String) {
        if (serverId.isBlank()) return
        val key = "${Keys.MCP_HEADERS_PREFIX}$serverId"
        // Keep an explicit {} tombstone: an intentional no-auth setting must not resurrect legacy Room headers.
        McpHeaderStoragePolicy.save(headersJson) { clean -> secretPrefs.edit().putString(key, clean).commit() }
    }

    fun getMcpServerHeaders(serverId: String, fallbackPlaintext: String = "{}"): String {
        if (serverId.isBlank()) return fallbackPlaintext.trim().ifBlank { "{}" }
        return McpHeaderStoragePolicy.load(fallbackPlaintext) {
            secretPrefs.getString("${Keys.MCP_HEADERS_PREFIX}$serverId", null)
        }
    }

    fun deleteMcpServerHeaders(serverId: String) {
        if (serverId.isBlank()) return
        runCatching { secretPrefs.edit().remove("${Keys.MCP_HEADERS_PREFIX}$serverId").commit() }
    }

    private val voiceSettingsMutex = Mutex()
    @Volatile private var independentRealtimeKeys: Map<RealtimeVoiceProvider, String> = emptyMap()
    @Volatile private var speechStateLoaded=false
    @Volatile private var speechConnectionKeys: Map<String, SpeechConnectionCredentials> = emptyMap()
    fun speechCredentials(id: String) = speechConnectionKeys[id] ?: SpeechConnectionCredentials()
    private val _realtimeCredentialRevision = MutableStateFlow(0L)
    val realtimeCredentialRevision: StateFlow<Long> = _realtimeCredentialRevision.asStateFlow()
    fun realtimeOwnKey(provider: com.forgemind.app.data.model.RealtimeVoiceProvider): String =
        independentRealtimeKeys[provider].orEmpty()
    fun resolveRealtimeConfig(voice: VoiceSettings, independentKey: String? = null): ProviderConfig? =
        resolveRealtimeConnection(voice, _providerConfigs.value, independentKey ?: if (voice.activeRealtimeConnectionId.isNotBlank()) speechCredentials(voice.activeRealtimeConnectionId).key else realtimeOwnKey(voice.realtimeProvider))

    suspend fun resolveRealtimeSession(expected: VoiceSettings): ProviderConfig? = configurationGate.write {
        voiceSettingsMutex.withLock {
            val current = _voiceSettings.value
            check(current.handsFreeBackend == expected.handsFreeBackend && current.realtimeProvider == expected.realtimeProvider &&
                current.realtimeProfile() == expected.realtimeProfile() && current.activeRealtimeConnectionId == expected.activeRealtimeConnectionId) { "voice_settings_changed" }
            resolveRealtimeConfig(current)
        }
    }
    /** Quick controls patch their one public realtime preference against the latest state. */
    suspend fun updateRealtimePreferences(change: (VoiceSettings) -> VoiceSettings) = configurationGate.write {
        voiceSettingsMutex.withLock {
            val candidate = change(_voiceSettings.value)
            var merged = _voiceSettings.value.preserveRealtimeFrom(candidate)
            val selected=merged.speechConnections.firstOrNull { it.id==merged.activeRealtimeConnectionId && it.kind==SpeechConnectionKind.REALTIME }
            if(selected!=null && selected.realtimeProvider!=merged.realtimeProvider) {
                val matching=merged.speechConnections.firstOrNull {it.kind==SpeechConnectionKind.REALTIME && it.realtimeProvider==merged.realtimeProvider}
                    ?: error("voice_connection_missing")
                val backend=merged.handsFreeBackend
                merged=SpeechConnections.apply(merged,matching,speechCredentials(matching.id)).copy(handsFreeBackend=backend)
            }
            if(merged.handsFreeBackend == com.forgemind.app.data.model.HandsFreeBackend.REALTIME && merged.activeRealtimeConnectionId.isBlank()) {
                val first=merged.speechConnections.firstOrNull { it.kind==SpeechConnectionKind.REALTIME } ?: error("voice_connection_missing")
                merged=SpeechConnections.apply(merged,first,speechCredentials(first.id))
            }
            val active=merged.speechConnections.firstOrNull { it.id==merged.activeRealtimeConnectionId }
            if(active!=null) merged=merged.copy(speechConnections=merged.speechConnections.map { if(it.id==active.id) SpeechConnections.capture(it.id,it.name,it.kind,merged) else it })
            listOf(merged.realtimeOpenAi, merged.realtimeGemini, merged.realtimeGrok, merged.realtimeCustom).forEach { it.validateAddress() }
            persistSpeechState(merged,speechConnectionKeys)
        }
    }
    private suspend fun persistVoiceMetadata(settings: VoiceSettings) {
        val sanitized = settings.copy(sttApiKey = "", xttsCfClientId = "", xttsCfClientSecret = "",
            xttsBearerToken = "", xttsExternalBearerToken = "", openAiTtsKey = "")
        dataStore.edit { it[Keys.VOICE_SETTINGS] = json.encodeToString(sanitized) }
    }

    private val _providerConfigs = MutableStateFlow(defaultProviderConfigs())
    val providerConfigs: StateFlow<Map<String, ProviderConfig>> = _providerConfigs.asStateFlow()

    private val _hiddenBuiltInProviders = MutableStateFlow<Set<String>>(emptySet())
    val hiddenBuiltInProviders: StateFlow<Set<String>> = _hiddenBuiltInProviders.asStateFlow()

    private val _voiceSettings = MutableStateFlow(VoiceSettings())
    val voiceSettings: StateFlow<VoiceSettings> = _voiceSettings.asStateFlow()

    private val _searchSettings = MutableStateFlow(SearchSettings())
    val searchSettings: StateFlow<SearchSettings> = _searchSettings.asStateFlow()

    private val _agentSettings = MutableStateFlow(AgentSettings())
    val agentSettings: StateFlow<AgentSettings> = _agentSettings.asStateFlow()

    private val _mcpHostSettings = MutableStateFlow(McpHostSettings())
    val mcpHostSettings: StateFlow<McpHostSettings> = _mcpHostSettings.asStateFlow()

    private val _localAiSettings = MutableStateFlow(LocalAiSettings())
    val localAiSettings: StateFlow<LocalAiSettings> = _localAiSettings.asStateFlow()

    private val _chatArchiveSettings = MutableStateFlow(ChatArchiveSettings())
    val chatArchiveSettings: StateFlow<ChatArchiveSettings> = _chatArchiveSettings.asStateFlow()

    private val _mediaGenerationSettings = MutableStateFlow(MediaGenerationSettings())
    val mediaGenerationSettings: StateFlow<MediaGenerationSettings> = _mediaGenerationSettings.asStateFlow()

    private val _uiThemeSettings = MutableStateFlow(UiThemeSettings())
    val uiThemeSettings: StateFlow<UiThemeSettings> = _uiThemeSettings.asStateFlow()

    private val edgeConfigMutex = Mutex()
    @Volatile
    private var edgeConfigDirtyInProcess: Boolean = false

    private val edgePersistPrefs: SharedPreferences? by lazy {
        runCatching {
            context.getSharedPreferences("edge_workspace_persist", Context.MODE_PRIVATE)
        }.getOrNull()
    }

    private fun readSynchronouslyPersistedEdgeConfig(): EdgeWorkspaceConfig? {
        val raw = runCatching { edgePersistPrefs?.getString("edge_workspace_config_json", null) }.getOrNull()
            ?: return null
        return runCatching { com.forgemind.app.quickcontrols.SpeechQuickField.migrateConfig(json.decodeFromString<EdgeWorkspaceConfig>(raw)).normalized() }.getOrNull()
    }

    private fun writeSynchronouslyPersistedEdgeConfig(encoded: String) {
        runCatching {
            edgePersistPrefs?.edit()?.putString("edge_workspace_config_json", encoded)?.apply()
        }
    }

    private val _edgeWorkspaceConfig = MutableStateFlow(
        readSynchronouslyPersistedEdgeConfig() ?: EdgeWorkspaceConfig()
    )
    val edgeWorkspaceConfig: StateFlow<EdgeWorkspaceConfig> = _edgeWorkspaceConfig.asStateFlow()

    private val _connectionStripExpanded = MutableStateFlow(false)
    val connectionStripExpanded: StateFlow<Boolean> = _connectionStripExpanded.asStateFlow()

    private val _activeProviderId = MutableStateFlow(ProviderType.OPENROUTER.id)
    val activeProviderId: StateFlow<String> = _activeProviderId.asStateFlow()

    private val _editorTheme = MutableStateFlow("ayu-dark")
    val editorTheme: StateFlow<String> = _editorTheme.asStateFlow()

    private val _safTreeUri = MutableStateFlow<String?>(null)
    val safTreeUri: StateFlow<String?> = _safTreeUri.asStateFlow()

    private val _favoriteModels = MutableStateFlow<List<String>>(emptyList())
    val favoriteModels: StateFlow<List<String>> = _favoriteModels.asStateFlow()

    suspend fun loadAll(persistMigrations:Boolean=true) = configurationGate.write {  providerConfigMutex.withLock {
        val prefs = dataStore.data.first()
        _editorTheme.value = prefs[Keys.EDITOR_THEME] ?: "ayu-dark"
        _safTreeUri.value = prefs[Keys.SAF_TREE_URI]
        _connectionStripExpanded.value = prefs[Keys.CONNECTION_STRIP_EXPANDED] ?: false
        _favoriteModels.value = prefs[Keys.FAVORITE_MODELS_JSON]?.let { raw ->
            runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
        } ?: emptyList()

        val storedThemeJson = prefs[Keys.UI_THEME_SETTINGS]
        val storedTheme = storedThemeJson?.let { raw ->
            runCatching { json.decodeFromString<UiThemeSettings>(raw) }.getOrNull()
        }
        val legacyThemeJson = storedThemeJson != null && UiThemeSettings.isLegacyJson(storedThemeJson)
        val loadedTheme = storedTheme?.let { UiThemeSettings.migrateStored(it, legacyThemeJson) } ?: UiThemeSettings()
        // A legacy save is rewritten once so it carries themeVersion and is never migrated again.
        if (persistMigrations && storedTheme != null && (loadedTheme != storedTheme || legacyThemeJson)) {
            dataStore.edit { it[Keys.UI_THEME_SETTINGS] = json.encodeToString(UiThemeSettings.serializer(), loadedTheme) }
        }
        _uiThemeSettings.value = loadedTheme
        ForgeColors.applyTheme(loadedTheme)

        edgeConfigMutex.withLock {
            if (!edgeConfigDirtyInProcess) {
                val fromMirror = readSynchronouslyPersistedEdgeConfig()
                val fromDataStore = prefs[Keys.EDGE_WORKSPACE_CONFIG]?.let { raw ->
                    runCatching { com.forgemind.app.quickcontrols.SpeechQuickField.migrateConfig(json.decodeFromString<EdgeWorkspaceConfig>(raw)).normalized() }.getOrNull()
                }
                val resolved = fromMirror ?: fromDataStore ?: EdgeWorkspaceConfig()
                _edgeWorkspaceConfig.value = resolved
                if (persistMigrations && fromMirror == null && fromDataStore != null) {
                    writeSynchronouslyPersistedEdgeConfig(
                        json.encodeToString(EdgeWorkspaceConfig.serializer(), fromDataStore)
                    )
                }
            }
        }

        val hiddenSet = prefs[Keys.HIDDEN_BUILTIN_PROVIDERS]?.let { raw ->
            runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
                ?.mapTo(LinkedHashSet()) { it.trim().lowercase() }
        } ?: emptySet()
        _hiddenBuiltInProviders.value = hiddenSet

        val storedConfigs = prefs[Keys.PROVIDER_CONFIGS]?.let { raw ->
            runCatching { json.decodeFromString<Map<String, ProviderConfig>>(raw) }.getOrNull()
        } ?: emptyMap()

        val merged = defaultProviderConfigs().toMutableMap()
        storedConfigs.forEach { (id, cfg) ->
            val apiKey = secretPrefs.getString("api_key_$id", "") ?: cfg.apiKeysRaw
            merged[id] = cfg.copy(apiKeysRaw = apiKey)
        }
        // A separately stored real key still represents an existing connection, even without public JSON.
        ProviderType.entries.forEach { type ->
            if (type.id !in merged && !secretPrefs.getString("api_key_${type.id}", "").isNullOrBlank()) {
                merged[type.id] = ProviderConfig(type.id, baseUrl = type.defaultBaseUrl,
                    modelId = type.defaultModel, contextWindow = type.defaultContextWindow)
            }
        }
        // Hydrate any keys stored independently
        merged.keys.forEach { id ->
            val sec = secretPrefs.getString("api_key_$id", null)
            if (sec != null) {
                merged[id] = merged.getValue(id).copy(apiKeysRaw = sec)
            }
        }
        merged.putAll(proxySecrets.hydrateAll(merged))
        _providerConfigs.value = merged

        val desiredActive = prefs[Keys.ACTIVE_PROVIDER] ?: ProviderType.OPENROUTER.id
        val visible = orderedProviderConfigs(merged, hiddenSet)
        _activeProviderId.value = if (visible.any { it.providerId == desiredActive }) {
            desiredActive
        } else {
            visible.firstOrNull()?.providerId ?: ProviderType.OPENROUTER.id
        }

        voiceSettingsMutex.withLock {
            speechStateLoaded=false
            val voiceBase = VoicePreferences.decodeStored(prefs[Keys.VOICE_SETTINGS],json)
            val sanitizedVoice = voiceBase.xttsVoice.trim()
            val sanitizedExtVoice = voiceBase.xttsExternalVoice.trim()
            val hydratedVoice = voiceBase.copy(
                xttsVoice = sanitizedVoice,
                xttsExternalVoice = sanitizedExtVoice,
                sttApiKey = secretPrefs.getString("voice_stt_key", voiceBase.sttApiKey) ?: "",
                xttsCfClientId = secretPrefs.getString("xtts_cf_id", voiceBase.xttsCfClientId) ?: "",
                xttsCfClientSecret = secretPrefs.getString("xtts_cf_secret", voiceBase.xttsCfClientSecret) ?: "",
                xttsBearerToken = secretPrefs.getString("xtts_bearer", voiceBase.xttsBearerToken) ?: "",
                xttsExternalBearerToken = secretPrefs.getString("xtts_ext_bearer", voiceBase.xttsExternalBearerToken) ?: "",
                openAiTtsKey = secretPrefs.getString("openai_tts_key", voiceBase.openAiTtsKey) ?: ""
            )

            val loadedRealtimeKeys = RealtimeVoiceProvider.entries.associateWith { secretPrefs.getString(it.credentialSlot(), "").orEmpty() }
            val rawSpeechKeys = secretPrefs.getString(SpeechConnections.SECRET_SLOT, null)
            val storedSpeechKeys = if (rawSpeechKeys.isNullOrBlank()) emptyMap() else json.decodeFromString<Map<String,SpeechConnectionCredentials>>(rawSpeechKeys)
            val migration = SpeechConnections.migrate(hydratedVoice, loadedRealtimeKeys)
            val loadedSpeechKeys = migration.second + storedSpeechKeys
            val loadedVoice = SpeechConnections.hydrate(migration.first,loadedSpeechKeys)
            independentRealtimeKeys = loadedRealtimeKeys
            speechConnectionKeys = loadedSpeechKeys
            _voiceSettings.value = loadedVoice
            speechStateLoaded=true
            _realtimeCredentialRevision.value += 1
        }
        val searchBase = prefs[Keys.SEARCH_SETTINGS]?.let { raw ->
            runCatching { json.decodeFromString<SearchSettings>(raw) }.getOrNull()
        } ?: SearchSettings()
        _searchSettings.value = searchBase.copy(
            tavilyApiKey = secretPrefs.getString("search_tavily", searchBase.tavilyApiKey) ?: "",
            braveApiKey = secretPrefs.getString("search_brave", searchBase.braveApiKey) ?: "",
            googleCseKey = secretPrefs.getString("search_gcse", searchBase.googleCseKey) ?: ""
        )

        _agentSettings.value = prefs[Keys.AGENT_SETTINGS]?.let { raw ->
            runCatching { decodeAgentSettings(raw, json) }.getOrNull()
        } ?: AgentSettings()

        val mcpHostBase = prefs[Keys.MCP_HOST_SETTINGS]?.let { raw ->
            runCatching { json.decodeFromString<McpHostSettings>(raw) }.getOrNull()
        } ?: McpHostSettings()
        var storedHostToken = secretPrefs.getString("mcp_host_token", mcpHostBase.authToken).orEmpty().trim()
        if (storedHostToken.isBlank()) {
            storedHostToken = generateRandomToken()
            secretPrefs.edit().putString("mcp_host_token", storedHostToken).apply()
        }
        val hydratedMcpHost = mcpHostBase.copy(
            port = mcpHostBase.port.coerceIn(1024, 65535),
            authToken = storedHostToken
        )
        _mcpHostSettings.value = hydratedMcpHost
        ForgeAccessibilityService.visualTouchFeedback = hydratedMcpHost.visualTouchFeedback

        _localAiSettings.value = prefs[Keys.LOCAL_AI_SETTINGS]?.let { raw ->
            runCatching { json.decodeFromString<LocalAiSettings>(raw) }.getOrNull()
        } ?: LocalAiSettings()
        _chatArchiveSettings.value = prefs[Keys.CHAT_ARCHIVE_SETTINGS]?.let { raw ->
            runCatching { json.decodeFromString<ChatArchiveSettings>(raw).normalized() }.getOrNull()
        } ?: ChatArchiveSettings()
        val mediaBase = prefs[Keys.MEDIA_GEN_SETTINGS]?.let { raw ->
            runCatching { json.decodeFromString<MediaGenerationSettings>(raw).normalized() }.getOrNull()
        } ?: MediaGenerationSettings()
        _mediaGenerationSettings.value = mediaBase.copy(
            endpoints = mediaBase.endpoints.map { ep ->
                val secKey = secretPrefs.getString("${Keys.MEDIA_KEY_PREFIX}${ep.id}", "") ?: ep.apiKey
                ep.copy(apiKey = secKey)
            }
        ).normalized()
        _initialization.value=true
    } }

    suspend fun exportPortableSettings(includeProtectedSecrets:Boolean=true): com.forgemind.app.data.archive.PortableSettings = configurationGate.write {  providerConfigMutex.withLock {
        val prefs = dataStore.data.first().asMap()
        fun <T> pick(test: (Any) -> Boolean, conv: (Any) -> T): Map<String, T> =
            prefs.filterValues { test(it) }.mapKeys { it.key.name }.mapValues { conv(it.value) }
        val result = com.forgemind.app.data.archive.PortableSettings(
            strings = pick({ it is String }) { it as String },
            booleans = pick({ it is Boolean }) { it as Boolean },
            ints = pick({ it is Int }) { it as Int },
            longs = pick({ it is Long }) { it as Long },
            floats = pick({ it is Float }) { it as Float },
            doubles = pick({ it is Double }) { it as Double },
            stringSets = pick({ it is Set<*> }) { value -> (value as Set<*>).map { it.toString() }.toSet() },
            secrets = if(includeProtectedSecrets) secretPrefs.all.mapValues { (_, value) -> value as? String ?: error("Unsupported secret type") } else emptyMap(),
            proxySecrets = if(includeProtectedSecrets) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { proxySecrets.snapshot() } else null
        )
        val captured = result.strings.size + result.booleans.size + result.ints.size + result.longs.size +
            result.floats.size + result.doubles.size + result.stringSets.size
        check(captured == prefs.size) { "Unsupported setting type" }
        result
    } }

    /** Exact eligible keys only. This path never exports license, MCP host auth, vault history or sync job keys. */
    internal suspend fun exportSynchronizationSecrets(providerIds:Set<String>,sshIds:Set<String>):com.forgemind.app.data.archive.PortableSettings =
        configurationGate.write { providerConfigMutex.withLock {
            require((providerIds+sshIds).all{it.isNotBlank() && it.length<=256 && it.none(Char::isISOControl)})
            val names=listOf("voice_stt_key","xtts_cf_id","xtts_cf_secret","xtts_bearer","xtts_ext_bearer","openai_tts_key",
                "search_tavily","search_brave","search_gcse",SpeechConnections.SECRET_SLOT)+com.forgemind.app.data.model.RealtimeVoiceProvider.entries.map { it.credentialSlot() }+providerIds.map{"api_key_$it"}+
                sshIds.flatMap{listOf("ssh_pwd_$it","ssh_key_$it")}
            val values=names.mapNotNull{key->secretPrefs.getString(key,null)?.let{key to it}}.toMap()
            val proxies=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){proxySecrets.snapshot().filterKeys{it in providerIds}}
            com.forgemind.app.data.archive.PortableSettings(secrets=values,proxySecrets=proxies)
        } }

    internal suspend fun applySynchronizationSecrets(before:Map<String,String>,after:Map<String,String>)=configurationGate.write {
        providerConfigMutex.withLock {com.forgemind.app.data.sync.ConfigurationSyncSecretPatch.apply(protectedSecrets,before,after)}
    }
    internal suspend fun applySynchronizationProxy(before:Map<String,ProviderProxyCredential>,after:Map<String,ProviderProxyCredential>)=configurationGate.write {
        providerConfigMutex.withLock {kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val current=proxySecrets.snapshot()
            val desired=com.forgemind.app.data.sync.ConfigurationSyncMapPatch.apply(current,before,after)
            if(current!=desired)proxySecrets.replace(desired)
            check(proxySecrets.snapshot()==desired){"Proxy synchronization readback differs"}
        }}
    }
    internal suspend fun applySynchronizationPreferences(before:com.forgemind.app.data.archive.PortableSettings,
        after:com.forgemind.app.data.archive.PortableSettings)=configurationGate.write {providerConfigMutex.withLock {
        val patch=com.forgemind.app.data.sync.ConfigurationSyncPreferences
        val old=patch.ordinary(before);val desired=patch.ordinary(after)
        val changed=com.forgemind.app.data.sync.ConfigurationSyncMapPatch.changed(patch.entries(old),patch.entries(desired))
        require(changed.all{it in com.forgemind.app.data.sync.ConfigurationSyncPolicy.preferenceNames-"language" || it==Keys.PROVIDER_CONFIGS.name})
        if(Keys.AGENT_SETTINGS.name in changed) {
            fun local(value:com.forgemind.app.data.archive.PortableSettings)=value.strings[Keys.AGENT_SETTINGS.name]?.let{
                kotlinx.serialization.json.JsonObject(json.parseToJsonElement(it).let{e->e as kotlinx.serialization.json.JsonObject}
                    .filterKeys{field->field !in com.forgemind.app.data.sync.ConfigurationSyncPolicy.agentFields})}?:kotlinx.serialization.json.JsonObject(emptyMap())
            require(local(old)==local(desired)){"Local tool permissions cannot be changed by synchronization"}
        }
        dataStore.edit { prefs->
            fun snapshot()=patch.fromEntries(prefs.asMap().mapKeys{it.key.name})
            val current=snapshot();val result=patch.apply(current,old,desired)
            val actualChanges=com.forgemind.app.data.sync.ConfigurationSyncMapPatch.changed(patch.entries(current),patch.entries(result))
            for(key in prefs.asMap().keys.filter{it.name in actualChanges}) {
                @Suppress("UNCHECKED_CAST") prefs.remove(key as androidx.datastore.preferences.core.Preferences.Key<Any>)
            }
            for(name in actualChanges)when {
                name in result.strings->prefs[stringPreferencesKey(name)]=result.strings.getValue(name)
                name in result.booleans->prefs[booleanPreferencesKey(name)]=result.booleans.getValue(name)
                name in result.ints->prefs[androidx.datastore.preferences.core.intPreferencesKey(name)]=result.ints.getValue(name)
                name in result.longs->prefs[androidx.datastore.preferences.core.longPreferencesKey(name)]=result.longs.getValue(name)
                name in result.floats->prefs[androidx.datastore.preferences.core.floatPreferencesKey(name)]=result.floats.getValue(name)
                name in result.doubles->prefs[androidx.datastore.preferences.core.doublePreferencesKey(name)]=result.doubles.getValue(name)
                name in result.stringSets->prefs[androidx.datastore.preferences.core.stringSetPreferencesKey(name)]=result.stringSets.getValue(name)
            }
            check(snapshot()==result){"Preference synchronization readback differs"}
        }
    }}

    fun validatePortableSettings(value: com.forgemind.app.data.archive.PortableSettings) {
        protectedSecrets.validateExport(value.secrets)
        val typedKeys = listOf(value.strings.keys, value.booleans.keys, value.ints.keys, value.longs.keys,
            value.floats.keys, value.doubles.keys, value.stringSets.keys).flatten()
        require(typedKeys.size + value.secrets.size <= 4096)
        require(typedKeys.size == typedKeys.toSet().size)
        require((typedKeys + value.secrets.keys).all { it.isNotBlank() && it.length <= 512 })
        value.proxySecrets?.let(proxySecrets::validate)
        value.strings[Keys.PROVIDER_CONFIGS.name]?.let { raw ->
            val configs=json.decodeFromString<Map<String, ProviderConfig>>(raw)
            configs.forEach { (id,cfg) ->
                require(cfg.modelPrices.size<=500 && cfg.modelPrices.keys.all { it.isNotBlank() && it.length<=512 })
                cfg.modelPrices.values.forEach { it.validate() }
                cfg.proxy.validate(requireCredentials=false)
                require(cfg.proxy.username.isEmpty() && cfg.proxy.password.isEmpty()) { "Proxy secrets must not be in ordinary settings" }
                if(cfg.proxy.authEnabled) require(value.proxySecrets?.containsKey(id)==true) { "Proxy credentials missing from backup" }
            }
        }
        value.strings[Keys.VOICE_SETTINGS.name]?.let { json.decodeFromString<VoiceSettings>(it) }
        value.strings[Keys.SEARCH_SETTINGS.name]?.let { json.decodeFromString<SearchSettings>(it) }
        value.strings[Keys.AGENT_SETTINGS.name]?.let { decodeAgentSettings(it, json) }
        value.strings[Keys.MCP_HOST_SETTINGS.name]?.let { json.decodeFromString<McpHostSettings>(it) }
        value.strings[Keys.LOCAL_AI_SETTINGS.name]?.let { json.decodeFromString<LocalAiSettings>(it) }
        value.strings[Keys.CHAT_ARCHIVE_SETTINGS.name]?.let { json.decodeFromString<ChatArchiveSettings>(it) }
        value.strings[Keys.MEDIA_GEN_SETTINGS.name]?.let { raw ->
            val decoded = json.decodeFromString<MediaGenerationSettings>(raw)
            require(decoded.endpoints.size <= 40)
            decoded.endpoints.forEach { ep ->
                require(ep.apiKey.isEmpty()) { "Media endpoint secrets must not be in ordinary settings" }
            }
        }
        value.strings[Keys.UI_THEME_SETTINGS.name]?.let { json.decodeFromString<UiThemeSettings>(it) }
        value.strings[Keys.FAVORITE_MODELS_JSON.name]?.let { json.decodeFromString<List<String>>(it) }
        value.strings[Keys.HIDDEN_BUILTIN_PROVIDERS.name]?.let { json.decodeFromString<List<String>>(it) }
    }

    suspend fun importPortableSettings(value: com.forgemind.app.data.archive.PortableSettings,
                                       dropUnavailableGrants: Boolean) = configurationGate.write {  providerConfigMutex.withLock {
        validatePortableSettings(value)
        value.proxySecrets?.let { imported -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { proxySecrets.replace(imported) } }
        val secrets = secretPrefs.edit().clear()
        value.secrets.forEach { (key, text) -> secrets.putString(key, text) }
        check(secrets.commit()) { "Could not store restored secrets" }
        restoreConfigurationPreferences(value,dropUnavailableGrants)
    } }

    internal fun configurationEdgeMirror():String?=context.getSharedPreferences("edge_workspace_persist",Context.MODE_PRIVATE).getString("edge_workspace_config_json",null)
    internal fun restoreConfigurationEdgeMirror(value:String?)=configurationGate.writeNow {
        val prefs=context.getSharedPreferences("edge_workspace_persist",Context.MODE_PRIVATE)
        val editor=prefs.edit();if(value==null)editor.remove("edge_workspace_config_json") else editor.putString("edge_workspace_config_json",value)
        check(editor.commit());check(configurationEdgeMirror()==value)
    }
    internal suspend fun restoreConfigurationProxy(value:Map<String,ProviderProxyCredential>)=configurationGate.write {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){proxySecrets.replace(value)}
    }
    internal suspend fun restoreConfigurationSecrets(value:Map<String,String>)=configurationGate.write {
        val editor=secretPrefs.edit().clear();value.forEach{(key,text)->editor.putString(key,text)};check(editor.commit())
    }
    internal suspend fun restoreConfigurationPreferences(value:com.forgemind.app.data.archive.PortableSettings,dropUnavailableGrants:Boolean=false)=configurationGate.write {
        dataStore.edit { prefs ->
            prefs.clear()
            value.strings.forEach { (key, text) ->
                if (!dropUnavailableGrants || key !in setOf(Keys.SAF_TREE_URI.name, Keys.ACTIVE_SESSION_ID.name)) {
                    prefs[stringPreferencesKey(key)] = text
                }
            }
            value.booleans.forEach { (key, flag) -> prefs[booleanPreferencesKey(key)] = flag }
            value.ints.forEach { (key, n) -> prefs[androidx.datastore.preferences.core.intPreferencesKey(key)] = n }
            value.longs.forEach { (key, n) -> prefs[androidx.datastore.preferences.core.longPreferencesKey(key)] = n }
            value.floats.forEach { (key, n) -> prefs[androidx.datastore.preferences.core.floatPreferencesKey(key)] = n }
            value.doubles.forEach { (key, n) -> prefs[androidx.datastore.preferences.core.doublePreferencesKey(key)] = n }
            value.stringSets.forEach { (key, set) -> prefs[androidx.datastore.preferences.core.stringSetPreferencesKey(key)] = set }
        }
    }

    fun getActiveProviderConfig(): ProviderConfig {
        val id = _activeProviderId.value
        return _providerConfigs.value[id] ?: ProviderConfig(providerId = id)
    }

    fun getProviderConfig(providerId: String): ProviderConfig =
        _providerConfigs.value[providerId] ?: ProviderConfig(providerId = providerId)

    suspend fun setActiveProvider(providerId: String) = configurationGate.write {
        _activeProviderId.value = providerId
        // If user explicitly activates a built-in provider that was hidden, unhide it
        val lower = providerId.trim().lowercase()
        if (lower in _hiddenBuiltInProviders.value) {
            val nextHidden = _hiddenBuiltInProviders.value - lower
            _hiddenBuiltInProviders.value = nextHidden
            dataStore.edit {
                it[Keys.HIDDEN_BUILTIN_PROVIDERS] = json.encodeToString(nextHidden.toList())
            }
        }
        dataStore.edit { it[Keys.ACTIVE_PROVIDER] = providerId }
    }

    suspend fun saveProviderConfig(config: ProviderConfig) = configurationGate.write {  providerConfigMutex.withLock {
        // Once cross-store persistence starts, finish it before observing caller cancellation.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO+kotlinx.coroutines.NonCancellable) {
            require(config.modelPrices.size<=500 && config.modelPrices.keys.all { it.isNotBlank() && it.length<=512 })
            config.modelPrices.values.forEach { it.validate() }
            val proxy=config.proxy.normalized().also { it.validate() }
            val clean=config.copy(proxy=if(proxy.authEnabled) proxy else proxy.withoutSecrets())
            val prior=_providerConfigs.value[config.providerId]
            val snapshot=if(proxy.authEnabled) proxySecrets.snapshot()
                else if(prior?.proxy?.authEnabled==true) runCatching { proxySecrets.snapshot() }.getOrNull() else null
            val touchSecrets=snapshot!=null && (proxy.authEnabled || prior?.proxy?.authEnabled==true)
            val oldProxy=snapshot?.get(config.providerId)
            val oldKey=secretPrefs.getString("api_key_${config.providerId}",null)
            try {
                if(touchSecrets) proxySecrets.put(config.providerId,if(proxy.authEnabled) ProviderProxyCredential(proxy.username,proxy.password) else null)
                check(secretPrefs.edit().putString("api_key_${config.providerId}",config.apiKeysRaw).commit()) { "Could not save provider key" }
                val hidden=_hiddenBuiltInProviders.value-config.providerId.trim().lowercase()
                val updated=_providerConfigs.value.toMutableMap().apply { put(config.providerId,clean) }
                val sanitized=updated.mapValues { (_,c) -> c.copy(apiKeysRaw="",proxy=c.proxy.withoutSecrets()) }
                dataStore.edit {
                    it[Keys.PROVIDER_CONFIGS]=json.encodeToString(sanitized)
                    it[Keys.HIDDEN_BUILTIN_PROVIDERS]=json.encodeToString(hidden.toList())
                }
                _hiddenBuiltInProviders.value=hidden
                _providerConfigs.value=updated
            } catch(cancelled: kotlinx.coroutines.CancellationException) {
                if(touchSecrets) runCatching { proxySecrets.put(config.providerId,oldProxy) }
                secretPrefs.edit().apply { if(oldKey==null) remove("api_key_${config.providerId}") else putString("api_key_${config.providerId}",oldKey) }.commit()
                throw cancelled
            } catch(_: Exception) {
                if(touchSecrets) runCatching { proxySecrets.put(config.providerId,oldProxy) }
                secretPrefs.edit().apply { if(oldKey==null) remove("api_key_${config.providerId}") else putString("api_key_${config.providerId}",oldKey) }.commit()
                error("Could not save provider settings; check proxy configuration and encrypted storage")
            }
        }
    } }

    suspend fun removeProvider(providerId: String): Boolean = configurationGate.write {  providerConfigMutex.withLock {
        val cleanId = providerId.trim()
        if (cleanId.isEmpty()) return@withLock false
        val currentlyVisible = orderedProviderConfigs(_providerConfigs.value, _hiddenBuiltInProviders.value)


        if(_providerConfigs.value[cleanId]?.proxy?.authEnabled==true)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { proxySecrets.put(cleanId,null) }
        secretPrefs.edit().remove("api_key_$cleanId").apply()
        val updated = _providerConfigs.value.toMutableMap()
        val builtIn = ProviderType.findById(cleanId)
        var nextHidden = _hiddenBuiltInProviders.value

        if (builtIn != null) {
            updated[builtIn.id] = ProviderConfig(
                providerId = builtIn.id,
                baseUrl = builtIn.defaultBaseUrl,
                modelId = builtIn.defaultModel,
                contextWindow = builtIn.defaultContextWindow
            )
            nextHidden = nextHidden + builtIn.id.lowercase()
            _hiddenBuiltInProviders.value = nextHidden
        } else {
            updated.remove(cleanId)
        }

        _providerConfigs.value = updated
        val sanitized = updated.mapValues { (_, c) -> c.copy(apiKeysRaw = "",proxy=c.proxy.withoutSecrets()) }
        dataStore.edit {
            it[Keys.PROVIDER_CONFIGS] = json.encodeToString(sanitized)
            it[Keys.HIDDEN_BUILTIN_PROVIDERS] = json.encodeToString(nextHidden.toList())
        }

        if (_activeProviderId.value.equals(cleanId, ignoreCase = true)) {
            val fallback = orderedProviderConfigs(updated, nextHidden).firstOrNull()?.providerId
                ?: ProviderType.OPENROUTER.id
            setActiveProvider(fallback)
        }
        return@withLock true
    } }

    suspend fun deleteCustomProvider(providerId: String) {
        removeProvider(providerId)
    }

    suspend fun resetBuiltInProviders(clearApiKeys:Boolean=false) = configurationGate.write { providerConfigMutex.withLock {
        val updated = _providerConfigs.value.toMutableMap()
        val proxyIds=ProviderType.entries.map { it.id }.filter { updated[it]?.proxy?.authEnabled==true }.toSet()
        if(proxyIds.isNotEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { proxySecrets.remove(proxyIds) }
        val secEditor = secretPrefs.edit()
        ProviderType.entries.filter { it.id in updated }.forEach { type ->
            val keptKey = if (clearApiKeys) {
                secEditor.remove("api_key_${type.id}")
                ""
            } else {
                updated[type.id]?.apiKeysRaw
                    ?: secretPrefs.getString("api_key_${type.id}", "").orEmpty()
            }
            updated[type.id] = ProviderConfig(
                providerId = type.id,
                apiKeysRaw = keptKey,
                baseUrl = type.defaultBaseUrl,
                modelId = type.defaultModel,
                contextWindow = type.defaultContextWindow
            )
        }
        if (clearApiKeys) secEditor.apply()

        _hiddenBuiltInProviders.value = emptySet()
        _providerConfigs.value = updated
        val sanitized = updated.mapValues { (_, c) -> c.copy(apiKeysRaw = "",proxy=c.proxy.withoutSecrets()) }
        dataStore.edit {
            it[Keys.HIDDEN_BUILTIN_PROVIDERS] = json.encodeToString(emptyList<String>())
            it[Keys.PROVIDER_CONFIGS] = json.encodeToString(sanitized)
        }
        if (_activeProviderId.value !in updated.keys) {
            setActiveProvider(ProviderType.OPENROUTER.id)
        }
    } }

    suspend fun saveUiThemeSettings(settings: UiThemeSettings) = configurationGate.write {
        _uiThemeSettings.value = settings
        ForgeColors.applyTheme(settings)
        dataStore.edit {
            it[Keys.UI_THEME_SETTINGS] = json.encodeToString(settings)
        }
    }

    suspend fun resetUiThemeSettings() {
        saveUiThemeSettings(UiThemeSettings())
    }

    suspend fun saveEdgeWorkspaceConfig(config: EdgeWorkspaceConfig) = configurationGate.write {
        edgeConfigMutex.withLock {
            val clean = com.forgemind.app.quickcontrols.SpeechQuickField.migrateConfig(config).normalized()
            val encoded = json.encodeToString(EdgeWorkspaceConfig.serializer(), clean)
            edgeConfigDirtyInProcess = true
            _edgeWorkspaceConfig.value = clean
            writeSynchronouslyPersistedEdgeConfig(encoded)
            dataStore.edit {
                it[Keys.EDGE_WORKSPACE_CONFIG] = encoded
            }
        }
    }

    suspend fun updateEdgeWorkspaceConfig(
        transform: (EdgeWorkspaceConfig) -> EdgeWorkspaceConfig
    ): EdgeWorkspaceConfig = configurationGate.write {  edgeConfigMutex.withLock {
        val current = _edgeWorkspaceConfig.value
        val clean = com.forgemind.app.quickcontrols.SpeechQuickField.migrateConfig(transform(current)).normalized()
        val encoded = json.encodeToString(EdgeWorkspaceConfig.serializer(), clean)
        edgeConfigDirtyInProcess = true
        _edgeWorkspaceConfig.value = clean
        writeSynchronouslyPersistedEdgeConfig(encoded)
        dataStore.edit {
            it[Keys.EDGE_WORKSPACE_CONFIG] = encoded
        }
        clean
    } }

    suspend fun setConnectionStripExpanded(expanded: Boolean) = configurationGate.write {
        _connectionStripExpanded.value = expanded
        dataStore.edit {
            it[Keys.CONNECTION_STRIP_EXPANDED] = expanded
        }
    }

    private suspend fun persistSpeechState(settings: VoiceSettings, credentials: Map<String,SpeechConnectionCredentials>) {
        check(speechStateLoaded) { "voice_credentials_not_loaded" }
        require(settings.speechConnections.size <= 200 && settings.speechConnections.distinctBy { it.id }.size == settings.speechConnections.size)
        val active = mapOf("voice_stt_key" to settings.sttApiKey, "xtts_cf_id" to settings.xttsCfClientId,
            "xtts_cf_secret" to settings.xttsCfClientSecret, "xtts_bearer" to settings.xttsBearerToken,
            "xtts_ext_bearer" to settings.xttsExternalBearerToken, "openai_tts_key" to settings.openAiTtsKey,
            SpeechConnections.SECRET_SLOT to json.encodeToString(credentials))
        val before = active.keys.associateWith { secretPrefs.getString(it, null) }
        try {
            check(secretPrefs.edit().apply { active.forEach { (key,value) -> putString(key,value) } }.commit())
            persistVoiceMetadata(settings)
        } catch (error: Throwable) {
            secretPrefs.edit().apply { before.forEach { (key,value) -> if(value==null) remove(key) else putString(key,value) } }.commit()
            throw error
        }
        speechConnectionKeys = credentials
        _voiceSettings.value = settings
        _realtimeCredentialRevision.value += 1
    }
    suspend fun saveSpeechConnection(connection: SpeechConnection, credentials: SpeechConnectionCredentials, select: Boolean,
        before:SpeechConnection?=null,beforeCredentials:SpeechConnectionCredentials?=null) = configurationGate.write {
        voiceSettingsMutex.withLock {
            val current = _voiceSettings.value
            val live=current.speechConnections.firstOrNull {it.id==connection.id}
            val (record,keys)=if(before==null) connection to credentials else SpeechConnections.mergeEdit(
                before,connection,live,requireNotNull(beforeCredentials),credentials,speechCredentials(connection.id))
            SpeechConnections.validate(record)
            require(current.speechConnections.none { it.id == record.id && it.kind != record.kind })
            val list = current.speechConnections.filterNot { it.id==record.id } + record
            var next = current.copy(speechConnections=list,speechConnectionsVersion=1)
            if(select || SpeechConnections.selected(current,record.kind)==record.id) next=SpeechConnections.apply(next,record,keys)
            persistSpeechState(next,speechConnectionKeys + (record.id to keys))
        }
    }
    suspend fun selectSpeechConnection(id: String) = configurationGate.write { voiceSettingsMutex.withLock {
        val current=_voiceSettings.value;val entry=current.speechConnections.single { it.id==id }
        persistSpeechState(SpeechConnections.apply(current,entry,speechCredentials(id)),speechConnectionKeys)
    } }
    suspend fun selectSpeechBuiltin(kind: SpeechConnectionKind, builtin: String) = configurationGate.write { voiceSettingsMutex.withLock {
        val current=_voiceSettings.value
        val next=when(kind) {
            SpeechConnectionKind.STT -> {require(builtin=="android");current.copy(sttProvider=com.forgemind.app.data.model.SttProviderType.ANDROID_SPEECH,activeSttConnectionId="")}
            SpeechConnectionKind.TTS -> {require(builtin in setOf("android","edge"));current.copy(ttsProvider=if(builtin=="edge") com.forgemind.app.data.model.TtsProviderType.MICROSOFT_EDGE else com.forgemind.app.data.model.TtsProviderType.ANDROID_TTS,activeTtsConnectionId="")}
            SpeechConnectionKind.REALTIME -> {require(builtin=="standard");current.copy(handsFreeBackend=com.forgemind.app.data.model.HandsFreeBackend.STANDARD)}
        }
        persistSpeechState(next,speechConnectionKeys)
    } }
    suspend fun deleteSpeechConnection(id: String) = configurationGate.write { voiceSettingsMutex.withLock {
        val current=_voiceSettings.value;val removed=current.speechConnections.single { it.id==id }
        var next=current.copy(speechConnections=current.speechConnections.filterNot { it.id==id })
        if(SpeechConnections.selected(current,removed.kind)==id) next=when(removed.kind) {
            SpeechConnectionKind.STT -> next.copy(sttProvider=com.forgemind.app.data.model.SttProviderType.ANDROID_SPEECH,activeSttConnectionId="")
            SpeechConnectionKind.TTS -> next.copy(ttsProvider=com.forgemind.app.data.model.TtsProviderType.MICROSOFT_EDGE,activeTtsConnectionId="")
            SpeechConnectionKind.REALTIME -> next.copy(handsFreeBackend=com.forgemind.app.data.model.HandsFreeBackend.STANDARD,activeRealtimeConnectionId="")
        }
        persistSpeechState(next,speechConnectionKeys-id)
    } }

    suspend fun saveVoiceSettings(requested: VoiceSettings) = configurationGate.write { voiceSettingsMutex.withLock {
        saveVoiceSettingsLocked(requested)
    } }
    suspend fun saveVoicePreferences(before:VoiceSettings,draft:VoiceSettings) = configurationGate.write { voiceSettingsMutex.withLock {
        saveVoiceSettingsLocked(VoicePreferences.patch(before,draft,_voiceSettings.value))
    } }
    private suspend fun saveVoiceSettingsLocked(requested:VoiceSettings) {
        val current = _voiceSettings.value
        var settings = requested.preserveRealtimeFrom(current).copy(speechConnections=current.speechConnections,
            speechConnectionsVersion=current.speechConnectionsVersion,activeSttConnectionId=current.activeSttConnectionId,
            activeTtsConnectionId=current.activeTtsConnectionId,activeRealtimeConnectionId=current.activeRealtimeConnectionId)
        // Legacy engine quick controls select a configured record; they never revive an unbound flat slot.
        if(settings.activeSttConnectionId.isBlank() && settings.sttProvider!=com.forgemind.app.data.model.SttProviderType.ANDROID_SPEECH) {
            val candidates=settings.speechConnections.filter {it.kind==SpeechConnectionKind.STT && it.sttProvider==settings.sttProvider}
            val selected=candidates.firstOrNull {it.url==settings.sttBaseUrl} ?: candidates.firstOrNull() ?: error("voice_connection_missing")
            settings=SpeechConnections.apply(settings,selected,speechCredentials(selected.id))
        }
        if(settings.activeTtsConnectionId.isBlank() && settings.ttsProvider !in setOf(com.forgemind.app.data.model.TtsProviderType.ANDROID_TTS,com.forgemind.app.data.model.TtsProviderType.MICROSOFT_EDGE)) {
            val candidates=settings.speechConnections.filter {it.kind==SpeechConnectionKind.TTS && it.ttsProvider==settings.ttsProvider}
            val url=if(settings.ttsProvider in setOf(com.forgemind.app.data.model.TtsProviderType.XTTS_V2,com.forgemind.app.data.model.TtsProviderType.XTTS_EXTERNAL)) settings.activeXttsBaseUrl() else settings.openAiTtsUrl
            val selected=candidates.firstOrNull {it.url==url} ?: candidates.firstOrNull() ?: error("voice_connection_missing")
            settings=SpeechConnections.apply(settings,selected,speechCredentials(selected.id))
        }
        var keys=speechConnectionKeys
        for(kind in listOf(SpeechConnectionKind.STT,SpeechConnectionKind.TTS)) {
            val entry=settings.speechConnections.firstOrNull { it.id==SpeechConnections.selected(settings,kind) } ?: continue
            // A Save from an older screen cannot replace a newly selected service or its key.
            if(SpeechConnections.selected(requested,kind)!=entry.id) {
                settings=SpeechConnections.apply(settings,entry,speechCredentials(entry.id))
                continue
            }
            val same=if(kind==SpeechConnectionKind.STT) settings.sttProvider==entry.sttProvider else settings.ttsProvider==entry.ttsProvider
            if(same) {
                settings=settings.copy(speechConnections=settings.speechConnections.map { if(it.id==entry.id) SpeechConnections.capture(it.id,it.name,it.kind,settings) else it })
                keys=keys+(entry.id to SpeechConnections.credentials(settings,kind))
            }
            else settings=if(kind==SpeechConnectionKind.STT) settings.copy(activeSttConnectionId="") else settings.copy(activeTtsConnectionId="")
        }
        com.forgemind.app.voice.SpeechHttpRequest.validateSettings(settings)
        persistSpeechState(settings,keys)
    }

    suspend fun saveRealtimeVoiceSettings(settings: VoiceSettings, independentKeys: Map<com.forgemind.app.data.model.RealtimeVoiceProvider, String> = emptyMap()) = configurationGate.write { voiceSettingsMutex.withLock {
        var merged = _voiceSettings.value.copy(handsFreeBackend = settings.handsFreeBackend,
            realtimeProvider = settings.realtimeProvider, realtimeOpenAi = settings.realtimeOpenAi,
            realtimeGemini = settings.realtimeGemini, realtimeGrok = settings.realtimeGrok, realtimeCustom = settings.realtimeCustom)
        listOf(merged.realtimeOpenAi, merged.realtimeGemini, merged.realtimeGrok, merged.realtimeCustom).forEach { it.validateAddress() }
        val active=merged.speechConnections.firstOrNull { it.id==merged.activeRealtimeConnectionId }
        var credentialMap=speechConnectionKeys
        if(active!=null) {
            merged=merged.copy(speechConnections=merged.speechConnections.map { if(it.id==active.id) SpeechConnections.capture(it.id,it.name,it.kind,merged) else it })
            independentKeys[settings.realtimeProvider]?.let { key -> credentialMap=credentialMap+(active.id to speechCredentials(active.id).copy(key=key)) }
        }
        val oldKeys = independentKeys.keys.associateWith { secretPrefs.getString(it.credentialSlot(), null) }
        try {
            if (independentKeys.isNotEmpty()) check(secretPrefs.edit().apply {
                independentKeys.forEach { (provider, key) -> putString(provider.credentialSlot(), key) }
            }.commit())
            persistSpeechState(merged,credentialMap)
        } catch (failure: Throwable) {
            if (independentKeys.isNotEmpty()) secretPrefs.edit().apply {
                oldKeys.forEach { (provider, key) -> if (key == null) remove(provider.credentialSlot()) else putString(provider.credentialSlot(), key) }
            }.commit()
            throw failure
        }
        independentRealtimeKeys = independentRealtimeKeys + independentKeys
        _voiceSettings.value = merged
        _realtimeCredentialRevision.value += 1
    } }

    /** Microphone gestures are public preferences; changing them must never write credential stores. */
    suspend fun saveDictationMode(mode: com.forgemind.app.data.model.DictationMode) = updateDictationPreferences(mode = mode)
    suspend fun saveDictationAutoSend(mode: com.forgemind.app.data.model.DictationMode, enabled: Boolean) =
        updateDictationPreferences(autoSendMode = mode, autoSend = enabled)
    private suspend fun updateDictationPreferences(mode: com.forgemind.app.data.model.DictationMode? = null,
        autoSendMode: com.forgemind.app.data.model.DictationMode? = null, autoSend: Boolean? = null) = configurationGate.write { voiceSettingsMutex.withLock {
        val current = _voiceSettings.value
        val merged = current.copy(dictationMode = mode ?: current.dictationMode,
            dictationTapAutoSend = if (autoSendMode == com.forgemind.app.data.model.DictationMode.TAP_TO_RECORD) autoSend else current.dictationTapAutoSend,
            dictationHoldAutoSend = if (autoSendMode == com.forgemind.app.data.model.DictationMode.HOLD_TO_RECORD) autoSend else current.dictationHoldAutoSend)
        persistSpeechState(merged,speechConnectionKeys)
    } }

    suspend fun saveSearchSettings(settings: SearchSettings) = configurationGate.write {
        secretPrefs.edit()
            .putString("search_tavily", settings.tavilyApiKey)
            .putString("search_brave", settings.braveApiKey)
            .putString("search_gcse", settings.googleCseKey)
            .apply()
        _searchSettings.value = settings
        val sanitized = settings.copy(
            tavilyApiKey = "",
            braveApiKey = "",
            googleCseKey = ""
        )
        dataStore.edit {
            it[Keys.SEARCH_SETTINGS] = json.encodeToString(sanitized)
        }
    }

    suspend fun saveAgentSettings(settings: AgentSettings) = configurationGate.write {
        _agentSettings.value = settings
        dataStore.edit {
            it[Keys.AGENT_SETTINGS] = json.encodeToString(settings)
        }
    }

    suspend fun saveMcpHostSettings(settings: McpHostSettings) = configurationGate.write {
        val cleanPort = settings.port.coerceIn(1024, 65535)
        val token = settings.authToken.trim().ifBlank {
            secretPrefs.getString("mcp_host_token", null)?.takeIf { it.isNotBlank() } ?: generateRandomToken()
        }
        secretPrefs.edit().putString("mcp_host_token", token).apply()
        val normalized = settings.copy(port = cleanPort, authToken = token)
        _mcpHostSettings.value = normalized
        ForgeAccessibilityService.visualTouchFeedback = normalized.visualTouchFeedback
        val sanitized = normalized.copy(authToken = "")
        dataStore.edit {
            it[Keys.MCP_HOST_SETTINGS] = json.encodeToString(sanitized)
        }
    }

    suspend fun regenerateMcpHostToken(): String = configurationGate.write {
        val fresh = generateRandomToken()
        saveMcpHostSettings(_mcpHostSettings.value.copy(authToken = fresh))
        return@write fresh
    }

    suspend fun saveLocalAiSettings(settings: LocalAiSettings) = configurationGate.write {
        _localAiSettings.value = settings
        dataStore.edit {
            it[Keys.LOCAL_AI_SETTINGS] = json.encodeToString(settings)
        }
    }

    suspend fun saveChatArchiveSettings(settings: ChatArchiveSettings) = configurationGate.write {
        val normalized = settings.normalized()
        _chatArchiveSettings.value = normalized
        dataStore.edit {
            it[Keys.CHAT_ARCHIVE_SETTINGS] = json.encodeToString(normalized)
        }
    }

    suspend fun saveMediaGenerationSettings(settings: MediaGenerationSettings) = configurationGate.write {
        val normalized = settings.normalized()
        val activeIds = normalized.endpoints.map { it.id }.toSet()
        val editor = secretPrefs.edit()
        secretPrefs.all.keys
            .filter { it.startsWith(Keys.MEDIA_KEY_PREFIX) && it.removePrefix(Keys.MEDIA_KEY_PREFIX) !in activeIds }
            .forEach { editor.remove(it) }
        normalized.endpoints.forEach { ep ->
            val keyName = "${Keys.MEDIA_KEY_PREFIX}${ep.id}"
            val cleanKey = ep.apiKey.trim()
            if (cleanKey.isEmpty()) editor.remove(keyName) else editor.putString(keyName, cleanKey)
        }
        check(editor.commit()) { "Could not save media endpoint keys" }
        val sanitized = normalized.sanitizedForDataStore()
        _mediaGenerationSettings.value = normalized
        dataStore.edit {
            it[Keys.MEDIA_GEN_SETTINGS] = json.encodeToString(sanitized)
        }
    }

    suspend fun upsertMediaEndpoint(endpoint: MediaEndpointConfig) {
        val clean = endpoint.normalized()
        val current = _mediaGenerationSettings.value.endpoints
        val replaced = if (current.any { it.id == clean.id }) {
            current.map { if (it.id == clean.id) clean else it }
        } else {
            current + clean
        }
        val withDefault = if (clean.isDefault) {
            replaced.map { if (it.kind == clean.kind && it.id != clean.id) it.copy(isDefault = false) else it }
        } else {
            replaced
        }
        saveMediaGenerationSettings(MediaGenerationSettings(withDefault))
    }

    suspend fun deleteMediaEndpoint(endpointId: String) {
        val next = _mediaGenerationSettings.value.endpoints.filterNot { it.id == endpointId }
        saveMediaGenerationSettings(MediaGenerationSettings(next))
    }

    suspend fun setMediaEndpointDefault(endpointId: String) {
        val target = _mediaGenerationSettings.value.endpoints.firstOrNull { it.id == endpointId } ?: return
        val next = _mediaGenerationSettings.value.endpoints.map { ep ->
            if (ep.kind == target.kind) ep.copy(isDefault = ep.id == endpointId, enabled = if (ep.id == endpointId) true else ep.enabled)
            else ep
        }
        saveMediaGenerationSettings(MediaGenerationSettings(next))
    }

    suspend fun setEditorTheme(theme: String) = configurationGate.write {
        _editorTheme.value = theme
        dataStore.edit { it[Keys.EDITOR_THEME] = theme }
    }

    suspend fun setSafTreeUri(uri: String?) = configurationGate.write {
        _safTreeUri.value = uri
        dataStore.edit {
            if (uri == null) it.remove(Keys.SAF_TREE_URI)
            else it[Keys.SAF_TREE_URI] = uri
        }
    }

    fun activeSessionIdFlow(): Flow<String?> =
        dataStore.data.map { it[Keys.ACTIVE_SESSION_ID] }

    suspend fun getActiveSessionId(): String? = activeSessionIdFlow().first()

    suspend fun setActiveSessionId(sessionId: String?) = configurationGate.write {
        dataStore.edit {
            if (sessionId == null) it.remove(Keys.ACTIVE_SESSION_ID)
            else it[Keys.ACTIVE_SESSION_ID] = sessionId
        }
    }

    suspend fun removeFavoriteModel(providerId: String, modelId: String) = configurationGate.write {
        val token = "${providerId.trim()}::${modelId.trim()}"
        val next = _favoriteModels.value.filterNot { it == token }
        dataStore.edit { it[Keys.FAVORITE_MODELS_JSON] = json.encodeToString(next) }
        _favoriteModels.value = next
    }

    suspend fun toggleFavoriteModel(providerId: String, modelId: String) = configurationGate.write {
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) return@write
        val token = "${providerId.trim()}::$cleanModel"
        val cur = _favoriteModels.value
        val next = if (token in cur) cur.filterNot { it == token } else listOf(token) + cur
        _favoriteModels.value = next
        dataStore.edit {
            it[Keys.FAVORITE_MODELS_JSON] = json.encodeToString(next)
        }
    }

    companion object {
        private const val TOKEN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

        fun generateRandomToken(length: Int = 28): String {
            val sr = SecureRandom()
            return buildString(length) {
                repeat(length) {
                    append(TOKEN_ALPHABET[sr.nextInt(TOKEN_ALPHABET.length)])
                }
            }
        }

        fun decodeAgentSettings(
            raw: String,
            parser: Json = Json { ignoreUnknownKeys = true }
        ): AgentSettings {
            val stored = parser.decodeFromString<AgentSettings>(raw)
            val objectValue = parser.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject
            val version = (objectValue["permissionPolicyVersion"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 1
            // Preserve effective old denials while removing the former hidden autoApproveSafe veto.
            val decoded = if (version < 2 && !stored.autoApproveAll && !stored.autoApproveSafe)
                stored.copy(autoApproveRead=false,autoApproveFileWrite=false,autoApproveBrowser=false,
                    autoApproveChatManage=false,permissionPolicyVersion=2)
                else stored.copy(permissionPolicyVersion=2)
            // Migrate legacy v1 default (maxTurns=25 before thinkEveryToolCalls existed) to 100
            val hasThinkInterval = raw.contains("\"thinkEveryToolCalls\"")
            return if (!hasThinkInterval && decoded.maxTurns == 25) {
                decoded.copy(maxTurns = 100, thinkEveryToolCalls = 25)
            } else {
                decoded
            }
        }

        /** Templates are not configured connections. Fresh installs start with an empty catalog. */
        fun defaultProviderConfigs(): Map<String, ProviderConfig> = emptyMap()

        fun orderedProviderConfigs(
            configs: Map<String, ProviderConfig>,
            hiddenBuiltIns: Set<String> = emptySet()
        ): List<ProviderConfig> {
            val hiddenNormalized = hiddenBuiltIns.mapTo(HashSet()) { it.lowercase() }
            val builtIns = ProviderType.entries
                .filter { it.id.lowercase() !in hiddenNormalized }
                .mapNotNull { configs[it.id] }
            val builtInIds = ProviderType.entries.mapTo(HashSet()) { it.id.lowercase() }
            val userDefined = configs.values
                .filter { it.providerId.lowercase() !in builtInIds }
                .sortedWith(
                    compareBy<ProviderConfig> { it.effectiveCategory().ordinal }
                        .thenBy { it.customDisplayName.ifBlank { it.providerId }.lowercase() }
                )
            return builtIns + userDefined
        }
    }
}
