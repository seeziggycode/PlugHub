package com.plughub.core.protocol.tuya

import com.plughub.core.net.LenientJson
import kotlinx.serialization.Serializable

/** What a Tuya device announces in its UDP broadcast. */
@Serializable
data class TuyaBroadcast(
    val ip: String? = null,
    val gwId: String? = null,
    val active: Int? = null,
    val encrypt: Boolean? = null,
    val productKey: String? = null,
    val version: String? = null,
    val mac: String? = null,
    val name: String? = null,
)

/** Decodes the UDP broadcasts Tuya devices send on 6666 (plain), 6667 (AES-ECB) and 7000 (v3.5, AES-GCM). */
object TuyaDiscoveryCodec {
    /** Returns the JSON text, or null if this isn't a Tuya broadcast. Mirrors tinytuya udp_helper.decrypt_udp. */
    fun decode(data: ByteArray): String? = runCatching {
        if (data.size < 16) return null
        val prefix = ((data[0].toInt() and 0xff) shl 24) or ((data[1].toInt() and 0xff) shl 16) or
            ((data[2].toInt() and 0xff) shl 8) or (data[3].toInt() and 0xff)
        when (prefix) {
            TuyaFrame.PREFIX_55AA -> {
                val msg = TuyaFrame.unpack(data, null, hasRetcode = true)
                val p = msg.payload
                if (p.isNotEmpty() && p.first() == '{'.code.toByte() && p.last() == '}'.code.toByte()) {
                    String(p)
                } else {
                    String(TuyaCrypto.ecbDecrypt(TuyaCrypto.UDP_KEY, p, unpad = true))
                }
            }
            TuyaFrame.PREFIX_6699 -> {
                val msg = TuyaFrame.unpack(data, TuyaCrypto.UDP_KEY, hasRetcode = null)
                String(msg.payload).trimEnd('\u0000')
            }
            else -> String(TuyaCrypto.ecbDecrypt(TuyaCrypto.UDP_KEY, data, unpad = true))
        }
    }.getOrNull()

    fun parse(data: ByteArray): TuyaBroadcast? {
        val text = decode(data) ?: return null
        return runCatching { LenientJson.decodeFromString(TuyaBroadcast.serializer(), text) }.getOrNull()
            ?.takeIf { !it.gwId.isNullOrEmpty() }
    }

    /** Broadcast to port 7000 that asks v3.5 devices to announce themselves. */
    fun requestDevInfo(myIp: String, iv: ByteArray = TuyaCrypto.randomBytes(12)): ByteArray {
        val body = """{"from":"app","ip":"$myIp"}""".toByteArray()
        return TuyaFrame.pack6699(0, TuyaCmd.REQ_DEVINFO, body, TuyaCrypto.UDP_KEY, iv)
    }
}
