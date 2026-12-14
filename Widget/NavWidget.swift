import ActivityKit
import SwiftUI
import UIKit
import WidgetKit

/** Kite's widgets: the driving Live Activity plus quick-launch Home Screen widgets. */
@main
struct KiteWidgets: WidgetBundle {
    var body: some Widget {
        NavLiveActivity()
        KiteDestinationsWidget()
        KiteDeparturesWidget()
    }
}

// MARK: - G14 Home Screen widgets (quick-launch deep links; no App Group sync)

struct KiteWidgetEntry: TimelineEntry {
    let date: Date
}

/// 15-minute floor (mirrors WidgetRefreshPolicy.MIN_REFRESH_SECONDS in core).
private let widgetRefreshInterval: TimeInterval = 900

struct QuickLaunchProvider: TimelineProvider {
    func placeholder(in context: Context) -> KiteWidgetEntry { KiteWidgetEntry(date: Date()) }
    func getSnapshot(in context: Context, completion: @escaping (KiteWidgetEntry) -> Void) {
        completion(KiteWidgetEntry(date: Date()))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<KiteWidgetEntry>) -> Void) {
        let entry = KiteWidgetEntry(date: Date())
        let timeline = Timeline(entries: [entry], policy: .after(Date().addingTimeInterval(widgetRefreshInterval)))
        completion(timeline)
    }
}

/// iOS 17+ requires containerBackground; iOS 16.2 falls back to a plain background.
private struct KiteWidgetBackground: View {
    var body: some View {
        Color(uiColor: .systemBackground)
    }
}

private extension View {
    @ViewBuilder
    func kiteWidgetBackground() -> some View {
        if #available(iOS 17.0, *) {
            self.containerBackground(for: .widget) {
                KiteWidgetBackground()
            }
        } else {
            self.background(KiteWidgetBackground())
        }
    }
}

