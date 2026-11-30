package com.forgemind.app.data.prefs

import android.content.Context
import com.forgemind.app.data.model.InstructionPreset
import com.forgemind.app.data.model.InstructionPresetPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Shared between chats in this installation; applied chat text is a separate saved snapshot. */
class InstructionPresetStore(private val persistence: LocalFeaturePersistence) {
    constructor(context: Context) : this(AndroidLocalFeaturePersistence(context,"instruction_presets"))
    private val json = Json { encodeDefaults = true }
    private val loaded = runCatching { json.decodeFromString<List<InstructionPreset>>(persistence.read() ?: "[]") }
    val loadFailed = loaded.isFailure
    private val mutable = MutableStateFlow(loaded.getOrDefault(emptyList()))
    val presets = mutable.asStateFlow()
    @Synchronized fun save(id: String?, name: String, text: String): InstructionPreset {
        val next=InstructionPresetPolicy.save(mutable.value,id,name,text)
        publish(next)
        return if(id==null) next.last() else next.first {it.id==id}
    }
    @Synchronized fun delete(id: String) { publish(mutable.value.filterNot { it.id == id }) }
    private fun publish(next: List<InstructionPreset>) {
        check(!loadFailed) { "Не удалось прочитать библиотеку пресетов. Исходные данные сохранены." }
        check(persistence.write(json.encodeToString(next))) { "Не удалось сохранить библиотеку пресетов" }
        mutable.value = next
    }
}
