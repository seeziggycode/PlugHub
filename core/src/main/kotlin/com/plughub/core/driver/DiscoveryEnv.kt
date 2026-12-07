package com.plughub.core.driver

import com.plughub.core.model.Brand
import com.plughub.core.model.Credentials
import com.plughub.core.net.SubnetInfo
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** A service seen over mDNS. */
data class MdnsService(
    val serviceType: String,
    val name: String,
    val host: String,
    val port: Int,
    val txt: Map<String, String> = emptyMap(),
)

/** mDNS is platform-specific (Android NsdManager), so it is injected. */
fun interface MdnsBrowser {
    /** Emits services of [serviceType] (e.g. "_shelly._tcp") until the collector cancels. */
    fun browse(serviceType: String): Flow<MdnsService>

    companion object {
        val NONE = MdnsBrowser { emptyFlow() }
    }
}

/** Everything a driver may use while discovering. */
class DiscoveryEnv(
    val mdns: MdnsBrowser = MdnsBrowser.NONE,
    val subnet: SubnetInfo? = null,
    val log: ProtocolLog = ProtocolLog.NONE,
    /** Brand-wide credentials (e.g. one TP-Link account used for every Tapo plug). */
    val sharedCredentials: (Brand) -> Credentials? = { null },
    /** How long passive listeners (UDP broadcast, mDNS) stay open, in ms. */
    val listenMs: Long = 6_000,
)
