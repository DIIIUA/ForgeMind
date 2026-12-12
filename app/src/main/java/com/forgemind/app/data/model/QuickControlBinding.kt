package com.forgemind.app.data.model

import kotlinx.serialization.Serializable

/** targetId == null follows the current chat/provider. A fixed target never falls back to another. */
@Serializable
data class QuickControlBinding(val id: String, val targetId: String? = null) {
    fun normalized() = copy(id = id.trim().take(256), targetId = targetId?.trim()?.takeIf { it.isNotEmpty() }?.take(256))
}
