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
        textPrimary = "#C9CDD3",
        textSecondary = "#9197A1",
        textTertiary = "#7F858F",
        textDisabled = "#5C6169",
        success = "#74B58C",
        warning = "#C9A45C",
        danger = "#D07F7F"
    )

    val SAGE = ThemeTextPalette(
        textPrimary = "#C8CEC4",
        textSecondary = "#959D90",
        textTertiary = "#80887C",
        textDisabled = "#5E655A",
        success = "#7DB98F",
        warning = "#C9A45C",
        danger = "#D07F7F"
    )

    val WARM_DUSK = ThemeTextPalette(
        textPrimary = "#D2CABB",
        textSecondary = "#A1988A",
        textTertiary = "#8C8476",
        textDisabled = "#655E53",
        success = "#93B884",
        warning = "#D1AE62",
        danger = "#D4826F"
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
