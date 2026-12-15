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
    /** Seconds spent actually chasing (waiting for a fix never counts toward the bound). */
    private var chaseElapsed = 0.0

    /** The signature currently being displayed toward (last applied chase frame), if any. */
    fun displayed(): Sig? = displayed

    /** Begin a return: hold the current view until [freshFix], then chase the follow target. */
    fun begin(reduceMotion: Boolean, from: Sig?) {
        this.reduceMotion = reduceMotion
        displayed = from
        chaseElapsed = 0.0
        state = State.WAITING
    }

    fun freshFix() {
        if (state == State.WAITING) {
            chaseElapsed = 0.0
            state = State.CHASING
        }
    }

    /** Touch/manual takeover: stop easing where the camera is — never snap anywhere. */
    fun cancel() {
        state = State.IDLE
        displayed = null
        chaseElapsed = 0.0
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
        val dt = dtSeconds.coerceAtLeast(0.0)
        chaseElapsed += dt
        // Deadline-aware gain: the time constant shrinks smoothly as the flight budget is
        // spent (tau proportional to the time remaining), so the tail accelerates instead
        // of crawling exponentially — a 100 km preview return still settles inside
        // MAX_FLIGHT_SECONDS, with velocity decaying to zero at the deadline (no snap).
        // The displayed signature remains the state, so mid-flight retargeting (fresh fix,
        // reroute) stays continuous at every step.
        val remaining = (MAX_FLIGHT_SECONDS - chaseElapsed).coerceAtLeast(0.0)
        val tau = (TAU_SECONDS * (remaining / MAX_FLIGHT_SECONDS)).coerceIn(MIN_TAU_SECONDS, TAU_SECONDS)
        val k = if (dt <= 0.0) 0.0 else 1.0 - exp(-dt / tau)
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
        // Settle is judged on the frame about to be displayed (`next`), every field —
        // including both panel paddings — or when the flight budget is spent (by then the
        // accelerated tail has converged to within the same thresholds for any start).
        val settled = chaseElapsed >= MAX_FLIGHT_SECONDS ||
            (next.coord.distanceTo(target.coord) < SETTLE_METERS &&
                abs(next.zoom - target.zoom) < SETTLE_ZOOM &&
                abs(Geo.signedGap(next.bearing, target.bearing)) < SETTLE_BEARING_DEG &&
                abs(next.tilt - target.tilt) < SETTLE_TILT_DEG &&
                abs(next.topPadding - target.topPadding) < SETTLE_PADDING_DP &&
                abs(next.bottomPadding - target.bottomPadding) < SETTLE_PADDING_DP)
        displayed = if (settled) target else next
        if (settled) state = State.IDLE
        return displayed
    }

    companion object {
        /** Chase time constant at flight start: ~98% settled in 600ms at 60fps, no jump at any frame. */
        const val TAU_SECONDS = 0.16
        /** Floor for the deadline-shrunk time constant (tail acceleration limit). */
        const val MIN_TAU_SECONDS = 0.01
        /** Hard bound on total chase time, however far the preview/manual view was from follow. */
        const val MAX_FLIGHT_SECONDS = 0.75
        const val SETTLE_METERS = 0.5
        const val SETTLE_ZOOM = 0.005
        const val SETTLE_BEARING_DEG = 0.05
        const val SETTLE_TILT_DEG = 0.05
        const val SETTLE_PADDING_DP = 0.5f
    }
}

/**
 * D1 HUD notice priority (pure core). The maneuver card, its verified lane strip, an
 * urgent safety alert (camera/hazard) and the GPS-notice pill always survive; secondary
 * notices (Then row, police-risk chip, congestion line, also-ahead pill, rerouting pill,
 * voice-missing row) are shed together on a tight view (short height or large text, the
 * same [DrivingLayout] tightness rule) so the mandatory stack stays compact enough for
 * [NavHudLayout.anchor] to keep the puck clear of both the header and the panel.
 *
 * On top of tightness, an active urgent alert sheds the lowest-priority secondaries
 * (voice-missing row, police-risk chip, congestion line) even on a roomy iPhone 14:
 * maneuver + lanes + urgent alert + GPS notice dominate so the stack never crowds the
 * puck, while Then/also-ahead/rerouting survive whenever the view itself is not tight.
 */
