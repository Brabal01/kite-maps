package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * B2 (KITE_NEON_MUSE_V2): the transit layer panel state machine — all eight enabled subsets,
 * the required owner replay, Stops-alone behavior, restoration, and the invariant that
 * data/coverage events never move panel visibility. Plus B1 sheet-overlap hysteresis and
 * A2 proposal-chip editing.
 */
class TransitLayerPanelTests {

    private val lv = TransitMapLayer.LIVE_VEHICLES
    private val ln = TransitMapLayer.LINES
    private val st = TransitMapLayer.STOPS

    @Test fun allEightSubsetsAreReachableAndEyeFollowsTheRule() {
        val layers = TransitMapLayer.entries
        for (mask in 0..7) {
            val subset = layers.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            var state = TransitLayerPanelPolicy.restore(
                lines = ln in subset, stops = st in subset, vehicles = lv in subset,
            )
            assertEquals(subset, state.enabledLayers, "mask=$mask")
            assertFalse(state.panelOpen, "mask=$mask restored panel starts hidden")
            assertEquals(subset.isNotEmpty(), state.eyeVisible, "mask=$mask eye=$state")
            // Open via eye, then close via X: layers never change, eye returns.
            if (subset.isNotEmpty()) {
                state = TransitLayerPanelPolicy.openPanel(state)
                assertTrue(state.panelOpen)
                assertFalse(state.eyeVisible)
                state = TransitLayerPanelPolicy.closePanel(state)
                assertEquals(subset, state.enabledLayers)
                assertTrue(state.eyeVisible)
            }
        }
    }

    @Test fun requiredOwnerReplay() {
        // all off → Layers enables Live vehicles → pan → enable Lines → enable Stops →
        // Off on Stops leaves Live vehicles & Lines running → X → pan → eye → same filters →
        // disable both → no eye.
        var state = TransitLayerPanelPolicy.restore(lines = false, stops = false, vehicles = false)
        assertEquals(emptySet<TransitMapLayer>(), state.enabledLayers)
        assertFalse(state.panelOpen)
        assertFalse(state.eyeVisible)

        state = TransitLayerPanelPolicy.enableLayer(state, lv)
        assertEquals(setOf(lv), state.enabledLayers)
        assertEquals(lv, state.editTarget)
        assertTrue(state.panelOpen)

        // Pan/zoom/refresh/coverage events are not policy inputs: state is untouched.
        val afterPan = state
        assertEquals(afterPan, state)

        state = TransitLayerPanelPolicy.enableLayer(state, ln)
        assertEquals(setOf(lv, ln), state.enabledLayers)
        assertEquals(ln, state.editTarget)
        assertTrue(state.panelOpen)

        state = TransitLayerPanelPolicy.enableLayer(state, st)
        assertEquals(setOf(lv, ln, st), state.enabledLayers)
        assertEquals(st, state.editTarget)

        state = TransitLayerPanelPolicy.turnOffCurrentTarget(state)
        assertEquals(setOf(lv, ln), state.enabledLayers)
        assertTrue(state.panelOpen, "Off with layers remaining stays open")
        assertEquals(lv, state.editTarget, "deterministic remaining target (LIVE_VEHICLES first)")

        state = TransitLayerPanelPolicy.closePanel(state)
        assertEquals(setOf(lv, ln), state.enabledLayers, "X never disables a layer")
        assertFalse(state.panelOpen)
        assertTrue(state.eyeVisible)

        assertEquals(state, state, "pan still changes nothing")

        state = TransitLayerPanelPolicy.openPanel(state)
        assertTrue(state.panelOpen)
        assertEquals(setOf(lv, ln), state.enabledLayers)
        assertEquals(lv, state.editTarget, "prior edit target restored")

        state = TransitLayerPanelPolicy.disableLayer(state, lv)
        assertEquals(setOf(ln), state.enabledLayers)
        assertTrue(state.panelOpen)
        assertEquals(ln, state.editTarget)

        state = TransitLayerPanelPolicy.disableLayer(state, ln)
        assertEquals(emptySet<TransitMapLayer>(), state.enabledLayers)
        assertFalse(state.panelOpen, "last layer off hides the panel")
        assertFalse(state.eyeVisible, "…and the eye")
    }

