package app.kite.core

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong

/**
 * Stage I (Checkpoint 1): worldwide station-specific fuel price model — pure core, no UI,
 * no Android/iOS types. One shared model for every surface (nearby, viewport, station
 * detail, along-route). Prices are never invented: a missing/stale/corrupt quote stays
 * visible as a station with `Price unavailable` / `Last reported`, never as zero.
 */

/** Fuel grades. US AKI octane (87/89/91-93) is deliberately NOT merged with EU RON (95/98/100). */
enum class FuelGrade(val label: String) {
    UNLEADED_95_E10("Unleaded 95 E10"),
    UNLEADED_95_E5("Unleaded 95 E5"),
    UNLEADED_98("Unleaded 98"),
    UNLEADED_100("Unleaded 100"),
    DIESEL_B7("Diesel B7"),
    DIESEL_PREMIUM("Premium diesel"),
    LPG("LPG"),
    CNG("CNG"),
    US_REGULAR_87("Regular 87 AKI"),
    US_MIDGRADE_89("Midgrade 89 AKI"),
    US_PREMIUM_91_93("Premium 91-93 AKI"),
    OTHER("Other");

    companion object {
        fun of(name: String?): FuelGrade = entries.firstOrNull { it.name == name?.trim()?.uppercase() } ?: UNLEADED_95_E10
    }
}

/** Volume/mass unit a price is quoted in. KILOGRAM (CNG) never converts to litres. */
enum class FuelUnit(val code: String) {
    LITRE("L"),
    US_GALLON("US gal"),
    IMPERIAL_GALLON("Imp gal"),
    KILOGRAM("kg");

    /** Litres per one unit, or null for mass units that cannot be converted honestly. */
    fun litresPerUnit(): Double? = when (this) {
        LITRE -> 1.0
        US_GALLON -> 3.785411784
        IMPERIAL_GALLON -> 4.54609
        KILOGRAM -> null
    }
}

enum class FuelServiceBasis { SELF_SERVICE, FULL_SERVICE, UNKNOWN }

enum class FuelStockStatus { AVAILABLE, OUT_OF_STOCK, UNKNOWN }

/** Freshness of a quote relative to its feed TTL at a given moment. */
enum class FuelFreshness { CURRENT, STALE, UNAVAILABLE }

/** Which side/direction of the road a station serves. Opposite sides never share a price. */
enum class RoadAccessSide {
    NORTHBOUND, SOUTHBOUND, EASTBOUND, WESTBOUND, UNKNOWN;

    fun opposite(): RoadAccessSide = when (this) {
        NORTHBOUND -> SOUTHBOUND
        SOUTHBOUND -> NORTHBOUND
        EASTBOUND -> WESTBOUND
        WESTBOUND -> EASTBOUND
        UNKNOWN -> UNKNOWN
    }
}

/** Geographic bounds for provider selection. `minLng > maxLng` crosses the antimeridian. */
data class FuelGeoBounds(
    val minLat: Double,
    val maxLat: Double,
    val minLng: Double,
    val maxLng: Double,
) {
    val crossesAntimeridian: Boolean get() = minLng > maxLng

    fun contains(p: LatLng): Boolean =
        p.lat in minLat..maxLat && (if (crossesAntimeridian) p.lng >= minLng || p.lng <= maxLng else p.lng in minLng..maxLng)

    private fun lngSegments(): List<Pair<Double, Double>> =
        if (crossesAntimeridian) listOf(minLng to 180.0, -180.0 to maxLng) else listOf(minLng to maxLng)

    fun intersects(other: FuelGeoBounds): Boolean {
        if (maxLat < other.minLat || other.maxLat < minLat) return false
        return lngSegments().any { a -> other.lngSegments().any { b -> a.first <= b.second && b.first <= a.second } }
    }

    val center: LatLng get() = LatLng(
        (minLat + maxLat) / 2.0,
        if (crossesAntimeridian) {
            var c = (minLng + (360.0 - (minLng - maxLng)) / 2.0) % 360.0
            if (c > 180.0) c -= 360.0
            c
        } else (minLng + maxLng) / 2.0,
    )

    companion object {
        fun of(points: List<LatLng>): FuelGeoBounds {
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLng = Double.POSITIVE_INFINITY
            var maxLng = Double.NEGATIVE_INFINITY
            for (p in points) {
                minLat = minOf(minLat, p.lat); maxLat = maxOf(maxLat, p.lat)
                minLng = minOf(minLng, p.lng); maxLng = maxOf(maxLng, p.lng)
            }
            return FuelGeoBounds(minLat, maxLat, minLng, maxLng)
        }

        /** Bounds around a center/radius, split-safe: radius in meters, latitude-scaled longitude span. */
        fun around(center: LatLng, radiusMeters: Double): FuelGeoBounds {
            val dLat = radiusMeters / 111_320.0
            val cosLat = cos(center.lat * PI / 180.0).coerceAtLeast(0.05)
            val dLng = dLat / cosLat
            var lo = center.lng - dLng
            var hi = center.lng + dLng
            // Normalize into [-180, 180], preserving an antimeridian crossing as min > max.
            while (lo < -180.0) { lo += 360.0; hi += 360.0 }
            if (hi > 180.0) { hi -= 360.0; lo -= 360.0; if (lo < -180.0) lo += 360.0 }
            return FuelGeoBounds(center.lat - dLat, center.lat + dLat, lo, hi)
        }
    }
}

