package com.plughub.core.protocol.http

import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.MdnsService
import com.plughub.core.driver.PlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.Credentials
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.ScheduleSpec
import com.plughub.core.protocol.esphome.EspHomeDriver
import com.plughub.core.protocol.generic.GenericHttpDriver
import com.plughub.core.protocol.shelly.ShellyDriver
import com.plughub.core.protocol.sonoff.SonoffDriver
import com.plughub.core.protocol.tasmota.TasmotaDriver
import com.plughub.core.protocol.wemo.WemoDriver
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HttpDriversTest {
    private fun server(handler: (RecordedRequest) -> MockResponse): MockWebServer =
        MockWebServer().apply {
            dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = handler(request) }
            start()
        }

    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    @Test fun shelly_gen1_probe_toggle_and_meter() = runBlocking {
        var on = false
        server { r ->
            when (r.url.encodedPath) {
                "/shelly" -> json("""{"type":"SHPLG-S","mac":"AABBCCDDEEFF","auth":false,"num_outputs":1}""")
                "/status" -> json("""{"relays":[{"ison":$on,"has_timer":false}],"meters":[{"power":42.5}]}""")
                "/relay/0" -> { on = r.url.queryParameter("turn") == "on"; json("""{"ison":$on}""") }
                else -> json("{}", 404)
            }
        }.use { s ->
            val d = ShellyDriver(ProtocolLog.NONE)
            val found = d.probe("127.0.0.1:${s.port}", DiscoveryEnv())
            // probe() builds http://<host>/shelly; with a port embedded in host it still resolves.
            assertEquals("shelly:aa:bb:cc:dd:ee:ff", found!!.stableId)
            val cfg = found.toConfig().copy(host = "127.0.0.1", port = s.port)
            d.setPower(cfg, true, 0)
            val st = d.getState(cfg)
            assertTrue(st.isOn(0))
            assertEquals(42.5, st.powerW!!, 0.0)
        }
    }

    @Test fun shelly_gen2_rpc_with_digest_auth() = runBlocking {
        var on = false
        server { r ->
            if (r.headers["Authorization"]?.startsWith("Digest") != true) {
                MockResponse.Builder().code(401)
                    .addHeader("WWW-Authenticate", "Digest qop=\"auth\", realm=\"shellyplusplugs-aabb\", nonce=\"60dc59c6\", algorithm=SHA-256").build()
            } else {
                val body = r.body!!.utf8()
                when {
                    body.contains("Switch.Set") -> { on = body.contains("\"on\":true"); json("""{"id":1,"result":{"was_on":false}}""") }
                    body.contains("Shelly.GetStatus") -> json("""{"id":1,"result":{"switch:0":{"id":0,"output":$on,"apower":7.25,"voltage":121.2,"current":0.06,"aenergy":{"total":1500.0}},"sys":{}}}""")
                    else -> json("""{"id":1,"error":{"code":-103,"message":"bad"}}""")
                }
            }
        }.use { s ->
            val d = ShellyDriver(ProtocolLog.NONE)
            val cfg = DeviceConfig(
                id = "shelly:x", brand = Brand.SHELLY, host = "127.0.0.1", port = s.port, name = "P", protocolVersion = "2",
                capabilities = setOf(Capability.POWER, Capability.METERING), credentials = Credentials(password = "pw"),
            )
            d.setPower(cfg, true, 0)
            val st = d.getState(cfg)
            assertTrue(st.isOn(0))
            assertEquals(7.25, st.powerW!!, 0.0)
            assertEquals(1.5, st.energyKwh!!, 0.0)
        }
    }

    @Test fun shelly_schedule_formats() {
        val spec = ScheduleSpec(7, 30, setOf(1, 2, 3, 4, 5), true)
        assertEquals("0 30 7 * * MON,TUE,WED,THU,FRI", ShellyDriver.cronFormat(spec))
        assertEquals(spec, ShellyDriver.cronParse("0 30 7 * * MON,TUE,WED,THU,FRI", true, 0))
        assertEquals("0730-01234-on", ShellyDriver.gen1Format(spec))
        assertEquals(spec, ShellyDriver.gen1Parse("0730-01234-on"))
    }

    @Test fun tasmota_multi_relay_and_password() = runBlocking {
        val power = mutableMapOf("POWER1" to "OFF", "POWER2" to "ON")
        server { r ->
            if (r.url.queryParameter("password") != "pw") return@server json("""{"WARNING":"Need user=<username>&password=<password>"}""", 401)
            val c = r.url.queryParameter("cmnd")!!
            when {
                c == "Status 0" -> json("""{"Status":{"DeviceName":"Strip","FriendlyName":["Strip"]},"StatusNET":{"Mac":"11:22:33:44:55:66"},"StatusSTS":{"POWER1":"OFF","POWER2":"ON"},"StatusSNS":{"ENERGY":{"Power":12}}}""")
                c == "Status 11" -> json("""{"StatusSTS":{"POWER1":"${power["POWER1"]}","POWER2":"${power["POWER2"]}"}}""")
                c == "Status 10" -> json("""{"StatusSNS":{"ENERGY":{"Power":12,"Voltage":230,"Current":0.05,"Total":3.2}}}""")
                c.startsWith("Power1 ") -> { power["POWER1"] = c.substringAfter(' ').uppercase(); json("""{"POWER1":"${power["POWER1"]}"}""") }
                else -> json("""{"Command":"Unknown"}""")
            }
        }.use { s ->
            val d = TasmotaDriver(ProtocolLog.NONE)
            var cfg = DeviceConfig(id = "tasmota:ip-x", brand = Brand.TASMOTA, host = "127.0.0.1", port = s.port, name = "Tasmota device", credentials = Credentials(password = "pw"))
            cfg = d.refine(cfg)
            assertEquals("tasmota:11:22:33:44:55:66", cfg.id)
            assertEquals(2, cfg.channels)
            assertTrue(cfg.has(Capability.METERING))
            d.setPower(cfg, true, 0)
            val st = d.getState(cfg)
            assertTrue(st.isOn(0) && st.isOn(1))
            assertEquals(12.0, st.powerW!!, 0.0)
            try {
                d.getState(cfg.copy(credentials = Credentials()))
                fail()
            } catch (_: PlugException.NeedsLogin) {
            }
        }
    }

    @Test fun tasmota_days() {
        assertEquals("0111110", TasmotaDriver.isoToTasmotaDays(setOf(1, 2, 3, 4, 5)))
        assertEquals(setOf(1, 2, 3, 4, 5), TasmotaDriver.tasmotaDaysToIso("0111110"))
        assertEquals(setOf(7, 6), TasmotaDriver.tasmotaDaysToIso("S-----S"))
    }

    @Test fun generic_http_state_parsing() {
        val base = DeviceConfig(id = "g", brand = Brand.GENERIC_HTTP, host = "h", name = "g")
        assertTrue(GenericHttpDriver.parseOn(base.copy(extras = mapOf(GenericHttpDriver.K_STATE_PATH to "relays.0.ison")), """{"relays":[{"ison":true}]}"""))
        assertTrue(GenericHttpDriver.parseOn(base.copy(extras = mapOf(GenericHttpDriver.K_STATE_REGEX to "state=(\\w+)")), "state=ON"))
        assertTrue(!GenericHttpDriver.parseOn(base.copy(extras = mapOf(GenericHttpDriver.K_STATE_PATH to "POWER")), """{"POWER":"OFF"}"""))
        assertTrue(GenericHttpDriver.parseOn(base, "on"))
    }

    @Test fun sonoff_lan_crypto_round_trip_and_mdns() {
        val (iv, ct) = SonoffDriver.encrypt("abcdef-1234", """{"switch":"on"}""")
        assertEquals("""{"switch":"on"}""", SonoffDriver.decrypt("abcdef-1234", iv, ct))
        val d = SonoffDriver(ProtocolLog.NONE).fromMdns(MdnsService("_ewelink._tcp", "eWeLink_1000abcdef", "10.0.0.4", 8081, mapOf("id" to "1000abcdef", "type" to "diy_plug", "encrypt" to "false")))!!
        assertEquals("sonoff:1000abcdef", d.stableId)
        assertEquals("diy", d.protocolVersion)
    }

    @Test fun esphome_ids_and_wemo_xml() {
        assertEquals("relay", EspHomeDriver.urlId("switch-relay"))
        assertEquals("Relay 1", EspHomeDriver.urlId("switch/Relay 1"))
        assertEquals("Desk", WemoDriver.tag("<root><friendlyName>Desk</friendlyName></root>", "friendlyName"))
    }
}
