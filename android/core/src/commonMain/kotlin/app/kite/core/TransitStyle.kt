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
object TransitStyle {
    const val ACTIVE_RIDE_WIDTH = 4.2
    const val CONTEXT_RIDE_WIDTH = 2.8
    const val WALK_WIDTH = 3.2
    const val APPROX_ALPHA = 0.55
    const val WALK_ALPHA = 0.65
    const val MIN_CONTRAST = 4.5

    private const val BLACK = 0x000000L
    private const val WHITE = 0xFFFFFFL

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

    fun baseColor(leg: TransitLeg): Long = leg.color ?: fallbackColor(leg.vehicle)

    fun baseColor(color: Long?, vehicle: TransitLeg.Vehicle): Long = color ?: fallbackColor(vehicle)

    /** A map stroke: preserve a real provider colour; lighten only the missing-colour fallback. */
    fun mapColor(color: Long?, vehicle: TransitLeg.Vehicle, dark: Boolean): Long =
        color ?: if (dark) darkFallbackColor(vehicle) else fallbackColor(vehicle)

    fun mapColor(leg: TransitLeg, dark: Boolean): Long = mapColor(leg.color, leg.vehicle, dark)

    /** Provider text colour when it is readable, otherwise black or white with the better contrast. */
    fun textColor(leg: TransitLeg): Long = readableText(leg.textColor, baseColor(leg))

    fun readableText(requested: Long?, background: Long): Long {
        if (requested != null && contrast(requested, background) >= MIN_CONTRAST) return requested
        return if (contrast(BLACK, background) >= contrast(WHITE, background)) BLACK else WHITE
    }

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
        if (leg.isWalk) return leg.path
        return when (leg.shapeKind) {
            "provider" -> leg.path
            "stops" -> leg.path.takeIf { it.size >= 3 }
            else -> null
        }
    }

    fun isApproximate(leg: TransitLeg): Boolean = !leg.isWalk && leg.shapeKind == "stops"

    /** One path per leg, in trip order. Used by both renderers; never a flatMap into one line. */
    fun drawableLegs(trip: TransitTrip): List<Pair<Int, List<LatLng>>> =
        trip.legs.mapIndexedNotNull { index, leg -> mapPath(leg)?.let { index to it } }
}
