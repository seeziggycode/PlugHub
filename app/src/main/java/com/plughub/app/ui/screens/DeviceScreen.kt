package com.plughub.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.plughub.app.control.Availability
import com.plughub.app.data.DeviceIcon
import com.plughub.app.data.SavedDevice
import com.plughub.app.data.ScheduleEntity
import com.plughub.app.schedule.AppScheduler
import com.plughub.app.ui.LocalSnackbar
import com.plughub.app.ui.components.BrandMark
import com.plughub.app.ui.components.PowerChart
import com.plughub.app.ui.components.SectionHeader
import com.plughub.app.ui.components.StatusLabel
import com.plughub.app.ui.components.formatDuration
import com.plughub.app.ui.components.formatWatts
import com.plughub.app.ui.components.statusText
import com.plughub.app.ui.components.vector
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.ScheduleSpec

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceScreen(
    onBack: () -> Unit,
    onCredentials: (String) -> Unit,
    onDiagnostics: (String) -> Unit,
    onTuyaKeys: () -> Unit,
    vm: DeviceViewModel = hiltViewModel(),
) {
    val device by vm.device.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val power by vm.power.collectAsStateWithLifecycle()
    val schedules by vm.scheduleList.collectAsStateWithLifecycle()
    val rooms by vm.rooms.collectAsStateWithLifecycle()
    val tileDevice by vm.tileDevice.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val d = device ?: run {
        Scaffold(topBar = { TopAppBar(title = { Text("") }, navigationIcon = { BackButton(onBack) }) }) { Column(Modifier.padding(it)) {} }
        return
    }
    val cfg = d.config
    var showRename by remember { mutableStateOf(false) }
    var showIcons by remember { mutableStateOf(false) }
    var showAddSchedule by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(d.name) },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = { vm.setFavorite(!d.favorite) }) {
                        Icon(
                            if (d.favorite) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                            contentDescription = if (d.favorite) "Remove from favourites" else "Add to favourites",
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // ---- power ----
            val st = status.state
            if (cfg.brand != Brand.MATTER) {
                if (cfg.channels <= 1) {
                    val on = st?.isOn(0) == true
                    Button(
                        onClick = { vm.toggleChannel(0) },
                        enabled = status.availability != Availability.NEEDS_ATTENTION,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).semantics { stateDescription = if (on) "On" else "Off" },
                    ) {
                        Icon(d.icon.vector(), contentDescription = null, modifier = Modifier.size(36.dp))
                        Spacer(Modifier.size(12.dp))
                        Text(if (on) "On, tap to turn off" else "Off, tap to turn on", style = MaterialTheme.typography.titleLarge)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { vm.toggleAll() }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                            Text(if (st?.anyOn == true) "Turn all off" else "Turn all on")
                        }
                    }
                    (0 until cfg.channels).forEach { ch ->
                        val on = st?.isOn(ch) == true
                        ListItem(
                            headlineContent = { Text(d.channelLabel(ch)) },
                            supportingContent = { Text(if (on) "On" else "Off") },
                            trailingContent = {
                                Switch(checked = on, onCheckedChange = { vm.toggleChannel(ch) }, enabled = status.availability != Availability.NEEDS_ATTENTION)
                            },
                        )
                    }
                }
            }
            StatusLabel(status.availability, statusText(d, status))

            // ---- problems, with the next step ----
            if (status.availability == Availability.OFFLINE || status.availability == Availability.NEEDS_ATTENTION || cfg.brand == Brand.MATTER) {
                ProblemCard(d, status.problem, onRetry = { vm.retry() }, onCredentials = { onCredentials(d.id) }, onTuyaKeys = onTuyaKeys)
            }

            // ---- power use ----
            if (cfg.has(Capability.METERING)) {
                SectionHeader("Power use", Modifier.semantics { heading() })
                Text(formatWatts(st?.powerW) ?: "—", style = MaterialTheme.typography.displaySmall)
                val extra = listOfNotNull(st?.voltageV?.let { "%.0f V".format(it) }, st?.currentA?.let { "%.2f A".format(it) }, st?.energyKwh?.let { "%.2f kWh total".format(it) })
                if (extra.isNotEmpty()) Text(extra.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                PowerChart(power)
                Text("Live, last few minutes", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // ---- timer ----
            if (cfg.brand != Brand.MATTER) {
                SectionHeader("Timer", Modifier.semantics { heading() })
                val remaining = st?.countdownSeconds?.takeIf { it > 0 }
                val phoneTimers = schedules.filter { it.oneShotAt != null }
                if (remaining != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Timer: ${formatDuration(remaining)} left", modifier = Modifier.weight(1f))
                        TextButton(onClick = { vm.cancelCountdown(0) }) { Text("Cancel") }
                    }
                }
                phoneTimers.forEach { t ->
                    val left = (((t.oneShotAt ?: 0) - System.currentTimeMillis()) / 1000).toInt().coerceAtLeast(0)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${if (t.turnOn) "On" else "Off"} in ${formatDuration(left)} (runs from this phone)", modifier = Modifier.weight(1f))
                        TextButton(onClick = { vm.deletePhoneTimer(t) }) { Text("Cancel") }
                    }
                }
                val turnOn = st?.anyOn != true
                Text(if (turnOn) "Turn on in…" else "Turn off in…", style = MaterialTheme.typography.bodyMedium)
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 60, 120, 240).forEach { m ->
                        OutlinedButton(onClick = { vm.startCountdown(m, 0, turnOn) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(if (m < 60) "$m min" else "${m / 60} h")
                        }
                    }
                }
                if (!cfg.has(Capability.DEVICE_COUNTDOWN)) {
                    Text("This plug can't keep time itself, so timers run from this phone.", style = MaterialTheme.typography.bodySmall)
                }
            }

            // ---- schedules ----
            if (cfg.brand != Brand.MATTER) {
                SectionHeader("Schedules", Modifier.semantics { heading() }) {
                    TextButton(onClick = { showAddSchedule = true }) { Text("Add") }
                }
                val onDevice = cfg.has(Capability.DEVICE_SCHEDULES)
                Text(
                    if (onDevice) "Saved on the plug, so they work even when your phone is off."
                    else "Runs from this phone. Keep PlugHub allowed to run in the background (Settings > Make schedules reliable).",
                    style = MaterialTheme.typography.bodySmall,
                )
                val weekly = schedules.filter { it.oneShotAt == null }
                if (weekly.isEmpty()) Text("No schedules yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                weekly.forEach { s -> ScheduleRow(s, d, onDelete = { vm.deleteSchedule(s) }, onEnabled = { vm.setScheduleEnabled(s, it) }) }
            }

            // ---- settings ----
            SectionHeader("About this plug", Modifier.semantics { heading() })
            ListItem(headlineContent = { Text("Name") }, supportingContent = { Text(d.name) }, trailingContent = { TextButton(onClick = { showRename = true }) { Text("Rename") } })
            ListItem(
                headlineContent = { Text("Picture") },
                leadingContent = { Icon(d.icon.vector(), contentDescription = null) },
                supportingContent = { Text(d.icon.label) },
                trailingContent = { TextButton(onClick = { showIcons = true }) { Text("Change") } },
            )
            RoomEditor(d.room, rooms) { vm.setRoom(it) }
            if (cfg.has(Capability.LED)) {
                val ledOn = st?.ledOn ?: true
                ListItem(
                    headlineContent = { Text("Status light") },
                    supportingContent = { Text("The small light on the plug") },
                    trailingContent = { Switch(checked = ledOn, onCheckedChange = { vm.setLed(it) }) },
                )
            }
            ListItem(
                headlineContent = { Text("Quick Settings tile") },
                supportingContent = { Text("Switch this plug from the notification shade") },
                trailingContent = { Switch(checked = tileDevice == d.id, onCheckedChange = { vm.setTile(it) }) },
            )
            if (cfg.channels > 1) {
                (0 until cfg.channels).forEach { ch ->
                    var name by remember(d.id, ch) { mutableStateOf(d.channelNames.getOrElse(ch) { "" }) }
                    OutlinedTextField(
                        value = name, onValueChange = { name = it; vm.setChannelName(ch, it) },
                        label = { Text("Outlet ${ch + 1} name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // ---- advanced ----
            TextButton(onClick = { advanced = !advanced }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Advanced")
                Icon(if (advanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
            }
            if (advanced) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BrandMark(cfg.brand, 32.dp); Text(cfg.brand.displayName, style = MaterialTheme.typography.titleSmall)
                        }
                        Mono("Device ID: ${cfg.id}")
                        Mono("Address: ${cfg.host}${cfg.port?.let { ":$it" } ?: ""}")
                        cfg.mac?.let { Mono("MAC: $it") }
                        cfg.model?.let { Mono("Model: $it") }
                        cfg.protocolVersion?.let { Mono("Protocol: $it") }
                        Mono("Features: ${cfg.capabilities.joinToString { it.name.lowercase().replace('_', ' ') }}")
                        status.lastSeen?.let { Mono("Last answer: ${java.text.DateFormat.getTimeInstance().format(java.util.Date(it))}") }
                        status.problem?.let { Mono("Last problem: $it") }
                    }
                }
                OutlinedButton(onClick = { onDiagnostics(d.id) }, modifier = Modifier.fillMaxWidth()) { Text("Diagnostics and raw log") }
                if (cfg.brand != Brand.DEMO && cfg.brand != Brand.MATTER) {
                    OutlinedButton(onClick = { onCredentials(d.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (cfg.brand == Brand.TUYA) "Change key or protocol version" else "Change login")
                    }
                }
                OutlinedButton(onClick = { confirmRemove = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.Delete, contentDescription = null); Text(" Remove from PlugHub")
                }
            }
            Spacer(Modifier.size(32.dp))
        }
    }

    if (showRename) {
        var text by remember { mutableStateOf(d.name) }
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Rename") },
            text = {
                Column {
                    OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") })
                    if (cfg.has(Capability.RENAME_ON_DEVICE)) Text("The plug's own name changes too.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = { vm.rename(text); showRename = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text("Cancel") } },
        )
    }
    if (showIcons) {
        AlertDialog(
            onDismissRequest = { showIcons = false },
            title = { Text("Choose a picture") },
            text = {
                LazyVerticalGrid(GridCells.Adaptive(88.dp), modifier = Modifier.heightIn(max = 420.dp)) {
                    items(DeviceIcon.entries.toList()) { icon ->
                        TextButton(onClick = { vm.setIcon(icon); showIcons = false }, modifier = Modifier.heightIn(min = 72.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(icon.vector(), contentDescription = null, modifier = Modifier.size(32.dp))
                                Text(icon.label, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showIcons = false }) { Text("Close") } },
        )
    }
    if (showAddSchedule) {
        AddScheduleDialog(d, onDismiss = { showAddSchedule = false }, onSave = { vm.addSchedule(it); showAddSchedule = false })
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${d.name}?") },
            text = { Text("The plug keeps working and its own schedules stay on it. You can find and add it again any time.") },
            confirmButton = { TextButton(onClick = { confirmRemove = false; vm.remove(onBack) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
}

@Composable
private fun Mono(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)

@Composable
private fun ProblemCard(d: SavedDevice, problem: String?, onRetry: () -> Unit, onCredentials: () -> Unit, onTuyaKeys: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val text = when {
                d.config.brand == Brand.MATTER -> "This is a Matter device. Control it from the Google Home app."
                else -> problem ?: "PlugHub can't reach this plug right now."
            }
            Text(text, style = MaterialTheme.typography.bodyLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val needsKey = problem?.contains("key", true) == true
                val needsLogin = problem?.contains("login", true) == true || problem?.contains("password", true) == true
                when {
                    d.config.brand == Brand.TUYA && needsKey -> {
                        Button(onClick = onTuyaKeys) { Text("Add key") }
                        OutlinedButton(onClick = onCredentials) { Text("Type it in") }
                    }
                    needsKey || needsLogin -> Button(onClick = onCredentials) { Text(if (needsKey) "Add key" else "Sign in") }
                    d.config.brand != Brand.MATTER -> Button(onClick = onRetry) { Text("Try again") }
                }
            }
        }
    }
}

@Composable
private fun ScheduleRow(s: ScheduleEntity, d: SavedDevice, onDelete: () -> Unit, onEnabled: (Boolean) -> Unit) {
    val days = s.days.split(",").mapNotNull { it.toIntOrNull() }.toSet()
    ListItem(
        headlineContent = { Text("%02d:%02d · %s".format(s.hour, s.minute, if (s.turnOn) "Turn on" else "Turn off")) },
        supportingContent = {
            Text(
                listOfNotNull(
                    AppScheduler.describeDays(days),
                    if (d.config.channels > 1) d.channelLabel(s.channel) else null,
                    if (s.onDevice) "Saved on the plug" else "Runs from this phone",
                ).joinToString(" · "),
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!s.onDevice) Switch(checked = s.enabled, onCheckedChange = onEnabled)
                IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = "Delete schedule") }
            }
        },
    )
    HorizontalDivider()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoomEditor(room: String, rooms: List<String>, onSet: (String) -> Unit) {
    var text by remember(room) { mutableStateOf(room) }
    Column(Modifier.padding(horizontal = 16.dp)) {
        OutlinedTextField(
            text, { text = it }, label = { Text("Room") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            trailingIcon = { if (text != room) TextButton(onClick = { onSet(text) }) { Text("Save") } },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (rooms + listOf("Living room", "Bedroom", "Kitchen", "Office")).distinct().take(8).forEach { r ->
                FilterChip(selected = r == room, onClick = { text = r; onSet(r) }, label = { Text(r) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AddScheduleDialog(d: SavedDevice, onDismiss: () -> Unit, onSave: (ScheduleSpec) -> Unit) {
    val time = rememberTimePickerState(initialHour = 7, initialMinute = 0)
    var days by remember { mutableStateOf(setOf(1, 2, 3, 4, 5, 6, 7)) }
    var turnOn by remember { mutableStateOf(true) }
    var channel by remember { mutableStateOf(0) }
    val dayNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New schedule") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TimePicker(state = time)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = turnOn, onClick = { turnOn = true }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("Turn on") }
                    SegmentedButton(selected = !turnOn, onClick = { turnOn = false }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("Turn off") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    dayNames.forEachIndexed { i, n ->
                        val iso = i + 1
                        FilterChip(selected = iso in days, onClick = { days = if (iso in days) days - iso else days + iso }, label = { Text(n) })
                    }
                }
                if (d.config.channels > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        (0 until d.config.channels).forEach { ch -> FilterChip(selected = channel == ch, onClick = { channel = ch }, label = { Text(d.channelLabel(ch)) }) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(ScheduleSpec(time.hour, time.minute, days, turnOn, channel)) }, enabled = days.isNotEmpty()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
