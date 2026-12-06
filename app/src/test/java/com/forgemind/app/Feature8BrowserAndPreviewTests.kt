package com.forgemind.app

import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.BrowserCookieCodec
import com.forgemind.app.web.BrowserCookieEntry
import com.forgemind.app.web.LocalPreviewServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class Feature8BrowserAndPreviewTests {

    @Test
    fun `LocalPreviewServer blocks sibling-dir canonical bypass, decodes UTF-8 percent paths, escapes 404 XSS and enforces loopback target validation`() {
        val parent = Files.createTempDirectory("fm_f8_srv").toFile()
        val siteDir = File(parent, "proj").apply { mkdirs() }
        val siblingDir = File(parent, "proj_secret").apply { mkdirs() }
        File(siteDir, "hello world.txt").writeText("decoded-ok")
        File(siteDir, "a+b.txt").writeText("plus-preserved")
        File(siblingDir, "leak.txt").writeText("TOP_SECRET")

        val server = LocalPreviewServer()
        try {
            val port = server.start(siteDir)
            assertTrue(port > 0)

            // 1) Percent-decoded space path works
            val okConn = URL("http://127.0.0.1:$port/hello%20world.txt").openConnection() as HttpURLConnection
            assertEquals(200, okConn.responseCode)
            assertEquals("decoded-ok", okConn.inputStream.bufferedReader().readText())

            // 2) Literal '+' is NOT turned into space
            val plusConn = URL("http://127.0.0.1:$port/a+b.txt").openConnection() as HttpURLConnection
            assertEquals(200, plusConn.responseCode)
            assertEquals("plus-preserved", plusConn.inputStream.bufferedReader().readText())

            // 3) Sibling directory prefix bypass (/../proj_secret/leak.txt) returns 403
            val bypassConn = URL("http://127.0.0.1:$port/../proj_secret/leak.txt").openConnection() as HttpURLConnection
            assertEquals(403, bypassConn.responseCode)

            // 4) 404 HTML escapes reflected XSS payload
            val xssConn = URL("http://127.0.0.1:$port/%3Cscript%3Ealert(1)%3C/script%3E").openConnection() as HttpURLConnection
            assertEquals(404, xssConn.responseCode)
            val errHtml = xssConn.errorStream.bufferedReader().readText()
            assertFalse("Reflected XSS must be HTML-escaped", errHtml.contains("<script>alert(1)</script>"))
            assertTrue(errHtml.contains("&lt;script&gt;"))

            // 5) validateLoopbackTarget rejects query/fragment/userinfo
            assertTrue(runCatching { LocalPreviewServer.validateLoopbackTarget("http://127.0.0.1:8080?x=1") }.isFailure)
            assertTrue(runCatching { LocalPreviewServer.validateLoopbackTarget("http://127.0.0.1:8080#frag") }.isFailure)
            assertTrue(runCatching { LocalPreviewServer.validateLoopbackTarget("http://user:pass@127.0.0.1:8080") }.isFailure)
            assertEquals("http://127.0.0.1:8080", LocalPreviewServer.validateLoopbackTarget("http://127.0.0.1:8080/"))
        } finally {
            server.stop()
            parent.deleteRecursively()
        }
    }

    @Test
    fun `BrowserCookieCodec strips CRLF and control injection, honors fallbackSecure, and falls back when auto JSON fails`() {
        val dirty = BrowserCookieEntry(
            name = "sid\r\nSet-Cookie: evil=1",
            value = "val123\r\nX-Injected: bad",
            domain = ".example.com\r\n",
            path = "/app; HttpOnly\r\n",
            secure = true
        )
        val header = BrowserCookieCodec.toSetCookieHeader(dirty)
        assertFalse(header.contains('\r'))
        assertFalse(header.contains('\n'))
        assertFalse(header.contains("X-Injected"))

        val netscape = BrowserCookieCodec.formatAsNetscape(listOf(dirty.copy(value = "a\tb\nc")))
        val dataLines = netscape.lines().filterNot { it.startsWith("#") }
        assertEquals(1, dataLines.size)
        assertEquals(7, dataLines.first().split('\t').size)

        // fallbackSecure honored when omitted in JSON object
        val parsedHttps = BrowserCookieCodec.parseCookies(
            rawData = """[{"name":"tok","value":"abc"}]""",
            format = "json",
            fallbackUrl = "https://secure.example.com/"
        )
        assertEquals(1, parsedHttps.size)
        assertTrue(parsedHttps.first().secure)

        // Auto format gracefully falls back when starting with '{' is not valid JSON
        val parsedFallback = BrowserCookieCodec.parseCookies(
            rawData = "{badjson=1; other=2",
            format = "auto",
            fallbackUrl = "https://example.com/"
        )
        assertTrue(parsedFallback.isNotEmpty())
    }

    @Test
    fun `Turbo blocker uses host-aware matching instead of substring query matching`() {
        // Real tracker host is blocked
        assertTrue(AgentBrowserController.shouldBlockInTurboMode("https://www.google-analytics.com/g/collect", false))
        assertTrue(AgentBrowserController.shouldBlockInTurboMode("https://sub.sentry.io/api/1/store/", false))
        assertTrue(AgentBrowserController.shouldBlockInTurboMode("https://yandex.ru/ads/system/context.js", false))
        assertTrue(AgentBrowserController.shouldBlockInTurboMode("https://adservice.google.com/adsid/integrator.js", false))

        // Search query or unrelated domain mentioning tracker domain is NOT blocked
        assertFalse(AgentBrowserController.shouldBlockInTurboMode("https://duckduckgo.com/?q=google-analytics.com", false))
        assertFalse(AgentBrowserController.shouldBlockInTurboMode("https://docs.example.com/guide/sentry.io/setup", false))
        assertFalse(AgentBrowserController.shouldBlockInTurboMode("https://mysentry.io.example.org/app.js", false))
    }

    @Test
    fun `DOM scripts never read value of password or data-fm-private inputs`() {
        val reindex = AgentBrowserController.buildReindexSummaryScript(40)
        val inspect = AgentBrowserController.buildInspectScript(2000)
        val markdown = AgentBrowserController.buildMarkdownExtractScript(2000, "null", true)
        val act = AgentBrowserController.buildActScript("""{"action":"click","index":0}""")

        for (script in listOf(reindex, inspect, markdown, act)) {
            assertTrue("Script must guard password inputs", script.contains("=== 'password'"))
            assertTrue("Script must guard data-fm-private inputs", script.contains("data-fm-private"))
        }
    }

    @Test
    fun `detectHumanVerificationGate respects real bodyLength to avoid false positives on long articles`() {
        val longArticleSample = "This guide compares Cloudflare Turnstile and hCaptcha integration patterns for web apps."
        // With compact bodyLength (< 2200), triggers detection
        assertNotNull(
            AgentBrowserController.detectHumanVerificationGate(
                url = "https://example.com/check",
                title = "Check",
                bodySample = longArticleSample,
                bodyLength = longArticleSample.length
            )
        )
        // With full article bodyLength (>= 2200), does NOT false-positive
        assertNull(
            AgentBrowserController.detectHumanVerificationGate(
                url = "https://blog.example.com/captcha-guide",
                title = "Integrating Turnstile",
                bodySample = longArticleSample,
                bodyLength = 5400
            )
        )
    }

    @Test
    fun `normalizeUrl handles bare localhost and 127_0_0_1 over http and decodeJsResultString handles backspace and formfeed`() {
        assertEquals("http://localhost:3000", AgentBrowserController.normalizeUrl("localhost:3000"))
        assertEquals("http://localhost:5173/app", AgentBrowserController.normalizeUrl("localhost:5173/app"))
        assertEquals("http://127.0.0.1:8080/api", AgentBrowserController.normalizeUrl("127.0.0.1:8080/api"))
        assertEquals("https://example.org", AgentBrowserController.normalizeUrl("example.org"))
        assertEquals("a\bb\u000Cc", AgentBrowserController.decodeJsResultString("\"a\\bb\\fc\""))
    }
}
