package io.github.aymericferreira.motioncues.tile

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.aymericferreira.motioncues.MainActivity
import io.github.aymericferreira.motioncues.overlay.OverlayService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Quick Settings tile that toggles the overlay. A tile click is a valid foreground trigger for
 * starting the foreground service. If the overlay permission isn't granted yet, it opens the app
 * instead so the user can grant it.
 *
 * While the tile is visible it collects [OverlayService.running], so stopping the overlay from the
 * notification (or the service dying) updates the tile immediately instead of leaving it stale.
 */
class MotionCuesTileService : TileService() {

    private var listeningJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listeningJob?.cancel()
        listeningJob = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            OverlayService.running.collect { updateTile(it) }
        }
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (OverlayService.running.value) {
            OverlayService.stop(this)
        } else if (Settings.canDrawOverlays(this)) {
            OverlayService.start(this)
        } else {
            openApp()
        }
    }

    private fun updateTile(running: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = android.app.PendingIntent.getActivity(
                this, 0, intent, android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}
