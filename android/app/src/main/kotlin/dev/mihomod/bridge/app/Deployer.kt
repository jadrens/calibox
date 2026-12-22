package dev.mihomod.bridge.app

import android.content.Context
import android.util.Base64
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
 * Releases the daemon and kernel bundled in assets/payload into /data/adb/calibox and drives
 * start.sh / stop.sh through root.
 */
internal object Deployer {
    const val DIR: String = "/data/adb/calibox"
    const val LEGACY_DIR: String = "/data/adb/mihomo"

    /** Where the profile lived before both modes shared [VpnCore.PROFILE_PATH].  */
    val LEGACY_PROFILE: String = LEGACY_DIR + "/clash_profile.yaml"
    private val PREVIOUS_APP_PROFILES = arrayOf(
        "/data/user_de/0/com.calimoe.calibox/files/clash_profile.yaml",
        "/data/user_de/0/dev.mihomod.bridge/files/clash_profile.yaml"
    )
    private val CONFIG_FILE = DIR + "/config.json"
    const val BOOT_SCRIPT: String = "/data/adb/service.d/caliboxd.sh"
    const val LEGACY_BOOT_SCRIPT: String = "/data/adb/service.d/mihomod.sh"
    private const val PAYLOAD = "payload"

    @Volatile
    private var bundledVersion: String? = null

    private val HASHED_TARGETS = arrayOf(
        "caliboxd",
        "profile-helper",
        "start.sh",
        "stop.sh",
        "work-dir/calibox-core"
    )
    private val stampCacheLock = Any()
    private val memShaByTarget = HashMap<String, Pair<String, String>>()
    private var memRootCoreVersion: Pair<String, String>? = null

    @Throws(IOException::class, InterruptedException::class)
    fun stopRootDaemonIfNeeded(context: Context) {
        val bootCount = android.provider.Settings.Global.getInt(
            context.contentResolver,
            android.provider.Settings.Global.BOOT_COUNT,
            -1
        )
        val prefs = Prefs.get(context)
        if (bootCount >= 0 && prefs.getInt("root_daemon_clean_boot", -2) == bootCount) return
        stopRootDaemon(context)
        if (bootCount >= 0) {
            prefs.edit().putInt("root_daemon_clean_boot", bootCount).apply()
        }
    }

    fun clearRootDaemonCleanMark(context: Context) {
        Prefs.get(context).edit().remove("root_daemon_clean_boot").apply()
    }

