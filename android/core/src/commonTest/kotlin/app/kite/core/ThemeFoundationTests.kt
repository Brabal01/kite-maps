package app.kite.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage A-1 foundation: WCAG AA contrast for the spec palette and tuned gradient, solar
 * appearance policy with safe fallbacks, and Settings contract backward compatibility.
 * Ratios are computed by the same pure core code the app renders from.
 */
class ThemeFoundationTests {

    private fun ratio(fg: Long, bg: Long) = Contrast.ratio(fg, bg)

    @Test
    fun specGradientStartFailsAAAndTunedStartPassesBothEndpoints() {
        // The A3 spec starting value #008CFF with white text measures ~3.39:1 — below AA.
        // The tuned start #006ED6 and end #5845FF must BOTH clear 4.5:1 with white on top.
        assertTrue(Contrast.ratio(0xFFFFFFFF, 0xFF008CFF) < 4.5, "spec start #008CFF is the known fail")
        assertTrue(abs(Contrast.ratio(0xFFFFFFFF, 0xFF008CFF) - 3.39) < 0.05)
        assertTrue(Contrast.whiteTextPassesAA(ThemeTokens.GRADIENT_START),
            "gradient start ${ratio(0xFFFFFFFF, ThemeTokens.GRADIENT_START)}")
        assertTrue(Contrast.whiteTextPassesAA(ThemeTokens.GRADIENT_END),
            "gradient end ${ratio(0xFFFFFFFF, ThemeTokens.GRADIENT_END)}")
    }

    @Test
    fun darkPaletteTextPairsPassAA() {
        assertTrue(ratio(ThemeTokens.DARK_TEXT_PRIMARY, ThemeTokens.DARK_CANVAS) >= 4.5)
        assertTrue(ratio(ThemeTokens.DARK_TEXT_SECONDARY, ThemeTokens.DARK_CANVAS) >= 4.5)
        assertTrue(ratio(ThemeTokens.DARK_TEXT_PRIMARY, ThemeTokens.DARK_PANEL) >= 4.5)
        assertTrue(ratio(ThemeTokens.DARK_TEXT_SECONDARY, ThemeTokens.DARK_PANEL) >= 4.5,
            "secondary on panel ${ratio(ThemeTokens.DARK_TEXT_SECONDARY, ThemeTokens.DARK_PANEL)}")
        assertTrue(ratio(ThemeTokens.DARK_TEXT_SECONDARY, ThemeTokens.DARK_CARD_RAISED) >= 4.5)
        assertTrue(ratio(ThemeTokens.DARK_ACCENT, ThemeTokens.DARK_PANEL) >= 4.5, "accent on panel")
        assertTrue(ratio(ThemeTokens.SUCCESS_DARK, ThemeTokens.DARK_PANEL) >= 4.5)
        assertTrue(ratio(ThemeTokens.WARNING_DARK, ThemeTokens.DARK_PANEL) >= 4.5)
        assertTrue(ratio(ThemeTokens.DANGER_DARK, ThemeTokens.DARK_PANEL) >= 4.5)
    }

    @Test
    fun lightPaletteTextPairsPassAA() {
        assertTrue(ratio(ThemeTokens.LIGHT_TEXT_PRIMARY, ThemeTokens.LIGHT_PANEL) >= 4.5)
        assertTrue(ratio(ThemeTokens.LIGHT_TEXT_SECONDARY, ThemeTokens.LIGHT_PANEL) >= 4.5,
            "light secondary on white ${ratio(ThemeTokens.LIGHT_TEXT_SECONDARY, ThemeTokens.LIGHT_PANEL)}")
        assertTrue(ratio(ThemeTokens.LIGHT_TEXT_SECONDARY, ThemeTokens.LIGHT_CANVAS) >= 4.5)
        assertTrue(Contrast.whiteTextPassesAA(ThemeTokens.LIGHT_ACCENT), "white on light accent")
        assertTrue(Contrast.whiteTextPassesAA(ThemeTokens.LIGHT_VIOLET))
        assertTrue(ratio(ThemeTokens.DANGER_LIGHT, ThemeTokens.LIGHT_PANEL) >= 4.5, "light danger on white")
        assertTrue(ratio(ThemeTokens.SUCCESS_LIGHT, ThemeTokens.LIGHT_PANEL) >= 4.5)
        assertTrue(ratio(ThemeTokens.WARNING_TEXT_LIGHT, ThemeTokens.LIGHT_PANEL) >= 4.5)
    }

    @Test
    fun highContrastDaytimeNavigationPalettePassesAA() {
        assertTrue(ratio(ThemeTokens.HC_DAY_TEXT, ThemeTokens.HC_DAY_BACKGROUND) >= 7.0, "AAA black on white")
        assertTrue(ratio(ThemeTokens.HC_DAY_SECONDARY_TEXT, ThemeTokens.HC_DAY_BACKGROUND) >= 4.5)
        assertTrue(Contrast.whiteTextPassesAA(ThemeTokens.HC_DAY_ACCENT),
            "white on HC accent ${ratio(0xFFFFFFFF, ThemeTokens.HC_DAY_ACCENT)}")
    }

