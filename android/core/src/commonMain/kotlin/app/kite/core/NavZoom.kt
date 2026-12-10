package app.kite.core

import kotlin.math.max
import kotlin.math.min

/**
 * How far out the navigation map sits and how much it tilts, from the mode, your speed and the next turn.
 * Walking and cycling now use their own continuous profile: a wide context early, then a close view
 * of the actual junction (about 35 m across on foot), instead of one fixed 300 m frame.
 */
object NavZoom {
    /** Meters across the screen, and the camera's tilt in degrees. */
    data class View(val across: Double, val pitch: Double)

    /** Where the zoom starts closing in before a turn, and where it is fully in (driving). */
    const val NEAR_START = 300.0
    const val NEAR_END = 60.0

    /** Walking: context, detail and the distance over which they blend. */
    const val WALK_CONTEXT = 230.0
    const val WALK_DETAIL = 34.0
    const val WALK_FAR = 150.0
    const val WALK_NEAR = 25.0

    /** Cycling needs more road ahead than walking, but less than a car at speed. */
    const val BIKE_CONTEXT = 420.0
    const val BIKE_DETAIL = 70.0
    const val BIKE_FAR = 230.0
    const val BIKE_NEAR = 30.0

    private fun smooth(t: Double): Double = t * t * (3 - 2 * t)

    /**
     * Continuous slow-mode profile. [toNext] is distance along the route to the action turn (not a
     * straight line). A roundabout opens a little earlier so all its exits fit.
     */
    private fun slowView(speed: Double, toNext: Double?, next: ManeuverType?, bike: Boolean): View {
        val s = max(0.0, speed)
        val far = if (bike) BIKE_FAR else WALK_FAR
        val near = if (bike) BIKE_NEAR else WALK_NEAR
        val context = if (bike) BIKE_CONTEXT + min(160.0, max(0.0, s - 4.0) * 12.0)
            else WALK_CONTEXT + min(20.0, max(0.0, s - 1.2) * 25.0)
        val detail = if (bike) BIKE_DETAIL else WALK_DETAIL
        var across = context
        val turning = next != null && next != ManeuverType.STRAIGHT && next != ManeuverType.ARRIVE &&
            next != ManeuverType.DEPART && next != ManeuverType.UNKNOWN
        if (toNext != null && turning) {
            val d = max(0.0, toNext)
            // A roundabout gets its approach and exit into the same frame a little earlier.
            val open = if (next == ManeuverType.ROUNDABOUT) far + 45.0 else far
            val t = smooth(min(1.0, max(0.0, (d - near) / max(1.0, open - near))))
            across = detail + (context - detail) * t
        }
        return View(across, if (bike) 46.0 else 42.0)
    }

    /** The view for driving at [speed] m/s with the next maneuver [toNext] meters away. */
    fun view(speed: Double, toNext: Double?, next: ManeuverType?, driving: Boolean): View =
        view(speed, toNext, next, if (driving) TravelMode.DRIVE else TravelMode.WALK)

    /** The view for a concrete travel mode, including walking and cycling. */
    fun view(speed: Double, toNext: Double?, next: ManeuverType?, mode: TravelMode): View {
        if (mode == TravelMode.WALK) return slowView(speed, toNext, next, bike = false)
        if (mode == TravelMode.BIKE) return slowView(speed, toNext, next, bike = true)
        val v = max(0.0, speed)
        var across = min(1400.0, max(450.0, 300 + v * 30))
        var pitch = 50.0
        if (toNext != null && next != null) {
            val d = toNext
            val turning = next != ManeuverType.STRAIGHT && next != ManeuverType.ARRIVE &&
                next != ManeuverType.DEPART && next != ManeuverType.UNKNOWN
            if (turning && d < NEAR_START) {
                // 1 at 300 m out, 0 from 60 m in: slide from the normal view to the close one.
                val f = max(0.0, min(1.0, (d - NEAR_END) / (NEAR_START - NEAR_END)))
                val close = max(330.0, v * 14)
                if (close < across) across = close + (across - close) * f
                pitch = 35 + 15 * f
            } else {
                // A long way to the next turn: pull back and look further ahead, a bit more the longer it is.
                val f = max(0.0, min(1.0, (d - 600) / 800))
                across = min(1800.0, across * (1 + 0.25 * f))
                pitch = 50 + 5 * f
            }
            // Close to a roundabout, the whole of it and its exits fill the view. Blend the cap in
            // from 500 m to 340 m so crossing the boundary does not snap the camera.
            if (next == ManeuverType.ROUNDABOUT && d < 500) {
                val f = smooth(min(1.0, max(0.0, (500.0 - d) / 160.0)))
                across = across * (1 - f) + min(across, 380.0) * f
            }
        }
        return View(across, pitch)
    }

    /** How far ahead the next lower limit shows: about 15 seconds at your speed, 200 to 600 m. */
    fun limitHeadsUp(speed: Double): Double = min(600.0, max(200.0, max(0.0, speed) * 15))
}

/** Adaptive follow-camera band for driving (Stage D). */
enum class NavCameraBand { FAR, APPROACH, CLOSE }

