package app.kite.core

/** G13 connector types (OSM socket tags normalized once, here). */
enum class EvConnectorType(val key: String) {
    CCS("ccs"),
    TYPE_2("type2"),
    CHADEMO("chademo"),
    NACS("nacs");

    fun label(czech: Boolean): String = when (this) {
        CCS -> "CCS"
        TYPE_2 -> if (czech) "Type 2" else "Type 2"
        CHADEMO -> "CHAdeMO"
        NACS -> if (czech) "NACS (Tesla)" else "NACS (Tesla)"
    }

    companion object {
        /** OSM socket tag value → connector ("type2", "ccs", "chademo", "tesla_nacs", …). */
        fun ofOsmSocket(value: String): EvConnectorType? {
            val v = value.trim().lowercase().replace('-', '_').replace(' ', '_')
            return when {
                v.contains("chademo") -> CHADEMO
                // CCS2 is tagged socket:type2_combo across Europe — combo/ccs must win
                // over the bare type2 substring or every CCS fast charger vanishes.
                v.contains("combo") || v.contains("ccs") -> CCS
                v.contains("nacs") || v.contains("tesla") -> NACS
                v.contains("type2") || v.contains("type_2") || v == "mennekes" -> TYPE_2
                else -> null
            }
        }

        /** OSM tag key ("socket:type2", "socket:ccs", …) → connector. */
        fun ofOsmTagKey(key: String): EvConnectorType? {
            val k = key.trim().lowercase()
            if (!k.startsWith("socket")) return null
            return ofOsmSocket(k.substringAfter(':'))
        }
    }
}

/** G13 vehicle profile: what the car can drive and accept. Persisted as JSON. */
data class EvVehicleProfile(
    val batteryKwh: Double,
    val usableRangeKm: Double,
    val currentSocPercent: Int,
    val reserveSocPercent: Int = DEFAULT_RESERVE_PERCENT,
    val connectors: Set<EvConnectorType> = EvConnectorType.entries.toSet(),
    val minPowerKw: Int = 0,
) {
    /** Honest reachable distance now: full-range scaled by (current − reserve) charge. */
    fun estimatedReachableKm(): Double {
        val usable = (currentSocPercent - reserveSocPercent).coerceAtLeast(0).toDouble() / 100.0
        return usableRangeKm * usable
    }

    fun encode(): Map<String, Any?> = mapOf(
        "batteryKwh" to batteryKwh,
        "usableRangeKm" to usableRangeKm,
        "currentSocPercent" to currentSocPercent,
        "reserveSocPercent" to reserveSocPercent,
        "connectors" to connectors.map { it.key },
        "minPowerKw" to minPowerKw,
    )

    companion object {
        const val DEFAULT_RESERVE_PERCENT = 15

        fun decode(m: Map<String, Any?>): EvVehicleProfile? {
            val range = m["usableRangeKm"].num() ?: return null
            return EvVehicleProfile(
                batteryKwh = m["batteryKwh"].num() ?: 0.0,
                usableRangeKm = range,
                currentSocPercent = m["currentSocPercent"].int() ?: 0,
                reserveSocPercent = m["reserveSocPercent"].int() ?: DEFAULT_RESERVE_PERCENT,
                connectors = (m["connectors"] as? List<*>)?.mapNotNull { raw ->
                    EvConnectorType.entries.firstOrNull { it.key == raw.toString() }
                }?.toSet().orEmpty(),
                minPowerKw = m["minPowerKw"].int() ?: 0,
            )
        }
    }
}

/** G13 one OSM charging station near a route/viewport. */
data class EvCharger(
    val id: String,
    val name: String,
    val location: LatLng,
    val connectors: Set<EvConnectorType>,
    val maxPowerKw: Int?,
    val operatorName: String?,
    val distanceFromRouteMeters: Double = Double.POSITIVE_INFINITY,
)

object EvCharging {

