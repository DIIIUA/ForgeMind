package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.zip.ZipFile

/** Runs the production capture -> ZIP -> inspector path in a standalone, constrained JVM. */
object ArchiveExportHeapProbe {
    @JvmStatic fun main(args:Array<String>)=runBlocking {
        val work=File(args[1]);val zip=File(work,"export.zip")
        if(args[0]=="collected-control") {
            try {zip.inputStream().use(ArchivePreviewReader::inspectDetailed)}
            catch(expected:OutOfMemoryError){println("COLLECTED_EXPECTED_OOM maxHeap=${Runtime.getRuntime().maxMemory()}");return@runBlocking}
            error("Collected control unexpectedly fitted into 64 MiB")
        }
        val source=ArchiveExportSource {sink->
            sink.session(ChatSessionEntity("s","Heap fixture",createdAt=0,updatedAt=0))
            repeat(900) { index->sink.message(ChatMessageEntity("m$index","s",index,"ASSISTANT",
                "a".repeat(90_000)+"ANSWER_END_$index🚀","b".repeat(30_000)+"THINKING_END_$index🧠",createdAt=0))}
        }
        val stats=zip.outputStream().use {ArchiveStreamExporter(File(work,"staging"),source).export(it)}
        check(stats.messagesImported==900 && File(work,"staging").listFiles().orEmpty().isEmpty())
        var delivered=0
        val summary=zip.inputStream().use {ArchiveStreamInspector.inspect(it,object:ArchiveRecordVisitor {
            override fun message(value:ChatMessageEntity) {
                check(value.id=="m$delivered" && value.content=="a".repeat(90_000)+"ANSWER_END_$delivered🚀" &&
                    value.thinking=="b".repeat(30_000)+"THINKING_END_$delivered🧠");delivered++
            }
        })}
        check(delivered==900 && summary.integrityVerified)
        var manifestBytes=0L;var markdownBytes=0L;var answers=0;var thinking=0
        ZipFile(zip).use { archive ->
            manifestBytes=archive.getEntry("manifest.json").size
            val md=archive.entries().asSequence().single{it.name.startsWith("chats_markdown/")};markdownBytes=md.size
            archive.getInputStream(md).bufferedReader().use {reader->
                var carry="";val buffer=CharArray(8192)
                while(true){val n=reader.read(buffer);if(n<0)break;val text=carry+String(buffer,0,n)
                    val safe=(text.length-32).coerceAtLeast(0)
                    var at=0;while(true){val found=text.indexOf("ANSWER_END_",at);if(found<0 || found>=safe)break;answers++;at=found+1}
                    at=0;while(true){val found=text.indexOf("THINKING_END_",at);if(found<0 || found>=safe)break;thinking++;at=found+1}
                    carry=text.substring(safe)
                }
                answers+=Regex("ANSWER_END_").findAll(carry).count();thinking+=Regex("THINKING_END_").findAll(carry).count()
            }
        }
        check(manifestBytes>100L*1024*1024 && markdownBytes>100L*1024*1024 && manifestBytes>Runtime.getRuntime().maxMemory())
        check(answers==900 && thinking==900)
        println("EXPORT_OK messages=$delivered manifestBytes=$manifestBytes markdownBytes=$markdownBytes answers=$answers thinking=$thinking maxHeap=${Runtime.getRuntime().maxMemory()}")
    }
}
