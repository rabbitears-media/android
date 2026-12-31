package enterprises.legitimate.rabbitears.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.BuildConfig
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.HomeRowSetting
import enterprises.legitimate.rabbitears.api.models.MediaSegment
import enterprises.legitimate.rabbitears.api.models.SkipMode
import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.HomeRows
import enterprises.legitimate.rabbitears.kit.Languages
import enterprises.legitimate.rabbitears.kit.ProfileColors
import enterprises.legitimate.rabbitears.kit.Skips
import enterprises.legitimate.rabbitears.kit.UP_NEXT_SECONDS
import enterprises.legitimate.rabbitears.kit.householdMembers
import enterprises.legitimate.rabbitears.kit.languageChoices
import enterprises.legitimate.rabbitears.kit.suspendRunCatching
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** One choice a row opens: a list's line, or with [swatch] a grid's disc. */
internal class TvChoice(
    val label: String,
    val checked: Boolean,
    val enabled: Boolean = true,
    /** A box in place of the check, for a choice that toggles. */
    val box: Boolean? = null,
    val swatch: String? = null,
    val choose: () -> Unit,
)

/** A row of a panel as drawn, with what Select on it does. */
internal class TvSetting(
    val title: String,
    val detail: String? = null,
    /** A box's state; null for a row that is no box. */
    val checked: Boolean? = null,
    val icon: Int? = null,
    val iconTint: Color = Palette.secondary,
    val avatar: Account? = null,
    val verdict: String? = null,
    /** A disc of this color before the chevron. */
    val swatch: String? = null,
    val heading: Boolean = false,
    /** A section with a screen of its own, which [open] shows. */
    val open: (() -> Unit)? = null,
    /** A section, which always has its chevron. */
    val section: Boolean = false,
    /** A rule under the row, ending its group. */
    val rule: Boolean = false,
    val toggle: () -> Unit = {},
    val choices: List<TvChoice> = emptyList(),
    val grid: Boolean = false,
) {
    val row: TvRow
        get() =
            TvRow(
                title,
                choices.size,
                if (grid) GRID_COLUMNS else 1,
                choices.indexOfFirst { it.checked },
                box = checked != null,
                heading = heading,
                screen = open != null,
            )
}

private const val GRID_COLUMNS = 4

/** What [TvSettingsNav] moves among, as the last composition built it. */
private class Built : TvSettingsContent {
    var settings: List<TvSetting> = emptyList()
        set(value) {
            field = value
            sections = value.map { it.row }
        }

    var rowsOf: List<List<TvSetting>> = emptyList()
        set(value) {
            field = value
            rowsByOf = value.map { rows -> rows.map { it.row } }
        }

    override var sections: List<TvRow> = emptyList()
        private set

    private var rowsByOf: List<List<TvRow>> = emptyList()

    override fun rows(section: Int) = rowsByOf.getOrNull(section).orEmpty()
}

/** A list row's least height: all of an adult's sections fit one 960 by 540 dp screen. */
private val ROW_HEIGHT = 44.dp

/** Opacity of the panel that shows, without focus, what the focused row opens. */
private const val DIMMED = 0.55f

/**
 * Settings on a television, laid out as Roku's: the sections in a panel on the left, what the
 * focused one holds dimmed in a panel beside it, each level sliding the panels left. Back moves a
 * level out and, from the sections, leaves.
 */
