package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.DiscoverTitle
import enterprises.legitimate.rabbitears.api.models.MediaRequest
import enterprises.legitimate.rabbitears.api.models.MediaRequestStatus
import enterprises.legitimate.rabbitears.api.models.TitleKind
import enterprises.legitimate.rabbitears.kit.DiscoverModel
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.RequestTitleModel
import enterprises.legitimate.rabbitears.kit.Requests
import enterprises.legitimate.rabbitears.kit.Subline
import enterprises.legitimate.rabbitears.ui.theme.Palette
import enterprises.legitimate.rabbitears.ui.theme.PillShape
import java.time.LocalDate
import kotlinx.coroutines.launch

/** The two views of Requests. */
private enum class RequestsView(val label: String, val route: Route) {
    Browse("Browse", Route.RequestsBrowse),
    Mine("My requests", Route.MyRequests),
}

/** A request state's color, as the web client's. */
private fun statusColor(status: MediaRequestStatus): Color =
    when (status) {
        MediaRequestStatus.pending -> Palette.accent
        MediaRequestStatus.approved -> Palette.text
        MediaRequestStatus.processing -> Color(0xFF64A8FF)
        MediaRequestStatus.failed -> Palette.bad
        MediaRequestStatus.declined -> Palette.dim
        MediaRequestStatus.available -> Palette.ok
        MediaRequestStatus.unknown_default_open_api -> Palette.dim
    }

private fun DiscoverTitle.placeholder() =
    if (kind == TitleKind.movie) PlaceholderKind.Movie else PlaceholderKind.Show

private fun kindPlaceholder(kind: TitleKind) =
    if (kind == TitleKind.movie) PlaceholderKind.Movie else PlaceholderKind.Show

/** Follows the server's request events for as long as a Requests screen is shown. */
@Composable
private fun WatchRequests() {
    val live = LocalNav.current.app.live
    DisposableEffect(live) {
        val stop = live.watchRequests()
        onDispose(stop)
    }
}

/** A Requests screen: Back, its name, the two views, then [content]. */
@Composable
private fun RequestsPage(view: RequestsView, content: LazyListScope.() -> Unit) {
    val nav = LocalNav.current
    val tv = LocalTv.current
    WatchRequests()
    LazyColumn(
        Modifier.fillMaxSize().tvBleed(tv),
        contentPadding = tvLiftRoom(tv),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { BackBar("Back") }
        item { Text("Requests", style = MaterialTheme.typography.headlineMedium) }
        item {
            ViewTabs(RequestsView.entries, view, { it.label }) {
                if (it != view) nav.replace(it.route)
            }
        }
        content()
        item { Box(Modifier.size(16.dp)) }
    }
}

/** What stands in for content the server has yet to give, or cannot now. */
private fun LazyListScope.waiting(offline: Boolean, error: String?, retry: () -> Unit) {
    when {
        error != null && !offline -> item { ErrorNote(error, retry) }
        offline -> item { Text(Requests.NEEDS_SERVER, color = Palette.dim) }
        else -> item { Text("Loading", color = Palette.dim) }
    }
}

/** Requests' Browse: TMDB's rows of titles, or what a typed query finds. */
@Composable
fun RequestsBrowse() {
    val nav = LocalNav.current
    val model = nav.discover
    val live = nav.app.live
    val offline = nav.app.offline
    val scope = rememberCoroutineScope()
    val tv = LocalTv.current
    // The rows and the query's answer are read again on each request event, keeping what shows.
    LaunchedEffect(model, live.requests, offline) { model.load() }
    LaunchedEffect(model.text, live.requests, offline) { model.typed(model.text) }
    val poster = if (tv) 110.dp else TileSizes.posterGrid(LocalWidth.current.wide)
    RequestsPage(RequestsView.Browse) {
        item { SearchBox(model, offline) }
        val shown = model.found
        val rows = model.rows
        when {
            model.query.isNotEmpty() && shown != null ->
                if (shown.isEmpty())
                    item { Text("Nothing matches “${model.query}”.", color = Palette.dim) }
                else
                    model.groups().forEach { (label, titles) ->
                        item(key = "found-$label") {
                            Strip(label, titles, key = { it.tmdbId }) { TitleCard(it, poster) }
                        }
                    }
            model.searchError != null && model.query.isNotEmpty() ->
                item { Text(model.searchError.orEmpty(), color = Palette.accent) }
            rows != null ->
                rows.forEach { row ->
                    item(key = "row-${row.id}") {
                        Strip(
                            Requests.rowTitle(row.id),
                            row.titles,
                            key = { it.tmdbId to it.kind },
                        ) {
                            TitleCard(it, poster)
                        }
                    }
                }
            else -> waiting(offline, model.rowsError) { scope.launch { model.load() } }
        }
    }
}

