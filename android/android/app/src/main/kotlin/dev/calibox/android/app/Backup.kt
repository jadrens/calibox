package dev.calibox.android.app

import android.content.Context
import android.util.Base64
import dev.calibox.android.AtomicFiles
import dev.calibox.android.VpnCore
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Android backups: a zip with every profile (and its override), the VPN options and the app
 * settings, plus a manifest of SHA-256 sums checked before anything is restored. The
 * WebDAV password never leaves the device.
 */
internal object Backup {
    const val FORMAT: String = "calibox-android-backup"
    const val VERSION: Int = 1
    const val WEBDAV_URL: String = "webdav_url"
    const val WEBDAV_USER: String = "webdav_user"
    const val WEBDAV_PASSWORD: String = "webdav_password"
    const val WEBDAV_FILE: String = "calibox-android-backup.zip"

    private const val MANIFEST = "manifest.json"
    private const val OPTIONS = "profile-options.json"
    private const val PREFS = "prefs.json"
    private const val LIMIT = 64L * 1024 * 1024
    private val NAME = Regex("^profiles/[A-Za-z0-9_-]+(\\.override)?\\.yaml$|^profiles/profiles\\.json$")
    private val KEPT = setOf(WEBDAV_URL, WEBDAV_USER, WEBDAV_PASSWORD)

    class Contents(val files: Map<String, ByteArray>, val created: Long, val profiles: Int)

