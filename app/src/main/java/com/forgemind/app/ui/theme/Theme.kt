package com.forgemind.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.data.model.ThemeContrast
import com.forgemind.app.data.model.ThemePalettes
import com.forgemind.app.data.model.UiThemeSettings
import kotlin.math.roundToInt

/**
 * Graphite design system (2026-11 redesign).
 *
 * Surfaces get lighter as they rise: BgDeep → SurfaceDark → SurfaceCard → SurfaceElevated.
 * One accent: [AccentFill] for filled controls, [AccentText] (= legacy [AccentBlue]) for text and icons.
 * Green, amber and red are reserved for statuses.
 */
object ForgeColors {
    // Initial values are the Soft Graphite defaults; applyTheme() replaces them from the saved theme.
    var BgDeep by mutableStateOf(Color(0xFF0E0F11))
    var SurfaceDark by mutableStateOf(Color(0xFF141518))
    var SurfaceCard by mutableStateOf(Color(0xFF1A1C20))
    var SurfaceElevated by mutableStateOf(Color(0xFF212328))
    var SurfaceGlass by mutableStateOf(Color(0xFF17181B))

    /** Filled accent (send, allow, primary buttons); content uses [OnAccentFill]. */
    var AccentFill by mutableStateOf(Color(0xFF3E5A82))
    /** Accent for text, icons, rings and selected states. */
    var AccentText by mutableStateOf(Color(0xFF8F9FB6))
    /** Soft accent wash for selected chips, nav indicator and icon tiles. */
    var AccentTint by mutableStateOf(Color(0xFF8F9FB6).copy(alpha = 0.16f))
    /** Subtle ambient glow tint for empty chat hero, focused Edge windows, and active cards. */
    var AccentGlow by mutableStateOf(Color(0xFF5B8CFF).copy(alpha = 0.14f))
    /** Legacy name used across the app for accent text/icons. */
    var AccentBlue by mutableStateOf(Color(0xFF8F9FB6))
    /** Harmonious secondary accent (distinct from primary on curated palettes). */
    var AccentCyan by mutableStateOf(Color(0xFF38BDF8))

    // Status colors only.
    var AccentEmerald by mutableStateOf(Color(0xFF74B58C))
    var AccentAmber by mutableStateOf(Color(0xFFC9A45C))
    var DangerRed by mutableStateOf(Color(0xFFD07F7F))

    var TextPrimary by mutableStateOf(Color(0xFFC9CDD3))
    var TextSecondary by mutableStateOf(Color(0xFF9197A1))
    var TextTertiary by mutableStateOf(Color(0xFF7F858F))
    var TextDisabled by mutableStateOf(Color(0xFF5C6169))

    /** Only the composer and code blocks get a visible border. */
    var BorderSubtle by mutableStateOf(Color(0xFF2A2D33))
    var BorderHighlight by mutableStateOf(Color(0xFF383C44))
    var Divider by mutableStateOf(Color.White.copy(alpha = 0.07f))

    var DiffAddBg by mutableStateOf( Color(0xFF43D18C).copy(alpha = 0.10f))
    var DiffAddText by mutableStateOf(Color(0xFF9BE8C3))
    var DiffDelBg by mutableStateOf(Color(0xFFFF6B6B).copy(alpha = 0.10f))
    var DiffDelText by mutableStateOf(Color(0xFFFFB3B3))

    var UserBubbleBg by mutableStateOf(Color(0xFF1E2A44))
    /** AI answers have no bubble; this tints tool groups and the thinking block. */
    var AiBubbleBg by mutableStateOf(Color(0xFF1C2028))
    var TerminalBg by mutableStateOf(Color(0xFF0B0D11))
    var TerminalOutputBoxBg by mutableStateOf(Color(0xFF101318))
    var TerminalText by mutableStateOf(Color(0xFFDCE2EA))
    var TerminalPrompt by mutableStateOf(Color(0xFF7AA7FF))

    val Scrim = Color(0xFF050609).copy(alpha = 0.62f)

