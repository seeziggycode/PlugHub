package com.plughub.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.plughub.app.ui.LocalSnackbar
import com.plughub.app.ui.components.BrandMark
import com.plughub.app.ui.components.PlugPermissions
import com.plughub.app.ui.components.rememberPermissionGate
import com.plughub.core.discovery.DiscoveryCoordinator
import com.plughub.core.driver.PlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.DiscoveredDevice
import kotlinx.coroutines.launch

private val IPV4 = Regex("""^((25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(25[0-5]|2[0-4]\d|1?\d?\d)$""")
private val HOSTNAME = Regex("""^[A-Za-z0-9]([A-Za-z0-9-]{0,62})(\.[A-Za-z0-9-]{1,63})*$""")

/** "Add by IP address": asks one address what it is, then adds it like a discovered plug. */
@Composable
fun ManualAddScreen(
    onBack: () -> Unit,
    onAdded: (String) -> Unit,
    onGeneric: (String?) -> Unit,
    onTuyaKeys: () -> Unit,
    vm: DiscoverViewModel = hiltViewModel(),
) {
    var host by remember { mutableStateOf(vm.initialHost.orEmpty()) }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<DiscoveredDevice?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val rooms by vm.rooms.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(PlugPermissions.localNetwork())
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    val context = LocalContext.current
    val valid = IPV4.matches(host.trim()) || HOSTNAME.matches(host.trim())

    fun check() = gate { ok -> if (ok) {
        error = null; result = null; checking = true
        scope.launch {
            try {
                if (!vm.onWifi()) {
                    error = "Your phone isn't on Wi-Fi. Join the same Wi-Fi as the plug and try again."
                } else {
                    result = vm.probe(host.trim())
                }
            } catch (e: Exception) {
                error = (e as? PlugException)?.userMessage ?: "Nothing answered at ${host.trim()}. Check the address in your router's device list and that the plug is switched on."
            } finally {
                checking = false
            }
        }
    } }

    SimpleScreen("Add by IP address", onBack) {
        Text(
            "If your plug didn't show up, type its address. You can find it in your router's list of connected devices, or in the plug's own app (often under Device info).",
            style = MaterialTheme.typography.bodyMedium,
        )
        PlainField(host, { host = it.trim(); result = null }, "IP address", "For example 192.168.1.42", KeyboardType.Uri)
        Button(onClick = { check() }, enabled = valid && !checking, modifier = Modifier.fillMaxWidth()) { Text(if (checking) "Checking…" else "Check this address") }
        if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        result?.let { d ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BrandMark(d.brand)
                        Column {
                            Text(d.name, style = MaterialTheme.typography.titleMedium)
                            Text(if (d.brand == Brand.UNKNOWN) "Not recognised" else d.brand.displayName, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (d.brand == Brand.UNKNOWN) {
                        Text("Something answered, but PlugHub doesn't recognise it. Some ideas:", style = MaterialTheme.typography.bodyMedium)
                        DiscoveryCoordinator.identificationTips(d).forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                        Button(onClick = { onGeneric(d.host) }, modifier = Modifier.fillMaxWidth()) { Text("Set up as a custom web plug") }
                        if (80 in d.openPorts) OutlinedButton(
                            onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://${d.host}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Open its web page") }
                    } else {
                        Button(onClick = { showAdd = true }, modifier = Modifier.fillMaxWidth()) { Text("Add this plug") }
                    }
                }
            }
        }
    }

    val d = result
    if (showAdd && d != null) {
        AddSheet(
            device = d,
            rooms = rooms,
            loadTpLink = { vm.tpLinkAccount() },
            onDismiss = { showAdd = false },
            onTuyaKeys = { showAdd = false; onTuyaKeys() },
            onOpenGoogleHome = {
                showAdd = false
                val intent = context.packageManager.getLaunchIntentForPackage("com.google.android.apps.chromecast.app")
                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.apps.chromecast.app"))
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            onAdd = { room, creds, remember ->
                scope.launch {
                    vm.add(d, room, creds, remember)
                        .onSuccess { id -> showAdd = false; onAdded(id) }
                        .onFailure { e -> showAdd = false; snackbar.showSnackbar((e as? PlugException)?.userMessage ?: "Couldn't add the plug. Try again.") }
                }
            },
        )
    }
}
