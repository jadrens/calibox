package dev.mihomod.bridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;

/**
 * Where the controller lives. mihomod and VPN mode write files/panel.json on every start; before
 * either ran, the shared profile itself is read. A manual address in the settings wins over both.
 */
final class Endpoint {
    static final String DEFAULT_DASHBOARD = "https://metacubex.github.io/metacubexd";

    final String host;
    final int port;
    final String secret;
    final String dashboardUrl;
    /** String resource naming where the address came from. */
    final int source;

    Endpoint(String host, int port, String secret, String dashboardUrl, int source) {
        this.host = host;
        this.port = port;
        this.secret = secret;
        this.dashboardUrl = dashboardUrl;
        this.source = source;
    }

    Controller controller() { return new Controller(host, port, secret); }

    String webPanelUrl() {
        String base = dashboardUrl.endsWith("/")
                ? dashboardUrl.substring(0, dashboardUrl.length() - 1) : dashboardUrl;
        return base + "/?hostname=" + Controller.encode(host) + "&port=" + port
                + "&secret=" + Controller.encode(secret);
    }

    /** Reads files, so call it off the main thread where possible. */
    static Endpoint resolve(Context context) {
        SharedPreferences prefs = Prefs.get(context);
        Endpoint panel = fromPanelFile(context);
        String dashboard = panel != null ? panel.dashboardUrl : DEFAULT_DASHBOARD;
        if (prefs.getBoolean(Prefs.API_MANUAL, false)) {
            return new Endpoint(prefs.getString(Prefs.API_HOST, "127.0.0.1"),
                    prefs.getInt(Prefs.API_PORT, 9090), prefs.getString(Prefs.API_SECRET, ""),
                    dashboard, R.string.source_manual);
        }
        if (panel != null) return panel;
        Endpoint profile = fromProfile(context);
        if (profile != null) return profile;
        return new Endpoint("127.0.0.1", 9090, "", dashboard, R.string.source_default);
    }

    private static Endpoint fromPanelFile(Context context) {
        File file = new File(context.getFilesDir(), "panel.json");
        if (!file.isFile() || file.length() > 8192) return null;
        try (InputStream input = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            JSONObject value = new JSONObject(new String(bytes, 0, offset, StandardCharsets.UTF_8));
            int port = value.optInt("port", 0);
            if (port < 1 || port > 65535) return null;
            return new Endpoint(value.optString("hostname", "127.0.0.1"), port,
                    value.optString("secret", ""),
                    value.optString("base_url", DEFAULT_DASHBOARD), R.string.source_daemon);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The shared profile, readable without root. In VPN mode a profile without a controller
     * gets the default address passed on the command line, so that is what it falls back to.
     */
    private static Endpoint fromProfile(Context context) {
        File profile = VpnCore.profile(context);
        if (!profile.isFile()) return null;
        try (InputStream input = new FileInputStream(profile)) {
            byte[] bytes = new byte[(int) Math.min(profile.length(), 32L * 1024 * 1024)];
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            VpnCore.ControllerInfo controller = VpnCore.controller(
                    new String(bytes, 0, offset, StandardCharsets.UTF_8));
            if (controller.address == null && !VpnCore.vpnMode(context)) return null;
            return new Endpoint("127.0.0.1", controller.port, controller.secret, DEFAULT_DASHBOARD,
                    R.string.source_profile);
        } catch (IOException e) {
            return null;
        }
    }
}
