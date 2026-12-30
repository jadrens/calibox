package dev.calibox.android

import android.content.Context
import android.util.Log
import dev.calibox.android.app.ServiceWidget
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
 * kernel itself under [VpnCoreService] instead of caliboxd running it from /data/adb. The
 * kernel is executed from the native library directory, the only place Android lets an app
 * execute files from.
 *
 * Files live in device-protected storage: it is readable before the first unlock after a
 * reboot, when caliboxd's boot start or an always-on VPN may already need the profile.
 */
object VpnCore {
    /** The descriptor the launcher puts the TUN on; the generated profile points calibox-core at it.  */
    const val TUN_FD: Int = 3
    const val MTU: Int = 1500
    const val TUN_ADDRESS4: String = "172.19.0.1"
    const val TUN_ADDRESS6: String = "fdfe:dcba:9876::1"
    const val TUN_DNS: String = "172.19.0.2"

    /** Held by VpnCoreService while it runs, like StatusService's alive socket for caliboxd.  */
    const val DEFAULT_CONTROLLER: String = "127.0.0.1:9090"
    private val STATUS_PROBE_LOCK = Any()

    fun vpnLockFile(context: Context): File =
        File(context.noBackupFilesDir, "vpn.lock")

    /**
     * The one profile, for both modes: the app reads and replaces it without root, and caliboxd
     * (as root) runs it from here. config.json's default "profile" points at this path.
     */
    const val PROFILE_PATH: String = "/data/user_de/0/dev.calibox.tsu/files/clash_profile.yaml"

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
        return File(dir(context), "calibox.log")
    }

    /** calibox.log and its rotated copies, oldest first.  */
    fun logFiles(context: Context): List<File> {
        val log = log(context)
        return (LOG_BACKUPS downTo 1).map { File(log.path + "." + it) } + log
    }

    /**
     * Keeps calibox.log under 2 MiB with five older copies, like the root daemon. The kernel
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

    /** The check downloads rule databases that are missing, which takes a while on a slow network. */
    private const val CHECK_SECONDS = 600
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
        return running(context) && tunFile(context).isFile()
    }

    fun startedAtMillis(context: Context): Long {
        if (!running(context)) return 0L
        val tun = tunFile(context)
        if (tun.isFile()) { val m = tun.lastModified(); if (m > 0L) return m }
        val ready = readyFile(context)
        if (ready.isFile()) { val m = ready.lastModified(); if (m > 0L) return m }
        return 0L
    }

    fun markTun(context: Context, on: Boolean) {
        val file = tunFile(context)
        val changed = if (on) file.createNewFile() else file.delete()
        if (changed) {
            ServiceWidget.refresh(context)
            TunTileService.requestRefresh(context)
        }
    }

    private fun desiredFile(context: Context): File = File(dir(context), "vpn-desired")

    // No preference yet permits the first system Always-on start.
    fun vpnDesired(context: Context): Boolean? {
        val file = desiredFile(context)
        if (!file.exists()) return null
        return try { file.readText().trim() == "1" } catch (_: IOException) { false }
    }

    @Synchronized
    fun setVpnDesired(context: Context, desired: Boolean) {
        if (vpnDesired(context) == desired) return
        try {
            write(desiredFile(context), if (desired) "1" else "0")
        } catch (e: IOException) {
            Log.w("CaliboxVpn", "updating vpn desired state failed", e)
        }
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

    private val OPTIONS_CACHE_LOCK = Any()
    private var cachedOptionsPath: String? = null
    private var cachedOptionsMtime: Long = -2L
    private var cachedOptionsLength: Long = -2L
    private var cachedOptionsObj: JSONObject? = null

    private fun optionsFile(context: Context): File {
        return File(storage(context), "profile-options.json")
    }

    /** Readers fall back to defaults; a damaged file is left alone for the writers to report.  */
    fun options(context: Context): JSONObject {
        val file = optionsFile(context)
        val path = file.getAbsolutePath()
        val exists = file.isFile()
        val mtime = if (exists) file.lastModified() else -1L
        val len = if (exists) file.length() else -1L
        synchronized(OPTIONS_CACHE_LOCK) {
            if (path == cachedOptionsPath && mtime == cachedOptionsMtime && len == cachedOptionsLength) {
                cachedOptionsObj?.let { return it }
            }
        }
        if (!exists) {
            val empty = JSONObject()
            synchronized(OPTIONS_CACHE_LOCK) {
                cachedOptionsPath = path
                cachedOptionsMtime = -1L
                cachedOptionsLength = -1L
                cachedOptionsObj = empty
            }
            return empty
        }
        try {
            val loaded = storedOptions(context)
            synchronized(OPTIONS_CACHE_LOCK) {
                cachedOptionsPath = path
                cachedOptionsMtime = file.lastModified()
                cachedOptionsLength = file.length()
                cachedOptionsObj = loaded
            }
            return loaded
        } catch (e: IOException) {
            Log.w("CaliboxVpn", "profile options unreadable", e)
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
        val value = options(context).optString("vpn-stack", "smoltcp").trim().lowercase()
        return when (value) {
            "system", "mixed", "smoltcp" -> value
            "gvisor" -> "smoltcp"
            else -> "smoltcp"
        }
    }

    fun rootTun(context: Context): Boolean {
        return options(context).optBoolean("root-tun", true)
    }

    fun rootStack(context: Context): String {
        val value = options(context).optString("root-stack", "").trim().lowercase()
        return when (value) {
            "system", "mixed", "smoltcp" -> value
            "gvisor" -> "smoltcp"
            else -> ""
        }
    }

    /** VPN routes leave private, link-local and multicast addresses on the local network.  */
    fun vpnBypassPrivate(context: Context): Boolean = options(context).optBoolean("vpn-bypass-private", false)

    /** calibox-core answers DNS sent to any server, not only the VPN's own resolver.  */
    fun vpnDnsHijack(context: Context): Boolean = options(context).optBoolean("vpn-dns-hijack", true)

    /** IPv6 is routed into the VPN; off, the VPN has no IPv6 and apps use IPv4.  */
    fun vpnIpv6(context: Context): Boolean = options(context).optBoolean("vpn-ipv6", true)

    /** Non-root VPN auto-start on boot and package upgrade; off by default. */
    fun vpnBootStart(context: Context): Boolean = options(context).optBoolean("vpn-boot-start", false)

    /** Where GEO data is downloaded from: a preset name, "custom", or "profile" for no override.  */
    fun geoProvider(context: Context): String {
        return options(context).optString("geo-provider", "profile")
    }

    /** The geox-url entries that replace the profile's own; empty when none are set.  */
    fun geoX(context: Context): JSONObject {
        val stored = options(context).optJSONObject("geox-url")
        val result = JSONObject()
        if (stored == null) return result
        for (key in arrayOf<String>("geoip", "geosite")) {
            val value = stored.optString(key, "").trim { it <= ' ' }
            if (value.isEmpty()) continue
            try {
                result.put(key, value)
            } catch (ignored: JSONException) {
            }
        }
        return result
    }

    /** Optional selective traffic-stats overrides stored in profile-options.json. */
    fun statsOptionsJson(context: Context): JSONObject {
        val stored = options(context)
        val out = JSONObject()
        val keys = arrayOf(
            "stats-persist" to "persist",
            "stats-users" to "users",
            "stats-connections" to "connections",
            "stats-apps" to "apps",
            "stats-history" to "history"
        )
        for ((optKey, jsonKey) in keys) {
            if (stored.has(optKey) && !stored.isNull(optKey)) {
                try {
                    out.put(jsonKey, stored.getBoolean(optKey))
                } catch (_: JSONException) {
                }
            }
        }
        return out
    }

    /** Optional runtime persistence (config.db) override stored in profile-options.json; null preserves YAML/config.db default. */
    fun persistRuntimeConfigOption(context: Context): kotlin.Boolean? {
        val stored = options(context)
        if (!stored.has("persist-runtime-config") || stored.isNull("persist-runtime-config")) return null
        return try {
            stored.getBoolean("persist-runtime-config")
        } catch (_: JSONException) {
            null
        }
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
        val file = optionsFile(context)
        val serialized = options.toString()
        write(file, serialized)
        updateOptionsCache(file, serialized)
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
        val file = optionsFile(context)
        val serialized = options.toString()
        write(file, serialized)
        updateOptionsCache(file, serialized)
    }

    private fun updateOptionsCache(file: File, serialized: String) {
        try {
            val parsed = JSONObject(serialized)
            synchronized(OPTIONS_CACHE_LOCK) {
                cachedOptionsPath = file.getAbsolutePath()
                cachedOptionsMtime = file.lastModified()
                cachedOptionsLength = file.length()
                cachedOptionsObj = parsed
            }
        } catch (_: JSONException) {
        }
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
        return File(context.getApplicationInfo().nativeLibraryDir, "libcalibox.so")
    }

    fun launcher(context: Context): File {
        return File(context.getApplicationInfo().nativeLibraryDir, "libvpnexec.so")
    }

    // ----- Run mode ----------------------------------------------------------------------------
    private val MODE_CACHE_LOCK = Any()
    private var cachedModeValid = false
    private var cachedModePath: String? = null
    private var cachedModeMtime: Long = -2L
    private var cachedModeLength: Long = -2L
    private var cachedModeValue: kotlin.Boolean? = null

    private fun modeFile(context: Context): File {
        return File(context.getFilesDir(), "run_mode")
    }

    /**
     * TRUE for VPN mode, FALSE for the root daemon, null before either was chosen. A file
     * rather than SharedPreferences, because the :service process reads it too.
     */
    fun mode(context: Context): kotlin.Boolean? {
        val file = modeFile(context)
        val path = file.getAbsolutePath()
        val exists = file.isFile()
        val mtime = if (exists) file.lastModified() else -1L
        val len = if (exists) file.length() else -1L
        synchronized(MODE_CACHE_LOCK) {
            if (cachedModeValid && path == cachedModePath && mtime == cachedModeMtime && len == cachedModeLength) {
                return cachedModeValue
            }
        }
        var parsed: kotlin.Boolean? = null
        if (exists) {
            try {
                val value = read(file, 64).trim { it <= ' ' }
                if (value == "vpn") parsed = true
                else if (value == "root") parsed = false
            } catch (ignored: IOException) {
            }
        }
        synchronized(MODE_CACHE_LOCK) {
            cachedModeValid = true
            cachedModePath = path
            cachedModeMtime = if (file.isFile()) file.lastModified() else -1L
            cachedModeLength = if (file.isFile()) file.length() else -1L
            cachedModeValue = parsed
        }
        return parsed
    }

    fun vpnMode(context: Context): kotlin.Boolean {
        return true == mode(context)
    }

    @Throws(IOException::class)
    fun setMode(context: Context, vpn: kotlin.Boolean) {
        val file = modeFile(context)
        write(file, if (vpn) "vpn\n" else "root\n")
        synchronized(MODE_CACHE_LOCK) {
            cachedModeValid = true
            cachedModePath = file.getAbsolutePath()
            cachedModeMtime = file.lastModified()
            cachedModeLength = file.length()
            cachedModeValue = vpn
        }
        ServiceWidget.refresh(context)
        TunTileService.requestRefresh(context)
    }

    /** VpnCoreService holds an exclusive lock on vpn.lock while running.  */
    fun running(context: Context): kotlin.Boolean {
        if (VpnCoreService.localLockHeld) return true
        synchronized(STATUS_PROBE_LOCK) {
            val file = vpnLockFile(context)
            if (!file.isFile()) return false
            return try {
                RandomAccessFile(file, "rw").use { raf ->
                    raf.channel.use { ch ->
                        val lock = ch.tryLock()
                        if (lock == null) true else { lock.release(); false }
                    }
                }
            } catch (_: java.nio.channels.OverlappingFileLockException) {
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    // ----- Kernel ------------------------------------------------------------------------------
    /** First line of `calibox-core -V`, or "" when the kernel is not bundled or does not run.  */
    fun version(context: Context): String {
        try {
            val output = exec(context, 10, kernel(context).getAbsolutePath(), "-V")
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
                continue  // Not bundled: calibox-core downloads it itself.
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
        return installProfile(context, source, vpn, profile(context), true, overrideFile(context))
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
        store: File, activate: kotlin.Boolean, override: File? = null
    ): String {
        val dir = dir(context)
        if (!dir.isDirectory() && !dir.mkdirs()) throw IOException(Lang.text(R.string.err_stage_dir))
        val storeDir = store.getParentFile()
        if (storeDir != null && !storeDir.isDirectory() && !storeDir.mkdirs()) throw IOException(Lang.text(R.string.err_stage_dir))
        installGeoData(context)
        val current = profile(context)
        val staged = AtomicFiles.stage(store)
        val test = File(dir, "config.test.${System.nanoTime()}.yaml")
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
            prepareProfile(context, staged, test, vpn, override)
            val checkStampFile = profileCheckStampFile(context)
            val checkStamp = ProfileCheckCache.buildCheckStamp(test, kernel(context), workDir(context))
            val output: String
            if (ProfileCheckCache.isVerified(checkStampFile, checkStamp)) {
                output = ""
            } else {
                try {
                    output = exec(
                        context, CHECK_SECONDS, kernel(context).getAbsolutePath(), "-t",
                        "-d", workDir(context).getAbsolutePath(), "-c", test.getAbsolutePath()
                    )
                } catch (e: ExecException) {
                    ProfileCheckCache.clearVerified(checkStampFile)
                    throw IOException(Lang.text(R.string.err_profile_test, tail(e.output, 32)), e)
                }
                ProfileCheckCache.recordVerified(checkStampFile, checkStamp)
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
                shareOverride(context, override)
                AtomicFiles.replace(test, if (vpn) runtime(context) else rootRuntime(context))
                ServiceWidget.refresh(context)
            }
            return tail(output, 8)
        } finally {
            staged.delete()
            test.delete()
        }
    }

    class AddedNodes(val yaml: ByteArray, val count: Int, val group: String, val warnings: List<String>)

    /**
     * The content of `store` with the nodes of the share links added by the kernel, which drops
     * its comments. Nothing is saved yet.
     */
    @Throws(IOException::class)
    fun addNodes(context: Context, store: File, links: String): AddedNodes {
        val dir = dir(context)
        if (!dir.isDirectory() && !dir.mkdirs()) throw IOException(Lang.text(R.string.err_stage_dir))
        val input = File(dir, "nodes.${System.nanoTime()}.txt")
        val output = File(input.path + ".yaml")
        try {
            write(input, links)
            val text = try {
                exec(
                    context, CHECK_SECONDS, kernel(context).getAbsolutePath(), "add-nodes", "--json",
                    "-o", output.getAbsolutePath(), store.getAbsolutePath(), input.getAbsolutePath()
                )
            } catch (e: ExecException) {
                throw IOException(tail(e.output, 8).removePrefix("Error: "), e)
            }
            val json = JSONObject(text.lines().last { it.startsWith("{") })
            val warnings = json.getJSONArray("warnings")
            return AddedNodes(
                output.readBytes(), json.getJSONArray("nodes").length(),
                if (json.isNull("group")) "" else json.getString("group"),
                List(warnings.length()) { warnings.getString(it) }
            )
        } finally {
            input.delete()
            output.delete()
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
        val test = File(dir, "config.test.${System.nanoTime()}.yaml")
        val current = profile(context)
        val shared = AtomicFiles.stage(current)
        try {
            prepareProfile(context, store, test, vpn, override)
            copyFile(store, shared)
            AtomicFiles.replaceWithBackup(shared, current)
            shareOverride(context, override)
            AtomicFiles.replace(test, if (vpn) runtime(context) else rootRuntime(context))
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
        return controller(output)
    }

    private fun fileStamp(file: File?): String {
        return ProfileCheckCache.fileStamp(file)
    }

    private fun geoFiles(context: Context): String {
        return ProfileCheckCache.geoStamp(workDir(context))
    }

    private fun profileCheckStampFile(context: Context): File {
        return File(dir(context), "profile_check.stamp")
    }

    @Throws(IOException::class)
    fun writeLaunchConfig(context: Context, tun: kotlin.Boolean): ControllerInfo {
        val output = launchConfig(context)
        val input = profile(context)
        val override = overrideFile(context)
        val stamp = listOf(
            "in=${fileStamp(input)}",
            "ov=${fileStamp(override)}",
            "opt=${fileStamp(optionsFile(context))}",
            "bin=${fileStamp(kernel(context))}",
            // Without its databases the profile is prepared again, which downloads them.
            "geo=${geoFiles(context)}",
            "tun=${if (tun) 1 else 0}"
        ).joinToString("|")
        val stampFile = File(dir(context), "launch_config.stamp")
        if (output.isFile() && output.length() > 0L) {
            val cached = try {
                read(stampFile, 4096).trim()
            } catch (_: IOException) {
                ""
            }
            if (cached == stamp) {
                return controller(output)
            }
        }
        prepareProfile(context, input, output, true, tun = tun)
        try {
            write(stampFile, stamp)
        } catch (_: IOException) {
        }
        return controller(output)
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
        val test = File(dir, "config.test.${System.nanoTime()}.yaml")
        try {
            prepareProfile(context, store, test, vpn, override)
            val checkStampFile = profileCheckStampFile(context)
            val checkStamp = ProfileCheckCache.buildCheckStamp(test, kernel(context), workDir(context))
            if (!ProfileCheckCache.isVerified(checkStampFile, checkStamp)) {
                try {
                    exec(
                        context, CHECK_SECONDS, kernel(context).getAbsolutePath(), "-t",
                        "-d", workDir(context).getAbsolutePath(), "-c", test.getAbsolutePath()
                    )
                } catch (e: ExecException) {
                    ProfileCheckCache.clearVerified(checkStampFile)
                    throw IOException(Lang.text(R.string.err_profile_test, tail(e.output, 32)), e)
                }
                ProfileCheckCache.recordVerified(checkStampFile, checkStamp)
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
        if (override == shared) return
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
        env.put("CALIBOX_PREPARE_INPUT", input.getAbsolutePath())
        env.put("CALIBOX_PREPARE_OUTPUT", staged.getAbsolutePath())
        env.put("CALIBOX_PREPARE_WORKDIR", workDir(context).getAbsolutePath())
        env.put("CALIBOX_PREPARE_MODE", if (vpn) "vpn" else "root")
        env.put("CALIBOX_PREPARE_DEFAULTS", if (compatibilityDefaults(context)) "1" else "0")
        if (vpn) {
            env.put("CALIBOX_PREPARE_STACK", vpnStack(context))
            env.put("CALIBOX_PREPARE_TUN", if (tun) "1" else "0")
        } else {
            val stack = rootStack(context)
            if (stack.isNotEmpty()) env.put("CALIBOX_PREPARE_STACK", stack)
            env.put("CALIBOX_PREPARE_TUN", if (rootTun(context)) "1" else "0")
        }
        env.put("CALIBOX_PREPARE_DNS_HIJACK", if (vpnDnsHijack(context)) "1" else "0")
        env.put("CALIBOX_PREPARE_IPV6", if (vpnIpv6(context)) "1" else "0")
        if (override != null && override.length() > 0) env.put("CALIBOX_PREPARE_OVERRIDE", override.getAbsolutePath())
        val geox = geoX(context)
        if (geox.length() > 0) env.put("CALIBOX_PREPARE_GEOX", geox.toString())
        val stats = statsOptionsJson(context)
        if (stats.length() > 0) env.put("CALIBOX_PREPARE_STATS", stats.toString())
        persistRuntimeConfigOption(context)?.let { enabled ->
            env.put("CALIBOX_PREPARE_PERSIST_CONFIG", if (enabled) "1" else "0")
        }
        try {
            try {
                exec(context, CHECK_SECONDS, env, kernel(context).getAbsolutePath(), "-V")
            } catch (e: ExecException) {
                // The compiler explains what it rejected; a bare "exit 1" would hide that.
                throw IOException(Lang.text(R.string.err_profile_test, tail(e.output, 32)), e)
            }
            if (staged.length() == 0L) throw IOException(Lang.text(R.string.vpn_core_compat_required))
            enforceRuntimeController(context, staged, vpn)
            AtomicFiles.replace(staged, output)
        } finally {
            staged.delete()
        }
    }

    @kotlin.concurrent.Volatile
    private var vpnSupportCached: kotlin.Boolean? = null

    @Throws(IOException::class)
    fun hasVpnSupport(context: Context): kotlin.Boolean {
        vpnSupportCached?.let { return it }
        val kernelStamp = fileStamp(kernel(context))
        val stampFile = File(dir(context), "core_cap.stamp")
        val cached = try {
            read(stampFile, 512).trim()
        } catch (_: IOException) {
            ""
        }
        if (cached == "$kernelStamp:1") {
            vpnSupportCached = true
            return true
        }
        if (cached == "$kernelStamp:0") {
            vpnSupportCached = false
            return false
        }
        val env: MutableMap<String?, String?> = HashMap<String?, String?>()
        env.put("CALIBOX_CAPABILITIES", "1")
        val output = exec(context, 10, env, kernel(context).getAbsolutePath(), "-V")
        val supported = output.contains("protect,profile-defaults,geox")
        vpnSupportCached = supported
        try {
            write(stampFile, "$kernelStamp:${if (supported) "1" else "0"}")
        } catch (_: IOException) {
        }
        return supported
    }

    /** What StatusService's notification reads, as caliboxd writes it in root mode.  */
    @Throws(IOException::class)
    fun writePanel(context: Context, controller: ControllerInfo) {
        val file = File(context.getFilesDir(), "panel.json")
        var baseUrl = "https://cdash.koi.ci"
        var refreshMs = 2000
        if (file.isFile() && file.length() <= 8192) {
            try {
                val existing = JSONObject(read(file, 8192))
                existing.optString("base_url").takeIf { it.isNotEmpty() }?.let { baseUrl = it }
                existing.optInt("refresh_interval_ms", 0).takeIf { it >= 500 }?.let { refreshMs = it }
            } catch (ignored: Exception) {
            }
        }
        try {
            write(
                file, JSONObject()
                    .put("base_url", baseUrl)
                    .put("hostname", "127.0.0.1")
                    .put("port", controller.port)
                    .put("secret", controller.secret)
                    .put("refresh_interval_ms", refreshMs).toString()
            )
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    @Throws(IOException::class)
    internal fun enforceRuntimeController(context: Context, file: File, vpn: Boolean) {
        val secret = ControllerSecret.getOrCreate(context)
        val allowLan = try {
            val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
            prefs.getBoolean(dev.calibox.android.app.Prefs.API_ALLOW_LAN, false)
        } catch (_: Exception) {
            false
        }
        val content = read(file, 32 * 1024 * 1024)
        val rewritten = rewriteControllerYaml(content, secret, allowLan, vpn)
        if (rewritten != content) {
            AtomicFiles.write(file, rewritten)
        }
    }

    internal fun rewriteControllerYaml(content: String, secret: String, allowLan: Boolean, vpn: Boolean): String {
        val parsed = ControllerParser.parse(content)
        val port = if (parsed.port in 1..65535) parsed.port else if (vpn) 9090 else 19090
        val host = if (allowLan) "0.0.0.0" else "127.0.0.1"
        val listen = if (host.contains(':')) "[$host]:$port" else "$host:$port"
        val lines = content.split("\n").toMutableList()
        val filtered = ArrayList<String>(lines.size + 6)
        val kept = ArrayList<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()
            if (line.firstOrNull()?.isWhitespace() != true &&
                (trimmed.startsWith("external-controller:") || trimmed.startsWith("secret:") || trimmed.startsWith("api:"))) {
                if (trimmed.startsWith("api:") && !trimmed.contains("{")) {
                    i++
                    var indent = -1
                    var keep = false
                    while (i < lines.size && (lines[i].isBlank() || lines[i].first().isWhitespace())) {
                        val child = lines[i++]
                        if (child.isBlank()) continue
                        val depth = child.length - child.trimStart().length
                        if (indent < 0) indent = depth
                        if (depth <= indent) keep = child.trimStart().substringBefore(':') !in setOf("enable", "listen", "secret")
                        if (keep) kept.add("  " + child.drop(indent))
                    }
                    continue
                }
                i++
                continue
            }
            filtered.add(line)
            i++
        }
        while (filtered.isNotEmpty() && filtered.last().isEmpty()) filtered.removeAt(filtered.lastIndex)
        filtered.add("api:")
        filtered.add("  enable: true")
        filtered.add("  listen: " + yamlScalar(listen))
        filtered.add("  secret: " + yamlScalar(secret))
        filtered.addAll(kept)
        return filtered.joinToString("\n") + "\n"
    }

    // ----- Profile rewriting -------------------------------------------------------------------
    /** api.listen / api.secret (calibox) or external-controller / secret (legacy) from a profile.  */
    fun controller(profile: String): ControllerInfo {
        val parsed = ControllerParser.parse(profile)
        return ControllerInfo(parsed.address, parsed.port, parsed.secret)
    }

    @Throws(IOException::class)
    fun controller(file: File): ControllerInfo {
        val parsed = ControllerParser.parse(file)
        return ControllerInfo(parsed.address, parsed.port, parsed.secret)
    }

    /** Enough YAML for a one-line scalar: quotes and trailing comments.  */
    fun yamlScalar(raw: String): String {
        return ControllerParser.yamlScalar(raw)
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
        builder.environment().put("NO_COLOR", "1")
        val process = builder.start()
        var downloading = false
        val output = ByteArrayOutputStream()
        val reader = Thread(Runnable {
            try {
                process.getInputStream().use { input ->
                    val buffer = ByteArray(4096)
                    val line = ByteArrayOutputStream()
                    var count: Int
                    while ((input.read(buffer).also { count = it }) != -1) {
                        synchronized(output) {
                            if (output.size() < 1024 * 1024) output.write(buffer, 0, count)
                        }
                        for (i in 0 until count) {
                            if (buffer[i] != '\n'.code.toByte()) {
                                if (line.size() < 4096) line.write(buffer[i].toInt())
                                continue
                            }
                            val textLine = line.toString("UTF-8")
                            val parsed = GeoDownload.parse(textLine)
                            if (parsed != null) {
                                downloading = true
                                GeoDownload.report(context, parsed)
                            } else if (downloading && GeoDownload.parseInstalled(textLine) != null) {
                                GeoDownload.report(context, null)
                            }
                            line.reset()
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
        } finally {
            if (downloading) GeoDownload.report(context, null)
        }
        val text: String
        synchronized(output) {
            text = String(output.toByteArray(), StandardCharsets.UTF_8)
        }
        if (process.exitValue() != 0) throw ExecException("exit " + process.exitValue(), text)
        return text
    }

    fun tail(text: String, lines: Int): String {
        return ControllerParser.tail(text, lines)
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
