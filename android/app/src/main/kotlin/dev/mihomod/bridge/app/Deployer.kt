package dev.mihomod.bridge.app

import android.content.Context
import dev.mihomod.bridge.AtomicFiles
import dev.mihomod.bridge.Lang
import dev.mihomod.bridge.R
import dev.mihomod.bridge.VpnCore
import org.json.JSONException
import org.json.JSONObject
import java.io.*
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.*
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.concurrent.Volatile

/**
 * Releases the daemon and kernel bundled in assets/payload into /data/adb/mihomo and drives
 * start.sh / stop.sh through root.
 */
internal object Deployer {
    const val DIR: String = "/data/adb/mihomo"

    /** Where the profile lived before both modes shared [VpnCore.PROFILE_PATH].  */
    val LEGACY_PROFILE: String = DIR + "/clash_profile.yaml"
    private const val PREVIOUS_APP_PROFILE = "/data/user_de/0/dev.mihomod.bridge/files/clash_profile.yaml"
    private val CONFIG_FILE = DIR + "/config.json"
    const val BOOT_SCRIPT: String = "/data/adb/service.d/mihomod.sh"
    private const val PAYLOAD = "payload"

    @Volatile
    private var bundledVersion: String? = null

    /**
     * Stops a root daemon running outside root mode, e.g. left from an earlier root session: it
     * claims the same ports as the VPN core.
     */
    @Throws(IOException::class, InterruptedException::class)
    fun stopRootDaemon(context: Context) {
        if (!Root.available() || !status(context).daemonRunning) return
        // Waited for, not detached: stop.sh kills the :bridge process last, which would take a
        // VPN core started meanwhile down with it.
        val result = Root.run("sh " + DIR + "/stop.sh", 30)
        if (!result.ok()) throw IOException(result.output.trim { it <= ' ' })
        awaitStopped(context) { status(context).daemonRunning }
    }

    @Throws(IOException::class, InterruptedException::class)
    fun awaitStopped(context: Context, running: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15000
        while (running()) {
            if (System.currentTimeMillis() > deadline) throw IOException(context.getString(R.string.mode_stop_first))
            Thread.sleep(300)
        }
    }

    @Throws(IOException::class)
    fun syncSelections(context: Context, toVpn: Boolean) {
        if (VpnCore.running()) throw IOException(context.getString(R.string.mode_stop_first))
        // VPN mode is available even on devices where the app cannot obtain root.
        if (!Root.available()) return
        val workDir = VpnCore.workDir(context)
        val vpnCache = File(workDir, "cache.db")
        if (toVpn) {
            // The app creates the file so it has the app UID and SELinux label.
            if (!workDir.isDirectory() && !workDir.mkdirs() && !workDir.isDirectory()) throw IOException(
                context.getString(
                    R.string.err_stage_dir
                )
            )
            vpnCache.createNewFile()
        }
        val daemon = Root.quote(DIR + "/mihomod")
        val result = Root.run(
            ("if [ -x " + daemon + " ] && " + daemon
                    + " --status >/dev/null 2>&1; then exit 42; fi\n"
                    + "cd " + Root.quote(DIR) + " 2>/dev/null || cd /\n"
                    + "MIHOMOD_SYNC_SELECTIONS=" + Root.quote(DIR + "/config.json")
                    + " MIHOMOD_VPN_CACHE=" + Root.quote(vpnCache.getAbsolutePath())
                    + " MIHOMOD_SYNC_TO_VPN=" + (if (toVpn) "1" else "0") + " "
                    + Root.quote(VpnCore.kernel(context).getAbsolutePath()) + " -v"), 15
        )
        if (result.code == 42) throw IOException(context.getString(R.string.mode_stop_first))
        val output = result.output.trim { it <= ' ' }
        if (!result.ok() || output != "mihomod-selections-ok") throw IOException(
            context.getString(
                R.string.err_sync_selections,
                output
            )
        )
    }

