package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage C-2a, C5. Backward-compatible route settings, the provider capability matrix, honest
 * fallback reporting and the exact Valhalla/Google request encodings.
 */
class AuroraStageC2aRouteOptionsTests {
    private val here = LatLng(50.0, 14.0)
    private val there = LatLng(50.02, 14.02)

    @Test
    fun newPreferencesAreOptionalAndHistoricalDefaultsAreFrozen() {
        assertTrue(SettingsPreferenceContract.validate())
        // Historical keys and defaults stay exactly as Stage F froze them.
        assertEquals("false", SettingsPreferenceContract.spec("avoidTolls")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("avoidHighways")?.defaultValue)
        assertEquals("AUTO", SettingsPreferenceContract.spec("routeProvider")?.defaultValue)
        // C5 additions are appended, not inserted into the historical block.
        // (Stage D-2b appended two more after them, Stage F-1/F-3/G-3 one more each,
        // Stage H two more, V2 A1 three more, Stage I one more; the historical block is untouched.)
        assertEquals(
            listOf(
                "avoidFerries", "avoidUnpaved", "avoidStairs", "routePreference",
                "voiceFrequency", "voiceVolume", "favoriteTransitLines", "transitLineColorMode",
                "offlineRegions", "privateMode", "tripHistory", "parkingTimer", "parkingNote",
                "evProfile", "placeCollections", "travelMode", "navMetrics", "locationMarkerStyle",
                "aiEnabled", "aiEngine", "aiWifiOnly", "transitStopModes", "transitVehicleSource", "fuelGrade",
            ),
            SettingsPreferenceContract.specs.takeLast(24).map { it.key },
        )
        assertEquals("false", SettingsPreferenceContract.spec("avoidFerries")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("avoidUnpaved")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("avoidStairs")?.defaultValue)
        assertEquals("fastest", SettingsPreferenceContract.spec("routePreference")?.defaultValue)
        assertEquals(RoutePreference.FASTEST, RoutePreference.of(null))
        assertEquals(RoutePreference.FASTEST, RoutePreference.of("FASTEST"))
        assertEquals(RoutePreference.SHORTEST, RoutePreference.of("shortest"))
        assertEquals(RoutePreference.SHORTEST, RoutePreference.of(" Shortest "))
    }

    @Test
    fun optionsAreFilteredToTheTravelMode() {
        val all = RouteOptions(
            avoidHighways = true, avoidTolls = true, avoidFerries = true,
            avoidUnpaved = true, avoidStairs = true, preference = RoutePreference.SHORTEST,
        )
        assertEquals(
            setOf(RouteOption.HIGHWAYS, RouteOption.TOLLS, RouteOption.FERRIES, RouteOption.UNPAVED, RouteOption.SHORTEST),
            all.active(TravelMode.DRIVE),
        )
        assertEquals(
            setOf(RouteOption.FERRIES, RouteOption.UNPAVED, RouteOption.SHORTEST),
            all.active(TravelMode.BIKE),
        )
        assertEquals(
            setOf(RouteOption.FERRIES, RouteOption.STAIRS, RouteOption.SHORTEST),
            all.active(TravelMode.WALK),
        )
        assertTrue(all.any)
        assertFalse(RouteOptions().any)
    }

