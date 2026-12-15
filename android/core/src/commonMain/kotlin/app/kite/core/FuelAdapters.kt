package app.kite.core

import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Stage I (Checkpoint 1): real production HTTP + JSON adapters for the registered fuel
 * providers. Every adapter has a pure, testable `parse*` and a real bounded `fetch*`
 * (nearby radius / limit — never a whole-country download per query, except the UK CMA
 * per-brand file which is filtered locally to the query radius).
 *
 * Credentials come only from [FuelCredentialProvider] (Checkpoint 2 wires iOS Keychain).
 * MapaPump's key is sent ONLY in the Authorization header — never in the URL, never
 * hardcoded, never logged (MapaPump rejects api_key query parameters outright).
 */

interface FuelCredentialProvider {
    fun credentialFor(providerId: String): String?
}

object NoFuelCredentials : FuelCredentialProvider {
    override fun credentialFor(providerId: String): String? = null
}

data class FuelNearQuery(
    val center: LatLng,
    val radiusMeters: Double,
    val grade: FuelGrade? = null,
    val limit: Int = 25,
) {
    val radiusKm: Double get() = radiusMeters / 1000.0
}

sealed class FuelFetchOutcome {
    data class Success(val quotes: List<FuelStationQuote>) : FuelFetchOutcome()
    data class RequiresCredentials(val providerId: String) : FuelFetchOutcome()
    data class Failed(
        val providerId: String,
        val httpCode: Int? = null,
        val retryAfterMillis: Long? = null,
        val message: String? = null,
    ) : FuelFetchOutcome()
}

interface FuelProviderAdapter {
    val descriptor: FuelProviderDescriptor
    suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome

