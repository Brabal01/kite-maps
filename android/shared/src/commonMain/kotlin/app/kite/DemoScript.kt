package app.kite

import app.kite.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.kite.map.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp

/**
 * Screenshot runs only (the build starts Kite with an extra "demo" saying which screen): puts
 * the app in a known state so the build's emulator can take a picture of each screen.
 */
object DemoScript {
    var step: String? = null; private set
    /** The map drawer, for the made-up Waze reports. */
    var kite: KiteMap? = null
    val active get() = step != null

    fun start(model: AppModel, s: String) {
        step = s
        Voice.silent = true
        // A drive left over from the last screenshot run isn't one to offer again.
        model.dismissResume()
        val st = AppSettings
        // Past the first-launch pages, unless that's what's being checked.
        if (s != "welcome" && s != "wazeintro") { st.welcomed = true; st.wazeAsked = true }
        // Settings stay between runs: only the trains step has its layers on.
        if (s != "rail") { st.terrain = false; st.transitLines = false }
        // The map button's choice and the zoom setting are kept too: start each shot from the usual view.
        st.driveLook = MapLook.TILTED
        st.mapZoom = if (s == "closer") MapZoom.CLOSER else if (s == "wider") MapZoom.WIDER else MapZoom.NORMAL
        model.scope.launch { run(model, s) }
    }

