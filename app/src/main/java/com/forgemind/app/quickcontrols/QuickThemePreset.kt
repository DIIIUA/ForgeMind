package com.forgemind.app.quickcontrols

import com.forgemind.app.data.model.UiThemeSettings
import com.forgemind.app.ui.screens.settings.UI_THEME_PRESETS

internal fun applyQuickThemePreset(id: String, current: UiThemeSettings): UiThemeSettings {
    val p = UI_THEME_PRESETS.firstOrNull { it.id == id } ?: error("Theme is unavailable")
    val next = current.copy(presetId = p.id, bgDeepHex = p.bgDeepHex, surfaceDarkHex = p.surfaceDarkHex,
        surfaceAlpha = 1f, surfaceCardHex = p.surfaceCardHex, cardAlpha = 1f,
        userBubbleHex = p.userBubbleHex, userBubbleAlpha = .96f, aiBubbleHex = p.aiBubbleHex, aiBubbleAlpha = 1f,
        accentHex = p.accentHex, accentAlpha = 1f, borderHex = p.borderHex, borderAlpha = 1f,
        textPrimaryHex = null, textSecondaryHex = null, textTertiaryHex = null,
        successHex = null, warningHex = null, dangerHex = null)
    return p.terminal?.let { next.copy(terminalPreset = it.id, terminalBgHex = it.bgHex,
        terminalBgAlpha = 1f, terminalTextHex = it.textHex, terminalPromptHex = it.promptHex) } ?: next
}
