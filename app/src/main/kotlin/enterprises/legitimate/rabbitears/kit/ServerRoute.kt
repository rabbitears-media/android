package enterprises.legitimate.rabbitears.kit

import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Where the signed-in server is reached now. Token-carrying requests are addressed to [key], the
 * address signed in at, which also keys what this device keeps for the session; [send] takes each
 * one to [origin]. A server is its [serverId] and [pin]; its address is a hint:
 * - [stored] over https is a public address, trusted as the platform trusts it.
 * - [stored] over http with a [pin] is a LAN address: requests go over TLS at its host and port,
 *   trusted by the pin alone, and streams over plain http there.
 * - [stored] over http without a pin is a plain-http session the person opted in to.
 */
class ServerRoute(
    val key: ServerEndpoint,
    val stored: ServerEndpoint = key,
    val serverId: String? = null,
    val pin: String? = null,
    private val rediscovery: Rediscovery? = null,
    /** Told a LAN-only server's new address, which replaces the stored one. */
    private val moved: (ServerEndpoint) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Where the server answers now: [stored], or the LAN address rediscovery last found. */
    @Volatile
    var at: ServerEndpoint = stored
        private set

    private val pinned: Boolean
        get() = pinnedAt(at)

    private fun pinnedAt(at: ServerEndpoint) = pin != null && !at.encrypted

    /** Where requests go now. */
    val origin: ServerEndpoint
        get() = if (pinned) at.tls else at

    /** The pin a TLS server at [host] and [port] must present, when that is where [origin] is. */
    fun pinFor(host: String, port: Int): String? = pin?.takeIf {
        pinned && bare(at.host) == bare(host) && at.port == port
    }

    private fun bare(host: String) = host.lowercase().removePrefix("[").removeSuffix("]")

    private val lock = Any()
    /** Counts finished rediscoveries, so a request knows whether one ran since it left. */
    @Volatile private var attempts = 0L
    private var found = false
    private var failedAt: Long? = null

    private val proving = Any()
    /** By origin: whether its Health last answered [serverId], and when it was asked. */
    private val verdicts = mutableMapOf<ServerEndpoint, Pair<Boolean, Long>>()
    /** Counts Health checks, so a caller knows whether one ran while it waited. */
    private var checks = 0L

    /**
     * Sends a request addressed to [key] to [origin]. What comes back is the server's when it is a
     * usable answer, or when Health at that origin answers [serverId]; the caller's giving up is
     * always its own. Anything else means the server is lost there: rediscovery looks for it, and
     * the request is sent once more where it was found when it surely never reached a server or is
     * a read. A write that something else answered is never sent again, since that may have passed
     * it on, and fails as [NotResent]; every request fails as [ServerLost] when the server is found
     * nowhere.
     */
    fun send(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!key.serves(request.url.toString())) return chain.proceed(request)
        val tried = attempts
        val was = at
        val sent = toward(request, was)
        try {
            val response = chain.proceed(sent)
            if (
                usable(response, request) ||
                    request.cacheControl.onlyIfCached ||
                    chain.call().isCanceled() ||
                    proves(was, answered = true) != false
            )
                return response
            response.close()
        } catch (e: IOException) {
            if (
                chain.call().isCanceled() ||
                    proves(was, answered = false) != false ||
                    !rediscover(tried)
            )
                throw e
            // A timeout may come after the server took the request, which a write must not repeat.
            if (!request.repeatable && timedOut(e)) throw e
            return chain.proceed(toward(request, at))
        }
        if (!rediscover(tried)) throw ServerLost(sent.url.host)
        if (!request.repeatable) throw NotResent(sent.url.host)
        return chain.proceed(toward(request, at))
    }

    private val Request.repeatable: Boolean
        get() = method == "GET" || method == "HEAD"

    /**
     * Whether Health at [at]'s origin answers [serverId], with the trust requests there get. A
     * verdict stands for [VERDICT_MS], and a check under way is waited for; but a call not
     * [answered] at all asks again after a proof, as a server that answered may since have moved.
     * Null, unasked, without the server's id and pin or outside a session, which has [rediscovery].
     */
    private fun proves(at: ServerEndpoint, answered: Boolean): Boolean? {
        val rediscovery = rediscovery ?: return null
        val id = serverId ?: return null
        val pin = pin ?: return null
        val where = if (pinnedAt(at)) at.tls else at
        val before = checks
        synchronized(proving) {
            verdicts[where]?.let { (proved, asked) ->
                val joined = checks != before
                if (clock() - asked < VERDICT_MS && (answered || !proved || joined)) return proved
            }
            val proved = runBlocking { rediscovery.proves(where, id, pin.takeIf { pinnedAt(at) }) }
            verdicts[where] = proved to clock()
            checks++
            return proved
        }
    }

    private fun toward(request: Request, at: ServerEndpoint): Request {
        val to = if (pinnedAt(at)) at.tls else at
        if (to == key) return request
        val url =
            request.url
                .newBuilder()
                .scheme(if (to.encrypted) "https" else "http")
                .host(bare(to.host))
                .port(to.port)
                .build()
        return request.newBuilder().url(url).build()
    }

    /**
     * Runs one rediscovery at a time. A request that left before the last one ended takes its
     * outcome instead of starting another, and after one that found nothing the next waits out
     * [RETRY_MS], so a burst of failing requests never loops.
     */
    private fun rediscover(tried: Long): Boolean =
        synchronized(lock) {
            if (attempts != tried) return found
            val rediscovery = rediscovery ?: return false
            val id = serverId ?: return false
            val pin = pin ?: return false
            failedAt?.let { if (clock() - it < RETRY_MS) return false }
            val next = runBlocking { rediscovery.find(id, pin, at.port) }
            found = next != null
            failedAt = if (found) null else clock()
            attempts++
            if (next != null) {
                at = next
                if (!stored.encrypted) moved(next)
            }
            found
        }

    /**
     * After rediscovery moved a public server to its LAN address, goes back to the public one once
     * it answers as this server. True when it did.
     */
    suspend fun returnToStored(http: OkHttpClient): Boolean {
        if (at == stored || !stored.encrypted || serverId == null) return false
        val health =
            try {
                stored.health(http, Rediscovery.PROBE_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
        if (health.serverId != serverId) return false
        at = stored
        return true
    }

    companion object {
        /** The signed-in server's route; one session at a time. */
        @Volatile var current: ServerRoute? = null

        /** How long after a rediscovery that found nothing the next may run. */
        const val RETRY_MS = 30_000L

        /** How long whether an origin answers Health as the server is taken as known. */
        const val VERDICT_MS = 15_000L

        /**
         * Whether [response] is one the caller can use: a 2xx whose Content-Type, when it names
         * one, is one [request]'s Accept, when it has one, takes. A proxy's or captive portal's
         * page is not.
         */
        fun usable(response: Response, request: Request): Boolean {
            if (!response.isSuccessful) return false
            val type = response.header("Content-Type")?.let(::mediaType) ?: return true
            val accept = request.header("Accept") ?: return true
            return accept.split(',').map(::mediaType).any { range ->
                range == "*/*" ||
                    range == type ||
                    (range.endsWith("/*") && type.startsWith(range.dropLast(1)))
            }
        }

        /** The type/subtype of a media type or range, without its parameters. */
        private fun mediaType(value: String) = value.substringBefore(';').trim().lowercase()

        private fun timedOut(error: Throwable): Boolean =
            generateSequence(error) { it.cause }.any { it is InterruptedIOException }
    }
}

/**
 * The server is not at [host], where something else answered or nothing did, and was not found
 * elsewhere.
 */
class ServerLost(host: String) : IOException("$host does not answer as the server")

/**
 * A write something other than the server answered at [host], held back although the server was
 * found elsewhere, where the next request goes: the server is reachable.
 */
class NotResent(host: String) :
    IOException("$host answered as something other than the server, which is elsewhere")

/** Starts a browse of the local network and reports each server found until the stop it returns. */
fun interface Browser {
    /** [port] is where the server was last reached, which a broadcast asks at. */
    fun browse(port: Int, found: (FoundServer) -> Unit): () -> Unit
}

/** Finds a server on the local network by its id. */
class Rediscovery(
    private val browser: Browser,
    private val http: OkHttpClient,
    private val windowMs: Long = WINDOW_MS,
) {
    /**
     * The LAN address, over plain http, of the first server found that presents [pin] over TLS and
     * answers health as [serverId]; null when none does within [windowMs]. A found server whose
     * advertised id differs is never asked.
     */
    suspend fun find(serverId: String, pin: String, port: Int): ServerEndpoint? {
        val candidates = Channel<FoundServer>(Channel.UNLIMITED)
        val stop = browser.browse(port) { candidates.trySend(it) }
        try {
            return coroutineScope {
                val match = CompletableDeferred<ServerEndpoint>()
                val probing = launch {
                    val asked = mutableSetOf<ServerEndpoint>()
                    for (found in candidates) {
                        if (found.id != null && found.id != serverId) continue
                        val at = found.endpoint.plain
                        if (!asked.add(at)) continue
                        launch { if (answers(at, serverId, pin)) match.complete(at) }
                    }
                }
                withTimeoutOrNull(windowMs) { match.await() }.also { probing.cancel() }
            }
        } finally {
            stop()
            candidates.close()
        }
    }

    private suspend fun answers(at: ServerEndpoint, serverId: String, pin: String): Boolean =
        proves(at.tls, serverId, pin)

    /**
     * Whether Health at [origin], asked with no token past the route, answers [serverId]; over TLS
     * with only [pin] trusted when given, else as the platform trusts it.
     */
    suspend fun proves(origin: ServerEndpoint, serverId: String, pin: String?): Boolean =
        try {
            val client = if (pin == null) http else http.newBuilder().trusting(pinned(pin)).build()
            origin.health(client, PROBE_MS).serverId == serverId
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }

    companion object {
        /** How long a browse looks for the server. */
        const val WINDOW_MS = 6_000L
        const val PROBE_MS = FoundServers.PROBE_MS
    }
}
