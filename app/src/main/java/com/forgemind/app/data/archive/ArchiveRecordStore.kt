package com.forgemind.app.data.archive

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.*
import java.util.UUID

/** Private staging only: nothing is readable until the caller has verified the whole source and seals it. */
@OptIn(ExperimentalSerializationApi::class)
class ArchiveRecordStore(parent:File,private val cancelled:()->Unit = {}):ArchiveRecordSink(),ArchiveRecords,Closeable {
    private val json=Json {ignoreUnknownKeys=true;encodeDefaults=true}
    private val root:File
    private data class Slice(val file:File,val offset:Long,val length:Long)
    private val files=linkedMapOf<ArchiveKind<*>,RandomAccessFile>()
    private val owned=mutableSetOf<File>()
    private val index=mutableMapOf<ArchiveKind<*>,LinkedHashMap<String,Slice>>()
    private var bytes=0L;private var sealed=false;private var closed=false
    private var manifest=ArchiveManifestMetadata()
    override val metadata get()=manifest.also{check(sealed && !closed)}
    init {check(parent.isDirectory || parent.mkdirs());root=File(parent,"records-${UUID.randomUUID()}");check(root.mkdir())}
    override fun <T:Any> accept(kind:ArchiveKind<T>,value:T) {
        check(!sealed && !closed);cancelled()
        val ids=index.getOrPut(kind){linkedMapOf()};val id=kind.id(value)
        require(id.isNotBlank() && id !in ids){"Duplicate or blank archive record ID"}
        val file=File(root,"${kind.name}.records")
        val stream=files.getOrPut(kind){owned+=file;RandomAccessFile(file,"rw")}
        val start=stream.filePointer
        val output=object:OutputStream() {
            override fun write(value:Int){write(byteArrayOf(value.toByte()),0,1)}
            override fun write(data:ByteArray,offset:Int,length:Int) {
                cancelled();require(bytes+length<=ArchivePreviewReader.MAX_EXPANDED){"Archive records exceed the supported size"}
                stream.write(data,offset,length);bytes+=length
            }
        }
        json.encodeToStream(kind.serializer,value,output)
        ids[id]=Slice(file,start,stream.filePointer-start)
    }
    fun seal(metadata:ArchiveManifestMetadata=ArchiveManifestMetadata()) {
        check(!sealed && !closed);cancelled()
        files.values.forEach{it.close()};files.clear()
        manifest=metadata;sealed=true
    }
    private fun <T:Any> read(kind:ArchiveKind<T>,slice:Slice):T {
        check(sealed && !closed);cancelled()
        FileInputStream(slice.file).use { input ->
            input.channel.position(slice.offset)
            val limited=object:FilterInputStream(input) {
                var remaining=slice.length
                override fun read():Int {if(remaining==0L)return -1;cancelled();val value=`in`.read();if(value<0)throw EOFException();remaining--;return value}
                override fun read(data:ByteArray,offset:Int,length:Int):Int {
                    if(length==0)return 0;if(remaining==0L)return -1;cancelled()
                    val count=`in`.read(data,offset,minOf(remaining,length.toLong()).toInt());if(count<0)throw EOFException();remaining-=count;return count
                }
            }
            return json.decodeFromStream(kind.serializer,limited)
        }
    }
    override fun <T:Any> rows(kind:ArchiveKind<T>):Sequence<T> {
        check(sealed && !closed);return index[kind].orEmpty().values.asSequence().map{read(kind,it)}
    }
    override fun <T:Any> get(kind:ArchiveKind<T>,id:String):T? {check(sealed && !closed);return index[kind]?.get(id)?.let{read(kind,it)}}
    override fun <T:Any> ids(kind:ArchiveKind<T>):Set<String> {check(sealed && !closed);return index[kind]?.keys?.toSet().orEmpty()}
    override fun <T:Any> count(kind:ArchiveKind<T>):Int {check(sealed && !closed);return index[kind]?.size?:0}
    override fun close() {
        closed=true
        files.values.forEach{runCatching{it.close()}};files.clear()
        owned.forEach{it.delete()};root.delete()
    }
}
