package enterprises.legitimate.rabbitears.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.SystemCapabilities
import enterprises.legitimate.rabbitears.kit.Chapters
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.PlayerClock
import enterprises.legitimate.rabbitears.kit.PlayerModel
import enterprises.legitimate.rabbitears.kit.QualityChoice
import enterprises.legitimate.rabbitears.kit.RemoteScrub
import enterprises.legitimate.rabbitears.ui.theme.Palette
import enterprises.legitimate.rabbitears.ui.theme.PanelShape
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Where the TV player's focus is: [Modal] is the Up next card or the leave dialog, [Skip] the Skip
 * Intro or Skip Credits control.
 */
enum class TvFocus {
    Surface,
    Skip,
    Buttons,
    Popup,
    Strip,
    Modal,
}

/** What a key down does in the TV player; [Pass] leaves it to the focused control. */
sealed interface TvKey {
    data class Scrub(val direction: RemoteScrub.Direction, val media: Boolean) : TvKey

    /** Seeks to the scrub target, then plays unless [paused]. */
    data class Confirm(val paused: Boolean = false) : TvKey

    data object Toggle : TvKey

    data class SetPlaying(val playing: Boolean) : TvKey

    /** Focuses the button row. */
    data object Buttons : TvKey

    /** Focuses the Skip control. */
    data object Skip : TvKey

    /** Opens the chapter strip. */
    data object Strip : TvKey

    /** Focuses the surface. */
    data object Surface : TvKey

    data object CloseStrip : TvKey

    /** Only shows the controls, which every key does. */
    data object Show : TvKey

    data object Pass : TvKey

    companion object {
        /**
         * A [station] neither pauses nor seeks: those keys only show its controls. While a Skip
         * control shows, [skip], Up from the surface reaches it before the buttons; it never takes
         * focus itself.
         */
        fun of(
            key: RemoteKey,
            at: TvFocus,
            shown: Boolean,
            scrubbing: Boolean,
            chapters: Boolean,
            station: Boolean,
            skip: Boolean = false,
        ): TvKey {
            val action = video(key, at, shown, scrubbing, chapters, skip && !station)
            val playback =
                action is Scrub || action is Confirm || action is SetPlaying || action == Toggle
            return if (station && (playback || action == Strip)) Show else action
        }

        private fun video(
            key: RemoteKey,
            at: TvFocus,
            shown: Boolean,
            scrubbing: Boolean,
            chapters: Boolean,
            skip: Boolean,
        ): TvKey {
            val play = if (scrubbing) Confirm() else Toggle
            if (at == TvFocus.Modal) return Pass
            when (key) {
                RemoteKey.PlayPause -> return play
                RemoteKey.Play -> return if (scrubbing) Confirm() else SetPlaying(true)
                RemoteKey.Pause ->
                    return if (scrubbing) Confirm(paused = true) else SetPlaying(false)
                else -> Unit
            }
            val media =
                when (key) {
                    RemoteKey.Rewind -> Scrub(RemoteScrub.Direction.Back, true)
                    RemoteKey.FastForward -> Scrub(RemoteScrub.Direction.Forward, true)
                    else -> null
                }
            return when (at) {
                TvFocus.Surface ->
                    when (key) {
                        RemoteKey.Left -> Scrub(RemoteScrub.Direction.Back, false)
                        RemoteKey.Right -> Scrub(RemoteScrub.Direction.Forward, false)
                        RemoteKey.Select -> play
                        RemoteKey.Up ->
                            when {
                                !shown || scrubbing -> Show
                                skip -> Skip
                                else -> Buttons
                            }
                        RemoteKey.Down -> if (shown && chapters) Strip else Show
                        else -> media ?: Pass
                    }
                TvFocus.Skip ->
                    when (key) {
                        RemoteKey.Up -> if (shown) Buttons else Show
                        RemoteKey.Down -> Surface
                        RemoteKey.Left,
                        RemoteKey.Right -> Show
                        else -> media ?: Pass
                    }
                TvFocus.Buttons -> if (key == RemoteKey.Down) Surface else media ?: Pass
                TvFocus.Strip -> if (key == RemoteKey.Up) CloseStrip else Pass
                TvFocus.Popup,
                TvFocus.Modal -> Pass
            }
        }
    }
}