@Composable
internal fun TvSettings() {
    val nav = LocalNav.current
    val app = nav.app
    val profile = app.activeProfile ?: return
    val scope = rememberCoroutineScope()
    val error = remember { mutableStateOf<String?>(null) }
    val homeRows = nav.homeRows
    LaunchedEffect(homeRows, app.live.household) { homeRows.load() }
    val languages = rememberLanguages()
    val screen = nav.stack.lastOrNull()
    val save: (suspend () -> Unit) -> Unit = { block ->
        scope.launch {
            error.value =
                suspendRunCatching { block() }.exceptionOrNull()?.let { AppError.from(it).message }
        }
    }
    val groups =
        PreferenceSection.groups(
            false,
            app.isKid,
            household = app.me?.household != null,
            tv = true,
        )
    val sections =
        groups.zip(listOf(Palette.sky, Palette.accent)).flatMap { (group, tint) ->
            group.mapIndexed { i, s ->
                s to
                    TvSetting(
                        s.title,
                        icon = s.icon,
                        iconTint = tint,
                        section = true,
                        rule = i == group.lastIndex,
                    )
            }
        }
    val footer =
        FooterRow.entries.map {
            TvSetting(
                it.title,
                icon = it.icon,
                verdict = BuildConfig.VERSION_NAME.takeIf { _ -> it == FooterRow.WhatsNew },
                section = true,
                open = {
                    tvOpenedLinks.opened(screen, it.title)
                    nav.open(it.route)
                },
            )
        }
    val built = remember { Built() }
    built.settings = sections.map { it.second } + footer
    val tvNav = remember {
        TvSettingsNav(
            built,
            built.settings.indexOfFirst { tvOpenedLinks.takes(screen, it.title) }.coerceAtLeast(0),
        )
    }
    built.rowsOf =
        sections.map { (s, _) ->
            when (s) {
                PreferenceSection.Browsing -> browsingRows(profile, scope, save, tvNav::rowMoved)
                PreferenceSection.Playback -> playbackRows(profile, languages, save)
                PreferenceSection.Account -> accountRows(profile, save)
                PreferenceSection.Household -> householdRows()
                PreferenceSection.ThisTv -> thisTvRows()
                PreferenceSection.Downloads,
                PreferenceSection.Friends,
                PreferenceSection.ThisPhone -> emptyList()
            }
        } + footer.map { emptyList() }
    TvSettingsScreen(profile, built, tvNav, error)
}

/**
 * The panels at the [tvNav]'s place. Only this reads the place, so a key that moves it leaves the
 * rows [TvSettings] built as they are.
 */
@Composable
private fun TvSettingsScreen(
    profile: Account,
    built: Built,
    tvNav: TvSettingsNav,
    error: MutableState<String?>,
) {
    val homeRows = LocalNav.current.homeRows
    var moves by remember { mutableIntStateOf(0) }
    val target = remember { FocusRequester() }
    LaunchedEffect(moves) { runCatching { target.requestFocus() } }
    BackHandler(tvNav.level > 0) { if (tvNav.back()) moves++ }
    // A save's failure is told in its own section only.
    LaunchedEffect(tvNav.section) { error.value = null }
    fun take(step: TvStep) {
        when (step) {
            TvStep.None -> {}
            TvStep.Moved -> moves++
            is TvStep.Open -> built.settings[step.section].open?.invoke()
            is TvStep.Toggle -> built.rowsOf[tvNav.section][step.row].toggle()
            is TvStep.Choose ->
                built.rowsOf[tvNav.section][tvNav.row].choices.getOrNull(step.choice)?.let {
                    if (it.enabled) it.choose()
                }
        }
    }
    val level = tvNav.level
    val rows = built.rowsOf.getOrNull(tvNav.section).orEmpty()
    val open = rows.getOrNull(tvNav.row)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (level == 0) ProfileHeader(profile) else Crumbs(tvNav.crumbs)
        val browsing =
            built.settings.getOrNull(tvNav.section)?.title == PreferenceSection.Browsing.title
        val shown = (error.value ?: homeRows.error.takeIf { browsing }).takeIf { level > 0 }
        shown?.let { Text(it, color = Palette.accent) }
        Row(
            Modifier.weight(1f).fillMaxWidth().onPreviewKeyEvent {
                if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (it.key) {
                    Key.DirectionLeft -> take(tvNav.left())
                    Key.DirectionRight -> take(tvNav.right())
                    Key.DirectionUp ->
                        if (tvNav.grid) take(tvNav.up()) else return@onPreviewKeyEvent false
                    Key.DirectionDown ->
                        if (tvNav.grid) take(tvNav.down()) else return@onPreviewKeyEvent false
                    else -> return@onPreviewKeyEvent false
                }
                true
            },
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            val select: (Int) -> Unit = {
                tvNav.focused(it)
                take(tvNav.select())
            }
            Panel(Modifier.width(if (level == 0) 300.dp else 480.dp)) {
                SettingRows(
                    if (level == 0) built.settings else rows,
                    active = level < 2,
                    focus = tvNav.focus,
                    target = target,
                    onFocused = tvNav::focused,
                    onSelect = select,
                )
            }
            val right = tvNav.panels.right ?: return@Row
            val active = tvNav.panels.rightActive
            Panel(Modifier.weight(1f).alpha(if (active) 1f else DIMMED)) {
                when (right) {
                    TvPanel.Rows -> SettingRows(rows, false, -1, target, {}, {})
                    else -> {
                        val row = open ?: return@Panel
                        ChoicesHeading(row.title, active)
                        val choices = row.choices
                        if (row.grid)
                            SwatchGrid(choices, active, tvNav.focus, target, tvNav::focused, select)
                        else
                            choices.forEachIndexed { i, choice ->
                                ChoiceRow(
                                    choice,
                                    active,
                                    if (active && i == tvNav.focus) target else null,
                                    { tvNav.focused(i) },
                                ) {
                                    select(i)
                                }
                            }
                    }
                }
            }
        }
    }
}