    @Test
    fun capabilityMatrixReflectsWhatEachEngineActuallyCarries() {
        assertEquals(
            setOf(RouteOption.HIGHWAYS, RouteOption.TOLLS, RouteOption.FERRIES, RouteOption.UNPAVED, RouteOption.SHORTEST),
            RouteOptionSupport.support(RouterChoice.VALHALLA, TravelMode.DRIVE),
        )
        assertEquals(
            setOf(RouteOption.FERRIES, RouteOption.UNPAVED, RouteOption.SHORTEST),
            RouteOptionSupport.support(RouterChoice.VALHALLA, TravelMode.BIKE),
        )
        assertEquals(
            setOf(RouteOption.FERRIES, RouteOption.STAIRS, RouteOption.SHORTEST),
            RouteOptionSupport.support(RouterChoice.VALHALLA, TravelMode.WALK),
        )
        // Apple 16+ carries only driving highway/toll preferences; older iOS carries none.
        assertEquals(
            setOf(RouteOption.HIGHWAYS, RouteOption.TOLLS),
            RouteOptionSupport.support(RouterChoice.APPLE, TravelMode.DRIVE, appleAvoidOptions = true),
        )
        assertTrue(RouteOptionSupport.support(RouterChoice.APPLE, TravelMode.DRIVE, appleAvoidOptions = false).isEmpty())
        // OSRM has no avoid/parameter surface in Kite's request.
        assertTrue(RouteOptionSupport.support(RouterChoice.OSRM, TravelMode.DRIVE).isEmpty())
        // The engine-keyed matrix spells out Google's narrow driving surface for every mode.
        assertEquals(
            setOf(RouteOption.HIGHWAYS, RouteOption.TOLLS, RouteOption.FERRIES),
            RouteOptionSupport.support(RouteEngine.GOOGLE, TravelMode.DRIVE),
        )
        assertTrue(RouteOptionSupport.support(RouteEngine.GOOGLE, TravelMode.BIKE).isEmpty())
        assertTrue(RouteOptionSupport.support(RouteEngine.GOOGLE, TravelMode.WALK).isEmpty())
        assertEquals(
            setOf(RouteOption.HIGHWAYS, RouteOption.TOLLS),
            RouteOptionSupport.support(RouteEngine.APPLE, TravelMode.DRIVE, appleAvoidOptions = true),
        )
        assertTrue(RouteOptionSupport.support(RouteEngine.OSRM, TravelMode.BIKE).isEmpty())
        assertTrue(RouteOptionSupport.support(RouteEngine.OSRM, TravelMode.WALK).isEmpty())
    }

    @Test
    fun unsupportedActiveOptionsAreReportedByTheActualEngine() {
        val all = RouteOptions(
            avoidHighways = true, avoidTolls = true, avoidFerries = true,
            avoidUnpaved = true, preference = RoutePreference.SHORTEST,
        )
        assertEquals(
            setOf(RouteOption.HIGHWAYS, RouteOption.TOLLS, RouteOption.FERRIES, RouteOption.UNPAVED, RouteOption.SHORTEST),
            RouteOptionSupport.unsupported(all, RouterChoice.OSRM, TravelMode.DRIVE),
        )
        // Apple can enforce driving highways/tolls on iOS 16+, never ferries/unpaved/shortest.
        val apple = RouteOptionSupport.unsupported(all, RouterChoice.APPLE, TravelMode.DRIVE, appleAvoidOptions = true)
        assertEquals(setOf(RouteOption.FERRIES, RouteOption.UNPAVED, RouteOption.SHORTEST), apple)
        assertTrue(RouteOptionSupport.unsupported(all, RouterChoice.APPLE, TravelMode.DRIVE, appleAvoidOptions = false)
            .containsAll(listOf(RouteOption.HIGHWAYS, RouteOption.TOLLS)))
        // Google's driving preview carries highway/toll/ferry flags; shortest is never a request field.
        val google = RouteOptionSupport.unsupported(all, RouterChoice.AUTO, TravelMode.DRIVE)
            .filter { it != RouteOption.SHORTEST }.toSet()
        assertTrue(google.isEmpty(), "AUTO/Valhalla carries the driving options: $google")

        val report = RouteOptionSupport.report(all, "osm", TravelMode.DRIVE)!!
        assertEquals(RouteEngine.OSRM, report.engine)
        assertEquals(RouteOptionSupport.unsupported(all, RouterChoice.OSRM, TravelMode.DRIVE), report.unsupported)
        assertFalse(report.clean)
        assertNull(RouteOptionSupport.report(all, "unknown-provider", TravelMode.DRIVE))

        val googleReport = RouteOptionSupport.report(
            RouteOptions(avoidHighways = true, avoidFerries = true), "google", TravelMode.DRIVE,
        )!!
        assertEquals(RouteEngine.GOOGLE, googleReport.engine)
        assertTrue(googleReport.clean, "Google driving carries highways and ferries: $googleReport")
        val googleWalk = RouteOptionSupport.report(
            RouteOptions(avoidStairs = true), "google", TravelMode.WALK,
        )!!
        assertEquals(setOf(RouteOption.STAIRS), googleWalk.unsupported)
    }