    /** Exact-station prices; default is a small nearby query the caller matches by identity. */
    suspend fun fetchStation(stationId: String, query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome =
        fetch(query, credentials)
}

internal const val FUEL_USER_AGENT = "Kite-Maps-iOS/0.8.2 (https://github.com/Brabal01/kite-maps)"
internal const val FUEL_HEADERS_USER_AGENT = "User-Agent"

private fun retryAfterMillis(resp: HttpResp): Long? {
    val raw = resp.headers["Retry-After"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    raw.toLongOrNull()?.let { return (it * 1000).coerceIn(0L, 3_600_000L) }
    val at = try { kotlinx.datetime.Instant.parse(raw).toEpochMilliseconds() } catch (e: Exception) { null } ?: return null
    return (at - nowMillis()).coerceIn(0L, 3_600_000L)
}

private suspend fun executeFetch(
    providerId: String,
    url: String,
    headers: Map<String, String>,
    client: io.ktor.client.HttpClient,
    parse: (ByteArray) -> List<FuelStationQuote>,
): FuelFetchOutcome {
    val resp = try {
        Http.getOrNull(url, headers + (FUEL_HEADERS_USER_AGENT to FUEL_USER_AGENT), client)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return FuelFetchOutcome.Failed(providerId, message = e.message)
    } ?: return FuelFetchOutcome.Failed(providerId, message = "network unreachable")
    if (resp.code == 429) {
        return FuelFetchOutcome.Failed(providerId, httpCode = 429, retryAfterMillis = retryAfterMillis(resp), message = "rate limited")
    }
    if (resp.code !in 200..299) {
        return FuelFetchOutcome.Failed(providerId, httpCode = resp.code, retryAfterMillis = retryAfterMillis(resp))
    }
    return try {
        FuelFetchOutcome.Success(parse(resp.body))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        FuelFetchOutcome.Failed(providerId, httpCode = resp.code, message = "unparsable response")
    }
}

// ---- tolerant JSON extraction shared by adapters (feed spellings vary by market) ----

private fun Map<String, Any?>.s(vararg keys: String): String? {
    for (k in keys) {
        val v = this[k] ?: continue
        val text = gstr(v)?.trim()
        if (!text.isNullOrEmpty()) return text
    }
    return null
}

private fun Map<String, Any?>.d(vararg keys: String): Double? {
    for (k in keys) {
        val v = this[k] ?: continue
        val n = gdbl(v) ?: continue
        if (n.isFinite()) return n
    }
    return null
}

private fun Map<String, Any?>.b(vararg keys: String): Boolean? {
    for (k in keys) {
        val v = this[k] ?: continue
        val parsed = when (v) {
            is Boolean -> v
            is String -> when (v.lowercase()) {
                "true", "yes", "1" -> true
                "false", "no", "0" -> false
                else -> null
            }
            is Number -> v.toDouble() != 0.0
            else -> null
        }
        if (parsed != null) return parsed
    }
    return null
}

private fun Map<String, Any?>.loc(): LatLng? {
    (this["geom"] as? Map<String, Any?>)?.let { g ->
        val lat = g.d("lat", "latitude") ?: return@let
        val lng = g.d("lon", "lng", "longitude") ?: return@let
        return LatLng(lat, lng)
    }
    (this["location"] as? Map<String, Any?>)?.loc()?.let { return it }
    val latRaw = d("lat", "latitude") ?: return null
    val lngRaw = d("lon", "lng", "longitude") ?: return null
    // FR ODS un-geocoded rows carry degrees x 100000 in latitude/longitude strings.
    val lat = if (abs(latRaw) > 1000.0) latRaw / 100_000.0 else latRaw
    val lng = if (abs(lngRaw) > 1000.0) lngRaw / 100_000.0 else lngRaw
    if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
    return LatLng(lat, lng)
}

private fun stationMaps(root: Any?): List<Map<String, Any?>> {
    fun from(node: Any?): List<Map<String, Any?>> = when (node) {
        is Map<*, *> -> {
            @Suppress("UNCHECKED_CAST")
            val map = node as Map<String, Any?>
            map["results"].asMaps()?.takeIf { it.isNotEmpty() }?.let { return it }
            map["stations"].asMaps()?.takeIf { it.isNotEmpty() }?.let { return it }
            map["data"]?.let { d ->
                from(d).takeIf { it.isNotEmpty() }?.let { return it }
                (d as? Map<String, Any?>)?.let { dm ->
                    dm["stations"].asMaps()?.let { return it }
                    dm["results"].asMaps()?.let { return it }
                }
            }
            if (map.containsKey("id") || map.containsKey("latitude") || map.containsKey("lat")) listOf(map) else emptyList()
        }
        is List<*> -> node.asMaps() ?: emptyList()
        else -> emptyList()
    }
    return from(root)
}

private fun validPrice(
    grade: FuelGrade,
    amount: Double?,
    scale: Int,
    currency: String,
    unit: FuelUnit,
    serviceBasis: FuelServiceBasis = FuelServiceBasis.UNKNOWN,
    membershipOnly: Boolean = false,
    stockStatus: FuelStockStatus = FuelStockStatus.UNKNOWN,
    observedAtMillis: Long? = null,
    rawGradeLabel: String? = null,
): FuelGradePrice? {
    val value = amount ?: return null
    if (!value.isUsableFuelAmount()) return null
    return FuelGradePrice.fromAmount(
        grade = grade, amount = value, scale = scale, currencyCode = currency, unit = unit,
        serviceBasis = serviceBasis, membershipOnly = membershipOnly, stockStatus = stockStatus,
        observedAtMillis = observedAtMillis, rawGradeLabel = rawGradeLabel,
    )
}

private fun keyOrNull(credentials: FuelCredentialProvider, providerId: String): String? =
    credentials.credentialFor(providerId)?.trim()?.takeIf { it.isNotEmpty() }

/** Generic grade-token mapping for licensed multi-country feeds (HERE/TomTom spellings). */
private fun genericGrade(tokenRaw: String, currency: String): Pair<FuelGrade, String?> {
    val t = tokenRaw.uppercase().filter { it.isLetterOrDigit() }
    val cur = currency.uppercase()
    return when {
        t.contains("DIESEL") && (t.contains("PREMIUM") || t.contains("VPLUS") || t.contains("VPLUS") || t.contains("ULTIMATE")) ->
            FuelGrade.DIESEL_PREMIUM to null
        t == "SDV" -> FuelGrade.DIESEL_PREMIUM to null
        t.contains("DIESEL") || t.contains("B7") -> FuelGrade.DIESEL_B7 to null
        t.contains("LPG") || t.contains("AUTOGAS") -> FuelGrade.LPG to null
        t.contains("CNG") -> FuelGrade.CNG to null
        // Canada uses US-style AKI octane (never EU RON): CAD 87 is the same US_REGULAR_87 product family.
        t.contains("87") -> if (cur == "USD" || cur == "CAD") FuelGrade.US_REGULAR_87 to null else FuelGrade.OTHER to tokenRaw
        t.contains("89") -> if (cur == "USD") FuelGrade.US_MIDGRADE_89 to null else FuelGrade.OTHER to tokenRaw
        t.contains("91") || t.contains("93") ->
            if (cur == "USD") FuelGrade.US_PREMIUM_91_93 to null else FuelGrade.OTHER to tokenRaw
        t == "E10" || t.contains("95E10") -> FuelGrade.UNLEADED_95_E10 to null
        t == "E5" || t == "SP95" || t.contains("95E5") -> FuelGrade.UNLEADED_95_E5 to null
        t.contains("100") -> FuelGrade.UNLEADED_100 to null
        t.contains("98") -> FuelGrade.UNLEADED_98 to null
        t.contains("PREMIUM") && cur == "USD" -> FuelGrade.US_PREMIUM_91_93 to null
        t.contains("REGULAR") && cur == "USD" -> FuelGrade.US_REGULAR_87 to null
        t.contains("REGULAR") && cur == "CAD" -> FuelGrade.US_REGULAR_87 to null
        else -> FuelGrade.OTHER to tokenRaw
    }
}

private fun genericUnit(token: String?): FuelUnit = when (token?.uppercase()?.trim()) {
    "US_GAL", "USG", "GALLON_US", "GAL" -> FuelUnit.US_GALLON
    "IMP_GAL", "IMPERIAL", "GALLON_UK" -> FuelUnit.IMPERIAL_GALLON
    "KG", "KILOGRAM" -> FuelUnit.KILOGRAM
    else -> FuelUnit.LITRE
}

private fun parsePriceEntries(
    node: Any?,
    defaultCurrency: String,
    defaultUnit: FuelUnit,
    serviceBasis: FuelServiceBasis = FuelServiceBasis.UNKNOWN,
    observedAtMillis: Long? = null,
    keyMapper: ((String) -> Pair<FuelGrade, String?>)? = null,
): List<FuelGradePrice> {
    val out = mutableListOf<FuelGradePrice>()
    fun entry(grade: FuelGrade, rawLabel: String?, amount: Double?, currency: String, unit: FuelUnit, membership: Boolean, stock: FuelStockStatus) {
        validPrice(grade, amount, scale = 3, currency = currency, unit = unit, serviceBasis = serviceBasis,
            membershipOnly = membership, stockStatus = stock, observedAtMillis = observedAtMillis, rawGradeLabel = rawLabel)
            ?.let { out += it }
    }
    when (node) {
        is Map<*, *> -> {
            @Suppress("UNCHECKED_CAST")
            val map = node as Map<String, Any?>
            for ((key, value) in map) {
                val (grade, raw) = keyMapper?.invoke(key) ?: genericGrade(key, defaultCurrency)
                val unit = if (grade == FuelGrade.CNG) FuelUnit.KILOGRAM else defaultUnit
                when (value) {
                    is Number -> entry(grade, raw, value.toDouble(), defaultCurrency, unit, membership = false, stock = FuelStockStatus.UNKNOWN)
                    is Map<*, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        val e = value as Map<String, Any?>
                        entry(
                            grade, raw,
                            e.d("price", "amount", "value", "prix", "valeur"),
                            e.s("currency", "currencyCode") ?: defaultCurrency,
                            genericUnit(e.s("unit") ?: defaultUnit.code),
                            e.b("membershipOnly", "membersOnly") ?: false,
                            if (e.b("outOfStock", "oos") == true) FuelStockStatus.OUT_OF_STOCK else FuelStockStatus.UNKNOWN,
                        )
                    }
                    else -> Unit
                }
            }
        }
        is List<*> -> {
            for (item in node.asMaps().orEmpty()) {
                val token = item.s("fuelType", "fuel", "grade", "type", "name", "nom") ?: continue
                val currency = item.s("currency", "currencyCode") ?: defaultCurrency
                val (grade, raw) = keyMapper?.invoke(token) ?: genericGrade(token, currency)
                val unit = genericUnit(item.s("unit")) .takeIf { item.s("unit") != null } ?: defaultUnit
                entry(
                    grade, raw,
                    item.d("price", "amount", "value", "prix", "valeur"),
                    currency,
                    if (grade == FuelGrade.CNG && unit == FuelUnit.LITRE) FuelUnit.KILOGRAM else unit,
                    item.b("membershipOnly", "membersOnly") ?: false,
                    if (item.b("outOfStock", "oos") == true) FuelStockStatus.OUT_OF_STOCK else FuelStockStatus.UNKNOWN,
                )
            }
        }
        else -> Unit
    }
    return out
}

// ---- France: data.economie.gouv.fr (ODS v2.1, Etalab Open Licence, live-verified) ----

object FranceFuelAdapter : FuelProviderAdapter {
    override val descriptor: FuelProviderDescriptor = FuelProviderRegistry.default.descriptor("fr-economie")!!
    private val client = Http.client(20)

