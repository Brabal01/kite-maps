package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage G: collapsed trip-panel alignment and shared category-marker semantics. */
class AuroraStageGLayoutPoiTests {
    private val here = LatLng(49.5900, 17.2500)

    private fun place(category: String?) = Place(
        id = "g:test", name = "Test", location = here, source = "google", category = category,
    )

    // The handle is part of the reserved block: content height and detent cannot disagree.

    @Test
    fun collapsedPanelReservesExactlyTheRowsBelowItsHandle() {
        for (scale in listOf(1f, 1.2f, 1.6f, 2f, 3.2f)) {
            val row = NavHudLayout.TripPanelLayout.rowDp(scale)
            val arrival = NavHudLayout.TripPanelLayout.arrivalRowDp(scale)
            assertEquals(
                NavHudLayout.TripPanelLayout.GRAB_HANDLE_DP + row + arrival,
                NavHudLayout.TripPanelLayout.collapsedSheetDp(scale),
                0.001f,
            )
            assertEquals(row + arrival, NavHudLayout.TripPanelLayout.contentDp(scale), 0.001f)
        }
        // The 1.0 detent stays the historical 26 dp handle + 58 dp row.
        assertEquals(84f, NavHudLayout.TripPanelLayout.collapsedSheetDp(1f), 0.001f)
        assertEquals(84f, NavHudLayout.TripPanelLayout.contentDp(1f) + 26f, 0.001f)
    }

    @Test
    fun largeDynamicTypeMovesTheArrivalGroupInsteadOfClippingTheRow() {
        assertFalse(NavHudLayout.TripPanelLayout.stacked(1f))
        assertFalse(NavHudLayout.TripPanelLayout.stacked(1.6f))
        assertTrue(NavHudLayout.TripPanelLayout.stacked(1.61f))
        assertEquals(0f, NavHudLayout.TripPanelLayout.arrivalRowDp(1.6f), 0.001f)
        assertTrue(NavHudLayout.TripPanelLayout.arrivalRowDp(1.7f) >= 44f)
        assertTrue(
            NavHudLayout.TripPanelLayout.collapsedSheetDp(2f) >
                NavHudLayout.TripPanelLayout.collapsedSheetDp(1.6f),
            "a larger text row must be allowed more height, never squeezed into the old one",
        )
        // Arrived keeps the single row: its second line is not rendered.
        assertEquals(
            NavHudLayout.TripPanelLayout.collapsedSheetDp(2f, arrivalRow = false),
            NavHudLayout.TripPanelLayout.GRAB_HANDLE_DP + NavHudLayout.TripPanelLayout.rowDp(2f),
            0.001f,
        )
    }

    @Test
    fun everyRowAndThePanelEdgeKeepTheirTouchAndPuckClearance() {
        assertTrue(NavHudLayout.TripPanelLayout.rowDp(1f) >= NavHudLayout.TripPanelLayout.MIN_TOUCH_TARGET_DP)
        assertTrue(NavHudLayout.TripPanelLayout.arrivalRowDp(1.7f) >= NavHudLayout.TripPanelLayout.MIN_TOUCH_TARGET_DP)
        for (scale in listOf(1f, 1.6f, 2f, 3.2f)) {
            val cover = NavHudLayout.bottomInsetDp(
                NavHudLayout.TripPanelLayout.collapsedSheetDp(scale), navigationBarDp = 34f,
            )
            val anchor = NavHudLayout.anchor(844f, cover)
            assertTrue(
                anchor.centerY + NavHudLayout.PUCK_HALF_DP + NavHudLayout.PANEL_CLEARANCE_DP <= 844f - cover,
                "the puck must stay above the taller collapsed panel at scale $scale",
            )
        }
    }

    // Actual provider category first, committed chip category second, neutral else.

