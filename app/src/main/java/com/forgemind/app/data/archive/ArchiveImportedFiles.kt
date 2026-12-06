package com.forgemind.app.data.archive

import com.forgemind.app.data.db.ChatMessageEntity
import java.io.*
import java.util.UUID
import kotlinx.serialization.json.*

/** Owns only newly extracted files. Once the DB commits, attachment files must survive caller cancellation. */
class ArchiveImportedFiles(private val chatFiles:File,private val syncDirectory:(File)->Unit = {},
    private val cancelled:()->Unit = {}):Closeable {
    private val root=File(chatFiles,"import-${UUID.randomUUID()}")
    private val files=mutableSetOf<File>();private val directories=mutableSetOf<File>()
    private val attachments=linkedMapOf<String,File>()
    val originals=linkedMapOf<String,File>()
    private var committed=false
    val count get()=attachments.size+originals.size
    private fun prepare(file:File) {
        check(chatFiles.isDirectory || chatFiles.mkdirs())
        require(file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())){"Небезопасный путь вложения"}
        var directory=file.parentFile
        while(directory!=null && directory.toPath().startsWith(root.toPath())) {directories+=directory;directory=directory.parentFile}
        check(file.parentFile.isDirectory || file.parentFile.mkdirs());files+=file
    }
    fun extract(input:ArchiveStreamInput) {
        val sink=object:OutputStream(){override fun write(value:Int)=Unit;override fun write(buffer:ByteArray,offset:Int,length:Int)=Unit}
        input.file.inputStream().use { source ->ArchiveZipScan.read(source,cancelled,entry={name,stream->
            val destination=when {
                name.startsWith("attachments/")->File(root,name)
                name.startsWith("knowledge_sources/")->{val hash=name.removePrefix("knowledge_sources/");require(hash.matches(Regex("[a-f0-9]{64}")));File(root,"knowledge_sources/$hash")}
                else->null
            }
            if(destination!=null) {
                prepare(destination)
                FileOutputStream(destination).use{out->val buffer=ByteArray(65_536)
                    while(true){cancelled();val n=stream.read(buffer);if(n<0)break;out.write(buffer,0,n)};out.fd.sync()}
                if(name.startsWith("attachments/"))attachments[name.removePrefix("attachments/")]=destination
                else originals[name.removePrefix("knowledge_sources/")]=destination
            }
        }){manifest->manifest.copyTo(sink,65_536);Unit} }
        directories.sortedByDescending{it.toPath().nameCount}.forEach(syncDirectory)
        if(root.isDirectory)syncDirectory(chatFiles)
        check(ArchiveStreamInput.digest(input.file,cancelled)==input.digest){"Архив изменился после извлечения файлов"}
    }
    fun remap(message:ChatMessageEntity,metadata:ArchiveManifestMetadata):ChatMessageEntity = message.copy(
        attachmentsJson=ArchiveAttachmentPaths.remapMetadata(message.attachmentsJson,clearMissing=true){original->
            val path=original.replace('\\','/')
            val restored=metadata.attachmentPaths[original]?.let{attachments[it]}
                ?:attachments.entries.firstOrNull{path.endsWith("/"+it.key) || path==it.key}?.value
                ?:attachments.values.filter{it.name==File(original).name}.singleOrNull()
            restored?.absolutePath
        })
    fun commit(){committed=true}
    fun referencedBy(message:ChatMessageEntity):Boolean = Json.parseToJsonElement(message.attachmentsJson).jsonArray.any {attachment->
        val path=attachment.jsonObject["localPath"]?.jsonPrimitive?.contentOrNull
        path!=null && File(path).canonicalFile.toPath().startsWith(root.canonicalFile.toPath())
    }
    override fun close() {
        if(committed)originals.values.forEach{it.delete()} else files.forEach{it.delete()}
        directories.sortedByDescending{it.toPath().nameCount}.forEach{it.delete()}
    }
}
