package com.forgemind.app.data.model

/**
 * Text and status colours of a theme.
 *
 * Older presets never stored text colours, so a missing value resolves through the preset id;
 * unknown and custom presets keep the original Graphite text ([LEGACY]).
 * Comfort presets target about 11–12:1 for body text, ≥5.5:1 for secondary and ≥4.5:1 for captions
 * on cards: readable without the glare of near-white on near-black.
 */
data class ThemeTextPalette(
    val textPrimary: String,
    val textSecondary: String,
    val textTertiary: String,
    val textDisabled: String,
    val success: String,
    val warning: String,
    val danger: String
)

object ThemePalettes {
    const val SOFT_GRAPHITE_ID = "forge_soft_graphite"
    const val SAGE_ID = "forge_sage"
    const val WARM_DUSK_ID = "forge_warm_dusk"

    val LEGACY = ThemeTextPalette(
        textPrimary = "#ECEEF2",
        textSecondary = "#A3AAB8",
        textTertiary = "#858D9C",
        textDisabled = "#6A7180",
        success = "#43D18C",
        warning = "#F2B33D",
        danger = "#FF6B6B"
    )

    val SOFT_GRAPHITE = ThemeTextPalette(
        textPrimary = "#D6DAE1",
        textSecondary = "#A4AAB5",
        textTertiary = "#9298A3",
        textDisabled = "#6E737C",
        success = "#7FC79A",
        warning = "#E3B565",
        danger = "#E58A8A"
    )

    val SAGE = ThemeTextPalette(
        textPrimary = "#D5D9CC",
        textSecondary = "#A9B0A1",
        textTertiary = "#959D8F",
        textDisabled = "#70776C",
        success = "#8BC79A",
        warning = "#E3B565",
        danger = "#E58A8A"
    )

    val WARM_DUSK = ThemeTextPalette(
        textPrimary = "#E0D8C8",
        textSecondary = "#B0A796",
        textTertiary = "#9C9484",
        textDisabled = "#776F62",
        success = "#9CC08A",
        warning = "#E8C26A",
        danger = "#E58A7A"
    )

    fun forPreset(presetId: String): ThemeTextPalette = when (presetId) {
        SOFT_GRAPHITE_ID -> SOFT_GRAPHITE
        SAGE_ID -> SAGE
        WARM_DUSK_ID -> WARM_DUSK
        else -> LEGACY
    }

    /** Text and status colours to use: an explicit value wins, otherwise the preset's own palette. */
    fun resolve(settings: UiThemeSettings): ThemeTextPalette {
        val base = forPreset(settings.presetId)
        return ThemeTextPalette(
            textPrimary = settings.textPrimaryHex ?: base.textPrimary,
            textSecondary = settings.textSecondaryHex ?: base.textSecondary,
            textTertiary = settings.textTertiaryHex ?: base.textTertiary,
            textDisabled = base.textDisabled,
            success = settings.successHex ?: base.success,
            warning = settings.warningHex ?: base.warning,
            danger = settings.dangerHex ?: base.danger
        )
    }
}
