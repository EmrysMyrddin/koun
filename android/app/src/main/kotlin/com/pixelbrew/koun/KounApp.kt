package com.pixelbrew.koun

import android.app.Application
import com.pixelbrew.koun.model.ServerSettings

class KounApp : Application() {
    val settings by lazy { ServerSettings(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: KounApp
            private set
    }
}
