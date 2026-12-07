package com.plughub.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Coffee
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.ElectricalServices
import androidx.compose.material.icons.outlined.EmojiFoodBeverage
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.LocalFlorist
import androidx.compose.material.icons.outlined.LocalLaundryService
import androidx.compose.material.icons.outlined.Power
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.plughub.app.control.Availability
import com.plughub.app.data.DeviceIcon
import com.plughub.app.ui.theme.StatusColors
import com.plughub.core.model.Brand

fun DeviceIcon.vector(): ImageVector = when (this) {
    DeviceIcon.PLUG -> Icons.Outlined.Power
    DeviceIcon.LAMP -> Icons.Outlined.Lightbulb
    DeviceIcon.FAN -> Icons.Outlined.Air
    DeviceIcon.HEATER -> Icons.Outlined.LocalFireDepartment
    DeviceIcon.TV -> Icons.Outlined.Tv
    DeviceIcon.COFFEE -> Icons.Outlined.Coffee
    DeviceIcon.LIGHTS -> Icons.Outlined.AutoAwesome
    DeviceIcon.KETTLE -> Icons.Outlined.EmojiFoodBeverage
    DeviceIcon.FRIDGE -> Icons.Outlined.Kitchen
    DeviceIcon.WASHER -> Icons.Outlined.LocalLaundryService
    DeviceIcon.COMPUTER -> Icons.Outlined.Computer
    DeviceIcon.CHARGER -> Icons.Outlined.BatteryChargingFull
    DeviceIcon.SPEAKER -> Icons.Outlined.Speaker
    DeviceIcon.AIRCON -> Icons.Outlined.AcUnit
    DeviceIcon.PLANT -> Icons.Outlined.LocalFlorist
    DeviceIcon.AQUARIUM -> Icons.Outlined.WaterDrop
    DeviceIcon.ROUTER -> Icons.Outlined.Router
    DeviceIcon.STRIP -> Icons.Outlined.ElectricalServices
}

/** Short brand mark used in lists: a coloured circle with initials. */
@Composable
fun BrandMark(brand: Brand, size: Dp = 40.dp) {
    val (label, color) = when (brand) {
        Brand.TUYA -> "SL" to Color(0xFFFF6A00)
        Brand.KASA -> "K" to Color(0xFF4ACBD6)
        Brand.TAPO -> "T" to Color(0xFF2D9CDB)
        Brand.SHELLY -> "S" to Color(0xFF4495D1)
        Brand.TASMOTA -> "Ta" to Color(0xFF1FA3EC)
        Brand.ESPHOME -> "E" to Color(0xFF000000)
        Brand.SONOFF -> "So" to Color(0xFF0B6BC7)
        Brand.WEMO -> "W" to Color(0xFF2E7D32)
        Brand.GENERIC_HTTP -> "</>" to Color(0xFF6D4C41)
        Brand.MATTER -> "M" to Color(0xFF5E35B1)
        Brand.DEMO -> "D" to Color(0xFF8E24AA)
        Brand.UNKNOWN -> "?" to Color(0xFF757575)
    }
    Box(
        modifier = Modifier.size(size).background(color, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}

/** Status is always icon + words, never colour alone. */
@Composable
fun StatusLabel(availability: Availability, text: String, modifier: Modifier = Modifier) {
    val (icon, color) = when (availability) {
        Availability.ONLINE -> Icons.Outlined.CheckCircle to StatusColors.online
        Availability.OFFLINE -> Icons.Outlined.CloudOff to StatusColors.offline
        Availability.NEEDS_ATTENTION -> Icons.Outlined.WarningAmber to StatusColors.attention
        Availability.UNKNOWN -> Icons.Outlined.HelpOutline to StatusColors.offline
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
    }
}

@Composable
fun Badge(text: String, warning: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (warning) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (warning) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, actions: @Composable () -> Unit = {}) {
    Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        actions()
    }
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        trailing()
    }
}

fun formatWatts(w: Double?): String? = w?.let { if (it >= 100) "%.0f W".format(it) else "%.1f W".format(it) }

fun formatDuration(seconds: Int): String {
    val h = seconds / 3600; val m = (seconds % 3600) / 60; val s = seconds % 60
    return when {
        h > 0 -> "%d h %02d min".format(h, m)
        m > 0 -> "%d min".format(if (s > 0) m + 1 else m)
        else -> "$s s"
    }
}