    @Test
    fun valhallaEncodesDriveOptionsExactly() {
        val options = RouteOptions(
            avoidHighways = true, avoidTolls = true, avoidFerries = true,
            avoidUnpaved = true, avoidStairs = true, preference = RoutePreference.SHORTEST,
        )
        val body = ValhallaRouting.requestBody(here, there, TravelMode.DRIVE, options, emptyList(), false)
        assertEquals("auto", body["costing"])
        val optionsMap = body["costing_options"].asMap() ?: error("missing costing_options")
        val auto = optionsMap["auto"].asMap() ?: error("missing auto options")
        assertEquals(0.0, (auto["use_highways"] as? Number)?.toDouble())
        assertEquals(0.0, (auto["use_tolls"] as? Number)?.toDouble())
        assertEquals(0.0, (auto["use_ferry"] as? Number)?.toDouble())
        assertEquals(true, auto["exclude_unpaved"])
        assertEquals(true, auto["shortest"])
        // Walking/bicycle drivers are never sent to the car profile.
        assertFalse(auto.containsKey("use_stairs"))
        assertFalse(auto.containsKey("step_penalty"))
        assertFalse(auto.containsKey("use_tracks"))
        assertFalse(auto.containsKey("avoid_bad_surfaces"))
    }

    @Test
    fun valhallaEncodesBikeAndWalkOptionsExactly() {
        val bike = RouteOptions(avoidHighways = true, avoidTolls = true, avoidStairs = true, avoidFerries = true, avoidUnpaved = true)
        val bikeBody = ValhallaRouting.requestBody(here, there, TravelMode.BIKE, bike, emptyList(), false)
        val bicycle = (bikeBody["costing_options"].asMap() ?: error("missing bicycle options"))["bicycle"].asMap()
            ?: error("missing bicycle key")
        assertEquals(1.0, (bicycle["avoid_bad_surfaces"] as? Number)?.toDouble())
        assertEquals(0.0, (bicycle["use_ferry"] as? Number)?.toDouble())
        assertFalse(bicycle.containsKey("use_highways"))
        assertFalse(bicycle.containsKey("use_tolls"))
        assertFalse(bicycle.containsKey("use_stairs"))
        assertFalse(bicycle.containsKey("use_tracks"))
        assertFalse(bicycle.containsKey("exclude_unpaved"))

        val walk = RouteOptions(avoidHighways = true, avoidTolls = true, avoidStairs = true, avoidFerries = true, avoidUnpaved = true)
        val walkBody = ValhallaRouting.requestBody(here, there, TravelMode.WALK, walk, emptyList(), false)
        val pedestrian = (walkBody["costing_options"].asMap() ?: error("missing pedestrian options"))["pedestrian"].asMap()
            ?: error("missing pedestrian key")
        assertEquals(3600.0, (pedestrian["step_penalty"] as? Number)?.toDouble())
        assertEquals(0.0, (pedestrian["use_ferry"] as? Number)?.toDouble())
        assertFalse(pedestrian.containsKey("use_stairs"))
        assertFalse(pedestrian.containsKey("use_highways"))
        assertFalse(pedestrian.containsKey("use_tolls"))
        assertFalse(pedestrian.containsKey("use_tracks"))
    }

    @Test
    fun valhallaLeavesTheHistoricalBodyUntouchedWithoutOptions() {
        val body = ValhallaRouting.requestBody(here, there, TravelMode.DRIVE, RouteOptions(), emptyList(), true, heading = 90.0)
        assertFalse(body.containsKey("costing_options"))
        assertEquals(2, body["alternates"])
        assertEquals("auto", body["costing"])
        val first = (body["locations"] as List<*>).first() as Map<*, *>
        assertEquals(90.0, (first["heading"] as? Number)?.toDouble())
    }

    @Test
    fun googleEncodesHighwayTollAndFerryFlags() {
        val all = DirectionsPb.build(here, there, TravelMode.DRIVE, avoidHighways = true, avoidTolls = true, avoidFerries = true)
        assertTrue(all.contains("!1b1"))
        assertTrue(all.contains("!2b1"))
        assertTrue(all.contains("!3b1"))
        assertTrue(all.contains("!6m59"), "three avoid flags increase the count: $all")
        assertTrue(all.contains("!2m7"))
        val noFerry = DirectionsPb.build(here, there, TravelMode.DRIVE, avoidHighways = true, avoidTolls = true)
        assertFalse(noFerry.contains("!3b1"))
        // Avoid flags are a driving-only request field.
        val walk = DirectionsPb.build(here, there, TravelMode.WALK, avoidHighways = true, avoidTolls = true, avoidFerries = true)
        assertFalse(walk.contains("!3b1"))
    }
}
