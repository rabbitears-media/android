package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.GoTo
import enterprises.legitimate.rabbitears.kit.MenuId
import enterprises.legitimate.rabbitears.kit.Selection
import enterprises.legitimate.rabbitears.kit.Subject
import enterprises.legitimate.rabbitears.kit.WatchStep
import enterprises.legitimate.rabbitears.kit.resumeProgress
import enterprises.legitimate.rabbitears.kit.step
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A movie, show, season, episode, video, album, artist or song that a tile or row stands for. */
sealed interface Held {
    val id: String

    /** [local] is an action only this row has, which follows the shared ones. */
    class Title(
        val item: Item,
        val local: (@Composable (close: () -> Unit) -> Unit)? = null,
    ) : Held {
        override val id
            get() = item.id
    }

    /** [changed] runs after a write to the video's watched state, for a list that shows it. */
    class Video(val video: YouTubeVideo, val changed: () -> Unit = {}) : Held {
        override val id
            get() = video.id
    }

    /** A song, whose menu stars, downloads and adds it; a tap plays it. */
    class Song(val song: MusicSong) : Held {
        override val id
            get() = song.id
    }

    /** An album, whose menu plays, shuffles and stars it. */
    class Album(val album: MusicAlbum) : Held {
        override val id
            get() = album.id
    }

    /** An artist, whose menu only stars them. */
    class Artist(override val id: String, val name: String) : Held
}

/**
 * [read] of the catalog as it now is, read once for this title: only a tile whose own answer
 * changes recomposes when the catalog does.
 */
@Composable
private fun <T> Held.Title.inCatalog(read: (Catalog) -> T): T {
    val model = LocalNav.current.catalog
    val latest by rememberUpdatedState(read)
    return remember(model) { derivedStateOf { latest(model.catalog) } }.value
}

/** The watch step its tile or row marks; null for what is not watched. */
@Composable
fun Held.step(): WatchStep? =
    when (this) {
        is Held.Title -> inCatalog { it.step(it.item(id) ?: item) }
        is Held.Video -> video.step()
        is Held.Song,
        is Held.Album,
        is Held.Artist -> null
    }

/** The watched fraction its tile or row shows, as its menu's Play would resume. */
@Composable
fun Held.progress(): Double? =
    when (this) {
        is Held.Title -> inCatalog { it.resumeProgress(it.item(id) ?: item) }
        is Held.Video -> video.resumeProgress()
        is Held.Song,
        is Held.Album,
        is Held.Artist -> null
    }

/** Whether a Play here plays its item alone, with nothing after it: true in Search's results. */
val LocalPlaysAlone = compositionLocalOf { false }

/** [content] whose Play plays each item alone. */
@Composable
fun PlaysAlone(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalPlaysAlone provides true, content = content)

/** Its menu's Play or Resume; null for what cannot play now. */
@Composable
fun Held.play(): (() -> Unit)? {
    val nav = LocalNav.current
    val alone = LocalPlaysAlone.current
    return when (this) {
        is Held.Title ->
            inCatalog { it.start(it.item(id) ?: item) }
                ?.takeIf { nav.canPlay(it.itemId) }
                ?.let {
                    { nav.play(it.itemId, it.positionMs, editionId = it.editionId, alone = alone) }
                }
        is Held.Video ->
            video
                .takeIf { nav.canPlay(it.id) }
                ?.let { { nav.play(it.id, it.positionMs, title = it.title, alone = alone) } }
        is Held.Song -> if (nav.canPlay(id)) ({ playSong(nav, song) }) else null
        is Held.Album -> if (nav.canPlay(id)) ({ playAlbum(nav, album, false) }) else null
        is Held.Artist -> if (nav.canPlay(id)) ({ playArtist(nav, id, name) }) else null
    }
}

/**
 * A tile or row's long press opens the menu of what [held] offers, anchored to it: Select where the
 * screen has a [selection], Play or Resume, Mark as watched and Favorite, then the More of its
 * page. [content] takes the gesture to put on its root; [open] is its tap. [details], for a tile
 * whose tap plays, adds Go to details. On a television the gesture lifts it when focused, as a list
 * [row] or a tile, a long press of the remote's center opens the menu, and the one that opened a
 * screen takes focus again as Back shows its tab. The remote's Play key runs [playKey], else its
 * menu's Play or Resume, whatever its tap does.
 */
