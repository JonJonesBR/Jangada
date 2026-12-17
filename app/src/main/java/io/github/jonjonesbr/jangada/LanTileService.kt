package io.github.jonjonesbr.jangada

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Tile das Configurações rápidas do Android para ligar ou desligar o painel LAN do Jangada.
 */
class LanTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, TerminalService::class.java)
            .setAction(TerminalService.ACTION_TOGGLE_LAN)
        runCatching { startForegroundService(intent) }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = TerminalService.lanActive
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_lan_label)
        tile.updateTile()
    }
}