/**
 * One observed price for one grade at one station. The authoritative amount is
 * [priceMinorUnits] / 10^[minorScale] in [currencyCode] per [unit] — no binary
 * floating point in the stored value (e.g. 34.90 -> 3490 scale 2; 1.789 -> 1789
 * scale 3; UK 144.7p -> 1447 scale 3 GBP).
 */
data class FuelGradePrice(
    val grade: FuelGrade,
    val priceMinorUnits: Long,
    val minorScale: Int,
    val currencyCode: String,
    val unit: FuelUnit,
    val serviceBasis: FuelServiceBasis = FuelServiceBasis.UNKNOWN,
    val taxIncluded: Boolean = true,
    val membershipOnly: Boolean = false,
    val stockStatus: FuelStockStatus = FuelStockStatus.UNKNOWN,
    val observedAtMillis: Long? = null,
    /** Provider's own label when [grade] is OTHER (e.g. AU "Unleaded 91", FR "E85"). */
    val rawGradeLabel: String? = null,
) {
    val amount: Double get() = priceMinorUnits / pow10(minorScale)

    val isValid: Boolean get() = priceMinorUnits > 0 && amount.isFinite() && amount > 0.0

    /** Amount per litre, or null for KILOGRAM (CNG mass cannot become litres honestly). */
    fun perLitreAmount(): Double? {
        if (!isValid) return null
        val litres = unit.litresPerUnit() ?: return null
        return amount / litres
    }

    companion object {
        fun pow10(scale: Int): Double {
            var r = 1.0
            repeat(scale.coerceIn(0, 9)) { r *= 10.0 }
            return r
        }

        /** Builds from a decimal amount, rounding to the feed's own precision [scale]. */
        fun fromAmount(
            grade: FuelGrade,
            amount: Double,
            scale: Int,
            currencyCode: String,
            unit: FuelUnit,
            serviceBasis: FuelServiceBasis = FuelServiceBasis.UNKNOWN,
            taxIncluded: Boolean = true,
            membershipOnly: Boolean = false,
            stockStatus: FuelStockStatus = FuelStockStatus.UNKNOWN,
            observedAtMillis: Long? = null,
            rawGradeLabel: String? = null,
        ): FuelGradePrice = FuelGradePrice(
            grade = grade,
            priceMinorUnits = (amount * pow10(scale)).roundToLong(),
            minorScale = scale,
            currencyCode = currencyCode.uppercase(),
            unit = unit,
            serviceBasis = serviceBasis,
            taxIncluded = taxIncluded,
            membershipOnly = membershipOnly,
            stockStatus = stockStatus,
            observedAtMillis = observedAtMillis,
            rawGradeLabel = rawGradeLabel,
        )
    }
}

