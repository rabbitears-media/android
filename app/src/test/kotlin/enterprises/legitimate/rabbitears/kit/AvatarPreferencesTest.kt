package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.SyncActionBatch
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Avery, an adult, and Sam, a kid, each saving their own avatar settings through the queue. */
class AvatarPreferencesTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val downloads = DownloadStore(Files.createTempDirectory("downloads").toFile())
    private val sent = mutableListOf<SyncActionBatch>()

    @After
    fun tearDown() = runBlocking {
        fixture.remove()
        downloads.wipe()
    }

    private fun me(active: Int) =
        Json.me(1, Json.account("\"1\"", "Avery"), Json.account("\"3\"", "Sam", kind = "kid"))
            .replace("\"1\"", "\"${uid(1)}\"")
            .replace("\"3\"", "\"${uid(3)}\"")
            .replace("\"activeProfileId\":1", "\"activeProfileId\":\"${uid(active)}\"")

    /** The household restored with the server out of reach, as [active] when it is Avery or Sam. */
    private suspend fun app(active: Int): AppModel {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.account(3, "Sam", kind = "kid")
            }
            .close()
        fixture.keepMe(me(active))
        store.server = "https://192.168.1.20"
        store.token = "t1"
        server.before = { throw IOException("connection refused") }
        val app =
            AppModel(store, "Pixel 9", server.http, downloads, replicaDirectory = fixture.directory)
        app.restore()
        if (app.phase == AppModel.Phase.ChoosingProfile)
            app.choose(app.profiles.single { it.id == uid(active) })
        return app
    }

    /** The server back and accepting each action sent, which [sent] keeps. */
    private suspend fun reconnect(app: AppModel, active: Int) {
        server.on("GET /me", body = me(active))
        server.respond = { request ->
            when {
                request.url.encodedPath.endsWith("/sync/actions") ->
                    ActionQueueCase.answer(
                        ActionQueueCase.decode(
                                Buffer().also { request.body!!.writeTo(it) }.readUtf8(),
                            )
                            .also { synchronized(sent) { sent += it } },
                    )
                request.url.encodedPath.endsWith("/sync/changes") -> 200 to SyncFixture.diff(1)
                else -> null
            }
        }
        server.before = {}
        app.reconnect()
        app.sync!!.engine.catchUp()
    }

    private fun bodies() = synchronized(sent) { sent.flatMap { b -> b.actions } }

    @Test
    fun aKidSavesTheirOwnColorAtOnceAndTheServerIsToldOnceItIsBack() = runBlocking {
        val app = app(active = 3)
        val sam = app.activeProfile!!
        assertEquals(uid(3), sam.id)

        app.setPreferences(sam, color = "#2e6b5b")

        assertEquals("#2E6B5B", app.activeProfile!!.color)
        reconnect(app, active = 3)
        val action = bodies().single()
        assertEquals("PUT", action.method.value)
        assertEquals("/profiles/${uid(3)}/preferences", action.path)
        assertTrue("${action.body}", """"color":"#2E6B5B"""" in "${action.body}")
    }

    @Test
    fun anAdultSendsTheirGravatarSwitchAndNothingElse() = runBlocking {
        val app = app(active = 1)
        reconnect(app, active = 1)

        app.setPreferences(app.activeProfile!!, useGravatar = false)
        app.sync!!.engine.catchUp()

        val action = bodies().single()
        assertEquals("/profiles/${uid(1)}/preferences", action.path)
        assertTrue("${action.body}", """"useGravatar":false""" in "${action.body}")
        assertTrue("${action.body}", """"color":null""" in "${action.body}")
    }

    @Test
    fun anAdultTurnsGravatarOffAndOnAgainWithTheServerOutOfReach() = runBlocking {
        val app = app(active = 1)

        app.setPreferences(app.activeProfile!!, useGravatar = false)
        assertEquals(false, app.activeProfile!!.useGravatar)

        app.setPreferences(app.activeProfile!!, useGravatar = true)
        assertEquals(true, app.activeProfile!!.useGravatar)
    }
}
