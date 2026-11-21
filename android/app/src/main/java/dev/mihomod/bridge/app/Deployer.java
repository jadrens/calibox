package dev.mihomod.bridge.app;

import android.content.Context;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.mihomod.bridge.AtomicFiles;
import dev.mihomod.bridge.Lang;
import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;

/**
 * Releases the daemon and kernel bundled in assets/payload into /data/adb/mihomo and drives
 * start.sh / stop.sh through root.
 */
final class Deployer {
    static final String DIR = "/data/adb/mihomo";
    /** Where the profile lived before both modes shared {@link VpnCore#PROFILE_PATH}. */
    static final String LEGACY_PROFILE = DIR + "/clash_profile.yaml";
    private static final String PREVIOUS_APP_PROFILE =
            "/data/user_de/0/dev.mihomod.bridge/files/clash_profile.yaml";
    private static final String CONFIG_FILE = DIR + "/config.json";
    static final String BOOT_SCRIPT = "/data/adb/service.d/mihomod.sh";
    private static final String PAYLOAD = "payload";

    interface Log {
        void line(String text);
    }

    static final class PayloadFile {
        final String name;
        final String target;
        final String mode;
        final boolean overwrite;
        final String sha256;
        final long size;
        /** Shipped as this native library rather than an asset; empty for assets. */
        final String lib;

        PayloadFile(JSONObject value) throws JSONException {
            name = value.getString("name");
            target = value.getString("target");
            mode = value.optString("mode", "644");
            overwrite = value.optBoolean("overwrite", true);
            sha256 = value.optString("sha256", "");
            size = value.optLong("size", -1);
            lib = value.optString("lib", "");
        }
    }

    static final class Status {
        /** VPN mode: the app runs the kernel itself and the root fields stay unset. */
        boolean vpn;
        /** VPN mode: the APK carries the kernel and its launcher. */
        boolean kernelBundled;
        /** VPN mode: why it last stopped on its own, "" otherwise. */
        String vpnError = "";
        boolean root;
        boolean directory;
        boolean enabled;
        boolean profile;
        boolean config;
        /** The old /data/adb profile is there, or config.json still points mihomod at it. */
        boolean legacyProfile;
        boolean legacyConfig;
        boolean previousAppProfile;
        boolean previousAppConfig;
        boolean bootScript;
        boolean daemonRunning;
        boolean mihomoRunning;
        int mihomoPid;
        String kernelVersion = "";
        /**
         * Installed sha256 per replaceable payload target, "present" for files that are only
         * written when missing, empty when the file does not exist.
         */
        final Map<String, String> installed = new HashMap<>();

        boolean daemonInstalled() { return !installed.getOrDefault("mihomod", "").isEmpty(); }

        boolean kernelInstalled() {
            return !installed.getOrDefault("work-dir/mihomo", "").isEmpty();
        }
    }

    private static volatile String bundledVersion;

    private Deployer() {}

    static void syncSelections(Context context, boolean toVpn) throws IOException {
        if (VpnCore.running()) throw new IOException(context.getString(R.string.mode_stop_first));
        // VPN mode is available even on devices where the app cannot obtain root.
        if (!Root.available()) return;
        File workDir = VpnCore.workDir(context);
        File vpnCache = new File(workDir, "cache.db");
        if (toVpn) {
            // The app creates the file so it has the app UID and SELinux label.
            if (!workDir.isDirectory() && !workDir.mkdirs() && !workDir.isDirectory())
                throw new IOException(context.getString(R.string.err_stage_dir));
            vpnCache.createNewFile();
        }
        String daemon = Root.quote(DIR + "/mihomod");
        Root.Result result = Root.run("if [ -x " + daemon + " ] && " + daemon
                + " --status >/dev/null 2>&1; then exit 42; fi\n"
                + "cd " + Root.quote(DIR) + " 2>/dev/null || cd /\n"
                + "MIHOMOD_SYNC_SELECTIONS=" + Root.quote(DIR + "/config.json")
                + " MIHOMOD_VPN_CACHE=" + Root.quote(vpnCache.getAbsolutePath())
                + " MIHOMOD_SYNC_TO_VPN=" + (toVpn ? "1" : "0") + " "
                + Root.quote(VpnCore.kernel(context).getAbsolutePath()) + " -v", 15);
        if (result.code == 42) throw new IOException(context.getString(R.string.mode_stop_first));
        String output = result.output.trim();
        if (!result.ok() || !output.equals("mihomod-selections-ok"))
            throw new IOException(context.getString(R.string.err_sync_selections, output));
    }

