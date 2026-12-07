package com.plughub.core.protocol.tuya

import com.plughub.core.util.contentEqualsConstantTime
import com.plughub.core.util.md5
import com.plughub.core.util.toHex
import java.util.Base64

/** Supported Tuya local protocol versions. */
enum class TuyaVersion(val text: String, val number: Double) {
    V31("3.1", 3.1), V32("3.2", 3.2), V33("3.3", 3.3), V34("3.4", 3.4), V35("3.5", 3.5);

    val versionHeader: ByteArray get() = text.toByteArray() + ByteArray(12)
    val usesSessionKey get() = number >= 3.4

    companion object {
        fun parse(s: String?): TuyaVersion = entries.firstOrNull { it.text == s?.trim() } ?: V33
    }
}

class TuyaNegotiationException(msg: String) : Exception(msg)

/**
 * Stateful encoder/decoder for one connection: owns the sequence number and (for
 * 3.4/3.5) the negotiated session key. Mirrors tinytuya XenonDevice._encode_message /
 * _decode_payload / _negotiate_session_key.
 */
class TuyaProtocol(val version: TuyaVersion, localKey: String) {
    val realKey: ByteArray = localKey.toByteArray(Charsets.ISO_8859_1).also {
        require(it.size == 16) { "Tuya local key must be 16 characters" }
    }
    var sessionKey: ByteArray? = null
        private set
    private val activeKey: ByteArray get() = sessionKey ?: realKey
    var seq: Int = 1
        private set

    /** Builds a complete frame for [cmd] with JSON/binary [payload]. */
    fun encode(cmd: Int, payload: ByteArray, iv: ByteArray? = null): ByteArray {
        val s = seq++
        var p = payload
        return when {
            version.number >= 3.5 -> {
                if (cmd !in TuyaCmd.NO_PROTOCOL_HEADER) p = version.versionHeader + p
                if (iv != null) TuyaFrame.pack6699(s, cmd, p, activeKey, iv) else TuyaFrame.pack6699(s, cmd, p, activeKey)
            }
            version.number >= 3.4 -> {
                if (cmd !in TuyaCmd.NO_PROTOCOL_HEADER) p = version.versionHeader + p
                p = TuyaCrypto.ecbEncrypt(activeKey, p, pad = true)
                TuyaFrame.pack55aa(s, cmd, p, hmacKey = activeKey)
            }
            version.number >= 3.2 -> {
                p = TuyaCrypto.ecbEncrypt(realKey, p, pad = true)
                if (cmd !in TuyaCmd.NO_PROTOCOL_HEADER) p = version.versionHeader + p
                TuyaFrame.pack55aa(s, cmd, p)
            }
            cmd == TuyaCmd.CONTROL -> {
                // v3.1: only CONTROL is encrypted: "3.1" + md5[8:24] + base64(AES-ECB(json))
                val b64 = Base64.getEncoder().encode(TuyaCrypto.ecbEncrypt(realKey, p, pad = true))
                val pre = "data=".toByteArray() + b64 + "||lpv=3.1||".toByteArray() + realKey
                val digest = md5(pre).toHex().substring(8, 24)
                p = "3.1".toByteArray() + digest.toByteArray() + b64
                TuyaFrame.pack55aa(s, cmd, p)
            }
            else -> TuyaFrame.pack55aa(s, cmd, p)
        }
    }

    /** Unpacks a frame received from the device with the current key. */
    fun unpack(frame: ByteArray): TuyaMessage {
        val key = when {
            version.number >= 3.5 -> activeKey
            version.number >= 3.4 -> activeKey
            else -> null
        }
        return TuyaFrame.unpack(frame, key, hasRetcode = true)
    }

    /**
     * Turns a received message's payload into plain bytes (normally JSON). Returns an
     * empty array for empty acks.
     */
    fun decodePayload(msg: TuyaMessage, devType22: Boolean = false): ByteArray {
        var p = msg.payload
        if (p.isEmpty()) return p
        if (version.number == 3.4) {
            p = TuyaCrypto.ecbDecrypt(activeKey, p, unpad = true)
        }
        if (startsWith(p, "3.1".toByteArray())) {
            // "3.1" + 16 md5 chars + base64 ciphertext
            val b64 = p.copyOfRange(3 + 16, p.size)
            return TuyaCrypto.ecbDecrypt(realKey, Base64.getDecoder().decode(b64), unpad = true)
        }
        if (version.number >= 3.2) {
            if (startsWith(p, version.text.toByteArray())) {
                p = p.copyOfRange(15, p.size)
            } else if (devType22 && p.size % 16 != 0 && p.size > 15) {
                p = p.copyOfRange(15, p.size)
            }
            if (version.number < 3.4) {
                if (p.isNotEmpty() && p[0] == '{'.code.toByte()) return p
                if (p.size % 16 != 0) throw TuyaDecodeException("Encrypted payload has bad length ${p.size}")
                p = TuyaCrypto.ecbDecrypt(realKey, p, unpad = true)
            }
        }
        return p
    }

    // ---- 3.4 / 3.5 session key negotiation ----

    /** Step 1: frame carrying our 16-byte nonce. */
    fun negotiationStart(localNonce: ByteArray): ByteArray {
        require(localNonce.size == 16)
        sessionKey = null
        return encode(TuyaCmd.SESS_KEY_NEG_START, localNonce)
    }

    /**
     * Step 2/3: validates the device's reply (remote nonce + HMAC of our nonce), returns
     * the FINISH frame and installs the session key. The FINISH frame is encoded with
     * the real key, so it is built before the key switch.
     */
    fun negotiationFinish(resp: TuyaMessage, localNonce: ByteArray): ByteArray {
        if (resp.cmd != TuyaCmd.SESS_KEY_NEG_RESP) throw TuyaNegotiationException("Expected cmd 4, got ${resp.cmd}")
        if (!resp.integrityOk) throw TuyaNegotiationException("Integrity check failed: the local key is wrong")
        var p = resp.payload
        if (version.number == 3.4) p = TuyaCrypto.ecbDecrypt(realKey, p, unpad = true)
        if (p.size < 48) throw TuyaNegotiationException("Reply too short (${p.size} bytes)")
        val remoteNonce = p.copyOfRange(0, 16)
        val expected = TuyaCrypto.hmacSha256(realKey, localNonce)
        if (!expected.contentEqualsConstantTime(p.copyOfRange(16, 48))) {
            throw TuyaNegotiationException("Device's HMAC of our nonce is wrong: the local key is wrong")
        }
        val finish = encode(TuyaCmd.SESS_KEY_NEG_FINISH, TuyaCrypto.hmacSha256(realKey, remoteNonce))
        sessionKey = deriveSessionKey(version, realKey, localNonce, remoteNonce)
        return finish
    }

    companion object {
        fun deriveSessionKey(version: TuyaVersion, realKey: ByteArray, localNonce: ByteArray, remoteNonce: ByteArray): ByteArray {
            val x = ByteArray(16) { (localNonce[it].toInt() xor remoteNonce[it].toInt()).toByte() }
            return if (version.number >= 3.5) {
                TuyaCrypto.gcmCiphertextOnly(realKey, localNonce.copyOfRange(0, 12), x)
            } else {
                TuyaCrypto.ecbEncrypt(realKey, x, pad = false)
            }
        }

        private fun startsWith(a: ByteArray, prefix: ByteArray): Boolean =
            a.size >= prefix.size && prefix.indices.all { a[it] == prefix[it] }
    }
}
