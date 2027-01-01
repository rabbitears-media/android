package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.BuildConfig
import enterprises.legitimate.rabbitears.api.apis.AuthApi
import enterprises.legitimate.rabbitears.api.apis.CollectionsApi
import enterprises.legitimate.rabbitears.api.apis.DiscoverApi
import enterprises.legitimate.rabbitears.api.apis.DownloadsApi
import enterprises.legitimate.rabbitears.api.apis.EventsApi
import enterprises.legitimate.rabbitears.api.apis.ItemsApi
import enterprises.legitimate.rabbitears.api.apis.LibrariesApi
import enterprises.legitimate.rabbitears.api.apis.MediaApi
import enterprises.legitimate.rabbitears.api.apis.MusicApi
import enterprises.legitimate.rabbitears.api.apis.PlaybackApi
import enterprises.legitimate.rabbitears.api.apis.PlaylistsApi
import enterprises.legitimate.rabbitears.api.apis.ProfilesApi
import enterprises.legitimate.rabbitears.api.apis.RequestsApi
import enterprises.legitimate.rabbitears.api.apis.StationsApi
import enterprises.legitimate.rabbitears.api.apis.SyncApi
import enterprises.legitimate.rabbitears.api.apis.SystemApi
import enterprises.legitimate.rabbitears.api.apis.TogetherApi
import enterprises.legitimate.rabbitears.api.apis.YoutubeApi
import enterprises.legitimate.rabbitears.api.infrastructure.ClientError
import enterprises.legitimate.rabbitears.api.infrastructure.ClientException
import enterprises.legitimate.rabbitears.api.infrastructure.RequestConfig
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.infrastructure.ServerError
import enterprises.legitimate.rabbitears.api.infrastructure.ServerException
import enterprises.legitimate.rabbitears.api.models.Error
import java.io.File
import java.io.IOException
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.buffer
import okio.sink

/**
 * The generated client for one server, signed in as the device when [token] is given. Calls block,
 * so run them through [call], which reports device_locked to [onLocked] before rethrowing it.
 */
