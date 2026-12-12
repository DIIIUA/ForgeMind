package com.forgemind.app.data.model

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Top-level launch & UI modes of ForgeMind:
 * - CLASSIC: standard full-screen ForgeMind activity with bottom navigation.
 * - EDGE_WIDGETS: tapping the launcher icon starts the floating edge buttons and hides the classic shell
 *   (classic settings can still be opened anytime from the buttons or notification).
 * - BOTH: tapping the launcher icon starts both the floating edge buttons AND keeps the classic shell open.
 */
@Serializable
enum class AppInterfaceMode {
    CLASSIC,
    EDGE_WIDGETS,
    BOTH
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
    CONNECTION_CENTER,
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
    RECONNECT_ALL_STACK,
    RECONNECT_CODING_STACK,
    RECONNECT_SERVER_STACK,
    OPEN_RECONNECT_CENTER,
    OPEN_PERMISSIONS_RECOVERY,
    OPEN_TERMUX_SETUP,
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
    CLOSE_ALL_WINDOWS,
    TOGGLE_DOCK_BUTTONS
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
    /** False for windows opened by an "Open X" action: they live in the stage without a button on the edge. */
    val showEdgeButton: Boolean = true,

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
    val quickControl: QuickControlBinding? = null,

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
        EdgeQuickAction.RECONNECT_ALL_STACK,
        EdgeQuickAction.VOICE_INPUT,
        EdgeQuickAction.STOP_AGENT,
        EdgeQuickAction.NEW_CHAT,
        EdgeQuickAction.TOGGLE_TURBO,
        EdgeQuickAction.TOGGLE_TICKER,
        EdgeQuickAction.TOGGLE_LAYOUT_EDIT
    ),
    val customButtonColumns: Int = 2,
    val customControls: List<QuickControlBinding> = emptyList(),
    val portalSection: String = "SETTINGS"
) {
    fun normalized(): EdgeTriggerConfig = copy(
        quickControl = quickControl?.normalized()?.takeIf { it.id.isNotBlank() },
        quickAction = if (quickControl != null) null else quickAction,
        customControls = customControls.map { it.normalized() }.filter { it.id.isNotBlank() }.distinct(),
        title = title.trim().ifBlank { "Panel" }.take(36),
        symbol = symbol.trim().take(6).ifBlank { "●" },
        iconId = iconId.trim().lowercase().ifBlank { "auto" }.take(24),
        edgeOffsetFraction = edgeOffsetFraction.coerceIn(0.0f, 1.0f),
        freeXFraction = freeXFraction.coerceIn(0.0f, 1.0f),
        freeYFraction = freeYFraction.coerceIn(0.0f, 1.0f),
        snapToEdge = anchor != EdgeAnchor.FREE,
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

    /** True for the mandatory master dock trigger that hides/reveals all other buttons on screen. */
    fun isMasterDock(): Boolean =
        id == EdgeWorkspaceConfig.MASTER_DOCK_ID || quickAction == EdgeQuickAction.TOGGLE_DOCK_BUTTONS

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
            EdgeModuleType.CONNECTION_CENTER -> 205 to 195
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
            // Windows show their modules as tabs only, so the largest module sets the minimum. The stored
            // windowLayout of old configs is ignored; splitting a view belongs to the module itself.
            val headerAllowanceDp = if (trigger.showWindowHeader || mods.size > 1) 34 else 14
            val rawW = mods.maxOf { minModuleDp(it, trigger.customButtonColumns).first }
            val rawH = mods.maxOf { minModuleDp(it, trigger.customButtonColumns).second } + headerAllowanceDp
            val safeMaxW = maxViewportWidthDp.coerceAtLeast(160)
            val safeMaxH = maxViewportHeightDp.coerceAtLeast(180)
            return rawW.coerceIn(140, safeMaxW) to rawH.coerceIn(150, safeMaxH)
        }
        fun functionButtonPanelTemplate(index: Int): EdgeTriggerConfig = EdgeTriggerConfig(
            id = UUID.randomUUID().toString(),
            title = "Действия ${index + 1}",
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
                EdgeQuickAction.RECONNECT_ALL_STACK,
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
    /** When true, only the mandatory master dock button stays on screen; all other edge buttons are hidden inside it. */
    val buttonsCollapsed: Boolean = false,
    /** One-time migration flag so legacy default triggers stop force-opening over Chat on approval. */
    val approvalAutoOpenMigrated: Boolean = false,
    val triggers: List<EdgeTriggerConfig> = defaultTriggers()
) {
    fun normalized(): EdgeWorkspaceConfig {
        val migratedTriggers = triggers.map { raw ->
            val clean = raw.normalized()
            if (!approvalAutoOpenMigrated &&
                clean.autoShowCondition == TriggerCondition.ON_APPROVAL &&
                clean.id in LEGACY_APPROVAL_AUTO_OPEN_IDS
            ) {
                clean.copy(autoShowCondition = TriggerCondition.MANUAL)
            } else {
                clean
            }
        }
        return copy(
            tickerYFraction = tickerYFraction.coerceIn(0.0f, 1.0f),
            tickerSpeedDpPerSec = tickerSpeedDpPerSec.coerceIn(20f, 110f),
            tickerFontSizeSp = tickerFontSizeSp.coerceIn(9f, 24f),
            tickerAlpha = tickerAlpha.coerceIn(0.15f, 0.88f),
            approvalAutoOpenMigrated = true,
            triggers = ensureMasterDock(migratedTriggers)
        )
    }

    companion object {
        const val MASTER_DOCK_ID = "edge_master_dock"
        private val LEGACY_APPROVAL_AUTO_OPEN_IDS = setOf("edge_agent_control", "edge_min_hub")

        /**
         * Mandatory always-on master dock button: tapping hides all other edge buttons into it,
         * and tapping again flies them smoothly back out to their saved positions.
         */
        fun defaultMasterDockTrigger(): EdgeTriggerConfig = EdgeTriggerConfig(
            id = MASTER_DOCK_ID,
            title = "Все кнопки",
            symbol = "❖",
            iconId = "geo_aperture",
            enabled = true,
            showEdgeButton = true,
            anchor = EdgeAnchor.RIGHT,
            edgeOffsetFraction = 0.19f,
            shape = TriggerShape.EDGE_TAB,
            widthDp = 24,
            heightDp = 46,
            cornerRadiusDp = 14,
            colorHex = "#6366F1",
            borderColorHex = "#E0E7FF",
            alpha = 0.90f,
            quickAction = EdgeQuickAction.TOGGLE_DOCK_BUTTONS,
            modules = listOf(EdgeModuleType.CHAT)
        )

        /** Guarantees exactly one mandatory, enabled, visible master dock trigger in every config. */
        fun ensureMasterDock(list: List<EdgeTriggerConfig>): List<EdgeTriggerConfig> {
            val existing = list.firstOrNull { it.isMasterDock() }
            val master = (existing ?: defaultMasterDockTrigger()).copy(
                id = MASTER_DOCK_ID,
                enabled = true,
                showEdgeButton = true,
                quickControl = null,
                quickAction = EdgeQuickAction.TOGGLE_DOCK_BUTTONS
            ).normalized()
            val others = list.filterNot { it.isMasterDock() }
            return listOf(master) + others
        }

        /**
         * Ergonomic default layout designed around natural thumb reach (19%..64% height),
         * clear icon recognition over bare stripes, and zero conflict with top notification shade or
         * bottom system Back-gesture zones:
         * - Right edge (primary thumb hemisphere): Master Dock (hide/fly-out all buttons),
         *   Models/MCP/Settings, Chat (center-thumb), Workspace (Browser/Files/Terminal).
         * - Left edge (control hemisphere): AI Streaming Ticker toggle, Quick Actions & Button Builder Hub.
         */
        fun defaultTriggers(): List<EdgeTriggerConfig> = listOf(
            defaultMasterDockTrigger(),
            EdgeTriggerConfig(
                id = "edge_chat_drawer",
                title = "Чат ИИ",
                symbol = "●",
                iconId = "chat",
                anchor = EdgeAnchor.RIGHT,
                edgeOffsetFraction = 0.48f,
                shape = TriggerShape.EDGE_TAB,
                widthDp = 24,
                heightDp = 68,
                cornerRadiusDp = 12,
                colorHex = "#2B66DE",
                borderColorHex = "#7AA7FF",
                alpha = 0.88f,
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
                title = "Модели и Настройки",
                symbol = "⋮",
                iconId = "settings",
                anchor = EdgeAnchor.RIGHT,
                edgeOffsetFraction = 0.33f,
                shape = TriggerShape.EDGE_TAB,
                widthDp = 22,
                heightDp = 54,
                cornerRadiusDp = 12,
                colorHex = "#7AA7FF",
                borderColorHex = "#DCE8FF",
                alpha = 0.84f,
                presentation = WindowPresentation.FLOATING_WINDOW,
                windowWidthPercent = 92,
                windowHeightPercent = 70,
                windowXFraction = 0.04f,
                windowYFraction = 0.14f,
                windowLayout = WindowSplitLayout.TABS,
                modules = listOf(
                    EdgeModuleType.MODEL_SWITCHER,
                    EdgeModuleType.MCP_PLUGINS,
                    EdgeModuleType.QUICK_SETTINGS,
                    EdgeModuleType.APP_SCREEN_PORTAL
                )
            ),
            EdgeTriggerConfig(
                id = "edge_terminal_files",
                title = "Браузер, Файлы и Терминал",
                symbol = "‹",
                iconId = "terminal",
                anchor = EdgeAnchor.RIGHT,
                edgeOffsetFraction = 0.64f,
                shape = TriggerShape.EDGE_ARC,
                widthDp = 22,
                heightDp = 62,
                cornerRadiusDp = 14,
                colorHex = "#43D18C",
                borderColorHex = "#B7F5D4",
                alpha = 0.84f,
                presentation = WindowPresentation.FLOATING_WINDOW,
                windowWidthPercent = 94,
                windowHeightPercent = 74,
                windowXFraction = 0.03f,
                windowYFraction = 0.13f,
                modules = listOf(
                    EdgeModuleType.BROWSER,
                    EdgeModuleType.FILES,
                    EdgeModuleType.TERMINAL
                )
            ),
            EdgeTriggerConfig(
                id = "edge_agent_control",
                title = "Пульт и кнопки",
                symbol = "⌘",
                iconId = "tune",
                anchor = EdgeAnchor.LEFT,
                edgeOffsetFraction = 0.50f,
                shape = TriggerShape.EDGE_TAB,
                widthDp = 22,
                heightDp = 62,
                cornerRadiusDp = 12,
                colorHex = "#F2B33D",
                borderColorHex = "#FFE3A3",
                alpha = 0.86f,
                presentation = WindowPresentation.EDGE_DRAWER,
                windowWidthPercent = 90,
                windowHeightPercent = 60,
                windowXFraction = 0.05f,
                windowYFraction = 0.18f,
                autoShowCondition = TriggerCondition.MANUAL,
                modules = listOf(
                    EdgeModuleType.CUSTOM_BUTTONS,
                    EdgeModuleType.AGENT_CONTROL
                ),
                customButtons = listOf(
                    EdgeQuickAction.VOICE_INPUT,
                    EdgeQuickAction.NEW_CHAT,
                    EdgeQuickAction.STOP_AGENT,
                    EdgeQuickAction.TOGGLE_LAYOUT_EDIT,
                    EdgeQuickAction.OPEN_EDGE_DESIGNER,
                    EdgeQuickAction.OPEN_SETTINGS,
                    EdgeQuickAction.TOGGLE_TICKER,
                    EdgeQuickAction.SWITCH_TO_CLASSIC
                ),
                customButtonColumns = 2
            ),
            EdgeTriggerConfig(
                id = "edge_ai_ticker",
                title = "Бегущая строка ИИ",
                symbol = "→",
                iconId = "ticker",
                anchor = EdgeAnchor.LEFT,
                edgeOffsetFraction = 0.34f,
                shape = TriggerShape.EDGE_TAB,
                widthDp = 22,
                heightDp = 50,
                cornerRadiusDp = 12,
                colorHex = "#38BDF8",
                borderColorHex = "#BAE6FD",
                alpha = 0.84f,
                quickAction = EdgeQuickAction.TOGGLE_TICKER,
                modules = listOf(EdgeModuleType.CHAT)
            )
        )

        fun splitChatModelsPreset(
            currentMode: AppInterfaceMode = AppInterfaceMode.EDGE_WIDGETS,
            layout: WindowSplitLayout = WindowSplitLayout.SPLIT_VERTICAL
        ): EdgeWorkspaceConfig {
            val defaults = defaultTriggers().associateBy { it.id }
            return EdgeWorkspaceConfig(
                interfaceMode = currentMode,
                triggers = listOfNotNull(
                    defaultMasterDockTrigger(),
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
                    defaults["edge_agent_control"],
                    defaults["edge_ai_ticker"]
                )
            )
        }

        fun minimalPreset(currentMode: AppInterfaceMode = AppInterfaceMode.EDGE_WIDGETS): EdgeWorkspaceConfig {
            val defaults = defaultTriggers().associateBy { it.id }
            return EdgeWorkspaceConfig(
                interfaceMode = currentMode,
                triggers = listOfNotNull(
                    defaultMasterDockTrigger(),
                    defaults["edge_chat_drawer"],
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
                        autoShowCondition = TriggerCondition.MANUAL,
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
        }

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
                triggers = listOf(defaultMasterDockTrigger())
            )
    }
}
