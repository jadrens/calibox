package dev.mihomod.bridge.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.widget.Toast;

import java.io.IOException;
import java.util.Objects;

import dev.mihomod.bridge.Lang;
import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;
import dev.mihomod.bridge.VpnCoreService;

/** A launcher tap can request VPN consent or start a foreground service from this window. */
public final class WidgetToggleActivity extends Activity {
    private static final int REQUEST_VPN = 1;
    private boolean handled;
    private boolean waitingForConsent;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        waitingForConsent = saved != null && saved.getBoolean("consent");
        handled = waitingForConsent;
    }

    @Override protected void onSaveInstanceState(Bundle saved) {
        super.onSaveInstanceState(saved);
        saved.putBoolean("consent", waitingForConsent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (handled) return;
        handled = true;
        Context app = getApplicationContext();
        Boolean vpn = VpnCore.mode(app);
        new Thread(() -> {
            ServiceWidget.State state = ServiceWidget.state(app, vpn);
            if (state == ServiceWidget.State.STOPPING || !Objects.equals(vpn, VpnCore.mode(app))) {
                runOnUiThread(() -> {
                    ServiceWidget.refresh(this);
                    finish();
                });
            } else if (state == ServiceWidget.State.SETUP) {
                runOnUiThread(() -> {
                    startActivity(new Intent(this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    finish();
                });
            } else if (Boolean.TRUE.equals(vpn)) {
                runOnUiThread(this::toggleVpn);
            } else {
                toggleRoot(state == ServiceWidget.State.OFF);
            }
        }, "calibox-widget-toggle").start();
    }

    @SuppressWarnings("deprecation")
    private void toggleVpn() {
        if (isFinishing() || isDestroyed()) return;
        try {
            if (VpnCore.running()) {
                VpnCoreService.stop(this);
                complete(false, true);
                return;
            }
            Intent consent = VpnService.prepare(this);
            if (consent == null) startVpn();
            else {
                waitingForConsent = true;
                startActivityForResult(consent, REQUEST_VPN);
            }
        } catch (RuntimeException e) {
            failed(MainActivity.message(e));
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQUEST_VPN) return;
        waitingForConsent = false;
        if (result == RESULT_OK && VpnCore.vpnMode(this)) startVpn();
        else {
            ServiceWidget.refresh(this);
            finish();
        }
    }

    private void startVpn() {
        try {
            if (!VpnCore.running()) VpnCoreService.start(this);
            complete(true, true);
        } catch (RuntimeException e) {
            failed(MainActivity.message(e));
        }
    }

    private void toggleRoot(boolean start) {
        try {
            if (start) Deployer.start();
            else Deployer.stop();
            runOnUiThread(() -> complete(start, false));
        } catch (IOException e) {
            runOnUiThread(() -> failed(MainActivity.message(e)));
        }
    }

    private void complete(boolean starting, boolean vpn) {
        ServiceWidget.show(this, starting ? ServiceWidget.State.STARTING : ServiceWidget.State.STOPPING);
        ServiceWidget.afterToggle(this, vpn, starting);
        finish();
    }

    private void failed(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        ServiceWidget.refresh(this);
        finish();
    }
}
