package com.forgemind.app.voice.realtime

import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.data.model.ToolActionTarget
import com.forgemind.app.data.model.ToolActionTargetTrace
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class VoiceApplicationJob(val id: String, val ownerChatId: String, val targetChatId: String,
    val tool: String, val status: String = "queued", val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt, val resultAvailable: Boolean = false, val historyRecorded: Boolean = false,
    val actorProvider: String = "", val actorModel: String = "", val actionTarget: ToolActionTarget? = null,
    val publishHistory: Boolean = false)

/** Full results stay in app-private storage. Recovery marks interrupted work, never replays it. */
class VoiceApplicationJobs(private val scope: CoroutineScope, private val directory: File,
    parallelism: Int = 4, private val fileFactory: (File) -> VoiceTranscriptJournalFile = { AtomicTranscriptFile(it) }) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val permits = Semaphore(parallelism.coerceAtLeast(1))
    private val active = ConcurrentHashMap<String, Job>()
    private val targets = ConcurrentHashMap<String, ToolActionTargetTrace>()
    private val _state = MutableStateFlow<Map<String, VoiceApplicationJob>>(emptyMap())
    val state = _state.asStateFlow()
    init {
        directory.mkdirs()
        directory.listFiles().orEmpty().filter { it.name.endsWith(".meta") }.forEach { file ->
            runCatching { json.decodeFromString<VoiceApplicationJob>(fileFactory(file).read().toString(Charsets.UTF_8)) }
                .getOrNull()?.let { old -> put(if(old.status in TERMINAL) old else old.copy(status="interrupted")) }
        }
    }
    private fun file(id: String, suffix: String): VoiceTranscriptJournalFile {
        require(id.matches(Regex("[a-zA-Z0-9-]+")))
        return fileFactory(File(directory,"$id.$suffix"))
    }
    @Synchronized private fun put(record: VoiceApplicationJob) {
        file(record.id,"meta").write(json.encodeToString(record).toByteArray())
        val rows = LinkedHashMap(_state.value)
        rows[record.id] = record
        rows.values.filter { it.status in TERMINAL }.sortedBy { it.updatedAt }
            .take((rows.size-512).coerceAtLeast(0)).forEach { rows.remove(it.id) }
        _state.value = rows
    }
    fun status(id: String): VoiceApplicationJob? = _state.value[id] ?: runCatching {
        json.decodeFromString<VoiceApplicationJob>(file(id,"meta").read().toString(Charsets.UTF_8))
    }.getOrNull()
    fun result(id: String): ToolRunOutput? = status(id)?.takeIf { it.resultAvailable }?.let {
        json.decodeFromString<ToolRunOutput>(file(id,"result").read().toString(Charsets.UTF_8))
    }
    @Synchronized fun update(id: String, status: String) {
        this.status(id)?.takeUnless { it.status in TERMINAL }?.let {
            put(it.copy(status=status,updatedAt=System.currentTimeMillis()))
        }
    }
    @Synchronized fun historyRecorded(id: String) { status(id)?.let { put(it.copy(historyRecorded=true)) } }
    internal fun observeTarget(id: String, target: ToolActionTarget?) {
        targets.computeIfAbsent(id){ToolActionTargetTrace()}.register().invoke(target)
    }
    fun start(ownerChatId: String, targetChatId: String, tool: String,
        actorProvider: String = "", actorModel: String = "",
        publishHistory: Boolean = false,
        action: suspend (String) -> ToolRunOutput): VoiceApplicationJob {
        val record = VoiceApplicationJob(UUID.randomUUID().toString(),ownerChatId,targetChatId,tool,actorProvider=actorProvider,actorModel=actorModel,publishHistory=publishHistory)
        put(record)
        val job = scope.launch(start=CoroutineStart.LAZY) {
            try {
                val output = permits.withPermit { update(record.id,"running"); action(record.id) }
                file(record.id,"result").write(json.encodeToString(output).toByteArray())
                put(record.copy(status=if(output.isError) "failed" else "completed",
                    resultAvailable=true,updatedAt=System.currentTimeMillis(),actionTarget=targets[record.id]?.result()))
            } catch(cancelled: CancellationException) {
                update(record.id,"cancelled"); throw cancelled
            } catch(_: Exception) { update(record.id,"failed") }
        }
        active[record.id] = job
        job.invokeOnCompletion { failure ->
            active.remove(record.id,job)
            targets.remove(record.id)
            if(failure != null) runCatching { update(record.id,if(failure is CancellationException) "cancelled" else "failed") }
        }
        job.start()
        return record
    }
    fun cancel(id: String): Boolean = active[id]?.let { it.cancel(); true } ?: false
    fun cancelAll() { active.values.forEach { it.cancel() } }
    companion object { val TERMINAL = setOf("completed","failed","cancelled","interrupted") }
}
