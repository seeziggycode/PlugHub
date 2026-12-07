package com.plughub.app.data

import com.plughub.app.diagnostics.DiagnosticsLog
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.Credentials
import com.plughub.core.model.DeviceConfig
import com.plughub.core.net.LenientJson
import com.plughub.core.protocol.demo.DemoDriver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import javax.inject.Inject
import javax.inject.Singleton

/** What the user can pick as a device's picture. */
enum class DeviceIcon(val label: String) {
    PLUG("Plug"), LAMP("Lamp"), FAN("Fan"), HEATER("Heater"), TV("TV"), COFFEE("Coffee maker"),
    LIGHTS("String lights"), KETTLE("Kettle"), FRIDGE("Fridge / freezer"), WASHER("Washing machine"),
    COMPUTER("Computer"), CHARGER("Charger"), SPEAKER("Speaker"), AIRCON("Air conditioner"),
    PLANT("Plants / grow light"), AQUARIUM("Aquarium"), ROUTER("Router"), STRIP("Power strip");

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: PLUG

        /** A friendly default from the device's name or model. */
        fun guess(name: String, channels: Int): DeviceIcon {
            val n = name.lowercase()
            return when {
                channels > 1 -> STRIP
                "lamp" in n || "light" in n && "lights" !in n -> LAMP
                "lights" in n || "xmas" in n || "christmas" in n -> LIGHTS
                "fan" in n -> FAN
                "heat" in n -> HEATER
                "tv" in n -> TV
                "coffee" in n -> COFFEE
                "kettle" in n -> KETTLE
                "fridge" in n || "freezer" in n -> FRIDGE
                else -> PLUG
            }
        }
    }
}

data class SavedDevice(
    val config: DeviceConfig,
    val room: String,
    val icon: DeviceIcon,
    val favorite: Boolean,
    val sortOrder: Int,
    val channelNames: List<String>,
) {
    val id get() = config.id
    val name get() = config.name
    fun channelLabel(i: Int): String = channelNames.getOrNull(i)?.ifBlank { null }
        ?: config.extras["tuya.switchNames"]?.split("|")?.getOrNull(i)
        ?: config.extras["esphome.switchNames"]?.split("|")?.getOrNull(i)
        ?: "Outlet ${i + 1}"
}

private val extrasSerializer = MapSerializer(String.serializer(), String.serializer())