    fun parseHexColor(hex: String, fallback: Color, alpha: Float = 1f): Color {
        val clean = hex.trim().removePrefix("#")
        val rgb = when (clean.length) {
            6 -> clean.toLongOrNull(16)
            8 -> clean.takeLast(6).toLongOrNull(16)
            else -> null
        } ?: return fallback.copy(alpha = alpha.coerceIn(0.12f, 1f))
        val r = ((rgb shr 16) and 0xFF).toInt()
        val g = ((rgb shr 8) and 0xFF).toInt()
        val b = (rgb and 0xFF).toInt()
        return Color(
            red = r / 255f,
            green = g / 255f,
            blue = b / 255f,
            alpha = alpha.coerceIn(0.12f, 1f)
        )
    }

    fun toHexRgb(color: Color): String {
        val r = (color.red * 255f).roundToInt().coerceIn(0, 255)
        val g = (color.green * 255f).roundToInt().coerceIn(0, 255)
        val b = (color.blue * 255f).roundToInt().coerceIn(0, 255)
        return String.format("#%02X%02X%02X", r, g, b)
    }

    private fun shiftBrightness(base: Color, delta: Float, alpha: Float = base.alpha): Color = Color(
        red = (base.red + delta).coerceIn(0f, 1f),
        green = (base.green + delta).coerceIn(0f, 1f),
        blue = (base.blue + delta).coerceIn(0f, 1f),
        alpha = alpha.coerceIn(0.12f, 1f)
    )

    /** Content colour is chosen from the actual fill, not from a fixed luminance threshold. */
    fun contentOn(fill: Color): Color = Color(ThemeContrast.contentOn(fill.copy(alpha = 1f).toArgb()))

    val OnAccentFill: Color get() = contentOn(AccentFill)
    val IsLight: Boolean get() = BgDeep.luminance() > 0.35f

    fun readableOn(candidate: Color, backgrounds: List<Color>, minimum: Double = ThemeContrast.TEXT_MIN): Color =
        Color(ThemeContrast.readable(candidate.toArgb(), backgrounds.map { it.copy(alpha = 1f).toArgb() }, minimum))

    /** A stored per-window background must remain readable after a global light/dark switch. */
    fun windowBackground(requested: Color): Color {
        val surface = SurfaceDark.compositeOver(BgDeep)
        val foregrounds = listOf(TextPrimary, TextSecondary, TextTertiary, AccentText, AccentCyan, AccentEmerald, AccentAmber, DangerRed)
        return Color(ThemeContrast.backgroundForText(
            requested.copy(alpha = 1f).toArgb(), foregrounds.map { it.toArgb() }, surface.toArgb(),
            overlay = AccentTint.toArgb(), overlayAlpha = AccentTint.alpha
        ))
    }

    fun accentTextFor(fill: Color): Color = readableOn(
        fill.copy(alpha = 1f), listOf(BgDeep, SurfaceDark.compositeOver(BgDeep), SurfaceCard.compositeOver(BgDeep))
    )

