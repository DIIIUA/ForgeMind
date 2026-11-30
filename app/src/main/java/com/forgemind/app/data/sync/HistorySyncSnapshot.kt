package com.forgemind.app.data.sync

import com.forgemind.app.data.archive.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.*
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipOutputStream

@Serializable private data class HistorySyncManifest(val version:Int=1,val workspace:String,val records:Int,
    val kinds:List<String> = ArchiveKind.ALL.map{it.name}) {
    fun validate(){require(version==1 && UUID.fromString(workspace).toString()==workspace && records>=0 && kinds==ArchiveKind.ALL.map{it.name})}
}

@Serializable private data class HistorySyncManifestV2(val version:Int=2,val workspace:String,val records:Int,
    val kinds:List<String> = ArchiveKind.ALL.map{it.name},val configurationScopes:List<String>) {
    fun validate(){require(version==2 && UUID.fromString(workspace).toString()==workspace && records>=0 && kinds==ArchiveKind.ALL.map{it.name})
        require(configurationScopes.isNotEmpty() && configurationScopes==configurationScopes.distinct().sorted())
        configurationScopes.forEach{ConfigurationSyncScope.valueOf(it)}}
}
private data class HistorySyncReadManifest(val workspace:String,val records:Int,val configurationScopes:Set<ConfigurationSyncScope>)

/** Frozen normalized rows and content-addressed blobs. Does not reinterpret local paths or execute imported state.
 * Native capture/apply adapters must normalize attachment paths and validate domain references before use.
 */
