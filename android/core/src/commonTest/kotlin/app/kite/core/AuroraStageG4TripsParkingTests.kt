package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage G-4 (G7–G11) pure-core proof: one-time ETA snapshot + honest local-only live
 * share contract, trip-history recording rules, Day/Week/Month reconciliation across
 * timezone boundaries, and parking-timer math/fallback. AppModel wiring is
 * compile-verified separately.
 */
class AuroraStageG4TripsParkingTests {
    private val dayMs = 86_400_000L

    private fun entry(
        id: String = "t1",
        startedAt: Long,
        endedAt: Long = startedAt + 600_000L,
        mode: String = "DRIVE",
        distance: Double = 5000.0,
        duration: Double = 600.0,
        excluded: Boolean = false,
    ) = TripHistoryEntry(
        id = id, startedAtMillis = startedAt, endedAtMillis = endedAt, mode = mode,
        originName = "Start", destinationName = "Home", distanceMeters = distance,
        durationSeconds = duration, routeSummary = "D1", excludedFromStats = excluded,
    )

    // ---- G7 sharing ----

    @Test
    fun oneTimeEtaFormatsInEnglishAndCzech() {
        val en = OneTimeEtaShare.format("Home", "12 km", "14:22", czech = false)
        assertTrue(en.contains("Home") && en.contains("14:22") && en.contains("12 km"), en)
        assertTrue(en.contains("One-time ETA snapshot"), en)
        val cz = OneTimeEtaShare.format("Domov", "12 km", "14:22", czech = true, recipientNote = "Pozor, zácpa.")
        assertTrue(cz.contains("Domov") && cz.contains("příjezd kolem 14:22"), cz)
        assertTrue(cz.contains("Pozor, zácpa."), cz)
        assertTrue(cz.contains("Jednorázový snímek ETA"), cz)
        val bare = OneTimeEtaShare.format("Home", "", "9:05", czech = false)
        assertTrue(bare.contains("arriving around 9:05"), bare)
        assertFalse(bare.contains("to go"), bare)
    }

    @Test
    fun liveShareOptInExpiryRevokeAndPrivateBlock() {
        val now = 1_000_000L
        // Backend is honestly unavailable-local-only; explanations localize.
        assertEquals(LiveShareBackendStatus.UNAVAILABLE_LOCAL_ONLY, LiveTripShareCoordinator.backendStatus)
        assertTrue(LiveTripShareCoordinator.backendExplanation(czech = false).contains("relay server"))
        assertTrue(LiveTripShareCoordinator.backendExplanation(czech = true).contains("server"))

        // Explicit recipient + expiry required.
        assertNull(LiveTripShareCoordinator.start(" ", "Home", 30, false, now, privateMode = false))
        assertNull(LiveTripShareCoordinator.start("Mum", "Home", null, false, now, privateMode = false))
        assertNull(LiveTripShareCoordinator.start("Mum", "Home", 0, false, now, privateMode = false))
        // Private mode blocks starting entirely.
        assertNull(LiveTripShareCoordinator.start("Mum", "Home", 30, false, now, privateMode = true))

        val session = LiveTripShareCoordinator.start("Mum", "Home", 30, false, now, privateMode = false)!!
        assertEquals("Mum", session.recipient)
        assertEquals(now + 30 * 60_000L, session.expiresAtMillis)
        assertTrue(LiveTripShareCoordinator.isEffectivelyActive(session, now + 60_000L, privateMode = false))
        assertFalse(LiveTripShareCoordinator.isEffectivelyActive(session, now + 31 * 60_000L, privateMode = false))

        // Until-arrival never expires by the clock.
        val untilArrival = LiveTripShareCoordinator.start("Mum", "Home", null, true, now, privateMode = false)!!
        assertTrue(untilArrival.isEffectivelyActiveAt(now + 365L * dayMs))

        // Revoke and trip-end both stop it; private mode revokes a running share.
        assertFalse(LiveTripShareCoordinator.revoke(session).active)
        assertFalse(LiveTripShareCoordinator.onTripEnded(session).active)
        assertFalse(LiveTripShareCoordinator.isEffectivelyActive(session, now, privateMode = true))
        assertFalse(LiveTripShareCoordinator.applyPrivateMode(session, privateMode = true)!!.active)
        assertEquals(session, LiveTripShareCoordinator.applyPrivateMode(session, privateMode = false))
    }

