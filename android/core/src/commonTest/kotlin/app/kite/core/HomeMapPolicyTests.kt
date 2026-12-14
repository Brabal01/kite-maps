package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage A-2 + B pure policies: B2 shortcut order, B3 transit status, B4 chrome, B5 reset, B6 priority, B7 pressed point, B8 measure, B9 fit. */
class HomeMapPolicyTests {

    // B2 ---------------------------------------------------------------------------

    @Test
    fun shortcutParseFallsBackAndCompletes() {
        assertEquals(QuickShortcuts.DEFAULT_ORDER, QuickShortcuts.parse(null))
        assertEquals(QuickShortcuts.DEFAULT_ORDER, QuickShortcuts.parse(""))
        assertEquals(QuickShortcuts.DEFAULT_ORDER, QuickShortcuts.parse("garbage,,home"))
        // Unknown/duplicate dropped, missing appended in default order.
        assertEquals(
            listOf(QuickShortcutId.FOOD, QuickShortcutId.HOME, QuickShortcutId.WORK, QuickShortcutId.PARKING, QuickShortcutId.FUEL, QuickShortcutId.MORE),
            QuickShortcuts.parse("FOOD,HOME,FOOD,nope"),
        )
    }

    @Test
    fun shortcutSerializeRoundTripsAndMoveClamps() {
        val order = listOf(QuickShortcutId.MORE, QuickShortcutId.HOME, QuickShortcutId.WORK, QuickShortcutId.PARKING, QuickShortcutId.FUEL, QuickShortcutId.FOOD)
        assertEquals(order, QuickShortcuts.parse(QuickShortcuts.serialize(order)))
        assertEquals("HOME,WORK,PARKING,FUEL,FOOD,MORE", QuickShortcuts.serialize(QuickShortcuts.DEFAULT_ORDER))
        // Move earlier/later; edges clamp without dropping anything.
        val moved = QuickShortcuts.move(QuickShortcuts.DEFAULT_ORDER, QuickShortcutId.PARKING, -1)
        assertEquals(QuickShortcutId.PARKING, moved[1])
        assertEquals(QuickShortcuts.DEFAULT_ORDER, QuickShortcuts.move(QuickShortcuts.DEFAULT_ORDER, QuickShortcutId.HOME, -1))
        assertEquals(QuickShortcuts.DEFAULT_ORDER, QuickShortcuts.move(QuickShortcuts.DEFAULT_ORDER, QuickShortcutId.MORE, 1))
        assertEquals(QuickShortcuts.DEFAULT_ORDER, QuickShortcuts.reset())
        assertEquals(QuickShortcuts.DEFAULT_ORDER.size, moved.toSet().size)
    }

    // B3 ---------------------------------------------------------------------------

    @Test
    fun transitStatusStatesStayDistinct() {
        fun resolve(
            enabled: Boolean = true, loading: Boolean = false, count: Int = 0,
            staleOnly: Boolean = false, source: Boolean = true, failed: Boolean = false,
        ) = TransitControl.resolve(enabled, loading, count, staleOnly, source, failed)

        assertEquals(TransitControlStatus.OFF, resolve(enabled = false))
        assertEquals(TransitControlStatus.LOADING, resolve(loading = true, count = 5))
        assertEquals(TransitControlStatus.NO_FEED, resolve(source = false))
        assertEquals(TransitControlStatus.UNAVAILABLE, resolve(failed = true))
        assertEquals(TransitControlStatus.STALE, resolve(count = 3, staleOnly = true))
        assertEquals(TransitControlStatus.LIVE, resolve(count = 3))
        assertEquals(TransitControlStatus.EMPTY, resolve(count = 0))
    }

    @Test
    fun transitFeedStateMatrixCoversZoomStaleEmptyNoFeedUnavailable() {
        fun resolve(
            enabled: Boolean = true, loading: Boolean = false, count: Int = 0,
            staleOnly: Boolean = false, source: Boolean = true, failed: Boolean = false, zoomTooLow: Boolean = false,
        ) = TransitControl.resolve(enabled, loading, count, staleOnly, source, failed, zoomTooLow)

        // Zoom floor is its own state — not EMPTY, not NO_FEED (Carbon review fix 3).
        assertEquals(TransitControlStatus.ZOOM_IN, resolve(zoomTooLow = true))
        assertEquals(TransitControlStatus.ZOOM_IN, resolve(zoomTooLow = true, count = 2),
            "below the cell zoom no count can be trusted as live")
        // Failed fetch outranks zoom; no-feed outranks failure (Transitous has no live feed at all).
        assertEquals(TransitControlStatus.UNAVAILABLE, resolve(failed = true, zoomTooLow = true))
        assertEquals(TransitControlStatus.NO_FEED, resolve(source = false, failed = true))
        assertEquals(TransitControlStatus.NO_FEED, resolve(source = false, count = 0),
            "successful-but-empty with a usable source is EMPTY (below), without one is NO_FEED")
        assertEquals(TransitControlStatus.EMPTY, resolve(count = 0, source = true, failed = false))
        // Stale-only requires held-but-stale rows; fresh count wins over stale rows.
        assertEquals(TransitControlStatus.STALE, resolve(count = 0, staleOnly = true))
        assertEquals(TransitControlStatus.LIVE, resolve(count = 2, staleOnly = false))
        assertEquals(TransitControlStatus.LOADING, resolve(loading = true, zoomTooLow = true),
            "an in-flight fetch outranks the zoom state")
        assertEquals(TransitControlStatus.OFF, resolve(enabled = false, loading = true, count = 9))
    }

    // B4 ---------------------------------------------------------------------------

