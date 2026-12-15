package app.kite.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Transit paint and geometry shared by both renderers.
 *
 * A provider route_color is always used when it is real. When it is missing, a clearly distinct
 * fallback palette is chosen by vehicle type (never by line number) and is never presented as an
 * official operator colour. Text is kept readable on both by WCAG contrast.
 */
/**
 * F3 overview-only Lines colour preference. This governs ONLY the mixed-mode Lines
 * network overview styling: [Transitous.Line.color], leg colours, badges, detail
 * sheets, itineraries and active navigation always keep their operator colours.
 */
enum class TransitLineColorMode(val key: String) {
    BY_TRANSPORT_TYPE("by_mode"),
    OPERATOR_COLORS("operator");

    companion object {
        fun of(key: String?): TransitLineColorMode =
            entries.firstOrNull { it.key == key } ?: BY_TRANSPORT_TYPE
    }
}

/** Non-colour stroke treatment so modes stay separable without relying on hue alone. */
enum class TransitOverviewTreatment { CONTINUOUS, CASED, PAIRED, WATER }

/** Resolved overview paint for one network line: colour + width + treatment + badge. */
data class TransitOverviewStyle(
    val color: Long,
    val width: Double,
    val treatment: TransitOverviewTreatment,
    val casing: Boolean,
    val casingColor: Long,
    val dashed: Boolean,
    val pairedEdge: Boolean,
    val waterRoute: Boolean,
    val mode: TransitFilterMode?,
    val badge: String,
    val alpha: Double = TransitLayers.BACKGROUND_LINE_ALPHA,
)

object TransitStyle {
    /** Lighter navigation blue, readable on both basemaps; transit rides keep provider colours. */
    const val NAVIGATION_BLUE_LIGHT = 0x0A84FFL
    const val NAVIGATION_BLUE_DARK = 0x4DA3FFL

    const val ACTIVE_RIDE_WIDTH = 4.2
    const val CONTEXT_RIDE_WIDTH = 2.8
    const val WALK_WIDTH = 3.2
    const val APPROX_ALPHA = 0.55
    const val WALK_ALPHA = 0.85
    const val MIN_CONTRAST = 4.5

    private const val BLACK = 0x000000L
    private const val WHITE = 0xFFFFFFL

    fun navigationBlue(dark: Boolean): Long = if (dark) NAVIGATION_BLUE_DARK else NAVIGATION_BLUE_LIGHT

    /** Distinct, documented fallback colours; none of them claims to be an operator's colour. */
    fun fallbackColor(v: TransitLeg.Vehicle): Long = when (v) {
        TransitLeg.Vehicle.WALK -> 0x64748BL
        TransitLeg.Vehicle.BUS -> 0x1F6FEBL
        TransitLeg.Vehicle.TROLLEYBUS -> 0x7C3AEDL
        TransitLeg.Vehicle.TRAM -> 0xC2410CL
        TransitLeg.Vehicle.METRO -> 0x0F766EL
        TransitLeg.Vehicle.TRAIN -> 0x475569L
        TransitLeg.Vehicle.FERRY -> 0x0369A1L
        TransitLeg.Vehicle.OTHER -> 0x64748BL
    }

    /**
     * The same documented type palette, lifted for a dark basemap. Only a missing provider colour
     * uses this; a real operator colour is never silently replaced.
     */
    fun darkFallbackColor(v: TransitLeg.Vehicle): Long = when (v) {
        TransitLeg.Vehicle.WALK -> 0x94A3B8L
        TransitLeg.Vehicle.BUS -> 0x60A5FAL
        TransitLeg.Vehicle.TROLLEYBUS -> 0xA78BFAL
        TransitLeg.Vehicle.TRAM -> 0xFB923CL
        TransitLeg.Vehicle.METRO -> 0x2DD4BFL
        TransitLeg.Vehicle.TRAIN -> 0x94A3B8L
        TransitLeg.Vehicle.FERRY -> 0x38BDF8L
        TransitLeg.Vehicle.OTHER -> 0x94A3B8L
    }

