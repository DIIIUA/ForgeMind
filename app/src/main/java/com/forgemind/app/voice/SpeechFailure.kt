package com.forgemind.app.voice

import android.content.Context
import com.forgemind.app.R
import kotlinx.serialization.json.*
import okhttp3.Response

/** Finite diagnostics only: never expose provider prose, request data, headers or URLs. */
internal object SpeechFailure {
    fun http(kind:String,response:Response,openRouter:Boolean=false,webSocket:Boolean=false):String {
        require(kind in setOf("STT","TTS"))
        if(response.code !in setOf(402,429)) return if(webSocket) "${kind}_WEBSOCKET_HTTP_${response.code}" else "$kind HTTP ${response.code}"
        val source=if(openRouter) runCatching {
            val body=Json.parseToJsonElement(response.peekBody(8192).string()) as? JsonObject
            val error=body?.get("error") as? JsonObject
            val metadata=error?.get("metadata") as? JsonObject
            (metadata?.get("limit_source") as? JsonPrimitive)?.contentOrNull
        }.getOrNull() else null
        val suffix=when(source) {
            "openrouter_free_tier_per_minute" -> "_FREE_RATE"
            "upstream_provider_shared_pool" -> "_UPSTREAM_CAPACITY"
            "openrouter_in_flight_budget" -> "_IN_FLIGHT_BUDGET"
            "openrouter_key_limit" -> "_KEY_LIMIT"
            "openrouter_credits" -> "_CREDITS"
            else -> ""
        }
        return kind + (if(webSocket) "_WEBSOCKET" else "") + "_HTTP_${response.code}" + suffix
    }

    fun localized(context:Context,code:String?):String? {
        if(code=="TTS_VOICE_REQUIRED") return context.getString(R.string.speech_error_voice_required)
        val m=Regex("^(STT|TTS)(?:_WEBSOCKET)?(?:_| )HTTP(?:_| )(402|429)(?:_([A-Z_]+))?$").matchEntire(code.orEmpty()) ?: return null
        val res=when(m.groupValues[3]) {
            "FREE_RATE" -> R.string.speech_error_free_rate
            "UPSTREAM_CAPACITY" -> R.string.speech_error_upstream_capacity
            "IN_FLIGHT_BUDGET" -> R.string.speech_error_inflight_budget
            "KEY_LIMIT" -> R.string.speech_error_key_limit
            "CREDITS" -> R.string.speech_error_credits
            else -> if(m.groupValues[2]=="429") R.string.speech_error_rate else R.string.speech_error_budget
        }
        return context.getString(res,m.groupValues[1],m.groupValues[2])
    }
}
