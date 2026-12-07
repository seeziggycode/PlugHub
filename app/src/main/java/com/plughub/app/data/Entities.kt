package com.plughub.app.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * A saved device. [id] is the stable MAC/device-ID based identity; [host] is only the
 * last known address. Secrets live in [secretBlob], encrypted with Tink.
 */
@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val id: String,
    val brand: String,
    val name: String,
    val host: String,
    val port: Int?,
    val model: String?,
    val mac: String?,
    val protocolVersion: String?,
    val channels: Int,
    /** Comma-separated Capability names. */
    val capabilities: String,
    /** JSON object of driver extras. */
    val extrasJson: String,
    val room: String,
    val icon: String,
    val favorite: Boolean,
    val sortOrder: Int,
    /** Tink AEAD ciphertext (Base64) of the Credentials JSON, or null. */
    val secretBlob: String?,
    val addedAt: Long,
    /** Names for outlets on a strip, "|" separated; blank = default names. */
    val channelNames: String = "",
)

@Entity(tableName = "scenes")
data class SceneEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val icon: String,
    /** JSON list of SceneAction. */
    val actionsJson: String,
    val favorite: Boolean = false,
)

/**
 * A schedule. When [onDevice] is true it lives on the plug ([deviceRuleId]) and this row is
 * just a mirror for display; otherwise the phone runs it with exact alarms.
 */
@Entity(tableName = "schedules")
data class ScheduleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val deviceId: String,
    val channel: Int,
    val hour: Int,
    val minute: Int,
    /** ISO days 1..7, comma-separated. */
    val days: String,
    val turnOn: Boolean,
    val enabled: Boolean,
    val onDevice: Boolean,
    val deviceRuleId: String?,
    /** For phone-run one-shot countdowns: epoch millis to fire at, else null. */
    val oneShotAt: Long? = null,
)

@Dao
interface DeviceDao {
    @Query("SELECT * FROM devices ORDER BY room, sortOrder, name")
    fun observeAll(): Flow<List<DeviceEntity>>

    @Query("SELECT * FROM devices ORDER BY room, sortOrder, name")
    suspend fun all(): List<DeviceEntity>

    @Query("SELECT * FROM devices WHERE id = :id")
    suspend fun get(id: String): DeviceEntity?

    @Query("SELECT * FROM devices WHERE id = :id")
    fun observe(id: String): Flow<DeviceEntity?>

    @Upsert
    suspend fun upsert(device: DeviceEntity)

    @Query("DELETE FROM devices WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE devices SET host = :host, port = :port WHERE id = :id")
    suspend fun updateHost(id: String, host: String, port: Int?)

    @Query("DELETE FROM devices WHERE brand = 'DEMO'")
    suspend fun deleteDemo()
}

@Dao
interface SceneDao {
    @Query("SELECT * FROM scenes ORDER BY name")
    fun observeAll(): Flow<List<SceneEntity>>

    @Query("SELECT * FROM scenes")
    suspend fun all(): List<SceneEntity>

    @Query("SELECT * FROM scenes WHERE id = :id")
    suspend fun get(id: Long): SceneEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(scene: SceneEntity): Long

    @Query("DELETE FROM scenes WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface ScheduleDao {
    @Query("SELECT * FROM schedules WHERE deviceId = :deviceId ORDER BY hour, minute")
    fun observeFor(deviceId: String): Flow<List<ScheduleEntity>>

    @Query("SELECT * FROM schedules WHERE onDevice = 0 AND enabled = 1")
    suspend fun phoneRun(): List<ScheduleEntity>

    @Query("SELECT * FROM schedules")
    suspend fun all(): List<ScheduleEntity>

    @Query("SELECT * FROM schedules WHERE id = :id")
    suspend fun get(id: Long): ScheduleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(s: ScheduleEntity): Long

    @Query("DELETE FROM schedules WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM schedules WHERE deviceId = :deviceId AND onDevice = 1")
    suspend fun clearDeviceMirror(deviceId: String)

    @Query("DELETE FROM schedules WHERE deviceId = :deviceId")
    suspend fun deleteForDevice(deviceId: String)
}

@Database(entities = [DeviceEntity::class, SceneEntity::class, ScheduleEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun devices(): DeviceDao
    abstract fun scenes(): SceneDao
    abstract fun schedules(): ScheduleDao
}
