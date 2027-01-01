package enterprises.legitimate.rabbitears.kit

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What a server added after the oldest this build supports that the app turns on only where the
 * server's Health lists it by name. A new response field needs none: its presence is the signal.
 */
object Features {
    /**
     * Each feature this build gates, by its name in Health's features, to the release adding it.
     */
    val known: Map<String, String> = mapOf(REQUEST_WITHDRAW to "0.64.0")

    /** DELETE /requests/{id}?withdraw=true takes back the active profile's own ask. */
    const val REQUEST_WITHDRAW = "request-withdraw"

    /** The names of [gates] that [health] lists; an absent or unreadable list is none. */
    fun listed(health: JsonElement, gates: Map<String, String> = known): Set<String> {
        val features = (health as? JsonObject)?.get("features") as? JsonArray ?: return emptySet()
        return features
            .mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }
            .filterTo(mutableSetOf()) { it in gates }
    }

    /** Whether the server whose Health [listed] these has [feature]. */
    fun has(listed: Set<String>, feature: String): Boolean = feature in listed

    /** The [gates] every server from [floor] on passes, so dead code. */
    fun dead(gates: Map<String, String>, floor: String): List<String> =
        gates.filterValues { !VersionMismatch.precedes(floor, it) }.keys.toList()
}
