package app.kite.core

import kotlin.math.roundToLong

/**
 * Stage I Checkpoint 2 (I2): pure presentation policy shared by every fuel surface and
 * both map engines — sorting (unknowns always last, no invented detour off-route),
 * collision-aware map labels with stable identity shared with result rows, and exact
 * price formatting in the feed's own currency/unit.
 */

enum class FuelSortMode(val csLabel: String, val enLabel: String) {
    SMALLEST_DETOUR("Nejmenší zajížďka", "Smallest detour"),
    LOWEST_PRICE("Nejlevnější", "Lowest price"),
    NEAREST_AHEAD("Nejblíže vpředu", "Nearest ahead"),
}

/** One presentable fuel row: a discovered place plus (maybe) its verified quote. */
data class FuelPresentationRow(
    val place: Place,
    val quote: FuelStationQuote? = null,
    /** Distance ahead along the active route; null off-route (never invented). */
    val aheadMeters: Double? = null,
    /** Real detour estimate; null off-route — a straight-line guess is never labelled routed. */
    val detour: DetourEstimate? = null,
    /** Ordinary nearby distance when there is no active route. */
    val distanceMeters: Double? = null,
)

object FuelStationClassifier {

    /**
     * True for fuel stations (incl. supermarkets/highway/unmanned) from place-search data.
     * EV charging is deliberately excluded — charging prices are a different product.
     */
    fun isFuelStation(place: Place, committedKey: String? = null): Boolean {
        val text = Place.fold("${place.category.orEmpty()} ${place.name}".lowercase())
        if (text.contains("charging") || text.contains("nabijeci") || text.contains("nabíjecí")) return false
        if (PoiCategory.key(place.category) == PoiCategory.GAS) return true
        if (PoiCategory.resultKey(place, committedKey) == PoiCategory.GAS) return true
        val nameWords = Place.fold(place.name.lowercase())
        return listOf("benzinka", "benzínka", "cerpaci stanice", "čerpací stanice", "petrol", "gas station", "fuel station")
            .any { nameWords.contains(it) }
    }
}

/** Exact localized money text: minor units rendered with the feed's own scale/precision. */
object FuelText {

    fun currencySymbol(code: String): String = when (code.uppercase()) {
        "CZK" -> "Kč"
        "EUR" -> "€"
        "GBP" -> "£"
        "USD" -> "$"
        "AUD" -> "A$"
        "CAD" -> "C$"
        "NZD" -> "NZ$"
        else -> code.uppercase()
    }

    fun unitLabel(unit: FuelUnit): String = when (unit) {
        FuelUnit.LITRE -> "l"
        FuelUnit.US_GALLON -> "US gal"
        FuelUnit.IMPERIAL_GALLON -> "Imp gal"
        FuelUnit.KILOGRAM -> "kg"
    }

    /** Exact amount text from minor units (no floating-point drift): 3890/2 -> "38,90"/"38.90". */
    fun amountText(price: FuelGradePrice, czech: Boolean): String {
        val negative = price.priceMinorUnits < 0
        var digits = kotlin.math.abs(price.priceMinorUnits).toString()
        val scale = price.minorScale.coerceAtLeast(0)
        if (scale > 0) {
            while (digits.length <= scale) digits = "0$digits"
            val intPart = digits.dropLast(scale)
            val fracPart = digits.takeLast(scale)
            return (if (negative) "-" else "") + intPart + (if (czech) "," else ".") + fracPart
        }
        return (if (negative) "-" else "") + digits
    }

    /** Full price label, e.g. CZ "34,90 Kč/l", "1,789 €/l"; EN "£1.447/l", "$3.89/US gal", "A$1.95/l". */
    fun formatPrice(price: FuelGradePrice, czech: Boolean): String {
        val amount = amountText(price, czech)
        val symbol = currencySymbol(price.currencyCode)
        val unit = unitLabel(price.unit)
        return if (price.currencyCode.uppercase() in setOf("GBP", "USD", "AUD", "CAD", "NZD")) {
            "$symbol$amount/$unit"
        } else {
            "$amount $symbol/$unit"
        }
    }

    fun unavailable(czech: Boolean): String = if (czech) "Cena nedostupná" else "Price unavailable"