class Api(
    val endpoint: ServerEndpoint,
    val token: String?,
    /** Without the device token, for what must never carry it. */
    val base: OkHttpClient = shared,
    private val onLocked: () -> Unit = {},
    /**
     * Told when a call finds no server: an IOException, which [ServerRoute] also makes of an answer
     * that is not the server's; never the server's own answer of any status, nor [NotResent].
     */
    private val onUnreachable: () -> Unit = {},
) {
    /**
     * Whether the server has answered a [call], an error included; an answer from the disk cache
     * says nothing of it, nor does one [ServerRoute] finds is not the server's.
     */
    var answered by mutableStateOf(false)
        private set

    /**
     * Carries the device token, for requests outside the generated client such as artwork. With a
     * token, every request to [endpoint] goes where [ServerRoute.current] says, trusted as it says.
     */
    val http: OkHttpClient =
        base
            .newBuilder()
            .apply {
                interceptors().add(0, OpenEnums.Guard)
                interceptors()
                    .add(
                        1,
                        Interceptor { chain ->
                            val flight = InFlight.current.get()
                            flight?.add(chain.call())
                            chain.proceed(chain.request()).also {
                                if (flight != null && it.cacheResponse == null) answered = true
                            }
                        },
                    )
                interceptors()
                    .add(
                        2,
                        Interceptor { chain ->
                            val request = chain.request()
                            val headers = authorization(request.url.toString())
                            chain.proceed(
                                if (headers.isEmpty()) request
                                else
                                    request
                                        .newBuilder()
                                        .apply { headers.forEach { (k, v) -> header(k, v) } }
                                        .build(),
                            )
                        },
                    )
                if (token != null) {
                    interceptors()
                        .add(
                            3,
                            Interceptor { chain ->
                                ServerRoute.current?.takeIf { it.key == endpoint }?.send(chain)
                                    ?: chain.proceed(chain.request())
                            },
                        )
                    sslSocketFactory(routeSockets, routeTrust)
                    hostnameVerifier(routeTrust.hosts)
                }
            }
            .build()

    /**
     * The device token's header for [url], which only this server's own origin (scheme, host and
     * port) is given. The only place the token is attached to a request.
     */
    fun authorization(url: String): Map<String, String> =
        if (token != null && endpoint.serves(url)) mapOf("Authorization" to "Bearer $token")
        else emptyMap()

    val auth by lazy { AuthApi(endpoint.api, http) }
    val collections by lazy { CollectionsApi(endpoint.api, http) }
    val discover by lazy { DiscoverApi(endpoint.api, http) }
    val downloads by lazy { DownloadsApi(endpoint.api, http) }
    val events by lazy { EventsApi(endpoint.api, http) }
    val items by lazy { ItemsApi(endpoint.api, http) }
    val libraries by lazy { LibrariesApi(endpoint.api, http) }
    val media by lazy { MediaApi(endpoint.api, http) }
    val music by lazy { MusicApi(endpoint.api, http) }
    val playback by lazy { PlaybackApi(endpoint.api, http) }
    val playlists by lazy { PlaylistsApi(endpoint.api, http) }
    val profiles by lazy { ProfilesApi(endpoint.api, http) }
    val requests by lazy { RequestsApi(endpoint.api, http) }
    val stations by lazy { StationsApi(endpoint.api, http) }
    val sync by lazy { SyncApi(endpoint.api, http) }
    val system by lazy { SystemApi(endpoint.api, http) }
    val together by lazy { TogetherApi(endpoint.api, http) }
    val youtube by lazy { YoutubeApi(endpoint.api, http) }
    val lenient by lazy { Lenient(this) }

    /**
     * Sends the queued client errors after a signed-in call succeeds; reports a signed-in answer
     * the app could not read. A cancellation returns at once and cancels the requests [block] has
     * made, so none holds a thread or the server's slot.
     */
    suspend fun <T> call(block: Api.() -> T): T =
        try {
            coroutineScope {
                val flight = InFlight()
                val work = async(Dispatchers.IO) { flight.run { this@Api.block() } }
                try {
                    work.await()
                } catch (e: CancellationException) {
                    flight.cancel()
                    throw e
                }
            }
                .also { if (token != null) ClientErrors.shared?.send(this) }
        } catch (e: Exception) {
            if (e is IOException && e !is NotResent) onUnreachable()
            if (ApiError.from(e)?.code == "device_locked") onLocked()
            if (token != null && ClientErrors.undecoded(e)) ClientErrors.shared?.unread(e)
            throw e
        }

    /**
     * Writes the answer to a generated operation's request [config] into [file], deleting it on any
     * failure; a refusal throws what the operation would. A body this large would be copied whole
     * to a temp file by the generated client, left behind when the copy fails.
     */
    fun download(config: RequestConfig<*>, file: File) {
        val url =
            (endpoint.api + config.path)
                .toHttpUrl()
                .newBuilder()
                .apply {
                    config.query.forEach { (name, values) ->
                        values.forEach { addQueryParameter(name, it) }
                    }
                }
                .build()
        val request =
            Request.Builder()
                .url(url)
                .cacheControl(CacheControl.Builder().noStore().build())
                .apply { config.headers.forEach { (name, value) -> header(name, value) } }
                .build()
        try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw refusal(response)
                file.sink().buffer().use { it.writeAll(response.body.source()) }
            }
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    private fun refusal(response: Response): Exception {
        val body = response.body.string()
        val code = response.code
        val headers = response.headers.toMultimap()
        return if (code in 400..499)
            ClientException(
                "Client error : $code ${response.message}",
                code,
                ClientError<Any?>(response.message, body, code, headers),
            )
        else
            ServerException(
                "Server error : $code ${response.message} $body",
                code,
                ServerError<Any?>(response.message, body, code, headers),
            )
    }

    /**
     * The bytes at a server path, such as `/api/v2/artwork/w500/abc.jpg`, with the status; when
     * [kept], only what the disk cache holds, which answers 504 without it.
     */
    fun bytes(path: String, kept: Boolean = false): Fetched = runCatching {
        val request =
            Request.Builder()
                .url(endpoint.resolve(path))
                .apply { if (kept) cacheControl(CacheControl.FORCE_CACHE) }
                .build()
        http.newCall(request).execute().use {
            Fetched(it.code, if (it.isSuccessful) it.body.bytes() else null)
        }
    }
        .getOrDefault(Fetched(null, null))

    companion object {
        /** What every request to the server carries, set once at launch from [identity]. */
        @Volatile var clientHeaders: Map<String, String> = emptyMap()

        /**
         * [client] is the set of screens the app runs as, one of the server's client names; the API
         * version is the server release this build is built for.
         */
        fun identity(appVersion: String, deviceModel: String, client: String) =
            mapOf(
                "X-Client-Version" to appVersion,
                "X-Device-Model" to deviceModel,
                "X-Client-Name" to client,
                "X-Client-Api-Version" to BuildConfig.API_VERSION,
            )

        /** The server's name for the screens shown: a television's, a tablet's or a phone's. */
        fun clientName(tv: Boolean, tablet: Boolean): String =
            when {
                tv -> "android-tv"
                tablet -> "android-tablet"
                else -> "android-phone"
            }

        /** `Google Pixel 9`, but `OnePlus 12` where the model already names its maker. */
        fun deviceModel(manufacturer: String, model: String): String =
            if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"

        /** Every other client is built from this one, so each request it sends names the app. */
        val shared: OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    chain.proceed(
                        chain
                            .request()
                            .newBuilder()
                            .apply { clientHeaders.forEach { (k, v) -> header(k, v) } }
                            .build(),
                    )
                }
                .build()

        /** The signed-in server's key where its route pins it, the platform's trust elsewhere. */
        private val routeTrust by lazy {
            PinnedTrust(
                KeyCheck { host, port, pin ->
                    ServerRoute.current?.pinFor(host, port)?.let { it == pin }
                },
            )
        }

        /**
         * The one factory of every token-carrying client, which pools connections only with a
         * client of the same factory: the context makes a new one at each ask.
         */
        private val routeSockets by lazy { routeTrust.context.socketFactory }

        /** Builds the TLS stack a token-carrying client needs, for a thread that may wait on it. */
        fun prepare() {
            routeSockets
        }

        /**
         * With a disk cache for artwork. The server's JSON carries nothing to revalidate it by, so
         * the cache would only write each answer and evict artwork for it.
         */
        fun cached(dir: File, bytes: Long = CACHE_BYTES): OkHttpClient =
            shared
                .newBuilder()
                .cache(Cache(dir, bytes))
                .addNetworkInterceptor { chain ->
                    val response = chain.proceed(chain.request())
                    if (response.body.contentType()?.subtype?.endsWith("json") == true)
                        response.newBuilder().header("Cache-Control", "no-store").build()
                    else response
                }
                .build()

        const val CACHE_BYTES = 256L * 1024 * 1024
    }
}