    /**
     * Status for whichever mode is chosen. The first time, the mode follows whether root is
     * available, so a device without root lands in VPN mode without having to find the switch.
     */
    static Status currentStatus(Context context) {
        Boolean vpn = VpnCore.mode(context);
        if (vpn == null) {
            vpn = !Root.available();
            try {
                VpnCore.setMode(context, vpn);
            } catch (IOException ignored) {
            }
            // Left by an earlier mihomod run; whichever mode starts next writes its own.
            //noinspection ResultOfMethodCallIgnored
            new File(context.getFilesDir(), "panel.json").delete();
        }
        if (vpn) return vpnStatus(context);
        Status status = status(context);
        if (status.root && (status.legacyConfig || status.legacyProfile && !status.profile)) {
            try {
                migrateProfile(context, status);
            } catch (IOException ignored) {
                // Retried with the next status; mihomod keeps running its old profile meanwhile.
            }
            status = status(context);
        }
        return status;
    }

    /**
     * One-off move from /data/adb/mihomo/clash_profile.yaml to the shared profile: copies it
     * unless the app already has one, points config.json at the new path and restarts a
     * running daemon so it reads from there. The old file stays behind untouched.
     */
    private static void migrateProfile(Context context, Status status) throws IOException {
        File profile = VpnCore.profile(context);
        if (!profile.isFile() && status.legacyProfile) copyRootProfile(context, LEGACY_PROFILE);
        if (status.legacyConfig && profile.isFile()) {
            Root.Result result = Root.run(replaceProfilePath(LEGACY_PROFILE), 15);
            if (!result.ok()) throw new IOException(result.output.trim());
            if (status.daemonRunning) restart();
        }
    }

    private static void copyRootProfile(Context context, String source) throws IOException {
        File profile = VpnCore.profile(context);
        File staged = AtomicFiles.stage(profile);
        try {
            // Streamed rather than through Root.run, whose output is capped at 1 MB. The app
            // writes the copy itself so it carries the app's own owner and SELinux label.
            Process process = new ProcessBuilder("su", "-c", "cat " + Root.quote(source)).start();
            try (InputStream input = process.getInputStream();
                 FileOutputStream output = new FileOutputStream(staged)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.getFD().sync();
            }
            try {
                if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    throw new IOException(context.getString(R.string.err_root_timeout));
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException(context.getString(R.string.err_root_interrupted), e);
            }
            if (process.exitValue() != 0 || staged.length() == 0)
                throw new IOException(context.getString(R.string.err_profile_write, source));
            if (!profile.exists()) AtomicFiles.replace(staged, profile);
        } finally {
            staged.delete();
        }
    }

    private static String replaceProfilePath(String oldPath) {
        String config = Root.quote(CONFIG_FILE);
        String edited = Root.quote(CONFIG_FILE + ".new");
        String edit = "s#\"" + oldPath.replace(".", "\\.") + "\"#\"" + VpnCore.PROFILE_PATH + "\"#";
        return "(set -e; umask 077; sed " + Root.quote(edit) + " " + config + " > " + edited
                + "; chmod 600 " + edited + "; mv -f " + edited + " " + config + ")\n";
    }

