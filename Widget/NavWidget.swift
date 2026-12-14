import ActivityKit
import SwiftUI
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

private func quickLinkLabel(_ text: String, url: String) -> some View {
    Link(destination: URL(string: url) ?? URL(string: "kite://widget/home")!) {
        Text(text)
            .font(.system(size: 15, weight: .semibold))
            .frame(maxWidth: .infinity, minHeight: 44)
    }
}

struct KiteDestinationsWidget: Widget {
    let kind = "KiteDestinationsWidget"
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: QuickLaunchProvider()) { _ in
            VStack(spacing: 6) {
                quickLinkLabel("Home", url: "kite://widget/home")
                quickLinkLabel("Work", url: "kite://widget/work")
                quickLinkLabel("Find my car", url: "kite://widget/car")
                quickLinkLabel("Favorites", url: "kite://widget/favorites")
            }
            .padding(12)
        }
        .configurationDisplayName("Kite Destinations")
        .description("Quick directions home, to work, and back to your car.")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

struct KiteDeparturesWidget: Widget {
    let kind = "KiteDeparturesWidget"
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: QuickLaunchProvider()) { _ in
            VStack(spacing: 6) {
                quickLinkLabel("Nearby departures", url: "kite://widget/departures")
                quickLinkLabel("Saved favorites", url: "kite://widget/favorites")
                Text("Live times load in Kite.")
                    .font(.system(size: 12))
                    .foregroundColor(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding(12)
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
