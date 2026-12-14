package dev.mihomod.bridge

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import dev.mihomod.bridge.app.ServiceWidget
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.*
import java.nio.charset.StandardCharsets
import java.util.*
import java.util.concurrent.TimeUnit
import kotlin.Any
import kotlin.ByteArray
import kotlin.Int
import kotlin.Long
import kotlin.NumberFormatException
import kotlin.Throws
import kotlin.also
import kotlin.arrayOf
import kotlin.math.max
import kotlin.synchronized

/**
 * The profile both modes share, and VPN mode for devices without root: the app runs the bundled
 * kernel itself under [VpnCoreService] instead of mihomod running it from /data/adb. The
 * kernel is executed from the native library directory, the only place Android lets an app
 * execute files from.
 *
 * Files live in device-protected storage: it is readable before the first unlock after a
 * reboot, when mihomod's boot start or an always-on VPN may already need the profile.
 */
object VpnCore {
    /** The descriptor the launcher puts the TUN on; the generated profile points mihomo at it.  */
    const val TUN_FD: Int = 3
    const val MTU: Int = 9000
    const val TUN_ADDRESS4: String = "172.19.0.1"
    const val TUN_ADDRESS6: String = "fdfe:dcba:9876::1"
    const val TUN_DNS: String = "172.19.0.2"

    /** Held by VpnCoreService while it runs, like the bridge's alive socket for mihomod.  */
    const val ALIVE_SOCKET: String = "com.calimoe.calibox.7f3c91.vpn"
    const val DEFAULT_CONTROLLER: String = "127.0.0.1:9090"
    private val STATUS_PROBE_LOCK = Any()

    /**
     * The one profile, for both modes: the app reads and replaces it without root, and mihomod
     * (as root) runs it from here. config.json's default "profile" points at this path.
     */
    const val PROFILE_PATH: String = "/data/user_de/0/com.calimoe.calibox/files/clash_profile.yaml"

    fun storage(context: Context): File? {
        return context.createDeviceProtectedStorageContext().getFilesDir()
    }

    fun profile(context: Context): File {
        return File(storage(context), "clash_profile.yaml")
    }

    /** VPN mode's generated config, GEO data, log and state.  */
    fun dir(context: Context): File {
        return File(storage(context), "vpn")
    }

    fun workDir(context: Context): File {
        return File(dir(context), "work-dir")
    }

    /** Kernel output, for when it exits before its API comes up.  */
    fun log(context: Context): File {
        return File(dir(context), "mihomo.log")
    }

    /** mihomo.log and its rotated copies, oldest first.  */
    fun logFiles(context: Context): List<File> {
        val log = log(context)
        return (LOG_BACKUPS downTo 1).map { File(log.path + "." + it) } + log
    }

    /**
     * Keeps mihomo.log under 2 MiB with five older copies, like the root daemon. The kernel
     * appends, so after the copy the truncate makes its next write land at the start.
     */
    fun rotateLog(context: Context) {
        val log = log(context)
        if (log.length() <= LOG_LIMIT) return
        val files = logFiles(context)
        try {
            for (i in 0 until files.size - 2) files[i + 1].renameTo(files[i])
            log.copyTo(files[files.size - 2], true)
        } catch (ignored: IOException) {
        }
        java.io.RandomAccessFile(log, "rw").use { it.setLength(0) }
    }

    private const val LOG_LIMIT = 2L * 1024 * 1024
    private const val LOG_BACKUPS = 5

    fun runtime(context: Context): File {
        return File(dir(context), "config.yaml")
    }

    /** The supervisor's launch snapshot. UI validation can replace config.yaml concurrently.  */
    fun launchConfig(context: Context): File {
        return File(dir(context), "launch.yaml")
    }

    private fun readyFile(context: Context): File {
        return File(dir(context), "ready")
    }

    fun ready(context: Context): Boolean {
        return readyFile(context).isFile()
    }

    @Throws(IOException::class)
    fun markReady(context: Context) {
        if (readyFile(context).createNewFile()) ServiceWidget.refresh(context)
    }

    private fun tunFile(context: Context): File {
        return File(dir(context), "vpn-on")
    }

