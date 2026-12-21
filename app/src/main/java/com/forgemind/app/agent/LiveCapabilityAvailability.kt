package com.forgemind.app.agent

import com.forgemind.app.data.model.WorkspaceEnvType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Live, non-blocking logical availability lever for ForgeMind's subsystems.
 *
 * Keeps the 81-tool registry contract intact while preventing the model from:
 * 1) discovering unavailable areas as ready during broad `codemode_search` / `capabilities_catalog`;
 * 2) wasting turns or popping user approval banners for disconnected subsystems
 *    (Accessibility OFF, no on-device Local AI model, no SAF folder, no Termux/SSH, etc.).
 */
data class LiveCapabilityAvailability(
    val accessibilityConnected: Boolean = true,
    val termuxBridgeReady: Boolean = false,
    val termuxInstalled: Boolean = false,
    val enabledSshProfiles: Int = 0,
    val deviceStorageGranted: Boolean = true,
    val safConnected: Boolean = true,
    val localAiVisionReady: Boolean = false,
    val localAiTextReady: Boolean = false,
    val readyImageEndpoints: Int = 0,
    val readyVideoEndpoints: Int = 0,
    val enabledMcpServers: Int = 0,
    val playStoreBuild: Boolean = false
) {
    val termuxOrSshReady: Boolean
        get() = termuxBridgeReady || enabledSshProfiles > 0

    val anyLocalAiReady: Boolean
        get() = localAiVisionReady || localAiTextReady

    val anyMediaReady: Boolean
        get() = readyImageEndpoints > 0 || readyVideoEndpoints > 0

    /** Areas that are currently disconnected and should not be called until enabled by the user. */
    fun unavailableAreas(): Map<String, String> = buildMap {
        if (!accessibilityConnected) {
            put("screen", "Android Accessibility Service is OFF (enable in Settings -> Agent -> Window-Tag DOM)")
        }
        if (!anyLocalAiReady) {
            put("local_ai", "No on-device LiteRT-LM model is installed (download in Settings -> Local AI)")
        }
        if (!anyMediaReady) {
            put("media", "No enabled API image/video generation endpoint is configured (add in Settings -> Image & Video API)")
        }
    }

    /** Returns an actionable unavailability reason for a specific tool call, or null if the call can proceed. */
    fun unavailableReasonForTool(
        toolName: String,
        argsJson: String = "{}",
        defaultEnv: WorkspaceEnvType = WorkspaceEnvType.INTERNAL
    ): String? {
        val name = toolName.trim().lowercase()
        // 1. Accessibility / Screen Window-Tag DOM
        if (name.startsWith("screen_") && !accessibilityConnected) {
            return "UNAVAILABLE_CAPABILITY: '$toolName' requires Android Accessibility Service, which is currently OFF. " +
                "Do not retry it; tell the user they can enable Window-Tag DOM in Settings -> Agent."
        }
        // 2. Local AI execution tools (local_ai_status is always allowed!)
        if (name in setOf("local_analyze_image", "local_analyze_images") && !localAiVisionReady) {
            return "UNAVAILABLE_CAPABILITY: '$toolName' requires an installed on-device Vision model (LiteRT-LM), which is not installed yet. " +
                "Do not retry; inform the user or inspect with local_ai_status / cloud vision instead."
        }
        if (name == "local_analyze_text" && !localAiTextReady) {
            return "UNAVAILABLE_CAPABILITY: '$toolName' requires an installed on-device Text/Vision model (LiteRT-LM), which is not installed yet. " +
                "Do not retry; inform the user or handle the text directly."
        }
        // 2b. API Media generation tools (media_endpoints is always allowed!)
        if (name == "media_generate_image" && readyImageEndpoints <= 0) {
            return "UNAVAILABLE_CAPABILITY: '$toolName' has no ready API image generation endpoint right now. " +
                "Use media_endpoints to inspect configuration or ask the user to add/enable an image endpoint in Settings -> Image & Video API."
        }
        if (name == "media_generate_video" && readyVideoEndpoints <= 0) {
            return "UNAVAILABLE_CAPABILITY: '$toolName' has no ready API video generation endpoint right now. " +
                "Use media_endpoints to inspect configuration or ask the user to add/enable a video endpoint in Settings -> Image & Video API."
        }
        // 3. MCP call / resource when zero servers are enabled (mcp_list_servers and mcp_connect stay available!)
        if (name in setOf("mcp_call_tool", "mcp_read_resource") && enabledMcpServers <= 0) {
            return "UNAVAILABLE_CAPABILITY: '$toolName' cannot run because no MCP servers are enabled right now. " +
                "Use mcp_list_servers to check configured servers or mcp_connect to add one."
        }
        // 4. Target environment checks for file/shell tools
        if (name in ENV_SENSITIVE_TOOLS) {
            val args = runCatching { Json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull()
            val envIds = listOfNotNull(
                (args?.get("target_env") as? JsonPrimitive)?.contentOrNull,
                (args?.get("source_env") as? JsonPrimitive)?.contentOrNull,
                (args?.get("dest_env") as? JsonPrimitive)?.contentOrNull
            ).map { it.trim().lowercase() }.filter { it.isNotBlank() }
                .ifEmpty { listOf(defaultEnv.id.lowercase()) }

            for (envId in envIds) {
                when (envId) {
                    WorkspaceEnvType.SAF.id -> if (!safConnected) {
                        return "UNAVAILABLE_CAPABILITY: target_env='saf' is not connected (no Android SAF folder picked). " +
                            "Use 'internal' or ask the user to connect a SAF folder in Files."
                    }
                    WorkspaceEnvType.DEVICE_STORAGE.id -> if (!deviceStorageGranted) {
                        return "UNAVAILABLE_CAPABILITY: target_env='device_storage' requires Android All Files Access, which is not granted. " +
                            "Use 'internal' or ask the user to grant All Files Access in Settings -> Permissions."
                    }
                    WorkspaceEnvType.TERMUX_SSH.id -> if (!termuxOrSshReady) {
                        return "UNAVAILABLE_CAPABILITY: target_env='termux_ssh' has neither an active Termux bridge nor an enabled SSH profile. " +
                            "Use 'internal' (/system/bin/sh) or ask the user to connect Termux / SSH in Settings."
                    }
                }
            }
        }
        return null
    }

    /** True if a built-in tool should be excluded from broad discovery when its subsystem is offline. */
    fun isToolCurrentlyUnavailable(toolName: String): Boolean {
        val name = toolName.trim().lowercase()
        if (name.startsWith("screen_") && !accessibilityConnected) return true
        if (name in setOf("local_analyze_image", "local_analyze_images") && !localAiVisionReady) return true
        if (name == "local_analyze_text" && !localAiTextReady) return true
        if (name == "media_generate_image" && readyImageEndpoints <= 0) return true
        if (name == "media_generate_video" && readyVideoEndpoints <= 0) return true
        if (name in setOf("mcp_call_tool", "mcp_read_resource") && enabledMcpServers <= 0) return true
        return false
    }

    /** Compact, KV-cache-friendly 2-line summary for the system prompt & Code Mode overview. */
    fun formatPromptSummary(): String {
        val active = mutableListOf("files(internal)", "browser(20 tabs)", "chat", "memory", "editor", "schedules")
        val unavailable = mutableListOf<String>()

        if (termuxBridgeReady) active += "terminal(Termux bridge + /system/bin/sh)"
        else if (enabledSshProfiles > 0) active += "terminal(/system/bin/sh + $enabledSshProfiles SSH)"
        else {
            active += "terminal(/system/bin/sh only)"
            unavailable += "termux_ssh (no Termux bridge or enabled SSH)"
        }

        if (deviceStorageGranted) active += "device_storage" else unavailable += "device_storage (All Files OFF)"
        if (safConnected) active += "saf" else unavailable += "saf (no SAF folder)"
        if (accessibilityConnected) active += "screen(Window-Tag DOM)" else unavailable += "screen_* (Accessibility OFF)"
        if (anyLocalAiReady) {
            val kinds = buildList {
                if (localAiVisionReady) add("vision")
                if (localAiTextReady) add("text")
            }.joinToString("+")
            active += "local_ai($kinds)"
        } else {
            unavailable += "local_analyze_* (no LiteRT-LM model installed)"
        }
        if (anyMediaReady) {
            val parts = buildList {
                if (readyImageEndpoints > 0) add("image=$readyImageEndpoints")
                if (readyVideoEndpoints > 0) add("video=$readyVideoEndpoints")
            }.joinToString(",")
            active += "media($parts)"
        } else {
            unavailable += "media_generate_image/media_generate_video (no API media endpoints configured)"
        }
        if (enabledMcpServers > 0) active += "mcp($enabledMcpServers enabled)" else unavailable += "mcp_call_tool/mcp_read_resource (0 enabled MCP servers)"

        return buildString {
            appendLine("=== LIVE CAPABILITY LEVER (ACTIVE vs UNAVAILABLE NOW) ===")
            appendLine("Names in this summary are subsystem/area labels, NOT callable tool names. Discover canonical commands with capabilities_catalog or codemode_search. media counts describe configuration, not a successful network probe. probe_commands is a check_environment_status argument; editor_read is not a command (use file_read for disk content or editor_list_tabs for open buffers); memory_save is not a command (memory_propose requires owner review); local_ai is an area (local_ai_status / local_analyze_text / local_analyze_image).")
            appendLine("ACTIVE NOW: ${active.joinToString(", ")}.")
            if (unavailable.isNotEmpty()) {
                append("UNAVAILABLE NOW (do NOT call until enabled by user): ${unavailable.joinToString("; ")}.")
            } else {
                append("All connected subsystems are active.")
            }
        }.trimEnd()
    }

    companion object {
        private val ENV_SENSITIVE_TOOLS = setOf(
            "list_files", "search_files", "search_codebase", "file_read", "file_write",
            "file_edit", "file_patch", "file_append", "file_delete", "file_info", "file_move",
            "create_folder", "archive_create", "archive_extract", "transfer_file",
            "file_inspect_image", "send_file_to_chat", "run_command", "run_command_async",
            "editor_open_file"
        )
    }
}