@Composable
private fun SearchBox(model: DiscoverModel, offline: Boolean) {
    val scope = rememberCoroutineScope()
    val tv = LocalTv.current
    val keyboard = LocalSoftwareKeyboardController.current
    // A television's IME opens with any input session, so the field starts one only once clicked.
    var typing by remember { mutableStateOf(!tv) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            model.text,
            { model.text = it },
            (if (tv)
                    Modifier.width(500.dp)
                        .tvFieldExits()
                        .onFocusChanged { if (!it.isFocused) typing = false }
                        .startsTyping(typing) { typing = true }
                else Modifier.fillMaxWidth().widthIn(max = Layout.FORM_MAX))
                .semantics { contentDescription = "Search Requests" },
            enabled = !offline,
            placeholder = { Text(Requests.SEARCH_HINT) },
            singleLine = true,
            shape = PillShape,
            readOnly = !typing,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions =
                KeyboardActions(
                    onSearch = {
                        keyboard?.hide()
                        scope.launch { model.search(model.text) }
                    },
                ),
        )
        if (offline) Text(Requests.NEEDS_SERVER, color = Palette.dim)
    }
}

/** On a television, Select on a field that is not yet typed in starts it. */
private fun Modifier.startsTyping(typing: Boolean, start: () -> Unit): Modifier =
    onPreviewKeyEvent {
        val begin =
            !typing &&
                it.type == KeyEventType.KeyDown &&
                it.key in setOf(Key.DirectionCenter, Key.Enter)
        if (begin) start()
        begin
    }

