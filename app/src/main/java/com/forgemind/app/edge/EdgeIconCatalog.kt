package com.forgemind.app.edge

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.ui.graphics.vector.ImageVector
import com.forgemind.app.R
import com.forgemind.app.data.model.EdgeModuleType
import com.forgemind.app.data.model.EdgeQuickAction
import com.forgemind.app.data.model.EdgeTriggerConfig

/**
 * Unified ForgeMind vector icon registry for both the live edge overlay ([EdgeWorkspaceService])
 * and the Compose workspace / visual designer ([EdgeWorkspaceScreen], [EdgeWorkspaceActivity]).
 *
 * Includes two curated groups:
 * 1. [minimalEntries]: subtle phone-native geometric/abstract glyphs designed for flush edge triggers.
 * 2. [semanticEntries]: clear functional icons representing ForgeMind modules & actions.
 */
object EdgeIconCatalog {

    data class IconEntry(
        val id: String,
        val label: String,
        @DrawableRes val drawableRes: Int,
        val composeIcon: ImageVector,
        val isMinimal: Boolean = false,
        @StringRes val labelRes: Int = 0
    )

    const val ID_NONE = "none"
    const val ID_AUTO = "auto"
    const val ID_TEXT = "text"

    /** Custom-drawn minimalist graphic vector emblems designed to look sleek on phone glass. */
    val minimalEntries: List<IconEntry> = listOf(
        IconEntry("geo_prism", "Prism", R.drawable.ic_fm_emblem_prism, Icons.Rounded.Diamond, isMinimal = true, labelRes = R.string.edge_icon_geo_prism),
        IconEntry("geo_orbit", "Orbit", R.drawable.ic_fm_emblem_orbit, Icons.Rounded.RadioButtonChecked, isMinimal = true, labelRes = R.string.edge_icon_geo_orbit),
        IconEntry("geo_hexcore", "Hex core", R.drawable.ic_fm_emblem_hexcore, Icons.Rounded.Hub, isMinimal = true, labelRes = R.string.edge_icon_geo_hexcore),
        IconEntry("geo_aperture", "Aperture", R.drawable.ic_fm_emblem_aperture, Icons.Rounded.RadioButtonUnchecked, isMinimal = true, labelRes = R.string.edge_icon_geo_aperture),
        IconEntry("geo_constellation", "Constellation", R.drawable.ic_fm_emblem_constellation, Icons.Rounded.AutoAwesome, isMinimal = true, labelRes = R.string.edge_icon_geo_constellation),
        IconEntry("geo_pulse", "Pulse", R.drawable.ic_fm_emblem_pulse, Icons.Rounded.Waves, isMinimal = true, labelRes = R.string.edge_icon_geo_pulse),
        IconEntry("geo_portal", "Portal", R.drawable.ic_fm_emblem_portal, Icons.Rounded.Layers, isMinimal = true, labelRes = R.string.edge_icon_geo_portal),
        IconEntry("geo_compass", "Compass", R.drawable.ic_fm_emblem_compass, Icons.Rounded.Explore, isMinimal = true, labelRes = R.string.edge_icon_geo_compass),
        IconEntry("geo_wing", "Blade", R.drawable.ic_fm_emblem_wing, Icons.Rounded.Bolt, isMinimal = true, labelRes = R.string.edge_icon_geo_wing),
        IconEntry("geo_infinity", "Loop", R.drawable.ic_fm_emblem_infinity, Icons.Rounded.Waves, isMinimal = true, labelRes = R.string.edge_icon_geo_infinity),
        IconEntry("geo_lotus", "Lotus", R.drawable.ic_fm_emblem_lotus, Icons.Rounded.AutoAwesome, isMinimal = true, labelRes = R.string.edge_icon_geo_lotus),
        IconEntry("geo_lens", "Lens", R.drawable.ic_fm_emblem_lens, Icons.Rounded.RadioButtonChecked, isMinimal = true, labelRes = R.string.edge_icon_geo_lens),
        IconEntry("geo_diamond", "Crystal", R.drawable.ic_fm_emblem_diamond, Icons.Rounded.Diamond, isMinimal = true, labelRes = R.string.edge_icon_geo_diamond),
        IconEntry("geo_crescent", "Crescent", R.drawable.ic_fm_emblem_crescent, Icons.Rounded.DarkMode, isMinimal = true, labelRes = R.string.edge_icon_geo_crescent)
    )