/** One station as reported by one provider feed, with per-grade observed prices. */
data class FuelStationQuote(
    val providerId: String,
    val providerStationId: String,
    val location: LatLng,
    val normalizedBrand: String = "",
    val stationName: String = "",
    val address: String? = null,
    val roadAccessSide: RoadAccessSide = RoadAccessSide.UNKNOWN,
    /** Raw direction/headsign text when the feed gives one (e.g. SI "Ljubljana -> Kranj"). */
    val directionLabel: String? = null,
    val prices: List<FuelGradePrice> = emptyList(),
    val stockStatus: FuelStockStatus = FuelStockStatus.UNKNOWN,
    val fetchedAtMillis: Long = 0L,
    val attribution: String = "",
) {
    val identityKey: String get() = "$providerId:$providerStationId"

    fun priceFor(grade: FuelGrade): FuelGradePrice? = prices.firstOrNull { it.grade == grade }

    /** Effective observation time for a grade: its own stamp, else the fetch time. */
    fun observedAt(grade: FuelGrade): Long? = priceFor(grade)?.observedAtMillis ?: fetchedAtMillis.takeIf { it > 0 }

    fun freshness(grade: FuelGrade, nowMillis: Long, ttlMillis: Long): FuelFreshness {
        val price = priceFor(grade) ?: return FuelFreshness.UNAVAILABLE
        if (!price.isValid) return FuelFreshness.UNAVAILABLE
        val at = observedAt(grade) ?: return FuelFreshness.UNAVAILABLE
        return if (nowMillis - at > ttlMillis) FuelFreshness.STALE else FuelFreshness.CURRENT
    }
}

/** What a surface may show for one grade: a current price, a stale last-reported, or nothing. */
sealed class FuelPriceDisplay {
    data class Current(val price: FuelGradePrice) : FuelPriceDisplay()
    data class LastReported(val price: FuelGradePrice, val observedAtMillis: Long) : FuelPriceDisplay()
    object Unavailable : FuelPriceDisplay()
}

/**
 * Truth rules (Stage I §I1): OUT_OF_STOCK, membership-only, stale (beyond the feed TTL)
 * or corrupt (<= 0 / NaN) prices are NEVER presented as a current public price.
 */
object FuelTruthRules {

    fun display(quote: FuelStationQuote, grade: FuelGrade, nowMillis: Long, ttlMillis: Long): FuelPriceDisplay {
        val price = quote.priceFor(grade) ?: return FuelPriceDisplay.Unavailable
        if (!price.isValid) return FuelPriceDisplay.Unavailable
        if (price.stockStatus == FuelStockStatus.OUT_OF_STOCK || quote.stockStatus == FuelStockStatus.OUT_OF_STOCK) {
            return FuelPriceDisplay.Unavailable
        }
        if (price.membershipOnly) return FuelPriceDisplay.Unavailable
        val at = quote.observedAt(grade) ?: return FuelPriceDisplay.Unavailable
        return if (nowMillis - at > ttlMillis) {
            FuelPriceDisplay.LastReported(price, at)
        } else {
            FuelPriceDisplay.Current(price)
        }
    }

    /** The price only when it is a CURRENT public price under the truth rules. */
    fun currentPrice(quote: FuelStationQuote, grade: FuelGrade, nowMillis: Long, ttlMillis: Long): FuelGradePrice? =
        (display(quote, grade, nowMillis, ttlMillis) as? FuelPriceDisplay.Current)?.price
}

/**
 * A timestamped exchange rate: [rate] units of [toCurrency] per 1 unit of [fromCurrency].
 * Without a trustworthy timestamped rate, cross-currency comparison groups by
 * (currency, unit) instead of guessing.
 */
data class FuelExchangeRate(
    val fromCurrency: String,
    val toCurrency: String,
    val rate: Double,
    val observedAtMillis: Long?,
)

object FuelCurrencyConverter {

    /** Rates older than this are not trusted for cross-border ranking. */
    const val MAX_RATE_AGE_MS = 7L * 24 * 60 * 60 * 1000

