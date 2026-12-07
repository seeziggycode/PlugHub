package com.plughub.app.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.plughub.app.control.DeviceController
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.SettingsRepository
import com.plughub.app.diagnostics.DiagnosticsLog
import com.plughub.app.discovery.AndroidDiscovery
import com.plughub.app.ui.LocalSnackbar
import com.plughub.app.ui.components.Badge
import com.plughub.app.ui.components.PlugPermissions
import com.plughub.app.ui.components.rememberPermissionGate
import com.plughub.core.model.Brand
import com.plughub.core.model.Ids
import com.plughub.core.protocol.tuya.TinyTuyaImport
import com.plughub.core.protocol.tuya.TuyaCloud
import com.plughub.core.protocol.tuya.TuyaKeyRecord
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Where a key's plug was seen on the Wi-Fi (from its own broadcast). */
data class SeenAt(val host: String, val version: String?)

data class TuyaKeysUi(
    val records: List<TuyaKeyRecord> = emptyList(),
    val selected: Set<String> = emptySet(),
    val seen: Map<String, SeenAt> = emptyMap(),
    val listening: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val showAll: Boolean = false,
)

@HiltViewModel
class TuyaKeysViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val discovery: AndroidDiscovery,
    private val controller: DeviceController,
    private val repo: DeviceRepository,
    private val settings: SettingsRepository,
    private val log: DiagnosticsLog,
) : ViewModel() {
    private val _ui = MutableStateFlow(TuyaKeysUi())
    val ui = _ui.asStateFlow()
    val region = settings.settings.map { it.tuyaRegion }.stateIn(viewModelScope, SharingStarted.Eagerly, "AMERICA")
    private var listenJob: Job? = null

    fun importFile(uri: Uri) = viewModelScope.launch {
        _ui.update { it.copy(loading = true, error = null) }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: error("empty")
                TinyTuyaImport.parse(text)
            }
        }
        result.fold(
            onSuccess = { list ->
                if (list.isEmpty()) _ui.update { it.copy(loading = false, error = "That file has no devices with keys in it. Pick the devices.json made by the tinytuya wizard.") }
                else loaded(list)
            },
            onFailure = { _ui.update { it.copy(loading = false, error = "That doesn't look like a devices.json file. Pick the devices.json made by the tinytuya wizard.") } },
        )
    }

    fun fetchCloud(accessId: String, secret: String, regionName: String) = viewModelScope.launch {
        settings.setTuyaRegion(regionName)
        _ui.update { it.copy(loading = true, error = null) }
        val region = runCatching { TuyaCloud.Region.valueOf(regionName) }.getOrDefault(TuyaCloud.Region.AMERICA)
        try {
            val list = TuyaCloud(accessId.trim(), secret.trim(), region, log).fetchDevices()
            if (list.isEmpty()) _ui.update { it.copy(loading = false, error = "Your Tuya project has no devices yet. On iot.tuya.com, open your project > Devices > Link App Account and scan the QR code with Smart Life, then try again.") }
            else loaded(list)
        } catch (e: TuyaCloud.CloudException) {
            _ui.update { it.copy(loading = false, error = e.userMessage) }
        } catch (e: Exception) {
            _ui.update { it.copy(loading = false, error = "Couldn't reach the Tuya website. Check your phone has internet and try again.") }
        }
    }

    private fun loaded(list: List<TuyaKeyRecord>) {
        _ui.update { s -> s.copy(loading = false, records = list, selected = list.filter { it.looksLikePlug }.map { it.deviceId }.toSet()) }
        listen()
    }

    /** Listens for Tuya broadcasts so each key can be matched to the plug's current IP. */
    fun listen() {
        listenJob?.cancel()
        if (!discovery.onLocalNetwork()) return
        listenJob = viewModelScope.launch {
            _ui.update { it.copy(listening = true) }
            try {
                discovery.listen(Brand.TUYA, 10_000).collect { d ->
                    val devId = d.extras["tuya.deviceId"] ?: d.stableId.substringAfter("tuya:")
                    _ui.update { it.copy(seen = it.seen + (devId to SeenAt(d.host, d.protocolVersion))) }
                }
            } finally {
                _ui.update { it.copy(listening = false) }
            }
        }
    }

    fun toggle(id: String) = _ui.update { s -> s.copy(selected = if (id in s.selected) s.selected - id else s.selected + id) }
    fun setShowAll(on: Boolean) = _ui.update { it.copy(showAll = on) }

    /** Adds the selected plugs (or gives keys to ones already saved). Returns how many. */
    suspend fun addSelected(): Int {
        val s = _ui.value
        var n = 0
        for (r in s.records.filter { it.deviceId in s.selected }) {
            val seen = s.seen[r.deviceId]
            var cfg = r.toConfig(seen?.host)
            if (seen?.version != null && r.version.isNullOrBlank()) cfg = cfg.copy(protocolVersion = seen.version)
            val existing = repo.get(Ids.of(Brand.TUYA, r.deviceId))
            if (existing != null) {
                if (existing.config.host.isNotBlank() && cfg.host.isBlank()) cfg = cfg.copy(host = existing.config.host)
                repo.save(existing.copy(config = cfg.copy(name = existing.name)))
                controller.updateCredentials(existing.id, cfg.credentials)
            } else {
                controller.addDevice(cfg, room = "", icon = null)
            }
            n++
        }
        return n
    }

    override fun onCleared() { listenJob?.cancel() }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun TuyaKeysScreen(onBack: () -> Unit, onGuide: () -> Unit, onDone: () -> Unit, vm: TuyaKeysViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val savedRegion by vm.region.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importFile) }
    val gate = rememberPermissionGate(PlugPermissions.localNetwork())
    var showCloud by remember { mutableStateOf(false) }
    var accessId by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var region by remember(savedRegion) { mutableStateOf(savedRegion) }
    var adding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current

    SimpleScreen("Smart Life keys", onBack) {
        Text(
            "Smart Life and other Tuya plugs only accept commands signed with their own \"local key\". " +
                "You get the keys once, then PlugHub works entirely on your Wi-Fi.",
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(onClick = onGuide) { Text("How do I get my keys? (step-by-step)") }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Option 1: Import a file", style = MaterialTheme.typography.titleMedium)
                Text("Pick the devices.json file made by the tinytuya wizard on a computer.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) }) { Text("Choose devices.json") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Option 2: Get them from Tuya (one time)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Uses the free Tuya developer account linked to your Smart Life app. This is the only time PlugHub contacts the internet, and only when you tap Get keys.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (!showCloud) OutlinedButton(onClick = { showCloud = true }) { Text("Enter developer details") }
                else {
                    PlainField(accessId, { accessId = it }, "Access ID / Client ID")
                    SecretField(secret, { secret = it }, "Access Secret / Client Secret", "Used once and not saved")
                    Text("Data center (same as your Tuya project)", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TuyaCloud.Region.entries.forEach { r ->
                            FilterChip(selected = region == r.name, onClick = { region = r.name }, label = { Text(r.label) })
                        }
                    }
                    Button(
                        enabled = accessId.isNotBlank() && secret.isNotBlank() && !ui.loading,
                        onClick = { vm.fetchCloud(accessId, secret, region) },
                    ) { Text("Get keys") }
                }
            }
        }

        if (ui.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        if (ui.records.isNotEmpty()) {
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Found ${ui.records.size} devices", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (ui.listening) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else TextButton(onClick = { gate { ok -> if (ok) vm.listen() } }) { Text("Look on Wi-Fi again") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Show lights, sensors and other non-plugs", modifier = Modifier.weight(1f))
                Switch(checked = ui.showAll, onCheckedChange = vm::setShowAll)
            }
            ui.records.filter { ui.showAll || it.looksLikePlug }.forEach { r ->
                val checked = r.deviceId in ui.selected
                Row(
                    Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = { vm.toggle(r.deviceId) }).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(r.name, style = MaterialTheme.typography.bodyLarge)
                        val seen = ui.seen[r.deviceId]
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (seen != null) Badge("On your Wi-Fi at ${seen.host}")
                            else Badge(if (ui.listening) "Looking…" else "Not seen yet", warning = !ui.listening)
                            r.productName?.let { Badge(it) }
                        }
                    }
                }
            }
            if (!ui.listening && ui.records.any { it.deviceId in ui.selected && it.deviceId !in ui.seen && it.ip.isNullOrBlank() }) {
                Text(
                    "Some plugs weren't seen. Make sure they're plugged in and on the same Wi-Fi. You can add them anyway; PlugHub will keep looking for them.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Button(
                enabled = ui.selected.isNotEmpty() && !adding,
                onClick = {
                    adding = true
                    scope.launch {
                        val n = vm.addSelected()
                        adding = false
                        snackbar.showSnackbar("Added $n plug${if (n == 1) "" else "s"}.")
                        onDone()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (adding) "Adding…" else "Add ${ui.selected.size} selected") }
        }
    }
}