    fun nearbyUrl(query: FuelNearQuery): String {
        val km = query.radiusKm.coerceIn(0.1, descriptor.maxRadiusKm)
        val kmText = if (km == km.toInt().toDouble()) km.toInt().toString() else km.toString()
        val where = "within_distance(geom, geom'POINT(${query.center.lng.plain()} ${query.center.lat.plain()})', ${kmText}km)"
        return "https://data.economie.gouv.fr/api/explore/v2.1/catalog/datasets/" +
            "prix-des-carburants-en-france-flux-instantane-v2/records?limit=50&where=${urlEnc(where)}"
    }

    override suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome =
        executeFetch(descriptor.id, nearbyUrl(query), emptyMap(), client) { parse(it, nowMillis()) }

    fun parse(data: ByteArray, fetchedAtMillis: Long): List<FuelStationQuote> {
        val root = Json.parse(data) ?: return emptyList()
        val grades = listOf(
            Triple("gazole", FuelGrade.DIESEL_B7, null as String?),
            Triple("e10", FuelGrade.UNLEADED_95_E10, null),
            Triple("sp95", FuelGrade.UNLEADED_95_E5, null),
            Triple("sp98", FuelGrade.UNLEADED_98, null),
            Triple("gplc", FuelGrade.LPG, null),
            Triple("e85", FuelGrade.OTHER, "E85"),
        )
        return stationMaps(root).mapNotNull { st ->
            val location = st.loc() ?: return@mapNotNull null
            val id = st.s("id") ?: return@mapNotNull null
            val prices = grades.mapNotNull { (key, grade, raw) ->
                val rupture = st.s("${key}_rupture_type") != null
                validPrice(
                    grade = grade,
                    amount = st.d("${key}_prix"),
                    scale = 3, currency = "EUR", unit = FuelUnit.LITRE,
                    // *_maj is the price-change time, not an observation time: freshness is
                    // anchored at fetch time (registry TTL), never at an old change stamp.
                    observedAtMillis = null,
                    stockStatus = if (rupture) FuelStockStatus.OUT_OF_STOCK else FuelStockStatus.UNKNOWN,
                    rawGradeLabel = raw,
                )
            }
            FuelStationQuote(
                providerId = descriptor.id,
                providerStationId = id,
                location = location,
                normalizedBrand = st.s("marque", "brand", "enseigne") ?: "",
                stationName = st.s("adresse", "address") ?: "Station $id",
                address = listOfNotNull(st.s("adresse", "address"), st.s("cp", "postcode"), st.s("ville", "city"))
                    .joinToString(" ").ifEmpty { null },
                prices = prices,
                stockStatus = FuelStockStatus.UNKNOWN,
                fetchedAtMillis = fetchedAtMillis,
                attribution = descriptor.attribution,
            )
        }
    }
}

// ---- Austria: E-Control Spritpreisrechner (live-verified) ----

object AustriaFuelAdapter : FuelProviderAdapter {
    override val descriptor: FuelProviderDescriptor = FuelProviderRegistry.default.descriptor("at-econtrol")!!
    private val client = Http.client(20)

