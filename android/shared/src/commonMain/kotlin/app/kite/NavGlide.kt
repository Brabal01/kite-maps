package app.kite

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.core.*
import androidx.compose.runtime.withFrameNanos
import app.kite.map.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.*

/**
 * Moves the navigation arrow and the camera every screen frame instead of once per GPS fix.
 * Between fixes it keeps the arrow rolling along the route at the current speed, then eases
 * onto each new fix, so driving looks smooth like Google Maps or Waze.
 */
class NavGlide {
    var map: MapHandle? = null
    /** The map screen's own scope, whose frame clock paces the glide (one step per screen frame). */
    var frames: CoroutineScope? = null
    private var loop: Job? = null
    /** The map's height in dp. */
    var heightDp = 800f
    /** The map's real width in dp: MapLibre zoom is scale-dependent, so 400 is only the fallback. */
    var widthDp = 400f
    /**
     * Visible bottom cover (trip sheet + safe area) in dp. The sheet writes its measured top edge
     * on every drag/animation frame; the camera and the Compose puck read the same value.
     */
    var bottomInsetDp by mutableFloatStateOf(NavHudLayout.DEFAULT_BOTTOM_INSET_DP)
    /** Measured instruction/alert header height: the puck anchor keeps clear of it. */
    var headerHeightDp by mutableFloatStateOf(0f)
    /**
     * True while the camera follows the car: the car then always sits at the same spot on screen,
     * so the navigation screen draws it there itself (steady, never fading) instead of the map.
     */
    var carOnScreen by mutableStateOf(false); private set
    private var puckOnMap = false
    private var puckPushedAt = 0L
    private var puckPushed: LatLng? = null
    private var puckPushedBearing = 0.0

    companion object {
        /** Deprecated compatibility names; the shared layout lives in core [NavHudLayout]. */
        const val TOP_FRACTION = NavHudLayout.TOP_FRACTION
        const val BOTTOM_INSET = NavHudLayout.DEFAULT_BOTTOM_INSET_DP
        fun topInset(height: Float, bottom: Float = BOTTOM_INSET): Float =
            NavHudLayout.anchor(height, bottom).topPadding
        /** The car's height on a screen [height] dp tall, for things drawn next to it. */
        fun carY(height: Float, north: Float = 0f, bottom: Float = BOTTOM_INSET, header: Float = 0f): Float =
            NavHudLayout.anchor(height, bottom, north, headerHeightDp = header).centerY
        const val PUCK = "vela-puck"
    }

    private var nav: Navigator? = null
    private var running = false
    private var lastFrame = 0L

    private var targetAcross = 600.0
    private var targetPitch = 50.0
    /** 3D, 2D or north up, from the map button. */
    var look = MapLook.TILTED
    /** 0 facing the way you go, 1 north up; eased so a tap turns the map rather than jumping. */
    private var northBlend = 0.0

    /**
     * For the car drawn on screen: how far up toward the middle it has moved (1 in north up), how far it
     * turns (only north up turns it), and how flat it lies (squashed on the tilted map, round in 2D).
     * Read inside drawing lambdas, so each frame only redraws the car.
     */
    var carNorth by mutableFloatStateOf(0f); private set
    var carTurn by mutableFloatStateOf(0f); private set
    var carSquash by mutableFloatStateOf(0.64f); private set

    /** Raw fix -> route snap -> displayed point, one deterministic chain for both renderers. */
    private val puck = PuckMotion()
    /** The exact point both the native puck and the Compose arrow use. */
    val displayedCoord: LatLng? get() = puck.displayedCoord
    val displayedAlong: Double? get() = puck.displayedAlong
    private var shownAcross = 600.0
    private var shownPitch = 50.0
    /** D12: eased displayed walking-arrow heading (shortest-arc smoothing in [step]). */
    private var shownWalkHeading: Double? = null
    private var cameraSeeded = false
    /**
     * D4: the return flight is a core chase from the actually displayed camera, so every
     * return path (Back to navigation, recenter, overview/manual-pan return) moves the
     * same smooth way, a mid-flight fix only retargets it, and a touch cancels it in place.
     */
    private val flight = ReturnFlight()
    private var flightRouteKey: String? = null

