package com.forgemind.app.data.credentials

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

interface CredentialBackend {
    fun read(): String?
    /** Must commit atomically; failure must retain the old value. */
    fun write(value: String)
}

class AndroidCredentialBackend(context: Context,private val preferenceName: String="forgemind_credentials"): CredentialBackend {
    private val configurationGate=com.forgemind.app.data.config.AndroidConfigurationStore.gate(context)
    private val generations=AndroidProtectedStoreGenerations.get(context)
    private val prefs by lazy {
        val key=MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        // No plaintext fallback. A temporarily unavailable keystore must not downgrade storage.
        EncryptedSharedPreferences.create(context,preferenceName,key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }
    override fun read():String?=configurationGate.writeNow {
        val generated=if(preferenceName in ProtectedStoreGenerations.STORES)generations.read(preferenceName)else null
        if(generated!=null)generated["records"] else prefs.getString("records",null)
    }
    override fun write(value: String)=configurationGate.writeNow {
        if(preferenceName in ProtectedStoreGenerations.STORES && generations.replace(preferenceName,mapOf("records" to value)))return@writeNow
        val previous=read()
        if (!prefs.edit().putString("records",value).commit()) {
            // SharedPreferences may already have changed its in-memory map after a failed commit.
            val rollback=prefs.edit().apply { if(previous==null) remove("records") else putString("records",previous) }.commit()
            error(if(rollback) "Credential storage write failed" else "Credential storage write and rollback failed")
        }
    }
}

/** Only metadata leaves the vault through observation. Secret use is scoped and callback-only. */
class CredentialVault(private val backend: CredentialBackend) {
    private val mutex=Mutex()
    private val json=Json { encodeDefaults=true;ignoreUnknownKeys=false }
    private val _metadata=MutableStateFlow<List<CredentialMetadata>>(emptyList())
    val metadata=_metadata.asStateFlow()
    private val _error=MutableStateFlow<String?>(null)
    val error=_error.asStateFlow()
    private fun read(): List<CredentialRecord> = try {
        backend.read()?.let { json.decodeFromString<List<CredentialRecord>>(it) }.orEmpty().also(CredentialPolicy::validateAll)
    } catch(_: Exception) { throw IllegalStateException("Credential storage unavailable; saved data was kept") }
    private fun publish(records: List<CredentialRecord>) {
        records.forEach { record -> record.fields.values.forEach { value ->
            record.apps.forEach { CredentialPrivacy.protect(CredentialPrivacy.app(it),value) }
            record.origins.forEach { CredentialPrivacy.protect(CredentialPrivacy.web(it),value) }
        } }
        _metadata.value=records.map { it.metadata() };_error.value=null
    }
    private fun write(records: List<CredentialRecord>) {
        CredentialPolicy.validateAll(records)
        try { backend.write(json.encodeToString(records)) }
        catch(_: Exception) { _error.value="Credential storage write failed";throw IllegalStateException("Credential storage write failed; reopen storage before retrying") }
        publish(records)
    }
    suspend fun refresh() = withContext(Dispatchers.IO) { mutex.withLock {
        try { publish(read()) } catch(failure: Exception) {
            _error.value="Credential storage unavailable (${failure.javaClass.simpleName}); saved data was kept"
            throw IllegalStateException(_error.value)
        }
    } }
    suspend fun save(id: String?,label: String,updates: Map<String,String>,removed: Set<String>,apps: Set<String>,origins: Set<String>,expectedRevision: Long?): String =
        withContext(Dispatchers.IO) { mutex.withLock {
            val all=read();val old=id?.let { selected -> all.singleOrNull { it.id==selected } ?: error("Credential removed") }
            check(old?.revision==expectedRevision) { "Credential changed; reopen its editor" }
            val record=CredentialRecord(old?.id ?: UUID.randomUUID().toString(),label.trim(),
                (old?.fields.orEmpty()-removed)+updates,apps,origins.map(CredentialPolicy::origin).toSet(),(old?.revision ?: 0)+1)
            CredentialPolicy.validate(record)
            write(all.filterNot { it.id==record.id }+record)
            record.id
        } }
    suspend fun delete(id: String,revision: Long) = withContext(Dispatchers.IO) { mutex.withLock {
        val all=read();val old=all.singleOrNull { it.id==id } ?: return@withLock
        check(old.revision==revision) { "Credential changed; reopen its editor" }
        write(all.filterNot { it.id==id })
    } }
    suspend fun <T> use(id: String,field: String,target: CredentialTarget,expectedRevision: Long?=null,
        action: suspend (String) -> T): T = withContext(Dispatchers.IO) { mutex.withLock {
        val record=read().singleOrNull { it.id==id } ?: error("Credential not found")
        check(expectedRevision==null || expectedRevision==record.revision) { "Credential changed; refresh metadata" }
        check(CredentialPolicy.allows(record,target)) { "Credential is not allowed for this target" }
        val value=record.fields[field] ?: error("Credential field not found")
        action(value)
    } }
    /** Owner import is additive; an existing identity can never be overwritten by an imported file. */
    suspend fun ownerImport(records: List<CredentialRecord>) = withContext(Dispatchers.IO) { mutex.withLock {
        CredentialPolicy.validateAll(records)
        val old=read()
        require(records.none { imported -> old.any { it.id==imported.id } }) { "An imported credential already exists" }
        write(old+records)
    } }
    /** Owner-only encrypted settings transfer. Never exposed as an agent tool. */
    internal suspend fun ownerExport(): List<CredentialRecord> = withContext(Dispatchers.IO) { mutex.withLock { read() } }
    internal suspend fun ownerRestore(records: List<CredentialRecord>) = withContext(Dispatchers.IO) { mutex.withLock { write(records) } }
}
