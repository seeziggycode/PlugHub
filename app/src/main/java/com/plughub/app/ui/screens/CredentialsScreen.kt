package com.plughub.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.plughub.app.control.DeviceController
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.SettingsRepository
import com.plughub.app.ui.LocalSnackbar
import com.plughub.core.driver.PlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.Credentials
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CredentialsViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val repo: DeviceRepository,
    private val controller: DeviceController,
    private val settings: SettingsRepository,
) : ViewModel() {
    val id: String = checkNotNull(handle["id"])
    val device = repo.observe(id).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    suspend fun tpLink(): Credentials? = settings.tpLinkAccount()

    /** Saves and re-tests. Returns null on success, else a message saying what to do next. */
    suspend fun save(creds: Credentials, version: String?, rememberTpLink: Boolean): String? {
        if (version != null) repo.update(id) { it.copy(config = it.config.copy(protocolVersion = version)) }
        if (rememberTpLink && !creds.username.isNullOrBlank()) settings.setTpLinkAccount(creds.username!!, creds.password.orEmpty())
        val r = controller.updateCredentials(id, creds)
        val status = controller.status(id)
        return r.exceptionOrNull()?.let { (it as? PlugException)?.userMessage ?: "That didn't work. Check the details and try again." }
            ?: status.problem
    }
}

@Composable
fun CredentialsScreen(onBack: () -> Unit, onTuyaKeys: () -> Unit, vm: CredentialsViewModel = hiltViewModel()) {
    val d by vm.device.collectAsStateWithLifecycle()
    val device = d ?: run { SimpleScreen("Password or key", onBack) {}; return }
    val cfg = device.config
    val c = cfg.credentials
    var key by remember(cfg.id) { mutableStateOf(c.localKey.orEmpty()) }
    var user by remember(cfg.id) { mutableStateOf(c.username.orEmpty()) }
    var pass by remember(cfg.id) { mutableStateOf(c.password.orEmpty()) }
    var devKey by remember(cfg.id) { mutableStateOf(c.deviceKey.orEmpty()) }
    var version by remember(cfg.id) { mutableStateOf(cfg.protocolVersion ?: "3.3") }
    var rememberTp by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    val isTp = cfg.brand == Brand.KASA || cfg.brand == Brand.TAPO

    LaunchedEffect(cfg.id) {
        if (isTp && user.isBlank()) vm.tpLink()?.let { user = it.username.orEmpty(); pass = it.password.orEmpty() }
    }

    SimpleScreen("Password or key", onBack) {
        Text(cfg.name, style = MaterialTheme.typography.titleLarge)
        when (cfg.brand) {
            Brand.TUYA -> {
                Text(
                    "Smart Life plugs need a \"local key\" before PlugHub can control them. " +
                        "The easiest way is to import all your keys at once.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = onTuyaKeys, modifier = Modifier.fillMaxWidth()) { Text("Import keys for all my Smart Life plugs") }
                SecretField(key, { key = it.trim() }, "Local key", "16 characters, from devices.json or the Tuya developer site")
                Text("Protocol version (Advanced)", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("3.1", "3.3", "3.4", "3.5").forEach { v ->
                        FilterChip(selected = version == v, onClick = { version = v }, label = { Text(v) })
                    }
                }
                Text("If you're not sure, leave it as found. Most plugs from 2020–2022 use 3.3, newer ones 3.4 or 3.5.", style = MaterialTheme.typography.bodySmall)
            }
            Brand.KASA, Brand.TAPO -> {
                Text(
                    "Newer TP-Link plugs need your TP-Link (Kasa/Tapo app) email and password. " +
                        "PlugHub uses them only to talk to the plug on your Wi-Fi; they're stored encrypted on this phone.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                PlainField(user, { user = it.trim() }, "TP-Link email", keyboard = androidx.compose.ui.text.input.KeyboardType.Email)
                SecretField(pass, { pass = it }, "TP-Link password")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberTp, onCheckedChange = { rememberTp = it })
                    Text("Use this for all my TP-Link plugs")
                }
            }
            Brand.SONOFF -> {
                Text("Sonoff plugs not in DIY mode need their device key (\"devicekey\" from the eWeLink cloud export).", style = MaterialTheme.typography.bodyMedium)
                SecretField(devKey, { devKey = it.trim() }, "Device key")
            }
            else -> {
                Text("If you set a password on the plug's own web page, enter it here.", style = MaterialTheme.typography.bodyMedium)
                PlainField(user, { user = it.trim() }, "User name", if (cfg.brand == Brand.SHELLY) "Shelly Plus/Pro always use \"admin\"" else null)
                SecretField(pass, { pass = it }, "Password")
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            enabled = !busy,
            onClick = {
                busy = true; error = null
                scope.launch {
                    val creds = Credentials(
                        localKey = key.ifBlank { null },
                        username = user.ifBlank { null },
                        password = pass.ifBlank { null },
                        deviceKey = devKey.ifBlank { null },
                    )
                    val msg = vm.save(creds, if (cfg.brand == Brand.TUYA) version else null, isTp && rememberTp)
                    busy = false
                    if (msg == null) { snackbar.showSnackbar("Saved. ${cfg.name} is working."); onBack() } else error = msg
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
            Text(if (busy) "Checking…" else "Save and test")
        }
    }
}
