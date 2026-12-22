package com.forgemind.app.voice

private val TOOL_CLOSE_REGEX = Regex("(?i)</tool_?calls?\\s*>")
private val BACKTICK_FENCE_CLOSE_REGEX = Regex("```")
private val TILDE_FENCE_CLOSE_REGEX = Regex("~~~")
private val STREAM_MARKER_REGEX = Regex("(?i)(```|~~~)|<tool_?calls?\\b[^>]*>")
private val TOOL_ONLY_MARKER_REGEX = Regex("(?i)<tool_?calls?\\b[^>]*>")
private val SENTENCE_BOUNDARY_REGEX = Regex("[.!?。！？](?=\\s|$)|\\n")
private val UNCERTAIN_TAG_PREFIX_REGEX = Regex(
    "(?i)^<(?:/?(?:t(?:o(?:o(?:l(?:_?(?:c(?:a(?:l(?:l(?:s)?)?)?)?)?)?)?)?)?|h(?:i(?:n(?:k)?)?)?)?|｜(?:D(?:S(?:M(?:L)?)?)?)?)$"
)

private val CLEAN_INVISIBLE_REGEX = Regex("[\\u200B-\\u200F\\u2060\\uFEFF]")
private val CLEAN_NBSP_REGEX = Regex("[\\u00A0\\u202F\\u2000-\\u200A\\u3000]")
private val CLEAN_TOOL_BLOCK_REGEX = Regex("(?is)<tool_?calls?\\b[^>]*>.*?(?:</tool_?calls?>|$)")
private val CLEAN_BACKTICK_FENCE_REGEX = Regex("(?s)```.*?(?:```|$)")
private val CLEAN_TILDE_FENCE_REGEX = Regex("(?s)~~~.*?(?:~~~|$)")
private val CLEAN_MD_IMAGE_REGEX = Regex("!\\[[^]]*]\\([^)]*\\)")
private val CLEAN_MD_LINK_REGEX = Regex("\\[([^]]+)]\\([^)]*\\)")
private val CLEAN_MD_PREFIX_REGEX = Regex("(?m)^\\s*(?:#{1,6}\\s+|>\\s*|[-*+]\\s+|\\d+[.)]\\s+)")
private val CLEAN_HTML_TAG_REGEX = Regex("<[^>]*>")
private val CLEAN_URL_REGEX = Regex("https?://[^\\s)\\]]+")
private val CLEAN_MD_CHARS_REGEX = Regex("[`*~]")
private val CLEAN_PIPE_REGEX = Regex("[|]")
private val CLEAN_UNDERSCORE_REGEX = Regex("(?<!\\p{L})_|_(?!\\p{L})")
private val CLEAN_EMPTY_PARENS_REGEX = Regex("\\(\\s*\\)|\\[\\s*]")
private val CLEAN_ELLIPSIS_REGEX = Regex("…|\\.{2,}")
private val CLEAN_MULTI_BANG_REGEX = Regex("!{2,}")
private val CLEAN_MULTI_Q_REGEX = Regex("\\?{2,}")
private val CLEAN_MULTI_COMMA_REGEX = Regex(",{2,}")
private val CLEAN_WHITESPACE_REGEX = Regex("\\s+")
private val CLEAN_SPACE_BEFORE_PUNCT_REGEX = Regex("\\s+([,.!?;:»”\\)\\]])")
private val CLEAN_SPACE_AFTER_OPEN_REGEX = Regex("([«“\\(\\[])\\s+")
private val CLEAN_MULTI_PUNCT_REGEX = Regex("([.!?])(?:\\s*[.!?])+")

