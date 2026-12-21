package com.forgemind.app.edge

/** Sticky recreation restores user-enabled buttons only, never a prior command, chat action or recording. */
internal object EdgeServiceLifecyclePolicy {
    fun restoreNullStart(wasActive: Boolean, overlaysAllowed: Boolean): Boolean = wasActive && overlaysAllowed
}
