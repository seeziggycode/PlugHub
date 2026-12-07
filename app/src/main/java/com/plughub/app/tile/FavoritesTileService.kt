package com.plughub.app.tile

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.plughub.app.control.Availability
import com.plughub.app.widget.entryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Quick Settings tile that switches one plug: the one picked on its detail screen, else
 * the first favourite, else the first plug.
 */
class FavoritesTileService : TileService() {
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private suspend fun targetId(): String? {
        val ep = entryPoint(this)
        val chosen = ep.settings().current().tileDeviceId
        val all = ep.repository().all()
        return all.firstOrNull { it.id == chosen }?.id
            ?: all.filter { it.favorite }.minByOrNull { it.sortOrder }?.id
            ?: all.minByOrNull { it.sortOrder }?.id
    }

    override fun onStartListening() {
        super.onStartListening()
        scope.launch { render(refresh = true) }
    }

    private suspend fun render(refresh: Boolean) {
        val tile = qsTile ?: return
        val ep = entryPoint(this)
        val id = targetId()
        if (id == null) {
            tile.state = Tile.STATE_UNAVAILABLE
            tile.label = "PlugHub"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = "No plugs yet"
            tile.updateTile()
            return
        }
        val d = ep.repository().get(id)
        if (refresh) withTimeoutOrNull(3_000) { ep.controller().refresh(id) }
        val st = ep.controller().status(id)
        val on = st.state?.anyOn == true
        tile.label = d?.name ?: "Plug"
        tile.state = when {
            st.availability == Availability.OFFLINE -> Tile.STATE_UNAVAILABLE
            on -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        val subtitle = when (st.availability) {
            Availability.OFFLINE -> "Can't reach"
            Availability.NEEDS_ATTENTION -> "Open app"
            else -> if (on) "On" else "Off"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = subtitle
        tile.contentDescription = "${tile.label}, $subtitle"
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val id = targetId() ?: return@launch
            val ep = entryPoint(this@FavoritesTileService)
            val controller = ep.controller()
            val target = controller.status(id).state?.anyOn != true
            qsTile?.let { it.state = if (target) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE; it.updateTile() }
            val channels = ep.repository().get(id)?.config?.channels ?: 1
            (0 until channels.coerceAtLeast(1)).forEach { controller.setPower(id, target, it, quiet = true) }
            render(refresh = false)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
