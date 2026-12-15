package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage G-3 (G5–G6) pure-core proof: offline continuation/reconnect policy and the
 * licensed offline-region estimator/store (provider honesty, area cap, lifecycle,
 * stale detection, storage reclamation, JSON round-trip, append-only persistence).
 */
class AuroraStageG3OfflineTests {

    // ---- G5 offline guidance ----

    @Test
    fun offlineDropKeepsRouteAndListsUnavailableCapabilities() {
        val tracker = OfflineGuidanceTracker()
        assertTrue(tracker.state.online)
        assertEquals(OfflineReconnectAction.NONE, tracker.onConnectivity(false))
        assertFalse(tracker.state.online)
        assertTrue(tracker.state.routeAvailableOffline)
        assertEquals(
            setOf(
                OfflineUnavailableCapability.TRAFFIC,
                OfflineUnavailableCapability.MAP_TILES,
                OfflineUnavailableCapability.REROUTING,
            ),
            tracker.state.unavailable,
        )
        val en = OfflineNavigationPolicy.bannerText(tracker.state, czech = false)
        val cz = OfflineNavigationPolicy.bannerText(tracker.state, czech = true)
        assertTrue(en!!.contains("Traffic") && en.contains("Map tiles") && en.contains("Rerouting"), en)
        assertTrue(en.contains("continues"), en)
        assertTrue(cz!!.contains("Provoz") && cz.contains("Mapové dlaždice") && cz.contains("Přepočet trasy"), cz)
        assertNull(OfflineNavigationPolicy.bannerText(OfflineGuidanceState(online = true), czech = false))
    }

    @Test
    fun offRouteOfflineWaitsAndSpeaksOncePerOutage() {
        val tracker = OfflineGuidanceTracker()
        tracker.onConnectivity(false)
        tracker.onOffRoute()
        assertTrue(tracker.state.offRouteWaitingReconnect)
        // First suppressed reroute speaks (once); repeats stay silent.
        assertTrue(tracker.onRerouteSuppressed())
        assertFalse(tracker.onRerouteSuppressed())
        assertFalse(tracker.onRerouteSuppressed())
        assertTrue(tracker.state.offRouteWaitingReconnect)
        val en = OfflineNavigationPolicy.offlineVoiceNotice(czech = false)
        val cz = OfflineNavigationPolicy.offlineVoiceNotice(czech = true)
        assertTrue(en.contains("No signal"), en)
        assertTrue(cz.contains("Bez signálu"), cz)
    }

    @Test
    fun rejoinWhileOfflineClearsPendingReroute() {
        val tracker = OfflineGuidanceTracker()
        tracker.onConnectivity(false)
        tracker.onOffRoute()
        assertTrue(tracker.onRerouteSuppressed())
        tracker.onRejoinedRoute()
        assertFalse(tracker.state.offRouteWaitingReconnect)
        // Reconnecting while back on-route refreshes live data exactly once.
        assertEquals(OfflineReconnectAction.REFRESH_LIVE_DATA, tracker.onConnectivity(true))
        assertTrue(tracker.state.reconnectedNoticePending)
        assertTrue(tracker.state.online)
        assertEquals(emptySet(), tracker.state.unavailable)
    }

    @Test
    fun reconnectEmitsSingleSafeActionWithoutProgressReset() {
        val tracker = OfflineGuidanceTracker()
        tracker.onConnectivity(false)
        tracker.onOffRoute()
        // Reconnect while still off-route: ONE reroute action, waiting cleared.
        assertEquals(OfflineReconnectAction.REROUTE_NOW, tracker.onConnectivity(true))
        assertFalse(tracker.state.offRouteWaitingReconnect)
        assertTrue(tracker.state.reconnectedNoticePending)
        assertTrue(tracker.state.routeAvailableOffline, "downloaded route identity survives")
        // A duplicate connectivity report emits nothing further.
        assertEquals(OfflineReconnectAction.NONE, tracker.onConnectivity(true))
        // A fresh outage re-arms the once-per-outage voice notice.
        tracker.onConnectivity(false)
        assertFalse(tracker.state.toldNoSignal)
        tracker.onOffRoute()
        assertTrue(tracker.onRerouteSuppressed())
        tracker.markReconnectHandled()
        assertFalse(tracker.state.reconnectedNoticePending)
    }

