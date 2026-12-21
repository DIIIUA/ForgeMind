package com.forgemind.app.edge

/** Restore after an external app returns Home, but respect Home pressed directly in our stage. */
class EdgeExternalReturn {
    private var armed = false
    private var externalSeen = false
    fun observe(stageVisible: Boolean, hasOpenWindows: Boolean, foreground: String?, own: String, home: String?): Boolean {
        if (!hasOpenWindows) { armed = false; externalSeen = false; return false }
        if (stageVisible) { armed = true; externalSeen = false; return false }
        if (!armed || foreground.isNullOrBlank() || foreground == own) return false
        if (foreground == home) {
            val restore = externalSeen
            armed = false; externalSeen = false
            return restore
        }
        externalSeen = true
        return false
    }
}
