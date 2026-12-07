package com.plughub.app.ui.screens

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.plughub.app.BuildConfig
import com.plughub.app.data.AppSettings
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.SettingsRepository
import com.plughub.app.ui.LocalSnackbar
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val repo: DeviceRepository,
) : ViewModel() {
    val state = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    fun setDemo(on: Boolean) = viewModelScope.launch { settings.setDemoMode(on) }
    fun setSweep(on: Boolean) = viewModelScope.launch { settings.setNetworkSweep(on) }
    fun setPoll(s: Int) = viewModelScope.launch { settings.setPollSeconds(s) }
    fun batteryGuideSeen() = viewModelScope.launch { settings.setBatteryGuideSeen() }
    suspend fun tpLinkUser(): String? = settings.tpLinkAccount()?.username
    suspend fun setTpLink(user: String, pass: String) = settings.setTpLinkAccount(user, pass)

    suspend fun export(uri: Uri, includeSecrets: Boolean): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val json = repo.exportJson(includeSecrets)
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray()) } ?: error("no stream")
        }.isSuccess
    }

    suspend fun import(uri: Uri): Int? = withContext(Dispatchers.IO) {
        runCatching {
            val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: error("no stream")
            repo.importJson(text)
        }.getOrNull()
    }
}

/** True when Android won't put PlugHub to sleep (needed for phone-run schedules on Samsung). */
private fun batteryUnrestricted(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

private fun exactAlarmsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onDiagnostics: () -> Unit,
    onProvision: () -> Unit,
    onTuyaKeys: () -> Unit,
    vm: SettingsViewModel = hiltViewModel(),
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var includeSecrets by remember { mutableStateOf(false) }
    var confirmSecrets by remember { mutableStateOf(false) }
    var showTpLink by remember { mutableStateOf(false) }
    var showSamsung by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }

    // Re-check battery / alarm permissions when coming back from system settings.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) refreshTick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val battOk = remember(refreshTick) { batteryUnrestricted(context) }
    val alarmsOk = remember(refreshTick) { exactAlarmsAllowed(context) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val ok = vm.export(uri, includeSecrets)
            snackbar.showSnackbar(if (ok) "Saved your plugs to a file." else "Couldn't save the file. Try a different folder.")
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val n = vm.import(uri)
            snackbar.showSnackbar(if (n == null) "That file isn't a PlugHub export." else "Restored $n plug${if (n == 1) "" else "s"}.")
        }
    }

    fun open(intent: Intent) = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    SimpleScreen("Settings", onBack) {
        Heading("Plugs")
        SwitchRow("Demo plugs", "Pretend plugs to try PlugHub without any hardware.", s.demoMode, vm::setDemo)
        SwitchRow("Search harder", "When finding plugs, also check every address on your Wi-Fi. Finds more plugs, takes a bit longer.", s.networkSweep, vm::setSweep)
        OutlinedButton(onClick = onProvision, modifier = Modifier.fillMaxWidth()) { Text("Set up a brand-new plug") }
        OutlinedButton(onClick = onTuyaKeys, modifier = Modifier.fillMaxWidth()) { Text("Smart Life keys") }
        OutlinedButton(onClick = { showTpLink = true }, modifier = Modifier.fillMaxWidth()) { Text("TP-Link account (Kasa / Tapo)") }

        HorizontalDivider()
        Heading("Schedules that run from this phone")
        Text(
            "Some plugs can't store schedules themselves, so this phone switches them. For that to work on time, Android must let PlugHub wake up.",
            style = MaterialTheme.typography.bodyMedium,
        )
        StatusRow("Allowed to run in the background", battOk) {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) StatusRow("Allowed to set exact alarms", alarmsOk) {
            open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")))
        }
        if (Build.MANUFACTURER.equals("samsung", ignoreCase = true) || !s.batteryGuideSeen) {
            TextButton(onClick = { showSamsung = true; vm.batteryGuideSeen() }) { Text("Samsung phone? Extra steps") }
        }

        HorizontalDivider()
        Heading("Back up")
        Text("Save your plugs, rooms and scenes to a file, for a new phone or a reset.", style = MaterialTheme.typography.bodyMedium)
        Row(
            Modifier.fillMaxWidth().toggleable(includeSecrets, role = Role.Checkbox) { if (it) confirmSecrets = true else includeSecrets = false },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = includeSecrets, onCheckedChange = null)
            Text("Include keys and passwords", Modifier.padding(start = 8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { exporter.launch("plughub-backup.json") }) { Text("Save to file") }
            OutlinedButton(onClick = { importer.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text("Restore from file") }
        }

        HorizontalDivider()
        Heading("Help")
        OutlinedButton(onClick = onDiagnostics, modifier = Modifier.fillMaxWidth()) { Text("Diagnostics log") }
        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced" else "Advanced") }
        if (advanced) {
            Text("Check plugs every ${s.pollSeconds} seconds while the app is open", style = MaterialTheme.typography.bodyMedium)
            var poll by remember(s.pollSeconds) { mutableStateOf(s.pollSeconds.toFloat()) }
            Slider(value = poll, onValueChange = { poll = it }, onValueChangeFinished = { vm.setPoll(poll.toInt()) }, valueRange = 2f..60f)
        }

        HorizontalDivider()
        Heading("Privacy")
        Text(
            "PlugHub talks only to plugs on your own Wi-Fi. It has no account, no ads and no tracking. The only time it uses the internet is if you choose \"Get keys from Tuya\". " +
                "Keys and passwords are encrypted on this phone.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("PlugHub ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
    }

    if (confirmSecrets) AlertDialog(
        onDismissRequest = { confirmSecrets = false },
        title = { Text("Include keys and passwords?") },
        text = { Text("Anyone with the file could control your plugs. Only do this if you'll keep the file somewhere private.") },
        confirmButton = { TextButton(onClick = { includeSecrets = true; confirmSecrets = false }) { Text("Include them") } },
        dismissButton = { TextButton(onClick = { confirmSecrets = false }) { Text("Cancel") } },
    )

    if (showTpLink) {
        var user by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        LaunchedEffect(Unit) { user = vm.tpLinkUser().orEmpty() }
        AlertDialog(
            onDismissRequest = { showTpLink = false },
            title = { Text("TP-Link account") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The email and password you use in the Kasa or Tapo app. Newer TP-Link plugs need it, even on your own Wi-Fi. Stored encrypted on this phone.")
                    PlainField(user, { user = it.trim() }, "Email", keyboard = androidx.compose.ui.text.input.KeyboardType.Email)
                    SecretField(pass, { pass = it }, "Password")
                }
            },
            confirmButton = {
                TextButton(enabled = user.isNotBlank() && pass.isNotEmpty(), onClick = {
                    scope.launch { vm.setTpLink(user, pass); showTpLink = false; snackbar.showSnackbar("Saved. It'll be used for new TP-Link plugs.") }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showTpLink = false }) { Text("Cancel") } },
        )
    }

    if (showSamsung) AlertDialog(
        onDismissRequest = { showSamsung = false },
        title = { Text("Samsung phones") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Samsung puts unused apps to sleep, which can delay schedules that run from this phone. To stop that:")
                Text("1. Open Settings > Apps > PlugHub > Battery.")
                Text("2. Choose \"Unrestricted\".")
                Text("3. Open Settings > Battery > Background usage limits.")
                Text("4. Make sure PlugHub is not under \"Sleeping apps\" or \"Deep sleeping apps\". Add it to \"Never sleeping apps\".")
                Text("Schedules saved on the plug itself are not affected.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                showSamsung = false
                open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }) { Text("Open app settings") }
        },
        dismissButton = { TextButton(onClick = { showSamsung = false }) { Text("Done") } },
    )
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.semantics { heading() })
}

@Composable
private fun SwitchRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun StatusRow(title: String, ok: Boolean, fix: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(if (ok) "✓ Yes" else "✗ Not yet", style = MaterialTheme.typography.bodyMedium, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            if (!ok) Button(onClick = fix) { Text("Fix") }
        }
    }
}