    // ---- G6 licensed regions ----

    private fun bounds(north: Double, east: Double, south: Double, west: Double) =
        SignalBounds(north, east, south, west)

    private val small = bounds(49.61, 17.26, 49.59, 17.24) // ~2.9 km² near Olomouc

    @Test
    fun providerPolicyAllowsOnlyOsmAndRoutePacks() {
        assertTrue(OfflineProviderPolicy.isAllowed(OfflineProvider.OPENSTREETMAP))
        assertTrue(OfflineProviderPolicy.isAllowed(OfflineProvider.SAVED_ROUTE_PACK))
        for (provider in listOf(
            OfflineProvider.APPLE_MAPS, OfflineProvider.GOOGLE_MAPS,
            OfflineProvider.ESRI_SATELLITE, OfflineProvider.WAZE,
        )) {
            assertFalse(OfflineProviderPolicy.isAllowed(provider), provider.name)
            assertFalse(
                OfflineProviderPolicy.canBulkDownload(provider, areaKm2 = 10.0),
                "$provider must never bulk-download even small areas",
            )
            val reason = OfflineProviderPolicy.rejectionReason(provider, small, czech = false)
            assertTrue(reason != null && reason.contains(provider.key), "$provider reason: $reason")
        }
        assertEquals("OpenStreetMap contributors", OfflineProviderPolicy.OSM_ATTRIBUTION)
        assertTrue(OfflineProviderPolicy.canBulkDownload(OfflineProvider.OPENSTREETMAP, areaKm2 = 10.0))
    }

    @Test
    fun estimatorEnforcesAreaCapDeterministically() {
        val estimate = OfflineRegionEstimator.estimate(small)
        assertTrue(estimate.areaKm2 > 2.0 && estimate.areaKm2 < 4.0, "small area ~${estimate.areaKm2}")
        assertTrue(estimate.withinCap)
        assertEquals(
            OfflineRegionEstimator.estimatedBytes(estimate.areaKm2),
            estimate.estimatedBytes,
        )
        assertEquals(estimate.estimatedBytes, OfflineRegionEstimator.estimate(small).estimatedBytes)

        // A country-scale scrape (all Czechia) exceeds the licensed cap and is refused.
        val country = bounds(51.05, 18.85, 48.55, 12.05)
        val countryEstimate = OfflineRegionEstimator.estimate(country)
        assertTrue(countryEstimate.areaKm2 > OfflineProviderPolicy.MAX_AREA_KM2, "${countryEstimate.areaKm2}")
        assertFalse(countryEstimate.withinCap)
        assertFalse(
            OfflineProviderPolicy.canBulkDownload(OfflineProvider.OPENSTREETMAP, countryEstimate.areaKm2),
        )
        val reason = OfflineProviderPolicy.rejectionReason(OfflineProvider.OPENSTREETMAP, country, czech = false)
        assertTrue(reason != null && reason.contains("2500"), reason ?: "")
        val czReason = OfflineProviderPolicy.rejectionReason(OfflineProvider.OPENSTREETMAP, country, czech = true)
        assertTrue(czReason != null && czReason.contains("2500"), czReason ?: "")
        // Antimeridian-spanning small bounds measure the short way around (~0.02° wide).
        val dateline = OfflineRegionEstimator.areaKm2(bounds(0.01, -179.99, 0.0, 179.99))
        assertTrue(dateline < 30.0, "179.99..-179.99 is ~0.02° wide, got $dateline km²")
    }

