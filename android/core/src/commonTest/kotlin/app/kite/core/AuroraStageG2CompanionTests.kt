package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage G-2 (G3–G4) pure-core proof: Watch connection/handoff/haptic state machine and
 * the honest CarPlay entitlement gate, route projection, reroute clearing, voice sync
 * and disconnect→handset handoff. No watchOS target or CarPlay entitlement exists in
 * this repository — both contracts stay honest about that.
 */
class AuroraStageG2CompanionTests {

    private fun payload(
        destination: String = "Home",
        distance: String = "300 m",
        arrived: Boolean = false,
        rerouting: Boolean = false,
        active: Boolean = true,
        cue: WatchHapticCue = WatchHapticCue.NONE,
        generation: Long = 1L,
    ) = WatchGuidancePayload(
        destination = destination, symbol = "arrow.turn.up.left", distance = distance,
        instruction = "Turn left", road = "Main Street", arrival = "14:22",
        etaLabel = "Arrive 14:22", rerouting = rerouting, arrived = arrived,
        active = active, hapticCue = cue, generation = generation,
    )

    private fun route(id: String, summary: String?, typical: Double = 600.0, traffic: Double? = null) = Route(
        mode = TravelMode.DRIVE,
        polyline = listOf(LatLng(49.59, 17.25), LatLng(49.60, 17.26)),
        distanceMeters = 5000.0, typicalSeconds = typical, trafficSeconds = traffic,
        summary = summary, maneuvers = mutableListOf(), source = "test", id = id,
    )

    // ---- Watch (G3) ----

    @Test
    fun watchConnectionStatesRoundTripByKey() {
        for (state in WatchConnectionState.entries) {
            assertEquals(state, WatchConnectionState.of(state.key))
        }
        assertEquals(WatchConnectionState.DISCONNECTED, WatchConnectionState.of("bogus"))
        assertEquals(WatchConnectionState.UNSUPPORTED, WatchConnectionState.of("unsupported"))
        assertEquals(WatchConnectionState.UNPAIRED, WatchConnectionState.of("unpaired"))
        assertEquals(WatchConnectionState.WATCH_APP_NOT_INSTALLED, WatchConnectionState.of("watch_app_not_installed"))
        assertEquals(WatchConnectionState.BACKGROUND_QUEUED, WatchConnectionState.of("background_queued"))
    }

    @Test
    fun hapticCuesDeduplicateAcrossRepeatedTicks() {
        fun tick(distance: Double, key: String, prevKey: String, prev: WatchHapticCue) =
            WatchHapticPlanner.cueFor(distance, key, false, false, prevKey, prev)

        var prev = WatchHapticCue.NONE
        var prevKey = ""
        fun step(distance: Double, key: String): WatchHapticCue {
            val cue = tick(distance, key, prevKey, prev)
            // Caller records the emitted cue only when one actually fired (dedup memory).
            if (cue != WatchHapticCue.NONE) prev = cue
            prevKey = key
            return cue
        }
        assertEquals(WatchHapticCue.NONE, step(500.0, "turn-left|main"))
        assertEquals(WatchHapticCue.TURN_APPROACHING, step(290.0, "turn-left|main"))
        assertEquals(WatchHapticCue.NONE, step(200.0, "turn-left|main"), "same maneuver, no buzz spam")
        assertEquals(WatchHapticCue.NONE, step(150.0, "turn-left|main"))
        assertEquals(WatchHapticCue.TURN_IMMINENT, step(70.0, "turn-left|main"))
        assertEquals(WatchHapticCue.NONE, step(30.0, "turn-left|main"), "imminent buzzes once per maneuver")
        // A NEW maneuver re-arms the cues.
        assertEquals(WatchHapticCue.TURN_APPROACHING, step(250.0, "turn-right|river"))
        assertEquals(WatchHapticCue.TURN_IMMINENT, step(40.0, "turn-right|river"))
        // Rerouting and arrival have their own deterministic cues.
        assertEquals(
            WatchHapticCue.REROUTING,
            WatchHapticPlanner.cueFor(120.0, "turn-right|river", false, true, "turn-right|river", prev),
        )
        assertEquals(
            WatchHapticCue.ARRIVED,
            WatchHapticPlanner.cueFor(0.0, "", true, false, "", WatchHapticCue.NONE),
        )
        assertEquals(
            WatchHapticCue.NONE,
            WatchHapticPlanner.cueFor(null, "", false, false, "", WatchHapticCue.NONE),
        )
    }

