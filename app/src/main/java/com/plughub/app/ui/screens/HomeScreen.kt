package com.plughub.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WifiFind
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.plughub.app.control.DeviceController
import com.plughub.app.control.SceneCodec
import com.plughub.app.data.AppDatabase
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.SceneEntity
import com.plughub.app.data.SettingsRepository
import com.plughub.app.ui.LocalSnackbar
import com.plughub.app.ui.components.DeviceCard
import com.plughub.app.ui.components.EmptyState
import com.plughub.app.ui.components.SectionHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    repo: DeviceRepository,
    db: AppDatabase,
    private val settings: SettingsRepository,
    val controller: DeviceController,
) : ViewModel() {
    val devices = repo.observeDevices().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val statuses = controller.statuses
    val scenes = db.scenes().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun toggle(id: String) = controller.toggle(id)

    suspend fun allOff(ids: List<String>): Int = controller.allOff(ids)

    suspend fun runScene(s: SceneEntity): List<String> = controller.runActions(SceneCodec.decode(s.actionsJson))

    fun tryDemo() = viewModelScope.launch { settings.setDemoMode(true) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenDevice: (String) -> Unit,
    onFind: () -> Unit,
    onScenes: () -> Unit,
    onSettings: () -> Unit,
    vm: HomeViewModel = hiltViewModel(),
) {
    val devices by vm.devices.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val scenes by vm.scenes.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()

    fun allOff(ids: List<String>, label: String) = scope.launch {
        val n = vm.allOff(ids)
        snackbar.showSnackbar(if (n > 0) "$label: switched off" else "Couldn't reach those plugs. Check they're plugged in, then try again.")
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("PlugHub") },
                actions = {
                    if (!devices.isNullOrEmpty()) {
                        IconButton(onClick = { allOff(devices!!.map { it.id }, "Everything") }) {
                            Icon(Icons.Outlined.PowerSettingsNew, contentDescription = "Turn everything off")
                        }
                    }
                    IconButton(onClick = onScenes) { Icon(Icons.Outlined.AutoAwesome, contentDescription = "Scenes") }
                    IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings") }
                },
            )
        },
        floatingActionButton = {
            if (!devices.isNullOrEmpty()) ExtendedFloatingActionButton(
                onClick = onFind,
                icon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                text = { Text("Find my plugs") },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val list = devices
        when {
            list == null -> Box(Modifier.fillMaxSize().padding(padding))
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding)) {
                EmptyState(
                    icon = Icons.Outlined.WifiFind,
                    title = "No plugs yet",
                    body = "Plug in your smart plugs and make sure they're set up on your Wi-Fi. Then tap the button and we'll find them.",
                ) {
                    Button(onClick = onFind, modifier = Modifier.padding(4.dp)) { Text("Find my plugs") }
                    OutlinedButton(onClick = { vm.tryDemo() }) { Text("Try demo plugs") }
                }
            }
            else -> {
                val byRoom = list.groupBy { it.room.ifBlank { "Home" } }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (scenes.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(scenes, key = { it.id }) { s ->
                                    AssistChip(
                                        onClick = {
                                            scope.launch {
                                                val failed = vm.runScene(s)
                                                snackbar.showSnackbar(
                                                    if (failed.isEmpty()) "\"${s.name}\" done"
                                                    else "\"${s.name}\": couldn't reach ${failed.joinToString()}. Check they're plugged in, then run it again.",
                                                )
                                            }
                                        },
                                        label = { Text(s.name) },
                                        leadingIcon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                                    )
                                }
                            }
                        }
                    }
                    byRoom.forEach { (room, roomDevices) ->
                        item(span = { GridItemSpan(maxLineSpan) }, key = "room-$room") {
                            SectionHeader(room) {
                                TextButton(onClick = { allOff(roomDevices.map { it.id }, room) }) {
                                    Row { Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null); Text(" All off", modifier = Modifier.padding(start = 4.dp)) }
                                }
                            }
                        }
                        items(roomDevices, key = { it.id }) { d ->
                            DeviceCard(
                                device = d,
                                status = statuses[d.id] ?: com.plughub.app.control.DeviceStatus(),
                                onToggle = { vm.toggle(d.id) },
                                onOpen = { onOpenDevice(d.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}
