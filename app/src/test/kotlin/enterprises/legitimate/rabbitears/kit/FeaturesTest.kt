package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeaturesTest {
    private val gates = mapOf("season-passes" to "0.62.0")

    private fun health(features: String?) =
        Serializer.kotlinxSerializationJson.parseToJsonElement(
            """{"status":"ok","version":"0.62.0"""" +
                (features?.let { ""","features":$it""" } ?: "") +
                "}",
        )

    @Test
    fun aServerHasAFeatureItsHealthLists() {
        val listed = Features.listed(health("""["future-feature","season-passes"]"""), gates)
        assertEquals(setOf("season-passes"), listed)
        assertTrue(Features.has(listed, "season-passes"))
    }

    @Test
    fun anAbsentOrUnreadableListIsNone() {
        assertEquals(emptySet<String>(), Features.listed(health(null), gates))
        assertEquals(emptySet<String>(), Features.listed(health("\"season-passes\""), gates))
        assertEquals(emptySet<String>(), Features.listed(health("""[1,{"a":2}]"""), gates))
        assertFalse(Features.has(emptySet(), "season-passes"))
    }

    /**
     * A gate on a feature every supported server has always passes: once the oldest supported
     * server has it, the gate is dead code.
     */
    @Test
    fun noGateIsOnAFeatureEverySupportedServerHas() {
        assertEquals(
            "These gates are dead code, for every server from ${ActionQueue.REPLAY_VERSION} on " +
                "has their feature; remove them",
            emptyList<String>(),
            Features.dead(Features.known, ActionQueue.REPLAY_VERSION),
        )
    }

    @Test
    fun aGateIsDeadFromTheReleaseThatIntroducedItsFeature() {
        val synthetic =
            mapOf("at-floor" to "0.60.0", "below-floor" to "0.59.2", "above-floor" to "0.60.1")
        assertEquals(
            listOf("at-floor", "below-floor"),
            Features.dead(synthetic, "0.60.0").sorted(),
        )
    }
}
