package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage D-2b (D10/D11/D12) pure-core contracts: voice frequency/volume and prompt
 * deduplication, Czech/English pronunciation, posted-limit reliability, and the
 * walking compass + pedestrian cue policy.
 */
class AuroraStageD2bTests {

    // ---- D10 frequency / volume / dedup ----

    @Test
    fun voiceFrequencyGatesFarNearNowStages() {
        // BRIEF: final cue only. NORMAL: near + now. DETAILED: far + near + now.
        assertFalse(VoicePromptPolicy.stageAllowed(VoiceFrequency.BRIEF, 1))
        assertFalse(VoicePromptPolicy.stageAllowed(VoiceFrequency.BRIEF, 2))
        assertTrue(VoicePromptPolicy.stageAllowed(VoiceFrequency.BRIEF, 3))
        assertFalse(VoicePromptPolicy.stageAllowed(VoiceFrequency.NORMAL, 1))
        assertTrue(VoicePromptPolicy.stageAllowed(VoiceFrequency.NORMAL, 2))
        assertTrue(VoicePromptPolicy.stageAllowed(VoiceFrequency.NORMAL, 3))
        assertTrue(VoicePromptPolicy.stageAllowed(VoiceFrequency.DETAILED, 1))
        assertTrue(VoicePromptPolicy.stageAllowed(VoiceFrequency.DETAILED, 2))
        assertTrue(VoicePromptPolicy.stageAllowed(VoiceFrequency.DETAILED, 3))
        assertFalse(VoicePromptPolicy.stageAllowed(VoiceFrequency.DETAILED, 0))
    }

    @Test
    fun voiceVolumeMappingAndParsing() {
        assertEquals(0.55f, VoiceVolume.QUIET.volume)
        assertEquals(0.85f, VoiceVolume.NORMAL.volume)
        assertEquals(1.0f, VoiceVolume.LOUD.volume)
        assertEquals(VoiceVolume.QUIET, VoiceVolume.of("quiet"))
        assertEquals(VoiceVolume.LOUD, VoiceVolume.of(" LOUD "))
        assertEquals(VoiceVolume.NORMAL, VoiceVolume.of(null))
        assertEquals(VoiceVolume.NORMAL, VoiceVolume.of("shouty"))
        assertEquals(VoiceFrequency.BRIEF, VoiceFrequency.of("brief"))
        assertEquals(VoiceFrequency.DETAILED, VoiceFrequency.of("Detailed"))
        assertEquals(VoiceFrequency.NORMAL, VoiceFrequency.of("everything"))
    }

    @Test
    fun promptDeduplicatorNeverRepeatsAcrossPreviewInterruptRerouteOrResume() {
        val dedup = PromptDeduplicator()
        // Live prompt speaks once per (generation, maneuver, stage).
        assertTrue(dedup.tryMark(7L, 4, PromptStage.NEAR))
        assertFalse(dedup.tryMark(7L, 4, PromptStage.NEAR), "same stage must never repeat")
        assertTrue(dedup.tryMark(7L, 4, PromptStage.NOW), "the next stage is a different prompt")
        // CONTINUE never collides with FAR for the same maneuver (the old packed-long bug).
        assertTrue(dedup.tryMark(7L, 4, PromptStage.CONTINUE))
        assertTrue(dedup.tryMark(7L, 4, PromptStage.FAR), "CONTINUE must not consume FAR")
        assertFalse(dedup.tryMark(7L, 4, PromptStage.CONTINUE))
        // Previewing another maneuver does not consume the live prompt's identity.
        assertTrue(dedup.tryMark(7L, 9, PromptStage.NEAR), "preview index marks only itself")
        assertFalse(dedup.tryMark(7L, 4, PromptStage.NEAR), "live stage still consumed exactly once")
        // A phone-call interruption leaves the mark consumed: nothing stale re-speaks.
        assertTrue(dedup.hasSpoken(7L, 4, PromptStage.NEAR))
        // Pause/resume has no dedup API: marks persist, so resume cannot re-speak stale text.
        assertFalse(dedup.tryMark(7L, 4, PromptStage.NEAR))
        // Reroute = new generation: fresh prompts for the new route, old marks gone.
        assertTrue(dedup.tryMark(8L, 4, PromptStage.NEAR))
        assertFalse(dedup.hasSpoken(7L, 4, PromptStage.NEAR), "stale generation reads as not spoken")
        // Invalid identities never mark (alerts bypass the stage machine entirely).
        assertFalse(dedup.tryMark(8L, -1, PromptStage.NEAR))
        dedup.reset()
        assertTrue(dedup.tryMark(8L, 4, PromptStage.NEAR))
    }

