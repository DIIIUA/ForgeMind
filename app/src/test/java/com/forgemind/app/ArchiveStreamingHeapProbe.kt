package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Standalone child VM: no Android, server, application process or Gradle heap is touched. */
@OptIn(ExperimentalSerializationApi::class)
object ArchiveStreamingHeapProbe {
    @JvmStatic fun main(args:Array<String>) {
        val file=File(args[1],"history.zip")
        if(args[0]=="collected-control") {
            try { file.inputStream().use(ArchivePreviewReader::inspectDetailed) }
            catch(expected:OutOfMemoryError) { println("COLLECTED_EXPECTED_OOM maxHeap=${Runtime.getRuntime().maxMemory()}");return }
            error("Control unexpectedly retained all history within 64 MiB")
        }
        val json=Json {encodeDefaults=true}
        val content="a".repeat(90_000)+"ANSWER_END🚀"
        val thinking="b".repeat(30_000)+"THINKING_END🧠"
        ZipOutputStream(file.outputStream().buffered()).use { zip->ArchiveZipCodec.Writer(zip).apply {
            entry("manifest.json") { out ->
                out.write("{\"formatVersion\":10,\"exportedAt\":0,\"sessions\":[".toByteArray())
                json.encodeToStream(ChatSessionEntity("s","Heap fixture",createdAt=0,updatedAt=0),out)
                out.write("],\"messages\":[".toByteArray())
                repeat(900) { index->
                    if(index>0)out.write(','.code)
                    json.encodeToStream(ChatMessageEntity("m$index","s",index,"ASSISTANT",content,thinking,createdAt=0),out)
                }
                out.write("]}".toByteArray())
            };finish()
        } }
        val expanded=ZipFile(file).use{it.getEntry("manifest.json").size}
        check(expanded>100L*1024*1024 && expanded>Runtime.getRuntime().maxMemory())
        var delivered=0
        val summary=file.inputStream().use { ArchiveStreamInspector.inspect(it,object:ArchiveRecordVisitor {
            override fun message(value:ChatMessageEntity) {
                check(value.id=="m$delivered" && value.content==content && value.thinking==thinking);delivered++
            }
        }) }
        check(delivered==900 && summary.messages==900 && summary.sessions==1 && summary.integrityVerified)
        check(summary.maxCapturedRecordChars<130_000)
        println("STREAM_OK messages=$delivered manifestBytes=$expanded maxCapturedChars=${summary.maxCapturedRecordChars} maxHeap=${Runtime.getRuntime().maxMemory()}")
    }
}
