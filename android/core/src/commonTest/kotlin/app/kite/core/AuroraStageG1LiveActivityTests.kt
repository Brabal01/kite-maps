package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage G-1 (G1–G2) pure-core proof: Live Activity push policy (first/reroute/maneuver/
 * arrival immediate, steady ticks throttled at 2s, identical payloads skipped), compact
 * distance formatting, EN/CZ labels, and the single-session lifecycle state machine.
 */
class AuroraStageG1LiveActivityTests {

    private fun payload(
        distance: String = "300 m",
        symbol: String = "arrow.turn.up.left",
        instruction: String = "Turn left",
        road: String? = "Main Street",
        arrival: String = "14:22",
        czech: Boolean = false,
        rerouting: Boolean = false,
        arrived: Boolean = false,
        routeRevision: Long = 1L,
    ) = LiveActivityPolicy.payload(
        symbol = symbol, distance = distance, instruction = instruction, road = road,
        arrival = arrival, czech = czech, rerouting = rerouting, arrived = arrived,
        routeRevision = routeRevision,
    )

    @Test
    fun firstStatePushesImmediately() {
        assertTrue(LiveActivityPolicy.shouldPush(null, payload(), elapsedMs = 0L))
    }

    @Test
    fun steadyDistanceTicksThrottleToTwoSeconds() {
        val first = payload(distance = "300 m")
        val nearer = payload(distance = "250 m")
        assertFalse(LiveActivityPolicy.shouldPush(first, nearer, elapsedMs = 0L))
        assertFalse(LiveActivityPolicy.shouldPush(first, nearer, elapsedMs = 1_999L))
        assertTrue(LiveActivityPolicy.shouldPush(first, nearer, elapsedMs = 2_000L))
        assertTrue(LiveActivityPolicy.shouldPush(first, nearer, elapsedMs = 5_000L))
        // An ETA-only change on the same maneuver throttles the same way.
        val laterEta = payload(arrival = "14:25")
        assertFalse(LiveActivityPolicy.shouldPush(first, laterEta, elapsedMs = 1_000L))
        assertTrue(LiveActivityPolicy.shouldPush(first, laterEta, elapsedMs = 2_000L))
    }

    @Test
    fun reroutePushesImmediatelyByToggleAndByRevision() {
        val cruising = payload()
        // Rerouting toggle on.
        assertTrue(LiveActivityPolicy.shouldPush(cruising, payload(rerouting = true), elapsedMs = 0L))
        // Rerouting clears again.
        val rerouting = payload(rerouting = true)
        assertTrue(LiveActivityPolicy.shouldPush(rerouting, payload(rerouting = false), elapsedMs = 0L))
        // Route revision change (adopted reroute) with everything else identical.
        assertTrue(LiveActivityPolicy.shouldPush(cruising, payload(routeRevision = 2L), elapsedMs = 0L))
    }

    @Test
    fun maneuverSymbolInstructionAndRoadChangesPushImmediately() {
        val base = payload()
        assertTrue(LiveActivityPolicy.shouldPush(base, payload(symbol = "arrow.turn.up.right"), 0L))
        assertTrue(LiveActivityPolicy.shouldPush(base, payload(instruction = "Turn right"), 0L))
        assertTrue(LiveActivityPolicy.shouldPush(base, payload(road = "River Road"), 0L))
        assertTrue(LiveActivityPolicy.shouldPush(base, payload(road = null), 0L))
    }

    @Test
    fun arrivalPushesImmediatelyAndIdenticalPayloadsNeverPush() {
        val cruising = payload()
        val arrived = payload(arrived = true, distance = "")
        assertTrue(LiveActivityPolicy.shouldPush(cruising, arrived, elapsedMs = 0L))
        // Identical payload: skipped even long after the throttle window.
        assertFalse(LiveActivityPolicy.shouldPush(cruising, payload(), elapsedMs = 60_000L))
        assertFalse(LiveActivityPolicy.shouldPush(arrived, arrived.copy(), elapsedMs = 60_000L))
    }

    @Test
    fun compactDistanceTrimsSpacesAndPreservesUnits() {
        assertEquals("300yds", LiveActivityPolicy.compactDistance("300 yds"))
        assertEquals("1.2km", LiveActivityPolicy.compactDistance("1.2 km"))
        assertEquals("250m", LiveActivityPolicy.compactDistance("250 m"))
        assertEquals("12mi", LiveActivityPolicy.compactDistance("12 mi"))
        assertEquals("0m", LiveActivityPolicy.compactDistance("0 m"))
        assertEquals("", LiveActivityPolicy.compactDistance("  "))
        assertEquals("300yds", LiveActivityPolicy.compactDistance("  300   yds "))
        // Payload builder wires the compact form through.
        assertEquals("300m", payload(distance = "300 m").compactDistance)
    }