    @Test
    fun czechDistancePhrasingNeverMixesEnglishUnits() {
        val cz = VoicePromptPolicy.inDistance(250.0, czech = true, englishDistance = "250 meters")
        assertEquals("Za 250 metrů", cz)
        assertFalse(cz.contains("meters"))
        assertEquals(
            "In 250 meters",
            VoicePromptPolicy.inDistance(250.0, czech = false, englishDistance = "250 meters"),
        )
        assertEquals("Za 1 kilometr", VoicePromptPolicy.inDistance(1000.0, true, "1 kilometer"))
    }

    @Test
    fun spokenTextExpandsEnglishAndCzechAbbreviationsInTheRightLanguage() {
        assertEquals("Turn onto Burgess Road", SpokenText.forVoice("Turn onto Burgess Rd"))
        assertEquals("Go to Main Street", SpokenText.forVoice("Go to Main St"))
        assertEquals("Meet at Saint Mary", SpokenText.forVoice("Meet at St Mary"))
        assertEquals("Take the slip road onto Southampton", SpokenText.forVoice("Take the slip road onto So'ton"))
        // Czech abbreviations expand only in Czech mode; English mode leaves them alone.
        val cz = SpokenText.forVoice("Odbočte na ul. Hlavní, nám. Svobody a tř. Dukelská", czech = true)
        assertEquals("Odbočte na ulice Hlavní, náměstí Svobody a třída Dukelská", cz)
        val en = SpokenText.forVoice("Odbočte na ul. Hlavní", czech = false)
        assertEquals("Odbočte na ul. Hlavní", en)
        assertFalse(SpokenText.forVoice("ul. Hlavní", czech = true).contains("ul."))
    }

    // ---- D11 speed limit reliability ----

    @Test
    fun speedLimitTrackerDistinguishesReliableFromUnknown() {
        val tracker = SpeedLimitTracker()
        assertTrue(tracker.isUnknown)
        assertEquals(50.0, tracker.update(50.0, "road-a:0", generation = 1L))
        assertTrue(tracker.reliable)
        // Unmapped stretch on the same road: unknown, never the stale 50.
        assertNull(tracker.update(null, "road-a:0", generation = 1L))
        assertTrue(tracker.isUnknown)
        // Verified again on the same road: repopulates.
        assertEquals(30.0, tracker.update(30.0, "road-a:0", generation = 1L))
        // Off-route / unverified: unknown even though the route data has a number.
        assertNull(tracker.update(30.0, "road-a:0", generation = 1L, verified = false))
        assertEquals(30.0, tracker.update(30.0, "road-a:0", generation = 1L, verified = true))
    }

    @Test
    fun speedLimitClearsOnRoadDirectionAndRouteChange() {
        val tracker = SpeedLimitTracker()
        assertEquals(50.0, tracker.update(50.0, "road-a:dir0", generation = 1L))
        // Road change: the previous road's number is gone in the same call's return path —
        // an unverified first sample on the new road reads unknown, not 50.
        assertNull(tracker.update(50.0, "road-b:dir0", generation = 1L, verified = false))
        assertEquals(70.0, tracker.update(70.0, "road-b:dir0", generation = 1L))
        // Direction reversal (bucket changes): clears until verified for the new direction.
        assertNull(tracker.update(70.0, "road-b:dir4", generation = 1L, verified = false))
        // Reroute generation: nothing survives adoption.
        tracker.onRouteChanged(2L)
        assertTrue(tracker.isUnknown)
        assertNull(tracker.update(90.0, "road-b:dir0", generation = 1L), "stale generation sample rejected by identity")
        assertEquals(90.0, tracker.update(90.0, "road-b:dir0", generation = 2L))
        tracker.invalidate()
        assertTrue(tracker.isUnknown)
        assertEquals(90.0, tracker.update(90.0, "road-b:dir0", generation = 2L), "invalidate keeps identity, next sample repopulates")
    }

