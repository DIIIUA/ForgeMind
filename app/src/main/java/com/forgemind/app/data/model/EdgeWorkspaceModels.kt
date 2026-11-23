package com.forgemind.app.data.model

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Two equal top-level UI modes of ForgeMind:
 * - CLASSIC: standard full-screen ForgeMind activity with bottom navigation.
 * - EDGE_WIDGETS: invisible-on-desktop transparent workspace driven by sleek edge triggers
 *   and full-featured frameless multi-window / split panels.
 */
@Serializable
enum class AppInterfaceMode {
    CLASSIC,
    EDGE_WIDGETS
}

@Serializable
enum class EdgeAnchor {
    LEFT,
    RIGHT,
    TOP,
    BOTTOM,
    FREE
}

@Serializable
enum class TriggerShape {
    /** Ultra-slim frosted bar hugging the screen edge flush (0dp gap). */
    EDGE_SLIM_BAR,
    /** Flush side tab with flat screen-edge side and soft inner curve. */
    EDGE_TAB,
    /** Organic curved arc emerging seamlessly from the screen edge. */
    EDGE_ARC,
    DOT,
    PILL,
    ROUNDED_SQUARE,
    RING,
    DIAMOND,
    BADGE
}

@Serializable
enum class WindowPresentation {
    EDGE_DRAWER,
    FLOATING_WINDOW,
    FULLSCREEN_OVERLAY
}

/**
 * How multiple modules inside a single custom window are arranged.
 */
@Serializable
enum class WindowSplitLayout {
    /** Single full module or compact top tabs when 2+ modules are present. */
    TABS,
    /** Side-by-side split (e.g. Chat on the left + Model info on the right). */
    SPLIT_HORIZONTAL,
    /** Top-and-bottom split (e.g. Chat on top + Terminal/Files on bottom). */
    SPLIT_VERTICAL,
    /** Multi-tile 2-column grid showing all modules simultaneously. */
    GRID
}

@Serializable
enum class TriggerCondition {
    MANUAL,
    ON_AGENT_RUNNING,
    ON_APPROVAL
}

/**
 * Any ForgeMind capability/surface that can live inside a custom window.
 * A single window can contain one module or combine any number of modules in tabs, splits, or grid.
 */
@Serializable
enum class EdgeModuleType {
    CHAT,
    MODEL_SWITCHER,
    MCP_PLUGINS,
    ASSISTANTS_SKILLS,
    SKILLS_PROMPTS,
    MEMORY,
    AGENT_CONTROL,
    TERMINAL,
    QUICK_SETTINGS,
    FILES,
    BROWSER,
    CUSTOM_BUTTONS,
    APP_SCREEN_PORTAL
}

/**
 * Instant one-tap actions assignable either directly to a trigger or inside a CUSTOM_BUTTONS panel.
 */
@Serializable
enum class EdgeQuickAction {
    VOICE_INPUT,
    STOP_AGENT,
    NEW_CHAT,
    TOGGLE_TURBO,
    TOGGLE_AUTO_SPEAK,
    STOP_TTS,
    COMPACT_CONTEXT,
    TOGGLE_TICKER,
    TOGGLE_LAYOUT_EDIT,
    OPEN_CHAT,
    OPEN_FILES,
    OPEN_TERMINAL,
    OPEN_BROWSER,
    OPEN_SETTINGS,
    OPEN_SETTINGS_PROVIDERS,
    OPEN_SETTINGS_MCP,
    OPEN_SETTINGS_VOICE,
    OPEN_ASSISTANTS,
    OPEN_SKILLS,
    OPEN_MEMORY,
    EXPORT_BACKUP,
    EXPORT_MARKDOWN,
    OPEN_EDGE_DESIGNER,
    SWITCH_TO_CLASSIC,
    CLOSE_ALL_WINDOWS
}

