package com.plughub.core.protocol.matter

import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Needs
import com.plughub.core.model.PlugState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Detects Matter devices (_matter._tcp = already commissioned, _matterc._udp = ready
 * to pair) and points the user to Google Home. PlugHub deliberately isn't a Matter
 * controller.
 */
class MatterDetector : PlugDriver {
    override val brands = setOf(Brand.MATTER)

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = channelFlow {
        val seen = ConcurrentHashMap.newKeySet<String>()
        withTimeoutOrNull(env.listenMs) {
            merge(env.mdns.browse("_matter._tcp"), env.mdns.browse("_matterc._udp")).collect { svc ->
                if (!seen.add(svc.host)) return@collect
                val pairing = svc.serviceType.startsWith("_matterc")
                send(
                    DiscoveredDevice(
                        stableId = "matter:${svc.name}",
                        brand = Brand.MATTER,
                        host = svc.host,
                        port = svc.port,
                        name = svc.txt["DN"]?.ifBlank { null } ?: if (pairing) "Matter device ready to pair" else "Matter device",
                        capabilities = setOf(Capability.POWER),
                        needs = Needs.USE_GOOGLE_HOME,
                        source = "mDNS",
                    ),
                )
            }
        }
    }

    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? = null
    override suspend fun getState(device: DeviceConfig): PlugState = throw PlugException.Unsupported("Matter: use Google Home")
    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? = throw PlugException.Unsupported("Matter: use Google Home")
}
