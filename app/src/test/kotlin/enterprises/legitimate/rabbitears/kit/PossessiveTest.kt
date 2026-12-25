package enterprises.legitimate.rabbitears.kit

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The cases of the server's fixtures/possessive.json, which every client checks: its copy in
 * resources, taken by scripts/replica-schema.sh.
 */
class PossessiveTest {
    @Serializable private class Cases(val cases: List<Case>)

    @Serializable private class Case(val case: String, val name: String, val possessive: String)

    private val shared = PossessiveTest::class.java.getResource("/possessive.json")!!.readText()

    @Test
    fun everySharedCaseHasItsPossessive() {
        val cases = Json.decodeFromString<Cases>(shared).cases
        assertTrue("the shared cases are empty", cases.isNotEmpty())
        assertEquals(
            "these cases form another possessive",
            emptyList<String>(),
            cases
                .filter { possessive(it.name) != it.possessive }
                .map { "${it.case}: ${possessive(it.name)}" },
        )
    }

    /**
     * A possessive formed by hand: an interpolation, a format argument or the start of a literal,
     * then an apostrophe however written, then `s` ending the word.
     */
    private val handmade =
        Regex("""(\$\w+|\}|%(\d+\$)?s|")(’|'|\\'|\\u2019|&apos;|&#8217;|&#x2019;)s\b""")

    @Test
    fun everyPossessiveOfANameIsFormedHere() {
        val files =
            File(Spec.root, "app/src/main")
                .walk()
                .filter { it.extension == "kt" || it.extension == "xml" }
                .toList()
        assertTrue("the scan found too few files to trust", files.size > 100)
        assertEquals(
            "form these with possessive()",
            emptyList<String>(),
            files
                .filter { it.name != "Possessive.kt" }
                .flatMap { file ->
                    file.readLines().mapIndexedNotNull { i, line ->
                        "${file.name}:${i + 1}".takeIf { handmade.containsMatchIn(line) }
                    }
                },
        )
    }

    /** Run by scripts/downloads-e2e.sh, which names the server's fixtures. */
    @Test
    fun theSharedCasesAreTheServers() {
        val fixtures = System.getenv("RABBIT_EARS_FIXTURES")
        assumeTrue("needs scripts/downloads-e2e.sh", fixtures != null)
        val servers = File(fixtures, "possessive.json")
        assumeTrue("the server at openapi.yaml's version has no possessive cases", servers.exists())
        assertEquals("run scripts/replica-schema.sh", servers.readText(), shared)
    }
}
