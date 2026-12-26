package app.podcontrol

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Tap switches noise cancelling and transparency. */
class NoiseTileService : TileService() {
    override fun onStartListening() {
        val s = Pods.state.value
        qsTile?.apply {
            state = when {
                s.link != Link.READY -> Tile.STATE_UNAVAILABLE
                s.noise == Noise.ANC || s.noise == Noise.ADAPTIVE -> Tile.STATE_ACTIVE
                else -> Tile.STATE_INACTIVE
            }
            subtitle = if (s.link == Link.READY) s.noise?.label else "Not connected"
            updateTile()
        }
    }

    override fun onClick() = Pods.cycleNoise()
}
