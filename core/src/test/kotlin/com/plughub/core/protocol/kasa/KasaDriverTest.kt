package com.plughub.core.protocol.kasa

import com.plughub.core.driver.PlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.Credentials
import com.plughub.core.model.DeviceConfig
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import java.nio.ByteBuffer
import kotlin.concurrent.thread

class KasaDriverTest {
    /** Legacy XOR plug on TCP. */
    @Test fun legacy_xor_toggle() = runBlocking {
        var relay = 0
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                s.use {
                    val input = it.getInputStream()
                    val len = ByteBuffer.wrap(input.readNBytes(4)).int
                    val req = KasaXor.decrypt(input.readNBytes(len))
                    val resp = when {
                        req.contains("set_relay_state") -> {
                            relay = if (req.contains("\"state\":1")) 1 else 0
                            """{"system":{"set_relay_state":{"err_code":0}}}"""
                        }
                        else -> """{"system":{"get_sysinfo":{"alias":"Lamp","relay_state":$relay,"mac":"50:C7:BF:01:02:03","feature":"TIM:ENE","led_off":0,"err_code":0}},"emeter":{"get_realtime":{"power_mw":15500,"voltage_mv":230000,"current_ma":70,"total_wh":1200,"err_code":0}}}"""
                    }
                    it.getOutputStream().write(KasaXor.encrypt(resp))
                }
            }
        }
        val dev = DeviceConfig(
            id = "kasa:50:c7:bf:01:02:03", brand = Brand.KASA, host = "127.0.0.1", port = server.localPort,
            name = "Lamp", protocolVersion = "xor", capabilities = setOf(com.plughub.core.model.Capability.POWER, com.plughub.core.model.Capability.METERING),
        )
        val d = KasaDriver(ProtocolLog.NONE)
        assertEquals(false, d.getState(dev).isOn(0))
        d.setPower(dev, true, 0)
        val st = d.getState(dev)
        assertEquals(true, st.isOn(0))
        assertEquals(15.5, st.powerW!!, 0.001)
        assertEquals(true, st.ledOn)
        server.close()
    }

    /** A Tapo plug speaking KLAP v2, simulated with MockWebServer. */
    private class FakeKlapDevice(val user: String, val pass: String) : Dispatcher() {
        val remote = ByteArray(16) { (it + 16).toByte() }
        var local = ByteArray(16)
        var session: KlapEncryptionSession? = null
        var on = false
        val auth get() = KlapAuth.authHash(KlapVersion.V2, user, pass)

        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = request.body?.toByteArray() ?: ByteArray(0)
            val path = request.url.encodedPath
            return when (path) {
                "/app/handshake1" -> {
                    local = body
                    MockResponse.Builder().code(200)
                        .addHeader("Set-Cookie", "TP_SESSIONID=ABC123;TIMEOUT=86400")
                        .body(Buffer().write(remote + KlapAuth.handshake1Hash(KlapVersion.V2, local, remote, auth))).build()
                }
                "/app/handshake2" -> {
                    if (!body.contentEquals(KlapAuth.handshake2Hash(KlapVersion.V2, local, remote, auth))) {
                        return MockResponse.Builder().code(403).build()
                    }
                    check(request.headers["Cookie"] == "TP_SESSIONID=ABC123")
                    session = KlapEncryptionSession(local, remote, auth)
                    MockResponse.Builder().code(200).build()
                }
                "/app/request" -> {
                    val seq = request.url.queryParameter("seq")!!.toInt()
                    val s = session!!
                    check(s.isSigned(body, seq))
                    val req = String(s.decrypt(body, seq))
                    val resp = if (req.contains("set_device_info")) {
                        on = req.contains("\"device_on\":true"); """{"error_code":0}"""
                    } else """{"error_code":0,"result":{"device_on":$on,"nickname":"TGFtcA==","model":"P100"}}"""
                    // The device encrypts with the same seq as the request.
                    val enc = KlapEncryptionSession(local, remote, auth)
                    var out: ByteArray
                    do { out = enc.encrypt(resp.toByteArray()).first } while (enc.seq != seq)
                    MockResponse.Builder().code(200).body(Buffer().write(out)).build()
                }
                else -> MockResponse.Builder().code(404).build()
            }
        }
    }

    private fun tapo(port: Int, creds: Credentials) = DeviceConfig(
        id = "tapo:aa:bb:cc:dd:ee:ff", brand = Brand.TAPO, host = "127.0.0.1", port = port, name = "Tapo",
        protocolVersion = "klap2", extras = mapOf(KasaDriver.EXTRA_FAMILY to "SMART"), credentials = creds,
    )

    @Test fun tapo_klap_v2_with_account_login() = runBlocking {
        val fake = FakeKlapDevice("me@example.com", "secret")
        MockWebServer().use { server ->
            server.dispatcher = fake
            server.start()
            val d = KasaDriver(ProtocolLog.NONE)
            val dev = tapo(server.port, Credentials(username = "me@example.com", password = "secret"))
            assertEquals(false, d.getState(dev).isOn(0))
            d.setPower(dev, true, 0)
            assertTrue(d.getState(dev).isOn(0))
            assertEquals("Lamp", d.refine(dev).name)
        }
    }

    @Test fun tapo_unbound_device_accepts_setup_defaults() = runBlocking {
        val fake = FakeKlapDevice("test@tp-link.net", "test")
        MockWebServer().use { server ->
            server.dispatcher = fake
            server.start()
            val st = KasaDriver(ProtocolLog.NONE).getState(tapo(server.port, Credentials()))
            assertEquals(false, st.isOn(0))
        }
    }

    @Test fun tapo_wrong_password_is_reported() = runBlocking {
        val fake = FakeKlapDevice("me@example.com", "secret")
        MockWebServer().use { server ->
            server.dispatcher = fake
            server.start()
            try {
                KasaDriver(ProtocolLog.NONE).getState(tapo(server.port, Credentials(username = "me@example.com", password = "nope")))
                fail("expected AuthFailed")
            } catch (_: PlugException.AuthFailed) {
            }
            try {
                KasaDriver(ProtocolLog.NONE).getState(tapo(server.port, Credentials()))
                fail("expected NeedsLogin")
            } catch (_: PlugException.NeedsLogin) {
            }
        }
    }
}