    @Test
    fun hapticDedupThroughCoordinatorAcrossConsecutiveTicks() {
        // Integration through the REAL coordinator memory (not hand-tracked test state):
        // APPROACHING/IMMINENT/REROUTING/ARRIVED each buzz strictly ONCE per transition.
        assertTrue(
            WatchHandoffCoordinator.canPushNow(
                WatchSessionState(connection = WatchConnectionState.BACKGROUND_QUEUED),
            ),
            "background-queued (activated+paired+installed) may push application context",
        )
        var state = WatchHandoffCoordinator.started(
            WatchSessionState(connection = WatchConnectionState.REACHABLE), "Home",
        )
        fun tick(
            distance: Double,
            key: String,
            rerouting: Boolean = false,
            arrived: Boolean = false,
        ): WatchHapticCue {
            val cue = WatchHapticPlanner.cueFor(
                distance, key, arrived, rerouting, state.lastManeuverKey, state.lastHapticCue,
            )
            val applied = payload(distance = "${distance.toInt()} m", rerouting = rerouting, arrived = arrived, cue = cue)
            state = WatchHandoffCoordinator.applied(state, applied, key)
            return cue
        }
        val maneuver = "turn-left|main"
        assertEquals(WatchHapticCue.TURN_APPROACHING, tick(290.0, maneuver))
        assertEquals(WatchHapticCue.NONE, tick(260.0, maneuver), "tick 2 must not erase dedup memory")
        assertEquals(WatchHapticCue.NONE, tick(230.0, maneuver), "tick 3 must not re-buzz APPROACHING")
        assertEquals(WatchHapticCue.TURN_IMMINENT, tick(70.0, maneuver))
        assertEquals(WatchHapticCue.NONE, tick(50.0, maneuver))
        assertEquals(WatchHapticCue.NONE, tick(30.0, maneuver))
        // Three consecutive rerouting ticks buzz once.
        assertEquals(WatchHapticCue.REROUTING, tick(30.0, maneuver, rerouting = true))
        assertEquals(WatchHapticCue.NONE, tick(30.0, maneuver, rerouting = true))
        assertEquals(WatchHapticCue.NONE, tick(30.0, maneuver, rerouting = true))
        // Three consecutive arrived ticks buzz once.
        assertEquals(WatchHapticCue.ARRIVED, tick(0.0, maneuver, arrived = true))
        assertEquals(WatchHapticCue.NONE, tick(0.0, maneuver, arrived = true))
        assertEquals(WatchHapticCue.NONE, tick(0.0, maneuver, arrived = true))
    }

    @Test
    fun watchHandoffQueuesLossReconnectsAndEndsCleanly() {
        var state = WatchHandoffCoordinator.started(
            WatchSessionState(connection = WatchConnectionState.UNPAIRED), "Home",
        )
        assertTrue(state.guidanceActive)
        assertFalse(WatchHandoffCoordinator.canPushNow(state), "unpaired watch receives nothing")

        // Guidance keeps running on the phone; the payload queues while unpaired.
        val p1 = payload()
        state = WatchHandoffCoordinator.applied(state, p1, "turn-left|main")
        assertEquals(p1, state.queuedPayload)
        assertTrue(state.guidanceActive, "phone guidance is never interrupted by the watch link")

        // Connection loss mid-drive keeps the session; reconnect retains the queue.
        state = WatchHandoffCoordinator.connectionLost(state)
        assertEquals(WatchConnectionState.DISCONNECTED, state.connection)
        assertTrue(state.guidanceActive)
        state = WatchHandoffCoordinator.reconnected(state)
        assertTrue(WatchHandoffCoordinator.canPushNow(state))
        assertEquals(p1, state.queuedPayload, "queued guidance survives for immediate resend")
        state = WatchHandoffCoordinator.applied(state, payload(distance = "200 m"), "turn-left|main")
        assertEquals(null, state.queuedPayload, "reachable apply clears the queue")

        // Arrival then clean end: explicit inactive end payload, session cleared.
        state = WatchHandoffCoordinator.applied(state, payload(arrived = true))
        val endPayload = WatchHandoffCoordinator.endPayload(state)
        assertFalse(endPayload.active)
        assertEquals(WatchHapticCue.GUIDANCE_ENDED, endPayload.hapticCue)
        state = WatchHandoffCoordinator.guidanceEnded(state)
        assertFalse(state.guidanceActive)
        assertEquals(null, state.destination)
        assertEquals(null, state.queuedPayload)

        // Restart replaces the session (single active destination, generation advances).
        val gen = state.generation
        val restarted = WatchHandoffCoordinator.started(state, "Office")
        assertEquals("Office", restarted.destination)
        assertEquals(gen + 1L, restarted.generation)
    }

    // ---- CarPlay (G4) ----

