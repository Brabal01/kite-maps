package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage E (KITE_NEON_MUSE_V2): compact-bar metric shedding (End never shed), expanded
 * 4-primary + grouped More completeness, single-owner overlay presentation, and All-steps
 * original-index mapping across merges/passed/roundabouts/stale generations.
 */
class StageECompactBarTests {

    @Test fun endSurvivesAtEveryWidthAndTextScale() {
        for (width in listOf(320f, 375f, 390f, 430f)) {
            for (scale in listOf(1.0f, 1.3f, 1.6f, 2.0f)) {
                val layout = NavCompactBarPolicy.layout(width, scale, arrived = false)
                assertTrue(layout.showEnd, "End must never be shed w=$width scale=$scale")
            }
        }
    }

    @Test fun optionalMetricsShedBeforeActions() {
        assertTrue(NavCompactBarPolicy.layout(390f, 1.0f, arrived = false).showOptionalMetrics)
        assertFalse(NavCompactBarPolicy.layout(320f, 1.0f, arrived = false).showOptionalMetrics)
        assertFalse(NavCompactBarPolicy.layout(390f, 2.0f, arrived = false).showOptionalMetrics)
        assertFalse(NavCompactBarPolicy.layout(430f, 1.0f, arrived = true).showEnd)
    }
}

class StageEExpandedGroupingTests {

    @Test fun primaryIsTheFourDefaultsWhenAvailable() {
        val all = NavTripActions.actions(TravelMode.DRIVE, quickControls = true)
        assertEquals(
            listOf(
                NavTripActionId.OTHER_ROUTES,
                NavTripActionId.ADD_STOP,
                NavTripActionId.STOPS_ITINERARY,
                NavTripActionId.ALL_STEPS,
            ),
            NavTripActionGroups.primary(all),
        )
    }

    @Test fun primaryRespectsModeAvailability() {
        // Walk has no live alternatives in this policy set? OTHER_ROUTES is included when supported.
        val walk = NavTripActions.actions(TravelMode.WALK, quickControls = false)
        val primary = NavTripActionGroups.primary(walk)
        assertEquals(
            NavTripActionGroups.PRIMARY_DEFAULT.filter { it in walk },
            primary,
        )
        assertTrue(primary.size <= 4)
    }

    @Test fun primaryPlusMorePartitionsEveryActionExactlyOnce() {
        for (mode in TravelMode.entries) {
            for (quick in listOf(true, false)) {
                val all = NavTripActions.actions(mode, quickControls = quick)
                val primary = NavTripActionGroups.primary(all)
                val more = NavTripActionGroups.moreBySection(all).values.flatten()
                assertEquals(all.toSet(), (primary + more).toSet(), "$mode quick=$quick")
                assertEquals(primary.size + more.size, all.size, "no duplicates $mode/$quick")
            }
        }
    }

    @Test fun moreSectionsCoverRouteGuidanceSharingMap() {
        val all = NavTripActions.actions(TravelMode.DRIVE, quickControls = false)
        val bySection = NavTripActionGroups.moreBySection(all)
        assertTrue(NavTripActionId.ROUTE_OVERVIEW in bySection.getValue(NavTripActionGroups.Section.ROUTE))
        assertTrue(NavTripActionId.SEARCH_ALONG in bySection.getValue(NavTripActionGroups.Section.ROUTE))
        assertTrue(NavTripActionId.PAUSE_RESUME in bySection.getValue(NavTripActionGroups.Section.GUIDANCE))
        assertTrue(NavTripActionId.VOICE in bySection.getValue(NavTripActionGroups.Section.GUIDANCE))
        assertTrue(NavTripActionId.SHARE_ETA in bySection.getValue(NavTripActionGroups.Section.SHARING))
        assertTrue(NavTripActionId.MAP_LAYERS in bySection.getValue(NavTripActionGroups.Section.MAP))
        assertTrue(NavTripActionId.MY_LOCATION in bySection.getValue(NavTripActionGroups.Section.MAP))
    }
}

class StageEOverlayPresentationTests {