/** A status over a poster: a dot and its label on the dark ground. */
@Composable
private fun BoxScope.StatusBadge(status: MediaRequestStatus) {
    val label = Requests.label(status) ?: return
    val color = statusColor(status)
    Row(
        Modifier.align(Alignment.BottomStart)
            .padding(6.dp)
            .background(Palette.ground.copy(alpha = 0.88f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(6.dp).background(color, CircleShape))
        Text(label, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** A status as a tag, as a list shows it beside a title. */
@Composable
private fun StatTag(status: MediaRequestStatus) {
    val label = Requests.label(status) ?: return
    val color = statusColor(status)
    Text(
        label,
        Modifier.background(color.copy(alpha = 0.18f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
    )
}

/** A title's poster with its status, name and kind and year; it opens the page that says more. */
@Composable
private fun TitleCard(title: DiscoverTitle, width: Dp) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val tv = LocalTv.current
    val state = Requests.stateOf(title)
    Column(
        Modifier.width(width).tvLift(tv).clickable(null, tvIndication(tv), role = Role.Button) {
            scope.launch { nav.openTitle(title.itemId, title.kind, title.tmdbId) }
        },
    ) {
        Art(
            title.posterUrl,
            artColor("${title.kind}-${title.tmdbId}"),
            Modifier.fillMaxWidth().aspectRatio(Aspect.POSTER).clip(MaterialTheme.shapes.small),
            title.placeholder(),
        ) {
            state?.let { StatusBadge(it) }
        }
        TileText(title.title, Requests.caption(title.kind, title.releaseDate))
    }
}

/** The active profile's own requests, newest first, each with Withdraw. */
@Composable
fun MyRequests() {
    val nav = LocalNav.current
    val model = nav.myRequests
    val live = nav.app.live
    val offline = nav.app.offline
    val scope = rememberCoroutineScope()
    LaunchedEffect(model, live.requests, offline) { model.load() }
    RequestsPage(RequestsView.Mine) {
        model.notice?.let { item { Text(it, color = Palette.accent) } }
        val items = model.items
        when {
            items == null -> waiting(offline, model.error) { scope.launch { model.load() } }
            items.isEmpty() -> item { Text(Requests.NONE_YET, color = Palette.dim) }
            else ->
                items(items, key = { it.id }) { request ->
                    RequestRow(request, !offline) { scope.launch { model.withdraw(request) } }
                }
        }
        if (offline && model.items != null)
            item { Text(Requests.NEEDS_SERVER, color = Palette.dim) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RequestRow(request: MediaRequest, canWithdraw: Boolean, withdraw: () -> Unit) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val tv = LocalTv.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            Modifier.weight(1f).tvLift(tv).clickable(null, tvIndication(tv), role = Role.Button) {
                // An available request whose title is in the library opens the library's page.
                val library =
                    request.itemId.takeIf { request.status == MediaRequestStatus.available }
                scope.launch { nav.openTitle(library, request.kind, request.tmdbId) }
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Art(
                request.posterUrl,
                artColor("${request.kind}-${request.tmdbId}"),
                Modifier.width(64.dp).aspectRatio(Aspect.POSTER).clip(MaterialTheme.shapes.small),
                kindPlaceholder(request.kind),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(request.title, style = MaterialTheme.typography.titleMedium)
                    StatTag(request.status)
                }
                Text(
                    Requests.caption(request.kind, request.releaseDate),
                    color = Palette.dim,
                    fontSize = 13.sp,
                )
                Requests.seasonsLine(request)?.let {
                    Text(it, color = Palette.dim, fontSize = 13.sp)
                }
                request.reason
                    ?.takeIf { it.isNotEmpty() }
                    ?.let {
                        Text(
                            buildReason(it),
                            color = Palette.secondary,
                            fontSize = 13.sp,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
            }
        }
        Pill(
            "Withdraw",
            withdraw,
            Modifier.semantics { contentDescription = "Withdraw ${request.title}" },
            enabled = canWithdraw,
        )
    }
}

private fun buildReason(text: String) = buildAnnotatedString {
    withStyle(SpanStyle(color = Palette.dim, fontWeight = FontWeight.SemiBold)) { append("Reason") }
    append(" ")
    append(text)
}

/** A TMDB title's page in Requests. */
@Composable
fun RequestTitleScreen(route: Route.RequestTitle) {
    val nav = LocalNav.current
    val model = remember(nav, route) { nav.requestTitle(route) }
    val live = nav.app.live
    val offline = nav.app.offline
    val scope = rememberCoroutineScope()
    LaunchedEffect(model, live.requests, offline) { model.load() }
    WatchRequests()
    val details = model.details
    val tv = LocalTv.current
    LazyColumn(
        Modifier.fillMaxSize().tvBleed(tv),
        contentPadding = tvLiftRoom(tv),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { BackBar("Back") }
        if (details == null) {
            waiting(offline, model.loadError) { scope.launch { model.load() } }
            return@LazyColumn
        }
        item { TitleHeader(model, offline) }
        if (details.collection != null) collection(model, offline)
        if (model.kind == TitleKind.show) seasons(model, offline)
        item { Box(Modifier.size(16.dp)) }
    }
}

@Composable
private fun TitleHeader(model: RequestTitleModel, offline: Boolean) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val tv = LocalTv.current
    val d = model.details ?: return
    val wide = LocalWidth.current.wide || tv
    val first = remember { FocusRequester() }
    // Not every state of the page has a control to focus, so a failed request is no crash.
    if (tv)
        LaunchedEffect(Unit) {
            withFrameNanos {}
            runCatching { first.requestFocus() }
        }
    val meta =
        Subline.join(
            Subline.duration(d.runtimeMinutes),
            if (model.kind == TitleKind.show && d.seasons.isNotEmpty())
                Format.plural(d.seasons.size, "season")
            else null,
            d.genres.joinToString(", "),
            if (model.kind == TitleKind.movie)
                d.releaseDate?.let { date ->
                    runCatching { LocalDate.parse(date) }
                        .getOrNull()
                        ?.let { "Released ${Format.date(it)}" }
                }
            else null,
        )
    val year = Requests.year(d.releaseDate)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Art(
                d.posterUrl,
                artColor("${model.kind}-${model.tmdbId}"),
                Modifier.width(if (wide) 200.dp else 120.dp)
                    .aspectRatio(Aspect.POSTER)
                    .clip(RoundedCornerShape(12.dp)),
                kindPlaceholder(model.kind),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (year != null) "${d.title} ($year)" else d.title,
                    fontSize = if (wide) 32.sp else 24.sp,
                    lineHeight = if (wide) 40.sp else 30.sp,
                    fontWeight = FontWeight.Medium,
                )
                if (meta.isNotEmpty()) Text(meta, color = Palette.dim)
                Lead(model, offline, first)
                if (model.kind == TitleKind.movie)
                    model.sendError?.let { Text(it, color = Palette.accent) }
                if (wide) Reason(model.reason, d.overview)
            }
        }
        if (!wide) Reason(model.reason, d.overview)
    }
}

/** The reason of a declined or failed request, then the overview. */
@Composable
private fun Reason(reason: String?, overview: String?) {
    Column(
        Modifier.widthIn(max = Layout.READING_MAX),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!reason.isNullOrEmpty())
            Column(
                Modifier.fillMaxWidth()
                    .background(Palette.raised, MaterialTheme.shapes.small)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    "Reason",
                    color = Palette.dim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(reason, color = Palette.secondary)
            }
        if (!overview.isNullOrEmpty()) Text(overview, color = Palette.secondary)
    }
}

/** The library's page, the state that holds the title, or Request for a movie. */
@Composable
private fun Lead(
    model: RequestTitleModel,
    offline: Boolean,
    first: FocusRequester,
) {
    val nav = LocalNav.current
    val d = model.details ?: return
    val held = model.held
    val itemId = d.itemId
    // The replica may lack an item the server matched; the page then says Available, and the
    // library's page opens once the replica has it.
    val opens by
        produceState(false, itemId, nav.app.live.library) {
            value = Requests.opensLibrary(itemId, nav.catalog::holds)
        }
    val scope = rememberCoroutineScope()
    val focus = Modifier.focusRequester(first)
    when {
        itemId != null && opens ->
            Pill(
                "Available",
                { nav.open(Route.Details(itemId)) },
                focus,
                icon = R.drawable.ic_lucide_check,
            )
        held != null ->
            Text(
                Requests.label(held).orEmpty(),
                Modifier.background(Palette.tonal, RoundedCornerShape(8.dp))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                color = statusColor(held),
                fontWeight = FontWeight.Bold,
            )
        model.asksAtLead ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Pill(
                    "Request",
                    { scope.launch { model.request() } },
                    focus,
                    primary = true,
                    icon = R.drawable.ic_lucide_plus,
                    enabled = !offline && !model.sending,
                )
                if (offline) Text(Requests.NEEDS_SERVER, color = Palette.dim)
            }
    }
}

/** Select All · None, each disabled while it would change nothing. */
@Composable
private fun SelectAllNone(open: Int, picked: Int, set: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Select", color = Palette.dim, fontSize = 13.sp)
        TextAction("All", "Select all", picked != open) { set(true) }
        Text("·", color = Palette.dim)
        TextAction("None", "Select none", picked != 0) { set(false) }
    }
}