@Serializable
data class EdgeTriggerConfig(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "ForgeMind",
    val symbol: String = "●",
    /**
     * Icon identifier from EdgeIconCatalog:
     * - "none": clean minimal shape with no icon
     * - "auto": semantic icon by primary module/action
     * - "text": custom [symbol] text
     * - any minimal geometric ("geo_*") or semantic icon id
     */
    val iconId: String = "auto",
    val enabled: Boolean = true,

    // Trigger placement & geometry
    val anchor: EdgeAnchor = EdgeAnchor.RIGHT,
    /** Position along the anchored edge (0.05..0.95). */
    val edgeOffsetFraction: Float = 0.35f,
    /** Free-floating coordinates when anchor == FREE (0.0..1.0). */
    val freeXFraction: Float = 0.85f,
    val freeYFraction: Float = 0.35f,
    val snapToEdge: Boolean = true,
    val shape: TriggerShape = TriggerShape.EDGE_SLIM_BAR,
    val widthDp: Int = 8,
    val heightDp: Int = 70,
    val cornerRadiusDp: Int = 12,
    val colorHex: String = "#7AA7FF",
    val borderColorHex: String = "#FFFFFF",
    val alpha: Float = 0.85f,

    /** If non-null, tapping this trigger executes the action directly instead of opening a window. */
    val quickAction: EdgeQuickAction? = null,

    // Pop-out / floating window geometry & look
    val presentation: WindowPresentation = WindowPresentation.EDGE_DRAWER,
    val windowWidthPercent: Int = 92,
    val windowHeightPercent: Int = 72,
    val windowXFraction: Float = 0.04f,
    val windowYFraction: Float = 0.12f,
    val windowCornerRadiusDp: Int = 20,
    val windowAlpha: Float = 0.96f,
    val windowBgHex: String = "#15181E",
    val showWindowHeader: Boolean = true,
    /** Frameless clean look when layout is locked. */
    val frameless: Boolean = true,
    /** Optional per-window lock flag in addition to global [EdgeWorkspaceConfig.layoutLocked]. */
    val locked: Boolean = false,
    /** Multi-module layout inside this window (tabs, horizontal split, vertical split, grid). */
    val windowLayout: WindowSplitLayout = WindowSplitLayout.TABS,
    /** Primary split ratio (0.25..0.75) for SPLIT_HORIZONTAL / SPLIT_VERTICAL. */
    val splitRatio: Float = 0.62f,
    val autoShowCondition: TriggerCondition = TriggerCondition.MANUAL,

    // Window contents — user can compose any combination of modules & buttons without limits
    val modules: List<EdgeModuleType> = listOf(EdgeModuleType.CHAT),
    val customButtons: List<EdgeQuickAction> = listOf(
        EdgeQuickAction.VOICE_INPUT,
        EdgeQuickAction.STOP_AGENT,
        EdgeQuickAction.NEW_CHAT,
        EdgeQuickAction.TOGGLE_TURBO,
        EdgeQuickAction.TOGGLE_TICKER,
        EdgeQuickAction.TOGGLE_LAYOUT_EDIT
    ),
    val customButtonColumns: Int = 2,
    val portalSection: String = "SETTINGS"
) {
    fun normalized(): EdgeTriggerConfig = copy(
        title = title.trim().ifBlank { "Panel" }.take(36),
        symbol = symbol.trim().take(6).ifBlank { "●" },
        iconId = iconId.trim().lowercase().ifBlank { "auto" }.take(24),
        edgeOffsetFraction = edgeOffsetFraction.coerceIn(0.05f, 0.95f),
        freeXFraction = freeXFraction.coerceIn(0.0f, 1.0f),
        freeYFraction = freeYFraction.coerceIn(0.04f, 0.94f),
        widthDp = widthDp.coerceIn(5, 180),
        heightDp = heightDp.coerceIn(5, 220),
        cornerRadiusDp = cornerRadiusDp.coerceIn(0, 80),
        alpha = alpha.coerceIn(0.12f, 1.0f),
        windowWidthPercent = windowWidthPercent.coerceIn(30, 100),
        windowHeightPercent = windowHeightPercent.coerceIn(22, 98),
        windowXFraction = windowXFraction.coerceIn(0.0f, 0.92f),
        windowYFraction = windowYFraction.coerceIn(0.0f, 0.88f),
        windowCornerRadiusDp = windowCornerRadiusDp.coerceIn(0, 36),
        windowAlpha = windowAlpha.coerceIn(0.20f, 1.0f),
        splitRatio = splitRatio.coerceIn(0.25f, 0.75f),
        customButtonColumns = customButtonColumns.coerceIn(1, 4),
        modules = modules.distinct().ifEmpty { listOf(EdgeModuleType.CHAT) },
        customButtons = customButtons.distinct(),
        colorHex = sanitizeHex(colorHex, "#7AA7FF"),
        borderColorHex = sanitizeHex(borderColorHex, "#FFFFFF"),
        windowBgHex = sanitizeHex(windowBgHex, "#15181E")
    )

    fun isFlushEdgeShape(): Boolean =
        shape == TriggerShape.EDGE_SLIM_BAR || shape == TriggerShape.EDGE_TAB || shape == TriggerShape.EDGE_ARC

    companion object {
        fun sanitizeHex(raw: String, fallback: String): String {
            val cleaned = raw.trim().removePrefix("#")
            return if (cleaned.matches(Regex("^[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$"))) "#$cleaned" else fallback
        }

        /**
         * Minimum safe size (widthDp, heightDp) for a single module so none of its UI clips or overflows.
         */
        fun minModuleDp(module: EdgeModuleType, customColumns: Int = 2): Pair<Int, Int> = when (module) {
            EdgeModuleType.CHAT -> 215 to 230
            EdgeModuleType.FILES -> 210 to 210
            EdgeModuleType.TERMINAL -> 200 to 180
            EdgeModuleType.BROWSER -> 215 to 215
            EdgeModuleType.APP_SCREEN_PORTAL -> 215 to 215
            EdgeModuleType.MODEL_SWITCHER -> 150 to 170
            EdgeModuleType.MCP_PLUGINS -> 160 to 170
            EdgeModuleType.ASSISTANTS_SKILLS -> 160 to 170
            EdgeModuleType.SKILLS_PROMPTS -> 165 to 175
            EdgeModuleType.MEMORY -> 160 to 170
            EdgeModuleType.AGENT_CONTROL -> 165 to 175
            EdgeModuleType.QUICK_SETTINGS -> 165 to 175
            EdgeModuleType.CUSTOM_BUTTONS -> (customColumns.coerceIn(1, 4) * 68).coerceIn(136, 260) to 135
        }

        /**
         * Computes the minimum safe (widthDp, heightDp) for a custom window given its modules and split layout,
         * clamped against the available viewport so it never exceeds screen bounds.
         */
        fun computeMinWindowDp(
            trigger: EdgeTriggerConfig,
            maxViewportWidthDp: Int = 420,
            maxViewportHeightDp: Int = 820
        ): Pair<Int, Int> {
            val mods = trigger.modules.ifEmpty { listOf(EdgeModuleType.CHAT) }
            val headerAllowanceDp = if (trigger.showWindowHeader || (mods.size > 1 && trigger.windowLayout == WindowSplitLayout.TABS)) 34 else 14
            val effectiveLayout = if (mods.size <= 1) WindowSplitLayout.TABS else trigger.windowLayout

            val (rawW, rawH) = when (effectiveLayout) {
                WindowSplitLayout.TABS -> {
                    val w = mods.maxOf { minModuleDp(it, trigger.customButtonColumns).first }
                    val h = mods.maxOf { minModuleDp(it, trigger.customButtonColumns).second } + headerAllowanceDp
                    w to h
                }
                WindowSplitLayout.SPLIT_HORIZONTAL -> {
                    val left = minModuleDp(mods[0], trigger.customButtonColumns)
                    val right = mods.drop(1).fold(0 to 0) { acc, m ->
                        val d = minModuleDp(m, trigger.customButtonColumns)
                        maxOf(acc.first, d.first) to maxOf(acc.second, d.second)
                    }
                    (left.first + right.first + 10) to (maxOf(left.second, right.second) + headerAllowanceDp)
                }
                WindowSplitLayout.SPLIT_VERTICAL -> {
                    val top = minModuleDp(mods[0], trigger.customButtonColumns)
                    val bottom = mods.drop(1).fold(0 to 0) { acc, m ->
                        val d = minModuleDp(m, trigger.customButtonColumns)
                        maxOf(acc.first, d.first) to maxOf(acc.second, d.second)
                    }
                    maxOf(top.first, bottom.first) to (top.second + bottom.second + headerAllowanceDp + 10)
                }
                WindowSplitLayout.GRID -> {
                    val cols = 2
                    val rows = ((mods.size + cols - 1) / cols).coerceAtLeast(1)
                    val cellW = mods.maxOf { minModuleDp(it, trigger.customButtonColumns).first.coerceAtMost(180) }
                    val cellH = mods.maxOf { minModuleDp(it, trigger.customButtonColumns).second.coerceAtMost(185) }
                    (cellW * cols + 10) to (cellH * rows + headerAllowanceDp + 10)
                }
            }
            val safeMaxW = maxViewportWidthDp.coerceAtLeast(160)
            val safeMaxH = maxViewportHeightDp.coerceAtLeast(180)
            return rawW.coerceIn(140, safeMaxW) to rawH.coerceIn(150, safeMaxH)
        }
        fun functionButtonPanelTemplate(index: Int): EdgeTriggerConfig = EdgeTriggerConfig(
            id = UUID.randomUUID().toString(),
            title = "Кнопки функций ${index + 1}",
            symbol = "⌘",
            iconId = "geo_hexcore",
            anchor = EdgeAnchor.RIGHT,
            edgeOffsetFraction = (0.24f + (index % 5) * 0.13f).coerceAtMost(0.86f),
            shape = TriggerShape.EDGE_TAB,
            widthDp = 24,
            heightDp = 62,
            cornerRadiusDp = 12,
            colorHex = "#38BDF8",
            borderColorHex = "#BAE6FD",
            alpha = 0.86f,
            presentation = WindowPresentation.FLOATING_WINDOW,
            windowWidthPercent = 82,
            windowHeightPercent = 44,
            customButtonColumns = 3,
            modules = listOf(EdgeModuleType.CUSTOM_BUTTONS),
            customButtons = listOf(
                EdgeQuickAction.NEW_CHAT,
                EdgeQuickAction.VOICE_INPUT,
                EdgeQuickAction.TOGGLE_TICKER,
                EdgeQuickAction.TOGGLE_TURBO,
                EdgeQuickAction.TOGGLE_AUTO_SPEAK,
                EdgeQuickAction.COMPACT_CONTEXT
            )
        )
    }
}

