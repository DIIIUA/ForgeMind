package com.forgemind.app.data.memory

import android.content.Context
import ai.onnxruntime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.math.tanh

/** All text/vector computation stays on-device. Download only fetches fixed public model files. */
class LocalSemanticSearch(context: Context) : SemanticEmbedder {
    override val embeddingModelId get()=MODEL_ID
    override val embeddingsReady get()=ready.value
    val modelDirectory = File(context.noBackupFilesDir, "semantic-model-v1")
    private val cacheDirectory = File(context.cacheDir, "semantic-vectors-v1")
    val status = MutableStateFlow(if(filesPresent()) "Модель готова к локальному поиску" else "Модель поиска не загружена")
    val busy = MutableStateFlow(false)
    val ready = MutableStateFlow(filesPresent())
    private val lock = Mutex()
    private var verified = false
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleUnloadJob: Job? = null
    private val removalListeners = CopyOnWriteArrayList<suspend () -> Unit>()
    fun addOnModelRemovedListener(listener: suspend () -> Unit) {
        removalListeners.add(listener)
    }
    private class LoadedRuntime(
        val environment: OrtEnvironment,
        val session: OrtSession,
        val tokenizer: WordPieceTokenizer,
        val dense: DenseProjection
    ) : AutoCloseable {
        override fun close() {
            runCatching { session.close() }
        }
    }
    private var cachedRuntime: LoadedRuntime? = null
    private val client = OkHttpClient.Builder().addNetworkInterceptor(com.forgemind.app.llm.HttpsRedirectPolicy)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private fun filesPresent() = MODEL_FILES.all { File(modelDirectory, it.name).length() == it.bytes }
    private fun closeCachedRuntimeLocked() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        cachedRuntime?.close()
        cachedRuntime = null
    }
    private fun scheduleIdleUnloadLocked() {
        idleUnloadJob?.cancel()
        idleUnloadJob = idleScope.launch {
            delay(IDLE_UNLOAD_MS)
            lock.withLock { closeCachedRuntimeLocked() }
        }
    }
    /** Releases the cached ONNX session, tokenizer and dense weights (e.g. on memory pressure). */
    fun releaseRuntime() {
        idleScope.launch {
            lock.withLock { closeCachedRuntimeLocked() }
        }
    }
    private suspend fun sha(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
    private suspend fun <T> executeCancellable(call: okhttp3.Call, block: (okhttp3.Response) -> T): T {
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use(block)
        } finally {
            handle?.dispose()
        }
    }
    suspend fun download() = withContext(Dispatchers.IO) { lock.withLock {
        closeCachedRuntimeLocked()
        busy.value = true
        try {
            modelDirectory.mkdirs()
            MODEL_FILES.forEach { spec ->
                ensureActive()
                val destination = File(modelDirectory, spec.name)
                if (destination.length() != spec.bytes || sha(destination) != spec.sha256) {
                    val part = File(modelDirectory, spec.name + ".part")
                    try {
                        val call = client.newCall(Request.Builder().url(spec.url).build())
                        status.value = "Загрузка ${spec.name}: 0%"
                        executeCancellable(call) { response ->
                            check(response.isSuccessful) { "HTTP ${response.code} при загрузке модели" }
                            val body = response.body ?: error("Пустой ответ при загрузке модели")
                            body.byteStream().use { input -> part.outputStream().use { output ->
                                val buffer = ByteArray(65536); var size = 0L
                                var lastStatusNs = 0L
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buffer); if (n < 0) break
                                    size += n; check(size <= spec.bytes) { "Неожиданный размер модели" }
                                    output.write(buffer, 0, n)
                                    val nowNs = System.nanoTime()
                                    if (nowNs - lastStatusNs >= STATUS_THROTTLE_NS || size == spec.bytes) {
                                        lastStatusNs = nowNs
                                        status.value = "Загрузка ${spec.name}: ${size * 100 / spec.bytes}%"
                                    }
                                }
                            } }
                        }
                        check(part.length() == spec.bytes && sha(part) == spec.sha256) { "Проверка модели не пройдена. Повторите загрузку" }
                        java.nio.file.Files.move(part.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    } finally { part.delete() }
                }
            }
            verified = true; ready.value = true; status.value = "Модель готова. Поиск работает локально"
        } catch (cancel: CancellationException) { status.value = "Загрузка отменена"; throw cancel }
        catch (td: ThreadDeath) { throw td }
        catch (error: Throwable) {
            val msg = error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName
            status.value = msg
            throw if (error is Exception) error else IllegalStateException("Ошибка загрузки локальной модели: $msg", error)
        }
        finally { busy.value = false; ready.value = filesPresent() }
    } }
    suspend fun remove() = withContext(Dispatchers.IO) { lock.withLock {
        closeCachedRuntimeLocked()
        // Only the owned, fixed-name model files and vector cache are removed.
        MODEL_FILES.forEach { File(modelDirectory,it.name).delete(); File(modelDirectory,it.name + ".part").delete() }
        cacheDirectory.listFiles()?.filter { it.name.matches(Regex("[a-f0-9]{64}\\.json")) }?.forEach { it.delete() }
        verified = false; ready.value = false; status.value = "Модель поиска удалена; записи памяти сохранены"
        removalListeners.forEach { listener -> runCatching { listener() } }
    } }
    suspend fun rank(query: String, documents: List<SemanticDocument>): List<SemanticHit> = withContext(Dispatchers.Default) { lock.withLock {
        require(query.isNotBlank() && query.length <= 8000) { "Запрос: 1–8000 символов" }
        check(filesPresent()) { "Скачайте модель: меню чата → Память → Скачать модель поиска" }
        require(documents.map { it.id }.distinct().size == documents.size)
        if (documents.isEmpty()) return@withLock emptyList()
        busy.value = true
        try {
            if (!verified) {
                status.value = "Проверка файлов модели"
                check(MODEL_FILES.all { sha(File(modelDirectory,it.name)) == it.sha256 }) { "Файлы модели повреждены. Удалите модель и скачайте заново" }
                verified = true
            }
            withContext(Dispatchers.IO) { cacheDirectory.mkdirs() }
            val runtime = runtimeLocked()
            val q = vectorLocked(runtime,query)
            val hits = documents.mapIndexed { index, document ->
                ensureActive(); status.value = "Поиск по смыслу: ${index + 1}/${documents.size}"
                SemanticHit(document.id, SemanticMath.score(q,vectorLocked(runtime,document.text)))
            }.sortedWith(compareByDescending<SemanticHit> { it.score }.thenBy { it.id })
            // A disposable, content-addressed cache. Edits never reuse a stale vector.
            withContext(Dispatchers.IO) {
                runCatching {
                    cacheDirectory.listFiles()?.filter { it.name.matches(Regex("[a-f0-9]{64}\\.json")) }?.sortedByDescending { it.lastModified() }?.drop(1024)?.forEach { it.delete() }
                }
            }
            scheduleIdleUnloadLocked()
            status.value = "Поиск завершён: ${documents.size} записей"
            hits
        } catch (cancel: CancellationException) { status.value = "Поиск отменён"; throw cancel }
        catch (td: ThreadDeath) { throw td }
        catch (error: Throwable) {
            closeCachedRuntimeLocked()
            val msg = error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName
            status.value = msg
            throw if (error is Exception) error else IllegalStateException("Ошибка локального семантического поиска: $msg", error)
        }
        finally { busy.value = false; ready.value = filesPresent() }
    } }

    private suspend fun runtimeLocked(): LoadedRuntime = cachedRuntime ?: withContext(Dispatchers.IO) {
                status.value = "Загрузка модели поиска в память..."
                val tokenizer = WordPieceTokenizer(File(modelDirectory, "vocab.txt").readLines())
                val dense = DenseProjection(File(modelDirectory, "dense.safetensors").readBytes())
                val environment = OrtEnvironment.getEnvironment()
                val session = OrtSession.SessionOptions().use { options ->
                    options.setIntraOpNumThreads(2)
                    options.setInterOpNumThreads(1)
                    environment.createSession(File(modelDirectory, "encoder.onnx").absolutePath, options)
                }
                LoadedRuntime(environment, session, tokenizer, dense).also { cachedRuntime = it }
            }

    private suspend fun vectorLocked(runtime:LoadedRuntime,text:String,cache:Boolean=true):List<FloatArray> {
            val environment = runtime.environment
            val session = runtime.session
            val tokenizer = runtime.tokenizer
            val dense = runtime.dense

                val key = MessageDigest.getInstance("SHA-256").digest((MODEL_ID + "\n" + text).toByteArray()).joinToString("") { "%02x".format(it) }
                val file = File(cacheDirectory,"$key.json")
                val cached = if(!cache) null else withContext(Dispatchers.IO) {
                    runCatching { Json.decodeFromString<List<List<Float>>>(file.readText()).map { it.toFloatArray() } }.getOrNull()
                }
                if (cached != null && cached.isNotEmpty() && cached.all { it.size == 512 && it.all(Float::isFinite) }) return cached
                val result = tokenizer.chunks(text).map { ids ->
                    currentCoroutineContext().ensureActive()
                    val shape = longArrayOf(1,ids.size.toLong())
                    OnnxTensor.createTensor(environment,LongBuffer.wrap(ids),shape).use { input ->
                        OnnxTensor.createTensor(environment,LongBuffer.wrap(LongArray(ids.size) { 1L }),shape).use { mask ->
                            session.run(mapOf("input_ids" to input,"attention_mask" to mask)).use { output ->
                                @Suppress("UNCHECKED_CAST")
                                val hidden = (output[0].value as Array<Array<FloatArray>>)[0]
                                check(hidden.size == ids.size && hidden[0].size == 768)
                                val mean = FloatArray(768) { col -> hidden.sumOf { it[col].toDouble() }.toFloat() / hidden.size }
                                SemanticMath.normalize(dense.project(mean))
                            }
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (cache) withContext(Dispatchers.IO) {
                    runCatching { file.writeText(Json.encodeToString(result.map { it.toList() })) }
                }
                return result
            }

    /** One fragment per lock acquisition: a foreground query never waits for the whole corpus. */
    override suspend fun embed(text:String):List<FloatArray> = withContext(Dispatchers.Default) {lock.withLock {
        require(text.length<=8000)
        check(filesPresent()) {"Download the local search model first"}
        busy.value=true
        val wasUnloaded = cachedRuntime == null
        try {
            if(!verified) {
                check(MODEL_FILES.all {sha(File(modelDirectory,it.name))==it.sha256}) {"Search model integrity check failed"}
                verified=true
            }
            // The history index persists its own vectors; do not duplicate its corpus in the 1024-file note cache.
            val result=vectorLocked(runtimeLocked(),text,cache=false)
            scheduleIdleUnloadLocked()
            if (wasUnloaded) status.value = "Модель готова к локальному поиску"
            result
        } catch(cancelled:CancellationException) {throw cancelled}
        catch(td:ThreadDeath) {throw td}
        catch(error:Throwable) {
            closeCachedRuntimeLocked()
            val msg = error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName
            status.value = msg
            throw if (error is Exception) error else IllegalStateException("Local semantic embed error: $msg", error)
        }
        finally {busy.value=false;ready.value=filesPresent()}
    }}

    private class DenseProjection(bytes: ByteArray) {
        private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        private val headerLength = buffer.long.toInt()
        private val metadata = Json.parseToJsonElement(String(bytes,8,headerLength,Charsets.UTF_8)).jsonObject
        private fun tensor(name: String, size: Int): FloatArray {
            val tensor = metadata.getValue(name).jsonObject
            check(tensor["dtype"]!!.jsonPrimitive.content == "F32")
            val offsets = tensor["data_offsets"]!!.jsonArray
            val start = offsets[0].jsonPrimitive.int
            check(offsets[1].jsonPrimitive.int - start == size * 4)
            buffer.position(8 + headerLength + start)
            return FloatArray(size) { buffer.float }
        }
        private val bias = tensor("linear.bias",512)
        private val weight = tensor("linear.weight",512 * 768)
        fun project(input: FloatArray): FloatArray = FloatArray(512) { row ->
            var sum = bias[row]
            for (col in 0 until 768) sum += weight[row * 768 + col] * input[col]
            tanh(sum)
        }
    }
    data class ModelFile(val name: String,val url: String,val bytes: Long,val sha256: String)
    companion object {
        private const val IDLE_UNLOAD_MS = 5 * 60_000L
        private const val STATUS_THROTTLE_NS = 150_000_000L
        const val MODEL_ID = "distiluse-multilingual-v2-bfe45d0-u8u8-mean-dense-tanh512-wordpiece128-v2"
        val MODEL_FILES = listOf(
            ModelFile("encoder.onnx","https://huggingface.co/sentence-transformers/distiluse-base-multilingual-cased-v2/resolve/bfe45d0732ca50787611c0fe107ba278c7f3f889/onnx/model_quint8_avx2.onnx",135377779L,"6a5852e0da9ca0e4532274b6c5eed71f9938fa8ff15e8345c6873a1969093f80"),
            ModelFile("vocab.txt","https://huggingface.co/sentence-transformers/distiluse-base-multilingual-cased-v2/resolve/bfe45d0732ca50787611c0fe107ba278c7f3f889/vocab.txt",995526L,"fe0fda7c425b48c516fc8f160d594c8022a0808447475c1a7c6d6479763f310c"),
            ModelFile("dense.safetensors","https://huggingface.co/sentence-transformers/distiluse-base-multilingual-cased-v2/resolve/bfe45d0732ca50787611c0fe107ba278c7f3f889/2_Dense/model.safetensors",1575104L,"0a21b1ce908e772ebf09f93c20ca09524c32706e9918d9c0169a3f0663b191ed")
        )
    }
}
