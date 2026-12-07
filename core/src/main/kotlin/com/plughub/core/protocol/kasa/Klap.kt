package com.plughub.core.protocol.kasa

import com.plughub.core.driver.PlugException
import com.plughub.core.model.Credentials
import com.plughub.core.net.LanHttp
import com.plughub.core.net.await
import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import com.plughub.core.util.Redactor
import com.plughub.core.util.contentEqualsConstantTime
import com.plughub.core.util.md5
import com.plughub.core.util.sha1
import com.plughub.core.util.sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** KLAP v1 (Kasa IOT.KLAP) and v2 (Tapo / SMART.KLAP, or IOT with lv=2). */
enum class KlapVersion { V1, V2 }

/** Hash helpers. Reference: python-kasa transports/klaptransport.py. */
object KlapAuth {
    fun authHash(version: KlapVersion, username: String, password: String): ByteArray = when (version) {
        KlapVersion.V1 -> md5(md5(username.toByteArray()) + md5(password.toByteArray()))
        KlapVersion.V2 -> sha256(sha1(username.toByteArray()) + sha1(password.toByteArray()))
    }

    /** What the device returns in handshake1 to prove it knows our credentials. */
    fun handshake1Hash(version: KlapVersion, local: ByteArray, remote: ByteArray, auth: ByteArray): ByteArray = when (version) {
        KlapVersion.V1 -> sha256(local + auth)
        KlapVersion.V2 -> sha256(local + remote + auth)
    }

    /** What we send in handshake2. */
    fun handshake2Hash(version: KlapVersion, local: ByteArray, remote: ByteArray, auth: ByteArray): ByteArray = when (version) {
        KlapVersion.V1 -> sha256(remote + auth)
        KlapVersion.V2 -> sha256(remote + local + auth)
    }

    /**
     * Credentials devices accept before they are bound to an account, tried when the
     * user's own login doesn't match (python-kasa DEFAULT_CREDENTIALS).
     */
    val defaultCredentials: List<Pair<String, String>> = listOf(
        "kasa@tp-link.net" to "kasaSetup",
        "test@tp-link.net" to "test",
        "" to "",
    )
}

/** Per-session AES-CBC encryption with a sequence number baked into the IV. */
class KlapEncryptionSession(local: ByteArray, remote: ByteArray, auth: ByteArray) {
    private val key: ByteArray = sha256("lsk".toByteArray() + local + remote + auth).copyOf(16)
    private val iv: ByteArray
    var seq: Int
        private set
    private val sig: ByteArray = sha256("ldk".toByteArray() + local + remote + auth).copyOf(28)

    init {
        val full = sha256("iv".toByteArray() + local + remote + auth)
        iv = full.copyOf(12)
        seq = ByteBuffer.wrap(full, 28, 4).int
    }

    private fun ivFor(s: Int) = iv + ByteBuffer.allocate(4).putInt(s).array()

    /** Returns (signature || ciphertext, seq). */
    @Synchronized
    fun encrypt(msg: ByteArray): Pair<ByteArray, Int> {
        seq += 1
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivFor(seq)))
        val ct = c.doFinal(msg)
        val signature = sha256(sig + ByteBuffer.allocate(4).putInt(seq).array() + ct)
        return (signature + ct) to seq
    }

    fun isSigned(msg: ByteArray, s: Int): Boolean {
        if (msg.size < 32) return false
        val expected = sha256(sig + ByteBuffer.allocate(4).putInt(s).array() + msg.copyOfRange(32, msg.size))
        return expected.contentEqualsConstantTime(msg.copyOf(32))
    }

    fun decrypt(msg: ByteArray, s: Int): ByteArray {
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivFor(s)))
        return c.doFinal(msg, 32, msg.size - 32)
    }
}

/**
 * HTTP transport for KLAP: /app/handshake1, /app/handshake2, /app/request?seq=N with a
 * TP_SESSIONID cookie. Credentials are tried in order: user's, then setup defaults.
 */