    /** Clear functional icons matching ForgeMind modules and actions. */
    val semanticEntries: List<IconEntry> = listOf(
        IconEntry("chat", "Chat", R.drawable.ic_fm_chat, Icons.Rounded.ChatBubble, labelRes = R.string.edge_icon_chat),
        IconEntry("spark", "AI / Models", R.drawable.ic_fm_ai_spark, Icons.Rounded.AutoAwesome, labelRes = R.string.edge_icon_spark),
        IconEntry("ticker", "AI Ticker", R.drawable.ic_fm_ticker, Icons.Rounded.Subtitles, labelRes = R.string.edge_icon_ticker),
        IconEntry("terminal", "Terminal", R.drawable.ic_fm_terminal, Icons.Rounded.Terminal, labelRes = R.string.edge_icon_terminal),
        IconEntry("bolt", "Agent / Turbo", R.drawable.ic_fm_turbo, Icons.Rounded.Bolt, labelRes = R.string.edge_icon_bolt),
        IconEntry("mcp", "MCP Hub", R.drawable.ic_fm_mcp, Icons.Rounded.Hub, labelRes = R.string.edge_icon_mcp),
        IconEntry("skills", "Profiles", R.drawable.ic_fm_assistant, Icons.Rounded.SmartToy, labelRes = R.string.edge_icon_skills),
        IconEntry("prompts", "Skills", R.drawable.ic_fm_emblem_constellation, Icons.Rounded.AutoFixHigh, labelRes = R.string.edge_icon_prompts),
        IconEntry("memory", "Memory", R.drawable.ic_fm_memory, Icons.Rounded.Psychology, labelRes = R.string.edge_icon_memory),
        IconEntry("files", "Files", R.drawable.ic_fm_files, Icons.Rounded.Folder, labelRes = R.string.edge_icon_files),
        IconEntry("browser", "Browser", R.drawable.ic_fm_browser, Icons.Rounded.Public, labelRes = R.string.edge_icon_browser),
        IconEntry("mic", "Voice", R.drawable.ic_fm_mic, Icons.Rounded.Mic, labelRes = R.string.edge_icon_mic),
        IconEntry("tune", "Window setup", R.drawable.ic_fm_settings, Icons.Rounded.Tune, labelRes = R.string.edge_icon_tune),
        IconEntry("settings", "Settings", R.drawable.ic_fm_gear, Icons.Rounded.Settings, labelRes = R.string.edge_icon_settings),
        IconEntry("layers", "Windows", R.drawable.ic_fm_layers, Icons.Rounded.Layers, labelRes = R.string.edge_icon_layers),
        IconEntry("key", "Keys / API", R.drawable.ic_fm_key, Icons.Rounded.Key, labelRes = R.string.edge_icon_key),
        IconEntry("speaker", "Speech", R.drawable.ic_fm_speaker, Icons.Rounded.VolumeUp, labelRes = R.string.edge_icon_speaker),
        IconEntry("compact", "Compact", R.drawable.ic_fm_context, Icons.Rounded.Compress, labelRes = R.string.edge_icon_compact),
        IconEntry("add", "New", R.drawable.ic_fm_add, Icons.Rounded.Add, labelRes = R.string.edge_icon_add),
        IconEntry("stop", "Stop", R.drawable.ic_fm_stop, Icons.Rounded.Stop, labelRes = R.string.edge_icon_stop)
    )

    val entries: List<IconEntry> = minimalEntries + semanticEntries

    private val byId = entries.associateBy { it.id }

    fun entryById(id: String?): IconEntry? = byId[id?.trim()?.lowercase()]

    fun isCleanShapeOnly(trig: EdgeTriggerConfig): Boolean =
        trig.iconId.trim().equals(ID_NONE, ignoreCase = true)

    fun autoIconIdFor(trig: EdgeTriggerConfig): String {
        trig.quickAction?.let { return iconIdForAction(it) }
        val primary = trig.modules.firstOrNull() ?: EdgeModuleType.CHAT
        return iconIdForModule(primary)
    }

