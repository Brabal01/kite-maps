package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage A: deterministic snapshot normalization and differential overlay reconciliation.
 * The same rules are mirrored by `App/Sources/AppleMapHost.swift`; these tests are the contract.
 */
class AuroraStageAOverlayPlanTests {
    private fun line(
        id: String,
        revision: Long = 1L,
        points: Int = 2,
        valid: Boolean = true,
    ) = MapOverlayLine(
        id = id,
        role = MapOverlayPlanner.roleOf(id),
        revision = revision,
        pointCount = points,
        geometryValid = valid,
    )

    private fun snapshot(
        activeId: String = "route-main-A",
        activeRevision: Long = 1L,
        previewRevision: Long? = 12L,
        alternatives: List<String> = listOf("alt-a", "alt-b"),
        withTraffic: Boolean = true,
    ): List<MapOverlayLine> = buildList {
        add(line("transit-line-1"))
        alternatives.forEach { add(line(it)) }
        add(line(activeId, revision = activeRevision, points = 40))
        if (withTraffic) add(line("traffic-0", revision = activeRevision, points = 12))
        if (previewRevision != null) add(line("preview-highlight", revision = previewRevision, points = 14))
    }

    /** Applies a plan the way the native host does: only touched objects change identity/order. */
    private class FakeHost {
        var rendered = emptyList<MapOverlayRendered>()
            private set
        val plans = mutableListOf<MapOverlayPlan>()

        fun apply(incoming: List<MapOverlayLine>): MapOverlayPlan {
            val plan = MapOverlayPlanner.plan(rendered, incoming)
            // The host keeps untouched overlays, recreates added/changed ones, removes stale ones,
            // then enforces the desired owned order with object-based APIs.
            rendered = plan.ordered.map { MapOverlayRendered(it.id, it.revision, it.pointCount) }
            plans += plan
            assertEquals(plan.ordered.map { it.id }, rendered.map { it.id })
            assertInvariants(plan.ordered)
            return plan
        }

        fun assertInvariants(lines: List<MapOverlayLine>) {
            val ids = lines.map { it.id }
            assertEquals(ids.size, ids.toSet().size, "no duplicate overlay ids")
            assertTrue(MapOverlayPlanner.hasValidOrder(lines), "draw order invariant: $ids")
            assertTrue(lines.count { it.role == MapOverlayRole.ACTIVE_ROUTE } <= 1, "at most one active route")
            val active = lines.indexOfFirst { it.role == MapOverlayRole.ACTIVE_ROUTE }
            if (active >= 0) {
                assertTrue(
                    lines.filterIndexed { i, _ -> i < active }.all { it.role != MapOverlayRole.MANEUVER },
                    "maneuver highlight must stay above the active route",
                )
                assertTrue(
                    lines.filterIndexed { i, _ -> i > active }.all { it.role != MapOverlayRole.ALTERNATIVE },
                    "alternatives must stay below the active route",
                )
            }
        }

        /** `preferredConfiguration` may drop every native object without changing the snapshot. */
        fun dropAll() {
            rendered = emptyList()
        }
    }

    @Test
    fun zeroOverlaysProduceAnEmptyPlan() {
        val host = FakeHost()
        val plan = host.apply(emptyList())
        assertTrue(plan.ordered.isEmpty())
        assertTrue(plan.added.isEmpty())
        assertTrue(plan.changed.isEmpty())
        assertTrue(plan.removed.isEmpty())
        assertFalse(plan.orderChanged)
    }

    @Test
    fun oneOverlayIsAddedAloneAndStaysStable() {
        val host = FakeHost()
        val first = host.apply(listOf(line("route-main-A")))
        assertEquals(listOf("route-main-A"), first.added)
        assertEquals(1, first.mutationCount)
        val second = host.apply(listOf(line("route-main-A")))
        assertTrue(second.added.isEmpty())
        assertTrue(second.changed.isEmpty())
        assertFalse(second.orderChanged)
        assertEquals(0, second.mutationCount)
    }

    @Test
    fun rapidAToBToEmptyToAOnlyTouchesTheChangedRoles() {
        val host = FakeHost()
        val a1 = host.apply(snapshot(activeId = "route-main-A", activeRevision = 1L))
        assertEquals(listOf("route-main-A"), a1.added.filter { it.startsWith("route-main-") })

        val b = host.apply(snapshot(activeId = "route-main-B", activeRevision = 2L))
        assertTrue("route-main-A" in b.removed)
        assertTrue("route-main-B" in b.added)
        assertTrue(b.added.none { it.startsWith("alt-") || it.startsWith("traffic-") })

        val empty = host.apply(emptyList())
        assertTrue("route-main-B" in empty.removed)
        assertTrue(empty.ordered.isEmpty())

        val back = host.apply(snapshot(activeId = "route-main-A", activeRevision = 3L))
        assertTrue("route-main-A" in back.added)
        assertTrue("alt-a" in back.added)
        assertEquals(1, back.ordered.count { it.role == MapOverlayRole.ACTIVE_ROUTE })
    }

    @Test
    fun duplicateBlankAndDeadGeometryIdsAreNormalizedDeterministically() {
        val normalized = MapOverlayPlanner.normalize(
            listOf(
                line("   "),
                line("route-main-A", revision = 1L, points = 5),
                line("route-main-A", revision = 2L, points = 3),
                line("alt-a", revision = 4L),
                line("alt-a", revision = 4L),
                line("route-main-B", revision = 99L, points = 0),
                line("route-main-C", revision = 98L, valid = false),
                line("route-main-D", revision = 7L, points = 9),
                line("traffic-0", revision = 2L, points = -1),
            ),
        )
        assertEquals(listOf("alt-a", "route-main-D"), normalized.map { it.id })
        assertEquals(4L, normalized.first { it.id == "alt-a" }.revision)
        assertEquals(7L, normalized.first { it.id == "route-main-D" }.revision,
            "two different active ids collapse to the highest revision")
        assertEquals(1, normalized.count { it.role == MapOverlayRole.ACTIVE_ROUTE })
        assertTrue(MapOverlayPlanner.hasValidOrder(normalized))
    }

