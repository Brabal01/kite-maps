package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Native Apple Maps POIs keep their own source and share link; they are never relabelled as Google. */
class ApplePlaceTests {
    @Test
    fun anApplePlaceSharesAnAppleMapsLink() {
        val place = Place(
            id = "apple:49.59300,17.25100:Muzeum",
            name = "Muzeum",
            location = LatLng(49.5930, 17.2510),
            source = "apple",
        )
        assertEquals("https://maps.apple.com/?ll=49.593,17.251&q=Muzeum", place.shareUrl)
        assertTrue(place.shareUrl.startsWith("https://maps.apple.com/"))
        assertTrue(!place.shareUrl.contains("google.com"))
    }

    @Test
    fun aGooglePlaceStillUsesItsGoogleLink() {
        val place = Place(
            id = "g1",
            name = "Cafe",
            location = LatLng(49.5930, 17.2510),
            source = "google",
            placeId = "abc",
        )
        assertTrue(place.shareUrl.contains("google.com/maps"))
        assertTrue(place.shareUrl.contains("query_place_id=abc"))
    }
}
