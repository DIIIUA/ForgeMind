package com.forgemind.app.data.credentials

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.archive.SettingsBackupCipher
import com.forgemind.app.data.config.ConfigurationDocuments
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.Base64

@Serializable private data class RecoveryKeysFile(val kind:String,val version:Int=1,val legacyOnly:Boolean,val values:Map<String,String>)
data class ProtectedStoreRecoveryReview(val kind:String,val providerFields:Int,val credentials:Int?,val proxies:Int?,val localRecoveryKey:Boolean)
class ProtectedStoreRecoveryPreview internal constructor(private var seeds:Map<String,Map<String,String>>?,private var source:ByteArray?,val review:ProtectedStoreRecoveryReview):Closeable {
    internal fun values()=checkNotNull(seeds){"Protected recovery preview was closed"}.mapValues{it.value.toMap()}
    internal fun original()=checkNotNull(source){"Protected recovery preview was closed"}.copyOf()
    override fun close(){seeds=null;source?.fill(0);source=null}
    override fun toString()="ProtectedStoreRecoveryPreview(values=redacted)"
}
object ProtectedStoreRecovery {
    internal fun leaseId(operation:String,pending:String?,repairingDamaged:Boolean,currentOwner:String?):String =
        pending?:if(repairingDamaged)currentOwner?:operation else operation
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val metadata=ProtectedSecrets(object:ProtectedSecretBackend {
        override fun snapshot():Map<String,String> = error("Metadata validation cannot read secrets")
        override fun replace(values:Map<String,String>):Unit=error("Metadata validation cannot write secrets")
    },object:LegacySecretSource {
        override fun snapshot()=emptyMap<String,String>()
        override fun clearIfUnchanged(expected:Map<String,String>)=true
    })
    internal fun retainWorkingLocalKey(seeds:Map<String,Map<String,String>>,read:()->String?):Map<String,Map<String,String>> {
        if(ProtectedStoreGenerations.CONFIGURATION_KEY !in seeds)return seeds
        val existing=runCatching{read()?.takeIf{Base64.getDecoder().decode(it).size==32}}.getOrNull()?:return seeds
        return seeds+mapOf(ProtectedStoreGenerations.CONFIGURATION_KEY to mapOf("records" to existing))
    }
    fun preview(encrypted:ByteArray,password:CharArray,validateSettings:(PortableSettings)->Unit):ProtectedStoreRecoveryPreview {
        val plain=SettingsBackupCipher.decrypt(encrypted,password)
        try {
            val text=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(plain)).toString()
            val kind=runCatching{json.parseToJsonElement(text).jsonObject["kind"]?.jsonPrimitive?.content}.getOrNull()
            val seeds=linkedMapOf<String,Map<String,String>>()
            val review=if(kind=="provider-secrets") {
                val file=json.decodeFromString<RecoveryKeysFile>(text);require(file.version==1)
                metadata.validateExport(file.values);seeds[ProtectedStoreGenerations.PROVIDERS]=file.values
                ProtectedStoreRecoveryReview("keys",file.values.keys.count{it!=ProtectedSecrets.HISTORY},null,null,false)
            }else {
                val document=ConfigurationDocuments.decode(plain);validateSettings(document.settings)
                metadata.validateExport(document.settings.secrets);seeds[ProtectedStoreGenerations.PROVIDERS]=document.settings.secrets
                document.credentials?.let {CredentialPolicy.validateAll(it);seeds[ProtectedStoreGenerations.VAULT]=mapOf("records" to json.encodeToString(it))}
                document.settings.proxySecrets?.let{seeds[ProtectedStoreGenerations.PROXY]=mapOf("records" to json.encodeToString(it))}
                val localKey=document.credentials!=null && document.settings.proxySecrets!=null
                if(localKey) {
                    // A new local staging key is explicit owner recovery, not an empty replacement for saved data.
                    val random=ByteArray(32).also{SecureRandom().nextBytes(it)}
                    try{seeds[ProtectedStoreGenerations.CONFIGURATION_KEY]=mapOf("records" to Base64.getEncoder().encodeToString(random))}finally{random.fill(0)}
                }
                ProtectedStoreRecoveryReview("settings",document.settings.secrets.keys.count{it!=ProtectedSecrets.HISTORY},
                    document.credentials?.size,document.settings.proxySecrets?.size,localKey)
            }
            return ProtectedStoreRecoveryPreview(seeds,encrypted.copyOf(),review)
        }catch(_:Exception){throw IllegalArgumentException("Invalid protected recovery file")}
        finally{plain.fill(0)}
    }
}
