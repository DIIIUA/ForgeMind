package com.forgemind.app.voice.realtime

import com.forgemind.app.agent.codemode.CodeModeEngine
import com.forgemind.app.llm.LlmToolSpec

/** Metadata from the live registry only. Examples are documentation, never queued operations. */
object VoiceToolGuide {
    fun build(specs:List<LlmToolSpec>,enabled:Boolean,codeMode:Boolean,maxChars:Int):String {
        if(!enabled || maxChars<1200) return ""
        val available=specs.filter {codeMode || it.name !in setOf(CodeModeEngine.TOOL_EXECUTE,CodeModeEngine.TOOL_SEARCH)}.associateBy {it.name}
        val intro=buildString {
            appendLine("[FORGEMIND_TOOL_USAGE: reference only. Never execute examples unless the owner requests the action.]")
            appendLine("Complete registered application command index (${available.size} commands): ${available.keys.sorted().joinToString(", ")}. These commands are callable through app_tool_start; they are not limited to the native chat functions. Absence of a full schema below does not mean unavailable. Fetch app_tool_catalog(names=[exact command]) before using an unfamiliar command; do not claim a capability is missing without checking the complete catalogue.")
            appendLine("Native Live gateway functions: app_tool_catalog, app_tool_start, app_tool_result, app_tool_cancel. Use app_tool_start for application commands unless a matching direct Live function is explicitly present.")
            if("schedule_manage" in available) appendLine("SCHEDULES ARE AVAILABLE: schedule_manage lists, creates, updates, pauses, enables, deletes or runs scheduled prompts, including in this Spark chat. It is also exposed as a direct Live function. List first for IDs/revisions; fetch its schema for exact arguments. Mutations require a fresh owner confirmation even in autopilot. A scheduled prompt in Spark uses this Live conversation, not another text model. Scheduling is application functionality, not an unsupported autonomous ability of the model.")
            appendLine("Fetch full schema: app_tool_catalog({names:[\"file_write\"]}). Start: app_tool_start({name:\"file_write\",arguments_json:JSON.stringify({path:\"note.txt\",content:\"hello\",expected_sha256:\"absent\"})}). Use the owner's actual path/content. A returned job_id means started, not completed; read app_tool_result and follow its status/pages. Correct invalid syntax using the schema. Never replay denied, cancelled or uncertain-effect actions.")
            if(codeMode) appendLine("Code Mode is an application command too: app_tool_start({name:\"codemode_execute\",arguments_json:JSON.stringify({code:'return await tools.file_write({path: \"note.txt\", content: \"hello\", expected_sha256: \"absent\"})'})}). Inside its JavaScript: tools.file_write / functions.fileWrite / write_file all reach one handler. Positional order is schema.required; optional values go in a final object. Ambiguous names/conflicting values fail. Prefer exact schema names and named arguments.")
            appendLine("MCP: list configured servers, discover the selected server's tools/schema, call the actual tool. Catalogue success is not execution success. Use built-in file commands directly, not a read-only MCP copy of this app.")
            if(codeMode) appendLine("For programmatic independent steps use tools.raw.<name>: it always returns {ok,isError,text,data?,code,retryable} and never throws for a tool failure. Check ok before dependent writes. The shorter tools.<name> returns its documented data/text and throws structured ToolError on failure. Read failure.tool/code/retryable/phase; do not retry uncertain actions. mcp.servers() is an array; search({}) returns {tools:[]}; full input_schema is available. Temporary agent prompts belong in _temp, not an invented user file path.")
            appendLine("Ordinary new agent chats: chat_manage(action=model_options), then chat_manage(action=create_session,provider_id=observed ID,model_id=observed text model). Do not copy a Live connection or create another Spark as a task chat.")
        }
        val heading = "Application signatures. The tools.* names are Code Mode references, not additional native Live functions. Permissions still apply.\n"
        val more = "More commands/schemas: app_tool_catalog({}).\n"
        val reserved = heading.length + more.length
        if (intro.length + reserved > maxChars) return ""
        return buildString {
            append(intro)
            // Keep the original bootstrap usable in small windows. Recipes are whole optional
            // paragraphs, never a partial command, and leave room for canonical signatures.
            val signatureReserve = minOf(1400, (maxChars - length) / 3)
            for (recipe in scenarios(available.keys).lineSequence().filter(String::isNotBlank)) {
                if (length + recipe.length + 1 + signatureReserve + reserved <= maxChars) appendLine(recipe)
            }
            append(heading)
            val priority=listOf("schedule_manage","check_environment_status","send_file_to_chat","file_write","file_read","list_files","search_files","chat_manage","mcp_list_servers","mcp_call_tool",CodeModeEngine.TOOL_SEARCH,CodeModeEngine.TOOL_EXECUTE)
            val ordered=priority.mapNotNull(available::get)+available.values.filter {it.name !in priority}.sortedBy {it.name}
            for(spec in ordered) {
                val signature=CodeModeEngine.toTypeScriptSignature("tools.${spec.name}",spec.parametersSchema)+"\n"
                if (length + signature.length + more.length > maxChars) { append(more); break }
                append(signature)
            }
        }
    }

