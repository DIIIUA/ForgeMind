package com.forgemind.app.data.archive

import android.content.Context
import androidx.room.withTransaction
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.db.SshProfileEntity
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.i18n.LocaleHelper
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class PortableSettings(
    val strings: Map<String, String> = emptyMap(),
    val booleans: Map<String, Boolean> = emptyMap(),
    val secrets: Map<String, String> = emptyMap(),
    // Every other DataStore type, so a future numeric setting does not break export.
    val ints: Map<String, Int> = emptyMap(),
    val longs: Map<String, Long> = emptyMap(),
    val floats: Map<String, Float> = emptyMap(),
    val doubles: Map<String, Double> = emptyMap(),
    val stringSets: Map<String, Set<String>> = emptyMap(),
    val proxySecrets: Map<String,com.forgemind.app.data.prefs.ProviderProxyCredential>? = null
)

class SettingsTransfer(private val context: Context, private val settings: SettingsRepository,
                       private val db: ForgeMindDatabase,
                       private val credentials: com.forgemind.app.data.credentials.CredentialVault? = null,
                       private val skills: com.forgemind.app.data.skills.SkillRepository? = null) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }

    suspend fun export(password:CharArray):ByteArray {
        val gate=com.forgemind.app.data.config.AndroidConfigurationStore.gate(context)
        val id=java.util.UUID.randomUUID().toString();gate.freeze(id)
        return try{gate.owned(id){
        val bundle = db.withTransaction {
            com.forgemind.app.data.config.ConfigurationDocument(settings = settings.exportPortableSettings(),
                mcpServers = db.mcpServerDao().getAll(), sshProfiles = db.sshProfileDao().getAll(),
                language = LocaleHelper.getSavedLanguageCode(context), credentials=credentials?.ownerExport(),skills=skills?.ownerExport())
        }
        val value=json.encodeToJsonElement(com.forgemind.app.data.config.ConfigurationDocument.serializer(),bundle) as kotlinx.serialization.json.JsonObject
        val plain = kotlinx.serialization.json.JsonObject(value-"edgeMirror").toString().toByteArray(Charsets.UTF_8)
        try { SettingsBackupCipher.encrypt(plain, password) } finally { plain.fill(0) }
        }}finally{gate.release(id)}
    }

    fun preview(encrypted:ByteArray,password:CharArray)=com.forgemind.app.data.config.ConfigurationDocuments.preview(encrypted,password,settings::validatePortableSettings)

    suspend fun restore(encrypted:ByteArray,password:CharArray) {
        val app=context.applicationContext as? com.forgemind.app.ForgeMindApp
            ?:error("Application configuration recovery unavailable")
        preview(encrypted,password).use{app.container.configurationRecovery.apply(it)}
    }
}
