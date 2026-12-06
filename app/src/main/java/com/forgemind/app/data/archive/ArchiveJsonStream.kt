package com.forgemind.app.data.archive

import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction

/** Grammar-aware framing, not a replacement for typed serialization: at most one record is captured. */
class ArchiveJsonStream(input: InputStream, private val arrays: Set<String>, private val scalars: Set<String>,
    private val checkCancelled: () -> Unit = {}) {
    internal var maxRecordChars: Int = MAX_RECORD_CHARS
    companion object {
        internal const val MAX_RECORD_CHARS = 64 * 1024 * 1024
    }
    private fun append(out: StringBuilder?, c: Char) {
        if (out != null) {
            require(out.length < maxRecordChars) { "Archive JSON record exceeds limit" }
            out.append(c)
        }
    }
    private val reader = InputStreamReader(input, Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))
    private val buffer = CharArray(8192)
    private var offset = 0
    private var size = 0
    var maxCapturedChars: Int = 0; private set
    var records: Long = 0; private set
    private fun peek(): Int {
        if (size < 0) return -1
        if (offset == size) {
            checkCancelled(); size = reader.read(buffer); offset = 0
            if (size < 0) return -1
        }
        return buffer[offset].code
    }
    private fun take(): Int = peek().also { if (it >= 0) offset++ }
    private fun whitespace() { while (true) { when (peek()) { 32,9,10,13 -> take(); else -> return } } }
    private fun expect(char: Char, out: StringBuilder? = null) {
        require(take() == char.code) { "Invalid JSON in archive" }; append(out, char)
    }
    private fun string(out: StringBuilder?, name: Boolean = false) {
        expect('"', out)
        while (true) {
            val char = take(); require(char >= 32) { "Invalid JSON string in archive" }
            append(out, char.toChar())
            if (name) require(out!!.length <= 4096) { "Archive field name is too long" }
            when (char) {
                '"'.code -> return
                '\\'.code -> {
                    val escaped = take(); require(escaped >= 0 && escaped.toChar() in "\"\\/bfnrtu") { "Invalid JSON escape in archive" }
                    append(out, escaped.toChar())
                    if (escaped == 'u'.code) repeat(4) {
                        val hex = take(); require(hex >= 0 && hex.toChar() in "0123456789abcdefABCDEF") { "Invalid Unicode escape in archive" }
                        append(out, hex.toChar())
                    }
                }
            }
        }
    }
    private fun number(out: StringBuilder?) {
        if (peek() == '-'.code) { val sign=take();append(out, sign.toChar()) }
        if (peek() == '0'.code) { val zero=take();append(out, zero.toChar()) }
        else {
            require(peek() in '1'.code..'9'.code) { "Invalid JSON number in archive" }
            while (peek() in '0'.code..'9'.code) { val c=take();append(out, c.toChar()) }
        }
        if (peek() == '.'.code) {
            val c=take();append(out, c.toChar())
            require(peek() in '0'.code..'9'.code)
            while (peek() in '0'.code..'9'.code) { val digit=take();append(out, digit.toChar()) }
        }
        if (peek() == 'e'.code || peek() == 'E'.code) {
            val c=take();append(out, c.toChar())
            if (peek() == '+'.code || peek() == '-'.code) { val sign=take();append(out, sign.toChar()) }
            require(peek() in '0'.code..'9'.code)
            while (peek() in '0'.code..'9'.code) { val digit=take();append(out, digit.toChar()) }
        }
    }
    private fun value(depth: Int, out: StringBuilder?) {
        require(depth <= 256) { "Archive JSON nesting exceeds 256 levels" }
        whitespace()
        when (peek()) {
            '"'.code -> string(out)
            '{'.code -> {
                expect('{',out);whitespace()
                if (peek() != '}'.code) while (true) {
                    string(out);whitespace();expect(':',out);value(depth+1,out);whitespace()
                    if (peek() == '}'.code) break
                    expect(',',out);whitespace()
                }
                expect('}',out)
            }
            '['.code -> {
                expect('[',out);whitespace()
                if (peek() != ']'.code) while (true) {
                    value(depth+1,out);whitespace();if (peek() == ']'.code) break
                    expect(',',out);whitespace()
                }
                expect(']',out)
            }
            't'.code, 'f'.code, 'n'.code -> {
                val literal=when(peek()){'t'.code->"true";'f'.code->"false";else->"null"}
                literal.forEach { expect(it,out) }
            }
            else -> number(out)
        }
    }
    private fun capture(): String {
        val out=StringBuilder();value(1,out)
        maxCapturedChars=maxOf(maxCapturedChars,out.length)
        return out.toString()
    }
    fun visit(field: (String,String)->Unit, record: (String,String)->Unit) {
        whitespace();if(peek()==0xFEFF)take();whitespace();expect('{');whitespace()
        val names=mutableSetOf<String>()
        if (peek() != '}'.code) while (true) {
            val key=StringBuilder();string(key,true)
            val name=Json.decodeFromString<String>(key.toString())
            require(names.add(name) && names.size <= 256) { "Duplicate or excessive archive fields" }
            whitespace();expect(':');whitespace()
            when(name) {
                in arrays -> {
                    expect('[');whitespace()
                    if (peek() != ']'.code) while (true) {
                        checkCancelled();record(name,capture());records++
                        whitespace();if(peek()==']'.code)break
                        expect(',');whitespace()
                    }
                    expect(']')
                }
                in scalars -> field(name,capture())
                else -> value(1,null)
            }
            whitespace();if (peek()=='}'.code)break
            expect(',');whitespace()
        }
        expect('}');whitespace();require(peek()==-1) { "Trailing data after archive JSON" }
    }
}
