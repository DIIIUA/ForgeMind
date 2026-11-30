package com.forgemind.app.data.sync

import android.content.Context
import androidx.room.withTransaction
import com.forgemind.app.data.archive.RoomArchiveExportSource
import com.forgemind.app.data.config.AndroidConfigurationStore
import com.forgemind.app.data.config.ConfigurationBinding
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.i18n.LocaleHelper
import kotlinx.serialization.json.*

/** Real native participant. It deliberately has no service-start, tool execution or process restart API. */
class RoomConfigurationSyncParticipant(private val context:Context,private val db:ForgeMindDatabase,private val settings:SettingsRepository,
    selection:()->ConfigurationBinding,private val selectionBinding:()->String,override val schedules:HistorySyncScheduleStore):ConfigurationSyncParticipant {
    override val gate=AndroidConfigurationStore.gate(context)
    private val capture=RoomConfigurationSyncCapture(context,{db},settings,selection)
    override fun binding()=selectionBinding()
    override suspend fun capture(scopes:Set<ConfigurationSyncScope>,cold:Boolean,providers:Set<String>,ssh:Set<String>)=
        capture.captureOwned(scopes,cold,providers,ssh)
    override suspend fun <T> databaseGuard(action:suspend()->T):T {gate.requireOwnership();return db.withTransaction{action()}}
    override suspend fun databaseFingerprint():String=db.withTransaction {
        val identity=HistorySyncNativeIdentity();RoomArchiveExportSource(db,completeState=true).capture(identity)
        ConfigurationSyncNativeValues(setOf(ConfigurationSyncScope.CONNECTIONS),com.forgemind.app.data.archive.PortableSettings(),
            db.mcpServerDao().getAll(),db.sshProfileDao().getAll(),"").databaseFingerprint(identity.finish())
    }
    override suspend fun scheduleSessions(ids:Set<String>):Set<String> = ids.filter{db.sessionDao().getById(it)!=null}.toSet()
    private fun ids(first:ConfigurationSyncNativeValues,second:ConfigurationSyncNativeValues):Pair<Set<String>,Set<String>> {
        val providers=linkedSetOf<String>();val ssh=linkedSetOf<String>()
        for(value in listOf(first,second)) {
            value.settings.strings["provider_configs_json"]?.let{providers+=ConfigurationSyncCodec.json.parseToJsonElement(it).jsonObject.keys}
            ssh+=value.ssh.map{it.id}
            for(name in value.settings.secrets.keys) {
                val target=ConfigurationSyncBindings.target(ConfigurationSyncKey(ConfigurationSyncKind.SECRET,name))
                if(target.kind==ConfigurationSyncKind.PROVIDER)providers+=target.id
                if(target.kind==ConfigurationSyncKind.SSH)ssh+=target.id
            }
            providers+=value.settings.proxySecrets.orEmpty().keys
        }
        return providers to ssh
    }
    override suspend fun matches(part:ConfigurationSyncPart,expected:ConfigurationSyncNativeValues,other:ConfigurationSyncNativeValues):Boolean {
        gate.requireOwnership()
        return when(part) {
            ConfigurationSyncPart.CONNECTIONS->db.mcpServerDao().getAll().sortedBy{it.id}==expected.mcp.sortedBy{it.id} &&
                db.sshProfileDao().getAll().sortedBy{it.id}==expected.ssh.sortedBy{it.id}
            ConfigurationSyncPart.PREFERENCES->settings.exportPortableSettings(includeProtectedSecrets=false)==ConfigurationSyncPreferences.ordinary(expected.settings)
            ConfigurationSyncPart.LANGUAGE->LocaleHelper.recoveryLanguage(context)==expected.language
            ConfigurationSyncPart.PROXY,ConfigurationSyncPart.SECRETS->{
                if(ConfigurationSyncScope.SECRETS !in expected.scopes)true else {
                    val (providers,ssh)=ids(expected,other);val actual=settings.exportSynchronizationSecrets(providers,ssh)
                    if(part==ConfigurationSyncPart.PROXY)actual.proxySecrets.orEmpty()==expected.settings.proxySecrets.orEmpty()
                    else actual.secrets==expected.settings.secrets
                }
            }
        }
    }
    override suspend fun apply(part:ConfigurationSyncPart,before:ConfigurationSyncNativeValues,after:ConfigurationSyncNativeValues) {
        gate.requireOwnership();schedules.gate.requireOwnership()
        when(part) {
            ConfigurationSyncPart.CONNECTIONS->{
                check(db.inTransaction()){ "Connection replacement must share the real history transaction" }
                check(matches(part,before,after) || matches(part,after,before))
                for(row in after.mcp)db.mcpServerDao().upsert(row)
                for(row in after.ssh)db.sshProfileDao().upsert(row)
                for(id in before.mcp.map{it.id}.toSet()-after.mcp.map{it.id}.toSet())db.mcpServerDao().deleteById(id)
                for(id in before.ssh.map{it.id}.toSet()-after.ssh.map{it.id}.toSet())db.sshProfileDao().deleteById(id)
            }
            ConfigurationSyncPart.PROXY->if(ConfigurationSyncScope.SECRETS in before.scopes)
                settings.applySynchronizationProxy(before.settings.proxySecrets.orEmpty(),after.settings.proxySecrets.orEmpty())
            ConfigurationSyncPart.SECRETS->if(ConfigurationSyncScope.SECRETS in before.scopes)
                settings.applySynchronizationSecrets(before.settings.secrets,after.settings.secrets)
            ConfigurationSyncPart.PREFERENCES->settings.applySynchronizationPreferences(before.settings,after.settings)
            ConfigurationSyncPart.LANGUAGE->{
                val current=LocaleHelper.recoveryLanguage(context);check(current==before.language || current==after.language)
                LocaleHelper.restoreRecoveryLanguage(context,after.language)
            }
        }
    }
    override suspend fun refresh(cold:Boolean){if(!cold)settings.loadAll(persistMigrations=false)}
}
