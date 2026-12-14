package com.forgemind.app

import com.forgemind.app.data.prefs.McpHeaderStoragePolicy
import com.forgemind.app.data.prefs.McpHeadersUnavailableException
import org.junit.Assert.*
import org.junit.Test

class McpHeaderStoragePolicyTests {
    @Test fun `a failed protected read must never become legacy fallback or expose its exception payload`() {
        val failure = assertThrows(McpHeadersUnavailableException::class.java) {
            McpHeaderStoragePolicy.load("legacy-token") { error("sensitive-error-payload") }
        }
        assertFalse(failure.message.orEmpty().contains("sensitive-error-payload"))
        assertNull(failure.cause)
    }
    @Test fun `only a missing protected entry allows legacy migration`() {
        assertEquals("legacy", McpHeaderStoragePolicy.load("legacy") { null })
        assertEquals("{}", McpHeaderStoragePolicy.load("legacy") { "{}" })
        assertEquals("{}", McpHeaderStoragePolicy.load("legacy") { " " })
        assertEquals("protected", McpHeaderStoragePolicy.load("legacy") { "protected" })
    }
    @Test fun `explicit no auth remains a protected tombstone across save and reload`() {
        var stored: String? = null
        McpHeaderStoragePolicy.save("") { value -> stored = value; true }
        assertEquals("{}", stored)
        assertEquals("{}", McpHeaderStoragePolicy.load("stale-room-token") { stored })
    }
    @Test fun `failed commit is reported and never claims configuration success`() {
        assertThrows(IllegalStateException::class.java) { McpHeaderStoragePolicy.save("{}") { false } }
        val failure = assertThrows(IllegalStateException::class.java) {
            McpHeaderStoragePolicy.save("new-key") { error("sensitive-write-error") }
        }
        assertFalse(failure.message.orEmpty().contains("sensitive-write-error"))
    }
    @Test fun `cancellation is preserved without fallback`() {
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            McpHeaderStoragePolicy.load("legacy") { throw java.util.concurrent.CancellationException() }
        }
    }
}