    /** The core is running with the VPN (its TUN) switched on.  */
    fun tunActive(context: Context): Boolean {
        return running() && tunFile(context).isFile()
    }

    fun startedAtMillis(context: Context): Long {
        if (!running()) return 0L
        val tun = tunFile(context)
        if (tun.isFile()) { val m = tun.lastModified(); if (m > 0L) return m }
        val ready = readyFile(context)
        if (ready.isFile()) { val m = ready.lastModified(); if (m > 0L) return m }
        return 0L
    }

    fun markTun(context: Context, on: Boolean) {
        val file = tunFile(context)
        val changed = if (on) file.createNewFile() else file.delete()
        if (changed) ServiceWidget.refresh(context)
    }

    fun clearReady(context: Context) {
        if (readyFile(context).delete()) ServiceWidget.refresh(context)
    }

    fun rootRuntime(context: Context): File {
        return File(profile(context).getPath() + ".runtime.yaml")
    }

    /** Inline reloads work even when the root core's home is outside app storage.  */
    @Throws(IOException::class)
    fun rootRuntimeContents(context: Context): String {
        return read(rootRuntime(context), 32 * 1024 * 1024)
    }

    private fun optionsFile(context: Context): File {
        return File(storage(context), "profile-options.json")
    }

    /** Readers fall back to defaults; a damaged file is left alone for the writers to report.  */
    fun options(context: Context): JSONObject {
        try {
            return storedOptions(context)
        } catch (e: IOException) {
            Log.w("MihomoVpn", "profile options unreadable", e)
            return JSONObject()
        }
    }

