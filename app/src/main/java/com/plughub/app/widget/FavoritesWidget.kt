package com.plughub.app.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.plughub.app.MainActivity
import com.plughub.app.control.Availability
import com.plughub.app.di.AppEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** One plug as shown on the widget. [on] is null when its state is unknown. */
data class WidgetPlug(val id: String, val name: String, val on: Boolean?, val reachable: Boolean)

internal fun entryPoint(context: Context): AppEntryPoint =
    EntryPointAccessors.fromApplication(context.applicationContext, AppEntryPoint::class.java)

/** Favourite plugs (or the first few, if none are starred), with fresh state where possible. */
internal suspend fun loadFavorites(context: Context, max: Int = 4): List<WidgetPlug> = coroutineScope {
    val ep = entryPoint(context)
    val all = ep.repository().all()
    val picks = all.filter { it.favorite }.ifEmpty { all }.sortedBy { it.sortOrder }.take(max)
    picks.map { d ->
        async {
            val controller = ep.controller()
            val fresh = withTimeoutOrNull(4_000) { controller.refresh(d.id) }
            val st = controller.status(d.id)
            WidgetPlug(d.id, d.name, (fresh ?: st.state)?.anyOn, st.availability == Availability.ONLINE)
        }
    }.awaitAll()
}

class FavoritesWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val plugs = runCatching { loadFavorites(context) }.getOrDefault(emptyList())
        provideContent { GlanceTheme { Content(plugs) } }
    }

    @Composable
    private fun Content(plugs: List<WidgetPlug>) {
        Column(
            GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).padding(8.dp),
        ) {
            if (plugs.isEmpty()) {
                Text(
                    "Add plugs in PlugHub, then star your favourites to see them here.",
                    style = TextStyle(color = GlanceTheme.colors.onSurface),
                    modifier = GlanceModifier.fillMaxWidth().clickable(actionStartActivity<MainActivity>()),
                )
                return@Column
            }
            plugs.forEachIndexed { i, p ->
                if (i > 0) Spacer(GlanceModifier.height(6.dp))
                val on = p.on == true
                val statusText = when {
                    !p.reachable && p.on == null -> "Can't reach"
                    on -> "On"
                    else -> "Off"
                }
                Row(
                    GlanceModifier.fillMaxWidth()
                        .cornerRadius(16.dp)
                        .background(if (on) GlanceTheme.colors.primaryContainer else GlanceTheme.colors.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .clickable(actionRunCallback<ToggleFromWidget>(actionParametersOf(ToggleFromWidget.KEY to p.id)))
                        .semantics { contentDescription = "${p.name}, $statusText. Tap to switch ${if (on) "off" else "on"}." },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val fg = if (on) GlanceTheme.colors.onPrimaryContainer else GlanceTheme.colors.onSurfaceVariant
                    Text(p.name, style = TextStyle(color = fg, fontWeight = FontWeight.Medium, fontSize = 15.sp), maxLines = 1, modifier = GlanceModifier.defaultWeight())
                    Text(if (on) "● $statusText" else "○ $statusText", style = TextStyle(color = fg, fontSize = 13.sp))
                }
            }
        }
    }
}

class ToggleFromWidget : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[KEY] ?: return
        val controller = entryPoint(context).controller()
        val current = withTimeoutOrNull(4_000) { controller.refresh(id) } ?: controller.status(id).state
        val target = !(current?.anyOn ?: false)
        val channels = entryPoint(context).repository().get(id)?.config?.channels ?: 1
        (0 until channels.coerceAtLeast(1)).forEach { controller.setPower(id, target, it, optimistic = false, quiet = true) }
        FavoritesWidget().updateAll(context)
    }

    companion object {
        val KEY = ActionParameters.Key<String>("deviceId")
    }
}

class FavoritesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FavoritesWidget()
}