    fun export(context: Context): ByteArray {
        val files = LinkedHashMap<String, ByteArray>()
        val dir = ProfileStore.dir(context)
        dir.listFiles()?.sortedBy { it.name }?.forEach {
            val name = "profiles/" + it.name
            if (it.isFile() && NAME.matches(name)) files[name] = it.readBytes()
        }
        val options = File(VpnCore.storage(context), OPTIONS)
        if (options.isFile()) files[OPTIONS] = options.readBytes()
        files[PREFS] = prefs(context).toString(2).toByteArray()
        val sums = JSONObject()
        for ((name, data) in files) sums.put(name, sha256(data))
        val manifest = JSONObject().put("format", FORMAT).put("version", VERSION)
            .put("created", System.currentTimeMillis()).put("files", sums)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(manifest.toString(2).toByteArray())
            for ((name, data) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
            }
        }
        return out.toByteArray()
    }

    /** Reads and checks a backup; nothing on the device changes.  */
    fun read(input: InputStream): Contents {
        val entries = HashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name
                if (name != MANIFEST && name != OPTIONS && name != PREFS && !NAME.matches(name))
                    throw IOException("unexpected file $name")
                if (entries.containsKey(name)) throw IOException("duplicate file $name")
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16384)
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > LIMIT) throw IOException("backup too large")
                    out.write(buffer, 0, count)
                }
                entries[name] = out.toByteArray()
            }
        }
        val manifest = JSONObject(String(entries.remove(MANIFEST) ?: throw IOException("not a calibox backup")))
        if (manifest.optString("format") != FORMAT) throw IOException("not a calibox Android backup")
        if (manifest.optInt("version") > VERSION) throw IOException("backup is from a newer calibox")
        val sums = manifest.getJSONObject("files")
        if (sums.length() != entries.size) throw IOException("backup is incomplete")
        for ((name, data) in entries) {
            if (sums.optString(name) != sha256(data)) throw IOException("checksum mismatch: $name")
        }
        if (!entries.containsKey("profiles/profiles.json")) throw IOException("backup has no profile list")
        val profiles = entries.keys.count { it.endsWith(".yaml") && !it.endsWith(".override.yaml") }
        return Contents(entries, manifest.optLong("created"), profiles)
    }

    /** Replaces profiles, options and settings with the backup's, then puts its active profile in use.  */
    fun restore(context: Context, contents: Contents, vpn: Boolean) {
        val dir = ProfileStore.dir(context)
        val parent = dir.getParentFile()!!
        val staged = File(parent, "profiles.restore")
        val old = File(parent, "profiles.old")
        val options = File(VpnCore.storage(context), OPTIONS)
        val previousOptions = if (options.isFile()) options.readBytes() else null
        var optionsSwapped = false
        var dirSwapped = false

        staged.deleteRecursively()
        old.deleteRecursively()
        try {
            if (!staged.mkdirs()) throw IOException("cannot create $staged")
            for ((name, data) in contents.files) {
                if (!name.startsWith("profiles/")) continue
                File(staged, name.removePrefix("profiles/")).writeBytes(data)
            }
            val profiles = JSONObject(String(contents.files.getValue("profiles/profiles.json")))
            val active = profiles.optString("active", "")
            val store = File(staged, "$active.yaml")

            // Stage the backup's profile-options.json before validating so VpnCore.testProfile
            // tests against the backup's own options rather than the previous device options.
            writeOptionsFile(options, contents.files[OPTIONS])
            optionsSwapped = true

            if (active.isNotEmpty() && store.isFile()) {
                val override = File(staged, "$active.override.yaml")
                VpnCore.testProfile(context, store, if (override.isFile()) override else null, vpn)
            }

            if (dir.exists() && !dir.renameTo(old)) throw IOException("cannot move $dir")
            if (!staged.renameTo(dir)) {
                if (old.exists()) old.renameTo(dir)
                throw IOException("cannot move $staged")
            }
            dirSwapped = true

            contents.files[PREFS]?.let { restorePrefs(context, JSONObject(String(it))) }
            if (active.isNotEmpty() && ProfileStore.file(context, active).isFile()) {
                VpnCore.useStoredProfile(
                    context, ProfileStore.file(context, active), ProfileStore.overrideFile(context, active), vpn
                )
            }

            // Only remove the rollback backup once every step has succeeded.
            old.deleteRecursively()
            ProfileAutoUpdateService.sync(context)
        } catch (e: Exception) {
            if (dirSwapped) {
                dir.deleteRecursively()
                if (old.exists()) old.renameTo(dir)
            }
            if (optionsSwapped) {
                try {
                    writeOptionsFile(options, previousOptions)
                } catch (rollbackError: Exception) {
                    e.addSuppressed(rollbackError)
                }
            }
            throw e
        } finally {
            staged.deleteRecursively()
        }
    }

    @Throws(IOException::class)
    private fun writeOptionsFile(options: File, data: ByteArray?) {
        if (data == null) {
            options.delete()
            return
        }
        val next = AtomicFiles.stage(options)
        try {
            next.writeBytes(data)
            AtomicFiles.replace(next, options)
        } finally {
            next.delete()
        }
    }

    private fun prefs(context: Context): JSONObject {
        val result = JSONObject()
        for ((key, value) in Prefs.get(context).all) {
            if (key in KEPT || value == null) continue
            val type = when (value) {
                is Boolean -> "boolean"
                is Int -> "int"
                is Long -> "long"
                is Float -> "float"
                is Set<*> -> "set"
                else -> "string"
            }
            val stored: Any = if (value is Set<*>) org.json.JSONArray(value.map { it.toString() }) else value
            result.put(key, JSONObject().put("type", type).put("value", stored))
        }
        return result
    }

    private fun restorePrefs(context: Context, values: JSONObject) {
        val prefs = Prefs.get(context)
        val edit = prefs.edit()
        for (key in prefs.all.keys) if (key !in KEPT) edit.remove(key)
        for (key in values.keys()) {
            if (key in KEPT) continue
            val item = values.getJSONObject(key)
            when (item.optString("type")) {
                "boolean" -> edit.putBoolean(key, item.getBoolean("value"))
                "int" -> edit.putInt(key, item.getInt("value"))
                "long" -> edit.putLong(key, item.getLong("value"))
                "float" -> edit.putFloat(key, item.getDouble("value").toFloat())
                "set" -> {
                    val list = item.getJSONArray("value")
                    edit.putStringSet(key, (0 until list.length()).map { list.getString(it) }.toSet())
                }
                else -> edit.putString(key, item.getString("value"))
            }
        }
        edit.commit()
    }

    private fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    // ----- WebDAV ---------------------------------------------------------------------------
    class Dav(val url: String, val user: String, val password: String) {
        fun file(): URL = URL(if (url.endsWith("/")) url + WEBDAV_FILE else "$url/$WEBDAV_FILE")

        fun upload(data: ByteArray) {
            var code = send("PUT", file(), data)
            if (code == 404 || code == 409) {
                send("MKCOL", URL(if (url.endsWith("/")) url else "$url/"), null)
                code = send("PUT", file(), data)
            }
            if (code !in 200..299) throw IOException("WebDAV upload failed: HTTP $code")
        }

        fun download(): ByteArray {
            val connection = open("GET", file())
            try {
                val code = connection.responseCode
                if (code == 404) throw IOException("no backup on the WebDAV server yet")
                if (code !in 200..299) throw IOException("WebDAV download failed: HTTP $code")
                val out = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (out.size() + count > LIMIT) throw IOException("backup too large")
                        out.write(buffer, 0, count)
                    }
                }
                return out.toByteArray()
            } finally {
                connection.disconnect()
            }
        }

        private fun send(method: String, target: URL, data: ByteArray?): Int {
            val connection = open(method, target)
            try {
                if (data != null) {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(data.size)
                    connection.setRequestProperty("Content-Type", "application/zip")
                    connection.outputStream.use { it.write(data) }
                }
                return connection.responseCode
            } finally {
                connection.disconnect()
            }
        }

        private fun open(method: String, target: URL): HttpURLConnection {
            if (target.protocol != "https" && target.protocol != "http") throw IOException("WebDAV needs an http(s) URL")
            if (target.protocol == "http" && (user.isNotEmpty() || password.isNotEmpty()) && !isPrivateOrLoopbackHost(target.host)) {
                throw IOException("WebDAV with credentials requires HTTPS for non-private hosts")
            }
            val connection = target.openConnection() as HttpURLConnection
            if (method == "MKCOL") setMethod(connection, method) else connection.requestMethod = method
            connection.connectTimeout = 20000
            connection.readTimeout = 60000
            if (user.isNotEmpty() || password.isNotEmpty()) {
                val token = Base64.encodeToString("$user:$password".toByteArray(), Base64.NO_WRAP)
                connection.setRequestProperty("Authorization", "Basic $token")
            }
            return connection
        }

        /** HttpURLConnection only accepts the classic verbs; MKCOL is set on the field directly.  */
        private fun setMethod(connection: HttpURLConnection, method: String) {
            try {
                connection.requestMethod = method
            } catch (e: java.net.ProtocolException) {
                val field = HttpURLConnection::class.java.getDeclaredField("method")
                field.isAccessible = true
                field.set(connection, method)
            }
        }
    }

    fun dav(context: Context): Dav {
        val prefs = Prefs.get(context)
        return Dav(
            prefs.getString(WEBDAV_URL, "").orEmpty().trim(),
            prefs.getString(WEBDAV_USER, "").orEmpty(),
            prefs.getString(WEBDAV_PASSWORD, "").orEmpty()
        )
    }

    internal fun isLoopbackHost(host: String?): Boolean =
        host?.trim()?.lowercase()?.removeSurrounding("[", "]") in setOf("localhost", "127.0.0.1", "::1")

    internal fun isPrivateOrLoopbackHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.removeSurrounding("[", "]") ?: return false
        if (isLoopbackHost(h) || h.endsWith(".local")) return true
        val parts = h.split(".")
        if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
            val a = parts[0].toInt(); val b = parts[1].toInt()
            return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
        }
        if (h.contains(":")) {
            return h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80:")
        }
        return false
    }

    fun read(data: ByteArray): Contents = read(ByteArrayInputStream(data))
}
