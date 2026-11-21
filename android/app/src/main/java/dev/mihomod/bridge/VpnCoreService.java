package dev.mihomod.bridge;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import dev.mihomod.bridge.app.MainActivity;
import dev.mihomod.bridge.app.ServiceWidget;

/**
 * VPN mode: runs the bundled kernel as a child process with a TUN from VpnService, standing in
 * for mihomod on devices without root. BridgeService shares its notification id and receives
 * refreshed controller metadata on each kernel launch.
 *
 * The app stays inside the VPN so system-stack TCP replies reach the TUN. The core passes
 * only outbound sockets to SocketProtector before connecting them to the real network.
 */
public final class VpnCoreService extends VpnService {
    private static final String TAG = "MihomoVpn";
    public static final String ACTION_START = "com.calimoe.calibox.VPN_START";
    public static final String ACTION_STOP = "com.calimoe.calibox.VPN_STOP";
    private static final String ACTION_RESTART = "com.calimoe.calibox.VPN_RESTART";
    /** Kernel crashes allowed within {@link #CRASH_WINDOW_MS} before VPN mode gives up. */
    private static final int CRASH_LIMIT = 5;
    private static final long CRASH_WINDOW_MS = 60_000;
    // GEO rules load before the controller opens. Full profiles can take over 20 seconds
    // on older phones, and a missing database may need a download (90 seconds in mihomo).
    private static final long CORE_READY_TIMEOUT_MS = 120_000;
    private static volatile VpnCoreService instance;

    private final Object lock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private LocalSocket aliveSocket;
    private ParcelFileDescriptor tun;
    private Process kernel;
    private int kernelPid;
    private Thread supervisor;
    private SocketProtector protector;
    private boolean restartRequested;
    private boolean startAfterStop;
    private volatile boolean stopping;

    public static void start(Context context) {
        context.startForegroundService(
                new Intent(context, VpnCoreService.class).setAction(ACTION_START));
    }

    public static void stop(Context context) {
        VpnCoreService service = instance;
        if (service != null) {
            service.main.post(service::requestStop);
            return;
        }
        context.startService(new Intent(context, VpnCoreService.class).setAction(ACTION_STOP));
    }

    public static void restart(Context context) {
        context.startService(new Intent(context, VpnCoreService.class).setAction(ACTION_RESTART));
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
        if (ACTION_RESTART.equals(action)) {
            synchronized (lock) {
                if (supervisor == null) {
                    stopSelf(startId);
                } else if (!stopping && !restartRequested) {
                    // Also while starting or between kernels: the supervisor picks it up.
                    restartRequested = true;
                    VpnCore.clearReady(this);
                    if (kernel != null) terminate(kernel, kernelPid);
                }
            }
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            requestStop();
            return START_NOT_STICKY;
        }
        synchronized (lock) {
            if (supervisor != null) {
                if (stopping) startAfterStop = true;
                return START_NOT_STICKY;
            }
        }
        begin();
        return START_NOT_STICKY;
    }

    private void begin() {
        synchronized (lock) {
            startForeground(BridgeService.NOTIFICATION_ID, startingNotification());
            getSystemService(android.app.NotificationManager.class)
                    .cancel(BridgeService.NOTIFICATION_ID + 1);
            stopping = false;
            instance = this;
            supervisor = new Thread(this::supervise, "mihomo-vpn-core");
            startBridge();
            supervisor.start();
        }
    }

    @Override public void onRevoke() {
        // Another VPN took over or the user disconnected this one in the system settings.
        main.post(this::requestStop);
    }

    @Override public void onDestroy() {
        shutdown(false);
        super.onDestroy();
    }

