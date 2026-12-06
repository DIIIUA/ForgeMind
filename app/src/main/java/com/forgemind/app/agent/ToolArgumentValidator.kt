package com.forgemind.app.agent

import kotlinx.serialization.json.*

object ToolArgumentValidator {
    fun validate(raw: String, schema: JsonObject?): String? = try {
        require(raw.length <= 256_000) { "Arguments exceed maximum allowed size" }
        val value = Json.parseToJsonElement(raw)
        require(value is JsonObject) { "Arguments must be a JSON object" }
        if (schema != null) check(value, schema, "$", 0)
        null
    } catch (failure: Exception) { failure.message ?: "Invalid arguments" }

    private fun check(value: JsonElement, schema: JsonObject, path: String, depth: Int) {
        require(depth <= 24) { "$path: nesting too deep" }
        (schema["enum"] as? JsonArray)?.let { require(value in it) { "$path: value is not in allowed enum" } }
        val type = (schema["type"] as? JsonPrimitive)?.contentOrNull
        val primitive = value as? JsonPrimitive
        val matches = when (type) {
            "object" -> value is JsonObject
            "array" -> value is JsonArray
            "string" -> primitive?.isString == true
            "boolean" -> primitive?.isString == false && primitive.booleanOrNull != null
            "integer" -> primitive?.isString == false && primitive.longOrNull != null
            "number" -> primitive?.isString == false && primitive.doubleOrNull?.isFinite() == true
            "null" -> value == JsonNull
            else -> true
        }
        require(matches) { "$path: expected $type" }
        if (value is JsonObject) {
            (schema["required"] as? JsonArray)?.forEach {
                require((it as JsonPrimitive).content in value) { "$path: missing required parameter '${it.content}'" }
            }
            val properties = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
            if ((schema["additionalProperties"] as? JsonPrimitive)?.booleanOrNull == false) {
                val unknown = value.keys.filter { it !in properties }
                require(unknown.isEmpty()) { "$path: unknown parameter(s): ${unknown.joinToString(", ")}" }
            }
            value.forEach { (key, item) -> (properties[key] as? JsonObject)?.let { check(item, it, "$path.$key", depth + 1) } }
        }
        if (value is JsonArray) {
            (schema["minItems"] as? JsonPrimitive)?.intOrNull?.let { require(value.size >= it) { "$path: at least $it items required" } }
            (schema["maxItems"] as? JsonPrimitive)?.intOrNull?.let { require(value.size <= it) { "$path: at most $it items allowed" } }
            (schema["items"] as? JsonObject)?.let { child ->
                value.forEachIndexed { index, item -> check(item, child, "$path[$index]", depth + 1) }
            }
        }
        if (primitive?.isString == false) primitive.doubleOrNull?.let { n ->
            (schema["minimum"] as? JsonPrimitive)?.doubleOrNull?.let { require(n >= it) { "$path: must be >= $it" } }
            (schema["maximum"] as? JsonPrimitive)?.doubleOrNull?.let { require(n <= it) { "$path: must be <= $it" } }
        }
    }
}
