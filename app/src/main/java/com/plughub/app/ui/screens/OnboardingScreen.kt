package com.plughub.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Power
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.plughub.app.data.SettingsRepository
import com.plughub.app.ui.components.PlugPermissions
import com.plughub.app.ui.components.rememberPermissionGate
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnboardingViewModel @Inject constructor(private val settings: SettingsRepository) : ViewModel() {
    fun finish(demo: Boolean, then: () -> Unit) = viewModelScope.launch {
        if (demo) settings.setDemoMode(true)
        settings.setOnboardingDone()
        then()
    }
}

private data class Page(val icon: androidx.compose.ui.graphics.vector.ImageVector, val title: String, val body: String)

private val pages = listOf(
    Page(Icons.Outlined.Power, "Your plugs, one app", "PlugHub switches smart plugs from many brands: Smart Life, Kasa, Tapo, Shelly, Sonoff and more. One tap turns a plug on or off."),
    Page(Icons.Outlined.Home, "Stays in your home", "PlugHub talks to your plugs directly over your Wi-Fi. No account, no cloud, and it keeps working when the internet is down."),
    Page(Icons.Outlined.Key, "Ready when you are", "Tap \"Find my plugs\" and we'll look around your Wi-Fi. Some plugs need a key or a login first, and we'll walk you through it. Or try demo plugs to look around."),
)

/** At most three screens, per the brief. */
@Composable
fun OnboardingScreen(onFinished: (findPlugs: Boolean) -> Unit, vm: OnboardingViewModel = hiltViewModel()) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val gate = rememberPermissionGate(PlugPermissions.localNetwork())
    val p = pages[page]
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (page < pages.lastIndex) TextButton(onClick = { page = pages.lastIndex }) { Text("Skip") }
        }
        Spacer(Modifier.size(48.dp))
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(120.dp)) {
            Icon(p.icon, contentDescription = null, modifier = Modifier.padding(28.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.size(32.dp))
        Text(p.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.size(12.dp))
        Text(p.body, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(32.dp))
        Row(
            Modifier.semantics { contentDescription = "Step ${page + 1} of ${pages.size}" },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            pages.indices.forEach { i ->
                Surface(
                    shape = CircleShape,
                    color = if (i == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.size(10.dp),
                ) {}
            }
        }
        Spacer(Modifier.size(32.dp))
        if (page < pages.lastIndex) {
            Button(onClick = { page++ }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Next") }
        } else {
            Button(
                onClick = { gate { vm.finish(demo = false) { onFinished(true) } } },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text("Find my plugs") }
            Spacer(Modifier.size(12.dp))
            OutlinedButton(
                onClick = { vm.finish(demo = true) { onFinished(false) } },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text("Try with demo plugs") }
        }
    }
}