/**
 * D6 guidance pause gate (pure core). Pausing suppresses spoken prompts and automatic
 * rerouting while the trip itself stays alive (fixes, progress and arrival tracking are
 * untouched — they never consult this gate). Resuming re-arms prompts; the caller marks
 * already-due stages so nothing stale is re-spoken (see Navigator.setGuidancePaused).
 */
class GuidancePause {
    var paused: Boolean = false
        private set

    val acceptsVoice: Boolean get() = !paused
    val acceptsReroute: Boolean get() = !paused

    fun pause() {
        paused = true
    }

    /** Returns true when guidance had actually been paused (a real resume transition). */
    fun resume(): Boolean {
        val was = paused
        paused = false
        return was
    }
}

/**
 * D6 expanded trip-sheet action completeness (pure core). The UI maps each id to its
 * localized label/icon/action; End navigation is deliberately NOT in this list — it is
 * rendered separately below the grid with its own confirmation, and collapsing/closing
 * the sheet never ends guidance.
 */
enum class NavTripActionId {
    STOPS_ITINERARY, ADD_STOP, REPEAT_INSTRUCTION, OTHER_ROUTES, PAUSE_RESUME,
    MAP_LAYERS, ROUTE_OVERVIEW, SEARCH_ALONG, ALL_STEPS, SHARE_ETA,
    PREVIEW_TURN, MAP_ANGLE, NAV_SETTINGS, VOICE, MY_LOCATION,
}

object NavTripActions {
    fun actions(mode: TravelMode, quickControls: Boolean): List<NavTripActionId> = buildList {
        add(NavTripActionId.STOPS_ITINERARY)
        add(NavTripActionId.ADD_STOP)
        add(NavTripActionId.REPEAT_INSTRUCTION)
        // D7: live alternatives for driving, walking and cycling.
        if (PreviewLayout.supportsAlternatives(mode)) add(NavTripActionId.OTHER_ROUTES)
        add(NavTripActionId.PAUSE_RESUME)
        add(NavTripActionId.MAP_LAYERS)
        add(NavTripActionId.ROUTE_OVERVIEW)
        add(NavTripActionId.SEARCH_ALONG)
        add(NavTripActionId.ALL_STEPS)
        add(NavTripActionId.SHARE_ETA)
        add(NavTripActionId.PREVIEW_TURN)
        add(NavTripActionId.MAP_ANGLE)
        add(NavTripActionId.NAV_SETTINGS)
        // Voice/location live in the collapsed panel when it fits; otherwise here.
        if (!quickControls) {
            add(NavTripActionId.VOICE)
            add(NavTripActionId.MY_LOCATION)
        }
    }

    /** Every action the D6 grid must offer in every mode (voice/location placement varies). */
    val required: Set<NavTripActionId> = setOf(
        NavTripActionId.STOPS_ITINERARY, NavTripActionId.ADD_STOP, NavTripActionId.REPEAT_INSTRUCTION,
        NavTripActionId.OTHER_ROUTES, NavTripActionId.PAUSE_RESUME, NavTripActionId.MAP_LAYERS,
        NavTripActionId.ROUTE_OVERVIEW, NavTripActionId.SEARCH_ALONG, NavTripActionId.ALL_STEPS,
        NavTripActionId.SHARE_ETA, NavTripActionId.PREVIEW_TURN, NavTripActionId.MAP_ANGLE,
        NavTripActionId.NAV_SETTINGS,
    )
}

/**
 * E1 (KITE_NEON_MUSE_V2): expanded-sheet grouping. First view shows metrics plus four primary
 * actions; everything else lives in More under Route / Guidance / Sharing / Map — partitioned
 * from the same action list, so nothing is lost, duplicated, or reordered beyond the split.
 */
object NavTripActionGroups {
    val PRIMARY_DEFAULT: List<NavTripActionId> = listOf(
        NavTripActionId.OTHER_ROUTES,
        NavTripActionId.ADD_STOP,
        NavTripActionId.STOPS_ITINERARY,
        NavTripActionId.ALL_STEPS,
    )

