package com.plughub.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.plughub.app.control.DeviceController
import com.plughub.core.driver.DriverRegistry
import com.plughub.core.driver.PlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.Credentials
import com.plughub.core.model.DeviceConfig
import com.plughub.core.protocol.generic.GenericHttpDriver
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class GenericHttpViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val registry: DriverRegistry,
    private val controller: DeviceController,
) : ViewModel() {
    val initialHost: String? = handle["host"]
    private val driver get() = registry.forBrand(Brand.GENERIC_HTTP)!!

    /** Runs one test and returns a plain-English result. */
    suspend fun test(cfg: DeviceConfig, what: String): String = try {
        when (what) {
            "on" -> { driver.setPower(cfg, true, 0); "The on address answered OK." }
            "off" -> { driver.setPower(cfg, false, 0); "The off address answered OK." }
            else -> {
                val st = driver.getState(cfg)
                "Status works: the plug is ${if (st.anyOn) "on" else "off"}" + (st.powerW?.let { ", using %.1f W".format(it) } ?: "") + "."
            }
        }
    } catch (e: Exception) {
        val p = e as? PlugException
        when (p) {
            is PlugException.Protocol -> "Didn't work: ${p.message}. Check the address and the state setting."
            null -> "Didn't work: ${e.message}"
            else -> p.userMessage
        }
    }

    suspend fun save(cfg: DeviceConfig): Result<String> = controller.addDevice(cfg, room = "", icon = null).map { it.id }
}

@Composable
fun GenericHttpScreen(onBack: () -> Unit, onAdded: (String) -> Unit, vm: GenericHttpViewModel = hiltViewModel()) {
    val base = vm.initialHost?.let { "http://$it/" } ?: "http://"
    var name by rememberSaveable { mutableStateOf("") }
    var onUrl by rememberSaveable { mutableStateOf(base) }
    var offUrl by rememberSaveable { mutableStateOf(base) }
    var statusUrl by rememberSaveable { mutableStateOf(base) }
    var post by rememberSaveable { mutableStateOf(false) }
    var onBody by rememberSaveable { mutableStateOf("") }
    var offBody by rememberSaveable { mutableStateOf("") }
    var statePath by rememberSaveable { mutableStateOf("") }
    var stateRegex by rememberSaveable { mutableStateOf("") }
    var onValue by rememberSaveable { mutableStateOf("") }
    var powerPath by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun urlOk(u: String) = u.startsWith("http://") || u.startsWith("https://")
    fun config(): DeviceConfig {
        val host = runCatching { java.net.URI(onUrl.trim()).host }.getOrNull() ?: vm.initialHost.orEmpty()
        val extras = buildMap {
            put(GenericHttpDriver.K_ON, onUrl.trim())
            put(GenericHttpDriver.K_OFF, offUrl.trim())
            if (urlOk(statusUrl.trim()) && statusUrl.trim().length > 8) put(GenericHttpDriver.K_STATUS, statusUrl.trim())
            put(GenericHttpDriver.K_METHOD, if (post) "POST" else "GET")
            if (onBody.isNotBlank()) put(GenericHttpDriver.K_ON_BODY, onBody)
            if (offBody.isNotBlank()) put(GenericHttpDriver.K_OFF_BODY, offBody)
            if (statePath.isNotBlank()) put(GenericHttpDriver.K_STATE_PATH, statePath.trim())
            if (stateRegex.isNotBlank()) put(GenericHttpDriver.K_STATE_REGEX, stateRegex)
            if (onValue.isNotBlank()) put(GenericHttpDriver.K_ON_VALUE, onValue.trim())
            if (powerPath.isNotBlank()) put(GenericHttpDriver.K_POWER_PATH, powerPath.trim())
        }
        return GenericHttpDriver.newConfig(name.trim().ifBlank { "Custom plug" }, host, extras)
            .copy(credentials = Credentials(username = user.ifBlank { null }, password = pass.ifBlank { null }))
    }
    val ready = urlOk(onUrl.trim()) && urlOk(offUrl.trim()) && onUrl.trim().length > 8 && offUrl.trim().length > 8

    fun runTest(what: String) {
        busy = true
        scope.launch { result = vm.test(config(), what); busy = false }
    }

    SimpleScreen("Custom web plug", onBack) {
        Text(
            "For plugs with their own web address for on and off (for example DIY or less common firmware). Ask whoever set it up, or check the plug's manual for its web commands.",
            style = MaterialTheme.typography.bodyMedium,
        )
        PlainField(name, { name = it }, "Name", "What you call it, like \"Fan\"")
        PlainField(onUrl, { onUrl = it }, "Address that turns it ON", keyboard = KeyboardType.Uri)
        PlainField(offUrl, { offUrl = it }, "Address that turns it OFF", keyboard = KeyboardType.Uri)
        PlainField(statusUrl, { statusUrl = it }, "Address that shows if it's on (optional)", keyboard = KeyboardType.Uri)
        PlainField(statePath, { statePath = it }, "Where the reply says on/off (optional)", "A JSON path, like relays[0].ison or POWER")

        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced" else "Advanced") }
        if (advanced) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !post, onClick = { post = false }, label = { Text("GET") })
                FilterChip(selected = post, onClick = { post = true }, label = { Text("POST") })
            }
            if (post) {
                PlainField(onBody, { onBody = it }, "Body for ON", singleLine = false)
                PlainField(offBody, { offBody = it }, "Body for OFF", singleLine = false)
            }
            PlainField(stateRegex, { stateRegex = it }, "Or: pattern for the reply", "A regex whose first group is the state, like \"state\":\\s*(\\w+)")
            PlainField(onValue, { onValue = it }, "Value that means ON", "Default: true, on or 1")
            PlainField(powerPath, { powerPath = it }, "Where the reply shows watts (optional)", "A JSON path, like meters[0].power")
            PlainField(user, { user = it }, "User name (optional)")
            SecretField(pass, { pass = it }, "Password (optional)")
        }

        Text("Test it", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { runTest("on") }, enabled = ready && !busy) { Text("Turn on") }
            OutlinedButton(onClick = { runTest("off") }, enabled = ready && !busy) { Text("Turn off") }
            OutlinedButton(onClick = { runTest("status") }, enabled = ready && !busy && statusUrl.trim().length > 8) { Text("Status") }
        }
        result?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Button(
            enabled = ready && !busy,
            onClick = {
                busy = true
                scope.launch {
                    vm.save(config()).onSuccess(onAdded).onFailure { result = (it as? PlugException)?.userMessage ?: "Couldn't save. Check the addresses." }
                    busy = false
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save plug") }
    }
}
