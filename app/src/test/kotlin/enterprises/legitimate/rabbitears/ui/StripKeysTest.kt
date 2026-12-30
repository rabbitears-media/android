package enterprises.legitimate.rabbitears.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StripKeysTest {
    @Test
    fun aStripKeysItsTilesByTheirOwnKeyInOrder() {
        assertEquals(listOf<Any>("b", "a", "c"), distinctKeys(listOf("b", "a", "c")) { it })
        assertEquals(emptyList<Any>(), distinctKeys(emptyList<String>()) { it })
    }

    @Test
    fun aRepeatedKeyLeavesTheStripUnkeyedRatherThanCrashingTheList() {
        assertNull(distinctKeys(listOf("a", "b", "a")) { it })
    }
}
