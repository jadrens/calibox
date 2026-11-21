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
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import dev.mihomod.bridge.app.ServiceWidget;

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
    static final String ALIVE_SOCKET = "com.calimoe.calibox.7f3c91.vpn";
    static final String DEFAULT_CONTROLLER = "127.0.0.1:9090";
    private static final Object STATUS_PROBE_LOCK = new Object();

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
            "/data/user_de/0/com.calimoe.calibox/files/clash_profile.yaml";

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

    /** The supervisor's launch snapshot. UI validation can replace config.yaml concurrently. */
    static File launchConfig(Context context) { return new File(dir(context), "launch.yaml"); }

    private static File readyFile(Context context) { return new File(dir(context), "ready"); }

    public static boolean ready(Context context) { return readyFile(context).isFile(); }

    static void markReady(Context context) throws IOException {
        if (readyFile(context).createNewFile()) ServiceWidget.refresh(context);
    }

    static void clearReady(Context context) {
        if (readyFile(context).delete()) ServiceWidget.refresh(context);
    }

    public static File rootRuntime(Context context) {
        return new File(profile(context).getPath() + ".runtime.yaml");
    }

    /** Inline reloads work even when the root core's home is outside app storage. */
    public static String rootRuntimeContents(Context context) throws IOException {
        return read(rootRuntime(context), 32 * 1024 * 1024);
    }

    private static File optionsFile(Context context) {
        return new File(storage(context), "profile-options.json");
    }

    /** Readers fall back to defaults; a damaged file is left alone for the writers to report. */
    static JSONObject options(Context context) {
        try { return storedOptions(context); }
        catch (IOException e) {
            android.util.Log.w("MihomoVpn", "profile options unreadable", e);
            return new JSONObject();
        }
    }

    /**
     * The stored options, {} only when there are none yet. Writers use this, so an unreadable
     * file fails the change instead of being replaced by one holding a single key.
     */
    private static JSONObject storedOptions(Context context) throws IOException {
        File file = optionsFile(context);
        if (!file.exists()) return new JSONObject();
        // Per-app lists hold a package name per app; leave room for every installed one.
        try { return new JSONObject(read(file, 1024 * 1024)); }
        catch (org.json.JSONException e) { throw new IOException(e); }
    }

    public static boolean compatibilityDefaults(Context context) {
        return options(context).optBoolean("defaults", true);
    }

    public static String vpnStack(Context context) {
        String value = options(context).optString("vpn-stack", "gvisor");
        return value.equals("system") || value.equals("mixed") ? value : "gvisor";
    }

    /** Where GEO data is downloaded from: a preset name, "custom", or "profile" for no override. */
    public static String geoProvider(Context context) {
        return options(context).optString("geo-provider", "profile");
    }

    /** The geox-url entries that replace the profile's own; empty when none are set. */
    public static JSONObject geoX(Context context) {
        JSONObject stored = options(context).optJSONObject("geox-url");
        JSONObject result = new JSONObject();
        if (stored == null) return result;
        for (String key : new String[]{"geoip", "geosite", "mmdb", "asn"}) {
            String value = stored.optString(key, "").trim();
            if (value.isEmpty()) continue;
            try { result.put(key, value); }
            catch (org.json.JSONException ignored) {}
        }
        return result;
    }

    /** Per-app VPN routing: proxy every app. */
    public static final String APPS_ALL = "all";
    /** Per-app VPN routing: only the chosen apps (and this app, which the stack needs). */
    public static final String APPS_ALLOW = "allow";
    /** Per-app VPN routing: every app except the chosen ones. */
    public static final String APPS_BYPASS = "bypass";

    /** Which apps VpnService routes into the TUN; root mode uses tun include/exclude-package. */
    public static String appMode(Context context) {
        return appMode(options(context));
    }

    static String appMode(JSONObject options) {
        String value = options.optString("vpn-apps-mode", APPS_ALL);
        return value.equals(APPS_ALLOW) || value.equals(APPS_BYPASS) ? value : APPS_ALL;
    }

    /** The package names {@link #appMode} applies to. */
    public static java.util.Set<String> apps(Context context) {
        return apps(options(context));
    }

    static java.util.Set<String> apps(JSONObject options) {
        java.util.Set<String> apps = new java.util.TreeSet<>();
        org.json.JSONArray list = options.optJSONArray("vpn-apps");
        if (list == null) return apps;
        for (int i = 0; i < list.length(); i++) {
            String name = list.optString(i, "").trim();
            if (!name.isEmpty()) apps.add(name);
        }
        return apps;
    }

    public static synchronized void setApps(Context context, String mode, java.util.Collection<String> apps)
            throws IOException {
        JSONObject options = storedOptions(context);
        try {
            options.put("vpn-apps-mode", mode);
            options.put("vpn-apps", new org.json.JSONArray(new java.util.TreeSet<>(apps)));
        } catch (org.json.JSONException e) { throw new IOException(e); }
        write(optionsFile(context), options.toString());
    }

    public static synchronized void setProfileOption(Context context, String key, Object value) throws IOException {
        setProfileOptions(context, java.util.Collections.singletonMap(key, value));
    }

    /** Stores several options in one write; a null value removes the key. */
    public static synchronized void setProfileOptions(Context context, Map<String, Object> values)
            throws IOException {
        JSONObject options = storedOptions(context);
        try {
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                if (entry.getValue() == null) options.remove(entry.getKey());
                else options.put(entry.getKey(), entry.getValue());
            }
        } catch (org.json.JSONException e) { throw new IOException(e); }
        write(optionsFile(context), options.toString());
    }

    /** The stored value of an option, null when it is not set. */
    public static Object profileOption(Context context, String key) {
        return options(context).opt(key);
    }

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
        ServiceWidget.refresh(context);
    }

    /** VpnCoreService holds its socket whenever it runs, in whichever process asks. */
    public static boolean running() {
        synchronized (STATUS_PROBE_LOCK) {
            try (LocalSocket probe = new LocalSocket(LocalSocket.SOCKET_DGRAM)) {
                probe.bind(new LocalSocketAddress(ALIVE_SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
                return false;
            } catch (IOException e) {
                return true;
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
        if (!work.isDirectory() && !work.mkdirs() && !work.isDirectory())
            throw new IOException(Lang.text(R.string.err_stage_dir));
        for (String name : new String[]{"GeoIP.dat", "GeoSite.dat"}) {
            File target = new File(work, name);
            if (target.isFile()) continue;
            File staged = AtomicFiles.stage(target);
            try (InputStream input = context.getAssets().open("payload/" + name);
                 FileOutputStream output = new FileOutputStream(staged)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.getFD().sync();
            } catch (IOException e) {
                //noinspection ResultOfMethodCallIgnored
                staged.delete();
                continue; // Not bundled: mihomo downloads it itself.
            }
            try {
                AtomicFiles.replace(staged, target);
            } finally {
                staged.delete();
            }
        }
    }

    /**
     * Checks a profile with the bundled kernel, the way the chosen mode runs it (VPN mode
     * rewrites its tun block), then makes it the profile, keeping a .bak. Returns test output.
     */
    public static String installProfile(Context context, InputStream source, boolean vpn)
            throws IOException {
        return installProfile(context, source, vpn, profile(context), true);
    }

    /**
     * Checks a profile with the bundled kernel and saves it as {@code store}, keeping a backup.
     * With {@code activate} it also becomes the shared profile both modes run, and the runtime
     * copy is regenerated; otherwise only the saved copy changes.
     */
    public static synchronized String installProfile(Context context, InputStream source, boolean vpn,
            File store, boolean activate) throws IOException {
        File dir = dir(context);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(Lang.text(R.string.err_stage_dir));
        File storeDir = store.getParentFile();
        if (storeDir != null && !storeDir.isDirectory() && !storeDir.mkdirs())
            throw new IOException(Lang.text(R.string.err_stage_dir));
        installGeoData(context);
        File current = profile(context);
        File staged = AtomicFiles.stage(store);
        File test = AtomicFiles.stage(new File(dir, "config.test.yaml"));
        try {
            try (FileOutputStream output = new FileOutputStream(staged)) {
                byte[] buffer = new byte[16384];
                long total = 0;
                int count;
                while ((count = source.read(buffer)) != -1) {
                    total += count;
                    if (total > 32L * 1024 * 1024)
                        throw new IOException(Lang.text(R.string.err_profile_large));
                    output.write(buffer, 0, count);
                }
                output.getFD().sync();
            }
            if (staged.length() == 0) throw new IOException(Lang.text(R.string.err_profile_empty));
            prepareProfile(context, staged, test, vpn);
            String output;
            try {
                output = exec(context, 120, kernel(context).getAbsolutePath(), "-t",
                        "-d", workDir(context).getAbsolutePath(), "-f", test.getAbsolutePath());
            } catch (ExecException e) {
                throw new IOException(Lang.text(R.string.err_profile_test, tail(e.output, 8)), e);
            }
            AtomicFiles.replaceWithBackup(staged, store);
            if (activate && !store.equals(current)) {
                File shared = AtomicFiles.stage(current);
                try {
                    copyFile(store, shared);
                    AtomicFiles.replaceWithBackup(shared, current);
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    shared.delete();
                }
            }
            if (activate) {
                writeRuntime(context, vpn);
                ServiceWidget.refresh(context);
            }
            return tail(output, 8);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            staged.delete();
            //noinspection ResultOfMethodCallIgnored
            test.delete();
        }
    }

    /**
     * Puts a saved profile in use without running the full kernel check again: it was checked
     * when it was saved. It is still adapted for the current mode first, so a profile the
     * current settings can't run is refused before the shared one changes.
     */
    public static synchronized void useStoredProfile(Context context, File store, boolean vpn)
            throws IOException {
        File dir = dir(context);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(Lang.text(R.string.err_stage_dir));
        installGeoData(context);
        File test = AtomicFiles.stage(new File(dir, "config.test.yaml"));
        File current = profile(context);
        File shared = AtomicFiles.stage(current);
        try {
            prepareProfile(context, store, test, vpn);
            copyFile(store, shared);
            AtomicFiles.replaceWithBackup(shared, current);
            writeRuntime(context, vpn);
            ServiceWidget.refresh(context);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            test.delete();
            //noinspection ResultOfMethodCallIgnored
            shared.delete();
        }
    }

    private static void copyFile(File from, File to) throws IOException {
        try (java.io.InputStream input = new java.io.FileInputStream(from);
             FileOutputStream output = new FileOutputStream(to)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.getFD().sync();
        }
    }

    /** Regenerates config.yaml from the VPN profile and returns the profile's controller. */
    static ControllerInfo writeRuntime(Context context) throws IOException {
        return writeRuntime(context, true);
    }

    public static ControllerInfo writeRuntime(Context context, boolean vpn) throws IOException {
        File output = vpn ? runtime(context) : rootRuntime(context);
        prepareProfile(context, profile(context), output, vpn);
        return controller(read(output, 32 * 1024 * 1024));
    }

    static ControllerInfo writeLaunchConfig(Context context) throws IOException {
        File output = launchConfig(context);
        prepareProfile(context, profile(context), output, true);
        return controller(read(output, 32 * 1024 * 1024));
    }

    private static void prepareProfile(Context context, File input, File output, boolean vpn) throws IOException {
        File staged = AtomicFiles.stage(output);
        Map<String, String> env = new HashMap<>();
        env.put("MIHOMOD_PREPARE_INPUT", input.getAbsolutePath());
        env.put("MIHOMOD_PREPARE_OUTPUT", staged.getAbsolutePath());
        env.put("MIHOMOD_PREPARE_MODE", vpn ? "vpn" : "root");
        env.put("MIHOMOD_PREPARE_DEFAULTS", compatibilityDefaults(context) ? "1" : "0");
        env.put("MIHOMOD_PREPARE_STACK", vpnStack(context));
        JSONObject geox = geoX(context);
        if (geox.length() > 0) env.put("MIHOMOD_PREPARE_GEOX", geox.toString());
        try {
            try {
                exec(context, 30, env, kernel(context).getAbsolutePath(), "-v");
            } catch (ExecException e) {
                // The compiler explains what it rejected; a bare "exit 1" would hide that.
                throw new IOException(Lang.text(R.string.err_profile_test, tail(e.output, 8)), e);
            }
            if (staged.length() == 0) throw new IOException(Lang.text(R.string.vpn_bridge_required));
            AtomicFiles.replace(staged, output);
        } finally { staged.delete(); }
    }

    static boolean hasBridge(Context context) throws IOException {
        return exec(context, 10, Collections.singletonMap("MIHOMOD_CAPABILITIES", "1"),
                kernel(context).getAbsolutePath(), "-v").contains("mihomod-bridge-v1");
    }

    /** What the bridge notification reads, as mihomod writes it in root mode. */
    static void writePanel(Context context, ControllerInfo controller) throws IOException {
        try {
            write(new File(context.getFilesDir(), "panel.json"), new JSONObject()
                    .put("base_url", "https://metacubex.github.io/metacubexd")
                    .put("hostname", "127.0.0.1")
                    .put("port", controller.port)
                    .put("secret", controller.secret)
                    .put("refresh_interval_ms", 2000).toString());
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
    }

    // ----- Profile rewriting -------------------------------------------------------------------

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
        return exec(context, timeoutSeconds, Collections.emptyMap(), command);
    }

    private static String exec(Context context, int timeoutSeconds, Map<String, String> env,
            String... command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(context.getCacheDir()).redirectErrorStream(true);
        builder.environment().putAll(env);
        Process process = builder.start();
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
        AtomicFiles.write(file, text);
    }
}