/**
 * The requests one [Api.call] block makes on its thread, which OkHttp stops only by [Call.cancel]:
 * an interrupt leaves a blocked read waiting.
 */
private class InFlight {
    private val calls = mutableListOf<Call>()
    private var cancelled = false

    @Synchronized
    fun add(call: Call) {
        if (cancelled) call.cancel() else calls += call
    }

    @Synchronized
    fun cancel() {
        cancelled = true
        calls.forEach(Call::cancel)
    }

    /** Runs [block] with its requests tracked; a failure after [cancel] is that cancellation. */
    fun <T> run(block: () -> T): T {
        current.set(this)
        try {
            return block()
        } catch (e: Exception) {
            if (cancelled) throw CancellationException("The call was cancelled.", e)
            throw e
        } finally {
            current.remove()
        }
    }

    companion object {
        val current = ThreadLocal<InFlight>()
    }
}

/** The server's shared error shape, read from a generated client exception. */
data class ApiError(
    val status: Int,
    val code: String,
    override val message: String,
    /** Seconds from a 429's Retry-After. */
    val retryAfter: Int? = null,
    /** The request fields a 400 names, each with the server's words for it. */
    val fields: Map<String, String> = emptyMap(),
    /** With off_air, when the station's next program starts. */
    val resumesAt: OffsetDateTime? = null,
) : Exception(message) {
    companion object {
        fun from(error: Throwable): ApiError? {
            val (status, body, headers) =
                when (error) {
                    is ApiError -> return error
                    is ClientException ->
                        (error.response as? ClientError<*>).let {
                            Triple(error.statusCode, it?.body as? String, it?.headers)
                        }
                    is ServerException ->
                        (error.response as? ServerError<*>).let {
                            Triple(error.statusCode, it?.body as? String, it?.headers)
                        }
                    else -> return null
                }
            val retry = headers?.entries?.firstOrNull { it.key.equals("retry-after", true) }
            val retryAfter = retry?.value?.firstOrNull()?.toIntOrNull()
            val decoded = body?.let {
                runCatching {
                    Serializer.kotlinxSerializationJson.decodeFromString(Error.serializer(), it)
                }
                    .getOrNull()
            }
            val code = body?.let { text(it, "code") }
            return decoded?.let {
                ApiError(
                    status,
                    code ?: it.code.value,
                    it.message,
                    retryAfter,
                    it.fields.orEmpty().associate { f -> f.field to f.message },
                    it.resumesAt,
                )
            }
                // An optional field that does not read costs the code and words nothing.
                ?: ApiError(
                    status,
                    code ?: "internal",
                    body?.let { text(it, "message") } ?: "The server answered $status.",
                    retryAfter,
                )
        }

        /** A string field of [body] as the server sent it, one this build's spec lacks included. */
        private fun text(body: String, name: String): String? = runCatching {
            Serializer.kotlinxSerializationJson
                .parseToJsonElement(body)
                .jsonObject[name]
                ?.jsonPrimitive
                ?.takeIf { it.isString }
                ?.content
        }
            .getOrNull()
    }
}
