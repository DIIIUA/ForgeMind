package com.forgemind.app.data.credentials

import com.forgemind.app.data.archive.SettingsBackupCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

@Serializable private data class SecretBackupFile(val kind:String,val version:Int=1,val legacyOnly:Boolean,val values:Map<String,String>)

/** Contains plaintext only in memory for the owner's explicit review; never saveable UI state or a tool result. */
class SecretBackupPreview internal constructor(values:Map<String,String>,val legacyOnly:Boolean):Closeable {
    private val values=values.toMutableMap()
    private var closed=false
    val keys=values.keys.filter{it!=ProtectedSecrets.HISTORY}.sorted()
    internal fun ownerValues():Map<String,String>{check(!closed);return values.toMap()}
    internal fun apply(store:ProtectedSecrets) {check(!closed);store.ownerImport(values)}
    override fun close(){values.clear();closed=true}
    override fun toString()="SecretBackupPreview(keys=${keys.size}, values=redacted)"
}
object ProtectedSecretBackup {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    fun export(store:ProtectedSecrets,password:CharArray,legacyOnly:Boolean):ByteArray {
        val values=store.ownerExport(legacyOnly);store.validateExport(values)
        val plain=json.encodeToString(SecretBackupFile("provider-secrets",legacyOnly=legacyOnly,values=values)).toByteArray()
        return try{SettingsBackupCipher.encrypt(plain,password)}finally{plain.fill(0)}
    }
    fun preview(encrypted:ByteArray,password:CharArray,store:ProtectedSecrets):SecretBackupPreview {
        val plain=SettingsBackupCipher.decrypt(encrypted,password)
        try {
            val text=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(plain)).toString()
            val file=try{json.decodeFromString<SecretBackupFile>(text)}catch(_:Exception){throw IllegalArgumentException("Invalid protected keys backup")}
            require(file.kind=="provider-secrets" && file.version==1)
            store.validateExport(file.values)
            return SecretBackupPreview(file.values,file.legacyOnly)
        }finally{plain.fill(0)}
    }
}
