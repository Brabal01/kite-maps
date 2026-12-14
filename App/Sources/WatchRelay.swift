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
@available(iOS 16.2, *)
final class WatchRelay: NSObject, WCSessionDelegate, WatchRelayBridge {
    private let session: WCSession = .default

    override init() {
        super.init()
        session.delegate = self
    }

    func start() {
        guard WCSession.isSupported() else {
            report("unsupported")
            return
        }
        session.activate()
        report(currentStateKey())
    }

    func send(payload: WatchGuidancePayload) {
        guard canSend() else { return }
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
        guard canSend() else { return }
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
        // Cold launch: no guidance is running, so any prior context must not linger.
        end()
    }

    // MARK: - WCSessionDelegate (all required methods)

    func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {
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

    private func canSend() -> Bool {
        WCSession.isSupported()
            && session.activationState == .activated
            && session.isPaired
            && session.isWatchAppInstalled
    }

    private func currentStateKey() -> String {
        if !WCSession.isSupported() { return "unsupported" }
        if !session.isPaired { return "unpaired" }
        if !session.isWatchAppInstalled { return "watch_app_not_installed" }
        if session.isReachable { return "reachable" }
        if session.activationState == .activated { return "background_queued" }
        return "disconnected"
    }

    private func report(_ key: String) {
        WatchStateCallbacks.shared.callback?.onWatchState(key: key)
    }
}
#else
/// WatchConnectivity unavailable: honest no-op relay (state stays UNSUPPORTED in Kotlin).
@available(iOS 16.2, *)
final class WatchRelay: NSObject, WatchRelayBridge {
    func start() {}
    func send(payload: WatchGuidancePayload) {}
    func end() {}
    func cleanupOrphans() {}
}
#endif
