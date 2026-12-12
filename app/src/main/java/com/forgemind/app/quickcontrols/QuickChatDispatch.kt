package com.forgemind.app.quickcontrols

object QuickChatDispatch {
    fun stillRelevant(originSessionId: String?, currentSessionId: String?, targetSessionId: String): Boolean =
        currentSessionId == originSessionId || currentSessionId == targetSessionId
    fun matches(request: QuickChatRequest, sessionId: String?, windowed: Boolean, topWindow: Boolean) =
        request.sessionId == sessionId && request.windowed == windowed && topWindow
}
