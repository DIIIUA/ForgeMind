package com.forgemind.app.data.sync

import kotlinx.serialization.Serializable
import java.io.File
import java.nio.file.Files
import java.util.UUID

@Serializable enum class HistorySyncOwnerRole(val suffix:String,val directory:String) {
    BEFORE("before","cursor"),CURSOR("cursor","cursor"),LOCAL("local","reviews"),REMOTE("remote","reviews"),
    INTENT("intent","schedules"),CONFIGURATION_INTENT("cfgintent","configuration");
    val isHistory get()=this in setOf(BEFORE,CURSOR,LOCAL,REMOTE)
    val isOperation get()=this in setOf(INTENT,CONFIGURATION_INTENT)
}
@Serializable data class HistorySyncOwnerToken(val slot:String,val binding:String,val id:String,
    val role:HistorySyncOwnerRole,val sha256:String,val bytes:Long,val modifiedAt:Long,val workspace:String?=null,val namespace:String?=null) {
    fun validate() {
        require(listOf(slot,binding,sha256).all(HistorySyncMerge::hash))
        require(UUID.fromString(id).toString()==id && bytes in 0..HistorySyncCipher.MAX_CIPHER && modifiedAt>=0)
        workspace?.let{require(UUID.fromString(it).toString()==it)}
        namespace?.let{require(UUID.fromString(it).toString()==it)}
    }
    override fun toString()="HistorySyncOwnerToken(role="+role+", bytes="+bytes+", content=encrypted)"
}
data class HistorySyncOwnerSource(val token:HistorySyncOwnerToken,val file:File,val review:File?)
data class HistorySyncOwnerCandidate(val slot:String,val binding:String,val id:String,val role:HistorySyncOwnerRole,
    val bytes:Long,val modifiedAt:Long,val workspace:String?=null,val namespace:String?=null)
class HistorySyncOwnerChanged:IllegalStateException("The retained history file changed; refresh the list")

/** Read-only inventory, independent of active selection, cursor pointer, wrapping key and healthy DB.
 * Only immutable history ciphertext is included. Job-key generations are never exported here.
 */
class HistorySyncOwnerFiles(private val root:File,private val branchRoots:Map<String,File> = emptyMap()) {
    init{branchRoots.keys.forEach{require(UUID.fromString(it).toString()==it)}}
    private fun root(namespace:String?):File=if(namespace==null)root else branchRoots[namespace]?:throw HistorySyncOwnerChanged()
    private fun directory(file:File):Boolean=file.isDirectory && !Files.isSymbolicLink(file.toPath())
    fun list(workspaces:Map<String,String> = emptyMap(),cancelled:()->Unit={}):List<HistorySyncOwnerCandidate> {
        return (listRoot(root,null,workspaces,cancelled)+branchRoots.flatMap{(id,path)->listRoot(path,id,workspaces,cancelled)})
            .sortedWith(compareByDescending<HistorySyncOwnerCandidate>{it.modifiedAt}.thenBy{it.slot}.thenBy{it.id}.thenBy{it.role.ordinal})
    }
    private fun listRoot(root:File,namespace:String?,workspaces:Map<String,String>,cancelled:()->Unit):List<HistorySyncOwnerCandidate> {
        if(!root.exists())return emptyList();check(directory(root))
        val output=mutableListOf<HistorySyncOwnerCandidate>()
        for(slot in checkNotNull(root.listFiles()).filter{HistorySyncMerge.hash(it.name) && directory(it)})
            for(binding in checkNotNull(slot.listFiles()).filter{HistorySyncMerge.hash(it.name) && directory(it)})
                for(role in HistorySyncOwnerRole.entries) {
                    val folder=File(binding,role.directory);if(!folder.exists())continue;check(directory(folder))
                    for(file in checkNotNull(folder.listFiles())) {
                        cancelled()
                        if(file.extension!=role.suffix || !file.isFile || Files.isSymbolicLink(file.toPath()))continue
                        if(runCatching{UUID.fromString(file.nameWithoutExtension).toString()==file.nameWithoutExtension}.getOrDefault(false).not())continue
                        output+=HistorySyncOwnerCandidate(slot.name,binding.name,file.nameWithoutExtension,role,
                            file.length(),file.lastModified().coerceAtLeast(0),workspaces[slot.name],namespace)
                    }
                }
        return output.sortedWith(compareByDescending<HistorySyncOwnerCandidate>{it.modifiedAt}.thenBy{it.slot}.thenBy{it.id}.thenBy{it.role.ordinal})
    }
    fun pin(candidate:HistorySyncOwnerCandidate,cancelled:()->Unit={}):HistorySyncOwnerSource {
        val token=HistorySyncOwnerToken(candidate.slot,candidate.binding,candidate.id,candidate.role,"0".repeat(64),
            candidate.bytes,candidate.modifiedAt,candidate.workspace,candidate.namespace).also{it.validate()}
        val root=root(token.namespace)
        check(directory(root));val slot=File(root,token.slot);val binding=File(slot,token.binding);val dir=File(binding,token.role.directory)
        check(directory(slot) && directory(binding) && directory(dir))
        val file=File(dir,token.id+"."+token.role.suffix)
        if(!file.isFile || Files.isSymbolicLink(file.toPath()) || file.length()!=candidate.bytes || file.lastModified()!=candidate.modifiedAt)
            throw HistorySyncOwnerChanged()
        val hash=HistorySyncHashes.file(file,cancelled)
        if(file.length()!=candidate.bytes || file.lastModified()!=candidate.modifiedAt)throw HistorySyncOwnerChanged()
        return current(token.copy(sha256=hash),cancelled)
    }
    fun current(token:HistorySyncOwnerToken,cancelled:()->Unit={}):HistorySyncOwnerSource {
        token.validate();val root=root(token.namespace);check(directory(root))
        val slot=File(root,token.slot);val binding=File(slot,token.binding);val dir=File(binding,token.role.directory)
        check(directory(slot) && directory(binding) && directory(dir))
        val file=File(dir,token.id+"."+token.role.suffix)
        if(!file.isFile || Files.isSymbolicLink(file.toPath()) || file.canonicalFile.parentFile!=dir.canonicalFile ||
            file.length()!=token.bytes || HistorySyncHashes.file(file,cancelled)!=token.sha256)throw HistorySyncOwnerChanged()
        val review=if(token.role in setOf(HistorySyncOwnerRole.LOCAL,HistorySyncOwnerRole.REMOTE))File(dir,token.id+".review").takeIf {
            it.isFile && !Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==dir.canonicalFile && it.length() in 1..HistorySyncOwnerBundle.MAX_REVIEW
        }else null
        return HistorySyncOwnerSource(token,file,review)
    }
}