/** What Back does in the TV player: the topmost thing first, leaving the player last. */
enum class TvPlayerBack {
    KeepWatching,
    CancelUpNext,
    ClosePopup,
    CloseStrip,
    CancelScrub,
    Surface,
    Exit;

    companion object {
        fun of(
            leaving: Boolean,
            upNext: Boolean,
            popup: Boolean,
            strip: Boolean,
            scrubbing: Boolean,
            onSurface: Boolean,
        ): TvPlayerBack =
            when {
                leaving -> KeepWatching
                upNext -> CancelUpNext
                popup -> ClosePopup
                strip -> CloseStrip
                scrubbing -> CancelScrub
                !onSurface -> Surface
                else -> Exit
            }
    }
}

/** A label over the scrub target; [stage] draws as that many of four dots. */
data class ScrubBadge(val text: String, val amber: Boolean = false, val stage: Int? = null)

/**
 * While scanning, its speed and the total moved; while presses grow, the total in amber and what
 * the next quick press moves.
 */
fun scrubBadges(scanning: RemoteScrub.Stage?, nextStep: Int?, movedSeconds: Int): List<ScrubBadge> {
    val total = ScrubBadge(RemoteScrub.total(movedSeconds))
    return when {
        scanning != null ->
            listOf(ScrubBadge(scanning.speed, amber = true, stage = scanning.number), total)
        nextStep != null ->
            listOf(
                ScrubBadge(total.text, amber = true),
                ScrubBadge("next click " + RemoteScrub.amount(nextStep)),
            )
        else -> listOf(total)
    }
}

private fun uptime() = SystemClock.uptimeMillis()

/**
 * The TV player's controls and remote, after the Apple TV app's: focus rests on an invisible
 * surface standing for the seek bar, which Left and Right scrub; Up reaches the buttons and Down
 * the chapters. Every key shows the controls. [clock] holds the position playing and [scrubbing]
 * the pending one; [seek] and [setPlaying] are the screen's, which a Watch Together goes through.
 */
