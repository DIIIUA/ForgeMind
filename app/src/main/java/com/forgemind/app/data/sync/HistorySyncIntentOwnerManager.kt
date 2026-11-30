package com.forgemind.app.data.sync

import android.content.Context
import android.net.Uri
import com.forgemind.app.data.recovery.DatabaseRecoveryManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

data class HistorySyncIntentEntry(val id:String,val source:HistorySyncOwnerCandidate?=null,val imported:HistorySyncOwnerImport?=null,
    val hint:HistorySyncIntentHeader?=null) {
    val modifiedAt get()=source?.modifiedAt?:checkNotNull(imported).modifiedAt
    val bytes get()=source?.bytes?:checkNotNull(imported).bytes
    val workspace get()=source?.workspace?:hint?.source?.workspace
}
data class HistorySyncIntentPreview(val id:String,val source:HistorySyncOwnerToken,val workspace:String,val operationId:String,
    val phase:HistorySyncSchedulePhase?,val beforeFingerprint:String,val afterFingerprint:String,val expectedLocal:String,
    val tasks:List<HistorySyncIntentTask>,val current:HistorySyncIntentCurrent?,val match:HistorySyncIntentMatch,
    val configurationPhase:ConfigurationSyncPhase?=null) {
    val isConfiguration get()=source.role==HistorySyncOwnerRole.CONFIGURATION_INTENT
}
enum class HistorySyncIntentIssue { NONE,OPEN_FAILED,CHANGED,STORAGE }
data class HistorySyncIntentState(val busy:Boolean=false,val entries:List<HistorySyncIntentEntry> = emptyList(),
    val preview:HistorySyncIntentPreview?=null,val issue:HistorySyncIntentIssue=HistorySyncIntentIssue.NONE,val saved:Boolean=false)

/** Application-owned READ-ONLY inspection/import/export. No operation can execute an old prompt,
 * restore a schedule, continue a journal, grant a tool, or mutate canonical history.
 */
