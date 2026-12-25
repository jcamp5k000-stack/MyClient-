package dev.myclient.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile: pull down the notification shade while in Minecraft and tap "Onyx Client menu"
 * to show/hide the menu. Works even if the floating round button can't be tapped on your phone.
 */
class MenuTileService : TileService() {

    override fun onStartListening() { refresh() }

    override fun onClick() {
        if (!Settings.canDrawOverlays(this)) { openApp(); return }
        startForegroundService(Intent(this, OverlayService::class.java).setAction("toggle"))
        qsTile?.let { it.state = Tile.STATE_ACTIVE; it.updateTile() }
    }

    private fun refresh() {
        qsTile?.let {
            it.label = "Onyx Client menu"
            it.state = if (OverlayService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            it.updateTile()
        }
    }

    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}
