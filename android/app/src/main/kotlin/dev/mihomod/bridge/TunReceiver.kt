package dev.mihomod.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class TunReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent) {
        if ("com.calimoe.calibox.TUN_TOGGLE" != intent.getAction()) return
        val pending = goAsync()
        Thread(Runnable {
            try {
                if (!BridgeService.sendToggle()) Log.e("MihomoBridge", "TUN control API unavailable")
            } finally {
                pending.finish()
            }
        }, "mihomod-tun-action").start()
    }
}
