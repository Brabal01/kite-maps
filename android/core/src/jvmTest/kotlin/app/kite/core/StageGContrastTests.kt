package app.kite.core

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Stage G (KITE_NEON_MUSE_V2): quantitative alpha-composite WCAG contrast measurements for
 * the colors the map/UI actually paints, over realistic basemap grounds. Token math only —
 * never a claim of native pixel confirmation (device screenshot audit stays pending).
 * Normal text ≥ 4.5:1; large text / essential strokes & graphics ≥ 3.0:1.
 */
class StageGContrastTests {

    private fun composite(fg: Long, alpha: Double, bg: Long): Long {
        fun ch(shift: Int): Long {
            val f = ((fg shr shift) and 0xFF).toDouble()
            val b = ((bg shr shift) and 0xFF).toDouble()
            return kotlin.math.round(f * alpha + b * (1.0 - alpha)).toLong().coerceIn(0, 255)
        }
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun ratio(a: Long, b: Long): Double = Contrast.ratio(a, b)

    private fun assertRatio(label: String, fg: Long, bg: Long, min: Double) {
        val r = ratio(fg, bg)
        println("G-CONTRAST $label = ${"%.2f".format(r)}:1 (min $min)")
        assertTrue(r >= min, "$label: $r < $min (fg=%06X bg=%06X)".format(fg and 0xFFFFFF, bg and 0xFFFFFF))
    }

    private val darkAsphalt = 0x232B36L
    private val darkBuilding = 0x39434FL
    private val darkWater = 0x14344DL
    private val darkPark = 0x1E3A2AL
    private val darkGrounds = listOf(darkAsphalt, darkBuilding, darkWater, darkPark)
    private val lightBasemap = 0xF2F2F2L
    private val lightBuilding = 0xE9E7E0L
    private val lightGrounds = listOf(lightBasemap, lightBuilding)
    private val satelliteGrounds = listOf(0x33452CL, 0x5C5548L)

    @Test fun darkOperatorRedsAreFlooredButStayRed() {
        for (operator in listOf(0x7A0603L, 0x7A0200L)) {
            val core = TransitStyle.mapColor(operator, TransitLeg.Vehicle.TRAM, dark = true)
            val r = ((core shr 16) and 0xFF)
            val g = ((core shr 8) and 0xFF)
            val b = (core and 0xFF)
            assertTrue(r > g && g >= b, "hue family preserved for %06X -> %06X".format(operator, core))
            for (bg in darkGrounds) {
                assertRatio("exact-trip dark-op %06X".format(operator), core, bg, 3.0)
            }
            // Core against its dark MapLibre/Swift casing.
            assertRatio("exact-trip core vs casing", core, 0x050505L, 3.0)
            // Light theme: already legible, hue untouched.
            val light = TransitStyle.mapColor(operator, TransitLeg.Vehicle.TRAM, dark = false)
            for (bg in lightGrounds) assertRatio("exact-trip light", light, bg, 3.0)
        }
    }

    @Test fun fallbackModeColorsPassOnTheirThemeGrounds() {
        for (vehicle in TransitLeg.Vehicle.entries) {
            val darkCore = TransitStyle.mapColor(null, vehicle, dark = true)
            for (bg in darkGrounds) {
                assertRatio("fallback-dark ${vehicle.name}", darkCore, bg, 3.0)
            }
            val lightCore = TransitStyle.mapColor(null, vehicle, dark = false)
            for (bg in lightGrounds) {
                assertRatio("fallback-light ${vehicle.name}", lightCore, bg, 3.0)
            }
        }
    }

    @Test fun walkSegmentsCompositeLegibly() {
        val darkWalk = TransitStyle.mapColor(null, TransitLeg.Vehicle.WALK, dark = true)
        for (bg in listOf(darkAsphalt, darkPark)) {
            val composited = composite(darkWalk, TransitStyle.WALK_ALPHA, bg)
            assertRatio("walk dark a=${TransitStyle.WALK_ALPHA}", composited, bg, 3.0)
        }
        val lightWalk = TransitStyle.mapColor(null, TransitLeg.Vehicle.WALK, dark = false)
        for (bg in lightGrounds) {
            val composited = composite(lightWalk, TransitStyle.WALK_ALPHA, bg)
            assertRatio("walk light", composited, bg, 3.0)
        }
    }

    @Test fun routeAlternativesPassOnAllBackdrops() {
        for (backdrop in RouteBackdrop.entries) {
            val grounds = when (backdrop) {
                RouteBackdrop.DARK -> darkGrounds
                RouteBackdrop.LIGHT -> lightGrounds
                RouteBackdrop.SATELLITE -> satelliteGrounds
            }
            val selected = RouteAlternativeStyle.selected(backdrop)
            for (bg in grounds) assertRatio("selected ${backdrop.name}", selected.core, bg, 3.0)
            for (index in 0..2) {
                val alt = RouteAlternativeStyle.alternative(index, backdrop)
                for (bg in grounds) assertRatio("alt$index ${backdrop.name}", alt.core, bg, 3.0)
                // Core against its own casing must also separate.
                assertRatio("alt$index ${backdrop.name} vs casing", alt.core, alt.casing, 3.0)
            }
            assertRatio(
                "selected ${backdrop.name} vs casing",
                selected.core, selected.casing, 3.0,
            )
        }
    }

    @Test fun trafficTiersPassOverDarkGroundAndOwnCasing() {
        for (level in 1..4) {
            val core = RouteTraffic.colorHex(level)
            assertRatio("traffic tier $level dark", core, darkAsphalt, 3.0)
            assertRatio("traffic tier $level casing", core, 0x0B1526L, 3.0)
        }
    }

    @Test fun overviewPalettePassesOnThemeGrounds() {
        for (mode in TransitFilterMode.entries) {
            val dark = TransitStyle.overviewPaletteColor(mode, dark = true)
            for (bg in darkGrounds) assertRatio("overview-dark ${mode.name}", dark, bg, 3.0)
            val light = TransitStyle.overviewPaletteColor(mode, dark = false)
            for (bg in lightGrounds) assertRatio("overview-light ${mode.name}", light, bg, 3.0)
        }
    }

    @Test fun panelTextPairsPassAA() {
        assertRatio("dark primary/panel", ThemeTokens.DARK_TEXT_PRIMARY, ThemeTokens.DARK_PANEL, 4.5)
        assertRatio("dark secondary/panel", ThemeTokens.DARK_TEXT_SECONDARY, ThemeTokens.DARK_PANEL, 4.5)
        assertRatio("dark primary/canvas", ThemeTokens.DARK_TEXT_PRIMARY, ThemeTokens.DARK_CANVAS, 4.5)
        assertRatio("dark secondary/canvas", ThemeTokens.DARK_TEXT_SECONDARY, ThemeTokens.DARK_CANVAS, 4.5)
        assertRatio("dark success/panel", ThemeTokens.SUCCESS_DARK, ThemeTokens.DARK_PANEL, 4.5)
        assertRatio("dark warning/panel", ThemeTokens.WARNING_DARK, ThemeTokens.DARK_PANEL, 4.5)
        assertRatio("dark danger/panel", ThemeTokens.DANGER_DARK, ThemeTokens.DARK_PANEL, 4.5)
        assertRatio("light primary/panel", ThemeTokens.LIGHT_TEXT_PRIMARY, ThemeTokens.LIGHT_PANEL, 4.5)
        assertRatio("light secondary/panel", ThemeTokens.LIGHT_TEXT_SECONDARY, ThemeTokens.LIGHT_PANEL, 4.5)
        assertRatio("light success/panel", ThemeTokens.SUCCESS_LIGHT, ThemeTokens.LIGHT_PANEL, 4.5)
        assertRatio("light warning/panel", ThemeTokens.WARNING_TEXT_LIGHT, ThemeTokens.LIGHT_PANEL, 4.5)
        assertRatio("light danger/panel", ThemeTokens.DANGER_LIGHT, ThemeTokens.LIGHT_PANEL, 4.5)
    }

    @Test fun legendChipForegroundPassesAAOnEverySwatch() {
        for (mode in TransitFilterMode.entries) {
            for (dark in listOf(true, false)) {
                val bg = TransitStyle.overviewPaletteColor(mode, dark)
                val fg = TransitStyle.legendChipForeground(bg)
                assertRatio("legend fg ${mode.name} dark=$dark", fg, bg, 4.5)
            }
            val darkBg = TransitStyle.overviewPaletteColor(mode, dark = true)
            assertRatio("provider text ${mode.name}", TransitStyle.readableText(null, darkBg), darkBg, 4.5)
        }
    }

    @Test fun disabledGraphicsPassEssentialGraphicsFloor() {
        // Chevron/icon disabled composites at the raised 0.75 alpha.
        val darkDisabled = composite(ThemeTokens.DARK_TEXT_SECONDARY, 0.75, ThemeTokens.DARK_PANEL)
        assertRatio("disabled chevron dark", darkDisabled, ThemeTokens.DARK_PANEL, 3.0)
        val lightDisabled = composite(ThemeTokens.LIGHT_TEXT_SECONDARY, 0.75, ThemeTokens.LIGHT_PANEL)
        assertRatio("disabled chevron light", lightDisabled, ThemeTokens.LIGHT_PANEL, 3.0)
        // KiteSwitch disabled tracks vs panel.
        assertRatio("switch disabled unchecked dark", 0x627A9EL, ThemeTokens.DARK_PANEL, 3.0)
        assertRatio("switch disabled unchecked light", 0x7488A3L, ThemeTokens.LIGHT_PANEL, 3.0)
    }
}