    @Test
    fun appearancePolicyModesAndSolarFallback() {
        assertTrue(AppearancePolicy.isDark(AppearancePolicy.Mode.SYSTEM, systemDark = true, solarDaytime = null))
        assertFalse(AppearancePolicy.isDark(AppearancePolicy.Mode.SYSTEM, systemDark = false, solarDaytime = null))
        assertFalse(AppearancePolicy.isDark(AppearancePolicy.Mode.LIGHT, systemDark = true, solarDaytime = false))
        assertTrue(AppearancePolicy.isDark(AppearancePolicy.Mode.DARK, systemDark = false, solarDaytime = true))
        // Sunrise/sunset: sun up -> light, sun down -> dark, unknown -> system fallback.
        assertFalse(AppearancePolicy.isDark(AppearancePolicy.Mode.SUNRISE_SUNSET, systemDark = true, solarDaytime = true))
        assertTrue(AppearancePolicy.isDark(AppearancePolicy.Mode.SUNRISE_SUNSET, systemDark = false, solarDaytime = false))
        assertTrue(AppearancePolicy.isDark(AppearancePolicy.Mode.SUNRISE_SUNSET, systemDark = true, solarDaytime = null))
        assertFalse(AppearancePolicy.isDark(AppearancePolicy.Mode.SUNRISE_SUNSET, systemDark = false, solarDaytime = null))
        assertEquals(AppearancePolicy.Mode.SYSTEM, AppearancePolicy.modeNamed("NOPE"))
        assertEquals(AppearancePolicy.Mode.SUNRISE_SUNSET, AppearancePolicy.modeNamed("SUNRISE_SUNSET"))
        // High-contrast daytime navigation overlays dark nav palette only in day mode.
        assertTrue(AppearancePolicy.navUsesDarkPalette(isDark = false, highContrastDayNav = true))
        assertFalse(AppearancePolicy.navUsesDarkPalette(isDark = false, highContrastDayNav = false))
    }

    @Test
    fun solarPragueSummerAndWinter() {
        // Prague 50.08N 14.42E. Jun 21 (doy 172): sunrise ~02:50Z sunset ~19:15Z.
        val summer = SolarTimes.sunriseSunsetUtcMinutes(50.08, 14.42, 172)
        assertNotNull(summer)
        assertTrue(summer.first in 150.0..210.0, "summer sunrise UTC ${summer.first}")
        assertTrue(summer.second in 1120.0..1200.0, "summer sunset UTC ${summer.second}")
        assertEquals(true, SolarTimes.isDaytime(50.08, 14.42, 12.0 * 60, 172))
        assertEquals(false, SolarTimes.isDaytime(50.08, 14.42, 0.5 * 60, 172))
        assertEquals(false, SolarTimes.isDaytime(50.08, 14.42, 22.0 * 60, 172))
        // Dec 21 (doy 355): sunrise ~07:00Z sunset ~15:05Z.
        val winter = SolarTimes.sunriseSunsetUtcMinutes(50.08, 14.42, 355)
        assertNotNull(winter)
        assertTrue(winter.first in 400.0..460.0, "winter sunrise UTC ${winter.first}")
        assertTrue(winter.second in 880.0..940.0, "winter sunset UTC ${winter.second}")
        assertEquals(true, SolarTimes.isDaytime(50.08, 14.42, 11.0 * 60, 355))
        assertEquals(false, SolarTimes.isDaytime(50.08, 14.42, 18.0 * 60, 355))
    }

    @Test
    fun solarEquatorAndPolarFallback() {
        // Equator equinox (doy 80): day roughly 06-18Z at lon 0.
        assertEquals(true, SolarTimes.isDaytime(0.0, 0.0, 12.0 * 60, 80))
        assertEquals(false, SolarTimes.isDaytime(0.0, 0.0, 0.0, 80))
        // Polar day/night at 80N: no sunrise/sunset -> null -> caller falls back to System.
        assertNull(SolarTimes.sunriseSunsetUtcMinutes(80.0, 0.0, 172))
        assertNull(SolarTimes.isDaytime(80.0, 0.0, 12.0 * 60, 172))
        assertNull(SolarTimes.sunriseSunsetUtcMinutes(80.0, 0.0, 355))
    }

    @Test
    fun settingsContractKeepsHistoricalKeysAndDefaultsAndRegistersNewOnes() {
        assertTrue(SettingsPreferenceContract.validate())
        // Historical defaults frozen (subset pinned here; full set in AuroraStageFSettingsTests).
        assertEquals("SYSTEM", SettingsPreferenceContract.spec("theme")?.defaultValue)
        assertEquals("EN", SettingsPreferenceContract.spec("appLanguage")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("voiceAlertsOnly")?.defaultValue)
        assertEquals("120", SettingsPreferenceContract.spec("wazeMaxAge")?.defaultValue)
        // New optional Stage A-1 key registered cleanly with a backward-compatible default.
        assertEquals("false", SettingsPreferenceContract.spec("highContrastDayNav")?.defaultValue)
    }

    @Test
    fun spacingAndRadiusTokensFollowTheGrid() {
        assertEquals(4f, ThemeTokens.Space.XXS)
        assertEquals(8f, ThemeTokens.Space.XS)
        assertEquals(12f, ThemeTokens.Space.SM)
        assertEquals(16f, ThemeTokens.Space.MD)
        assertEquals(24f, ThemeTokens.Space.LG)
        assertEquals(32f, ThemeTokens.Space.XL)
        assertEquals(12f, ThemeTokens.Radius.TILE)
        assertEquals(16f, ThemeTokens.Radius.CHIP)
        assertEquals(22f, ThemeTokens.Radius.CARD)
        assertEquals(28f, ThemeTokens.Radius.SHEET)
    }
}
