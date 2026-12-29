package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Health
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
    val known: Map<String, String> = emptyMap()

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

/** Health through the generated client, with the [Features] it lists, which its model lacks. */
class HealthReader(private val api: Api) {
    fun readHealth(): Pair<Health, Set<String>> {
        val health = raw(api, api.system.getHealthRequestConfig())
        return Serializer.kotlinxSerializationJson.decodeFromJsonElement(
            Health.serializer(),
            health,
        ) to Features.listed(health)
    }
}
