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
    val danger: String,
    val secondaryAccent: String? = null
)

object ThemePalettes {
    const val GITHUB_DARK_ID = "github_dark"
    const val GITHUB_LIGHT_ID = "github_light"
    const val DRACULA_ID = "dracula"
    const val NORD_ID = "nord"
    const val CATPPUCCIN_MOCHA_ID = "catppuccin_mocha"
    const val CATPPUCCIN_LATTE_ID = "catppuccin_latte"
    const val SOLARIZED_DARK_ID = "solarized_dark"
    const val SOLARIZED_LIGHT_ID = "solarized_light"

    const val SOFT_GRAPHITE_ID = "forge_soft_graphite"
    const val SAGE_ID = "forge_sage"
    const val WARM_DUSK_ID = "forge_warm_dusk"
    const val OBSIDIAN_INDIGO_ID = "forge_obsidian_indigo"
    const val MIDNIGHT_EMERALD_ID = "forge_midnight_emerald"
    const val ROYAL_AMETHYST_ID = "forge_royal_amethyst"
    const val COPPER_ESPRESSO_ID = "forge_copper_espresso"
    const val NORDIC_FROST_ID = "forge_nordic_frost"
    const val ROSE_QUARTZ_ID = "forge_rose_quartz"
    const val OLED_BLACK_ID = "oled_black"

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

    val OBSIDIAN_INDIGO = ThemeTextPalette(
        textPrimary = "#EEF2F9",
        textSecondary = "#9CA8BE",
        textTertiary = "#7C89A1",
        textDisabled = "#566177",
        success = "#34D399",
        warning = "#F5B841",
        danger = "#F87171",
        secondaryAccent = "#38BDF8"
    )

    val MIDNIGHT_EMERALD = ThemeTextPalette(
        textPrimary = "#EAF7F2",
        textSecondary = "#93B5A8",
        textTertiary = "#749689",
        textDisabled = "#4E6B60",
        success = "#34D399",
        warning = "#FBBF24",
        danger = "#FB7185",
        secondaryAccent = "#2DD4BF"
    )

    val ROYAL_AMETHYST = ThemeTextPalette(
        textPrimary = "#F2EEFA",
        textSecondary = "#AAA0C4",
        textTertiary = "#8A7FA6",
        textDisabled = "#62587B",
        success = "#4ADE80",
        warning = "#F5B841",
        danger = "#FB7185",
        secondaryAccent = "#C084FC"
    )

    val COPPER_ESPRESSO = ThemeTextPalette(
        textPrimary = "#F5EFE6",
        textSecondary = "#B8AA99",
        textTertiary = "#978979",
        textDisabled = "#6B5F52",
        success = "#6EE7B7",
        warning = "#F6C177",
        danger = "#F87171",
        secondaryAccent = "#F6C177"
    )

    val NORDIC_FROST = ThemeTextPalette(
        textPrimary = "#EDF2F8",
        textSecondary = "#9BA9BE",
        textTertiary = "#7E8DA3",
        textDisabled = "#59667A",
        success = "#4ADE80",
        warning = "#FACC15",
        danger = "#F87171",
        secondaryAccent = "#7DD3FC"
    )

    val ROSE_QUARTZ = ThemeTextPalette(
        textPrimary = "#FAF0F6",
        textSecondary = "#BD9FB2",
        textTertiary = "#9B7E91",
        textDisabled = "#6E5766",
        success = "#4ADE80",
        warning = "#FBBF24",
        danger = "#FB7185",
        secondaryAccent = "#F472B6"
    )

    val OLED_PITCH = ThemeTextPalette(
        textPrimary = "#F1F5F9",
        textSecondary = "#94A3B8",
        textTertiary = "#76869C",
        textDisabled = "#4E5B6E",
        success = "#34D399",
        warning = "#FBBF24",
        danger = "#F87171",
        secondaryAccent = "#818CF8"
    )

    val GITHUB_DARK = ThemeTextPalette(
        textPrimary = "#F0F6FC",
        textSecondary = "#B1BAC4",
        textTertiary = "#8C959F",
        textDisabled = "#8C959F",
        success = "#3FB950",
        warning = "#D29922",
        danger = "#F85149",
        secondaryAccent = "#58A6FF"
    )

