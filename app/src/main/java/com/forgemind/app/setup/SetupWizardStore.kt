package com.forgemind.app.setup

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class SetupWizardStore(context: Context) {
    // Separate from portable settings: restoring .fms must not dismiss a guide on a new phone.
    private val prefs = context.getSharedPreferences("forgemind_setup", Context.MODE_PRIVATE)
    private val _progress = MutableStateFlow(SetupProgress.restore(
        prefs.getString("step", null), prefs.getString("disposition", null), prefs.getString("mode", null)))
    val progress = _progress.asStateFlow()

    private val _edgeTutorialCompleted = MutableStateFlow(
        prefs.getBoolean("edge_tutorial_completed", false)
    )
    val edgeTutorialCompleted = _edgeTutorialCompleted.asStateFlow()

    private val _profile = MutableStateFlow(SetupProfile.restore(prefs.getString("profile", null)))
    val profile = _profile.asStateFlow()

    fun setProfile(profile: SetupProfile) {
        prefs.edit().putString("profile", profile.name).apply()
        _profile.value = profile
    }

    private fun save(value: SetupProgress) {
        prefs.edit().putString("step", value.step.name)
            .putString("disposition", value.disposition.name).putString("mode", value.mode.name).apply()
        _progress.value = value
    }

    fun visit(step: SetupStep) = save(_progress.value.visit(step))
    fun defer() = save(_progress.value.defer())
    fun complete() = save(_progress.value.complete())
    fun reopen() = save(_progress.value.reopen())
    fun mode(mode: SetupMode) = save(_progress.value.copy(mode = mode))

    fun markEdgeTutorialCompleted() {
        prefs.edit().putBoolean("edge_tutorial_completed", true).apply()
        _edgeTutorialCompleted.value = true
    }

    fun resetEdgeTutorial() {
        prefs.edit().putBoolean("edge_tutorial_completed", false).apply()
        _edgeTutorialCompleted.value = false
    }

    /** Resets only local wizard/tutorial flags to simulate a clean first launch without erasing user data. */
    fun resetForFirstRun() {
        prefs.edit()
            .putString("step", SetupStep.WELCOME.name)
            .putString("disposition", SetupDisposition.ACTIVE.name)
            .putBoolean("edge_tutorial_completed", false)
            .apply()
        _edgeTutorialCompleted.value = false
        _progress.value = SetupProgress(
            step = SetupStep.WELCOME,
            disposition = SetupDisposition.ACTIVE,
            mode = _progress.value.mode
        )
    }

    val preparationAttempted get() = prefs.getBoolean("termux_preparation_attempted", false)
    fun recordPreparationAttempt() {
        check(prefs.edit().putBoolean("termux_preparation_attempted", true).commit())
    }
}
