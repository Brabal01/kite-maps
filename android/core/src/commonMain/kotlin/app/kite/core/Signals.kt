package app.kite.core

import kotlin.math.roundToLong

/**
 * Stable identity for traffic-light points drawn from the shared route-signal source.
 *
 * The point list has no provider id, so the location itself is the id (5 decimal places, ~1 m).
 * A changed second light therefore replaces exactly that annotation instead of repainting the set,
 * and a same-size set with one moved light gets a new [revision].
 */
object RouteSignals {
    fun revision(signals: List<LatLng>): Long = Geo.revision(signals)

    fun id(p: LatLng): String = "signal:${key(p.lat)}:${key(p.lng)}"

    private fun key(v: Double): Long = (v * 100_000.0).roundToLong()
}
