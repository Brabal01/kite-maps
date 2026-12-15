package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage G-5 (G12–G15) pure-core proof: Open-Meteo ETA checkpoints/parser/status,
 * EV connector/profile/planner honesty, widget deep links/privacy/refresh floor,
 * and Siri command resolution with the cold-start queue.
 */
class AuroraStageG5WeatherEvWidgetsSiriTests {

    private fun line(points: List<LatLng>): List<LatLng> = points

    // ---- G12 route weather ----

    @Test
    fun checkpointsSampleShortAndLongRoutes() {
        val short = line(listOf(LatLng(49.59, 17.25), LatLng(49.60, 17.26)))
        val shortPoints = RouteWeatherPolicy.checkpoints(short, departureMillis = 1_000_000L, routeDurationSeconds = 600.0)
        assertEquals(2, shortPoints.size)
        assertEquals(1_000_000L, shortPoints.first().etaMillis)
        assertEquals(1_600_000L, shortPoints.last().etaMillis)
        assertEquals(short.first(), shortPoints.first().point)
        assertEquals(short.last(), shortPoints.last().point)

        // ≥40 km: midpoint added; ≥250 km: thirds (4 checkpoints).
        val long = line(listOf(LatLng(49.59, 17.25), LatLng(49.85, 17.60), LatLng(50.10, 18.00)))
        assertTrue(Geo.length(long) >= 40_000.0)
        val longPoints = RouteWeatherPolicy.checkpoints(long, departureMillis = 0L, routeDurationSeconds = 3600.0)
        assertEquals(3, longPoints.size)
        assertEquals(1800.0, longPoints[1].offsetSeconds, 1e-9)
        assertEquals(1_800_000L, longPoints[1].etaMillis)
    }

    @Test
    fun openMeteoParserMatchesNearestHourToEta() {
        val start = RouteWeatherClient.isoHourToEpochMillis("2026-12-14T13:00")!!
        val json = """
            {"hourly":{"time":["2026-12-14T12:00","2026-12-14T13:00","2026-12-14T14:00"],
            "temperature_2m":[1.0,2.5,4.0],"precipitation_probability":[10,40,90],
            "weather_code":[0,61,95],"wind_speed_10m":[5.0,12.0,55.0]}}
        """.encodeToByteArray()
        val values = RouteWeatherClient.parseHourlyForecast(json, etaMillis = start + 20 * 60_000L)!!
        assertEquals(2.5, values.temperatureC)
        assertEquals(40, values.precipitationProbability)
        assertEquals(61, values.weatherCode)
        assertEquals(12.0, values.windSpeedKmh)
        // 13:50 rounds to the 14:00 hour.
        val later = RouteWeatherClient.parseHourlyForecast(json, etaMillis = start + 50 * 60_000L)!!
        assertEquals(95, later.weatherCode)
        assertEquals(null, RouteWeatherClient.parseHourlyForecast("{}".encodeToByteArray(), 0L))
    }

    @Test
    fun weatherHazardsLabelsAndTemperatureUnits() {
        assertEquals(setOf(WeatherHazard.FOG), RouteWeatherPolicy.hazardsFor(45, 5.0, 0))
        assertEquals(setOf(WeatherHazard.RAIN, WeatherHazard.ICE), RouteWeatherPolicy.hazardsFor(66, 5.0, 80))
        assertEquals(setOf(WeatherHazard.SNOW), RouteWeatherPolicy.hazardsFor(71, 5.0, 10))
        assertEquals(setOf(WeatherHazard.STORM, WeatherHazard.HIGH_WIND), RouteWeatherPolicy.hazardsFor(95, 80.0, 90))
        assertEquals("Clear sky", RouteWeatherPolicy.wmoLabel(0, czech = false))
        assertEquals("Jasno", RouteWeatherPolicy.wmoLabel(0, czech = true))
        assertEquals("Déšť", RouteWeatherPolicy.wmoLabel(61, czech = true))
        assertEquals("Bouřka", RouteWeatherPolicy.wmoLabel(95, czech = true))
        assertEquals("Počasí nedostupné", RouteWeatherPolicy.wmoLabel(null, czech = true))
        assertEquals("20 °C", RouteWeatherPolicy.formatTemperature(20.0, metric = true))
        assertEquals("68 °F", RouteWeatherPolicy.formatTemperature(20.0, metric = false))
        assertEquals("32 °F", RouteWeatherPolicy.formatTemperature(0.0, metric = false))
    }

