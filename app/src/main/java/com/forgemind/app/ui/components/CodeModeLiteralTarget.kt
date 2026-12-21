package com.forgemind.app.ui.components

import com.forgemind.app.data.model.*
import kotlinx.serialization.json.*

/** Legacy cards have no runtime identity. Accept only explicit literal targets; never execute JavaScript. */
internal object CodeModeLiteralTarget {
    private data class Token(val text: String, val string: Boolean = false)
    private val json = Json { ignoreUnknownKeys = true }
    private val identityKeys = setOf("path", "file_path", "filePath", "source_path", "dest_path", "destination_path", "destination",
        "uri", "resource_uri", "url", "tab_id", "tabId", "task_id", "job_id", "session_id", "chat_id", "target_env",
        "server", "server_id", "tool_name", "name", "arguments_json", "environment", "device_id", "computer_id",
        "workspace", "project", "repository", "bucket", "root", "connection_id", "profile")
    private val paging = setOf("offset_line", "limit_lines", "max_chars", "offset", "limit", "cursor", "start_line", "end_line")

    fun forCard(card: ToolExecutionCard): ToolActionTarget? { return runCatching {
        if (card.argumentsJson.length > 128_000) return null
        val obj = json.parseToJsonElement(card.argumentsJson) as? JsonObject ?: return null
        val code = (obj["code"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (code.length > 64_000) return null
        val tokens = tokenize(code) ?: return null
        val targets = mutableListOf<ToolActionTarget?>()
        for (i in tokens.indices) {
            val token = tokens[i]
            if (token.string) continue
            if (token.text in setOf("eval", "Function", "mcp")) return null
            if (token.text == "search" && tokens.getOrNull(i + 1)?.text == "(") return null
            if (token.text == "tools") {
                if (tokens.getOrNull(i - 1)?.text == ".") return null
                if (tokens.getOrNull(i + 1)?.text != "." || tokens.getOrNull(i + 3)?.text != "(") return null
                val name = tokens.getOrNull(i + 2)?.takeUnless { it.string }?.text ?: return null
                val (args, end) = literalObject(tokens, i + 4) ?: return null
                if (tokens.getOrNull(end + 1)?.text != ")") return null
                targets += ToolActionTargets.forTool(name, args.toString()) ?: return null
            } else if (token.text == "call" && tokens.getOrNull(i + 1)?.text == "(") {
                if (tokens.getOrNull(i - 1)?.text == ".") return null
                val name = tokens.getOrNull(i + 2)?.takeIf { it.string }?.text ?: return null
                if (tokens.getOrNull(i + 3)?.text != ",") return null
                val (args, end) = literalObject(tokens, i + 4) ?: return null
                if (tokens.getOrNull(end + 1)?.text != ")") return null
                targets += ToolActionTargets.forTool(name, args.toString()) ?: return null
            }
        }
        ToolActionTargets.common(targets)
    }.getOrNull() }

    private fun literalObject(tokens: List<Token>, start: Int): Pair<JsonObject, Int>? {
        if (tokens.getOrNull(start)?.text != "{") return null
        val values = linkedMapOf<String, JsonElement>()
        var i = start + 1
        while (i < tokens.size) {
            if (tokens[i].text == "}" && !tokens[i].string) return JsonObject(values) to i
            val key = tokens[i].text
            if (!tokens[i].string && !Regex("[A-Za-z_$][A-Za-z0-9_$]*").matches(key)) return null
            if (tokens.getOrNull(i + 1)?.text != ":") {
                if (key !in paging || tokens.getOrNull(i + 1)?.text !in setOf(",", "}")) return null
                i++
            } else {
                val from = i + 2
                var end = from
                val stack = mutableListOf<String>()
                while (end < tokens.size) {
                    val t = tokens[end]
                    if (!t.string) {
                        if (stack.isEmpty() && t.text in setOf(",", "}")) break
                        if (t.text in setOf("{", "[", "(")) stack += t.text
                        else if (t.text in setOf("}", "]", ")")) {
                            val expected = when (t.text) { "}" -> "{"; "]" -> "["; else -> "(" }
                            if (stack.lastOrNull() != expected) return null
                            stack.removeAt(stack.lastIndex)
                        }
                    }
                    end++
                }
                if (end == from || end >= tokens.size || stack.isNotEmpty()) return null
                if (key in identityKeys) {
                    if (end != from + 1) return null
                    val value = tokens[from]
                    values[key] = if (value.string) JsonPrimitive(value.text) else if (value.text == "null") JsonNull else return null
                }
                i = end
            }
            if (tokens.getOrNull(i)?.text == ",") i++
            else if (tokens.getOrNull(i)?.text != "}") return null
        }
        return null
    }

    private fun tokenize(code: String): List<Token>? {
        val tokens = mutableListOf<Token>()
        var i = 0
        while (i < code.length) {
            val c = code[i]
            if (c.isWhitespace()) { i++; continue }
            if (c == '/') {
                if (code.getOrNull(i + 1) == '/') { i = code.indexOf('\n', i + 2).takeIf { it >= 0 } ?: code.length; continue }
                if (code.getOrNull(i + 1) == '*') { val end=code.indexOf("*/",i+2);if(end<0)return null;i=end+2;continue }
                return null // Regex/division syntax is deliberately outside this conservative legacy reader.
            }
            if (c == '\'' || c == '"' || c == '`') {
                val quote=c;val text=StringBuilder();i++;var ended=false
                while (i < code.length) {
                    val ch=code[i++]
                    if (ch == quote) { ended=true;break }
                    if (quote=='`' && ch=='$' && code.getOrNull(i)=='{') return null
                    if (ch != '\\') { text.append(ch);continue }
                    if (i>=code.length) return null
                    when(val escape=code[i++]) {
                        '\n' -> Unit
                        '\r' -> { if(code.getOrNull(i)=='\n')i++ }
                        'n' -> text.append('\n');'r' -> text.append('\r');'t' -> text.append('\t')
                        'b' -> text.append('\b');'f' -> text.append('\u000c')
                        'u','x' -> {
                            val count=if(escape=='u')4 else 2
                            val value=code.substring(i,(i+count).coerceAtMost(code.length)).takeIf { it.length==count }?.toIntOrNull(16) ?: return null
                            text.append(value.toChar());i+=count
                        }
                        else -> text.append(escape)
                    }
                }
                if(!ended)return null
                tokens += Token(text.toString(),true)
            } else if (c.isLetterOrDigit() || c == '_' || c == '$') {
                val from=i++
                while(i<code.length && (code[i].isLetterOrDigit() || code[i]=='_' || code[i]=='$'))i++
                tokens += Token(code.substring(from,i))
            } else { tokens += Token(c.toString());i++ }
        }
        return tokens
    }
}
