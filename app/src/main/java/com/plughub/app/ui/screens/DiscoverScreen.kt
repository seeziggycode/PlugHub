package com.plughub.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.plughub.app.control.DeviceController
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.SettingsRepository
import com.plughub.app.discovery.AndroidDiscovery
import com.plughub.app.ui.LocalSnackbar
import com.plughub.app.ui.components.Badge
import com.plughub.app.ui.components.BrandMark
import com.plughub.app.ui.components.EmptyState
import com.plughub.app.ui.components.PlugPermissions
import com.plughub.app.ui.components.SectionHeader
import com.plughub.app.ui.components.rememberPermissionGate
import com.plughub.core.discovery.DiscoveryCoordinator
import com.plughub.core.model.Brand
import com.plughub.core.model.Credentials
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Needs
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DiscoverUi(
    val scanning: Boolean = false,
    val results: List<DiscoveredDevice> = emptyList(),
    val onWifi: Boolean = true,
    val finishedOnce: Boolean = false,
)

@HiltViewModel
class DiscoverViewModel @Inject constructor(
    private val discovery: AndroidDiscovery,
    private val controller: DeviceController,
    private val settings: SettingsRepository,
    repo: DeviceRepository,
    handle: androidx.lifecycle.SavedStateHandle,
) : ViewModel() {
    /** Address passed to "Add by IP address" / custom plug screens, if any. */
    val initialHost: String? = handle["host"]
    private val _ui = MutableStateFlow(DiscoverUi())
    val ui = _ui.asStateFlow()
    val savedIds = repo.observeDevices().map { l -> l.map { it.id }.toSet() }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val rooms = repo.observeDevices().map { l -> (l.map { it.room } + listOf("Living room", "Bedroom", "Kitchen", "Office")).distinct() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private var job: Job? = null

    fun scan() {
        job?.cancel()
        val onWifi = discovery.onLocalNetwork()
        _ui.value = DiscoverUi(scanning = onWifi, onWifi = onWifi)
        if (!onWifi) return
        job = viewModelScope.launch {
            val sweep = settings.current().networkSweep
            try {
                discovery.scan(sweep).collect { list -> _ui.value = _ui.value.copy(results = sortResults(list)) }
            } finally {
                _ui.value = _ui.value.copy(scanning = false, finishedOnce = true)
            }
        }
    }

    private fun sortResults(l: List<DiscoveredDevice>) = l.sortedWith(
        compareBy({ it.brand == Brand.UNKNOWN }, { it.brand == Brand.MATTER }, { it.needs != Needs.NONE }, { it.name }),
    )

    suspend fun tpLinkAccount(): Credentials? = settings.tpLinkAccount()

    /** Asks one address what it is (used by "Add by IP address"). */
    suspend fun probe(host: String): DiscoveredDevice = discovery.probeHost(host)
    fun onWifi() = discovery.onLocalNetwork()

    suspend fun add(d: DiscoveredDevice, room: String, creds: Credentials, rememberTpLink: Boolean): Result<String> {
        if (rememberTpLink && (d.brand == Brand.KASA || d.brand == Brand.TAPO) && !creds.username.isNullOrBlank()) {
            settings.setTpLinkAccount(creds.username!!, creds.password.orEmpty())
        }
        return controller.addDevice(d.toConfig(creds), room, null).map { it.id }
    }

    override fun onCleared() { job?.cancel() }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun DiscoverScreen(
    onBack: () -> Unit,
    onOpenDevice: (String) -> Unit,
    onTuyaKeys: () -> Unit,
    onManual: (String?) -> Unit,
    onGeneric: (String?) -> Unit,
    onProvision: () -> Unit,
    onTuyaGuide: () -> Unit,
    vm: DiscoverViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val saved by vm.savedIds.collectAsStateWithLifecycle()
    val rooms by vm.rooms.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(PlugPermissions.localNetwork())
    var selected by remember { mutableStateOf<DiscoveredDevice?>(null) }
    var unknown by remember { mutableStateOf<DiscoveredDevice?>(null) }
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) { gate { ok -> if (ok) vm.scan() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Find my plugs") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") } },
                actions = {
                    IconButton(onClick = { gate { ok -> if (ok) vm.scan() } }, enabled = !ui.scanning) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Search again")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (!ui.onWifi) {
            EmptyState(
                Icons.Outlined.WifiOff, "Connect to your home Wi-Fi",
                "Your phone needs to be on the same Wi-Fi as your plugs. Turn on Wi-Fi, join your home network, then search again.",
                Modifier.padding(padding),
            ) {
                Button(onClick = { context.startActivity(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Open Wi-Fi settings") }
                OutlinedButton(onClick = { gate { ok -> if (ok) vm.scan() } }) { Text("Search again") }
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    if (ui.scanning) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Looking around your Wi-Fi… this takes about 20 seconds.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
                    } else if (ui.finishedOnce) {
                        Text(
                            if (ui.results.isEmpty()) "No plugs found yet." else "Found ${ui.results.size} device${if (ui.results.size == 1) "" else "s"}.",
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }
            items(ui.results, key = { it.stableId }) { d ->
                val added = d.stableId in saved
                ListItem(
                    modifier = Modifier.clickable {
                        when {
                            added -> onOpenDevice(d.stableId)
                            d.brand == Brand.UNKNOWN -> unknown = d
                            else -> selected = d
                        }
                    }.heightIn(min = 64.dp),
                    leadingContent = { BrandMark(d.brand) },
                    headlineContent = { Text(d.name) },
                    supportingContent = {
                        Column {
                            Text(listOfNotNull(d.brand.displayName.takeIf { d.brand != Brand.UNKNOWN }, d.host).joinToString(" · "))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                                if (added) Badge("Added")
                                when (d.needs) {
                                    Needs.KEY -> Badge("Needs key", warning = true)
                                    Needs.LOGIN -> Badge("Needs login", warning = true)
                                    Needs.USE_GOOGLE_HOME -> Badge("Use Google Home", warning = true)
                                    Needs.IDENTIFY -> Badge("Tap for tips", warning = true)
                                    Needs.NONE -> if (!added) Badge("Ready")
                                }
                                if (d.channels > 1) Badge("${d.channels} outlets")
                            }
                        }
                    },
                )
                HorizontalDivider()
            }
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeader("Can't find your plug?", Modifier.semantics { heading() })
                    Text("Make sure it's plugged in and set up on this Wi-Fi in its own app first. Then try one of these:", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = onTuyaGuide, modifier = Modifier.fillMaxWidth()) { Text("It's a Smart Life / Tuya plug") }
                    OutlinedButton(onClick = { onManual(null) }, modifier = Modifier.fillMaxWidth()) { Text("Add by IP address") }
                    OutlinedButton(onClick = onProvision, modifier = Modifier.fillMaxWidth()) { Text("Set up a brand-new plug") }
                    OutlinedButton(onClick = { onGeneric(null) }, modifier = Modifier.fillMaxWidth()) { Text("Set up a custom web plug") }
                }
            }
        }
    }

    selected?.let { d ->
        AddSheet(
            device = d,
            rooms = rooms,
            loadTpLink = { vm.tpLinkAccount() },
            onDismiss = { selected = null },
            onTuyaKeys = { selected = null; onTuyaKeys() },
            onOpenGoogleHome = {
                selected = null
                val intent = context.packageManager.getLaunchIntentForPackage("com.google.android.apps.chromecast.app")
                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.apps.chromecast.app"))
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            onAdd = { room, creds, remember ->
                scope.launch {
                    vm.add(d, room, creds, remember)
                        .onSuccess { id -> selected = null; onOpenDevice(id) }
                        .onFailure { e -> selected = null; snackbar.showSnackbar((e as? com.plughub.core.driver.PlugException)?.userMessage ?: "Couldn't add the plug. Try again.") }
                }
            },
        )
    }
    unknown?.let { d ->
        ModalBottomSheet(onDismissRequest = { unknown = null }) {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(d.name, style = MaterialTheme.typography.titleLarge)
                Text("We found something here but couldn't tell what it is. Some ideas:", style = MaterialTheme.typography.bodyMedium)
                DiscoveryCoordinator.identificationTips(d).forEach { tip -> Text("• $tip", style = MaterialTheme.typography.bodyMedium) }
                if (80 in d.openPorts) TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://${d.host}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                    Text("Open http://${d.host}")
                }
                Button(onClick = { unknown = null; onGeneric(d.host) }, modifier = Modifier.fillMaxWidth()) { Text("Set up as a custom web plug") }
                OutlinedButton(onClick = { unknown = null; onManual(d.host) }, modifier = Modifier.fillMaxWidth()) { Text("Try again by IP address") }
                Spacer(Modifier.size(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddSheet(
    device: DiscoveredDevice,
    rooms: List<String>,
    loadTpLink: suspend () -> Credentials?,
    onDismiss: () -> Unit,
    onTuyaKeys: () -> Unit,
    onOpenGoogleHome: () -> Unit,
    onAdd: (room: String, creds: Credentials, rememberTpLink: Boolean) -> Unit,
) {
    var room by remember { mutableStateOf(rooms.firstOrNull() ?: "Living room") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val tpLink = device.brand == Brand.KASA || device.brand == Brand.TAPO
    LaunchedEffect(device.stableId) { if (tpLink) loadTpLink()?.let { user = it.username.orEmpty(); pass = it.password.orEmpty() } }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BrandMark(device.brand)
                Column {
                    Text(device.name, style = MaterialTheme.typography.titleLarge)
                    Text("${device.brand.displayName} · ${device.host}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            when (device.needs) {
                Needs.USE_GOOGLE_HOME -> {
                    Text("This is a Matter device. PlugHub doesn't pair Matter devices itself; add it in the Google Home app, which takes about a minute.")
                    Button(onClick = onOpenGoogleHome, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Open Google Home") }
                    return@Column
                }
                Needs.KEY -> if (device.brand == Brand.TUYA) {
                    Text("Smart Life / Tuya plugs need a secret key before anyone else can control them. Getting it takes about 10 minutes, once, and we'll walk you through it.")
                    Button(onClick = onTuyaKeys, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Add keys") }
                    OutlinedButton(onClick = { busy = true; onAdd(room, Credentials(), false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Add now, key later") }
                    return@Column
                }
                else -> {}
            }
            OutlinedTextField(value = room, onValueChange = { room = it }, label = { Text("Room") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rooms.take(6).forEach { r -> androidx.compose.material3.FilterChip(selected = r == room, onClick = { room = r }, label = { Text(r) }) }
            }
            if (device.needs == Needs.LOGIN || tpLink || device.needs == Needs.KEY) {
                val label = when {
                    tpLink -> "TP-Link account (the one you use in the Kasa or Tapo app). New, never-set-up plugs often work without it."
                    device.brand == Brand.SONOFF -> "Device key (from the eWeLink app, see Advanced help)"
                    else -> "This plug is password-protected. Enter its password."
                }
                Text(label, style = MaterialTheme.typography.bodyMedium)
                if (device.brand != Brand.SONOFF && device.brand != Brand.SHELLY) {
                    OutlinedTextField(user, { user = it }, label = { Text(if (tpLink) "E-mail" else "User name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = if (tpLink) KeyboardType.Email else KeyboardType.Text))
                }
                OutlinedTextField(pass, { pass = it }, label = { Text(if (device.brand == Brand.SONOFF) "Device key" else "Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            }
            Button(
                onClick = {
                    busy = true
                    val creds = when (device.brand) {
                        Brand.SONOFF -> Credentials(deviceKey = pass.trim().ifEmpty { null })
                        Brand.SHELLY -> Credentials(username = "admin", password = pass.ifEmpty { null })
                        else -> Credentials(username = user.trim().ifEmpty { null }, password = pass.ifEmpty { null })
                    }
                    onAdd(room, creds, tpLink)
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text(if (busy) "Adding…" else "Add plug") }
            Spacer(Modifier.size(16.dp))
        }
    }
}
