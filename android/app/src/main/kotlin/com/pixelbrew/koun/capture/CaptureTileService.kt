package com.pixelbrew.koun.capture

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.pixelbrew.koun.model.Recorder

/** "Capturer" in Quick Settings: tap to record, tap again to stop. It shows the state each time Quick Settings opens. */
class CaptureTileService : TileService() {
    override fun onStartListening() {
        update()
    }

    override fun onClick() {
        if (Recorder.isRecording) {
            Recorder.stop()
            update()
            return
        }
        if (isLocked) unlockAndRun(::record) else record()
    }

    private fun record() {
        val intent = CaptureActivity.intent(this)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityBefore34(intent)
        }
    }

    // Before Android 14, the only way.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun startActivityBefore34(intent: Intent) = startActivityAndCollapse(intent)

    private fun update() {
        val tile = qsTile ?: return
        val recording = Recorder.isRecording
        tile.state = if (recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (recording) "Enregistrement…" else null
        tile.updateTile()
    }
}