    static Status vpnStatus(Context context) {
        Status status = new Status();
        status.vpn = true;
        status.kernelBundled = VpnCore.kernel(context).isFile()
                && new File(context.getApplicationInfo().nativeLibraryDir, "libvpnexec.so").isFile();
        status.profile = VpnCore.profile(context).isFile();
        status.daemonRunning = VpnCore.running();
        status.mihomoRunning = status.daemonRunning && VpnCore.ready(context);
        if (!status.daemonRunning) status.vpnError = VpnCore.lastError(context);
        String version = bundledVersion;
        if (version == null && status.kernelBundled) {
            version = VpnCore.version(context);
            if (!version.isEmpty()) bundledVersion = version;
        }
        status.kernelVersion = version == null ? "" : version;
        return status;
    }

    static List<PayloadFile> payload(Context context) {
        List<PayloadFile> files = new ArrayList<>();
        try (InputStream input = context.getAssets().open(PAYLOAD + "/manifest.json")) {
            JSONArray list = new JSONObject(readAll(input, 65536)).getJSONArray("files");
            for (int i = 0; i < list.length(); i++) files.add(new PayloadFile(list.getJSONObject(i)));
        } catch (IOException | JSONException ignored) {
        }
        return files;
    }

    static Status status(Context context) {
        Status status = new Status();
        status.profile = VpnCore.profile(context).isFile();
        status.root = Root.available();
        if (!status.root) return status;
        String script = "D=" + DIR + "\n"
                + "v() { printf '%s=%s\\n' \"$1\" \"$2\"; }\n"
                + "f() { [ -e \"$2\" ] && v \"$1\" 1 || v \"$1\" 0; }\n"
                + "f dir $D\nf enabled $D/.enabled\nf legacy " + LEGACY_PROFILE + "\n"
                + "grep -qF '\"" + LEGACY_PROFILE + "\"' $D/config.json 2>/dev/null"
                + " && v legacycfg 1 || v legacycfg 0\n"
                + "f previousprofile " + Root.quote(PREVIOUS_APP_PROFILE) + "\n"
                + "grep -qF " + Root.quote("\"" + PREVIOUS_APP_PROFILE + "\"") + " $D/config.json 2>/dev/null"
                + " && v previouscfg 1 || v previouscfg 0\n"
                + "f config $D/config.json\nf boot " + BOOT_SCRIPT + "\n"
                + "for n in mihomod profile-helper start.sh stop.sh work-dir/mihomo; do\n"
                + "  if [ -f \"$D/$n\" ]; then v \"sha:$n\" \"$(sha256sum \"$D/$n\" | cut -d' ' -f1)\";"
                + " else v \"sha:$n\" ''; fi\n"
                + "done\n"
                + "for n in config.json work-dir/GeoIP.dat work-dir/GeoSite.dat; do\n"
                + "  [ -e \"$D/$n\" ] && v \"sha:$n\" present || v \"sha:$n\" ''\n"
                + "done\n"
                + "[ -x $D/work-dir/mihomo ] && v kernel \"$($D/work-dir/mihomo -v 2>/dev/null | head -n 1)\"\n"
                + "[ -x $D/mihomod ] && v daemon \"$($D/mihomod --status 2>/dev/null | head -n 1)\"\n"
                + "exit 0\n";
        try {
            Root.Result result = Root.run(script, 30);
            for (String line : result.output.split("\n")) {
                int equals = line.indexOf('=');
                if (equals < 0) continue;
                String key = line.substring(0, equals);
                String value = line.substring(equals + 1).trim();
                boolean flag = value.equals("1");
                if (key.startsWith("sha:")) status.installed.put(key.substring(4), value);
                else if (key.equals("dir")) status.directory = flag;
                else if (key.equals("enabled")) status.enabled = flag;
                else if (key.equals("legacy")) status.legacyProfile = flag;
                else if (key.equals("legacycfg")) status.legacyConfig = flag;
                else if (key.equals("previousprofile")) status.previousAppProfile = flag;
                else if (key.equals("previouscfg")) status.previousAppConfig = flag;
                else if (key.equals("config")) status.config = flag;
                else if (key.equals("boot")) status.bootScript = flag;
                else if (key.equals("kernel")) status.kernelVersion = value;
                else if (key.equals("daemon")) readDaemonStatus(status, value);
            }
        } catch (IOException ignored) {
        }
        return status;
    }