    @Test
    fun weatherCacheBucketIsStableWithinFiveMinuteWindow() {
        val base = 1_800_000_000_000L
        val keyA = RouteWeatherPolicy.cacheBucketKey("route1", base)
        val keyB = RouteWeatherPolicy.cacheBucketKey("route1", base + 1L)
        val keyC = RouteWeatherPolicy.cacheBucketKey("route1", base + 299_999L)
        assertEquals(keyA, keyB)
        assertEquals(keyA, keyC, "leave-now ticks inside one 5-minute bucket share one fetch")
        assertFalse(keyA == RouteWeatherPolicy.cacheBucketKey("route1", base + 300_000L))
        assertFalse(keyA == RouteWeatherPolicy.cacheBucketKey("route2", base))
    }

    @Test
    fun weatherStatusHorizonAndFreshness() {
        val now = 1_800_000_000_000L
        assertFalse(RouteWeatherPolicy.beyondHorizon(now + 3L * 86_400_000L, now))
        assertTrue(RouteWeatherPolicy.beyondHorizon(now + 8L * 86_400_000L, now))
        val weather = RouteWeather(emptyList(), fetchedAtMillis = now, status = RouteWeatherStatus.COMPLETE)
        assertEquals(45L, weather.ageMinutes(now + 45 * 60_000L))
        assertEquals(0L, weather.ageMinutes(now - 60_000L), "age never negative")
        assertEquals("Open-Meteo · CC BY 4.0", RouteWeatherPolicy.ATTRIBUTION)
    }

    // ---- G13 EV charging ----

    private fun charger(
        id: String,
        power: Int?,
        connectors: Set<EvConnectorType>,
        at: LatLng,
    ) = EvCharger(id, "Charger $id", at, connectors, power, "Op", Double.POSITIVE_INFINITY)

    @Test
    fun connectorTagParsingAndFiltering() {
        assertEquals(EvConnectorType.TYPE_2, EvConnectorType.ofOsmSocket("type2"))
        assertEquals(EvConnectorType.TYPE_2, EvConnectorType.ofOsmSocket("type_2"))
        assertEquals(EvConnectorType.CCS, EvConnectorType.ofOsmSocket("ccs_combo1"))
        assertEquals(EvConnectorType.CHADEMO, EvConnectorType.ofOsmSocket("chademo"))
        assertEquals(EvConnectorType.NACS, EvConnectorType.ofOsmSocket("tesla_nacs"))
        assertEquals(null, EvConnectorType.ofOsmSocket("schuko"))
        assertEquals(EvConnectorType.CCS, EvConnectorType.ofOsmTagKey("socket:ccs"))
        assertEquals(null, EvConnectorType.ofOsmTagKey("capacity"))

        val profile = EvVehicleProfile(
            batteryKwh = 58.0, usableRangeKm = 250.0, currentSocPercent = 80,
            connectors = setOf(EvConnectorType.CCS), minPowerKw = 100,
        )
        val fast = charger("fast", 150, setOf(EvConnectorType.CCS), LatLng(49.59, 17.25))
        val slow = charger("slow", 50, setOf(EvConnectorType.CCS), LatLng(49.59, 17.25))
        val wrongPlug = charger("plug", 300, setOf(EvConnectorType.CHADEMO), LatLng(49.59, 17.25))
        val unknownPower = charger("unknown", null, setOf(EvConnectorType.CCS), LatLng(49.59, 17.25))
        assertTrue(EvCharging.isCompatible(fast, profile))
        assertFalse(EvCharging.isCompatible(slow, profile), "50 kW below the 100 kW floor")
        assertFalse(EvCharging.isCompatible(wrongPlug, profile))
        assertTrue(EvCharging.isCompatible(unknownPower, profile), "unknown power is not disqualifying")
        assertEquals(50, EvCharging.parseMaxPowerKw("50 kW"))
        assertEquals(null, EvCharging.parseMaxPowerKw("unknown"))
    }

