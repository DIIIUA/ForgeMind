package com.forgemind.app.data.model

import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
data class InstructionPreset(val id: String, val name: String, val text: String, val updatedAt: Long)

object InstructionPresetPolicy {
    private fun key(name: String) = name.trim().replace(Regex("\\s+")," ").lowercase(Locale.ROOT)
    fun save(existing: List<InstructionPreset>, id: String?, name: String, text: String,
             now: Long = System.currentTimeMillis(), newId: () -> String = { UUID.randomUUID().toString() }): List<InstructionPreset> {
        val title = name.trim()
        require(title.isNotBlank() && title.length <= 80) { "Имя пресета: от 1 до 80 символов" }
        require(text.isNotBlank()) { "Инструкция пресета пуста" }
        require(id == null || existing.any { it.id == id }) { "Пресет уже удалён. Сохраните новый." }
        require(existing.none { it.id != id && key(it.name) == key(title) }) { "Пресет с таким именем уже существует" }
        val actualId = id ?: newId().also { fresh -> require(fresh.isNotBlank() && existing.none { it.id == fresh }) }
        val value = InstructionPreset(actualId,title,text,now)
        return if (id == null) existing+value else existing.map { if(it.id == id) value else it }
    }
}