    enum class Section { ROUTE, GUIDANCE, SHARING, MAP }

    fun sectionOf(id: NavTripActionId): Section = when (id) {
        NavTripActionId.ROUTE_OVERVIEW, NavTripActionId.SEARCH_ALONG, NavTripActionId.OTHER_ROUTES,
        NavTripActionId.STOPS_ITINERARY, NavTripActionId.ADD_STOP, NavTripActionId.ALL_STEPS -> Section.ROUTE
        NavTripActionId.REPEAT_INSTRUCTION, NavTripActionId.PAUSE_RESUME, NavTripActionId.PREVIEW_TURN,
        NavTripActionId.MAP_ANGLE, NavTripActionId.NAV_SETTINGS, NavTripActionId.VOICE -> Section.GUIDANCE
        NavTripActionId.SHARE_ETA -> Section.SHARING
        NavTripActionId.MAP_LAYERS, NavTripActionId.MY_LOCATION -> Section.MAP
    }

    /** The four primary actions available in this mode, in default order (pins honored by caller). */
    fun primary(actions: List<NavTripActionId>): List<NavTripActionId> =
        PRIMARY_DEFAULT.filter { it in actions }

    /** Every non-primary action, grouped in section order; together with [primary] a partition. */
    fun moreBySection(actions: List<NavTripActionId>): Map<Section, List<NavTripActionId>> {
        val primary = primary(actions).toSet()
        val rest = actions.filter { it !in primary }
        return Section.entries.associateWith { section -> rest.filter { sectionOf(it) == section } }
            .filterValues { it.isNotEmpty() }
    }
}

/**
 * E1 compact trip bar composition: End is never shed — optional metrics yield first.
 * At narrow widths or large text the ETA stack drops before any action is truncated, so
 * End (and voice/recentre when shown) always fit at 320pt.
 */
object NavCompactBarPolicy {
    data class Layout(val showOptionalMetrics: Boolean, val showEnd: Boolean)

    fun layout(widthDp: Float, fontScale: Float, arrived: Boolean): Layout = Layout(
        showOptionalMetrics = widthDp >= 360f && fontScale <= 1.6f,
        showEnd = !arrived,
    )
}

enum class HudNotice { MANEUVER, LANES, URGENT_ALERT, GPS_NOTICE, THEN, RISK, JAM, ALSO_AHEAD, REROUTING, VOICE_MISSING, OFFLINE }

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
        hasOffline: Boolean = false,
    ): Set<HudNotice> {
        val out = linkedSetOf(HudNotice.MANEUVER)
        if (hasLanes) out += HudNotice.LANES
        if (hasUrgentAlert) out += HudNotice.URGENT_ALERT
        if (hasGpsNotice) out += HudNotice.GPS_NOTICE
        if (!DrivingLayout.isTight(heightDp, fontScale)) {
            out += HudNotice.THEN
            if (hasAlsoAhead) out += HudNotice.ALSO_AHEAD
            if (hasRerouting) out += HudNotice.REROUTING
            // G5: offline is a secondary notice like rerouting — shed on tight views,
            // never at the expense of the primary maneuver/lanes/alert/GPS rows.
            if (hasOffline) out += HudNotice.OFFLINE
            // Lowest-priority secondaries also yield to an active urgent alert, at any height.
            if (!hasUrgentAlert) {
                if (hasRisk) out += HudNotice.RISK
                if (hasJam) out += HudNotice.JAM
                if (hasVoiceMissing) out += HudNotice.VOICE_MISSING
            }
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
    /** D7: live alternatives are available for driving, walking and cycling alike. */
    fun supportsAlternatives(mode: TravelMode) =
        mode == TravelMode.DRIVE || mode == TravelMode.BIKE || mode == TravelMode.WALK

    /** The single always-discoverable comparison entry lives on the driving and walking right rail. */
    fun alternativeRoutesActionVisible(
        mode: TravelMode,
        arrived: Boolean,
        following: Boolean,
        transitJourney: Boolean,
    ): Boolean = supportsAlternatives(mode) && !arrived && following && !transitJourney
}