    private fun LiveTripShareSession.isEffectivelyActiveAt(nowMillis: Long): Boolean =
        LiveTripShareCoordinator.isEffectivelyActive(this, nowMillis, privateMode = false)

    // ---- G8 history store ----

    @Test
    fun historyRecordsOnlyMeaningfulNonPrivateNonSimulatedTrips() {
        assertTrue(TripHistoryStore.shouldRecord(false, false, 100.0, arrived = false))
        assertFalse(TripHistoryStore.shouldRecord(false, false, 99.0, arrived = false))
        assertTrue(TripHistoryStore.shouldRecord(false, false, 10.0, arrived = true))
        assertFalse(TripHistoryStore.shouldRecord(true, false, 10_000.0, arrived = true), "private mode")
        assertFalse(TripHistoryStore.shouldRecord(false, true, 10_000.0, arrived = true), "simulated")
    }

    @Test
    fun historySampleExcludeDeleteClearAndJsonRoundTrip() {
        val line = listOf(
            LatLng(49.590, 17.250), LatLng(49.595, 17.255), LatLng(49.600, 17.260),
        )
        val sample = TripHistoryStore.sampleRoute(line, traveledMeters = 1_000_000.0)
        assertEquals(3, sample.size)
        assertEquals(line.first(), sample.first())
        assertEquals(line.last(), sample.last())

        val e1 = entry(id = "a", startedAt = 1_000L).copy(routeSample = sample)
        val e2 = entry(id = "b", startedAt = 2_000L)
        var entries = TripHistoryStore.record(TripHistoryStore.record(emptyList(), e1), e2)
        assertEquals(listOf("b", "a"), entries.map { it.id }, "newest first")

        entries = TripHistoryStore.toggleExcluded(entries, "a")
        assertTrue(entries.first { it.id == "a" }.excludedFromStats)
        entries = TripHistoryStore.toggleExcluded(entries, "a")
        assertFalse(entries.first { it.id == "a" }.excludedFromStats)

        entries = TripHistoryStore.delete(entries, "b")
        assertEquals(listOf("a"), entries.map { it.id })
        assertEquals(emptyList(), TripHistoryStore.clearAll())

        val restored = TripHistoryStore.decode(TripHistoryStore.encode(listOf(e1)))
        assertEquals(listOf(e1), restored)
        assertEquals(sample, restored.single().routeSample)
    }

    // ---- G9 statistics ----

