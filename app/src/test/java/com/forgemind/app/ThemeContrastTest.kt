package com.forgemind.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import com.forgemind.app.data.model.ThemeContrast
import com.forgemind.app.data.model.UiThemeSettings
import com.forgemind.app.ui.screens.settings.POPULAR_UI_THEME_PRESETS
import com.forgemind.app.ui.screens.settings.UI_THEME_PRESETS
import com.forgemind.app.ui.theme.ForgeColors
import org.junit.Assert.*
import org.junit.Test

class ThemeContrastTest {
    @Test fun `black white and equal colours have the expected contrast`() {
        assertEquals(21.0, ThemeContrast.ratio(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.00001)
        assertEquals(1.0, ThemeContrast.ratio(0xFF123456.toInt(), 0xFF123456.toInt()), 0.00001)
    }

    @Test fun `bright amber green and blue fills do not force white labels`() {
        listOf("#FBBF24", "#10B981", "#38BDF8", "#BD93F9", "#3E5A82", "#0969DA").forEach {
            val fill = ThemeContrast.parse(it)
            assertTrue(it, ThemeContrast.ratio(ThemeContrast.contentOn(fill), fill) >= 4.5)
        }
    }

    @Test fun `already readable custom colours stay exact`() {
        val candidate = ThemeContrast.parse("#A5BFE5")
        assertEquals(candidate, ThemeContrast.readable(candidate, listOf(ThemeContrast.parse("#15181D"))))
    }

    @Test fun `a near invisible caption is repaired in dark and light themes`() {
        listOf("#101318", "#F6F8FA").forEach { hex ->
            val bg = ThemeContrast.parse(hex)
            val repaired = ThemeContrast.readable(bg, listOf(bg))
            assertTrue(ThemeContrast.ratio(repaired, bg) >= 4.5)
        }
    }

    @Test fun `curated gallery has ten unique themes including true light themes`() {
        assertEquals(10, POPULAR_UI_THEME_PRESETS.size)
        assertEquals(10, POPULAR_UI_THEME_PRESETS.map { it.id }.distinct().size)
        assertEquals(3, POPULAR_UI_THEME_PRESETS.count { ThemeContrast.luminance(ThemeContrast.parse(it.bgDeepHex)) > 0.35 })
    }

    @Test fun `every current and legacy preset keeps text visible on actual layered surfaces`() {
        try {
            UI_THEME_PRESETS.forEach { p ->
                val term = p.terminal
                ForgeColors.applyTheme(UiThemeSettings(
                    presetId = p.id, bgDeepHex = p.bgDeepHex, surfaceDarkHex = p.surfaceDarkHex,
                    surfaceCardHex = p.surfaceCardHex, userBubbleHex = p.userBubbleHex,
                    aiBubbleHex = p.aiBubbleHex, accentHex = p.accentHex, borderHex = p.borderHex,
                    terminalBgHex = term?.bgHex ?: "#0B0D11",
                    terminalTextHex = term?.textHex ?: "#DCE2EA",
                    terminalPromptHex = term?.promptHex ?: "#7AA7FF"
                ))
                val surfaces = listOf(
                    ForgeColors.BgDeep,
                    ForgeColors.SurfaceDark.compositeOver(ForgeColors.BgDeep),
                    ForgeColors.SurfaceCard.compositeOver(ForgeColors.SurfaceDark),
                    ForgeColors.SurfaceElevated.compositeOver(ForgeColors.SurfaceDark),
                    ForgeColors.SurfaceGlass.compositeOver(ForgeColors.BgDeep),
                    ForgeColors.UserBubbleBg, ForgeColors.AiBubbleBg,
                    ForgeColors.windowBackground(Color(0xFF15181E)),
                    ForgeColors.windowBackground(Color.White), ForgeColors.windowBackground(Color.Black)
                )
                val withSelection = surfaces + surfaces.map { ForgeColors.AccentTint.compositeOver(it) }
                listOf(
                    "body" to ForgeColors.TextPrimary, "secondary" to ForgeColors.TextSecondary,
                    "caption" to ForgeColors.TextTertiary, "accent" to ForgeColors.AccentText,
                    "secondaryAccent" to ForgeColors.AccentCyan, "success" to ForgeColors.AccentEmerald,
                    "warning" to ForgeColors.AccentAmber, "error" to ForgeColors.DangerRed
                ).forEach { (role, color) ->
                    withSelection.forEach { bg ->
                        val ratio = ThemeContrast.ratio(color.toArgb(), bg.toArgb())
                        assertTrue("${p.id}: $role = $ratio, text=${ThemeContrast.hex(color.toArgb())}, bg=${ThemeContrast.hex(bg.toArgb())}", ratio >= 4.5)
                    }
                }
                listOf(ForgeColors.AccentFill, ForgeColors.AccentEmerald, ForgeColors.AccentAmber, ForgeColors.DangerRed).forEach { fill ->
                    assertTrue("${p.id}: filled label", ThemeContrast.ratio(ForgeColors.contentOn(fill).toArgb(), fill.toArgb()) >= 4.5)
                }
                val terminal = listOf(ForgeColors.TerminalBg.compositeOver(ForgeColors.BgDeep), ForgeColors.TerminalOutputBoxBg.compositeOver(ForgeColors.TerminalBg))
                listOf(ForgeColors.TerminalText, ForgeColors.TerminalPrompt).forEach { text ->
                    terminal.forEach { bg -> assertTrue("${p.id}: terminal", ThemeContrast.ratio(text.toArgb(), bg.toArgb()) >= 4.5) }
                }
            }
        } finally { ForgeColors.applyTheme(UiThemeSettings()) }
    }
}