    /**
     * Per-litre amount in [targetCurrency], or null when conversion is not trustworthy:
     * KILOGRAM prices, missing/inverse-mismatched rates, undated or stale rates.
     */
    fun perLitreIn(price: FuelGradePrice, targetCurrency: String, rates: List<FuelExchangeRate>, nowMillis: Long): Double? {
        val perLitre = price.perLitreAmount() ?: return null
        val target = targetCurrency.uppercase()
        if (price.currencyCode.equals(target, ignoreCase = true)) return perLitre
        val from = price.currencyCode.uppercase()
        val usable = rates.firstOrNull { rate ->
            rate.rate.isFinite() && rate.rate > 0.0 &&
                rate.observedAtMillis != null &&
                nowMillis - rate.observedAtMillis in -3_600_000L..MAX_RATE_AGE_MS &&
                ((rate.fromCurrency.equals(from, true) && rate.toCurrency.equals(target, true)) ||
                    (rate.fromCurrency.equals(target, true) && rate.toCurrency.equals(from, true)))
        } ?: return null
        val direct = usable.fromCurrency.equals(from, true)
        return if (direct) perLitre * usable.rate else perLitre / usable.rate
    }
}

data class FuelRankedQuote(
    val quote: FuelStationQuote,
    val price: FuelGradePrice,
    /** Converted per-litre amount in the target currency; null when not comparable that way. */
    val convertedPerLitre: Double?,
    /** Grouping label, e.g. "EUR/L" or "USD/US gal" for unconverted groups. */
    val groupLabel: String,
)

/**
 * Cheapest-first ranking across borders. Only CURRENT public prices for the exact same
 * grade and service basis compete. Converted prices (same currency or a trustworthy
 * timestamped rate) rank first by converted per-litre amount; unconverted prices follow,
 * grouped by (currency, unit) — unknown comparability always sorts last, never as zero.
 */
object FuelPriceComparison {

    fun rank(
        quotes: List<FuelStationQuote>,
        grade: FuelGrade,
        targetCurrency: String,
        rates: List<FuelExchangeRate>,
        nowMillis: Long,
        ttlForProvider: (String) -> Long,
        serviceBasis: FuelServiceBasis? = null,
    ): List<FuelRankedQuote> {
        val candidates = quotes.mapNotNull { quote ->
            val price = FuelTruthRules.currentPrice(quote, grade, nowMillis, ttlForProvider(quote.providerId))
                ?: return@mapNotNull null
            if (serviceBasis != null && price.serviceBasis != FuelServiceBasis.UNKNOWN &&
                price.serviceBasis != serviceBasis
            ) return@mapNotNull null
            val converted = FuelCurrencyConverter.perLitreIn(price, targetCurrency, rates, nowMillis)
            FuelRankedQuote(
                quote = quote,
                price = price,
                convertedPerLitre = converted,
                groupLabel = if (converted != null) {
                    "${targetCurrency.uppercase()}/L"
                } else {
                    "${price.currencyCode}/${price.unit.code}"
                },
            )
        }
        val converted = candidates.filter { it.convertedPerLitre != null }
            .sortedBy { it.convertedPerLitre }
        val unconverted = candidates.filter { it.convertedPerLitre == null }
            .sortedWith(compareBy({ it.price.currencyCode }, { it.price.unit.name }, { it.price.amount }))
        return converted + unconverted
    }
}

/**
 * Station matching: attach a fuel-feed quote to a place-search [Place]. Verified provider
 * ids win. Cross-provider matches require unambiguous proximity plus name/brand/address
 * evidence, and NEVER cross the road: opposite [RoadAccessSide]/direction (e.g. "směr
 * Praha" vs "směr Brno", Northbound vs Southbound) never receives the other side's price.
 */
object FuelStationMatcher {

    data class Match(val quote: FuelStationQuote, val distanceMeters: Double, val byProviderId: Boolean)

    /** Default cross-provider proximity window (80-120 m by road type; callers pass theirs). */
    const val DEFAULT_MAX_DISTANCE_METERS = 110.0

