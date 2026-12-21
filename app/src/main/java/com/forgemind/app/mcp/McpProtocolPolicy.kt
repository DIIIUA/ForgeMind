package com.forgemind.app.mcp

import kotlinx.serialization.json.*

/** Basic MCP tools/resources only; no unsupported optional capabilities are advertised. */
object McpProtocolPolicy {
    val supported=listOf("2025-11-25","2025-06-18","2025-03-26","2024-11-05")
    val preferred:String get()=supported.first()
    fun accepted(result:JsonObject?,requested:String):String {
        // Compatibility with older minimal servers is explicit; callers retain an unverified flag.
        val selected=(result?.get("protocolVersion") as? JsonPrimitive)?.contentOrNull ?: requested
        require(selected in supported) {"MCP_PROTOCOL_UNSUPPORTED"}
        return selected
    }
    fun versionRejection(message:String):Boolean = Regex(
        "(?i)(unsupported|mismatch|not supported|invalid).{0,80}(protocol|version)|(protocol|version).{0,80}(unsupported|mismatch|not supported|invalid)").containsMatchIn(message)
}
