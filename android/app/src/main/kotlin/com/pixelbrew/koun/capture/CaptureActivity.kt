package com.pixelbrew.koun.capture

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.pixelbrew.koun.model.Recorder
import kotlinx.coroutines.launch

/**
 * Starts or stops a recording from outside the app: the tile, the widget, the shortcut. Android lets a
 * microphone foreground service start only while the app is visible, so this shows nothing, starts it, and
 * goes away.
 */
class CaptureActivity : ComponentActivity() {
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            toggle()
        } else {
            Toast.makeText(this, Recorder.MICROPHONE_DENIED, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Recreated while the permission prompt shows: its answer comes to the new one.
        if (savedInstanceState != null) return
        val ask = if (Recorder.isRecording) emptyArray() else Recorder.permissionsToAsk(this)
        if (ask.isEmpty()) toggle() else permissions.launch(ask)
    }

    private fun toggle() {
        if (Recorder.isRecording) {
            Recorder.stop()
            finish()
            return
        }
        lifecycleScope.launch {
            Recorder.begin(this@CaptureActivity)?.let { Toast.makeText(this@CaptureActivity, it, Toast.LENGTH_LONG).show() }
            finish()
        }
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val ACTION = "com.pixelbrew.koun.CAPTURE"

        fun intent(context: Context): Intent =
            Intent(context, CaptureActivity::class.java)
                .setAction(ACTION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