    private fun ReturnFlight.Sig.toCameraSig(): CameraSig =
        CameraSig(coord, zoom, bearing, tilt, topPadding, bottomPadding)

    private fun ReturnFlight.Sig.toSharedCamera(): CameraPosition =
        CameraPosition.Builder().target(coord).zoom(zoom).bearing(bearing).tilt(tilt)
            .padding(0.0, topPadding.toDouble(), 0.0, bottomPadding.toDouble()).build()

    /** The camera as currently displayed (renderer truth first, else our last applied sig). */
    private fun currentReturnSig(): ReturnFlight.Sig? {
        map?.cameraPosition?.let { p ->
            return ReturnFlight.Sig(
                p.target, p.zoom, p.bearing, p.tilt,
                p.padding.getOrElse(1) { 0.0 }.toFloat(), p.padding.getOrElse(3) { 0.0 }.toFloat(),
            )
        }
        return lastCamera?.let { ReturnFlight.Sig(it.coord, it.zoom, it.bearing, it.tilt, it.topPadding, it.bottomPadding) }
    }

    fun returnToLocation(reduceMotion: Boolean) {
        flight.begin(reduceMotion, from = currentReturnSig())
        flightRouteKey = nav?.let { "${it.route.id}:${it.routeGeneration}" }
        lastCamera = null
    }

    private var wasFollowing = false
    private var lastPuckCoord: LatLng? = null
    private var lastPuckBearing = 0.0
    private var lastCamera: CameraSig? = null

    private data class CameraSig(
        val coord: LatLng,
        val zoom: Double,
        val bearing: Double,
        val tilt: Double,
        val topPadding: Float,
        val bottomPadding: Float,
    )

    /** Called on every GPS fix while navigating. */
    fun fix(n: Navigator, loc: Fix, across: Double, pitch: Double = 50.0, jump: Boolean) {
        nav = n
        // D4 reroute handoff: a new adopted route/generation mid-flight retargets the chase
        // from the displayed camera — atomic, with no second snap to the new route.
        val routeKey = "${n.route.id}:${n.routeGeneration}"
        if (flightRouteKey != null && flightRouteKey != routeKey) flight.onRouteChanged()
        flightRouteKey = routeKey
        if (n.following && RecenterFix(loc.lat, loc.lng, loc.ageMs, loc.accuracy).fresh) flight.freshFix()
        val p = n.progress
        // A single unconfirmed route jump must not use its raw speed to coast the arrow.
        val accepted = n.routeFixAccepted
        val routeFix = PuckFix(
            lat = loc.lat,
            lng = loc.lng,
            accuracyMeters = loc.accuracy,
            speedMps = if (accepted) loc.speed else 0.0,
            courseDeg = if (accepted && loc.courseKnown) loc.course else -1.0,
            ageSeconds = loc.ageMs / 1000.0,
            alongMeters = p?.alongMeters,
            offRoute = p?.offRoute ?: true,
            offsetMeters = p?.offsetMeters ?: Double.MAX_VALUE,
            routeBearingDeg = p?.routeBearing ?: 0.0,
            maneuverAlongMeters = n.nextManeuver
                ?.takeIf { it.type != ManeuverType.STRAIGHT && it.type != ManeuverType.ARRIVE }
                ?.alongMeters,
        )
        puck.push(n.route.polyline, routeFix, n.route.mode, elapsedRealtime() / 1000.0, jump)
        targetAcross = across
        targetPitch = pitch
        if (jump || !cameraSeeded) {
            shownAcross = across
            shownPitch = pitch
            northBlend = if (look == MapLook.NORTH) 1.0 else 0.0
            cameraSeeded = true
            lastCamera = null
            lastPuckCoord = null
        }
        start()
        if (jump) step(0.0)
    }

    fun stop() {
        loop?.cancel(); loop = null
        running = false
        nav = null
        puck.clear()
        cameraSeeded = false
        lastFrame = 0
        carOnScreen = false
        clearPuck()
        puckOnMap = false
        puckPushed = null
        wasFollowing = false
        flight.cancel()
        flightRouteKey = null
        shownWalkHeading = null
        lastPuckCoord = null
        lastCamera = null
    }