    /**
     * Semantic fallback per real filter mode. A coach is deliberately not the city-bus blue:
     * the provider tags it distinctly and the stop glyph already does the same.
     */
    fun fallbackColor(mode: TransitFilterMode, dark: Boolean = false): Long = when (mode) {
        TransitFilterMode.METRO -> if (dark) 0x2DD4BFL else 0x0F766EL
        TransitFilterMode.TRAM -> if (dark) 0xFB923CL else 0xC2410CL
        TransitFilterMode.TRAIN -> if (dark) 0x94A3B8L else 0x475569L
        TransitFilterMode.TROLLEYBUS -> if (dark) 0xA78BFAL else 0x7C3AEDL
        TransitFilterMode.BUS -> if (dark) 0x60A5FAL else 0x1F6FEBL
        TransitFilterMode.COACH -> if (dark) 0x38BDF8L else 0x0369A1L
        TransitFilterMode.FERRY -> if (dark) 0x22D3EEL else 0x0E7490L
    }

    /** The most specific known mode of a service, in the same priority the line layer draws in. */
    fun primaryMode(modes: Set<TransitFilterMode>, vehicle: TransitLeg.Vehicle): TransitFilterMode? =
        listOf(
            TransitFilterMode.METRO, TransitFilterMode.TRAM, TransitFilterMode.TRAIN,
            TransitFilterMode.TROLLEYBUS, TransitFilterMode.BUS, TransitFilterMode.COACH,
            TransitFilterMode.FERRY,
        ).firstOrNull { it in modes } ?: TransitFilterMode.fromVehicle(vehicle)

    /** Light fallback for a parsed line with no provider colour, chosen by its best real mode. */
    fun fallbackColor(modes: Set<TransitFilterMode>, vehicle: TransitLeg.Vehicle): Long =
        primaryMode(modes, vehicle)?.let { fallbackColor(it, dark = false) } ?: fallbackColor(vehicle)

    /** Basemap ground each theme's background network is drawn on (approx. Liberty/MapKit ground). */
    const val LIGHT_GROUND = 0xF1F5F9L
    const val DARK_GROUND = 0x0F172AL
    /** A background stroke under this contrast can vanish into its basemap in either theme. */
    const val MIN_LINE_CONTRAST = 3.0

    /** Lighter building tones a stroke must also survive (dark basemap buildings/water). */
    private val DARK_BUILDING_GROUND = 0x39434FL
    private val LIGHT_BUILDING_GROUND = 0xE9E7E0L

    /**
     * The provider colour, hue preserved, lifted/darkened only until it is legible on every
     * plausible theme ground (asphalt AND lighter buildings). A colour that already reads
     * against all of them is returned exactly, never recoloured.
     */
    fun legibleColor(color: Long, dark: Boolean): Long {
        val grounds = if (dark) listOf(DARK_GROUND, DARK_BUILDING_GROUND)
            else listOf(LIGHT_GROUND, LIGHT_BUILDING_GROUND)
        if (grounds.all { contrast(color, it) >= MIN_LINE_CONTRAST }) return color
        val target = if (dark) WHITE else BLACK
        for (t in listOf(0.2, 0.4, 0.55, 0.7, 0.85)) {
            val mixed = blend(color, target, t)
            if (grounds.all { contrast(mixed, it) >= MIN_LINE_CONTRAST }) return mixed
        }
        return blend(color, target, 0.85)
    }

