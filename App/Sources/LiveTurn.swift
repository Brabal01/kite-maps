import ActivityKit
import Foundation
import KiteShared

/**
 * The next turn on the lock screen and in the Dynamic Island.
 *
 * G1 lifecycle discipline: every start/update/end is serialized on a pending-task chain
 * behind a monotonic generation counter. A superseded operation checks the generation
 * after each await and drops out, so rapid taps, restarts and out-of-order completions
 * can never duplicate an activity or resurrect a stale one. Every request/update carries
 * a real staleDate (120s driving, 30s rerouting, 600s arrived) — never nil.
 *
 * Thread safety: the bridge is called from arbitrary threads while the serialized work
 * runs on @MainActor, so `generation`/`pendingTask` are guarded by an NSLock — every
 * cross-thread read/write goes through lock/unlock helpers (data-race-free under
 * Swift 5/6 concurrency checking).
 */
@available(iOS 16.2, *)
final class LiveTurn: NSObject, LiveTurnBridge {
    private var activity: Activity<NavActivityAttributes>?
    private let lock = NSLock()
    private var _generation: UInt64 = 0
    private var _pendingTask: Task<Void, Never>?

    private var generation: UInt64 {
        lock.lock()
        defer { lock.unlock() }
        return _generation
    }

    private func bumpGeneration() -> UInt64 {
        lock.lock()
        defer { lock.unlock() }
        _generation &+= 1
        return _generation
    }

    private func takePendingTask() -> Task<Void, Never>? {
        lock.lock()
        defer { lock.unlock() }
        return _pendingTask
    }

    private func setPendingTask(_ task: Task<Void, Never>?) {
        lock.lock()
        defer { lock.unlock() }
        _pendingTask = task
    }

    private func setActivity(_ newValue: Activity<NavActivityAttributes>?) {
        lock.lock()
        defer { lock.unlock() }
        activity = newValue
    }

    private func currentActivity() -> Activity<NavActivityAttributes>? {
        lock.lock()
        defer { lock.unlock() }
        return activity
    }

    func start(destination: String, state: TurnState) {
        let gen = bumpGeneration()
        let prior = takePendingTask()
        let task = Task { @MainActor [weak self] in
            await prior?.value
            guard let self else { return }
            // End ALL existing activities FIRST (duplicates from any previous run).
            for a in Activity<NavActivityAttributes>.activities {
                await a.end(nil, dismissalPolicy: .immediate)
            }
            guard gen == self.generation else { return }
            guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
            self.setActivity(try? Activity.request(
                attributes: NavActivityAttributes(destination: destination),
                content: ActivityContent(
                    state: Self.content(state),
                    staleDate: Date().addingTimeInterval(Self.staleInterval(state)),
                ),
            ))
        }
        setPendingTask(task)
    }

    func update(state: TurnState) {
        let gen = generation
        let prior = takePendingTask()
        let task = Task { @MainActor [weak self] in
            await prior?.value
            guard let self, gen == self.generation, let a = self.currentActivity() else { return }
            await a.update(ActivityContent(
                state: Self.content(state),
                staleDate: Date().addingTimeInterval(Self.staleInterval(state)),
            ))
        }
        setPendingTask(task)
    }

    func end() {
        let gen = bumpGeneration()
        setActivity(nil)
        let prior = takePendingTask()
        let task = Task { @MainActor [weak self] in
            await prior?.value
            guard let self else { return }
            // End EVERY activity (ours and any orphan from a previous run).
            for a in Activity<NavActivityAttributes>.activities {
                await a.end(nil, dismissalPolicy: .immediate)
            }
            if gen == self.generation {
                self.setActivity(nil)
            }
        }
        setPendingTask(task)
    }

    /// Cold-launch orphan cleanup: no drive is running yet, so nothing may linger.
    func cleanupOrphans() {
        end()
    }

    private static func staleInterval(_ s: TurnState) -> TimeInterval {
        if (s.arrived) { return 600 }
        if (s.rerouting) { return 30 }
        return 120
    }

    private static func content(_ s: TurnState) -> NavActivityAttributes.ContentState {
        NavActivityAttributes.ContentState(
            symbol: s.symbol,
            distance: s.distance,
            compactDistance: s.compactDistance.isEmpty ? s.distance : s.compactDistance,
            instruction: s.instruction,
            road: s.road,
            arrival: s.arrival,
            etaLabel: s.etaLabel.isEmpty ? s.arrival : s.etaLabel,
            arrivedShort: s.arrivedShort,
            rerouting: s.rerouting,
            arrived: s.arrived,
        )
    }
}