    @Test
    fun overpassChargerParserReadsRealOsmShape() {
        val json = """
            {"elements":[
              {"type":"node","id":1,"lat":49.591,"lon":17.251,
               "tags":{"amenity":"charging_station","name":"Centrum","operator":"CEZ",
                       "socket:type2":"yes","socket:ccs":"yes","socket:chademo":"no","maxpower":"150 kW"}},
              {"type":"way","id":2,"nodes":[1,2],
               "geometry":[{"lat":49.600,"lon":17.260},{"lat":49.602,"lon":17.262}],
               "tags":{"amenity":"charging_station","socket:tesla_nacs":"yes"}},
              {"type":"node","id":3,"lat":49.5,"lon":17.2,"tags":{"amenity":"cafe"}}
            ]}
        """.encodeToByteArray()
        val route = listOf(LatLng(49.590, 17.250), LatLng(49.600, 17.260))
        val chargers = EvCharging.parseOverpassChargers(json, route)
        assertEquals(2, chargers.size)
        val first = chargers.first()
        assertEquals("Centrum", first.name)
        assertEquals(setOf(EvConnectorType.TYPE_2, EvConnectorType.CCS), first.connectors)
        assertEquals(150, first.maxPowerKw)
        assertEquals("CEZ", first.operatorName)
        assertTrue(first.distanceFromRouteMeters < 200.0, "${first.distanceFromRouteMeters}")
        assertEquals(setOf(EvConnectorType.NACS), chargers[1].connectors)
    }

    @Test
    fun chargeStopPlannerWithinRangeAndMultiStop() {
        val route = listOf(LatLng(49.59, 17.25), LatLng(50.60, 18.60))
        val profile = EvVehicleProfile(
            batteryKwh = 58.0, usableRangeKm = 200.0, currentSocPercent = 80,
            connectors = setOf(EvConnectorType.CCS), minPowerKw = 50,
        )
        // 80% − 15% reserve of 200 km ≈ 130 km reachable.
        assertEquals(130.0, profile.estimatedReachableKm(), 1e-9)
        val near130 = Geo.point(route, 130_000.0)
        val chargers = listOf(
            charger("near-stop", 150, setOf(EvConnectorType.CCS), near130),
            charger("far", 150, setOf(EvConnectorType.CCS), LatLng(49.59, 17.25)),
            charger("wrong", 300, setOf(EvConnectorType.CHADEMO), near130),
        )
        val shortPlan = EvChargeStopPlanner.plan(route, routeDistanceKm = 100.0, profile, chargers)
        assertFalse(shortPlan.needsCharging)
        assertEquals(emptyList(), shortPlan.stops)

        val longPlan = EvChargeStopPlanner.plan(route, routeDistanceKm = 450.0, profile, chargers)
        assertTrue(longPlan.needsCharging)
        // Subsequent legs respect the 15% reserve: 200 km × 85% = 170 km spacing.
        assertEquals(listOf(130.0, 300.0), longPlan.stops.map { it.atKm })
        assertEquals("near-stop", longPlan.stops.first().candidates.first().id)
        assertTrue(longPlan.stops.first().candidates.none { it.id == "wrong" })
    }

    @Test
    fun wayCenterAndType2ComboParseAsCcs150kw() {
        // Real `out center tags` way shape + European CCS2 tagging.
        val json = """
            {"elements":[
              {"type":"way","id":9,
               "center":{"lat":49.591,"lon":17.251},
               "tags":{"amenity":"charging_station","name":"Rychlonabíječka",
                       "socket:type2_combo":"yes","socket:type2_combo:output":"150 kW",
                       "socket:type2":"yes","operator":"CEZ"}}
            ]}
        """.encodeToByteArray()
        val chargers = EvCharging.parseOverpassChargers(json)
        assertEquals(1, chargers.size, "out-center ways must not be dropped")
        assertEquals(EvConnectorType.CCS, EvConnectorType.ofOsmSocket("type2_combo"))
        assertEquals(EvConnectorType.CCS, EvConnectorType.ofOsmSocket("type1_combo"))
        assertEquals(EvConnectorType.CCS, EvConnectorType.ofOsmTagKey("socket:type2_combo"))
        assertEquals(setOf(EvConnectorType.CCS, EvConnectorType.TYPE_2), chargers.single().connectors)
        assertEquals(150, chargers.single().maxPowerKw)
        assertTrue(chargers.single().location.lat > 49.59 && chargers.single().location.lat < 49.60)
    }

