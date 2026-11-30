package com.forgemind.app.data.prefs

import android.content.Context
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.ToolApprovalOverride
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class ChatPermissionStore(private val persistence: LocalFeaturePersistence) {
    constructor(context: Context) : this(AndroidLocalFeaturePersistence(context,"chat_approval_policies"))
    private val json = Json { encodeDefaults = true }
    private val loaded = runCatching { json.decodeFromString<Map<String,ToolApprovalOverride>>(persistence.read() ?: "{}") }
    val loadFailed = loaded.isFailure
    private val mutable = MutableStateFlow(loaded.getOrDefault(emptyMap()))
    val policies = mutable.asStateFlow()

    fun effective(sessionId: String, global: AgentSettings): AgentSettings =
        if (loadFailed) ToolApprovalOverride().applyTo(global)
        else mutable.value[sessionId]?.applyTo(global) ?: global

    @Synchronized fun set(sessionId: String, policy: ToolApprovalOverride?) {
        require(sessionId.isNotBlank())
        check(!loadFailed) { "Не удалось прочитать разрешения чатов. Исходные настройки сохранены." }
        val next = if (policy == null) mutable.value-sessionId else mutable.value+(sessionId to policy)
        check(persistence.write(json.encodeToString(next))) { "Не удалось сохранить разрешения чата" }
        mutable.value = next
    }
}
