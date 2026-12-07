package com.plughub.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plughub.app.control.PowerSample
import kotlin.math.max

/** Live wattage line chart for the last few minutes. */
@Composable
fun PowerChart(samples: List<PowerSample>, modifier: Modifier = Modifier) {
    val line = MaterialTheme.colorScheme.primary
    val fill = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val maxW = max(samples.maxOfOrNull { it.watts } ?: 0.0, 1.0)
    val desc = if (samples.isEmpty()) "No power readings yet" else
        "Power over the last ${((samples.last().t - samples.first().t) / 60000).coerceAtLeast(1)} minutes, peak ${formatWatts(maxW)}, now ${formatWatts(samples.last().watts)}"
    Canvas(modifier.fillMaxWidth().height(140.dp).semantics { contentDescription = desc }) {
        for (i in 0..3) {
            val y = size.height * i / 3f
            drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        }
        if (samples.size < 2) return@Canvas
        val t0 = samples.first().t
        val span = max(samples.last().t - t0, 1L).toFloat()
        val path = Path()
        samples.forEachIndexed { i, s ->
            val x = (s.t - t0) / span * size.width
            val y = size.height - (s.watts / (maxW * 1.1)).toFloat() * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val area = Path().apply {
            addPath(path)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(fill, fill.copy(alpha = 0f))))
        drawPath(path, line, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
    }
}
