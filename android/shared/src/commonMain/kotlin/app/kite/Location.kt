package app.kite

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.core.DeviceHeading
import app.kite.core.GpsRejectReason
import app.kite.core.GpsSample
import app.kite.core.GpsStatusRules
import app.kite.core.HeadingSmoother
import app.kite.core.LatLng
import app.kite.core.LocationIntake
import app.kite.core.PerformanceProfiler
import kotlin.math.abs

/** A GPS fix as the app uses it. */
data class Fix(
    val lat: Double, val lng: Double,
    val accuracy: Double, val speed: Double, val course: Double, val altitude: Double, val timeMillis: Long,
    /**
     * When the fix was taken by the phone's own running timer (not its clock), for how old it is:
     * a clock a few seconds out showed "GPS lost" with GPS working.
     */
    val elapsedMs: Long = elapsedRealtime(),
    /**
     * True only when a live provider callback delivered a measurement taken just now. A cold-start
     * cache, or Core Location replaying its cached `CLLocation` through the delegate, stays false:
     * the UI must not call that a live position merely because the stream is running.
     */
    val fromGps: Boolean = false,
) {
    /** How old the fix is, in milliseconds. */
    val ageMs get() = elapsedRealtime() - elapsedMs
    val coord get() = LatLng(lat, lng)
    /** Meters per second; negative when unknown. */
    val speedKnown get() = speed >= 0
    val courseKnown get() = course >= 0
}

/** What the phone says about Kite's location access. */
data class LocationAccess(val authorized: Boolean, val reducedAccuracy: Boolean, val systemOff: Boolean)

/** A fix Kite may plan a trip from: real coordinates, fresh enough, not a wild accuracy guess. */
val Fix.usableForRoute: Boolean
    get() = lat.isFinite() && lng.isFinite() &&
        !(abs(lat) < 1e-7 && abs(lng) < 1e-7) &&
        ageMs in 0..120_000 && accuracy.isFinite() && accuracy in 0.0..200.0

/**
 * A fix current enough to be the start of a new route. A cold-start or last-known cache may be
 * shown on the map, but it must not silently become the origin of a route planned from somewhere
 * the user has already left.
 */
val Fix.freshForRoute: Boolean
    get() = usableForRoute && ageMs in 0..30_000 && accuracy in 0.0..100.0

/**
 * The phone's own GPS (Android's LocationManager, Apple's Core Location), with no Google Play
 * Services. Kite's rules about which fixes to use are in [LocationService], the same on both.
 */
expect object GpsHardware {
    /** The current permission and the phone's Location switch; [onChange] is called when either flips. */
    fun access(onChange: () -> Unit): LocationAccess
    /** Asks the phone for Kite's location permission (and notifications on Android). */
    fun ask()
    /** Starts fixes every [intervalMs] (0 = as fast as the GPS gives them), replacing any earlier request. */
    fun request(intervalMs: Long, navigating: Boolean, onFix: (Fix, fromGps: Boolean) -> Unit)
    fun removeUpdates()
    /** Compass heading in degrees and its stated accuracy; null while unavailable. */
    fun startHeading(onHeading: (degrees: Double, accuracyDegrees: Double) -> Unit)
    fun stopHeading()
    /** The newest position the phone already knows, if any. */
    fun lastKnown(): Fix?
    /** Kite's page in the phone's Settings, where location can be turned back on. */
    fun openSettings()
}

/**
 * GPS for search bias and navigation. The map draws the dot from this too.
 */
