package app.kite.core

/**
 * G18 user-defined place collections: named, ordered groups over the same saved
 * places. Deleting a collection preserves every saved place by default; places are
 * only ever removed from `AppSettings.saved` on an explicit delete-places-too.
 */
data class PlaceCollection(
    val id: String,
    val name: String,
    val order: Int,
    val placeIds: List<String> = emptyList(),
) {
    fun encode(): Map<String, Any?> = mapOf(
        "id" to id, "name" to name, "order" to order, "placeIds" to placeIds,
    )

    companion object {
        fun decode(m: Map<String, Any?>): PlaceCollection? {
            val id = m["id"] as? String ?: return null
            return PlaceCollection(
                id = id,
                name = m["name"] as? String ?: "",
                order = m["order"].int() ?: 0,
                placeIds = (m["placeIds"] as? List<*>)?.mapNotNull { it as? String }.orEmpty(),
            )
        }
    }
}

object PlaceCollectionStore {

    fun sorted(collections: List<PlaceCollection>): List<PlaceCollection> =
        collections.sortedWith(compareBy<PlaceCollection> { it.order }.thenBy { it.id })

    fun create(collections: List<PlaceCollection>, name: String, id: String): List<PlaceCollection> {
        val nextOrder = (collections.maxOfOrNull { it.order } ?: -1) + 1
        return collections + PlaceCollection(id, name.trim(), nextOrder)
    }

    fun rename(collections: List<PlaceCollection>, id: String, name: String): List<PlaceCollection> =
        collections.map { if (it.id == id) it.copy(name = name.trim()) else it }

    /** Move a collection to a target index (clamped), reassigning dense order values. */
    fun move(collections: List<PlaceCollection>, id: String, targetIndex: Int): List<PlaceCollection> {
        val ordered = sorted(collections).toMutableList()
        val from = ordered.indexOfFirst { it.id == id }
        if (from < 0) return collections
        val item = ordered.removeAt(from)
        ordered.add(targetIndex.coerceIn(0, ordered.size), item)
        return ordered.mapIndexed { index, collection -> collection.copy(order = index) }
    }

    fun moveUp(collections: List<PlaceCollection>, id: String): List<PlaceCollection> {
        val index = sorted(collections).indexOfFirst { it.id == id }
        return if (index <= 0) collections else move(collections, id, index - 1)
    }

    fun moveDown(collections: List<PlaceCollection>, id: String): List<PlaceCollection> {
        val index = sorted(collections).indexOfFirst { it.id == id }
        return if (index < 0) collections else move(collections, id, index + 1)
    }

    /** Assign a place to exactly one collection (removed from any previous one). */
    fun assignPlace(
        collections: List<PlaceCollection>,
        placeId: String,
        collectionId: String,
    ): List<PlaceCollection> =
        collections.map { collection ->
            val without = collection.placeIds.filter { it != placeId }
            if (collection.id == collectionId) {
                collection.copy(placeIds = without + placeId)
            } else {
                collection.copy(placeIds = without)
            }
        }

    fun removePlace(collections: List<PlaceCollection>, placeId: String): List<PlaceCollection> =
        collections.map { it.copy(placeIds = it.placeIds.filter { pid -> pid != placeId }) }

    /**
     * Delete a collection. [deletePlacesToo] is explicit opt-in (default false):
     * when true, the caller also removes those place ids from saved places —
     * the store itself never touches the saved list.
     */
    fun deleteCollection(
        collections: List<PlaceCollection>,
        id: String,
        deletePlacesToo: Boolean = false,
    ): List<PlaceCollection> = collections.filterNot { it.id == id }

    fun placesToDelete(
        collections: List<PlaceCollection>,
        id: String,
        deletePlacesToo: Boolean,
    ): List<String> {
        if (!deletePlacesToo) return emptyList()
        return collections.firstOrNull { it.id == id }?.placeIds.orEmpty()
    }

    fun encode(collections: List<PlaceCollection>): List<Map<String, Any?>> =
        sorted(collections).map { it.encode() }

    fun decode(raw: List<Map<String, Any?>>): List<PlaceCollection> =
        raw.mapNotNull { PlaceCollection.decode(it) }.let { sorted(it) }
}
