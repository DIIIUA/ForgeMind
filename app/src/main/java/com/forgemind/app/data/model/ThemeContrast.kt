package com.forgemind.app.data.model

import kotlin.math.pow
import kotlin.math.roundToInt

/** sRGB contrast policy, independent of Android and Compose. Values are opaque ARGB. */
object ThemeContrast {
    const val TEXT_MIN = 4.5
    const val CONTROL_MIN = 3.0
    private const val BLACK = -0x1000000
    private const val WHITE = -0x1

    fun parse(hex: String, fallback: Int = BLACK): Int {
        val raw = hex.trim().removePrefix("#")
        val rgb = when (raw.length) {
            6 -> raw.toLongOrNull(16)
            8 -> raw.takeLast(6).toLongOrNull(16)
            else -> null
        } ?: return fallback
        return BLACK or rgb.toInt()
    }

    fun hex(color: Int): String = "#%06X".format(color and 0xFFFFFF)

    fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = ((color ushr shift) and 255) / 255.0
            return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    fun ratio(foreground: Int, background: Int): Double {
        val a = luminance(foreground)
        val b = luminance(background)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    fun mix(from: Int, to: Int, fraction: Double): Int {
        val f = fraction.coerceIn(0.0, 1.0)
        fun channel(shift: Int) = ((((from ushr shift) and 255) * (1.0 - f) +
            ((to ushr shift) and 255) * f).roundToInt().coerceIn(0, 255)) shl shift
        return BLACK or channel(16) or channel(8) or channel(0)
    }

    fun composite(foreground: Int, alpha: Float, background: Int): Int =
        mix(background, foreground, alpha.toDouble())

    /** One of black/white always gives >=4.5:1 against an opaque sRGB fill. */
    fun contentOn(background: Int): Int =
        if (ratio(BLACK, background) >= ratio(WHITE, background)) BLACK else WHITE

    /**
     * Keep an already readable colour exactly. Otherwise make the smallest step toward black/white
     * that meets the target on every listed surface. Curated themes use one luminance family.
     * Arbitrary custom surfaces of conflicting luminance may have no common solution; the fallback
     * maximises their worst contrast instead of crashing or changing stored user preferences.
     */
    fun readable(candidate: Int, backgrounds: List<Int>, minimum: Double = TEXT_MIN): Int {
        if (backgrounds.isEmpty()) return candidate
        val luminances = backgrounds.map(::luminance)
        fun score(color: Int): Double {
            val value = luminance(color)
            return luminances.minOf { (maxOf(value, it) + 0.05) / (minOf(value, it) + 0.05) }
        }
        if (score(candidate) >= minimum) return candidate
        // Quantised RGB, checked without rounding the contrast ratio to a passing value.
        for (step in 1..255) {
            val fraction = step / 255.0
            val dark = mix(candidate, BLACK, fraction)
            val light = mix(candidate, WHITE, fraction)
            val darkPass = score(dark) >= minimum
            val lightPass = score(light) >= minimum
            if (darkPass || lightPass) return when {
                darkPass && lightPass -> if (distance(candidate, dark) <= distance(candidate, light)) dark else light
                darkPass -> dark
                else -> light
            }
        }
        return if (score(BLACK) >= score(WHITE)) BLACK else WHITE
    }

    /** Align a message fill with the main surface only when its body text would be unreadable. */
    fun backgroundForText(fill: Int, body: Int, mainSurface: Int): Int =
        backgroundForText(fill, listOf(body), mainSurface)

    fun backgroundForText(
        fill: Int,
        foregrounds: List<Int>,
        mainSurface: Int,
        minimum: Double = TEXT_MIN,
        overlay: Int? = null,
        overlayAlpha: Float = 0f
    ): Int {
        fun readable(background: Int): Boolean {
            val selected = overlay?.let { composite(it, overlayAlpha, background) }
            return foregrounds.all { ratio(it, background) >= minimum && (selected == null || ratio(it, selected) >= minimum) }
        }
        if (readable(fill)) return fill
        for (step in 1..255) {
            val adjusted = mix(fill, mainSurface, step / 255.0)
            if (readable(adjusted)) return adjusted
        }
        return mainSurface
    }

    private fun distance(a: Int, b: Int): Int = listOf(16, 8, 0).sumOf {
        val delta = ((a ushr it) and 255) - ((b ushr it) and 255)
        delta * delta
    }
}
