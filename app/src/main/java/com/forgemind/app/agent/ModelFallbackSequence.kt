package com.forgemind.app.agent

/**
 * Linear retry schedule for generation errors on the active model before offering/performing a model switch:
 * 7 failed generation attempts total, with 6 increasing waits between attempts:
 * 1s, 6s, 11s, 16s, 21s, 26s (+5s step).
 */
object GenerationRetryPolicy {
    const val MAX_ATTEMPTS_BEFORE_FALLBACK = 7
    const val INITIAL_DELAY_SECONDS = 1
    const val DELAY_INCREMENT_SECONDS = 5

    /** Returns wait duration in seconds before the next retry after [failedAttempts] failures, or null once 7 attempts have failed. */
    fun nextRetryDelaySeconds(failedAttempts: Int): Int? {
        if (failedAttempts < 1 || failedAttempts >= MAX_ATTEMPTS_BEFORE_FALLBACK) return null
        return INITIAL_DELAY_SECONDS + (failedAttempts - 1) * DELAY_INCREMENT_SECONDS
    }

    fun nextRetryDelayMs(failedAttempts: Int): Long? =
        nextRetryDelaySeconds(failedAttempts)?.times(1000L)

    fun retryDelaysSeconds(): List<Int> =
        (1 until MAX_ATTEMPTS_BEFORE_FALLBACK).mapNotNull { nextRetryDelaySeconds(it) }
}

/** A run-local, ordered ring. Re-entering a model or crossing from local/LAN to an external provider always requires consent. */
data class FallbackModel(
    val providerId: String,
    val modelId: String,
    val isLocal: Boolean = false
) {
    val label: String get() = "$providerId / $modelId"

    companion object {
        fun fromFavorites(tokens: List<String>, providerIds: Set<String>): List<FallbackModel> =
            tokens.mapNotNull { token ->
                val parts = token.split("::", limit = 2)
                if (parts.size != 2) return@mapNotNull null
                val provider = parts[0].trim()
                val model = parts[1].trim()
                if (provider !in providerIds || model.isEmpty()) null else FallbackModel(provider, model)
            }.distinct()

        fun fromFavorites(
            tokens: List<String>,
            configs: Map<String, com.forgemind.app.data.model.ProviderConfig>,
            localOnlyMode: Boolean = false
        ): List<FallbackModel> =
            tokens.mapNotNull { token ->
                val parts = token.split("::", limit = 2)
                if (parts.size != 2) return@mapNotNull null
                val provider = parts[0].trim()
                val model = parts[1].trim()
                val cfg = configs[provider] ?: return@mapNotNull null
                if (model.isEmpty()) return@mapNotNull null
                val local = com.forgemind.app.llm.ProviderLocalityPolicy.isLocalOrPrivate(cfg)
                if (localOnlyMode && !local) return@mapNotNull null
                FallbackModel(provider, model, isLocal = local)
            }.distinctBy { it.providerId to it.modelId }
    }
}

data class FallbackStep(
    val from: FallbackModel,
    val to: FallbackModel,
    val requiresConfirmation: Boolean,
    val mandatoryGuard: Boolean,
    val attempt: Int,
    val failedSwitches: Int,
    val crossesToExternal: Boolean = false
)

class ModelFallbackSequence(
    initial: FallbackModel,
    favorites: List<FallbackModel>,
    private val localOnlyMode: Boolean = false
) {
    private val models = (
        listOf(initial) + favorites.filter { !localOnlyMode || it.isLocal }
    ).distinctBy { it.providerId to it.modelId }
    private var index = 0
    private var switched = false
    private var failedSwitches = 0
    private val attempted = mutableSetOf(initial.providerId to initial.modelId)

    fun afterFailure(askBeforeSwitch: Boolean): FallbackStep? {
        if (models.size < 2) return null
        if (switched) failedSwitches++
        val current = models[index]
        val next = models[(index + 1) % models.size]
        if (localOnlyMode && !next.isLocal) return null
        val crossesToExternal = current.isLocal && !next.isLocal
        val guard = crossesToExternal || failedSwitches >= MAX_FAILED_SWITCHES || (next.providerId to next.modelId) in attempted
        return FallbackStep(
            from = current,
            to = next,
            requiresConfirmation = askBeforeSwitch || guard,
            mandatoryGuard = guard,
            attempt = if (guard) 1 else failedSwitches + 1,
            failedSwitches = failedSwitches,
            crossesToExternal = crossesToExternal
        )
    }

    /** Call only after any required approval; denial leaves the selected model unchanged. */
    fun accept(step: FallbackStep) {
        val current = models[index]
        val next = models[(index + 1) % models.size]
        require(
            step.from.providerId == current.providerId && step.from.modelId == current.modelId &&
                step.to.providerId == next.providerId && step.to.modelId == next.modelId
        )
        if (step.mandatoryGuard) {
            failedSwitches = 0
            attempted.clear()
            attempted += (step.from.providerId to step.from.modelId)
        }
        index = (index + 1) % models.size
        attempted += (step.to.providerId to step.to.modelId)
        switched = true
    }

    fun succeeded() {
        failedSwitches = 0
        switched = false
        attempted.clear()
        attempted += (models[index].providerId to models[index].modelId)
    }

    companion object {
        const val MAX_FAILED_SWITCHES = 3
        const val EVENT_TOOL_NAME = "model_fallback"
        /** A visible note about context handling (for example a failed auto-compaction). */
        const val CONTEXT_NOTICE_TOOL_NAME = "context_notice"
        /** SYSTEM rows shown in the chat but never sent to the model. */
        val UI_EVENT_TOOL_NAMES = setOf(EVENT_TOOL_NAME, CONTEXT_NOTICE_TOOL_NAME, ModelHandoffPolicy.EVENT_TOOL_NAME)
        /** Hidden bookkeeping is neither model instructions nor a visible status banner. */
        val NON_PROMPT_EVENT_TOOL_NAMES = UI_EVENT_TOOL_NAMES + com.forgemind.app.agent.team.AgentTeamPolicy.RECORD_TOOL +
            com.forgemind.app.data.archive.ArchiveCopyLinks.TOOL + com.forgemind.app.agent.team.GroupConversationPolicy.TOOL +
            com.forgemind.app.data.history.ChatLineagePolicy.ORIGIN_TOOL
    }
}
