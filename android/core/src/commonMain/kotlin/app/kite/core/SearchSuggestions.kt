package app.kite.core

/**
 * Accent-insensitive search text (C1).
 *
 * Search providers store names in the language of the map data ("Kavárna", "Łódź", "Straße"),
 * while the person types with whatever keyboard they have. Folding strips Czech and Latin
 * diacritics before matching so the two always meet: a typed `kavarna` finds `Kavárna`.
 *
 * Unicode NFD handles the accented Latin letters; the letters it leaves whole (stroke,
 * ligature, sharp s) are mapped explicitly. The result is lower-case words separated by one
 * space and contains no punctuation, which also makes it a stable deduplication key.
 */
object SearchText {
    /** Letters that NFD does not decompose into a base letter plus a combining mark. */
    private val extras = mapOf(
        'ø' to "o", 'æ' to "ae", 'œ' to "oe", 'ß' to "ss", 'đ' to "d", 'ð' to "d",
        'ł' to "l", 'þ' to "th", 'ı' to "i", 'ħ' to "h", 'ŋ' to "n", 'ŧ' to "t",
        'ŀ' to "l", 'ĸ' to "k",
    )

    private val nonAlnum = Regex("[^\\p{L}\\p{N}]+")

    fun fold(s: String): String {
        if (s.isEmpty()) return ""
        val lower = s.lowercase()
        val plain = buildString(lower.length) {
            for (c in lower) {
                val replacement = extras[c]
                if (replacement != null) append(replacement) else append(c)
            }
        }
        // Apostrophes join the two halves ("St. Mary's" -> "st marys") instead of splitting a
        // word in two; every other punctuation mark separates words.
        val unquoted = plain.replace("'", "").replace("’", "").replace("`", "")
        return foldAccents(unquoted).replace(nonAlnum, " ").trim()
    }

    fun words(s: String): List<String> = fold(s).split(' ').filter { it.isNotEmpty() }

    /** Whether two strings are the same once folded (case, accents and punctuation ignored). */
    fun same(a: String?, b: String?): Boolean = fold(a.orEmpty()) == fold(b.orEmpty())

    /**
     * How well [text] matches the typed [query]. Lower is better; [NONE] means it must not be
     * shown. An empty query matches everything generically (the idle panel lists favourites and
     * recent places), while a non-empty query must actually occur in the text.
     */
    fun band(query: String, text: String?): Int {
        val q = fold(query)
        if (q.isEmpty()) return GENERIC
        val t = fold(text.orEmpty())
        if (t.isEmpty()) return NONE
        if (t == q) return EXACT
        if (t.startsWith(q)) return PREFIX
        val qw = q.split(' ')
        val tw = t.split(' ')
        if (qw.all { w -> tw.any { it == w || it.startsWith(w) } }) return WORDS
        if (t.contains(q)) return CONTAINS
        return NONE
    }

    const val EXACT = 0
    const val PREFIX = 1
    const val WORDS = 2
    const val CONTAINS = 3
    const val GENERIC = 4
    const val NONE = Int.MAX_VALUE
}

/** Where a unified suggestion row came from; the order is also its priority when scores tie. */
enum class SearchSuggestionKind(val weight: Int) {
    FAVORITE(0),
    HISTORY(1),
    CATEGORY(2),
    PLACE(3),
    QUERY(4),
}

/** A category chip as data: its label, the query it runs and the semantic [PoiCategory] key. */
data class CategorySuggestion(
    val title: String,
    val query: String,
    val categoryKey: String? = null,
)

/** One ranked row in the search suggestions panel. */
data class SearchSuggestion(
    val id: String,
    val title: String,
    val kind: SearchSuggestionKind,
    val subtitle: String? = null,
    val place: Place? = null,
    val query: String? = null,
    val categoryKey: String? = null,
    /** Text-match band (0 best); exposed for deterministic ordering in the UI and tests. */
    val band: Int = SearchText.GENERIC,
    val distanceMeters: Double? = null,
    /** Insertion index: the stable tie-breaker once score, kind and distance are equal. */
    val order: Int = 0,
) {
    /** Lower is better. A text match dominates; the row kind and closeness refine it. */
    val score: Int get() = band * 100 + kind.weight * 10 - proximityTier(distanceMeters)

    companion object {
        /** 3 = here, 2 = a few km, 1 = same city, 0 = far or unknown. */
        fun proximityTier(meters: Double?): Int = when {
            meters == null -> 0
            meters <= 1_000.0 -> 3
            meters <= 5_000.0 -> 2
            meters <= 25_000.0 -> 1
            else -> 0
        }
    }
}

/**
 * The unified C1 suggester: one deterministic ranking over saved places, recent places and
 * queries, POI categories and the provider's autocomplete, with accent-insensitive matching
 * and one deduplication rule per representation. Pure: the caller supplies the current
 * distance reference and lists; the UI only renders the result.
 */
object SearchSuggestions {
    data class Inputs(
        val query: String,
        val near: LatLng? = null,
        val favorites: List<Place> = emptyList(),
        val historyPlaces: List<Place> = emptyList(),
        val historyQueries: List<String> = emptyList(),
        val categories: List<CategorySuggestion> = emptyList(),
        val remotePlaces: List<Place> = emptyList(),
        val remoteQueries: List<String> = emptyList(),
        /** Upper bound on the returned rows (the panel shows at most this many). */
        val limit: Int = 12,
    )

