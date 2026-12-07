package com.plughub.core.protocol.tuya

import com.plughub.core.net.LenientJson
import com.plughub.core.net.await
import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import com.plughub.core.util.Redactor
import com.plughub.core.util.sha256
import com.plughub.core.util.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One-time local-key fetch from the Tuya IoT Cloud with the user's own Access ID and
 * Secret (the same cloud project tinytuya's wizard uses). This is the only network
 * call PlugHub makes outside the LAN, and only when the user starts it.
 * Reference: tinytuya Cloud._tuyaplatform (new signing algorithm) and getdevices().
 */
class TuyaCloud(
    private val accessId: String,
    private val accessSecret: String,
    private val region: Region,
    private val log: ProtocolLog = ProtocolLog.NONE,
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build(),
) {
    enum class Region(val label: String, val host: String) {
        AMERICA("Americas", "openapi.tuyaus.com"),
        AMERICA_EAST("Americas (East)", "openapi-ueaz.tuyaus.com"),
        EUROPE("Europe", "openapi.tuyaeu.com"),
        EUROPE_WEST("Europe (West)", "openapi-weaz.tuyaeu.com"),
        CHINA("China", "openapi.tuyacn.com"),
        INDIA("India", "openapi.tuyain.com"),
    }

    class CloudException(val userMessage: String, detail: String) : Exception(detail)

    private var token: String? = null
    private val secrets = listOf(accessSecret)

    /** Builds the string-to-sign and HMAC (exposed for tests). */
    internal fun sign(method: String, pathAndQuery: String, body: String, t: Long, nonce: String, accessToken: String?): String {
        val contentHash = sha256(body.toByteArray()).toHex()
        val stringToSign = "$method\n$contentHash\n\n$pathAndQuery"
        val str = accessId + (accessToken ?: "") + t + nonce + stringToSign
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(accessSecret.toByteArray(), "HmacSHA256"))
        return mac.doFinal(str.toByteArray()).toHex().uppercase(Locale.ROOT)
    }

    private suspend fun get(pathAndQuery: String): JsonObject = withContext(Dispatchers.IO) {
        val t = System.currentTimeMillis()
        val nonce = UUID.randomUUID().toString()
        val req = Request.Builder()
            .url("https://${region.host}$pathAndQuery")
            .header("client_id", accessId)
            .header("sign", sign("GET", pathAndQuery, "", t, nonce, token))
            .header("t", t.toString())
            .header("nonce", nonce)
            .header("sign_method", "HMAC-SHA256")
            .apply { token?.let { header("access_token", it) } }
            .get().build()
        log.log(null, LogDir.OUT, "Tuya cloud GET $pathAndQuery")
        val text = client.newCall(req).await().use { it.body.string() }
        log.log(null, LogDir.IN, Redactor.redact(text.take(500), secrets))
        val obj = LenientJson.parseToJsonElement(text) as? JsonObject
            ?: throw CloudException("Tuya's cloud sent an unexpected answer. Try again in a minute.", text.take(200))
        if ((obj["success"] as? JsonPrimitive)?.booleanOrNull != true) {
            val code = (obj["code"] as? JsonPrimitive)?.contentOrNull
            val msg = (obj["msg"] as? JsonPrimitive)?.contentOrNull ?: "unknown error"
            throw CloudException(explain(code, msg), "code=$code msg=$msg")
        }
        obj
    }

    private fun explain(code: String?, msg: String): String = when (code) {
        "1004" -> "Tuya rejected the Access Secret. Copy it again from your cloud project's Overview page."
        "1005", "2009" -> "Tuya didn't recognise the Access ID. Copy it again from your cloud project's Overview page."
        "1010", "1011" -> "The cloud session expired. Tap Fetch keys again."
        "1106" -> "Your cloud project isn't allowed to read these devices. Link your Smart Life app account under Devices > Link App Account."
        "28841002", "28841101" -> "Your Tuya cloud trial has expired. Extend the \"IoT Core\" service in the Tuya developer portal, then try again."
        "1114", "1013" -> "Check the data center: pick the region that matches your Smart Life account."
        else -> "Tuya's cloud said: $msg. Check the Access ID, Secret and region, then try again."
    }

    private suspend fun ensureToken() {
        if (token != null) return
        val r = get("/v1.0/token?grant_type=1")
        token = ((r["result"] as? JsonObject)?.get("access_token") as? JsonPrimitive)?.contentOrNull
            ?: throw CloudException("Tuya's cloud didn't hand out a session. Check the Access ID and Secret.", "no access_token")
    }

    /** Fetches every device linked to the cloud project, with local keys and DP mappings. */
    suspend fun fetchDevices(includeMappings: Boolean = true): List<TuyaKeyRecord> {
        ensureToken()
        val devices = mutableListOf<JsonObject>()
        var lastRowKey: String? = null
        var guard = 0
        do {
            val q = "/v1.0/iot-01/associated-users/devices?size=50" + (lastRowKey?.let { "&last_row_key=$it" } ?: "")
            val r = get(q)["result"] as? JsonObject ?: break
            (r["devices"] as? JsonArray)?.forEach { (it as? JsonObject)?.let(devices::add) }
            val hasMore = (r["has_more"] as? JsonPrimitive)?.booleanOrNull == true
            lastRowKey = (r["last_row_key"] as? JsonPrimitive)?.contentOrNull
        } while (hasMore && lastRowKey != null && ++guard < 20)

        val mappingByProduct = mutableMapOf<String, TuyaDpMap?>()
        return devices.mapNotNull { d ->
            fun s(k: String) = (d[k] as? JsonPrimitive)?.contentOrNull
            val id = s("id") ?: return@mapNotNull null
            val key = s("local_key") ?: return@mapNotNull null
            if ((d["sub"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
            val productId = s("product_id") ?: id
            val map = if (includeMappings) mappingByProduct.getOrPut(productId) {
                runCatching { fetchMapping(id) }.getOrNull()
            } else null
            TuyaKeyRecord(
                deviceId = id, name = s("name") ?: "Smart plug", localKey = key, mac = s("mac"),
                ip = null, version = null, category = s("category"), productName = s("product_name"), dpMap = map,
            )
        }
    }

    private suspend fun fetchMapping(deviceId: String): TuyaDpMap? {
        val r = get("/v1.1/devices/$deviceId/specifications")["result"] as? JsonObject ?: return null
        val codes = mutableMapOf<String, String>()
        val scales = mutableMapOf<String, Int>()
        for (listKey in listOf("status", "functions")) {
            (r[listKey] as? JsonArray)?.forEach { el ->
                val o = el as? JsonObject ?: return@forEach
                val code = (o["code"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val dp = (o["dp_id"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                codes.putIfAbsent(dp, code)
                TinyTuyaImport.scaleOf(o["values"])?.let { scales.putIfAbsent(dp, it) }
            }
        }
        return TuyaDpMap.fromCodes(codes, scales)
    }
}