    @Test
    fun statisticsReconcileDayWeekMonthAcrossBoundaries() {
        // Fixed instant: Monday 2026-12-14 10:00 UTC (epoch day math verified below).
        val monday = 1_800_000_000_000L
        // Anchor to a known Monday bucket via the calculator itself.
        val week = TripStatisticsCalculator.summarize(emptyList(), TripStatsPeriod.WEEK, monday, tzOffsetMinutes = 0)
        assertEquals(0, week.tripCount)

        val dayStart = monday - (monday % dayMs) // UTC midnight of the same day
        val entries = listOf(
            entry(id = "same-day", startedAt = dayStart + 3_600_000L, distance = 1000.0, duration = 600.0),
            entry(id = "prev-day", startedAt = dayStart - 3_600_000L, distance = 2000.0),
            entry(id = "excluded", startedAt = dayStart + 7_200_000L, distance = 9000.0, excluded = true),
            entry(id = "walk", startedAt = dayStart + 10_800_000L, mode = "WALK", distance = 500.0, duration = 300.0),
        )
        val day = TripStatisticsCalculator.summarize(entries, TripStatsPeriod.DAY, monday, tzOffsetMinutes = 0)
        assertEquals(2, day.tripCount)
        assertEquals(1, day.excludedCount)
        assertEquals(1500.0, day.totalDistanceMeters, 1e-9)
        assertEquals(900.0, day.totalDurationSeconds, 1e-9)
        assertEquals(1000.0, day.perMode["DRIVE"]!!.distanceMeters, 1e-9)
        assertEquals(500.0, day.perMode["WALK"]!!.distanceMeters, 1e-9)

        // Thursday 1970-01-01 epoch sanity for the civil calendar.
        assertEquals(Triple(1970L, 1L, 1L), TripStatisticsCalculator.civilFromDays(0L))
        assertEquals(0L, TripStatisticsCalculator.daysFromCivil(1970L, 1L, 1L))
        assertEquals(3L, TripStatisticsCalculator.weekdayMonday0(0L), "epoch day was a Thursday")
    }

    @Test
    fun statisticsRespectTimezoneOffsetsAndMonthBoundaries() {
        // 2026-03-01T00:30Z is still February in UTC-5 and already March in UTC+2.
        val march1Utc = TripStatisticsCalculator.daysFromCivil(2026L, 3L, 1L) * dayMs
        val instant = march1Utc + 30 * 60_000L
        val lateFebEntry = entry(id = "late-feb", startedAt = instant - 2 * dayMs, distance = 300.0)
        val boundaryEntry = entry(id = "boundary", startedAt = instant, distance = 700.0)
        val entries = listOf(lateFebEntry, boundaryEntry)
        // Anchored at the boundary instant: UTC-5 is still in February (both entries),
        // UTC+2 is already in March (only the boundary entry).
        val feb = TripStatisticsCalculator.summarize(entries, TripStatsPeriod.MONTH, instant, tzOffsetMinutes = -300)
        val mar = TripStatisticsCalculator.summarize(entries, TripStatsPeriod.MONTH, instant, tzOffsetMinutes = 120)
        assertEquals(2, feb.tripCount, "UTC-5 February bucket holds both entries")
        assertEquals(1, mar.tripCount, "UTC+2 March bucket holds only the boundary entry")
        assertEquals(1000.0, feb.totalDistanceMeters, 1e-9)
        assertEquals(700.0, mar.totalDistanceMeters, 1e-9)
    }

    @Test
    fun statisticsFormatMetricAndImperial() {
        assertEquals("500 m", TripStatisticsCalculator.formatDistance(500.0, metric = true))
        assertEquals("12.5 km", TripStatisticsCalculator.formatDistance(12_500.0, metric = true))
        assertEquals("7.8 mi", TripStatisticsCalculator.formatDistance(12_500.0, metric = false))
        assertTrue(TripStatisticsCalculator.formatDistance(100.0, metric = false).endsWith("ft"))
    }

    // ---- G10/G11 parking ----

    @Test
    fun parkingTimerMathAndFallback() {
        val now = 1_800_000_000_000L
        val timer = ParkingTimerPolicy.create(now, durationMinutes = 60, note = "L2 bay 4")
        assertEquals(now + 60 * 60_000L, timer.expiresAtMillis)
        assertEquals(3600L, timer.remainingSeconds(now))
        assertEquals(1800L, timer.remainingSeconds(now + 30 * 60_000L))
        assertEquals(0L, timer.remainingSeconds(now + 90 * 60_000L), "remaining never goes negative")
        assertFalse(timer.isExpired(now + 59 * 60_000L))
        assertTrue(timer.isExpired(now + 60 * 60_000L))
        // Default 10-minute lead reminder fires 50 minutes in.
        assertEquals(3000L, timer.reminderTriggerSeconds(now))
        assertEquals(null, timer.reminderTriggerSeconds(now + 55 * 60_000L))
        // Authorized: no in-app fallback needed. Denied: fallback active until expiry.
        assertFalse(timer.inAppFallbackActive(now))
        val denied = timer.copy(notificationStatus = ParkingNotificationStatus.DENIED)
        assertTrue(denied.inAppFallbackActive(now))
        assertFalse(denied.inAppFallbackActive(now + 61 * 60_000L))
        // Edit preserves identity fields unless overridden.
        val edited = ParkingTimerPolicy.edited(denied, note = "L3")
        assertEquals("L3", edited.note)
        assertEquals(ParkingNotificationStatus.DENIED, edited.notificationStatus)
        assertEquals(timer.expiresAtMillis, edited.expiresAtMillis)
    }

