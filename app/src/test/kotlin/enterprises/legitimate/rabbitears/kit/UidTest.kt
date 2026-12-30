package enterprises.legitimate.rabbitears.kit

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UidTest {
    private fun v7(random: Random): String {
        val bytes = ByteArray(16).also(random::nextBytes)
        bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x70).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return "${hex.take(8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}"
    }

    @Test
    fun anIdRoundTripsBetweenItsTextAndItsSixteenBytes() {
        val random = Random(7)
        repeat(500) {
            val text = v7(random)
            val bytes = Uid.bytes(text)!!
            assertEquals(16, bytes.size)
            assertArrayEquals(
                text.replace("-", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                bytes,
            )
            assertEquals(text, Uid.text(bytes))
        }
    }

    @Test
    fun leadingZeroBytesStayTwoDigits() {
        assertEquals("00000000-0000-7000-8000-000000000001", Uid.text(idBytes(1)))
        assertEquals("00000000-0000-7000-8000-0000000000ff", Uid.text(idBytes(255)))
    }

    @Test
    fun onlyTheSpecsPatternIsAnId() {
        val good = "018f3c1e-7b2a-7c3d-9e4f-0123456789ab"
        assertEquals(good, Uid.text(Uid.bytes(good)!!))
        for (bad in
            listOf(
                good.uppercase(),
                good.replace('7', '4'),
                good.replaceRange(19, 20, "c"),
                good.replace("-", ""),
                good.dropLast(1),
                good.replaceRange(35, 36, "g"),
                good.replaceRange(8, 9, "x"),
                "",
            )) assertNull(bad, Uid.bytes(bad))
    }
}
