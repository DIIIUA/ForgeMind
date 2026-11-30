package com.forgemind.app.web

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull

/** Literal search in the loaded document, returning bounded snippets instead of transferring the DOM. */
internal object BrowserPageSearch {
    data class Snapshot(val url: String, val title: String, val payload: String) {
        fun overview(): String {
            val results = (Json.parseToJsonElement(payload) as? JsonObject)?.get("results") as? JsonArray
                ?: error("The loaded page returned an invalid search result; inspect this tab separately.")
            val matches = results.map { item ->
                val result = item as? JsonObject
                val query = (result?.get("query") as? JsonPrimitive)?.contentOrNull.orEmpty()
                val hits = result?.get("matches") as? JsonArray
                val first = hits?.firstOrNull() as? JsonObject
                val snippet = (first?.get("text") as? JsonPrimitive)?.contentOrNull.orEmpty().take(90)
                "${query.take(40)}: ${hits?.size ?: 0}${if (result?.get("has_more").toString()=="true") "+" else ""}${if(first != null) " @${first["offset"]}: $snippet" else ""}"
            }
            return "${url.take(180)} | ${matches.joinToString("; ")}"
        }
        fun full(): String = "URL: $url\nTitle: $title\n$payload"
    }
    fun script(queries: List<String>, caseSensitive: Boolean, maxMatches: Int, startOffset: Int, maxChars: Int): String {
        require(queries.isNotEmpty() && queries.size <= 10 && queries.all { it.isNotBlank() && it.length <= 500 }) {
            "Pass 1..10 non-blank search queries, up to 500 characters each."
        }
        require(startOffset >= 0) { "start_offset must be non-negative." }
        val terms = JsonArray(queries.distinct().map(::JsonPrimitive))
        return """
            (function() {
              var text = document.body ? (document.body.innerText || '') : '';
              var terms = $terms, start = $startOffset, limit = ${maxMatches.coerceIn(1,20)};
              var budget = ${maxChars.coerceIn(120,25000)}, results = [];
              for (var q of terms) {
                var re = new RegExp(q.replace(/[.*+?^${'$'}{}()|[\]\\]/g, '\\${'$'}&'), '${if(caseSensitive) "gu" else "giu"}');
                re.lastIndex = start;
                var matches = [], m, more = false, next = null;
                while ((m = re.exec(text)) !== null) {
                  if (matches.length >= limit || budget <= 0) { more = true; next = m.index; break; }
                  var from = Math.max(start, m.index - 90), to = Math.min(text.length, m.index + m[0].length + 150);
                  var snippet = text.slice(from, Math.min(to, from + budget));
                  budget -= snippet.length;
                  matches.push({offset:m.index, end_offset:m.index+m[0].length, text:snippet});
                }
                results.push({query:q, matches:matches, has_more:more, next_start_offset:next});
              }
              return JSON.stringify({scope:'loaded main document visible text; cross-origin frames and unloaded pages are not searched', text_length:text.length, start_offset:start, results:results});
            })()
        """.trimIndent()
    }
}