    @Test
    fun evProfileJsonAndDisclaimerHonesty() {
        val profile = EvVehicleProfile(
            batteryKwh = 62.5, usableRangeKm = 280.0, currentSocPercent = 65,
            reserveSocPercent = 15, connectors = setOf(EvConnectorType.CCS, EvConnectorType.TYPE_2),
            minPowerKw = 100,
        )
        assertEquals(profile, EvVehicleProfile.decode(profile.encode()))
        assertEquals(null, EvVehicleProfile.decode(mapOf("batteryKwh" to 58.0)))
        val en = EvChargingPolicy.disclaimer(czech = false)
        val cz = EvChargingPolicy.disclaimer(czech = true)
        assertTrue(en.contains("NEVER guaranteed"), en)
        assertTrue(cz.contains("nikdy zaručeny") || cz.contains("nejsou nikdy zaručeny"), cz)
        assertEquals("null", SettingsPreferenceContract.spec("evProfile")?.defaultValue)
        assertEquals("travelMode", SettingsPreferenceContract.specs[SettingsPreferenceContract.specs.lastIndex - 8].key)
        assertEquals("transitVehicleSource", SettingsPreferenceContract.specs[SettingsPreferenceContract.specs.lastIndex - 1].key)
        assertEquals("fuelGrade", SettingsPreferenceContract.specs.last().key)
    }

    // ---- G14 widgets ----

    @Test
    fun widgetDeepLinksRoundTripEveryTarget() {
        assertEquals(WidgetDeepLinks.Target.Home, WidgetDeepLinks.parse(WidgetDeepLinks.home()))
        assertEquals(WidgetDeepLinks.Target.Work, WidgetDeepLinks.parse(WidgetDeepLinks.work()))
        assertEquals(WidgetDeepLinks.Target.Car, WidgetDeepLinks.parse(WidgetDeepLinks.car()))
        assertEquals(WidgetDeepLinks.Target.Favorites, WidgetDeepLinks.parse(WidgetDeepLinks.favorites()))
        assertEquals(WidgetDeepLinks.Target.Departures, WidgetDeepLinks.parse(WidgetDeepLinks.departures()))
        val saved = WidgetDeepLinks.Target.Saved("parking:123")
        assertEquals(saved, WidgetDeepLinks.parse(WidgetDeepLinks.encode(saved)))
        val messy = WidgetDeepLinks.Target.Saved("stop 1/a:50%")
        assertEquals(messy, WidgetDeepLinks.parse(WidgetDeepLinks.encode(messy)))
        assertEquals("stop 1/a:50%", (WidgetDeepLinks.parse(WidgetDeepLinks.saved("stop 1/a:50%")) as WidgetDeepLinks.Target.Saved).id)
        val messyStop = WidgetDeepLinks.Target.Stop("obehy", "stop 1/a:50%")
        assertEquals(messyStop, WidgetDeepLinks.parse(WidgetDeepLinks.encode(messyStop)))
        val stop = WidgetDeepLinks.Target.Stop("obehy", "jdf:stop:42")
        assertEquals(stop, WidgetDeepLinks.parse(WidgetDeepLinks.encode(stop)))
        assertEquals(null, WidgetDeepLinks.parse("https://example.com/widget/home"))
        assertEquals(null, WidgetDeepLinks.parse("kite://other/home"))
        assertEquals(null, WidgetDeepLinks.parse("kite://widget/unknown"))
        assertTrue(WidgetDeepLinks.isWidgetLink("kite://widget/car"))
    }

