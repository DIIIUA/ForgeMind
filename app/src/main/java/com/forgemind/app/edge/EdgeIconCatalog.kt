package com.forgemind.app.edge

import androidx.annotation.DrawableRes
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
        val isMinimal: Boolean = false
    )

    const val ID_NONE = "none"
    const val ID_AUTO = "auto"
    const val ID_TEXT = "text"

    /** Custom-drawn minimalist graphic vector emblems designed to look sleek on phone glass. */
    val minimalEntries: List<IconEntry> = listOf(
        IconEntry("geo_prism", "Призма", R.drawable.ic_fm_emblem_prism, Icons.Rounded.Diamond, isMinimal = true),
        IconEntry("geo_orbit", "Орбита", R.drawable.ic_fm_emblem_orbit, Icons.Rounded.RadioButtonChecked, isMinimal = true),
        IconEntry("geo_hexcore", "Гекса-ядро", R.drawable.ic_fm_emblem_hexcore, Icons.Rounded.Hub, isMinimal = true),
        IconEntry("geo_aperture", "Диафрагма", R.drawable.ic_fm_emblem_aperture, Icons.Rounded.RadioButtonUnchecked, isMinimal = true),
        IconEntry("geo_constellation", "Созвездие", R.drawable.ic_fm_emblem_constellation, Icons.Rounded.AutoAwesome, isMinimal = true),
        IconEntry("geo_pulse", "Импульс", R.drawable.ic_fm_emblem_pulse, Icons.Rounded.Waves, isMinimal = true),
        IconEntry("geo_portal", "Портал", R.drawable.ic_fm_emblem_portal, Icons.Rounded.Layers, isMinimal = true),
        IconEntry("geo_compass", "Компас", R.drawable.ic_fm_emblem_compass, Icons.Rounded.Explore, isMinimal = true),
        IconEntry("geo_wing", "Клинок", R.drawable.ic_fm_emblem_wing, Icons.Rounded.Bolt, isMinimal = true),
        IconEntry("geo_infinity", "Петля", R.drawable.ic_fm_emblem_infinity, Icons.Rounded.Waves, isMinimal = true),
        IconEntry("geo_lotus", "Лотос", R.drawable.ic_fm_emblem_lotus, Icons.Rounded.AutoAwesome, isMinimal = true),
        IconEntry("geo_lens", "Линза", R.drawable.ic_fm_emblem_lens, Icons.Rounded.RadioButtonChecked, isMinimal = true),
        IconEntry("geo_diamond", "Кристалл", R.drawable.ic_fm_emblem_diamond, Icons.Rounded.Diamond, isMinimal = true),
        IconEntry("geo_crescent", "Полумесяц", R.drawable.ic_fm_emblem_crescent, Icons.Rounded.DarkMode, isMinimal = true)
    )

    /** Clear functional icons matching ForgeMind modules and actions. */
    val semanticEntries: List<IconEntry> = listOf(
        IconEntry("chat", "Чат", R.drawable.ic_fm_chat, Icons.Rounded.ChatBubble),
        IconEntry("spark", "ИИ / Модели", R.drawable.ic_fm_ai_spark, Icons.Rounded.AutoAwesome),
        IconEntry("ticker", "Бегущая строка", R.drawable.ic_fm_ticker, Icons.Rounded.Subtitles),
        IconEntry("terminal", "Терминал", R.drawable.ic_fm_terminal, Icons.Rounded.Terminal),
        IconEntry("bolt", "Агент / Turbo", R.drawable.ic_fm_turbo, Icons.Rounded.Bolt),
        IconEntry("mcp", "MCP Хаб", R.drawable.ic_fm_mcp, Icons.Rounded.Hub),
        IconEntry("skills", "Профили", R.drawable.ic_fm_assistant, Icons.Rounded.SmartToy),
        IconEntry("prompts", "Скиллы", R.drawable.ic_fm_emblem_constellation, Icons.Rounded.AutoFixHigh),
        IconEntry("memory", "Память", R.drawable.ic_fm_memory, Icons.Rounded.Psychology),
        IconEntry("files", "Файлы", R.drawable.ic_fm_files, Icons.Rounded.Folder),
        IconEntry("browser", "Браузер", R.drawable.ic_fm_browser, Icons.Rounded.Public),
        IconEntry("mic", "Голос", R.drawable.ic_fm_mic, Icons.Rounded.Mic),
        IconEntry("tune", "Настройка окон", R.drawable.ic_fm_settings, Icons.Rounded.Tune),
        IconEntry("settings", "Настройки", R.drawable.ic_fm_gear, Icons.Rounded.Settings),
        IconEntry("layers", "Окна", R.drawable.ic_fm_layers, Icons.Rounded.Layers),
        IconEntry("key", "Ключи / API", R.drawable.ic_fm_key, Icons.Rounded.Key),
        IconEntry("speaker", "Озвучка", R.drawable.ic_fm_speaker, Icons.Rounded.VolumeUp),
        IconEntry("compact", "Сжатие", R.drawable.ic_fm_context, Icons.Rounded.Compress),
        IconEntry("add", "Новый", R.drawable.ic_fm_add, Icons.Rounded.Add),
        IconEntry("stop", "Стоп", R.drawable.ic_fm_stop, Icons.Rounded.Stop)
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
