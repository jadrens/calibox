package dev.mihomod.bridge;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import dev.mihomod.bridge.app.MainActivity;

public final class TunTileService extends TileService {
    private static volatile TunTileService visibleInstance;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override public void onStartListening() {
        super.onStartListening();
        visibleInstance = this;
        render(BridgeService.currentTunState(), BridgeService.currentStatusText(),
                BridgeService.isServiceRunning(), BridgeService.isPending());
    }

    @Override public void onStopListening() {
        if (visibleInstance == this) visibleInstance = null;
        super.onStopListening();
    }

    @Override public void onDestroy() {
        if (visibleInstance == this) visibleInstance = null;
        super.onDestroy();
    }

    @Override public void onClick() {
        super.onClick();
        if (VpnCore.vpnMode(this)) {
            if (VpnCoreService.isActive()) VpnCoreService.stop(this);
            else startVpn();
            return;
        }
        if (!BridgeService.isServiceRunning()) {
            render(null, getString(R.string.service_not_running), false, false);
            return;
        }
        new Thread(() -> {
            BridgeService.sendToggle();
            mainHandler.post(() -> render(BridgeService.currentTunState(),
                    BridgeService.currentStatusText(), BridgeService.isServiceRunning(),
                    BridgeService.isPending()));
        }, "mihomod-tun-tile").start();
    }

    /** VPN mode has no TUN without the VPN, so the tile turns the whole thing on. */
    private void startVpn() {
        if (VpnService.prepare(this) == null) {
            try {
                VpnCoreService.start(this);
                render(null, getString(R.string.vpn_notif_starting), true, true);
                return;
            } catch (IllegalStateException ignored) {
                // Not allowed to start a foreground service from here; the app can.
            }
        }
        // The app asks for the VPN permission when needed, then starts it.
        Intent intent = new Intent(this, MainActivity.class).setAction(MainActivity.ACTION_START_VPN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 5, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        } else {
            startActivityAndCollapseLegacy(intent);
        }
    }

    // Only reached below Android 14, where the Intent overload still works.
    @SuppressWarnings("deprecation")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private void startActivityAndCollapseLegacy(Intent intent) { startActivityAndCollapse(intent); }

    static void publish(Boolean enabled, String status, boolean pending) {
        TunTileService service = visibleInstance;
        if (service != null) service.mainHandler.post(
                () -> service.render(enabled, status, true, pending));
    }

    static void publishUnavailable() {
        TunTileService service = visibleInstance;
        if (service != null) service.mainHandler.post(
                () -> service.render(null, service.getString(R.string.service_not_running),
                        false, false));
    }

    private void render(Boolean enabled, String status, boolean available, boolean changing) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_mihomo_status));
        tile.setLabel(getString(R.string.tile_label));
        if (changing) {
            tile.setState(Tile.STATE_UNAVAILABLE);
        } else if (!available) {
            tile.setState(VpnCore.vpnMode(this) ? Tile.STATE_INACTIVE : Tile.STATE_UNAVAILABLE);
        } else {
            tile.setState(Boolean.TRUE.equals(enabled) ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.setSubtitle(status);
        tile.setContentDescription(getString(R.string.tile_description, status));
        tile.updateTile();
    }
}
