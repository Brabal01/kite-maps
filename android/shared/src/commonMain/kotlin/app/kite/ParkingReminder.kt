package app.kite

import app.kite.core.ParkingNotificationStatus
import app.kite.core.ParkingTimerState

/**
 * G11 parking-timer local notifications. iOS schedules real
 * `UNTimeIntervalNotificationTrigger`s via UserNotifications (no new entitlements
 * or capabilities); Android honestly reports DENIED (no alarm backend in this
 * build) so the in-app countdown fallback surfaces instead of failing silently.
 * Permission is requested only when the user explicitly sets a timer.
 */
expect object ParkingReminder {
    fun schedule(state: ParkingTimerState, onStatus: (ParkingNotificationStatus) -> Unit)
    fun cancel()
}
