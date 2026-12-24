package enterprises.legitimate.rabbitears.kit

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml

/**
 * ActionQueue.REPLAY_VERSION stays the oldest server release that replays what this build queues:
 * the requests of the operations it queues, as openapi.yaml describes them, must hash to
 * ActionQueue.REPLAY_FINGERPRINT.
 */
class ReplayVersionTest {
    @Test
    fun theQueuedRequestsAreTheReplayVersions() {
        val spec = ReplayFingerprint.load(Spec.text)
        val version = ReplayFingerprint.version(spec)
        val fingerprint = ReplayFingerprint.of(spec, Spec.queued)
        assertEquals(
            "A request this build queues differs from the one fingerprinted, or the app queues " +
                "another operation (${Spec.queued.joinToString()}): set ActionQueue.REPLAY_VERSION " +
                "to openapi.yaml's version, $version, and REPLAY_FINGERPRINT to $fingerprint.",
            ActionQueue.REPLAY_FINGERPRINT,
            fingerprint,
        )
    }

    @Test
    fun theReplayVersionIsNoLaterThanTheSpecs() {
        val version = ReplayFingerprint.version(ReplayFingerprint.load(Spec.text))
        assertTrue(
            "ActionQueue.REPLAY_VERSION ${ActionQueue.REPLAY_VERSION} is past openapi.yaml's $version",
            ReplayFingerprint.compare(ActionQueue.REPLAY_VERSION, version) <= 0,
        )
    }

    @Test
    fun theFingerprintSeesARequestBodyChangeAndNoProseChange() {
        val base = ReplayFingerprint.of(ReplayFingerprint.load(Spec.text), Spec.queued)
        fun changed(change: (MutableMap<String, Any?>) -> Unit): String {
            val spec = ReplayFingerprint.load(Spec.text)
            change(watchStateInput(spec))
            return ReplayFingerprint.of(spec, Spec.queued)
        }

        assertEquals(
            "a description",
            base,
            changed { properties(it).getValue("positionMs").put("description", "Reworded.") },
        )
        assertTrue(
            "a renamed property",
            base !=
                changed {
                    val properties = properties(it)
                    properties["positionMillis"] = properties.remove("positionMs")!!
                },
        )
        assertTrue(
            "a narrowed property",
            base != changed { properties(it).getValue("positionMs").put("minimum", 1) },
        )
    }

    /** The body putWatchState queues. */
    @Suppress("UNCHECKED_CAST")
    private fun watchStateInput(spec: Map<String, Any?>): MutableMap<String, Any?> {
        val components = spec.getValue("components") as Map<String, Any?>
        val schemas = components.getValue("schemas") as Map<String, Any?>
        return schemas.getValue("WatchStateInput") as MutableMap<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun properties(schema: Map<String, Any?>) =
        schema.getValue("properties") as MutableMap<String, MutableMap<String, Any?>>
}

/**
 * A SHA-256 over each queued operation's method, path, parameters, request body and x-replayable,
 * every `$ref` resolved, with object keys sorted and prose (description, summary, example,
 * examples) left out.
 */
object ReplayFingerprint {
    private val prose = setOf("description", "summary", "example", "examples")
    private val methods = setOf("get", "put", "post", "delete", "patch")

    fun load(text: String): Map<String, Any?> =
        Yaml(LoaderOptions().apply { codePointLimit = 64 shl 20 }).load(text)

    @Suppress("UNCHECKED_CAST")
    fun version(spec: Map<String, Any?>): String =
        (spec.getValue("info") as Map<String, Any?>).getValue("version").toString()

    /** Part by part, numerically. */
    fun compare(a: String, b: String): Int {
        val x = a.split(".").map(String::toInt)
        val y = b.split(".").map(String::toInt)
        for (i in 0 until minOf(x.size, y.size)) if (x[i] != y[i]) return x[i].compareTo(y[i])
        return x.size.compareTo(y.size)
    }

    @Suppress("UNCHECKED_CAST")
    fun of(spec: Map<String, Any?>, operations: Set<String>): String {
        val found = sortedMapOf<String, JsonElement>()
        for ((path, item) in spec.getValue("paths") as Map<String, Map<String, Any?>>) {
            for ((method, operation) in item) {
                if (method !in methods) continue
                val id = (operation as Map<String, Any?>)["operationId"]
                if (id !in operations) continue
                found[id as String] =
                    JsonObject(
                        sortedMapOf(
                            "method" to JsonPrimitive(method),
                            "path" to JsonPrimitive(path),
                            "pathParameters" to resolve(spec, item["parameters"]),
                            "parameters" to resolve(spec, operation["parameters"]),
                            "requestBody" to resolve(spec, operation["requestBody"]),
                            "x-replayable" to resolve(spec, operation["x-replayable"]),
                        ),
                    )
            }
        }
        assertEquals("operations openapi.yaml lacks", emptySet<String>(), operations - found.keys)
        val canonical = Json.encodeToString(JsonElement.serializer(), JsonObject(found))
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()).joinToString(
            "",
        ) {
            "%02x".format(it)
        }
    }

    /**
     * [node] as JSON. [named] says its keys are names, a `properties` map's, which are kept though
     * one is a prose keyword. A `$ref` met again inside itself stays a `$ref`.
     */
    @Suppress("UNCHECKED_CAST")
    private fun resolve(
        spec: Map<String, Any?>,
        node: Any?,
        open: Set<String> = emptySet(),
        named: Boolean = false,
    ): JsonElement =
        when (node) {
            null -> JsonNull
            is Map<*, *> -> {
                val map = node as Map<String, Any?>
                val ref = map["\$ref"] as? String
                val rest =
                    map.filterKeys { it != "\$ref" && (named || it !in prose) }
                        .toSortedMap()
                        .mapValues { (key, value) ->
                            resolve(spec, value, open, !named && key == "properties")
                        }
                when {
                    ref == null -> JsonObject(rest)
                    ref in open ->
                        JsonObject((rest + ("\$ref" to JsonPrimitive(ref))).toSortedMap())
                    else -> {
                        val target = resolve(spec, lookup(spec, ref), open + ref)
                        if (rest.isEmpty()) target
                        else JsonObject((rest + ("\$ref" to target)).toSortedMap())
                    }
                }
            }
            is List<*> -> JsonArray(node.map { resolve(spec, it, open) })
            is Boolean -> JsonPrimitive(node)
            is Number -> JsonPrimitive(node)
            else -> JsonPrimitive(node.toString())
        }

    @Suppress("UNCHECKED_CAST")
    private fun lookup(spec: Map<String, Any?>, ref: String): Any? {
        check(ref.startsWith("#/")) { "a \$ref outside openapi.yaml: $ref" }
        var node: Any? = spec
        for (part in ref.removePrefix("#/").split("/")) {
            node =
                (node as Map<String, Any?>)[part.replace("~1", "/").replace("~0", "~")]
                    ?: error("no $ref")
        }
        return node
    }
}
