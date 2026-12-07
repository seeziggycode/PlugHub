package com.plughub.app.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.plughub.app.data.SettingsRepository
import com.plughub.app.diagnostics.DiagnosticsLog
import com.plughub.core.discovery.DiscoveryCoordinator
import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.DriverRegistry
import com.plughub.core.driver.MdnsBrowser
import com.plughub.core.driver.MdnsService
import com.plughub.core.model.Brand
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.net.SubnetInfo
import com.plughub.core.util.LogDir
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** Android glue for discovery: NsdManager mDNS, multicast lock, Wi-Fi subnet. */
@Singleton
class AndroidDiscovery @Inject constructor(
    @ApplicationContext private val context: Context,
    private val registry: DriverRegistry,
    private val log: DiagnosticsLog,
    private val settings: SettingsRepository,
) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val lockCount = AtomicInteger(0)
    private val multicastLock: WifiManager.MulticastLock? by lazy {
        wifi?.createMulticastLock("plughub-discovery")?.apply { setReferenceCounted(true) }
    }

    val coordinator: DiscoveryCoordinator get() = DiscoveryCoordinator(registry.networkDrivers)

    /** True if the phone is on Wi-Fi (or Ethernet), which discovery needs. */
    fun onLocalNetwork(): Boolean = localNetwork() != null

    private fun localNetwork(): android.net.Network? {
        val active = cm.activeNetwork
        val caps = active?.let { cm.getNetworkCapabilities(it) }
        if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return active
        // Wi-Fi without internet may not be the default network (Samsung "switch to mobile data").
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    /**
     * If Wi-Fi exists but isn't the default network, bind the process to it so LAN
     * sockets go out over Wi-Fi rather than mobile data.
     */
    fun bindToWifiIfNeeded() {
        val active = cm.activeNetwork
        val caps = active?.let { cm.getNetworkCapabilities(it) }
        val wifiIsDefault = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val local = localNetwork()
        if (!wifiIsDefault && local != null && local != active) {
            cm.bindProcessToNetwork(local)
            log.log(null, LogDir.INFO, "Bound to Wi-Fi network for local traffic")
        } else if (wifiIsDefault && cm.boundNetworkForProcess != null) {
            cm.bindProcessToNetwork(null)
        }
    }

    fun subnet(): SubnetInfo? {
        val n = localNetwork() ?: return null
        val lp = cm.getLinkProperties(n) ?: return null
        val la = lp.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return null
        return SubnetInfo(la.address as Inet4Address, la.prefixLength)
    }

    fun env(listenMs: Long = 6_000): DiscoveryEnv = DiscoveryEnv(
        mdns = NsdBrowser(context),
        subnet = subnet(),
        log = log,
        sharedCredentials = { brand ->
            if (brand == Brand.KASA || brand == Brand.TAPO) runBlocking { settings.tpLinkAccount() } else null
        },
        listenMs = listenMs,
    )

    private fun acquire() {
        if (lockCount.getAndIncrement() == 0) runCatching { multicastLock?.acquire() }
    }

    private fun release() {
        if (lockCount.decrementAndGet() == 0) runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
    }

    /** Runs a full "Find my plugs" scan, holding the multicast lock while it runs. */
    fun scan(sweep: Boolean): Flow<List<DiscoveredDevice>> =
        coordinator.run(env(), sweep = sweep)
            .onStart { bindToWifiIfNeeded(); acquire(); log.log(null, LogDir.INFO, "Discovery started (subnet ${subnet()?.let { "${it.address.hostAddress}/${it.prefixLength}" } ?: "unknown"})") }
            .onCompletion { release(); log.log(null, LogDir.INFO, "Discovery finished") }

    /** Listens for one brand's own broadcasts only (e.g. Tuya UDP), to match imported keys to IPs. */
    fun listen(brand: Brand, ms: Long = 8_000): Flow<DiscoveredDevice> =
        (registry.forBrand(brand)?.discover(env(ms)) ?: kotlinx.coroutines.flow.emptyFlow())
            .onStart { bindToWifiIfNeeded(); acquire() }
            .onCompletion { release() }

    suspend fun probeHost(host: String): DiscoveredDevice {
        acquire()
        try {
            return coordinator.probeHost(host, env(2_000))
        } finally {
            release()
        }
    }

    suspend fun locate(stableId: String, brand: Brand): DiscoveredDevice? {
        acquire()
        try {
            return coordinator.locate(stableId, brand, env(5_000))
        } finally {
            release()
        }
    }
}

/**
 * mDNS via NsdManager. Resolves are serialised because older Android versions allow only
 * one resolve at a time.
 */
class NsdBrowser(context: Context) : MdnsBrowser {
    private val nsd = context.getSystemService(NsdManager::class.java)

    override fun browse(serviceType: String): Flow<MdnsService> = callbackFlow {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val resolveLock = Mutex()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { close() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                scope.launch {
                    val resolved = resolveLock.withLock { withTimeoutOrNull(4_000) { resolve(service) } } ?: return@launch
                    val host = hostOf(resolved) ?: return@launch
                    val txt = resolved.attributes.mapValues { (_, v) -> v?.let { String(it) } ?: "" }
                    trySend(MdnsService(serviceType, resolved.serviceName, host, resolved.port, txt))
                }
            }
        }
        runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { close(it) }
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            scope.cancel()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(service: NsdServiceInfo): NsdServiceInfo? = suspendCancellableCoroutine { cont ->
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { if (cont.isActive) cont.resume(null) }
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) { if (cont.isActive) cont.resume(serviceInfo) }
        })
    }

    private fun hostOf(info: NsdServiceInfo): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
        } else {
            @Suppress("DEPRECATION")
            info.host?.takeIf { it is Inet4Address }?.hostAddress
        }
}