    /**
     * The status notification. Started here, while the start is still user initiated, because
     * Android 12+ refuses foreground services started later from the background. Its panel.json
     * is refreshed by launch() before the core starts answering requests.
     */
    private void startBridge() {
        try {
            startForegroundService(new Intent(this, BridgeService.class));
        } catch (IllegalStateException e) {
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
                .setContentTitle(getString(R.string.app_name) + " · " + getString(R.string.vpn_notif_starting))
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
        String error = null;
        try {
            synchronized (lock) {
                if (!activeWorker()) return;
                VpnCore.clearReady(this);
                VpnCore.setLastError(this, null);
            }
            bindAliveSocket();
            ServiceWidget.refresh(this);
            if (!activeWorker()) return;
            prepare();
            while (activeWorker()) {
                // Settings changed: per-app routing lives in the VPN itself, not the kernel.
                if (takeRestart()) {
                    crashes.clear();
                    establishTun();
                }
                if (!activeWorker()) break;
                long started = SystemClock.elapsedRealtime();
                Process process;
                boolean answered;
                try {
                    VpnCore.ControllerInfo controller = VpnCore.writeLaunchConfig(this);
                    process = launch(controller);
                    answered = waitForApi(process, controller);
                } catch (IOException e) {
                    // A restart that killed the kernel mid-launch is not a failure.
                    if (restartPending()) continue;
                    throw e;
                }
                synchronized (lock) {
                    if (answered && activeWorker() && !restartRequested && process.isAlive())
                        VpnCore.markReady(this);
                }
                int code = process.waitFor();
                if (!activeWorker()) break;
                if (restartPending()) continue;
                synchronized (lock) {
                    VpnCore.clearReady(this);
                    kernel = null;
                    kernelPid = 0;
                }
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
            if (activeWorker()) {
                Log.e(TAG, "VPN mode failed", e);
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
        } finally {
            Process remaining;
            int pid;
            synchronized (lock) {
                remaining = supervisor == Thread.currentThread() ? kernel : null;
                pid = kernelPid;
            }
            if (remaining != null && remaining.isAlive()) {
                if (!stopping) terminate(remaining, pid);
                try { remaining.waitFor(); }
                catch (InterruptedException e) { forceKill(remaining, pid); }
            }
            Thread finished = Thread.currentThread();
            String failure = error;
            main.post(() -> finish(finished, failure));
        }
    }

    private void finish(Thread worker, String failure) {
        if (supervisor != worker) return;
        if (!stopping && failure != null) fail(failure);
        boolean startAgain = startAfterStop;
        shutdown(startAgain);
        if (startAgain) begin();
    }

    private void requestStop() {
        synchronized (lock) {
            startAfterStop = false;
            if (stopping) return;
            if (supervisor != null) {
                stopping = true;
                VpnCore.clearReady(this);
                if (kernel != null) terminate(kernel, kernelPid);
                else supervisor.interrupt();
                return;
            }
        }
        shutdown(false);
    }

    private boolean restartPending() {
        synchronized (lock) { return restartRequested; }
    }

    /** Clears a requested restart, after the kernel it stopped has exited. */
    private boolean takeRestart() throws InterruptedException {
        Process old;
        synchronized (lock) {
            if (!restartRequested) return false;
            restartRequested = false;
            old = kernel;
        }
        // terminate() force-kills it within 3 seconds; the next one needs its ports.
        if (old != null) old.waitFor();
        synchronized (lock) {
            if (kernel == old) {
                kernel = null;
                kernelPid = 0;
            }
        }
        return true;
    }

    private boolean activeWorker() {
        synchronized (lock) { return !stopping && supervisor == Thread.currentThread(); }
    }

    private void prepare() throws IOException {
        if (!VpnCore.kernel(this).isFile() || !VpnCore.launcher(this).isFile())
            throw new IOException(getString(R.string.vpn_no_kernel));
        if (!VpnCore.profile(this).isFile()) throw new IOException(getString(R.string.vpn_no_profile));
        if (!VpnCore.hasBridge(this)) throw new IOException(getString(R.string.vpn_bridge_required));
        VpnCore.installGeoData(this);
        synchronized (lock) {
            if (!activeWorker()) return;
            protector = new SocketProtector(this);
        }
        establishTun();
    }

    /** Builds the VPN, replacing (and closing) any earlier TUN of this service. */
    private void establishTun() throws IOException {
        Builder builder = new Builder()
                .setSession(getString(R.string.app_name))
                .setMtu(VpnCore.MTU)
                .addAddress(VpnCore.TUN_ADDRESS4, 30)
                .addRoute("0.0.0.0", 0)
                .addAddress(VpnCore.TUN_ADDRESS6, 126)
                .addRoute("::", 0)
                .addDnsServer(VpnCore.TUN_DNS)
                .setConfigureIntent(PendingIntent.getActivity(this, 4,
                        new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false);
        applyAppFilter(builder);
        // A revoke or stop meanwhile: do not take the VPN back from whoever has it now.
        ParcelFileDescriptor previous;
        synchronized (lock) {
            if (!activeWorker()) return;
            ParcelFileDescriptor established = builder.establish();
            if (established == null)
                throw new IOException(getString(R.string.vpn_permission_denied));
            previous = tun;
            tun = established;
        }
        closeQuietly(previous);
    }

    /**
     * Per-app routing through VpnService, since without root the kernel cannot map packages
     * to uids. This app always stays inside: system/mixed TCP replies must come back to the TUN.
     * Uninstalled packages are skipped; Android rejects them.
     */
    private void applyAppFilter(Builder builder) {
        JSONObject options = VpnCore.options(this);
        String mode = VpnCore.appMode(options);
        if (mode.equals(VpnCore.APPS_ALL)) return;
        String self = getPackageName();
        boolean allow = mode.equals(VpnCore.APPS_ALLOW);
        boolean added = false;
        for (String name : VpnCore.apps(options)) {
            if (name.equals(self)) continue;
            try {
                if (allow) builder.addAllowedApplication(name);
                else builder.addDisallowedApplication(name);
                added = true;
            } catch (PackageManager.NameNotFoundException e) {
                Log.i(TAG, "per-app routing skips missing package " + name);
            }
        }
        if (allow && added) {
            try {
                builder.addAllowedApplication(self);
            } catch (PackageManager.NameNotFoundException e) {
                throw new IllegalStateException("VPN package disappeared", e);
            }
        } else if (allow) {
            Log.w(TAG, "per-app allow list has no installed apps; routing every app");
        }
    }

    /** A UI status probe holds the name for an instant at most, so a few retries get it. */
    private void bindAliveSocket() throws IOException, InterruptedException {
        for (int attempt = 0; attempt < 20; attempt++) {
            LocalSocket socket = new LocalSocket(LocalSocket.SOCKET_DGRAM);
            try {
                socket.bind(new LocalSocketAddress(VpnCore.ALIVE_SOCKET,
                        LocalSocketAddress.Namespace.ABSTRACT));
                synchronized (lock) {
                    if (activeWorker()) {
                        aliveSocket = socket;
                        return;
                    }
                }
            } catch (IOException ignored) {
            }
            socket.close();
            if (!activeWorker()) return;
            Thread.sleep(50);
        }
        throw new IOException("VPN service status socket busy");
    }

    /** Starts the launcher, which execs the kernel once it has the TUN on fd 3. */
    private Process launch(VpnCore.ControllerInfo controller) throws IOException, InterruptedException {
        if (!activeWorker()) throw new InterruptedException();
        VpnCore.writePanel(this, controller);
        // The bridge is already a foreground service; update it after every core restart.
        main.post(() -> {
            if (!stopping && BridgeService.isServiceRunning()) startBridge();
        });
        String socket = "com.calimoe.calibox.vpn-exec." + UUID.randomUUID();
        List<String> command = new ArrayList<>();
        command.add(VpnCore.launcher(this).getAbsolutePath());
        command.add(socket);
        command.add(VpnCore.kernel(this).getAbsolutePath());
        command.add("-d");
        command.add(VpnCore.workDir(this).getAbsolutePath());
        command.add("-f");
        command.add(VpnCore.launchConfig(this).getAbsolutePath());
        if (controller.address == null) {
            command.add("-ext-ctl");
            command.add(VpnCore.DEFAULT_CONTROLLER);
        }
        File log = VpnCore.log(this);
        ProcessBuilder builder = new ProcessBuilder(command).directory(VpnCore.workDir(this))
                .redirectErrorStream(true).redirectOutput(log);
        synchronized (lock) {
            if (!activeWorker() || protector == null) throw new InterruptedException();
            builder.environment().put("MIHOMOD_PROTECT_SOCKET", protector.name);
        }
        Process process = builder.start();
        synchronized (lock) {
            if (!activeWorker()) {
                process.destroyForcibly();
                process.waitFor();
                throw new InterruptedException();
            }
            kernel = process;
            // Requested while the runtime was being prepared: it may predate the change.
            if (restartRequested) terminate(process, 0);
        }
        handOverTun(process, socket);
        return process;
    }

    private void handOverTun(Process process, String name) throws IOException, InterruptedException {
        ParcelFileDescriptor descriptor;
        synchronized (lock) {
            if (tun == null) throw new IOException(getString(R.string.vpn_permission_denied));
            descriptor = ParcelFileDescriptor.dup(tun.getFileDescriptor());
        }
        try (ParcelFileDescriptor copy = descriptor) {
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (true) {
                try (LocalSocket socket = new LocalSocket()) {
                    socket.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
                    Credentials peer = socket.getPeerCredentials();
                    if (peer.getUid() != android.os.Process.myUid() || peer.getPid() <= 0)
                        throw new IOException("Invalid VPN launcher peer");
                    synchronized (lock) {
                        if (!activeWorker()) throw new InterruptedException();
                        // The launcher execs the kernel without changing PID.
                        kernelPid = peer.getPid();
                    }
                    socket.setFileDescriptorsForSend(new FileDescriptor[]{copy.getFileDescriptor()});
                    socket.getOutputStream().write(1);
                    return;
                } catch (IOException e) {
                    // The launcher has not bound its socket yet.
                    if (!process.isAlive() || SystemClock.elapsedRealtime() > deadline || !activeWorker())
                        throw new IOException(getString(R.string.vpn_kernel_exited,
                                VpnCore.tail(readLog(), 4)), e);
                    Thread.sleep(50);
                }
            }
        }
    }

    /** The controller may open before the core starts its TUN listener. */
    private boolean waitForApi(Process process, VpnCore.ControllerInfo controller)
            throws IOException, InterruptedException {
        try {
            return CoreReadiness.await(process, () -> {
                MihomoApi.Response response = MihomoApi.request(controller.port,
                        controller.secret, "/configs", "GET", "");
                if (response.code != 200 || response.json == null) return false;
                JSONObject activeTun = response.json.optJSONObject("tun");
                return activeTun != null && activeTun.optBoolean("enable")
                        && activeTun.optInt("file-descriptor") == VpnCore.TUN_FD;
            },
                    () -> activeWorker() && !restartPending(), CORE_READY_TIMEOUT_MS);
        } catch (TimeoutException e) {
            String details = VpnCore.tail(readLog(), 4);
            String message = getString(R.string.vpn_api_timeout);
            throw new IOException(details.isEmpty() ? message : message + "\n" + details, e);
        }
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

    /** Finishes on the main thread, after the child exits or Android destroys the service. */
    private void shutdown(boolean keepService) {
        Process process;
        int pid;
        ParcelFileDescriptor descriptor;
        LocalSocket alive;
        Thread worker;
        SocketProtector protection;
        synchronized (lock) {
            if (stopping && supervisor == null && tun == null && kernel == null) return;
            stopping = true;
            VpnCore.clearReady(this);
            process = kernel;
            pid = kernelPid;
            descriptor = tun;
            alive = aliveSocket;
            worker = supervisor;
            protection = protector;
            kernel = null;
            kernelPid = 0;
            tun = null;
            aliveSocket = null;
            supervisor = null;
            protector = null;
            restartRequested = false;
            startAfterStop = false;
            if (instance == this) instance = null;
        }
        if (!keepService && worker != null) {
            stopService(new Intent(this, BridgeService.class));
            TunTileService.publishUnavailable();
        }
        if (protection != null) {
            try { protection.close(); } catch (IOException ignored) {}
        }
        if (process != null) {
            // SIGTERM lets the kernel save its cache; the supervisor sees it exit and returns.
            // Not waited for here, since this may be the main thread.
            terminate(process, pid);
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
        ServiceWidget.refresh(this);
        if (!keepService) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private static void closeQuietly(ParcelFileDescriptor descriptor) {
        if (descriptor == null) return;
        try {
            descriptor.close();
        } catch (IOException ignored) {
        }
    }

    private static void terminate(Process process, int pid) {
        if (!process.isAlive()) return;
        process.destroy();
        new Thread(() -> {
            try {
                if (process.waitFor(3, TimeUnit.SECONDS)) return;
            } catch (InterruptedException ignored) {
            }
            forceKill(process, pid);
        }, "mihomo-vpn-kill").start();
    }

    private static void forceKill(Process process, int pid) {
        if (!process.isAlive()) return;
        if (pid == 0) {
            process.destroyForcibly();
            return;
        }
        // Android's UNIXProcess can implement destroyForcibly() as another SIGTERM.
        try {
            Os.kill(pid, OsConstants.SIGKILL);
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.ESRCH) Log.w(TAG, "Unable to kill VPN core", e);
        }
    }
}