    /**
     * Status for whichever mode is chosen. The first time, the mode follows whether root is
     * available, so a device without root lands in VPN mode without having to find the switch.
     */
    fun currentStatus(context: Context): Status {
        var vpn = VpnCore.mode(context)
        if (vpn == null) {
            vpn = !Root.available()
            try {
                VpnCore.setMode(context, vpn)
            } catch (ignored: IOException) {
            }
            // Left by an earlier mihomod run; whichever mode starts next writes its own.
            File(context.getFilesDir(), "panel.json").delete()
        }
        if (vpn) return vpnStatus(context)
        var status = status(context)
        if (status.root && (status.legacyConfig || status.legacyProfile && !status.profile)) {
            try {
                migrateProfile(context, status)
            } catch (ignored: IOException) {
                // Retried with the next status; mihomod keeps running its old profile meanwhile.
            }
            status = status(context)
        }
        return status
    }

    /**
     * One-off move from /data/adb/mihomo/clash_profile.yaml to the shared profile: copies it
     * unless the app already has one, points config.json at the new path and restarts a
     * running daemon so it reads from there. The old file stays behind untouched.
     */
    @Throws(IOException::class)
    private fun migrateProfile(context: Context, status: Status) {
        val profile = VpnCore.profile(context)
        if (!profile.isFile() && status.legacyProfile) copyRootProfile(context, LEGACY_PROFILE)
        if (status.legacyConfig && profile.isFile()) {
            val result = Root.run(replaceProfilePath(LEGACY_PROFILE), 15)
            if (!result.ok()) throw IOException(result.output.trim { it <= ' ' })
            if (status.daemonRunning) restart()
        }
    }