    @Test fun exactlyOneKindWinsByPriority() {
        assertEquals(
            NavOverlayKind.ITINERARY,
            NavOverlayPresentation.resolve(itineraryOpen = true, alternativesOpen = true, showSteps = true),
        )
        assertEquals(
            NavOverlayKind.ALTERNATIVES,
            NavOverlayPresentation.resolve(alternativesOpen = true, showSteps = true, showAlong = true),
        )
        assertEquals(
            NavOverlayKind.ALL_STEPS,
            NavOverlayPresentation.resolve(showSteps = true, showAlong = true, addingStop = true),
        )
        assertEquals(
            NavOverlayKind.ALONG_ROUTE,
            NavOverlayPresentation.resolve(showAlong = true, addingStop = true),
        )
        assertEquals(NavOverlayKind.NONE, NavOverlayPresentation.resolve())
    }

    @Test fun backClosesCurrentLevelOnly() {
        for (kind in NavOverlayKind.entries) {
            assertEquals(kind != NavOverlayKind.NONE, NavOverlayPresentation.backClosesOverlay(kind), kind.name)
        }
    }
}

class StageEStepsDisplayTests {

    private fun maneuver(text: String, silent: Boolean = false, leavesRoundabout: Boolean = false, distance: Double = 100.0) =
        Maneuver(
            type = ManeuverType.STRAIGHT,
            instruction = text,
            location = LatLng(50.0, 14.0),
            alongMeters = 0.0,
            distanceMeters = distance,
            silent = silent,
            leavesRoundabout = leavesRoundabout,
        )

    private fun route(vararg maneuvers: Maneuver) = Route(
        mode = TravelMode.DRIVE,
        polyline = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.05)),
        distanceMeters = 5_000.0,
        typicalSeconds = 780.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = maneuvers.toMutableList(),
        source = "osm",
        id = "route-e3",
    )

    @Test fun silentMergesKeepOriginalIndicesOfShownRows() {
        val r = route(
            maneuver("Head north"),
            maneuver("Continue", silent = true, distance = 50.0),
            maneuver("Turn left", distance = 200.0),
            maneuver("Arrive", distance = 0.0),
        )
        val rows = UpcomingSteps.displayRows(r)
        assertEquals(listOf(0, 2, 3), rows.map { it.originalIndex })
        assertEquals(150.0, rows[0].distanceMeters, "silent distance folds into the previous row")
        assertEquals(200.0, rows[1].distanceMeters)
    }

    @Test fun leadingSilentsDropAndFromOffsetIsHonored() {
        val r = route(
            maneuver("Start silent", silent = true),
            maneuver("Turn right"),
            maneuver("Turn left"),
        )
        assertEquals(listOf(1, 2), UpcomingSteps.displayRows(r).map { it.originalIndex })
        assertEquals(listOf(2), UpcomingSteps.displayRows(r, from = 2).map { it.originalIndex })
        assertTrue(UpcomingSteps.displayRows(r, from = 99).isEmpty())
    }

    @Test fun roundaboutExitKeepsItsOwnRowAtRealIndex() {
        val r = route(
            maneuver("Enter roundabout"),
            maneuver("Leave roundabout", leavesRoundabout = true),
            maneuver("Arrive"),
        )
        val rows = UpcomingSteps.displayRows(r)
        assertEquals(listOf(0, 1, 2), rows.map { it.originalIndex })
    }

    @Test fun tapGuardRejectsStaleGenerationSilentAndOutOfRange() {
        val r = route(maneuver("A"), maneuver("B", silent = true), maneuver("C"))
        assertEquals(2, UpcomingSteps.validTapIndex(r, 2, generationAtDisplay = 5, currentGeneration = 5))
        assertNull(UpcomingSteps.validTapIndex(r, 2, generationAtDisplay = 5, currentGeneration = 6))
        assertNull(UpcomingSteps.validTapIndex(r, 1, generationAtDisplay = 5, currentGeneration = 5))
        assertNull(UpcomingSteps.validTapIndex(r, 99, generationAtDisplay = 5, currentGeneration = 5))
        assertNull(UpcomingSteps.validTapIndex(r, -1, generationAtDisplay = 5, currentGeneration = 5))
    }

    @Test fun passedStepsPreviewToNothingViaPreviewTarget() {
        val shown = listOf(0, 2, 3)
        // Live position is shown-index 1 (maneuver 2): tapping it or anything before is inert.
        assertNull(UpcomingSteps.previewTarget(shown, livePos = 1, tappedIndex = 2))
        assertNull(UpcomingSteps.previewTarget(shown, livePos = 1, tappedIndex = 0))
        assertEquals(3, UpcomingSteps.previewTarget(shown, livePos = 1, tappedIndex = 3))
    }
}
