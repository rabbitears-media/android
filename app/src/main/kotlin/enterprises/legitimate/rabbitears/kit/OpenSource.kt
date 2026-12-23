package enterprises.legitimate.rabbitears.kit

import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A third-party package the app ships, as the build's license list names it. */
data class OpenSourcePackage(
    val name: String,
    val version: String,
    /** The SPDX identifier, or the license's name where it has none. */
    val license: String,
    val text: String,
)

/** The open-source packages Credits lists, from the license list the build writes. */
object OpenSource {
    @Serializable
    private class Listing(
        val libraries: List<Library> = emptyList(),
        val licenses: Map<String, License> = emptyMap(),
    )

    @Serializable
    private class Library(
        val name: String,
        val artifactVersion: String? = null,
        val licenses: List<String> = emptyList(),
    )

    @Serializable
    private class License(
        val name: String,
        val spdxId: String? = null,
        val url: String? = null,
        val content: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The list in [open]'s AboutLibraries JSON, by name ignoring case. A license the list has no
     * text for, as the Android SDK's has none, shows its name and address in its place.
     */
    fun read(open: () -> InputStream): List<OpenSourcePackage> {
        val listing = open().use { json.decodeFromString<Listing>(it.readBytes().decodeToString()) }
        return listing.libraries
            .map { library ->
                val licenses = library.licenses.map { it to listing.licenses[it] }
                OpenSourcePackage(
                    library.name,
                    library.artifactVersion.orEmpty(),
                    licenses.joinToString(", ") { (id, license) ->
                        license?.spdxId ?: license?.name ?: id
                    },
                    licenses.joinToString("\n\n") { (id, license) ->
                        license?.content
                            ?: listOfNotNull(license?.name ?: id, license?.url).joinToString("\n")
                    },
                )
            }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }
}
