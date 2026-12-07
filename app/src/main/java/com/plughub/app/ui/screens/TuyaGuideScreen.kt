package com.plughub.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

private data class GuideStep(val title: String, val body: String, val link: Pair<String, String>? = null, val code: String? = null)

private val STEPS = listOf(
    GuideStep(
        "Set up the plug in Smart Life",
        "Install Smart Life (or Tuya Smart) and add the plug there as usual, on your 2.4 GHz Wi-Fi. Check it works in that app. Don't remove it afterwards.",
        "Get Smart Life" to "https://play.google.com/store/apps/details?id=com.tuya.smartlife",
    ),
    GuideStep(
        "Create a free Tuya developer account",
        "On a computer, sign up at iot.tuya.com. Choose Cloud > Development > Create Cloud Project. Pick \"Smart Home\" and the data center for your country.",
        "Open iot.tuya.com" to "https://iot.tuya.com",
    ),
    GuideStep(
        "Link your Smart Life account",
        "In the project, open Devices > Link App Account > Add App Account. Scan the QR code with Smart Life (Me tab > scan icon). Your plugs appear in the list.",
    ),
    GuideStep(
        "Get the keys",
        "Easiest: in the project's Overview, copy the Access ID and Access Secret, then come back and use \"Get them from Tuya\". " +
            "Or, on a computer with Python, run the tinytuya wizard and copy the devices.json file it makes to your phone.",
        "tinytuya instructions" to "https://github.com/jasonacox/tinytuya#setup-wizard---getting-local-keys",
        code = "pip install tinytuya\npython -m tinytuya wizard",
    ),
    GuideStep(
        "Import and you're done",
        "PlugHub matches each key to its plug on your Wi-Fi. From then on everything runs locally. If you ever re-pair a plug in Smart Life, its key changes: just import again.",
    ),
)

@Composable
fun TuyaGuideScreen(onBack: () -> Unit, onImport: () -> Unit) {
    val context = LocalContext.current
    SimpleScreen("Smart Life plugs", onBack) {
        Text(
            "Smart Life / Tuya plugs are locked with a secret key that only the Tuya cloud knows. Getting it takes about 10 minutes, once. You'll need a computer for step 2.",
            style = MaterialTheme.typography.bodyLarge,
        )
        STEPS.forEachIndexed { i, s ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp).clearAndSetSemantics { }) {
                        Box(contentAlignment = Alignment.Center) { Text("${i + 1}", color = MaterialTheme.colorScheme.onPrimary) }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Step ${i + 1}: ${s.title}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                        Text(s.body, style = MaterialTheme.typography.bodyMedium)
                        s.code?.let {
                            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                                Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                            }
                        }
                        s.link?.let { (label, url) ->
                            TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text(label) }
                        }
                    }
                }
            }
        }
        Text(
            "Why is this needed? Tuya plugs refuse commands that aren't signed with their key. PlugHub never sends your key anywhere; it's stored encrypted on this phone.",
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = onImport, modifier = Modifier.fillMaxWidth()) { Text("I have my keys: import them") }
    }
}
