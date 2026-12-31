package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.Collection
import enterprises.legitimate.rabbitears.api.models.Item

/** What the caller may see of it, which is all the server counts. */
val Collection.caption: String
    get() = Format.plural(movieCount, "movie")

/** The movie collections the active profile may see, TMDB's and read-only. */
class CollectionsModel(
    val replica: Replica,
    val profileId: String,
) {
    var collections by mutableStateOf<List<Collection>>(emptyList())
        private set

    /** Each collection's watch step, by id. */
    var steps by mutableStateOf<Map<String, WatchStep>>(emptyMap())
        private set

    var loaded by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** Before the replica's first snapshot nothing is loaded. */
    suspend fun load() {
        try {
            val (found, step) =
                replica.read {
                    CollectionRows.list(it, profileId) to CollectionRows.steps(it, profileId)
                }
            collections = found
            steps = step
            error = null
        } catch (e: Replica.Failure.Empty) {
            return
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
        loaded = true
    }

    /**
     * Its movies in collection order; null when they could not be read. The collection is read with
     * them, replacing its copy in the list or joining it when a link reached one not loaded.
     */
    suspend fun movies(id: String): List<Item>? {
        var movies: List<Item>? = null
        read {
            val (collection, read) =
                replica.read {
                    CollectionRows.list(it, profileId, only = id).firstOrNull() to
                        CollectionRows.movies(it, profileId, id)
                }
            if (collection == null) throw AppError("not found")
            replace(collection)
            movies = read
        }
        return movies
    }

    /** The collections holding the movie that the profile may see. */
    suspend fun ofMovie(itemId: String): List<Collection> = suspendRunCatching {
        replica.read { CollectionRows.list(it, profileId, holding = itemId) }
    }
        .getOrNull()
        .orEmpty()

    private fun replace(fresh: Collection) {
        collections =
            if (collections.any { it.id == fresh.id })
                collections.map { if (it.id == fresh.id) fresh else it }
            else collections + fresh
    }

    private suspend fun read(block: suspend () -> Unit) {
        attempt({ error = it }, block = block)
    }
}
