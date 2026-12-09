package app.kite

import kotlinx.cinterop.*
import platform.CoreLocation.*
import platform.Foundation.*
import platform.Network.*
import platform.UIKit.*
import platform.darwin.*

actual object GpsHardware {
    private val manager = CLLocationManager()
    private var onFix: ((Fix, Boolean) -> Unit)? = null
    private var onHeading: ((Double, Double) -> Unit)? = null
    private var onChange: (() -> Unit)? = null

    private val delegate = object : NSObject(), CLLocationManagerDelegateProtocol {
        override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
            // Core Location may deliver a batch (cold start, wake from standby). Measurements carry
            // their own timestamps: apply oldest first so the newest remains the session's last fix.
            val batch = didUpdateLocations.mapNotNull { it as? CLLocation }.sortedBy { it.timestamp.timeIntervalSince1970 }
            for (loc in batch) {
                if (loc.horizontalAccuracy < 0) continue
                if (!CLLocationCoordinate2DIsValid(loc.coordinate)) continue
                onFix?.invoke(fix(loc), loc.horizontalAccuracy <= 100)
            }
        }

        override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) { onChange?.invoke() }

        override fun locationManager(manager: CLLocationManager, didUpdateHeading: CLHeading) {
            // True north when the phone knows the declination; magnetic is an honest fallback.
            val degrees = if (didUpdateHeading.trueHeading >= 0.0) didUpdateHeading.trueHeading else didUpdateHeading.magneticHeading
            onHeading?.invoke(degrees, didUpdateHeading.headingAccuracy)
        }

        override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
            // Never leave a silent gap: the UI can say the GPS failed and offer a real retry.
            LocationService.hardwareFailed("Location is unavailable right now. Check that Location Services are on, then try again.")
        }
    }

    init {
        manager.delegate = delegate
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.activityType = CLActivityTypeOtherNavigation
        manager.pausesLocationUpdatesAutomatically = false
    }

    private fun fix(loc: CLLocation): Fix {
        // The fix's age by the clock, turned into the phone's running timer. A timestamp slightly
        // in the future (clock skew) means "now", never a negative age that looks infinitely old.
        val ageMs = maxOf(0L, (-loc.timestamp.timeIntervalSinceNow * 1000).toLong())
        val speed = if (loc.speed >= 0) loc.speed else -1.0
        // A heading the phone itself rates as rough (45° or worse) isn't used: it can look like driving the wrong way.
        val course = if (loc.course >= 0 && loc.speed > 0.5 && (loc.courseAccuracy < 0 || loc.courseAccuracy < 45)) loc.course else -1.0
        return Fix(loc.coordinate.useContents { latitude }, loc.coordinate.useContents { longitude }, loc.horizontalAccuracy,
            speed, course, loc.altitude, (loc.timestamp.timeIntervalSince1970 * 1000).toLong(), elapsedRealtime() - ageMs,
            fromGps = true)
    }

    actual fun access(onChange: () -> Unit): LocationAccess {
        this.onChange = onChange
        val s = manager.authorizationStatus
        val ok = s == kCLAuthorizationStatusAuthorizedWhenInUse || s == kCLAuthorizationStatusAuthorizedAlways
        // Refused: Kite shows its "Location is off · Turn on" card, as on Android.
        if (s == kCLAuthorizationStatusDenied || s == kCLAuthorizationStatusRestricted) LocationService.denied = true
        val reduced = ok && manager.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationReducedAccuracy
        return LocationAccess(ok, reduced, !CLLocationManager.locationServicesEnabled())
    }

    actual fun ask() {
        if (manager.authorizationStatus == kCLAuthorizationStatusNotDetermined) manager.requestWhenInUseAuthorization()
    }

    actual fun request(intervalMs: Long, navigating: Boolean, onFix: (Fix, Boolean) -> Unit) {
        this.onFix = onFix
        // Browsing is walking/other navigation, not a car: automotive filtering can suppress a
        // usable city fix or over-smooth a pedestrian. Navigation switches it back to driving.
        manager.activityType = if (navigating) CLActivityTypeAutomotiveNavigation else CLActivityTypeOtherNavigation
        // Browsing used to filter at 1 m. A phone standing still then produced no callback for
        // minutes, so the last live fix aged past the staleness rule and the UI called a current
        // stationary position "last known". Android already uses minDistance 0; report every
        // solution here too so age means "the stream stopped", not "the user stopped walking".
        manager.distanceFilter = kCLDistanceFilterNone
        // A drive keeps going with the screen off, like on Android with its drive notification.
        manager.allowsBackgroundLocationUpdates = navigating
        manager.showsBackgroundLocationIndicator = navigating
        // A repeated start without a stop sends no new initial event. Stopping first makes both a
        // foreground re-entry and "Moje poloha" request a concrete fresh measurement, while the
        // next start keeps continuous updates running.
        manager.stopUpdatingLocation()
        manager.startUpdatingLocation()
    }

    actual fun removeUpdates() { manager.stopUpdatingLocation() }

    actual fun startHeading(onHeading: (degrees: Double, accuracyDegrees: Double) -> Unit) {
        this.onHeading = onHeading
        manager.headingFilter = 1.0
        manager.startUpdatingHeading()
    }

    actual fun stopHeading() {
        onHeading = null
        manager.stopUpdatingHeading()
    }

    // The phone's cached position is not a fresh live call; the acceptance/status layer must see it as cached.
    actual fun lastKnown(): Fix? = manager.location?.let { fix(it).copy(fromGps = false) }

    actual fun openSettings() {
        NSURL.URLWithString(UIApplicationOpenSettingsURLString)?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) }
    }
}

actual object NetworkWatch {
    private var monitor: nw_path_monitor_t = null

    actual fun start(onChange: (Boolean) -> Unit) {
        if (monitor != null) return
        val m = nw_path_monitor_create()
        monitor = m
        nw_path_monitor_set_update_handler(m) { path ->
            val ok = nw_path_get_status(path) == nw_path_status_satisfied
            dispatch_async(dispatch_get_main_queue()) { onChange(ok) }
        }
        nw_path_monitor_set_queue(m, dispatch_get_main_queue())
        nw_path_monitor_start(m)
    }
}