/** Hidden code/protocol blocks stay hidden across arbitrary stream deltas. */
class StreamingSpeechText(
    private val firstChunkChars: Int = Int.MAX_VALUE,
    private val nextChunkChars: Int = Int.MAX_VALUE,
    private val skipCodeBlocks: Boolean = true,
    private val minimumPartialChars: Int = 32
) {
    private val pending = StringBuilder()
    private var fence: String? = null
    private var toolBlock = false
    private var emittedSpeech = false

    /** Preserve one model update as one dispatchable packet; the request layer owns API limits. */
    fun appendReady(delta:String,finish:Boolean=false,flushPartial:Boolean=false):String =
        append(delta,finish,flushPartial).joinToString(" ")

    private fun findUncertainTagStart(): Int? {
        val idx = pending.lastIndexOf("<")
        if (idx < 0 || pending.indexOf(">", idx) >= 0) return null
        val tail = pending.substring(idx)
        // Treat '<' as an incomplete tag ONLY if the trailing fragment actually looks like a
        // split protocol/HTML tag (e.g. "<tool_c", "<think", or a short non-whitespace "<tag"),
        // never for prose/math like "if x < 5 then ..." or "<- arrow".
        if (UNCERTAIN_TAG_PREFIX_REGEX.matches(tail)) return idx
        if (tail.length < 24 && tail.none { it.isWhitespace() } && (tail.length == 1 || tail[1].isLetter() || tail[1] == '/')) {
            return idx
        }
        return null
    }

    fun append(delta: String, finish: Boolean = false, flushPartial: Boolean = false): List<String> {
        if (delta.isNotEmpty()) pending.append(delta)
        val out = mutableListOf<String>()
        fun emit(raw: String) {
            val cleaned = if (skipCodeBlocks) {
                cleanSpeechMarkdown(raw)
            } else {
                cleanSpeechMarkdown(raw.replace("```", "").replace("~~~", ""))
            }
            cleaned.takeIf { it.isNotBlank() }?.let { out.add(it); emittedSpeech = true }
        }
        while (pending.isNotEmpty()) {
            if (fence != null || toolBlock) {
                val close = when {
                    toolBlock -> TOOL_CLOSE_REGEX.find(pending)
                    fence == "```" -> BACKTICK_FENCE_CLOSE_REGEX.find(pending)
                    fence == "~~~" -> TILDE_FENCE_CLOSE_REGEX.find(pending)
                    else -> Regex("(?m)^\\s*${Regex.escape(fence!!)}[^\\n]*(?:\\n|$)").find(pending)
                }
                if (close != null) {
                    pending.delete(0, close.range.last + 1); fence = null; toolBlock = false; continue
                }
                if (finish) pending.clear()
                else if (pending.length > 8192) pending.delete(0, pending.length - 64)
                break
            }
            val marker = (if (skipCodeBlocks) STREAM_MARKER_REGEX else TOOL_ONLY_MARKER_REGEX).find(pending)
            val boundary = SENTENCE_BOUNDARY_REGEX.find(pending)?.range?.first ?: -1
            if (marker != null && (boundary < 0 || marker.range.first <= boundary)) {
                emit(pending.substring(0, marker.range.first))
                val token = marker.value.trimStart()
                pending.delete(0, marker.range.last + 1)
                if (token.startsWith("<")) toolBlock = true else fence = token.take(3)
                continue
            }
            val uncertain = findUncertainTagStart()
            val target = if (emittedSpeech) nextChunkChars else firstChunkChars
            val partialEnd = if (pending.length > target || flushPartial && pending.length >= minimumPartialChars) {
                val safeLimit = minOf(target, pending.length - 1, uncertain ?: Int.MAX_VALUE)
                (safeLimit downTo 1).firstOrNull { pending[it].isWhitespace() } ?: -1
            } else -1
            val end = when {
                partialEnd > 0 && (boundary < 0 || partialEnd < boundary) -> partialEnd + 1
                boundary >= 0 && (uncertain == null || boundary < uncertain) -> boundary + 1
                finish -> pending.length
                pending.length > 8192 && uncertain == null -> pending.lastIndexOf(" ", 4096).takeIf { it > 0 } ?: 4096
                else -> -1
            }
            if (end < 0) {
                if (pending.length > 8192 && uncertain != null && uncertain < pending.length - 64) pending.delete(uncertain, pending.length - 64)
                break
            }
            emit(pending.substring(0, end)); pending.delete(0, end)
        }
        return out
    }
}

fun cleanSpeechMarkdown(raw: String): String = raw
    .replace(CLEAN_INVISIBLE_REGEX, "")
    .replace(CLEAN_NBSP_REGEX, " ")
    .replace(CLEAN_TOOL_BLOCK_REGEX, " ")
    .replace(CLEAN_BACKTICK_FENCE_REGEX, " ")
    .replace(CLEAN_TILDE_FENCE_REGEX, " ")
    .replace(CLEAN_MD_IMAGE_REGEX, " ")
    .replace(CLEAN_MD_LINK_REGEX, "$1")
    .replace(CLEAN_MD_PREFIX_REGEX, "")
    .replace(CLEAN_HTML_TAG_REGEX, " ")
    .replace(CLEAN_URL_REGEX, " ")
    .replace(CLEAN_MD_CHARS_REGEX, "")
    .replace(CLEAN_PIPE_REGEX, " ")
    .replace(CLEAN_UNDERSCORE_REGEX, " ")
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
    .replace(CLEAN_EMPTY_PARENS_REGEX, " ")
    .replace(CLEAN_ELLIPSIS_REGEX, ".")
    .replace(CLEAN_MULTI_BANG_REGEX, "!")
    .replace(CLEAN_MULTI_Q_REGEX, "?")
    .replace(CLEAN_MULTI_COMMA_REGEX, ",")
    .replace(CLEAN_WHITESPACE_REGEX, " ")
    .replace(CLEAN_SPACE_BEFORE_PUNCT_REGEX, "$1")
    .replace(CLEAN_SPACE_AFTER_OPEN_REGEX, "$1")
    .replace(CLEAN_MULTI_PUNCT_REGEX, "$1")
    .trim()