    @Test
    fun missingEntitlementGateRefusesHonestly() {
        val gated = CarPlaySessionState()
        assertEquals(CarPlayCapabilityState.MISSING_ENTITLEMENT, gated.capability)
        assertFalse(CarPlayTemplateCoordinator.canStartScene(gated))
        // Even a connect attempt without the entitlement changes nothing (no fake scene).
        val attempted = CarPlayTemplateCoordinator.onConnect(gated)
        assertEquals(CarPlayCapabilityState.MISSING_ENTITLEMENT, attempted.capability)
        assertFalse(CarPlayTemplateCoordinator.canStartScene(attempted))
        assertEquals(
            CarPlayCapabilityState.MISSING_ENTITLEMENT,
            CarPlayTemplateCoordinator.capabilityFor(entitlementAuthorized = false, connected = true),
        )
        val en = CarPlayTemplateCoordinator.gapExplanation(czech = false)
        val cz = CarPlayTemplateCoordinator.gapExplanation(czech = true)
        assertTrue(en.contains("com.apple.developer.carplay-navigation"), en)
        assertTrue(cz.contains("com.apple.developer.carplay-navigation"), cz)
        assertFalse(en == cz)
    }

    @Test
    fun routeSelectionProjectionAndEstimate() {
        val a = route("a", "Fastest via D1", typical = 600.0)
        val b = route("b", null, typical = 900.0, traffic = 1_200.0)
        val options = CarPlayTemplateCoordinator.routeOptions(listOf(a, b), selectedRouteId = "b")
        assertEquals(listOf("a", "b"), options.map { it.routeId })
        assertEquals("Fastest via D1", options[0].summary)
        assertEquals("b", options[1].summary, "blank provider summary falls back to the route id")
        assertFalse(options[0].selected)
        assertTrue(options[1].selected)
        assertEquals(600.0, options[0].durationSeconds)

        val estimate = CarPlayTemplateCoordinator.estimate(b, trafficSeconds = 1_200.0, nowMillis = 1_000_000L)
        assertEquals(1_200.0, estimate.durationSeconds)
        assertEquals(1_000_000L + 1_200_000L, estimate.arrivalEpochMillis)
        assertEquals(300.0, estimate.trafficDelaySeconds!!, 1e-9)
        val freeFlow = CarPlayTemplateCoordinator.estimate(a, trafficSeconds = null, nowMillis = 0L)
        assertEquals(600.0, freeFlow.durationSeconds)
        assertEquals(null, freeFlow.trafficDelaySeconds)
    }

    @Test
    fun maneuverClearsOnRerouteAndVoiceMirrorsSettings() {
        val normal = CarPlayTemplateCoordinator.maneuverTemplate(
            symbol = "arrow.turn.up.left", distance = "300 m", instruction = "Turn left",
            road = "Main Street", rerouting = false, arrived = false, czech = false,
        )
        assertEquals("300 m", normal.distance)
        assertEquals("Main Street", normal.road)

        val rerouting = CarPlayTemplateCoordinator.maneuverTemplate(
            symbol = "arrow.turn.up.left", distance = "300 m", instruction = "Turn left",
            road = "Main Street", rerouting = true, arrived = false, czech = true,
        )
        assertEquals("", rerouting.distance)
        assertEquals(null, rerouting.road)
        assertEquals("Přepočítávám…", rerouting.instruction)
        assertEquals("arrow.triangle.2.circlepath", rerouting.symbol)

        assertTrue(CarPlayTemplateCoordinator.voiceFromSettings(enabled = true))
        assertFalse(CarPlayTemplateCoordinator.voiceFromSettings(enabled = false))
    }

    @Test
    fun disconnectReturnsOwnershipToHandsetWithoutDroppingGuidance() {
        var state = CarPlaySessionState(
            capability = CarPlayCapabilityState.CONNECTED,
            entitlementAuthorized = true,
            navigationActive = true,
            handsetGuidanceActive = false,
            handsetCameraFollowing = false,
            voiceEnabled = false,
            selectedRouteId = "a",
            maneuver = CarPlayManeuverTemplate("arrow.up", "200 m", "Continue", "D1", false, false),
        )
        state = CarPlayTemplateCoordinator.onDisconnect(state)
        assertEquals(CarPlayCapabilityState.DISCONNECTED_HANDSET_RESUMED, state.capability)
        assertTrue(state.navigationActive, "navigation itself never drops")
        assertTrue(state.handsetGuidanceActive, "handset guidance resumes immediately")
        assertTrue(state.handsetCameraFollowing, "camera ownership returns to the phone")
        assertFalse(state.voiceEnabled, "voice settings are preserved verbatim")
        assertEquals("a", state.selectedRouteId)
        assertEquals("Continue", state.maneuver?.instruction)

        val ended = CarPlayTemplateCoordinator.onGuidanceEnded(state)
        assertFalse(ended.navigationActive)
        assertEquals(null, ended.maneuver)
        assertEquals(CarPlayCapabilityState.READY_IDLE, ended.capability)
    }
}