/**
 * Stage D adaptive driving camera: widen a little while the next **actionable** maneuver
 * is kilometers away, then settle smoothly into the junction view on approach.
 *
 * Bands are distance-to-next-action driven with hysteresis (enter CLOSE below
 * [ENTER_CLOSE] m, leave it only above [EXIT_CLOSE] m; enter FAR above [ENTER_FAR] m,
 * leave it below [EXIT_FAR] m), so GPS jitter around a boundary cannot pump the camera.
 * A changing [key] (route + generation + next-action identity) reclassifies without
 * hysteresis, which is how a passed step, a reroute or a new drive starts cleanly;
 * within a key the band is sticky and the target inside CLOSE blends continuously, so
 * far → approach → pass is monotonic. The caller (AppModel) only advances this policy
 * while it owns the camera in follow mode — manual pan, overview, alternatives,
 * itinerary and step preview never move it — and NavGlide's existing easing/rate limit
 * turns each target into motion. Reduce Motion returns the plain speed-only view (no
 * distance-driven zoom change at all). Bounds are the long-established ones: the view
 * never goes wider than 1800 m across (status-quo far zoom, signals stay in their
 * supported zoom range) nor closer than the existing junction views.
 */
class DriveCameraPolicy {
    var band: NavCameraBand = NavCameraBand.APPROACH
        private set

    private var key: String? = null

    fun reset() {
        key = null
        band = NavCameraBand.APPROACH
    }

    fun update(key: String, toNextAction: Double?): NavCameraBand {
        if (this.key != key) {
            this.key = key
            band = classify(toNextAction)
            return band
        }
        val d = toNextAction
        band = when {
            d == null -> NavCameraBand.FAR
            band == NavCameraBand.CLOSE && d <= EXIT_CLOSE -> NavCameraBand.CLOSE
            band == NavCameraBand.FAR && d > EXIT_FAR -> NavCameraBand.FAR
            else -> classify(d)
        }
        return band
    }

    private fun classify(d: Double?): NavCameraBand = when {
        d == null -> NavCameraBand.FAR
        d < ENTER_CLOSE -> NavCameraBand.CLOSE
        d > ENTER_FAR -> NavCameraBand.FAR
        else -> NavCameraBand.APPROACH
    }

    fun view(
        key: String,
        speed: Double,
        toNextAction: Double?,
        nextType: ManeuverType?,
        reduceMotion: Boolean = false,
    ): NavZoom.View {
        if (reduceMotion) {
            // No distance-driven zoom motion at all: speed-only framing, band untouched.
            return NavZoom.view(speed, null, null, TravelMode.DRIVE)
        }
        val current = update(key, toNextAction)
        val base = NavZoom.view(speed, toNextAction, nextType, TravelMode.DRIVE)
        val v = max(0.0, speed)
        val wide = min(1400.0, max(450.0, 300 + v * 30))
        val close = max(330.0, v * 14)
        return when (current) {
            NavCameraBand.FAR -> NavZoom.View(
                across = min(1800.0, max(base.across, wide * 1.25)),
                pitch = base.pitch,
            )
            NavCameraBand.APPROACH -> base
            NavCameraBand.CLOSE -> {
                val d = toNextAction ?: 0.0
                val f = ((d - NEAR_END_METERS) / (EXIT_CLOSE - NEAR_END_METERS)).coerceIn(0.0, 1.0)
                var across = close + (wide - close) * f
                if (nextType == ManeuverType.ROUNDABOUT) {
                    across = min(across, max(380.0, close))
                }
                NavZoom.View(
                    across = across.coerceIn(MIN_ACROSS, MAX_ACROSS),
                    pitch = 35.0 + 15.0 * f,
                )
            }
        }
    }

    companion object {
        const val ENTER_CLOSE = 320.0
        const val EXIT_CLOSE = 430.0
        const val EXIT_FAR = 1100.0
        const val ENTER_FAR = 1400.0
        const val NEAR_END_METERS = 60.0
        const val MIN_ACROSS = 300.0
        const val MAX_ACROSS = 1800.0
    }
}

/** How close the driving map sits, picked in Settings. Normal is the zoom Kite always had. */
enum class MapZoom(val title: String, val scale: Double) {
    CLOSER("Closer", 0.7), NORMAL("Normal", 1.0), WIDER("Wider", 1.4);

    companion object {
        fun of(name: String?): MapZoom = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: NORMAL
    }
}

/**
 * The basemap grid is a single-choice control; terrain and 3D are independent display toggles.
 * [satellite] is the existing persisted setting, so no preference is migrated or duplicated.
 */
enum class BasemapChoice(val label: String, val satellite: Boolean) {
    DEFAULT("Default", false),
    SATELLITE("Satellite", true);

    companion object {
        fun of(satellite: Boolean): BasemapChoice = if (satellite) SATELLITE else DEFAULT
    }
}

/** Which way the map looks: tilted toward the road ahead, flat facing ahead, or flat with north up. */
enum class MapLook(val title: String, val detail: String) {
    TILTED("3D view", "Tilted toward the road ahead"),
    FLAT("2D view", "Flat, facing the way you go"),
    NORTH("North up", "Flat, with north at the top");

    /** The next one for the map button: 3D, then 2D, then north up, then round again. */
    val next: MapLook get() = when (this) { TILTED -> FLAT; FLAT -> NORTH; NORTH -> TILTED }

    companion object {
        fun of(name: String?): MapLook = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: TILTED
    }
}

/** This view with the zoom setting and the map button's choice applied. */
fun NavZoom.View.applying(zoom: MapZoom, look: MapLook): NavZoom.View =
    NavZoom.View(across * zoom.scale, if (look == MapLook.TILTED) pitch else 0.0)
