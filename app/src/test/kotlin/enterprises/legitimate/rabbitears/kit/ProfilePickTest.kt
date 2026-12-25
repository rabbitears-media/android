package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Household
import java.time.OffsetDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProfilePickTest {
    private val server = FakeServer()
    private val app = AppModel(MemoryCredentialStore(), "Pixel 9", server.http)

    private suspend fun signedIn(vararg profiles: String) {
        val me = Json.me(1, *profiles)
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":$me}""")
        app.signIn("192.168.1.20", "helga@example.com", "pw")
    }

    @Test
    fun aRefusalIsWhatABlockThrewAsAnAppErrorAndNeverACancellation() = runBlocking {
        assertNull(refusal {})
        assertSame(AppError.WrongPin, refusal { throw AppError.WrongPin })
        assertEquals("Something went wrong.", refusal { error("boom") }?.message)
        try {
            refusal { throw CancellationException("left the screen") }
            fail("cancellation was swallowed")
        } catch (_: CancellationException) {}
    }

    @Test
    fun aProfileWithAPinAsksForItBeforeAnythingIsSent() = runBlocking {
        signedIn(Json.account("1", "Helga", hasPin = true))
        assertSame(Picked.NeedsPin, app.pickProfile(app.profiles.single()))
        assertTrue(server.called("POST /profiles/1/unlock").isEmpty())
    }

    @Test
    fun aProfileWithoutOneIsChosenAtOnce() = runBlocking {
        signedIn(Json.account("1", "Helga"))
        server.on("POST /profiles/1/unlock", 204)
        assertSame(Picked.Done, app.pickProfile(app.profiles.single()))
        assertEquals(AppModel.Phase.Browsing, app.phase)
    }

    @Test
    fun aPinSetSinceTheListLoadedIsAskedFor() = runBlocking {
        signedIn(Json.account("1", "Helga"))
        server.error("POST /profiles/1/unlock", 403, "pin_required")
        assertSame(Picked.NeedsPin, app.pickProfile(app.profiles.single()))
    }

    @Test
    fun anyOtherRefusalIsShown() = runBlocking {
        signedIn(Json.account("1", "Helga"))
        server.error("POST /profiles/1/unlock", 401, "unauthorized")
        val picked = app.pickProfile(app.profiles.single())
        assertEquals(AppError.SignedOut.message, (picked as Picked.Refused).message)
    }

    @Test
    fun theHouseholdChoiceReadsAsTheTwoScreensShowIt() = runBlocking {
        val two =
            """"households":[{"id":"1","name":"Jo’s house"},{"id":"7","name":"The Riveras"}]"""
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()},$two}""")
        server.on("POST /me/lock", 204)
        app.signIn("192.168.1.20", "jo@example.com", "pw")
        val (own, other) = app.households
        assertEquals("Jo’s house", own.title)
        assertEquals("The Riveras", other.title)
        assertEquals("Yours", app.householdSubtitle(own))
        assertEquals("Visiting", app.householdSubtitle(other))
        assertEquals("Which household is this TV in?", whichHouseholdTitle("TV"))
        assertEquals("Your choice will be remembered on this phone.", householdChoiceNote("phone"))

        server.error("PUT /me/household", 500, "internal", "Nope")
        assertEquals("Nope", app.chooseHouseholdOrMessage(other))
        assertEquals(AppModel.Phase.ChoosingHousehold, app.phase)
        assertNull(app.chooseHouseholdOrMessage(own))
        assertEquals(AppModel.Phase.ChoosingProfile, app.phase)
    }

    @Test
    fun theHouseholdLineNamesTheHouseholdByItsOwnNameElseItsOwners() = runBlocking {
        assertEquals("This device is in your household.", app.householdLine())
        val riveras =
            Json.me().replace(""""name":"Helga","adultId"""", """"name":"The Riveras","adultId"""")
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":$riveras}""")
        app.signIn("192.168.1.20", "helga@example.com", "pw")
        assertEquals("This device is in The Riveras.", app.householdLine())
        val unknown = Json.me().substringBefore(""","household":""") + "}"
        server.on("POST /auth/sign-in", 201, """{"token":"t2","me":$unknown}""")
        val visitor = AppModel(MemoryCredentialStore(), "Pixel 9", server.http)
        visitor.signIn("192.168.1.20", "helga@example.com", "pw")
        assertEquals("This device is in Helga’s household.", visitor.householdLine())
    }

    @Test
    fun aHouseholdIsNamedByItsOwnNameElseItsOwnersPossessive() {
        val at = OffsetDateTime.parse(Json.T)
        val riveras = Household("1", "The Riveras", "1", at, at)
        assertEquals("The Riveras", householdLabel(riveras, "Helga"))
        assertEquals("Helga’s household", householdLabel(null, "Helga"))
        assertEquals("Chris’ household", householdLabel(null, "Chris"))
        assertEquals("your household", householdLabel(null, null))
    }
}
