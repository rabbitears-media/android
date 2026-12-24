package enterprises.legitimate.rabbitears.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** A row of a television's Settings panels, as [TvSettingsNav] moves among them. */
internal data class TvRow(
    val title: String,
    /** How many choices the row opens; none for a box or a row only read. */
    val choices: Int = 0,
    /** Choices to a line: one for a list, more for a grid. */
    val columns: Int = 1,
    /** The choice now in effect, which takes focus as the choices open; -1 for none. */
    val chosen: Int = -1,
    /** A box, which Select toggles. */
    val box: Boolean = false,
    /** A heading, which takes no focus. */
    val heading: Boolean = false,
    /** A section that opens a screen of its own in place of rows. */
    val screen: Boolean = false,
)

/** What a television's Settings lists, read as it is now each time it is asked. */
internal interface TvSettingsContent {
    val sections: List<TvRow>

    fun rows(section: Int): List<TvRow>
}

internal enum class TvPanel {
    Sections,
    Rows,
    Choices,
}

/** The panel with focus on the left; on the right, dimmed unless [rightActive], what it opens. */
internal data class TvPanels(val left: TvPanel, val right: TvPanel?, val rightActive: Boolean)

/** What a key did, beyond moving focus within the panel that has it. */
internal sealed interface TvStep {
    data object None : TvStep

    /** Focus goes to [TvSettingsNav.focus], in the panel that now has it. */
    data object Moved : TvStep

    data class Open(val section: Int) : TvStep

    data class Toggle(val row: Int) : TvStep

    data class Choose(val choice: Int) : TvStep
}

/**
 * Settings on a television, after Roku's: the sections (level 0), a section's rows (1) and a row's
 * choices (2). The focused panel is on the left at levels 0 and 1, with what its focused row opens
 * dimmed beside it; at level 2 the choices on the right take focus. Up and Down move focus within a
 * list by themselves; [up], [down], [left] and [right] move it within a grid of choices.
 */
internal class TvSettingsNav(private val content: TvSettingsContent, section: Int = 0) {
    var level by mutableIntStateOf(0)
        private set

    var section by mutableIntStateOf(section)
        private set

    private var rowAt by mutableIntStateOf(0)
    private var choiceAt by mutableIntStateOf(0)

    /** The row of the section's that is focused or open; the last while fewer rows remain. */
    val row: Int
        get() = rowAt.coerceAtMost(rows().lastIndex).coerceAtLeast(0)

    private fun rows() = content.rows(section)

    private fun open(): TvRow? = rows().getOrNull(row)

    /** The index focus belongs on, in the panel that has it. */
    val focus: Int
        get() =
            when (level) {
                0 -> section
                1 -> row
                else -> choiceAt
            }

    /** Whether the open choices are a grid, whose moves this class makes. */
    val grid: Boolean
        get() = level == 2 && (open()?.columns ?: 1) > 1

    val panels: TvPanels
        get() =
            when (level) {
                0 ->
                    TvPanels(
                        TvPanel.Sections,
                        TvPanel.Rows.takeIf {
                            content.sections.getOrNull(section)?.screen == false &&
                                rows().isNotEmpty()
                        },
                        rightActive = false,
                    )
                1 ->
                    TvPanels(
                        TvPanel.Rows,
                        TvPanel.Choices.takeIf { (open()?.choices ?: 0) > 0 },
                        rightActive = false,
                    )
                else -> TvPanels(TvPanel.Rows, TvPanel.Choices, rightActive = true)
            }

    /** Settings, then the open section's title, then the open row's. */
    val crumbs: List<String>
        get() =
            listOfNotNull(
                "Settings",
                content.sections.getOrNull(section)?.title.takeIf { level > 0 },
                open()?.title.takeIf { level > 1 },
            )

    /** Focus has come to [index] of the panel that has it, as Up or Down moved it there. */
    fun focused(index: Int) {
        when (level) {
            0 -> section = index
            1 -> rowAt = index
            else -> choiceAt = index
        }
    }

    /**
     * The row at level 1 or 2 now stands at [index], as a moved Home row does; its focus follows.
     */
    fun rowMoved(index: Int) {
        rowAt = index
    }

    fun right(): TvStep =
        when (level) {
            0 -> enterSection()
            1 -> enterRow()
            else -> gridMove(1, sideways = true)
        }

    fun select(): TvStep =
        when (level) {
            0 -> enterSection()
            1 -> {
                val open = open()
                when {
                    open == null -> TvStep.None
                    open.choices > 0 -> enterRow()
                    open.box -> TvStep.Toggle(row)
                    else -> TvStep.None
                }
            }
            else -> TvStep.Choose(choiceAt)
        }

    /** Moves out from a list, or from a grid's first column; within a grid, a column left. */
    fun left(): TvStep {
        if (grid && choiceAt % columns() > 0) return gridMove(-1, sideways = true)
        return if (back()) TvStep.Moved else TvStep.None
    }

    fun up(): TvStep = if (grid) gridMove(-columns(), sideways = false) else TvStep.None

    fun down(): TvStep = if (grid) gridMove(columns(), sideways = false) else TvStep.None

    /** Moves a level out; false at the sections, which Back leaves. */
    fun back(): Boolean {
        if (level == 0) return false
        level--
        return true
    }

    private fun columns() = open()?.columns ?: 1

    private fun enterSection(): TvStep {
        val at = content.sections.getOrNull(section) ?: return TvStep.None
        if (at.screen) return TvStep.Open(section)
        val first = rows().indexOfFirst { !it.heading }
        if (first < 0) return TvStep.None
        rowAt = first
        level = 1
        return TvStep.Moved
    }

    private fun enterRow(): TvStep {
        val open = open() ?: return TvStep.None
        if (open.choices == 0) return TvStep.None
        choiceAt = open.chosen.takeIf { it in 0 until open.choices } ?: 0
        level = 2
        return TvStep.Moved
    }

    private fun gridMove(by: Int, sideways: Boolean): TvStep {
        if (!grid) return TvStep.None
        val count = open()?.choices ?: 0
        var to = choiceAt + by
        // Down onto a shorter last line with nothing under it lands on that line's last choice.
        if (!sideways && by > 0 && to >= count && choiceAt / columns() < (count - 1) / columns())
            to = count - 1
        val sameLine = to / columns() == choiceAt / columns()
        if (to !in 0 until count || (sideways && !sameLine)) return TvStep.None
        choiceAt = to
        return TvStep.Moved
    }
}