    /**
     * The stored options, {} only when there are none yet. Writers use this, so an unreadable
     * file fails the change instead of being replaced by one holding a single key.
     */
    @Throws(IOException::class)
    private fun storedOptions(context: Context): JSONObject {
        val file = optionsFile(context)
        if (!file.exists()) return JSONObject()
        // Per-app lists hold a package name per app; leave room for every installed one.
        try {
            return JSONObject(read(file, 1024 * 1024))
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    fun compatibilityDefaults(context: Context): Boolean {
        return options(context).optBoolean("defaults", true)
    }

    fun vpnStack(context: Context): String {
        val value = options(context).optString("vpn-stack", "gvisor")
        return if (value == "system" || value == "mixed") value else "gvisor"
    }

    /** VPN routes leave private, link-local and multicast addresses on the local network.  */
    fun vpnBypassPrivate(context: Context): Boolean = options(context).optBoolean("vpn-bypass-private", false)

    /** Mihomo answers DNS sent to any server, not only the VPN's own resolver.  */
    fun vpnDnsHijack(context: Context): Boolean = options(context).optBoolean("vpn-dns-hijack", true)

    /** IPv6 is routed into the VPN; off, the VPN has no IPv6 and apps use IPv4.  */
    fun vpnIpv6(context: Context): Boolean = options(context).optBoolean("vpn-ipv6", true)

    /** Where GEO data is downloaded from: a preset name, "custom", or "profile" for no override.  */
    fun geoProvider(context: Context): String {
        return options(context).optString("geo-provider", "profile")
    }

    /** The geox-url entries that replace the profile's own; empty when none are set.  */
    fun geoX(context: Context): JSONObject {
        val stored = options(context).optJSONObject("geox-url")
        val result = JSONObject()
        if (stored == null) return result
        for (key in arrayOf<String>("geoip", "geosite", "mmdb", "asn")) {
            val value = stored.optString(key, "").trim { it <= ' ' }
            if (value.isEmpty()) continue
            try {
                result.put(key, value)
            } catch (ignored: JSONException) {
            }
        }
        return result
    }

    /** Per-app VPN routing: proxy every app.  */
    const val APPS_ALL: String = "all"

    /** Per-app VPN routing: only the chosen apps (and this app, which the stack needs).  */
    const val APPS_ALLOW: String = "allow"

    /** Per-app VPN routing: every app except the chosen ones.  */
    const val APPS_BYPASS: String = "bypass"

    /** Which apps VpnService routes into the TUN; root mode uses tun include/exclude-package.  */
    fun appMode(context: Context): String {
        return appMode(options(context))
    }

    fun appMode(options: JSONObject): String {
        val value = options.optString("vpn-apps-mode", APPS_ALL)
        return if (value == APPS_ALLOW || value == APPS_BYPASS) value else APPS_ALL
    }

    /** The package names [.appMode] applies to.  */
    fun apps(context: Context): MutableSet<String?> {
        return apps(options(context))
    }

    fun apps(options: JSONObject): MutableSet<String?> {
        val apps: MutableSet<String?> = TreeSet<String?>()
        val list = options.optJSONArray("vpn-apps")
        if (list == null) return apps
        for (i in 0..<list.length()) {
            val name = list.optString(i, "").trim { it <= ' ' }
            if (!name.isEmpty()) apps.add(name)
        }
        return apps
    }

    @Synchronized
    @Throws(IOException::class)
    fun setApps(context: Context, mode: String?, apps: MutableCollection<String?>?) {
        val options = storedOptions(context)
        try {
            options.put("vpn-apps-mode", mode)
            options.put("vpn-apps", JSONArray(TreeSet<String?>(apps)))
        } catch (e: JSONException) {
            throw IOException(e)
        }
        write(optionsFile(context), options.toString())
    }

    @Synchronized
    @Throws(IOException::class)
    fun setProfileOption(context: Context, key: String?, value: Any?) {
        setProfileOptions(context, Collections.singletonMap<String?, Any?>(key, value))
    }

    /** Stores several options in one write; a null value removes the key.  */
    @Synchronized
    @Throws(IOException::class)
    fun setProfileOptions(context: Context, values: MutableMap<String?, Any?>) {
        val options = storedOptions(context)
        try {
            for (entry in values.entries) {
                if (entry.value == null) options.remove(entry.key)
                else options.put(entry.key, entry.value)
            }
        } catch (e: JSONException) {
            throw IOException(e)
        }
        write(optionsFile(context), options.toString())
    }

    /** The stored value of an option, null when it is not set.  */
    fun profileOption(context: Context, key: String?): Any? {
        return options(context).opt(key)
    }

    private fun errorFile(context: Context): File {
        return File(dir(context), "last_error")
    }

    /** Why VPN mode last stopped by itself, "" when it did not.  */
    fun lastError(context: Context): String {
        try {
            return read(errorFile(context), 16384).trim { it <= ' ' }
        } catch (e: IOException) {
            return ""
        }
    }

    fun setLastError(context: Context, message: String?) {
        val file = errorFile(context)
        try {
            if (message == null || message.isEmpty()) {
                file.delete()
            } else {
                write(file, message)
            }
        } catch (ignored: IOException) {
        }
    }

    fun kernel(context: Context): File {
        return File(context.getApplicationInfo().nativeLibraryDir, "libmihomo.so")
    }

    fun launcher(context: Context): File {
        return File(context.getApplicationInfo().nativeLibraryDir, "libvpnexec.so")
    }

    // ----- Run mode ----------------------------------------------------------------------------
    private fun modeFile(context: Context): File {
        return File(context.getFilesDir(), "run_mode")
    }

    /**
     * TRUE for VPN mode, FALSE for the root daemon, null before either was chosen. A file
     * rather than SharedPreferences, because the :bridge process reads it too.
     */
    fun mode(context: Context): Boolean? {
        try {
            val value = read(modeFile(context), 64).trim { it <= ' ' }
            if (value == "vpn") return true
            if (value == "root") return false
        } catch (ignored: IOException) {
        }
        return null
    }

    fun vpnMode(context: Context): kotlin.Boolean {
        return true == mode(context)
    }

    @Throws(IOException::class)
    fun setMode(context: Context, vpn: kotlin.Boolean) {
        write(modeFile(context), if (vpn) "vpn\n" else "root\n")
        ServiceWidget.refresh(context)
    }

    /** VpnCoreService holds its socket whenever it runs, in whichever process asks.  */
    fun running(): kotlin.Boolean {
        synchronized(STATUS_PROBE_LOCK) {
            try {
                LocalSocket(LocalSocket.SOCKET_DGRAM).use { probe ->
                    probe.bind(LocalSocketAddress(ALIVE_SOCKET, LocalSocketAddress.Namespace.ABSTRACT))
                    return false
                }
            } catch (e: IOException) {
                return true
            }
        }
    }

    // ----- Kernel ------------------------------------------------------------------------------
    /** First line of `mihomo -v`, or "" when the kernel is not bundled or does not run.  */
    fun version(context: Context): String {
        try {
            val output = exec(context, 10, kernel(context).getAbsolutePath(), "-v")
            val newline = output.indexOf('\n')
            return (if (newline < 0) output else output.substring(0, newline)).trim { it <= ' ' }
        } catch (e: IOException) {
            return ""
        }
    }

    /** GEO databases from the payload, unless the kernel already has (possibly newer) ones.  */
    @Throws(IOException::class)
    fun installGeoData(context: Context) {
        val work = workDir(context)
        if (!work.isDirectory() && !work.mkdirs() && !work.isDirectory()) throw IOException(Lang.text(R.string.err_stage_dir))
        for (name in arrayOf<String>("GeoIP.dat", "GeoSite.dat")) {
            val target = File(work, name)
            if (target.isFile()) continue
            val staged = AtomicFiles.stage(target)
            try {
                context.getAssets().open("payload/" + name).use { input ->
                    FileOutputStream(staged).use { output ->
                        val buffer = ByteArray(65536)
                        var count: Int
                        while ((input.read(buffer).also { count = it }) != -1) output.write(buffer, 0, count)
                        output.getFD().sync()
                    }
                }
            } catch (e: IOException) {
                staged.delete()
                continue  // Not bundled: mihomo downloads it itself.
            }
            try {
                AtomicFiles.replace(staged, target)
            } finally {
                staged.delete()
            }
        }
    }

    /**
     * Checks a profile with the bundled kernel, the way the chosen mode runs it (VPN mode
     * rewrites its tun block), then makes it the profile, keeping a .bak. Returns test output.
     */
    @Throws(IOException::class)
    fun installProfile(context: Context, source: InputStream, vpn: kotlin.Boolean): String {
        return installProfile(context, source, vpn, profile(context), true)
    }

    /**
     * Checks a profile with the bundled kernel and saves it as `store`, keeping a backup.
     * With `activate` it also becomes the shared profile both modes run, and the runtime
     * copy is regenerated; otherwise only the saved copy changes.
     */
    @Synchronized
    @Throws(IOException::class)
    fun installProfile(
        context: Context, source: InputStream, vpn: kotlin.Boolean,
        store: File, activate: kotlin.Boolean
    ): String {
        val dir = dir(context)
        if (!dir.isDirectory() && !dir.mkdirs()) throw IOException(Lang.text(R.string.err_stage_dir))
        val storeDir = store.getParentFile()
        if (storeDir != null && !storeDir.isDirectory() && !storeDir.mkdirs()) throw IOException(Lang.text(R.string.err_stage_dir))
        installGeoData(context)
        val current = profile(context)
        val staged = AtomicFiles.stage(store)
        val test = AtomicFiles.stage(File(dir, "config.test.yaml"))
        try {
            FileOutputStream(staged).use { output ->
                val buffer = ByteArray(16384)
                var total: Long = 0
                var count: Int
                while ((source.read(buffer).also { count = it }) != -1) {
                    total += count.toLong()
                    if (total > 32L * 1024 * 1024) throw IOException(Lang.text(R.string.err_profile_large))
                    output.write(buffer, 0, count)
                }
                output.getFD().sync()
            }
            if (staged.length() == 0L) throw IOException(Lang.text(R.string.err_profile_empty))
            prepareProfile(context, staged, test, vpn)
            val output: String
            try {
                output = exec(
                    context, 120, kernel(context).getAbsolutePath(), "-t",
                    "-d", workDir(context).getAbsolutePath(), "-f", test.getAbsolutePath()
                )
            } catch (e: ExecException) {
                throw IOException(Lang.text(R.string.err_profile_test, tail(e.output, 8)), e)
            }
            AtomicFiles.replaceWithBackup(staged, store)
            if (activate && store != current) {
                val shared = AtomicFiles.stage(current)
                try {
                    copyFile(store, shared)
                    AtomicFiles.replaceWithBackup(shared, current)
                } finally {
                    shared.delete()
                }
            }
            if (activate) {
                writeRuntime(context, vpn)
                ServiceWidget.refresh(context)
            }
            return tail(output, 8)
        } finally {
            staged.delete()
            test.delete()
        }
    }

    /**
     * Puts a saved profile in use without running the full kernel check again: it was checked
     * when it was saved. It is still adapted for the current mode first, so a profile the
     * current settings can't run is refused before the shared one changes.
     */
    @Synchronized
    @Throws(IOException::class)
    fun useStoredProfile(context: Context, store: File, override: File?, vpn: kotlin.Boolean) {
        val dir = dir(context)
        if (!dir.isDirectory() && !dir.mkdirs()) throw IOException(Lang.text(R.string.err_stage_dir))
        installGeoData(context)
        val test = AtomicFiles.stage(File(dir, "config.test.yaml"))
        val current = profile(context)
        val shared = AtomicFiles.stage(current)
        try {
            prepareProfile(context, store, test, vpn, override)
            copyFile(store, shared)
            AtomicFiles.replaceWithBackup(shared, current)
            shareOverride(context, override)
            writeRuntime(context, vpn)
            ServiceWidget.refresh(context)
        } finally {
            test.delete()
            shared.delete()
        }
    }

    @Throws(IOException::class)
    private fun copyFile(from: File, to: File) {
        FileInputStream(from).use { input ->
            FileOutputStream(to).use { output ->
                val buffer = ByteArray(16384)
                var count: Int
                while ((input.read(buffer).also { count = it }) != -1) output.write(buffer, 0, count)
                output.getFD().sync()
            }
        }
    }

    /** Regenerates config.yaml from the VPN profile and returns the profile's controller.  */
    @Throws(IOException::class)
    fun writeRuntime(context: Context): ControllerInfo {
        return writeRuntime(context, true)
    }

    @Throws(IOException::class)
    fun writeRuntime(context: Context, vpn: kotlin.Boolean): ControllerInfo {
        val output = if (vpn) runtime(context) else rootRuntime(context)
        prepareProfile(context, profile(context), output, vpn)
        return controller(read(output, 32 * 1024 * 1024))
    }

    @Throws(IOException::class)
    fun writeLaunchConfig(context: Context, tun: kotlin.Boolean): ControllerInfo {
        val output = launchConfig(context)
        prepareProfile(context, profile(context), output, true, tun = tun)
        return controller(read(output, 32 * 1024 * 1024))
    }

    @Throws(IOException::class)
    /** The override the profile in use runs with; absent when it has none.  */
    fun overrideFile(context: Context): File {
        return File(storage(context), "profile-override.yaml")
    }

    /** Checks `store` with `override` laid over it, exactly as it would run.  */
    @Synchronized
    @Throws(IOException::class)
    fun testProfile(context: Context, store: File, override: File?, vpn: kotlin.Boolean) {
        val dir = dir(context)
        if (!dir.isDirectory() && !dir.mkdirs()) throw IOException(Lang.text(R.string.err_stage_dir))
        installGeoData(context)
        val test = AtomicFiles.stage(File(dir, "config.test.yaml"))
        try {
            prepareProfile(context, store, test, vpn, override)
            try {
                exec(
                    context, 120, kernel(context).getAbsolutePath(), "-t",
                    "-d", workDir(context).getAbsolutePath(), "-f", test.getAbsolutePath()
                )
            } catch (e: ExecException) {
                throw IOException(Lang.text(R.string.err_profile_test, tail(e.output, 8)), e)
            }
        } finally {
            test.delete()
        }
    }

    /** Makes `override` (null or missing: none) the one in use and regenerates the runtime copy.  */
    @Synchronized
    @Throws(IOException::class)
    fun useOverride(context: Context, override: File?, vpn: kotlin.Boolean) {
        shareOverride(context, override)
        writeRuntime(context, vpn)
    }

    private fun shareOverride(context: Context, override: File?) {
        val shared = overrideFile(context)
        if (override == null || !override.isFile()) {
            shared.delete()
            return
        }
        val staged = AtomicFiles.stage(shared)
        try {
            copyFile(override, staged)
            AtomicFiles.replace(staged, shared)
        } finally {
            staged.delete()
        }
    }

    private fun prepareProfile(
        context: Context, input: File, output: File, vpn: kotlin.Boolean,
        override: File? = overrideFile(context), tun: kotlin.Boolean = true
    ) {
        val staged = AtomicFiles.stage(output)
        val env: MutableMap<String?, String?> = HashMap<String?, String?>()
        env.put("MIHOMOD_PREPARE_INPUT", input.getAbsolutePath())
        env.put("MIHOMOD_PREPARE_OUTPUT", staged.getAbsolutePath())
        env.put("MIHOMOD_PREPARE_MODE", if (vpn) "vpn" else "root")
        env.put("MIHOMOD_PREPARE_DEFAULTS", if (compatibilityDefaults(context)) "1" else "0")
        env.put("MIHOMOD_PREPARE_STACK", vpnStack(context))
        env.put("MIHOMOD_PREPARE_DNS_HIJACK", if (vpnDnsHijack(context)) "1" else "0")
        env.put("MIHOMOD_PREPARE_IPV6", if (vpnIpv6(context)) "1" else "0")
        env.put("MIHOMOD_PREPARE_TUN", if (tun) "1" else "0")
        if (override != null && override.length() > 0) env.put("MIHOMOD_PREPARE_OVERRIDE", override.getAbsolutePath())
        val geox = geoX(context)
        if (geox.length() > 0) env.put("MIHOMOD_PREPARE_GEOX", geox.toString())
        try {
            try {
                exec(context, 30, env, kernel(context).getAbsolutePath(), "-v")
            } catch (e: ExecException) {
                // The compiler explains what it rejected; a bare "exit 1" would hide that.
                throw IOException(Lang.text(R.string.err_profile_test, tail(e.output, 8)), e)
            }
            if (staged.length() == 0L) throw IOException(Lang.text(R.string.vpn_bridge_required))
            AtomicFiles.replace(staged, output)
        } finally {
            staged.delete()
        }
    }

    @Throws(IOException::class)
    fun hasBridge(context: Context): kotlin.Boolean {
        return exec(
            context, 10, Collections.singletonMap<String?, String?>("MIHOMOD_CAPABILITIES", "1"),
            kernel(context).getAbsolutePath(), "-v"
        ).contains("mihomod-bridge-v1")
    }

    /** What the bridge notification reads, as mihomod writes it in root mode.  */
    @Throws(IOException::class)
    fun writePanel(context: Context, controller: ControllerInfo) {
        try {
            write(
                File(context.getFilesDir(), "panel.json"), JSONObject()
                    .put("base_url", "https://metacubex.github.io/metacubexd")
                    .put("hostname", "127.0.0.1")
                    .put("port", controller.port)
                    .put("secret", controller.secret)
                    .put("refresh_interval_ms", 2000).toString()
            )
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    // ----- Profile rewriting -------------------------------------------------------------------
    /** The key of a top-level mapping entry, or null for anything indented, a list or a comment.  */
    private fun topLevelKey(line: String): String? {
        if (line.isEmpty()) return null
        val first = line.get(0)
        if (Character.isWhitespace(first) || first == '#' || first == '-') return null
        val colon = line.indexOf(':')
        if (colon <= 0) return null
        var key = line.substring(0, colon).trim { it <= ' ' }
        if (key.length >= 2 && (key.get(0) == '"' || key.get(0) == '\'')
            && key.get(key.length - 1) == key.get(0)
        ) key = key.substring(1, key.length - 1)
        return key
    }

    /** external-controller and secret from a profile's top-level lines.  */
    fun controller(profile: String): ControllerInfo {
        var address: String? = null
        var secret = ""
        for (line in profile.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()) {
            val key = topLevelKey(line)
            if (key == null) continue
            val value = yamlScalar(line.substring(line.indexOf(':') + 1))
            if (key == "external-controller") address = value
            else if (key == "secret") secret = value
        }
        var port = 9090
        if (address != null && !address.isEmpty()) {
            val colon = address.lastIndexOf(':')
            try {
                if (colon >= 0) port = address.substring(colon + 1).toInt()
            } catch (ignored: NumberFormatException) {
            }
        }
        if (port < 1 || port > 65535) port = 9090
        return ControllerInfo(if (address == null || address.isEmpty()) null else address, port, secret)
    }

    /** Enough YAML for a one-line scalar: quotes and trailing comments.  */
    fun yamlScalar(raw: String): String {
        var value = raw.trim { it <= ' ' }
        if (value.startsWith("\"")) {
            val out = StringBuilder()
            var i = 1
            while (i < value.length) {
                val ch = value.get(i)
                if (ch == '\\' && i + 1 < value.length) {
                    out.append(value.get(++i))
                } else if (ch == '"') {
                    break
                } else {
                    out.append(ch)
                }
                i++
            }
            return out.toString()
        }
        if (value.startsWith("'")) {
            var end = value.indexOf('\'', 1)
            while (end >= 0 && end + 1 < value.length && value.get(end + 1) == '\'') end = value.indexOf('\'', end + 2)
            return (if (end < 0) value.substring(1) else value.substring(1, end)).replace("''", "'")
        }
        val comment = value.indexOf(" #")
        if (comment >= 0) value = value.substring(0, comment)
        return if (value.trim { it <= ' ' }.lowercase() == "null") "" else value.trim { it <= ' ' }
    }

    /** Runs a command with stderr merged; a non-zero exit throws with the output attached.  */
    @Throws(IOException::class)
    fun exec(context: Context, timeoutSeconds: Int, vararg command: String?): String {
        return exec(context, timeoutSeconds, mutableMapOf<String?, String?>(), *command)
    }

    @Throws(IOException::class)
    private fun exec(
        context: Context, timeoutSeconds: Int, env: MutableMap<String?, String?>,
        vararg command: String?
    ): String {
        val builder = ProcessBuilder(*command).directory(context.getCacheDir()).redirectErrorStream(true)
        builder.environment().putAll(env)
        val process = builder.start()
        val output = ByteArrayOutputStream()
        val reader = Thread(Runnable {
            try {
                process.getInputStream().use { input ->
                    val buffer = ByteArray(4096)
                    var count: Int
                    while ((input.read(buffer).also { count = it }) != -1) {
                        synchronized(output) {
                            if (output.size() < 1024 * 1024) output.write(buffer, 0, count)
                        }
                    }
                }
            } catch (ignored: IOException) {
            }
        }, "vpn-exec-output")
        reader.start()
        try {
            if (!process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw IOException(Lang.text(R.string.err_command_timeout))
            }
            reader.join(2000)
        } catch (e: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
            throw IOException(Lang.text(R.string.err_command_interrupted), e)
        }
        val text: String
        synchronized(output) {
            text = String(output.toByteArray(), StandardCharsets.UTF_8)
        }
        if (process.exitValue() != 0) throw ExecException("exit " + process.exitValue(), text)
        return text
    }

    fun tail(text: String, lines: Int): String {
        val all = text.trim { it <= ' ' }.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
        val out = StringBuilder()
        for (i in max(0, all.size - lines)..<all.size) {
            if (out.length > 0) out.append('\n')
            out.append(all[i])
        }
        return out.toString()
    }

    @Throws(IOException::class)
    fun read(file: File, limit: Int): String {
        FileInputStream(file).use { input ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            var count: Int
            while ((input.read(buffer).also { count = it }) != -1) {
                if (bytes.size() + count > limit) throw IOException(Lang.text(R.string.err_file_large))
                bytes.write(buffer, 0, count)
            }
            return String(bytes.toByteArray(), StandardCharsets.UTF_8)
        }
    }

    /** Writes through a .new file and a rename, so readers never see half a file.  */
    @Throws(IOException::class)
    fun write(file: File, text: String) {
        AtomicFiles.write(file, text)
    }

    /** The controller address and secret of a profile.  */
    class ControllerInfo internal constructor(
        /** As written in the profile; null when the profile has none.  */
        val address: String?, val port: Int, val secret: String
    )

    // ----- Files and processes -----------------------------------------------------------------
    internal class ExecException(message: String, val output: String) : IOException(message)
}