    fun iconIdForModule(module: EdgeModuleType): String = when (module) {
        EdgeModuleType.CHAT -> "chat"
        EdgeModuleType.MODEL_SWITCHER -> "spark"
        EdgeModuleType.MCP_PLUGINS -> "mcp"
        EdgeModuleType.ASSISTANTS_SKILLS -> "skills"
        EdgeModuleType.SKILLS_PROMPTS -> "prompts"
        EdgeModuleType.MEMORY -> "memory"
        EdgeModuleType.AGENT_CONTROL -> "bolt"
        EdgeModuleType.TERMINAL -> "terminal"
        EdgeModuleType.QUICK_SETTINGS -> "tune"
        EdgeModuleType.CONNECTION_CENTER -> "bolt"
        EdgeModuleType.FILES -> "files"
        EdgeModuleType.BROWSER -> "browser"
        EdgeModuleType.CUSTOM_BUTTONS -> "layers"
        EdgeModuleType.APP_SCREEN_PORTAL -> "settings"
    }

    fun iconIdForAction(action: EdgeQuickAction): String = when (action) {
        EdgeQuickAction.VOICE_INPUT -> "mic"
        EdgeQuickAction.STOP_AGENT -> "stop"
        EdgeQuickAction.NEW_CHAT -> "add"
        EdgeQuickAction.TOGGLE_TURBO -> "bolt"
        EdgeQuickAction.TOGGLE_AUTO_SPEAK -> "speaker"
        EdgeQuickAction.STOP_TTS -> "speaker_off"
        EdgeQuickAction.COMPACT_CONTEXT -> "compact"
        EdgeQuickAction.TOGGLE_TICKER -> "ticker"
        EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> "tune"
        EdgeQuickAction.RECONNECT_ALL_STACK -> "bolt"
        EdgeQuickAction.RECONNECT_CODING_STACK -> "terminal"
        EdgeQuickAction.RECONNECT_SERVER_STACK -> "mcp"
        EdgeQuickAction.OPEN_RECONNECT_CENTER -> "bolt"
        EdgeQuickAction.OPEN_PERMISSIONS_RECOVERY -> "settings"
        EdgeQuickAction.OPEN_TERMUX_SETUP -> "terminal"
        EdgeQuickAction.OPEN_CHAT -> "chat"
        EdgeQuickAction.OPEN_FILES -> "files"
        EdgeQuickAction.OPEN_TERMINAL -> "terminal"
        EdgeQuickAction.OPEN_BROWSER -> "browser"
        EdgeQuickAction.OPEN_SETTINGS -> "settings"
        EdgeQuickAction.OPEN_SETTINGS_PROVIDERS -> "key"
        EdgeQuickAction.OPEN_SETTINGS_MCP -> "mcp"
        EdgeQuickAction.OPEN_SETTINGS_VOICE -> "mic"
        EdgeQuickAction.OPEN_ASSISTANTS -> "skills"
        EdgeQuickAction.OPEN_SKILLS -> "prompts"
        EdgeQuickAction.OPEN_MEMORY -> "memory"
        EdgeQuickAction.EXPORT_BACKUP -> "backup"
        EdgeQuickAction.EXPORT_MARKDOWN -> "markdown"
        EdgeQuickAction.OPEN_EDGE_DESIGNER -> "tune"
        EdgeQuickAction.SWITCH_TO_CLASSIC -> "layers"
        EdgeQuickAction.CLOSE_ALL_WINDOWS -> "close"
        EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> "geo_aperture"
    }

    /** Returns null when user selected [ID_NONE] (clean flush shape) or [ID_TEXT] (custom symbol). */
    @DrawableRes
    fun resolveTriggerDrawable(trig: EdgeTriggerConfig): Int? {
        val clean = trig.iconId.trim().lowercase()
        if (clean == ID_NONE || clean == ID_TEXT) return null
        val targetId = if (clean.isBlank() || clean == ID_AUTO) autoIconIdFor(trig) else clean
        return drawableForId(targetId)
    }

    fun resolveTriggerComposeIcon(trig: EdgeTriggerConfig): ImageVector? {
        val clean = trig.iconId.trim().lowercase()
        if (clean == ID_NONE || clean == ID_TEXT) return null
        val targetId = if (clean.isBlank() || clean == ID_AUTO) autoIconIdFor(trig) else clean
        return composeIconForId(targetId)
    }

