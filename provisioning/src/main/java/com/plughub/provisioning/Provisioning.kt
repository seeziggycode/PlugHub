package com.plughub.provisioning

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import androidx.annotation.RequiresApi
import com.plughub.core.protocol.kasa.KasaXor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Families that can be put on Wi-Fi straight from PlugHub. */
enum class ProvisionTarget(val label: String, val apHint: String, val apIp: String) {
    SHELLY_GEN1("Shelly (Gen 1)", "shelly…", "192.168.33.1"),
    SHELLY_GEN2("Shelly Plus / Gen 2+", "Shelly…", "192.168.33.1"),
    TASMOTA("Tasmota", "tasmota-…", "192.168.4.1"),
    KASA("TP-Link Kasa (older models)", "TP-LINK_Smart Plug_…", "192.168.0.1"),
}

sealed interface ProvisionResult {
    data object Success : ProvisionResult
    data class Failed(val userMessage: String) : ProvisionResult
}

/**
 * Best-effort Wi-Fi onboarding for factory-reset plugs that open their own access point.
 * On Android 10+ the phone joins the plug's AP with [WifiNetworkSpecifier] (the system
 * shows a confirmation sheet), sends the home Wi-Fi credentials, then releases the AP.
 * On older Android the user joins the AP in Settings first and we use the default network.
 *
 * Tuya / Smart Life plugs use a proprietary EZ/AP pairing tied to the vendor cloud, so
 * the app guides users through Smart Life + key import instead.
 */
class PlugProvisioner(private val context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    /**
     * Returns true when [ssid] is only visible on 5 GHz. Cheap plugs are 2.4 GHz-only and
     * will never join such a network. Needs location / nearby-devices permission for scan
     * results; returns false when it can't tell.
     */
    @SuppressLint("MissingPermission")
    fun isFiveGhzOnly(ssid: String): Boolean {
        val wm = context.applicationContext.getSystemService(WifiManager::class.java) ?: return false
        val results = runCatching { wm.scanResults }.getOrNull().orEmpty()
        val matching = results.filter { scanSsid(it).trim('"') == ssid }
        if (matching.isEmpty()) return false
        return matching.all { it.frequency > 4900 }
    }

    @Suppress("DEPRECATION")
    private fun scanSsid(r: android.net.wifi.ScanResult): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) r.wifiSsid?.toString().orEmpty() else r.SSID.orEmpty()

    /** Joins the plug's AP. The returned network must be released with [release]. */
    @RequiresApi(Build.VERSION_CODES.Q)
    suspend fun joinAccessPoint(apSsid: String, apPassword: String?, timeoutMs: Long = 60_000): Pair<Network, ConnectivityManager.NetworkCallback>? {
        val spec = WifiNetworkSpecifier.Builder().setSsid(apSsid).apply {
            if (!apPassword.isNullOrEmpty()) setWpa2Passphrase(apPassword)
        }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        return runCatching {
            withTimeout(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val cb = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            if (cont.isActive) cont.resume(network to this)
                        }

                        override fun onUnavailable() {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                    cm.requestNetwork(request, cb)
                    cont.invokeOnCancellation { runCatching { cm.unregisterNetworkCallback(cb) } }
                }
            }
        }.getOrNull()
    }

    fun release(callback: ConnectivityManager.NetworkCallback) {
        runCatching { cm.unregisterNetworkCallback(callback) }
    }

    /**
     * Sends home Wi-Fi credentials to a plug in AP mode. [network] is the AP network on
     * Android 10+, or null to use the current network (older Android).
     */
    suspend fun sendCredentials(target: ProvisionTarget, network: Network?, ssid: String, password: String): ProvisionResult =
        withContext(Dispatchers.IO) {
            val http = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
                .apply { if (network != null) socketFactory(network.socketFactory) }
                .build()
            try {
                when (target) {
                    ProvisionTarget.SHELLY_GEN1 -> {
                        val url = "http://${target.apIp}/settings/sta".toHttpUrl().newBuilder()
                            .addQueryParameter("enabled", "1").addQueryParameter("ssid", ssid).addQueryParameter("key", password).build()
                        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                            if (!r.isSuccessful) return@withContext ProvisionResult.Failed("The Shelly answered with an error (${r.code}). Make sure you're connected to its own Wi-Fi and try again.")
                        }
                    }
                    ProvisionTarget.SHELLY_GEN2 -> {
                        val body = """{"id":1,"method":"WiFi.SetConfig","params":{"config":{"sta":{"ssid":${q(ssid)},"pass":${q(password)},"enable":true}}}}"""
                        http.newCall(Request.Builder().url("http://${target.apIp}/rpc").post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
                            if (!r.isSuccessful) return@withContext ProvisionResult.Failed("The Shelly answered with an error (${r.code}). Try again, or set Wi-Fi from its web page at http://${target.apIp}.")
                        }
                    }
                    ProvisionTarget.TASMOTA -> {
                        // Tasmota's Wi-Fi manager form (https://tasmota.github.io/docs/WiFi/).
                        val url = "http://${target.apIp}/wi".toHttpUrl().newBuilder()
                            .addQueryParameter("s1", ssid).addQueryParameter("p1", password).addQueryParameter("save", "").build()
                        http.newCall(Request.Builder().url(url).build()).execute().close()
                    }
                    ProvisionTarget.KASA -> {
                        // Legacy Kasa: netif.set_stainfo over the XOR protocol (python-kasa Wifi module).
                        // TODO(kasa): newer KLAP-only and Tapo plugs must be set up in the Kasa/Tapo app.
                        val json = """{"netif":{"set_stainfo":{"ssid":${q(ssid)},"password":${q(password)},"key_type":3}}}"""
                        val sock = network?.socketFactory?.createSocket() ?: java.net.Socket()
                        sock.use { s ->
                            s.soTimeout = 8000
                            s.connect(InetSocketAddress(target.apIp, 9999), 5000)
                            s.getOutputStream().write(KasaXor.encrypt(json))
                            val input = s.getInputStream()
                            val lenBytes = input.readNBytesCompat(4)
                            val reply = KasaXor.decrypt(input.readNBytesCompat(ByteBuffer.wrap(lenBytes).int))
                            if (!reply.contains("\"err_code\":0")) return@withContext ProvisionResult.Failed("The plug didn't accept the Wi-Fi details. Check the password and try again.")
                        }
                    }
                }
                ProvisionResult.Success
            } catch (e: Exception) {
                // Many plugs drop the AP immediately after accepting credentials, which looks
                // like a network error. Treat a dropped connection after sending as success-ish.
                if (e is java.net.SocketException || e is java.io.EOFException) ProvisionResult.Success
                else ProvisionResult.Failed("Couldn't reach the plug's setup page. Make sure the phone is connected to the plug's own Wi-Fi, then try again.")
            }
        }

    private fun q(s: String) = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            else -> append(c)
        }
        append('"')
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = read(out, off, n - off)
            if (r < 0) throw java.io.EOFException()
            off += r
        }
        return out
    }
}