@Composable
internal fun TvVideoControls(
    fade: Float,
    shown: Boolean,
    poke: () -> Unit,
    model: PlayerModel,
    capabilities: SystemCapabilities,
    title: String,
    subtitle: String?,
    sync: String?,
    playing: Boolean,
    clock: PlayerClock,
    scrubbing: Long?,
    onScrub: (Long?) -> Unit,
    sheet: Sheet?,
    onSheet: (Sheet?) -> Unit,
    skipBack: Int,
    skipForward: Int,
    next: String?,
    onNext: () -> Unit,
    seek: (Long) -> Unit,
    setPlaying: (Boolean) -> Unit,
    exit: () -> Unit,
    upNext: (@Composable () -> Unit)?,
    cancelUpNext: () -> Unit,
    leaving: String?,
    keepWatching: () -> Unit,
    leave: () -> Unit,
    endForAll: () -> Unit,
    /** The Skip control's label while one shows, Skip Intro or Skip Credits. */
    skip: String? = null,
    onSkip: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val focus = remember { TvPlayerFocus() }
    val remote = remember(skipBack, skipForward) { RemoteScrub(skipBack, skipForward) }
    var ticker by remember { mutableStateOf<Job?>(null) }
    // Read by the badges, which change with time as well as with the target: kept current while
    // they can, and once more after, and started again by a press.
    var time by remember { mutableLongStateOf(uptime()) }
    var presses by remember { mutableIntStateOf(0) }
    if (scrubbing != null)
        LaunchedEffect(presses) {
            time = uptime()
            while (remote.changing(time)) {
                delay(RemoteScrub.SCAN_INTERVAL_MS)
                time = uptime()
            }
        }
    val modal = leaving != null || upNext != null
    val strip = sheet == Sheet.Chapters
    val popup = sheet != null && !strip
    focus.Settle(modal, shown, onSheet)

    fun stopScan() {
        ticker?.cancel()
        time = uptime()
    }
    fun press(direction: RemoteScrub.Direction, media: Boolean) {
        if (clock.duration <= 0) return
        if (remote.target == null) setPlaying(false)
        onScrub(remote.press(direction, uptime(), clock.now, clock.duration, media, playing))
        presses++
        focus.surface.requestFocus()
        ticker?.cancel()
        ticker = scope.launch {
            delay(RemoteScrub.HOLD_DELAY_MS)
            while (true) {
                onScrub(remote.scan(uptime()) ?: break)
                delay(RemoteScrub.SCAN_INTERVAL_MS)
            }
        }
    }
    fun playFrom(to: Long, paused: Boolean = false) {
        stopScan()
        remote.cancel()
        seek(to)
        setPlaying(!paused)
        if (strip) {
            onSheet(null)
            focus.surface.requestFocus()
        }
    }
    fun confirm(paused: Boolean) {
        remote.confirm()?.let { playFrom(it, paused) }
    }
    val chapters = model.chapters.list.isNotEmpty()
    val at =
        when {
            modal -> TvFocus.Modal
            strip -> TvFocus.Strip
            popup -> TvFocus.Popup
            focus.onSurface -> TvFocus.Surface
            focus.onSkip -> TvFocus.Skip
            else -> TvFocus.Buttons
        }
    // The Skip control going while it holds focus gives focus back to the surface.
    LaunchedEffect(skip == null) {
        if (skip == null && focus.onSkip) {
            focus.onSkip = false
            focus.surface.requestFocus()
        }
    }
    val keys = { event: KeyEvent ->
        val native = event.nativeKeyEvent
        val key = RemoteKey.of(native.keyCode)
        // Buttons and strip exist only once the controls are drawn.
        val visible = shown && fade > 0f
        val action =
            TvKey.of(
                key,
                at,
                visible,
                scrubbing != null,
                chapters,
                station = false,
                skip = skip != null,
            )
        if (event.type == KeyEventType.KeyDown) {
            poke()
            when (action) {
                is TvKey.Scrub -> if (native.repeatCount == 0) press(action.direction, action.media)
                is TvKey.Confirm -> confirm(action.paused)
                TvKey.Toggle -> setPlaying(!playing)
                is TvKey.SetPlaying -> setPlaying(action.playing)
                TvKey.Buttons -> {
                    focus.onSkip = false
                    focus.first(model.pill != null).requestFocus()
                }
                TvKey.Skip -> focus.skip.requestFocus()
                TvKey.Strip -> onSheet(Sheet.Chapters)
                TvKey.Surface -> focus.surface.requestFocus()
                TvKey.CloseStrip -> {
                    onSheet(null)
                    focus.surface.requestFocus()
                }
                TvKey.Show,
                TvKey.Pass -> Unit
            }
        } else if (key in SCRUB_KEYS) {
            remote.release()
            stopScan()
        }
        action != TvKey.Pass
    }
    BackHandler {
        when (
            TvPlayerBack.of(
                leaving != null,
                upNext != null,
                popup,
                strip,
                scrubbing != null,
                focus.onSurface,
            )
        ) {
            TvPlayerBack.KeepWatching -> keepWatching()
            TvPlayerBack.CancelUpNext -> cancelUpNext()
            TvPlayerBack.ClosePopup -> focus.closePopup(sheet, onSheet)
            TvPlayerBack.CloseStrip -> {
                onSheet(null)
                focus.surface.requestFocus()
            }
            TvPlayerBack.CancelScrub -> {
                stopScan()
                remote.cancel()
                onScrub(null)
                setPlaying(remote.playingBefore)
            }
            TvPlayerBack.Surface -> focus.surface.requestFocus()
            TvPlayerBack.Exit -> exit()
        }
        poke()
    }

    Box(Modifier.fillMaxSize().onPreviewKeyEvent(keys)) {
        focus.Surface(modal)
        if (fade > 0f) {
            TvFrame(fade, strip) {
                if (popup) TvPopup(sheet, model, capabilities) { focus.closePopup(sheet, onSheet) }
                // Read only by what draws time, so the frame does not run again as it passes.
                val position = { scrubbing ?: clock.now }
                val duration = { clock.duration }
                Row(verticalAlignment = Alignment.Bottom) {
                    TvHeading(
                        title,
                        {
                            if (strip) emptyList()
                            else
                                listOfNotNull(
                                    subtitle,
                                    if (chapters) model.chapter(position()) else null,
                                )
                        },
                        Modifier.weight(1f),
                    ) {
                        sync?.let {
                            Text(
                                it,
                                color = Palette.ok,
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        if (!playing || scrubbing != null) TvTag("Paused")
                    }
                    if (scrubbing == null && !strip && !modal)
                        TvButtons(model, focus, onSheet, live = false) {
                            next?.let {
                                TvPlayerButton(onNext) {
                                    Icon(
                                        painterResource(R.drawable.ic_lucide_skip_forward_filled),
                                        null,
                                    )
                                    Text(it)
                                }
                            }
                        }
                }
                TvTrack(
                    model.chapters,
                    position,
                    duration,
                    Modifier.padding(top = 13.dp),
                ) { width ->
                    if (scrubbing != null)
                        TvScrubbing(
                            model,
                            scrubbing,
                            clock.now,
                            clock.duration,
                            width,
                            scrubBadges(
                                remote.scanning(time),
                                remote.nextStep(time),
                                ((scrubbing - clock.now) / 1000).toInt(),
                            ),
                        )
                }
                TvTimeRow(
                    position,
                    duration,
                    when {
                        scrubbing == null -> null
                        remote.scanning(time) != null -> "Release to stop"
                        else -> "Select to play from here · Back to return"
                    },
                )
                if (strip) TvChapterStrip(model, position, { clock.now }, ::playFrom)
            }
        }
        skip?.let {
            TvPlayerButton(
                onSkip,
                Modifier.align(Alignment.BottomEnd)
                    .padding(Tv.safeArea)
                    // Above the buttons and the seek bar while the controls show.
                    .padding(bottom = if (fade > 0f) 150.dp else 0.dp)
                    .focusRequester(focus.skip)
                    .onFocusChanged { if (it.isFocused) focus.onSkip = true },
            ) {
                Text(it)
            }
        }
        if (upNext != null) upNext()
        leaving?.let { TvLeaveDialog(it, keepWatching, leave, endForAll) }
    }
}

/**
 * A station's controls on a TV: nothing pauses, seeks or skips, so every key only shows them, with
 * Pause dimmed, and Up reaches the quality and subtitle buttons.
 */
@Composable
internal fun TvStationControls(
    fade: Float,
    shown: Boolean,
    poke: () -> Unit,
    model: PlayerModel,
    capabilities: SystemCapabilities,
    name: String,
    line: String?,
    live: Boolean,
    clock: PlayerClock,
    length: Long,
    sheet: Sheet?,
    onSheet: (Sheet?) -> Unit,
    exit: () -> Unit,
) {
    val focus = remember { TvPlayerFocus() }
    focus.Settle(modal = false, shown, onSheet)
    val popup = sheet != null
    val buttons = model.pill != null || !live
    val at =
        when {
            popup -> TvFocus.Popup
            focus.onSurface -> TvFocus.Surface
            else -> TvFocus.Buttons
        }
    val keys = { event: KeyEvent ->
        val key = RemoteKey.of(event.nativeKeyEvent.keyCode)
        val action = TvKey.of(key, at, shown && fade > 0f, false, false, station = true)
        if (event.type == KeyEventType.KeyDown) {
            poke()
            when (action) {
                TvKey.Buttons -> if (buttons) focus.first(model.pill != null).requestFocus()
                TvKey.Surface -> focus.surface.requestFocus()
                else -> Unit
            }
        }
        action != TvKey.Pass
    }
    BackHandler {
        when (TvPlayerBack.of(false, false, popup, false, false, focus.onSurface)) {
            TvPlayerBack.ClosePopup -> focus.closePopup(sheet, onSheet)
            TvPlayerBack.Surface -> focus.surface.requestFocus()
            else -> exit()
        }
        poke()
    }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent(keys)) {
        focus.Surface(modal = false)
        if (fade > 0f)
            TvFrame(fade, strip = false) {
                if (popup) TvPopup(sheet, model, capabilities) { focus.closePopup(sheet, onSheet) }
                Row(verticalAlignment = Alignment.Bottom) {
                    TvHeading(name, { listOfNotNull(line) }, Modifier.weight(1f)) {}
                    TvStationPause()
                    if (buttons) TvButtons(model, focus, onSheet, live) {}
                }
                TvTrack(
                    Chapters(emptyList()),
                    { clock.now },
                    { length },
                    Modifier.padding(top = 13.dp),
                    knob = false,
                )
                TvTimeRow({ clock.now }, { length }, null)
            }
    }
}

private val SCRUB_KEYS =
    setOf(RemoteKey.Left, RemoteKey.Right, RemoteKey.Rewind, RemoteKey.FastForward)

/** The surface and the buttons a popup returns focus to. */
private class TvPlayerFocus {
    val surface = FocusRequester()
    val pill = FocusRequester()
    val subtitles = FocusRequester()
    val skip = FocusRequester()
    var onSurface by mutableStateOf(false)

    /**
     * Whether the Skip control holds focus: set as it takes focus, cleared as anything else does.
     */
    var onSkip by mutableStateOf(false)

    fun first(pill: Boolean) = if (pill) this.pill else subtitles

    fun closePopup(sheet: Sheet?, onSheet: (Sheet?) -> Unit) {
        val opener = if (sheet == Sheet.Quality) pill else subtitles
        // The button is still there beneath the popup.
        opener.requestFocus()
        onSheet(null)
    }

    /**
     * The surface holds focus from the start, once a [modal] card goes, and whenever the controls
     * hide or show, which they do only with focus there; a modal card closes what is open beneath
     * it.
     */
    @Composable
    fun Settle(modal: Boolean, shown: Boolean, onSheet: (Sheet?) -> Unit) {
        LaunchedEffect(modal, shown) { if (modal) onSheet(null) else surface.requestFocus() }
    }

    /** Invisible and full-screen; it gives focus up to a modal card's buttons. */
    @Composable
    fun Surface(modal: Boolean) {
        Box(
            Modifier.fillMaxSize()
                .focusRequester(surface)
                .onFocusChanged {
                    onSurface = it.isFocused
                    if (it.isFocused) onSkip = false
                }
                .focusProperties { canFocus = !modal }
                .focusable()
                .semantics { contentDescription = "Player" },
        )
    }
}

@Composable
private fun TvFrame(fade: Float, strip: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Box(
        Modifier.fillMaxSize()
            .alpha(fade)
            .background(
                Brush.verticalGradient(
                    *(if (strip)
                        arrayOf(0.15f to Color.Transparent, 0.65f to Color.Black.copy(0.9f))
                    else arrayOf(0.45f to Color.Transparent, 1f to Color.Black.copy(0.85f))),
                ),
            ),
    ) {
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(Tv.safeArea),
            content = content,
        )
    }
}