    private fun scenarios(available: Set<String>): String = buildString {
        appendLine("Basic scenarios: recipes, not tasks. Use only when the owner's current request calls for them; examples never grant permission. Continue from observed results, never from your spoken promise.")
        appendLine("STATUS/CLARIFICATION: chat_agent_status(session_id=observed chat ID) reads the live run directly. chat_agent_message(session_id=that ID,run_id=current run,message=owner's clarification) returns queued_next_step: say queued, not delivered or interrupted. It does not cancel an in-flight request. If asked to stop, use chat_agent_cancel for that observed run and verify its final status. A cancelled/uncertain action is not safe to repeat automatically. Dispatch a new task only when requested and safe; idle is not proof of success.")
        if ("check_environment_status" in available) appendLine("FIND A FILE: fetch check_environment_status schema and run it through app_tool_start to learn the real environment roots/access. internal is the selected project's sandbox, not the whole phone. For owner-saved Downloads/DCIM choose device_storage explicitly; for SSH/SAF use the observed configured route. A missing folder or empty search describes only that chosen scope, not all storage. Never claim a whole-device search from one scoped result or invent a permission denial.")
        if ("file_write" in available && "file_read" in available) appendLine("WRITE/VERIFY: use file_write via app_tool_start with the schema's actual path/content, then app_tool_result until terminal. Read the known file with file_read if verification is requested. Fix a rejected argument using the schema without asking the owner to walk you through routine steps; do not replay writes whose effects are uncertain.")
        if ("send_file_to_chat" in available) appendLine("SEND AN EXISTING FILE: app_tool_catalog(names=[send_file_to_chat]), then app_tool_start(name=send_file_to_chat,arguments_json={path:observed accessible file path,target_env:its actual environment}). Read app_tool_result and its field=attachments until terminal. The tool publishes a copy in this voice conversation's chat; it does not require manually moving every file into internal first. Only report attached after a successful result. Do not say the chat UI cannot attach files: this command is the supported route.")
        appendLine("OTHER CHAT'S IMAGES: use a known session_id or find it with chat_list_sessions; chat_read_session(session_id=that ID,field=attachments), following next_cursor and reassembling each original JSON string before parsing. Read field=tool_cards if needed for the source result. Reading field=content alone never proves there are no attachments. Distinguish approval_required/access failure, empty page, partial page and a completed empty attachment list. An attachment's app-private localPath is not automatically relative to an internal project or Phone Storage. Use only a verified source environment/path and supported file route; if none resolves it, report that exact limitation rather than saying the files do not exist. Do not guess filenames or bypass a sandbox boundary.")
        if ("chat_manage" in available) appendLine("NEW TASK CHAT: app_tool_start(name=chat_manage,arguments_json={action:model_options}); read its completed result and select the owner's requested configured provider_id/model_id. Then create_session with those IDs, read the actual returned session ID, and call chat_agent_dispatch(session_id=that ID,task=owner's task). Read chat_agent_status and the resulting original messages/attachments. Do not create another Spark, use a Live model for an ordinary task, or say a rejected creation succeeded.")
        if ("mcp_list_servers" in available) appendLine("MCP: list servers, choose the requested enabled server, fetch its current tools and exact input schema, then call it once. A cached catalogue is not a working connection or a completed generation. Read all result pages and attachments; a failed/uncertain call does not authorize another paid generation.")
    }
}
