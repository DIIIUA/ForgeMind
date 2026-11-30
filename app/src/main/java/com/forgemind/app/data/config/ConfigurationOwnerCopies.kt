package com.forgemind.app.data.config

import com.forgemind.app.data.archive.SettingsBackupCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.Closeable
import java.util.UUID

@Serializable enum class ConfigurationOwnerRole { SOURCE, BEFORE, AFTER }
@Serializable internal data class ConfigurationOwnerSnapshot(val kind:String="forgemind-configuration-snapshot",val version:Int=1,
    val id:String,val binding:ConfigurationBinding,val role:ConfigurationOwnerRole,val createdAt:Long,val document:ConfigurationDocument) {
    fun validate(){require(kind=="forgemind-configuration-snapshot" && version==1 && UUID.fromString(id).toString()==id && createdAt>=0)
        require(role!=ConfigurationOwnerRole.SOURCE);binding.validate();ConfigurationDocuments.validate(document)}
    override fun toString()="ConfigurationOwnerSnapshot(id=$id, role=$role, values=redacted)"
}
/** Password-protected portable copies, independent of the Android local staging key. */
internal class ConfigurationOwnerCopies private constructor(val id:String,val binding:ConfigurationBinding,val createdAt:Long,
    private var first:ByteArray?,private var second:ByteArray?):Closeable {
    val before get()=checkNotNull(first){"Owner snapshots were closed"}
    val after get()=checkNotNull(second){"Owner snapshots were closed"}
    override fun close(){first?.fill(0);second?.fill(0);first=null;second=null}
    override fun toString()="ConfigurationOwnerCopies(id=$id, values=redacted)"
    companion object {
        fun seal(id:String,binding:ConfigurationBinding,before:ConfigurationDocument,after:ConfigurationDocument,
            writer:SettingsBackupCipher.Writer):ConfigurationOwnerCopies {
            val captured=System.currentTimeMillis();var first:ByteArray?=null;var second:ByteArray?=null
            fun encrypted(role:ConfigurationOwnerRole,value:ConfigurationDocument):ByteArray {
                val record=ConfigurationOwnerSnapshot(id=id,binding=binding,role=role,createdAt=captured,document=value).also{it.validate()}
                val plain=ConfigurationDocuments.utf8(ConfigurationDocuments.json.encodeToString(record))
                return try{writer.encrypt(plain)}finally{plain.fill(0)}
            }
            try {
                first=encrypted(ConfigurationOwnerRole.BEFORE,before);second=encrypted(ConfigurationOwnerRole.AFTER,after)
                return ConfigurationOwnerCopies(id,binding,captured,first,second)
            }catch(error:Throwable){first?.fill(0);second?.fill(0);throw error}
        }
    }
}
