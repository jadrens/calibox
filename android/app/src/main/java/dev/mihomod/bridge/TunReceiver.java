package dev.mihomod.bridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public final class TunReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!"com.calimoe.calibox.TUN_TOGGLE".equals(intent.getAction())) return;
        PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                if (!BridgeService.sendToggle())
                    Log.e("MihomoBridge", "TUN control API unavailable");
            } finally {
                pending.finish();
            }
        }, "mihomod-tun-action").start();
    }
}
