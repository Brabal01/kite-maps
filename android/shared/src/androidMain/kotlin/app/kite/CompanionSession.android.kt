package app.kite

import app.kite.core.CarPlayCapabilityState
import app.kite.core.WatchConnectionState
import app.kite.core.WatchGuidancePayload

/**
 * Android has no WatchConnectivity/CarPlay surface: both companions honestly report
 * their absent prerequisites and every relay call is a no-op (phone guidance is
 * never affected).
 */
actual object CompanionSession {
    actual val watchState: WatchConnectionState = WatchConnectionState.UNSUPPORTED
    actual val carPlayState: CarPlayCapabilityState = CarPlayCapabilityState.MISSING_ENTITLEMENT

    actual fun startWatch() = Unit
    actual fun sendWatch(payload: WatchGuidancePayload) = Unit
    actual fun endWatch() = Unit
    actual fun cleanupWatchOrphans() = Unit
    actual fun setWatchStateListener(listener: ((WatchConnectionState) -> Unit)?) = Unit
}