    fun applyTheme(settings: UiThemeSettings) {
        val bg = parseHexColor(settings.bgDeepHex, Color(0xFF0D0F13))
        val light = bg.luminance() > 0.35f
        val direction = if (light) -1f else 1f
        val surf = parseHexColor(settings.surfaceDarkHex, Color(0xFF15181E), settings.surfaceAlpha.coerceIn(0.2f, 1f))
        val card = parseHexColor(settings.surfaceCardHex, Color(0xFF1C2028), settings.cardAlpha.coerceIn(0.2f, 1f))
        val visibleSurf = surf.compositeOver(bg)
        val visibleCard = card.compositeOver(visibleSurf)
        val elevated = shiftBrightness(card, 0.03f * direction, card.alpha)
        val glass = shiftBrightness(surf, 0.015f * direction, surf.alpha)
        val core = listOf(bg, visibleSurf, visibleCard, elevated.compositeOver(visibleSurf), glass.compositeOver(bg))
        val palette = ThemePalettes.resolve(settings)
        val legacy = ThemePalettes.LEGACY
        fun parse(hex: String, fallback: String) = parseHexColor(hex, parseHexColor(fallback, Color.White))
        val body = readableOn(parse(palette.textPrimary, legacy.textPrimary), core, 7.0)
        fun bubble(hex: String, alpha: Float): Color {
            val raw = parseHexColor(hex, visibleCard, alpha.coerceIn(0.2f, 1f)).compositeOver(bg)
            return Color(ThemeContrast.backgroundForText(raw.toArgb(), body.toArgb(), bg.toArgb()))
        }
        val userBubble = bubble(settings.userBubbleHex, settings.userBubbleAlpha)
        val aiBubble = bubble(settings.aiBubbleHex, settings.aiBubbleAlpha)
        val surfaces = core + listOf(userBubble, aiBubble)
        val accent = parseHexColor(settings.accentHex, Color(0xFF2B66DE), settings.accentAlpha.coerceIn(0.35f, 1f))
            .compositeOver(visibleCard)
        val accentText = readableOn(accent, surfaces, 5.5)
        val tint = accentText.copy(alpha = 0.10f)
        val readableSurfaces = surfaces + surfaces.map { tint.compositeOver(it) }

        BgDeep = bg
        SurfaceDark = surf
        SurfaceCard = card
        SurfaceElevated = elevated
        SurfaceGlass = glass
        UserBubbleBg = userBubble
        AiBubbleBg = aiBubble
        TextPrimary = readableOn(body, readableSurfaces)
        TextSecondary = readableOn(parse(palette.textSecondary, legacy.textSecondary), readableSurfaces)
        TextTertiary = readableOn(parse(palette.textTertiary, legacy.textTertiary), readableSurfaces)
        TextDisabled = readableOn(parse(palette.textDisabled, legacy.textDisabled), core, 3.0)
        AccentFill = accent
        AccentText = readableOn(accentText, readableSurfaces)
        AccentBlue = AccentText
        AccentCyan = palette.secondaryAccent?.let { readableOn(parseHexColor(it, AccentText), readableSurfaces) } ?: AccentText
        AccentTint = tint
        AccentGlow = AccentText.copy(alpha = 0.10f)
        AccentEmerald = readableOn(parse(palette.success, legacy.success), readableSurfaces, 5.5)
        AccentAmber = readableOn(parse(palette.warning, legacy.warning), readableSurfaces, 5.5)
        DangerRed = readableOn(parse(palette.danger, legacy.danger), readableSurfaces, 5.5)
        val border = parseHexColor(settings.borderHex, Color(0xFF2A2F39), settings.borderAlpha.coerceIn(0.15f, 1f))
        BorderSubtle = border
        BorderHighlight = readableOn(border.compositeOver(visibleCard), core, ThemeContrast.CONTROL_MIN)
        Divider = border.copy(alpha = (settings.borderAlpha * 0.55f).coerceIn(0.18f, 0.65f))
        DiffAddBg = AccentEmerald.copy(alpha = 0.10f)
        DiffDelBg = DangerRed.copy(alpha = 0.10f)
        DiffAddText = readableOn(AccentEmerald, surfaces.map { DiffAddBg.compositeOver(it) })
        DiffDelText = readableOn(DangerRed, surfaces.map { DiffDelBg.compositeOver(it) })
        TerminalBg = parseHexColor(settings.terminalBgHex, Color(0xFF0B0D11), settings.terminalBgAlpha.coerceIn(0.25f, 1f))
        val visibleTerm = TerminalBg.compositeOver(bg)
        val termDirection = if (visibleTerm.luminance() > 0.35f) -1f else 1f
        TerminalOutputBoxBg = shiftBrightness(TerminalBg, 0.02f * termDirection, TerminalBg.alpha)
        val termSurfaces = listOf(visibleTerm, TerminalOutputBoxBg.compositeOver(visibleTerm))
        TerminalText = readableOn(parseHexColor(settings.terminalTextHex, TextPrimary), termSurfaces)
        TerminalPrompt = readableOn(parseHexColor(settings.terminalPromptHex, AccentText), termSurfaces)
    }

}

/** Inter (variable) — UI text. */
@OptIn(ExperimentalTextApi::class)
val InterFont: FontFamily = FontFamily(
    Font(R.font.inter, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.inter, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.inter, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.inter, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700)))
)

/** JetBrains Mono (variable) — code, tool names, numbers. */
@OptIn(ExperimentalTextApi::class)
val MonoFont: FontFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.jetbrains_mono, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.jetbrains_mono, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.jetbrains_mono, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700)))
)

/**
 * Five sizes only: 12 (captions), 13 (meta, labels), 15 (body, buttons), 17 (titles), 24 (screen headings).
 */
