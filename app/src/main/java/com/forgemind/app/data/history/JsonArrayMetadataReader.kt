package com.forgemind.app.data.history

import java.io.Reader

/** Streaming projection: skipped argument strings/objects are never materialized. Originals stay intact. */
object JsonArrayMetadataReader {
    fun fields(reader:Reader,wanted:Set<String>):List<Map<String,String>>? = try { Parser(reader).array(wanted) }
        catch(_:IllegalArgumentException) {null}
    private class Parser(reader:Reader) {
        private val input=reader.buffered(8192)
        private var look=input.read()
        private fun next():Int=look.also {look=input.read()}
        private fun ws() {while(look==9 || look==10 || look==13 || look==32) next()}
        private fun expect(c:Char) {ws();require(next()==c.code) {"Invalid JSON metadata"}}
        private fun string(keep:Boolean):String {
            expect('"');val out=if(keep) StringBuilder() else null
            while(true) {
                val c=next();require(c>=32) {"Invalid JSON string"}
                if(c==34) return out?.toString().orEmpty()
                if(c!=92) {out?.append(c.toChar());continue}
                val escaped=when(val e=next()) {
                    34,47,92 ->e.toChar();98 ->'\b';102 ->'\u000c';110 ->'\n';114 ->'\r';116 ->'\t'
                    117 -> {var n=0;repeat(4) {val digit=next().toChar().digitToIntOrNull(16);require(digit!=null);n=n*16+digit};n.toChar()}
                    else ->throw IllegalArgumentException("Invalid JSON escape")
                };out?.append(escaped)
            }
        }
        private fun literal(value:String) {value.forEach {require(next()==it.code)}}
        private fun number(keep:Boolean):String {
            val out=if(keep) StringBuilder() else null
            fun take() {out?.append(look.toChar());next()}
            if(look==45) take()
            if(look==48) take() else {require(look in 49..57);while(look in 48..57) take()}
            if(look==46) {take();require(look in 48..57);while(look in 48..57) take()}
            if(look==69 || look==101) {take();if(look==43 || look==45) take();require(look in 48..57);while(look in 48..57) take()}
            return out?.toString().orEmpty()
        }
        private fun value(depth:Int,keep:Boolean=false):String? {
            ws()
            return when(look) {
                34 ->string(keep)
                110 -> {literal("null");null}
                116 -> {literal("true");if(keep) "true" else null}
                102 -> {literal("false");if(keep) "false" else null}
                123,91 -> {compound();if(keep) throw IllegalArgumentException("Nonprimitive metadata") else null}
                else ->number(keep)
            }
        }
        /** Iterative validation avoids both a DOM allocation and recursion proportional to argument depth. */
        private fun compound() {
            data class Frame(val objectValue:Boolean,var state:Int=0)
            val stack=ArrayDeque<Frame>()
            fun open() {val objectValue=look==123;next();stack.addLast(Frame(objectValue))}
            fun atom() {ws();if(look==123 || look==91) open() else value(0)}
            open()
            while(stack.isNotEmpty()) {
                val f=stack.last();ws()
                if(f.objectValue) when(f.state) {
                    0,4 -> {if(look==125 && f.state==0) {next();stack.removeLast()} else {string(false);f.state=1}}
                    1 -> {expect(':');f.state=2}
                    2 -> {f.state=3;atom()}
                    else -> {if(look==44) {next();f.state=4} else {expect('}');stack.removeLast()}}
                } else when(f.state) {
                    0,2 -> {if(look==93 && f.state==0) {next();stack.removeLast()} else {f.state=1;atom()}}
                    else -> {if(look==44) {next();f.state=2} else {expect(']');stack.removeLast()}}
                }
            }
        }
        fun array(wanted:Set<String>):List<Map<String,String>> {
            val result=mutableListOf<Map<String,String>>();expect('[');ws()
            if(look!=93) while(true) {
                expect('{');val fields=linkedMapOf<String,String>();val invalid=mutableSetOf<String>();ws()
                if(look!=125) while(true) {
                    val key=string(true);expect(':');ws();val complex=look==123 || look==91
                    val data=value(1,key in wanted && !complex)
                    if(key in wanted) {
                        if(complex) invalid+=key else invalid-=key
                        if(data==null) fields.remove(key) else fields[key]=data
                    }
                    ws();if(look!=44) break;next()
                }
                expect('}');require(invalid.isEmpty());result+=fields;ws();if(look!=44) break;next()
            }
            expect(']');ws();require(look==-1) {"Trailing JSON data"};return result
        }
    }
}
