package dev.mihomod.bridge.app;

import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;
import dev.mihomod.bridge.VpnCoreService;

/**
 * Options that rewrite the runtime copy of the profile (compatibility defaults, VPN TUN stack, GEO sources).
 * Shared by the Profile and Settings pages, which both expose one of them; one change at a time.
 */
final class ProfileOptions {
    private static boolean busy;

    private ProfileOptions() {}

    static boolean busy() { return busy; }

    /** Saves the option, regenerates the runtime copy and restarts a running core. */
    static void change(MainActivity activity, String key, Object value, Runnable finished) {
        change(activity, java.util.Collections.singletonMap(key, value), finished);
    }

    /** Saves several options together (null removes one); restored together if applying fails. */
    static void change(MainActivity activity, java.util.Map<String, Object> values, Runnable finished) {
        if (busy) return;
        java.util.Map<String, Object> previous = new java.util.HashMap<>();
        for (String key : values.keySet()) previous.put(key, VpnCore.profileOption(activity, key));
        busy = true;
        activity.async(() -> {
            VpnCore.setProfileOptions(activity, values);
            try {
                if (!VpnCore.profile(activity).isFile()) return false;
                boolean toVpn = VpnCore.vpnMode(activity);
                VpnCore.writeRuntime(activity, toVpn);
                Deployer.Status status = Deployer.currentStatus(activity);
                if (!status.daemonRunning) return false;
                if (toVpn) VpnCoreService.restart(activity);
                else Deployer.restart();
                return true;
            } catch (Exception error) {
                VpnCore.setProfileOptions(activity, previous);
                throw error;
            }
        }, restarting -> {
            busy = false;
            finished.run();
            activity.toast(activity.getString(restarting ? R.string.profile_options_restarting
                    : R.string.profile_options_saved));
            activity.refreshEndpoint(activity::coreChanged);
        }, error -> {
            busy = false;
            finished.run();
            activity.toast(activity.getString(R.string.core_change_failed, MainActivity.message(error)));
        });
    }
}
