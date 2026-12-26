package dev.calibox.android.app

import android.content.Context
import dev.calibox.android.AtomicFiles
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlin.math.min

/**
 * Saved profiles on disk: files/profiles/profiles.json for the list and one YAML per profile,
 * in device-protected storage like the shared profile. Headers can hold tokens, so the list
 * stays in the app's private storage and is never logged.
 */
internal object ProfileStore {
    fun dir(context: Context): File {
        return File(context.createDeviceProtectedStorageContext().getFilesDir(), "profiles")
    }

    fun file(context: Context, id: String?): File {
        return File(dir(context), id + ".yaml")
    }

    /** The YAML laid over a profile when it runs; absent when it has none.  */
    fun overrideFile(context: Context, id: String?): File {
        return File(dir(context), id + ".override.yaml")
    }

    private fun index(context: Context): File {
        return File(dir(context), "profiles.json")
    }

    /**
     * Reads the list. A profile already installed (from before there were several, or put there
     * by the root migration) is adopted as the profile in use, with the old subscription settings.
     */
    @Synchronized
    @Throws(IOException::class)
    fun load(context: Context): Profiles {
        val profiles = read(context)
        val shared = VpnCore.profile(context)
        if (profiles.active() == null && shared.isFile()) {
            adopt(context, profiles, shared)
        } else if (!shared.isFile()) {
            healSharedProfile(context, profiles, shared)
        }
        return profiles
    }

    /**
     * Restores the shared `clash_profile.yaml` (and its override) from the active saved profile
     * whenever the shared file is missing on disk.
     */
    @Synchronized
    fun ensureSharedProfile(context: Context): File {
        val shared = VpnCore.profile(context)
        if (!shared.isFile()) {
            try {
                load(context)
            } catch (_: IOException) {
            }
        }
        return shared
    }

    @Throws(IOException::class)
    private fun healSharedProfile(context: Context, profiles: Profiles, shared: File) {
        var active = profiles.active()
        if (active == null && profiles.list.isNotEmpty()) {
            active = profiles.list[0]
            profiles.active = active.id
            save(context, profiles)
        }
        if (active == null) return
        val stored = file(context, active.id)
        if (!stored.isFile()) return
        copy(stored, shared)
        val override = overrideFile(context, active.id)
        val sharedOverride = VpnCore.overrideFile(context)
        if (override.isFile()) copy(override, sharedOverride) else sharedOverride.delete()
    }

    @Synchronized
    @Throws(IOException::class)
    fun save(context: Context, profiles: Profiles) {
        val dir = dir(context)
        if (!dir.isDirectory() && !dir.mkdirs()) throw IOException(dir.getPath())
        val list = JSONArray()
        try {
            for (entry in profiles.list) {
                list.put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("name", entry.name)
                        .put("url", entry.url)
                        .put("headers", entry.headers)
                        .put("proxyMode", entry.proxyMode)
                        .put("proxy", entry.proxy)
                        .put("updated", entry.updated)
                        .put("interval", entry.interval)
                )
            }
            AtomicFiles.write(
                index(context), JSONObject().put("version", 1)
                    .put("active", profiles.active).put("profiles", list).toString(2)
            )
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    /**
     * Atomically reloads the profile list under ProfileStore's lock, updates the target entry's
     * timestamp, and saves. Returns false if the profile was deleted in the meantime.
     */
    @Synchronized
    @Throws(IOException::class)
    fun markUpdated(context: Context, id: String, updatedAt: Long): Boolean {
        val current = load(context)
        val entry = current.get(id) ?: return false
        entry.updated = updatedAt
        save(context, current)
        return true
    }

    /** Deletes a profile that is not in use, with its file and backup.  */
    @Synchronized
    @Throws(IOException::class)
    fun remove(context: Context, profiles: Profiles, id: String) {
        profiles.remove(id)
        save(context, profiles)
        val file = file(context, id)
        file.delete()
        File(file.getPath() + ".bak").delete()
        overrideFile(context, id).delete()
    }

    @Throws(IOException::class)
    private fun read(context: Context): Profiles {
        val profiles = Profiles()
        val index = index(context)
        if (!index.isFile()) return profiles
        try {
            FileInputStream(index).use { input ->
                val bytes = ByteArray(min(index.length(), (4 * 1024 * 1024).toLong()).toInt())
                var read = 0
                while (read < bytes.size) {
                    val count = input.read(bytes, read, bytes.size - read)
                    if (count < 0) break
                    read += count
                }
                val root = JSONObject(String(bytes, 0, read, StandardCharsets.UTF_8))
                val list = root.optJSONArray("profiles")
                var i = 0
                while (list != null && i < list.length()) {
                    val item = list.getJSONObject(i)
                    val entry = Profiles.Entry()
                    entry.id = item.getString("id")
                    entry.name = item.optString("name", entry.id)
                    entry.url = item.optString("url", "")
                    entry.headers = item.optString("headers", "")
                    entry.proxyMode = item.optString("proxyMode", ProfileDownload.PROXY_DIRECT)
                    entry.proxy = item.optString("proxy", "")
                    entry.updated = item.optLong("updated", 0)
                    entry.interval = item.optInt("interval", 0)
                    // A list entry whose file is gone (cleared storage) is dropped rather than shown.
                    if (file(context, entry.id).isFile()) profiles.list.add(entry)
                    i++
                }
                val active = root.optString("active", "")
                profiles.active = if (profiles.get(active) != null) active else ""
            }
        } catch (e: JSONException) {
            throw IOException(context.getString(R.string.profiles_index_broken), e)
        }
        return profiles
    }

    @Throws(IOException::class)
    private fun adopt(context: Context, profiles: Profiles, shared: File) {
        val prefs = Prefs.get(context)
        val url = prefs.getString(Prefs.SUBSCRIPTION, "")
        val name: String = Profiles.nameForUrl(url.orEmpty())
        val entry = profiles.add(
            if (name.isEmpty())
                context.getString(R.string.profiles_default_name)
            else
                name, url
        )
        entry.headers = prefs.getString(Prefs.SUBSCRIPTION_HEADERS, "")
        entry.proxyMode = prefs.getString(Prefs.SUBSCRIPTION_PROXY_MODE, ProfileDownload.PROXY_DIRECT)
        entry.proxy = prefs.getString(Prefs.SUBSCRIPTION_PROXY, "")
        entry.updated = prefs.getLong(Prefs.SUBSCRIPTION_UPDATED, shared.lastModified())
        copy(shared, file(context, entry.id))
        profiles.active = entry.id
        save(context, profiles)
        // The settings now belong to the adopted profile.
        prefs.edit().remove(Prefs.SUBSCRIPTION).remove(Prefs.SUBSCRIPTION_HEADERS)
            .remove(Prefs.SUBSCRIPTION_PROXY_MODE).remove(Prefs.SUBSCRIPTION_PROXY)
            .remove(Prefs.SUBSCRIPTION_UPDATED).apply()
    }

    @Throws(IOException::class)
    fun copy(from: File, to: File) {
        val dir = to.getParentFile()
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw IOException(dir.getPath())
        val staged = AtomicFiles.stage(to)
        FileInputStream(from).use { input ->
            FileOutputStream(staged).use { output ->
                val buffer = ByteArray(16384)
                var count: Int
                while ((input.read(buffer).also { count = it }) != -1) output.write(buffer, 0, count)
                output.getFD().sync()
            }
        }
        AtomicFiles.replace(staged, to)
    }
}