    @Test
    fun chromeAutoHideOnlyOnPlainExplorationMap() {
        assertTrue(ChromePolicy.shouldAutoHide(hasSheet = false, focused = false, navigating = false))
        assertFalse(ChromePolicy.shouldAutoHide(hasSheet = true, focused = false, navigating = false))
        assertFalse(ChromePolicy.shouldAutoHide(hasSheet = false, focused = true, navigating = false))
        assertFalse(ChromePolicy.shouldAutoHide(hasSheet = false, focused = false, navigating = true))
    }

    // B5 ---------------------------------------------------------------------------

    @Test
    fun layerResetDefaultsCoverAllLayerSwitches() {
        val d = LayerReset.defaults
        assertEquals(false, d["satellite"])
        assertEquals(true, d["satelliteLabels"])
        assertEquals(true, d["traffic"])
        assertEquals(true, d["speedCameras"])
        assertEquals(false, d["transitLines"])
        assertEquals(false, d["transitVehicles"])
        assertEquals(16, d.size)
        assertTrue(d.values.all { true })
    }

    // B6 ---------------------------------------------------------------------------

    @Test
    fun annotationPriorityRanksRouteAndSelectedAbovePassive() {
        assertTrue(AnnotationPriority.rankFor("route-main") > AnnotationPriority.rankFor("cam-1"))
        assertTrue(AnnotationPriority.rankFor("cam-1") > AnnotationPriority.rankFor("stop-9"))
        assertTrue(AnnotationPriority.rankFor("stop-9") > AnnotationPriority.rankFor("poi-9"))
        assertEquals(AnnotationPriority.SELECTED, AnnotationPriority.rankFor("poi-x", selected = true))
        assertEquals(AnnotationPriority.SELECTED, AnnotationPriority.rankFor("anything", selected = true))

        val pins = listOf("poi-1", "cam-1", "route-a", "stop-2", "poi-3")
        val sorted = AnnotationPriority.sortedForDisplay(pins) { AnnotationPriority.rankFor(it) }
        assertEquals(listOf("poi-1", "poi-3", "stop-2", "cam-1", "route-a"), sorted,
            "ascending with stable order inside a rank: winners drawn last (on top)")
    }

    // B7 ---------------------------------------------------------------------------

    @Test
    fun pressedPointPreservesExactCoordinateAndLabel() {
        val point = LatLng(49.59301, 17.25102)
        val pressed = PressedPoint(point)
        // The exact pressed LatLng is retained verbatim — a later camera move cannot rewrite it.
        assertEquals(point, pressed.point)
        assertEquals("49.59301, 17.25102", pressed.coordinateLabel)
    }

    // B8 ---------------------------------------------------------------------------

    @Test
    fun measurePathCumulativeUndoClearAndJitterGuard() {
        val a = LatLng(0.0, 0.0)
        val b = LatLng(0.0, 0.01) // ~1113m at the equator
        val c = LatLng(0.01, 0.01)
        val path = MeasurePath()
        assertEquals(0.0, path.meters)
        assertTrue(path.addPoint(a))
        assertFalse(path.addPoint(a.copy(lat = a.lat + 0.000001)), "sub-metre jitter tap rejected")
        assertEquals(1, path.points.size)
        assertTrue(path.addPoint(b))
        val leg1 = path.meters
        assertTrue(leg1 > 1000.0 && leg1 < 1200.0, "leg A->B ≈1113m was $leg1")
        assertTrue(path.addPoint(c))
        assertTrue(path.meters > leg1 + 1000.0, "cumulative total grows with the third point")
        assertTrue(path.undo())
        assertEquals(leg1, path.meters, "undo drops the last leg exactly")
        assertTrue(path.undo())
        assertEquals(0.0, path.meters)
        assertEquals(1, path.points.size)
        assertTrue(path.undo(), "undoing the single remaining point empties the path")
        assertFalse(path.undo(), "undo on empty path is a no-op false")
        assertTrue(path.addPoint(b))
        path.clear()
        assertEquals(0, path.points.size)
        assertEquals(0.0, path.meters)
    }

    // B9 ---------------------------------------------------------------------------

    @Test
    fun visibleRectFitRespectsManualCameraAndClampsObstructions() {
        assertNull(VisibleRectFit.padding(390f, 844f, 120f, 300f, 40f, manualCameraOwned = true),
            "manual camera ownership: no fit steals the camera")

        val normal = VisibleRectFit.padding(390f, 844f, topObstructionDp = 120f, bottomObstructionDp = 300f, sideInsetDp = 40f, manualCameraOwned = false)
        assertNotNull(normal)
        assertEquals(40f, normal.left); assertEquals(40f, normal.right)
        assertEquals(120f, normal.top); assertEquals(300f, normal.bottom)
        assertTrue(844f - normal.top - normal.bottom >= 844f * 0.25f)

        // Keyboard + sheet taller than the viewport: obstructions shrink proportionally so at
        // least 15% of the height stays visible (expanded sheets are respected up to 85%).
        val squeezed = VisibleRectFit.padding(390f, 400f, topObstructionDp = 300f, bottomObstructionDp = 500f, sideInsetDp = 40f, manualCameraOwned = false)
        assertNotNull(squeezed)
        assertTrue(squeezed.top + squeezed.bottom <= 400f * 0.85f + 0.001f,
            "obstructions clamped to 85%: ${squeezed.top}+${squeezed.bottom}")
        assertTrue(400f - squeezed.top - squeezed.bottom >= 60f)

        // Negative insets never invert the rect.
        val negative = VisibleRectFit.padding(390f, 844f, -50f, -50f, -10f, manualCameraOwned = false)
        assertNotNull(negative)
        assertEquals(0f, negative.top); assertEquals(0f, negative.bottom); assertEquals(0f, negative.left)
    }
}
