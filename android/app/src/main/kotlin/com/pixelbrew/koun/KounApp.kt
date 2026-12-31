package com.pixelbrew.koun

import android.app.Application
import com.pixelbrew.koun.core.CaptureStore
import com.pixelbrew.koun.model.CaptureLibrary
import com.pixelbrew.koun.model.PlanStore
import com.pixelbrew.koun.model.Recorder
import com.pixelbrew.koun.model.ServerSettings
import com.pixelbrew.koun.model.Uploader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class KounApp : Application() {
    val settings by lazy { ServerSettings(this) }
    val library by lazy { CaptureLibrary(CaptureStore(File(filesDir, "captures")), File(filesDir, "server-captures.json")) }

    /** For work that must outlive a screen: saving a recording, an upload being queued. */
    val scope = MainScope()

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Also when WorkManager wakes the app up for an upload, without any screen.
        scope.launch {
            Recorder.recoverInterrupted()
            withContext(Dispatchers.IO) { library.purgeConfirmed() }
            Uploader.sync(this@KounApp)
        }
        scope.launch {
            settings.config.drop(1).collect { PlanStore.serverChanged() }
        }
    }

    companion object {
        lateinit var instance: KounApp
            private set
    }
}
