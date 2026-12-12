package com.forgemind.app.quickcontrols

import com.forgemind.app.data.model.QuickControlBinding
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

interface QuickSettingBackend {
    fun read(family: QuickSettingFamily, targetId: String?): JsonObject?
    fun display(spec: QuickSettingSpec, document: JsonObject): JsonElement = QuickSettingSchema.read(document, spec)
    suspend fun write(spec: QuickSettingSpec, targetId: String?, document: JsonObject)
}

/** Serialize read/modify/write across all windows and the native edge service. */
class QuickSettingStore(private val backend: QuickSettingBackend) {
    private val mutex = Mutex()
    fun read(binding: QuickControlBinding): JsonElement? {
        val spec = QuickSettingSchema.find(binding.id) ?: return null
        return backend.read(spec.family, binding.targetId)?.let { backend.display(spec, it) }
    }
    suspend fun set(binding: QuickControlBinding, value: JsonElement) = edit(binding) { value }
    suspend fun toggle(binding: QuickControlBinding) = edit(binding) { current ->
        require(QuickSettingSchema.find(binding.id)?.kind == QuickSettingKind.BOOLEAN)
        JsonPrimitive(!current.jsonPrimitive.boolean)
    }
    private suspend fun edit(binding: QuickControlBinding, transform: (JsonElement) -> JsonElement) = mutex.withLock {
        val spec = requireNotNull(QuickSettingSchema.find(binding.id)) { "Setting is no longer available" }
        val current = requireNotNull(backend.read(spec.family, binding.targetId)) { "Target is no longer available" }
        val next = QuickSettingSchema.patch(current, binding.id, transform(backend.display(spec, current)))
        backend.write(spec, binding.targetId, next)
    }
}