    fun outOfStock(czech: Boolean): String = if (czech) "Vyprodáno" else "Out of stock"

    fun lastReported(price: FuelGradePrice, czech: Boolean): String =
        (if (czech) "Poslední cena" else "Last reported") + " · " + formatPrice(price, czech)

    /**
     * Display text for one grade under the truth rules:
     * current price; last reported (stale) with its formatted price; out-of-stock label;
     * otherwise unavailable. Membership-only and corrupt prices are unavailable.
     */
    fun displayText(
        quote: FuelStationQuote?,
        grade: FuelGrade,
        nowMillis: Long,
        ttlMillis: Long,
        czech: Boolean,
    ): String {
        if (quote == null) return unavailable(czech)
        val price = quote.priceFor(grade)
        if (price?.stockStatus == FuelStockStatus.OUT_OF_STOCK || quote.stockStatus == FuelStockStatus.OUT_OF_STOCK) {
            return outOfStock(czech)
        }
        return when (val display = FuelTruthRules.display(quote, grade, nowMillis, ttlMillis)) {
            is FuelPriceDisplay.Current -> formatPrice(display.price, czech)
            is FuelPriceDisplay.LastReported -> lastReported(display.price, czech)
            is FuelPriceDisplay.Unavailable -> unavailable(czech)
        }
    }

    /** Short bubble title: current price, else unavailable/last-reported short forms. */
    fun bubbleTitle(
        quote: FuelStationQuote?,
        grade: FuelGrade,
        nowMillis: Long,
        ttlMillis: Long,
        czech: Boolean,
    ): String {
        if (quote == null) return unavailable(czech)
        val price = quote.priceFor(grade)
        if (price?.stockStatus == FuelStockStatus.OUT_OF_STOCK || quote.stockStatus == FuelStockStatus.OUT_OF_STOCK) {
            return outOfStock(czech)
        }
        return when (val display = FuelTruthRules.display(quote, grade, nowMillis, ttlMillis)) {
            is FuelPriceDisplay.Current -> formatPrice(display.price, czech)
            is FuelPriceDisplay.LastReported -> if (czech) "Poslední cena" else "Last reported"
            is FuelPriceDisplay.Unavailable -> unavailable(czech)
        }
    }

    /** Routed detour subtitle ("+3 min zajížďka"); null when no routed estimate exists. */
    fun detourSubtitle(detour: DetourEstimate?, czech: Boolean): String? {
        val seconds = detour?.extraSeconds?.takeIf { detour.routed } ?: return null
        val minutes = (seconds / 60.0).roundToLong().coerceAtLeast(0)
        return if (czech) "+$minutes min zajížďka" else "+$minutes min detour"
    }
}

object FuelPresentation {

    /**
     * Unified sorting. Unknown comparison keys ALWAYS sort last:
     * - SMALLEST_DETOUR: routed seconds, then unrouted hint metres, then unknown.
     * - LOWEST_PRICE: only CURRENT prices of the exact grade compete (trusted conversion
     *   when a rate exists, else (currency, unit) groups) — everyone else last.
     * - NEAREST_AHEAD: ahead metres (off-route falls back to nearby distance).
     */
    fun sortRows(
        rows: List<FuelPresentationRow>,
        mode: FuelSortMode,
        grade: FuelGrade,
        targetCurrency: String,
        rates: List<FuelExchangeRate>,
        nowMillis: Long,
        ttlForProvider: (String) -> Long,
    ): List<FuelPresentationRow> = when (mode) {
        FuelSortMode.SMALLEST_DETOUR -> rows.sortedWith(
            compareBy<FuelPresentationRow> { detourRank(it.detour) }
                .thenBy { it.detour?.extraSeconds ?: Double.MAX_VALUE }
                .thenBy { it.detour?.extraMeters ?: Double.MAX_VALUE }
                .thenBy { it.aheadMeters ?: Double.MAX_VALUE },
        )
        FuelSortMode.NEAREST_AHEAD -> rows.sortedWith(
            compareBy<FuelPresentationRow> { it.aheadMeters ?: it.distanceMeters ?: Double.MAX_VALUE }
                .thenBy { it.place.name.lowercase() },
        )
        FuelSortMode.LOWEST_PRICE -> {
            val ranked = FuelPriceComparison.rank(
                quotes = rows.mapNotNull { it.quote },
                grade = grade,
                targetCurrency = targetCurrency,
                rates = rates,
                nowMillis = nowMillis,
                ttlForProvider = ttlForProvider,
            )
            val rankOf = ranked.withIndex().associate { (index, r) -> r.quote.identityKey to index }
            val groupOf = ranked.associate { it.quote.identityKey to it.groupLabel }
            rows.sortedWith(
                compareBy<FuelPresentationRow> { row ->
                    row.quote?.let { rankOf[it.identityKey] } ?: Int.MAX_VALUE
                }.thenBy { row -> row.quote?.let { groupOf[it.identityKey] } ?: "￿" }
                    .thenBy { it.aheadMeters ?: it.distanceMeters ?: Double.MAX_VALUE },
            )
        }
    }

