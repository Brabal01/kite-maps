package app.kite.core

import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * Single source of truth for the Aurora design-system palette (sRGB hex as ARGB [Long]s) and
 * spacing/radius rhythm, in pure Kotlin so contrast and appearance policy are unit-testable on
 * the JVM. `Theme.kt` converts these to Compose colors — there is no second theme.
 *
 * Dark palette follows the A3 spec starting values. One measured tuning: the spec's gradient
 * start #008CFF gives white text only 3.39:1 (fails WCAG AA), so the primary gradient starts
 * at #006ED6 (5.00:1) instead; both endpoints pass AA with white foreground, pinned by tests.
 */
object ThemeTokens {
    // A3 dark palette (spec values, gradient start tuned for AA — see class doc).
    const val DARK_CANVAS: Long = 0xFF091426
    const val DARK_PANEL: Long = 0xFF142440
    const val DARK_PANEL_END: Long = 0xFF182843
    const val DARK_CARD_RAISED: Long = 0xFF1C3050
    const val DARK_CARD: Long = 0xFF1B304F
    const val DARK_ACCENT: Long = 0xFF27D9F5
    const val GRADIENT_START: Long = 0xFF006ED6
    const val GRADIENT_END: Long = 0xFF5845FF
    const val SUCCESS_DARK: Long = 0xFF31E6B1
    const val WARNING_DARK: Long = 0xFFFFB547
    const val DANGER_DARK: Long = 0xFFFF526A
    const val DARK_TEXT_PRIMARY: Long = 0xFFF5F8FF
    const val DARK_TEXT_SECONDARY: Long = 0xFFB8C8DF
    const val DARK_VIOLET: Long = 0xFF9D8AF8

    // Light palette, tuned separately for crisp readability on white (AA for text pairs).
    const val LIGHT_CANVAS: Long = 0xFFF2F6FB
    const val LIGHT_PANEL: Long = 0xFFFFFFFF
    const val LIGHT_CARD: Long = 0xFFF1F5FC
    const val LIGHT_TEXT_PRIMARY: Long = 0xFF10132D
    const val LIGHT_TEXT_SECONDARY: Long = 0xFF505477
    const val LIGHT_ACCENT: Long = 0xFF0648F6
    const val LIGHT_VIOLET: Long = 0xFF5430EB
    const val SUCCESS_LIGHT: Long = 0xFF007D65
    const val WARNING_TEXT_LIGHT: Long = 0xFF9A4A08
    const val DANGER_LIGHT: Long = 0xFFC81E3A

    // High-contrast daytime navigation palette: maximum-contrast light surfaces for sunlight.
    const val HC_DAY_BACKGROUND: Long = 0xFFFFFFFF
    const val HC_DAY_TEXT: Long = 0xFF000000
    const val HC_DAY_SECONDARY_TEXT: Long = 0xFF1A1A1A
    const val HC_DAY_ACCENT: Long = 0xFF0040C8

    /** 4/8pt spacing grid (dp). Compose `KSpace` in Theme.kt mirrors these exact values. */
    object Space {
        const val XXS: Float = 4f
        const val XS: Float = 8f
        const val SM: Float = 12f
        const val MD: Float = 16f
        const val LG: Float = 24f
        const val XL: Float = 32f
    }

    /** Corner radii (dp) matching the established Aurora surface shapes. */
    object Radius {
        const val TILE: Float = 12f
        const val CHIP: Float = 16f
        const val CARD: Float = 22f
        const val PANEL: Float = 24f
        const val SHEET: Float = 28f
    }
}