@Composable
fun Hold(
    held: Held,
    selection: Selection?,
    open: () -> Unit,
    modifier: Modifier = Modifier,
    details: (() -> Unit)? = null,
    openLabel: String? = null,
    row: Boolean = false,
    playKey: (() -> Unit)? = null,
    content: @Composable (gesture: Modifier) -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    // The menu is built from the first long press on, then kept: its dialogs outlive its closing.
    var engaged by remember { mutableStateOf(false) }
    val close = { shown = false }
    val tv = LocalTv.current
    val opener = rememberTvOpener()
    var focused by remember { mutableStateOf(false) }
    val opens = opener?.opening(open) ?: open
    val plays = if (tv) (playKey ?: held.play())?.let { opener?.opening(it) ?: it } else null
    val gesture =
        if (!tv) Modifier
        else
            Modifier.tvOpener(opener)
                .then(if (plays != null) Modifier.tvPlayKey(plays) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .tvLift(true, row)
    Box(modifier) {
        LitContent(row && focused) {
            content(
                gesture.pick(
                    selection,
                    held.id,
                    {
                        shown = true
                        engaged = true
                    },
                    openLabel,
                    opens,
                ),
            )
        }
        if (engaged)
            when (held) {
                is Held.Title -> TitleHold(held, selection, shown, close, details)
                is Held.Video -> VideoHold(held, selection, shown, close, details)
                is Held.Song -> SongHold(held, selection, shown, close)
                is Held.Album -> AlbumHold(held, selection, shown, close)
                is Held.Artist -> ArtistHold(held, selection, shown, close)
            }
    }
}

@Composable
private fun TitleHold(
    held: Held.Title,
    selection: Selection?,
    shown: Boolean,
    close: () -> Unit,
    details: (() -> Unit)?,
) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val c = nav.catalog.catalog
    val item = c.item(held.id) ?: held.item
    val subject = Subject.of(item.kind) ?: return
    val start = c.start(item)
    val play = held.play()
    val spec = itemMenu(item, extras = held.local?.let { local -> { dismiss -> local(dismiss) } })
    SubjectMenu(shown, close, spec) { dismiss ->
        HoldTop(
            subject,
            resuming = (start?.positionMs ?: 0) > 0,
            watched = c.step(item).watched,
            starred = item.id in nav.favorites,
            close = dismiss,
            play = play ?: {},
            mark = { scope.launch { nav.catalog.setWatched(it, item) } },
            star = starToggle(nav, scope, item.id),
            select = beginSelect(selection, held.id),
            enabled = play != null,
        )
        DetailsEntry(details, dismiss)
    }
}

@Composable
private fun VideoHold(
    held: Held.Video,
    selection: Selection?,
    shown: Boolean,
    close: () -> Unit,
    details: (() -> Unit)?,
) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val video = held.video
    val play = held.play()
    val spec = videoMenu(video, held.changed)
    SubjectMenu(shown, close, spec) { dismiss ->
        HoldTop(
            Subject.Video,
            resuming = video.positionMs > 0,
            watched = video.watched,
            starred = video.id in nav.favorites,
            close = dismiss,
            play = play ?: {},
            mark = { scope.launch { if (nav.youtube.setWatched(video, it)) held.changed() } },
            star = starToggle(nav, scope, video.id),
            select = beginSelect(selection, held.id),
            enabled = play != null,
        )
        DetailsEntry(details, dismiss)
    }
}

private fun starToggle(nav: Navigator, scope: CoroutineScope, id: String): (Boolean) -> Unit = {
    scope.launch { nav.favorites.set(id, it) }
}

private fun beginSelect(selection: Selection?, id: String): (() -> Unit)? = selection?.let { s ->
    { s.begin(id) }
}

@Composable
private fun DetailsEntry(details: (() -> Unit)?, dismiss: () -> Unit) {
    details?.let {
        MenuAction("Go to details") {
            dismiss()
            it()
        }
    }
}

@Composable
private fun MusicHold(
    held: Held,
    subject: Subject,
    spec: MenuSpec,
    selection: Selection?,
    shown: Boolean,
    close: () -> Unit,
) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val play = held.play()
    SubjectMenu(shown, close, spec) { dismiss ->
        HoldTop(
            subject,
            resuming = false,
            watched = false,
            starred = held.id in nav.favorites,
            close = dismiss,
            play = play ?: {},
            mark = {},
            star = starToggle(nav, scope, held.id),
            select = beginSelect(selection, held.id),
            enabled = play != null,
        )
    }
}

@Composable
private fun SongHold(held: Held.Song, selection: Selection?, shown: Boolean, close: () -> Unit) =
    MusicHold(held, Subject.Song, songMenu(held.song), selection, shown, close)

@Composable
private fun AlbumHold(held: Held.Album, selection: Selection?, shown: Boolean, close: () -> Unit) {
    val album = held.album
    val spec =
        musicMenu(
            Subject.Album,
            album.id,
            album.title,
            listOf(GoTo(MenuId.GoToArtist, album.artistId)),
        )
    MusicHold(held, Subject.Album, spec, selection, shown, close)
}

@Composable
private fun ArtistHold(
    held: Held.Artist,
    selection: Selection?,
    shown: Boolean,
    close: () -> Unit,
) =
    MusicHold(
        held,
        Subject.Artist,
        musicMenu(Subject.Artist, held.id, held.name),
        selection,
        shown,
        close,
    )

/** Plays one song, on the music player's scope: a start outlives this screen. */
internal fun playSong(nav: Navigator, song: MusicSong) {
    val music = nav.music ?: return
    music.scope.launch { music.play(listOf(song), source = song.albumTitle) }
}

internal fun playAlbum(nav: Navigator, album: MusicAlbum, shuffled: Boolean) {
    val music = nav.music ?: return
    music.scope.launch {
        val songs = nav.musicLibrary.album(album.id)?.songs ?: return@launch
        music.play(songs, source = album.title, shuffled = shuffled)
    }
}

internal fun playArtist(nav: Navigator, id: String, name: String, shuffled: Boolean = false) {
    val music = nav.music ?: return
    music.scope.launch {
        music.play(nav.musicLibrary.songsBy(id), source = name, shuffled = shuffled)
    }
}
