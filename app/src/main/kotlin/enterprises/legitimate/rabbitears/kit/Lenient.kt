package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.ClientError
import enterprises.legitimate.rabbitears.api.infrastructure.ClientException
import enterprises.legitimate.rabbitears.api.infrastructure.RequestConfig
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.infrastructure.ServerError
import enterprises.legitimate.rabbitears.api.infrastructure.ServerException
import enterprises.legitimate.rabbitears.api.models.AcceptRequest
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.Device
import enterprises.legitimate.rabbitears.api.models.DeviceLinkPoll
import enterprises.legitimate.rabbitears.api.models.Health
import enterprises.legitimate.rabbitears.api.models.Household
import enterprises.legitimate.rabbitears.api.models.Me
import enterprises.legitimate.rabbitears.api.models.ServerKey
import enterprises.legitimate.rabbitears.api.models.SignInRequest
import enterprises.legitimate.rabbitears.api.models.SignInResult
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * [config]'s request sent as the generated client sends it, through [api]'s client, with [body]'s
 * serializer for a body; its answer raw, or what the generated operation throws for an error
 * status.
 */
internal fun <I> raw(
    api: Api,
    config: RequestConfig<I>,
    body: KSerializer<I & Any>? = null,
): JsonObject {
    val url =
        api.endpoint.api
            .toHttpUrl()
            .newBuilder()
            .addEncodedPathSegments(config.path.trimStart('/'))
            .apply {
                config.query.forEach { (k, values) -> values.forEach { addQueryParameter(k, it) } }
            }
            .build()
    val content =
        config.body?.let {
            json.encodeToString(body!!, it).toRequestBody("application/json".toMediaType())
        }
    val request =
        Request.Builder()
            .url(url)
            .method(config.method.name, content)
            .apply { config.headers.forEach { (k, v) -> header(k, v) } }
            .build()
    return api.http.newCall(request).execute().use { response ->
        val text = response.body.string()
        val headers = response.headers.toMultimap()
        when (response.code) {
            in 200..299 -> json.parseToJsonElement(text).jsonObject
            in 400..499 ->
                throw ClientException(
                    "Client error : ${response.code} ${response.message}",
                    response.code,
                    ClientError<Any>(response.message, text, response.code, headers),
                )
            else ->
                throw ServerException(
                    "Server error : ${response.code} ${response.message} $text",
                    response.code,
                    ServerError<Any>(response.message, text, response.code, headers),
                )
        }
    }
}

private val json = Serializer.kotlinxSerializationJson

/** An answer to [operation] that did not read, not even the minimum its caller needs. */
class Unread(val operation: String, cause: Throwable) : Exception(cause.message, cause)

/**
 * Me, and the sign-in answers that carry it, read through the generated client whole when they
 * read, else on the minimum a launch or sign-in needs: the device, the account and the active
 * profile's id. Past those, a field that does not read takes its documented default, an optional
 * one is left out and a profile is dropped; the answer is reported to the server's Logs. One
 * without even the minimum throws [Unread].
 *
 * Health is read the same way, on its version alone: any other field that does not read is left
 * out, so a required one takes its default and an optional one is absent.
 */
class Lenient(private val api: Api) {
    fun readMe(): Me = read(raw(api, api.auth.getMeRequestConfig()), Me.serializer(), "getMe", ::me)

    /** Health, with the [Features] it lists, which its model lacks. */
    fun readHealth(): Pair<Health, Set<String>> {
        val raw = raw(api, api.system.getHealthRequestConfig())
        return read(raw, Health.serializer(), "getHealth", ::health) to Features.listed(raw)
    }

    fun readSignIn(signInRequest: SignInRequest): SignInResult =
        read(
            raw(api, api.auth.signInRequestConfig(signInRequest), SignInRequest.serializer()),
            SignInResult.serializer(),
            "signIn",
            ::signedIn,
        )

    fun readJoin(code: String, acceptRequest: AcceptRequest): SignInResult =
        read(
            raw(
                api,
                api.auth.acceptJoinRequestConfig(code, acceptRequest),
                AcceptRequest.serializer(),
            ),
            SignInResult.serializer(),
            "acceptJoin",
            ::signedIn,
        )

    fun readLinkPoll(linkId: String, token: String): DeviceLinkPoll =
        read(
            raw(api, api.auth.pollDeviceLinkRequestConfig(linkId, token)),
            DeviceLinkPoll.serializer(),
            "pollDeviceLink",
        ) { poll ->
            val signIn = poll["signIn"] as? JsonObject ?: return@read null
            signedIn(signIn)?.let { JsonObject(poll + ("signIn" to it)) }
        }

    private fun <T> read(
        raw: JsonObject,
        serializer: KSerializer<T>,
        operation: String,
        minimum: (JsonObject) -> JsonObject?,
    ): T =
        try {
            json.decodeFromJsonElement(serializer, raw)
        } catch (e: Exception) {
            val read =
                minimum(raw)
                    ?.let { runCatching { json.decodeFromJsonElement(serializer, it) } }
                    ?.getOrNull() ?: throw Unread(operation, e)
            ClientErrors.shared?.unread(e, operation)
            read
        }

    /** A sign-in answer with its Me on the minimum. */
    private fun signedIn(result: JsonObject): JsonObject? {
        val me = result["me"] as? JsonObject ?: return null
        return JsonObject(result + ("me" to (me(me) ?: return null)))
    }

    private fun me(raw: JsonObject): JsonObject? {
        fun <T> field(key: String, serializer: KSerializer<T>): T? =
            raw[key]?.let { decoded(it, serializer) }
        val me =
            Me(
                device = field("device", Device.serializer()) ?: return null,
                account = field("account", Account.serializer()) ?: return null,
                activeProfileId = field("activeProfileId", String.serializer()) ?: return null,
                profiles =
                    (raw["profiles"] as? JsonArray).orEmpty().mapNotNull {
                        decoded(it, Account.serializer())
                    },
                requests = field("requests", Boolean.serializer()) ?: false,
                gravatar = field("gravatar", Boolean.serializer()) ?: false,
                household = field("household", Household.serializer()),
                locked = field("locked", Boolean.serializer()),
                serverKey = field("serverKey", ServerKey.serializer()),
                skipSegments = field("skipSegments", Boolean.serializer()),
            )
        return json.encodeToJsonElement(Me.serializer(), me).jsonObject
    }

    private fun health(raw: JsonObject): JsonObject? {
        val version =
            raw["version"]?.takeIf { decoded(it, String.serializer()) != null } ?: return null
        var read =
            JsonObject(
                mapOf(
                    "status" to JsonPrimitive("ok"),
                    "version" to version,
                    "setupRequired" to JsonPrimitive(false),
                    "passwordReset" to JsonPrimitive(false),
                ),
            )
        val fields = Health.serializer().descriptor
        for (key in (0 until fields.elementsCount).map(fields::getElementName)) {
            val with = JsonObject(read + (key to (raw[key] ?: continue)))
            if (decoded(with, Health.serializer()) != null) read = with
        }
        return read
    }

    private fun <T> decoded(element: JsonElement, serializer: KSerializer<T>): T? = runCatching {
        json.decodeFromJsonElement(serializer, element)
    }
        .getOrNull()
}