    @Test
    fun themeOrBasemapReassertProducesNoMutationAndCanRebuildInOrder() {
        val host = FakeHost()
        val snap = snapshot(activeId = "route-main-A", activeRevision = 9L)
        host.apply(snap)

        val reassert = host.apply(snap)
        assertTrue(reassert.added.isEmpty(), "a style reassert must not recreate unchanged overlays")
        assertTrue(reassert.changed.isEmpty())
        assertTrue(reassert.removed.isEmpty())
        assertFalse(reassert.orderChanged)

        // `preferredConfiguration` can drop the native objects while the snapshot is unchanged.
        host.dropAll()
        val rebuilt = host.apply(snap)
        assertEquals(snap.size, rebuilt.added.size)
        assertTrue(rebuilt.added.contains("route-main-A"))
        host.assertInvariants(rebuilt.ordered)
    }

    @Test
    fun rerouteReplacesTheActiveRouteAndKeepsAlternativesBelowTheHighlight() {
        val host = FakeHost()
        host.apply(snapshot(activeId = "route-main-old", activeRevision = 1L, previewRevision = 2L))
        val plan = host.apply(snapshot(activeId = "route-main-new", activeRevision = 5L, previewRevision = 6L))
        assertTrue("route-main-old" in plan.removed)
        assertTrue("route-main-new" in plan.added)
        assertTrue(plan.added.none { it.startsWith("alt-") })

        val ids = plan.ordered.map { it.id }
        val active = ids.indexOf("route-main-new")
        assertTrue(ids.indexOf("alt-a") < active)
        assertTrue(ids.indexOf("alt-b") < active)
        assertTrue(ids.indexOf("preview-highlight") > active)
        assertTrue(ids.indexOf("traffic-0") > active)
    }

    @Test
    fun newAlternativeIsInsertedBelowTheRouteWithoutAReorderFlash() {
        val host = FakeHost()
        host.apply(snapshot(alternatives = listOf("alt-a"), activeRevision = 1L))
        val plan = host.apply(snapshot(alternatives = listOf("alt-a", "alt-b"), activeRevision = 1L))
        assertEquals(listOf("alt-b"), plan.added)
        assertFalse(plan.orderChanged, "the host inserts the new alternative above its desired predecessor")
        assertTrue(plan.ids.indexOf("alt-b") < plan.ids.indexOf("route-main-A"))
    }

    @Test
    fun thirtySixRapidManeuverSwipesKeepOrderAndTouchOnlyLiveRoles() {
        val host = FakeHost()
        host.apply(snapshot(activeRevision = 100L, previewRevision = 500L))
        for (i in 0 until 36) {
            // The user swipes the banner quickly: the same highlight identity changes geometry,
            // the live route advances, traffic follows it. Alternatives and transit stay put.
            val preview = if (i % 4 == 3) null else 500L + i
            val plan = host.apply(
                snapshot(
                    activeRevision = 100L + i,
                    previewRevision = preview,
                    withTraffic = i % 3 != 2,
                ),
            )
            assertTrue(
                plan.added.all { it == "preview-highlight" || it == "traffic-0" },
                "active layers must not recreate entire sets on swipe $i",
            )
            assertTrue(plan.changed.all { it == "route-main-A" || it == "traffic-0" || it == "preview-highlight" })
            assertTrue(plan.removed.all { it == "traffic-0" || it == "preview-highlight" })
            assertTrue(plan.mutationCount <= 4, "one swipe must not rewrite the whole overlay set")
            assertEquals(1, plan.ordered.count { it.role == MapOverlayRole.ACTIVE_ROUTE })
        }
        assertTrue(host.plans.size == 37)
    }

    @Test
    fun transitPartsStayBaseAndAnUnchangedFrameTouchesNoOverlay() {
        val ids = listOf(
            "transitous:tram-1:1:11:part:0:101",
            "transitous:tram-1:1:11:part:1:102",
            "transitous:bus-B:2:22:part:0:201",
        )
        val frame = ids.mapIndexed { i, id -> MapOverlayLine(id, MapOverlayPlanner.roleOf(id), 40L + i, 8) }
        val host = FakeHost()
        host.apply(frame)
        repeat(100) {
            val plan = host.apply(frame)
            assertEquals(0, plan.mutationCount, "a mode/frame reassert with identical parts must be free")
        }
        val changedId = ids[2]
        val changed = frame.map { if (it.id == changedId) it.copy(revision = it.revision + 1) else it }
        val plan = host.apply(changed)
        assertEquals(listOf(changedId), plan.changed)
        assertTrue(plan.added.isEmpty() && plan.removed.isEmpty())
        assertFalse(plan.orderChanged)
    }

    @Test
    fun previewKeepsOneMapLabelAndExplicitAlternativesBelowTheRoute() {
        assertEquals("", PreviewLayout.destinationLabel("Selected place", previewing = true))
        assertEquals("Selected place", PreviewLayout.destinationLabel("Selected place", previewing = false))
        assertEquals(MapOverlayRole.ALTERNATIVE, MapOverlayPlanner.roleOf("alt-nav-route-1"))
    }
}