    private fun detourRank(detour: DetourEstimate?): Int = when {
        detour == null -> 2
        detour.routed && detour.extraSeconds != null -> 0
        else -> 1
    }

    /** Builds rows for discovered places; off-route rows keep detour/ahead null (never invented). */
    fun rowsForPlaces(
        places: List<Place>,
        quoteForPlace: (Place) -> FuelStationQuote?,
        aheadForPlace: (Place) -> Double?,
        detourForPlace: (Place) -> DetourEstimate?,
        distanceForPlace: (Place) -> Double?,
    ): List<FuelPresentationRow> = places.map { place ->
        FuelPresentationRow(
            place = place,
            quote = quoteForPlace(place),
            aheadMeters = aheadForPlace(place),
            detour = detourForPlace(place),
            distanceMeters = distanceForPlace(place),
        )
    }
}

/** One on-map fuel bubble. [id] is shared with the result row's place identity. */
data class FuelMapLabel(
    val id: String,
    val placeId: String,
    val location: LatLng,
    val title: String,
    val subtitle: String,
    val selected: Boolean,
    val quote: FuelStationQuote?,
    val alongMeters: Double = 0.0,
) {
    /** Canonical shared identity: bubble id <-> row place id. */
    val sharedId: String get() = placeId
}

object FuelMapLabelPlanner {

    /** Minimum on-map separation (m) by zoom: station bubbles must never pile up. */
    fun minSeparationMeters(zoom: Double): Double = when {
        zoom >= 16.0 -> 150.0
        zoom >= 14.0 -> 300.0
        zoom >= 12.0 -> 600.0
        else -> 1_200.0
    }

    /**
     * Greedy collision filter over presentation-sorted rows: the selected station always
     * shows; others join only when at least [minSeparationMeters] from every accepted
     * bubble. Returns at most [maxLabels]. Bubble and row share the place identity.
     */
    fun plan(
        rows: List<FuelPresentationRow>,
        grade: FuelGrade,
        nowMillis: Long,
        ttlForProvider: (String) -> Long,
        czech: Boolean,
        selectedPlaceId: String? = null,
        zoom: Double = 14.0,
        maxLabels: Int = 8,
    ): List<FuelMapLabel> {
        val separation = minSeparationMeters(zoom)
        val ordered = rows.sortedByDescending { it.place.id == selectedPlaceId }
        val accepted = mutableListOf<FuelMapLabel>()
        for (row in ordered) {
            if (accepted.size >= maxLabels) break
            val selected = row.place.id == selectedPlaceId
            if (!selected && accepted.any { it.location.distanceTo(row.place.location) < separation }) continue
            val quote = row.quote
            val brand = quote?.normalizedBrand?.takeIf { it.isNotBlank() }
                ?: row.place.name.substringBefore(" ").takeIf { it.isNotBlank() }
            val subtitle = listOfNotNull(
                brand,
                FuelText.detourSubtitle(row.detour, czech),
            ).joinToString(" · ")
            accepted += FuelMapLabel(
                id = "fuel-price:${row.place.id}",
                placeId = row.place.id,
                location = row.place.location,
                title = FuelText.bubbleTitle(quote, grade, nowMillis, quote?.let { ttlForProvider(it.providerId) } ?: 24L * 3600 * 1000, czech),
                subtitle = subtitle,
                selected = selected,
                quote = quote,
                alongMeters = row.aheadMeters ?: 0.0,
            )
        }
        return accepted
    }
}
