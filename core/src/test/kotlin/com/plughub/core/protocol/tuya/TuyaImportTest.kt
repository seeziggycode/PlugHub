package com.plughub.core.protocol.tuya

import com.plughub.core.model.Capability
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TuyaImportTest {
    private val devicesJson = """
    [
      {"name": "Desk strip", "id": "eb1234567890abcdefgh", "key": "a1b2c3d4e5f6g7h8", "mac": "aa:bb:cc:dd:ee:ff",
       "category": "pc", "product_name": "Power strip", "version": "3.4", "ip": "192.168.1.40",
       "mapping": {
         "1": {"code": "switch_1", "type": "Boolean", "values": {}},
         "2": {"code": "switch_2", "type": "Boolean", "values": {}},
         "3": {"code": "switch_3", "type": "Boolean", "values": {}},
         "7": {"code": "switch_usb1", "type": "Boolean", "values": {}},
         "9": {"code": "countdown_1", "type": "Integer", "values": {"unit":"s","min":0,"max":86400,"scale":0,"step":1}},
         "19": {"code": "cur_power", "type": "Integer", "values": {"unit":"W","min":0,"max":50000,"scale":1,"step":1}},
         "20": {"code": "cur_voltage", "type": "Integer", "values": {"unit":"V","min":0,"max":5000,"scale":1,"step":1}}
       }},
      {"name": "Old plug", "id": "0123456789abcdef0123", "key": "0123456789abcdef", "mac": "", "category": "cz"},
      {"name": "Hub child", "id": "x", "key": "y", "sub": true}
    ]
    """

    @Test fun parses_tinytuya_wizard_output() {
        val recs = TinyTuyaImport.parse(devicesJson)
        assertEquals(2, recs.size)
        val strip = recs[0]
        assertEquals("a1b2c3d4e5f6g7h8", strip.localKey)
        val map = strip.dpMap!!
        assertEquals(listOf("1", "2", "3", "7"), map.switchDps)
        assertEquals("USB", map.switchNames.last())
        assertEquals("19", map.powerDp)
        assertEquals(10.0, map.powerScale, 0.0)
        assertEquals(listOf("9"), map.countdownDps)
        val cfg = strip.toConfig()
        assertEquals("tuya:eb1234567890abcdefgh", cfg.id)
        assertEquals(4, cfg.channels)
        assertTrue(cfg.has(Capability.MULTI_OUTLET))
        assertTrue(cfg.has(Capability.METERING))
        assertEquals("aa:bb:cc:dd:ee:ff", cfg.mac)
        assertNull(recs[1].dpMap)
        assertEquals("3.3", recs[1].toConfig().protocolVersion)
    }

    @Test fun infers_layout_from_live_dps() {
        val map = TuyaDpMap.infer(mapOf("1" to JsonPrimitive(true), "9" to JsonPrimitive(0), "19" to JsonPrimitive(52)))
        assertEquals(listOf("1"), map.switchDps)
        assertEquals("19", map.powerDp)
        assertEquals(listOf("9"), map.countdownDps)
        assertEquals(5.2, map.toState(mapOf("19" to JsonPrimitive(52))).powerW!!, 0.0001)
    }

    @Test fun cloud_signature_matches_tuya_algorithm() {
        // Expected value computed independently with Python hmac/hashlib.
        val cloud = TuyaCloud("abcdefghijk", "0123456789abcdef0123456789abcdef", TuyaCloud.Region.AMERICA)
        val sig = cloud.sign("GET", "/v1.0/token?grant_type=1", "", 1700000000000, "", null)
        assertEquals(CLOUD_SIG, sig)
    }

    companion object {
        const val CLOUD_SIG = "28E8F1DB86527A8ABD42D76D40945189B91A545D7C19562AA06C357B6FC91804"
    }
}
