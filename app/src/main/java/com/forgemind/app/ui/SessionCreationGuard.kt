package com.forgemind.app.ui

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coalesces rapid "New chat" taps while a Room session insert is in flight so
 * tapping multiple times during a busy DB queue never creates duplicate chats.
 */
internal class SessionCreationGuard {
    private val inFlight = AtomicBoolean(false)

    fun tryAcquire(): Boolean = inFlight.compareAndSet(false, true)

    fun release() {
        inFlight.set(false)
    }

    val isInFlight: Boolean
        get() = inFlight.get()
}
