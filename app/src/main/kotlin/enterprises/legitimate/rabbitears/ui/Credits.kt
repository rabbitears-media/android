package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.CreditSource
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.OpenSource
import enterprises.legitimate.rabbitears.kit.OpenSourcePackage
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.CancellationException

/** Settings' Credits: the services the server uses, then the open-source packages the app ships. */
@Composable
fun CreditsPage() {
    val nav = LocalNav.current
    val resources = LocalResources.current
    var error by remember { mutableStateOf<String?>(null) }
    // Offline the server cannot say; the packages are the app's own.
    val sources by
        produceState(emptyList<CreditSource>(), nav.app.offline) {
            if (nav.app.offline) return@produceState
            try {
                value = nav.catalog.api.call { system.getCredits() }.sources
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = AppError.from(e).message
            }
        }
    val packages = remember { OpenSource.read { resources.openRawResource(R.raw.aboutlibraries) } }
    Page("Credits", error, aside = { CreditsAside() }) { CreditsLists(sources, packages) }
}

/** A section with no rows is left out. */
@Composable
internal fun ColumnScope.CreditsLists(
    sources: List<CreditSource>,
    packages: List<OpenSourcePackage>,
) {
    val nav = LocalNav.current
    val uri = LocalUriHandler.current
    val tv = LocalTv.current
    if (sources.isNotEmpty()) {
        Heading("Data and services")
        GroupCard {
            sources.forEachIndexed { i, source ->
                LinkRow(
                    source.name,
                    source.notice,
                    {
                        // A television has no browser to open it in, so shows where it lives.
                        if (tv) Text(host(source.url), color = rowDetail(Palette.dim))
                        else
                            Icon(
                                painterResource(R.drawable.ic_lucide_external_link),
                                "Opens in the browser",
                                Modifier.size(16.dp),
                                tint = rowDetail(Palette.dim),
                            )
                    },
                    divider = i < sources.lastIndex,
                ) {
                    if (!tv) runCatching { uri.openUri(source.url) }
                }
            }
        }
    }
    if (packages.isNotEmpty()) {
        Heading("Open-source software")
        GroupCard {
            packages.forEachIndexed { i, library ->
                LinkRow(
                    library.name,
                    null,
                    {
                        Text(library.license, color = rowDetail(Palette.dim))
                        Chevron()
                    },
                    divider = i < packages.lastIndex,
                ) {
                    nav.open(Route.License(library))
                }
            }
        }
    }
}

/** The host of [url], which is what a television shows in place of a link. */
internal fun host(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: url

/** One package: its version and license, and the license's full text. */
@Composable
fun LicensePage(library: OpenSourcePackage) {
    Page(library.name, null, aside = { CreditsAside() }) { LicenseBody(library) }
}

/** Credits' glyph, beside its pages on a television. */
@Composable private fun CreditsAside() = GlyphAside(FooterRow.Credits.icon)

@Composable
internal fun ColumnScope.LicenseBody(library: OpenSourcePackage) {
    val tv = LocalTv.current
    Text(
        listOfNotNull(
                "Version ${library.version}".takeIf { library.version.isNotEmpty() },
                library.license,
            )
            .joinToString(" · "),
        color = Palette.dim,
    )
    Column(
        Modifier.fillMaxWidth()
            .background(Palette.raised, RoundedCornerShape(14.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // A remote scrolls a page by moving focus down it, so a television's paragraphs take it.
        library.text.split("\n\n").forEach {
            Text(
                it,
                if (tv) Modifier.focusable() else Modifier,
                color = Palette.secondary,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}