    @Test
    fun labelsLocalizeInEnglishAndCzech() {
        assertEquals("Arrive 14:22", LiveActivityPolicy.etaLabel("14:22", czech = false))
        assertEquals("Příjezd 14:22", LiveActivityPolicy.etaLabel("14:22", czech = true))
        assertEquals("Arrived", LiveActivityPolicy.arrivedLabel(czech = false))
        assertEquals("V cíli", LiveActivityPolicy.arrivedLabel(czech = true))
        assertEquals("Here", LiveActivityPolicy.arrivedShort(czech = false))
        assertEquals("Cíl", LiveActivityPolicy.arrivedShort(czech = true))
        assertEquals("Rerouting…", LiveActivityPolicy.reroutingLabel(czech = false))
        assertEquals("Přepočítávám…", LiveActivityPolicy.reroutingLabel(czech = true))
        val cz = payload(czech = true, arrived = true)
        assertEquals("Příjezd 14:22", cz.etaLabel)
        assertEquals("V cíli", cz.arrivedLabel)
        assertEquals("Cíl", cz.arrivedShort)
    }

    @Test
    fun staleIntervalsMatchLifecyclePhase() {
        assertEquals(120, payload().staleAfterSeconds)
        assertEquals(30, payload(rerouting = true).staleAfterSeconds)
        assertEquals(600, payload(arrived = true).staleAfterSeconds)
        assertEquals(600, payload(arrived = true, rerouting = true).staleAfterSeconds)
    }

    @Test
    fun reroutingPayloadClearsStaleGuidance() {
        val en = payload(distance = "300 m", road = "Main Street", rerouting = true)
        assertEquals("", en.distance)
        assertEquals("…", en.compactDistance)
        assertEquals("Rerouting…", en.instruction)
        assertEquals(null, en.road)
        assertEquals("arrow.triangle.2.circlepath", en.symbol)
        assertEquals(30, en.staleAfterSeconds)
        val cz = payload(distance = "300 m", road = "Main Street", rerouting = true, czech = true)
        assertEquals("Přepočítávám…", cz.instruction)
        assertEquals("", cz.distance)
        assertEquals("…", cz.compactDistance)
        // Arrival label stays clean and localized alongside the cleared reroute state.
        val arrivedCz = payload(arrived = true, czech = true)
        assertEquals("V cíli", arrivedCz.arrivedLabel)
        assertEquals("Cíl", arrivedCz.arrivedShort)
        assertEquals("arrow.turn.up.left", arrivedCz.symbol, "arrival keeps the caller's symbol")
        assertEquals("Main Street", arrivedCz.road)
    }

    @Test
    fun lifecycleStartUpdateRerouteArriveCancelRestartAndOrphans() {
        var state = LiveActivityLifecycle.started(destination = "Home")
        assertEquals(LiveActivityState.Phase.ACTIVE, state.phase)
        assertEquals("Home", state.activeDestination)
        assertEquals(1L, state.generation)
        assertTrue(state.isActive)

        state = LiveActivityLifecycle.updated(state, payload(distance = "100 m"))
        assertEquals(LiveActivityState.Phase.ACTIVE, state.phase)
        assertEquals(1L, state.generation, "steady updates keep the session generation")

        state = LiveActivityLifecycle.updated(state, payload(rerouting = true))
        assertEquals(LiveActivityState.Phase.REROUTING, state.phase)

        state = LiveActivityLifecycle.updated(state, payload(arrived = true))
        assertEquals(LiveActivityState.Phase.ARRIVED, state.phase)
        assertEquals("Home", state.activeDestination)

        state = LiveActivityLifecycle.completed(state)
        assertEquals(LiveActivityState.Phase.ENDED, state.phase)
        assertEquals(null, state.activeDestination)
        assertFalse(state.isActive)

        // Cancel from active ends the session the same way.
        var cancelled = LiveActivityLifecycle.started(destination = "Work")
        cancelled = LiveActivityLifecycle.cancelled(cancelled)
        assertEquals(LiveActivityState.Phase.ENDED, cancelled.phase)
        assertEquals(null, cancelled.activeDestination)

        // Restart for a new destination: prior session replaced, never duplicated —
        // exactly one active destination at any time, generation always advancing.
        var restarted = LiveActivityLifecycle.started(destination = "Home")
        restarted = LiveActivityLifecycle.restart(restarted, destination = "Office")
        assertEquals("Office", restarted.activeDestination)
        assertEquals(2L, restarted.generation)

        // Cold-launch orphan cleanup ends a still-active session…
        val orphaned = LiveActivityLifecycle.started(destination = "Stale Drive")
        val cleaned = LiveActivityLifecycle.cleanupOrphans(orphaned)
        assertEquals(LiveActivityState.Phase.ENDED, cleaned.phase)
        assertEquals(null, cleaned.activeDestination)
        // …and is a safe no-op transition from idle.
        val idleCleaned = LiveActivityLifecycle.cleanupOrphans(LiveActivityState())
        assertEquals(LiveActivityState.Phase.ENDED, idleCleaned.phase)
        assertEquals(1L, idleCleaned.generation)
    }
}
