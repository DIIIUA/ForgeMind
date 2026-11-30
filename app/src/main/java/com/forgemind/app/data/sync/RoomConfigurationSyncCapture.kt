package com.forgemind.app.data.sync

import android.content.Context
import androidx.room.withTransaction
import com.forgemind.app.data.config.AndroidConfigurationStore
import com.forgemind.app.data.config.ConfigurationBinding
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.i18n.LocaleHelper
import java.util.UUID
import kotlinx.serialization.json.*

/** Read-only native adapter. Routine application requires a separate durable coordinated apply owner.
 * Capture neither starts connections/services nor grants their execution on another device.
 */
class RoomConfigurationSyncCapture(private val context:Context,private val database:()->ForgeMindDatabase,
    private val settings:SettingsRepository,private val binding:()->ConfigurationBinding) {
    private val gate=AndroidConfigurationStore.gate(context)
    /** Full local preimage plus credential-presence metadata; still no writes or connection activation. */
    suspend fun captureNative(scopes:Set<ConfigurationSyncScope>):ConfigurationSyncNativeValues {
        val id="configuration-sync-native-"+UUID.randomUUID();gate.freeze(id)
        return try{gate.owned(id){captureOwned(scopes,false)}}finally{gate.release(id)}
    }
    internal suspend fun captureOwned(scopes:Set<ConfigurationSyncScope>,cold:Boolean,
        extraProviders:Set<String> = emptySet(),extraSsh:Set<String> = emptySet()):ConfigurationSyncNativeValues {
            gate.requireOwnership()
            if(!cold)check(settings.initialization.value){"Wait for settings initialization before native configuration capture"}
            val bound=binding().also{it.validate()};val db=database()
            val state=db.withTransaction {
                val ordinary=settings.exportPortableSettings(includeProtectedSecrets=false)
                val mcp=db.mcpServerDao().getAll();val ssh=db.sshProfileDao().getAll()
                val providers=ordinary.strings["provider_configs_json"]?.let{ConfigurationSyncCodec.json.parseToJsonElement(it).jsonObject.keys}.orEmpty()
                val protected=if(ConfigurationSyncScope.SECRETS in scopes)settings.exportSynchronizationSecrets(providers+extraProviders,ssh.map{it.id}.toSet()+extraSsh) else null
                val present=mutableSetOf<ConfigurationSyncKey>()
                if(!cold)for((providerId,p) in settings.providerConfigs.value)if(p.apiKeysRaw.isNotEmpty() || p.proxy.username.isNotEmpty() || p.proxy.password.isNotEmpty())
                    present+=ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER,providerId)
                val voice=settings.voiceSettings.value
                if(!cold && listOf(voice.sttApiKey,voice.xttsCfClientId,voice.xttsCfClientSecret,voice.xttsBearerToken,voice.xttsExternalBearerToken,voice.openAiTtsKey).any{it.isNotEmpty()})
                    present+=ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"voice_settings_json")
                val search=settings.searchSettings.value
                if(!cold && listOf(search.tavilyApiKey,search.braveApiKey,search.googleCseKey).any{it.isNotEmpty()})
                    present+=ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"search_settings_json")
                ConfigurationSyncNativeValues(scopes,ordinary.copy(secrets=protected?.secrets.orEmpty(),proxySecrets=protected?.proxySecrets),
                    mcp,ssh,LocaleHelper.recoveryLanguage(context),present).also{it.validate()}
            }
            check(binding()==bound){"Configuration database selection changed during capture"};return state
    }
    suspend fun capture(scopes:Set<ConfigurationSyncScope>):ConfigurationSyncState {
        val id="configuration-sync-capture-"+UUID.randomUUID();gate.freeze(id)
        return try{gate.owned(id){
            val before=binding().also{it.validate()}
            val db=database()
            val state=db.withTransaction {
                ConfigurationSyncCapture.capture(scopes,
                    ordinary={settings.exportPortableSettings(includeProtectedSecrets=false)},
                    connections={db.mcpServerDao().getAll() to db.sshProfileDao().getAll()},
                    secrets={providers,ssh->settings.exportSynchronizationSecrets(providers,ssh)},
                    language={LocaleHelper.recoveryLanguage(context)})
            }
            check(binding()==before){"Configuration database selection changed during capture"}
            state
        }}finally{gate.release(id)}
    }
}
