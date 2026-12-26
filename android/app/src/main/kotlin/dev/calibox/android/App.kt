package dev.calibox.android

import android.app.Application

/** Runs in both the UI and the :service process.  */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.init(this)
    }
}
