package app.kite.core

/**
 * One semantic category vocabulary for every Kite-owned POI pin.
 *
 * Search providers describe the same business in different ways ("Coffee shop", "cafe",
 * "Kavárna") and a category-chip search often returns places whose detail record has no
 * category at all. Core resolves the semantic key once; MapLibre and Apple Maps only translate
 * that key to their own glyph, so a result cannot change meaning between renderers.
 */
object PoiCategory {
    const val COFFEE = "poi-coffee"
    const val FOOD = "poi-food"
    const val GAS = "poi-gas"
    const val GROCERIES = "poi-groceries"
    const val PARKING = "poi-parking"
    const val HOTEL = "poi-hotel"
    const val PARK = "poi-park"
    const val HEALTH = "poi-health"
    const val PHARMACY = "poi-pharmacy"
    const val TRANSIT = "poi-transit"
    const val MONEY = "poi-money"
    const val DEFAULT = "poi-default"

    val keys: Set<String> = setOf(
        COFFEE, FOOD, GAS, GROCERIES, PARKING, HOTEL, PARK, HEALTH, PHARMACY, TRANSIT, MONEY, DEFAULT,
    )

    private data class Rule(val key: String, val words: List<String>)

    /**
     * Order is the contract: compound and mode-specific words win before the generic ones.
     * In particular a "gas station" is fuel before it is a station, parking beats park, and a
     * coffee shop beats the generic shop fallback.
     */
    private val rules = listOf(
        Rule(
            GAS,
            listOf(
                "gas station", "petrol station", "fuel station", "charging station", "ev charging",
                "gas", "petrol", "fuel", "charging", "cerpaci stanice", "benzinka", "benzin",
            ),
        ),
        Rule(
            COFFEE,
            listOf(
                "coffee", "coffee shop", "cafe", "cafeteria", "bakery", "patisserie", "tea house",
                "donut", "kavarna", "cukrarna", "pekarna",
            ),
        ),
        Rule(
            FOOD,
            listOf(
                "restaurant", "restaurants", "food", "pizza", "sushi", "burger", "grill", "pub",
                "pubs", "diner", "taco", "bistro", "steak", "ramen", "noodle", "kitchen", "eatery",
                "sandwich", "chicken", "pivnice", "hospoda", "restaurace", "jidlo",
            ),
        ),
        Rule(PHARMACY, listOf("pharmacy", "pharmacies", "drugstore", "chemist", "chemists", "lekarna")),
        Rule(
            HEALTH,
            listOf(
                "hospital", "clinic", "doctor", "dentist", "medical", "urgent care", "nemocnice",
                "klinika", "lekar", "zubar",
            ),
        ),
        Rule(
            PARKING,
            listOf(
                "parking", "parking lot", "parking garage", "garage", "car park", "parkoviste",
                "garaz",
            ),
        ),
        Rule(
            TRANSIT,
            listOf(
                "train station", "railway station", "rail station", "bus station", "bus stop",
                "subway", "metro", "tram", "transit", "airport", "railway", "nadrazi", "zastavka",
                "letiste", "stanice metra",
            ),
        ),
        Rule(
            GROCERIES,
            listOf(
                "grocery", "groceries", "grocery store", "supermarket", "supermarkets",
                "convenience store", "department store", "shopping mall", "market", "mall",
                "potraviny", "obchod", "nakupni centrum",
            ),
        ),
        Rule(
            HOTEL,
            listOf("hotel", "hotels", "motel", "inn", "lodging", "hostel", "resort", "ubytovani", "penzion"),
        ),
        Rule(
            PARK,
            listOf("park", "national park", "city park", "garden", "trail", "playground", "beach", "zahrada", "lesopark"),
        ),
        Rule(MONEY, listOf("atm", "atms", "bank", "cash machine", "cash machines", "bankomat", "banka", "smennarna")),
    )

    /** Normalise provider text to lowercase, accent-free words separated by single spaces. */
    private fun words(s: String?): String =
        Place.fold(s.orEmpty()).replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun hasWord(haystack: String, needle: String): Boolean =
        needle.isNotEmpty() && " $haystack ".contains(" $needle ")

    /** The actual POI category, or null when the provider gave only a generic/empty label. */
    fun key(category: String?): String? {
        val text = words(category)
        if (text.isEmpty()) return null
        return rules.firstOrNull { rule -> rule.words.any { hasWord(text, it) } }?.key
    }

    /** The semantic key behind a committed category chip ("Groceries", "car park", ...). */
    fun committedKey(query: String?, title: String?): String? =
        key(title) ?: key(query)

    /**
     * A result pin's key: the place's own category wins; a category-chip search supplies the
     * key only when the provider result itself is uncategorised; everything else is neutral.
     */
    fun resultKey(place: Place, committedKey: String? = null): String =
        key(place.category)
            ?: committedKey?.takeIf { it in keys }
            ?: DEFAULT
}