    private fun blend(a: Long, b: Long, t: Double): Long {
        fun ch(shift: Int): Long {
            val x = ((a shr shift) and 0xFF).toInt()
            val y = ((b shr shift) and 0xFF).toInt()
            return kotlin.math.round(x + (y - x) * t).toLong().coerceIn(0, 255)
        }
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /**
     * Background-network paint shared by both engines: a real provider colour (legibility-floored)
     * or, when the provider sent none, the deterministic per-mode fallback for this theme.
     */
    fun mapLineColor(line: Transitous.Line, dark: Boolean): Long {
        val themed = if (line.colorIsFallback) {
            primaryMode(line.modes, line.vehicle)?.let { fallbackColor(it, dark) }
                ?: if (dark) darkFallbackColor(line.vehicle) else fallbackColor(line.vehicle)
        } else {
            line.color
        }
        return legibleColor(themed, dark)
    }

    /** Imagery ground the satellite lift is tuned against (green-grey aerial average). */
    const val SATELLITE_GROUND = 0x2F4531L

    /** Exact F3 by-transport-type overview palette (light/dark). Coach/unknown stay distinct. */
    fun overviewPaletteColor(mode: TransitFilterMode?, dark: Boolean): Long = when (mode) {
        TransitFilterMode.BUS -> if (dark) 0x60A5FAL else 0x2563EBL
        TransitFilterMode.TRAM -> if (dark) 0xFB923CL else 0xC2410CL
        TransitFilterMode.METRO -> if (dark) 0x2DD4BFL else 0x0F766EL
        TransitFilterMode.TROLLEYBUS -> if (dark) 0xC4B5FDL else 0x7C3AEDL
        TransitFilterMode.TRAIN -> if (dark) 0xCBD5E1L else 0x475569L
        TransitFilterMode.FERRY -> if (dark) 0x38BDF8L else 0x0369A1L
        TransitFilterMode.COACH -> if (dark) 0xF9A8D4L else 0x9D174DL
        null -> if (dark) 0x94A3B8L else 0x64748BL
    }

    fun overviewMode(line: Transitous.Line): TransitFilterMode? =
        primaryMode(TransitLayers.modesOf(line), line.vehicle)

    /**
     * F3 overview-only resolver shared by both renderers. `BY_TRANSPORT_TYPE` replaces the
     * colour with the exact mode palette (operator colours stay untouched in the data and
     * everywhere else); `OPERATOR_COLORS` keeps the legibility-floored provider colour.
     * Width/treatment/badge always come from the primary mode, so modes stay separable by
     * colour + width + treatment + glyph together (never colour alone). Satellite imagery
     * lifts the tone until it reads against the imagery ground.
     */
    fun overviewLineStyle(
        line: Transitous.Line,
        colorMode: TransitLineColorMode,
        dark: Boolean,
        satellite: Boolean = false,
        modeOverride: TransitFilterMode? = null,
    ): TransitOverviewStyle {
        val mode = modeOverride ?: overviewMode(line)
        var color = if (colorMode == TransitLineColorMode.BY_TRANSPORT_TYPE) {
            overviewPaletteColor(mode, dark)
        } else {
            mapLineColor(line, dark)
        }
        if (satellite) {
            for (t in listOf(0.18, 0.3, 0.42, 0.55)) {
                val lifted = blend(color, WHITE, t)
                color = lifted
                if (contrast(lifted, SATELLITE_GROUND) >= MIN_LINE_CONTRAST) break
            }
        } else {
            color = legibleColor(color, dark)
        }
        val treatment = when (mode) {
            TransitFilterMode.METRO -> TransitOverviewTreatment.CASED
            TransitFilterMode.TRAIN -> TransitOverviewTreatment.PAIRED
            TransitFilterMode.FERRY -> TransitOverviewTreatment.WATER
            else -> TransitOverviewTreatment.CONTINUOUS
        }
        val width = when (mode) {
            TransitFilterMode.BUS -> 1.8
            TransitFilterMode.TRAM -> 2.4
            TransitFilterMode.METRO -> 3.0
            TransitFilterMode.TROLLEYBUS -> 2.2
            TransitFilterMode.TRAIN -> 2.6
            TransitFilterMode.FERRY -> 2.2
            TransitFilterMode.COACH -> 2.0
            null -> 1.8
        }
        return TransitOverviewStyle(
            color = color,
            width = width,
            treatment = treatment,
            casing = treatment == TransitOverviewTreatment.CASED,
            casingColor = if (treatment == TransitOverviewTreatment.WATER) {
                if (dark) 0x0C4A6EL else 0xBAE6FDL
            } else if (dark || satellite) 0xF8FAFCL else 0x1E293BL,
            dashed = false,
            pairedEdge = treatment == TransitOverviewTreatment.PAIRED,
            waterRoute = treatment == TransitOverviewTreatment.WATER,
            mode = mode,
            badge = mode?.key ?: "unknown",
        )
    }

    fun baseColor(leg: TransitLeg): Long = leg.color ?: fallbackColor(leg.vehicle)

    fun baseColor(color: Long?, vehicle: TransitLeg.Vehicle): Long = color ?: fallbackColor(vehicle)

    /**
     * A map stroke: preserve a real provider colour's hue, but floor its luminance until it
     * reads against the theme ground (Stage G: dark operator reds like #7A0603 were ~1.6:1
     * on dark asphalt — invisible). Colours already legible pass through exactly.
     */
    fun mapColor(color: Long?, vehicle: TransitLeg.Vehicle, dark: Boolean): Long =
        legibleColor(color ?: if (dark) darkFallbackColor(vehicle) else fallbackColor(vehicle), dark)

    fun mapColor(leg: TransitLeg, dark: Boolean): Long = mapColor(leg.color, leg.vehicle, dark)

    /** Provider text colour when it is readable, otherwise black or white with the better contrast. */
    fun textColor(leg: TransitLeg): Long = readableText(leg.textColor, baseColor(leg))

    fun readableText(requested: Long?, background: Long): Long {
        if (requested != null && contrast(requested, background) >= MIN_CONTRAST) return requested
        return if (contrast(BLACK, background) >= contrast(WHITE, background)) BLACK else WHITE
    }

    /** Dark navy ink used on bright/pastel active chips (TRAIN/COACH/FERRY in dark mode). */
    const val DARK_INK = 0x0B1526L
    const val WHITE_INK = 0xFFFFFFL

    /**
     * WCAG-safe foreground for an active transit legend chip: picks dark navy ink or white by
     * measured contrast against the chip background, never a hardcoded white that fails on pale
     * dark-mode TRAIN/COACH/FERRY swatches.
     */
    fun legendChipForeground(background: Long): Long =
        if (contrast(DARK_INK, background) >= contrast(WHITE_INK, background)) DARK_INK else WHITE_INK

    fun isFallback(leg: TransitLeg): Boolean = leg.color == null

    /** Apple line width in points: selected ride 3–5 pt, full-line context 2–3 pt. */
    fun width(context: Boolean, walk: Boolean, approximate: Boolean): Double = when {
        walk -> WALK_WIDTH
        context -> CONTEXT_RIDE_WIDTH
        approximate -> CONTEXT_RIDE_WIDTH
        else -> ACTIVE_RIDE_WIDTH
    }

    fun alpha(walk: Boolean, approximate: Boolean): Double = when {
        walk -> WALK_ALPHA
        approximate -> APPROX_ALPHA
        else -> 1.0
    }

    fun dashed(walk: Boolean, approximate: Boolean): Boolean = walk || approximate

    /** WCAG relative luminance of an sRGB hex colour. */
    fun luminance(hex: Long): Double {
        fun channel(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        val r = ((hex shr 16) and 0xFF).toInt()
        val g = ((hex shr 8) and 0xFF).toInt()
        val b = (hex and 0xFF).toInt()
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    fun contrast(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}

/**
 * What the map may draw for a transit leg.
 *
 * A provider shape is authoritative. A stop-to-stop polyline is still real but approximate, so it
 * is drawn faintly dashed through the confirmed stops. A two-endpoint "straight" fallback is not a
 * shape at all: it is omitted instead of painting a long line across the city (the photo-1 bug).
 * Every leg is considered separately, so two ride branches are never merged into one polyline.
 */
object TransitGeometry {
    fun mapPath(leg: TransitLeg): List<LatLng>? {
        if (leg.path.size < 2) return null
        if (leg.isWalk) return when (leg.shapeKind) {
            // A provider path or a route Kite fetched from the pedestrian router is genuine.
            "provider", "routing" -> leg.path
            // Stop-to-stop walking is real but approximate; two points alone are a straight
            // connector, not a walked shape.
            "stops" -> leg.path.takeIf { it.size >= 3 }
            // "straight" and "none" are explicitly not drawn; AppModel resolves them.
            else -> null
        }
        return when (leg.shapeKind) {
            "provider" -> leg.path
            "stops" -> leg.path.takeIf { it.size >= 3 }
            else -> null
        }
    }

    /** The two real endpoints of a walk leg, from its calls first and its path second. */
    fun walkEndpoints(leg: TransitLeg): Pair<LatLng, LatLng>? {
        if (!leg.isWalk) return null
        fun point(stop: TransitStop?): LatLng? =
            stop?.lat?.let { lat -> stop.lng?.let { lng -> LatLng(lat, lng) } }
        val from = point(leg.stopTimes.firstOrNull()) ?: leg.path.firstOrNull()
        val to = point(leg.stopTimes.lastOrNull()) ?: leg.path.lastOrNull()
        if (from == null || to == null || from.distanceTo(to) < 1.0) return null
        return from to to
    }

    /** True when a walk has known endpoints but needs Kite's pedestrian router. */
    fun needsWalkGeometry(leg: TransitLeg): Boolean =
        leg.isWalk && mapPath(leg) == null && walkEndpoints(leg) != null

    fun isApproximate(leg: TransitLeg): Boolean =
        (leg.isWalk && leg.shapeKind == "stops") || (!leg.isWalk && leg.shapeKind == "stops")

    /** One path per leg, in trip order. Used by both renderers; never a flatMap into one line. */
    fun drawableLegs(trip: TransitTrip): List<Pair<Int, List<LatLng>>> =
        trip.legs.mapIndexedNotNull { index, leg -> mapPath(leg)?.let { index to it } }
}
