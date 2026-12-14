import Foundation
import KiteShared
import UserNotifications

/**
 * G11 parking-timer local notifications. Zero new entitlements/capabilities are
 * needed: UNUserNotificationCenter local notifications only. Permission is requested
 * ONLY when the user explicitly sets a timer; every completion callback is dispatched
 * onto the main queue before crossing back into Kotlin. DENIED is reported honestly
 * ("denied") so the UI shows its in-app countdown fallback.
 */
final class LocalReminder: NSObject, ParkingReminderBridge {
    private let reminderId = "kite.parking.timer"
    private let expiryId = "kite.parking.expiry"

    func schedule(state: ParkingTimerState, onStatus: @escaping (String) -> Void) {
        let center = UNUserNotificationCenter.current()
        center.requestAuthorization(options: [.alert, .sound]) { granted, _ in
            DispatchQueue.main.async {
                guard granted else {
                    onStatus("denied")
                    return
                }
                center.removePendingNotificationRequests(withIdentifiers: [self.reminderId, self.expiryId])
                let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
                let note = state.note.isEmpty ? nil : state.note
                if let leadSeconds = state.reminderTriggerSeconds(nowMillis: nowMs) {
                    self.scheduleNotification(
                        identifier: self.reminderId,
                        seconds: Double(leadSeconds),
                        title: note ?? "Kite parking timer",
                        body: "Your parking time is nearly up.",
                    )
                }
                let expirySeconds = Double(state.expiresAtMillis - nowMs) / 1000.0
                if expirySeconds > 0 {
                    self.scheduleNotification(
                        identifier: self.expiryId,
                        seconds: expirySeconds,
                        title: note ?? "Kite parking timer",
                        body: "Parking time has expired — head back to your car.",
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
