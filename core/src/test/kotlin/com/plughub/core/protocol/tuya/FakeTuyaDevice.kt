package com.plughub.core.protocol.tuya

import com.plughub.core.net.LenientJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import kotlin.concurrent.thread

/**
 * A minimal simulated Tuya plug for tests: speaks the device side of protocol 3.1-3.5
 * (independently of the client code paths) and keeps a DP map.
 */
class FakeTuyaDevice(private val version: TuyaVersion, private val localKey: String) : AutoCloseable {
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort
    val dps = linkedMapOf<String, JsonElement>("1" to JsonPrimitive(false), "19" to JsonPrimitive(1234), "20" to JsonPrimitive(2301))
    private val realKey = localKey.toByteArray()
    @Volatile var connections = 0

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                connections++
                thread(isDaemon = true) { runCatching { serve(s) }; runCatching { s.close() } }
            }
        }
    }

    private fun InputStream.readN(n: Int): ByteArray {
        val b = ByteArray(n); var o = 0
        while (o < n) { val r = read(b, o, n - o); if (r < 0) throw java.io.EOFException(); o += r }
        return b
    }

    private fun serve(s: Socket) {
        val input = s.getInputStream()
        val out = s.getOutputStream()
        var key = realKey
        var seq = 100
        var localNonce = ByteArray(16)
        val remoteNonce = "fedcba9876543210".toByteArray()
        while (true) {
            val first = input.readN(4)
            val hl = TuyaFrame.headerLength(first)
            val header = first + input.readN(hl - 4)
            val frame = header + input.readN(TuyaFrame.totalLength(header) - hl)
            val k = if (version.number >= 3.4) key else null
            val msg = TuyaFrame.unpack(frame, k, hasRetcode = false)
            check(msg.integrityOk) { "client frame failed integrity check" }
            var p = msg.payload
            when {
                version.number == 3.4 -> p = TuyaCrypto.ecbDecrypt(key, p)
                version.number in 3.2..3.3 -> {
                    if (p.size >= 15 && String(p, 0, 3) == version.text) p = p.copyOfRange(15, p.size)
                    p = TuyaCrypto.ecbDecrypt(realKey, p)
                }
                version == TuyaVersion.V31 && msg.cmd == TuyaCmd.CONTROL -> {
                    p = TuyaCrypto.ecbDecrypt(realKey, Base64.getDecoder().decode(p.copyOfRange(19, p.size)))
                }
            }
            if (version.number >= 3.4 && p.size >= 15 && String(p, 0, 3) == version.text) p = p.copyOfRange(15, p.size)

            fun reply(cmd: Int, json: String, withHeader: Boolean) {
                var body = json.toByteArray()
                val frameOut = when {
                    version.number >= 3.5 -> {
                        if (withHeader) body = version.versionHeader + body
                        TuyaFrame.pack6699(seq++, cmd, body, key, retcode = 0)
                    }
                    version.number >= 3.4 -> {
                        if (withHeader) body = version.versionHeader + body
                        TuyaFrame.pack55aa(seq++, cmd, if (body.isEmpty()) body else TuyaCrypto.ecbEncrypt(key, body), key, retcode = 0)
                    }
                    version.number >= 3.2 -> {
                        if (body.isNotEmpty()) body = TuyaCrypto.ecbEncrypt(realKey, body)
                        if (withHeader && body.isNotEmpty()) body = version.versionHeader + body
                        TuyaFrame.pack55aa(seq++, cmd, body, retcode = 0)
                    }
                    else -> TuyaFrame.pack55aa(seq++, cmd, body, retcode = 0)
                }
                out.write(frameOut); out.flush()
            }

            fun statusJson(): String = if (version.number >= 3.4) buildJsonObject {
                put("protocol", 4); put("t", 1700000000)
                putJsonObject("data") { put("dps", JsonObject(dps)) }
            }.toString() else buildJsonObject { put("devId", "dev"); put("dps", JsonObject(dps)) }.toString()

            when (msg.cmd) {
                TuyaCmd.SESS_KEY_NEG_START -> {
                    localNonce = p.copyOf(16)
                    val body = remoteNonce + TuyaCrypto.hmacSha256(realKey, localNonce)
                    val f = if (version.number >= 3.5) TuyaFrame.pack6699(seq++, TuyaCmd.SESS_KEY_NEG_RESP, body, realKey, retcode = 0)
                    else TuyaFrame.pack55aa(seq++, TuyaCmd.SESS_KEY_NEG_RESP, TuyaCrypto.ecbEncrypt(realKey, body), realKey, retcode = 0)
                    out.write(f); out.flush()
                }
                TuyaCmd.SESS_KEY_NEG_FINISH -> {
                    check(p.copyOf(32).contentEquals(TuyaCrypto.hmacSha256(realKey, remoteNonce))) { "bad finish hmac" }
                    key = TuyaProtocol.deriveSessionKey(version, realKey, localNonce, remoteNonce)
                }
                TuyaCmd.DP_QUERY, TuyaCmd.DP_QUERY_NEW -> reply(msg.cmd, statusJson(), withHeader = false)
                TuyaCmd.CONTROL, TuyaCmd.CONTROL_NEW -> {
                    val obj = LenientJson.parseToJsonElement(String(p)).jsonObject
                    val newDps = (obj["dps"] ?: obj["data"]?.jsonObject?.get("dps"))!!.jsonObject
                    dps.putAll(newDps)
                    reply(msg.cmd, "", withHeader = false) // ack
                    reply(TuyaCmd.STATUS, statusJson(), withHeader = true)
                }
                TuyaCmd.HEART_BEAT -> reply(TuyaCmd.HEART_BEAT, "", withHeader = false)
            }
        }
    }

    override fun close() { server.close() }
}
