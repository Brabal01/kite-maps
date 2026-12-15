package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A2 (KITE_NEON_MUSE_V2): searchable Kite AI settings, editable proposal chips, confirmation
 * semantics (nothing applies before explicit confirm; active trip preserved), Home/Work
 * resolution without invented coordinates, provider disambiguation, explain-alternatives
 * recompute per route revision, along-route routed-vs-unknown filtering, and provenance.
 */
class TripAssistantA2SettingsSearchTests {

    @Test fun kiteAiIsFindableInEnglishAndCzech() {
        val en = SettingsSearchIndex.search("Kite AI", AppLanguage.EN)
        assertTrue(en.any { it.section == SettingsSection.KITE_AI }, en.toString())

        val cz = SettingsSearchIndex.search("umělá inteligence", AppLanguage.CS)
        assertTrue(cz.any { it.section == SettingsSection.KITE_AI }, cz.toString())

        val folded = SettingsSearchIndex.search("umela inteligence", AppLanguage.CS)
        assertTrue(folded.any { it.section == SettingsSection.KITE_AI }, folded.toString())

        val download = SettingsSearchIndex.search("download model", AppLanguage.EN)
        assertTrue(download.any { it.section == SettingsSection.KITE_AI }, download.toString())

        val stahnout = SettingsSearchIndex.search("stáhnout model", AppLanguage.CS)
        assertTrue(stahnout.any { it.section == SettingsSection.KITE_AI }, stahnout.toString())
    }

    @Test fun kiteAiSectionExistsInMenuModel() {
        assertTrue(SettingsSection.KITE_AI in SettingsMenuModel.groups.flatMap { it.items })
        assertEquals("Kite AI", SettingsSection.KITE_AI.title.en)
        assertTrue(SettingsCopy.detail(SettingsSection.KITE_AI, AppLanguage.EN).isNotBlank())
        assertTrue(SettingsPreferenceContract.validate())
    }
}

class TripAssistantA2ProposalTests {

    private val home = Place(id = "home-1", name = "Home", location = LatLng(49.59, 17.25), source = "saved")
    private val work = Place(id = "work-1", name = "Work", location = LatLng(49.20, 16.61), source = "saved")
    private val pharmacy = Place(id = "ph-1", name = "Lékárna U Máji", location = LatLng(49.595, 17.255), source = "osm")

    private fun modelResult(plan: TripAssistantPlan) = TripAssistantResult(
        intent = TripAssistantIntent.PLAN_TRIP,
        source = TripAssistantSource.MODEL,
        plan = plan,
        generation = 3,
        language = "en",
    )

    @Test fun chipsExposeEditableFieldsAndProvenance() {
        val plan = TripAssistantPlan(
            destinationSymbol = SymbolicPlace.HOME,
            viaTexts = listOf("pharmacy"),
            mode = TripAssistantMode.DRIVE,
            scheduleKind = TripScheduleKind.ARRIVE_BY,
            scheduleAtMillis = 1_700_000_100_000L,
            avoidTolls = true,
            unresolvedTerms = listOf("exact pharmacy branch"),
        )
        val proposal = TripAssistantProposals.build(
            modelResult(plan), home = home, work = null, viaPlaces = listOf(pharmacy),
        )
        val chips = proposal.chips()
        assertTrue(chips.any { it.kind == TripAssistantChipKind.DESTINATION && it.label == "Home" }, chips.toString())
        assertTrue(chips.any { it.kind == TripAssistantChipKind.VIA && it.label == "pharmacy" })
        assertTrue(chips.any { it.kind == TripAssistantChipKind.VIA && it.label == "Lékárna U Máji" })
        assertTrue(chips.any { it.kind == TripAssistantChipKind.MODE && it.label == "drive" })
        assertTrue(chips.any { it.kind == TripAssistantChipKind.SCHEDULE && it.label.startsWith("arrive_by") })
        assertTrue(chips.any { it.kind == TripAssistantChipKind.AVOID && it.label == "tolls" })
        assertTrue(chips.any { it.kind == TripAssistantChipKind.UNRESOLVED && it.label == "exact pharmacy branch" })
        assertEquals("On-device model", proposal.provenanceLabel)
    }

    @Test fun nothingAppliesBeforeExplicitConfirmation() {
        val proposal = TripAssistantProposals.build(
            modelResult(TripAssistantPlan(destinationSymbol = SymbolicPlace.HOME)),
            home = home, work = null,
        )
        assertFalse(proposal.confirmed)
        assertNull(proposal.applyRequest(), "unconfirmed proposal must stay inert")
        assertTrue(proposal.result.keepsActiveTrip)

        proposal.confirm()
        val request = proposal.applyRequest()
        assertNotNull(request)
        assertEquals(home, request.destination)
        assertEquals(TripScheduleKind.LEAVE_NOW, request.scheduleKind)
        assertTrue(proposal.result.keepsActiveTrip, "even confirmed proposals only *request* an apply")
    }