class KlapTransport(
    private val deviceId: String,
    private val host: String,
    private val port: Int,
    private val version: KlapVersion,
    private val credentials: Credentials,
    private val log: ProtocolLog,
    private val client: OkHttpClient = LanHttp.client,
) {
    private val lock = Mutex()
    private var session: KlapEncryptionSession? = null
    private var cookie: String? = null
    private var expiresAt = 0L
    private val random = SecureRandom()
    private val secrets = credentials.secretValues()

    private val base get() = "http://$host:$port/app"

    private suspend fun post(url: String, body: ByteArray, withCookie: Boolean): Triple<Int, ByteArray, List<String>> =
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url(url)
                .post(body.toRequestBody("application/octet-stream".toMediaType()))
                .apply { if (withCookie) cookie?.let { header("Cookie", it) } }
                .build()
            client.newCall(req).await().use { r -> Triple(r.code, r.body.bytes(), r.headers("Set-Cookie")) }
        }

    private suspend fun handshake() {
        val local = ByteArray(16).also { random.nextBytes(it) }
        log.log(deviceId, LogDir.OUT, "KLAP handshake1 POST $base/handshake1")
        val (code1, body1, cookies) = post("$base/handshake1", local, withCookie = false)
        log.log(deviceId, LogDir.IN, "handshake1 HTTP $code1 (${body1.size} bytes)")
        if (code1 != 200 || body1.size < 48) throw PlugException.Offline("handshake1 failed: HTTP $code1")
        cookie = cookies.firstOrNull { it.startsWith("TP_SESSIONID") }?.substringBefore(';')
        val timeout = cookies.flatMap { it.split(';') }.map { it.trim() }
            .firstOrNull { it.startsWith("TIMEOUT=") }?.substringAfter('=')?.toLongOrNull() ?: 86_400L
        expiresAt = System.currentTimeMillis() + (timeout - 1200).coerceAtLeast(60) * 1000
        val remote = body1.copyOfRange(0, 16)
        val serverHash = body1.copyOfRange(16, 48)

        val candidates = buildList {
            if (!credentials.username.isNullOrEmpty() || !credentials.password.isNullOrEmpty()) {
                val u = credentials.username.orEmpty()
                add(u to credentials.password.orEmpty())
                // The app trims and lower-cases e-mails (python-kasa fallback).
                if (u.trim().lowercase() != u) add(u.trim().lowercase() to credentials.password.orEmpty())
            }
            addAll(KlapAuth.defaultCredentials)
        }
        val match = candidates.firstOrNull { (u, p) ->
            KlapAuth.handshake1Hash(version, local, remote, KlapAuth.authHash(version, u, p)).contentEqualsConstantTime(serverHash)
        } ?: run {
            throw if (credentials.username.isNullOrEmpty()) PlugException.NeedsLogin("KLAP: no default credentials matched")
            else PlugException.AuthFailed("KLAP: credentials don't match the device")
        }
        val auth = KlapAuth.authHash(version, match.first, match.second)
        log.log(deviceId, LogDir.INFO, if (match.first == credentials.username) "KLAP: account login accepted" else "KLAP: device accepted setup default credentials")
        val (code2, _, _) = post("$base/handshake2", KlapAuth.handshake2Hash(version, local, remote, auth), withCookie = true)
        log.log(deviceId, LogDir.IN, "handshake2 HTTP $code2")
        if (code2 != 200) throw PlugException.AuthFailed("handshake2 failed: HTTP $code2")
        session = KlapEncryptionSession(local, remote, auth)
    }

    /** Sends one JSON request and returns the decrypted JSON response. */
    suspend fun send(json: String): String = lock.withLock {
        repeat(2) { attempt ->
            if (session == null || System.currentTimeMillis() > expiresAt) handshake()
            val s = session!!
            val (payload, seq) = s.encrypt(json.toByteArray())
            log.log(deviceId, LogDir.OUT, Redactor.redact("KLAP seq=$seq $json", secrets))
            val (code, body, _) = post("$base/request?seq=$seq", payload, withCookie = true)
            if (code == 200 && s.isSigned(body, seq)) {
                val text = String(s.decrypt(body, seq))
                log.log(deviceId, LogDir.IN, Redactor.redact(text.take(2000), secrets))
                return text
            }
            log.log(deviceId, LogDir.ERROR, "KLAP request failed: HTTP $code (attempt ${attempt + 1}); re-handshaking")
            session = null
        }
        throw PlugException.Protocol("KLAP request kept failing")
    }

    fun reset() { session = null; cookie = null }
}
