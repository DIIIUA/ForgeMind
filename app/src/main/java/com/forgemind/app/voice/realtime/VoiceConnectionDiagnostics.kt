package com.forgemind.app.voice.realtime

import java.util.concurrent.atomic.AtomicLong

/** Numeric local diagnostics only. Never emit a reason, endpoint, model ID, text or header. */
class VoiceConnectionDiagnostics(private val sink:(String)->Unit,
    private val now:()->Long={System.nanoTime()/1_000_000}) {
    enum class Phase { CREATED, OPENING, SETUP, READY, HISTORY, LIVE }
    enum class Reason { UNKNOWN, SCHEMA, CONTEXT, AUTH, QUOTA, MODEL, SERVER, NETWORK, SETTINGS, AUDIO, LOCAL_STOP, PROVIDER_POLICY, INVALID_REQUEST }
    private val operation=sequence.incrementAndGet()
    private val started=now()
    private var phase=Phase.CREATED
    @Synchronized fun mark(next:Phase,chars:Int=0) {
        if(next==phase) return
        phase=next;emit(1,0,Reason.UNKNOWN,chars)
    }
    @Synchronized fun closed(code:Int,reason:String) {emit(2,code,reasonClass(reason),0)}
    @Synchronized fun failed(code:String) {
        val number=Regex("(?:voice_connection_closed_|http_)([0-9]{3,4})").matchEntire(code)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        emit(3,number,failureClass(code),0)
    }
    @Synchronized fun localStop() {emit(4,1000,Reason.LOCAL_STOP,0)}
    private fun emit(event:Int,code:Int,reason:Reason,chars:Int) {
        sink(remember("FM_LIVE_V1 op=$operation event=$event phase=${phase.ordinal} code=$code reason=${reason.ordinal} chars=${chars.coerceAtLeast(0)} ms=${(now()-started).coerceAtLeast(0)}"))
    }
    companion object {
        private val sequence=AtomicLong()
        private val recent=ArrayDeque<String>()
        @Synchronized fun remember(line:String):String {
            require(Regex("FM_(LIVE|MODE|ROUTE|CONTROLLER|ENTRY|CONTEXT)_V1( [a-z_]+=[0-9]+)+").matches(line)) {"numeric_live_diagnostic_required"}
            if(recent.size>=192) recent.removeFirst()
            recent.addLast(line)
            return line
        }
        @Synchronized fun snapshot():List<String> = recent.toList()
        /** Sources: 0 request size estimate, 1 provider, 2..6 displayed SparkUsageSource. */
        fun context(connection:Long,source:Int,tokens:Int,window:Int) {
            require(connection>=0 && source in 0..6)
            remember("FM_CONTEXT_V1 connection=$connection source=$source tokens=${tokens.coerceAtLeast(0)} window=${window.coerceAtLeast(0)}")
        }
        internal fun prompt(connection: Long, usage: VoiceEvent.ContextUsage, accepted: Boolean) {
            remember(buildString {
                append("FM_CONTEXT_V1 connection=$connection source=7 tokens=${usage.inputTokens} accepted=${if (accepted) 1 else 0}")
                usage.textTokens?.let { append(" text_tokens=$it") }
                usage.audioTokens?.let { append(" audio_tokens=$it") }
                usage.toolTokens?.let { append(" tool_tokens=$it") }
                usage.cachedTokens?.let { append(" cached_tokens=$it") }
            })
        }
        fun closeFailureCode(code: Int, reason: String): String =
            if (reasonClass(reason) == Reason.QUOTA) "voice_quota_exceeded" else "voice_connection_closed_$code"
        fun reasonClass(reason:String):Reason {
            val text=reason.lowercase()
            return when {
                listOf("functiondeclarations","function_declarations","parameters","schema","unknown name").any(text::contains)->Reason.SCHEMA
                listOf("context","token limit","input too long","maximum input","too many tokens").any(text::contains)->Reason.CONTEXT
                listOf("unauthenticated","permission_denied","invalid api key","api_key").any(text::contains)->Reason.AUTH
                listOf("quota","resource_exhausted","rate limit","concurrent session","too many sessions","session limit").any(text::contains)->Reason.QUOTA
                listOf("model not found","model is not supported","unsupported model").any(text::contains)->Reason.MODEL
                listOf("internal error","unavailable","server error").any(text::contains)->Reason.SERVER
                listOf("policy violation","safety","prohibited content","blocked content").any(text::contains)->Reason.PROVIDER_POLICY
                listOf("invalid_argument","invalid argument").any(text::contains)->Reason.INVALID_REQUEST
                else->Reason.UNKNOWN
            }
        }
        fun failureClass(code:String?):Reason=when {
            code=="voice_settings_changed"->Reason.SETTINGS
            code in setOf("voice_audio_unavailable","voice_capture_failed","voice_playback_failed","voice_foreground_unavailable")->Reason.AUDIO
            code in setOf("invalid_api_key","authentication_error","permission_denied","http_401","http_403","voice_key_missing")->Reason.AUTH
            code in setOf("http_429", "voice_quota_exceeded")->Reason.QUOTA
            code=="model_not_found"->Reason.MODEL
            code in setOf("voice_connection_failed","voice_connection_lost","voice_connection_closed")->Reason.NETWORK
            else->Reason.UNKNOWN
        }
    }
}
