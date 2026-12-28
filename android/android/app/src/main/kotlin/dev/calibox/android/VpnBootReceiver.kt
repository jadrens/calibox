package dev.calibox.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import dev.calibox.android.app.ProfileStore

/**
 * Restores non-root VPN mode after device boot or APK upgrade when the user enabled boot start,
 * left VPN enabled, and still holds VPN consent. Non-exported so only the system can deliver
 * protected broadcasts to it.
 */
class VpnBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        if (!VpnLifecyclePolicy.isSupportedAutoStartBroadcast(action)) return
        val app = ctx.applicationContext
        val pending = goAsync()
        Thread({
            try {
                val vpnMode = VpnCore.vpnMode(app)
                val enabled = VpnCore.vpnBootStart(app)
                val desired = VpnCore.vpnDesired(app) == true
                if (!vpnMode || !enabled || !desired) return@Thread
                val decision = VpnLifecyclePolicy.decideBroadcastAutoStart(
                    action = action,
                    vpnMode = vpnMode,
                    bootStartEnabled = enabled,
                    desiredRunning = desired,
                    vpnPermissionGranted = VpnService.prepare(app) == null,
                    profileReady = ProfileStore.ensureSharedProfile(app).isFile() && VpnCore.kernel(app).isFile(),
                    alreadyRunningWithTun = VpnCore.tunActive(app)
                )
                when (decision) {
                    VpnLifecyclePolicy.BroadcastAction.START_VPN -> {
                        try {
                            app.startForegroundService(Intent(app, VpnCoreService::class.java).setAction(VpnLifecyclePolicy.ACTION_RESTORE))
                        } catch (e: IllegalStateException) {
                            // Includes ForegroundServiceStartNotAllowedException on API 31+.
                            Log.w(TAG, "Auto-start VPN blocked by background FGS policy on $action", e)
                        } catch (e: SecurityException) {
                            Log.w(TAG, "Auto-start VPN rejected on $action", e)
                        }
                    }
                    VpnLifecyclePolicy.BroadcastAction.CLEAR_DESIRED_AND_IGNORE -> {
                        VpnCore.setVpnDesired(app, false)
                    }
                    VpnLifecyclePolicy.BroadcastAction.IGNORE -> Unit
                }
            } catch (e: Exception) {
                Log.w(TAG, "Auto-start check failed on $action", e)
            } finally {
                pending.finish()
            }
        }, "calibox-vpn-boot").start()
    }

    companion object {
        private const val TAG = "CaliboxVpnBoot"
    }
}
