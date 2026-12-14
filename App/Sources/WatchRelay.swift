import Foundation
import KiteShared

#if canImport(WatchConnectivity)
import WatchConnectivity

/**
 * G3 phone-side WatchConnectivity relay. No new entitlements and no new targets:
 * this file only compiles the real WCSession phone side when WatchConnectivity is
 * importable, and reports the true paired/installed/reachable state back to Kotlin.
 * Payloads cross only when the session is activated, paired, and the watch app is
 * installed; ending guidance pushes an explicit inactive context.
 */
final class WatchRelay: NSObject, WCSessionDelegate, WatchRelayBridge {
    // Optional: WCSession.default must NEVER be touched on unsupported devices
    // (e.g. iPad asserts/crashes) - only created when actually supported.
    private var session: WCSession?
    /// Cold-start orphan cleanup requested before WCSession finished activating.
    private var pendingOrphanCleanup = false

    override init() {
        super.init()
        if WCSession.isSupported() {
            let shared = WCSession.default
            shared.delegate = self
            session = shared
        }
    }

    func start() {
        guard let session else {
            report("unsupported")
            return
        }
        session.activate()
        report(currentStateKey())
    }

    func send(payload: WatchGuidancePayload) {
        // A fresh live guidance payload supersedes any queued cold-launch orphan cleanup.
        pendingOrphanCleanup = false
        guard let session, canSend(session) else { return }
        let context: [String: Any] = [
            "active": payload.active,
            "destination": payload.destination,
            "symbol": payload.symbol,
            "distance": payload.distance,
            "instruction": payload.instruction,
            "road": payload.road ?? "",
            "arrival": payload.arrival,
            "etaLabel": payload.etaLabel,
            "rerouting": payload.rerouting,
            "arrived": payload.arrived,
            "hapticCue": payload.hapticCue.key,
            "generation": payload.generation,
        ]
        try? session.updateApplicationContext(context)
        if session.isReachable {
            session.sendMessage(context, replyHandler: nil, errorHandler: nil)
        }
    }

    func end() {
        guard let session, canSend(session) else { return }
        let ended: [String: Any] = [
            "active": false,
            "destination": "",
            "symbol": "",
            "distance": "",
            "instruction": "",
            "road": "",
            "arrival": "",
            "etaLabel": "",
            "rerouting": false,
            "arrived": false,
            "hapticCue": "guidance_ended",
            "generation": Int64(0),
        ]
        try? session.updateApplicationContext(ended)
        if session.isReachable {
            session.sendMessage(ended, replyHandler: nil, errorHandler: nil)
        }
    }

    func cleanupOrphans() {
        // Cold launch: no guidance is running, so any prior context must not linger. Before
        // activation updateApplicationContext is ignored by WatchConnectivity, so defer the
        // cleanup until activationDidComplete instead of silently losing it.
        guard let session else { return }
        if session.activationState == .activated {
            pendingOrphanCleanup = false
            end()
        } else {
            pendingOrphanCleanup = true
        }
    }

    // MARK: - WCSessionDelegate (all required methods)

    func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {
        if pendingOrphanCleanup && activationState == .activated {
            pendingOrphanCleanup = false
            end()
        }
        report(currentStateKey())
    }

    func sessionDidBecomeInactive(_ session: WCSession) {
        report("disconnected")
    }

    func sessionDidDeactivate(_ session: WCSession) {
        session.activate()
    }

    func sessionReachabilityDidChange(_ session: WCSession) {
        report(currentStateKey())
    }

    func sessionWatchStateDidChange(_ session: WCSession) {
        report(currentStateKey())
    }

    // MARK: - Helpers

    private func canSend(_ session: WCSession) -> Bool {
        session.activationState == .activated
            && session.isPaired
            && session.isWatchAppInstalled
    }

    private func currentStateKey() -> String {
        guard let session else { return "unsupported" }
        if !session.isPaired { return "unpaired" }
        if !session.isWatchAppInstalled { return "watch_app_not_installed" }
        if session.isReachable { return "reachable" }
        if session.activationState == .activated { return "background_queued" }
        return "disconnected"
    }

    private func report(_ key: String) {
        // Delegate callbacks arrive on a background queue; Compose state mutates on main.
        DispatchQueue.main.async {
            WatchStateCallbacks.shared.callback?.onWatchState(key: key)
        }
    }
}
#else
/// WatchConnectivity unavailable: honest no-op relay (state stays UNSUPPORTED in Kotlin).
final class WatchRelay: NSObject, WatchRelayBridge {
    func start() {}
    func send(payload: WatchGuidancePayload) {}
    func end() {}
    func cleanupOrphans() {}
}
#endif
