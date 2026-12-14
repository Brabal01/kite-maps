import ActivityKit
import Foundation

/**
 * The next turn on the lock screen and in the Dynamic Island while a drive is on (GitHub idea, 0.7.17).
 * Shared by Kite and its widget: Kite fills it in, the widget draws it.
 */
@available(iOS 16.1, *)
struct NavActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        /** The SF Symbol for the turn ("arrow.turn.up.left"). */
        var symbol: String
        /** "300 yds", already in the person's units. */
        var distance: String
        /** Compact Dynamic Island form ("300yds"); never wraps. */
        var compactDistance: String
        /** "Turn left", "2nd exit" (localized by the shared app). */
        var instruction: String
        /** The road you turn onto, when known. */
        var road: String?
        /** "8:14 am", when you'll get there. */
        var arrival: String
        /** Localized "Arrive 8:14 am" / "Příjezd 8:14" — never hardcoded English here. */
        var etaLabel: String
        /** Localized short arrival word for the Island trailing slot ("Here" / "Cíl"). */
        var arrivedShort: String
        var rerouting: Bool
        var arrived: Bool
    }

    var destination: String
}
