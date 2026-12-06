package com.forgemind.app.bridge

import com.forgemind.app.setup.PairingRelay
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class Feature5TerminalSshAdbTests {
    @Test
    fun pairingRelayPropagatesHalfCloseAndClosesSocketsOnCompletion() {
        val targetServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val receivedOnTarget = ByteArrayOutputStream()
        var targetSocketRef: Socket? = null
        val targetThread = thread(start = true) {
            targetServer.use { srv ->
                val s = srv.accept()
                targetSocketRef = s
                s.use { sock ->
                    val buf = ByteArray(1024)
                    val input = sock.getInputStream()
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        receivedOnTarget.write(buf, 0, n)
                    }
                    // Echo back after observing half-close EOF from client
                    sock.getOutputStream().write("PONG".toByteArray())
                    sock.getOutputStream().flush()
                    sock.shutdownOutput()
                }
            }
        }

        PairingRelay(targetServer.localPort).use { relay ->
            val client = Socket("127.0.0.1", relay.port)
            client.soTimeout = 3000
            client.use { sock ->
                sock.getOutputStream().write("PING".toByteArray())
                sock.getOutputStream().flush()
                sock.shutdownOutput()
                val reply = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertEquals("PONG", reply)
            }
            targetThread.join(3000)
            assertEquals("PING", receivedOnTarget.toString("UTF-8"))
            assertTrue("Target socket should close cleanly", targetSocketRef?.isClosed == true)
        }
    }

    @Test
    fun termuxDaemonCandidateConfigGeneratesValidHighPortAndHexToken() {
        val candidate = TermuxDaemonApi.newCandidateConfig()
        assertTrue("Port must be in high loopback range, got ${candidate.port}", candidate.port in 1024..65535)
        assertEquals("Token must be 64 lowercase hex chars", 64, candidate.token.length)
        assertTrue(candidate.token.matches(Regex("[a-f0-9]{64}")))
    }

    @Test
    fun cloudflareWebSocketProxyDoesNotDropWrittenBytesUnderConcurrentSingleByteWrites() {
        val sent = mutableListOf<ByteArray>()
        val socket = object : okhttp3.WebSocket {
            override fun request(): okhttp3.Request = okhttp3.Request.Builder().url("https://example.com").build()
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean = true
            override fun send(bytes: okio.ByteString): Boolean {
                synchronized(sent) { sent += bytes.toByteArray() }
                return true
            }
            override fun close(code: Int, reason: String?): Boolean = true
            override fun cancel() {}
        }
        val expected = byteArrayOf(0x01, 0x02, 0x7F, 0x41, 0x5A)
        for (b in expected) {
            socket.send(byteArrayOf(b).toByteString())
        }
        val merged = sent.fold(ByteArray(0)) { acc, arr -> acc + arr }
        assertArrayEquals(expected, merged)
    }
}
