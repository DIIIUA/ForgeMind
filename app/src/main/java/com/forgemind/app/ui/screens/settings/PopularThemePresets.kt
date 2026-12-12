package com.forgemind.app.ui.screens.settings

import com.forgemind.app.data.model.ThemePalettes

/** Familiar palette families, adapted to Android UI contrast; legacy IDs remain loadable. */
internal val POPULAR_UI_THEME_PRESETS = listOf(
    UiThemePresetSpec(
        id = ThemePalettes.SOFT_GRAPHITE_ID, title = "Графит",
        bgDeepHex = "#0E0F11", surfaceDarkHex = "#141518", surfaceCardHex = "#1A1C20",
        userBubbleHex = "#22262D", aiBubbleHex = "#1A1C20", accentHex = "#3E5A82", borderHex = "#2A2D33",
        terminal = TerminalPresetSpec("soft_graphite", "Графит", "#0B0C0E", "#C9CDD3", "#8F9FB6")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.GITHUB_DARK_ID, title = "GitHub Dark",
        bgDeepHex = "#0D1117", surfaceDarkHex = "#161B22", surfaceCardHex = "#21262D",
        userBubbleHex = "#1C2D41", aiBubbleHex = "#21262D", accentHex = "#1F6FEB", borderHex = "#30363D",
        terminal = TerminalPresetSpec("github_dark", "GitHub Dark", "#0D1117", "#F0F6FC", "#58A6FF")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.GITHUB_LIGHT_ID, title = "GitHub Light",
        bgDeepHex = "#F6F8FA", surfaceDarkHex = "#FFFFFF", surfaceCardHex = "#EAEEF2",
        userBubbleHex = "#DDF4FF", aiBubbleHex = "#EAEEF2", accentHex = "#0969DA", borderHex = "#D0D7DE",
        terminal = TerminalPresetSpec("github_light", "GitHub Light", "#F6F8FA", "#1F2328", "#0550AE")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.DRACULA_ID, title = "Dracula",
        bgDeepHex = "#282A36", surfaceDarkHex = "#21222C", surfaceCardHex = "#343746",
        userBubbleHex = "#44475A", aiBubbleHex = "#343746", accentHex = "#BD93F9", borderHex = "#44475A",
        terminal = TerminalPresetSpec("dracula", "Dracula", "#282A36", "#F8F8F2", "#8BE9FD")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.NORD_ID, title = "Nord",
        bgDeepHex = "#2E3440", surfaceDarkHex = "#343B49", surfaceCardHex = "#3B4252",
        userBubbleHex = "#434C5E", aiBubbleHex = "#3B4252", accentHex = "#88C0D0", borderHex = "#4C566A",
        terminal = TerminalPresetSpec("nord", "Nord", "#2E3440", "#ECEFF4", "#81A1C1")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.CATPPUCCIN_MOCHA_ID, title = "Catppuccin Mocha",
        bgDeepHex = "#1E1E2E", surfaceDarkHex = "#181825", surfaceCardHex = "#313244",
        userBubbleHex = "#313244", aiBubbleHex = "#313244", accentHex = "#CBA6F7", borderHex = "#45475A",
        terminal = TerminalPresetSpec("catppuccin_mocha", "Catppuccin Mocha", "#1E1E2E", "#CDD6F4", "#89DCEB")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.CATPPUCCIN_LATTE_ID, title = "Catppuccin Latte",
        bgDeepHex = "#EFF1F5", surfaceDarkHex = "#E6E9EF", surfaceCardHex = "#DCE0E8",
        userBubbleHex = "#CCD0DA", aiBubbleHex = "#DCE0E8", accentHex = "#8839EF", borderHex = "#BCC0CC",
        terminal = TerminalPresetSpec("catppuccin_latte", "Catppuccin Latte", "#EFF1F5", "#4C4F69", "#1E66F5")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.SOLARIZED_DARK_ID, title = "Solarized Dark",
        bgDeepHex = "#002B36", surfaceDarkHex = "#073642", surfaceCardHex = "#0B3C48",
        userBubbleHex = "#10434E", aiBubbleHex = "#0B3C48", accentHex = "#268BD2", borderHex = "#31535C",
        terminal = TerminalPresetSpec("solarized_dark", "Solarized Dark", "#002B36", "#EEE8D5", "#2AA198")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.SOLARIZED_LIGHT_ID, title = "Solarized Light",
        bgDeepHex = "#FDF6E3", surfaceDarkHex = "#EEE8D5", surfaceCardHex = "#E5DFC9",
        userBubbleHex = "#D5E7DE", aiBubbleHex = "#E5DFC9", accentHex = "#268BD2", borderHex = "#C9C3AF",
        terminal = TerminalPresetSpec("solarized_light", "Solarized Light", "#FDF6E3", "#073642", "#2AA198")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.OLED_BLACK_ID, title = "Чёрная (AMOLED)",
        bgDeepHex = "#000000", surfaceDarkHex = "#090B10", surfaceCardHex = "#11141C",
        userBubbleHex = "#18335E", aiBubbleHex = "#0E1118", accentHex = "#38BDF8", borderHex = "#232B3A",
        terminal = TerminalPresetSpec("oled_black", "Чёрная (AMOLED)", "#000000", "#E8EFF7", "#38BDF8")
    )
)