@Singleton
class DeviceRepository @Inject constructor(
    private val db: AppDatabase,
    private val secretBox: SecretBox,
    private val diagnostics: DiagnosticsLog,
) {
    private val dao get() = db.devices()

    fun observeDevices(): Flow<List<SavedDevice>> = dao.observeAll().map { list -> list.map { toSaved(it) } }
    fun observe(id: String): Flow<SavedDevice?> = dao.observe(id).map { it?.let(::toSaved) }
    suspend fun all(): List<SavedDevice> = dao.all().map(::toSaved)
    suspend fun get(id: String): SavedDevice? = dao.get(id)?.let(::toSaved)

    private fun toSaved(e: DeviceEntity): SavedDevice {
        val creds = secretBox.open(e.secretBlob, e.id)
        diagnostics.registerSecrets(e.id, creds.secretValues())
        val config = DeviceConfig(
            id = e.id,
            brand = runCatching { Brand.valueOf(e.brand) }.getOrDefault(Brand.UNKNOWN),
            host = e.host,
            port = e.port,
            name = e.name,
            model = e.model,
            mac = e.mac,
            protocolVersion = e.protocolVersion,
            channels = e.channels,
            capabilities = e.capabilities.split(",").mapNotNull { runCatching { Capability.valueOf(it) }.getOrNull() }.toSet(),
            extras = runCatching { LenientJson.decodeFromString(extrasSerializer, e.extrasJson) }.getOrDefault(emptyMap()),
            credentials = creds,
        )
        return SavedDevice(config, e.room, DeviceIcon.of(e.icon), e.favorite, e.sortOrder, e.channelNames.split("|").filter { it.isNotEmpty() })
    }

    private fun toEntity(d: SavedDevice, addedAt: Long): DeviceEntity = DeviceEntity(
        id = d.config.id,
        brand = d.config.brand.name,
        name = d.config.name,
        host = d.config.host,
        port = d.config.port,
        model = d.config.model,
        mac = d.config.mac,
        protocolVersion = d.config.protocolVersion,
        channels = d.config.channels,
        capabilities = d.config.capabilities.joinToString(",") { it.name },
        extrasJson = LenientJson.encodeToString(extrasSerializer, d.config.extras),
        room = d.room,
        icon = d.icon.name,
        favorite = d.favorite,
        sortOrder = d.sortOrder,
        secretBlob = secretBox.seal(d.config.credentials, d.config.id),
        addedAt = addedAt,
        channelNames = d.channelNames.joinToString("|"),
    )

    suspend fun save(d: SavedDevice) {
        val existing = dao.get(d.id)
        dao.upsert(toEntity(d, existing?.addedAt ?: System.currentTimeMillis()))
        diagnostics.registerSecrets(d.id, d.config.credentials.secretValues())
    }

    /** Replaces a device whose stable ID changed (e.g. an IP-keyed placeholder that was identified). */
    suspend fun replaceId(oldId: String, d: SavedDevice) {
        if (oldId != d.id) {
            dao.delete(oldId)
            db.schedules().deleteForDevice(oldId)
        }
        save(d)
    }

    suspend fun update(id: String, transform: (SavedDevice) -> SavedDevice) {
        val d = get(id) ?: return
        save(transform(d))
    }

    suspend fun updateHost(id: String, host: String, port: Int?) = dao.updateHost(id, host, port)

    suspend fun remove(id: String) {
        dao.delete(id)
        db.schedules().deleteForDevice(id)
    }

    suspend fun seedDemo() {
        DemoDriver.demoDevices().forEachIndexed { i, c ->
            if (dao.get(c.id) == null) save(
                SavedDevice(
                    config = c, room = c.extras["demo.room"] ?: "Home", icon = DeviceIcon.guess(c.name, c.channels).let {
                        when (c.extras["demo.kind"]) {
                            "heater" -> DeviceIcon.HEATER; "coffee" -> DeviceIcon.COFFEE; "freezer" -> DeviceIcon.FRIDGE
                            "lights" -> DeviceIcon.LIGHTS; "fan" -> DeviceIcon.FAN; else -> it
                        }
                    },
                    favorite = i < 3, sortOrder = i, channelNames = emptyList(),
                ),
            )
        }
    }

    suspend fun clearDemo() = dao.deleteDemo()

    // ---------------- export / import ----------------

    @Serializable
    data class ExportDevice(
        val config: DeviceConfig,
        val room: String,
        val icon: String,
        val favorite: Boolean,
        val channelNames: List<String> = emptyList(),
    )

    @Serializable
    data class ExportScene(val name: String, val icon: String, val actionsJson: String)

    @Serializable
    data class ExportFile(
        val app: String = "PlugHub",
        val version: Int = 1,
        val includesSecrets: Boolean,
        val devices: List<ExportDevice>,
        val scenes: List<ExportScene> = emptyList(),
    )

    suspend fun exportJson(includeSecrets: Boolean): String {
        val devices = all().filter { it.config.brand != Brand.DEMO }.map { d ->
            ExportDevice(
                config = if (includeSecrets) d.config else d.config.copy(credentials = Credentials()),
                room = d.room, icon = d.icon.name, favorite = d.favorite, channelNames = d.channelNames,
            )
        }
        val scenes = db.scenes().all().map { ExportScene(it.name, it.icon, it.actionsJson) }
        val pretty = kotlinx.serialization.json.Json { prettyPrint = true; encodeDefaults = true }
        return pretty.encodeToString(ExportFile.serializer(), ExportFile(includesSecrets = includeSecrets, devices = devices, scenes = scenes))
    }

    /** Returns the number of devices imported. Existing devices keep their secrets if the file has none. */
    suspend fun importJson(json: String): Int {
        val file = LenientJson.decodeFromString(ExportFile.serializer(), json)
        file.devices.forEachIndexed { i, e ->
            val existing = get(e.config.id)
            val creds = if (e.config.credentials.isEmpty) existing?.config?.credentials ?: Credentials() else e.config.credentials
            save(SavedDevice(e.config.copy(credentials = creds), e.room, DeviceIcon.of(e.icon), e.favorite, existing?.sortOrder ?: (1000 + i), e.channelNames))
        }
        file.scenes.forEach { db.scenes().upsert(SceneEntity(name = it.name, icon = it.icon, actionsJson = it.actionsJson)) }
        return file.devices.size
    }
}
