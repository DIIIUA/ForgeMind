package com.forgemind.app

import com.forgemind.app.llm.LlmHttpFactory
import java.io.IOException
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class HttpEndpointSecurityTests {
    @Test fun `public hosts default to HTTPS including names resembling private addresses`() {
        for (host in listOf("api.example.com", "127.evil.example", "10.evil.example", "192.168.evil.example",
            "169.254.evil.example", "172.16.evil.example", "100.64.evil.example", "[2001:db8::1234]", "[fc1::1234]")) {
            assertFalse(host, LlmHttpFactory.isLocalOrPrivateHost(host))
            assertEquals("https://$host/v1", LlmHttpFactory.normalizeBaseUrl("$host/v1", ""))
        }
    }

    @Test fun `local addresses and explicitly configured HTTP endpoints remain usable`() {
        for (host in listOf("localhost:8020", "127.0.0.1:1234", "192.168.1.4:11434", "10.1.2.3",
            "172.31.2.3", "100.64.1.2", "169.254.1.2", "desktop-pc:8020", "server.local", "[::1]:8020", "[fd00::1]")) {
            assertTrue(host, LlmHttpFactory.isLocalOrPrivateHost(host))
            assertEquals("http://$host/v1", LlmHttpFactory.normalizeBaseUrl("$host/v1", ""))
        }
        assertEquals("http://api.example.com/v1", LlmHttpFactory.normalizeBaseUrl("http://api.example.com/v1", ""))
        assertEquals("https://192.168.1.4/v1", LlmHttpFactory.normalizeBaseUrl("https://192.168.1.4/v1", ""))
    }

    @Test fun `HTTPS redirect to HTTP sends no request to the cleartext target`() {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        MockWebServer().use { https -> MockWebServer().use { plain ->
            https.useHttps(serverTls.sslSocketFactory(), false)
            plain.enqueue(MockResponse().setBody("must not be requested"))
            https.enqueue(MockResponse().setResponseCode(307).addHeader("Location", plain.url("/private")))
            val client = LlmHttpFactory.baseClientBuilder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
            val failure = assertThrows(IOException::class.java) {
                client.newCall(Request.Builder().url(https.url("/"))
                    .header("Authorization", "Bearer synthetic-test-value").build()).execute().use { }
            }
            assertEquals("HTTPS_DOWNGRADE_BLOCKED", failure.message)
            assertEquals(1, https.requestCount)
            assertEquals(0, plain.requestCount)
        } }
    }

    @Test fun `HTTP that was explicitly requested and same scheme redirects still work`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/next"))
            server.enqueue(MockResponse().setBody("configured HTTP works"))
            LlmHttpFactory.baseClientBuilder().build().newCall(Request.Builder().url(server.url("/")).build()).execute().use {
                assertEquals("configured HTTP works", it.body!!.string())
            }
            assertEquals(2, server.requestCount)
        }
    }
}
