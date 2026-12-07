package com.plughub.core.net

import com.plughub.core.util.md5
import com.plughub.core.util.sha256
import com.plughub.core.util.toHex
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.security.SecureRandom

/**
 * RFC 7616 HTTP Digest authentication (MD5 and SHA-256, qop=auth). Shelly Gen2+ uses
 * SHA-256 with user "admin". OkHttp has no built-in digest support.
 */
class DigestAuthenticator(private val user: String, private val password: String) : Authenticator {
    private var nc = 0

    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.request.header("Authorization")?.startsWith("Digest") == true) return null // already failed once
        val challenge = response.headers("WWW-Authenticate").firstOrNull { it.startsWith("Digest", ignoreCase = true) }
            ?: return null
        val params = parseChallenge(challenge)
        val header = buildHeader(
            params, response.request.method,
            response.request.url.encodedPath + (response.request.url.encodedQuery?.let { "?$it" } ?: ""),
        ) ?: return null
        return response.request.newBuilder().header("Authorization", header).build()
    }

    @Synchronized
    fun buildHeader(params: Map<String, String>, method: String, uri: String, cnonceOverride: String? = null): String? {
        val realm = params["realm"] ?: return null
        val nonce = params["nonce"] ?: return null
        val algorithm = params["algorithm"] ?: "MD5"
        val hash: (String) -> String = when (algorithm.uppercase()) {
            "SHA-256" -> { s -> sha256(s.toByteArray()).toHex() }
            "MD5" -> { s -> md5(s.toByteArray()).toHex() }
            else -> return null
        }
        val qop = params["qop"]?.split(",")?.map { it.trim() }?.firstOrNull { it == "auth" }
        val ha1 = hash("$user:$realm:$password")
        val ha2 = hash("$method:$uri")
        nc++
        val ncStr = "%08x".format(nc)
        val cnonce = cnonceOverride ?: ByteArray(8).also { SecureRandom().nextBytes(it) }.toHex()
        val responseHash = if (qop != null) hash("$ha1:$nonce:$ncStr:$cnonce:$qop:$ha2") else hash("$ha1:$nonce:$ha2")
        return buildString {
            append("Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", algorithm=$algorithm, response=\"$responseHash\"")
            if (qop != null) append(", qop=$qop, nc=$ncStr, cnonce=\"$cnonce\"")
            params["opaque"]?.let { append(", opaque=\"$it\"") }
        }
    }

    companion object {
        fun parseChallenge(header: String): Map<String, String> {
            val body = header.substringAfter(' ', "")
            val regex = Regex("(\\w+)=(\"([^\"]*)\"|([^,\\s]*))")
            return regex.findAll(body).associate { m ->
                m.groupValues[1].lowercase() to (m.groups[3]?.value ?: m.groupValues[4])
            }
        }
    }
}
