package com.forgemind.app.voice.realtime

import kotlinx.serialization.json.*

/** Compatible models sometimes encode an object directly despite a string schema. Same validation follows. */
internal object VoiceToolArguments {
    fun decode(value: JsonElement?): JsonObject? = when(value) {
        is JsonObject -> value
        is JsonPrimitive -> if(value.isString) runCatching {
            Json.parseToJsonElement(value.content) as? JsonObject
        }.getOrNull() else null
        else -> null
    }
}
