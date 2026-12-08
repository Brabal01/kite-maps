package app.kite.core

import kotlin.math.max
import kotlin.math.min

/**
 * One deterministic set of motion thresholds for every travel mode.
 *
 * Walking is not a slow car: a 0.6-1.2 m/s stroll is legitimate motion, a single-fix course is not
 * trustworthy, and a GPS jitter of a few metres at a crosswalk must not advance confirmed progress.
 * Driving keeps the existing braking/standstill rules.
 */
object NavMotion {
    const val WALK_STANDSTILL_MPS = 0.35
    const val DRIVE_STANDSTILL_MPS = 0.5
    const val BIKE_STANDSTILL_MPS = 0.5

    private const val WALK_PARKED_MPS = 0.3
    private const val DRIVE_PARKED_MPS = 1.0
    private const val BIKE_PARKED_MPS = 0.8

    /** Above this walking accuracy the honest raw fix is shown instead of a confident snap. */
    const val WALK_MAX_SNAP_ACCURACY = 25.0

    /** Walking between buildings is flagged uncertain sooner than a car in the open. */
    const val WALK_COARSE_METERS = 80.0

    fun standstillSpeed(mode: TravelMode): Double = when (mode) {
        TravelMode.WALK -> WALK_STANDSTILL_MPS
        TravelMode.BIKE -> BIKE_STANDSTILL_MPS
        TravelMode.DRIVE -> DRIVE_STANDSTILL_MPS
    }

    fun parkedSpeed(mode: TravelMode): Double = when (mode) {
        TravelMode.WALK -> WALK_PARKED_MPS
        TravelMode.BIKE -> BIKE_PARKED_MPS
        TravelMode.DRIVE -> DRIVE_PARKED_MPS
    }

    fun isStandstill(mode: TravelMode, speedMps: Double): Boolean =
        speedMps >= 0.0 && speedMps <= standstillSpeed(mode)

    /** A single GPS course is only trusted at driving speed; walking uses route/step evidence. */
    fun singleFixCourseReliable(mode: TravelMode, speedMps: Double): Boolean =
        mode != TravelMode.WALK && speedMps >= 2.0

    /**
     * How far a walking fix may sit from the route before the arrow stops snapping: wide enough
     * for the pavement beside a road, narrow enough not to claim the opposite pavement or a
     * parallel footpath. A weak fix is shown raw, so the uncertainty is visible.
     */
    fun snapLimit(mode: TravelMode, accuracyMeters: Double): Double = when (mode) {
        // Do not turn a pavement fix into the roadway centreline: keep the walking corridor at
        // the accuracy scale, not a car-width corridor.
        TravelMode.WALK -> if (accuracyMeters > WALK_MAX_SNAP_ACCURACY) 0.0
        else max(8.0, min(15.0, accuracyMeters))
        else -> 40.0
    }

    fun onRoute(mode: TravelMode, alongMeters: Double?, offRoute: Boolean, offsetMeters: Double, accuracyMeters: Double): Boolean =
        alongMeters != null && !offRoute && offsetMeters < snapLimit(mode, accuracyMeters)

    /** A route-progress jump allowance from step length/speed plus accuracy, never a car-sized floor. */
    fun routeJumpAllowance(mode: TravelMode, accuracyMeters: Double, dtSeconds: Double): Double {
        val dt = dtSeconds.coerceAtLeast(0.0)
        val speed = when (mode) {
            TravelMode.WALK -> 2.5
            TravelMode.BIKE -> 8.0
            TravelMode.DRIVE -> GpsFilter.MAX_PLAUSIBLE_MPS
        }
        val floor = when (mode) {
            TravelMode.WALK -> 10.0
            TravelMode.BIKE -> 30.0
            TravelMode.DRIVE -> 100.0
        }
        val accuracyPart = when (mode) {
            TravelMode.WALK -> min(20.0, max(5.0, accuracyMeters * 1.25))
            else -> max(accuracyMeters, 10.0) * 2.0
        }
        return max(floor, speed * dt + accuracyPart)
    }

    /** Walking progress is held through a stop only while the displacement is inside GPS noise. */
    fun standstillHoldMeters(mode: TravelMode, accuracyMeters: Double): Double = when (mode) {
        TravelMode.WALK -> max(6.0, min(18.0, accuracyMeters * 1.5))
        else -> max(5.0, min(25.0, accuracyMeters * 1.5))
    }

    /** The lateral corridor before a fix counts as a genuine route departure. */
    fun offRouteLimit(mode: TravelMode, accuracyMeters: Double): Double = when (mode) {
        TravelMode.WALK -> max(15.0, min(accuracyMeters, 35.0) + 8.0)
        else -> max(40.0, min(accuracyMeters, 60.0) + 25.0)
    }
}
