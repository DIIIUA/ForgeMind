package com.forgemind.app.data.sync

import android.content.Context
import android.net.Uri
import com.forgemind.app.agent.AgentMaintenanceBusy
import com.forgemind.app.data.recovery.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

data class HistorySyncOwnerImport(val id:String,val bytes:Long,val modifiedAt:Long)
data class HistorySyncOwnerEntry(val id:String,val source:HistorySyncOwnerCandidate?=null,val imported:HistorySyncOwnerImport?=null,
    val hint:HistorySyncOwnerPackageHeader?=null) {
    val bytes get()=source?.bytes?:checkNotNull(imported).bytes
    val modifiedAt get()=source?.modifiedAt?:checkNotNull(imported).modifiedAt
    val workspace get()=source?.workspace?:hint?.source?.workspace
}
data class HistorySyncOwnerPreviewInfo(val id:String,val source:HistorySyncOwnerToken,val workspace:String,
    val originVerified:Boolean,val graphValid:Boolean,val counts:Map<String,Int>,val fingerprint:String,
    val selectionFingerprint:String?,val baseline:String?,val archiveReady:Boolean)
enum class HistorySyncOwnerPhase { IDLE,WORKING,PREVIEW,APPLYING,SAVED,RESTORED,FAILED }
enum class HistorySyncOwnerIssue { NONE,OPEN_FAILED,INVALID_HISTORY,ARCHIVE_UNAVAILABLE,STALE,BUSY,STORAGE }
data class HistorySyncOwnerState(val phase:HistorySyncOwnerPhase=HistorySyncOwnerPhase.IDLE,val busy:Boolean=false,
    val entries:List<HistorySyncOwnerEntry> = emptyList(),val preview:HistorySyncOwnerPreviewInfo?=null,
    val issue:HistorySyncOwnerIssue=HistorySyncOwnerIssue.NONE)

/** Application-owned access, usable from normal settings and emergency recovery without a ViewModel.
 * Source packages stay encrypted in noBackup. A closed dialog cannot cancel an in-flight restore.
 */
