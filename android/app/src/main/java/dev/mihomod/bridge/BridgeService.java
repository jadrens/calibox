package dev.mihomod.bridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONObject;

import dev.mihomod.bridge.app.MainActivity;
import dev.mihomod.bridge.app.ServiceWidget;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class BridgeService extends Service {
    // Channel importance is fixed once created, so raising it needs a new channel id.
    static final String CHANNEL = "mihomod_status_v2";
    private static final String LEGACY_CHANNEL = "mihomod_status";
    // Shared with VpnCoreService, so VPN mode shows a single notification.
    static final int NOTIFICATION_ID = 2020;
    private static final int CONFIG_SIZE_LIMIT = 8192;
    private static final String ALIVE_SOCKET = "com.calimoe.calibox.7f3c91.alive";
    private static volatile BridgeService instance;

    private NotificationManager notifications;
    private volatile boolean running;
    private Thread worker;
    private LocalSocket aliveSocket;
    private final Object stateLock = new Object();
    private final Object toggleLock = new Object();
    private long stateRevision;
    private String dashboardUrl = "https://metacubex.github.io/metacubexd";
    private String hostname = "127.0.0.1";
    private volatile int port = 9090;
    private volatile String secret = "";
    // The status shown as the title, kept as its string resource so it can be compared.
    private volatile int phase = R.string.notif_connecting;
    private volatile String body = "";
    private volatile Boolean tun = null;
    private volatile long interval = 2000;
    private volatile String downloadRate = "—";
    private volatile String uploadRate = "—";
    private volatile int connectionCount = -1;
    private volatile String downloadTotal = "—";
    private volatile String uploadTotal = "—";
    private volatile long tunEnabledSinceElapsed = -1;
    private String lastNotificationKey;
    private String lastTileKey;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override public void onCreate() {
        super.onCreate();
        body = getString(R.string.notif_waiting);
        if (!loadPanelConfig()) {
            phase = R.string.notif_invalid;
            body = getString(R.string.notif_config_unreadable);
        }
        try {
            aliveSocket = new LocalSocket(LocalSocket.SOCKET_DGRAM);
            aliveSocket.bind(new LocalSocketAddress(
                    ALIVE_SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
        } catch (IOException e) {
            throw new IllegalStateException("Unable to bind bridge alive socket", e);
        }
        instance = this;
        notifications = getSystemService(NotificationManager.class);
        notifications.deleteNotificationChannel(LEGACY_CHANNEL);
        createChannel(this);
        startForeground(NOTIFICATION_ID, notification());
        running = true;
        if (!VpnCore.vpnMode(this)) ServiceWidget.refresh(this);
        worker = new Thread(this::monitor, "mihomod-api-monitor");
        worker.start();
    }

    // Recreating the channel only renames it, so its name follows the app language.
    static void createChannel(Context context) {
        // DEFAULT keeps the status out of the folded "silent" section; alerts stay muted.
        NotificationChannel channel = new NotificationChannel(CHANNEL,
                context.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_DEFAULT);
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.enableLights(false);
        channel.setShowBadge(false);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        createChannel(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        synchronized (stateLock) {
            int beforePort = port;
            String beforeSecret = secret;
            if (loadPanelConfig() && (beforePort != port || !beforeSecret.equals(secret)
                    || phase == R.string.notif_invalid)) {
                stateRevision++;
                tun = null;
                tunEnabledSinceElapsed = -1;
                phase = R.string.notif_connecting;
                body = getString(R.string.notif_waiting);
                updateNotification();
            }
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    static boolean sendToggle() {
        BridgeService service = instance;
        if (service == null) return false;
        return service.toggleTun();
    }

    static boolean isServiceRunning() {
        BridgeService service = instance;
        return service != null && service.running;
    }

    static Boolean currentTunState() {
        BridgeService service = instance;
        return service == null ? null : service.tun;
    }

    static String currentStatusText() {
        BridgeService service = instance;
        return service == null ? Lang.text(R.string.service_not_running)
                : service.displayStatusText();
    }

    /** Connecting or switching TUN, so the tile should not take another tap. */
    static boolean isPending() {
        BridgeService service = instance;
        return service != null && service.pending();
    }

    @Override public void onDestroy() {
        instance = null;
        running = false;
        TunTileService.publishUnavailable();
        if (worker != null) worker.interrupt();
        if (aliveSocket != null) {
            try {
                aliveSocket.close();
            } catch (IOException ignored) {
            }
            aliveSocket = null;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        notifications.cancel(NOTIFICATION_ID);
        if (!VpnCore.vpnMode(this)) ServiceWidget.refresh(this);
        super.onDestroy();
    }

    // The native app replaced the web dashboard; it stays reachable from the app's settings.
    private PendingIntent panelIntent() {
        Intent view = new Intent(this, MainActivity.class);
        view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 1, view,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification() {
        Intent toggle = new Intent(this, TunReceiver.class);
        toggle.setAction("com.calimoe.calibox.TUN_TOGGLE");
        PendingIntent toggleIntent = PendingIntent.getBroadcast(this, 2, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String toggleLabel = getString(tun == null ? R.string.notif_toggle
                : tun ? R.string.notif_turn_off : R.string.notif_turn_on);
        RemoteViews compact = notificationView(R.layout.notification_compact, false);
        RemoteViews expanded = notificationView(R.layout.notification_expanded, true);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return builder
                .setSmallIcon(R.drawable.ic_mihomo_status)
                .setContentTitle(title())
                .setContentText(body)
                .setCustomContentView(compact)
                .setCustomBigContentView(expanded)
                .setStyle(new Notification.DecoratedCustomViewStyle())
                .setContentIntent(panelIntent())
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setColor(statusColor())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_manage, toggleLabel, toggleIntent).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_view, getString(R.string.notif_open),
                        panelIntent()).build())
                .build();
    }

    private void updateNotification() {
        String notificationKey = notificationKey();
        if (!notificationKey.equals(lastNotificationKey)) {
            lastNotificationKey = notificationKey;
            notifications.notify(NOTIFICATION_ID, notification());
        }
        String status = displayStatusText();
        String tileKey = tun + "\n" + status;
        if (!tileKey.equals(lastTileKey)) {
            lastTileKey = tileKey;
            TunTileService.publish(tun, status, pending());
        }
    }

    // Everything the notification renders. With TUN disabled only the state matters, so
    // traffic counters alone do not repost it; the uptime chronometer ticks on its own.
    private String notificationKey() {
        StringBuilder key = new StringBuilder()
                .append(tun).append('\n').append(title()).append('\n')
                .append(tunEnabledSinceElapsed);
        if (!Boolean.FALSE.equals(tun) || phase == R.string.notif_failed)
            key.append('\n').append(body).append('\n').append(downloadRate)
                    .append('\n').append(uploadRate).append('\n').append(connectionCount)
                    .append('\n').append(downloadTotal).append('\n').append(uploadTotal);
        return key.toString();
    }

    private RemoteViews notificationView(int layout, boolean expanded) {
        RemoteViews view = new RemoteViews(getPackageName(), layout);
        view.setTextViewText(R.id.notification_status, statusText());
        view.setInt(R.id.status_dot, "setColorFilter", statusColor());
        view.setOnClickPendingIntent(R.id.notification_root, panelIntent());

        boolean showUptime = Boolean.TRUE.equals(tun) && tunEnabledSinceElapsed >= 0 &&
                phase == R.string.notif_enabled;
        view.setViewVisibility(R.id.tun_uptime, showUptime ? View.VISIBLE : View.GONE);
        if (showUptime)
            view.setChronometer(R.id.tun_uptime, tunEnabledSinceElapsed,
                    getString(R.string.notif_uptime), true);

        boolean showError = tun == null || phase == R.string.notif_failed;
        String summary = showError
                ? body
                : "↓ " + downloadRate + "/s   ↑ " + uploadRate + "/s   · "
                        + connections(R.plurals.notif_connections);
        if (expanded) {
            view.setTextViewText(R.id.download_rate, "↓  " + downloadRate + "/s");
            view.setTextViewText(R.id.upload_rate, "↑  " + uploadRate + "/s");
            view.setTextViewText(R.id.connection_count,
                    connections(R.plurals.notif_active_connections));
            view.setTextViewText(R.id.traffic_total,
                    getString(R.string.notif_session_total, downloadTotal, uploadTotal));
            view.setTextViewText(R.id.notification_error, body);
            view.setViewVisibility(R.id.notification_metrics, showError ? View.GONE : View.VISIBLE);
            view.setViewVisibility(R.id.notification_error, showError ? View.VISIBLE : View.GONE);
        } else {
            view.setTextViewText(R.id.notification_summary, summary);
        }
        return view;
    }

    private String connections(int plural) {
        int count = connectionCount;
        return count < 0 ? "—" : getResources().getQuantityString(plural, count, count);
    }

    private String title() { return getString(R.string.app_name) + " · " + statusText(); }

    private String statusText() { return getString(phase); }

    private boolean pending() {
        int current = phase;
        return current == R.string.notif_connecting || current == R.string.notif_enabling
                || current == R.string.notif_disabling;
    }

    private String displayStatusText() {
        String status = statusText();
        return Boolean.TRUE.equals(tun) && tunEnabledSinceElapsed >= 0 &&
                phase == R.string.notif_enabled
                ? status + " · " + enabledDuration() : status;
    }

    private String enabledDuration() {
        long seconds = Math.max(0,
                (SystemClock.elapsedRealtime() - tunEnabledSinceElapsed) / 1000);
        long days = seconds / 86400;
        long hours = seconds % 86400 / 3600;
        long minutes = seconds % 3600 / 60;
        long remainingSeconds = seconds % 60;
        return days > 0
                ? getString(R.string.notif_duration_days, days, hours, minutes, remainingSeconds)
                : String.format(Locale.ROOT, "%02d:%02d:%02d",
                        hours, minutes, remainingSeconds);
    }

    private int statusColor() {
        if (pending()) return getColor(R.color.status_pending);
        if (phase == R.string.notif_failed || tun == null) return getColor(R.color.status_error);
        return getColor(tun ? R.color.status_enabled : R.color.status_disabled);
    }

    private static String human(long bytes) {
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double amount = Math.max(0, bytes);
        int unit = 0;
        while (amount >= 1024 && unit < units.length - 1) {
            amount /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, unit == 0 ? "%.0f %s" : "%.1f %s",
                amount, units[unit]);
    }

    private static Boolean tunState(JSONObject config) {
        JSONObject value = config == null ? null : config.optJSONObject("tun");
        return value != null && value.has("enable") ? value.optBoolean("enable") : null;
    }

    private void refresh() {
        final long revision;
        synchronized (stateLock) {
            revision = stateRevision;
        }

        MihomoApi.Response traffic = MihomoApi.request(port, secret, "/traffic", "GET", "");
        MihomoApi.Response connections = MihomoApi.request(port, secret, "/connections", "GET", "");
        MihomoApi.Response config = MihomoApi.request(port, secret, "/configs", "GET", "");
        synchronized (stateLock) {
            if (!running || revision != stateRevision) return;
            if (traffic.code != 200 || traffic.json == null ||
                    config.code != 200 || config.json == null) {
                phase = R.string.notif_unknown;
                body = getString(R.string.notif_unreachable);
                tun = null;
                downloadRate = "—";
                uploadRate = "—";
                connectionCount = -1;
                downloadTotal = "—";
                uploadTotal = "—";
                updateNotification();
                return;
            }
            Boolean observedTun = tunState(config.json);
            if (Boolean.TRUE.equals(observedTun) && tunEnabledSinceElapsed < 0)
                tunEnabledSinceElapsed = SystemClock.elapsedRealtime();
            else if (Boolean.FALSE.equals(observedTun))
                tunEnabledSinceElapsed = -1;
            tun = observedTun;
            phase = tun == null ? R.string.notif_unknown
                    : tun ? R.string.notif_enabled : R.string.notif_disabled;
            downloadRate = human(traffic.json.optLong("down"));
            uploadRate = human(traffic.json.optLong("up"));
            int connectionsActive = connections.code == 200 && connections.json != null &&
                    connections.json.optJSONArray("connections") != null
                    ? connections.json.optJSONArray("connections").length() : 0;
            connectionCount = connectionsActive;
            downloadTotal = human(traffic.json.optLong("downTotal"));
            uploadTotal = human(traffic.json.optLong("upTotal"));
            StringBuilder details = new StringBuilder();
            details.append("↓ ").append(downloadRate)
                    .append("/s ↑ ").append(uploadRate).append("/s");
            if (connections.code == 200 && connections.json != null &&
                    connections.json.optJSONArray("connections") != null)
                details.append(" · ").append(connections(R.plurals.notif_connections));
            details.append(" · ").append(getString(R.string.notif_session, downloadTotal,
                    uploadTotal));
            details.append(" · ").append(getString(R.string.notif_tap_open));
            body = details.toString();
            updateNotification();
        }
    }

    private boolean toggleTun() {
        synchronized (toggleLock) {
            if (!running) return false;
            // In VPN mode the TUN is the VPN itself, and the kernel cannot reopen it once
            // closed, so turning TUN off stops VPN mode; turning it on is starting it again.
            if (VpnCoreService.isActive()) {
                synchronized (stateLock) {
                    stateRevision++;
                    phase = R.string.notif_disabling;
                    updateNotification();
                }
                VpnCoreService.stop(this);
                return true;
            }

            Boolean previous;
            final int requestPort;
            final String requestSecret;
            synchronized (stateLock) {
                previous = tun;
                requestPort = port;
                requestSecret = secret;
            }
            if (previous == null) {
                MihomoApi.Response current = MihomoApi.request(
                        requestPort, requestSecret, "/configs", "GET", "");
                previous = current.code == 200 ? tunState(current.json) : null;
            }
            if (previous == null) return false;

            boolean wanted = !previous;
            synchronized (stateLock) {
                if (!running || port != requestPort || !secret.equals(requestSecret)) return false;
                stateRevision++;
                phase = wanted ? R.string.notif_enabling : R.string.notif_disabling;
                updateNotification();
            }

            MihomoApi.Response changed = MihomoApi.request(requestPort, requestSecret, "/configs", "PATCH",
                    "{\"tun\":{\"enable\":" + wanted + "}}");
            boolean succeeded = changed.code == 200 || changed.code == 204;
            synchronized (stateLock) {
                if (!running || port != requestPort || !secret.equals(requestSecret)) return false;
                stateRevision++;
                tun = succeeded ? wanted : previous;
                if (succeeded)
                    tunEnabledSinceElapsed = wanted ? SystemClock.elapsedRealtime() : -1;
                phase = !succeeded ? R.string.notif_failed
                        : wanted ? R.string.notif_enabled : R.string.notif_disabled;
                if (!succeeded) body = getString(R.string.notif_rejected);
                updateNotification();
            }
            return succeeded;
        }
    }

    private boolean loadPanelConfig() {
        File config = new File(getFilesDir(), "panel.json");
        if (!config.isFile() || config.length() > CONFIG_SIZE_LIMIT) {
            return false;
        }

        try (FileInputStream input = new FileInputStream(config)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > CONFIG_SIZE_LIMIT)
                    throw new IllegalArgumentException("panel config too large");
                bytes.write(buffer, 0, count);
            }
            JSONObject value = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            int newPort = value.optInt("port", 0);
            if (newPort < 1 || newPort > 65535) throw new IllegalArgumentException("invalid port");
            long newInterval = value.optLong("refresh_interval_ms", 2000);
            if (newInterval < 500 || newInterval > 60000)
                throw new IllegalArgumentException("invalid refresh interval");
            String newDashboardUrl = value.optString("base_url", "https://metacubex.github.io/metacubexd");
            String newHostname = value.optString("hostname", "127.0.0.1");
            if (newDashboardUrl.isEmpty() || newHostname.isEmpty())
                throw new IllegalArgumentException("invalid dashboard location");
            port = newPort;
            secret = value.optString("secret", "");
            interval = newInterval;
            dashboardUrl = newDashboardUrl;
            hostname = newHostname;
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void monitor() {
        while (running) {
            refresh();
            try {
                Thread.sleep(interval);
            } catch (InterruptedException ignored) {
                if (!running) break;
            }
        }
    }
}
