package com.forgemind.app.agent.codemode

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*

/** Bridge calls inherit run/pause/budget/diagnostic context and remain children of the caller. */
object CodeModeBridgeLifecycle {
    fun create(parent: CoroutineContext, dispatcher: CoroutineDispatcher = Dispatchers.IO): CoroutineScope =
        CoroutineScope(parent + SupervisorJob(parent[Job]) + dispatcher)

    /** Finish cancellation checkpoints before returning or destroying the WebView. */
    suspend fun close(scope: CoroutineScope) = withContext(NonCancellable) {
        scope.coroutineContext[Job]?.cancelAndJoin()
        Unit
    }
}
