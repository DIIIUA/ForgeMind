package com.forgemind.app.data.sync

import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.serialization.json.*
import java.io.File

/** Only a trusted local resolver may open native attachment paths. Wire paths are content hashes.
 * All other attachment metadata is preserved; missing bytes are never interpreted as deletion.
 */
class HistorySyncBlobCollector(private val resolveLocal:(String)->File?,
    private val knownInstalledHash:(String)->String?={null},private val available:Map<String,File> = emptyMap(),
    private val cancelled:()->Unit={}) {
    val blobs=linkedMapOf<String,File>()
    private fun checked(hash:String,file:File):String {
        require(HistorySyncMerge.hash(hash) && file.isFile)
        check(HistorySyncHashes.file(file,cancelled)==hash){"Synchronization attachment changed"}
        blobs[hash]=file;return "blob:$hash"
    }
    fun message(value:ChatMessageEntity):ChatMessageEntity {
        val entries=Json.parseToJsonElement(value.attachmentsJson).jsonArray.map{element->
            cancelled();val fields=element.jsonObject
            val path=requireNotNull(fields["localPath"]?.jsonPrimitive?.contentOrNull)
            val local=if(path.startsWith("blob:"))null else resolveLocal(path)
            val wire=if(local!=null && local.isFile)checked(HistorySyncHashes.file(local,cancelled),local) else {
                val hash=if(path.startsWith("blob:"))path.removePrefix("blob:") else knownInstalledHash(path)
                requireNotNull(hash){"Attachment source is unavailable; synchronization did not remove it"};require(HistorySyncMerge.hash(hash))
                checked(hash,checkNotNull(available[hash]){"Attachment bytes are unavailable; retained versions were kept"})
            }
            JsonObject(fields+("localPath" to JsonPrimitive(wire)))
        }
        return value.copy(attachmentsJson=JsonArray(entries).toString())
    }
    fun original(hash:String,bytes:Int):File {
        require(HistorySyncMerge.hash(hash) && bytes>=0)
        val file=checkNotNull(available[hash]){"Knowledge original is unavailable; synchronization was not published"}
        require(file.length()==bytes.toLong());checked(hash,file);return file
    }
}

object HistorySyncNormalization {
    fun materializeMessage(value:ChatMessageEntity,blobs:Map<String,File>,install:(String,File)->String):ChatMessageEntity {
        val entries=Json.parseToJsonElement(value.attachmentsJson).jsonArray.map{element->
            val fields=element.jsonObject;val path=requireNotNull(fields["localPath"]?.jsonPrimitive?.contentOrNull)
            require(path.startsWith("blob:")){"Remote attachment contains a native path"}
            val hash=path.removePrefix("blob:");require(HistorySyncMerge.hash(hash))
            val source=checkNotNull(blobs[hash]){"Synchronization attachment bytes are missing"};check(HistorySyncHashes.file(source)==hash)
            JsonObject(fields+("localPath" to JsonPrimitive(install(hash,source))))
        }
        return value.copy(attachmentsJson=JsonArray(entries).toString())
    }
}