    fun fuelTypeOf(grade: FuelGrade?): String = when (grade) {
        FuelGrade.DIESEL_B7, FuelGrade.DIESEL_PREMIUM -> "DIE"
        FuelGrade.LPG, FuelGrade.CNG -> "GAS"
        else -> "SUP"
    }

    fun nearbyUrl(query: FuelNearQuery): String =
        "https://api.e-control.at/sprit/1.0/search/gas-stations/by-address" +
            "?latitude=${query.center.lat.plain()}&longitude=${query.center.lng.plain()}" +
            "&fuelType=${fuelTypeOf(query.grade)}&includeClosed=false"

    override suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome =
        executeFetch(descriptor.id, nearbyUrl(query), emptyMap(), client) { parse(it, nowMillis()) }

    fun parse(data: ByteArray, fetchedAtMillis: Long): List<FuelStationQuote> {
        val root = Json.parse(data.decodeToString()) ?: return emptyList()
        return stationMaps(root).mapNotNull { st ->
            val location = st.loc() ?: return@mapNotNull null
            val id = st.s("id") ?: return@mapNotNull null
            val offer = st["offerInformation"] as? Map<String, Any?>
            val basis = when (offer?.b("selfService")) {
                true -> FuelServiceBasis.SELF_SERVICE
                false -> if (offer.b("service") == true) FuelServiceBasis.FULL_SERVICE else FuelServiceBasis.UNKNOWN
                null -> FuelServiceBasis.UNKNOWN
            }
            val prices = parsePriceEntries(
                st["prices"], defaultCurrency = "EUR", defaultUnit = FuelUnit.LITRE, serviceBasis = basis,
                keyMapper = { token ->
                    when (token.uppercase()) {
                        "DIE" -> FuelGrade.DIESEL_B7 to null
                        "SUP" -> FuelGrade.UNLEADED_95_E10 to null
                        "SUP100" -> FuelGrade.UNLEADED_100 to null
                        "GAS" -> FuelGrade.LPG to "GAS"
                        else -> genericGrade(token, "EUR")
                    }
                },
            )
            val locMap = st["location"] as? Map<String, Any?>
            FuelStationQuote(
                providerId = descriptor.id,
                providerStationId = id,
                location = location,
                normalizedBrand = st.s("brand") ?: "",
                stationName = st.s("name") ?: "Station $id",
                address = listOfNotNull(
                    locMap?.s("address"), locMap?.s("postalCode", "postcode"), locMap?.s("city"),
                ).joinToString(" ").ifEmpty { null },
                prices = prices,
                stockStatus = if (st.b("open") == false) FuelStockStatus.OUT_OF_STOCK else FuelStockStatus.UNKNOWN,
                fetchedAtMillis = fetchedAtMillis,
                attribution = descriptor.attribution,
            )
        }
    }
}

// ---- Slovenia: Goriva.si (live-verified; radius is meters, cap 50 km) ----

object SloveniaFuelAdapter : FuelProviderAdapter {
    override val descriptor: FuelProviderDescriptor = FuelProviderRegistry.default.descriptor("si-goriva")!!
    private val client = Http.client(20)

    fun nearbyUrl(query: FuelNearQuery): String {
        val meters = query.radiusMeters.coerceIn(100.0, 50_000.0).toInt()
        return "https://goriva.si/api/v1/search/?position=${query.center.lat.plain()},${query.center.lng.plain()}&radius=$meters"
    }

    override suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome =
        executeFetch(descriptor.id, nearbyUrl(query), emptyMap(), client) { parse(it, nowMillis()) }

    fun parse(data: ByteArray, fetchedAtMillis: Long): List<FuelStationQuote> {
        val root = Json.parse(data.decodeToString()) ?: return emptyList()
        return stationMaps(root).mapNotNull { st ->
            val location = st.loc() ?: return@mapNotNull null
            val id = st.s("pk", "id") ?: return@mapNotNull null
            val observed = fuelTimestampMillis(st["updated_at"] ?: st["last_update"] ?: st["updatedAt"])
            val prices = parsePriceEntries(
                st["prices"], defaultCurrency = "EUR", defaultUnit = FuelUnit.LITRE, observedAtMillis = observed,
                keyMapper = { token ->
                    when (token.lowercase()) {
                        "95" -> FuelGrade.UNLEADED_95_E10 to "95"
                        "dizel" -> FuelGrade.DIESEL_B7 to null
                        "98" -> FuelGrade.UNLEADED_98 to null
                        "100" -> FuelGrade.UNLEADED_100 to null
                        "dizel-premium" -> FuelGrade.DIESEL_PREMIUM to null
                        "avtoplin-lpg" -> FuelGrade.LPG to null
                        "cng" -> FuelGrade.CNG to null
                        else -> FuelGrade.OTHER to token
                    }
                },
            )
            FuelStationQuote(
                providerId = descriptor.id,
                providerStationId = id,
                location = location,
                normalizedBrand = "",
                stationName = st.s("name") ?: "Station $id",
                address = listOfNotNull(st.s("address"), st.s("zip_code", "postcode"))
                    .joinToString(" ").ifEmpty { null },
                directionLabel = st.s("direction"),
                prices = prices,
                fetchedAtMillis = fetchedAtMillis,
                attribution = descriptor.attribution,
            )
        }
    }
}

// ---- FuelWide (Italy MIMIT + Western Australia FuelWatch; live-verified shapes) ----

private fun parseFuelWide(
    data: ByteArray,
    fetchedAtMillis: Long,
    providerId: String,
    fallbackAttribution: String,
    gradeOf: (String) -> Pair<FuelGrade, String?>,
    accept: (FuelStationQuote) -> Boolean = { true },
): List<FuelStationQuote> {
    val root = (Json.parse(data.decodeToString()) as? Map<String, Any?>) ?: return emptyList()
    val attribution = root.s("attribution") ?: fallbackAttribution
    val observed = fuelTimestampMillis(root["updatedAt"] ?: root["reportedAt"])
    return stationMaps(root).mapNotNull { st ->
        val location = st.loc() ?: return@mapNotNull null
        val id = st.s("id", "pk") ?: return@mapNotNull null
        val quote = FuelStationQuote(
            providerId = providerId,
            providerStationId = id,
            location = location,
            normalizedBrand = st.s("brand") ?: "",
            stationName = st.s("name") ?: st.s("brand")?.let { b -> listOfNotNull(b, st.s("town")?.let { town -> "$town ${st.s("province") ?: ""}".trim() }).joinToString(" ") } ?: "Station $id",
            address = listOfNotNull(st.s("address"), st.s("town"), st.s("postcode"), st.s("province"))
                .joinToString(" ").ifEmpty { null },
            prices = parsePriceEntries(
                st["prices"], defaultCurrency = root.s("currency") ?: "EUR", defaultUnit = FuelUnit.LITRE,
                serviceBasis = FuelServiceBasis.SELF_SERVICE, observedAtMillis = observed, keyMapper = gradeOf,
            ),
            fetchedAtMillis = fetchedAtMillis,
            attribution = attribution,
        )
        if (accept(quote)) quote else null
    }
}

object ItalyFuelWideAdapter : FuelProviderAdapter {
    override val descriptor: FuelProviderDescriptor = FuelProviderRegistry.default.descriptor("it-fuelwide")!!
    private val client = Http.client(20)

