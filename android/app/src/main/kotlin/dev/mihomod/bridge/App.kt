package dev.mihomod.bridge

import android.app.Application

/** Runs in both the UI and the :bridge process.  */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.init(this)
    }
}
