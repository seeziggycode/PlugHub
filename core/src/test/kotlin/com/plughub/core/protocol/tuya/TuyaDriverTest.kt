package com.plughub.core.protocol.tuya

import com.plughub.core.driver.PlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.Credentials
import com.plughub.core.model.DeviceConfig
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TuyaDriverTest {
    private val key = "0123456789abcdef"

    private fun config(port: Int, version: TuyaVersion, k: String = key) = DeviceConfig(
        id = "tuya:bf0123456789abcdefgh", brand = Brand.TUYA, host = "127.0.0.1", port = port, name = "Lamp",
        protocolVersion = version.text, extras = mapOf(TuyaDriver.EXTRA_DEVICE_ID to "bf0123456789abcdefgh"),
        credentials = Credentials(localKey = k),
    )

    private fun roundTrip(version: TuyaVersion) = runBlocking {
        FakeTuyaDevice(version, key).use { dev ->
            val driver = TuyaDriver(ProtocolLog.NONE)
            var cfg = config(dev.port, version)
            cfg = driver.refine(cfg)
            assertTrue("metering inferred", cfg.has(Capability.METERING))
            val s1 = driver.getState(cfg)
            assertEquals(false, s1.isOn(0))
            assertEquals(123.4, s1.powerW!!, 0.001)
            assertEquals(230.1, s1.voltageV!!, 0.001)
            val s2 = driver.setPower(cfg, true, 0)
            assertEquals(true, s2!!.isOn(0))
            assertEquals(JsonPrimitive(true), dev.dps["1"])
            assertEquals(true, driver.getState(cfg).isOn(0))
        }
    }

    @Test fun v31() = roundTrip(TuyaVersion.V31)
    @Test fun v33() = roundTrip(TuyaVersion.V33)
    @Test fun v34() = roundTrip(TuyaVersion.V34)
    @Test fun v35() = roundTrip(TuyaVersion.V35)

    @Test fun wrong_key_on_34_reports_bad_key() = runBlocking {
        FakeTuyaDevice(TuyaVersion.V34, key).use { dev ->
            try {
                TuyaDriver(ProtocolLog.NONE).getState(config(dev.port, TuyaVersion.V34, "ffffffffffffffff"))
                fail("expected BadKey")
            } catch (e: PlugException.BadKey) {
                // expected
            }
        }
    }

    @Test fun missing_key_reports_needs_key() = runBlocking {
        try {
            TuyaDriver(ProtocolLog.NONE).getState(config(1, TuyaVersion.V33).copy(credentials = Credentials()))
            fail("expected NeedsKey")
        } catch (e: PlugException.NeedsKey) {
            // expected
        }
    }
}
