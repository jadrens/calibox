package dev.mihomod.bridge;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.mihomod.bridge.app.MainActivity;

/**
 * VPN mode: runs the bundled kernel as a child process with a TUN from VpnService, standing in
 * for mihomod on devices without root. Once the kernel's API answers it starts BridgeService,
 * which shows the usual status notification and shares this service's notification id.
 *
 * This app is excluded from its own VPN, and the kernel runs under the app's uid, so the
 * kernel's outbound connections go straight to the real network without socket protection.
 */
public final class VpnCoreService extends VpnService {
    private static final String TAG = "MihomoVpn";
    public static final String ACTION_START = "dev.mihomod.bridge.VPN_START";
    public static final String ACTION_STOP = "dev.mihomod.bridge.VPN_STOP";
    /** Kernel crashes allowed within {@link #CRASH_WINDOW_MS} before VPN mode gives up. */
    private static final int CRASH_LIMIT = 5;
    private static final long CRASH_WINDOW_MS = 60_000;
    private static volatile VpnCoreService instance;

    private final Object lock = new Object();
    private LocalSocket aliveSocket;
    private ParcelFileDescriptor tun;
    private Process kernel;
    private Thread supervisor;
    private volatile boolean stopping;

    public static void start(Context context) {
        context.startForegroundService(
                new Intent(context, VpnCoreService.class).setAction(ACTION_START));
    }

    public static void stop(Context context) {
        // A plain startService would be refused from the background; the running service is
        // already in the foreground, so stopping it this way is always allowed.
        VpnCoreService service = instance;
        if (service != null) {
            service.shutdown();
            return;
        }
        context.startService(new Intent(context, VpnCoreService.class).setAction(ACTION_STOP));
    }

