package com.plughub.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.plughub.app.BuildConfig
import com.plughub.app.control.DeviceController
import com.plughub.app.data.DeviceRepository
import com.plughub.app.diagnostics.DiagnosticsLog
import com.plughub.app.diagnostics.LogLine
import com.plughub.app.ui.LocalSnackbar
import com.plughub.app.ui.components.EmptyState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val log: DiagnosticsLog,
    repo: DeviceRepository,
    private val controller: DeviceController,
) : ViewModel() {
    val deviceId: String? = handle["id"]
    val device = (deviceId?.let { repo.observe(it) } ?: flowOf(null)).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val lines = log.version.map { log.linesFor(deviceId) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun summary(): String = buildString {
        appendLine("PlugHub ${BuildConfig.VERSION_NAME} on Android ${android.os.Build.VERSION.RELEASE} (${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL})")
        device.value?.let { d ->
            val c = d.config
            appendLine("Device: ${c.brand.displayName} ${c.model.orEmpty()} at ${c.host}${c.port?.let { ":$it" }.orEmpty()}")
            appendLine("Protocol: ${c.protocolVersion ?: "-"}  outlets: ${c.channels}  features: ${c.capabilities.joinToString()}")
            val s = controller.status(c.id)
            appendLine("Status: ${s.availability}${s.problem?.let { " — $it" }.orEmpty()}")
        }
        appendLine("(keys and passwords are removed from this log)")
        appendLine()
        log.linesFor(deviceId).forEach { appendLine(it.format()) }
    }

    fun clear() { deviceId?.let(log::clear) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(onBack: () -> Unit, vm: DiagnosticsViewModel = hiltViewModel()) {
    val lines by vm.lines.collectAsStateWithLifecycle()
    val device by vm.device.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) listState.scrollToItem(lines.size - 1) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(device?.let { "Diagnostics: ${it.name}" } ?: "Diagnostics") },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("PlugHub log", vm.summary()))
                        scope.launch { snackbar.showSnackbar("Log copied. Keys and passwords were left out.") }
                    }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy log") }
                    if (vm.deviceId != null) IconButton(onClick = vm::clear) { Icon(Icons.Outlined.DeleteSweep, contentDescription = "Clear log") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (lines.isEmpty()) {
            EmptyState(
                Icons.AutoMirrored.Outlined.Notes, "Nothing logged yet",
                "Every message PlugHub sends to and gets from your plugs shows up here. Use the plug, then come back. " +
                    "If something isn't working, tap Copy and paste the log into a bug report.",
                Modifier.padding(padding),
            )
            return@Scaffold
        }
        Column(Modifier.fillMaxSize().padding(padding)) {
            Text(
                "Raw messages between PlugHub and ${device?.name ?: "your plugs"}. Keys and passwords are hidden.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(lines) { l: LogLine ->
                    Text(
                        l.format(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}
