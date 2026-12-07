package com.plughub.core.driver

/**
 * Failures a user can act on. [userMessage] is plain English and always says what to do
 * next; [message] may hold protocol detail for the diagnostics log.
 */
sealed class PlugException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    abstract val userMessage: String

    /** No answer from the device. */
    class Offline(detail: String, cause: Throwable? = null) : PlugException(detail, cause) {
        override val userMessage = "The plug didn't answer. Check that it's plugged in and on the same Wi-Fi as your phone, then try again."
    }

    /** Tuya device with no local key. */
    class NeedsKey(detail: String = "No local key") : PlugException(detail) {
        override val userMessage = "This plug needs its secret key before it can be controlled. Open the plug and tap \"Add key\"."
    }

    /** The key or password was rejected. */
    class BadKey(detail: String) : PlugException(detail) {
        override val userMessage = "The plug rejected its key. The key changes whenever the plug is re-paired in its app, so import a fresh key and try again."
    }

    class NeedsLogin(detail: String = "Login required") : PlugException(detail) {
        override val userMessage = "This plug needs a login. Open the plug and tap \"Sign in\" to enter it."
    }

    class AuthFailed(detail: String) : PlugException(detail) {
        override val userMessage = "The plug didn't accept the login. Check the e-mail and password (they're the ones from the plug's own app) and try again."
    }

    class Unsupported(detail: String) : PlugException(detail) {
        override val userMessage = "This plug doesn't support that. Nothing was changed."
    }

    class Protocol(detail: String, cause: Throwable? = null) : PlugException(detail, cause) {
        override val userMessage = "The plug sent an answer PlugHub didn't understand. Try again; if it keeps happening, copy the log from Diagnostics and check for an app update."
    }
}

/** Converts any failure into a [PlugException]. */
fun Throwable.asPlugException(): PlugException = when (this) {
    is PlugException -> this
    is java.net.SocketTimeoutException, is java.net.ConnectException, is java.net.NoRouteToHostException,
    is java.net.UnknownHostException, is java.io.EOFException, is java.net.SocketException ->
        PlugException.Offline(toString(), this)
    is kotlinx.coroutines.TimeoutCancellationException -> PlugException.Offline("Timed out", this)
    is java.io.IOException -> PlugException.Offline(toString(), this)
    else -> PlugException.Protocol(toString(), this)
}