@Composable
private fun TvHeading(
    title: String,
    lines: () -> List<String>,
    modifier: Modifier,
    tags: @Composable RowScope.() -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                title,
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.headlineLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            tags()
        }
        lines().forEach {
            Text(
                it,
                color = Palette.secondary,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TvTag(text: String) {
    Text(
        text,
        Modifier.background(Palette.tag, RoundedCornerShape(3.dp)).padding(horizontal = 5.dp),
        style = MaterialTheme.typography.labelSmall,
    )
}

/** The quality pill and Subtitles, then the [extra] buttons; Down from them is the surface's. */
@Composable
private fun TvButtons(
    model: PlayerModel,
    focus: TvPlayerFocus,
    onSheet: (Sheet?) -> Unit,
    live: Boolean,
    extra: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier.padding(start = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        model.pill?.let { pill ->
            TvPlayerButton(
                { onSheet(Sheet.Quality) },
                Modifier.focusRequester(focus.pill).semantics {
                    contentDescription = "Playback quality"
                },
            ) {
                if (model.adjusting) Text("Adjusting…")
                else {
                    pill.tags.forEach {
                        Text(
                            it,
                            Modifier.background(
                                    LocalContentColor.current.copy(alpha = 0.18f),
                                    RoundedCornerShape(3.dp),
                                )
                                .padding(horizontal = 5.dp),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (pill.label.isNotEmpty()) Text(pill.label)
                    if (pill.rate.isNotEmpty())
                        Text(
                            pill.rate,
                            color = LocalContentColor.current.copy(alpha = 0.65f),
                            fontWeight = FontWeight.Normal,
                        )
                }
            }
        }
        if (!live)
            TvPlayerButton({ onSheet(Sheet.Subtitles) }, Modifier.focusRequester(focus.subtitles)) {
                Icon(painterResource(R.drawable.ic_lucide_captions), null)
                Text("Subtitles")
            }
        extra()
    }
}

/** A station's Pause, shown dimmed: a station plays on whatever a remote presses. */
@Composable
internal fun TvStationPause() =
    TvPlayerButton({}, Modifier.padding(start = 20.dp), enabled = false) {
        Icon(painterResource(R.drawable.ic_lucide_pause_filled), "Pause")
    }

@Composable
private fun TvPlayerButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    TvButton(
        onClick,
        modifier,
        enabled,
        shape = CircleShape,
        scale = Tv.LIFT_SMALL,
        padding = 12.dp,
        height = 32.dp,
    ) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
    }
}

/** The seek bar, its chapter marks and a [knob]; [overlay] sits above the knob. */
@Composable
private fun TvTrack(
    chapters: Chapters,
    position: () -> Long,
    length: () -> Long,
    modifier: Modifier,
    knob: Boolean = true,
    overlay: @Composable (width: Float) -> Unit = {},
) {
    BoxWithConstraints(
        modifier.fillMaxWidth().height(22.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val duration = length()
        val width = constraints.maxWidth.toFloat()
        val fraction = Format.fraction(position(), duration)
        val density = LocalDensity.current
        ProgressBar(fraction, track = Color.White.copy(0.3f), height = 6.dp)
        ChapterMarks(chapters, duration, width, 7.dp)
        if (knob) {
            val x = with(density) { (fraction * width).roundToInt() - 1.5.dp.roundToPx() }
            Box(Modifier.offset { IntOffset(x, 0) }.size(3.dp, 22.dp).background(Color.White))
        }
        overlay(width)
    }
}

/** Over the track while scrubbing: where play was, the badges and the preview frame. */
@Composable
private fun TvScrubbing(
    model: PlayerModel,
    target: Long,
    origin: Long,
    duration: Long,
    width: Float,
    badges: List<ScrubBadge>,
) {
    val density = LocalDensity.current
    val card = 200.dp
    val cardPx = with(density) { card.toPx() }
    if (duration > 0) {
        val x = Format.fraction(origin, duration) * width
        Box(
            Modifier.offset { IntOffset(x.roundToInt() - 1.dp.roundToPx(), 0) }
                .size(2.dp, 14.dp)
                .background(Color.White.copy(0.7f)),
        )
    }
    val at = Format.fraction(target, duration) * width
    val center = cardCenter(at, cardPx, width)
    // Held by its bottom just above the bar, whatever its height.
    Column(
        Modifier.offset { IntOffset((center - cardPx / 2).roundToInt(), 0) }
            .offset(y = (-20).dp)
            .wrapContentHeight(Alignment.Bottom, unbounded = true),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { badges.forEach { Badge(it) } }
        val path = model.previewPath(target)
        if (path != null)
            PreviewCard(path, Format.clock(target / 1000), model.chapter(target), card, Modifier)
    }
}

@Composable
private fun Badge(badge: ScrubBadge) {
    Row(
        Modifier.height(28.dp)
            .background(if (badge.amber) Palette.accent else Palette.tag, CircleShape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val color = if (badge.amber) Palette.ground else Palette.text
        Text(
            badge.text,
            color = color,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
        )
        badge.stage?.let { stage ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                (1..4).forEach {
                    Box(
                        Modifier.size(8.dp)
                            .background(
                                Palette.ground.copy(if (it <= stage) 1f else 0.3f),
                                CircleShape,
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun TvTimeRow(position: () -> Long, length: () -> Long, hint: String?) {
    val now = position()
    val duration = length()
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
            Text(Format.clock(now / 1000))
            Spacer(Modifier.weight(1f))
            hint?.let {
                Text(it, color = Palette.secondary)
                Spacer(Modifier.weight(1f))
            }
            Text("-" + Format.clock((duration - now) / 1000))
        }
    }
}

/** One card a chapter, its picture the preview frame just after its start; focus starts at [at]. */
@Composable
private fun TvChapterStrip(
    model: PlayerModel,
    at: () -> Long,
    playing: () -> Long,
    onPick: (Long) -> Unit,
) {
    val chapters = model.chapters
    val start = remember { Snapshot.withoutReadObservation { chapters.at(at()) }.coerceAtLeast(0) }
    val current by remember { derivedStateOf { chapters.at(playing()) } }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // A frame first, so the card has been placed in the row.
        withFrameNanos {}
        first.requestFocus()
    }
    LazyRow(
        Modifier.padding(top = 12.dp),
        rememberLazyListState(start),
        PaddingValues(vertical = 15.dp, horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        itemsIndexed(chapters.list) { index, chapter ->
            val now = index == current
            val clock = chapters.start(index)
            Column(
                (if (index == start) Modifier.focusRequester(first) else Modifier)
                    .width(160.dp)
                    .focusLift(Tv.LIFT_TILE, TvCorner, fills = false)
                    .clickable { onPick(chapter.startMs) }
                    .semantics { contentDescription = chapters.described(index) },
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Art(
                    model.previewAfter(chapter.startMs),
                    Palette.raised,
                    Modifier.size(160.dp, 90.dp).clip(TvCorner),
                )
                Text(
                    chapters.name(index),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    clock + if (now) " · Playing" else "",
                    color = if (now) Palette.accent else Palette.secondary,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Normal,
                )
            }
        }
    }
}

/** Above the buttons, at the right; focus starts on the row chosen. */
@Composable
private fun ColumnScope.TvPopup(
    sheet: Sheet?,
    model: PlayerModel,
    capabilities: SystemCapabilities,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val chosen = remember { FocusRequester() }
    LaunchedEffect(sheet) { chosen.requestFocus() }
    Column(
        Modifier.align(Alignment.End)
            .weight(1f, fill = false)
            .padding(bottom = 12.dp)
            .width(355.dp)
            .background(Palette.raised, PanelShape)
            .verticalScroll(rememberScrollState())
            .padding(vertical = 6.dp),
    ) {
        when (sheet) {
            Sheet.Quality -> {
                Text(
                    rememberQualityHeading(model, capabilities),
                    Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                    color = Palette.secondary,
                    style = MaterialTheme.typography.bodySmall,
                )
                val options = model.qualityOptions
                val pick =
                    options.indexOfFirst { it.selected && !it.blocked }.takeIf { it >= 0 }
                        ?: options.indexOfFirst { !it.blocked }
                options.forEachIndexed { index, option ->
                    TvMenuRow(
                        option.name,
                        option.detail,
                        option.selected,
                        if (index == pick) chosen else null,
                        option.trailing,
                        option.trailingColor,
                        enabled = !option.blocked,
                    ) {
                        onClose()
                        scope.launch { model.selectQuality(option) }
                    }
                    if (option.choice == QualityChoice.Auto)
                        Box(
                            Modifier.padding(horizontal = 18.dp, vertical = 3.dp)
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(Palette.tonal),
                        )
                }
            }
            Sheet.Subtitles -> {
                val options = model.subtitleOptions
                val pick =
                    options.indexOfFirst { it.choice == model.subtitleChoice }.coerceAtLeast(0)
                options.forEachIndexed { index, option ->
                    TvMenuRow(
                        option.name,
                        option.detail,
                        option.choice == model.subtitleChoice,
                        if (index == pick) chosen else null,
                    ) {
                        onClose()
                        scope.launch { model.selectSubtitles(option.choice) }
                    }
                }
            }
            Sheet.Chapters,
            null -> Unit
        }
    }
}

@Composable
private fun TvMenuRow(
    title: String,
    detail: String?,
    selected: Boolean,
    focus: FocusRequester?,
    trailing: String? = null,
    trailingColor: Color = Palette.secondary,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(9.dp)
    val color = if (focused) Palette.ground else Palette.text
    Row(
        (if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .padding(horizontal = 6.dp)
            .fillMaxWidth()
            .focusLift(Tv.LIFT_ROW, shape)
            .clickable(interaction, null, enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides color) {
            Box(Modifier.size(15.dp)) {
                if (selected) Icon(painterResource(R.drawable.ic_lucide_check), "Selected")
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                detail?.let {
                    Text(it, color = color.copy(0.7f), style = MaterialTheme.typography.bodySmall)
                }
            }
            trailing?.let {
                Text(
                    it,
                    color = if (focused) color else trailingColor,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

/** At the bottom right; focus starts on Play now. */
@Composable
internal fun TvUpNextCard(
    title: String,
    place: String?,
    autoplay: Boolean,
    onAutoplay: (Boolean) -> Unit,
    onPlay: () -> Unit,
    onCancel: () -> Unit,
) {
    val left = rememberUpNextCountdown(autoplay, onPlay)
    val play = remember { FocusRequester() }
    LaunchedEffect(Unit) { play.requestFocus() }
    Box(Modifier.fillMaxSize().padding(Tv.safeArea), Alignment.BottomEnd) {
        Column(
            Modifier.widthIn(max = 550.dp).background(Palette.raised, PanelShape).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Up next: $title", style = MaterialTheme.typography.titleLarge, maxLines = 2)
            place?.let {
                Text(
                    it,
                    color = Palette.secondary,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (autoplay)
                Text(
                    "Plays in ${left}s",
                    color = Palette.secondary,
                    style = MaterialTheme.typography.bodyLarge,
                )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Play now", onPlay, Modifier.focusRequester(play), playKey = true)
                TvButton("Cancel", onCancel)
                TvButton(
                    "Autoplay",
                    { onAutoplay(!autoplay) },
                    Modifier.semantics { stateDescription = if (autoplay) "On" else "Off" },
                ) {
                    Box(
                        Modifier.size(16.dp)
                            .border(2.dp, LocalContentColor.current, RoundedCornerShape(3.dp)),
                        Alignment.Center,
                    ) {
                        if (autoplay)
                            Icon(
                                painterResource(R.drawable.ic_lucide_check),
                                null,
                                Modifier.size(14.dp),
                            )
                    }
                }
            }
        }
    }
}

/** Asked on leaving the player while others watch on; focus starts on Keep watching. */
@Composable
private fun TvLeaveDialog(
    body: String,
    keep: () -> Unit,
    leave: () -> Unit,
    endForAll: () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(0.6f)), Alignment.Center) {
        Column(
            Modifier.width(410.dp).background(Palette.raised, PanelShape).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(LEAVING_TITLE, style = MaterialTheme.typography.headlineMedium)
            Text(
                body,
                Modifier.padding(bottom = 6.dp),
                color = Palette.secondary,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            leaveChoices(keep, leave, endForAll).forEachIndexed { i, choice ->
                TvButton(
                    choice.label,
                    choice.pick,
                    Modifier.fillMaxWidth()
                        .then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                    rest = if (choice.destructive) Palette.bad else Palette.text,
                    wide = true,
                )
            }
        }
    }
}
