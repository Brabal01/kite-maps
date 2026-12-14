package app.kite.core

import kotlin.math.abs
import kotlin.math.exp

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

/**
 * D4 unified return-to-navigation flight: an exponential chase from the **actually
 * displayed** camera toward the moving follow target, evaluated every frame in core.
 *
 * Why not a renderer animation to a snapshot target: a fresh fix mid-flight moves the
 * target, and a tween aimed at the old snapshot either ignores it (then snaps at the
 * end) or restarts (visible jump). Here the displayed signature is state — each frame
 * eases it toward the *current* target — so a mid-flight fix or a reroute only retargets
 * the chase with zero positional discontinuity, and cancelling (touch/manual pan) simply
 * stops easing and leaves the camera exactly where it is displayed. Waiting for a fresh
 * fix holds whatever the user is looking at; Reduce Motion settles in one step (no travel).
 * The legacy [FollowReturn] gate stays for its existing callers/tests; the glide loop
 * drives the camera with this engine.
 */
class ReturnFlight {
    /** Renderer-neutral camera signature (mirrors the shared `CameraPosition` fields used). */
    data class Sig(
        val coord: LatLng,
        val zoom: Double,
        val bearing: Double,
        val tilt: Double,
        val topPadding: Float,
        val bottomPadding: Float,
    )

    enum class State { IDLE, WAITING, CHASING }

    var state: State = State.IDLE
        private set

    private var reduceMotion = false
    private var displayed: Sig? = null

    /** The signature currently being displayed toward (last applied chase frame), if any. */
    fun displayed(): Sig? = displayed

    /** Begin a return: hold the current view until [freshFix], then chase the follow target. */
    fun begin(reduceMotion: Boolean, from: Sig?) {
        this.reduceMotion = reduceMotion
        displayed = from
        state = State.WAITING
    }

    fun freshFix() {
        if (state == State.WAITING) state = State.CHASING
    }

    /** Touch/manual takeover: stop easing where the camera is — never snap anywhere. */
    fun cancel() {
        state = State.IDLE
        displayed = null
    }

    /**
     * Reroute while returning: the chase continues from the displayed signature toward the
     * new route's follow target (the caller keeps calling [step] with the new target), so
     * the handoff is atomic — no second snap, no stale-target flight.
     */
    fun onRouteChanged() {
        // Intentionally state-preserving: WAITING still waits for a fix on the new route,
        // CHASING keeps its displayed anchor. Nothing to recompute until the next step.
    }

    /**
     * Advance the chase one frame toward [target]; null while IDLE/WAITING (caller must not
     * move the camera). On the settling frame the returned signature is exactly [target].
     */
    fun step(target: Sig, dtSeconds: Double): Sig? {
        if (state != State.CHASING) return null
        val from = displayed
        if (reduceMotion || from == null) {
            displayed = target
            state = State.IDLE
            return target
        }
        val k = if (dtSeconds <= 0.0) 0.0 else 1.0 - exp(-dtSeconds / TAU_SECONDS)
        val next = Sig(
            coord = LatLng(
                from.coord.lat + (target.coord.lat - from.coord.lat) * k,
                from.coord.lng + (target.coord.lng - from.coord.lng) * k,
            ),
            zoom = from.zoom + (target.zoom - from.zoom) * k,
            bearing = Geo.norm(from.bearing + Geo.signedGap(from.bearing, target.bearing) * k),
            tilt = from.tilt + (target.tilt - from.tilt) * k,
            topPadding = (from.topPadding + (target.topPadding - from.topPadding) * k).toFloat(),
            bottomPadding = (from.bottomPadding + (target.bottomPadding - from.bottomPadding) * k).toFloat(),
        )
        val settled = from.coord.distanceTo(target.coord) < SETTLE_METERS &&
            abs(next.zoom - target.zoom) < SETTLE_ZOOM &&
            abs(Geo.signedGap(next.bearing, target.bearing)) < SETTLE_BEARING_DEG &&
            abs(next.tilt - target.tilt) < SETTLE_TILT_DEG
        displayed = if (settled) target else next
        if (settled) state = State.IDLE
        return displayed
    }

    companion object {
        /** Chase time constant: ~98% settled in 600ms at 60fps, no jump at any frame. */
        const val TAU_SECONDS = 0.16
        const val SETTLE_METERS = 0.5
        const val SETTLE_ZOOM = 0.005
        const val SETTLE_BEARING_DEG = 0.05
        const val SETTLE_TILT_DEG = 0.05
    }
}

/**
 * D1 HUD notice priority (pure core). The maneuver card, its verified lane strip, an
 * urgent safety alert (camera/hazard) and the GPS-notice pill always survive; secondary
 * notices (Then row, police-risk chip, congestion line, also-ahead pill, rerouting pill,
 * voice-missing row) are shed together on a tight view (short height or large text, the
 * same [DrivingLayout] tightness rule) so the mandatory stack stays compact enough for
 * [NavHudLayout.anchor] to keep the puck clear of both the header and the panel.
 */
enum class HudNotice { MANEUVER, LANES, URGENT_ALERT, GPS_NOTICE, THEN, RISK, JAM, ALSO_AHEAD, REROUTING, VOICE_MISSING }

object NavHudPriority {
    fun notices(
        heightDp: Float,
        fontScale: Float,
        hasLanes: Boolean,
        hasUrgentAlert: Boolean,
        hasGpsNotice: Boolean,
        hasRisk: Boolean = false,
        hasJam: Boolean = false,
        hasAlsoAhead: Boolean = false,
        hasRerouting: Boolean = false,
        hasVoiceMissing: Boolean = false,
    ): Set<HudNotice> {
        val out = linkedSetOf(HudNotice.MANEUVER)
        if (hasLanes) out += HudNotice.LANES
        if (hasUrgentAlert) out += HudNotice.URGENT_ALERT
        if (hasGpsNotice) out += HudNotice.GPS_NOTICE
        if (!DrivingLayout.isTight(heightDp, fontScale)) {
            out += HudNotice.THEN
            if (hasRisk) out += HudNotice.RISK
            if (hasJam) out += HudNotice.JAM
            if (hasAlsoAhead) out += HudNotice.ALSO_AHEAD
            if (hasRerouting) out += HudNotice.REROUTING
            if (hasVoiceMissing) out += HudNotice.VOICE_MISSING
        }
        return out
    }

    fun secondaryVisible(heightDp: Float, fontScale: Float): Boolean =
        !DrivingLayout.isTight(heightDp, fontScale)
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