/** WCAG 2.x relative luminance and contrast ratio for sRGB colors packed as ARGB longs. */
object Contrast {
    fun relativeLuminance(argb: Long): Double {
        fun channel(v: Long): Double {
            val c = v / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow24()
        }
        val r = channel((argb shr 16) and 0xFF)
        val g = channel((argb shr 8) and 0xFF)
        val b = channel(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun Double.pow24(): Double {
        // Avoid Math.pow dependency differences across targets; 2.4 via exp(ln) is fine here
        // but keep it deterministic: repeated squaring is inaccurate, so use exp/ln from core.
        return kotlin.math.exp(2.4 * kotlin.math.ln(this))
    }

    fun ratio(foregroundArgb: Long, backgroundArgb: Long): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    /** White foreground must reach at least 4.5:1 (WCAG AA normal text) on this color. */
    fun whiteTextPassesAA(backgroundArgb: Long): Boolean = ratio(0xFFFFFFFF, backgroundArgb) >= 4.5
}

/** Appearance mode policy, shared by Theme wiring and tests. Mirrors shared `ThemeMode` by name. */
object AppearancePolicy {
    enum class Mode { SYSTEM, LIGHT, DARK, SUNRISE_SUNSET }

    fun modeNamed(name: String?): Mode = Mode.entries.firstOrNull { it.name == name } ?: Mode.SYSTEM

    /**
     * @param solarDaytime true when the sun is up (from [SolarTimes]); null = unavailable
     *   (no location/time or polar edge) → safe fallback to the system appearance.
     */
    fun isDark(mode: Mode, systemDark: Boolean, solarDaytime: Boolean?): Boolean = when (mode) {
        Mode.SYSTEM -> systemDark
        Mode.LIGHT -> false
        Mode.DARK -> true
        Mode.SUNRISE_SUNSET -> solarDaytime?.let { !it } ?: systemDark
    }

    /** High-contrast daytime navigation uses the dark palette over the map in day mode. */
    fun navUsesDarkPalette(isDark: Boolean, highContrastDayNav: Boolean): Boolean =
        isDark || highContrastDayNav
}

/**
 * NOAA sunrise/sunset approximation (accurate to a few minutes for appearance switching).
 * Pure: latitude/longitude in degrees, UTC minutes of day, day of year (1..366).
 * Returns null for polar day/night edges so callers fall back to System safely.
 */
object SolarTimes {
    fun sunriseSunsetUtcMinutes(latitudeDeg: Double, longitudeDeg: Double, dayOfYear: Int): Pair<Double, Double>? {
        val gamma = 2.0 * PI / 365.0 * (dayOfYear - 1).toDouble()
        val eqtimeMin = 229.18 * (0.000075 + 0.001868 * cos(gamma) - 0.032077 * sin(gamma) -
            0.014615 * cos(2 * gamma) - 0.040849 * sin(2 * gamma))
        val declRad = 0.006918 - 0.399912 * cos(gamma) + 0.070257 * sin(gamma) -
            0.006758 * cos(2 * gamma) + 0.000907 * sin(2 * gamma) -
            0.002697 * cos(3 * gamma) + 0.00148 * sin(3 * gamma)
        val latRad = latitudeDeg * PI / 180.0
        val zenithRad = 90.833 * PI / 180.0
        val cosHA = cos(zenithRad) / (cos(latRad) * cos(declRad)) - tan(latRad) * tan(declRad)
        if (cosHA < -1.0 || cosHA > 1.0) return null // polar day/night: no sunrise/sunset today
        val haDeg = acos(cosHA) * 180.0 / PI
        val sunrise = 720.0 - 4.0 * (longitudeDeg + haDeg) - eqtimeMin
        val sunset = 720.0 - 4.0 * (longitudeDeg - haDeg) - eqtimeMin
        return normalize(sunrise) to normalize(sunset)
    }

    private fun normalize(minutes: Double): Double = ((minutes % 1440.0) + 1440.0) % 1440.0

    /** True when [utcMinutesOfDay] falls between sunrise and sunset; null when unknown. */
    fun isDaytime(latitudeDeg: Double, longitudeDeg: Double, utcMinutesOfDay: Double, dayOfYear: Int): Boolean? {
        val (sunrise, sunset) = sunriseSunsetUtcMinutes(latitudeDeg, longitudeDeg, dayOfYear) ?: return null
        val t = normalize(utcMinutesOfDay)
        return if (sunrise <= sunset) t in sunrise..sunset else t >= sunrise || t <= sunset
    }

    private const val PI = 3.141592653589793
}
