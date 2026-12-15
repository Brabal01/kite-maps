import KiteShared
import SwiftUI
import UIKit

/**
 * The iPhone shell. Everything on screen is Kite's shared app (the same code as on Android, in
 * android/shared); this only shows it, tells it when Kite comes and goes, and starts the lock
 * screen's next turn, which only Swift may do.
 */
@main
struct KiteApp: App {
    @Environment(\.scenePhase) private var phase

    init() {
        AppleMaps.shared.bridge = AppleMapHostBridge()
        AppleDirections.shared.bridge = AppleDirectionsHost()
        if #available(iOS 16.2, *) {
            let liveTurn = LiveTurn()
            LiveTurns.shared.bridge = liveTurn
            // G1: a Live Activity left by a crash/force-quit is an orphan — clean it now.
            liveTurn.cleanupOrphans()
        }
        // G3: register the WatchConnectivity relay (phone side only, no new targets).
        // WatchConnectivity is available well below the Live Activity gate, and the
        // relay itself no-ops honestly on unsupported devices (iPad-safe).
        let watchRelay = WatchRelay()
        WatchRelays.shared.bridge = watchRelay
        watchRelay.cleanupOrphans()
        // G11: parking-timer local notifications (permission requested only on demand).
        ParkingReminders.shared.bridge = LocalReminder()
        // V2 A1: on-device AI host (llama.cpp + Foundation Models). Registration alone
        // downloads nothing and loads no model; both happen only on explicit user action.
        KiteAiNativeBridges.shared.bridge = LocalAiHostBridge()
        // Stage I CP2: fuel-provider keys (MapaPump/HERE/TomTom) live only in the Keychain.
        // Registration alone reads and writes nothing; keys exist only after user setup.
        FuelNativeCredentialBridges.shared.store = FuelKeychainBridge()
    }

    var body: some Scene {
        WindowGroup {
            SharedApp()
                .ignoresSafeArea()
                .onOpenURL { url in MainViewControllerKt.kiteOpenLink(text: url.absoluteString) }
        }
        .onChange(of: phase) { p in
            switch p {
            case .active: MainViewControllerKt.kiteForeground()
            case .background:
                MainViewControllerKt.kiteBackground()
                // V2 A1: release model/context memory while backgrounded when safe.
                KiteAiNativeBridges.shared.bridge?.onBackground()
            default: break
            }
        }
    }
}

/** The shared app's screen. */
private struct SharedApp: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController { MainViewControllerKt.MainViewController() }
    func updateUIViewController(_ vc: UIViewController, context: Context) {}
}
