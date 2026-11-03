package dev.mihomod.bridge;

import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The profile both modes share, and VPN mode for devices without root: the app runs the bundled
 * kernel itself under {@link VpnCoreService} instead of mihomod running it from /data/adb. The
 * kernel is executed from the native library directory, the only place Android lets an app
 * execute files from.
 *
 * Files live in device-protected storage: it is readable before the first unlock after a
 * reboot, when mihomod's boot start or an always-on VPN may already need the profile.
 */
public final class VpnCore {
    /** The descriptor the launcher puts the TUN on; the generated profile points mihomo at it. */
    static final int TUN_FD = 3;
    static final int MTU = 9000;
    static final String TUN_ADDRESS4 = "172.19.0.1";
    static final String TUN_ADDRESS6 = "fdfe:dcba:9876::1";
    static final String TUN_DNS = "172.19.0.2";
    /** Held by VpnCoreService while it runs, like the bridge's alive socket for mihomod. */
    static final String ALIVE_SOCKET = "dev.mihomod.bridge.7f3c91.vpn";
    static final String DEFAULT_CONTROLLER = "127.0.0.1:9090";

    // Things the kernel cannot do as an app: own the TUN and its routes, mark or bind sockets
    // to an interface, or read other apps' sockets. VpnService covers the first two, and the
    // app's own traffic already bypasses the VPN.
    private static final Set<String> REPLACED_KEYS = new HashSet<>(Arrays.asList(
            "tun", "find-process-mode", "routing-mark", "interface-name"));

    private VpnCore() {}

    /** The controller address and secret of a profile. */
    public static final class ControllerInfo {
        /** As written in the profile; null when the profile has none. */
        public final String address;
        public final int port;
        public final String secret;

        ControllerInfo(String address, int port, String secret) {
            this.address = address;
            this.port = port;
            this.secret = secret;
        }
    }

    /**
     * The one profile, for both modes: the app reads and replaces it without root, and mihomod
     * (as root) runs it from here. config.json's default "profile" points at this path.
     */
    public static final String PROFILE_PATH =
            "/data/user_de/0/dev.mihomod.bridge/files/clash_profile.yaml";

    static File storage(Context context) {
        return context.createDeviceProtectedStorageContext().getFilesDir();
    }

    public static File profile(Context context) { return new File(storage(context), "clash_profile.yaml"); }

    /** VPN mode's generated config, GEO data, log and state. */
    public static File dir(Context context) { return new File(storage(context), "vpn"); }

    public static File workDir(Context context) { return new File(dir(context), "work-dir"); }

    /** Kernel output, for when it exits before its API comes up. */
    public static File log(Context context) { return new File(dir(context), "mihomo.log"); }

    static File runtime(Context context) { return new File(dir(context), "config.yaml"); }

    private static File errorFile(Context context) { return new File(dir(context), "last_error"); }

    /** Why VPN mode last stopped by itself, "" when it did not. */
    public static String lastError(Context context) {
        try {
            return read(errorFile(context), 16384).trim();
        } catch (IOException e) {
            return "";
        }
    }

