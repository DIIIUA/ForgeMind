package com.forgemind.app

import com.forgemind.app.data.model.ThemePalettes
import com.forgemind.app.data.model.UiThemeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ThemeComfortPaletteTest {

    private fun luminance(hex: String): Double {
        val clean = hex.removePrefix("#")
        fun channel(i: Int): Double {
            val c = clean.substring(i, i + 2).toInt(16) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(0) + 0.7152 * channel(2) + 0.0722 * channel(4)
    }

    private fun contrast(a: String, b: String): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun `new installs start on Soft Graphite with text from its own palette`() {
        val fresh = UiThemeSettings()
        assertEquals(ThemePalettes.SOFT_GRAPHITE_ID, fresh.presetId)
        assertEquals(UiThemeSettings.CURRENT_THEME_VERSION, fresh.themeVersion)
        assertNull(fresh.textPrimaryHex)
        assertEquals(ThemePalettes.SOFT_GRAPHITE, ThemePalettes.resolve(fresh))
    }

    @Test
    fun `legacy saves are detected by the missing themeVersion key`() {
        assertTrue(UiThemeSettings.isLegacyJson("""{"presetId":"forge_graphite","bgDeepHex":"#0D0F13"}"""))
        assertFalse(UiThemeSettings.isLegacyJson("""{"presetId":"forge_graphite","themeVersion":2}"""))
    }

    private val untouchedGraphite = UiThemeSettings(
        presetId = UiThemeSettings.GRAPHITE_PRESET_ID,
        bgDeepHex = "#0D0F13",
        surfaceDarkHex = "#15181E",
        surfaceCardHex = "#1C2028",
        userBubbleHex = "#1E2A44",
        aiBubbleHex = "#1C2028",
        accentHex = "#2B66DE",
        borderHex = "#2A2F39",
        terminalPreset = "graphite",
        terminalBgHex = "#0B0D11",
        terminalTextHex = "#DCE2EA",
        terminalPromptHex = "#7AA7FF"
    )

    @Test
    fun `an untouched legacy Graphite default moves to Soft Graphite once`() {
        assertEquals(UiThemeSettings(), UiThemeSettings.migrateStored(untouchedGraphite, legacyJson = true))
    }

    @Test
    fun `Graphite chosen after the redesign is kept`() {
        assertEquals(untouchedGraphite, UiThemeSettings.migrateStored(untouchedGraphite, legacyJson = false))
    }

    @Test
    fun `a customised legacy theme keeps its colours and the original text`() {
        val custom = untouchedGraphite.copy(presetId = "custom", accentHex = "#AA3366")
        val migrated = UiThemeSettings.migrateStored(custom, legacyJson = true)
        assertEquals(custom, migrated)
        assertEquals(ThemePalettes.LEGACY, ThemePalettes.resolve(migrated))
    }

    @Test
    fun `an explicit text colour wins over the preset palette`() {
        val tuned = UiThemeSettings(textPrimaryHex = "#FFFFFF", dangerHex = "#FF0000")
        val palette = ThemePalettes.resolve(tuned)
        assertEquals("#FFFFFF", palette.textPrimary)
        assertEquals("#FF0000", palette.danger)
        assertEquals(ThemePalettes.SOFT_GRAPHITE.textSecondary, palette.textSecondary)
    }

    /** Comfort targets: body 7..13:1 (readable without glare), secondary ≥5.5, captions and statuses ≥4.5. */
    @Test
    fun `comfort palettes keep readable but dimmed contrast on their cards`() {
        val cards = mapOf(
            ThemePalettes.SOFT_GRAPHITE to "#2B2F36",
            ThemePalettes.SAGE to "#2C332F",
            ThemePalettes.WARM_DUSK to "#2B2823"
        )
        cards.forEach { (palette, card) ->
            val body = contrast(palette.textPrimary, card)
            assertTrue("body $body", body in 7.0..13.0)
            assertTrue("secondary", contrast(palette.textSecondary, card) >= 5.5)
            assertTrue("caption", contrast(palette.textTertiary, card) >= 4.5)
            listOf(palette.success, palette.warning, palette.danger).forEach { status ->
                assertTrue("status $status", contrast(status, card) >= 4.5)
            }
        }
    }

    @Test
    fun `white labels stay readable on the comfort accent fills`() {
        listOf("#4A6FA5", "#4F7A5B", "#93652A").forEach { fill ->
            assertTrue("fill $fill", contrast("#FFFFFF", fill) >= 4.5)
        }
    }
}