    private static void readDaemonStatus(Status status, String value) {
        try {
            JSONObject daemon = new JSONObject(value);
            status.daemonRunning = daemon.optBoolean("running");
            status.mihomoRunning = daemon.optBoolean("mihomo_running");
            status.mihomoPid = daemon.optInt("mihomo_pid");
        } catch (JSONException ignored) {
        }
    }

    /** The widget only needs the daemon's status and the files needed to start it. */
    static ServiceWidget.State widgetRootState(Context context) {
        try {
            Root.Result result = Root.run("D=" + DIR + "\n"
                    + "[ \"$(id -u)\" = 0 ] && [ -x \"$D/mihomod\" ] || exit 1\n"
                    + "\"$D/mihomod\" --status 2>/dev/null || :\n"
                    + "if [ -x \"$D/start.sh\" ] && [ -x \"$D/stop.sh\" ]; then echo installed; fi", 3);
            if (result.ok()) {
                Status status = new Status();
                boolean installed = false;
                for (String line : result.output.split("\n")) {
                    if (line.startsWith("{")) readDaemonStatus(status, line);
                    else if (line.equals("installed")) installed = true;
                }
                if (status.daemonRunning)
                    return status.mihomoRunning ? ServiceWidget.State.ON : ServiceWidget.State.STARTING;
                if (installed && VpnCore.profile(context).isFile()) return ServiceWidget.State.OFF;
            }
        } catch (IOException ignored) {
        }
        return ServiceWidget.State.SETUP;
    }

    /** Short "Mihomo Meta v1.19.x" from the first line of `mihomo -v`. */
    static String shortKernelVersion(String version) {
        String[] words = version.split("\\s+");
        for (String word : words) {
            if (word.matches("v?\\d+\\.\\d+\\.\\d+.*") || word.startsWith("alpha-")) return word;
        }
        return version;
    }

    static void install(Context context, Status before, Log log) throws IOException {
        List<PayloadFile> files = payload(context);
        if (files.isEmpty()) throw new IOException(context.getString(R.string.err_no_payload));
        if (before.previousAppProfile && !VpnCore.profile(context).isFile())
            copyRootProfile(context, PREVIOUS_APP_PROFILE);
        File stage = new File(context.getCacheDir(), PAYLOAD);
        deleteTree(stage);
        if (!stage.mkdirs()) throw new IOException(context.getString(R.string.err_stage_dir));
        try {
            AssetManager assets = context.getAssets();
            StringBuilder script = new StringBuilder()
                    .append("set -e\nD=").append(DIR).append("\nS=")
                    .append(Root.quote(stage.getAbsolutePath())).append('\n')
                    .append("WROTE=").append(Root.quote(context.getString(R.string.install_wrote)))
                    .append("\nKEPT=").append(Root.quote(context.getString(R.string.install_kept)))
                    .append("\nmkdir -p $D/work-dir\n")
                    .append("put() { cp -f \"$S/$1\" \"$D/$2.new\"; chmod \"$3\" \"$D/$2.new\";"
                            + " mv -f \"$D/$2.new\" \"$D/$2\"; echo \"$WROTE $2\"; }\n")
                    .append("keep() { if [ -e \"$D/$2\" ]; then echo \"$KEPT $2\";"
                            + " else put \"$@\"; fi; }\n");
            boolean changesRunning = false;
            for (PayloadFile file : files) {
                String current = before.installed.get(file.target);
                boolean exists = current != null && !current.isEmpty();
                if (exists && current.equals(file.sha256)) {
                    log.line(context.getString(R.string.install_up_to_date, file.target));
                    continue;
                }
                if (!file.overwrite && exists) {
                    log.line(context.getString(R.string.install_keep, file.target));
                    continue;
                }
                log.line(context.getString(R.string.install_extract, file.target, Ui.bytes(file.size)));
                String digest;
                try (InputStream input = file.lib.isEmpty()
                        ? assets.open(PAYLOAD + "/" + file.name)
                        : new FileInputStream(new File(
                                context.getApplicationInfo().nativeLibraryDir, file.lib))) {
                    digest = copy(input, new File(stage, file.name));
                }
                if (!file.sha256.isEmpty() && !digest.equals(file.sha256))
                    throw new IOException(context.getString(R.string.err_checksum, file.name));
                script.append(file.overwrite ? "put " : "keep ")
                        .append(Root.quote(file.name)).append(' ')
                        .append(Root.quote(file.target)).append(' ')
                        .append(Root.quote(file.mode)).append('\n');
                if (file.target.equals("mihomod") || file.target.equals("work-dir/mihomo"))
                    changesRunning = true;
            }
            if (before.previousAppConfig) script.append(replaceProfilePath(PREVIOUS_APP_PROFILE));
            script.append("exit 0\n");
            log.line(context.getString(R.string.install_writing, DIR));
            Root.Result result = Root.run(script.toString(), 120);
            for (String line : result.output.split("\n"))
                if (!line.trim().isEmpty()) log.line(line.trim());
            if (!result.ok()) throw new IOException(context.getString(R.string.err_write, result.code));
            if ((changesRunning || before.previousAppConfig) && before.daemonRunning) {
                log.line(context.getString(R.string.install_restarting));
                restart();
            }
            log.line(context.getString(R.string.install_done));
            ServiceWidget.refresh(context);
        } finally {
            deleteTree(stage);
        }
    }