class HistorySyncOwnerManager(private val context:Context,private val recovery:()->DatabaseRecoveryManager,
    private val workspaces:()->Map<String,String>,private val boundary:suspend (suspend ()->Unit)->Unit,
    private val savedKey:suspend (HistorySyncOwnerToken,String,suspend (HistorySyncKey)->Unit)->Unit) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val serial=Mutex()
    private val lifecycle=Any()
    private var pending=0
    private var closeWhenIdle=false
    private val mutable=MutableStateFlow(HistorySyncOwnerState())
    val state=mutable.asStateFlow()
    val storageState get()=recovery().state
    private val root=File(context.noBackupFilesDir,"history-owner/imports")
    private val scratch=File(context.cacheDir,"history-owner").apply{check(isDirectory || mkdirs());check(!Files.isSymbolicLink(toPath()))}
    private val files get()=HistorySyncOwnerFiles(File(context.noBackupFilesDir,"history-sync/clients"),
        HistorySyncStorageSelection(File(context.filesDir,"history-sync"),File(context.noBackupFilesDir,"history-sync"),
            DatabaseRecoveryManager::syncDirectory).ownerRoots())
    private data class Preview(val info:HistorySyncOwnerPreviewInfo,val reader:HistorySyncSnapshotReader,val archive:File?,val archiveHash:String?) {
        fun close(){reader.close();archive?.delete()}
    }
    @Volatile private var opened:Preview?=null
    private fun temporary(suffix:String)=File(scratch,"owner-"+UUID.randomUUID()+suffix)
    private fun request(password:CharArray?=null,action:suspend ()->Unit):Job {
        synchronized(lifecycle){pending++;mutable.update{it.copy(busy=true)}}
        val job=scope.launch {serial.withLock {
            mutable.value=mutable.value.copy(busy=true,issue=HistorySyncOwnerIssue.NONE)
            try{action()}
            catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){mutable.value=mutable.value.copy(phase=HistorySyncOwnerPhase.FAILED,issue=when(error) {
                is AgentMaintenanceBusy,is HistorySyncBusy->HistorySyncOwnerIssue.BUSY
                is HistorySyncOwnerChanged,is HistorySyncOutdated->HistorySyncOwnerIssue.STALE
                is HistorySyncGraphInvalid->HistorySyncOwnerIssue.INVALID_HISTORY
                else->HistorySyncOwnerIssue.STORAGE
            })}
            finally{password?.fill('\u0000')}
        }}
        job.invokeOnCompletion {
            password?.fill('\u0000');synchronized(lifecycle){pending--;check(pending>=0)}
            synchronized(lifecycle){mutable.update{it.copy(busy=pending!=0)}};releasePreviewIfIdle()
        };return job
    }
    private fun list(cancelled:()->Unit={}):List<HistorySyncOwnerEntry> {
        val hints=runCatching{workspaces()}.getOrDefault(emptyMap())
        val local=files.list(hints,cancelled).filter{it.role.isHistory}.map{
            HistorySyncOwnerEntry(it.namespace.orEmpty()+"/"+it.slot+"/"+it.binding+"/"+it.id+"/"+it.role.name,source=it)}
        if(!root.exists())return local
        check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
        val imported=checkNotNull(root.listFiles()).filter{it.isFile && it.extension=="fmsync" && !Files.isSymbolicLink(it.toPath()) &&
            runCatching{UUID.fromString(it.nameWithoutExtension).toString()==it.nameWithoutExtension}.getOrDefault(false)}.map{file->
            val header=runCatching{file.inputStream().use(HistorySyncOwnerBundle::header)}.getOrNull()
            cancelled();HistorySyncOwnerEntry("import/"+file.nameWithoutExtension,imported=HistorySyncOwnerImport(file.nameWithoutExtension,
                file.length(),file.lastModified()),hint=header)
        }
        return (local+imported).sortedByDescending{it.modifiedAt}
    }
    fun refresh()=request{val coroutine=currentCoroutineContext();mutable.value=mutable.value.copy(entries=list{coroutine.ensureActive()},phase=if(opened!=null)HistorySyncOwnerPhase.PREVIEW else HistorySyncOwnerPhase.IDLE)}
    private fun importedFile(token:HistorySyncOwnerImport):File {
        require(UUID.fromString(token.id).toString()==token.id)
        check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
        val file=File(root,token.id+".fmsync")
        if(!file.isFile || Files.isSymbolicLink(file.toPath()) || file.length()!=token.bytes || file.lastModified()!=token.modifiedAt)
            throw HistorySyncOwnerChanged()
        return file
    }
    private suspend fun bundle(entry:HistorySyncOwnerEntry):Pair<File,Boolean> {
        entry.imported?.let{return importedFile(it) to false}
        val coroutine=currentCoroutineContext();val candidate=checkNotNull(entry.source);val source=files.pin(candidate){coroutine.ensureActive()}
        val out=temporary(".fmsync")
        try {
            check(out.createNewFile());FileOutputStream(out).use{stream->HistorySyncOwnerBundle.write(source,stream){coroutine.ensureActive()};stream.fd.sync()}
            out.inputStream().use{HistorySyncOwnerBundle.read(it,scratch){coroutine.ensureActive()}.close()}
            files.current(source.token){coroutine.ensureActive()};return out to true
        }catch(error:Throwable){out.delete();throw error}
    }
    fun importFile(uri:Uri)=request {
        require(uri.scheme=="content");check(root.isDirectory || root.mkdirs());check(!Files.isSymbolicLink(root.toPath()))
        val target=File(root,UUID.randomUUID().toString()+".fmsync");check(target.createNewFile())
        val coroutine=currentCoroutineContext()
        // Retain even an unsupported/damaged original for owner export; never pass it to a restore.
        FileOutputStream(target).use{out->checkNotNull(context.contentResolver.openInputStream(uri)).use{input->
            val buffer=ByteArray(65536);var bytes=0L
            while(true){coroutine.ensureActive();val n=input.read(buffer);if(n<0)break;bytes+=n;require(bytes<=HistorySyncOwnerBundle.MAX_BYTES);out.write(buffer,0,n)}};out.fd.sync()}
        DatabaseRecoveryManager.syncDirectory(root)
        mutable.value=mutable.value.copy(entries=list{coroutine.ensureActive()},phase=HistorySyncOwnerPhase.IDLE)
    }
    fun export(entry:HistorySyncOwnerEntry,uri:Uri)=request {
        require(uri.scheme=="content");val (file,isTemporary)=bundle(entry);val coroutine=currentCoroutineContext()
        try {
            val digest=HistorySyncHashes.file(file){coroutine.ensureActive()};val size=file.length()
            checkNotNull(context.contentResolver.openOutputStream(uri,"w")).use{out->file.inputStream().use{input->
                val buffer=ByteArray(65536);while(true){coroutine.ensureActive();val n=input.read(buffer);if(n<0)break;out.write(buffer,0,n)}};out.flush()}
            checkNotNull(context.contentResolver.openInputStream(uri)).use{check(hash(it,size){coroutine.ensureActive()}==digest)}
            mutable.value=mutable.value.copy(phase=HistorySyncOwnerPhase.SAVED)
        }finally{if(isTemporary)file.delete()}
    }
    private fun hash(input:InputStream,expected:Long,cancelled:()->Unit):String {
        val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(65536);var bytes=0L
        while(true){cancelled();val n=input.read(buffer);if(n<0)break;bytes+=n;check(bytes<=expected);digest.update(buffer,0,n)}
        check(bytes==expected);return digest.digest().joinToString(""){"%02x".format(it)}
    }
    fun open(entry:HistorySyncOwnerEntry,workspace:String,password:CharArray?):Job {
        synchronized(lifecycle){closeWhenIdle=false}
        return request(password) {
        val coroutine=currentCoroutineContext();val (file,isTemporary)=bundle(entry)
        var next:Preview?=null
        try {
            try {
                file.inputStream().use{input->HistorySyncOwnerBundle.read(input,scratch){coroutine.ensureActive()}.use{bundle->
                    var decoded:HistorySyncOwnerOpened?=null
                    try {
                        if(password!=null)HistorySyncKey.fromPassword(workspace,password).use{key->
                            decoded=HistorySyncOwnerBundle.openWithConfiguration(bundle,workspace,key,scratch){coroutine.ensureActive()}}
                        else savedKey(bundle.header.source,workspace){key->
                            decoded=HistorySyncOwnerBundle.openWithConfiguration(bundle,workspace,key,scratch){coroutine.ensureActive()}}
                        val content=checkNotNull(decoded)
                        val reader=HistorySyncSnapshotReader(content.snapshot,scratch);decoded=null
                        var archive:File?=null
                        try {
                            val valid=try{HistorySyncGraph.capture(content.snapshot){coroutine.ensureActive()}.requireValid{coroutine.ensureActive()};true}
                                catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){false}
                            // Authenticated content remains readable even when ordinary archive limits
                            // or native field validation prevent a safe copy/restore candidate.
                            if(valid)try{archive=temporary(".zip").also{HistorySyncSnapshotArchive.write(content.snapshot,scratch,it)}}
                                catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){archive=null}
                            val baseline=if(recovery().state.value.ownerHistoryRepairable)try{recovery().historyOwnerBaseline()}
                                catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}else null
                            val selection=runCatching{recovery().selection.rawFingerprint()}.getOrNull()
                            val info=HistorySyncOwnerPreviewInfo(UUID.randomUUID().toString(),bundle.header.source,workspace,content.originVerified,valid,
                                HistorySyncRecordKey.KINDS.associateWith(reader::count),content.snapshot.fingerprint(),selection,baseline,archive!=null)
                            next=Preview(info,reader,archive,archive?.let{HistorySyncHashes.file(it){coroutine.ensureActive()}})
                        }catch(error:Throwable){reader.close();archive?.delete();throw error}
                    }finally{decoded?.close()}
                }}
            }catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){mutable.value=mutable.value.copy(phase=HistorySyncOwnerPhase.FAILED,issue=HistorySyncOwnerIssue.OPEN_FAILED);return@request}
            coroutine.ensureActive();val ready=checkNotNull(next);opened?.close();opened=ready;next=null
            mutable.value=mutable.value.copy(preview=ready.info,phase=HistorySyncOwnerPhase.PREVIEW,
                issue=if(!ready.info.graphValid)HistorySyncOwnerIssue.INVALID_HISTORY else if(!ready.info.archiveReady)
                    HistorySyncOwnerIssue.ARCHIVE_UNAVAILABLE else HistorySyncOwnerIssue.NONE)
        }finally{next?.close();if(isTemporary)file.delete()}
        }
    }
    private fun checked(id:String):Preview=opened?.takeIf{it.info.id==id}?:throw HistorySyncOwnerChanged()
    suspend fun keys(id:String,kind:String,offset:Int)=withContext(Dispatchers.IO){checked(id).reader.keys(kind,offset)}
    suspend fun page(id:String,key:HistorySyncRecordKey,section:HistorySyncReviewSection,offset:Long)=withContext(Dispatchers.IO) {
        val coroutine=currentCoroutineContext();val preview=checked(id)
        preview.reader.heading(key) to preview.reader.page(key,section,offset){coroutine.ensureActive()}
    }
    fun closePreview() {synchronized(lifecycle){closeWhenIdle=true};releasePreviewIfIdle()}
    private fun releasePreviewIfIdle() {
        scope.launch{serial.withLock {
            if(synchronized(lifecycle){pending==0 && closeWhenIdle}) {
                opened?.close();opened=null;mutable.value=mutable.value.copy(preview=null)
            }
        }}
    }
    fun copyArchive(id:String,onReady:(File)->Unit)=request {
        val preview=checked(id);check(preview.info.graphValid);val source=checkNotNull(preview.archive)
        check(HistorySyncHashes.file(source)==preview.archiveHash);val copy=temporary(".zip");check(copy.createNewFile())
        try{FileOutputStream(copy).use{out->source.inputStream().use{it.copyTo(out,65536)};out.fd.sync()}
            check(HistorySyncHashes.file(copy)==preview.archiveHash);onReady(copy)}catch(error:Throwable){copy.delete();throw error}
    }
    fun stageRecovery(id:String,onReady:(RecoveryPreview)->Unit)=request {
        val preview=checked(id);check(preview.info.graphValid)
        if(recovery().selection.rawFingerprint()!=preview.info.selectionFingerprint)throw HistorySyncOwnerChanged()
        val archive=checkNotNull(preview.archive);check(HistorySyncHashes.file(archive)==preview.archiveHash)
        onReady(recovery().ownerArchivePreview(archive).copy(selectionFingerprint=preview.info.selectionFingerprint))
    }
    fun restore(id:String)=request {
        val preview=checked(id);check(preview.info.graphValid);val coroutine=currentCoroutineContext()
        val archive=checkNotNull(preview.archive);check(HistorySyncHashes.file(archive){coroutine.ensureActive()}==preview.archiveHash)
        if(recovery().selection.rawFingerprint()!=preview.info.selectionFingerprint)throw HistorySyncOwnerChanged()
        val staged=recovery().ownerArchivePreview(archive).copy(selectionFingerprint=preview.info.selectionFingerprint)
        preview.reader.fork(scratch){coroutine.ensureActive()}.use{snapshot->
            check(snapshot.fingerprint()==preview.info.fingerprint)
            mutable.value=mutable.value.copy(phase=HistorySyncOwnerPhase.APPLYING)
            boundary {
                if(recovery().state.value.ownerHistoryRepairable) {
                    val baseline=preview.info.baseline?:throw HistorySyncOwnerChanged()
                    recovery().restoreHistoryByOwner(staged,baseline){candidate->HistorySyncSnapshotArchive.prepareCandidate(context,candidate,snapshot)}
                }else {
                    check(recovery().state.value.phase==StoragePhase.BLOCKED)
                    recovery().restore(staged)
                }
            }
        }
        mutable.value=mutable.value.copy(phase=HistorySyncOwnerPhase.RESTORED)
    }
}