    static void setLastError(Context context, String message) {
        File file = errorFile(context);
        try {
            if (message == null || message.isEmpty()) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            } else {
                write(file, message);
            }
        } catch (IOException ignored) {
        }
    }

    public static File kernel(Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libmihomo.so");
    }

    static File launcher(Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libvpnexec.so");
    }

    // ----- Run mode ----------------------------------------------------------------------------

    private static File modeFile(Context context) { return new File(context.getFilesDir(), "run_mode"); }

    /**
     * TRUE for VPN mode, FALSE for the root daemon, null before either was chosen. A file
     * rather than SharedPreferences, because the :bridge process reads it too.
     */
    public static Boolean mode(Context context) {
        try {
            String value = read(modeFile(context), 64).trim();
            if (value.equals("vpn")) return Boolean.TRUE;
            if (value.equals("root")) return Boolean.FALSE;
        } catch (IOException ignored) {
        }
        return null;
    }

    public static boolean vpnMode(Context context) { return Boolean.TRUE.equals(mode(context)); }

    public static void setMode(Context context, boolean vpn) throws IOException {
        write(modeFile(context), vpn ? "vpn\n" : "root\n");
    }

    /** VpnCoreService holds its socket whenever it runs, in whichever process asks. */
    public static boolean running() {
        LocalSocket probe = new LocalSocket(LocalSocket.SOCKET_DGRAM);
        try {
            probe.bind(new LocalSocketAddress(ALIVE_SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
            return false;
        } catch (IOException e) {
            return true;
        } finally {
            try {
                probe.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ----- Kernel ------------------------------------------------------------------------------

    /** First line of `mihomo -v`, or "" when the kernel is not bundled or does not run. */
    public static String version(Context context) {
        try {
            String output = exec(context, 10, kernel(context).getAbsolutePath(), "-v");
            int newline = output.indexOf('\n');
            return (newline < 0 ? output : output.substring(0, newline)).trim();
        } catch (IOException e) {
            return "";
        }
    }

    /** GEO databases from the payload, unless the kernel already has (possibly newer) ones. */
    public static void installGeoData(Context context) throws IOException {
        File work = workDir(context);
        if (!work.isDirectory() && !work.mkdirs())
            throw new IOException(Lang.text(R.string.err_stage_dir));
        for (String name : new String[]{"GeoIP.dat", "GeoSite.dat"}) {
            File target = new File(work, name);
            if (target.isFile()) continue;
            File staged = new File(work, name + ".new");
            try (InputStream input = context.getAssets().open("payload/" + name);
                 OutputStream output = new FileOutputStream(staged)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            } catch (IOException e) {
                //noinspection ResultOfMethodCallIgnored
                staged.delete();
                continue; // Not bundled: mihomo downloads it itself.
            }
            if (!staged.renameTo(target)) throw new IOException(Lang.text(R.string.err_stage_dir));
        }
    }

    /**
     * Checks a profile with the bundled kernel, the way the chosen mode runs it (VPN mode
     * rewrites its tun block), then makes it the profile, keeping a .bak. Returns test output.
     */
    public static String installProfile(Context context, InputStream source, boolean vpn)
            throws IOException {
        File dir = dir(context);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(Lang.text(R.string.err_stage_dir));
        installGeoData(context);
        File current = profile(context);
        File staged = new File(current.getPath() + ".new");
        File test = new File(dir, "config.test.yaml");
        try {
            try (OutputStream output = new FileOutputStream(staged)) {
                byte[] buffer = new byte[16384];
                long total = 0;
                int count;
                while ((count = source.read(buffer)) != -1) {
                    total += count;
                    if (total > 32L * 1024 * 1024)
                        throw new IOException(Lang.text(R.string.err_profile_large));
                    output.write(buffer, 0, count);
                }
            }
            if (staged.length() == 0) throw new IOException(Lang.text(R.string.err_profile_empty));
            String profile = read(staged, 32 * 1024 * 1024);
            write(test, vpn ? runtimeConfig(profile) : profile);
            String output;
            try {
                output = exec(context, 120, kernel(context).getAbsolutePath(), "-t",
                        "-d", workDir(context).getAbsolutePath(), "-f", test.getAbsolutePath());
            } catch (ExecException e) {
                throw new IOException(Lang.text(R.string.err_profile_test, tail(e.output, 8)), e);
            }
            if (current.isFile() && !current.renameTo(new File(current.getPath() + ".bak")))
                throw new IOException(Lang.text(R.string.err_profile_write, current.getPath()));
            if (!staged.renameTo(current))
                throw new IOException(Lang.text(R.string.err_profile_write, current.getPath()));
            if (vpn) writeRuntime(context);
            return tail(output, 8);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            staged.delete();
            //noinspection ResultOfMethodCallIgnored
            test.delete();
        }
    }

    /** Regenerates config.yaml from the VPN profile and returns the profile's controller. */
    static ControllerInfo writeRuntime(Context context) throws IOException {
        String profile = read(profile(context), 32 * 1024 * 1024);
        write(runtime(context), runtimeConfig(profile));
        return controller(profile);
    }

    /** What the bridge notification reads, as mihomod writes it in root mode. */
    static void writePanel(Context context, ControllerInfo controller) throws IOException {
        try {
            write(new File(context.getFilesDir(), "panel.json"), new JSONObject()
                    .put("base_url", "https://cdash.koi.ci")
                    .put("hostname", "127.0.0.1")
                    .put("port", controller.port)
                    .put("secret", controller.secret)
                    .put("refresh_interval_ms", 2000).toString());
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
    }

    // ----- Profile rewriting -------------------------------------------------------------------

    /**
     * The profile with its top-level tun block (and settings an app cannot use) replaced by one
     * that takes the TUN from VpnService. Line based, so comments and formatting survive; only
     * whole top-level keys are dropped. The block is identical on every run, which is what lets
     * a config reload keep the TUN: mihomo only recreates it when the tun settings change.
     */
    static String runtimeConfig(String profile) {
        StringBuilder out = new StringBuilder(profile.length() + 1024);
        boolean dropping = false;
        for (String raw : profile.split("\n", -1)) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            String key = topLevelKey(line);
            if (key != null) dropping = REPLACED_KEYS.contains(key);
            if (!dropping) out.append(line).append('\n');
        }
        return out.append("\n# Added by the Mihomo app for VPN mode: Android's VpnService owns the\n")
                .append("# TUN, its routes and DNS, and hands it to mihomo as file descriptor ")
                .append(TUN_FD).append(".\n")
                .append("tun:\n")
                .append("  enable: true\n")
                // Always gVisor: the system stack (and mixed, for TCP) answers through a kernel
                // socket owned by this app, and this app is excluded from its own VPN, so the
                // answers would leave through the real network instead of the TUN.
                .append("  stack: gvisor\n")
                .append("  file-descriptor: ").append(TUN_FD).append('\n')
                .append("  mtu: ").append(MTU).append('\n')
                .append("  inet4-address:\n    - ").append(TUN_ADDRESS4).append("/30\n")
                .append("  inet6-address:\n    - ").append(TUN_ADDRESS6).append("/126\n")
                .append("  auto-route: false\n")
                .append("  auto-redirect: false\n")
                .append("  auto-detect-interface: false\n")
                .append("  dns-hijack:\n    - any:53\n    - tcp://any:53\n")
                .append("find-process-mode: off\n")
                .toString();
    }

    /** The key of a top-level mapping entry, or null for anything indented, a list or a comment. */
    private static String topLevelKey(String line) {
        if (line.isEmpty()) return null;
        char first = line.charAt(0);
        if (Character.isWhitespace(first) || first == '#' || first == '-') return null;
        int colon = line.indexOf(':');
        if (colon <= 0) return null;
        String key = line.substring(0, colon).trim();
        if (key.length() >= 2 && (key.charAt(0) == '"' || key.charAt(0) == '\'')
                && key.charAt(key.length() - 1) == key.charAt(0))
            key = key.substring(1, key.length() - 1);
        return key;
    }

    /** external-controller and secret from a profile's top-level lines. */
    public static ControllerInfo controller(String profile) {
        String address = null;
        String secret = "";
        for (String line : profile.split("\n")) {
            String key = topLevelKey(line);
            if (key == null) continue;
            String value = yamlScalar(line.substring(line.indexOf(':') + 1));
            if (key.equals("external-controller")) address = value;
            else if (key.equals("secret")) secret = value;
        }
        int port = 9090;
        if (address != null && !address.isEmpty()) {
            int colon = address.lastIndexOf(':');
            try {
                if (colon >= 0) port = Integer.parseInt(address.substring(colon + 1));
            } catch (NumberFormatException ignored) {
            }
        }
        if (port < 1 || port > 65535) port = 9090;
        return new ControllerInfo(address == null || address.isEmpty() ? null : address, port, secret);
    }

    /** Enough YAML for a one-line scalar: quotes and trailing comments. */
    public static String yamlScalar(String raw) {
        String value = raw.trim();
        if (value.startsWith("\"")) {
            StringBuilder out = new StringBuilder();
            for (int i = 1; i < value.length(); i++) {
                char ch = value.charAt(i);
                if (ch == '\\' && i + 1 < value.length()) {
                    out.append(value.charAt(++i));
                } else if (ch == '"') {
                    break;
                } else {
                    out.append(ch);
                }
            }
            return out.toString();
        }
        if (value.startsWith("'")) {
            int end = value.indexOf('\'', 1);
            while (end >= 0 && end + 1 < value.length() && value.charAt(end + 1) == '\'')
                end = value.indexOf('\'', end + 2);
            return (end < 0 ? value.substring(1) : value.substring(1, end)).replace("''", "'");
        }
        int comment = value.indexOf(" #");
        if (comment >= 0) value = value.substring(0, comment);
        return value.trim().toLowerCase(Locale.ROOT).equals("null") ? "" : value.trim();
    }

    // ----- Files and processes -----------------------------------------------------------------

    static final class ExecException extends IOException {
        final String output;

        ExecException(String message, String output) {
            super(message);
            this.output = output;
        }
    }

    /** Runs a command with stderr merged; a non-zero exit throws with the output attached. */
    static String exec(Context context, int timeoutSeconds, String... command) throws IOException {
        Process process = new ProcessBuilder(command).directory(context.getCacheDir())
                .redirectErrorStream(true).start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream input = process.getInputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    synchronized (output) {
                        if (output.size() < 1024 * 1024) output.write(buffer, 0, count);
                    }
                }
            } catch (IOException ignored) {
            }
        }, "vpn-exec-output");
        reader.start();
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException(Lang.text(R.string.err_command_timeout));
            }
            reader.join(2000);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException(Lang.text(R.string.err_command_interrupted), e);
        }
        String text;
        synchronized (output) {
            text = new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
        if (process.exitValue() != 0)
            throw new ExecException("exit " + process.exitValue(), text);
        return text;
    }

    static String tail(String text, int lines) {
        String[] all = text.trim().split("\n");
        StringBuilder out = new StringBuilder();
        for (int i = Math.max(0, all.length - lines); i < all.length; i++) {
            if (out.length() > 0) out.append('\n');
            out.append(all[i]);
        }
        return out.toString();
    }

    static String read(File file, int limit) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > limit) throw new IOException(Lang.text(R.string.err_file_large));
                bytes.write(buffer, 0, count);
            }
            return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** Writes through a .new file and a rename, so readers never see half a file. */
    static void write(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
            throw new IOException(Lang.text(R.string.err_stage_dir));
        File staged = new File(file.getPath() + ".new");
        try (OutputStream output = new FileOutputStream(staged)) {
            output.write(text.getBytes(StandardCharsets.UTF_8));
        }
        if (!staged.renameTo(file)) throw new IOException(Lang.text(R.string.err_stage_dir));
    }
}
