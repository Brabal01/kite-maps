package app.kite

import app.kite.core.ParkingNotificationStatus
import app.kite.core.ParkingTimerState

/**
 * The Swift UserNotifications relay (LocalReminder.swift), registered by the iPhone
 * app at launch. Status crosses as a plain string ("authorized"/"denied"/"unknown")
 * so no enum interop is needed; callbacks arrive on the main queue from Swift.
 */
interface ParkingReminderBridge {
    fun schedule(
        state: ParkingTimerState,
        title: String,
        leadBody: String,
        expiryBody: String,
        onStatus: (String) -> Unit,
    )

    fun cancel()
}

object ParkingReminders {
    /** Set by the iPhone app's Swift side at launch. */
    var bridge: ParkingReminderBridge? = null
}

actual object ParkingReminder {
    actual fun schedule(state: ParkingTimerState, onStatus: (ParkingNotificationStatus) -> Unit) {
        val bridge = ParkingReminders.bridge
        if (bridge == null) {
            onStatus(ParkingNotificationStatus.UNKNOWN)
            return
        }
        val (title, leadBody, expiryBody) = app.kite.core.ParkingTimerPolicy.notificationCopy(
            state.note, AppSettings.appLanguage == app.kite.core.AppLanguage.CS,
        )
        bridge.schedule(state, title, leadBody, expiryBody) { key ->
            onStatus(
                when (key) {
                    "authorized" -> ParkingNotificationStatus.AUTHORIZED
                    "denied" -> ParkingNotificationStatus.DENIED
                    else -> ParkingNotificationStatus.UNKNOWN
                },
            )
        }
    }

    actual fun cancel() {
        ParkingReminders.bridge?.cancel()
    }
}
