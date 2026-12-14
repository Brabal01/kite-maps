package app.kite.core

/** I2: how much non-essential work the current app state may start. */
enum class WorkState { ACTIVE_GUIDANCE, FOREGROUND_BROWSE, OFFSCREEN_OR_BACKGROUND }

enum class PollKind { TRANSIT, WEATHER, EV, CAMERAS }

data class WorkBudget(
    val state: WorkState,
    val gpsMinIntervalMs: Long,
    val transitRefreshMs: Long,
    val weatherRefreshMs: Long,
    val evRefreshMs: Long,
    val cameraRefreshMs: Long,
    val allowNonEssentialPolling: Boolean,
) {
    fun allows(kind: PollKind): Boolean = when (kind) {
        PollKind.TRANSIT -> allowNonEssentialPolling
        PollKind.WEATHER -> allowNonEssentialPolling
        PollKind.EV -> allowNonEssentialPolling
        PollKind.CAMERAS -> allowNonEssentialPolling
    }
}

object WorkBudgetPolicy {
    fun forState(state: WorkState): WorkBudget = when (state) {
        WorkState.ACTIVE_GUIDANCE -> WorkBudget(
            state = state,
            gpsMinIntervalMs = 0L,
            transitRefreshMs = 20_000L,
            weatherRefreshMs = 300_000L,
            evRefreshMs = 60_000L,
            cameraRefreshMs = 15_000L,
            allowNonEssentialPolling = true,
        )
        WorkState.FOREGROUND_BROWSE -> WorkBudget(
            state = state,
            gpsMinIntervalMs = 1_000L,
            transitRefreshMs = 20_000L,
            weatherRefreshMs = 300_000L,
            evRefreshMs = 60_000L,
            cameraRefreshMs = 30_000L,
            allowNonEssentialPolling = true,
        )
        WorkState.OFFSCREEN_OR_BACKGROUND -> WorkBudget(
            state = state,
            gpsMinIntervalMs = 0L,
            transitRefreshMs = Long.MAX_VALUE,
            weatherRefreshMs = Long.MAX_VALUE,
            evRefreshMs = Long.MAX_VALUE,
            cameraRefreshMs = Long.MAX_VALUE,
            allowNonEssentialPolling = false,
        )
    }

    /** Active guidance keeps unthrottled GPS; only an offscreen app pauses non-essential polls. */
    fun gpsIntervalMs(state: WorkState, navigating: Boolean): Long =
        if (navigating) 0L else forState(state).gpsMinIntervalMs
}

/**
 * I2: keyed in-flight coalescing. The first caller owns the request; duplicates are counted and
 * dropped until [finish] (which must run in a finally block).
 */
class InFlightDeduplicator {
    private val lock = KLock()
    private val inFlight = mutableSetOf<String>()

    fun tryStart(key: String): Boolean = lock.locked {
        if (!inFlight.add(key)) {
            PerformanceProfiler.recordNetworkDeduplicated()
            false
        } else {
            PerformanceProfiler.recordNetworkIssued()
            true
        }
    }

    fun finish(key: String) = lock.locked { inFlight.remove(key) }
    fun isInFlight(key: String): Boolean = lock.locked { key in inFlight }
    fun clear() = lock.locked { inFlight.clear() }
    fun activeCount(): Int = lock.locked { inFlight.size }
}
