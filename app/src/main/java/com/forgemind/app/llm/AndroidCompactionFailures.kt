package com.forgemind.app.llm

import android.content.Context
import kotlinx.serialization.json.*

object AndroidCompactionFailures {
    fun create(context:Context):CompactionFailureRegistry {
        val prefs=runCatching {(context.applicationContext ?: context).getSharedPreferences("compaction_failures",Context.MODE_PRIVATE)}.getOrNull()
        return CompactionFailureRegistry(object:CompactionFailurePersistence {
            override fun read():Map<String,String> {
                val json=prefs?.getString("blocked","{}") ?: return emptyMap()
                return Json.parseToJsonElement(json).jsonObject.mapValues {(_,v)->v.jsonPrimitive.content}
            }
            override fun write(failures:Map<String,String>):Boolean {
                val value=JsonObject(failures.mapValues {JsonPrimitive(it.value)}).toString()
                return prefs?.edit()?.putString("blocked",value)?.commit()==true
            }
        })
    }
}