@OptIn(ExperimentalSerializationApi::class)
class HistorySyncSnapshot private constructor(val workspace:String,private val store:ArchiveRecordStore,
    val blobs:Map<String,File>,private val ownedBlobs:List<File> = emptyList(),private val blobRoot:File?=null,
    val configuration:ConfigurationSyncState?=null):ArchiveRecords by store,Closeable {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val cachedIndex by lazy{computeIndex()}
    fun index():Map<HistorySyncRecordKey,String> = cachedIndex
    private fun computeIndex():Map<HistorySyncRecordKey,String> {
        val result=linkedMapOf<HistorySyncRecordKey,String>()
        fun <T:Any> add(kind:ArchiveKind<T>) {for(row in rows(kind)) {
            val key=HistorySyncRecordKey(kind.name,kind.id(row)).also{it.validate()};val digest=MessageDigest.getInstance("SHA-256")
            json.encodeToStream(kind.serializer,row,DigestOutputStream(object:OutputStream(){override fun write(value:Int)=Unit;override fun write(bytes:ByteArray,off:Int,len:Int)=Unit},digest))
            result[key]=digest.digest().joinToString(""){"%02x".format(it)}
        }}
        ArchiveKind.ALL.forEach{add(it)};return java.util.Collections.unmodifiableMap(result)
    }
    fun fingerprint():String {
        val digest=MessageDigest.getInstance("SHA-256")
        for((key,hash) in index().entries.sortedWith(compareBy({it.key.kind},{it.key.id}))) {
            val encoded=json.encodeToString(key).toByteArray(Charsets.UTF_8);digest.update(encoded);digest.update(0.toByte())
            digest.update(hash.toByteArray(Charsets.US_ASCII));digest.update(0.toByte())
        }
        configuration?.let{state->val bytes=ConfigurationSyncCodec.encode(state)
            try{digest.update("configuration-v1\u0000".toByteArray(Charsets.US_ASCII));digest.update(bytes)}finally{bytes.fill(0)}}
        // Blob contents are addressed by hash. Availability affects transfer, not logical row edit identity.
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    fun write(file:File,cancelled:()->Unit={}) {
        require(!file.exists() && file.createNewFile());val spool=File(file.parentFile,"sync-row-${UUID.randomUUID()}.partial")
        try{FileOutputStream(file).use{output->
            val borrowed=object:FilterOutputStream(output){override fun close(){flush()}}
            ZipOutputStream(borrowed.buffered()).use{zip->
                val writer=ArchiveZipCodec.Writer(zip)
                val count=ArchiveKind.ALL.fold(0){total,kind->Math.addExact(total,this.count(kind))}
                if(configuration==null) {
                    val manifest=HistorySyncManifest(workspace=workspace,records=count).also{it.validate()}
                    writer.entry("manifest.json"){json.encodeToStream(manifest,it)}
                }else {
                    val manifest=HistorySyncManifestV2(workspace=workspace,records=count,
                        configurationScopes=configuration.scopes.map{it.name}.sorted()).also{it.validate()}
                    writer.entry("manifest.json"){json.encodeToStream(manifest,it)}
                    val bytes=ConfigurationSyncCodec.encode(configuration)
                    try{writer.entry("configuration.json"){it.write(bytes)}}finally{bytes.fill(0)}
                }
                writer.entry("records.bin"){stream->val out=DataOutputStream(stream);out.write("FMSROWS1".toByteArray(Charsets.US_ASCII))
                    fun <T:Any> writeKind(kind:ArchiveKind<T>,position:Int) {for(row in rows(kind)) {
                        cancelled();FileOutputStream(spool).use{json.encodeToStream(kind.serializer,row,it)}
                        require(spool.length() in 1..HistorySyncCipher.MAX_PLAIN)
                        out.writeByte(position);out.writeLong(spool.length());spool.inputStream().use{input->
                            val buffer=ByteArray(65536);while(true){cancelled();val n=input.read(buffer);if(n<0)break;out.write(buffer,0,n)}}
                    }}
                    ArchiveKind.ALL.forEachIndexed{position,kind->writeKind(kind,position)};out.writeByte(255);out.flush()
                }
                for((hash,blob) in blobs.toSortedMap()) {
                    require(HistorySyncMerge.hash(hash) && blob.isFile)
                    writer.entry("blobs/$hash"){out->
                        val digest=MessageDigest.getInstance("SHA-256")
                        blob.inputStream().use{input->val buffer=ByteArray(65536);while(true){cancelled();val n=input.read(buffer);if(n<0)break
                            digest.update(buffer,0,n);out.write(buffer,0,n)}}
                        check(digest.digest().joinToString(""){"%02x".format(it)}==hash){"Synchronization attachment changed"}
                    }
                }
                writer.finish()
            }
            output.fd.sync()
        }}catch(error:Throwable){file.delete();throw error}finally{spool.delete()}
    }
    override fun close(){store.close();ownedBlobs.forEach{it.delete()};blobRoot?.delete()}
    companion object {
        private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
        fun capture(workspace:String,parent:File,blobs:Map<String,File> = emptyMap(),capture:(ArchiveRecordSink)->Unit):HistorySyncSnapshot =
            captureWithConfiguration(workspace,parent,blobs,null,capture)
        fun captureWithConfiguration(workspace:String,parent:File,blobs:Map<String,File> = emptyMap(),configuration:ConfigurationSyncState?,
            capture:(ArchiveRecordSink)->Unit):HistorySyncSnapshot {
            require(UUID.fromString(workspace).toString()==workspace);blobs.keys.forEach{require(HistorySyncMerge.hash(it))}
            val frozen=configuration?.let{state->val bytes=ConfigurationSyncCodec.encode(state)
                try{ConfigurationSyncCodec.decode(bytes)}finally{bytes.fill(0)}}
            val store=ArchiveRecordStore(parent)
            try{capture(store);store.seal();return HistorySyncSnapshot(workspace,store,blobs.toMap(),configuration=frozen)}
            catch(error:Throwable){store.close();throw error}
        }
        suspend fun captureFrom(workspace:String,parent:File,blobs:Map<String,File> = emptyMap(),source:ArchiveExportSource):HistorySyncSnapshot {
            return captureFromWithConfiguration(workspace,parent,blobs,null,source)
        }
        suspend fun captureFromWithConfiguration(workspace:String,parent:File,blobs:Map<String,File> = emptyMap(),
            configuration:ConfigurationSyncState?,source:ArchiveExportSource):HistorySyncSnapshot {
            require(UUID.fromString(workspace).toString()==workspace);blobs.keys.forEach{require(HistorySyncMerge.hash(it))}
            val frozen=configuration?.let{state->val bytes=ConfigurationSyncCodec.encode(state)
                try{ConfigurationSyncCodec.decode(bytes)}finally{bytes.fill(0)}}
            val store=ArchiveRecordStore(parent)
            try{source.capture(store);store.seal();return HistorySyncSnapshot(workspace,store,blobs.toMap(),configuration=frozen)}
            catch(error:Throwable){store.close();throw error}
        }
        fun merge(parent:File,local:HistorySyncSnapshot,remote:HistorySyncSnapshot,plan:HistorySyncMergePlan):HistorySyncSnapshot {
            require(local.workspace==remote.workspace);plan.requireResolved()
            check(local.configuration==null && remote.configuration==null){"Configuration synchronization needs its coordinated merge/apply owner"}
            return mergeWithConfiguration(parent,local,remote,plan,null)
        }
        /** Only the coordinated engine may supply a resolved configuration union. Legacy merge stays closed. */
        fun mergeWithConfiguration(parent:File,local:HistorySyncSnapshot,remote:HistorySyncSnapshot,plan:HistorySyncMergePlan,
            configuration:ConfigurationSyncState?):HistorySyncSnapshot {
            require(local.workspace==remote.workspace);plan.requireResolved()
            return captureWithConfiguration(local.workspace,parent,local.blobs+remote.blobs,configuration){sink->
                fun <T:Any> add(kind:ArchiveKind<T>) {
                    for((key,pick) in plan.rows)if(key.kind==kind.name) {
                        val source=if(pick.side==HistorySyncSide.LOCAL)local else remote
                        sink.accept(kind,checkNotNull(source.get(kind,key.id)))
                    }
                }
                ArchiveKind.ALL.forEach{add(it)}
            }.also{merged->try{check(merged.index()==plan.rows.mapValues{it.value.hash})}catch(error:Throwable){merged.close();throw error}}
        }
        fun read(file:File,parent:File,workspace:String,cancelled:()->Unit={}):HistorySyncSnapshot =
            readWithConfiguration(file,parent,workspace,emptySet(),cancelled)
        fun readWithConfiguration(file:File,parent:File,workspace:String,acceptedConfigurationScopes:Set<ConfigurationSyncScope>,
            cancelled:()->Unit={}):HistorySyncSnapshot {
            require(file.isFile && file.length() in 1..HistorySyncCipher.MAX_PLAIN)
            val store=ArchiveRecordStore(parent,cancelled);val root=File(parent,"sync-blobs-${UUID.randomUUID()}")
            check(root.mkdir());val blobs=linkedMapOf<String,File>();var count=0;var sawRecords=false
            var configuration:ConfigurationSyncState?=null
            try {
                val checked=file.inputStream().use{input->ArchiveZipScan.read(input,cancelled,entry={name,stream->
                    when {
                        name=="configuration.json"->{check(configuration==null)
                            check(acceptedConfigurationScopes.isNotEmpty()){"Configuration scope is not supported by this history-only client"}
                            val captured=ByteArrayOutputStream();val buffer=ByteArray(65536)
                            while(true){cancelled();val n=stream.read(buffer);if(n<0)break
                                require(n<=ConfigurationSyncCodec.MAX_BYTES-captured.size());captured.write(buffer,0,n)}
                            val bytes=captured.toByteArray()
                            try{configuration=ConfigurationSyncCodec.decode(bytes)
                                check(acceptedConfigurationScopes.containsAll(checkNotNull(configuration).scopes))}
                            finally{bytes.fill(0)}}
                        name=="records.bin"->{check(!sawRecords);sawRecords=true;val data=DataInputStream(stream)
                            val magic=ByteArray(8);data.readFully(magic);require(magic.contentEquals("FMSROWS1".toByteArray(Charsets.US_ASCII)))
                            while(true) {cancelled();val type=data.readUnsignedByte();if(type==255){require(data.read()==-1);break}
                                require(type in ArchiveKind.ALL.indices);val length=data.readLong();require(length in 1..HistorySyncCipher.MAX_PLAIN)
                                val limited=object:FilterInputStream(data) {
                                    var remaining=length
                                    override fun read():Int {if(remaining==0L)return -1;val value=`in`.read();if(value<0)throw EOFException();remaining--;return value}
                                    override fun read(bytes:ByteArray,off:Int,len:Int):Int {
                                        if(len==0)return 0;if(remaining==0L)return -1;val n=`in`.read(bytes,off,minOf(remaining,len.toLong()).toInt())
                                        if(n<0)throw EOFException();remaining-=n;return n
                                    }
                                    override fun close()=Unit
                                }
                                fun <T:Any> readKind(kind:ArchiveKind<T>){store.accept(kind,json.decodeFromStream(kind.serializer,limited))}
                                readKind(ArchiveKind.ALL[type]);require(limited.remaining==0L);count=Math.addExact(count,1)
                            }
                        }
                        name.startsWith("blobs/")->{val hash=name.removePrefix("blobs/");require(HistorySyncMerge.hash(hash))
                            val blob=File(root,hash);check(blob.createNewFile());blobs[hash]=blob
                            FileOutputStream(blob).use{out->val buffer=ByteArray(65536);while(true){cancelled();val n=stream.read(buffer);if(n<0)break;out.write(buffer,0,n)};out.fd.sync()}
                            check(HistorySyncHashes.file(blob,cancelled)==hash)
                        }
                        else->error("Unsupported synchronization entry")
                    }
                }){stream->
                    val element=json.decodeFromStream<JsonObject>(stream)
                    when(element["version"]?.jsonPrimitive?.int) {
                        1->{val m=json.decodeFromJsonElement<HistorySyncManifest>(element).also{it.validate()};HistorySyncReadManifest(m.workspace,m.records,emptySet())}
                        2->{val m=json.decodeFromJsonElement<HistorySyncManifestV2>(element).also{it.validate()}
                            val scopes=m.configurationScopes.map{ConfigurationSyncScope.valueOf(it)}.toSet()
                            check(acceptedConfigurationScopes.containsAll(scopes)){"Configuration scope is not supported by this history-only client"}
                            HistorySyncReadManifest(m.workspace,m.records,scopes)}
                        else->error("Unsupported synchronization snapshot version")
                    }
                }}
                check(checked.verified && sawRecords && checked.manifest.workspace==workspace && checked.manifest.records==count)
                check(checked.manifest.configurationScopes==configuration?.scopes.orEmpty()){"Configuration scope inventory differs from the manifest"}
                store.seal();return HistorySyncSnapshot(workspace,store,blobs.toMap(),blobs.values.toList(),root,configuration)
            }catch(error:Throwable){store.close();blobs.values.forEach{it.delete()};root.delete();throw error}
        }
    }
}
