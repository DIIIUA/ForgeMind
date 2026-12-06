package com.forgemind.app.data.recovery

import android.content.Context
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import com.forgemind.app.R
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.config.*
import com.forgemind.app.data.backup.LocalBackupCopy
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.prefs.ConversationFeatureStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import androidx.room.withTransaction
import com.forgemind.app.data.sync.HistorySyncHashes
import com.forgemind.app.data.sync.HistorySyncNativeIdentity

data class RecoveryPreview(val file: File, val digest: String, val selectionFingerprint: String?,
    val sessions: Int, val messages: Int, val warnings: Int)
data class RecoveryAttemptPreview(val token:RecoveryArtifactToken,val journalFingerprint:String,val selectionFingerprint:String?,
    val database:String,val sessions:Int,val messages:Int,val warnings:Int)
data class RestoreExecutionState(val running:Boolean=false,val error:Throwable?=null)

/** No ViewModel, provider, Termux service or canonical chat read is required to inspect a backup. */
class DatabaseRecoveryManager(private val context: Context, private val db: () -> ForgeMindDatabase,
    private val features: () -> ConversationFeatureStore, private val quiesce: suspend () -> String,
    private val closeDatabase: () -> Unit, private val onBlocked: () -> Unit,
    private val configurationStartup:suspend ()->Unit={},private val protectedStoreStartup:suspend ()->Unit={},
    private val configurationRecovery:(()->ConfigurationRecoveryManager)?=null,
    private val historySyncStartup:suspend ()->Unit={},
    private val ownerMaintenance:suspend (suspend ()->Unit)->Unit={it()}) {
    val gate = StorageRecoveryGate()
    val state get() = gate.state
    private val checking = Mutex()
    private val recovery = Mutex()
    private val databaseRoot = context.getDatabasePath(DatabaseSelectionFiles.DEFAULT).parentFile!!
    private val stateRoot = File(context.filesDir, "storage-routing")
    private val privateRoot = File(context.noBackupFilesDir, "storage-recovery")
    val selection = DatabaseSelectionFiles(stateRoot, databaseRoot, ::syncDirectory)
    private val archives = RecoveryArchiveFiles(databaseRoot, File(privateRoot, "preserved"), ::syncDirectory)
    private val snapshots = VolatileRecoveryFiles(File(privateRoot,"volatile"),::syncDirectory)
    private val attempts=RecoveryAttemptFiles(File(privateRoot,"attempts"),databaseRoot,::syncDirectory,
        routingRoot=File(stateRoot,"recovery-attempts"))
    private val candidates=RecoveryDatabaseCandidates(attempts,selection){state.value.phase==StoragePhase.BLOCKED}
    private val artifacts = RecoveryArtifactCatalog(archives,snapshots,File(privateRoot,"volatile-state.json"),
        File(context.filesDir,"archive_import_staging"),attempts,candidates)
    private val configurationOpen=ThreadLocal<Boolean>()
    private val historySyncOpen=ThreadLocal<Boolean>()
    private val ownerRestoreOpen=ThreadLocal<Boolean>()
    private val restoreScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val _restoreState=MutableStateFlow(RestoreExecutionState())
    val restoreState:StateFlow<RestoreExecutionState> = _restoreState.asStateFlow()
    fun clearRestoreError(){_restoreState.value=_restoreState.value.copy(error=null)}
    fun startRestore(preview:RecoveryPreview,configuration:ConfigurationPreview?=null):Boolean {
        synchronized(_restoreState) {
            if(_restoreState.value.running)return false
            _restoreState.value=RestoreExecutionState(running=true,error=null)
        }
        restoreScope.launch {
            var failure:Throwable?=null
            try{restore(preview,configuration)}
            catch(error:Throwable){failure=error}
            finally {
                runCatching{configuration?.close()}
                runCatching{preview.file.delete()}
                _restoreState.value=RestoreExecutionState(running=false,error=failure)
            }
        }
        return true
    }
    fun blockHistorySync() {
        // A sync failure must never downgrade an independently observed corruption/settings failure.
        val name=state.value.database.ifEmpty{runCatching{choiceForOpen().active}.getOrDefault("")}
        if(gate.blockUnlessUnavailable(name,StorageProblem.HISTORY_SYNC))onBlocked()
    }
    internal suspend fun <T> allowHistorySyncOpen(action:suspend ()->T):T {
        check(state.value.problem==StorageProblem.HISTORY_SYNC)
        return withContext(historySyncOpen.asContextElement(true)){action()}
    }
    internal suspend fun quiesceHistorySyncOwner() {
        check(state.value.phase==StoragePhase.BLOCKED && state.value.problem==StorageProblem.HISTORY_SYNC && historySyncOpen.get()==true)
        preserveVolatile(quiescedData())
    }
    internal suspend fun historySyncOwnerBaseline():String {
        check(state.value.phase==StoragePhase.BLOCKED && state.value.problem==StorageProblem.HISTORY_SYNC && historySyncOpen.get()==true)
        return ownerBaseline(db())
    }
    fun blockProtectedStorage(){
        val name=state.value.database.ifEmpty{runCatching{choiceForOpen().active}.getOrDefault("")}
        if(gate.blockUnlessUnavailable(name,StorageProblem.PROTECTED_STORAGE))onBlocked()
    }
    fun blockConfiguration(){
        val name=state.value.database.ifEmpty{runCatching{choiceForOpen().active}.getOrDefault("")}
        if(gate.blockUnlessUnavailable(name,StorageProblem.CONFIGURATION))onBlocked()
    }
    internal suspend fun <T> allowConfigurationOpen(action:suspend ()->T):T {
        check(state.value.problem==StorageProblem.CONFIGURATION)
        return withContext(configurationOpen.asContextElement(true)){action()}
    }
    private suspend fun <T> withConfiguration(action:suspend (DatabaseConfigurationRecovery?)->T):T {
        val manager=configurationRecovery?.invoke()
        return if(manager==null)action(null) else manager.withDatabaseRecovery{action(it)}
    }
    private suspend fun <T> withOwnerConfiguration(id:String,action:suspend (DatabaseConfigurationRecovery?)->T):T {
        val manager=configurationRecovery?.invoke()
        if(manager!=null)return manager.withOwnerDatabaseRecovery(id){action(it)}
        val configGate=AndroidConfigurationStore.gate(context);configGate.freeze(id)
        return try{configGate.owned(id){action(null)}}finally{configGate.release(id)}
    }
    @Volatile private var choice: DatabaseChoice? = null
    private var preserved: DatabaseRecoveryReceipt? = null
    /** Best-effort durable capture before a corruption exception can end the current process. */
    fun preserveVolatile(payload: String) {
        runCatching { snapshots.capture(captureScope(),payload) }
    }
    private fun captureScope():RecoveryDatabaseScope?=runCatching {
        val selected=selection.read()
        require(state.value.database==selected.active && state.value.phase!=StoragePhase.SWITCHED)
        RecoveryDatabaseScope(selected.active,selected.revision)
    }.getOrNull()
    private suspend fun quiescedData(): String = quiesce()
    private fun finishEpisode(scope:RecoveryDatabaseScope?,ids:List<String>,archive:String) {
        if(scope==null)return
        ids.forEach{runCatching{snapshots.claim(it,archive)}}
        runCatching{snapshots.resolve(scope)}
    }
    suspend fun captureForRestart()=withContext(Dispatchers.IO) { recovery.withLock {
        check(state.value.phase==StoragePhase.BLOCKED && state.value.problem==StorageProblem.OPEN_FAILED)
        snapshots.capture(captureScope(),quiescedData())
        Unit
    } }
    fun retainedArtifacts():List<RecoveryArtifact> = artifacts.list()
    suspend fun exportArtifact(token:RecoveryArtifactToken,output:OutputStream)=withContext(Dispatchers.IO) {
        recovery.withLock {
            val blocked=state.value.phase==StoragePhase.BLOCKED
            check(token.kind!=RecoveryArtifactKind.RECOVERY_DATABASE || state.value.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)){"Finish settings recovery before database recovery"}
            if(token.kind==RecoveryArtifactKind.RECOVERY_DATABASE && blocked){preserveVolatile(quiescedData());closeDatabase()}
            val coroutine=currentCoroutineContext();artifacts.export(token,output,allowUnconfirmedDatabase=blocked){coroutine.ensureActive()}
        }
    }
    /** Copies are owned by the caller, never the retained source. Normal chat-import review still follows. */
    suspend fun stageArtifact(token:RecoveryArtifactToken):File=withContext(Dispatchers.IO) {
        require(artifacts.current(token).canPreviewImport)
        val file=artifactCopy(token,".zip")
        try {val coroutine=currentCoroutineContext()
            file.inputStream().use {ArchivePreviewReader.inspectSummary(it){coroutine.ensureActive()}}
            file
        } catch(error:Throwable){file.delete();throw error}
    }
    suspend fun artifactPreview(token:RecoveryArtifactToken):RecoveryPreview {
        val file=stageArtifact(token)
        try{return withContext(Dispatchers.IO){file.inputStream().use{stage(it)}}}finally{file.delete()}
    }
    suspend fun artifactText(token:RecoveryArtifactToken):File=withContext(Dispatchers.IO) {
        require(!artifacts.current(token).isZip)
        val raw=artifactCopy(token,".json")
        val rendered=File(raw.parentFile,"view-${UUID.randomUUID()}.txt")
        try {val coroutine=currentCoroutineContext();RecoveryTextPages.render(raw,rendered){coroutine.ensureActive()};rendered}
        catch(error:Throwable){rendered.delete();throw error}
        finally{raw.delete()}
    }
    private suspend fun artifactCopy(token:RecoveryArtifactToken,suffix:String):File {
        val root=File(context.cacheDir,"recovery-access");check(root.isDirectory || root.mkdirs())
        val file=File.createTempFile("retained-",suffix,root)
        try {val coroutine=currentCoroutineContext()
            FileOutputStream(file).use{artifacts.export(token,it,verifyProvenance=token.kind in setOf(RecoveryArtifactKind.IMPORT,RecoveryArtifactKind.RECOVERY_INPUT)){coroutine.ensureActive()};it.fd.sync()};return file
        } catch(error:Throwable){file.delete();throw error}
    }
    private fun marker(name: String) = File(privateRoot, "$name.blocked").also { require(DatabaseSelectionFiles.validName(name)) }
    @Synchronized
    fun choiceForOpen(): DatabaseChoice = choice ?: selection.initialize(
        File(context.noBackupFilesDir, "chat-backups").listFiles().orEmpty().any { it.isFile && it.extension == "zip" } ||
            File(context.filesDir, "chat_files").listFiles().orEmpty().any { it.isFile }
    ).also { choice = it }
    fun factory(name: String, ownRecovery:Boolean=false) = PreservingSQLiteFactory(
        mayOpen = { !marker(name).exists() && state.value.phase != StoragePhase.SWITCHED &&
            (!attempts.pending(name) || (ownRecovery && attempts.isLive(name))) &&
            !(state.value.phase == StoragePhase.BLOCKED && state.value.database == name &&
                !(configurationOpen.get()==true && state.value.problem==StorageProblem.CONFIGURATION) &&
                !(historySyncOpen.get()==true && state.value.problem==StorageProblem.HISTORY_SYNC) &&
                !(ownerRestoreOpen.get()==true && state.value.problem==StorageProblem.OWNER_RESTORE)) },
        onCorruption = { blockCorruption(name) })
    private fun blockCorruption(name: String) {
        gate.block(name, StorageProblem.CORRUPTION)
        runCatching {
            check(privateRoot.isDirectory || privateRoot.mkdirs())
            val temp = File(privateRoot, "marker-${UUID.randomUUID()}.partial")
            try {
                FileOutputStream(temp).use { it.write("corruption\n".toByteArray()); it.fd.sync() }
                Files.move(temp.toPath(), marker(name).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                syncDirectory(privateRoot)
            } finally { temp.delete() }
        }
        onBlocked()
    }
    suspend fun awaitReady(): Boolean = withContext(Dispatchers.IO) { checking.withLock {
        if (state.value.phase == StoragePhase.READY) return@withLock true
        if (state.value.phase in setOf(StoragePhase.BLOCKED, StoragePhase.SWITCHED)) return@withLock false
        val selected = try { choiceForOpen() } catch (_: Exception) {
            gate.block("", StorageProblem.SELECTION); onBlocked(); return@withLock false
        }
        try {
            if(attempts.pending(selected.active)) {
                val pending=requireNotNull(attempts.forTarget(selected.active))
                attempts.lease(pending.id).use {withConfiguration{config->finishSelectedAttempt(pending,selected,config,startup=true)}}
            }
            if(attempts.requiresBinding(selected.active)) {
                val binding=requireNotNull(attempts.binding(selected.active))
                check(binding.database==selected.active && binding.revision==selected.revision && features().recoveryBinding()==binding)
            }
        } catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){gate.block(selected.active,StorageProblem.RECOVERY_FAILED);onBlocked();return@withLock false}
        if (selected.initialized && !selection.database(selected.active).isFile) {
            gate.block(selected.active, StorageProblem.MISSING); onBlocked(); return@withLock false
        }
        if (marker(selected.active).exists()) {
            gate.block(selected.active, StorageProblem.CORRUPTION); onBlocked(); return@withLock false
        }
        try{protectedStoreStartup()}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){gate.block(selected.active,StorageProblem.PROTECTED_STORAGE);onBlocked();return@withLock false}
        try{configurationStartup()}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){gate.block(selected.active,StorageProblem.CONFIGURATION);onBlocked();return@withLock false}
        val ticket = gate.checking(selected.active)
        try {
            check(db().openHelper.writableDatabase.version == ForgeMindDatabase.SCHEMA_VERSION)
            choice = selection.markInitialized(selected)
            try{historySyncStartup()}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){blockHistorySync();return@withLock false}
            gate.ready(ticket, selected.active).also { ready->
                if(ready)runCatching{snapshots.resolve(RecoveryDatabaseScope(selected.active,selected.revision))}
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (state.value.problem != StorageProblem.CORRUPTION) gate.block(selected.active, StorageProblem.OPEN_FAILED)
            onBlocked(); false
        }
    } }
    fun copies(): List<LocalBackupCopy> {
        val root = File(context.noBackupFilesDir, "chat-backups")
        return root.listFiles().orEmpty().filter { file -> file.isFile &&
            file.name.matches(Regex("forgemind-[A-Za-z0-9_-]+\\.zip")) && file.canonicalFile.parentFile == root.canonicalFile
        }.map { LocalBackupCopy(it.name,it.lastModified(),it.length()) }.sortedByDescending { it.modifiedAt }
    }
    suspend fun localPreview(name: String): RecoveryPreview = withContext(Dispatchers.IO) {
        require(copies().any { it.name == name })
        val root = File(context.noBackupFilesDir, "chat-backups")
        File(root, name).inputStream().use { stage(it) }
    }
    suspend fun uriPreview(uri: Uri): RecoveryPreview = withContext(Dispatchers.IO) {
        require(uri.scheme == "content")
        requireNotNull(context.contentResolver.openInputStream(uri)).use { stage(it) }
    }
    /** Copies a verified owner archive into the same durable recovery staging as ordinary recovery. */
    internal suspend fun ownerArchivePreview(file:File):RecoveryPreview=withContext(Dispatchers.IO) {
        file.inputStream().use{stage(it)}
    }
    private suspend fun ownerBaseline(database:ForgeMindDatabase):String {
        val before=features().recoveryState();val routing=selection.rawFingerprint();val identity=HistorySyncNativeIdentity()
        database.withTransaction{RoomArchiveExportSource(database,completeState=true).capture(identity)}
        check(features().recoveryState()==before && selection.rawFingerprint()==routing){"Current history changed"}
        return HistorySyncHashes.bytes((identity.finish()+"\n"+before+"\n"+routing.orEmpty()).toByteArray(Charsets.UTF_8))
    }
    suspend fun historyOwnerBaseline():String=withContext(Dispatchers.IO) {
        check(state.value.ownerHistoryRepairable)
        if(state.value.phase==StoragePhase.READY)ownerBaseline(db())else allowHistorySyncOpen{ownerBaseline(db())}
    }
    /** Explicit healthy-history rollback. Never pretends that the source database is corrupt.
     * Sync admission is held by the caller; configuration/schedules and real engine admission
     * remain closed until the existing durable recovery journal has selected/finished the candidate.
     */
    internal suspend fun restoreHistoryByOwner(preview:RecoveryPreview,expectedBaseline:String,
        prepareCandidate:suspend (ForgeMindDatabase)->Unit):String=withContext(Dispatchers.IO){recovery.withLock {
        val id="owner-history-"+UUID.randomUUID()
        withOwnerConfiguration(id){config->
            var result:String?=null
            val wasBlocked=state.value.phase==StoragePhase.BLOCKED
            check(state.value.ownerHistoryRepairable)
            val replace:suspend ()->Unit={
                check(state.value.ownerHistoryRepairable);config?.ensureCanStart()
                if(wasBlocked)quiesceHistorySyncOwner()
                check(selection.rawFingerprint()==preview.selectionFingerprint && ArchivePreviewReader.hash(preview.file)==preview.digest)
                val database=db();check(ownerBaseline(database)==expectedBaseline){"Current history changed after owner review"}
                val scheduleGate=features().historySyncScheduleGate;scheduleGate.freeze(id)
                try{scheduleGate.owned(id) {
                    check(ownerBaseline(database)==expectedBaseline){"Current history changed after owner review"}
                    val original=selection.read()
                    gate.block(original.active,StorageProblem.OWNER_RESTORE);onBlocked()
                    withContext(ownerRestoreOpen.asContextElement(true)) {
                        quiescedData()
                        check(ownerBaseline(database)==expectedBaseline){"Current history changed while entering owner recovery; original kept"}
                        database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use{
                            check(it.moveToFirst() && it.getInt(0)==0){"Source database has an active writer"}}
                        result=restoreLocked(preview,null,config,selection.database(original.active),prepareCandidate)
                    }
                }}finally{scheduleGate.release(id)}
            }
            if(wasBlocked)allowHistorySyncOpen{replace()}else ownerMaintenance{replace()}
            checkNotNull(result)
        }
    }}
    private suspend fun stage(input: InputStream): RecoveryPreview {
        check(privateRoot.isDirectory || privateRoot.mkdirs())
        val file = File(privateRoot, "input-${UUID.randomUUID()}.zip")
        val scope = currentCoroutineContext()
        try {
            FileOutputStream(file).use { out ->
                val buffer = ByteArray(65_536); var bytes = 0L
                while (true) { scope.ensureActive(); val count = input.read(buffer); if (count < 0) break
                    bytes += count; require(bytes <= ArchivePreviewReader.MAX_COMPRESSED); out.write(buffer,0,count) }
                out.fd.sync()
            }
            val inspection = file.inputStream().use { ArchivePreviewReader.inspectSummary(it) { scope.ensureActive() } }
            require(inspection.integrityVerified) { "Recovery requires a verified archive" }
            return RecoveryPreview(file, ArchivePreviewReader.hash(file), selection.rawFingerprint(),
                inspection.sessions, inspection.messages,
                inspection.missingAttachments + inspection.missingKnowledgeSources)
        } catch (failure: Throwable) { file.delete(); throw failure }
    }
    suspend fun restore(preview: RecoveryPreview,configuration:ConfigurationPreview?=null): String = withContext(Dispatchers.IO) { recovery.withLock {withConfiguration{config->
        restoreLocked(preview,configuration,config)
    }}}
    private suspend fun restoreLocked(preview:RecoveryPreview,configuration:ConfigurationPreview?,config:DatabaseConfigurationRecovery?,
        ownerSource:File?=null,prepareOwnerCandidate:(suspend (ForgeMindDatabase)->Unit)?=null):String {
        require((ownerSource==null)==(prepareOwnerCandidate==null))
        if(configuration!=null)requireNotNull(config)
        config?.ensureCanStart()
        check(state.value.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)){"Finish settings recovery before database recovery"}
        check(state.value.phase == StoragePhase.BLOCKED) { "Recovery is available only when chat storage is blocked" }
        check(ArchivePreviewReader.hash(preview.file) == preview.digest)
        check(selection.rawFingerprint() == preview.selectionFingerprint) { "Database selection changed after preview" }
        val original = runCatching { selection.read() }.getOrNull()
        val source = original?.active ?: state.value.database.takeIf(DatabaseSelectionFiles::validName) ?: DatabaseSelectionFiles.DEFAULT
        val queue = quiescedData()
        val coroutine = currentCoroutineContext()
        val inspection = preview.file.inputStream().use { ArchivePreviewReader.inspectSummary(it) { coroutine.ensureActive() } }
        check(inspection.integrityVerified)
        val attempt=attempts.create(preview.file,preview.digest,source,original,preview.selectionFingerprint,
            queue,features().recoveryState()){coroutine.ensureActive()}
        var companion:RecoveryConfigurationCompanion?=null
        return try{attempts.lease(attempt.id).use {
            closeDatabase()
            if(ownerSource!=null) {
                val target=selection.database(attempt.target);check(!target.exists() && target.createNewFile())
                check(!File(ownerSource.path+"-wal").let{it.exists() && it.length()!=0L})
                val originalDigest=HistorySyncHashes.file(ownerSource){coroutine.ensureActive()}
                FileOutputStream(target).use{out->ownerSource.inputStream().use{input->val buffer=ByteArray(65536)
                    while(true){coroutine.ensureActive();val n=input.read(buffer);if(n<0)break;out.write(buffer,0,n)}};out.fd.sync()}
                check(HistorySyncHashes.file(target){coroutine.ensureActive()}==originalDigest &&
                    HistorySyncHashes.file(ownerSource){coroutine.ensureActive()}==originalDigest)
                check(!File(ownerSource.path+"-wal").let{it.exists() && it.length()!=0L})
                syncDirectory(databaseRoot)
            }
            val recovered = ForgeMindDatabase.build(context,attempt.target,factory(attempt.target,ownRecovery=true))
            try {
                if(prepareOwnerCandidate!=null)prepareOwnerCandidate(recovered)
                else attempts.file(attempt.id,"input.zip").inputStream().use { ChatArchiveManager(recovered,File(context.filesDir,"chat_files"))
                    .importFullZip(it,expectedDigest=attempt.archiveSha256) }
                if(configuration!=null) {
                    val plan=if(original!=null)selection.planRestored(attempt.target,original.revision,preview.selectionFingerprint)
                        else selection.planRepairRestored(attempt.target,preview.selectionFingerprint)
                    companion=requireNotNull(config).stage(configuration,plan,recovered)
                }
                recovered.openHelper.writableDatabase.query("PRAGMA quick_check(1)").use {check(it.moveToFirst() && it.getString(0)=="ok")}
                recovered.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use {check(!it.moveToFirst())}
                recovered.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use {check(it.moveToFirst() && it.getInt(0)==0)}
            } finally {recovered.close()}
            FileOutputStream(selection.database(attempt.target),true).use{it.fd.sync()};syncDirectory(databaseRoot)
            val receipt=archives.prepare(source,attempt.target,original?.revision?:-1,
                attempts.file(attempt.id,"previous-feature-state.json").readText()){coroutine.ensureActive()}
            archives.saveQueuedInputs(receipt.id,queue);preserved=receipt
            val captured=original?.let{archives.attachSnapshots(receipt.id,snapshots,RecoveryDatabaseScope(it.active,it.revision)){coroutine.ensureActive()}}?:emptyList()
            val ready=if(companion==null)attempts.prepared(attempt,receipt.id,captured){coroutine.ensureActive()}
                else attempts.preparedWithConfiguration(attempt,receipt.id,captured,requireNotNull(companion)){coroutine.ensureActive()}
            publishAttempt(ready,config)
            receipt.id
        }}finally{companion?.let{config?.releaseIfUnselected(it)}}
    }
    private fun sourceMatches(record:RecoveryAttemptRecord):Boolean = selection.rawFingerprint()==record.sourceFingerprint &&
        runCatching{selection.read()}.getOrNull()==record.source
    private suspend fun inspectAttempt(record:RecoveryAttemptRecord):ArchiveInspectionSummary {
        val coroutine=currentCoroutineContext();attempts.verifyPrepared(record){coroutine.ensureActive()}
        return attempts.file(record.id,"input.zip").inputStream().use{ArchivePreviewReader.inspectSummary(it){coroutine.ensureActive()}}
            .also{summary->check(summary.integrityVerified);summary.schedules.forEach{Math.addExact(it.revision,1)}}
    }
    private suspend fun finishSelectedAttempt(record:RecoveryAttemptRecord,selected:DatabaseChoice,config:DatabaseConfigurationRecovery?=null,startup:Boolean=false) {
        check(record.matchesSelected(selected) && selection.read()==selected)
        val binding=RecoveryStorageBinding(record.target,selected.revision,record.id)
        if(record.phase==RecoveryAttemptPhase.COMPLETED) {
            check(features().recoveryBinding()==binding){"The recovered database and settings do not match"}
            attempts.repairCompletion(record);return
        }
        if(record.configuration!=null)requireNotNull(config)
        config?.verify(record)
        val inspection=inspectAttempt(record)
        val receipt=archives.read(requireNotNull(record.forensicId))
        check(receipt.original==record.original && receipt.restored==record.target && receipt.previousRevision==(record.source?.revision?:-1))
        // A failed routing directory barrier is retried before any post-selection preferences change.
        syncDirectory(stateRoot);check(selection.read()==selected)
        val current=if(record.phase==RecoveryAttemptPhase.PREPARED)attempts.selected(record) else record
        check(current.phase==RecoveryAttemptPhase.SELECTED)
        withContext(NonCancellable) {
            check(selection.read()==selected)
            config?.resume(current){inspectAttempt(current);Unit}
            features().recoverSchedules(inspection.schedules,context.getString(R.string.storage_recovered_schedule_status),binding)
            check(features().recoveryBinding()==binding)
            check(selection.read()==selected)
            val scope=current.source?.let{RecoveryDatabaseScope(it.active,it.revision)}
            finishEpisode(scope,current.captures,receipt.id)
            runCatching{archives.retire(receipt,selected)}.onSuccess{preserved=it}
            val completed=attempts.completed(current)
            if(startup)config?.releaseAfterStartup(completed)
        }
    }
    private suspend fun publishAttempt(record:RecoveryAttemptRecord,config:DatabaseConfigurationRecovery?) {
        if(record.configuration!=null)requireNotNull(config)
        RecoveryAttemptCommit(selection).publish(record,verify={config?.verify(record);inspectAttempt(record)},
            onSelected={gate.switched(record.target)},finish={finishSelectedAttempt(record,it,config)})
    }
    suspend fun previewAttempt(token:RecoveryArtifactToken):RecoveryAttemptPreview=withContext(Dispatchers.IO) {recovery.withLock {withConfiguration{config->
        check(state.value.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)){"Finish settings recovery before database recovery"}
        check(state.value.phase==StoragePhase.BLOCKED && token.kind==RecoveryArtifactKind.RECOVERY_DATABASE)
        check(artifacts.current(token).canResume)
        val id=requireNotNull(RecoveryAttemptFiles.targetId(token.id));val record=attempts.read(id)
        attempts.lease(id).use {
            if(runCatching{selection.read().active==record.target}.getOrDefault(false)){preserveVolatile(quiescedData());closeDatabase()}
            val fingerprint=selection.rawFingerprint();val selected=runCatching{selection.read()}.getOrNull()
            check(sourceMatches(record) || selected?.let{record.matchesSelected(it)}==true)
            if(record.configuration!=null)requireNotNull(config)
            config?.verify(record)
            val inspection=inspectAttempt(record)
            check(selection.rawFingerprint()==fingerprint)
            RecoveryAttemptPreview(token,attempts.fingerprint(id),fingerprint,record.target,inspection.sessions,inspection.messages,
                inspection.missingAttachments+inspection.missingKnowledgeSources)
        }
    }} }
    suspend fun resumeAttempt(preview:RecoveryAttemptPreview):String=withContext(Dispatchers.IO) {recovery.withLock {withConfiguration{config->
        check(state.value.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)){"Finish settings recovery before database recovery"}
        check(state.value.phase==StoragePhase.BLOCKED)
        check(artifacts.current(preview.token).canResume && selection.rawFingerprint()==preview.selectionFingerprint)
        val id=requireNotNull(RecoveryAttemptFiles.targetId(preview.database))
        check(attempts.fingerprint(id)==preview.journalFingerprint)
        attempts.lease(id).use {
            preserveVolatile(quiescedData());closeDatabase()
            val record=attempts.read(id);publishAttempt(record,config);requireNotNull(record.forensicId)
        }
    }} }
    suspend fun exportOriginal(output: OutputStream) = withContext(Dispatchers.IO) { recovery.withLock {
        check(state.value.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)){"Finish settings recovery before database recovery"}
        check(state.value.phase != StoragePhase.READY)
        val scope = currentCoroutineContext()
        val existing = preserved ?: run {
            val original = runCatching { selection.read() }.getOrNull()
            val source = original?.active ?: state.value.database.takeIf(DatabaseSelectionFiles::validName) ?: DatabaseSelectionFiles.DEFAULT
            val queue = quiescedData(); closeDatabase()
            archives.prepare(source,"forgemind-recovered-${UUID.randomUUID()}.db",original?.revision ?: -1,features().recoveryState()) { scope.ensureActive() }
                .also { receipt->
                    archives.saveQueuedInputs(receipt.id,queue)
                    original?.let{archives.attachSnapshots(receipt.id,snapshots,RecoveryDatabaseScope(it.active,it.revision)){scope.ensureActive()}}
                    preserved = receipt
                }
        }
        archives.export(existing,output) { scope.ensureActive() }
    } }
    companion object {
        fun syncDirectory(directory: File) {
            check(directory.isDirectory)
            val fd = Os.open(directory.absolutePath,OsConstants.O_RDONLY,0)
            try { Os.fsync(fd) } finally { Os.close(fd) }
        }
    }
}
