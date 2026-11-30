package com.forgemind.app.data.archive

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.OutputStream
import java.security.MessageDigest

/** Canonical state only: includes every retained state record, not a filtered selected export. */
@OptIn(ExperimentalSerializationApi::class)
class ArchiveStateDigest(private val cancelled:()->Unit = {}):ArchiveRecordSink() {
    private val json=Json {encodeDefaults=true;ignoreUnknownKeys=true}
    private val digests=mutableMapOf<ArchiveKind<*>,MessageDigest>()
    private val counts=mutableMapOf<ArchiveKind<*>,Int>()
    override fun <T:Any> accept(kind:ArchiveKind<T>,value:T) {
        cancelled();val digest=digests.getOrPut(kind){MessageDigest.getInstance("SHA-256")}
        json.encodeToStream(kind.serializer,value,object:OutputStream() {
            override fun write(value:Int){digest.update(value.toByte())}
            override fun write(data:ByteArray,offset:Int,length:Int){cancelled();digest.update(data,offset,length)}
        })
        digest.update(0.toByte());counts[kind]=(counts[kind]?:0)+1
    }
    fun finish():String {
        val result=MessageDigest.getInstance("SHA-256")
        ArchiveKind.ALL.forEach {kind->
            result.update("${kind.name}:${counts[kind]?:0}:".toByteArray())
            result.update((digests[kind]?:MessageDigest.getInstance("SHA-256")).digest());result.update(0.toByte())
        }
        return "streamed-state-v1:"+result.digest().joinToString(""){"%02x".format(it)}
    }
}