    fun match(place: Place, quotes: List<FuelStationQuote>, maxDistanceMeters: Double = DEFAULT_MAX_DISTANCE_METERS): Match? {
        val placeIds = listOfNotNull(place.id, place.featureId, place.placeId).map { it.lowercase() }.toSet()
        val placeSide = sideOf(place.name, place.address)
        val placeDirection = directionToken(place.name) ?: directionToken(place.address.orEmpty())

        fun sideConflict(quote: FuelStationQuote): Boolean {
            val quoteSide = if (quote.roadAccessSide != RoadAccessSide.UNKNOWN) quote.roadAccessSide
                else sideOf(quote.stationName, quote.directionLabel.orEmpty())
            if (placeSide != RoadAccessSide.UNKNOWN && quoteSide != RoadAccessSide.UNKNOWN &&
                quoteSide == placeSide.opposite()
            ) return true
            val quoteDirection = directionToken(quote.directionLabel.orEmpty()) ?: directionToken(quote.stationName)
            return placeDirection != null && quoteDirection != null && placeDirection != quoteDirection
        }

        // 1) Verified provider id beats everything (within a generous coordinate slack).
        quotes.firstOrNull { q ->
            val ids = setOf(q.providerStationId.lowercase(), q.identityKey.lowercase())
            ids.any { it in placeIds } && place.location.distanceTo(q.location) <= 500.0 && !sideConflict(q)
        }?.let { q -> return Match(q, place.location.distanceTo(q.location), byProviderId = true) }

        // 2) Proximity + evidence, unambiguous best only.
        val ranked = candidates(place, quotes, maxDistanceMeters)
            .map { m -> Triple(m.quote, m.distanceMeters, evidenceScore(place, m.quote)) }
            .sortedWith(compareByDescending<Triple<FuelStationQuote, Double, Int>> { it.third }.thenBy { it.second })
        val best = ranked.firstOrNull() ?: return null
        val rival = ranked.getOrNull(1)
        if (rival != null && rival.second <= best.second + 20.0 && rival.third >= best.third) return null
        return Match(best.first, best.second, byProviderId = false)
    }

    /**
     * Every quote that may belong to [place] (verified id, or proximity + evidence with no
     * road-side conflict), best first. Unlike [match] this keeps rivals — station detail
     * needs the fallback when the best provider has no price for the selected grade.
     */
    fun candidates(place: Place, quotes: List<FuelStationQuote>, maxDistanceMeters: Double = DEFAULT_MAX_DISTANCE_METERS): List<Match> {
        val placeIds = listOfNotNull(place.id, place.featureId, place.placeId).map { it.lowercase() }.toSet()
        val placeSide = sideOf(place.name, place.address)
        val placeDirection = directionToken(place.name) ?: directionToken(place.address.orEmpty())

        fun sideConflict(quote: FuelStationQuote): Boolean {
            val quoteSide = if (quote.roadAccessSide != RoadAccessSide.UNKNOWN) quote.roadAccessSide
                else sideOf(quote.stationName, quote.directionLabel.orEmpty())
            if (placeSide != RoadAccessSide.UNKNOWN && quoteSide != RoadAccessSide.UNKNOWN &&
                quoteSide == placeSide.opposite()
            ) return true
            val quoteDirection = directionToken(quote.directionLabel.orEmpty()) ?: directionToken(quote.stationName)
            return placeDirection != null && quoteDirection != null && placeDirection != quoteDirection
        }

        return quotes.mapNotNull { q ->
            val distance = place.location.distanceTo(q.location)
            val byId = setOf(q.providerStationId.lowercase(), q.identityKey.lowercase()).any { it in placeIds }
            if (sideConflict(q)) return@mapNotNull null
            if (byId) {
                if (distance <= 500.0) Match(q, distance, byProviderId = true) else null
            } else if (distance <= maxDistanceMeters && (evidenceScore(place, q) > 0 || quotes.size == 1)) {
                Match(q, distance, byProviderId = false)
            } else {
                null
            }
        }.sortedWith(compareByDescending<Match> { it.byProviderId }.thenBy { it.distanceMeters })
    }

    private fun evidenceScore(place: Place, quote: FuelStationQuote): Int {
        var score = 0
        val placeName = tokenize(place.name)
        if (placeName.intersect(tokenize(quote.stationName)).isNotEmpty()) score += 2
        val brand = Place.fold(quote.normalizedBrand.trim())
        if (brand.isNotEmpty() && Place.fold(place.name).contains(brand)) score += 2
        val quoteAddress = tokenize(quote.address.orEmpty())
        if (quoteAddress.isNotEmpty() && quoteAddress.intersect(tokenize(place.address.orEmpty())).size >= 2) score += 1
        return score
    }

