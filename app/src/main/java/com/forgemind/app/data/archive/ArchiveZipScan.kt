package com.forgemind.app.data.archive

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal data class ArchiveZipEntries<T>(val manifest: T, val observed: Map<String,ArchiveEntryDigest>, val verified: Boolean)

/** Shared byte counting, entry ownership and integrity contract for collected and streamed readers. */
@OptIn(ExperimentalSerializationApi::class)
internal object ArchiveZipScan {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val sink = object:OutputStream() {
        override fun write(value:Int)=Unit
        override fun write(buffer:ByteArray,offset:Int,length:Int)=Unit
    }
    fun <T:Any> read(input:InputStream, checkCancelled:()->Unit = {},
        entry:(String,InputStream)->Unit = {_,_->},manifest:(InputStream)->T):ArchiveZipEntries<T> {
        val consumeEntry=entry
        var parsed:T?=null;var integrity:ArchiveIntegrity?=null;var expanded=0L;var count=0
        val names=mutableSetOf<String>();val observed=linkedMapOf<String,ArchiveEntryDigest>()
        ZipInputStream(input.buffered()).use { zip ->
            while(true) {
                checkCancelled();val entry=zip.nextEntry?:break
                require(++count<=ArchiveZipCodec.MAX_ENTRIES){"Слишком много файлов в архиве"}
                val name=entry.name.replace('\\','/');ArchiveZipCodec.validatePath(name)
                require(names.add(name)){"Повторное имя файла в архиве"}
                val digest=MessageDigest.getInstance("SHA-256");var size=0L
                val stream=object:FilterInputStream(zip) {
                    private fun accept(bytes:ByteArray,offset:Int,length:Int) {
                        if(length<=0)return
                        checkCancelled();expanded+=length;size+=length
                        require(expanded<=ArchivePreviewReader.MAX_EXPANDED){"Распакованный архив больше 512 МБ"}
                        if(name=="integrity.json")require(size<=ArchiveZipCodec.MAX_INTEGRITY_BYTES){"Индекс архива слишком велик"}
                        digest.update(bytes,offset,length)
                    }
                    override fun read():Int {
                        val value=`in`.read();if(value>=0)accept(byteArrayOf(value.toByte()),0,1);return value
                    }
                    override fun read(bytes:ByteArray,offset:Int,length:Int):Int {
                        val size=`in`.read(bytes,offset,length);accept(bytes,offset,size);return size
                    }
                    override fun skip(n:Long):Long {
                        if(n<=0L)return 0L
                        val buf=ByteArray(minOf(n,8192L).toInt())
                        var remaining=n
                        while(remaining>0L) {
                            val r=read(buf,0,minOf(remaining,buf.size.toLong()).toInt())
                            if(r<0)break
                            remaining-=r
                        }
                        return n-remaining
                    }
                    override fun close()=Unit
                }
                if(!entry.isDirectory) {
                    when(name) {
                        "manifest.json" -> parsed=manifest(stream)
                        "integrity.json" -> integrity=json.decodeFromStream<ArchiveIntegrity>(stream)
                        else -> {consumeEntry(name,stream);stream.copyTo(sink,65_536)}
                    }
                    // Count/hash any remaining bytes even if a decoder stopped at its last token.
                    stream.copyTo(sink,65_536)
                    if(name!="integrity.json")observed[name]=ArchiveEntryDigest(name,size,digest.digest().joinToString(""){"%02x".format(it)})
                } else {
                    stream.copyTo(sink,65_536);require(size==0L){"Каталог содержит данные"}
                }
                zip.closeEntry()
            }
        }
        val value=requireNotNull(parsed){"Нет manifest.json"}
        integrity?.let { index ->
            require(index.version==1 && index.entries.map{it.path}.distinct().size==index.entries.size){"Некорректный индекс архива"}
            require(index.entries.all{it.bytes>=0 && it.sha256.matches(Regex("[a-f0-9]{64}"))})
            require(index.entries.associateBy{it.path}==observed){"Архив неполон или содержимое изменено"}
        }
        return ArchiveZipEntries(value,observed,integrity!=null)
    }
}