    @Throws(IOException::class)
    private fun copyRootProfile(context: Context, source: String) {
        val profile = VpnCore.profile(context)
        val staged = AtomicFiles.stage(profile)
        try {
            // Streamed rather than through Root.run, whose output is capped at 1 MB. The app
            // writes the copy itself so it carries the app's own owner and SELinux label.
            val process = ProcessBuilder("su", "-c", "cat " + Root.quote(source)).start()
            process.getInputStream().use { input ->
                FileOutputStream(staged).use { output ->
                    val buffer = ByteArray(65536)
                    var count: Int
                    while ((input.read(buffer).also { count = it }) != -1) output.write(buffer, 0, count)
                    output.getFD().sync()
                }
            }
            try {
                if (!process.waitFor(30, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    throw IOException(context.getString(R.string.err_root_timeout))
                }
            } catch (e: InterruptedException) {
                process.destroyForcibly()
                Thread.currentThread().interrupt()
                throw IOException(context.getString(R.string.err_root_interrupted), e)
            }
            if (process.exitValue() != 0 || staged.length() == 0L) throw IOException(
                context.getString(
                    R.string.err_profile_write,
                    source
                )
            )
            if (!profile.exists()) AtomicFiles.replace(staged, profile)
        } finally {
            staged.delete()
        }
    }

    private fun replaceProfilePath(oldPath: String): String {
        val config = Root.quote(CONFIG_FILE)
        val edited = Root.quote(CONFIG_FILE + ".new")
        val edit = "s#\"" + oldPath.replace(".", "\\.") + "\"#\"" + VpnCore.PROFILE_PATH + "\"#"
        return ("(set -e; umask 077; sed " + Root.quote(edit) + " " + config + " > " + edited
                + "; chmod 600 " + edited + "; mv -f " + edited + " " + config + ")\n")
    }

    fun vpnStatus(context: Context): Status {
        val status = Status()
        status.vpn = true
        status.kernelBundled = VpnCore.kernel(context).isFile()
                && File(context.getApplicationInfo().nativeLibraryDir, "libvpnexec.so").isFile()
        status.profile = VpnCore.profile(context).isFile()
        status.daemonRunning = VpnCore.running()
        status.mihomoRunning = status.daemonRunning && VpnCore.ready(context)
        status.vpnTun = VpnCore.tunActive(context)
        status.startedAtMillis = VpnCore.startedAtMillis(context)
        if (!status.daemonRunning) status.vpnError = VpnCore.lastError(context)
        var version = bundledVersion
        if (version == null && status.kernelBundled) {
            version = VpnCore.version(context)
            if (!version.isEmpty()) bundledVersion = version
        }
        status.kernelVersion = if (version == null) "" else version
        return status
    }

    fun payload(context: Context): MutableList<PayloadFile> {
        val files: MutableList<PayloadFile> = ArrayList<PayloadFile>()
        try {
            context.getAssets().open(PAYLOAD + "/manifest.json").use { input ->
                val list = JSONObject(readAll(input, 65536)).getJSONArray("files")
                for (i in 0..<list.length()) files.add(PayloadFile(list.getJSONObject(i)))
            }
        } catch (ignored: IOException) {
        } catch (ignored: JSONException) {
        }
        return files
    }

    fun status(context: Context): Status {
        val status = Status()
        status.profile = VpnCore.profile(context).isFile()
        status.root = Root.available()
        if (!status.root) return status
        val script = ("D=" + DIR + "\n"
                + "v() { printf '%s=%s\\n' \"$1\" \"$2\"; }\n"
                + "f() { [ -e \"$2\" ] && v \"$1\" 1 || v \"$1\" 0; }\n"
                + "f dir \$D\nf enabled \$D/.enabled\nf legacy " + LEGACY_PROFILE + "\n"
                + "grep -qF '\"" + LEGACY_PROFILE + "\"' \$D/config.json 2>/dev/null"
                + " && v legacycfg 1 || v legacycfg 0\n"
                + "f previousprofile " + Root.quote(PREVIOUS_APP_PROFILE) + "\n"
                + "grep -qF " + Root.quote("\"" + PREVIOUS_APP_PROFILE + "\"") + " \$D/config.json 2>/dev/null"
                + " && v previouscfg 1 || v previouscfg 0\n"
                + "f config \$D/config.json\nf boot " + BOOT_SCRIPT + "\n"
                + "for n in mihomod profile-helper start.sh stop.sh work-dir/mihomo; do\n"
                + "  if [ -f \"\$D/\$n\" ]; then v \"sha:\$n\" \"$(sha256sum \"\$D/\$n\" | cut -d' ' -f1)\";"
                + " else v \"sha:\$n\" ''; fi\n"
                + "done\n"
                + "for n in config.json work-dir/GeoIP.dat work-dir/GeoSite.dat; do\n"
                + "  [ -e \"\$D/\$n\" ] && v \"sha:\$n\" present || v \"sha:\$n\" ''\n"
                + "done\n"
                + "[ -x \$D/work-dir/mihomo ] && v kernel \"$(\$D/work-dir/mihomo -v 2>/dev/null | head -n 1)\"\n"
                + "DAEMON_JSON=\"\"; [ -x \$D/mihomod ] && DAEMON_JSON=\"$(\$D/mihomod --status 2>/dev/null | head -n 1)\"\n"
                + "v daemon \"\$DAEMON_JSON\"\n"
                + "PID=\"$(printf '%s' \"\$DAEMON_JSON\" | sed -n 's/.*\"mihomo_pid\": *\\([0-9][0-9]*\\).*/\\1/p')\"\n"
                + "if [ -n \"\$PID\" ] && [ -d \"/proc/\$PID\" ]; then v pid_mtime \"$(stat -c %Y \"/proc/\$PID\" 2>/dev/null || echo 0)\"; fi\n"
                + "exit 0\n")
        try {
            val result = Root.run(script, 30)
            for (line in result.output.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()) {
                val equals = line.indexOf('=')
                if (equals < 0) continue
                val key = line.substring(0, equals)
                val value = line.substring(equals + 1).trim { it <= ' ' }
                val flag = value == "1"
                if (key.startsWith("sha:")) status.installed.put(key.substring(4), value)
                else if (key == "dir") status.directory = flag
                else if (key == "enabled") status.enabled = flag
                else if (key == "legacy") status.legacyProfile = flag
                else if (key == "legacycfg") status.legacyConfig = flag
                else if (key == "previousprofile") status.previousAppProfile = flag
                else if (key == "previouscfg") status.previousAppConfig = flag
                else if (key == "config") status.config = flag
                else if (key == "boot") status.bootScript = flag
                else if (key == "kernel") status.kernelVersion = value
                else if (key == "daemon") readDaemonStatus(status, value)
                else if (key == "pid_mtime") value.toLongOrNull()?.takeIf { it > 0L }?.let { status.startedAtMillis = it * 1000L }
            }
        } catch (ignored: IOException) {
        }
        return status
    }

    private fun readDaemonStatus(status: Status, value: String) {
        try {
            val daemon = JSONObject(value)
            status.daemonRunning = daemon.optBoolean("running")
            status.mihomoRunning = daemon.optBoolean("mihomo_running")
            status.mihomoPid = daemon.optInt("mihomo_pid")
        } catch (ignored: JSONException) {
        }
    }

    /** The widget only needs the daemon's status and the files needed to start it.  */
    fun widgetRootState(context: Context): ServiceWidget.State {
        try {
            val result = Root.run(
                ("D=" + DIR + "\n"
                        + "[ \"$(id -u)\" = 0 ] && [ -x \"\$D/mihomod\" ] || exit 1\n"
                        + "\"\$D/mihomod\" --status 2>/dev/null || :\n"
                        + "if [ -x \"\$D/start.sh\" ] && [ -x \"\$D/stop.sh\" ]; then echo installed; fi"), 3
            )
            if (result.ok()) {
                val status = Status()
                var installed = false
                for (line in result.output.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()) {
                    if (line.startsWith("{")) readDaemonStatus(status, line)
                    else if (line == "installed") installed = true
                }
                if (status.daemonRunning) return if (status.mihomoRunning) ServiceWidget.State.ON else ServiceWidget.State.STARTING
                if (installed && VpnCore.profile(context).isFile()) return ServiceWidget.State.OFF
            }
        } catch (ignored: IOException) {
        }
        return ServiceWidget.State.SETUP
    }

    /** Short "Mihomo Meta v1.19.x" from the first line of `mihomo -v`.  */
    fun shortKernelVersion(version: String): String {
        val words = version.split("\\s+".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
        for (word in words) {
            if (word.matches("v?\\d+\\.\\d+\\.\\d+.*".toRegex()) || word.startsWith("alpha-")) return word
        }
        return version
    }

    @Throws(IOException::class)
    fun install(context: Context, before: Status, log: Log) {
        val files = payload(context)
        if (files.isEmpty()) throw IOException(context.getString(R.string.err_no_payload))
        if (before.previousAppProfile && !VpnCore.profile(context).isFile()) copyRootProfile(
            context,
            PREVIOUS_APP_PROFILE
        )
        val stage = File(context.getCacheDir(), PAYLOAD)
        deleteTree(stage)
        if (!stage.mkdirs()) throw IOException(context.getString(R.string.err_stage_dir))
        try {
            val assets = context.getAssets()
            val script = StringBuilder()
                .append("set -e\nD=").append(DIR).append("\nS=")
                .append(Root.quote(stage.getAbsolutePath())).append('\n')
                .append("WROTE=").append(Root.quote(context.getString(R.string.install_wrote)))
                .append("\nKEPT=").append(Root.quote(context.getString(R.string.install_kept)))
                .append("\nmkdir -p \$D/work-dir\n")
                .append(
                    "put() { cp -f \"\$S/$1\" \"\$D/$2.new\"; chmod \"$3\" \"\$D/$2.new\";"
                            + " mv -f \"\$D/$2.new\" \"\$D/$2\"; echo \"\$WROTE $2\"; }\n"
                )
                .append(
                    "keep() { if [ -e \"\$D/$2\" ]; then echo \"\$KEPT $2\";"
                            + " else put \"$@\"; fi; }\n"
                )
            var changesRunning = false
            for (file in files) {
                val current = before.installed.get(file.target)
                val exists = current != null && !current.isEmpty()
                if (exists && current == file.sha256) {
                    log.line(context.getString(R.string.install_up_to_date, file.target))
                    continue
                }
                if (!file.overwrite && exists) {
                    log.line(context.getString(R.string.install_keep, file.target))
                    continue
                }
                log.line(context.getString(R.string.install_extract, file.target, Ui.bytes(file.size)))
                val input = if (file.lib.isEmpty())
                    assets.open(PAYLOAD + "/" + file.name)
                else
                    FileInputStream(
                        File(
                            context.getApplicationInfo().nativeLibraryDir, file.lib
                        )
                    )
                val digest = input.use { copy(it, File(stage, file.name)) }
                if (!file.sha256.isEmpty() && digest != file.sha256) throw IOException(
                    context.getString(
                        R.string.err_checksum,
                        file.name
                    )
                )
                script.append(if (file.overwrite) "put " else "keep ")
                    .append(Root.quote(file.name)).append(' ')
                    .append(Root.quote(file.target)).append(' ')
                    .append(Root.quote(file.mode)).append('\n')
                if (file.target == "mihomod" || file.target == "work-dir/mihomo") changesRunning = true
            }
            if (before.previousAppConfig) script.append(replaceProfilePath(PREVIOUS_APP_PROFILE))
            script.append("exit 0\n")
            log.line(context.getString(R.string.install_writing, DIR))
            val result = Root.run(script.toString(), 120)
            for (line in result.output.split("\n".toRegex()).dropLastWhile { it.isEmpty() }
                .toTypedArray()) if (!line.trim { it <= ' ' }.isEmpty()) log.line(line.trim { it <= ' ' })
            if (!result.ok()) throw IOException(context.getString(R.string.err_write, result.code))
            if ((changesRunning || before.previousAppConfig) && before.daemonRunning) {
                log.line(context.getString(R.string.install_restarting))
                restart()
            }
            log.line(context.getString(R.string.install_done))
            ServiceWidget.refresh(context)
        } finally {
            deleteTree(stage)
        }
    }

    @Throws(IOException::class)
    fun start() {
        val result = Root.run("sh " + DIR + "/start.sh", 20)
        if (!result.ok()) throw IOException(
            if (result.output.trim { it <= ' ' }.isEmpty())
                Lang.text(R.string.err_start, result.code)
            else
                result.output.trim { it <= ' ' })
    }

    /**
     * stop.sh waits five seconds and an older daemon force-stops this whole package, so stopping
     * runs detached from this process and the caller polls the status afterwards.
     */
    @Throws(IOException::class)
    fun stop() {
        detached("sh " + DIR + "/stop.sh")
    }

    @Throws(IOException::class)
    fun restart() {
        detached("sh " + DIR + "/stop.sh; sh " + DIR + "/start.sh")
    }

    @Throws(IOException::class)
    private fun detached(command: String) {
        val result = Root.run(
            ("setsid sh -c " + Root.quote(command)
                    + " </dev/null >/dev/null 2>&1 &"), 15
        )
        if (!result.ok()) throw IOException(Lang.text(R.string.err_exec, result.output.trim { it <= ' ' }))
    }

    @Throws(IOException::class)
    fun setBootScript(enabled: Boolean) {
        val script = if (enabled)
            ("mkdir -p /data/adb/service.d\ncat > " + BOOT_SCRIPT + ".new <<'EOF'\n"
                    + "#!/system/bin/sh\n"
                    + "# Installed by the Mihomo app: start mihomod after boot if it was left enabled.\n"
                    + "until [ \"$(getprop sys.boot_completed)\" = 1 ]; do sleep 2; done\n"
                    + "[ -f " + DIR + "/.enabled ] && sh " + DIR + "/start.sh\n"
                    + "EOF\nchmod 755 " + BOOT_SCRIPT + ".new\nmv -f " + BOOT_SCRIPT + ".new "
                    + BOOT_SCRIPT + "\n")
        else
            "rm -f " + BOOT_SCRIPT + "\n"
        val result = Root.run(script, 15)
        if (!result.ok()) throw IOException(result.output.trim { it <= ' ' })
    }

    /** The URL an existing update.sh downloads with curl, or "" when there is none.  */
    fun legacySubscription(): String? {
        try {
            val result = Root.run("cat " + DIR + "/update.sh 2>/dev/null; exit 0", 10)
            val matcher = Pattern
                .compile("https?://[^\\s'\"]+").matcher(result.output)
            return if (matcher.find()) matcher.group() else ""
        } catch (e: IOException) {
            return ""
        }
    }

    @Throws(IOException::class)
    private fun copy(input: InputStream, target: File): String {
        val digest: MessageDigest
        try {
            digest = MessageDigest.getInstance("SHA-256")
        } catch (e: NoSuchAlgorithmException) {
            throw IOException(e)
        }
        FileOutputStream(target).use { output ->
            val buffer = ByteArray(65536)
            var count: Int
            while ((input.read(buffer).also { count = it }) != -1) {
                digest.update(buffer, 0, count)
                output.write(buffer, 0, count)
            }
        }
        val hex = StringBuilder()
        for (b in digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b))
        return hex.toString()
    }

    @Throws(IOException::class)
    private fun readAll(input: InputStream, limit: Int): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var count: Int
        while ((input.read(buffer).also { count = it }) != -1) {
            if (bytes.size() + count > limit) throw IOException(Lang.text(R.string.err_file_large))
            bytes.write(buffer, 0, count)
        }
        return String(bytes.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun deleteTree(file: File) {
        val children = file.listFiles()
        if (children != null) for (child in children) deleteTree(child)
        file.delete()
    }

    internal fun interface Log {
        fun line(text: String?)
    }

    internal class PayloadFile(value: JSONObject) {
        val name: String
        val target: String
        val mode: String
        val overwrite: Boolean
        val sha256: String
        val size: Long

        /** Shipped as this native library rather than an asset; empty for assets.  */
        val lib: String

        init {
            name = value.getString("name")
            target = value.getString("target")
            mode = value.optString("mode", "644")
            overwrite = value.optBoolean("overwrite", true)
            sha256 = value.optString("sha256", "")
            size = value.optLong("size", -1)
            lib = value.optString("lib", "")
        }
    }

    internal class Status {
        /** VPN mode: the app runs the kernel itself and the root fields stay unset.  */
        var vpn: Boolean = false

        /** VPN mode: the APK carries the kernel and its launcher.  */
        var kernelBundled: Boolean = false

        /** VPN mode: why it last stopped on its own, "" otherwise.  */
        var vpnError: String = ""

        /** VPN mode: the running core has the VPN on (otherwise it is a plain proxy).  */
        var vpnTun: Boolean = false
        var root: Boolean = false
        var directory: Boolean = false
        var enabled: Boolean = false
        var profile: Boolean = false
        var config: Boolean = false

        /** The old /data/adb profile is there, or config.json still points mihomod at it.  */
        var legacyProfile: Boolean = false
        var legacyConfig: Boolean = false
        var previousAppProfile: Boolean = false
        var previousAppConfig: Boolean = false
        var bootScript: Boolean = false
        var daemonRunning: Boolean = false
        var mihomoRunning: Boolean = false
        var mihomoPid: Int = 0
        var startedAtMillis: Long = 0L
        var kernelVersion: String = ""

        /**
         * Installed sha256 per replaceable payload target, "present" for files that are only
         * written when missing, empty when the file does not exist.
         */
        val installed: MutableMap<String?, String?> = HashMap<String?, String?>()

        fun daemonInstalled(): Boolean {
            return !installed.getOrDefault("mihomod", "")!!.isEmpty()
        }

        fun kernelInstalled(): Boolean {
            return !installed.getOrDefault("work-dir/mihomo", "")!!.isEmpty()
        }
    }
}