    /** In the :bridge process, whether VPN mode currently owns the core. */
    static boolean isActive() {
        VpnCoreService service = instance;
        return service != null && !service.stopping;
    }

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Always-on VPN starts the service with the VpnService action and no ACTION_START.
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }
        startForeground(BridgeService.NOTIFICATION_ID, startingNotification());
        synchronized (lock) {
            if (supervisor != null) return START_NOT_STICKY;
            stopping = false;
            instance = this;
            supervisor = new Thread(this::supervise, "mihomo-vpn-core");
            supervisor.start();
        }
        startBridge();
        return START_NOT_STICKY;
    }

    @Override public void onRevoke() {
        // Another VPN took over or the user disconnected this one in the system settings.
        shutdown();
    }

    @Override public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    /**
     * The status notification. Started here, while the start is still user initiated, because
     * Android 12+ refuses foreground services started later from the background. Its panel.json
     * has to exist first: the bridge reads it once and then polls until the API answers.
     */
    private void startBridge() {
        if (!VpnCore.profile(this).isFile()) return; // supervise() reports the missing profile.
        try {
            VpnCore.writePanel(this, VpnCore.writeRuntime(this));
            startForegroundService(new Intent(this, BridgeService.class));
        } catch (IOException | IllegalStateException e) {
            Log.w(TAG, "status notification unavailable", e);
        }
    }

    private Notification startingNotification() {
        BridgeService.createChannel(this);
        PendingIntent open = PendingIntent.getActivity(this, 3,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, BridgeService.CHANNEL)
                .setSmallIcon(R.drawable.ic_mihomo_status)
                .setContentTitle("Mihomo · " + getString(R.string.vpn_notif_starting))
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
    }

    /**
     * Owns the kernel for the life of the service. The kernel is started from this thread on
     * purpose: the launcher's parent-death signal fires when the thread that forked it ends,
     * so the kernel can never outlive the service that holds its TUN.
     */
    private void supervise() {
        List<Long> crashes = new ArrayList<>();
        boolean answered = false;
        VpnCore.setLastError(this, null);
        try {
            prepare();
            while (!stopping) {
                long started = SystemClock.elapsedRealtime();
                Process process = launch();
                if (!answered) answered = waitForApi(process);
                int code = process.waitFor();
                if (stopping) break;
                Log.w(TAG, "kernel exited with " + code);
                long now = SystemClock.elapsedRealtime();
                crashes.add(now);
                crashes.removeIf(time -> now - time > CRASH_WINDOW_MS);
                // A kernel that never answered will not do better on the next try.
                if (crashes.size() >= CRASH_LIMIT || now - started < 2000 && !answered)
                    throw new IOException(getString(R.string.vpn_kernel_exited,
                            VpnCore.tail(readLog(), 4)));
                // Same TUN, new kernel: apps keep their VPN while the kernel comes back.
                Thread.sleep(1000);
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            if (!stopping) {
                Log.e(TAG, "VPN mode failed", e);
                fail(e.getMessage());
            }
        } finally {
            shutdown();
        }
    }

    private void prepare() throws IOException {
        if (!VpnCore.kernel(this).isFile() || !VpnCore.launcher(this).isFile())
            throw new IOException(getString(R.string.vpn_no_kernel));
        if (!VpnCore.profile(this).isFile()) throw new IOException(getString(R.string.vpn_no_profile));
        VpnCore.installGeoData(this);
        VpnCore.writePanel(this, VpnCore.writeRuntime(this));
        bindAliveSocket();
        Builder builder = new Builder()
                .setSession("Mihomo")
                .setMtu(VpnCore.MTU)
                .addAddress(VpnCore.TUN_ADDRESS4, 30)
                .addRoute("0.0.0.0", 0)
                .addAddress(VpnCore.TUN_ADDRESS6, 126)
                .addRoute("::", 0)
                .addDnsServer(VpnCore.TUN_DNS)
                .setConfigureIntent(PendingIntent.getActivity(this, 4,
                        new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        try {
            builder.addDisallowedApplication(getPackageName());
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false);
        ParcelFileDescriptor established = builder.establish();
        if (established == null) throw new IOException(getString(R.string.vpn_permission_denied));
        synchronized (lock) {
            if (stopping) {
                established.close();
                return;
            }
            tun = established;
        }
    }

    /** A UI status probe holds the name for an instant at most, so a few retries get it. */
    private void bindAliveSocket() {
        for (int attempt = 0; attempt < 20; attempt++) {
            LocalSocket socket = new LocalSocket(LocalSocket.SOCKET_DGRAM);
            try {
                socket.bind(new LocalSocketAddress(VpnCore.ALIVE_SOCKET,
                        LocalSocketAddress.Namespace.ABSTRACT));
                synchronized (lock) {
                    if (!stopping) {
                        aliveSocket = socket;
                        return;
                    }
                }
            } catch (IOException e) {
                SystemClock.sleep(50);
            }
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            if (stopping) return;
        }
        Log.w(TAG, "alive socket busy, the app will show VPN mode as stopped");
    }

    /** Starts the launcher, which execs the kernel once it has the TUN on fd 3. */
    private Process launch() throws IOException, InterruptedException {
        VpnCore.ControllerInfo controller = VpnCore.writeRuntime(this);
        String socket = "dev.mihomod.bridge.vpn-exec." + UUID.randomUUID();
        List<String> command = new ArrayList<>();
        command.add(VpnCore.launcher(this).getAbsolutePath());
        command.add(socket);
        command.add(VpnCore.kernel(this).getAbsolutePath());
        command.add("-d");
        command.add(VpnCore.workDir(this).getAbsolutePath());
        command.add("-f");
        command.add(VpnCore.runtime(this).getAbsolutePath());
        if (controller.address == null) {
            command.add("-ext-ctl");
            command.add(VpnCore.DEFAULT_CONTROLLER);
        }
        File log = VpnCore.log(this);
        Process process = new ProcessBuilder(command).directory(VpnCore.workDir(this))
                .redirectErrorStream(true).redirectOutput(log).start();
        synchronized (lock) {
            kernel = process;
            if (stopping) {
                process.destroyForcibly();
                return process;
            }
        }
        handOverTun(process, socket);
        return process;
    }

    private void handOverTun(Process process, String name) throws IOException, InterruptedException {
        FileDescriptor fd;
        synchronized (lock) {
            if (tun == null) throw new IOException(getString(R.string.vpn_permission_denied));
            fd = tun.getFileDescriptor();
        }
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (true) {
            try (LocalSocket socket = new LocalSocket()) {
                socket.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
                socket.setFileDescriptorsForSend(new FileDescriptor[]{fd});
                socket.getOutputStream().write(1);
                return;
            } catch (IOException e) {
                // The launcher has not bound its socket yet.
                if (!process.isAlive() || SystemClock.elapsedRealtime() > deadline || stopping)
                    throw new IOException(getString(R.string.vpn_kernel_exited,
                            VpnCore.tail(readLog(), 4)), e);
                Thread.sleep(50);
            }
        }
    }

    /** True once /version answers, false if the kernel died or never opened its API. */
    private boolean waitForApi(Process process) throws IOException, InterruptedException {
        VpnCore.ControllerInfo controller = VpnCore.controller(
                VpnCore.read(VpnCore.profile(this), 32 * 1024 * 1024));
        long deadline = SystemClock.elapsedRealtime() + 20000;
        while (!stopping && process.isAlive() && SystemClock.elapsedRealtime() < deadline) {
            if (MihomoApi.request(controller.port, controller.secret, "/version", "GET", "").code == 200)
                return true;
            if (process.waitFor(300, TimeUnit.MILLISECONDS)) return false;
        }
        return false;
    }

    private String readLog() {
        try {
            return VpnCore.read(VpnCore.log(this), 4 * 1024 * 1024);
        } catch (IOException e) {
            return "";
        }
    }

    private void fail(String message) {
        VpnCore.setLastError(this, message);
        BridgeService.createChannel(this);
        PendingIntent open = PendingIntent.getActivity(this, 3,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        getSystemService(android.app.NotificationManager.class).notify(BridgeService.NOTIFICATION_ID + 1,
                new Notification.Builder(this, BridgeService.CHANNEL)
                        .setSmallIcon(R.drawable.ic_mihomo_status)
                        .setContentTitle(getString(R.string.vpn_failed))
                        .setContentText(message)
                        .setStyle(new Notification.BigTextStyle().bigText(message))
                        .setContentIntent(open)
                        .setAutoCancel(true)
                        .build());
    }

    /** Idempotent; any thread. The bridge goes first so its notification leaves with the VPN. */
    private void shutdown() {
        Process process;
        ParcelFileDescriptor descriptor;
        LocalSocket alive;
        Thread worker;
        synchronized (lock) {
            if (stopping && supervisor == null && tun == null && kernel == null) return;
            stopping = true;
            process = kernel;
            descriptor = tun;
            alive = aliveSocket;
            worker = supervisor;
            kernel = null;
            tun = null;
            aliveSocket = null;
            supervisor = null;
            if (instance == this) instance = null;
        }
        stopService(new Intent(this, BridgeService.class));
        if (process != null) {
            // SIGTERM lets the kernel save its cache; the supervisor sees it exit and returns.
            // Not waited for here, since this may be the main thread.
            process.destroy();
            new Thread(() -> {
                try {
                    if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly();
                } catch (InterruptedException e) {
                    process.destroyForcibly();
                }
            }, "mihomo-vpn-kill").start();
        } else if (worker != null && worker != Thread.currentThread()) {
            // Still setting up or between restarts: nothing to wait for.
            worker.interrupt();
        }
        closeQuietly(descriptor);
        if (alive != null) {
            try {
                alive.close();
            } catch (IOException ignored) {
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private static void closeQuietly(ParcelFileDescriptor descriptor) {
        if (descriptor == null) return;
        try {
            descriptor.close();
        } catch (IOException ignored) {
        }
    }
}
