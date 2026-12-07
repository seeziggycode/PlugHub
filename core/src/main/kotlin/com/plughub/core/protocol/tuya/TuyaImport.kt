package com.plughub.core.protocol.tuya

import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.Credentials
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.Ids
import com.plughub.core.net.LenientJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** One device from a key import (devices.json or the Tuya cloud). */
data class TuyaKeyRecord(
    val deviceId: String,
    val name: String,
    val localKey: String,
    val mac: String?,
    val ip: String?,
    val version: String?,
    val category: String?,
    val productName: String?,
    val dpMap: TuyaDpMap?,
) {
    /** Only sockets/strips/switches are plugs; bulbs, sensors etc. are skipped by default. */
    val looksLikePlug: Boolean
        get() = category == null || category in PLUG_CATEGORIES || dpMap != null

    fun toConfig(knownHost: String? = null): DeviceConfig {
        val map = dpMap ?: TuyaDpMap()
        return DeviceConfig(
            id = Ids.of(Brand.TUYA, deviceId),
            brand = Brand.TUYA,
            host = knownHost ?: ip.orEmpty(),
            port = 6668,
            name = name,
            model = productName,
            mac = Ids.normalizeMac(mac),
            protocolVersion = version?.takeIf { it.isNotBlank() } ?: "3.3",
            channels = map.switchDps.size,
            capabilities = if (dpMap != null) map.capabilities() else setOf(Capability.POWER, Capability.PUSH_UPDATES),
            extras = (if (dpMap != null) map.toExtras() else emptyMap()) + (TuyaDriver.EXTRA_DEVICE_ID to deviceId),
            credentials = Credentials(localKey = localKey),
        )
    }

    companion object {
        /** Tuya category codes for sockets (cz), strips (pc), switches (kg), breakers (dlq), etc. */
        val PLUG_CATEGORIES = setOf("cz", "pc", "kg", "tdq", "dlq", "zndb", "qjdcz", "znjdq")
    }
}

/** Parses the devices.json written by `python -m tinytuya wizard`. */
object TinyTuyaImport {
    fun parse(json: String): List<TuyaKeyRecord> {
        val root = LenientJson.parseToJsonElement(json)
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["result"] as? JsonArray) ?: (root["devices"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o.str("id") ?: o.str("devId") ?: return@mapNotNull null
            val key = o.str("key") ?: o.str("local_key") ?: return@mapNotNull null
            if (o.str("sub") == "true" || (o["sub"] as? JsonPrimitive)?.contentOrNull == "true") return@mapNotNull null // Zigbee sub-device
            TuyaKeyRecord(
                deviceId = id,
                name = o.str("name")?.ifBlank { null } ?: "Smart plug",
                localKey = key,
                mac = o.str("mac"),
                ip = o.str("ip")?.ifBlank { null } ?: o.str("last_ip"),
                version = o.str("version") ?: o.str("ver"),
                category = o.str("category"),
                productName = o.str("product_name"),
                dpMap = (o["mapping"] as? JsonObject)?.let { mappingToDpMap(it) },
            )
        }
    }

    /** "mapping": {"1": {"code": "switch_1", "type": "Boolean", "values": {...}}, ...} */
    fun mappingToDpMap(mapping: JsonObject): TuyaDpMap? {
        val codes = mutableMapOf<String, String>()
        val scales = mutableMapOf<String, Int>()
        for ((dp, v) in mapping) {
            val o = v as? JsonObject ?: continue
            val code = o.str("code") ?: continue
            codes[dp] = code
            scaleOf(o["values"])?.let { scales[dp] = it }
        }
        return TuyaDpMap.fromCodes(codes, scales)
    }

    internal fun scaleOf(values: JsonElement?): Int? {
        val obj = when (values) {
            is JsonObject -> values
            is JsonPrimitive -> values.contentOrNull?.let { runCatching { LenientJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            else -> null
        }
        return (obj?.get("scale") as? JsonPrimitive)?.intOrNull
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.let {
        if (it.isString) it.content else it.contentOrNull
    }?.takeIf { it != "null" }

    @Suppress("unused")
    private fun JsonElement.p() = jsonPrimitive
}