class HistorySyncIntentOwnerManager(private val context:Context,private val workspaces:()->Map<String,String>,
    private val savedKey:suspend (HistorySyncOwnerToken,String,suspend (HistorySyncKey)->Unit)->Unit,
    private val currentNative:suspend ()->HistorySyncIntentCurrent?) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO);private val serial=Mutex();private val lifecycle=Any()
    private var pending=0;private var closeWhenIdle=false
    private val mutable=MutableStateFlow(HistorySyncIntentState());val state=mutable.asStateFlow()
    private val root=File(context.noBackupFilesDir,"history-intent-owner/imports")
    private val scratch=File(context.cacheDir,"history-intent-owner").apply{check(isDirectory || mkdirs());check(!Files.isSymbolicLink(toPath()))}
    private val files get()=HistorySyncOwnerFiles(File(context.noBackupFilesDir,"history-sync/clients"),
        HistorySyncStorageSelection(File(context.filesDir,"history-sync"),File(context.noBackupFilesDir,"history-sync"),
            DatabaseRecoveryManager::syncDirectory).ownerRoots())
    private data class Opened(val info:HistorySyncIntentPreview,val reader:HistorySyncIntentContent)
    @Volatile private var opened:Opened?=null
    private fun temporary(suffix:String)=File(scratch,"intent-transfer-"+UUID.randomUUID()+suffix)
    private fun request(password:CharArray?=null,action:suspend ()->Unit):Job {
        synchronized(lifecycle){pending++;mutable.update{it.copy(busy=true)}}
        val job=scope.launch{serial.withLock {
            mutable.update{it.copy(issue=HistorySyncIntentIssue.NONE,saved=false)}
            try{action()}catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){mutable.update{it.copy(issue=if(error is HistorySyncOwnerChanged)HistorySyncIntentIssue.CHANGED else HistorySyncIntentIssue.STORAGE)}}
        }}
        job.invokeOnCompletion{password?.fill('\u0000');synchronized(lifecycle){pending--;check(pending>=0);mutable.update{it.copy(busy=pending!=0)}};releaseIfIdle()}
        return job
    }
    private fun list(cancelled:()->Unit={}):List<HistorySyncIntentEntry> {
        val hints=runCatching{workspaces()}.getOrDefault(emptyMap())
        val local=files.list(hints,cancelled).filter{it.role.isOperation}.map{
            HistorySyncIntentEntry(it.namespace.orEmpty()+"/"+it.slot+"/"+it.binding+"/"+it.role.name+"/"+it.id,source=it)}
        if(!root.exists())return local
        check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
        val imported=checkNotNull(root.listFiles()).filter{it.isFile && !Files.isSymbolicLink(it.toPath()) && it.extension=="fmsintent" &&
            runCatching{UUID.fromString(it.nameWithoutExtension).toString()==it.nameWithoutExtension}.getOrDefault(false)}.map{file->
            cancelled();val hint=runCatching{file.inputStream().use(HistorySyncIntentBundle::header)}.getOrNull()
            HistorySyncIntentEntry("import/"+file.nameWithoutExtension,imported=HistorySyncOwnerImport(file.nameWithoutExtension,file.length(),file.lastModified()),hint=hint)}
        return (local+imported).sortedByDescending{it.modifiedAt}
    }
    fun refresh()=request{val coroutine=currentCoroutineContext();mutable.update{it.copy(entries=list{coroutine.ensureActive()})}}
    private fun importedFile(token:HistorySyncOwnerImport):File {
        require(UUID.fromString(token.id).toString()==token.id);check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
        val file=File(root,token.id+".fmsintent")
        if(!file.isFile || Files.isSymbolicLink(file.toPath()) || file.length()!=token.bytes || file.lastModified()!=token.modifiedAt)throw HistorySyncOwnerChanged()
        return file
    }
    private suspend fun pack(entry:HistorySyncIntentEntry):Pair<File,Boolean> {
        entry.imported?.let{return importedFile(it) to false}
        val coroutine=currentCoroutineContext();val source=files.pin(checkNotNull(entry.source)){coroutine.ensureActive()}
        val output=temporary(".fmsintent")
        try{check(output.createNewFile());FileOutputStream(output).use{out->HistorySyncIntentBundle.write(source,out){coroutine.ensureActive()};out.fd.sync()}
            output.inputStream().use{HistorySyncIntentBundle.read(it,scratch){coroutine.ensureActive()}.close()}
            files.current(source.token){coroutine.ensureActive()};return output to true
        }catch(error:Throwable){output.delete();throw error}
    }
    fun importFile(uri:Uri)=request {
        require(uri.scheme=="content");check(root.isDirectory || root.mkdirs());check(!Files.isSymbolicLink(root.toPath()))
        val target=File(root,UUID.randomUUID().toString()+".fmsintent");check(target.createNewFile());val coroutine=currentCoroutineContext()
        // A damaged/unsupported/partial import stays as a private owner copy; the external original is never removed.
        FileOutputStream(target).use{out->checkNotNull(context.contentResolver.openInputStream(uri)).use{input->
            val buffer=ByteArray(65536);var bytes=0L;while(true){coroutine.ensureActive();val n=input.read(buffer);if(n<0)break
                bytes+=n;require(bytes<=HistorySyncIntentBundle.MAX_BYTES);out.write(buffer,0,n)}};out.fd.sync()}
        DatabaseRecoveryManager.syncDirectory(root);mutable.update{it.copy(entries=list{coroutine.ensureActive()})}
    }
    fun export(entry:HistorySyncIntentEntry,uri:Uri)=request {
        require(uri.scheme=="content");val (file,temporary)=pack(entry);val coroutine=currentCoroutineContext()
        try{val hash=HistorySyncHashes.file(file){coroutine.ensureActive()};val size=file.length()
            checkNotNull(context.contentResolver.openOutputStream(uri,"w")).use{out->file.inputStream().use{input->
                val buffer=ByteArray(65536);while(true){coroutine.ensureActive();val n=input.read(buffer);if(n<0)break;out.write(buffer,0,n)}};out.flush()}
            val digest=MessageDigest.getInstance("SHA-256");var count=0L
            checkNotNull(context.contentResolver.openInputStream(uri)).use{input->val buffer=ByteArray(65536)
                while(true){coroutine.ensureActive();val n=input.read(buffer);if(n<0)break;count+=n;check(count<=size);digest.update(buffer,0,n)}}
            check(count==size && digest.digest().joinToString(""){"%02x".format(it)}==hash);mutable.update{it.copy(saved=true)}
        }finally{if(temporary)file.delete()}
    }
    fun open(entry:HistorySyncIntentEntry,workspace:String,password:CharArray?):Job {
        synchronized(lifecycle){closeWhenIdle=false}
        return request(password){val coroutine=currentCoroutineContext();val (file,temporary)=pack(entry);var next:Opened?=null
            try{
                try{file.inputStream().use{input->HistorySyncIntentBundle.read(input,scratch){coroutine.ensureActive()}.use{pack->
                    suspend fun decode(key:HistorySyncKey):Opened {
                        if(pack.header.source.role==HistorySyncOwnerRole.CONFIGURATION_INTENT) {
                            val retained=HistorySyncIntentBundle.openConfiguration(pack,workspace,key,scratch){coroutine.ensureActive()}
                            val record=retained.intent;val reader=ConfigurationSyncIntentReader(retained,scratch)
                            try{return Opened(HistorySyncIntentPreview(UUID.randomUUID().toString(),pack.header.source,workspace,record.id,null,
                                record.beforeDatabase,record.afterDatabase,record.expectedLocal,reader.tasks(),null,HistorySyncIntentMatch.UNAVAILABLE,
                                configurationPhase=record.phase),reader)}catch(error:Throwable){reader.close();throw error}
                        }
                        val record=HistorySyncIntentBundle.open(pack,workspace,key,scratch){coroutine.ensureActive()}
                        val reader=HistorySyncIntentReader(record,scratch)
                        try{val current=try{currentNative()}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
                            return Opened(HistorySyncIntentPreview(UUID.randomUUID().toString(),pack.header.source,workspace,record.id,record.phase,
                                record.beforeDatabase,record.afterDatabase,record.expectedLocal,reader.tasks(),current,reader.currentMatch(current)),reader)
                        }catch(error:Throwable){reader.close();throw error}
                    }
                    if(password!=null)HistorySyncKey.fromPassword(workspace,password).use{key->next=decode(key)}
                    else savedKey(pack.header.source,workspace){key->next=decode(key)}
                }}}catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){mutable.update{it.copy(issue=HistorySyncIntentIssue.OPEN_FAILED)};return@request}
                coroutine.ensureActive();val ready=checkNotNull(next);opened?.reader?.close();opened=ready;next=null
                mutable.update{it.copy(preview=ready.info)}
            }finally{next?.reader?.close();if(temporary)file.delete()}
        }
    }
    suspend fun page(id:String,task:String,side:HistorySyncIntentSide,section:HistorySyncIntentSection,offset:Long)=withContext(Dispatchers.IO) {
        val coroutine=currentCoroutineContext();val ready=opened?.takeIf{it.info.id==id}?:throw HistorySyncOwnerChanged()
        ready.reader.page(task,side,section,offset,cancelled={coroutine.ensureActive()})
    }
    fun closePreview(){synchronized(lifecycle){closeWhenIdle=true};releaseIfIdle()}
    private fun releaseIfIdle(){scope.launch{serial.withLock{if(synchronized(lifecycle){pending==0 && closeWhenIdle}){
        opened?.reader?.close();opened=null;mutable.update{it.copy(preview=null)}
    }}}}
}