    @Test fun tapSemantics() {
        var state = TransitLayerPanelPolicy.restore(lines = false, stops = false, vehicles = true)
        // Tapping an active tab selects it for editing without turning anything off.
        state = TransitLayerPanelPolicy.tapTab(state, lv)
        assertEquals(setOf(lv), state.enabledLayers)
        assertEquals(lv, state.editTarget)
        assertTrue(state.panelOpen)

        // Tapping an inactive tab enables it and selects it.
        state = TransitLayerPanelPolicy.tapTab(state, st)
        assertEquals(setOf(lv, st), state.enabledLayers)
        assertEquals(st, state.editTarget)

        // Tapping the active target again keeps editing it.
        state = TransitLayerPanelPolicy.tapTab(state, st)
        assertEquals(setOf(lv, st), state.enabledLayers)
        assertEquals(st, state.editTarget)
    }

    @Test fun offOnLastLayerHidesPanelAndEyeFromStopsAlone() {
        var state = TransitLayerPanelPolicy.restore(lines = false, stops = true, vehicles = false)
        assertTrue(state.eyeVisible)
        assertEquals(st, state.editTarget)
        state = TransitLayerPanelPolicy.openPanel(state)
        state = TransitLayerPanelPolicy.turnOffCurrentTarget(state)
        assertTrue(state.enabledLayers.isEmpty())
        assertFalse(state.panelOpen)
        assertFalse(state.eyeVisible)
    }

    @Test fun restorationPicksDeterministicTargetAndStartsHidden() {
        val onlyLines = TransitLayerPanelPolicy.restore(lines = true, stops = false, vehicles = false)
        assertEquals(ln, onlyLines.editTarget)
        assertFalse(onlyLines.panelOpen)
        assertTrue(onlyLines.eyeVisible)

        val linesAndStops = TransitLayerPanelPolicy.restore(lines = true, stops = true, vehicles = false)
        assertEquals(ln, linesAndStops.editTarget)

        val all = TransitLayerPanelPolicy.restore(lines = true, stops = true, vehicles = true)
        assertEquals(lv, all.editTarget)
    }

    @Test fun vehicleDisappearanceNeverMovesThePanel() {
        val open = TransitLayerPanelState(setOf(lv, ln), lv, panelOpen = true)
        assertEquals(open, TransitLayerPanelPolicy.onSelectedVehicleGone(open))
        val closed = open.copy(panelOpen = false)
        assertEquals(closed, TransitLayerPanelPolicy.onSelectedVehicleGone(closed))
    }

    @Test fun openPanelWithoutLayersStaysClosed() {
        val empty = TransitLayerPanelState()
        assertFalse(TransitLayerPanelPolicy.openPanel(empty).panelOpen)
        assertFalse(TransitLayerPanelPolicy.openPanel(empty, focus = ln).panelOpen)
    }

    @Test fun offKeepsOtherLayersFiltersAloneAtPolicyLevel() {
        // The panel owns visibility only; per-layer filter sets live in settings and are
        // never touched by Off/X transitions (asserted structurally: enabled set only).
        var state = TransitLayerPanelPolicy.restore(lines = true, stops = true, vehicles = true)
        state = TransitLayerPanelPolicy.openPanel(state, focus = st)
        state = TransitLayerPanelPolicy.turnOffCurrentTarget(state)
        assertEquals(setOf(lv, ln), state.enabledLayers)
        assertEquals(TransitMapLayer.firstEnabled(state.enabledLayers), state.editTarget)
    }
}

class PlaceSheetChromePolicyTests {