@Composable
private fun TextAction(label: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    val named = Modifier.semantics { contentDescription = description }
    if (LocalTv.current) TvButton(label, onClick, named, enabled)
    else TextButton(onClick, named, enabled) { Text(label, fontWeight = FontWeight.SemiBold) }
}

/** A row of a checklist: a box, its name and line, and the state that locks it. */
@Composable
private fun CheckRow(
    title: String,
    line: String?,
    state: MediaRequestStatus?,
    checked: Boolean,
    enabled: Boolean,
    thisMovie: Boolean = false,
    onToggle: () -> Unit,
) {
    val tv = LocalTv.current
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .widthIn(max = Layout.READING_MAX)
            .onFocusChanged { focused = it.isFocused }
            .tvLift(tv, row = true)
            .background(Palette.raised, RoundedCornerShape(10.dp))
            .toggleable(checked, null, tvIndication(tv), enabled, Role.Checkbox) { onToggle() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LitContent(tv && focused) {
            Checkbox(
                checked,
                null,
                enabled = enabled,
                colors =
                    CheckboxDefaults.colors(
                        checkedColor = Palette.accent,
                        uncheckedColor = Palette.dim,
                        checkmarkColor = Palette.onAccent,
                        disabledCheckedColor = Palette.accent.copy(alpha = 0.5f),
                        disabledUncheckedColor = Palette.dim,
                    ),
            )
            Column(Modifier.weight(1f).alpha(if (enabled) 1f else 0.75f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(title, Modifier.weight(1f, fill = false), fontWeight = FontWeight.Medium)
                    if (thisMovie) Tag("This movie")
                }
                if (!line.isNullOrEmpty())
                    Text(line, color = rowDetail(Palette.dim), fontSize = 13.sp)
            }
            state?.let { StatTag(it) }
        }
    }
}