    /**
     * Stops a root daemon running outside root mode, e.g. left from an earlier root session: it
     * claims the same ports as the VPN core.
     */
    @Throws(IOException::class, InterruptedException::class)
    fun stopRootDaemon(context: Context) {
        val check = try {
            Root.run(
                ("D=" + DIR + "; OLD=" + LEGACY_DIR + "\n"
                        + "r() { [ -x \"$1\" ] && \"$1\" --status 2>/dev/null | grep -q '\"running\"[[:space:]]*:[[:space:]]*true'; }\n"
                        + "if r \"\$D/caliboxd\" || r \"\$D/mihomod\"; then echo cur; fi\n"
                        + "if r \"\$OLD/mihomod\"; then echo old; fi\n"
                        + "exit 0\n"), 5
            )
        } catch (_: IOException) {
            return
        }
        if (!check.ok()) return
        val curRunning = check.output.contains("cur")
        val oldRunning = check.output.contains("old")
        if (!curRunning && !oldRunning) return
        // Waited for, not detached: stop.sh kills the :bridge process last, which would take a
        // VPN core started meanwhile down with it.
        val script = StringBuilder()
        if (curRunning) script.append("[ -f ").append(Root.quote(DIR + "/stop.sh"))
            .append(" ] && sh ").append(Root.quote(DIR + "/stop.sh")).append('\n')
        if (oldRunning) script.append("[ -f ").append(Root.quote(LEGACY_DIR + "/stop.sh"))
            .append(" ] && sh ").append(Root.quote(LEGACY_DIR + "/stop.sh")).append('\n')
        val result = Root.run(script.toString(), 30)
        if (!result.ok()) throw IOException(result.output.trim { it <= ' ' })
        awaitStopped(context) {
            val st = Root.run(
                ("D=" + DIR + "; OLD=" + LEGACY_DIR + "\n"
                        + "r() { [ -x \"$1\" ] && \"$1\" --status 2>/dev/null | grep -q '\"running\"[[:space:]]*:[[:space:]]*true'; }\n"
                        + "if r \"\$D/caliboxd\" || r \"\$D/mihomod\" || r \"\$OLD/mihomod\"; then echo running; fi\n"
                        + "exit 0\n"), 5
            )
            st.output.contains("running")
        }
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
        val vpnSelect = File(workDir, "select.db")
        if (toVpn) {
            // The app creates the file so it has the app UID and SELinux label.
            if (!workDir.isDirectory() && !workDir.mkdirs() && !workDir.isDirectory()) throw IOException(
                context.getString(
                    R.string.err_stage_dir
                )
            )
            vpnSelect.createNewFile()
        }
        val daemon = Root.quote(DIR + "/caliboxd")
        val legacyDaemon = Root.quote(DIR + "/mihomod")
        val result = Root.run(
            ("if ([ -x " + daemon + " ] && " + daemon
                    + " --status >/dev/null 2>&1) || ([ -x " + legacyDaemon + " ] && " + legacyDaemon
                    + " --status >/dev/null 2>&1); then exit 42; fi\n"
                    + "cd " + Root.quote(DIR) + " 2>/dev/null || cd /\n"
                    + "CALIBOX_SYNC_SELECTIONS=" + Root.quote(DIR + "/config.json")
                    + " CALIBOX_VPN_CACHE=" + Root.quote(vpnSelect.getAbsolutePath())
                    + " CALIBOX_SYNC_TO_VPN=" + (if (toVpn) "1" else "0") + " "
                    + Root.quote(VpnCore.kernel(context).getAbsolutePath()) + " -V"), 15
        )
        if (result.code == 42) throw IOException(context.getString(R.string.mode_stop_first))
        val output = result.output.trim { it <= ' ' }
        if (!result.ok() || (output != "calibox-selections-ok" && output != "mihomod-selections-ok")) throw IOException(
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
            rewriteDaemonConfigJson(CONFIG_FILE) { cfg ->
                if (cfg.optString("profile", "") == LEGACY_PROFILE) {
                    cfg.put("profile", VpnCore.PROFILE_PATH)
                    true
                } else {
                    false
                }
            }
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

    @Throws(IOException::class)
    private fun rewriteDaemonConfigJson(
        sourcePath: String,
        targetPath: String = sourcePath,
        mutator: (JSONObject) -> Boolean
    ): Boolean {
        val readRes = Root.run(
            "if [ -f " + Root.quote(sourcePath) + " ]; then cat " + Root.quote(sourcePath) + "; fi\n",
            10
        )
        if (!readRes.ok()) throw IOException(readRes.output.trim { it <= ' ' })
        val raw = readRes.output.trim { it <= ' ' }
        if (raw.isEmpty()) return false
        val json = try {
            JSONObject(raw)
        } catch (_: JSONException) {
            return false
        }
        val changed = mutator(json)
        if (!changed && sourcePath == targetPath) return false
        val serialized = (json.toString(2) + "\n").toByteArray(StandardCharsets.UTF_8)
        val b64 = Base64.encodeToString(serialized, Base64.NO_WRAP)
        val dst = Root.quote(targetPath)
        val staged = Root.quote("$targetPath.new")
        val writeScript = (
            "(set -e; umask 077; printf '%s' " + Root.quote(b64)
                + " | base64 -d > " + staged
                + "; chmod 600 " + staged
                + "; mv -f " + staged + " " + dst + ")\n"
        )
        val writeRes = Root.run(writeScript, 15)
        if (!writeRes.ok()) throw IOException(writeRes.output.trim { it <= ' ' })
        return true
    }

    private fun migrateLegacyDaemonConfigFields(cfg: JSONObject): Boolean {
        var changed = false
        for (key in arrayOf("workdir", "binary", "profile_helper")) {
            val cur = cfg.optString(key, "")
            if (cur.isEmpty()) continue
            var next = cur
            if (next.startsWith("$LEGACY_DIR/")) {
                next = DIR + next.substring(LEGACY_DIR.length)
            }
            if (key == "binary" && next.endsWith("/work-dir/mihomo")) {
                next = next.removeSuffix("/work-dir/mihomo") + "/work-dir/calibox-core"
            }
            if (next != cur) {
                cfg.put(key, next)
                changed = true
            }
        }
        if (cfg.optString("dashboard_url", "") == "https://metacubex.github.io/metacubexd") {
            cfg.put("dashboard_url", "https://cdash.koi.ci")
            changed = true
        }
        return changed
    }

    fun vpnStatus(context: Context): Status {
        val status = Status()
        status.vpn = true
        status.kernelBundled = VpnCore.kernel(context).isFile()
                && File(context.getApplicationInfo().nativeLibraryDir, "libvpnexec.so").isFile()
        status.profile = ProfileStore.ensureSharedProfile(context).isFile()
        status.daemonRunning = VpnCore.running()
        status.mihomoRunning = status.daemonRunning && VpnCore.ready(context)
        status.vpnTun = VpnCore.tunActive(context)
        status.startedAtMillis = VpnCore.startedAtMillis(context)
        if (!status.daemonRunning) status.vpnError = VpnCore.lastError(context)
        var version = bundledVersion
        if (version == null && status.kernelBundled) {
            val kernelFile = VpnCore.kernel(context)
            val stamp = "${kernelFile.lastModified()}:${kernelFile.length()}"
            val prefs = Prefs.get(context)
            if (prefs.getString("bundled_kernel_stamp", null) == stamp) {
                val cached = prefs.getString("bundled_kernel_version", "") ?: ""
                if (cached.isNotEmpty()) {
                    version = cached
                    bundledVersion = cached
                }
            }
            if (version == null) {
                version = VpnCore.version(context)
                if (!version.isEmpty()) {
                    bundledVersion = version
                    prefs.edit()
                        .putString("bundled_kernel_stamp", stamp)
                        .putString("bundled_kernel_version", version)
                        .apply()
                }
            }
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
        status.profile = ProfileStore.ensureSharedProfile(context).isFile()
        status.root = Root.available()
        if (!status.root) return status
        val prevChecks = StringBuilder()
        for (i in PREVIOUS_APP_PROFILES.indices) {
            val prev = PREVIOUS_APP_PROFILES[i]
            prevChecks.append("f previousprofile_").append(i).append(' ').append(Root.quote(prev)).append('\n')
        }
        val script = ("D=" + DIR + "\n"
                + "OLD=" + LEGACY_DIR + "\n"
                + "v() { printf '%s=%s\\n' \"$1\" \"$2\"; }\n"
                + "f() { [ -e \"$2\" ] && v \"$1\" 1 || v \"$1\" 0; }\n"
                + "f dir \$D\nf legacydir \$OLD\nf enabled \$D/.enabled\nf legacy " + LEGACY_PROFILE + "\n"
                + prevChecks.toString()
                + "f config \$D/config.json\nf boot " + BOOT_SCRIPT + "\n"
                + "if [ -f \$D/config.json ]; then v cfg_b64 \"$(base64 -w 0 \$D/config.json 2>/dev/null || base64 \$D/config.json 2>/dev/null | tr -d '\\r\\n')\"; fi\n"
                + "for n in caliboxd profile-helper start.sh stop.sh work-dir/calibox-core; do\n"
                + "  if [ -f \"\$D/\$n\" ]; then v \"stamp:\$n\" \"$(stat -c '%Y:%s' \"\$D/\$n\" 2>/dev/null || echo '')\";"
                + " else v \"stamp:\$n\" ''; fi\n"
                + "done\n"
                + "for n in config.json work-dir/GeoIP.dat work-dir/GeoSite.dat; do\n"
                + "  [ -e \"\$D/\$n\" ] && v \"sha:\$n\" present || v \"sha:\$n\" ''\n"
                + "done\n"
                + "[ -x \$D/work-dir/calibox-core ] && v core_exec 1 || v core_exec 0\n"
                + "DAEMON_JSON=\"\"; if [ -x \$D/caliboxd ]; then DAEMON_JSON=\"$(\$D/caliboxd --status 2>/dev/null | head -n 1)\"; elif [ -x \$D/mihomod ]; then DAEMON_JSON=\"$(\$D/mihomod --status 2>/dev/null | head -n 1)\"; fi\n"
                + "v daemon \"\$DAEMON_JSON\"\n"
                + "LEGACY_JSON=\"\"; [ -x \$OLD/mihomod ] && LEGACY_JSON=\"$(\$OLD/mihomod --status 2>/dev/null | head -n 1)\"\n"
                + "v legacydaemon \"\$LEGACY_JSON\"\n"
                + "exit 0\n")
        val stamps = HashMap<String, String>()
        var coreExecutable = false
        try {
            val result = Root.run(script, 30)
            for (line in result.output.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()) {
                val equals = line.indexOf('=')
                if (equals < 0) continue
                val key = line.substring(0, equals)
                val value = line.substring(equals + 1).trim { it <= ' ' }
                val flag = value == "1"
                if (key.startsWith("sha:")) status.installed.put(key.substring(4), value)
                else if (key.startsWith("stamp:")) stamps[key.substring(6)] = value
                else if (key == "core_exec") coreExecutable = flag
                else if (key == "cfg_b64" && value.isNotEmpty()) {
                    try {
                        val decoded = String(Base64.decode(value, Base64.DEFAULT), StandardCharsets.UTF_8)
                        val cfgObj = JSONObject(decoded)
                        val cfgProfile = cfgObj.optString("profile", "")
                        if (cfgProfile == LEGACY_PROFILE) {
                            status.legacyConfig = true
                        }
                        for (prev in PREVIOUS_APP_PROFILES) {
                            if (cfgProfile == prev) {
                                status.previousAppConfig = true
                                status.previousAppConfigPaths.add(prev)
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
                else if (key == "dir") status.directory = flag
                else if (key == "legacydir") status.legacyDir = flag
                else if (key == "enabled") status.enabled = flag
                else if (key == "legacy") status.legacyProfile = flag
                else if (key.startsWith("previousprofile_")) {
                    val idx = key.removePrefix("previousprofile_").toIntOrNull()
                    if (flag && idx != null && idx in PREVIOUS_APP_PROFILES.indices) {
                        status.previousAppProfile = true
                        if (status.previousAppProfilePath.isEmpty()) status.previousAppProfilePath = PREVIOUS_APP_PROFILES[idx]
                    }
                }
                else if (key == "config") status.config = flag
                else if (key == "boot") status.bootScript = flag
                else if (key == "daemon") readDaemonStatus(status, value)
                else if (key == "legacydaemon") {
                    try {
                        status.legacyDaemonRunning = JSONObject(value).optBoolean("running")
                    } catch (ignored: JSONException) {
                    }
                }
            }

            // Resolve PID start mtime and any cache-missed sha256 / kernel version in one lightweight follow-up only when needed.
            val prefs = Prefs.get(context)
            val missingHashes = ArrayList<String>()
            for (target in HASHED_TARGETS) {
                val stamp = stamps[target] ?: ""
                if (stamp.isEmpty()) {
                    status.installed[target] = ""
                    continue
                }
                val cachedSha = lookupCachedSha(prefs, target, stamp)
                if (cachedSha != null) {
                    status.installed[target] = cachedSha
                } else {
                    missingHashes.add(target)
                }
            }
            val coreStamp = stamps["work-dir/calibox-core"] ?: ""
            var needCoreVersion = false
            if (coreExecutable && coreStamp.isNotEmpty()) {
                val cachedVer = lookupCachedCoreVersion(prefs, coreStamp)
                if (cachedVer != null) {
                    status.kernelVersion = cachedVer
                } else {
                    needCoreVersion = true
                }
            }
            val needPidMtime = status.mihomoPid > 0
            if (missingHashes.isNotEmpty() || needCoreVersion || needPidMtime) {
                val followUp = StringBuilder("D=").append(DIR).append("\nv() { printf '%s=%s\\n' \"$1\" \"$2\"; }\n")
                for (target in missingHashes) {
                    followUp.append("if [ -f \"\$D/").append(target).append("\" ]; then v ")
                        .append(Root.quote("sha:$target"))
                        .append(" \"$(sha256sum \"\$D/").append(target).append("\" | cut -d' ' -f1)\"; fi\n")
                }
                if (needCoreVersion) {
                    followUp.append("[ -x \$D/work-dir/calibox-core ] && v kernel \"$(\$D/work-dir/calibox-core -V 2>/dev/null | head -n 1)\"\n")
                }
                if (needPidMtime) {
                    followUp.append("if [ -d \"/proc/").append(status.mihomoPid)
                        .append("\" ]; then v pid_mtime \"$(stat -c %Y \"/proc/").append(status.mihomoPid)
                        .append("\" 2>/dev/null || echo 0)\"; fi\n")
                }
                followUp.append("exit 0\n")
                val extra = Root.run(followUp.toString(), 30)
                val editor = prefs.edit()
                var prefsDirty = false
                for (line in extra.output.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()) {
                    val eq = line.indexOf('=')
                    if (eq < 0) continue
                    val k = line.substring(0, eq)
                    val v = line.substring(eq + 1).trim { it <= ' ' }
                    if (k.startsWith("sha:")) {
                        val target = k.substring(4)
                        status.installed[target] = v
                        val st = stamps[target] ?: ""
                        if (st.isNotEmpty() && v.isNotEmpty()) {
                            storeCachedSha(editor, target, st, v)
                            prefsDirty = true
                        }
                    } else if (k == "kernel") {
                        status.kernelVersion = v
                        if (coreStamp.isNotEmpty() && v.isNotEmpty()) {
                            storeCachedCoreVersion(editor, coreStamp, v)
                            prefsDirty = true
                        }
                    } else if (k == "pid_mtime") {
                        v.toLongOrNull()?.takeIf { it > 0L }?.let { status.startedAtMillis = it * 1000L }
                    }
                }
                if (prefsDirty) editor.apply()
            }
        } catch (ignored: IOException) {
        }
        return status
    }

    private fun lookupCachedSha(
        prefs: android.content.SharedPreferences,
        target: String,
        stamp: String
    ): String? {
        synchronized(stampCacheLock) {
            memShaByTarget[target]?.let { (st, sha) ->
                if (st == stamp && sha.isNotEmpty()) return sha
            }
            val savedStamp = prefs.getString("root_stamp:$target", null)
            val savedSha = prefs.getString("root_sha:$target", null)
            if (savedStamp == stamp && !savedSha.isNullOrEmpty()) {
                memShaByTarget[target] = stamp to savedSha
                return savedSha
            }
            return null
        }
    }

    private fun storeCachedSha(
        editor: android.content.SharedPreferences.Editor,
        target: String,
        stamp: String,
        sha: String
    ) {
        synchronized(stampCacheLock) {
            memShaByTarget[target] = stamp to sha
        }
        editor.putString("root_stamp:$target", stamp)
        editor.putString("root_sha:$target", sha)
    }

    private fun lookupCachedCoreVersion(
        prefs: android.content.SharedPreferences,
        stamp: String
    ): String? {
        synchronized(stampCacheLock) {
            memRootCoreVersion?.let { (st, ver) ->
                if (st == stamp && ver.isNotEmpty()) return ver
            }
            val savedStamp = prefs.getString("root_core_ver_stamp", null)
            val savedVer = prefs.getString("root_core_ver", null)
            if (savedStamp == stamp && !savedVer.isNullOrEmpty()) {
                memRootCoreVersion = stamp to savedVer
                return savedVer
            }
            return null
        }
    }

    private fun storeCachedCoreVersion(
        editor: android.content.SharedPreferences.Editor,
        stamp: String,
        version: String
    ) {
        synchronized(stampCacheLock) {
            memRootCoreVersion = stamp to version
        }
        editor.putString("root_core_ver_stamp", stamp)
        editor.putString("root_core_ver", version)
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
                        + "[ \"$(id -u)\" = 0 ] && [ -x \"\$D/caliboxd\" ] || exit 1\n"
                        + "\"\$D/caliboxd\" --status 2>/dev/null || :\n"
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
                if (installed && ProfileStore.ensureSharedProfile(context).isFile()) return ServiceWidget.State.OFF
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
        ProfileStore.ensureSharedProfile(context)
        if (before.previousAppProfilePath.isNotEmpty() && !VpnCore.profile(context).isFile()) copyRootProfile(
            context,
            before.previousAppProfilePath
        ) else if (before.legacyProfile && !VpnCore.profile(context).isFile()) copyRootProfile(
            context,
            LEGACY_PROFILE
        )
        val stage = File(context.getCacheDir(), PAYLOAD)
        deleteTree(stage)
        if (!stage.mkdirs()) throw IOException(context.getString(R.string.err_stage_dir))
        try {
            val assets = context.getAssets()
            val script = StringBuilder()
                .append("set -e\nD=").append(DIR).append("\nOLD=").append(LEGACY_DIR).append("\nS=")
                .append(Root.quote(stage.getAbsolutePath())).append('\n')
                .append("WROTE=").append(Root.quote(context.getString(R.string.install_wrote)))
                .append("\nKEPT=").append(Root.quote(context.getString(R.string.install_kept)))
                .append("\nif [ ! -d \"\$D\" ] && [ -d \"\$OLD\" ]; then\n")
                .append("  mkdir -p \"\$D/work-dir\"\n")
                .append("  for f in .enabled work-dir/GeoIP.dat work-dir/GeoSite.dat work-dir/geoip.dat work-dir/geosite.dat work-dir/country.mmdb work-dir/cache.db work-dir/select.db; do\n")
                .append("    if [ -f \"\$OLD/\$f\" ] && [ ! -e \"\$D/\$f\" ]; then cp -p \"\$OLD/\$f\" \"\$D/\$f\"; fi\n")
                .append("  done\n")
                .append("fi\n")
                .append("mkdir -p \$D/work-dir\n")
                .append("if [ -f \"\$D/mihomo.log\" ] && [ ! -e \"\$D/calibox.log\" ]; then mv -f \"\$D/mihomo.log\" \"\$D/calibox.log\" 2>/dev/null || :; fi\n")
                .append("if [ -f \"\$D/select.db\" ] && [ ! -e \"\$D/work-dir/select.db\" ]; then mv -f \"\$D/select.db\" \"\$D/work-dir/select.db\" 2>/dev/null || :; rm -f \"\$D/select.db-wal\" \"\$D/select.db-shm\"; fi\n")
                .append("if [ -f ").append(LEGACY_BOOT_SCRIPT).append(" ]; then\n")
                .append("  if [ ! -e ").append(BOOT_SCRIPT).append(" ]; then\n")
                .append("    cat > ").append(BOOT_SCRIPT).append(".new <<'EOF'\n")
                .append("#!/system/bin/sh\n")
                .append("# Installed by Calibox: start caliboxd after boot if it was left enabled.\n")
                .append("until [ \"$(getprop sys.boot_completed)\" = 1 ]; do sleep 2; done\n")
                .append("[ -f ").append(DIR).append("/.enabled ] && sh ").append(DIR).append("/start.sh\n")
                .append("EOF\n")
                .append("    chmod 755 ").append(BOOT_SCRIPT).append(".new; mv -f ").append(BOOT_SCRIPT).append(".new ").append(BOOT_SCRIPT).append('\n')
                .append("  fi\n")
                .append("  rm -f ").append(LEGACY_BOOT_SCRIPT).append('\n')
                .append("fi\n")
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
                if (file.target == "caliboxd" || file.target == "work-dir/calibox-core") changesRunning = true
            }
            script.append("rm -f \"\$D/mihomod\"\n")
            script.append("exit 0\n")
            if (!before.directory && before.legacyDir) {
                Root.run("mkdir -p " + Root.quote("$DIR/work-dir"), 10)
                rewriteDaemonConfigJson("$LEGACY_DIR/config.json", CONFIG_FILE) { cfg ->
                    migrateLegacyDaemonConfigFields(cfg)
                    if (cfg.optString("profile", "") == LEGACY_PROFILE) {
                        cfg.put("profile", VpnCore.PROFILE_PATH)
                    }
                    true
                }
            }
            log.line(context.getString(R.string.install_writing, DIR))
            val result = Root.run(script.toString(), 120)
            for (line in result.output.split("\n".toRegex()).dropLastWhile { it.isEmpty() }
                .toTypedArray()) if (!line.trim { it <= ' ' }.isEmpty()) log.line(line.trim { it <= ' ' })
            if (!result.ok()) throw IOException(context.getString(R.string.err_write, result.code))
            rewriteDaemonConfigJson(CONFIG_FILE) { cfg ->
                var mutated = migrateLegacyDaemonConfigFields(cfg)
                val curProfile = cfg.optString("profile", "")
                if (curProfile == LEGACY_PROFILE || before.previousAppConfigPaths.contains(curProfile)) {
                    cfg.put("profile", VpnCore.PROFILE_PATH)
                    mutated = true
                }
                mutated
            }
            if ((changesRunning || before.previousAppConfig) && (before.daemonRunning || before.legacyDaemonRunning)) {
                log.line(context.getString(R.string.install_restarting))
                if (before.legacyDaemonRunning) {
                    detached("sh " + LEGACY_DIR + "/stop.sh; sh " + DIR + "/start.sh")
                } else {
                    restart()
                }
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

    /**
     * Reloads the running root core via `PUT /configs?force=true`. If the core rejects the live
     * reload (e.g. HTTP 400 when `api`, `updates`, or `routing-mark` changed), automatically falls
     * back to restarting the root daemon. Refreshes `panel.json` so any updated controller port or
     * secret takes effect. Returns `true` on live reload, `false` when a fallback restart was used.
     */
    @Throws(IOException::class)
    fun reloadRoot(context: Context, api: Controller): Boolean {
        val runtime = VpnCore.rootRuntimeContents(context)
        val controller = VpnCore.controller(runtime)
        return try {
            api.send(
                "PUT", "/configs?force=true",
                JSONObject().put("payload", runtime).toString()
            )
            refreshRootPanel(context, controller)
            true
        } catch (reloadError: Exception) {
            try {
                restart()
                refreshRootPanel(context, controller)
                false
            } catch (restartError: Exception) {
                restartError.addSuppressed(reloadError)
                if (restartError is IOException) throw restartError
                throw IOException(restartError)
            }
        }
    }

    /** Refreshes `panel.json` from the prepared root runtime config when a controller is enabled. */
    fun refreshRootPanel(context: Context, parsed: VpnCore.ControllerInfo? = null) {
        try {
            val controller = parsed ?: VpnCore.controller(VpnCore.rootRuntimeContents(context))
            if (controller.address != null && controller.port in 1..65535) {
                VpnCore.writePanel(context, controller)
            }
        } catch (ignored: IOException) {
        }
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
            ("mkdir -p /data/adb/service.d\nrm -f " + LEGACY_BOOT_SCRIPT + "\ncat > " + BOOT_SCRIPT + ".new <<'EOF'\n"
                    + "#!/system/bin/sh\n"
                    + "# Installed by Calibox: start caliboxd after boot if it was left enabled.\n"
                    + "until [ \"$(getprop sys.boot_completed)\" = 1 ]; do sleep 2; done\n"
                    + "[ -f " + DIR + "/.enabled ] && sh " + DIR + "/start.sh\n"
                    + "EOF\nchmod 755 " + BOOT_SCRIPT + ".new\nmv -f " + BOOT_SCRIPT + ".new "
                    + BOOT_SCRIPT + "\n")
        else
            "rm -f " + BOOT_SCRIPT + " " + LEGACY_BOOT_SCRIPT + "\n"
        val result = Root.run(script, 15)
        if (!result.ok()) throw IOException(result.output.trim { it <= ' ' })
    }

    /** The URL an existing update.sh downloads with curl, or "" when there is none.  */
    fun legacySubscription(): String? {
        try {
            val result = Root.run("cat " + DIR + "/update.sh " + LEGACY_DIR + "/update.sh 2>/dev/null; exit 0", 10)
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

        /** The old /data/adb/mihomo directory or profile is there, or config.json still points mihomod at it.  */
        var legacyDir: Boolean = false
        var legacyDaemonRunning: Boolean = false
        var legacyProfile: Boolean = false
        var legacyConfig: Boolean = false
        var previousAppProfile: Boolean = false
        var previousAppConfig: Boolean = false
        var previousAppProfilePath: String = ""
        val previousAppConfigPaths: MutableList<String> = ArrayList<String>()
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
            return !installed.getOrDefault("caliboxd", "")!!.isEmpty()
        }

        fun kernelInstalled(): Boolean {
            return !installed.getOrDefault("work-dir/calibox-core", "")!!.isEmpty()
        }
    }
}