    fun nearbyUrl(query: FuelNearQuery): String =
        "https://fuelwide.com/api/stations/italy?near=${query.center.lat.plain()},${query.center.lng.plain()}" +
            "&km=${query.radiusKm.coerceIn(1.0, 50.0).toInt()}&limit=${query.limit.coerceIn(1, 50)}"

    override suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome =
        executeFetch(descriptor.id, nearbyUrl(query), emptyMap(), client) { parse(it, nowMillis()) }

    fun parse(data: ByteArray, fetchedAtMillis: Long): List<FuelStationQuote> = parseFuelWide(
        data, fetchedAtMillis, descriptor.id, descriptor.attribution,
        gradeOf = { token ->
            when (token.lowercase()) {
                "petrol95" -> FuelGrade.UNLEADED_95_E10 to "95"
                "petrol98" -> FuelGrade.UNLEADED_98 to null
                "diesel" -> FuelGrade.DIESEL_B7 to null
                "dieselpremium", "diesel_premium" -> FuelGrade.DIESEL_PREMIUM to null
                "lpg" -> FuelGrade.LPG to null
                else -> genericGrade(token, "EUR")
            }
        },
    )
}

object AustraliaWaFuelAdapter : FuelProviderAdapter {
    override val descriptor: FuelProviderDescriptor = FuelProviderRegistry.default.descriptor("au-wa-fuelwide")!!
    private val client = Http.client(20)

    fun nearbyUrl(query: FuelNearQuery): String =
        "https://fuelwide.com/api/stations/australia?near=${query.center.lat.plain()},${query.center.lng.plain()}" +
            "&km=${query.radiusKm.coerceIn(1.0, 50.0).toInt()}&limit=${query.limit.coerceIn(1, 50)}"

    override suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome =
        executeFetch(descriptor.id, nearbyUrl(query), emptyMap(), client) { parse(it, nowMillis()) }

    fun parse(data: ByteArray, fetchedAtMillis: Long): List<FuelStationQuote> {
        val wa = descriptor.regions.single().bounds
        return parseFuelWide(
            data, fetchedAtMillis, descriptor.id, descriptor.attribution,
            gradeOf = { token ->
                when (token.lowercase()) {
                    "petrol91" -> FuelGrade.OTHER to "Unleaded 91"
                    "petrol95" -> FuelGrade.OTHER to "Unleaded 95"
                    "petrol98" -> FuelGrade.UNLEADED_98 to null
                    "diesel" -> FuelGrade.DIESEL_B7 to null
                    "dieselpremium", "diesel_premium" -> FuelGrade.DIESEL_PREMIUM to null
                    "lpg" -> FuelGrade.LPG to null
                    else -> genericGrade(token, "AUD")
                }
            },
            // Hard geographic fence: even a misbehaving upstream must never price NSW.
            accept = { wa.contains(it.location) },
        )
    }
}

// ---- United Kingdom: CMA Open Fuel Price Scheme JSON (pence -> GBP/l) ----

object UkCmaFuelAdapter : FuelProviderAdapter {
    override val descriptor: FuelProviderDescriptor = FuelProviderRegistry.default.descriptor("gb-cma")!!
    private val client = Http.client(25)

    const val FEED_URL = "https://storelocator.asda.com/fuel_prices_data.json"

    override suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome =
        executeFetch(descriptor.id, FEED_URL, emptyMap(), client) { bytes ->
            // The CMA per-brand file is national; the query radius is enforced locally.
            parse(bytes, nowMillis()).filter { it.location.distanceTo(query.center) <= query.radiusMeters * 1.05 + 500.0 }
        }

