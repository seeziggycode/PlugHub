package com.plughub.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.plughub.core.model.Credentials
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

data class AppSettings(
    val onboardingDone: Boolean = false,
    val demoMode: Boolean = false,
    val networkSweep: Boolean = true,
    val pollSeconds: Int = 5,
    val tuyaRegion: String = "AMERICA",
    val tileDeviceId: String? = null,
    val batteryGuideSeen: Boolean = false,
)

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secretBox: SecretBox,
) {
    private object K {
        val onboarding = booleanPreferencesKey("onboarding_done")
        val demo = booleanPreferencesKey("demo_mode")
        val sweep = booleanPreferencesKey("network_sweep")
        val poll = intPreferencesKey("poll_seconds")
        val region = stringPreferencesKey("tuya_region")
        val tile = stringPreferencesKey("tile_device")
        val battery = booleanPreferencesKey("battery_guide_seen")
        val tplinkUser = stringPreferencesKey("tplink_user_enc")
        val tplinkPass = stringPreferencesKey("tplink_pass_enc")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p ->
        AppSettings(
            onboardingDone = p[K.onboarding] ?: false,
            demoMode = p[K.demo] ?: false,
            networkSweep = p[K.sweep] ?: true,
            pollSeconds = p[K.poll] ?: 5,
            tuyaRegion = p[K.region] ?: "AMERICA",
            tileDeviceId = p[K.tile],
            batteryGuideSeen = p[K.battery] ?: false,
        )
    }

    suspend fun current() = settings.first()

    suspend fun setOnboardingDone() = context.dataStore.edit { it[K.onboarding] = true }
    suspend fun setDemoMode(on: Boolean) = context.dataStore.edit { it[K.demo] = on }
    suspend fun setNetworkSweep(on: Boolean) = context.dataStore.edit { it[K.sweep] = on }
    suspend fun setPollSeconds(s: Int) = context.dataStore.edit { it[K.poll] = s.coerceIn(2, 60) }
    suspend fun setTuyaRegion(r: String) = context.dataStore.edit { it[K.region] = r }
    suspend fun setBatteryGuideSeen() = context.dataStore.edit { it[K.battery] = true }
    suspend fun setTileDevice(id: String?) = context.dataStore.edit { if (id == null) it.remove(K.tile) else it[K.tile] = id }

    /** One TP-Link account works for every Kasa/Tapo plug, so it is stored once (encrypted). */
    suspend fun setTpLinkAccount(user: String, pass: String) = context.dataStore.edit {
        it[K.tplinkUser] = secretBox.sealString(user, "tplink.user")
        it[K.tplinkPass] = secretBox.sealString(pass, "tplink.pass")
    }

    suspend fun tpLinkAccount(): Credentials? {
        val p = context.dataStore.data.first()
        val u = secretBox.openString(p[K.tplinkUser], "tplink.user") ?: return null
        val pw = secretBox.openString(p[K.tplinkPass], "tplink.pass") ?: return null
        return Credentials(username = u, password = pw)
    }
}