    @Test fun confirmedRequestCarriesModeScheduleAndAvoidances() {
        val at = 1_700_000_100_000L
        val proposal = TripAssistantProposals.build(
            modelResult(
                TripAssistantPlan(
                    destinationSymbol = SymbolicPlace.WORK,
                    mode = TripAssistantMode.DRIVE,
                    scheduleKind = TripScheduleKind.DEPART_AT,
                    scheduleAtMillis = at,
                    avoidHighways = true,
                    avoidFerries = true,
                ),
            ),
            home = null, work = work,
        )
        proposal.confirm()
        val request = proposal.applyRequest()!!
        assertEquals(work, request.destination)
        assertEquals(TripAssistantMode.DRIVE, request.mode)
        assertEquals(TravelMode.DRIVE, request.mode?.toTravelMode())
        assertEquals(at, request.scheduleAtMillis)
        assertEquals(TripScheduleKind.DEPART_AT, request.toTripSchedule("Europe/Prague").kind)
        assertEquals(at, request.toTripSchedule("Europe/Prague").atMillis)
        assertTrue(request.options.avoidHighways)
        assertTrue(request.options.avoidFerries)
        assertTrue(request.avoidHighways && request.avoidFerries)
    }

    @Test fun missingHomeOrWorkClarifiesWithoutInventingCoordinates() {
        val noHome = TripAssistantProposals.build(
            modelResult(TripAssistantPlan(destinationSymbol = SymbolicPlace.HOME)),
            home = null, work = work,
        )
        assertEquals(SymbolicPlace.HOME, noHome.missingSymbol)
        assertNull(noHome.destinationPlace)
        noHome.confirm()
        assertNull(noHome.applyRequest(), "missing Home must never become coordinates")

        val noWork = TripAssistantProposals.build(
            modelResult(TripAssistantPlan(destinationSymbol = SymbolicPlace.WORK)),
            home = home, work = null,
        )
        assertEquals(SymbolicPlace.WORK, noWork.missingSymbol)
        assertNull(noWork.destinationPlace)
    }

    @Test fun multipleProviderCandidatesRequireDisambiguation() {
        val a = Place(id = "a", name = "Park", location = LatLng(50.07, 14.43), source = "osm")
        val b = Place(id = "b", name = "Park Inn", location = LatLng(50.08, 14.44), source = "osm")
        val c = Place(id = "c", name = "Parking Center", location = LatLng(50.09, 14.45), source = "osm")
        val proposal = TripAssistantProposals.build(
            modelResult(TripAssistantPlan(destinationText = "Par")),
            home = null, work = null,
            destinationCandidates = listOf(a, b, c),
        )
        assertTrue(proposal.needsDisambiguation)
        assertEquals(listOf(a, b, c), proposal.destinationChoices)
        assertNull(proposal.destinationPlace)
        proposal.confirm()
        assertNull(proposal.applyRequest(), "unpicked ambiguity must not apply")

        val picked = proposal.withChosenDestination(b)
        assertFalse(picked.needsDisambiguation)
        assertEquals(b, picked.destinationPlace)
        picked.confirm()
        assertEquals(b, picked.applyRequest()?.destination)
    }

    @Test fun exactNameMatchResolvesWithoutDisambiguation() {
        val a = Place(id = "a", name = "Park", location = LatLng(50.07, 14.43), source = "osm")
        val b = Place(id = "b", name = "Park Inn", location = LatLng(50.08, 14.44), source = "osm")
        val proposal = TripAssistantProposals.build(
            modelResult(TripAssistantPlan(destinationText = "park")),
            home = null, work = null,
            destinationCandidates = listOf(b, a),
        )
        assertFalse(proposal.needsDisambiguation)
        assertEquals(a, proposal.destinationPlace)
    }

    @Test fun rulesProvenanceIsNeverLabeledAsAiModel() {
        val rules = TripAssistantRules.parse(
            TripAssistantRuleInput(query = "Drive home via a pharmacy, avoid tolls", nowMillis = 0),
        )
        assertEquals(TripAssistantSource.RULES, rules.source)
        val proposal = TripAssistantProposals.build(rules, home = home, work = null, viaPlaces = listOf(pharmacy))
        assertEquals("Standard search / shortcuts", proposal.provenanceLabel)
        assertFalse(proposal.provenanceLabel.contains("model", ignoreCase = true))
        assertTrue(proposal.chips().any { it.kind == TripAssistantChipKind.AVOID })
    }
}