    fun parse(data: ByteArray, fetchedAtMillis: Long): List<FuelStationQuote> {
        val root = (Json.parse(data.decodeToString()) as? Map<String, Any?>) ?: return emptyList()
        val observed = fuelTimestampMillis(root["last_updated"] ?: root["lastUpdated"] ?: root["updated_at"])
        return stationMaps(root).mapNotNull { st ->
            val location = st.loc() ?: return@mapNotNull null
            val id = st.s("site_id", "siteId", "id") ?: return@mapNotNull null
            val prices = mutableListOf<FuelGradePrice>()
            val node = st["prices"] as? Map<String, Any?>
            if (node != null) {
                val mapping = mapOf(
                    "E10" to FuelGrade.UNLEADED_95_E10,
                    "E5" to FuelGrade.UNLEADED_95_E5,
                    "B7" to FuelGrade.DIESEL_B7,
                    "SDV" to FuelGrade.DIESEL_PREMIUM,
                )
                for ((token, grade) in mapping) {
                    val pence = node.d(token) ?: continue
                    // CMA prices are pence per litre: 144.7p -> GBP 1.447 (minor 1447, scale 3).
                    if (pence.isUsableFuelAmount()) {
                        prices += FuelGradePrice(
                            grade = grade,
                            priceMinorUnits = (pence * 10.0).roundToLong(),
                            minorScale = 3,
                            currencyCode = "GBP",
                            unit = FuelUnit.LITRE,
                            serviceBasis = FuelServiceBasis.SELF_SERVICE,
                            observedAtMillis = observed,
                        )
                    }
                }
            }
            FuelStationQuote(
                providerId = descriptor.id,
                providerStationId = id,
                location = location,
                normalizedBrand = st.s("brand") ?: "",
                stationName = st.s("brand")?.let { b -> listOfNotNull(b, st.s("address"))[0] } ?: "Station $id",
                address = listOfNotNull(st.s("address"), st.s("postcode")).joinToString(" ").ifEmpty { null },
                prices = prices,
                fetchedAtMillis = fetchedAtMillis,
                attribution = descriptor.attribution,
            )
        }
    }
}

/** MapaPump quota snapshot from GET /me/usage (free of quota itself; docs-verified shape). */
data class MapaPumpUsage(
    val plan: String? = null,
    val used: Int? = null,
    val limit: Int? = null,
    val remaining: Int? = null,
    val percent: Double? = null,
    val resetsAtMillis: Long? = null,
    val minuteLimit: Int? = null,
    /** Server `meta.usage_notice` warning text when present (e.g. past 80% of quota). */
    val notice: String? = null,
)

sealed class MapaPumpUsageResult {
    data class Success(val usage: MapaPumpUsage) : MapaPumpUsageResult()
    object RequiresCredentials : MapaPumpUsageResult()
    data class Failed(val message: String?) : MapaPumpUsageResult()
}

// ---- Czech Republic: MapaPump REST v1 (docs-verified; key ONLY in Authorization) ----

object CzechMapaPumpAdapter : FuelProviderAdapter {
    override val descriptor: FuelProviderDescriptor = FuelProviderRegistry.default.descriptor("cz-mapapump")!!
    private val client = Http.client(20)

    const val BASE = "https://mapapump.cz/api/v1"

    fun fuelToken(grade: FuelGrade?): String = when (grade) {
        FuelGrade.DIESEL_B7, FuelGrade.DIESEL_PREMIUM -> "diesel"
        FuelGrade.UNLEADED_98, FuelGrade.UNLEADED_100 -> "natural98"
        FuelGrade.LPG -> "lpg"
        FuelGrade.CNG -> "cng"
        else -> "natural95"
    }

    /** H-review guard: the credential must never appear in a URL we build or log. */
    fun nearbyUrl(query: FuelNearQuery): String {
        val radiusKm = query.radiusKm.coerceIn(1.0, descriptor.maxRadiusKm).toInt()
        return "$BASE/stations/nearby?fuel=${fuelToken(query.grade)}" +
            "&lat=${query.center.lat.plain()}&lng=${query.center.lng.plain()}" +
            "&radius_km=$radiusKm&limit=${query.limit.coerceIn(1, 20)}&sort=distance"
    }

    fun stationPricesUrl(stationId: String): String = "$BASE/stations/${urlEnc(stationId)}/prices"

    fun authHeaders(credentials: FuelCredentialProvider): Map<String, String>? {
        val key = keyOrNull(credentials, descriptor.id) ?: return null
        return mapOf("Authorization" to "Bearer $key")
    }

    override suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome {
        val headers = authHeaders(credentials) ?: return FuelFetchOutcome.RequiresCredentials(descriptor.id)
        return executeFetch(descriptor.id, nearbyUrl(query), headers, client) { parse(it, nowMillis(), query.grade) }
    }

    /**
     * GET /me/usage — explicitly outside the monthly call quota per MapaPump docs, so the
     * settings screen can show remaining calls without spending one. Key in header only.
     */
    suspend fun fetchUsage(credentials: FuelCredentialProvider): MapaPumpUsageResult {
        val headers = authHeaders(credentials) ?: return MapaPumpUsageResult.RequiresCredentials
        val resp = try {
            Http.getOrNull("$BASE/me/usage", headers + (FUEL_HEADERS_USER_AGENT to FUEL_USER_AGENT), client)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return MapaPumpUsageResult.Failed(e.message)
        } ?: return MapaPumpUsageResult.Failed("network unreachable")
        if (resp.code !in 200..299) return MapaPumpUsageResult.Failed("HTTP ${resp.code}")
        return try {
            MapaPumpUsageResult.Success(parseUsage(resp.body))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MapaPumpUsageResult.Failed("unparsable usage response")
        }
    }