    @Test
    fun speedingAlertIsUnitAwareAndSilentWhenUnknown() {
        // Metric (!imperial): tolerance 5 km/h over the posted limit.
        assertTrue(SpeedLimitTracker.overLimit(56.0, 50.0, imperial = false))
        assertFalse(SpeedLimitTracker.overLimit(54.0, 50.0, imperial = false))
        assertFalse(SpeedLimitTracker.overLimit(50.0, 50.0, imperial = false))
        // Imperial (US and UK alike): tolerance 3 mph over a 30 mph limit (~48.3 km/h).
        val limit30Mph = 30.0 * 1.609344
        assertTrue(SpeedLimitTracker.overLimit(limit30Mph + 5.0, limit30Mph, imperial = true))
        assertFalse(SpeedLimitTracker.overLimit(limit30Mph + 3.0, limit30Mph, imperial = true))
        // Unknown speed or limit never alerts.
        assertFalse(SpeedLimitTracker.overLimit(null, 50.0, imperial = false))
        assertFalse(SpeedLimitTracker.overLimit(90.0, null, imperial = false))
        assertFalse(SpeedLimitTracker.overLimit(Double.NaN, 50.0, imperial = false))
        assertEquals(5.0, SpeedLimitTracker.toleranceKmh(imperial = false), 0.001)
        assertEquals(3.0 * 1.609344, SpeedLimitTracker.toleranceKmh(imperial = true), 0.001)
    }

    // ---- D12 walking compass + cues ----

    @Test
    fun walkingCompassUsesConfidentDeviceHeadingAndFallsBackHonestly() {
        val confident = WalkingCompassPolicy.resolve(
            deviceHeadingDeg = 359.0, accuracyDegrees = 35.0,
            movementBearingDeg = 90.0, routeBearingDeg = 180.0, lastKnownDeg = 270.0,
        )
        assertEquals(CompassSource.DEVICE, confident.source)
        assertEquals(359.0, confident.headingDeg)
        assertFalse(confident.lowConfidence)
        // Just outside the confidence window (and negative accuracy): fallback, flagged.
        for (badAccuracy in listOf(35.1, 80.0, -1.0)) {
            val poor = WalkingCompassPolicy.resolve(
                deviceHeadingDeg = 10.0, accuracyDegrees = badAccuracy,
                movementBearingDeg = 95.0, routeBearingDeg = 180.0, lastKnownDeg = 270.0,
            )
            assertEquals(CompassSource.MOVEMENT, poor.source, "accuracy=$badAccuracy")
            assertEquals(95.0, poor.headingDeg)
            assertTrue(poor.lowConfidence)
        }
        // No movement bearing (stationary): route tangent, still flagged low-confidence.
        val routeFallback = WalkingCompassPolicy.resolve(10.0, 90.0, null, 180.0, 270.0)
        assertEquals(CompassSource.ROUTE, routeFallback.source)
        assertTrue(routeFallback.lowConfidence)
        // Nothing but history: last known, flagged; nothing at all: honest null.
        val lastKnown = WalkingCompassPolicy.resolve(null, null, null, null, 270.0)
        assertEquals(CompassSource.LAST_KNOWN, lastKnown.source)
        assertEquals(270.0, lastKnown.headingDeg)
        val none = WalkingCompassPolicy.resolve(null, null, null, null, null)
        assertNull(none.headingDeg)
        assertTrue(none.lowConfidence)
        // Wrap-around normalization on the device path.
        assertEquals(10.0, WalkingCompassPolicy.resolve(370.0, 5.0, null, null, null).headingDeg)
    }

    @Test
    fun walkingStationaryAndTurnHapticRules() {
        assertTrue(WalkingCompassPolicy.isStationary(0.0))
        assertTrue(WalkingCompassPolicy.isStationary(0.39))
        assertFalse(WalkingCompassPolicy.isStationary(0.4))
        assertFalse(WalkingCompassPolicy.isStationary(1.2))
        assertFalse(WalkingCompassPolicy.isStationary(null))
        assertFalse(WalkingCompassPolicy.isStationary(-1.0), "unknown speed is not stationary")
        assertFalse(WalkingCompassPolicy.turnHapticStage(1))
        assertTrue(WalkingCompassPolicy.turnHapticStage(2))
        assertTrue(WalkingCompassPolicy.turnHapticStage(3))
        assertFalse(WalkingCompassPolicy.turnHapticStage(4))
    }