@Serializable
data class EdgeWorkspaceConfig(
    val interfaceMode: AppInterfaceMode = AppInterfaceMode.CLASSIC,
    /** When interfaceMode == EDGE_WIDGETS, launching ForgeMind starts the edge triggers and keeps the desktop clear. */
    val hideAppOnLaunch: Boolean = true,
    /** Allow multiple custom floating windows to stay open simultaneously. */
    val allowMultiWindow: Boolean = true,
    val hapticFeedback: Boolean = true,
    /**
     * Global layout lock:
     * - false = Edit / Customize mode (move/resize windows, move triggers, drag split dividers, confirm lock).
     * - true = Locked frameless mode (positions & sizes frozen for accidental-touch-proof daily use).
     */
    val layoutLocked: Boolean = true,
    /** Live translucent AI streaming marquee ticker across the full screen width. */
    val tickerEnabled: Boolean = false,
    /** Vertical position of the marquee ticker (0.02..0.92). */
    val tickerYFraction: Float = 0.08f,
    /** Calm reading scroll speed in dp/sec (20..110). */
    val tickerSpeedDpPerSec: Float = 44f,
    /** Current ticker font size in sp (tapping ticker shrinks text so 1..4 lines fit inside fixed strip height). */
    val tickerFontSizeSp: Float = 18f,
    /** Translucent backdrop alpha for the marquee strip (0.15..0.88). */
    val tickerAlpha: Float = 0.52f,
    val triggers: List<EdgeTriggerConfig> = defaultTriggers()
) {
    fun normalized(): EdgeWorkspaceConfig = copy(
        tickerYFraction = tickerYFraction.coerceIn(0.02f, 0.92f),
        tickerSpeedDpPerSec = tickerSpeedDpPerSec.coerceIn(20f, 110f),
        tickerFontSizeSp = tickerFontSizeSp.coerceIn(9f, 24f),
        tickerAlpha = tickerAlpha.coerceIn(0.15f, 0.88f),
        triggers = triggers.map { it.normalized() }
    )

    companion object {
        fun defaultTriggers(): List<EdgeTriggerConfig> = listOf(
            EdgeTriggerConfig(
                id = "edge_chat_drawer",
                title = "Чат",
                symbol = "●",
                iconId = "none",
                anchor = EdgeAnchor.RIGHT,
                edgeOffsetFraction = 0.28f,
                shape = TriggerShape.EDGE_SLIM_BAR,
                widthDp = 8,
                heightDp = 76,
                cornerRadiusDp = 10,
                colorHex = "#2B66DE",
                borderColorHex = "#7AA7FF",
                alpha = 0.82f,
                presentation = WindowPresentation.EDGE_DRAWER,
                windowWidthPercent = 94,
                windowHeightPercent = 76,
                windowXFraction = 0.03f,
                windowYFraction = 0.11f,
                frameless = true,
                modules = listOf(EdgeModuleType.CHAT)
            ),
            EdgeTriggerConfig(
                id = "edge_tools_deck",
                title = "Модели и инструменты",
                symbol = "⋮",
                iconId = "geo_dots3",
                anchor = EdgeAnchor.RIGHT,
                edgeOffsetFraction = 0.47f,
                shape = TriggerShape.EDGE_TAB,
                widthDp = 14,
                heightDp = 58,
                cornerRadiusDp = 12,
                colorHex = "#7AA7FF",
                borderColorHex = "#DCE8FF",
                alpha = 0.78f,
                presentation = WindowPresentation.FLOATING_WINDOW,
                windowWidthPercent = 92,
                windowHeightPercent = 66,
                windowXFraction = 0.04f,
                windowYFraction = 0.16f,
                windowLayout = WindowSplitLayout.TABS,
                modules = listOf(
                    EdgeModuleType.MODEL_SWITCHER,
                    EdgeModuleType.MCP_PLUGINS,
                    EdgeModuleType.ASSISTANTS_SKILLS,
                    EdgeModuleType.QUICK_SETTINGS
                )
            ),
            EdgeTriggerConfig(
                id = "edge_terminal_files",
                title = "Терминал и файлы",
                symbol = "‹",
                iconId = "geo_chevron",
                anchor = EdgeAnchor.RIGHT,
                edgeOffsetFraction = 0.65f,
                shape = TriggerShape.EDGE_ARC,
                widthDp = 14,
                heightDp = 68,
                cornerRadiusDp = 14,
                colorHex = "#43D18C",
                borderColorHex = "#B7F5D4",
                alpha = 0.78f,
                presentation = WindowPresentation.FLOATING_WINDOW,
                windowWidthPercent = 94,
                windowHeightPercent = 70,
                windowXFraction = 0.03f,
                windowYFraction = 0.15f,
                modules = listOf(
                    EdgeModuleType.TERMINAL,
                    EdgeModuleType.FILES
                )
            ),
            EdgeTriggerConfig(
                id = "edge_agent_control",
                title = "Агент и действия",
                symbol = "│",
                iconId = "geo_line",
                anchor = EdgeAnchor.LEFT,
                edgeOffsetFraction = 0.44f,
                shape = TriggerShape.EDGE_SLIM_BAR,
                widthDp = 8,
                heightDp = 68,
                cornerRadiusDp = 10,
                colorHex = "#F2B33D",
                borderColorHex = "#FFE3A3",
                alpha = 0.82f,
                presentation = WindowPresentation.EDGE_DRAWER,
                windowWidthPercent = 88,
                windowHeightPercent = 58,
                windowXFraction = 0.06f,
                windowYFraction = 0.18f,
                autoShowCondition = TriggerCondition.ON_APPROVAL,
                modules = listOf(
                    EdgeModuleType.AGENT_CONTROL,
                    EdgeModuleType.CUSTOM_BUTTONS
                ),
                customButtons = listOf(
                    EdgeQuickAction.VOICE_INPUT,
                    EdgeQuickAction.STOP_AGENT,
                    EdgeQuickAction.NEW_CHAT,
                    EdgeQuickAction.TOGGLE_TURBO,
                    EdgeQuickAction.TOGGLE_AUTO_SPEAK,
                    EdgeQuickAction.TOGGLE_TICKER,
                    EdgeQuickAction.TOGGLE_LAYOUT_EDIT,
                    EdgeQuickAction.OPEN_SETTINGS
                ),
                customButtonColumns = 2
            ),
            EdgeTriggerConfig(
                id = "edge_ai_ticker",
                title = "Бегущая строка ИИ",
                symbol = "→",
                iconId = "ticker",
                anchor = EdgeAnchor.LEFT,
                edgeOffsetFraction = 0.24f,
                shape = TriggerShape.EDGE_TAB,
                widthDp = 16,
                heightDp = 46,
                cornerRadiusDp = 12,
                colorHex = "#38BDF8",
                borderColorHex = "#BAE6FD",
                alpha = 0.80f,
                quickAction = EdgeQuickAction.TOGGLE_TICKER,
                modules = listOf(EdgeModuleType.CHAT)
            )
        )

        fun splitChatModelsPreset(
            currentMode: AppInterfaceMode = AppInterfaceMode.EDGE_WIDGETS,
            layout: WindowSplitLayout = WindowSplitLayout.SPLIT_VERTICAL
        ): EdgeWorkspaceConfig =
            EdgeWorkspaceConfig(
                interfaceMode = currentMode,
                triggers = listOf(
                    EdgeTriggerConfig(
                        id = "edge_split_chat_models",
                        title = "Чат + Модели",
                        symbol = "‖",
                        iconId = "geo_prism",
                        anchor = EdgeAnchor.RIGHT,
                        edgeOffsetFraction = 0.34f,
                        shape = TriggerShape.EDGE_TAB,
                        widthDp = 24,
                        heightDp = 72,
                        cornerRadiusDp = 12,
                        colorHex = "#2B66DE",
                        borderColorHex = "#7AA7FF",
                        alpha = 0.84f,
                        presentation = WindowPresentation.FLOATING_WINDOW,
                        windowWidthPercent = 96,
                        windowHeightPercent = 86,
                        windowXFraction = 0.02f,
                        windowYFraction = 0.07f,
                        windowLayout = layout,
                        splitRatio = if (layout == WindowSplitLayout.SPLIT_VERTICAL) 0.58f else 0.56f,
                        modules = listOf(
                            EdgeModuleType.CHAT,
                            EdgeModuleType.MODEL_SWITCHER
                        )
                    ),
                    defaultTriggers()[3],
                    defaultTriggers()[4]
                )
            )

        fun minimalPreset(currentMode: AppInterfaceMode = AppInterfaceMode.EDGE_WIDGETS): EdgeWorkspaceConfig =
            EdgeWorkspaceConfig(
                interfaceMode = currentMode,
                triggers = listOf(
                    defaultTriggers()[0],
                    EdgeTriggerConfig(
                        id = "edge_min_hub",
                        title = "Центр управления",
                        symbol = "⋮",
                        iconId = "geo_dots3",
                        anchor = EdgeAnchor.LEFT,
                        edgeOffsetFraction = 0.45f,
                        shape = TriggerShape.EDGE_TAB,
                        widthDp = 14,
                        heightDp = 56,
                        cornerRadiusDp = 12,
                        colorHex = "#7AA7FF",
                        borderColorHex = "#FFFFFF",
                        alpha = 0.80f,
                        presentation = WindowPresentation.FLOATING_WINDOW,
                        windowWidthPercent = 90,
                        windowHeightPercent = 66,
                        autoShowCondition = TriggerCondition.ON_APPROVAL,
                        modules = listOf(
                            EdgeModuleType.AGENT_CONTROL,
                            EdgeModuleType.MODEL_SWITCHER,
                            EdgeModuleType.CUSTOM_BUTTONS,
                            EdgeModuleType.QUICK_SETTINGS
                        ),
                        customButtons = listOf(
                            EdgeQuickAction.VOICE_INPUT,
                            EdgeQuickAction.STOP_AGENT,
                            EdgeQuickAction.TOGGLE_TICKER,
                            EdgeQuickAction.TOGGLE_LAYOUT_EDIT,
                            EdgeQuickAction.OPEN_TERMINAL,
                            EdgeQuickAction.OPEN_FILES,
                            EdgeQuickAction.OPEN_BROWSER,
                            EdgeQuickAction.OPEN_SETTINGS
                        ),
                        customButtonColumns = 2
                    )
                )
            )

        fun commandCenterPreset(currentMode: AppInterfaceMode = AppInterfaceMode.EDGE_WIDGETS): EdgeWorkspaceConfig =
            EdgeWorkspaceConfig(
                interfaceMode = currentMode,
                triggers = defaultTriggers() + listOf(
                    EdgeTriggerConfig(
                        id = "edge_voice_dot",
                        title = "Голос",
                        symbol = "◉",
                        iconId = "geo_orb",
                        anchor = EdgeAnchor.LEFT,
                        edgeOffsetFraction = 0.62f,
                        shape = TriggerShape.EDGE_ARC,
                        widthDp = 15,
                        heightDp = 58,
                        cornerRadiusDp = 14,
                        colorHex = "#FF6B6B",
                        borderColorHex = "#FFD0D0",
                        alpha = 0.84f,
                        quickAction = EdgeQuickAction.VOICE_INPUT,
                        modules = listOf(EdgeModuleType.CHAT)
                    ),
                    EdgeTriggerConfig(
                        id = "edge_memory_browser",
                        title = "Память и браузер",
                        symbol = "∿",
                        iconId = "geo_wave",
                        anchor = EdgeAnchor.TOP,
                        edgeOffsetFraction = 0.50f,
                        shape = TriggerShape.EDGE_SLIM_BAR,
                        widthDp = 72,
                        heightDp = 9,
                        cornerRadiusDp = 9,
                        colorHex = "#A78BFA",
                        borderColorHex = "#E9DDFF",
                        alpha = 0.80f,
                        presentation = WindowPresentation.EDGE_DRAWER,
                        windowWidthPercent = 94,
                        windowHeightPercent = 68,
                        modules = listOf(
                            EdgeModuleType.MEMORY,
                            EdgeModuleType.BROWSER,
                            EdgeModuleType.APP_SCREEN_PORTAL
                        )
                    )
                )
            )

        fun blankPreset(currentMode: AppInterfaceMode = AppInterfaceMode.EDGE_WIDGETS): EdgeWorkspaceConfig =
            EdgeWorkspaceConfig(
                interfaceMode = currentMode,
                triggers = emptyList()
            )
    }
}