private fun LazyListScope.collection(model: RequestTitleModel, offline: Boolean) {
    val c = model.details?.collection ?: return
    item(key = "collection") {
        val scope = rememberCoroutineScope()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.widthIn(max = Layout.READING_MAX).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SectionTitle(c.name)
                SelectAllNone(model.openParts.size, model.freshParts.size, model::selectParts)
            }
            model.parts.forEach { part ->
                val held = model.heldPart(part)
                CheckRow(
                    part.title,
                    Requests.year(part.releaseDate),
                    Requests.stateOf(part).takeIf { held },
                    held || part.tmdbId in model.pickedParts,
                    !held,
                    thisMovie = part.tmdbId == model.tmdbId,
                ) {
                    model.togglePart(part.tmdbId)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Pill(
                    "Request",
                    { scope.launch { model.requestParts() } },
                    primary = true,
                    icon = R.drawable.ic_lucide_plus,
                    enabled = !offline && !model.sendingParts && model.freshParts.isNotEmpty(),
                )
                Text(
                    if (model.freshParts.isNotEmpty())
                        "${Format.plural(model.freshParts.size, "movie")} selected"
                    else "Nothing selected",
                    color = Palette.dim,
                )
            }
            if (offline) Text(Requests.NEEDS_SERVER, color = Palette.dim)
            model.partsError?.let { Text(it, color = Palette.accent) }
        }
    }
}

private fun LazyListScope.seasons(model: RequestTitleModel, offline: Boolean) {
    item(key = "seasons") {
        val scope = rememberCoroutineScope()
        val closed = model.closed
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.widthIn(max = Layout.READING_MAX).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SectionTitle("Seasons")
                if (!closed)
                    SelectAllNone(model.openSeasons.size, model.fresh.size, model::selectSeasons)
            }
            model.seasons.forEach { s ->
                val held = s.available || s.requested
                CheckRow(
                    s.name.ifEmpty { "Season ${s.number}" },
                    Subline.join(
                        Format.plural(s.episodes, "episode"),
                        Requests.year(s.airDate),
                    ),
                    when {
                        s.available -> MediaRequestStatus.available
                        s.requested -> model.status ?: MediaRequestStatus.pending
                        else -> null
                    },
                    held || s.number in model.pickedSeasons,
                    !held && !closed,
                ) {
                    model.toggleSeason(s.number)
                }
            }
            if (!closed)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Pill(
                        "Request",
                        { scope.launch { model.request() } },
                        primary = true,
                        icon = R.drawable.ic_lucide_plus,
                        enabled = !offline && !model.sending && model.fresh.isNotEmpty(),
                    )
                    Text(
                        if (model.fresh.isNotEmpty())
                            "${Format.plural(model.fresh.size, "season")} selected"
                        else "Nothing new to request",
                        color = Palette.dim,
                    )
                }
            if (offline) Text(Requests.NEEDS_SERVER, color = Palette.dim)
            model.sendError?.let { Text(it, color = Palette.accent) }
        }
    }
}