    @Test
    fun widgetPrivacyRedactsInPrivateModeAndRefreshFloorsAt15Minutes() {
        assertEquals("Office Park", WidgetPrivacyPolicy.sanitized("Office Park", privateMode = false, redacted = "Place"))
        assertEquals("Place", WidgetPrivacyPolicy.sanitized("Office Park", privateMode = true, redacted = "Place"))
        assertEquals("", WidgetPrivacyPolicy.sanitized(null, privateMode = false, redacted = "Place"))
        assertEquals(900, WidgetRefreshPolicy.MIN_REFRESH_SECONDS)
        assertEquals(900, WidgetRefreshPolicy.effectiveIntervalSeconds(60))
        assertEquals(3600, WidgetRefreshPolicy.effectiveIntervalSeconds(3600))
        assertEquals(
            1_000_000L + 900_000L,
            WidgetRefreshPolicy.nextRefreshAtMillis(1_000_000L, requestedSeconds = 60),
        )
        assertTrue(WidgetRefreshPolicy.appGroupGapExplanation(czech = false).contains("App Group"))
        assertTrue(WidgetRefreshPolicy.appGroupGapExplanation(czech = true).contains("App Group"))
    }

    // ---- G15 Siri ----

    @Test
    fun siriResolutionCoversAllFiveCommands() {
        assertEquals(SiriCommand.HOME, SiriShortcutPolicy.fromKindName("HOME"))
        assertEquals(SiriCommand.WORK, SiriShortcutPolicy.fromKindName("work"))
        assertEquals(SiriCommand.CAR, SiriShortcutPolicy.fromKindName("car"))
        assertEquals(SiriCommand.FAVORITES, SiriShortcutPolicy.fromKindName("favorites"))
        assertEquals(SiriCommand.DEPARTURES, SiriShortcutPolicy.fromKindName("departures"))
        assertEquals(null, SiriShortcutPolicy.fromKindName("bogus"))
        assertEquals(null, SiriShortcutPolicy.fromKindName(null))
    }

    @Test
    fun siriMissingAddressIdleVersusMidDrive() {
        // Idle Home/Work: caller opens the picker (no message needed).
        assertEquals(null, SiriShortcutPolicy.missingMessage(SiriCommand.HOME, czech = false, midDrive = false))
        assertEquals(null, SiriShortcutPolicy.missingMessage(SiriCommand.WORK, czech = true, midDrive = false))
        // Mid-drive: localized voice alerts that never interrupt guidance.
        assertTrue(SiriShortcutPolicy.missingMessage(SiriCommand.HOME, false, true)!!.contains("No home"))
        assertTrue(SiriShortcutPolicy.missingMessage(SiriCommand.HOME, true, true)!!.contains("domov"))
        assertTrue(SiriShortcutPolicy.missingMessage(SiriCommand.WORK, false, true)!!.contains("No work"))
        assertTrue(SiriShortcutPolicy.missingMessage(SiriCommand.WORK, true, true)!!.contains("práci"))
        // Car always gets a clear message; Favorites/Departures never need an address.
        assertTrue(SiriShortcutPolicy.missingMessage(SiriCommand.CAR, false, false)!!.contains("parking spot"))
        assertTrue(SiriShortcutPolicy.missingMessage(SiriCommand.CAR, true, true)!!.contains("auta"))
        assertEquals(null, SiriShortcutPolicy.missingMessage(SiriCommand.FAVORITES, false, true))
        assertEquals(null, SiriShortcutPolicy.missingMessage(SiriCommand.DEPARTURES, true, false))
        assertEquals("No home saved yet.", SiriShortcutPolicy.missingNotice(SiriCommand.HOME, czech = false))
    }

    @Test
    fun siriColdStartQueueExecutesOnce() {
        val queue = SiriLaunchQueue()
        assertFalse(queue.isReady)
        // Before readiness: held, latest wins, nothing executes yet.
        assertEquals(null, queue.enqueue(SiriCommand.HOME))
        assertEquals(SiriCommand.HOME, queue.pendingCommand)
        assertEquals(null, queue.enqueue(SiriCommand.CAR))
        assertEquals(SiriCommand.CAR, queue.pendingCommand)
        // Flush executes the held command exactly once.
        assertEquals(SiriCommand.CAR, queue.markReady())
        assertEquals(null, queue.pendingCommand)
        assertEquals(null, queue.markReady(), "second flush is a no-op (never duplicated)")
        // After readiness commands pass straight through.
        assertEquals(SiriCommand.DEPARTURES, queue.enqueue(SiriCommand.DEPARTURES))
    }
}
