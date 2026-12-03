package com.forgemind.app.setup

enum class SetupStep { WELCOME, PERMISSIONS, ENVIRONMENT, MODELS, MCP, VOICE, AGENT, APPEARANCE, REVIEW }
enum class SetupMode { MANUAL, AUTOMATIC }
enum class SetupDisposition { ACTIVE, DEFERRED, COMPLETED }

/**
 * Adaptive onboarding tracks that keep the initial wizard short while leaving every full panel
 * reachable as an optional add-on module.
 */
enum class SetupProfile {
    CHAT_ONLY,
    PHONE_CONTROL,
    DEVELOPER,
    FULL;

    fun wizardSteps(): List<SetupStep> = when (this) {
        CHAT_ONLY -> listOf(SetupStep.WELCOME, SetupStep.MODELS, SetupStep.PERMISSIONS, SetupStep.REVIEW)
        PHONE_CONTROL -> listOf(SetupStep.WELCOME, SetupStep.MODELS, SetupStep.PERMISSIONS, SetupStep.VOICE, SetupStep.REVIEW)
        DEVELOPER -> listOf(SetupStep.WELCOME, SetupStep.MODELS, SetupStep.PERMISSIONS, SetupStep.ENVIRONMENT, SetupStep.MCP, SetupStep.REVIEW)
        FULL -> SetupStep.entries
    }

    fun optionalAddOnSteps(): List<SetupStep> {
        val included = wizardSteps().toSet()
        return SetupStep.entries.filter { it !in included && it != SetupStep.WELCOME && it != SetupStep.REVIEW }
    }

    companion object {
        fun restore(raw: String?): SetupProfile =
            entries.firstOrNull { it.name == raw } ?: DEVELOPER
    }
}

/** Progress is local to this installation; it never changes connection settings or grants. */
data class SetupProgress(
    val step: SetupStep = SetupStep.WELCOME,
    val disposition: SetupDisposition = SetupDisposition.ACTIVE,
    val mode: SetupMode = SetupMode.MANUAL
) {
    val opensAutomatically get() = disposition == SetupDisposition.ACTIVE
    fun visit(step: SetupStep) = copy(step = step, disposition = SetupDisposition.ACTIVE)
    fun defer() = copy(disposition = SetupDisposition.DEFERRED)
    fun complete() = copy(step = SetupStep.REVIEW, disposition = SetupDisposition.COMPLETED)
    fun reopen() = if (disposition == SetupDisposition.COMPLETED) SetupProgress(mode = mode) else visit(step)

    companion object {
        fun restore(step: String?, disposition: String?, mode: String? = null) = SetupProgress(
            SetupStep.entries.firstOrNull { it.name == step } ?: SetupStep.WELCOME,
            SetupDisposition.entries.firstOrNull { it.name == disposition } ?: SetupDisposition.ACTIVE,
            SetupMode.entries.firstOrNull { it.name == mode } ?: SetupMode.MANUAL
        )
    }
}