    fun merge(inputs: Inputs): List<SearchSuggestion> {
        val query = inputs.query.trim()
        val out = mutableListOf<SearchSuggestion>()
        val places = mutableListOf<Place>()
        val titles = mutableSetOf<String>()
        var order = 0

        fun distanceOf(place: Place): Double? =
            place.distanceMeters ?: inputs.near?.distanceTo(place.location)

        fun addPlace(place: Place, kind: SearchSuggestionKind) {
            if (place.name.isBlank()) return
            val band = placeBand(query, place)
            if (band == SearchText.NONE) return
            // One place can arrive as a favourite, a recent and a provider row: keep the first
            // (highest priority) representation instead of listing it three times.
            val duplicate = places.any { samePlace(it, place) }
            if (duplicate) return
            places.add(place)
            val distance = distanceOf(place)
            out.add(
                SearchSuggestion(
                    id = "${kind.name.lowercase()}:${place.id.ifBlank { SearchText.fold(place.name) }}",
                    title = place.name,
                    kind = kind,
                    subtitle = place.address?.takeIf { it.isNotBlank() },
                    place = place,
                    band = band,
                    distanceMeters = distance,
                    order = order++,
                ),
            )
        }

        fun addQuery(text: String, kind: SearchSuggestionKind) {
            val clean = text.trim()
            if (clean.isEmpty()) return
            if (SearchText.same(clean, query)) return
            val band = SearchText.band(query, clean)
            if (band == SearchText.NONE) return
            val key = SearchText.fold(clean)
            if (!titles.add(key)) return
            // A place with the same name is the richer row: a bare query for it adds nothing.
            if (places.any { SearchText.same(it.name, clean) }) return
            out.add(
                SearchSuggestion(
                    id = "${kind.name.lowercase()}:$key",
                    title = clean,
                    kind = kind,
                    query = clean,
                    band = band,
                    order = order++,
                ),
            )
        }

        fun addCategory(category: CategorySuggestion) {
            val title = category.title.trim()
            if (title.isEmpty()) return
            val textBand = minOf(
                SearchText.band(query, title),
                SearchText.band(query, category.query),
            )
            // A Czech or English word that PoiCategory already understands maps to this chip
            // even when the chip's own label is in the other language ("kavárna" -> Coffee).
            val semantic = if (category.categoryKey != null &&
                PoiCategory.key(query) == category.categoryKey
            ) SearchText.PREFIX else SearchText.NONE
            val band = minOf(textBand, semantic)
            if (band == SearchText.NONE) return
            val key = SearchText.fold(title)
            if (!titles.add(key)) return
            out.add(
                SearchSuggestion(
                    id = "category:$key",
                    title = title,
                    kind = SearchSuggestionKind.CATEGORY,
                    query = category.query,
                    subtitle = category.query.takeIf { !SearchText.same(it, title) },
                    categoryKey = category.categoryKey,
                    band = band,
                    order = order++,
                ),
            )
        }

        inputs.favorites.forEach { addPlace(it, SearchSuggestionKind.FAVORITE) }
        inputs.historyPlaces.forEach { addPlace(it, SearchSuggestionKind.HISTORY) }
        inputs.categories.forEach { addCategory(it) }
        inputs.remotePlaces.forEach { addPlace(it, SearchSuggestionKind.PLACE) }
        inputs.historyQueries.forEach { addQuery(it, SearchSuggestionKind.QUERY) }
        inputs.remoteQueries.forEach { addQuery(it, SearchSuggestionKind.QUERY) }

        return out.sortedWith(compareBy({ it.score }, { it.order })).take(inputs.limit.coerceAtLeast(0))
    }

    /** Name and place match first; an address match is a weaker way to find a business. */
    private fun placeBand(query: String, place: Place): Int {
        val name = SearchText.band(query, place.name)
        if (name != SearchText.NONE) return name
        // Any address band up to CONTAINS counts, including a multi-word WORDS match
        // ("masaryk brno" -> "Masarykova 12, Brno"), but always behind every name match.
        val address = SearchText.band(query, place.address)
        return if (address <= SearchText.CONTAINS) SearchText.CONTAINS + 1 else SearchText.NONE
    }

    /** The same business from two providers, or the same favourite also present in recents. */
    private fun samePlace(a: Place, b: Place): Boolean {
        if (a.id.isNotBlank() && a.id == b.id) return true
        if (!SearchText.same(a.name, b.name)) return false
        return a.location.distanceTo(b.location) <= 150.0
    }
}

/**
 * A monotonic suggestion ticket bound to the folded query it was asked for (C1).
 *
 * The ticket alone already stops an older coroutine from winning; binding the query as well
 * means even a reply that beats the scheduler is dropped unless the input still folds to the
 * same text. That covers both a changed query and a cleared one (cancel() empties the query).
 */
class SuggestionGate {
    private var ticket = 0
    private var query = ""

    fun begin(text: String): Int {
        ticket++
        query = SearchText.fold(text)
        return ticket
    }

    fun cancel() {
        ticket++
        query = ""
    }

    fun isCurrent(ticket: Int): Boolean = ticket == this.ticket

    /** Accept a reply only for the live ticket AND while the input still folds to the same text. */
    fun accepts(ticket: Int, replyFor: String): Boolean =
        ticket == this.ticket && query.isNotEmpty() && SearchText.fold(replyFor) == query

    fun currentQuery(): String = query
}