    /** Parse Overpass `amenity=charging_station` elements (nodes and ways). */
    fun parseOverpassChargers(data: ByteArray, routeLine: List<LatLng>? = null): List<EvCharger> {
        val elements = Json.obj(data)?.get("elements").asMaps() ?: return emptyList()
        val cum = routeLine?.takeIf { it.size >= 2 }?.let { Geo.cumulative(it) }
        return elements.mapNotNull { element ->
            val tags = element["tags"].asMap() ?: return@mapNotNull null
            if (tags["amenity"] != "charging_station") return@mapNotNull null
            val location = nodeLocation(element) ?: return@mapNotNull null
            val connectors = tags.keys.mapNotNull { key ->
                if (key.startsWith("socket")) {
                    val enabled = (tags[key] as? String)?.trim()?.lowercase()
                    if (enabled == "no" || enabled == "false") null else EvConnectorType.ofOsmTagKey(key)
                } else {
                    null
                }
            }.toSet()
            EvCharger(
                id = element["id"]?.toString() ?: location.toString(),
                name = (tags["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: "Charging station",
                location = location,
                connectors = connectors,
                maxPowerKw = parseChargerPowerKw(tags),
                operatorName = (tags["operator"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                distanceFromRouteMeters = if (routeLine != null && cum != null) {
                    Geo.project(location, routeLine, cum).offset
                } else {
                    Double.POSITIVE_INFINITY
                },
            )
        }
    }

    private fun nodeLocation(element: Map<String, Any?>): LatLng? {
        // `out center` ways (our query) carry only "center" — without this, every
        // way charging station was silently dropped.
        element["center"].asMap()?.let { center ->
            val lat = center["lat"].num()
            val lng = center["lon"].num()
            if (lat != null && lng != null) return LatLng(lat, lng)
        }
        val lat = element["lat"].num()
        val lng = element["lon"].num()
        if (lat != null && lng != null) return LatLng(lat, lng)
        val nodes = element["nodes"].asList() ?: return null
        val geometry = element["geometry"].asMaps() ?: return null
        if (geometry.size != nodes.size) return null
        val points = geometry.mapNotNull { g ->
            val a = g["lat"].num() ?: return@mapNotNull null
            val b = g["lon"].num() ?: return@mapNotNull null
            LatLng(a, b)
        }
        if (points.isEmpty()) return null
        return LatLng(points.map { it.lat }.average(), points.map { it.lng }.average())
    }

    /** OSM maxpower tag ("50 kW", "150", "22 kW AC") → kilowatts when readable. */
    fun parseMaxPowerKw(raw: String?): Int? {
        val digits = raw?.filter { it.isDigit() || it == '.' }?.takeIf { it.isNotBlank() } ?: return null
        return digits.toDoubleOrNull()?.toInt()?.takeIf { it > 0 }
    }

    /** Best known power across maxpower / output / any socket:*:output tag. */
    fun parseChargerPowerKw(tags: Map<String, Any?>): Int? {
        val candidates = listOfNotNull(
            tags["maxpower"] as? String,
            tags["output"] as? String,
        ) + tags.entries.filter { it.key.contains(":output") }.mapNotNull { it.value as? String }
        return candidates.mapNotNull { parseMaxPowerKw(it) }.maxOrNull()
    }

    /** Compatible = a shared connector, and known power meets the profile floor. */
    fun isCompatible(charger: EvCharger, profile: EvVehicleProfile): Boolean {
        if (charger.connectors.intersect(profile.connectors).isEmpty()) return false
        val power = charger.maxPowerKw ?: return true
        return power >= profile.minPowerKw
    }

    fun compatibleChargers(chargers: List<EvCharger>, profile: EvVehicleProfile): List<EvCharger> =
        chargers.filter { isCompatible(it, profile) }
            .sortedBy { it.distanceFromRouteMeters }
}

/** One planned charge stop: where along the route, and the ranked nearby chargers. */
data class EvChargeStop(
    val atKm: Double,
    val point: LatLng,
    val candidates: List<EvCharger>,
)

data class EvChargeStopPlan(
    val needsCharging: Boolean,
    val reachableKm: Double,
    val stops: List<EvChargeStop>,
)

object EvChargeStopPlanner {

    /**
     * Honest intervals: the first stop at the edge of the currently reachable range,
     * then every full usable range after a (planned) full charge. Candidates are the
     * compatible chargers ranked by distance from the route near each stop point.
     */
    fun plan(
        routeLine: List<LatLng>,
        routeDistanceKm: Double,
        profile: EvVehicleProfile,
        chargers: List<EvCharger>,
    ): EvChargeStopPlan {
        val reachable = profile.estimatedReachableKm()
        if (routeDistanceKm <= reachable || reachable <= 0.0) {
            return EvChargeStopPlan(needsCharging = false, reachableKm = reachable, stops = emptyList())
        }
        val compatible = EvCharging.compatibleChargers(chargers, profile)
        val cum = Geo.cumulative(routeLine)
        // Subsequent legs respect the reserve: charge to full, drive to reserve, repeat.
        val legKm = profile.usableRangeKm * (100 - profile.reserveSocPercent).coerceAtLeast(10) / 100.0
        if (legKm <= 0.0) return EvChargeStopPlan(needsCharging = true, reachableKm = reachable, stops = emptyList())
        val stops = mutableListOf<EvChargeStop>()
        var atKm = reachable
        while (atKm < routeDistanceKm) {
            val point = Geo.point(routeLine, atKm * 1000.0, cum)
            val near = compatible
                .sortedBy { it.location.distanceTo(point) }
                .take(3)
            stops += EvChargeStop(atKm = atKm, point = point, candidates = near)
            atKm += legKm
            if (stops.size > 20) break
        }
        return EvChargeStopPlan(needsCharging = true, reachableKm = reachable, stops = stops)
    }
}

object EvChargingPolicy {

    /** Mandatory honest disclaimer: estimates are never guarantees. */
    fun disclaimer(czech: Boolean): String =
        if (czech) {
            "Dosah, dostupnost nabíječek a jejich funkčnost jsou pouze odhady a nejsou nikdy zaručeny."
        } else {
            "Range, charger availability and working status are estimates only and are NEVER guaranteed."
        }

    fun connectorListLabel(connectors: Set<EvConnectorType>, czech: Boolean): String =
        connectors.sortedBy { it.ordinal }.joinToString(", ") { it.label(czech) }
}
