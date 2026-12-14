import Foundation
import KiteShared
import UserNotifications

/**
 * G11 parking-timer local notifications. Zero new entitlements/capabilities are
 * needed: UNUserNotificationCenter local notifications only. Permission is requested
 * ONLY when the user explicitly sets a timer; every completion callback is dispatched
 * onto the main queue before crossing back into Kotlin. DENIED is reported honestly
 * ("denied") so the UI shows its in-app countdown fallback.
 *
 * All trigger arithmetic uses the non-nullable `reminderTriggerSecondsOrZero`
 * (Swift `Int64`): `Long?` would export as `KotlinLong?` (NSNumber) and cannot
 * convert to `Double`. Notification copy arrives localized from Kotlin core.
 */
final class LocalReminder: NSObject, ParkingReminderBridge {
    private let reminderId = "kite.parking.timer"
    private let expiryId = "kite.parking.expiry"

    func schedule(state: ParkingTimerState, title: String, leadBody: String, expiryBody: String, onStatus: @escaping (String) -> Void) {
        let center = UNUserNotificationCenter.current()
        center.requestAuthorization(options: [.alert, .sound]) { granted, _ in
            DispatchQueue.main.async {
                guard granted else {
                    onStatus("denied")
                    return
                }
                center.removePendingNotificationRequests(withIdentifiers: [self.reminderId, self.expiryId])
                let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
                let leadSeconds = state.reminderTriggerSecondsOrZero(nowMillis: nowMs)
                if leadSeconds > 0 {
                    self.scheduleNotification(
                        identifier: self.reminderId,
                        seconds: Double(leadSeconds),
                        title: title,
                        body: leadBody,
                    )
                }
                let expirySeconds = Double(state.expiresAtMillis - nowMs) / 1000.0
                if expirySeconds > 0 {
                    self.scheduleNotification(
                        identifier: self.expiryId,
                        seconds: expirySeconds,
                        title: title,
                        body: expiryBody,
                    )
                }
                onStatus("authorized")
            }
        }
    }

    func cancel() {
        UNUserNotificationCenter.current().removePendingNotificationRequests(
            withIdentifiers: [reminderId, expiryId],
        )
    }

    private func scheduleNotification(identifier: String, seconds: Double, title: String, body: String) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: max(1, seconds), repeats: false)
        let request = UNNotificationRequest(identifier: identifier, content: content, trigger: trigger)
        UNUserNotificationCenter.current().add(request, withCompletionHandler: nil)
    }
}