private func quickTile(systemImage: String, label: String, urlString: String) -> some View {
    Link(destination: URL(string: urlString) ?? URL(string: "kite://widget/home")!) {
        VStack(spacing: 4) {
            Image(systemName: systemImage)
                .font(.system(size: 20, weight: .semibold))
            Text(label)
                .font(.system(size: 12, weight: .semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.7)
        }
        .frame(maxWidth: .infinity, minHeight: 52)
        .padding(.vertical, 6)
    }
}

struct KiteDestinationsWidget: Widget {
    let kind = "KiteDestinationsWidget"
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: QuickLaunchProvider()) { _ in
            DestinationsWidgetView()
                .kiteWidgetBackground()
        }
        .configurationDisplayName("Kite Destinations")
        .description("Quick directions home, to work, and back to your car.")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

private struct DestinationsWidgetView: View {
    @Environment(\.widgetFamily) private var family

    var body: some View {
        if family == .systemSmall {
            // Small widgets honor only .widgetURL (multiple Links are ignored):
            // one clean quick-launch card that fits the 158pt square.
            VStack(spacing: 6) {
                Image(systemName: "house.fill")
                    .font(.system(size: 30, weight: .semibold))
                    .foregroundColor(teal)
                Text("Kite")
                    .font(.system(size: 17, weight: .bold))
                Text("Directions")
                    .font(.system(size: 13))
                    .foregroundColor(.secondary)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .widgetURL(URL(string: "kite://widget/home"))
        } else {
            // Medium: a 2×2 grid of 52pt tiles (~128pt tall, zero clipping).
            VStack(spacing: 8) {
                HStack(spacing: 8) {
                    quickTile(systemImage: "house.fill", label: "Home", urlString: "kite://widget/home")
                    quickTile(systemImage: "briefcase.fill", label: "Work", urlString: "kite://widget/work")
                }
                HStack(spacing: 8) {
                    quickTile(systemImage: "car.fill", label: "Find my car", urlString: "kite://widget/car")
                    quickTile(systemImage: "star.fill", label: "Favorites", urlString: "kite://widget/favorites")
                }
            }
            .padding(10)
        }
    }
}

struct KiteDeparturesWidget: Widget {
    let kind = "KiteDeparturesWidget"
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: QuickLaunchProvider()) { _ in
            VStack(spacing: 8) {
                HStack(spacing: 8) {
                    quickTile(systemImage: "tram.fill", label: "Nearby departures", urlString: "kite://widget/departures")
                    quickTile(systemImage: "star.fill", label: "Saved favorites", urlString: "kite://widget/favorites")
                }
                Text("Live times load in Kite.")
                    .font(.system(size: 12))
                    .foregroundColor(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding(10)
            .kiteWidgetBackground()
        }
        .configurationDisplayName("Kite Departures")
        .description("Open Kite at nearby departures and saved favorites.")
        .supportedFamilies([.systemMedium])
    }
}

private let teal = Color(red: 0.0, green: 0.45, blue: 1.0)
private let amber = Color(red: 0.95, green: 0.65, blue: 0.1)
private let emerald = Color(red: 0.1, green: 0.8, blue: 0.45)

private func symbolTint(_ s: NavActivityAttributes.ContentState) -> Color {
    if s.arrived { return emerald }
    if s.rerouting { return amber }
    return teal
}

private func symbolName(_ s: NavActivityAttributes.ContentState) -> String {
    if s.arrived { return "checkmark.circle.fill" }
    if s.rerouting { return "arrow.triangle.2.circlepath" }
    return s.symbol
}

struct NavLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: NavActivityAttributes.self) { context in
            LockScreenTurn(state: context.state, destination: context.attributes.destination, isStale: context.isStale)
                .activityBackgroundTint(Color(red: 0.06, green: 0.09, blue: 0.16))
                .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            let s = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Image(systemName: symbolName(s))
                        .font(.system(size: 38, weight: .bold))
                        .foregroundColor(symbolTint(s))
                        .opacity(context.isStale ? 0.55 : 1.0)
                        .padding(.leading, 6)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Text(s.arrived || s.rerouting ? "" : s.distance)
                        .font(.system(size: 26, weight: .heavy))
                        .lineLimit(1)
                        .minimumScaleFactor(0.65)
                        .monospacedDigit()
                        .opacity(context.isStale ? 0.55 : 1.0)
                        .padding(.trailing, 6)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(s.instruction).font(.system(size: 20, weight: .bold)).lineLimit(1)
                        HStack(spacing: 8) {
                            if let road = s.road, !road.isEmpty {
                                Text(road)
                                    .font(.system(size: 15, weight: .medium))
                                    .lineLimit(1)
                                    .truncationMode(.tail)
                            }
                            Text(s.arrived ? context.attributes.destination : s.etaLabel)
                                .font(.system(size: 15, weight: .medium))
                                .layoutPriority(1)
                                .monospacedDigit()
                                .lineLimit(1)
                        }
                        .foregroundColor(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .opacity(context.isStale ? 0.55 : 1.0)
                    .padding(.horizontal, 6)
                }
            } compactLeading: {
                Image(systemName: symbolName(s)).font(.system(size: 16, weight: .bold)).foregroundColor(symbolTint(s))
                    .opacity(context.isStale ? 0.55 : 1.0)
            } compactTrailing: {
                Text(s.rerouting ? "…" : (s.arrived ? s.arrivedShort : s.compactDistance))
                    .font(.system(size: 15, weight: .bold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                    .monospacedDigit()
                    .opacity(context.isStale ? 0.55 : 1.0)
            } minimal: {
                Image(systemName: symbolName(s)).font(.system(size: 15, weight: .bold)).foregroundColor(symbolTint(s))
                    .opacity(context.isStale ? 0.55 : 1.0)
            }
        }
    }
}

/** Big arrow, distance and turn, then the road and when you'll arrive: readable at a glance in a holder. */
struct LockScreenTurn: View {
    let state: NavActivityAttributes.ContentState
    let destination: String
    var isStale: Bool = false

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: symbolName(state))
                .font(.system(size: 40, weight: .bold))
                .foregroundColor(.white)
                .frame(width: 64, height: 64)
                .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(symbolTint(state)))
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    if !state.arrived {
                        Text(state.distance)
                            .font(.system(size: 26, weight: .heavy))
                            .layoutPriority(1)
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                            .monospacedDigit()
                    }
                    Text(state.instruction).font(.system(size: 20, weight: .bold)).lineLimit(1)
                }
                HStack(spacing: 8) {
                    if let road = state.road, !road.isEmpty {
                        Text(road)
                            .font(.system(size: 15, weight: .medium))
                            .lineLimit(1)
                            .truncationMode(.tail)
                    }
                    Text(state.arrived ? destination : state.etaLabel)
                        .font(.system(size: 15, weight: .medium))
                        .layoutPriority(1)
                        .monospacedDigit()
                        .lineLimit(1)
                }
                .foregroundColor(.white.opacity(0.75))
            }
            .foregroundColor(.white)
            Spacer(minLength: 0)
        }
        .padding(16)
        // Stale guidance dims instead of pretending to be live.
        .opacity(isStale ? 0.55 : 1.0)
    }
}
