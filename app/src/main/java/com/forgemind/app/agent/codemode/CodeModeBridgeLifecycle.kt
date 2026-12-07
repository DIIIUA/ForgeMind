package com.forgemind.app.agent.codemode

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*

/** Bridge calls inherit run/pause/budget/diagnostic context and remain children of the caller. */
object CodeModeBridgeLifecycle {
    const val DEFAULT_CLOSE_GRACE_MS = 2_500L

    fun create(parent: CoroutineContext, dispatcher: CoroutineDispatcher = Dispatchers.IO): CoroutineScope =
        CoroutineScope(parent + SupervisorJob(parent[Job]) + dispatcher)

    /**
     * Cancel in-flight bridge children and wait up to [graceTimeoutMs] for cooperative
     * cancellation checkpoints to finish before returning or destroying the WebView.
     *
     * Bounding the join prevents a hung native/JNI or OOM-stalled inner tool call from
     * blocking `codemode_execute` teardown and deadlocking Stop/follow-up turns forever.
     */
    suspend fun close(
        scope: CoroutineScope,
        graceTimeoutMs: Long = DEFAULT_CLOSE_GRACE_MS
    ): Boolean = withContext(NonCancellable) {
        val job = scope.coroutineContext[Job] ?: return@withContext true
        job.cancel()
        if (graceTimeoutMs <= 0L) {
            return@withContext job.isCompleted
        }
        withTimeoutOrNull(graceTimeoutMs) {
            job.join()
            true
        } ?: false
    }
}
