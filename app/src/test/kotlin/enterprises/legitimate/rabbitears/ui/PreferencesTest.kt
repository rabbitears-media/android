package enterprises.legitimate.rabbitears.ui

import enterprises.legitimate.rabbitears.ui.AccountRow.Admin
import enterprises.legitimate.rabbitears.ui.AccountRow.Delete
import enterprises.legitimate.rabbitears.ui.AccountRow.Leave
import enterprises.legitimate.rabbitears.ui.AccountRow.Password
import enterprises.legitimate.rabbitears.ui.AccountRow.Pin
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Account
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Browsing
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Downloads
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Friends
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Household
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Playback
import enterprises.legitimate.rabbitears.ui.PreferenceSection.ThisPhone
import enterprises.legitimate.rabbitears.ui.PreferenceSection.ThisTv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferencesTest {
    @Test
    fun anAdultSeesThreeGroupsEachAlphabetical() {
        assertEquals(
            listOf(
                listOf(Browsing, Downloads, Playback),
                listOf(Account, Friends, Household, ThisPhone),
            ),
            PreferenceSection.groups(downloads = true, kid = false, household = true),
        )
        assertEquals(
            listOf(FooterRow.Credits, FooterRow.Troubleshooting, FooterRow.WhatsNew),
            FooterRow.entries,
        )
    }

    @Test
    fun downloadsShowsOnlyWhereTheDeviceKeepsThem() {
        assertEquals(
            listOf(
                listOf(Browsing, Playback),
                listOf(Account, Friends, Household, ThisPhone),
            ),
            PreferenceSection.groups(downloads = false, kid = false, household = true),
        )
    }

    @Test
    fun aKidSeesBrowsingPlaybackAndAccountAlone() {
        assertEquals(
            listOf(listOf(Browsing, Playback), listOf(Account)),
            PreferenceSection.groups(downloads = true, kid = true, household = true),
        )
        assertEquals(
            listOf(listOf(Browsing, Playback), listOf(Account)),
            PreferenceSection.groups(downloads = false, kid = true, household = false),
        )
    }

    @Test
    fun aTelevisionHasNoDownloadsOrFriendsAndAKidThereHasAccountAlone() {
        assertEquals(
            listOf(listOf(Browsing, Playback), listOf(Account, Household, ThisTv)),
            PreferenceSection.groups(downloads = true, kid = false, household = true, tv = true),
        )
        assertEquals(
            listOf(listOf(Browsing, Playback), listOf(Account)),
            PreferenceSection.groups(downloads = true, kid = true, household = true, tv = true),
        )
    }

    @Test
    fun householdShowsOnlyForAnAdultWithOne() {
        assertEquals(
            listOf(listOf(Browsing, Downloads, Playback), listOf(Account, Friends, ThisPhone)),
            PreferenceSection.groups(downloads = true, kid = false, household = false),
        )
        assertEquals(
            listOf(listOf(Browsing, Playback), listOf(Account, ThisTv)),
            PreferenceSection.groups(downloads = true, kid = false, household = false, tv = true),
        )
    }

    @Test
    fun theDeviceInUseIsNamedForWhatItIs() {
        assertEquals("This device", ThisPhone.title)
        assertEquals("This TV", ThisTv.title)
    }

    /** The server's setting, the adult's own switch (null never chose) and whether it is a kid. */
    @Test
    fun theAvatarCardOffersTheSwitchToAdultsWhileTheServerAllowsGravatar() {
        fun controls(server: Boolean, kid: Boolean, switch: Boolean?) =
            AvatarControls.of(server, kid, switch)

        for (switch in listOf(true, false, null)) {
            assertEquals(
                "server off: no switch, always the colors",
                AvatarControls(gravatarSwitch = false, colors = true),
                controls(server = false, kid = false, switch = switch),
            )
            assertEquals(
                "a kid has no switch whatever the server and the field say",
                AvatarControls(gravatarSwitch = false, colors = true),
                controls(server = true, kid = true, switch = switch),
            )
        }
        assertEquals(
            AvatarControls(gravatarSwitch = true, colors = false),
            controls(server = true, kid = false, switch = true),
        )
        assertEquals(
            "an adult who never chose has it on",
            AvatarControls(gravatarSwitch = true, colors = false),
            controls(server = true, kid = false, switch = null),
        )
        assertEquals(
            AvatarControls(gravatarSwitch = true, colors = true),
            controls(server = true, kid = false, switch = false),
        )
    }

    @Test
    fun friendsOpensItsOwnRouteAndTheRestOpenPreferencesPages() {
        assertEquals(Route.Friends, Friends.route)
        PreferenceSection.entries
            .filter { it != Friends }
            .forEach { assertEquals(Route.Preferences(it), it.route) }
    }

    @Test
    fun aVisitingAdultLeavesInPlaceOfPin() {
        assertEquals(
            listOf(Password, Pin, Delete),
            AccountRow.shown(visiting = false, admin = false),
        )
        assertEquals(
            listOf(Password, Leave, Delete),
            AccountRow.shown(visiting = true, admin = false),
        )
    }

    @Test
    fun onlyAnAdminHasAdmin() {
        assertEquals(
            listOf(Password, Pin, Admin, Delete),
            AccountRow.shown(visiting = false, admin = true),
        )
        assertEquals(
            listOf(Password, Leave, Admin, Delete),
            AccountRow.shown(visiting = true, admin = true),
        )
    }

    @Test
    fun aRowTakesFocusBackOnlyOnTheScreenItOpenedFrom() {
        val links = OpenedLinks()
        val playback = Route.Preferences(Playback)
        val browsing = Route.Preferences(Browsing)
        links.opened(playback, "Skip")
        assertFalse(links.takes(browsing, "Skip"))
        assertFalse(links.takes(playback, "Other"))
        assertTrue(links.takes(playback, "Skip"))
        assertFalse("taking it forgets it", links.takes(playback, "Skip"))
    }

    @Test
    fun theLastRowOpenedFromAScreenIsTheOneItRemembers() {
        val links = OpenedLinks()
        links.opened(null, "A")
        links.opened(null, "B")
        assertFalse(links.takes(null, "A"))
        assertTrue(links.takes(null, "B"))
    }
}
