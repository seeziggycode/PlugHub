package com.plughub.core.discovery

import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.PlugDriver
import com.plughub.core.model.Brand
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Needs
import com.plughub.core.net.Tcp
import com.plughub.core.util.LogDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Find my plugs": runs every driver's discovery (mDNS, SSDP, UDP listeners) in parallel
 * with a gentle subnet sweep, merging results as they arrive.
 */
class DiscoveryCoordinator(private val drivers: List<PlugDriver>) {

    /** Ports the sweep knocks on, and which drivers to try when one answers. */
    private val portHints: Map<Int, Set<Brand>> = mapOf(
        6668 to setOf(Brand.TUYA),
        9999 to setOf(Brand.KASA),
        8081 to setOf(Brand.SONOFF),
        49153 to setOf(Brand.WEMO),
        80 to setOf(Brand.SHELLY, Brand.TASMOTA, Brand.ESPHOME, Brand.KASA),
    )

    /**
     * Emits the accumulated, de-duplicated result list every time it changes.
     * [sweep] can be turned off (e.g. on metered or huge networks).
     */
    fun run(env: DiscoveryEnv, sweep: Boolean = true, concurrency: Int = 24): Flow<List<DiscoveredDevice>> = channelFlow {
        val results = LinkedHashMap<String, DiscoveredDevice>()
        val lock = Any()

        suspend fun add(d: DiscoveredDevice) {
            val snapshot = synchronized(lock) {
                if (merge(results, d)) results.values.toList() else null
            }
            if (snapshot != null) send(snapshot)
        }

        for (driver in drivers) launch {
            driver.discover(env)
                .catch { e -> env.log.log(null, LogDir.ERROR, "${driver.brands.first()} discovery failed: $e") }
                .collect { add(it) }
        }
        if (sweep && env.subnet != null) launch(Dispatchers.IO) {
            val sem = Semaphore(concurrency)
            coroutineScope {
                env.subnet.sweepHosts().map { host ->
                    async { sem.withPermit { sweepHost(host, env)?.let { add(it) } } }
                }.awaitAll()
            }
        }
    }.flowOn(Dispatchers.Default)

    /** Knocks on the hint ports of one host and fingerprints it. */
    suspend fun sweepHost(host: String, env: DiscoveryEnv): DiscoveredDevice? {
        val open = portHints.keys.filter { Tcp.isOpen(host, it, 350) }.toSet()
        if (open.isEmpty()) return null
        return fingerprint(host, open, env)
    }

    /** Tries the drivers suggested by [open] ports; returns an "unknown" result if none match. */
    suspend fun fingerprint(host: String, open: Set<Int>, env: DiscoveryEnv): DiscoveredDevice {
        val brands = open.flatMap { portHints[it].orEmpty() }.distinct()
        for (brand in brands) {
            val driver = drivers.firstOrNull { brand in it.brands } ?: continue
            val hit = runCatching { withTimeoutOrNull(4_000) { driver.probe(host, env) } }.getOrNull()
            if (hit != null) return hit.copy(openPorts = hit.openPorts + open)
        }
        return unknown(host, open)
    }

    /** Manual add-by-IP: knocks on every hint port, then fingerprints. */
    suspend fun probeHost(host: String, env: DiscoveryEnv): DiscoveredDevice {
        val open = portHints.keys.filter { Tcp.isOpen(host, it, 1200) }.toSet()
        if (open.isEmpty()) return unknown(host, emptySet())
        return fingerprint(host, open, env)
    }

    /**
     * Finds where a known device lives now (after a DHCP change): listens with its
     * brand's discovery, then sweeps with that brand's probe. Null if not found.
     */
    suspend fun locate(stableId: String, brand: Brand, env: DiscoveryEnv): DiscoveredDevice? {
        val driver = drivers.firstOrNull { brand in it.brands } ?: return null
        val viaDiscovery = withTimeoutOrNull(env.listenMs + 1000) {
            driver.discover(env).catch { }.firstOrNull { it.stableId == stableId }
        }
        if (viaDiscovery != null) return viaDiscovery
        val subnet = env.subnet ?: return null
        val sem = Semaphore(16)
        return coroutineScope {
            subnet.sweepHosts().map { host ->
                async {
                    sem.withPermit {
                        val ports = portHints.filterValues { brand in it }.keys
                        if (ports.none { Tcp.isOpen(host, it, 300) }) null
                        else runCatching { driver.probe(host, env) }.getOrNull()?.takeIf { it.stableId == stableId }
                    }
                }
            }.awaitAll().firstOrNull { it != null }
        }
    }

    companion object {
        fun unknown(host: String, open: Set<Int>) = DiscoveredDevice(
            stableId = "unknown:$host", brand = Brand.UNKNOWN, host = host, name = "Unknown device at $host",
            needs = Needs.IDENTIFY, source = "Network scan", openPorts = open,
        )

        /**
         * Merges [d] into [results]. Results are keyed by stableId, but an IP-keyed or
         * unknown placeholder is replaced when a properly identified device shows up at the
         * same address. Returns true if anything changed.
         */
        fun merge(results: LinkedHashMap<String, DiscoveredDevice>, d: DiscoveredDevice): Boolean {
            val sameHost = results.values.filter { it.host == d.host && it.stableId != d.stableId }
            if (sameHost.any { rank(it) > rank(d) }) return false // already have a better result for this host
            sameHost.filter { rank(it) < rank(d) }.forEach { results.remove(it.stableId) }
            val existing = results[d.stableId]
            val merged = if (existing == null) d else existing.copy(
                host = d.host,
                name = if (existing.name.startsWith("Unknown") || existing.name == "Smart plug") d.name else existing.name,
                mac = existing.mac ?: d.mac,
                protocolVersion = d.protocolVersion ?: existing.protocolVersion,
                openPorts = existing.openPorts + d.openPorts,
                extras = existing.extras + d.extras,
            )
            if (merged == existing) return false
            results[d.stableId] = merged
            return true
        }

        /** 0 = unknown host, 1 = brand known but keyed by IP, 2 = properly identified. */
        private fun rank(d: DiscoveredDevice) = when {
            d.stableId.startsWith("unknown:") -> 0
            d.stableId.contains(":ip-") -> 1
            else -> 2
        }

        /** Plain-language tips for identifying an unknown host, based on its open ports. */
        fun identificationTips(d: DiscoveredDevice): List<String> = buildList {
            if (80 in d.openPorts) add("It has a web page. Open http://${d.host} in your browser to see what it is.")
            if (6668 in d.openPorts) add("Port 6668 is open, which usually means a Smart Life / Tuya device. Import its key to control it.")
            if (8081 in d.openPorts) add("Port 8081 is open, which is typical of Sonoff devices in DIY mode.")
            if (49153 in d.openPorts) add("Port 49153 is open, which is typical of Belkin WeMo.")
            add("Look up ${d.host} in your router's list of connected devices to see its name or maker.")
            add("If it has a web API, add it as a custom web plug.")
        }
    }
}