    @Test
    fun groceriesCoffeeRestaurantsFuelAndParkingGetTheirOwnRecognisableKeys() {
        assertEquals(PoiCategory.GROCERIES, PoiCategory.key("Grocery store"))
        assertEquals(PoiCategory.GROCERIES, PoiCategory.key("Supermarket"))
        assertEquals(PoiCategory.COFFEE, PoiCategory.key("Coffee shop"))
        assertEquals(PoiCategory.COFFEE, PoiCategory.key("Kavárna"))
        assertEquals(PoiCategory.FOOD, PoiCategory.key("Restaurant"))
        assertEquals(PoiCategory.FOOD, PoiCategory.key("Japanese restaurant"))
        // "Gas station" used to be classified as transit because it contains "station".
        assertEquals(PoiCategory.GAS, PoiCategory.key("Gas station"))
        assertEquals(PoiCategory.GAS, PoiCategory.key("Petrol station"))
        assertEquals(PoiCategory.GAS, PoiCategory.key("EV charging station"))
        assertEquals(PoiCategory.PARKING, PoiCategory.key("Parking lot"))
        assertEquals(PoiCategory.PARKING, PoiCategory.key("Parkoviště"))
        // Parking must not be stolen by the broader park rule.
        assertEquals(PoiCategory.PARK, PoiCategory.key("Park"))
        assertEquals(PoiCategory.PARK, PoiCategory.key("National park"))
        assertEquals(PoiCategory.TRANSIT, PoiCategory.key("Train station"))
        assertEquals(PoiCategory.TRANSIT, PoiCategory.key("Nádraží"))
        assertEquals(PoiCategory.PHARMACY, PoiCategory.key("Pharmacy"))
        assertEquals(PoiCategory.MONEY, PoiCategory.key("ATM"))
    }

    @Test
    fun uncategorisedAndGenericTextUsesTheNeutralFallback() {
        assertNull(PoiCategory.key(null))
        assertNull(PoiCategory.key(""))
        assertNull(PoiCategory.key("Point of interest"))
        assertNull(PoiCategory.key("Barber shop"))
        assertEquals(PoiCategory.DEFAULT, PoiCategory.resultKey(place(null)))
        assertEquals(PoiCategory.DEFAULT, PoiCategory.resultKey(place("")))

        // A plain text search is not a category commitment.
        assertNull(PoiCategory.committedKey("Tesco", null))
        assertNull(PoiCategory.committedKey("Point of interest", "Tesco"))
        assertEquals(PoiCategory.DEFAULT, PoiCategory.resultKey(place(null), null))
    }

    @Test
    fun committedCategoryFillsOnlyResultsTheProviderLeftUncategorised() {
        val groceries = PoiCategory.committedKey("grocery stores", "Groceries")
        assertEquals(PoiCategory.GROCERIES, groceries)
        assertEquals(PoiCategory.GROCERIES, PoiCategory.resultKey(place("Point of interest"), groceries))
        // A provider's actual category is more precise than the chip that found it.
        assertEquals(PoiCategory.COFFEE, PoiCategory.resultKey(place("Coffee shop"), groceries))
        assertEquals(PoiCategory.DEFAULT, PoiCategory.resultKey(place(null), "not-a-key"))

        assertEquals(PoiCategory.COFFEE, PoiCategory.committedKey("coffee", "Coffee"))
        assertEquals(PoiCategory.GAS, PoiCategory.committedKey("gas stations", "Gas"))
        assertEquals(PoiCategory.FOOD, PoiCategory.committedKey("restaurants", "Restaurants"))
        assertEquals(PoiCategory.PARKING, PoiCategory.committedKey("car park", "Parking"))
        assertEquals(PoiCategory.GROCERIES, PoiCategory.committedKey("supermarket", "Supermarkets"))
    }

    @Test
    fun switchingCategoryChangesTheMarkerBatchWithoutChangingPlaceIdentity() {
        val cafe = place(null).copy(id = "g:cafe")
        val supermarket = place("Supermarket").copy(id = "g:shop")
        val coffee = PoiCategory.committedKey("coffee", "Coffee")
        val groceries = PoiCategory.committedKey("grocery stores", "Groceries")
        assertNotNull(coffee)
        assertNotNull(groceries)
        assertEquals(PoiCategory.COFFEE, PoiCategory.resultKey(cafe, coffee))
        assertEquals(PoiCategory.GROCERIES, PoiCategory.resultKey(cafe, groceries))
        assertEquals(PoiCategory.GROCERIES, PoiCategory.resultKey(supermarket, coffee))
        // The renderer key is a style, not the annotation's selection identity.
        assertEquals("g:shop", supermarket.id)
    }
}
