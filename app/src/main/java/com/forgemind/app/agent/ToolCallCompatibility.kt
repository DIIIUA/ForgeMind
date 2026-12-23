package com.forgemind.app.agent

import com.forgemind.app.llm.LlmToolSpec
import kotlinx.serialization.json.*

class ToolSyntaxException(val code: String, message: String) : IllegalArgumentException(message)
data class CompatibleToolCall(val name: String, val arguments: String)

/** Syntax only: never infers an operation, changes a value, resolves a path or grants a permission. */
class ToolCallCompatibility(specs: Collection<LlmToolSpec>, private val nativeAliases: Boolean = true) {
    private val specs = specs.associateBy {it.name}
    private val normalized = this.specs.keys.groupBy(::identifier)
    private fun identifier(text: String) = text.replace(Regex("[_.:-]"),"").lowercase()
    private fun cleanName(text: String): String {
        val clean=text.trim()
        if(!Regex("[A-Za-z_][A-Za-z0-9_.:-]*").matches(clean)) return ""
        if(!nativeAliases) return clean
        return clean.removePrefix("tools.").removePrefix("functions.")
    }
    fun resolveName(requested: String): String? {
        if(requested in specs) return requested
        val name=cleanName(requested)
        if(name.isEmpty()) return null
        if(name in specs) return name
        val matches=normalized[identifier(name)].orEmpty()
        if(matches.size>1) throw ToolSyntaxException("AMBIGUOUS_TOOL_NAME","Ambiguous tool spelling. Use the exact name from the tool catalogue.")
        if(matches.size==1) return matches.single()
        if(nativeAliases) {
            val candidates=legacyNames.filterKeys {identifier(it)==identifier(name)}.values.filter {it in specs}.distinct()
            if(candidates.size==1) return candidates.single()
            if(candidates.size>1) throw ToolSyntaxException("AMBIGUOUS_TOOL_NAME","Ambiguous tool spelling. Use the exact tool name.")
        }
        return null
    }
    fun normalize(requested: String, raw: String, positional: Boolean = false): CompatibleToolCall {
        val name=resolveName(requested) ?: throw ToolSyntaxException("UNKNOWN_TOOL","Unknown tool name. Read the catalogue; no operation was dispatched.")
        val schema=specs.getValue(name).parametersSchema
        val input=runCatching {Json.parseToJsonElement(raw.ifBlank {"{}"})}.getOrElse {
            throw ToolSyntaxException("INVALID_ARGUMENTS","Arguments must be valid JSON. No operation was dispatched.") }
        val obj=if(positional) positionalArguments(input,schema) else input as? JsonObject
            ?: throw ToolSyntaxException("INVALID_ARGUMENTS","Use a named argument object, or the documented positional call syntax.")
        return CompatibleToolCall(name,normalizeObject(obj,schema,name).toString())
    }
    private fun positionalArguments(input: JsonElement, schema: JsonObject): JsonObject {
        val args=input as? JsonArray ?: throw ToolSyntaxException("INVALID_ARGUMENTS","Invalid positional argument envelope.")
        val required=(schema["required"] as? JsonArray).orEmpty().map {it.jsonPrimitive.content}
        if(required.isEmpty()) {
            if(args.isEmpty()) return buildJsonObject {}
            throw ToolSyntaxException("INVALID_ARGUMENTS","This tool has no positional signature. Use named arguments.")
        }
        val options=if(args.size==required.size+1) args.last() as? JsonObject else null
        if(args.size!=required.size && options==null)
            throw ToolSyntaxException("INVALID_ARGUMENTS","Use ${required.size} required positional arguments (${required.joinToString()}) and optionally one named options object.")
        val values=linkedMapOf<String,JsonElement>()
        required.forEachIndexed {i,key -> values[key]=args[i]}
        options?.forEach { (key,value) ->
            if(key in values && values[key]!=value) conflict(key)
            values[key]=value
        }
        return JsonObject(values)
    }
    private fun normalizeObject(input: JsonObject, schema: JsonObject, tool: String): JsonObject {
        val properties=schema["properties"] as? JsonObject ?: return input
        val lookup=properties.keys.groupBy(::identifier)
        val result=linkedMapOf<String,JsonElement>()
        for((key,original) in input) {
            val target=when {
                key in properties -> key
                else -> {
                    val names=lookup[identifier(key)].orEmpty()
                    if(names.size>1) throw ToolSyntaxException("AMBIGUOUS_ARGUMENT","Ambiguous argument spelling. Use exact schema field names.")
                    names.singleOrNull() ?: nativeFieldAlias(tool,key,properties) ?: key
                }
            }
            val child=properties[target] as? JsonObject
            val value=when {
                child==null -> original
                nativeAliases && target.endsWith("_json") && child["type"]?.jsonPrimitive?.content=="string" &&
                    (original is JsonObject || original is JsonArray) -> JsonPrimitive(original.toString())
                original is JsonObject -> normalizeObject(original,child,tool)
                original is JsonArray && child["items"] is JsonObject -> JsonArray(original.map {
                    if(it is JsonObject) normalizeObject(it,child.getValue("items").jsonObject,tool) else it })
                else -> original
            }
            if(target in result && result[target]!=value) conflict(target)
            result[target]=value
        }
        return JsonObject(result)
    }
    private fun nativeFieldAlias(tool: String, key: String, properties: JsonObject): String? {
        if(!nativeAliases) return null
        val token=identifier(key)
        if(tool.startsWith("file_") && "path" in properties && token in setOf("filepath","filename")) return "path"
        if(tool in setOf("file_write","file_append")) {
            if("content" in properties && "text" !in properties && token in setOf("text","contents","filecontent","filetext")) return "content"
            if("text" in properties && "content" !in properties && token in setOf("content","contents","filecontent","filetext")) return "text"
        }
        return null
    }
    private fun conflict(key: String): Nothing = throw ToolSyntaxException("CONFLICTING_ARGUMENTS",
        "Conflicting spellings for schema argument '$key'. Supply one value. No operation was dispatched.")

