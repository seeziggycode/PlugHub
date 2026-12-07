package com.plughub.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.plughub.app.control.Availability
import com.plughub.app.control.DeviceStatus
import com.plughub.app.data.SavedDevice
import com.plughub.core.model.Brand

/** Short human status for a device card. */
fun statusText(d: SavedDevice, s: DeviceStatus): String = when (s.availability) {
    Availability.OFFLINE -> "Offline"
    Availability.NEEDS_ATTENTION -> when {
        d.config.brand == Brand.TUYA && s.problem?.contains("key", true) == true -> "Needs key"
        s.problem?.contains("login", true) == true -> "Needs login"
        else -> "Needs attention"
    }
    Availability.UNKNOWN -> "Checking…"
    Availability.ONLINE -> {
        val st = s.state
        val onCount = st?.channels?.count { it.on } ?: 0
        val base = when {
            st == null -> "Checking…"
            d.config.channels > 1 -> if (onCount == 0) "All off" else "$onCount of ${d.config.channels} on"
            st.anyOn -> "On"
            else -> "Off"
        }
        listOfNotNull(base, formatWatts(st?.powerW)?.takeIf { st?.anyOn == true }).joinToString(" · ")
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeviceCard(
    device: SavedDevice,
    status: DeviceStatus,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val on = status.state?.anyOn == true && status.availability == Availability.ONLINE
    val text = statusText(device, status)
    val canToggle = status.availability != Availability.NEEDS_ATTENTION && device.config.brand != Brand.MATTER
    Card(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 132.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                contentDescription = "${device.name}, ${device.room}"
                stateDescription = text
                customActions = listOf(CustomAccessibilityAction("Open details") { onOpen(); true })
            }
            .combinedClickable(
                onClickLabel = if (canToggle) (if (on) "Switch off" else "Switch on") else "Open details",
                onLongClickLabel = "Open details",
                onClick = { if (canToggle) onToggle() else onOpen() },
                onLongClick = onOpen,
            ),
        colors = CardDefaults.cardColors(
            containerColor = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (status.pending.isNotEmpty()) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                device.icon.vector(), contentDescription = null,
                                tint = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onOpen) {
                    Icon(Icons.Outlined.ChevronRight, contentDescription = "Details for ${device.name}")
                }
            }
            Spacer(Modifier.size(8.dp))
            Text(
                device.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 12.dp),
            )
            StatusLabel(status.availability, text, Modifier.padding(top = 2.dp, end = 12.dp))
            if (device.config.channels > 1 && status.state != null) {
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    status.state.channels.forEach { c ->
                        Surface(
                            shape = CircleShape,
                            color = if (c.on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.size(10.dp),
                        ) {}
                    }
                    Spacer(Modifier.width(4.dp))
                }
            }
        }
    }
}
