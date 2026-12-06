package com.forgemind.app.data.backup

import com.forgemind.app.data.archive.ArchivePreviewReader
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
data class WebDavBackupConfig(
    val directoryUrl: String = "",
    val username: String = "",
    val enabled: Boolean = false,
    val intervalHours: Int = 24,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val revision: Long = 0
) {
    fun validate() {
        require(intervalHours in 1..168) { "Интервал: от 1 до 168 часов" }
        require(!username.contains(':')) { "Имя пользователя не должно содержать двоеточие" }
        if (directoryUrl.isNotBlank()) target() else require(!enabled) { "Укажите папку WebDAV" }
    }

    internal fun target(allowLoopbackHttp: Boolean = false): HttpUrl {
        val url = directoryUrl.trim().toHttpUrlOrNull() ?: error("Укажите HTTPS-адрес папки WebDAV")
        require(url.isHttps || allowLoopbackHttp && url.host in setOf("127.0.0.1", "localhost", "::1")) { "Для WebDAV требуется HTTPS" }
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
            "Логин и пароль задаются отдельно; параметры и фрагмент в адресе не поддерживаются"
        }
        return url.newBuilder().encodedPath(url.encodedPath.trimEnd('/') + "/").build()
    }

    fun targetKey(): String = MessageDigest.getInstance("SHA-256")
        .digest((directoryUrl.trim().trimEnd('/') + "\n" + username).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

@Serializable
enum class BackupPhase { IDLE, QUEUED, BUILDING, UPLOADING, VERIFYING, SUCCEEDED, FAILED, CANCELLED }

@Serializable
data class WebDavBackupStatus(
    val phase: BackupPhase = BackupPhase.IDLE,
    val attemptedAt: Long = 0,
    val lastSuccessAt: Long = 0,
    val remoteFile: String = "",
    val sha256: String = "",
    val bytes: Long = 0,
    val targetKey: String = "",
    val warningCount: Int = 0,
    val error: String = ""
)

class WebDavFailure(val operation: String, val statusCode: Int) : IOException("WebDAV $operation: HTTP $statusCode") {
    val retryable: Boolean get() = statusCode in setOf(408, 425, 429) || statusCode in 500..599
}

/** Unique names, HTTPS, no redirects, no overwrite, and full read-back verification. */
class WebDavBackupTransport internal constructor(
    client: OkHttpClient = OkHttpClient(),
    private val allowLoopbackHttpForTests: Boolean = false
) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS).callTimeout(8, TimeUnit.MINUTES).build()

    private fun url(config: WebDavBackupConfig, filename: String): HttpUrl {
        require(filename.matches(Regex("forgemind-[A-Za-z0-9_-]+\\.zip(?:\\.part)?"))) { "Некорректное имя резервной копии" }
        return config.target(allowLoopbackHttpForTests).newBuilder().addPathSegment(filename).build()
    }

    private fun request(config: WebDavBackupConfig, password: String, url: HttpUrl): Request.Builder =
        Request.Builder().url(url).apply {
            if (config.username.isNotEmpty()) header("Authorization", Credentials.basic(config.username, password, Charsets.UTF_8))
        }

    private suspend fun <T> perform(request: Request, consume: (Response, () -> Boolean) -> T): T = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { resp -> consume(resp) { call.isCanceled() || !continuation.isActive } }
                    if (continuation.isActive) continuation.resume(result)
                } catch (failure: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        })
    }

    private fun requireSuccess(response: Response, operation: String, codes: Set<Int>) {
        if (response.code !in codes) throw WebDavFailure(operation, response.code)
    }

    private suspend fun verify(config: WebDavBackupConfig, password: String, remote: HttpUrl, bytes: Long, expected: String) {
        perform(request(config, password, remote).get().build()) { response, isCancelled ->
            requireSuccess(response, "GET", setOf(200))
            val digest = MessageDigest.getInstance("SHA-256")
            var read = 0L
            val buffer = ByteArray(65_536)
            requireNotNull(response.body).byteStream().use { input ->
                while (true) {
                    if (isCancelled()) throw IOException("Cancelled")
                    val count = input.read(buffer)
                    if (count < 0) break
                    read += count
                    check(read <= bytes) { "Размер копии на сервере отличается" }
                    digest.update(buffer, 0, count)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(read == bytes && actual == expected) { "Контрольная сумма копии на сервере отличается" }
        }
    }

    suspend fun upload(
        config: WebDavBackupConfig, password: String, archive: File, filename: String,
        expectedSha256: String? = null,
        verifying: () -> Unit = {}
    ): String {
        require(archive.isFile && archive.length() in 1..ArchivePreviewReader.MAX_COMPRESSED)
        val destination = url(config, filename)
        val temporary = url(config, "$filename.part")
        val expected = expectedSha256?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: ArchivePreviewReader.hash(archive)
        val length = archive.length()
        perform(request(config, password, temporary).header("If-None-Match", "*")
            .put(archive.asRequestBody("application/zip".toMediaType())).build()) { response, _ ->
            requireSuccess(response, "PUT", setOf(200, 201, 204))
        }
        verifying()
        verify(config, password, temporary, length, expected)
        perform(request(config, password, temporary).header("Destination", destination.toString()).header("Overwrite", "F")
            .method("MOVE", ByteArray(0).toRequestBody()).build()) { response, _ ->
            requireSuccess(response, "MOVE", setOf(201, 204))
        }
        verify(config, password, destination, length, expected)
        return expected
    }

    suspend fun download(config: WebDavBackupConfig, password: String, status: WebDavBackupStatus, target: File) {
        check(status.remoteFile.isNotBlank() && status.targetKey == config.targetKey()) { "Нет проверенной копии для этого сервера" }
        check(status.bytes in 1..ArchivePreviewReader.MAX_COMPRESSED && status.sha256.matches(Regex("[a-f0-9]{64}")))
        perform(request(config, password, url(config, status.remoteFile)).get().build()) { response, isCancelled ->
            requireSuccess(response, "GET", setOf(200))
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            val buffer = ByteArray(65_536)
            target.outputStream().use { output ->
                requireNotNull(response.body).byteStream().use { input ->
                    while (true) {
                        if (isCancelled()) throw IOException("Cancelled")
                        val count = input.read(buffer)
                        if (count < 0) break
                        bytes += count
                        check(bytes <= status.bytes) { "Размер копии на сервере отличается" }
                        digest.update(buffer, 0, count); output.write(buffer, 0, count)
                    }
                }
            }
            check(bytes == status.bytes && digest.digest().joinToString("") { "%02x".format(it) } == status.sha256) {
                "Контрольная сумма загруженной копии отличается"
            }
        }
    }
}