    val GITHUB_LIGHT = ThemeTextPalette(
        textPrimary = "#1F2328",
        textSecondary = "#57606A",
        textTertiary = "#656D76",
        textDisabled = "#656D76",
        success = "#1A7F37",
        warning = "#9A6700",
        danger = "#CF222E",
        secondaryAccent = "#0550AE"
    )

    val DRACULA = ThemeTextPalette(
        textPrimary = "#F8F8F2",
        textSecondary = "#D5D6DE",
        textTertiary = "#A6ACCD",
        textDisabled = "#A6ACCD",
        success = "#50FA7B",
        warning = "#F1FA8C",
        danger = "#FF5555",
        secondaryAccent = "#8BE9FD"
    )

    val NORD = ThemeTextPalette(
        textPrimary = "#ECEFF4",
        textSecondary = "#D8DEE9",
        textTertiary = "#B4BECE",
        textDisabled = "#B4BECE",
        success = "#A3BE8C",
        warning = "#EBCB8B",
        danger = "#BF616A",
        secondaryAccent = "#81A1C1"
    )

    val CATPPUCCIN_MOCHA = ThemeTextPalette(
        textPrimary = "#CDD6F4",
        textSecondary = "#BAC2DE",
        textTertiary = "#A6ADC8",
        textDisabled = "#A6ADC8",
        success = "#A6E3A1",
        warning = "#F9E2AF",
        danger = "#F38BA8",
        secondaryAccent = "#89DCEB"
    )

    val CATPPUCCIN_LATTE = ThemeTextPalette(
        textPrimary = "#4C4F69",
        textSecondary = "#5C5F77",
        textTertiary = "#6C6F85",
        textDisabled = "#6C6F85",
        success = "#40A02B",
        warning = "#DF8E1D",
        danger = "#D20F39",
        secondaryAccent = "#1E66F5"
    )

    val SOLARIZED_DARK = ThemeTextPalette(
        textPrimary = "#EEE8D5",
        textSecondary = "#93A1A1",
        textTertiary = "#839496",
        textDisabled = "#839496",
        success = "#859900",
        warning = "#B58900",
        danger = "#DC322F",
        secondaryAccent = "#2AA198"
    )

    val SOLARIZED_LIGHT = ThemeTextPalette(
        textPrimary = "#073642",
        textSecondary = "#586E75",
        textTertiary = "#657B83",
        textDisabled = "#657B83",
        success = "#859900",
        warning = "#B58900",
        danger = "#DC322F",
        secondaryAccent = "#2AA198"
    )

    fun forPreset(presetId: String): ThemeTextPalette = when (presetId) {
        GITHUB_DARK_ID -> GITHUB_DARK
        GITHUB_LIGHT_ID -> GITHUB_LIGHT
        DRACULA_ID -> DRACULA
        NORD_ID -> NORD
        CATPPUCCIN_MOCHA_ID -> CATPPUCCIN_MOCHA
        CATPPUCCIN_LATTE_ID -> CATPPUCCIN_LATTE
        SOLARIZED_DARK_ID -> SOLARIZED_DARK
        SOLARIZED_LIGHT_ID -> SOLARIZED_LIGHT

        SOFT_GRAPHITE_ID -> SOFT_GRAPHITE
        SAGE_ID -> SAGE
        WARM_DUSK_ID -> WARM_DUSK
        OBSIDIAN_INDIGO_ID -> OBSIDIAN_INDIGO
        MIDNIGHT_EMERALD_ID -> MIDNIGHT_EMERALD
        ROYAL_AMETHYST_ID -> ROYAL_AMETHYST
        COPPER_ESPRESSO_ID -> COPPER_ESPRESSO
        NORDIC_FROST_ID -> NORDIC_FROST
        ROSE_QUARTZ_ID -> ROSE_QUARTZ
        OLED_BLACK_ID -> OLED_PITCH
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
            danger = settings.dangerHex ?: base.danger,
            secondaryAccent = base.secondaryAccent
        )
    }
}