@Composable
private fun Panel(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxHeight()
            .background(Palette.raised, RoundedCornerShape(14.dp))
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
    ) {
        content()
    }
}

/** At the sections: the profile's avatar, then Settings over the profile's name. */
@Composable
private fun ProfileHeader(profile: Account) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Avatar(profile, 44.dp)
        Column {
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
            Text(profile.name, color = Palette.dim)
        }
    }
}

/** Deeper, the way there: the last crumb bold in the accent color, the rest dim. */
@Composable
private fun Crumbs(crumbs: List<String>) {
    Row(
        Modifier.heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        crumbs.forEachIndexed { i, crumb ->
            val last = i == crumbs.lastIndex
            Text(
                crumb,
                color = if (last) Palette.accent else Palette.dim,
                fontWeight = if (last) FontWeight.Bold else null,
                style = MaterialTheme.typography.titleLarge,
            )
            if (!last)
                Icon(
                    painterResource(R.drawable.ic_lucide_chevron_right),
                    null,
                    Modifier.size(18.dp),
                    tint = Palette.dim,
                )
        }
    }
}

/**
 * The choices' heading: the row's label, dim, or with focus in the accent color after a back mark.
 */
@Composable
private fun ChoicesHeading(title: String, active: Boolean) {
    Row(
        Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (active)
            Icon(
                painterResource(R.drawable.ic_lucide_chevron_left),
                null,
                Modifier.size(18.dp),
                tint = Palette.accent,
            )
        Text(
            title,
            color = if (active) Palette.accent else Palette.dim,
            fontWeight = if (active) FontWeight.Bold else null,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

/**
 * [rows] of a panel; while [active], each takes focus, the one at [focus] holding [target].
 * Inactive, none can, so focus never reaches a panel only shown.
 */
@Composable
private fun SettingRows(
    rows: List<TvSetting>,
    active: Boolean,
    focus: Int,
    target: FocusRequester,
    onFocused: (Int) -> Unit,
    onSelect: (Int) -> Unit,
) {
    rows.forEachIndexed { i, row ->
        if (row.heading) SettingHeading(row)
        else
            SettingRow(
                row,
                active,
                if (active && i == focus) target else null,
                { onFocused(i) },
            ) {
                onSelect(i)
            }
        if (row.rule) HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Palette.divider)
    }
}

/** A heading no focus reaches: a profile's avatar beside its name, or a dim caption. */
@Composable
private fun SettingHeading(row: TvSetting) {
    val avatar = row.avatar
    if (avatar != null)
        return Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Avatar(avatar, 56.dp)
            Text(row.title, style = MaterialTheme.typography.titleLarge)
        }
    Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
        Text(row.title, color = Palette.dim, style = MaterialTheme.typography.titleSmall)
        row.detail?.let {
            Text(it, color = Palette.dim, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** A list row: focused, it lifts and fills light under dark content. */
@Composable
private fun TvListRow(
    active: Boolean,
    target: FocusRequester?,
    onFocused: () -> Unit,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .alpha(if (enabled) 1f else 0.45f)
            .then(if (target != null) Modifier.focusRequester(target) else Modifier)
            .focusProperties { canFocus = active }
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .tvLift(true, row = true)
            .clickable(null, null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        LitContent(focused) { content(this@Row) }
    }
}

@Composable
private fun CheckBox(checked: Boolean) {
    Checkbox(
        checked,
        null,
        colors =
            CheckboxDefaults.colors(
                checkedColor = Palette.accent,
                uncheckedColor = rowDetail(Palette.dim),
                checkmarkColor = Palette.onAccent,
            ),
    )
}

@Composable
private fun SettingRow(
    row: TvSetting,
    active: Boolean,
    target: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    TvListRow(active, target, onFocused, onClick = onClick) {
        val lit = LocalRowLit.current
        row.checked?.let { CheckBox(it) }
        row.icon?.let {
            Icon(
                painterResource(it),
                null,
                Modifier.size(22.dp),
                tint = if (lit) Palette.ground else row.iconTint,
            )
        }
        row.avatar?.let { Avatar(it, 32.dp) }
        Column(Modifier.weight(1f)) {
            Text(row.title, style = MaterialTheme.typography.titleMedium)
            row.detail?.let { Text(it, color = rowDetail()) }
        }
        row.verdict?.let { Text(it, color = rowDetail(Palette.dim)) }
        row.swatch?.let {
            Box(Modifier.size(18.dp).background(Color(ProfileColors.argb(it)), CircleShape))
        }
        if (row.section || row.choices.isNotEmpty()) Chevron()
    }
}

@Composable
private fun ChoiceRow(
    choice: TvChoice,
    active: Boolean,
    target: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    TvListRow(active, target, onFocused, choice.enabled, onClick) {
        val box = choice.box
        if (box != null) CheckBox(box)
        else
            Box(Modifier.size(22.dp)) {
                if (choice.checked)
                    Icon(
                        painterResource(R.drawable.ic_lucide_check),
                        "Chosen",
                        Modifier.size(22.dp),
                        tint = if (LocalRowLit.current) Palette.ground else Palette.accent,
                    )
            }
        Text(choice.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
    }
}

/** The colors as discs, four to a line; the chosen one ticked, apart from the focus's lift. */
@Composable
private fun SwatchGrid(
    choices: List<TvChoice>,
    active: Boolean,
    focus: Int,
    target: FocusRequester,
    onFocused: (Int) -> Unit,
    onSelect: (Int) -> Unit,
) {
    Column(
        Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        choices.chunked(GRID_COLUMNS).forEachIndexed { line, discs ->
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                discs.forEachIndexed { column, choice ->
                    val i = line * GRID_COLUMNS + column
                    var focused by remember { mutableStateOf(false) }
                    // An avatar's lift, as Who's watching and the profile button take it, and a
                    // ring round the disc, apart from the tick that marks the current color.
                    Box(
                        Modifier.size(60.dp)
                            .then(
                                if (active && i == focus) Modifier.focusRequester(target)
                                else Modifier,
                            )
                            .focusProperties { canFocus = active }
                            .onFocusChanged {
                                focused = it.isFocused
                                if (it.isFocused) onFocused(i)
                            }
                            .focusLift(Tv.LIFT_HEADER, CircleShape, fills = false)
                            .then(
                                if (focused) Modifier.border(3.dp, Palette.text, CircleShape)
                                else Modifier,
                            )
                            .padding(6.dp)
                            .background(Color(ProfileColors.argb(choice.swatch)), CircleShape)
                            .semantics {
                                contentDescription = choice.label
                                role = Role.RadioButton
                                selected = choice.checked
                            }
                            .clickable(null, null) { onSelect(i) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (choice.checked)
                            Icon(
                                painterResource(R.drawable.ic_lucide_check),
                                null,
                                Modifier.size(26.dp),
                                tint = Color.White,
                            )
                    }
                }
            }
        }
    }
}

@Composable
private fun browsingRows(
    profile: Account,
    scope: CoroutineScope,
    save: (suspend () -> Unit) -> Unit,
    moved: (Int) -> Unit,
): List<TvSetting> {
    val nav = LocalNav.current
    val app = nav.app
    val model = nav.homeRows
    val rows = mutableListOf<TvSetting>()
    if (!app.isKid) {
        val hides = profile.hideKidsContent == true
        rows +=
            TvSetting(
                "Hide kids’ content",
                "Leaves kids’ movies, shows and channels out of what you browse.",
                checked = hides,
                toggle = {
                    save {
                        app.setPreferences(profile, null, !hides)
                        // What is hidden changes what the catalog and YouTube list.
                        nav.catalog.hideKids(!hides)
                        nav.youtube.loadChannels()
                    }
                },
            )
    }
    val homes = model.rows.filter { it.kind != HomeRowSetting.Kind.unknown_default_open_api }
    if (homes.isEmpty()) return rows
    rows += TvSetting("Home rows", "Continue watching is always first.", heading = true)
    val first = rows.size
    homes.forEachIndexed { index, row ->
        // Moving goes through the model's whole list, which refuses while it holds an unknown row.
        val move = { by: Int ->
            val next = model.rows.toMutableList()
            next.add(index + by, next.removeAt(index))
            model.arrange(next)
            if (model.rows == next) {
                moved(first + index + by)
                scope.launch { model.save() }
            }
        }
        rows +=
            TvSetting(
                HomeRows.name(row.kind),
                checked = row.enabled,
                choices =
                    listOf(
                        TvChoice("Show on Home", false, box = row.enabled) {
                            scope.launch { model.toggle(row.kind) }
                        },
                        TvChoice("Move up", false, enabled = index > 0) { move(-1) },
                        TvChoice("Move down", false, enabled = index < homes.lastIndex) { move(1) },
                    ),
            )
    }
    return rows
}

@Composable
private fun playbackRows(
    profile: Account,
    languages: Languages,
    save: (suspend () -> Unit) -> Unit,
): List<TvSetting> {
    val app = LocalNav.current.app
    val autoplay = profile.autoplay != false
    fun skip(title: String, chosen: SkipSeconds?, pick: suspend (SkipSeconds) -> Unit) =
        TvSetting(
            title,
            verdict = "${Format.skip(chosen)} seconds",
            choices =
                SkipSeconds.entries
                    .filter { it != SkipSeconds.unknown_default_open_api }
                    .map {
                        TvChoice("${it.value} seconds", it.value == Format.skip(chosen)) {
                            save { pick(it) }
                        }
                    },
        )
    fun segments(setting: Skips.Setting): TvSetting {
        val chosen = Skips.mode(profile, setting.kind)
        suspend fun pick(mode: SkipMode) =
            if (setting.kind == MediaSegment.Kind.intro)
                app.setPreferences(profile, introSkip = mode)
            else app.setPreferences(profile, creditsSkip = mode)
        return TvSetting(
            setting.title,
            setting.detail,
            verdict = Skips.modeName(setting.kind, chosen),
            choices =
                Skips.MODES.map {
                    TvChoice(Skips.modeName(setting.kind, it), it == chosen) { save { pick(it) } }
                },
        )
    }
    // A profile with no language set leaves the choice to each title: "Default".
    fun language(
        title: String,
        chosen: String?,
        listed: List<String>,
        pick: suspend (String) -> Unit,
    ) =
        TvSetting(
            title,
            verdict = if (chosen.isNullOrEmpty()) "Default" else Format.language(chosen),
            choices =
                listOf(TvChoice("Default", chosen.isNullOrEmpty()) { save { pick("") } }) +
                    languageChoices(listed, chosen).map {
                        TvChoice(Format.language(it), it.equals(chosen, ignoreCase = true)) {
                            save { pick(it) }
                        }
                    },
        )
    val listed = languages as? Languages.Listed
    return listOfNotNull(
        TvSetting(
            "Autoplay",
            "Plays what’s up next $UP_NEXT_SECONDS seconds after a title ends.",
            checked = autoplay,
            toggle = { save { app.setPreferences(profile, autoplay = !autoplay) } },
        ),
        skip("Skip forward", profile.skipForwardSeconds) {
            app.setPreferences(profile, skipForward = it)
        },
        skip("Skip back", profile.skipBackSeconds) { app.setPreferences(profile, skipBack = it) },
    ) +
        Skips.settings(app.me).map(::segments) +
        if (languages == Languages.Absent) emptyList()
        else
            listOf(
                language("Audio language", profile.audioLanguage, listed?.audio.orEmpty()) {
                    app.setPreferences(profile, audioLanguage = it)
                },
                language(
                    "Subtitle language",
                    profile.subtitleLanguage,
                    listed?.subtitle.orEmpty(),
                ) {
                    app.setPreferences(profile, subtitleLanguage = it)
                },
            )
}

@Composable
private fun accountRows(profile: Account, save: (suspend () -> Unit) -> Unit): List<TvSetting> {
    val app = LocalNav.current.app
    val controls = AvatarControls.of(app.me?.gravatar == true, app.isKid, profile.useGravatar)
    val gravatar = profile.useGravatar != false
    return listOfNotNull(
        TvSetting(profile.name, avatar = profile, heading = true),
        TvSetting(
                "Use Gravatar",
                checked = gravatar,
                toggle = { save { app.setPreferences(profile, useGravatar = !gravatar) } },
            )
            .takeIf { controls.gravatarSwitch },
        TvSetting(
                "Monogram color",
                swatch =
                    profile.color?.takeIf { it.isNotEmpty() } ?: ProfileColors.shown(profile.id),
                grid = true,
                choices =
                    ProfileColors.PALETTE.map { hex ->
                        TvChoice(hex, hex.equals(profile.color, ignoreCase = true), swatch = hex) {
                            save { app.setPreferences(profile, hex) }
                        }
                    },
            )
            .takeIf { controls.colors },
    )
}

/** The household's name, adults and kids as Me holds them; read only. */
@Composable
private fun householdRows(): List<TvSetting> {
    val app = LocalNav.current.app
    val members = app.householdMembers
    return listOf(TvSetting(app.householdName.orEmpty()), TvSetting("Adults", heading = true)) +
        members.adults.map {
            TvSetting(it.name, avatar = it, verdict = "Invited".takeIf { _ -> it.pending })
        } +
        TvSetting("Kids", heading = true) +
        members.kids
            .map { TvSetting(it.name, avatar = it) }
            .ifEmpty { listOf(TvSetting("No kids yet.", heading = true)) }
}

@Composable
private fun thisTvRows(): List<TvSetting> {
    val app = LocalNav.current.app
    val memory = app.profileMemory
    return listOfNotNull(
        TvSetting(
            "Remember profile",
            "Opens this TV as the profile last watching, without Who’s watching.",
            checked = memory.remember,
            toggle = { app.rememberProfiles(memory.copy(remember = !memory.remember)) },
        ),
        TvSetting(
                "Skip PIN",
                "Opens a remembered profile that has a PIN without asking for it.",
                checked = memory.skipPin,
                toggle = { app.rememberProfiles(memory.copy(skipPin = !memory.skipPin)) },
            )
            .takeIf { memory.remember },
    )
}
