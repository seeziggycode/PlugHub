package com.plughub.app.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/** A permission request with the plain-English explanation shown first. */
data class PermissionAsk(val permissions: List<String>, val title: String, val why: String)

object PlugPermissions {
    /** Android 17+ needs this runtime permission to talk to anything on the home network. */
    const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    fun localNetwork(): PermissionAsk? =
        if (Build.VERSION.SDK_INT >= 37) PermissionAsk(
            listOf(ACCESS_LOCAL_NETWORK),
            "Let PlugHub talk to your plugs",
            "Your plugs live on your home Wi-Fi. Android asks before an app can talk to devices on your home network. " +
                "PlugHub only talks to your plugs; nothing is sent to the internet.",
        ) else null

    /** For Wi-Fi setup of new plugs: seeing nearby Wi-Fi networks. */
    fun wifiSetup(): PermissionAsk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) PermissionAsk(
        listOf(Manifest.permission.NEARBY_WIFI_DEVICES),
        "Let PlugHub see nearby Wi-Fi",
        "To set up a new plug, PlugHub needs to see the plug's own Wi-Fi and check your home Wi-Fi works with it (most plugs only work on 2.4 GHz). PlugHub doesn't use your location.",
    ) else PermissionAsk(
        listOf(Manifest.permission.ACCESS_FINE_LOCATION),
        "Let PlugHub see nearby Wi-Fi",
        "On this version of Android, seeing Wi-Fi network names counts as location access. PlugHub only uses it to set up your plug and never stores your location.",
    )

    fun granted(context: Context, ask: PermissionAsk?): Boolean =
        ask == null || ask.permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
}

/**
 * Returns a function that makes sure [ask] is granted, showing the rationale dialog
 * before Android's own prompt, then calls the callback with the result.
 */
@Composable
fun rememberPermissionGate(ask: PermissionAsk?): ((granted: (Boolean) -> Unit) -> Unit) {
    val context = LocalContext.current
    var showRationale by remember { mutableStateOf(false) }
    var showDenied by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val ok = result.values.all { it }
        if (!ok) showDenied = true
        pending?.invoke(ok)
        pending = null
    }
    if (showRationale && ask != null) {
        AlertDialog(
            onDismissRequest = { showRationale = false; pending?.invoke(false); pending = null },
            icon = { Icon(Icons.Outlined.Wifi, contentDescription = null) },
            title = { Text(ask.title) },
            text = { Text(ask.why) },
            confirmButton = {
                TextButton(onClick = { showRationale = false; launcher.launch(ask.permissions.toTypedArray()) }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = { showRationale = false; pending?.invoke(false); pending = null }) { Text("Not now") } },
        )
    }
    if (showDenied && ask != null) {
        AlertDialog(
            onDismissRequest = { showDenied = false },
            title = { Text("Permission needed") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Without this permission PlugHub can't ${if (ask.permissions.contains(PlugPermissions.ACCESS_LOCAL_NETWORK)) "reach your plugs" else "set up new plugs"}.")
                    Text("You can turn it on in Settings > Apps > PlugHub > Permissions.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showDenied = false
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text("Open Settings") }
            },
            dismissButton = { TextButton(onClick = { showDenied = false }) { Text("Close") } },
        )
    }
    return { cb ->
        if (PlugPermissions.granted(context, ask)) cb(true)
        else { pending = cb; showRationale = true }
    }
}