    private fun region(
        id: String = "r1",
        status: OfflineRegionStatus = OfflineRegionStatus.ESTIMATED,
        actualBytes: Long = 0L,
        downloadedAt: Long? = null,
    ) = OfflineRegion(
        id = id, name = "Olomouc", bounds = small, status = status,
        estimatedBytes = OfflineRegionEstimator.estimate(small).estimatedBytes,
        actualBytes = actualBytes, downloadedAtMillis = downloadedAt,
    )

    @Test
    fun regionLifecycleDownloadCancelCompleteStaleRefreshDelete() {
        val now = 1_800_000_000_000L
        var regions = OfflineRegionStore.upsert(emptyList(), region())
        assertEquals(1, regions.size)

        // Download in progress with progress, then cancel → clean rollback (no corrupt READY).
        val downloading = regions.single().copy(status = OfflineRegionStatus.DOWNLOADING, progress = 0.42f)
        regions = OfflineRegionStore.upsert(regions, downloading)
        val cancelled = OfflineRegionStore.cancelled(regions.single())
        assertEquals(OfflineRegionStatus.CANCELLED, cancelled.status)
        assertEquals(0f, cancelled.progress)
        assertEquals(0L, cancelled.actualBytes)
        assertEquals(null, cancelled.downloadedAtMillis)
        regions = OfflineRegionStore.upsert(regions, cancelled)

        // Complete a download with real counts; actual bytes derive deterministically.
        val actual = OfflineRegionEstimator.actualBytes(roadWayCount = 120, signalCount = 40, cameraCount = 5)
        val ready = cancelled.copy(
            status = OfflineRegionStatus.READY, progress = 1f, actualBytes = actual,
            downloadedAtMillis = now, roadWayCount = 120, signalCount = 40, cameraCount = 5,
        )
        regions = OfflineRegionStore.upsert(regions, ready)
        assertEquals(actual, OfflineRegionStore.totalActualBytes(regions))
        assertFalse(ready.isStale(now + 29L * 86_400_000L))
        assertTrue(ready.isStale(now + 31L * 86_400_000L), "stale after 30 days")
        assertEquals(listOf(ready), OfflineRegionStore.staleRegions(regions, now + 31L * 86_400_000L))

        // Refresh re-downloads: DOWNLOADING again, then READY with a fresh timestamp.
        val refreshing = ready.copy(status = OfflineRegionStatus.DOWNLOADING, progress = 0.1f)
        val refreshed = refreshing.copy(
            status = OfflineRegionStatus.READY, progress = 1f, downloadedAtMillis = now + 31L * 86_400_000L,
        )
        assertFalse(refreshed.isStale(now + 31L * 86_400_000L))

        // Delete reclaims storage.
        val reclaimed = OfflineRegionStore.reclaimedBytes(regions, setOf("r1"))
        assertEquals(actual, reclaimed)
        regions = OfflineRegionStore.remove(regions, "r1")
        assertEquals(0L, OfflineRegionStore.totalActualBytes(regions))
        assertEquals(emptyList(), regions)

        // Failure keeps an explicit honest error, never a fake READY.
        val failed = OfflineRegionStore.failed(region(), "offline")
        assertEquals(OfflineRegionStatus.FAILED, failed.status)
        assertEquals("offline", failed.errorMessage)
    }

    @Test
    fun recoverInterruptedRollsBackStuckDownloadingOnly() {
        val now = 1_800_000_000_000L
        val stuck = region(status = OfflineRegionStatus.DOWNLOADING, downloadedAt = now)
            .copy(progress = 0.5f, roadWayCount = 42)
        val ready = region(id = "r2", status = OfflineRegionStatus.READY, actualBytes = 999L, downloadedAt = now)
        val recovered = OfflineRegionStore.recoverInterrupted(listOf(stuck, ready))
        assertEquals(OfflineRegionStatus.CANCELLED, recovered[0].status)
        assertEquals(0f, recovered[0].progress)
        assertEquals(0, recovered[0].roadWayCount)
        assertEquals(ready, recovered[1], "READY entries survive recovery untouched")
        assertEquals(
            recovered,
            OfflineRegionStore.recoverInterrupted(recovered),
            "recovery is idempotent on a clean list",
        )
    }

