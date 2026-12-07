package com.plughub.app.ui.screens

import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.plughub.app.ui.components.PlugPermissions
import com.plughub.app.ui.components.rememberPermissionGate
import com.plughub.provisioning.PlugProvisioner
import com.plughub.provisioning.ProvisionResult
import com.plughub.provisioning.ProvisionTarget
import kotlinx.coroutines.launch

private enum class Step { PICK, HOME_WIFI, JOIN, DONE }

/** Puts a factory-reset plug on the home Wi-Fi (AP mode), for brands that allow it. */
@Composable
fun ProvisionScreen(onBack: () -> Unit, onFind: () -> Unit, onTuyaGuide: () -> Unit) {
    val context = LocalContext.current
    val provisioner = remember { PlugProvisioner(context.applicationContext) }
    val gate = rememberPermissionGate(PlugPermissions.wifiSetup())
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(Step.PICK) }
    var target by remember { mutableStateOf<ProvisionTarget?>(null) }
    var ssid by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var fiveGhz by remember { mutableStateOf(false) }
    var apName by remember { mutableStateOf("") }
    var apPassword by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var held by remember { mutableStateOf<Pair<Network, ConnectivityManager.NetworkCallback>?>(null) }

    DisposableEffect(Unit) { onDispose { held?.let { provisioner.release(it.second) } } }

    fun send(network: Network?) {
        val t = target ?: return
        scope.launch {
            message = null
            when (val r = provisioner.sendCredentials(t, network, ssid, password)) {
                ProvisionResult.Success -> step = Step.DONE
                is ProvisionResult.Failed -> message = r.userMessage
            }
            held?.let { provisioner.release(it.second) }
            held = null
            busy = false
        }
    }

    SimpleScreen("Set up a new plug", onBack) {
        when (step) {
            Step.PICK -> {
                Text(
                    "Brand-new or reset plugs make their own little Wi-Fi network. PlugHub can join it and tell the plug about your home Wi-Fi. What kind of plug is it?",
                    style = MaterialTheme.typography.bodyMedium,
                )
                ProvisionTarget.entries.forEach { t ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(target == t, role = Role.RadioButton) { target = t },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = target == t, onClick = null)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(t.label, style = MaterialTheme.typography.bodyLarge)
                            Text("Its Wi-Fi is called something like \"${t.apHint}\"", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Button(onClick = { step = Step.HOME_WIFI }, enabled = target != null, modifier = Modifier.fillMaxWidth()) { Text("Next") }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Smart Life, Tapo, newer Kasa, Sonoff or another brand?", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Set the plug up in its own app first (it's the only way those brands allow), then come back and tap Find my plugs.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedButton(onClick = onTuyaGuide) { Text("Smart Life / Tuya guide") }
                        OutlinedButton(onClick = onFind) { Text("Find my plugs") }
                    }
                }
            }
            Step.HOME_WIFI -> {
                Text("Which Wi-Fi should the plug join? Use your home network's exact name.", style = MaterialTheme.typography.bodyMedium)
                PlainField(ssid, { ssid = it; fiveGhz = false }, "Home Wi-Fi name")
                SecretField(password, { password = it }, "Home Wi-Fi password")
                if (fiveGhz) Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(
                        "⚠ \"$ssid\" looks like a 5 GHz-only network. Most smart plugs only work on 2.4 GHz. If your router has a separate 2.4 GHz name, use that, or turn on 2.4 GHz in the router settings.",
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                Button(
                    enabled = ssid.isNotBlank(),
                    onClick = {
                        gate { ok ->
                            val isFive = ok && provisioner.isFiveGhzOnly(ssid.trim())
                            if (isFive && !fiveGhz) { fiveGhz = true } else { step = Step.JOIN }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (fiveGhz) "Use it anyway" else "Next") }
            }
            Step.JOIN -> {
                val t = target!!
                Text("Now put the plug in setup mode.", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Plug it in. If its light isn't blinking quickly, hold its button for about 10 seconds until it does. " +
                        "Its own Wi-Fi, called something like \"${t.apHint}\", should appear.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    PlainField(apName, { apName = it }, "Plug's Wi-Fi name", "Exactly as shown in your phone's Wi-Fi list")
                    SecretField(apPassword, { apPassword = it }, "Plug's Wi-Fi password (usually none)")
                    Button(
                        enabled = apName.isNotBlank() && !busy,
                        onClick = {
                            busy = true; message = null
                            scope.launch {
                                val joined = provisioner.joinAccessPoint(apName.trim(), apPassword.ifBlank { null })
                                if (joined == null) {
                                    busy = false
                                    message = "Couldn't connect to \"${apName.trim()}\". Check the name, make sure the plug's light is blinking fast, and try again."
                                } else {
                                    held = joined
                                    send(joined.first)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (busy) "Talking to the plug…" else "Connect and send Wi-Fi details") }
                    Text("Android will ask you to confirm connecting to the plug. That's expected.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("1. Open Wi-Fi settings and join the plug's Wi-Fi.\n2. If Android says it has no internet, choose to stay connected.\n3. Come back here and tap Send.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Open Wi-Fi settings") }
                    Button(onClick = { busy = true; send(null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Talking to the plug…" else "Send Wi-Fi details") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            Step.DONE -> {
                Text("Done! The plug is joining \"$ssid\".", style = MaterialTheme.typography.titleLarge)
                Text(
                    "It usually restarts and connects within a minute. Make sure your phone is back on your home Wi-Fi, then find it." +
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) " (Switch your phone back to \"$ssid\" in Wi-Fi settings first.)" else "",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text("If it doesn't show up after two minutes, the Wi-Fi password may be wrong: reset the plug and try again.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = onFind, modifier = Modifier.fillMaxWidth()) { Text("Find my plugs") }
            }
        }
    }
}