    private fun center(model: AppModel, lat: Double, lng: Double, zoom: Double, bearing: Double = 0.0) {
        kite?.keepCamera()
        model.map?.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder()
            .target(LatLng(lat, lng)).zoom(zoom).bearing(bearing).build()))
    }

    private val home get() = Place("demo-home", "Home", LatLng(51.4600, -0.9750), "demo", address = "Home")
    private val pub get() = Place("demo-pub", "The Old Bell Traditional Pub, Restaurant and Rooms by the River", LatLng(51.4545, -0.9690), "demo",
        address = "123 Long Address Road, Somewhere Quite Far Away, Reading")

    /** Moves the car along the drive's current route (a new one after a reroute) at town speed. */
    private suspend fun drive(model: AppModel, leaveAt: Double?, speed0: Double = 14.0, maxSeconds: Int = 900, realistic: Boolean = false) {
        var pos = LocationService.last?.coord ?: return
        LocationService.simulating = true
        var off = 0
        var offBearing = 0.0
        var speed = if (realistic) 3.0 else speed0
        for (t in 0 until maxSeconds) {
            val nav = model.nav ?: break
            if (nav.arrived) break
            val line = nav.route.polyline
            if (line.size < 2) break
            val cum = Geo.cumulative(line)
            val total = cum.last()
            val along = Geo.project(pos, line, cum).along
            if (realistic) {
                // Speed up at about 2 m/s² and slow down as the road asks.
                val want = targetSpeed(nav, along, speed0)
                speed = if (want > speed) kotlin.math.min(want, speed + 2.0) else kotlin.math.max(want, speed - 3.0)
            }
            if (leaveAt != null && off == 0 && along / total > leaveAt) {
                off = 1
                val ahead = Geo.point(line, kotlin.math.min(along + 30, total), cum)
                offBearing = (Geo.bearing(pos, ahead) + 90) % 360
            }
            val next = if (off in 1..20) {
                off++
                val r = toRadians(offBearing)
                LatLng(pos.lat + speed * kotlin.math.cos(r) / 110_540, pos.lng + speed * kotlin.math.sin(r) / (111_320 * kotlin.math.cos(toRadians(pos.lat))))
            } else Geo.point(line, kotlin.math.min(along + speed, total), cum)
            val course = Geo.bearing(pos, next)
            pos = next
            LocationService.inject(Fix(pos.lat, pos.lng, 5.0, speed, course, 0.0, nowMillis()))
            delay(1000)
        }
        klog("KiteTrace", "test drive over: ${if (model.nav == null) "arrived" else "still driving"}")
    }

    /**
     * Long test drives for a bug hunt ("-demo long:m3"): the car starts at a real spot and drives the
     * whole route in real time, at the road's speed limit, slowing for turns and roundabouts, with
     * everything Kite shows and would say written to the log ("KiteTrace").
     * Flags after the name: ":off" leaves the route halfway (rerouting), ":km" kilometres, ":waze" road
     * alerts on, ":dark" dark theme, ":sat" satellite map, ":flat" the same speed the whole way.
     */
    private class TestDrive(val start: LatLng, val to: Place, val mode: TravelMode = TravelMode.DRIVE)

    private val longDrives = mapOf(
        // Southampton (St Denys) to Heathrow: town, M27/M3/M25 junctions, motorway merges.
        "m3" to TestDrive(LatLng(50.9228, -1.3851), Place("demo-lhr", "Heathrow Terminal 5", LatLng(51.4723, -0.4900), "demo")),
        // Southampton city centre to the General Hospital: roundabouts, traffic lights, close turns.
        "town" to TestDrive(LatLng(50.9049, -1.4043), Place("demo-sgh", "Southampton General Hospital", LatLng(50.9330, -1.4339), "demo")),
        // Southampton to Portsmouth on the M27, ending in Portsmouth's one-way streets.
        "m27" to TestDrive(LatLng(50.9097, -1.4044), Place("demo-pompey", "Portsmouth Harbour", LatLng(50.7967, -1.1078), "demo")),
        // Cardiff to Swansea on the M4 (Wales).
        "wales" to TestDrive(LatLng(51.4816, -3.1791), Place("demo-swansea", "Swansea", LatLng(51.6214, -3.9436), "demo")),
        // Edinburgh to Glasgow on the M8 (Scotland).
        "scotland" to TestDrive(LatLng(55.9533, -3.1883), Place("demo-glasgow", "Glasgow Central", LatLng(55.8591, -4.2581), "demo")),
        // Reading to Oxford on A roads: country roundabouts, villages, speed limit changes.
        "aroads" to TestDrive(LatLng(51.4543, -0.9731), Place("demo-oxford", "Oxford", LatLng(51.7520, -1.2577), "demo")),
        // Heathrow into central London: the A4, many lanes, ULEZ and the congestion charge zone.
        "london" to TestDrive(LatLng(51.4700, -0.4543), Place("demo-tower", "Tower Bridge", LatLng(51.5055, -0.0754), "demo")),
        // Birmingham: the M6 at Spaghetti Junction into the city centre.
        "brum" to TestDrive(LatLng(52.5307, -1.8247), Place("demo-bullring", "Bullring", LatLng(52.4774, -1.8936), "demo")),
        // Bristol: the M32 into town, then over to Clifton.
        "bristol" to TestDrive(LatLng(51.4935, -2.5611), Place("demo-clifton", "Clifton Suspension Bridge", LatLng(51.4549, -2.6278), "demo")),
        // Manchester: the M60 ring road to Old Trafford.
        "manchester" to TestDrive(LatLng(53.4604, -2.1594), Place("demo-oldtrafford", "Old Trafford", LatLng(53.4631, -2.2913), "demo")),
        // On foot across Southampton: Central station to the Bargate.
        "walk" to TestDrive(LatLng(50.9077, -1.4134), Place("demo-bargate", "Bargate", LatLng(50.9030, -1.4043), "demo"), TravelMode.WALK),
        // By bike: Southampton Common to Woolston over the Itchen Bridge.
        "bike" to TestDrive(LatLng(50.9300, -1.4100), Place("demo-woolston", "Woolston", LatLng(50.8990, -1.3780), "demo"), TravelMode.BIKE),
    )

    private suspend fun longDrive(model: AppModel, what: String) {
        val name = what.substringBefore(":")
        val flags = what.split(":").drop(1).toSet()
        val d = longDrives[name] ?: run { klog("KiteTrace", "no test drive called $name"); return }
        val st = AppSettings
        st.units = if ("km" in flags) UnitsMode.METRIC else UnitsMode.YARDS
        st.theme = if ("dark" in flags) ThemeMode.DARK else ThemeMode.LIGHT
        st.satellite = "sat" in flags
        st.waze = "waze" in flags
        LocationService.simulating = true
        LocationService.inject(Fix(d.start.lat, d.start.lng, 5.0, 0.0, 0.0, 0.0, nowMillis()))
        center(model, d.start.lat, d.start.lng, 15.0)
        delay(3000)
        model.select(d.to); delay(2000)
        model.openDirections(d.to)
        delay(1000)
        if (d.mode != TravelMode.DRIVE) model.setMode(d.mode)
        for (i in 0 until 60) { if (model.directions?.route != null) break; delay(1000) }
        val r = model.directions?.route
        klog("KiteTrace", "test drive $what (${d.mode}): ${r?.let { "${(it.distanceMeters / 1000).toInt()} km, ${(it.durationSeconds / 60).toInt()} min, ${it.maneuvers.size} steps" } ?: "no route: ${model.directions?.errors}"}")
        if (r == null) return
        delay(2000)
        model.startNavigation(); delay(3000)
        val t0 = nowMillis()
        val average = r.distanceMeters / r.durationSeconds
        val flat = when (d.mode) { TravelMode.WALK -> 1.4; TravelMode.BIKE -> 5.0; TravelMode.DRIVE -> (average * 1.05).coerceIn(8.0, 31.0) }
        drive(model, if ("off" in flags) 0.5 else null, speed0 = flat, maxSeconds = 5 * 3600,
            realistic = d.mode == TravelMode.DRIVE && "flat" !in flags)
        klog("KiteTrace", "test drive $what took ${(nowMillis() - t0) / 60_000} min")
    }

    /** How fast a careful driver goes here: the limit (or the route's average), slower into turns and roundabouts. */
    private fun targetSpeed(nav: Navigator, along: Double, fallback: Double): Double {
        val limit = nav.route.speedLimit(along)?.let { it / 3.6 * 0.95 } ?: fallback
        val next = nav.route.maneuvers.firstOrNull { !it.silent && it.alongMeters > along }
        val toTurn = next?.let { it.alongMeters - along } ?: Double.MAX_VALUE
        val slowFor = when (next?.type) {
            ManeuverType.ROUNDABOUT -> 6.0
            ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.UTURN -> 5.0
            ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT -> 10.0
            ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT -> 20.0
            else -> null
        }
        // Braking gently (about 1.5 m/s²) so the slow-down starts in good time.
        val brake = slowFor?.let { kotlin.math.sqrt(it * it + 2 * 1.5 * kotlin.math.max(0.0, toTurn - 15)) } ?: Double.MAX_VALUE
        return kotlin.math.min(limit, brake).coerceIn(3.0, 33.0)
    }

    /** Made-up Waze reports around Reading, so the badges and the heat map show even if Waze turns the build away. */
    private fun demoWaze(): List<WazeAlert> {
        val c = LatLng(51.4543, -0.9731)
        var seed = 7UL
        fun rnd(): Double { seed = seed * 6364136223846793005UL + 1442695040888963407UL; return (seed shr 11).toDouble() / (1UL shl 53).toDouble() }
        val list = mutableListOf<WazeAlert>()
        val now = nowMillis()
        for (i in 0 until 60) {
            // Most police around two hot spots, a few anywhere.
            val spot = when (i % 3) { 0 -> LatLng(51.4620, -0.9950); 1 -> LatLng(51.4480, -0.9500); else -> c }
            list += WazeAlert("demo-p$i", WazeAlert.Kind.POLICE, location = LatLng(spot.lat + (rnd() - 0.5) * 0.012, spot.lng + (rnd() - 0.5) * 0.02),
                reportedAtMillis = now - (rnd() * 7_200_000).toLong())
        }
        WazeAlert.Kind.entries.forEachIndexed { i, k ->
            if (k != WazeAlert.Kind.POLICE) list += WazeAlert("demo-k$i", k, location = LatLng(c.lat + (i - 3) * 0.004, c.lng + 0.01 * (if (i % 2 == 0) 1 else -1)))
        }
        return list
    }

    private suspend fun run(model: AppModel, step: String) {
        val st = AppSettings
        delay(6000)
        if (step.startsWith("long:")) { longDrive(model, step.removePrefix("long:")); return }
        when (step) {
            "browse", "icons" -> return
            "browse3d", "browse2d" -> {
                // Off a route: the map button follows you in 3D (one tap) or 2D (two taps).
                model.cycleBrowseLook()
                if (step == "browse2d") { delay(2000); model.cycleBrowseLook() }
                return
            }
            "mapsettings" -> { model.tab = AppTab.SETTINGS; return }
            "puckflat", "puckpitch" -> {
                // The car arrow alone on the map, to check it draws the same flat and tilted.
                val m = model.map ?: return
                val at = LatLng(51.4543, -0.9731)
                kite?.keepCamera()
                m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder()
                    .target(at).zoom(17.0).tilt(if (step == "puckpitch") 50.0 else 0.0).bearing(30.0).build()))
                val style = m.style ?: return
                (style.getSource(NavGlide.PUCK) as? GeoJsonSource)?.setGeoJson(Feature.point(at, mapOf("bearing" to 30.0)))
                return
            }
            "welcome" -> { st.welcomed = false; return }
            "wazeintro" -> { st.welcomed = true; st.noGoogle = false; st.wazeAsked = false; return }
            "layers" -> { model.showLayers = true; return }
            "resume" -> {
                // As if the app had closed halfway to Winchester: the card offering to carry on.
                model.resumeOffer = SavedTrip(Place("demo-winchester", "Winchester Cathedral", LatLng(51.0607, -1.3131), "demo"), emptyList(), 0,
                    nowMillis())
                return
            }
            "pickhome" -> { model.picking = PickKind.HOME; return }
            "settings", "wazesettings", "diagnostics" -> { if (step == "wazesettings") st.waze = true; model.tab = AppTab.SETTINGS; return }
            "transit" -> {
                // Reading to London Paddington: trains.
                val to = Place("demo-paddington", "London Paddington", LatLng(51.5154, -0.1755), "demo")
                model.select(to); delay(2000)
                model.openDirections(to)
                model.showTransit()
                return
            }
            "cameras" -> { center(model, 48.137, 11.575, 12.5); return }
            "livecams", "livecamcard" -> {
                // Central London's traffic cameras; then one opened, as if tapped.
                center(model, 51.5045, -0.1260, 13.2)
                LiveCamStore.ensureLoaded()
                if (step == "livecams") return
                repeat(40) { if (LiveCamStore.road.isEmpty()) delay(1000) }
                val here = LatLng(51.5045, -0.1260)
                LiveCamStore.road.minByOrNull { it.location.distanceTo(here) }?.let { model.liveCamRoute = emptyList(); model.liveCam = it }
                return
            }
            "livecamroute", "livecamroutecard" -> {
                // Reading along the M4 to Heathrow: the cameras on the way, before pressing Go.
                st.units = UnitsMode.YARDS
                LiveCamStore.ensureLoaded()
                val to = Place("demo-heathrow", "Heathrow Airport", LatLng(51.4700, -0.4543), "demo")
                model.select(to); delay(2000)
                model.openDirections(to)
                model.detent = SheetDetent.FULL
                if (step == "livecamroute") return
                delay(25_000)
                model.directions?.route?.polyline?.let { line ->
                    val cams = LiveCams.along(LiveCamStore.road, line).map { it.cam }
                    model.liveCamRoute = cams
                    model.liveCam = cams.getOrNull(1) ?: cams.firstOrNull()
                }
                return
            }
            "rail" -> {
                // Central London with the train and tube lines and hill shading on.
                st.transitLines = true; st.terrain = true
                center(model, 51.515, -0.12, 12.6); return
            }
            "wazedemo", "wazetap" -> {
                st.waze = true; st.wazeHeatmap = true; st.wazeOnMap = true
                st.wazeKinds = WazeAlert.Kind.entries.toSet(); st.wazeMaxAge = 0
                val list = demoWaze()
                center(model, 51.4543, -0.9731, 13.6)
                delay(2000)
                kite?.showDemoWaze(list)
                if (step == "wazetap") {
                    delay(1000)
                    model.wazeInfo = list[list.size - 6].copy(subtype = "ACCIDENT_MAJOR", street = "Oxford Road", thumbsUp = 4, reliability = 9,
                        reportedAtMillis = nowMillis() - 18 * 60_000)
                }
                return
            }
            "longname", "longdir" -> {
                // A place with a very long name, its sheet and then directions to it.
                val p = pub.copy(category = "Traditional British pub and restaurant")
                model.select(p)
                if (step == "longdir") { delay(2000); model.openDirections(p) }
                return
            }
            "searchfocus" -> {
                // The search box open with home set and the police heat map on: the legend must hide.
                st.waze = true; st.wazeHeatmap = true; st.home = home; return
            }
            "routechoice", "routepick" -> {
                // Reading to Heathrow: several ways to go (M4, A4...), to check the route screen shows the
                // picked one in teal and the others grey; "routepick" then picks the second one.
                val to = Place("demo-heathrow", "Heathrow Airport", LatLng(51.4700, -0.4543), "demo")
                model.select(to); delay(2000)
                model.openDirections(to)
                for (i in 0 until 40) { if ((model.directions?.current?.size ?: 0) > 1) break; delay(1000) }
                if (step == "routepick" && (model.directions?.current?.size ?: 0) > 1) { delay(2000); model.selectRoute(1) }
                return
            }
            "locationoff" -> return
            "drive", "drivewrong" -> {
                // A test drive: Reading town centre to the stadium, the car moved along the route
                // second by second; "drivewrong" leaves the route halfway to check it finds a new one.
                val to = Place("demo-stadium", "Select Car Leasing Stadium", LatLng(51.4222, -0.9827), "demo")
                model.select(to); delay(2000)
                model.openDirections(to); delay(10000)
                model.startNavigation(); delay(3000)
                drive(model, if (step == "drivewrong") 0.45 else null)
                return
            }
            "transituk" -> {
                // A long trip with many changes: a real plan to central London.
                val to = Place("demo-london", "London", LatLng(51.5072, -0.1276), "demo")
                model.select(to); delay(2000)
                model.openDirections(to)
                model.showTransit()
                model.detent = SheetDetent.FULL
                return
            }
            "wazelink" -> { model.search("https://waze.com/ul/hgcpuvpk4"); return }
            "googlelink" -> {
                model.search("Big Ben https://www.google.com/maps/place/Big+Ben/@51.5007292,-0.1272003,17z/data=!3m1!4b1!4m6!3m5!1s0x487604c38c8cd1d9:0xb78f2474b9a45aa9!8m2!3d51.5007292!4d-0.1246254!16zL20vMGNrcA")
                return
            }
            "mine" -> {
                // Home, work and a parked car around Reading, as icons on the map.
                st.home = home
                st.work = Place("demo-work", "The Oracle", LatLng(51.4515, -0.9655), "demo")
                st.parking = Place("parking:demo", "Parked car", LatLng(51.4560, -0.9690), "osm", category = "Parked at 9:41 AM")
                center(model, 51.4555, -0.9700, 14.2, bearing = 35.0); return
            }
            "board" -> { model.select(Place("demo-reading", "Reading Station", LatLng(51.4588, -0.9719), "demo", category = "Train station")); return }
            "streetview" -> {
                // A fixed place in the town centre, so every run looks the same way.
                val hall = Place("demo-townhall", "Reading Town Hall", LatLng(51.4566, -0.9694), "demo", category = "Concert hall")
                model.select(hall)
                // What Google sends back for the pictures, for the build's log.
                val pano = StreetView.find(hall.location)
                if (pano == null) { klog("KiteTrace", "street view: no panorama"); return }
                val thumb = Http.getOrNull(StreetView.thumbnailUrl(pano, 0.0))
                val tile = Http.getOrNull(StreetView.tileUrl(pano, 0, 0, 1))
                klog("KiteTrace", "street view: pano ${pano.id} thumbnail ${thumb?.code} ${thumb?.body?.size} bytes ${thumb?.headers?.get("content-type")}; tile ${tile?.code} ${tile?.body?.size} bytes")
                return
            }
            "wazemap" -> {
                st.waze = true; st.wazeOnMap = true; st.wazeHeatmap = true
                st.wazeKinds = WazeAlert.Kind.entries.toSet()
                center(model, 51.507, -0.12, 12.3)
                delay(22000)
                klog("KiteTrace", "waze after 28 s: ${Waze.lastStatus?.summary ?: "no answer yet"}; ${WazeWeb.note}")
                return
            }
            "saved" -> {
                st.saved = listOf(
                    Place("demo-pub", "The Old Bell Traditional Pub, Restaurant and Rooms by the River", LatLng(51.4545, -0.9690), "demo",
                        category = "Pub", address = "123 Long Address Road, Somewhere Quite Far Away, Reading"),
                    Place("demo-cafe", "Workhouse Coffee", LatLng(51.4560, -0.9700), "demo"))
                st.home = Place("demo-home", "Home", LatLng(51.4600, -0.9750), "demo", address = "Home")
                model.tab = AppTab.SAVED; return
            }
            "roundabout", "uk", "nextlimit", "flat", "northup", "closer", "wider" -> {
                st.units = UnitsMode.YARDS
                // The 2D, north-up and zoom views only need a drive going: a short one starts quicker.
                val to = if (step in setOf("flat", "northup", "closer", "wider")) Place("demo-oxford", "Oxford", LatLng(51.7520, -1.2577), "demo")
                    else Place("demo-pitlochry", "Pitlochry", LatLng(56.7030, -3.7340), "demo")
                model.select(to); delay(2000)
                model.openDirections(to)
                // A long drive's route can take a while: wait for it rather than a fixed time.
                for (i in 0 until 40) { if (model.directions?.route != null) break; delay(1000) }
                delay(1000)
                model.startNavigation(); delay(5000)
                if (step == "roundabout") model.nav?.showDemoRoundabout()
                if (step == "roundabout" || step == "uk") model.nav?.showDemoAlerts()
                if (step == "uk") model.nav?.showDemoSpeed(96.6, 57.0)
                // A 30 coming up in a 60, the 2D and north-up views, and the zoom setting.
                if (step == "nextlimit") model.nav?.showDemoLimitDrop()
                if (step in setOf("flat", "northup", "closer", "wider")) model.nav?.showDemoSpeed(96.6, 57.0)
                if (step == "flat") model.cycleDriveLook()
                if (step == "northup") { model.cycleDriveLook(); model.cycleDriveLook() }
                return
            }
        }
        model.search(
            "restaurants", title = "Restaurants",
            categoryKey = PoiCategory.committedKey("restaurants", "Restaurants"),
        )
        delay(8000)
        if (step == "search") return
        if (step == "listscroll") { model.detent = SheetDetent.FULL; return }
        val first = model.visibleResults.firstOrNull() ?: return
        model.select(first)
        delay(5000)
        if (step == "place") return
        if (step == "charges") app.kite.ui.RouteChargesDemo.charges =
            listOf(RoadCharge("Dartford Crossing", "No barriers. Charged 6 am to 10 pm. Pay the Dart Charge online by midnight the day after.", price = "£3.50"))
        model.openDirections(first)
        if (step == "stops") model.visibleResults.drop(1).firstOrNull()?.let { model.addStop(it) }
        delay(8000)
        if (step == "directions" || step == "stops") return
        if (step == "addstop") { model.addingStop = true; return }
        if (step == "charges") { model.detent = SheetDetent.FULL; return }
        if (step !in setOf("nav", "camalert", "wazealert", "trafficalert", "allalerts", "endtrip", "faster")) return
        model.startNavigation()
        delay(4000)
        when (step) {
            "camalert" -> model.nav?.showDemoAlerts()
            "wazealert" -> model.nav?.showDemoWaze()
            "trafficalert" -> model.nav?.showDemoTraffic()
            "faster" -> model.nav?.showDemoFaster()
            "allalerts" -> { model.nav?.showDemoAlerts(); model.nav?.showDemoWaze() }
        }
    }
}

/** Screenshot runs only: the map's own pictures on plain backgrounds, to check they draw right. */
@androidx.compose.runtime.Composable
fun DemoIcons() {
    val pics = listOf(MapIcons.puck(false), MapIcons.puck(true), MapIcons.turnHead(), MapIcons.waze(WazeAlert.Kind.POLICE))
    androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize()) {
        for (bg in listOf(androidx.compose.ui.graphics.Color(0xFFF2F0EC), androidx.compose.ui.graphics.Color(0xFF1E293B))) {
            androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.weight(1f).fillMaxWidth().background(bg)) {
                pics.forEach { androidx.compose.foundation.Image(it, null, androidx.compose.ui.Modifier.size(96.dp)) }
            }
        }
    }
}