    fun parseUsage(data: ByteArray): MapaPumpUsage {
        val root = Json.parse(data) as? Map<String, Any?>
        val meta = root?.get("meta") as? Map<String, Any?>
        val body = (root?.get("data") as? Map<String, Any?>) ?: root ?: emptyMap()
        val month = body["month"] as? Map<String, Any?>
        val planNode = body["plan"]
        val plan = when (planNode) {
            is String -> planNode
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                (planNode as Map<String, Any?>).s("name", "plan", "label")
            }
            else -> null
        }
        fun monthInt(key: String): Int? = month?.let { gint(it[key]) }
        return MapaPumpUsage(
            plan = plan,
            used = monthInt("used"),
            limit = monthInt("limit"),
            remaining = monthInt("remaining"),
            percent = month?.let { gdbl(it["percent"]) },
            resetsAtMillis = fuelTimestampMillis(month?.get("resets_at") ?: month?.get("resetsAt")),
            minuteLimit = gint(body["minute_limit"] ?: body["minuteLimit"]),
            notice = meta?.s("usage_notice") ?: body.s("usage_notice"),
        )
    }

    override suspend fun fetchStation(stationId: String, query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome {
        val headers = authHeaders(credentials) ?: return FuelFetchOutcome.RequiresCredentials(descriptor.id)
        return executeFetch(descriptor.id, stationPricesUrl(stationId), headers, client) { bytes ->
            parseStationPrices(bytes, nowMillis(), stationId, query.center)
        }
    }

    fun parse(data: ByteArray, fetchedAtMillis: Long, requestedGrade: FuelGrade? = null): List<FuelStationQuote> {
        val root = Json.parse(data.decodeToString()) ?: return emptyList()
        return stationMaps(root).mapNotNull { st -> quoteFrom(st, fetchedAtMillis, requestedGrade) }
    }

    fun parseStationPrices(data: ByteArray, fetchedAtMillis: Long, stationId: String, fallbackCenter: LatLng): List<FuelStationQuote> {
        val root = Json.parse(data.decodeToString()) ?: return emptyList()
        val stations = stationMaps(root)
        val base = stations.firstOrNull { (it.s("id", "station_id") ?: "") == stationId } ?: stations.firstOrNull()
        val rootMap = root as? Map<String, Any?>
        val dataMap = rootMap?.get("data") as? Map<String, Any?>
        val pricesNode = dataMap?.get("prices") ?: rootMap?.get("prices") ?: base?.get("prices")
        val stationMap = base ?: mutableMapOf<String, Any?>("id" to stationId, "lat" to fallbackCenter.lat, "lng" to fallbackCenter.lng)
        val prices = parsePriceEntries(
            pricesNode, defaultCurrency = "CZK", defaultUnit = FuelUnit.LITRE,
            observedAtMillis = fuelTimestampMillis(stationMap["updated_at"] ?: stationMap["last_update"]),
            keyMapper = ::czGrade,
        )
        val merged = stationMap.toMutableMap()
        if (prices.isNotEmpty()) {
            return listOf(quoteFrom(merged, fetchedAtMillis, null, pricesOverride = prices)
                ?: FuelStationQuote(
                    providerId = descriptor.id, providerStationId = stationId, location = fallbackCenter,
                    prices = prices, fetchedAtMillis = fetchedAtMillis, attribution = descriptor.attribution,
                ))
        }
        return listOfNotNull(quoteFrom(merged, fetchedAtMillis, null))
    }

    private fun czGrade(token: String): Pair<FuelGrade, String?> = when (token.lowercase().trim()) {
        "natural95", "n95", "95" -> FuelGrade.UNLEADED_95_E10 to null
        "natural98", "n98", "98" -> FuelGrade.UNLEADED_98 to null
        "natural100", "100" -> FuelGrade.UNLEADED_100 to null
        "diesel", "nafta" -> FuelGrade.DIESEL_B7 to null
        "dieselpremium", "nafta+", "diesel_premium" -> FuelGrade.DIESEL_PREMIUM to null
        "lpg" -> FuelGrade.LPG to null
        "cng" -> FuelGrade.CNG to null
        else -> FuelGrade.OTHER to token
    }

    private fun quoteFrom(
        st: Map<String, Any?>,
        fetchedAtMillis: Long,
        requestedGrade: FuelGrade? = null,
        pricesOverride: List<FuelGradePrice>? = null,
    ): FuelStationQuote? {
        val location = st.loc() ?: return null
        val id = st.s("id", "station_id", "stationId") ?: return null
        val observed = fuelTimestampMillis(st["updated_at"] ?: st["last_update"] ?: st["updatedAt"])
        var prices: List<FuelGradePrice> = pricesOverride ?: parsePriceEntries(
            st["prices"] ?: st["fuel_prices"],
            defaultCurrency = st.s("currency") ?: "CZK",
            defaultUnit = FuelUnit.LITRE,
            observedAtMillis = observed,
            keyMapper = ::czGrade,
        )
        if (prices.isEmpty()) {
            // nearby/search may attach one price for the requested fuel at station level.
            val single = st.d("price_czk", "price", "cena", "amount")
            val token = st.s("fuel", "fuel_type", "fuelType")
            if (single != null && token != null) {
                val (grade, raw) = czGrade(token)
                validPrice(
                    grade, single, scale = 2,
                    currency = st.s("currency") ?: "CZK",
                    unit = if (grade == FuelGrade.CNG) FuelUnit.KILOGRAM else FuelUnit.LITRE,
                    observedAtMillis = observed, rawGradeLabel = raw,
                )?.let { prices = listOf(it) }
            } else if (single != null && requestedGrade != null) {
                validPrice(
                    requestedGrade, single, scale = 2,
                    currency = st.s("currency") ?: "CZK",
                    unit = if (requestedGrade == FuelGrade.CNG) FuelUnit.KILOGRAM else FuelUnit.LITRE,
                    observedAtMillis = observed,
                )?.let { prices = listOf(it) }
            }
        }
        return FuelStationQuote(
            providerId = descriptor.id,
            providerStationId = id,
            location = location,
            normalizedBrand = st.s("brand", "znacka", "operator") ?: "",
            stationName = st.s("name", "nazev", "jmeno", "title") ?: "Station $id",
            address = st.s("address", "adresa"),
            prices = prices,
            fetchedAtMillis = fetchedAtMillis,
            attribution = descriptor.attribution,
        )
    }
}

// ---- Licensed multi-country adapters (HERE / TomTom; key-gated, tolerant schema) ----

private fun parseLicensedGeneric(
    data: ByteArray,
    fetchedAtMillis: Long,
    providerId: String,
    attribution: String,
    defaultCurrency: String,
): List<FuelStationQuote> {
    val root = Json.parse(data.decodeToString()) ?: return emptyList()
    return stationMaps(root).mapNotNull { st ->
        val location = st.loc() ?: return@mapNotNull null
        val id = st.s("id", "stationId", "station_id") ?: return@mapNotNull null
        val addressNode = st["address"]
        val address = when (addressNode) {
            is String -> addressNode
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val a = addressNode as Map<String, Any?>
                listOfNotNull(a.s("label", "street", "address"), a.s("city"), a.s("postalCode", "postcode"))
                    .joinToString(" ").ifEmpty { null }
            }
            else -> st.s("address")
        }
        FuelStationQuote(
            providerId = providerId,
            providerStationId = id,
            location = location,
            normalizedBrand = st.s("brandName", "brand") ?: "",
            stationName = st.s("name") ?: st.s("brandName", "brand") ?: "Station $id",
            address = address,
            directionLabel = st.s("headsign", "direction"),
            prices = parsePriceEntries(
                st["prices"] ?: st["fuelPrices"],
                defaultCurrency = st.s("currency") ?: defaultCurrency,
                defaultUnit = FuelUnit.LITRE,
                observedAtMillis = fuelTimestampMillis(st["updatedAt"] ?: st["lastUpdated"]),
            ),
            fetchedAtMillis = fetchedAtMillis,
            attribution = attribution,
        )
    }
}