object LocationService {
    /**
     * The newest raw platform (Core Location) fix, even when the acceptance filter rejects it.
     * Diagnostic/state input only: the map, routing and the navigation puck use [last].
     */
    var coreLocationLast by mutableStateOf<Fix?>(null); private set
    /** The accepted session fix all consumers use. */
    var last by mutableStateOf<Fix?>(null); private set
    /** Why the newest candidate did not become [last]; no personal coordinates. */
    var lastRejection by mutableStateOf<GpsRejectReason?>(null); private set
    /** Smoothed compass heading for the browse cone. GPS course stays separate on the fix. */
    var heading by mutableStateOf<DeviceHeading?>(null); private set
    private val headingSmoother = HeadingSmoother()
    private val headingUpdate: (Double, Double) -> Unit = { degrees, accuracy ->
        heading = headingSmoother.push(degrees, accuracy, elapsedRealtime())
    }
    var authorized by mutableStateOf(false); private set
    var denied by mutableStateOf(false)
    /** The phone's own Location switch is off (Kite's permission can still be on). */
    var systemOff by mutableStateOf(false); private set
    var reducedAccuracy by mutableStateOf(false); private set
    /** The last hardware failure (e.g. Core Location refused), cleared by the next usable fix. */
    var hardwareError by mutableStateOf<String?>(null); private set
    var onUpdate: ((Fix) -> Unit)? = null

    private var started = false
    private var navigating = false
    /** One acceptance chain for cold-start cache and live fixes; every accepted fix is published. */
    private val intake = LocationIntake<Fix>(
        sampleOf = { GpsSample(it.lat, it.lng, it.accuracy, it.elapsedMs) },
        nowElapsedMs = { elapsedRealtime() },
    )

    /** Test drives: fixes come from a made-up drive, not the GPS. */
    var simulating = false

    fun inject(f: Fix) {
        // A test drive is a live, current observation, not a cached seed.
        val live = f.copy(fromGps = true)
        intake.adopt(live)
        coreLocationLast = live
        lastRejection = null
        last = live
        onUpdate?.invoke(live)
    }

    /** A platform GPS failure: remember it for the next concrete status, never pretend it is a position. */
    fun hardwareFailed(message: String) {
        hardwareError = message
    }

    private fun handle(f: Fix, fromGps: Boolean) {
        PerformanceProfiler.recordGpsReceived()
        if (simulating) return
        val age = elapsedRealtime() - f.elapsedMs
        // The delegate can replay Core Location's cached measurement after startUpdatingLocation().
        // Fresh provenance needs a measurement taken just now, not merely a callback arriving.
        val candidate = f.copy(fromGps = GpsStatusRules.liveProvenance(f.fromGps, age))
        // Keep the newest raw platform fix for diagnosis, even when the acceptance rule rejects it.
        val previousCore = coreLocationLast
        if (previousCore == null || candidate.elapsedMs >= previousCore.elapsedMs) coreLocationLast = candidate
        if (age > 120_000) {
            intake.rejected(GpsRejectReason.TOO_OLD)
            lastRejection = GpsRejectReason.TOO_OLD
            debugRejection(GpsRejectReason.TOO_OLD, age, f.accuracy)
            return
        }
        val accepted = intake.offer(candidate, fromGps)
        lastRejection = intake.lastRejection
        if (accepted == null) {
            intake.lastRejection?.let { debugRejection(it, age, f.accuracy) }
            return
        }
        hardwareError = null
        last = accepted
        onUpdate?.invoke(accepted)
    }

    /** Degraded-state evidence only: age, accuracy and reason; never a coordinate. */
    private fun debugRejection(reason: GpsRejectReason, ageMs: Long, accuracy: Double) {
        if (isDebugBuild) {
            klog("KiteGps", "rejected reason=${reason.name} age=${ageMs / 1000}s acc=${accuracy.toInt()}m")
        }
    }

    fun refreshPermission() {
        val a = GpsHardware.access { refreshPermission() }
        authorized = a.authorized
        reducedAccuracy = a.reducedAccuracy
        val wasOff = systemOff
        systemOff = a.systemOff
        // Switched back on while Kite was away: ask every provider again.
        if (wasOff && !systemOff && started) request()
        if (authorized) denied = false
        // Only while Kite is on screen or driving: the Location switch flipped with Kite in the
        // background mustn't turn GPS back on. A foreground/re-entered shell asks again even if
        // the started flag survived a drive, so iOS cannot leave us with a silent stopped stream.
        if (authorized && (visible || navigating)) {
            if (!started) start() else request()
            // Foregrounding mid-walk must keep the compass alive, not just foreground browse.
            if (visible && (!navigating || walkingNav)) GpsHardware.startHeading(headingUpdate)
        }
    }