    @Test
    fun gridCellsStayBoundedAcrossNormalAndAntimeridianBounds() {
        val normal = OfflineRegionEstimator.gridCells(bounds(49.61, 17.26, 49.59, 17.24))
        assertTrue(normal.size in 1..OfflineRegionEstimator.MAX_CELLS, "normal: ${normal.size}")
        // A cap-sized region still grids to at most 16 cells (no 100s of queries).
        val capSized = OfflineRegionEstimator.gridCells(bounds(51.0, 18.0, 48.9, 15.9))
        assertEquals(OfflineRegionEstimator.MAX_CELLS, capSized.size)
        // Antimeridian: cells wrap, count stays bounded, coverage spans the short way.
        val dateline = OfflineRegionEstimator.gridCells(bounds(0.02, -179.98, -0.02, 179.98))
        assertTrue(dateline.size in 1..OfflineRegionEstimator.MAX_CELLS, "dateline: ${dateline.size}")
        assertTrue(dateline.any { it.west > 179.0 }, "crossing cells keep wrapped longitudes")
        assertTrue(dateline.all { it.north >= it.south && it.east != it.west })
    }

    @Test
    fun zeroSuccessfulCellsFailsInsteadOfMarkingReady() {
        val start = region(status = OfflineRegionStatus.DOWNLOADING)
        val failed = OfflineRegionStore.finishedDownload(
            start, succeededCells = 0, roadWayCount = 0, signalCount = 0, cameraCount = 0,
            nowMillis = 42L, failureMessage = "server unavailable",
        )
        assertEquals(OfflineRegionStatus.FAILED, failed.status)
        assertEquals("server unavailable", failed.errorMessage)
        assertEquals(null, failed.downloadedAtMillis)
        assertEquals(0f, failed.progress)
        val ready = OfflineRegionStore.finishedDownload(
            start, succeededCells = 3, roadWayCount = 10, signalCount = 2, cameraCount = 1,
            nowMillis = 42L, failureMessage = "unused",
        )
        assertEquals(OfflineRegionStatus.READY, ready.status)
        assertEquals(42L, ready.downloadedAtMillis)
        assertEquals(OfflineRegionEstimator.actualBytes(10, 2, 1), ready.actualBytes)
    }

    @Test
    fun regionJsonRoundTripAndContractAppendOnly() {
        val original = region(status = OfflineRegionStatus.READY, actualBytes = 12345L, downloadedAt = 42L)
            .copy(progress = 1f, roadWayCount = 7, signalCount = 3, cameraCount = 1, errorMessage = null)
        val restored = OfflineRegion.decode(original.encode())!!
        assertEquals(original, restored)
        assertEquals(null, OfflineRegion.decode(mapOf("name" to "no-id")))

        // offlineRegions was appended with default "[]" (G-4 keys follow it, append-only).
        assertEquals("[]", SettingsPreferenceContract.spec("offlineRegions")?.defaultValue)
        assertEquals("fuelGrade", SettingsPreferenceContract.specs.last().key)
        assertEquals("transitVehicleSource", SettingsPreferenceContract.specs[SettingsPreferenceContract.specs.lastIndex - 1].key)
        assertEquals("locationMarkerStyle", SettingsPreferenceContract.specs[SettingsPreferenceContract.specs.lastIndex - 6].key)
        assertEquals("travelMode", SettingsPreferenceContract.specs[SettingsPreferenceContract.specs.lastIndex - 8].key)
        assertEquals("offlineRegions", SettingsPreferenceContract.specs[SettingsPreferenceContract.specs.lastIndex - 15].key)
        assertTrue(SettingsPreferenceContract.validate())
        assertEquals("by_mode", SettingsPreferenceContract.spec("transitLineColorMode")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("speedingAlert")?.defaultValue)
    }
}