    static void start() throws IOException {
        Root.Result result = Root.run("sh " + DIR + "/start.sh", 20);
        if (!result.ok()) throw new IOException(result.output.trim().isEmpty()
                ? Lang.text(R.string.err_start, result.code) : result.output.trim());
    }

    /**
     * stop.sh waits five seconds and an older daemon force-stops this whole package, so stopping
     * runs detached from this process and the caller polls the status afterwards.
     */
    static void stop() throws IOException { detached("sh " + DIR + "/stop.sh"); }

    static void restart() throws IOException {
        detached("sh " + DIR + "/stop.sh; sh " + DIR + "/start.sh");
    }

    private static void detached(String command) throws IOException {
        Root.Result result = Root.run("setsid sh -c " + Root.quote(command)
                + " </dev/null >/dev/null 2>&1 &", 15);
        if (!result.ok()) throw new IOException(Lang.text(R.string.err_exec, result.output.trim()));
    }

    static void setBootScript(boolean enabled) throws IOException {
        String script = enabled
                ? "mkdir -p /data/adb/service.d\ncat > " + BOOT_SCRIPT + ".new <<'EOF'\n"
                        + "#!/system/bin/sh\n"
                        + "# Installed by the Mihomo app: start mihomod after boot if it was left enabled.\n"
                        + "until [ \"$(getprop sys.boot_completed)\" = 1 ]; do sleep 2; done\n"
                        + "[ -f " + DIR + "/.enabled ] && sh " + DIR + "/start.sh\n"
                        + "EOF\nchmod 755 " + BOOT_SCRIPT + ".new\nmv -f " + BOOT_SCRIPT + ".new "
                        + BOOT_SCRIPT + "\n"
                : "rm -f " + BOOT_SCRIPT + "\n";
        Root.Result result = Root.run(script, 15);
        if (!result.ok()) throw new IOException(result.output.trim());
    }

    /** The URL an existing update.sh downloads with curl, or "" when there is none. */
    static String legacySubscription() {
        try {
            Root.Result result = Root.run("cat " + DIR + "/update.sh 2>/dev/null; exit 0", 10);
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("https?://[^\\s'\"]+").matcher(result.output);
            return matcher.find() ? matcher.group() : "";
        } catch (IOException e) {
            return "";
        }
    }

    private static String copy(InputStream input, File target) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (OutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b));
        return hex.toString();
    }

    private static String readAll(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (bytes.size() + count > limit) throw new IOException(Lang.text(R.string.err_file_large));
            bytes.write(buffer, 0, count);
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
