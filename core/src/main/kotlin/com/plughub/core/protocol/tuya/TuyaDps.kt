package com.plughub.core.protocol.tuya

import com.plughub.core.model.Capability
import com.plughub.core.model.ChannelState
import com.plughub.core.model.PlugState
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Which data point (DP) means what. Stored in DeviceConfig.extras so it survives
 * restarts. Defaults follow the common Tuya plug layout: DP 1 = switch, 9 = countdown,
 * 18 = current (mA), 19 = power (W x10), 20 = voltage (V x10); strips use DP 1..n.
 */
data class TuyaDpMap(
    val switchDps: List<String> = listOf("1"),
    val switchNames: List<String> = emptyList(),
    val powerDp: String? = null,
    val powerScale: Double = 10.0,
    val voltageDp: String? = null,
    val voltageScale: Double = 10.0,
    val currentDp: String? = null,
    val currentScale: Double = 1000.0,
    val countdownDps: List<String> = emptyList(),
) {
    fun toExtras(): Map<String, String> = buildMap {
        put(K_SWITCH, switchDps.joinToString(","))
        if (switchNames.isNotEmpty()) put(K_SWITCH_NAMES, switchNames.joinToString("|"))
        powerDp?.let { put(K_POWER, it); put(K_POWER_SCALE, powerScale.toString()) }
        voltageDp?.let { put(K_VOLT, it); put(K_VOLT_SCALE, voltageScale.toString()) }
        currentDp?.let { put(K_CURRENT, it); put(K_CURRENT_SCALE, currentScale.toString()) }
        if (countdownDps.isNotEmpty()) put(K_COUNTDOWN, countdownDps.joinToString(","))
    }

    fun capabilities(): Set<Capability> = buildSet {
        add(Capability.POWER)
        add(Capability.PUSH_UPDATES)
        if (switchDps.size > 1) add(Capability.MULTI_OUTLET)
        if (powerDp != null) add(Capability.METERING)
        if (countdownDps.isNotEmpty()) add(Capability.DEVICE_COUNTDOWN)
    }

    fun toState(dps: Map<String, JsonElement>, previous: PlugState? = null): PlugState {
        val channels = switchDps.mapIndexed { i, dp ->
            val v = (dps[dp] as? JsonPrimitive)?.booleanOrNull
            ChannelState(i, v ?: previous?.isOn(i) ?: false, switchNames.getOrNull(i))
        }
        fun num(dp: String?, scale: Double): Double? =
            dp?.let { (dps[it] as? JsonPrimitive)?.doubleOrNull }?.div(scale)
        return PlugState(
            channels = channels,
            powerW = num(powerDp, powerScale) ?: previous?.powerW,
            voltageV = num(voltageDp, voltageScale) ?: previous?.voltageV,
            currentA = num(currentDp, currentScale) ?: previous?.currentA,
            countdownSeconds = countdownDps.firstOrNull()?.let { (dps[it] as? JsonPrimitive)?.intOrNull }
                ?: previous?.countdownSeconds,
        )
    }

    companion object {
        const val K_SWITCH = "tuya.switchDps"
        const val K_SWITCH_NAMES = "tuya.switchNames"
        const val K_POWER = "tuya.powerDp"
        const val K_POWER_SCALE = "tuya.powerScale"
        const val K_VOLT = "tuya.voltageDp"
        const val K_VOLT_SCALE = "tuya.voltageScale"
        const val K_CURRENT = "tuya.currentDp"
        const val K_CURRENT_SCALE = "tuya.currentScale"
        const val K_COUNTDOWN = "tuya.countdownDps"

        fun fromExtras(extras: Map<String, String>): TuyaDpMap = TuyaDpMap(
            switchDps = extras[K_SWITCH]?.split(",")?.filter { it.isNotBlank() }?.ifEmpty { null } ?: listOf("1"),
            switchNames = extras[K_SWITCH_NAMES]?.split("|")?.filter { it.isNotBlank() } ?: emptyList(),
            powerDp = extras[K_POWER],
            powerScale = extras[K_POWER_SCALE]?.toDoubleOrNull() ?: 10.0,
            voltageDp = extras[K_VOLT],
            voltageScale = extras[K_VOLT_SCALE]?.toDoubleOrNull() ?: 10.0,
            currentDp = extras[K_CURRENT],
            currentScale = extras[K_CURRENT_SCALE]?.toDoubleOrNull() ?: 1000.0,
            countdownDps = extras[K_COUNTDOWN]?.split(",")?.filter { it.isNotBlank() } ?: emptyList(),
        )

        /**
         * Builds a map from the tinytuya/Tuya-cloud "mapping" (dp -> code), which is exact.
         * Codes: switch / switch_1..n / switch_usb1, cur_power, cur_voltage, cur_current,
         * countdown / countdown_1..n.
         */
        fun fromCodes(codes: Map<String, String>, scales: Map<String, Int> = emptyMap()): TuyaDpMap? {
            if (codes.isEmpty()) return null
            val byCode = codes.entries.associate { (dp, code) -> code to dp }
            val switches = codes.entries
                .filter { (_, code) -> code == "switch" || code == "switch_on" || Regex("switch_\\d+").matches(code) || Regex("switch_usb\\d*").matches(code) }
                .sortedWith(compareBy({ if (it.value.startsWith("switch_usb")) 1 else 0 }, { it.key.toIntOrNull() ?: 999 }))
            if (switches.isEmpty()) return null
            val names = if (switches.size > 1) switches.mapIndexed { i, e ->
                if (e.value.startsWith("switch_usb")) "USB" else "Outlet ${i + 1}"
            } else emptyList()
            val powerDp = byCode["cur_power"]
            fun scaleOf(dp: String?, default: Double): Double =
                dp?.let { scales[it] }?.let { Math.pow(10.0, it.toDouble()) } ?: default
            val voltDp = byCode["cur_voltage"]
            val curDp = byCode["cur_current"]
            return TuyaDpMap(
                switchDps = switches.map { it.key },
                switchNames = names,
                powerDp = powerDp,
                powerScale = scaleOf(powerDp, 10.0),
                voltageDp = voltDp,
                voltageScale = scaleOf(voltDp, 10.0),
                currentDp = curDp,
                // cur_current is in mA; a "scale" on it is applied on top.
                currentScale = 1000.0 * scaleOf(curDp, 1.0),
                countdownDps = codes.entries.filter { it.value == "countdown" || Regex("countdown_\\d+").matches(it.value) }
                    .sortedBy { it.key.toIntOrNull() ?: 999 }.map { it.key },
            )
        }

        /**
         * Guesses the layout from a live DP snapshot when no mapping is available.
         * TODO(tuya): DP layouts vary by product; this follows tinytuya's OutletDevice
         *  conventions and the common "cz" (socket) and "pc" (strip) categories.
         */
        fun infer(dps: Map<String, JsonElement>): TuyaDpMap {
            fun isBool(dp: String) = (dps[dp] as? JsonPrimitive)?.booleanOrNull != null
            fun isNum(dp: String) = (dps[dp] as? JsonPrimitive)?.let { it.isString.not() && it.doubleOrNull != null } == true
            // Consecutive boolean DPs from 1 are outlets (strips use 1..n, USB often 7).
            val switches = mutableListOf<String>()
            var i = 1
            while (isBool(i.toString()) && i <= 6) { switches += i.toString(); i++ }
            if (switches.isEmpty()) switches += dps.keys.firstOrNull { isBool(it) } ?: "1"
            val names = if (switches.size > 1) switches.mapIndexed { idx, _ -> "Outlet ${idx + 1}" } else emptyList()
            val metering = when {
                isNum("19") -> Triple("19", "20", "18")
                isNum("5") && isNum("6") && switches.size == 1 -> Triple("5", "6", "4") // older plugs
                else -> null
            }
            val countdown = when {
                switches.size == 1 && isNum("9") -> listOf("9")
                switches.size > 1 -> switches.indices.map { (it + 9).toString() }.filter { isNum(it) }
                else -> emptyList()
            }
            return TuyaDpMap(
                switchDps = switches,
                switchNames = names,
                powerDp = metering?.first,
                voltageDp = metering?.second?.takeIf { isNum(it) },
                currentDp = metering?.third?.takeIf { isNum(it) },
                countdownDps = countdown,
            )
        }

        /** Extracts the "dps" object from any of the payload shapes Tuya uses. */
        fun extractDps(json: JsonElement?): Map<String, JsonElement>? {
            val obj = json as? JsonObject ?: return null
            (obj["dps"] as? JsonObject)?.let { return it.filterValues { v -> v !is JsonNull } }
            (obj["data"] as? JsonObject)?.let { data ->
                (data["dps"] as? JsonObject)?.let { return it.filterValues { v -> v !is JsonNull } }
            }
            return null
        }

        fun dpsObject(values: Map<String, JsonElement>): JsonObject = JsonObject(values)

        @Suppress("unused")
        private fun JsonElement.objOrNull() = runCatching { jsonObject }.getOrNull()
    }
}
