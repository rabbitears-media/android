package enterprises.legitimate.rabbitears.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvSettingsNavTest {
    private class Content(
        override val sections: List<TvRow>,
        private val rows: Map<String, List<TvRow>>,
    ) : TvSettingsContent {
        override fun rows(section: Int) = rows[sections[section].title].orEmpty()
    }

    private val content =
        Content(
            listOf(
                TvRow("Browsing"),
                TvRow("Playback"),
                TvRow("Account"),
                TvRow("This TV"),
                TvRow("Credits", screen = true),
            ),
            mapOf(
                "Browsing" to listOf(TvRow("Hide kids’ content", box = true)),
                "Playback" to
                    listOf(
                        TvRow("Autoplay", box = true),
                        TvRow("Skip forward", choices = 4, chosen = 2),
                        TvRow("Skip back", choices = 4),
                    ),
                "Account" to
                    listOf(
                        TvRow("Helga", heading = true),
                        TvRow("Use Gravatar", box = true),
                        TvRow("Monogram color", choices = 10, columns = 4, chosen = 5),
                    ),
                "This TV" to listOf(TvRow("Remember profile", box = true)),
            ),
        )

    private fun at(section: Int, row: Int? = null, choice: Int? = null): TvSettingsNav {
        val nav = TvSettingsNav(content)
        nav.focused(section)
        if (row == null) return nav
        nav.right()
        nav.focused(row)
        if (choice == null) return nav
        nav.right()
        nav.focused(choice)
        return nav
    }

    @Test
    fun theSectionsShowTheFocusedSectionsRowsDimmedOnTheRight() {
        val nav = TvSettingsNav(content)
        assertEquals(TvPanels(TvPanel.Sections, TvPanel.Rows, rightActive = false), nav.panels)
        assertEquals(listOf("Settings"), nav.crumbs)
        nav.focused(1)
        assertEquals(1, nav.section)
        assertEquals(TvPanel.Rows, nav.panels.right)
    }

    @Test
    fun aSectionThatOpensAScreenOrHasNoRowsHasNoRightPanel() {
        assertNull(at(4).panels.right)
        val empty = TvSettingsNav(Content(listOf(TvRow("Browsing")), emptyMap()))
        assertNull(empty.panels.right)
        assertEquals(TvStep.None, empty.right())
        assertEquals(0, empty.level)
    }

    @Test
    fun rightOrSelectOnASectionMovesInFocusingItsFirstRowPastAHeading() {
        val right = at(1)
        assertEquals(TvStep.Moved, right.right())
        assertEquals(1, right.level)
        assertEquals(0, right.focus)
        assertEquals(TvPanels(TvPanel.Rows, null, rightActive = false), right.panels)
        right.focused(1)
        assertEquals(TvPanels(TvPanel.Rows, TvPanel.Choices, rightActive = false), right.panels)
        assertEquals(listOf("Settings", "Playback"), right.crumbs)

        val select = at(2)
        assertEquals(TvStep.Moved, select.select())
        assertEquals(1, select.level)
        assertEquals(1, select.focus)
    }

    @Test
    fun aSectionWithAScreenOpensItAndStaysAtTheSections() {
        val nav = at(4)
        assertEquals(TvStep.Open(4), nav.right())
        assertEquals(TvStep.Open(4), nav.select())
        assertEquals(0, nav.level)
    }

    @Test
    fun aBoxHasNoRightPanelAndSelectTogglesItWithoutMovingIn() {
        val nav = at(1, row = 0)
        assertNull(nav.panels.right)
        assertEquals(TvStep.Toggle(0), nav.select())
        assertEquals(TvStep.None, nav.right())
        assertEquals(1, nav.level)
    }

    @Test
    fun aRowWithChoicesMovesInOnItsCurrentChoice() {
        val nav = at(1, row = 1)
        assertEquals(TvStep.Moved, nav.select())
        assertEquals(2, nav.level)
        assertEquals(2, nav.focus)
        assertEquals(TvPanels(TvPanel.Rows, TvPanel.Choices, rightActive = true), nav.panels)
        assertEquals(listOf("Settings", "Playback", "Skip forward"), nav.crumbs)

        val none = at(1, row = 2)
        none.right()
        assertEquals(0, none.focus)
    }

    @Test
    fun choosingSavesAndTheListStaysOpen() {
        val nav = at(1, row = 1, choice = 3)
        assertEquals(TvStep.Choose(3), nav.select())
        assertEquals(2, nav.level)
        assertEquals(3, nav.focus)
    }

    @Test
    fun leftOrBackMovesOutOneLevelReturningFocusToWhereItCameFrom() {
        val left = at(1, row = 2, choice = 1)
        assertEquals(TvStep.Moved, left.left())
        assertEquals(1, left.level)
        assertEquals(2, left.focus)
        assertEquals(TvStep.Moved, left.left())
        assertEquals(0, left.level)
        assertEquals(1, left.focus)

        val back = at(2, row = 2, choice = 0)
        assertTrue(back.back())
        assertEquals(1, back.level)
        assertEquals(2, back.focus)
        assertTrue(back.back())
        assertEquals(0, back.level)
        assertEquals(2, back.focus)
    }

    @Test
    fun backAndLeftAtTheSectionsDoNotMove() {
        val nav = at(3)
        assertFalse(nav.back())
        assertEquals(TvStep.None, nav.left())
        assertEquals(0, nav.level)
        assertEquals(3, nav.focus)
    }

    @Test
    fun theSwatchGridMovesInTwoDimensionsAndLeftLeavesFromItsFirstColumn() {
        // Ten swatches, four to a line: 0 1 2 3 / 4 5 6 7 / 8 9.
        val nav = at(2, row = 2)
        nav.right()
        assertTrue(nav.grid)
        assertEquals(5, nav.focus)
        assertEquals(TvStep.Moved, nav.up())
        assertEquals(1, nav.focus)
        assertEquals(TvStep.None, nav.up())
        assertEquals(TvStep.Moved, nav.right())
        assertEquals(2, nav.focus)
        nav.right()
        assertEquals(TvStep.None, nav.right())
        assertEquals(3, nav.focus)
        nav.down()
        assertEquals(7, nav.focus)
        // The shorter last line has nothing under 7: Down lands on its last swatch.
        assertEquals(TvStep.Moved, nav.down())
        assertEquals(9, nav.focus)
        assertEquals(TvStep.None, nav.down())
        assertEquals(TvStep.Moved, nav.up())
        assertEquals(5, nav.focus)
        assertEquals(TvStep.Moved, nav.left())
        assertEquals(4, nav.focus)
        assertEquals(TvStep.Moved, nav.down())
        assertEquals(8, nav.focus)
        nav.right()
        assertEquals(TvStep.None, nav.right())
        assertEquals(9, nav.focus)
        nav.left()
        assertEquals(TvStep.Moved, nav.left())
        assertEquals(1, nav.level)
        assertEquals(2, nav.focus)
    }

    @Test
    fun choosingASwatchKeepsFocusOnIt() {
        val nav = at(2, row = 2)
        nav.right()
        nav.down()
        assertEquals(TvStep.Choose(9), nav.select())
        assertEquals(2, nav.level)
        assertEquals(9, nav.focus)
    }

    @Test
    fun aListOfChoicesLeavesUpAndDownToFocusAndLeftAlwaysMovesOut() {
        val nav = at(1, row = 1, choice = 3)
        assertFalse(nav.grid)
        assertEquals(TvStep.None, nav.up())
        assertEquals(TvStep.None, nav.down())
        assertEquals(TvStep.Moved, nav.left())
        assertEquals(1, nav.level)
    }

    @Test
    fun aRowThatGoesAwayLeavesFocusOnTheLastRow() {
        val rows =
            mutableListOf(TvRow("Remember profile", box = true), TvRow("Skip PIN", box = true))
        val shrinking =
            object : TvSettingsContent {
                override val sections = listOf(TvRow("This TV"))

                override fun rows(section: Int) = rows
            }
        val nav = TvSettingsNav(shrinking)
        nav.right()
        nav.focused(1)
        rows.removeAt(1)
        assertEquals(0, nav.focus)
        assertEquals(TvStep.Toggle(0), nav.select())
    }

    @Test
    fun theSectionsOpenOnTheOneAScreenWasOpenedFrom() {
        assertEquals(4, TvSettingsNav(content, section = 4).focus)
    }

    @Test
    fun aRowThatMovesTakesTheFocusAndItsChoicesWithIt() {
        val nav = at(1, row = 1, choice = 1)
        nav.rowMoved(2)
        assertEquals(2, nav.level)
        assertEquals(2, nav.row)
        assertEquals(1, nav.focus)
        assertEquals(listOf("Settings", "Playback", "Skip back"), nav.crumbs)
    }
}
