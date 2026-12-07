package com.plughub.core.discovery

import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.model.Brand
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.protocol.demo.DemoDriver
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {
    private fun d(id: String, host: String, brand: Brand = Brand.TUYA) =
        DiscoveredDevice(stableId = id, brand = brand, host = host, name = "x", source = "t")

    @Test fun identified_device_replaces_placeholders_at_same_host() {
        val m = LinkedHashMap<String, DiscoveredDevice>()
        DiscoveryCoordinator.merge(m, d("unknown:10.0.0.5", "10.0.0.5", Brand.UNKNOWN))
        DiscoveryCoordinator.merge(m, d("tuya:ip-10.0.0.5", "10.0.0.5"))
        assertEquals(setOf("tuya:ip-10.0.0.5"), m.keys)
        DiscoveryCoordinator.merge(m, d("tuya:abc", "10.0.0.5"))
        assertEquals(setOf("tuya:abc"), m.keys)
        DiscoveryCoordinator.merge(m, d("unknown:10.0.0.5", "10.0.0.5", Brand.UNKNOWN))
        assertEquals(setOf("tuya:abc"), m.keys)
    }

    @Test fun ip_change_updates_host() {
        val m = LinkedHashMap<String, DiscoveredDevice>()
        DiscoveryCoordinator.merge(m, d("shelly:aa", "10.0.0.5", Brand.SHELLY))
        DiscoveryCoordinator.merge(m, d("shelly:aa", "10.0.0.9", Brand.SHELLY))
        assertEquals("10.0.0.9", m["shelly:aa"]!!.host)
    }

    @Test fun demo_discovery_finds_all_demo_plugs() = runBlocking {
        val c = DiscoveryCoordinator(listOf(DemoDriver(ProtocolLog.NONE)))
        val last = c.run(DiscoveryEnv(), sweep = false).last()
        assertEquals(DemoDriver.demoDevices().size, last.size)
    }

    @Test fun tips_mention_web_page() {
        val tips = DiscoveryCoordinator.identificationTips(DiscoveryCoordinator.unknown("10.0.0.7", setOf(80)))
        assertTrue(tips.first().contains("http://10.0.0.7"))
    }
}