    @Test
    fun pedestrianCuesComeFromMappedSignalsAndManeuverEvidenceOnly() {
        val maneuvers = listOf(
            Maneuver(ManeuverType.STRAIGHT, "Walk along the footway", LatLng(0.0, 0.0), 100.0, 0.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left, up the steps", LatLng(0.0, 0.0), 180.0, 0.0),
            Maneuver(ManeuverType.STRAIGHT, "Continue on the main road", LatLng(0.0, 0.0), 220.0, 0.0),
            Maneuver(ManeuverType.STRAIGHT, "Follow the pedestrian path", LatLng(0.0, 0.0), 240.0, 0.0),
            Maneuver(ManeuverType.STRAIGHT, "Walk along the footway far away", LatLng(0.0, 0.0), 900.0, 0.0),
        )
        val signals = listOf(
            RoadSignal("s1", RoadSignalKind.PEDESTRIAN_CROSSING, LatLng(0.0, 0.0), alongMeters = 140.0),
            RoadSignal("s2", RoadSignalKind.TRAFFIC_SIGNALS, LatLng(0.0, 0.0), alongMeters = 120.0),
            RoadSignal("s3", RoadSignalKind.PEDESTRIAN_CROSSING, LatLng(0.0, 0.0), alongMeters = null),
            RoadSignal("s4", RoadSignalKind.PEDESTRIAN_CROSSING, LatLng(0.0, 0.0), alongMeters = 40.0),
        )
        val cues = WalkingCompassPolicy.cuesAhead(maneuvers, signals, alongMeters = 50.0)
        assertEquals(
            listOf(
                PedestrianCue(PedestrianCueKind.CROSSING, 90.0),
                PedestrianCue(PedestrianCueKind.FOOTWAY, 50.0),
                PedestrianCue(PedestrianCueKind.STEPS, 130.0),
                PedestrianCue(PedestrianCueKind.PATH, 190.0),
            ).sortedBy { it.distanceMeters },
            cues,
        )
        // Stationary walker: same cues, same distances — guidance does not evaporate.
        assertTrue(WalkingCompassPolicy.isStationary(0.0))
        assertEquals(cues, WalkingCompassPolicy.cuesAhead(maneuvers, signals, alongMeters = 50.0))
        // Nothing ahead: no invented cues.
        assertTrue(WalkingCompassPolicy.cuesAhead(maneuvers, signals, alongMeters = 2000.0).isEmpty())
    }

    @Test
    fun stationaryWalkingCompassRotatesConfidentlyAndFallsBackStably() {
        // Stationary (speed 0): a confident compass heading is used verbatim and the
        // pure resolver is deterministic — repeated reads cannot spin or drift.
        val confident = WalkingCompassPolicy.resolve(200.0, 10.0, null, 90.0, 90.0)
        assertEquals(CompassSource.DEVICE, confident.source)
        assertEquals(200.0, confident.headingDeg)
        assertFalse(confident.lowConfidence)
        assertEquals(confident, WalkingCompassPolicy.resolve(200.0, 10.0, null, 90.0, 90.0))
        assertTrue(WalkingCompassPolicy.isStationary(0.0))
        // Stationary with a poor compass: falls back to the route bearing and stays
        // bit-identical across repeated reads (NavGlide easing then cannot spin).
        val fallback = WalkingCompassPolicy.resolve(200.0, 80.0, null, 90.0, 180.0)
        assertEquals(CompassSource.ROUTE, fallback.source)
        assertEquals(90.0, fallback.headingDeg)
        assertTrue(fallback.lowConfidence)
        assertEquals(fallback, WalkingCompassPolicy.resolve(200.0, 80.0, null, 90.0, 180.0))
        // Last-known also stable when nothing else exists.
        val lastKnown = WalkingCompassPolicy.resolve(null, null, null, null, 270.0)
        assertEquals(lastKnown, WalkingCompassPolicy.resolve(null, null, null, null, 270.0))
    }

    @Test
    fun czechPedestrianWordingProducesCues() {
        val maneuvers = listOf(
            Maneuver(ManeuverType.STRAIGHT, "Pokračujte po chodníku", LatLng(0.0, 0.0), 100.0, 0.0),
            Maneuver(ManeuverType.TURN_LEFT, "Odbočte nahoru po schodech", LatLng(0.0, 0.0), 150.0, 0.0),
            Maneuver(ManeuverType.STRAIGHT, "Přejděte přes přechod", LatLng(0.0, 0.0), 200.0, 0.0),
            Maneuver(ManeuverType.STRAIGHT, "Pokračujte po stezce", LatLng(0.0, 0.0), 240.0, 0.0),
        )
        val cues = WalkingCompassPolicy.cuesAhead(maneuvers, emptyList(), alongMeters = 50.0)
        assertEquals(
            listOf(
                PedestrianCue(PedestrianCueKind.FOOTWAY, 50.0),
                PedestrianCue(PedestrianCueKind.STEPS, 100.0),
                PedestrianCue(PedestrianCueKind.CROSSING, 150.0),
                PedestrianCue(PedestrianCueKind.PATH, 190.0),
            ),
            cues,
        )
    }
}