object HereFuelAdapter : FuelProviderAdapter {
    override val descriptor: FuelProviderDescriptor = FuelProviderRegistry.default.descriptor("here-fuel")!!
    private val client = Http.client(20)

    fun nearbyUrl(query: FuelNearQuery, apiKey: String): String =
        "https://fuel-prices.api.here.com/v3/station/prices" +
            "?location=${query.center.lat.plain()},${query.center.lng.plain()}" +
            "&radius=${query.radiusMeters.toInt().coerceIn(100, 100_000)}&apiKey=${urlEnc(apiKey)}"

    override suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome {
        val key = keyOrNull(credentials, descriptor.id) ?: return FuelFetchOutcome.RequiresCredentials(descriptor.id)
        return executeFetch(descriptor.id, nearbyUrl(query, key), emptyMap(), client) {
            parseLicensedGeneric(it, nowMillis(), descriptor.id, descriptor.attribution, "EUR")
        }
    }

    fun parse(data: ByteArray, fetchedAtMillis: Long): List<FuelStationQuote> =
        parseLicensedGeneric(data, fetchedAtMillis, descriptor.id, descriptor.attribution, "EUR")
}

object TomTomFuelAdapter : FuelProviderAdapter {
    override val descriptor: FuelProviderDescriptor = FuelProviderRegistry.default.descriptor("tomtom-fuel")!!
    private val client = Http.client(20)

    fun nearbyUrl(query: FuelNearQuery, apiKey: String): String =
        "https://api.tomtom.com/fuel-prices/1.0.0/station-prices" +
            "?lat=${query.center.lat.plain()}&lon=${query.center.lng.plain()}" +
            "&radius=${query.radiusMeters.toInt().coerceIn(100, 100_000)}&key=${urlEnc(apiKey)}"

    override suspend fun fetch(query: FuelNearQuery, credentials: FuelCredentialProvider): FuelFetchOutcome {
        val key = keyOrNull(credentials, descriptor.id) ?: return FuelFetchOutcome.RequiresCredentials(descriptor.id)
        return executeFetch(descriptor.id, nearbyUrl(query, key), emptyMap(), client) {
            parseLicensedGeneric(it, nowMillis(), descriptor.id, descriptor.attribution, "EUR")
        }
    }

    fun parse(data: ByteArray, fetchedAtMillis: Long): List<FuelStationQuote> =
        parseLicensedGeneric(data, fetchedAtMillis, descriptor.id, descriptor.attribution, "EUR")
}

object FuelAdapters {
    val all: List<FuelProviderAdapter> = listOf(
        FranceFuelAdapter, AustriaFuelAdapter, SloveniaFuelAdapter, ItalyFuelWideAdapter,
        AustraliaWaFuelAdapter, UkCmaFuelAdapter, CzechMapaPumpAdapter, HereFuelAdapter, TomTomFuelAdapter,
    )
    private val byId: Map<String, FuelProviderAdapter> = all.associateBy { it.descriptor.id }
    fun adapter(id: String): FuelProviderAdapter? = byId[id]
}