class TripAssistantA2ExplainTests {

    private fun row(id: String, index: Int, deltaSeconds: Double, deltaMeters: Double, toll: TollEvidence) =
        RouteComparisonRow(
            routeId = id, index = index, isSelected = index == -1,
            durationSeconds = 1800.0 + deltaSeconds, distanceMeters = 20_000.0 + deltaMeters,
            deltaSeconds = deltaSeconds, deltaMeters = deltaMeters,
            arrivalMillis = 0, tollEvidence = toll, tollNames = emptyList(),
            benefits = emptyList(),
        )

    @Test fun snapshotRecomputesWhenRevisionAndRowsChange() {
        val selected = row("sel", -1, 0.0, 0.0, TollEvidence.UNKNOWN)
        val rowsV1 = listOf(selected, row("alt", 0, -600.0, -2000.0, TollEvidence.UNKNOWN))
        val snap1 = TripAssistantExplain.snapshot(rowsV1, "sel", revision = 41, language = "en", provenance = "Standard search / shortcuts")
        assertEquals(41L, snap1.revision)
        assertTrue(snap1.text.contains("10 min faster"), snap1.text)
        assertTrue(snap1.text.contains("not available"), snap1.text.lowercase())

        val rowsV2 = listOf(selected, row("alt", 0, 300.0, 500.0, TollEvidence.TOLL_FREE_CONFIRMED))
        val snap2 = TripAssistantExplain.snapshot(rowsV2, "sel", revision = 42, language = "en", provenance = "Standard search / shortcuts")
        assertEquals(42L, snap2.revision)
        assertNotEqualsSnap(snap1.text, snap2.text)
        assertTrue(snap2.text.contains("5 min slower"), snap2.text)
        assertTrue(snap2.text.contains("toll-free"), snap2.text.lowercase())
    }

    private fun assertNotEqualsSnap(a: String, b: String) {
        assertFalse(a == b, "recomputed snapshot must differ when facts changed")
    }

    @Test fun modelFactsCarryNumbersAndTollEvidenceOnly() {
        val selected = row("sel", -1, 0.0, 0.0, TollEvidence.HAS_TOLLS)
        val rows = listOf(selected, row("alt", 2, -120.0, -500.0, TollEvidence.UNKNOWN))
        val facts = TripAssistantExplain.facts(rows, "sel")
        assertEquals(2, facts.size)
        assertEquals(-1, facts[0].routeIndex)
        assertEquals(2, facts[1].routeIndex)
        assertEquals(-120.0, facts[1].deltaSeconds)
        assertEquals(TollEvidence.UNKNOWN, facts[1].tollEvidence)
    }
}

class TripAssistantA2AlongRouteTests {

    private fun place(id: String) =
        Place(id = id, name = "Place $id", location = LatLng(50.0, 14.0), source = "osm")

    @Test fun routedWithinUnknownAndExceedsFiltering() {
        val within = place("within")
        val exceeds = place("exceeds")
        val unknown = place("unknown")
        val found = listOf(within to 1_000.0, exceeds to 2_000.0, unknown to 3_000.0)
        val detours = mapOf(
            "within" to AlongRouteDetour.routed(240.0, 3_000.0)!!,
            "exceeds" to AlongRouteDetour.routed(600.0, 9_000.0)!!,
            "unknown" to AlongRouteDetour.straightLineHint(80.0),
        )
        val views = TripAssistantAlongRoute.prepare(found, detours)
        assertEquals(AlongRouteConstraint.WITHIN_LIMIT, views[0].constraint(300))
        assertEquals(AlongRouteConstraint.EXCEEDS_LIMIT, views[1].constraint(300))
        assertEquals(AlongRouteConstraint.UNKNOWN, views[2].constraint(300))

        val kept = TripAssistantAlongRoute.withinLimit(views, 300)
        assertEquals(listOf("within", "unknown"), kept.map { it.place.id })
        assertEquals(
            AlongRouteConstraint.UNKNOWN, kept.first { it.place.id == "unknown" }.constraint(300),
        )
    }

    @Test fun missingEstimateStaysUnknownAndNoLimitKeepsEverything() {
        val views = TripAssistantAlongRoute.prepare(
            listOf(place("x") to 500.0),
            emptyMap(),
        )
        assertEquals(AlongRouteConstraint.UNKNOWN, views.single().constraint(300))
        assertEquals(1, TripAssistantAlongRoute.withinLimit(views, null).size)
        assertEquals(1, TripAssistantAlongRoute.withinLimit(views, 300).size)
    }
}