    @DrawableRes
    fun drawableForModule(module: EdgeModuleType): Int = drawableForId(iconIdForModule(module))

    @DrawableRes
    fun drawableForAction(action: EdgeQuickAction): Int = when (action) {
        EdgeQuickAction.STOP_TTS -> R.drawable.ic_fm_speaker_off
        EdgeQuickAction.CLOSE_ALL_WINDOWS -> R.drawable.ic_fm_close
        else -> drawableForId(iconIdForAction(action))
    }

    fun composeIconForModule(module: EdgeModuleType): ImageVector = composeIconForId(iconIdForModule(module))

    fun composeIconForAction(action: EdgeQuickAction): ImageVector = when (action) {
        EdgeQuickAction.STOP_TTS -> Icons.Rounded.VolumeOff
        EdgeQuickAction.CLOSE_ALL_WINDOWS -> Icons.Rounded.Close
        EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> Icons.Rounded.LockOpen
        else -> composeIconForId(iconIdForAction(action))
    }

    @DrawableRes
    fun drawableForId(id: String): Int = when (id) {
        "speaker_off" -> R.drawable.ic_fm_speaker_off
        "close" -> R.drawable.ic_fm_close
        "expand" -> R.drawable.ic_edge_expand
        "backup" -> R.drawable.ic_fm_files
        "markdown" -> R.drawable.ic_fm_chat
        // Legacy minimalist IDs kept compatible with older saved triggers
        "geo_line" -> R.drawable.ic_edge_geo_line
        "geo_dual" -> R.drawable.ic_edge_geo_dual
        "geo_dots3" -> R.drawable.ic_edge_geo_dots3
        "geo_chevron" -> R.drawable.ic_edge_geo_chevron
        "geo_orb" -> R.drawable.ic_edge_geo_orb
        "geo_ring" -> R.drawable.ic_edge_geo_ring
        "geo_wave" -> R.drawable.ic_edge_geo_wave
        else -> byId[id]?.drawableRes ?: R.drawable.ic_fm_ai_spark
    }

    fun composeIconForId(id: String): ImageVector = when (id) {
        "speaker_off" -> Icons.Rounded.VolumeOff
        "close" -> Icons.Rounded.Close
        "expand" -> Icons.Rounded.OpenInFull
        "backup" -> Icons.Rounded.Backup
        "markdown" -> Icons.Rounded.Description
        "geo_line" -> Icons.Rounded.Remove
        "geo_dual" -> Icons.Rounded.DragHandle
        "geo_dots3" -> Icons.Rounded.MoreVert
        "geo_chevron" -> Icons.Rounded.ChevronLeft
        "geo_orb" -> Icons.Rounded.RadioButtonChecked
        "geo_ring" -> Icons.Rounded.RadioButtonUnchecked
        "geo_wave" -> Icons.Rounded.Waves
        else -> byId[id]?.composeIcon ?: Icons.Rounded.AutoAwesome
    }

    /** Semantic accent hex per quick action (matches ForgeMind Graphite status/accent rules). */
    fun accentHexForAction(action: EdgeQuickAction): String = when (action) {
        EdgeQuickAction.VOICE_INPUT -> "#FF6B6B"
        EdgeQuickAction.STOP_AGENT, EdgeQuickAction.CLOSE_ALL_WINDOWS, EdgeQuickAction.STOP_TTS -> "#FF6B6B"
        EdgeQuickAction.NEW_CHAT -> "#43D18C"
        EdgeQuickAction.TOGGLE_TURBO, EdgeQuickAction.COMPACT_CONTEXT -> "#F2B33D"
        EdgeQuickAction.TOGGLE_AUTO_SPEAK, EdgeQuickAction.OPEN_SETTINGS_VOICE -> "#A78BFA"
        EdgeQuickAction.TOGGLE_TICKER -> "#38BDF8"
        EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> "#43D18C"
        EdgeQuickAction.OPEN_TERMINAL, EdgeQuickAction.OPEN_FILES -> "#43D18C"
        EdgeQuickAction.OPEN_EDGE_DESIGNER, EdgeQuickAction.OPEN_SETTINGS_PROVIDERS -> "#7AA7FF"
        EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> "#6366F1"
        else -> "#7AA7FF"
    }
}
