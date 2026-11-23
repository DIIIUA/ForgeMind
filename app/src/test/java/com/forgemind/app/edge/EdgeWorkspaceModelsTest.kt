package com.forgemind.app.edge

import com.forgemind.app.data.model.AppInterfaceMode
import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeModuleType
import com.forgemind.app.data.model.EdgeQuickAction
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.EdgeWorkspaceConfig
import com.forgemind.app.data.model.TriggerCondition
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.data.model.WindowPresentation
import com.forgemind.app.data.model.WindowSplitLayout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeWorkspaceModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `default config and all presets are valid and normalized`() {
        val defaultCfg = EdgeWorkspaceConfig().normalized()
        assertEquals(AppInterfaceMode.CLASSIC, defaultCfg.interfaceMode)
        assertTrue(defaultCfg.hideAppOnLaunch)
        assertTrue(defaultCfg.allowMultiWindow)
        assertTrue(defaultCfg.layoutLocked)
        assertFalse(defaultCfg.tickerEnabled)
        assertEquals(5, defaultCfg.triggers.size)
        assertTrue(defaultCfg.triggers.any { it.autoShowCondition == TriggerCondition.ON_APPROVAL })
        assertTrue(defaultCfg.triggers.any { it.quickAction == EdgeQuickAction.TOGGLE_TICKER })
        assertTrue(defaultCfg.triggers.all { it.isFlushEdgeShape() })

        val splitPreset = EdgeWorkspaceConfig.splitChatModelsPreset(AppInterfaceMode.EDGE_WIDGETS).normalized()
        assertEquals(AppInterfaceMode.EDGE_WIDGETS, splitPreset.interfaceMode)
        assertEquals(WindowSplitLayout.SPLIT_VERTICAL, splitPreset.triggers.first().windowLayout)
        assertEquals(listOf(EdgeModuleType.CHAT, EdgeModuleType.MODEL_SWITCHER), splitPreset.triggers.first().modules)

        val splitHoriz = EdgeWorkspaceConfig.splitChatModelsPreset(AppInterfaceMode.EDGE_WIDGETS, WindowSplitLayout.SPLIT_HORIZONTAL).normalized()
        assertEquals(WindowSplitLayout.SPLIT_HORIZONTAL, splitHoriz.triggers.first().windowLayout)

        val fnPanel = EdgeTriggerConfig.functionButtonPanelTemplate(0).normalized()
        assertEquals(listOf(EdgeModuleType.CUSTOM_BUTTONS), fnPanel.modules)
        assertTrue(fnPanel.customButtons.size >= 4)

        val minimal = EdgeWorkspaceConfig.minimalPreset(AppInterfaceMode.EDGE_WIDGETS).normalized()
        assertEquals(AppInterfaceMode.EDGE_WIDGETS, minimal.interfaceMode)
        assertEquals(2, minimal.triggers.size)

        val commandCenter = EdgeWorkspaceConfig.commandCenterPreset(AppInterfaceMode.EDGE_WIDGETS).normalized()
        assertEquals(7, commandCenter.triggers.size)
        assertTrue(commandCenter.triggers.any { it.quickAction == EdgeQuickAction.VOICE_INPUT })

        val blank = EdgeWorkspaceConfig.blankPreset(AppInterfaceMode.EDGE_WIDGETS).normalized()
        assertTrue(blank.triggers.isEmpty())
    }

    @Test
    fun `normalization clamps out-of-range dimensions opacity split ratio and ticker settings`() {
        val raw = EdgeTriggerConfig(
            title = "  ",
            symbol = "   ",
            anchor = EdgeAnchor.FREE,
            edgeOffsetFraction = 5.0f,
            freeXFraction = -2.0f,
            freeYFraction = 9.0f,
            widthDp = 1,
            heightDp = 999,
            cornerRadiusDp = 500,
            alpha = 0.01f,
            colorHex = "not-a-hex",
            borderColorHex = "#12",
            windowBgHex = "bad",
            windowWidthPercent = 10,
            windowHeightPercent = 200,
            windowXFraction = -1f,
            windowYFraction = 2f,
            windowAlpha = 0.05f,
            windowCornerRadiusDp = 99,
            splitRatio = 0.99f,
            customButtonColumns = 99,
            modules = emptyList(),
            quickAction = null
        )

        val norm = raw.normalized()
        assertTrue(norm.id.isNotBlank())
        assertEquals("Panel", norm.title)
        assertEquals("●", norm.symbol)
        assertEquals(0.95f, norm.edgeOffsetFraction, 0.0001f)
        assertEquals(0.0f, norm.freeXFraction, 0.0001f)
        assertEquals(0.94f, norm.freeYFraction, 0.0001f)
        assertEquals(5, norm.widthDp)
        assertEquals(220, norm.heightDp)
        assertEquals(80, norm.cornerRadiusDp)
        assertEquals(0.12f, norm.alpha, 0.0001f)
        assertEquals("#7AA7FF", norm.colorHex)
        assertEquals("#FFFFFF", norm.borderColorHex)
        assertEquals("#15181E", norm.windowBgHex)
        assertEquals(30, norm.windowWidthPercent)
        assertEquals(98, norm.windowHeightPercent)
        assertEquals(0.0f, norm.windowXFraction, 0.0001f)
        assertEquals(0.88f, norm.windowYFraction, 0.0001f)
        assertEquals(0.20f, norm.windowAlpha, 0.0001f)
        assertEquals(36, norm.windowCornerRadiusDp)
        assertEquals(0.75f, norm.splitRatio, 0.0001f)
        assertEquals(4, norm.customButtonColumns)
        assertEquals(listOf(EdgeModuleType.CHAT), norm.modules)

        val cfgNorm = EdgeWorkspaceConfig(
            tickerYFraction = -1f,
            tickerSpeedDpPerSec = 500f,
            tickerFontSizeSp = 2f,
            tickerAlpha = 5f
        ).normalized()
        assertEquals(0.02f, cfgNorm.tickerYFraction, 0.0001f)
        assertEquals(110f, cfgNorm.tickerSpeedDpPerSec, 0.0001f)
        assertEquals(9f, cfgNorm.tickerFontSizeSp, 0.0001f)
        assertEquals(0.88f, cfgNorm.tickerAlpha, 0.0001f)
        assertEquals(AiMarqueeTickerView.FIXED_STRIP_HEIGHT_DP, AiMarqueeTickerView.stripHeightDpForFont(20f))
        assertEquals(AiMarqueeTickerView.FIXED_STRIP_HEIGHT_DP, AiMarqueeTickerView.stripHeightDpForFont(9.5f))
        assertEquals(1, AiMarqueeTickerView.linesForFontSizeSp(20f))
        assertEquals(2, AiMarqueeTickerView.linesForFontSizeSp(15f))
        assertEquals(3, AiMarqueeTickerView.linesForFontSizeSp(12f))
        assertEquals(4, AiMarqueeTickerView.linesForFontSizeSp(9.5f))
    }

    @Test
    fun `computeMinWindowDp scales safely for single, horizontal split, vertical split and grid`() {
        val chatSingle = EdgeTriggerConfig(modules = listOf(EdgeModuleType.CHAT))
        val (chatW, chatH) = EdgeTriggerConfig.computeMinWindowDp(chatSingle, 400, 800)
        assertTrue(chatW >= 210)
        assertTrue(chatH >= 240)

        val chatAndModelsHoriz = EdgeTriggerConfig(
            modules = listOf(EdgeModuleType.CHAT, EdgeModuleType.MODEL_SWITCHER),
            windowLayout = WindowSplitLayout.SPLIT_HORIZONTAL
        )
        val (splitW, splitH) = EdgeTriggerConfig.computeMinWindowDp(chatAndModelsHoriz, 400, 800)
        assertTrue("Horizontal split min width should exceed single chat width", splitW > chatW)
        assertTrue("Min width must never exceed screen viewport", splitW <= 400)
        assertTrue(splitH <= 800)

        val chatAndTermVert = EdgeTriggerConfig(
            modules = listOf(EdgeModuleType.CHAT, EdgeModuleType.TERMINAL),
            windowLayout = WindowSplitLayout.SPLIT_VERTICAL
        )
        val (_, vertH) = EdgeTriggerConfig.computeMinWindowDp(chatAndTermVert, 400, 800)
        assertTrue("Vertical split min height should exceed single chat height", vertH > chatH)
    }

    @Test
    fun `json round-trip preserves split layouts, lock state, ticker config and quick actions`() {
        val custom = EdgeWorkspaceConfig(
            interfaceMode = AppInterfaceMode.EDGE_WIDGETS,
            hideAppOnLaunch = true,
            allowMultiWindow = true,
            layoutLocked = false,
            tickerEnabled = true,
            tickerSpeedDpPerSec = 42f,
            tickerFontSizeSp = 16f,
            triggers = listOf(
                EdgeTriggerConfig(
                    id = "custom_split",
                    title = "Chat + Models",
                    iconId = "geo_dual",
                    anchor = EdgeAnchor.RIGHT,
                    shape = TriggerShape.EDGE_ARC,
                    widthDp = 14,
                    heightDp = 70,
                    presentation = WindowPresentation.FLOATING_WINDOW,
                    windowLayout = WindowSplitLayout.SPLIT_HORIZONTAL,
                    splitRatio = 0.65f,
                    frameless = true,
                    modules = listOf(EdgeModuleType.CHAT, EdgeModuleType.MODEL_SWITCHER)
                ),
                EdgeTriggerConfig(
                    id = "ticker_btn",
                    title = "Ticker",
                    iconId = "ticker",
                    anchor = EdgeAnchor.FREE,
                    freeXFraction = 0.85f,
                    freeYFraction = 0.25f,
                    shape = TriggerShape.ROUNDED_SQUARE,
                    quickAction = EdgeQuickAction.TOGGLE_TICKER
                )
            )
        )

        val encoded = json.encodeToString(custom)
        val decoded = json.decodeFromString<EdgeWorkspaceConfig>(encoded).normalized()

        assertEquals(AppInterfaceMode.EDGE_WIDGETS, decoded.interfaceMode)
        assertFalse(decoded.layoutLocked)
        assertTrue(decoded.tickerEnabled)
        assertEquals(42f, decoded.tickerSpeedDpPerSec, 0.01f)
        assertEquals(16f, decoded.tickerFontSizeSp, 0.01f)
        assertEquals(2, decoded.triggers.size)

        val split = decoded.triggers[0]
        assertEquals(TriggerShape.EDGE_ARC, split.shape)
        assertTrue(split.isFlushEdgeShape())
        assertEquals(WindowSplitLayout.SPLIT_HORIZONTAL, split.windowLayout)
        assertEquals(0.65f, split.splitRatio, 0.001f)

        val tickerBtn = decoded.triggers[1]
        assertEquals(EdgeQuickAction.TOGGLE_TICKER, tickerBtn.quickAction)
    }

    @Test
    fun `legacy json without new fields deserializes safely and icon catalog plus ticker helpers work`() {
        val legacyJson = """
            {
              "interfaceMode": "EDGE_WIDGETS",
              "triggers": [
                {
                  "id": "legacy_1",
                  "title": "Old Dot",
                  "symbol": "★",
                  "modules": ["TERMINAL"]
                }
              ]
            }
        """.trimIndent()
        val decoded = json.decodeFromString<EdgeWorkspaceConfig>(legacyJson).normalized()
        assertEquals(1, decoded.triggers.size)
        assertTrue(decoded.layoutLocked)
        val trig = decoded.triggers[0]
        assertEquals(EdgeIconCatalog.ID_AUTO, trig.iconId)
        assertNotNull(EdgeIconCatalog.resolveTriggerDrawable(trig))
        assertNotNull(EdgeIconCatalog.resolveTriggerComposeIcon(trig))

        val cleanShape = trig.copy(iconId = EdgeIconCatalog.ID_NONE)
        assertTrue(EdgeIconCatalog.isCleanShapeOnly(cleanShape))
        assertNull(EdgeIconCatalog.resolveTriggerDrawable(cleanShape))
        assertNull(EdgeIconCatalog.resolveTriggerComposeIcon(cleanShape))

        assertTrue(EdgeIconCatalog.minimalEntries.size >= 9)
        EdgeIconCatalog.entries.forEach { entry ->
            assertTrue(entry.drawableRes != 0)
            assertNotNull(entry.composeIcon)
        }
        EdgeModuleType.entries.forEach { mod ->
            assertTrue(EdgeIconCatalog.drawableForModule(mod) != 0)
            assertNotNull(EdgeIconCatalog.composeIconForModule(mod))
        }
        EdgeQuickAction.entries.forEach { act ->
            assertTrue(EdgeIconCatalog.drawableForAction(act) != 0)
            assertNotNull(EdgeIconCatalog.composeIconForAction(act))
            assertTrue(EdgeIconCatalog.accentHexForAction(act).startsWith("#"))
        }

        // Ticker shrink cycle (1 -> 2 -> 3 -> 4 lines in fixed strip) & markdown sanitizer
        assertEquals(15f, AiMarqueeTickerView.nextSmallerFontSizeSp(20f), 0.01f)
        assertEquals(12f, AiMarqueeTickerView.nextSmallerFontSizeSp(15f), 0.01f)
        assertEquals(9.5f, AiMarqueeTickerView.nextSmallerFontSizeSp(12f), 0.01f)
        assertEquals(20f, AiMarqueeTickerView.nextSmallerFontSizeSp(9.5f), 0.01f)
        assertEquals(
            "Hello world · Second line",
            AiMarqueeTickerView.sanitizeForTicker("### **Hello** `world`\nSecond line")
        )
    }
}
