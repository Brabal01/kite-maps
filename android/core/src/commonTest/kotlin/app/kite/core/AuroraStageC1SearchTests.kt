package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage C-1a, C1. Search text folding and unified suggestion ranking are pure engine policy:
 * accents never decide whether a place matches, a saved/recent/category/provider row has one
 * deterministic order, duplicates collapse, and a late reply can never overwrite newer input.
 */
class AuroraStageC1SearchTests {
    private val near = LatLng(50.0, 14.0)

    private fun place(
        id: String,
        name: String,
        at: LatLng = near,
        meters: Double? = null,
        address: String? = null,
    ): Place = Place(id, name, at, "osm").also {
        it.distanceMeters = meters
        it.address = address
    }

    // ---------------------------------------------------------------- folding

    @Test
    fun czechDiacriticsFoldToTheirBaseLetters() {
        // á č ď é ě í ň ó ř š ť ú ů ý ž
        assertEquals("acdeeinorstuuyz", SearchText.fold("áčďéěíňóřšťúůýž"))
        assertEquals("kavarna cerna", SearchText.fold("Kavárna ČERNÁ"))
        assertEquals("rez hradiste", SearchText.fold("Řež  Hradiště"))
        assertEquals("zlutoucky", SearchText.fold("Žluťoučký"))
    }

    @Test
    fun latinDiacriticsAndLigaturesFoldToo() {
        // Letters NFD leaves whole, plus decomposable Latin accents.
        assertEquals("malmo lodz strasse aero dakovo", SearchText.fold("Malmö Łódź Straße Ærø Đakovo"))
        assertEquals("soborg", SearchText.fold("Søborg"))
        assertEquals("ecole", SearchText.fold("École"))
        assertEquals("francais", SearchText.fold("Français"))
    }

    @Test
    fun punctuationAndCaseDoNotBlockAMatch() {
        assertEquals("st marys rd", SearchText.fold("St. Mary's Rd."))
        assertTrue(SearchText.same("Kavárna", "kavarna"))
        assertTrue(SearchText.same("St. Mary's", "st marys"))
        assertFalse(SearchText.same("Kavárna", "Kavarna 2"))
    }

    @Test
    fun matchBandsAreOrderedFromExactToContained() {
        assertEquals(SearchText.EXACT, SearchText.band("kavarna", "Kavárna"))
        assertEquals(SearchText.PREFIX, SearchText.band("kav", "Kavárna Slunce"))
        assertEquals(SearchText.WORDS, SearchText.band("slunce kav", "Kavárna Slunce"))
        assertEquals(SearchText.CONTAINS, SearchText.band("lunce", "Kavárna Slunce"))
        assertEquals(SearchText.NONE, SearchText.band("pizza", "Kavárna Slunce"))
        // No typed text is the idle panel, not a failed match.
        assertEquals(SearchText.GENERIC, SearchText.band("", "Kavárna Slunce"))
    }

    // ------------------------------------------------------------- ranking

    @Test
    fun mergedSuggestionsRankMatchesThenKindThenDistance() {
        val favSpot = LatLng(50.01, 14.01)
        val historySpot = LatLng(50.005, 14.005)
        val farSpot = LatLng(50.30, 14.30)
        val favorite = place("fav", "Kavárna Slunce", favSpot, 2_000.0)
        val recent = place("hist", "Kavárna Luna", historySpot, 500.0)
        val providerDuplicate = place("remote-dup", "Kavárna Slunce", favSpot, 2_000.0)
        val provider = place("remote", "Kavárna Nebe", farSpot, 30_000.0)

        val out = SearchSuggestions.merge(
            SearchSuggestions.Inputs(
                query = "kavarna",
                near = near,
                favorites = listOf(favorite),
                historyPlaces = listOf(recent),
                historyQueries = listOf("kavarna", "Kavárna Praha"),
                categories = listOf(CategorySuggestion("Coffee", "coffee", PoiCategory.COFFEE)),
                remotePlaces = listOf(providerDuplicate, provider),
                remoteQueries = listOf("Kavárna Luna", "kavárna brno"),
            ),
        )

        // Exact favourites/history first (nearer history behind the saved one), then the semantic
        // category, then provider prefixes, then provider queries.
        assertEquals(
            listOf("Kavárna Slunce", "Kavárna Luna", "Coffee", "Kavárna Nebe", "Kavárna Praha", "kavárna brno"),
            out.map { it.title },
        )
        assertEquals(
            listOf(
                SearchSuggestionKind.FAVORITE, SearchSuggestionKind.HISTORY, SearchSuggestionKind.CATEGORY,
                SearchSuggestionKind.PLACE, SearchSuggestionKind.QUERY, SearchSuggestionKind.QUERY,
            ),
            out.map { it.kind },
        )
        // The provider's copy of the saved place and the query repeating a place name are gone.
        assertEquals(1, out.count { it.title == "Kavárna Slunce" })
        assertEquals(1, out.count { SearchText.same(it.title, "Kavárna Luna") })
        // The typed text itself is not offered back as a search.
        assertTrue(out.none { it.kind == SearchSuggestionKind.QUERY && SearchText.same(it.title, "kavarna") })
    }