    /** Asks for location access (once the welcome screens are done). */
    fun ask() = GpsHardware.ask()

    /** Kite is on screen (set by each phone's shell). */
    var visible = false

    private fun request() = GpsHardware.request(if (navigating) 0 else 1000, navigating) { f, gps -> handle(f, gps) }

    fun start() {
        if (!authorized) return
        if (started) return
        started = true
        request()
        GpsHardware.startHeading(headingUpdate)
        // At most 2 minutes old: an older one is somewhere already left. A cached fix is still a
        // real fix: publish it through the same path as a live one, or "waiting for location"
        // stays stuck and the first camera/plan never sees it.
        val best = GpsHardware.lastKnown()
        coreLocationLast = best
        val seeded = intake.seedKnown(best)
        lastRejection = intake.lastRejection
        if (seeded != null) {
            hardwareError = null
            last = seeded
            onUpdate?.invoke(seeded)
        } else {
            val reason = intake.lastRejection
            if (best != null && reason != null) debugRejection(reason, best.ageMs, best.accuracy)
        }
    }

    /**
     * "Moje poloha" after a stale cache, a background pause or a fallen-behind provider: keep the
     * last known position on screen, but ask the phone for a new measurement now instead of
     * trusting the started flag. The existing intake still rejects an impossible/old sample.
     */
    fun requestFresh() {
        if (!authorized) {
            ask()
            return
        }
        if (!visible && !navigating) return
        if (!started) {
            start()
            return
        }
        request()
    }

    /** Whether the live navigation session is a walk (compass stream stays running). */
    private var walkingNav = false

    /** Full-rate GPS for a drive (it keeps running with the screen off). */
    fun setNavigating(on: Boolean, walking: Boolean = false) {
        val wasNavigating = navigating
        val wasWalking = walkingNav
        navigating = on
        walkingNav = on && walking
        // Only re-ask the providers when the session actually starts/stops: a mode flip
        // mid-session (D9 Drive -> Walk) toggles the heading stream without a GPS restart.
        if (started && wasNavigating != on) request()
        if (on && walkingNav) {
            // D12: walking guidance needs live compass readings (arrow orientation while
            // stationary); keep the heading stream running for the whole walk.
            if (!wasWalking) GpsHardware.startHeading(headingUpdate)
        } else if (on) {
            if (!wasNavigating || wasWalking) {
                GpsHardware.stopHeading()
                heading = null
                headingSmoother.reset()
            }
        } else if (started) {
            if (visible) GpsHardware.startHeading(headingUpdate)
        }
    }

    fun stop() {
        if (navigating) return
        started = false
        GpsHardware.removeUpdates()
        GpsHardware.stopHeading()
        intake.clear()
        heading = null
        headingSmoother.reset()
        // Back later, perhaps somewhere else: the last fix isn't where the phone is any more.
        last = null
        coreLocationLast = null
        lastRejection = null
    }

    fun openSettings() = GpsHardware.openSettings()
}

/** Whether the phone has an internet connection, so a failed search or route can say why. */
object Connectivity {
    var online by mutableStateOf(true)
        internal set

    fun start() = NetworkWatch.start { v -> online = v }

    /** "No internet connection." when offline, else [fallback]. */
    fun explain(fallback: String) = if (online) fallback else "No internet connection. Check your signal and try again."
}

/** Tells [Connectivity] when the phone goes on or offline (always on the main thread). */
expect object NetworkWatch {
    fun start(onChange: (Boolean) -> Unit)
}