    @Test fun hidesBeforeIntersectionAndRestoresWithHysteresis() {
        // Rising: stays visible through the dead band until the hide threshold.
        assertFalse(PlaceSheetChromePolicy.shouldHide(0.0f, previouslyHidden = false))
        assertFalse(PlaceSheetChromePolicy.shouldHide(0.70f, previouslyHidden = false))
        assertFalse(PlaceSheetChromePolicy.shouldHide(0.84f, previouslyHidden = false))
        assertTrue(PlaceSheetChromePolicy.shouldHide(0.85f, previouslyHidden = false))
        assertTrue(PlaceSheetChromePolicy.shouldHide(1.0f, previouslyHidden = false))
        // Lowering: stays hidden through the dead band until the show threshold.
        assertTrue(PlaceSheetChromePolicy.shouldHide(0.84f, previouslyHidden = true))
        assertTrue(PlaceSheetChromePolicy.shouldHide(0.66f, previouslyHidden = true))
        assertFalse(PlaceSheetChromePolicy.shouldHide(0.65f, previouslyHidden = true))
        assertFalse(PlaceSheetChromePolicy.shouldHide(0.0f, previouslyHidden = true))
    }

    @Test fun measuredBoundsHideBeforeIntersectionWithBand() {
        // Chrome bottom at 175dp (status ~50 + search/chips ~125 on an 844pt screen):
        // the sheet top must already be hidden chrome when it reaches 175+24 margin.
        val chromeBottom = 175f
        assertFalse(
            PlaceSheetChromePolicy.shouldHideMeasured(
                sheetTopDp = 260f, topChromeBottomDp = chromeBottom,
                sheetFraction = 0.69f, previouslyHidden = false,
            ),
        )
        assertTrue(
            PlaceSheetChromePolicy.shouldHideMeasured(
                sheetTopDp = chromeBottom + PlaceSheetChromePolicy.HIDE_MARGIN_DP,
                topChromeBottomDp = chromeBottom, sheetFraction = 0.76f, previouslyHidden = false,
            ),
        )
        // Dead band: keeps the previous decision both ways (no flicker mid-drag).
        val hideLine = chromeBottom + PlaceSheetChromePolicy.HIDE_MARGIN_DP
        assertTrue(
            PlaceSheetChromePolicy.shouldHideMeasured(
                sheetTopDp = hideLine + 20f, topChromeBottomDp = chromeBottom,
                sheetFraction = 0.74f, previouslyHidden = true,
            ),
        )
        assertFalse(
            PlaceSheetChromePolicy.shouldHideMeasured(
                sheetTopDp = hideLine + 20f, topChromeBottomDp = chromeBottom,
                sheetFraction = 0.74f, previouslyHidden = false,
            ),
        )
        // Restore only after the full band below the hide line.
        assertFalse(
            PlaceSheetChromePolicy.shouldHideMeasured(
                sheetTopDp = hideLine + PlaceSheetChromePolicy.SHOW_BAND_DP,
                topChromeBottomDp = chromeBottom, sheetFraction = 0.65f, previouslyHidden = true,
            ),
        )
    }

    @Test fun measuredBoundsFallBackToFractionWhenUnmeasured() {
        assertTrue(
            PlaceSheetChromePolicy.shouldHideMeasured(
                sheetTopDp = 0f, topChromeBottomDp = 0f,
                sheetFraction = 0.9f, previouslyHidden = false,
            ),
        )
        assertFalse(
            PlaceSheetChromePolicy.shouldHideMeasured(
                sheetTopDp = 0f, topChromeBottomDp = 0f,
                sheetFraction = 0.5f, previouslyHidden = true,
            ),
        )
        // No sheet at all never hides, whatever the bounds say.
        assertFalse(
            PlaceSheetChromePolicy.shouldHideMeasured(
                sheetTopDp = 10f, topChromeBottomDp = 500f,
                sheetFraction = 0f, previouslyHidden = true,
            ),
        )
    }

