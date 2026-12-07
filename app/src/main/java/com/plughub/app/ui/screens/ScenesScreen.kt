package com.plughub.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.plughub.app.control.DeviceController
import com.plughub.app.control.SceneAction
import com.plughub.app.control.SceneCodec
import com.plughub.app.data.AppDatabase
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.SceneEntity
import com.plughub.app.ui.LocalSnackbar
import com.plughub.app.ui.components.EmptyState
import com.plughub.app.ui.components.vector
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ScenesViewModel @Inject constructor(
    private val db: AppDatabase,
    private val controller: DeviceController,
    repo: DeviceRepository,
    handle: SavedStateHandle,
) : ViewModel() {
    val scenes = db.scenes().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val devices = repo.observeDevices().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** Scene being edited (0 = new). */
    val editId: Long = handle.get<Long>("id") ?: 0L

    suspend fun load(): SceneEntity? = if (editId == 0L) null else db.scenes().get(editId)
    suspend fun run(s: SceneEntity): List<String> = controller.runActions(SceneCodec.decode(s.actionsJson))
    suspend fun save(name: String, actions: List<SceneAction>) {
        val existing = load()
        db.scenes().upsert(
            (existing ?: SceneEntity(name = name, icon = "auto", actionsJson = "[]"))
                .copy(name = name, actionsJson = SceneCodec.encode(actions)),
        )
    }
    suspend fun delete() { if (editId != 0L) db.scenes().delete(editId) }
}

private fun describe(actions: List<SceneAction>): String {
    val on = actions.count { it.on }
    val off = actions.size - on
    return listOfNotNull(on.takeIf { it > 0 }?.let { "$it on" }, off.takeIf { it > 0 }?.let { "$it off" }).joinToString(", ").ifEmpty { "Does nothing yet" }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScenesScreen(onBack: () -> Unit, onEdit: (Long) -> Unit, vm: ScenesViewModel = hiltViewModel()) {
    val scenes by vm.scenes.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = { TopAppBar(title = { Text("Scenes") }, navigationIcon = { BackButton(onBack) }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { onEdit(0L) }, icon = { Icon(Icons.Outlined.Add, contentDescription = null) }, text = { Text("New scene") })
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (scenes.isEmpty()) {
            EmptyState(
                Icons.Outlined.AutoAwesome, "No scenes yet",
                "A scene switches several plugs at once, like \"Movie night\" or \"Leaving home\". Tap New scene to make one.",
                Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            items(scenes, key = { it.id }) { s ->
                ListItem(
                    modifier = Modifier.heightIn(min = 64.dp),
                    leadingContent = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                    headlineContent = { Text(s.name) },
                    supportingContent = { Text(describe(SceneCodec.decode(s.actionsJson))) },
                    trailingContent = {
                        Row {
                            IconButton(onClick = {
                                scope.launch {
                                    val failed = vm.run(s)
                                    snackbar.showSnackbar(
                                        if (failed.isEmpty()) "\"${s.name}\" done"
                                        else "Couldn't reach ${failed.joinToString()}. Check they're plugged in, then run it again.",
                                    )
                                }
                            }) { Icon(Icons.Outlined.PlayArrow, contentDescription = "Run ${s.name}") }
                            IconButton(onClick = { onEdit(s.id) }) { Icon(Icons.Outlined.Edit, contentDescription = "Edit ${s.name}") }
                        }
                    },
                )
                HorizontalDivider()
            }
        }
    }
}

/** What a scene does to one plug. */
private enum class SceneChoice(val label: String) { SKIP("Leave"), ON("On"), OFF("Off") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SceneEditScreen(onBack: () -> Unit, vm: ScenesViewModel = hiltViewModel()) {
    val devices by vm.devices.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf("") }
    val choices = remember { mutableStateMapOf<String, SceneChoice>() }
    var loaded by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        vm.load()?.let { s ->
            name = s.name
            SceneCodec.decode(s.actionsJson).forEach { choices[it.deviceId] = if (it.on) SceneChoice.ON else SceneChoice.OFF }
        }
        loaded = true
    }

    SimpleScreen(
        if (vm.editId == 0L) "New scene" else "Edit scene", onBack,
        actions = {
            if (vm.editId != 0L) TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
        },
    ) {
        if (!loaded) return@SimpleScreen
        PlainField(name, { name = it }, "Scene name", "For example \"Good night\"")
        Text("What should each plug do?", style = MaterialTheme.typography.titleMedium)
        if (devices.isEmpty()) Text("Add some plugs first, then come back to make a scene.")
        devices.forEach { d ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(d.icon.vector(), contentDescription = null)
                    Text("${d.name} · ${d.room}", style = MaterialTheme.typography.bodyLarge)
                }
                val current = choices[d.id] ?: SceneChoice.SKIP
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SceneChoice.entries.forEachIndexed { i, c ->
                        SegmentedButton(
                            selected = current == c,
                            onClick = { if (c == SceneChoice.SKIP) choices.remove(d.id) else choices[d.id] = c },
                            shape = SegmentedButtonDefaults.itemShape(i, SceneChoice.entries.size),
                            label = { Text(c.label) },
                        )
                    }
                }
            }
        }
        androidx.compose.material3.Button(
            enabled = name.isNotBlank() && choices.isNotEmpty(),
            onClick = {
                scope.launch {
                    vm.save(name.trim(), choices.map { (id, c) -> SceneAction(id, -1, c == SceneChoice.ON) })
                    onBack()
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) { Text("Save scene") }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete this scene?") },
        text = { Text("Your plugs aren't changed, only the scene is removed.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; scope.launch { vm.delete(); onBack() } }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}