    /** Lexical JS aliases point at the same dispatcher, never a second implementation. */
    fun javascriptBindings(allowed: Set<String>? = null): Map<String,String> {
        val result=sortedMapOf<String,String>()
        for(name in specs.keys.sorted()) {
            if(allowed!=null && name !in allowed) continue
            val seeds=listOf(name)+if(nativeAliases) legacyNames.filterValues {it==name}.keys else emptySet()
            for(seed in seeds) {
                val parts=seed.split(Regex("[_:.-]+")).filter {it.isNotEmpty()}
                val camel=parts.firstOrNull().orEmpty()+parts.drop(1).joinToString("") {it.replaceFirstChar(Char::uppercaseChar)}
                for(alias in listOf(seed,camel,camel.replaceFirstChar(Char::uppercaseChar),seed.uppercase())) {
                    if(!Regex("[A-Za-z_][A-Za-z0-9_]*").matches(alias) || alias.startsWith("__") || alias in reserved) continue
                    if(runCatching {resolveName(alias)}.getOrNull()==name) result[alias]=name
                }
            }
        }
        return result
    }
    companion object {
        private val legacyNames=mapOf("read_file" to "file_read","write_file" to "file_write",
            "append_file" to "file_append","edit_file" to "file_edit","patch_file" to "file_patch",
            "delete_file" to "file_delete","move_file" to "file_move","file_list" to "list_files",
            "get_file_info" to "file_info","execute_command" to "run_command")
        private val reserved=setOf("tools","functions","mcp","call","search","console","window","globalThis",
            "JSON","Object","Array","Promise","Map","Set","Math","Date","undefined","NaN","Infinity",
            "arguments","eval","Function","constructor","prototype","then","await","async","return",
            "class","function","var","let","const","new","delete","throw","try","catch","if","else",
            "while","for","switch","case","default","break","continue","yield","this","super","import","export")
    }
}