object ForgeType {
    val Caption = 12.sp
    val Meta = 13.sp
    val Body = 15.sp
    val Title = 17.sp
    val Display = 24.sp
}

private fun inter(size: TextUnit, weight: FontWeight, lineHeight: TextUnit) =
    TextStyle(fontFamily = InterFont, fontSize = size, fontWeight = weight, lineHeight = lineHeight)

private val ForgeTypography = Typography(
    displaySmall = inter(ForgeType.Display, FontWeight.Bold, 30.sp),
    headlineLarge = inter(ForgeType.Display, FontWeight.Bold, 30.sp),
    headlineMedium = inter(ForgeType.Display, FontWeight.Bold, 30.sp),
    headlineSmall = inter(ForgeType.Display, FontWeight.Bold, 30.sp),
    titleLarge = inter(ForgeType.Title, FontWeight.SemiBold, 24.sp),
    titleMedium = inter(ForgeType.Title, FontWeight.SemiBold, 24.sp),
    titleSmall = inter(ForgeType.Body, FontWeight.SemiBold, 20.sp),
    bodyLarge = inter(ForgeType.Body, FontWeight.Normal, 23.sp),
    bodyMedium = inter(ForgeType.Body, FontWeight.Normal, 22.sp),
    bodySmall = inter(ForgeType.Meta, FontWeight.Normal, 18.sp),
    labelLarge = inter(ForgeType.Body, FontWeight.SemiBold, 20.sp),
    labelMedium = inter(ForgeType.Meta, FontWeight.Medium, 18.sp),
    labelSmall = inter(ForgeType.Caption, FontWeight.Medium, 16.sp)
)

@Composable
fun ForgeMindTheme(content: @Composable () -> Unit) {
    val baseScheme = if (ForgeColors.IsLight) lightColorScheme() else darkColorScheme()
    val scheme = baseScheme.copy(
        // M3 convention for dark themes: light primary with dark content keeps text buttons readable.
        primary = ForgeColors.AccentText,
        // Content on the light accent: the theme's own deepest background keeps the hue family.
        onPrimary = ForgeColors.contentOn(ForgeColors.AccentText),
        primaryContainer = ForgeColors.AccentFill,
        onPrimaryContainer = ForgeColors.OnAccentFill,
        secondary = ForgeColors.AccentText,
        onSecondary = ForgeColors.contentOn(ForgeColors.AccentText),
        secondaryContainer = ForgeColors.AccentTint,
        onSecondaryContainer = ForgeColors.AccentText,
        tertiary = ForgeColors.AccentAmber,
        onTertiary = ForgeColors.contentOn(ForgeColors.AccentAmber),
        tertiaryContainer = ForgeColors.SurfaceElevated,
        onTertiaryContainer = ForgeColors.AccentAmber,
        errorContainer = ForgeColors.SurfaceCard,
        onErrorContainer = ForgeColors.DangerRed,
        inverseSurface = ForgeColors.TextPrimary,
        inverseOnSurface = ForgeColors.contentOn(ForgeColors.TextPrimary),
        inversePrimary = ForgeColors.contentOn(ForgeColors.TextPrimary),
        background = ForgeColors.BgDeep,
        onBackground = ForgeColors.TextPrimary,
        surface = ForgeColors.SurfaceDark,
        onSurface = ForgeColors.TextPrimary,
        surfaceVariant = ForgeColors.SurfaceElevated,
        onSurfaceVariant = ForgeColors.TextSecondary,
        surfaceContainerLowest = ForgeColors.BgDeep,
        surfaceContainerLow = ForgeColors.SurfaceDark,
        surfaceContainer = ForgeColors.SurfaceDark,
        surfaceContainerHigh = ForgeColors.SurfaceCard,
        surfaceContainerHighest = ForgeColors.SurfaceElevated,
        outline = ForgeColors.BorderHighlight,
        outlineVariant = ForgeColors.BorderSubtle,
        error = ForgeColors.DangerRed,
        onError = ForgeColors.contentOn(ForgeColors.DangerRed),
        scrim = Color(0xFF050609)
    )
    MaterialTheme(
        colorScheme = scheme,
        typography = ForgeTypography,
        content = content
    )
}
