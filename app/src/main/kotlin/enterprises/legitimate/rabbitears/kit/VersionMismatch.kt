package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.BuildConfig

/**
 * A server that answered, but with what this build can't use, named by the version its Health
 * gives.
 */
sealed class VersionMismatch {
    abstract val title: String
    abstract val detail: String

    /** The server is older than [ActionQueue.REPLAY_VERSION]. */
    data class ServerBehind(val host: String, val server: String) : VersionMismatch() {
        override val title = "This server needs an update"
        override val detail =
            "$host runs Rabbit Ears $server. This app needs ${ActionQueue.REPLAY_VERSION} or later."
    }

    /** The server refused this build as older than the oldest it supports, its floor. */
    data class ClientBehind(val host: String) : VersionMismatch() {
        override val title = "This app needs an update"
        override val detail =
            "$host no longer supports this version. Update Rabbit Ears to continue."
    }

    /**
     * The server is not too old, yet its answers don't read: one of the two is newer than the other
     * knows. A null [server] is a Health that answered but did not read either.
     */
    data class Differs(val host: String, val server: String?) : VersionMismatch() {
        override val title = "This app and the server don’t match"
        override val detail =
            (if (server != null) "$host runs Rabbit Ears $server; "
            else "$host runs a Rabbit Ears this app can’t read; ") +
                "this app was built for ${BuildConfig.API_VERSION}. Update whichever is older."
    }

    companion object {
        /** Whether [error] is the server's refusal of a build below its floor. */
        fun refusesClient(error: Throwable): Boolean =
            ApiError.from(error)?.let { it.status == 426 && it.code == "client_too_old" } == true

        /** Whether [version] is older than [floor], part by part; one that ends first is older. */
        fun precedes(version: String, floor: String): Boolean {
            val a = numbers(version)
            val b = numbers(floor)
            for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return a[i] < b[i]
            return a.size < b.size
        }

        private fun numbers(version: String) =
            version.split(".").map { part -> part.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
    }
}
