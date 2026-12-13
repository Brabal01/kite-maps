package app.kite.core

/** Camera ownership is explicit, so a stale programmatic fit can never pull a user's view back. */
enum class CameraOwner { FOLLOW, MANUAL, OVERVIEW, PREVIEW }

/**
 * One monotonic ticket for camera intents. A newer manual/overview/preview/follow request invalidates
 * every older fit or deferred command, even when it was issued for the same route and map.
 */
class CameraIntentGate {
    var owner: CameraOwner = CameraOwner.FOLLOW
        private set
    var revision: Long = 0L
        private set

    fun request(owner: CameraOwner): Long {
        this.owner = owner
        revision++
        return revision
    }

    fun isCurrent(ticket: Long): Boolean = ticket == revision

    /** A new map instance/route revision voids every older camera command without changing ownership. */
    fun invalidate() {
        revision++
    }
}

/** A return flight owns camera writes, but GPS and the moving map marker stay live. */
class FollowReturn {
    companion object { const val DURATION_MS = 600 }
    enum class Frame { FOLLOW, HOLD, ANIMATE }
    private var waiting = false
    private var animate = false
    private var until = 0L

    fun request(reduceMotion: Boolean) {
        waiting = true
        animate = !reduceMotion
        until = 0L
    }

    fun freshFix() { waiting = false }

    fun cancel() {
        waiting = false
        animate = false
        until = 0L
    }

    fun frame(now: Long): Frame {
        if (waiting || now < until) return Frame.HOLD
        if (!animate) return Frame.FOLLOW
        animate = false
        until = now + DURATION_MS
        return Frame.ANIMATE
    }
}

/** One driving-HUD element. Critical elements stay; secondary context may be shed on a short view. */
enum class DrivingHudItem { ARROW, ACTIVE_ROUTE, BANNER, LANES, THEN, SPEED_LIMIT, WARNING, GPS, RECENTER }

/**
 * Deterministic priority for one driving viewport. The arrow, active route, immediate instruction
 * and lanes, speed limit and recenter always survive. The "Then" row is secondary and is the first
 * content dropped on a short or large-text view. A real safety warning and GPS state are never
 * removed by this policy; the UI gives them their own compact rows.
 */
object DrivingLayout {
    @Suppress("UNUSED_PARAMETER")
    fun visible(
        heightDp: Float,
        fontScale: Float,
        hasLanes: Boolean,
        hasWarning: Boolean,
        hasGps: Boolean,
        dark: Boolean = false,
    ): Set<DrivingHudItem> {
        // dark is intentionally part of the contract for deterministic light/dark checks; the
        // priority itself must not change with the theme.
        val out = linkedSetOf(
            DrivingHudItem.ARROW,
            DrivingHudItem.ACTIVE_ROUTE,
            DrivingHudItem.BANNER,
            DrivingHudItem.SPEED_LIMIT,
            DrivingHudItem.RECENTER,
        )
        if (hasLanes) out += DrivingHudItem.LANES
        if (hasWarning) out += DrivingHudItem.WARNING
        if (hasGps) out += DrivingHudItem.GPS
        val tight = heightDp < 700f || fontScale > 1.3f
        if (!tight) out += DrivingHudItem.THEN
        return out
    }

    fun isTight(heightDp: Float, fontScale: Float): Boolean = heightDp < 700f || fontScale > 1.3f
}

/**
 * Stage G's Photo 6 clearance rules. The maneuver banner may wrap; its preview header gets its
 * own width instead of being squeezed by action buttons. While reviewing the route (not
 * following), the speed badge and the right-side rail stand down so the back-to-guidance pill,
 * the sheet and the map labels cannot collide.
 */
object PreviewLayout {
    const val HEADER_MAX_LINES = 2
    const val INSTRUCTION_MAX_LINES = 3
    const val MIN_TOUCH_TARGET_DP = 44

    fun destinationLabel(name: String, previewing: Boolean): String = if (previewing) "" else name
    fun speedBadgeVisible(following: Boolean): Boolean = following
    fun sideRailVisible(following: Boolean): Boolean = following
    fun supportsAlternatives(mode: TravelMode) = mode == TravelMode.DRIVE || mode == TravelMode.WALK

    /** The single always-discoverable comparison entry lives on the driving and walking right rail. */
    fun alternativeRoutesActionVisible(
        mode: TravelMode,
        arrived: Boolean,
        following: Boolean,
        transitJourney: Boolean,
    ): Boolean = supportsAlternatives(mode) && !arrived && following && !transitJourney
}