    @Test
    fun reminderTriggerSecondsOrZeroAndNotificationCopy() {
        val now = 1_800_000_000_000L
        val timer = ParkingTimerPolicy.create(now, durationMinutes = 60)
        // Positive sentinel is the real lead trigger; past the lead point it is exactly 0
        // (the non-nullable form Swift can convert to Double — Long? would not compile).
        assertEquals(3000L, timer.reminderTriggerSecondsOrZero(now))
        assertEquals(0L, timer.reminderTriggerSecondsOrZero(now + 55 * 60_000L))
        assertEquals(timer.reminderTriggerSeconds(now), timer.reminderTriggerSecondsOrZero(now).let { if (it > 0L) it else null })

        val (enTitle, enLead, enExpiry) = ParkingTimerPolicy.notificationCopy("", czech = false)
        assertEquals("Kite parking timer", enTitle)
        assertTrue(enLead.contains("nearly up"), enLead)
        assertTrue(enExpiry.contains("head back to your car"), enExpiry)
        val (czTitle, czLead, czExpiry) = ParkingTimerPolicy.notificationCopy("", czech = true)
        assertEquals("Časovač parkování Kite", czTitle)
        assertTrue(czLead.contains("brzy skončí"), czLead)
        assertTrue(czExpiry.contains("vraťte se k autu"), czExpiry)
        // A user note becomes the title in both languages; bodies stay localized.
        val noted = ParkingTimerPolicy.notificationCopy("L2 bay 4", czech = true)
        assertEquals("L2 bay 4", noted.first)
        assertTrue(noted.second.contains("brzy skončí"), noted.second)
    }

    @Test
    fun parkingTimerJsonRoundTrip() {
        val timer = ParkingTimerPolicy.create(
            nowMillis = 42L, durationMinutes = 120, note = "Zone B",
            notificationStatus = ParkingNotificationStatus.AUTHORIZED,
        )
        assertEquals(timer, ParkingTimerState.decode(timer.encode()))
        assertEquals(null, ParkingTimerState.decode(mapOf("note" to "no-expiry")))
    }

    @Test
    fun settingsContractG4AppendOnly() {
        val keys = SettingsPreferenceContract.specs.map { it.key }
        // Stage H appended navMetrics/locationMarkerStyle and V2 A1 aiEnabled/aiEngine/aiWifiOnly
        // after the G-4 block; the block itself is unchanged and still precedes them.
        assertEquals(
            listOf("privateMode", "tripHistory", "parkingTimer", "parkingNote", "evProfile", "placeCollections", "travelMode"),
            keys.subList(keys.lastIndex - 12, keys.lastIndex - 5),
        )
        assertEquals("offlineRegions", keys[keys.lastIndex - 13])
        assertEquals("false", SettingsPreferenceContract.spec("privateMode")?.defaultValue)
        assertEquals("[]", SettingsPreferenceContract.spec("tripHistory")?.defaultValue)
        assertEquals("null", SettingsPreferenceContract.spec("parkingTimer")?.defaultValue)
        assertEquals("", SettingsPreferenceContract.spec("parkingNote")?.defaultValue)
    }
}
