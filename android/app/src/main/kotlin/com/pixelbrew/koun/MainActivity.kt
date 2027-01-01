package com.pixelbrew.koun

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pixelbrew.koun.model.LocalNetwork
import com.pixelbrew.koun.model.PlanStore
import com.pixelbrew.koun.model.ServerSetup
import com.pixelbrew.koun.model.Uploader
import com.pixelbrew.koun.ui.KounTheme
import com.pixelbrew.koun.ui.RootScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var permissionAnswer: CompletableDeferred<Boolean>? = null
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionAnswer?.complete(granted)
        permissionAnswer = null
    }
    private val askLocalNetwork: suspend () -> Boolean = {
        permissionAnswer?.await() ?: CompletableDeferred<Boolean>().also {
            permissionAnswer = it
            permissionRequest.launch(LocalNetwork.PERMISSION)
        }.await()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        LocalNetwork.requester = askLocalNetwork
        setContent {
            KounTheme {
                RootScreen()
            }
        }
        if (savedInstanceState == null) open(intent)
        // Live updates while the app is in front, and what waits to be sent goes now.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Uploader.sync(this@MainActivity, now = true) }
                PlanStore.listen()
            }
        }
    }

    override fun onDestroy() {
        if (LocalNetwork.requester === askLocalNetwork) LocalNetwork.requester = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    /** The dashboard's QR code, opened from the camera: `koun://setup?url=…&key=…`. */
    private fun open(intent: Intent?) {
        val link = intent?.data ?: return
        if (link.scheme == "koun" && link.host == "setup") {
            lifecycleScope.launch { ServerSetup.open(link.toString()) }
        }
    }
}