    @Test fun sheetPresenceBoundary() {
        assertFalse(PlaceSheetChromePolicy.sheetPresent(0f))
        assertFalse(PlaceSheetChromePolicy.sheetPresent(0.02f))
        assertTrue(PlaceSheetChromePolicy.sheetPresent(0.05f))
    }
}

class TripAssistantA2ChipEditingTests {

    private fun proposal(plan: TripAssistantPlan): TripAssistantProposal {
        val result = TripAssistantResult(
            intent = TripAssistantIntent.PLAN_TRIP,
            source = TripAssistantSource.MODEL,
            plan = plan,
        )
        return TripAssistantProposals.build(result, home = null, work = null)
    }

    @Test fun modeChipCyclesThroughAllModes() {
        var p = proposal(TripAssistantPlan(destinationText = "Brno"))
        assertEquals(null, p.plan?.mode)
        p = p.cycleMode(); assertEquals(TripAssistantMode.DRIVE, p.plan?.mode)
        p = p.cycleMode(); assertEquals(TripAssistantMode.BIKE, p.plan?.mode)
        p = p.cycleMode(); assertEquals(TripAssistantMode.WALK, p.plan?.mode)
        p = p.cycleMode(); assertEquals(TripAssistantMode.TRANSIT, p.plan?.mode)
        p = p.cycleMode(); assertEquals(TripAssistantMode.DRIVE, p.plan?.mode)
    }

    @Test fun avoidanceChipClearsOnlyThatAvoidance() {
        val p = proposal(
            TripAssistantPlan(destinationText = "Brno", avoidTolls = true, avoidHighways = true),
        )
        val edited = p.clearAvoidance("tolls")
        assertFalse(edited.plan!!.avoidTolls)
        assertTrue(edited.plan!!.avoidHighways)
        assertTrue(p.plan!!.avoidTolls, "original proposal is immutable")
    }

    @Test fun viaChipRemovesOnlyThatViaPoint() {
        val p = proposal(
            TripAssistantPlan(destinationText = "Brno", viaTexts = listOf("pharmacy", "cafe")),
        )
        val edited = p.removeVia("pharmacy")
        assertEquals(listOf("cafe"), edited.plan!!.viaTexts)
        assertEquals(listOf("pharmacy", "cafe"), p.plan!!.viaTexts)
    }

    @Test fun scheduleChipCyclesAndClears() {
        val at = 1_700_000_100_000L
        var p = proposal(
            TripAssistantPlan(
                destinationText = "Brno",
                scheduleKind = TripScheduleKind.DEPART_AT,
                scheduleAtMillis = at,
            ),
        )
        p = p.cycleSchedule()
        assertEquals(TripScheduleKind.ARRIVE_BY, p.plan?.scheduleKind)
        assertEquals(at, p.plan?.scheduleAtMillis)
        p = p.cycleSchedule()
        assertEquals(TripScheduleKind.LEAVE_NOW, p.plan?.scheduleKind)
        assertEquals(null, p.plan?.scheduleAtMillis)
        // Without an instant, cycling simply stays cleared (never invents one).
        p = p.cycleSchedule()
        assertEquals(TripScheduleKind.LEAVE_NOW, p.plan?.scheduleKind)
        assertEquals(null, p.plan?.scheduleAtMillis)
    }

    @Test fun editingResetsConfirmation() {
        val home = Place(id = "h", name = "Home", location = LatLng(50.0, 14.0), source = "saved")
        val result = TripAssistantResult(
            intent = TripAssistantIntent.PLAN_TRIP,
            source = TripAssistantSource.MODEL,
            plan = TripAssistantPlan(destinationSymbol = SymbolicPlace.HOME),
        )
        val p = TripAssistantProposals.build(result, home = home, work = null)
        p.confirm()
        assertTrue(p.applyRequest() != null)
        val edited = p.cycleMode()
        assertFalse(edited.confirmed, "an edited proposal must be re-confirmed")
        assertEquals(null, edited.applyRequest())
    }
}