    @Test
    fun distanceBreaksATieWithinTheSameKindAndBand() {
        val closer = place("near", "Tesco", LatLng(50.0, 14.0), 800.0)
        val farther = place("far", "Tesco", LatLng(50.15, 14.15), 15_000.0)
        val out = SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "tesco", near = near, historyPlaces = listOf(farther, closer)),
        )
        assertEquals(listOf("near", "far"), out.map { it.id.substringAfter(':') })
        assertTrue(out[0].score < out[1].score)
    }

    @Test
    fun czechCategoryWordsFindTheEnglishChip() {
        val categories = listOf(
            CategorySuggestion("Petrol", "petrol station", PoiCategory.GAS),
            CategorySuggestion("Coffee", "coffee", PoiCategory.COFFEE),
        )
        val petrol = SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "benzin", near = near, categories = categories),
        )
        assertEquals(listOf("Petrol"), petrol.map { it.title })
        assertEquals(SearchSuggestionKind.CATEGORY, petrol.single().kind)
        // The row must carry the category's search query, not just its display label: Browse
        // runs `row.query ?: row.title`, so a null here would search "Petrol" instead.
        assertEquals("petrol station", petrol.single().query)
        assertEquals(PoiCategory.GAS, petrol.single().categoryKey)
        // And the English label still works without the semantic hop.
        assertEquals(listOf("Coffee"), SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "coffee", near = near, categories = categories),
        ).map { it.title })
    }

    @Test
    fun theSameSavedPlaceIsNeverListedTwice() {
        val saved = place("same", "Národní muzeum", LatLng(50.08, 14.43), 1_200.0)
        val out = SearchSuggestions.merge(
            SearchSuggestions.Inputs(
                query = "narodni",
                near = near,
                favorites = listOf(saved),
                historyPlaces = listOf(saved),
                remotePlaces = listOf(saved),
            ),
        )
        assertEquals(1, out.size)
        assertEquals(SearchSuggestionKind.FAVORITE, out.single().kind)
    }

    @Test
    fun aPlaceWithTheSameNameButFarAwayIsADifferentBusiness() {
        val here = place("here", "Tesco", LatLng(50.0, 14.0))
        val elsewhere = place("oxford", "Tesco", LatLng(51.75, -1.25))
        val out = SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "tesco", near = near, remotePlaces = listOf(here, elsewhere), limit = 10),
        )
        assertEquals(setOf("here", "oxford"), out.map { it.place!!.id }.toSet())
    }

    @Test
    fun anAddressMatchFindsABusinessWhoseNameDoesNotContainTheQuery() {
        val shop = place("shop", "Albert", near, 600.0, address = "Dlouhá 12, Praha")
        val out = SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "dlouha", near = near, remotePlaces = listOf(shop)),
        )
        assertEquals(listOf("Albert"), out.map { it.title })
        assertEquals(SearchText.CONTAINS + 1, out.single().band)
    }

    @Test
    fun aMultiWordCzechAddressQueryFindsThePlaceDespiteDiacritics() {
        // "masaryk brno" folds to two words; the address folds to "masarykova 12 brno", so the
        // match band is WORDS (one word is a prefix of "Masarykova"). That band used to be
        // rejected by placeBand, silently losing the result.
        val shop = place("shop", "Kavárna", near, 900.0, address = "Masarykova 12, Brno")
        val out = SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "masaryk brno", near = near, remotePlaces = listOf(shop)),
        )
        assertEquals(listOf("Kavárna"), out.map { it.title })
        assertEquals(SearchText.WORDS, SearchText.band("masaryk brno", "Masarykova 12, Brno"))
        assertEquals(SearchText.CONTAINS + 1, out.single().band)

        // The fully accented Czech query is accepted too.
        val accented = SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "Masarykova Brno", near = near, remotePlaces = listOf(shop)),
        )
        assertEquals(listOf("Kavárna"), accented.map { it.title })
    }

    @Test
    fun aQueryThatMatchesNothingReturnsNoRows() {
        val out = SearchSuggestions.merge(
            SearchSuggestions.Inputs(
                query = "xyzzy",
                near = near,
                favorites = listOf(place("fav", "Kavárna", near)),
                categories = listOf(CategorySuggestion("Coffee", "coffee", PoiCategory.COFFEE)),
                remotePlaces = listOf(place("remote", "Kavárna Slunce", near)),
            ),
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun idleSuggestionsLeadWithSavedThenRecent() {
        val saved = place("fav", "Doma", near)
        val recent = place("hist", "Práce", near)
        val out = SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "", near = near, favorites = listOf(saved), historyPlaces = listOf(recent)),
        )
        assertEquals(listOf("Doma", "Práce"), out.map { it.title })
        assertEquals(SearchSuggestionKind.FAVORITE, out.first().kind)
    }

    @Test
    fun limitIsHonoured() {
        val places = (1..20).map { place("p$it", "Kavárna $it", near) }
        val out = SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "kavarna", near = near, remotePlaces = places, limit = 5),
        )
        assertEquals(5, out.size)
        assertEquals(0, SearchSuggestions.merge(
            SearchSuggestions.Inputs(query = "kavarna", near = near, remotePlaces = places, limit = 0),
        ).size)
    }

    // --------------------------------------------------------- stale replies

    @Test
    fun aLateReplyForAnOlderQueryIsRejected() {
        val gate = SuggestionGate()
        val first = gate.begin("kavarna")
        assertTrue(gate.accepts(first, "kavarna"))
        val second = gate.begin("kavarna praha")
        assertTrue(gate.accepts(second, "kavarna praha"))
        assertFalse(gate.accepts(first, "kavarna"), "the older ticket must not win after newer input")
        assertFalse(gate.isCurrent(first))
    }

    @Test
    fun aReplyForDifferentTextIsRejectedEvenOnTheLiveTicket() {
        val gate = SuggestionGate()
        val ticket = gate.begin("kavarna")
        assertTrue(gate.accepts(ticket, "KAVÁRNA"), "accent-only differences are the same query")
        assertFalse(gate.accepts(ticket, "kavarna praha"))
        assertFalse(gate.accepts(ticket, "pizza"))
    }

    @Test
    fun aClearedQueryRejectsEveryInFlightReply() {
        val gate = SuggestionGate()
        val ticket = gate.begin("kavarna")
        gate.cancel()
        assertFalse(gate.accepts(ticket, "kavarna"))
        assertFalse(gate.isCurrent(ticket))
        // And an empty input can never accept a reply, even with the current ticket.
        val empty = gate.begin("")
        assertFalse(gate.accepts(empty, ""))
        assertFalse(gate.accepts(empty, "kavarna"))
    }

    @Test
    fun aReplyIsAcceptedOnlyForTheLivingQuery() {
        val gate = SuggestionGate()
        val ticket = gate.begin("Kavárna")
        assertEquals("kavarna", gate.currentQuery())
        assertTrue(gate.accepts(ticket, "kavarna"))
        gate.begin("Kavárna Slunce")
        assertFalse(gate.accepts(ticket, "kavarna"))
        assertTrue(gate.accepts(gate.begin("Kavárna"), "kavárna"))
    }
}
