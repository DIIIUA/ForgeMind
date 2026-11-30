package com.forgemind.app

import com.forgemind.app.data.archive.ArchivePreviewReader
import com.forgemind.app.data.backup.*
import kotlinx.coroutines.*
import okhttp3.Credentials
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class WebDavBackupTests {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val bytes = "synthetic archive bytes 🚀".repeat(100).toByteArray()
    private val name = "forgemind-test-unique.zip"
    private val transport get() = WebDavBackupTransport(allowLoopbackHttpForTests = true)
    private val config get() = WebDavBackupConfig(directoryUrl = server.url("/dav/test folder/").toString(), username = "synthetic-user")
    private fun body(bytes: ByteArray = this.bytes) = MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
    private fun file() = folder.newFile().apply { writeBytes(bytes) }
    @Before fun start() { server = MockWebServer().apply { start() } }
    @After fun stop() { server.shutdown() }

    @Test fun uploadVerifiesTemporaryAndFinalBytesAndNeverOverwrites() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201)); server.enqueue(body())
        server.enqueue(MockResponse().setResponseCode(201)); server.enqueue(body())
        val archive = file()
        assertEquals(ArchivePreviewReader.hash(archive), transport.upload(config, "synthetic-password", archive, name))
        val requests = List(4) { requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
        assertEquals(listOf("PUT", "GET", "MOVE", "GET"), requests.map { it.method })
        assertEquals("*", requests[0].getHeader("If-None-Match"))
        assertTrue(requests[0].path!!.endsWith("$name.part"))
        assertEquals("F", requests[2].getHeader("Overwrite"))
        assertEquals(server.url("/dav/test%20folder/$name").toString(), requests[2].getHeader("Destination"))
        requests.forEach { assertEquals(Credentials.basic("synthetic-user", "synthetic-password"), it.getHeader("Authorization")) }
    }

    @Test fun badTemporaryCopyIsNeverPublished() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201)); server.enqueue(body("corrupted".toByteArray()))
        assertTrue(runCatching { transport.upload(config, "synthetic-password", file(), name) }.isFailure)
        assertEquals(2, server.requestCount)
    }

    @Test fun truncatedFinalCopyDoesNotCountAsSuccess() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201)); server.enqueue(body())
        server.enqueue(MockResponse().setResponseCode(201)); server.enqueue(body(bytes.copyOf(bytes.size - 1)))
        assertTrue(runCatching { transport.upload(config, "synthetic-password", file(), name) }.isFailure)
        assertEquals(4, server.requestCount)
    }

    @Test fun remoteConflictIsReportedWithoutReplacingOrDeletingAnything() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201)); server.enqueue(body())
        server.enqueue(MockResponse().setResponseCode(412))
        val failure = runCatching { transport.upload(config, "synthetic-password", file(), name) }.exceptionOrNull()
        assertTrue(failure is WebDavFailure && failure.statusCode == 412)
        assertEquals(3, server.requestCount)
    }

    @Test fun redirectsCannotForwardCredentialsToAnotherServer() = runBlocking {
        val other = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/steal")))
            assertTrue(runCatching { transport.upload(config, "synthetic-password", file(), name) }.isFailure)
            assertEquals(0, other.requestCount)
        } finally { other.shutdown() }
    }

    @Test fun cancellationClosesAnUnresponsiveNetworkCall() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val task = launch { transport.upload(config, "synthetic-password", file(), name) }
        withContext(Dispatchers.IO) { check(server.takeRequest(2, TimeUnit.SECONDS) != null) }
        withTimeout(3000) { task.cancelAndJoin() }
        assertTrue(task.isCancelled)
    }

    @Test fun productionConfigRequiresHttpsAndSeparateCredentials() {
        for(url in listOf("http://example.test/dav", "https://user:password@example.test/dav", "https://example.test/dav?token=abc", "https://example.test/dav#frag")) {
            assertThrows(IllegalArgumentException::class.java) { WebDavBackupConfig(directoryUrl = url).validate() }
        }
        WebDavBackupConfig(directoryUrl = "https://example.test/dav").validate()
        WebDavBackupConfig().validate()
        assertThrows(IllegalArgumentException::class.java) { WebDavBackupConfig(enabled = true).validate() }
        assertThrows(IllegalArgumentException::class.java) { WebDavBackupConfig(intervalHours = 0).validate() }
    }

    @Test fun successfulDownloadIsVerifiedBeforeRestore() = runBlocking {
        val original = file()
        val status = WebDavBackupStatus(remoteFile = name, sha256 = ArchivePreviewReader.hash(original), bytes = bytes.size.toLong(), targetKey = config.targetKey())
        server.enqueue(body())
        val target = folder.newFile()
        transport.download(config, "synthetic-password", status, target)
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun oldTargetOrChangedRemoteContentIsRejected() = runBlocking {
        val original = file()
        val status = WebDavBackupStatus(remoteFile = name, sha256 = ArchivePreviewReader.hash(original), bytes = bytes.size.toLong(), targetKey = "different")
        assertTrue(runCatching { transport.download(config, "synthetic-password", status, folder.newFile()) }.isFailure)
        assertEquals(0, server.requestCount)
        server.enqueue(body("wrong".toByteArray()))
        assertTrue(runCatching { transport.download(config, "synthetic-password", status.copy(targetKey = config.targetKey()), folder.newFile()) }.isFailure)
    }

    @Test fun retryPolicyDistinguishesCredentialsAndTransientErrors() {
        assertFalse(WebDavFailure("PUT", 401).retryable)
        assertFalse(WebDavFailure("MOVE", 412).retryable)
        assertTrue(WebDavFailure("GET", 429).retryable)
        assertTrue(WebDavFailure("PUT", 503).retryable)
    }

    @Test fun pathTraversalCannotSelectAnotherRemoteFile() = runBlocking {
        assertTrue(runCatching { transport.upload(config, "synthetic-password", file(), "../victim.zip") }.isFailure)
        assertEquals(0, server.requestCount)
    }
}