    /** A new renderer/scope took over mid-drive: the old frame loop died with its Compose screen. */
    fun restart() {
        loop?.cancel(); loop = null
        running = false
        // The displayed-camera anchor belongs to the old renderer; never chase from it.
        flight.cancel()
        flightRouteKey = null
        shownWalkHeading = null
        lastPuckCoord = null
        lastCamera = null
        if (nav != null) start()
    }

    private fun clearPuck() {
        (map?.style?.getSource(PUCK) as? GeoJsonSource)?.setGeoJson(emptyList())
        map?.setNavPuck(null, 0.0)
    }

    private fun start() {
        if (running) return
        val scope = frames ?: return
        running = true
        lastFrame = 0
        loop = scope.launch {
            while (isActive && running) withFrameNanos { doFrame(it) }
        }
    }

    private fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt = if (lastFrame == 0L) 0.0 else min(0.1, (frameTimeNanos - lastFrame) / 1e9)
        lastFrame = frameTimeNanos
        step(dt)
    }

    private fun nanoNow() = elapsedRealtime() * 1_000_000

    private fun step(dt: Double) {
        val n = nav; val m = map
        if (n == null || m == null) { stop(); return }
        if (n.following != wasFollowing) {
            // A manual pan/re-centre changes camera ownership; the next follow frame must move even
            // if its target happens to equal the last programmatic one.
            wasFollowing = n.following
            lastCamera = null
            lastPuckCoord = null
        }
        // The tracker owns prediction, stale-fix freeze and standstill hold. Both renderers consume
        // this one frame instead of repeating their own guess.
        val frame = puck.advance(elapsedRealtime() / 1000.0, dt, n.route.mode)
        val coordNow = frame.coord
        var bearing = frame.bearing
        // D12: walking arrow heading comes from the resolved walking heading (confident
        // device compass rotates smoothly even while stationary; poor accuracy falls back
        // to movement/route/last-known). Position is untouched — guidance never drifts.
        // The displayed walk heading eases on the shortest arc so source switches cannot spin.
        if (n.route.mode == TravelMode.WALK) {
            // Between GPS fixes the compass still moves: refresh per frame (guarded writes
            // inside) so a stationary turn rotates the arrow in real time.
            n.refreshWalkingHeading()
            val target = n.walkingHeading.headingDeg ?: bearing
            val current = shownWalkHeading
            bearing = if (current == null || dt == 0.0) {
                shownWalkHeading = target
                target
            } else {
                val k = 1 - exp(-dt / 0.3)
                val next = Geo.norm(current + Geo.signedGap(current, target) * k)
                shownWalkHeading = next
                next
            }
        } else {
            shownWalkHeading = null
        }
        // Zooming in for a turn takes about a second; easing back out afterwards is gentler.
        // Limit the change per second too, so a jittery fix cannot pump the camera.
        val zoomTime = if (targetAcross < shownAcross) 1.0 else 2.0
        val rate = when (n.route.mode) {
            TravelMode.WALK -> 90.0
            TravelMode.BIKE -> 180.0
            else -> 450.0
        }
        var nextAcross = shownAcross + (targetAcross - shownAcross) * (if (dt == 0.0) 1.0 else 1 - exp(-dt / zoomTime))
        if (dt > 0.0) {
            val maxStep = rate * dt
            nextAcross = shownAcross + (nextAcross - shownAcross).coerceIn(-maxStep, maxStep)
        }
        shownAcross = nextAcross
        shownPitch += (targetPitch - shownPitch) * (if (dt == 0.0) 1.0 else 1 - exp(-dt / zoomTime))

        val style = m.style
        val ownPuck = m.drawsOwnNavPuck
        if (!n.following) flight.cancel()
        if (n.following && (ownPuck || flight.state == ReturnFlight.State.IDLE)) {
            // Apple Maps draws its own arrow at the real projected coordinate. Compose draws the
            // MapLibre arrow at the fixed follow anchor. Never both: that is the duplicate puck.
            if (!ownPuck && !carOnScreen) carOnScreen = true
            if (ownPuck && carOnScreen) carOnScreen = false
            if (!ownPuck && puckOnMap) { clearPuck(); puckOnMap = false }
            if (ownPuck) {
                // A stationary hold must not rebuild the same annotation every display frame.
                val moved = lastPuckCoord?.let { it.distanceTo(coordNow) > 0.05 } ?: true
                val turned = abs(((bearing - lastPuckBearing + 540) % 360) - 180) > 0.1
                if (!puckOnMap || moved || turned) {
                    m.setNavPuck(coordNow, bearing)
                    lastPuckCoord = coordNow
                    lastPuckBearing = bearing
                    puckOnMap = true
                }
                puckPushed = coordNow
                puckPushedBearing = bearing
            }
        } else {
            if (carOnScreen) carOnScreen = false
            // On the map, moved only now and then: each new spot makes the map fade the arrow in again.
            val now = nanoNow()
            val last = puckPushed
            val turned = abs(((bearing - puckPushedBearing + 540) % 360) - 180)
            if (last == null || now - puckPushedAt > 1_000_000_000L || last.distanceTo(coordNow) > 25 || turned > 20) {
                if (!ownPuck) (style?.getSource(PUCK) as? GeoJsonSource)?.setGeoJson(Feature.point(coordNow, mapOf("bearing" to bearing)))
                m.setNavPuck(coordNow, bearing)
                puckPushed = coordNow; puckPushedAt = now; puckPushedBearing = bearing; puckOnMap = true
            }
        }
        val northTarget = if (look == MapLook.NORTH) 1.0 else 0.0
        northBlend += (northTarget - northBlend) * (if (dt == 0.0) 1.0 else 1 - exp(-dt / 0.3))
        if (abs(northTarget - northBlend) < 0.001) northBlend = northTarget
        if (n.following) {
            // North up: the map turns to face north and the car moves up to the middle, as the road
            // ahead can be any way round. Otherwise it faces the way you go with the car low down.
            var toNorth = (-bearing) % 360
            if (toNorth > 180) toNorth -= 360 else if (toNorth < -180) toNorth += 360
            val heading = (bearing + toNorth * northBlend + 360) % 360
            var carAngle = (bearing - heading) % 360
            if (carAngle > 180) carAngle -= 360 else if (carAngle < -180) carAngle += 360
            carNorth = northBlend.toFloat()
            carTurn = carAngle.toFloat()
            carSquash = (1 - 0.36 * (shownPitch / 50.0).coerceIn(0.0, 1.0)).toFloat()
            // A pitched camera sees farther than the same zoom flat: zoom in a little to match the iPhone's distance.
            val zoom = MapCam.zoomFor(shownAcross, coordNow.lat, widthDp) + 0.35
            // The puck and the camera consume one shared, panel-aware anchor. A live panel height
            // is in this signature, so a drag changes both in the same frame; an unchanged camera
            // at a stop is not submitted again.
            val anchor = NavHudLayout.anchor(heightDp, bottomInsetDp, northBlend.toFloat(), headerHeightDp = headerHeightDp)
            val target = ReturnFlight.Sig(
                coord = coordNow, zoom = zoom, bearing = heading,
                tilt = shownPitch, topPadding = anchor.topPadding, bottomPadding = anchor.bottomPadding,
            )
            // D4: while WAITING for a fresh fix the manual/overview camera stands untouched.
            // While CHASING, each frame applies the eased signature from the displayed camera
            // toward the *current* target — a mid-flight fix or reroute retargets smoothly
            // with no second snap, and Reduce Motion settles on the first chasing frame.
            if (flight.state == ReturnFlight.State.WAITING) return
            val apply = flight.step(target, dt) ?: target
            val camera = apply.toCameraSig()
            val previous = lastCamera
            val unchanged = previous != null &&
                previous.coord.distanceTo(camera.coord) < 0.02 &&
                abs(previous.zoom - camera.zoom) < 0.0005 &&
                abs(((previous.bearing - camera.bearing + 540) % 360) - 180) < 0.05 &&
                abs(previous.tilt - camera.tilt) < 0.01 &&
                abs(previous.topPadding - camera.topPadding) < 0.05 &&
                abs(previous.bottomPadding - camera.bottomPadding) < 0.05
            if (!unchanged) {
                m.moveCamera(CameraUpdateFactory.newCameraPosition(apply.toSharedCamera()))
                lastCamera = camera
            }
        }
    }
}
