package app.kite

import app.kite.core.ParkingNotificationStatus
import app.kite.core.ParkingTimerState

/**
 * Honest Android counterpart: this build has no alarm/notification backend for the
 * parking timer, so scheduling reports DENIED and the UI falls back to the in-app
 * countdown badge instead of pretending a notification exists.
 */
actual object ParkingReminder {
    actual fun schedule(state: ParkingTimerState, onStatus: (ParkingNotificationStatus) -> Unit) {
        onStatus(ParkingNotificationStatus.DENIED)
    }

    actual fun cancel() = Unit
}
