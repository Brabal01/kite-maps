package app.kite.core

/**
 * One map press sequence, independent of the renderer.
 *
 * A long press must drop one pin on the first valid gesture. The release that follows is still a
 * tap in MapKit's recognizer graph, so it must not close the pin's sheet. Duplicate long-press
 * callbacks for the same spot are ignored. This is pure so both MapLibre and MapKit handoffs can
 * share the same rule and it can be tested offline.
 */
class MapPressGate(
    private val tapBlockMs: Long = 900L,
    private val duplicateLongPressMs: Long = 600L,
    private val duplicateMeters: Double = 3.0,
) {
    private var lastLongPressAt: Long? = null
    private var lastLongPressPoint: LatLng? = null
    private var tapBlockedUntil: Long = Long.MIN_VALUE

    /** True when this long press should drop a pin; false for a duplicate callback. */
    fun longPress(at: LatLng, now: Long): Boolean {
        val previousAt = lastLongPressAt
        val previousPoint = lastLongPressPoint
        if (previousAt != null && previousPoint != null &&
            now - previousAt in 0..duplicateLongPressMs &&
            previousPoint.distanceTo(at) <= duplicateMeters) return false
        lastLongPressAt = now
        lastLongPressPoint = at
        tapBlockedUntil = now + tapBlockMs
        return true
    }

    /** True when this tap is a real tap, not the finger-up of the long press just handled. */
    fun tap(now: Long): Boolean = now >= tapBlockedUntil

    /** The renderer was destroyed or the screen changed: do not carry a suppression into a new map. */
    fun reset() {
        lastLongPressAt = null
        lastLongPressPoint = null
        tapBlockedUntil = Long.MIN_VALUE
    }
}
