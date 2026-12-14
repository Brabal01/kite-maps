package app.kite

import app.kite.core.CarPlayCapabilityState
import app.kite.core.WatchConnectionState
import app.kite.core.WatchGuidancePayload

/**
 * G3/G4 companion-device session (Apple Watch relay + CarPlay capability).
 *
 * iOS backs this with a real WatchConnectivity relay (no new entitlements, no new
 * targets): [watchState] reports the paired/installed/reachable truth from
 * `WCSession`, and payloads only cross when the session is activated, paired and
 * the watch app is installed. CarPlay has no Apple-approved entitlement in this
 * repository, so [carPlayState] stays honestly `MISSING_ENTITLEMENT`.
 */
expect object CompanionSession {
    val watchState: WatchConnectionState
    val carPlayState: CarPlayCapabilityState

    fun startWatch()
    fun sendWatch(payload: WatchGuidancePayload)
    fun endWatch()
    fun cleanupWatchOrphans()

    /** Invoked on the main thread whenever the relay reports a connection change. */
    fun setWatchStateListener(listener: ((WatchConnectionState) -> Unit)?)
}
