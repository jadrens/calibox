package dev.calibox.android.app

import dev.calibox.android.R
import dev.calibox.android.VpnCore
import dev.calibox.android.VpnCoreService
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import java.util.*

/**
 * Options that rewrite the runtime copy of the profile (compatibility defaults, VPN TUN stack, GEO sources).
 * Shared by the Profile and Settings pages, which both expose one of them; one change at a time.
 */
internal object ProfileOptions {
    private var busy = false

    fun busy(): Boolean {
        return busy
    }

    /** Saves the option, regenerates the runtime copy and restarts a running core.  */
    fun change(activity: MainActivity, key: String, value: Any?, finished: Runnable) {
        change(activity, Collections.singletonMap<String?, Any?>(key, value), finished)
    }

    /** Saves several options together (null removes one); restored together if applying fails.  */
    fun change(activity: MainActivity, values: MutableMap<String?, Any?>, finished: Runnable) {
        if (busy) return
        val previous: MutableMap<String?, Any?> = HashMap<String?, Any?>()
        for (key in values.keys) previous.put(key, VpnCore.profileOption(activity, key))
        busy = true
        activity.async<Boolean>(Work {
            VpnCore.setProfileOptions(activity, values)
            try {
                if (!VpnCore.profile(activity).isFile()) return@Work false
                val toVpn = VpnCore.vpnMode(activity)
                VpnCore.writeRuntime(activity, toVpn)
                val status = Deployer.currentStatus(activity)
                if (!status.daemonRunning) return@Work false
                if (toVpn) VpnCoreService.restart(activity)
                else Deployer.restart()
                return@Work true
            } catch (error: Exception) {
                VpnCore.setProfileOptions(activity, previous)
                throw error
            }
        }, Done { restarting: Boolean ->
            busy = false
            finished.run()
            activity.toast(
                activity.getString(
                    if (restarting)
                        R.string.profile_options_restarting
                    else
                        R.string.profile_options_saved
                )
            )
            activity.refreshEndpoint(Runnable { activity.coreChanged() })
        }, Done { error: Exception ->
            busy = false
            finished.run()
            activity.showError(activity.getString(R.string.core_change_failed, MainActivity.message(error)))
        })
    }
}
