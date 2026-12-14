package com.forgemind.app.data.prefs

/** A missing legacy entry differs from a failed read and from an explicitly saved no-auth value. */
class McpHeadersUnavailableException : IllegalStateException(McpHeaderStoragePolicy.READ_ERROR_MESSAGE)

object McpHeaderStoragePolicy {
    const val READ_ERROR_MESSAGE = "Protected MCP headers are temporarily unavailable; existing values were not changed"
    fun load(fallback: String, readProtected: () -> String?): String {
        val protected = try { readProtected() }
        catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
        catch (_: Exception) { throw McpHeadersUnavailableException() }
        return (protected ?: fallback).trim().ifBlank { "{}" }
    }
    fun save(value: String, commit: (String) -> Boolean) {
        val clean = value.trim().ifBlank { "{}" }
        val committed = try { commit(clean) }
        catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        check(committed) { "Could not save protected MCP headers; keep the previous configuration" }
    }
}
