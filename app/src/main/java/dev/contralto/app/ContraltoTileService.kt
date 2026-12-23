package dev.contralto.app

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile: tap = start listening (or stop Contralto / stop listening when it is busy). Long-press opens Contralto's
 * screen (the system sends ACTION_QS_TILE_PREFERENCES to MainActivity).
 */
class ContraltoTileService : TileService() {
    override fun onStartListening() { refresh() }

    override fun onClick() {
        val svc = ContraltoAccessibilityService.instance
        if (svc == null) {
            qsTile?.apply { state = Tile.STATE_UNAVAILABLE; subtitle = getString(R.string.tile_enable_a11y); updateTile() }
            return
        }
        svc.toggleListening()
        refresh()
    }

    private fun refresh() {
        val svc = ContraltoAccessibilityService.instance
        qsTile?.apply {
            // The glyph chosen in the アイコン screen (monochrome; the system colours it per state).
            icon = android.graphics.drawable.Icon.createWithResource(this@ContraltoTileService,
                dev.contralto.app.icon.IconAssets.glyphRes(dev.contralto.app.icon.iconSettings(this@ContraltoTileService).choice.glyph))
            label = getString(R.string.app_name)
            state = when { svc == null -> Tile.STATE_UNAVAILABLE; svc.busy() -> Tile.STATE_ACTIVE; else -> Tile.STATE_INACTIVE }
            subtitle = getString(when { svc == null -> R.string.tile_off; svc.busy() -> R.string.tile_tap_stop; else -> R.string.tile_tap_talk })
            updateTile()
        }
    }
}
