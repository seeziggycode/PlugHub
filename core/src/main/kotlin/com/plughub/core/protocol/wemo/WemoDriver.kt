package com.plughub.core.protocol.wemo

import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.driver.RenameSupport
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Ids
import com.plughub.core.model.PlugState
import com.plughub.core.net.LanHttp
import com.plughub.core.net.Ssdp
import com.plughub.core.net.exec
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap

/**
 * Belkin WeMo: SSDP discovery (urn:Belkin:device:**), setup.xml for identity, SOAP
 * SetBinaryState / GetBinaryState on /upnp/control/basicevent1. Insight models also
 * report power via insight1 GetInsightParams. Reference: pywemo.
 */
class WemoDriver(private val log: ProtocolLog) : PlugDriver, RenameSupport {
    override val brands = setOf(Brand.WEMO)

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = channelFlow {
        val seen = ConcurrentHashMap.newKeySet<String>()
        Ssdp.search("urn:Belkin:device:**", env.listenMs).collect { r ->
            val loc = r.location ?: return@collect
            if (!seen.add(loc)) return@collect
            val dev = runCatching { fromSetupXml(loc, LanHttp.probeClient, env) }.getOrNull() ?: return@collect
            send(dev.copy(source = "SSDP"))
        }
    }

    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? {
        for (port in listOf(49153, 49152, 49154, 49155)) {
            val d = runCatching { fromSetupXml("http://$host:$port/setup.xml", LanHttp.probeClient, env) }.getOrNull()
            if (d != null) return d
        }
        return null
    }

    private suspend fun fromSetupXml(location: String, client: OkHttpClient, env: DiscoveryEnv): DiscoveredDevice? {
        val r = client.exec(Request.Builder().url(location).build(), env.log, null, throwOnAuth = false)
        if (!r.ok || !r.body.contains("Belkin", true)) return null
        val xml = r.body
        val type = tag(xml, "deviceType").orEmpty()
        if (!type.contains("controllee") && !type.contains("insight") && !type.contains("lightswitch")) return null
        val mac = Ids.normalizeMac(tag(xml, "macAddress"))
        val serial = tag(xml, "serialNumber")
        val url = location.toHttpUrlOrNull() ?: return null
        val insight = type.contains("insight")
        return DiscoveredDevice(
            stableId = Ids.of(Brand.WEMO, mac ?: serial ?: url.host),
            brand = Brand.WEMO,
            host = url.host,
            port = url.port,
            name = tag(xml, "friendlyName") ?: "WeMo",
            model = tag(xml, "modelName"),
            mac = mac,
            capabilities = buildSet { add(Capability.POWER); add(Capability.RENAME_ON_DEVICE); if (insight) add(Capability.METERING) },
            extras = mapOf(EXTRA_INSIGHT to insight.toString()),
            source = "Network scan",
        )
    }

    private suspend fun soap(device: DeviceConfig, service: String, action: String, args: String = ""): String {
        val body = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
<s:Body><u:$action xmlns:u="urn:Belkin:service:$service:1">$args</u:$action></s:Body></s:Envelope>"""
        val req = Request.Builder()
            .url("http://${device.host}:${device.port ?: 49153}/upnp/control/${service}1")
            .header("SOAPACTION", "\"urn:Belkin:service:$service:1#$action\"")
            .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
            .build()
        val r = LanHttp.client.exec(req, log, device.id)
        if (!r.ok) throw PlugException.Protocol("WeMo SOAP $action HTTP ${r.code}")
        return r.body
    }

    override suspend fun getState(device: DeviceConfig): PlugState {
        if (device.extra(EXTRA_INSIGHT) == "true") {
            val params = tag(soap(device, "insight", "GetInsightParams"), "InsightParams")
            val parts = params?.split("|")
            if (parts != null && parts.size > 7) {
                val st = parts[0].toIntOrNull() ?: 0
                return PlugState.single(st == 1 || st == 8, parts[7].toDoubleOrNull()?.div(1000))
            }
        }
        val s = tag(soap(device, "basicevent", "GetBinaryState"), "BinaryState")?.substringBefore('|')?.toIntOrNull()
            ?: throw PlugException.Protocol("No BinaryState")
        return PlugState.single(s == 1 || s == 8)
    }

    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? {
        soap(device, "basicevent", "SetBinaryState", "<BinaryState>${if (on) 1 else 0}</BinaryState>")
        return null
    }

    override suspend fun renameOnDevice(device: DeviceConfig, name: String) {
        val escaped = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        soap(device, "basicevent", "ChangeFriendlyName", "<FriendlyName>$escaped</FriendlyName>")
    }

    companion object {
        const val EXTRA_INSIGHT = "wemo.insight"
        fun tag(xml: String, name: String): String? =
            Regex("<$name>([^<]*)</$name>", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.get(1)?.trim()?.ifEmpty { null }
    }
}
