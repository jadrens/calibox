package dev.calibox.android

import android.app.Application
import dev.calibox.android.app.AppLabels

/** Runs in both the UI and the :service process.  */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.init(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val plan = MemoryTrimPolicy.plan(level)
        if (plan.clearIcons || plan.clearMetadata) {
            AppLabels.trimMemory(plan.clearIcons, plan.clearMetadata)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        AppLabels.trimMemory(clearIcons = true, clearMetadata = true)
    }
}
