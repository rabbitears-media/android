package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

// Conscrypt, once installed, stays the JVM's first provider and breaks the JDK's TLS for the
// plain JVM tests (PinnedTrustTest, ServerKeyTest) that share this fork after it.
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenSourceTest {
    private fun read(json: String) = OpenSource.read { json.byteInputStream() }

    @Test
    fun packagesAreAlphabeticalIgnoringCaseWithTheirSpdxIdAndFullText() {
        val list =
            read(
                """{"libraries":[
                    {"name":"okhttp","artifactVersion":"5.5.1","licenses":["Apache-2.0"]},
                    {"name":"Lucide","artifactVersion":"1.95.0","licenses":["lucide"]},
                    {"name":"Activity","artifactVersion":"1.13.0","licenses":["Apache-2.0"]}],
                   "licenses":{
                    "Apache-2.0":{"name":"Apache License 2.0","spdxId":"Apache-2.0","content":"Apache text"},
                    "lucide":{"name":"ISC License","spdxId":"ISC","content":"ISC text"}}}""",
            )

        assertEquals(listOf("Activity", "Lucide", "okhttp"), list.map { it.name })
        assertEquals(
            OpenSourcePackage("Lucide", "1.95.0", "ISC", "ISC text"),
            list.single { it.name == "Lucide" },
        )
        assertEquals("Apache-2.0", list.first().license)
        assertEquals("Apache text", list.first().text)
    }

    @Test
    fun aLicenseWithNoTextShowsItsNameAndAddressInItsPlace() {
        val one =
            read(
                    """{"libraries":[{"name":"play-services-base","artifactVersion":"18.7.2",
                    "licenses":["ASDKL"]}],
                   "licenses":{"ASDKL":{"name":"Android Software Development Kit License",
                    "spdxId":"ASDKL","url":"https://developer.android.com/studio/terms.html"}}}""",
                )
                .single()

        assertEquals("ASDKL", one.license)
        assertEquals(
            "Android Software Development Kit License\nhttps://developer.android.com/studio/terms.html",
            one.text,
        )
    }

    @Test
    fun aLibraryWithTwoLicensesNamesAndShowsBoth() {
        val one =
            read(
                    """{"libraries":[{"name":"Both","licenses":["a","b"]}],
                   "licenses":{"a":{"name":"A","spdxId":"MIT","content":"MIT text"},
                    "b":{"name":"B","spdxId":"ISC","content":"ISC text"}}}""",
                )
                .single()

        assertEquals("MIT, ISC", one.license)
        assertEquals("MIT text\n\nISC text", one.text)
        assertEquals("", one.version)
    }

    /** The list the build writes into res/raw: what is in it is what Credits shows. */
    @Test
    fun theBuildWritesTheListWithLucideAndTheLibrariesTheAppShips() {
        val context = RuntimeEnvironment.getApplication()
        val list = OpenSource.read { context.resources.openRawResource(R.raw.aboutlibraries) }

        assertEquals(list.sortedBy { it.name.lowercase() }.map { it.name }, list.map { it.name })
        val media3 = list.single { it.name == "Media3 ExoPlayer module" }
        assertEquals("Apache-2.0", media3.license)
        assertTrue(media3.text, "Apache License" in media3.text && media3.text.length > 5_000)
        val lucide = list.single { it.name == "Lucide" }
        assertEquals("ISC", lucide.license)
        assertTrue(lucide.text, lucide.text.startsWith("ISC License"))
        assertTrue("every package has its text", list.all { it.text.isNotBlank() })
    }

    @Test
    fun lucidesEntryIsTheVersionTheIconsAreDrawnFrom() {
        val listed =
            Regex(""""version":\s*"([^"]+)"""")
                .find(File("lucide-icons.json").readText())!!
                .groupValues[1]
        val entry = File("aboutlibraries/libraries/lucide.json").readText()

        assertTrue(entry, """"artifactVersion": "$listed"""" in entry)
    }
}