    private fun tokenize(text: String): Set<String> =
        Place.fold(text.lowercase()).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.toSet()

    /** Compass side named explicitly in station/direction text (EN + CZ spellings). */
    fun sideOf(vararg texts: String?): RoadAccessSide {
        val joined = Place.fold(texts.filterNotNull().joinToString(" ").lowercase())
        return when {
            listOf("northbound", "northward", "severni", "smer sever").any { joined.contains(it) } -> RoadAccessSide.NORTHBOUND
            listOf("southbound", "southward", "jizni", "smer jih").any { joined.contains(it) } -> RoadAccessSide.SOUTHBOUND
            listOf("eastbound", "eastward", "vychodni", "smer vychod").any { joined.contains(it) } -> RoadAccessSide.EASTBOUND
            listOf("westbound", "westward", "zapadni", "smer zapad").any { joined.contains(it) } -> RoadAccessSide.WESTBOUND
            else -> RoadAccessSide.UNKNOWN
        }
    }

    /**
     * Direction token after "směr/smer/direction/towards/->" (e.g. "směr Praha" -> "praha";
     * "Ljubljana -> Kranj" -> "kranj"). Compass words normalize to north/south/east/west.
     */
    fun directionToken(text: String): String? {
        val folded = Place.fold(text.lowercase())
        val compass = mapOf(
            "northbound" to "north", "northward" to "north", "severni" to "north", "sever" to "north",
            "southbound" to "south", "southward" to "south", "jizni" to "south", "jih" to "south",
            "eastbound" to "east", "eastward" to "east", "vychodni" to "east", "vychod" to "east",
            "westbound" to "west", "westward" to "west", "zapadni" to "west", "zapad" to "west",
        )
        compass.entries.firstOrNull { folded.contains(it.key) }?.let { return it.value }
        val match = Regex("(?:smer|direction|towards?|->)\\s*([a-záčďéěíňóřšťúůýž]+)").find(folded)
            ?: Regex("(?:směr)\\s*([a-záčďéěíňóřšťúůýž]+)").find(text.lowercase())?.let { return Place.fold(it.groupValues[1]) }
        return match?.groupValues?.get(1)?.let { Place.fold(it) }
    }
}

/** Parses provider timestamps flexibly: ISO-8601, "yyyy-MM-dd HH:mm:ss", date-only, UK dd/MM/yyyy. */
fun fuelTimestampMillis(raw: Any?): Long? {
    val text = (raw as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return when (raw) {
        is Number -> raw.toLong().takeIf { it > 0 }
        else -> return null
    }
    return fuelTimestampMillis(text) ?: parseUkTimestamp(text)
}

private fun fuelTimestampMillis(text: String): Long? {
    val normalized = when {
        text.contains('T') -> text
        text.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) -> "${text}T00:00:00Z"
        Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}.*").matches(text) ->
            text.replace(' ', 'T').let { if (it.endsWith("Z") || it.contains("+") || it.count { c -> c == '-' } > 2) it else "${it}Z" }
        else -> text
    }
    return try {
        Instant.parse(normalized).toEpochMilliseconds()
    } catch (e: Exception) {
        try {
            LocalDateTime.parse(normalized.replace("Z", "")).toInstant(TimeZone.UTC).toEpochMilliseconds()
        } catch (e2: Exception) {
            null
        }
    }
}

private fun parseUkTimestamp(text: String): Long? {
    val m = Regex("(\\d{2})/(\\d{2})/(\\d{4})[ T](\\d{2}):(\\d{2}):(\\d{2})").find(text) ?: return null
    val iso = "${m.groupValues[3]}-${m.groupValues[2]}-${m.groupValues[1]}T${m.groupValues[4]}:${m.groupValues[5]}:${m.groupValues[6]}Z"
    return try { Instant.parse(iso).toEpochMilliseconds() } catch (e: Exception) { null }
}

/** True when an amount is usable (finite, positive) — corrupt feed values never rank or display. */
fun Double.isUsableFuelAmount(): Boolean = isFinite() && this > 0.0 && abs(this) < 1_000_000.0
