package dev.calibox.android.app

import android.content.Context
import android.util.Base64
import dev.calibox.android.AtomicFiles
import dev.calibox.android.VpnCore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream

/**
 * Cross-platform Calibox backups (`calibox-backup` v2 JSON + optional RFC 8439 ChaCha20-Poly1305
 * `calibox-backup-encrypted` v2 envelope), with full backward compatibility when importing legacy
 * Android v1 ZIP archives (`calibox-android-backup.zip`) and legacy Desktop v1 JSON bundles.
 *
 * WebDAV uploads update the primary `calibox-backup.json` pointer, create a timestamped snapshot
 * (`calibox-backup-YYYYMMDD-HHmmss.v2.json` or `.enc.json`), and retain the latest 5 snapshots.
 * Device-local secrets (`webdav_*`, `api_secret`) never leave the device.
 */
internal object Backup {
    const val FORMAT: String = BackupCrypto.FORMAT_V2
    const val FORMAT_ENCRYPTED: String = BackupCrypto.FORMAT_ENCRYPTED
    const val LEGACY_ZIP_FORMAT: String = "calibox-android-backup"
    const val VERSION: Int = BackupCrypto.VERSION_V2
    const val WEBDAV_URL: String = "webdav_url"
    const val WEBDAV_USER: String = "webdav_user"
    const val WEBDAV_PASSWORD: String = "webdav_password"
    const val WEBDAV_FILE: String = "calibox-backup.json"
    const val LEGACY_WEBDAV_FILE: String = "calibox-android-backup.zip"

    private const val MANIFEST = "manifest.json"
    private const val OPTIONS = "profile-options.json"
    private const val PREFS = "prefs.json"
    private const val DESKTOP_HINTS_FILE = ".desktop-backup-hints.json"
    private const val DESKTOP_SHARED_HINTS_FILE = ".desktop-shared-hints.json"
    private const val LIMIT = 64L * 1024 * 1024
    private val SAFE_PROFILE_ID = Regex("^[A-Za-z0-9_-]+$")
    private val NAME = Regex("^profiles/[A-Za-z0-9_-]+(\\.override)?\\.yaml$|^profiles/profiles\\.json$")
    private val KEPT = setOf(
        WEBDAV_URL,
        WEBDAV_USER,
        WEBDAV_PASSWORD,
        Prefs.API_MANUAL,
        Prefs.API_HOST,
        Prefs.API_PORT,
        Prefs.API_SECRET,
        Prefs.API_ALLOW_LAN
    )

    class Contents(
        val files: Map<String, ByteArray>,
        val created: Long,
        val profiles: Int,
        val sourcePlatform: String = "android",
        val encrypted: Boolean = false,
        val sharedSettings: JSONObject? = null,
        val desktopHint: JSONObject? = null,
        val preSkippedProfiles: List<String> = emptyList()
    )

    data class RestoreReport(
        val importedCount: Int,
        val skippedProfiles: List<String>
    )

    /** Exports a unified `calibox-backup` v2 JSON (or encrypted v2 envelope when password is set). */
    fun export(context: Context, password: String? = null): ByteArray {
        val loaded = ProfileStore.load(context)
        val activeId = loaded.active.orEmpty()
        val nowMs = System.currentTimeMillis()
        val exportedAt = formatIsoUtc(nowMs)

        val profilesArr = JSONArray()
        val yamlsObj = JSONObject()
        val overridesObj = JSONObject()
        val checksumsObj = JSONObject()

        val desktopSharedHints = readOptionalJson(File(VpnCore.storage(context), DESKTOP_SHARED_HINTS_FILE))

        for (entry in loaded.list) {
            val id = entry.id ?: continue
            if (!SAFE_PROFILE_ID.matches(id)) continue
            val yamlFile = ProfileStore.file(context, id)
            if (!yamlFile.isFile) continue
            val yamlBytes = yamlFile.readBytes()
            val yamlText = String(yamlBytes, StandardCharsets.UTF_8)
            yamlsObj.put(id, yamlText)
            checksumsObj.put("yaml:$id", sha256(yamlBytes))

            val ovFile = ProfileStore.overrideFile(context, id)
            if (ovFile.isFile) {
                val ovBytes = ovFile.readBytes()
                val ovText = String(ovBytes, StandardCharsets.UTF_8)
                overridesObj.put(id, ovText)
                checksumsObj.put("override:$id", sha256(ovBytes))
            }

            val urlTrim = entry.url.orEmpty().trim()
            val isSub = urlTrim.isNotEmpty()
            val dlMode = when (entry.proxyMode.orEmpty().lowercase(Locale.US)) {
                "vpn", "core" -> "core"
                "custom" -> "custom"
                else -> "direct"
            }
            val customUrl = entry.proxy.orEmpty().trim()
            val downloadProxy = JSONObject()
                .put("mode", dlMode)
                .put("customUrl", if (customUrl.isNotEmpty()) customUrl else JSONObject.NULL)

            val updatedMs = if (entry.updated > 0L) entry.updated else nowMs
            val intervalHours: Any = if (entry.interval > 0) maxOf(1, entry.interval / 60) else JSONObject.NULL

            val meta = JSONObject()
                .put("id", id)
                .put("name", entry.name.orEmpty().ifEmpty { id })
                .put("source", if (isSub) "subscription" else "local")
                .put("url", if (isSub) urlTrim else JSONObject.NULL)
                .put("headers", parseHeadersTextToJson(entry.headers.orEmpty()))
                .put("downloadProxy", downloadProxy)
                .put("updatedAt", formatIsoUtc(updatedMs))
                .put("active", id == activeId)
                .put("byteSize", yamlBytes.size)
                .put("subscriptionInfo", JSONObject.NULL)
                .put("updateIntervalHours", intervalHours)
                .put("autoUpdate", entry.interval > 0 || !isSub)
            profilesArr.put(meta)
        }

        val prefs = Prefs.get(context)
        val netCfg = NetworkRuntime.loadConfig(context)
        val rawTheme = prefs.getString(Prefs.THEME_MODE, "system").orEmpty()
        val themeMode = if (rawTheme == "black") "dark" else rawTheme.ifEmpty { "system" }
        val pureBlack = rawTheme == "black"

        val rulesArr = JSONArray()
        for (rule in netCfg.rules) rulesArr.put(rule.toJson())

        val sharedSettings = JSONObject()
            .put("themeMode", themeMode)
            .put("pureBlack", pureBlack)
            .put("accentPreset", prefs.getString(Prefs.THEME_ACCENT, "calibox").orEmpty().ifEmpty { "calibox" })
            .put("foldRelayNodes", prefs.getBoolean(Prefs.FOLD_RELAYS, true))
            .put("unifiedDelay", prefs.getBoolean(Prefs.UNIFIED_DELAY, false))
            .put("autoBackgroundProbe", netCfg.autoBackgroundProbe)
            .put("backgroundProbeIntervalMins", netCfg.backgroundProbeIntervalMins)
            .put("networkSwitchRules", rulesArr)
            .put("prependRules", desktopSharedHints?.optJSONArray("prependRules") ?: JSONArray())
            .put("appendRules", desktopSharedHints?.optJSONArray("appendRules") ?: JSONArray())
        desktopSharedHints?.optString("language", "")?.takeIf { it.isNotEmpty() }?.let {
            sharedSettings.put("language", it)
        }
        desktopSharedHints?.optString("customYaml", "")?.takeIf { it.isNotEmpty() }?.let {
            sharedSettings.put("customYaml", it)
        }
        if (desktopSharedHints != null && desktopSharedHints.has("showRegionFlags")) {
            sharedSettings.put("showRegionFlags", desktopSharedHints.optBoolean("showRegionFlags", true))
        }

        val androidHint = JSONObject().put("prefs", prefs(context))
        val optionsFile = File(VpnCore.storage(context), OPTIONS)
        readOptionalJson(optionsFile)?.let { androidHint.put("profileOptions", it) }

        val desktopHint = readOptionalJson(File(VpnCore.storage(context), DESKTOP_HINTS_FILE))
        val deviceHints = JSONObject()
            .put("android", androidHint)
            .put("desktop", desktopHint ?: JSONObject.NULL)

        val envelope = JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("exportedAt", exportedAt)
            .put("createdMs", nowMs)
            .put("sourcePlatform", "android")
            .put("activeProfileId", if (activeId.isNotEmpty()) activeId else JSONObject.NULL)
            .put("profiles", profilesArr)
            .put("yamls", yamlsObj)
            .put("profileOverrides", overridesObj)
            .put("sharedSettings", sharedSettings)
            .put("deviceHints", deviceHints)
            .put("checksums", checksumsObj)

        val plainBytes = envelope.toString(2).toByteArray(StandardCharsets.UTF_8)
        val pwd = password?.trim().orEmpty()
        return if (pwd.isNotEmpty()) {
            BackupCrypto.encryptPayload(plainBytes, pwd)
        } else {
            plainBytes
        }
    }

    /** Reads and checks any supported backup format; nothing on the device changes. */
    fun read(input: InputStream, password: String? = null, skipInvalidProfiles: Boolean = false): Contents {
        val raw = readAllBounded(input)
        return read(raw, password, skipInvalidProfiles)
    }

    fun read(data: ByteArray, password: String? = null, skipInvalidProfiles: Boolean = false): Contents {
        if (data.size > LIMIT) throw IOException("backup too large")
        if (data.size >= 4 &&
            data[0] == 0x50.toByte() &&
            data[1] == 0x4b.toByte() &&
            data[2] == 0x03.toByte() &&
            data[3] == 0x04.toByte()
        ) {
            return readLegacyZip(ByteArrayInputStream(data))
        }

        val outer = try {
            JSONObject(String(data, StandardCharsets.UTF_8))
        } catch (e: Exception) {
            throw IOException("not a calibox backup", e)
        }

        val outerFormat = outer.optString("format", "")
        val encrypted: Boolean
        val root: JSONObject
        if (outerFormat == FORMAT_ENCRYPTED) {
            val plain = BackupCrypto.decryptEnvelope(outer, password)
            root = try {
                JSONObject(String(plain, StandardCharsets.UTF_8))
            } catch (e: Exception) {
                throw IOException("corrupted decrypted backup JSON", e)
            }
            encrypted = true
        } else {
            root = outer
            encrypted = false
        }

        val innerFormat = root.optString("format", "")
        return when {
            innerFormat == FORMAT -> parseV2Json(root, encrypted, skipInvalidProfiles)
            root.has("profiles") && root.has("yamls") && root.has("settings") ->
                parseLegacyDesktopV1Json(root, encrypted, skipInvalidProfiles)
            else -> throw IOException("not a calibox backup")
        }
    }

    private fun parseV2Json(
        root: JSONObject,
        encrypted: Boolean,
        skipInvalidProfiles: Boolean = false
    ): Contents {
        val version = root.optInt("version", 0)
        if (version > VERSION) throw IOException("backup is from a newer calibox")

        val yamls = root.optJSONObject("yamls") ?: throw IOException("backup has no profile YAMLs")
        val overrides = root.optJSONObject("profileOverrides") ?: JSONObject()
        val checksums = root.optJSONObject("checksums")
        val badProfileIds = HashSet<String>()

        if (checksums != null) {
            val cIter = checksums.keys()
            while (cIter.hasNext()) {
                val key = cIter.next()
                val expected = checksums.optString(key, "")
                when {
                    key.startsWith("yaml:") -> {
                        val id = key.removePrefix("yaml:")
                        val mismatch = !yamls.has(id) ||
                            sha256(yamls.getString(id).toByteArray(StandardCharsets.UTF_8)) != expected
                        if (mismatch) {
                            if (skipInvalidProfiles) badProfileIds.add(id)
                            else throw IOException("checksum mismatch: $key")
                        }
                    }
                    key.startsWith("override:") -> {
                        val id = key.removePrefix("override:")
                        val mismatch = !overrides.has(id) ||
                            sha256(overrides.getString(id).toByteArray(StandardCharsets.UTF_8)) != expected
                        if (mismatch) {
                            if (skipInvalidProfiles) badProfileIds.add(id)
                            else throw IOException("checksum mismatch: $key")
                        }
                    }
                }
            }
        }

        val files = LinkedHashMap<String, ByteArray>()
        val profilesIn = root.optJSONArray("profiles") ?: JSONArray()
        val androidProfilesArr = JSONArray()
        val preSkipped = ArrayList<String>()
        var activeId = if (root.isNull("activeProfileId")) "" else root.optString("activeProfileId", "")

        for (i in 0 until profilesIn.length()) {
            val item = profilesIn.optJSONObject(i) ?: continue
            val id = item.optString("id", "").trim()
            val displayName = item.optString("name", id).ifEmpty { id.ifEmpty { "#$i" } }
            if (id.isEmpty() || !SAFE_PROFILE_ID.matches(id)) {
                if (skipInvalidProfiles) {
                    preSkipped.add(displayName)
                    continue
                }
                throw IOException("invalid profile id in backup: $id")
            }
            if (id in badProfileIds || !yamls.has(id)) {
                if (skipInvalidProfiles) {
                    preSkipped.add(displayName)
                    if (activeId == id) activeId = ""
                    continue
                }
                throw IOException("missing or corrupted YAML for $id")
            }
            val yamlBytes = yamls.getString(id).toByteArray(StandardCharsets.UTF_8)
            files["profiles/$id.yaml"] = yamlBytes

            if (overrides.has(id) && !overrides.isNull(id)) {
                val ovStr = overrides.optString(id, "")
                if (ovStr.isNotEmpty()) {
                    files["profiles/$id.override.yaml"] = ovStr.toByteArray(StandardCharsets.UTF_8)
                }
            }

            if (activeId.isEmpty() && item.optBoolean("active", false)) {
                activeId = id
            }

            val urlStr = if (item.isNull("url")) "" else item.optString("url", "").trim()
            val headersText = formatHeadersJsonToText(item.optJSONObject("headers"))
            val dlProxy = item.optJSONObject("downloadProxy")
            val dlMode = when (dlProxy?.optString("mode", "direct")?.lowercase(Locale.US)) {
                "core", "vpn" -> "vpn"
                "custom" -> "custom"
                else -> ProfileDownload.PROXY_DIRECT
            }
            val customProxy = if (dlProxy == null || dlProxy.isNull("customUrl")) {
                ""
            } else {
                dlProxy.optString("customUrl", "").trim()
            }
            val updatedMs = parseIsoUtcOrFallback(item.optString("updatedAt", ""), root.optLong("createdMs", System.currentTimeMillis()))
            val autoUpdate = item.optBoolean("autoUpdate", true)
            val intervalHours = if (item.isNull("updateIntervalHours")) 0 else item.optInt("updateIntervalHours", 0)
            val intervalMins = if (urlStr.isNotEmpty() && autoUpdate && intervalHours > 0) {
                intervalHours * 60
            } else {
                0
            }

            androidProfilesArr.put(
                JSONObject()
                    .put("id", id)
                    .put("name", displayName)
                    .put("url", urlStr)
                    .put("headers", headersText)
                    .put("proxyMode", dlMode)
                    .put("proxy", customProxy)
                    .put("updated", updatedMs)
                    .put("interval", intervalMins)
            )
        }

        if (androidProfilesArr.length() == 0 && preSkipped.isNotEmpty()) {
            throw IOException("All ${preSkipped.size} profiles in backup failed checksum/ID validation")
        }

        if (activeId.isEmpty() && androidProfilesArr.length() > 0) {
            activeId = androidProfilesArr.optJSONObject(0)?.optString("id", "").orEmpty()
        }

        val indexJson = JSONObject()
            .put("version", 1)
            .put("active", activeId)
            .put("profiles", androidProfilesArr)
        files["profiles/profiles.json"] = indexJson.toString(2).toByteArray(StandardCharsets.UTF_8)

        val deviceHints = root.optJSONObject("deviceHints")
        val androidHint = deviceHints?.optJSONObject("android")
        androidHint?.optJSONObject("prefs")?.let {
            files[PREFS] = it.toString(2).toByteArray(StandardCharsets.UTF_8)
        }
        androidHint?.optJSONObject("profileOptions")?.let {
            files[OPTIONS] = it.toString(2).toByteArray(StandardCharsets.UTF_8)
        }

        val desktopHint = deviceHints?.optJSONObject("desktop")
        val sharedSettings = root.optJSONObject("sharedSettings")
        val createdMs = root.optLong("createdMs", 0L).takeIf { it > 0L }
            ?: parseIsoUtcOrFallback(root.optString("exportedAt", ""), System.currentTimeMillis())

        return Contents(
            files = files,
            created = createdMs,
            profiles = androidProfilesArr.length(),
            sourcePlatform = root.optString("sourcePlatform", "unknown"),
            encrypted = encrypted,
            sharedSettings = sharedSettings,
            desktopHint = desktopHint,
            preSkippedProfiles = preSkipped
        )
    }

    private fun parseLegacyDesktopV1Json(
        root: JSONObject,
        encrypted: Boolean,
        skipInvalidProfiles: Boolean = false
    ): Contents {
        val settings = root.optJSONObject("settings") ?: JSONObject()
        val configOv = settings.optJSONObject("configOverrides")
        val shared = JSONObject()
            .put("language", settings.optString("language", ""))
            .put("themeMode", settings.optString("themeMode", "system"))
            .put("accentPreset", settings.optString("accentPreset", "calibox"))
            .put("pureBlack", settings.optBoolean("pureBlack", false))
            .put("foldRelayNodes", settings.optBoolean("foldRelayNodes", true))
        if (settings.has("autoBackgroundProbe") && !settings.isNull("autoBackgroundProbe")) {
            shared.put("autoBackgroundProbe", settings.optBoolean("autoBackgroundProbe", false))
        }
        if (settings.has("backgroundProbeIntervalMins") && !settings.isNull("backgroundProbeIntervalMins")) {
            shared.put("backgroundProbeIntervalMins", settings.optInt("backgroundProbeIntervalMins", 15))
        }
        if (settings.has("networkSwitchRules") && !settings.isNull("networkSwitchRules")) {
            shared.put("networkSwitchRules", settings.optJSONArray("networkSwitchRules") ?: JSONArray())
        }
        if (configOv != null && !configOv.isNull("unifiedDelay")) {
            shared.put("unifiedDelay", configOv.optBoolean("unifiedDelay", false))
        }
        val syntheticV2 = JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("exportedAt", root.optString("exportedAt", ""))
            .put("createdMs", parseIsoUtcOrFallback(root.optString("exportedAt", ""), System.currentTimeMillis()))
            .put("sourcePlatform", "desktop")
            .put("profiles", root.optJSONArray("profiles") ?: JSONArray())
            .put("yamls", root.optJSONObject("yamls") ?: JSONObject())
            .put("profileOverrides", JSONObject())
            .put("sharedSettings", shared)
            .put("deviceHints", JSONObject().put("desktop", settings))
        return parseV2Json(syntheticV2, encrypted, skipInvalidProfiles)
    }

    private fun readLegacyZip(input: InputStream): Contents {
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
        if (manifest.optString("format") != LEGACY_ZIP_FORMAT) throw IOException("not a calibox Android backup")
        if (manifest.optInt("version") > 1) throw IOException("backup is from a newer calibox")
        val sums = manifest.getJSONObject("files")
        if (sums.length() != entries.size) throw IOException("backup is incomplete")
        for ((name, data) in entries) {
            if (sums.optString(name) != sha256(data)) throw IOException("checksum mismatch: $name")
        }
        if (!entries.containsKey("profiles/profiles.json")) throw IOException("backup has no profile list")
        val profiles = entries.keys.count { it.endsWith(".yaml") && !it.endsWith(".override.yaml") }
        return Contents(
            files = entries,
            created = manifest.optLong("created"),
            profiles = profiles,
            sourcePlatform = "android",
            encrypted = false
        )
    }

    /**
     * Replaces profiles, options and settings with the backup's, then puts its active profile in use.
     * When [skipInvalidProfiles] is true, broken individual profiles are skipped instead of aborting
     * the entire restore (unless zero valid profiles remain).
     */
    fun restore(
        context: Context,
        contents: Contents,
        vpn: Boolean,
        skipInvalidProfiles: Boolean = false
    ): RestoreReport {
        val dir = ProfileStore.dir(context)
        val parent = dir.parentFile!!
        val staged = File(parent, "profiles.restore")
        val old = File(parent, "profiles.old")
        val options = File(VpnCore.storage(context), OPTIONS)
        val previousOptions = if (options.isFile) options.readBytes() else null
        var optionsSwapped = false
        var dirSwapped = false
        val skipped = ArrayList<String>(contents.preSkippedProfiles)

        staged.deleteRecursively()
        old.deleteRecursively()
        try {
            if (!staged.mkdirs()) throw IOException("cannot create $staged")
            for ((name, data) in contents.files) {
                if (!name.startsWith("profiles/")) continue
                File(staged, name.removePrefix("profiles/")).writeBytes(data)
            }
            val profilesRoot = JSONObject(String(contents.files.getValue("profiles/profiles.json"), StandardCharsets.UTF_8))
            var active = profilesRoot.optString("active", "")
            val profileList = profilesRoot.optJSONArray("profiles") ?: JSONArray()

            // Stage profile-options.json only when present in backup; if importing a Desktop-only backup,
            // keep the device's existing profile-options.json rather than deleting Android VPN options!
            if (contents.files.containsKey(OPTIONS)) {
                writeOptionsFile(options, contents.files[OPTIONS])
                optionsSwapped = true
            }

            val keptProfiles = JSONArray()
            if (skipInvalidProfiles && profileList.length() > 0) {
                for (i in 0 until profileList.length()) {
                    val entry = profileList.optJSONObject(i) ?: continue
                    val id = entry.optString("id", "")
                    val displayName = entry.optString("name", id).ifEmpty { id }
                    val yamlFile = File(staged, "$id.yaml")
                    val overrideFile = File(staged, "$id.override.yaml")
                    if (!SAFE_PROFILE_ID.matches(id) || !yamlFile.isFile) {
                        skipped.add(displayName)
                        yamlFile.delete()
                        overrideFile.delete()
                        continue
                    }
                    try {
                        VpnCore.testProfile(
                            context,
                            yamlFile,
                            if (overrideFile.isFile) overrideFile else null,
                            vpn
                        )
                        keptProfiles.put(entry)
                    } catch (_: Exception) {
                        skipped.add(displayName)
                        yamlFile.delete()
                        overrideFile.delete()
                        if (active == id) active = ""
                    }
                }
                if (keptProfiles.length() == 0) {
                    throw IOException("All ${profileList.length()} profiles in backup failed validation")
                }
                if (active.isEmpty()) {
                    active = keptProfiles.optJSONObject(0)?.optString("id", "").orEmpty()
                }
                val rewrittenIndex = JSONObject()
                    .put("version", 1)
                    .put("active", active)
                    .put("profiles", keptProfiles)
                File(staged, "profiles.json").writeBytes(rewrittenIndex.toString(2).toByteArray(StandardCharsets.UTF_8))
            } else {
                for (i in 0 until profileList.length()) {
                    profileList.optJSONObject(i)?.let { keptProfiles.put(it) }
                }
                val store = File(staged, "$active.yaml")
                if (active.isNotEmpty() && store.isFile) {
                    val override = File(staged, "$active.override.yaml")
                    VpnCore.testProfile(context, store, if (override.isFile) override else null, vpn)
                }
            }

            if (dir.exists() && !dir.renameTo(old)) throw IOException("cannot move $dir")
            if (!staged.renameTo(dir)) {
                if (old.exists()) old.renameTo(dir)
                throw IOException("cannot move $staged")
            }
            dirSwapped = true

            contents.files[PREFS]?.let { restorePrefs(context, JSONObject(String(it, StandardCharsets.UTF_8))) }
            applySharedSettings(context, contents.sharedSettings)
            persistCrossPlatformHints(context, contents.desktopHint, contents.sharedSettings)

            if (active.isNotEmpty() && ProfileStore.file(context, active).isFile) {
                VpnCore.useStoredProfile(
                    context, ProfileStore.file(context, active), ProfileStore.overrideFile(context, active), vpn
                )
            }

            old.deleteRecursively()
            ProfileAutoUpdateService.sync(context)
            return RestoreReport(importedCount = keptProfiles.length(), skippedProfiles = skipped)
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

    private fun applySharedSettings(context: Context, shared: JSONObject?) {
        if (shared == null) return
        val prefs = Prefs.get(context)
        val edit = prefs.edit()

        if (shared.has("themeMode") && !shared.isNull("themeMode")) {
            val rawMode = shared.optString("themeMode", "system")
            val pureBlack = shared.optBoolean("pureBlack", false)
            val androidMode = when {
                pureBlack && (rawMode == "dark" || rawMode == "black") -> "black"
                rawMode in setOf("system", "light", "dark", "black") -> rawMode
                else -> "system"
            }
            edit.putString(Prefs.THEME_MODE, androidMode)
        }
        if (shared.has("accentPreset") && !shared.isNull("accentPreset")) {
            val accent = shared.optString("accentPreset", "")
            if (accent.isNotEmpty()) edit.putString(Prefs.THEME_ACCENT, accent)
        }
        if (shared.has("foldRelayNodes") && !shared.isNull("foldRelayNodes")) {
            edit.putBoolean(Prefs.FOLD_RELAYS, shared.optBoolean("foldRelayNodes", true))
        }
        if (shared.has("unifiedDelay") && !shared.isNull("unifiedDelay")) {
            edit.putBoolean(Prefs.UNIFIED_DELAY, shared.optBoolean("unifiedDelay", false))
        }
        edit.commit()

        val currentNet = NetworkRuntime.loadConfig(context)
        val nextAutoProbe = if (shared.has("autoBackgroundProbe") && !shared.isNull("autoBackgroundProbe")) {
            shared.optBoolean("autoBackgroundProbe", currentNet.autoBackgroundProbe)
        } else {
            currentNet.autoBackgroundProbe
        }
        val nextInterval = if (shared.has("backgroundProbeIntervalMins") && !shared.isNull("backgroundProbeIntervalMins")) {
            NetworkRuntime.normalizeIntervalMins(shared.optInt("backgroundProbeIntervalMins", currentNet.backgroundProbeIntervalMins))
        } else {
            currentNet.backgroundProbeIntervalMins
        }
        val nextRules = if (shared.has("networkSwitchRules") && !shared.isNull("networkSwitchRules")) {
            val arr = shared.optJSONArray("networkSwitchRules")
            val parsed = ArrayList<NetworkSwitchRules.Rule>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { parsed.add(NetworkSwitchRules.Rule.fromJson(it)) }
                }
            }
            parsed
        } else {
            currentNet.rules
        }
        NetworkRuntime.saveConfig(
            context,
            currentNet.copy(
                autoBackgroundProbe = nextAutoProbe,
                backgroundProbeIntervalMins = nextInterval,
                rules = nextRules
            )
        )
    }

    private fun persistCrossPlatformHints(
        context: Context,
        desktopHint: JSONObject?,
        sharedSettings: JSONObject?
    ) {
        val storage = VpnCore.storage(context) ?: return
        if (desktopHint != null) {
            try {
                AtomicFiles.write(File(storage, DESKTOP_HINTS_FILE), desktopHint.toString(2))
            } catch (_: Exception) {
            }
        }
        if (sharedSettings != null) {
            try {
                AtomicFiles.write(File(storage, DESKTOP_SHARED_HINTS_FILE), sharedSettings.toString(2))
            } catch (_: Exception) {
            }
        }
    }

    private fun readOptionalJson(file: File): JSONObject? {
        if (!file.isFile) return null
        return try {
            JSONObject(String(file.readBytes(), StandardCharsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    private fun parseHeadersTextToJson(raw: String): JSONObject {
        val out = JSONObject()
        for (line in raw.lines()) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val k = line.substring(0, idx).trim()
            val v = line.substring(idx + 1).trim()
            if (k.isNotEmpty()) out.put(k, v)
        }
        return out
    }

    private fun formatHeadersJsonToText(headers: JSONObject?): String {
        if (headers == null) return ""
        val lines = ArrayList<String>()
        val iter = headers.keys()
        while (iter.hasNext()) {
            val k = iter.next()
            val v = headers.optString(k, "")
            if (k.isNotBlank()) lines.add("$k: $v")
        }
        lines.sort()
        return lines.joinToString("\n")
    }

    private fun formatIsoUtc(ms: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(ms))
    }

    private fun parseIsoUtcOrFallback(iso: String, fallbackMs: Long): Long {
        val trimmed = iso.trim()
        if (trimmed.isEmpty()) return fallbackMs
        val patterns = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX"
        )
        for (pat in patterns) {
            try {
                val fmt = SimpleDateFormat(pat, Locale.US)
                fmt.timeZone = TimeZone.getTimeZone("UTC")
                val parsed = fmt.parse(trimmed)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return fallbackMs
    }

    private fun readAllBounded(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0L
        while (true) {
            val count = input.read(buf)
            if (count < 0) break
            total += count
            if (total > LIMIT) throw IOException("backup too large")
            out.write(buf, 0, count)
        }
        return out.toByteArray()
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
            val stored: Any = if (value is Set<*>) JSONArray(value.map { it.toString() }) else value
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
        private fun dirUrl(): URL = URL(if (url.endsWith("/")) url else "$url/")

        fun file(name: String = WEBDAV_FILE): URL =
            URL(if (url.endsWith("/")) url + name else "$url/$name")

        fun upload(data: ByteArray, encrypted: Boolean = false) {
            var code = send("PUT", file(WEBDAV_FILE), data, "application/json")
            if (code == 404 || code == 409) {
                send("MKCOL", dirUrl(), null, null)
                code = send("PUT", file(WEBDAV_FILE), data, "application/json")
            }
            if (code !in 200..299) throw IOException("WebDAV upload failed: HTTP $code")

            // Write timestamped rolling snapshot and retain latest 5 snapshots (best-effort).
            val snapName = BackupCrypto.snapshotFilename(encrypted)
            val snapCode = send("PUT", file(snapName), data, "application/json")
            if (snapCode in 200..299) {
                pruneSnapshotsQuietly()
            }
        }

        fun listSnapshots(): List<BackupCrypto.WebDavSnapshot> {
            val propBody = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:getlastmodified/><d:getcontentlength/></d:prop></d:propfind>"""
                .toByteArray(StandardCharsets.UTF_8)
            val connection = open("PROPFIND", dirUrl())
            try {
                connection.setRequestProperty("Depth", "1")
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(propBody.size)
                connection.setRequestProperty("Content-Type", "application/xml; charset=utf-8")
                connection.outputStream.use { it.write(propBody) }
                val code = connection.responseCode
                if (code == 404) return emptyList()
                if (code !in 200..299 && code != 207) {
                    throw IOException("WebDAV PROPFIND failed: HTTP $code")
                }
                val xml = String(readAllBounded(connection.inputStream), StandardCharsets.UTF_8)
                return BackupCrypto.parseWebdavPropfindSnapshots(xml, WEBDAV_FILE)
            } finally {
                connection.disconnect()
            }
        }

        fun download(snapshotFileName: String? = null): ByteArray {
            val requested = snapshotFileName?.trim().orEmpty()
            if (requested.isNotEmpty()) {
                if (requested != WEBDAV_FILE &&
                    requested != LEGACY_WEBDAV_FILE &&
                    !BackupCrypto.isSnapshotFilename(requested)
                ) {
                    throw IOException("Invalid WebDAV snapshot name: $requested")
                }
                return downloadExact(file(requested))
                    ?: throw IOException("WebDAV snapshot not found: $requested")
            }

            downloadExact(file(WEBDAV_FILE))?.let { return it }
            downloadExact(file(LEGACY_WEBDAV_FILE))?.let { return it }
            throw IOException("no backup on the WebDAV server yet")
        }

        private fun downloadExact(target: URL): ByteArray? {
            val connection = open("GET", target)
            try {
                val code = connection.responseCode
                if (code == 404) return null
                if (code !in 200..299) throw IOException("WebDAV download failed: HTTP $code")
                return readAllBounded(connection.inputStream)
            } finally {
                connection.disconnect()
            }
        }

        private fun pruneSnapshotsQuietly() {
            try {
                val items = listSnapshots()
                val obsolete = BackupCrypto.snapshotsToPrune(items, BackupCrypto.MAX_WEBDAV_SNAPSHOTS)
                for (name in obsolete) {
                    try {
                        send("DELETE", file(name), null, null)
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            }
        }

        private fun send(method: String, target: URL, data: ByteArray?, contentType: String?): Int {
            val connection = open(method, target)
            try {
                if (data != null) {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(data.size)
                    if (contentType != null) {
                        connection.setRequestProperty("Content-Type", contentType)
                    }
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
            if (method == "MKCOL" || method == "PROPFIND") setMethod(connection, method) else connection.requestMethod = method
            connection.connectTimeout = 20000
            connection.readTimeout = 60000
            if (user.isNotEmpty() || password.isNotEmpty()) {
                val token = Base64.encodeToString("$user:$password".toByteArray(), Base64.NO_WRAP)
                connection.setRequestProperty("Authorization", "Basic $token")
            }
            return connection
        }

        /** HttpURLConnection only accepts classic HTTP verbs; MKCOL and PROPFIND are set via reflection. */
        private fun setMethod(connection: HttpURLConnection, method: String) {
            try {
                connection.requestMethod = method
            } catch (_: java.net.ProtocolException) {
                var cls: Class<*>? = connection.javaClass
                while (cls != null) {
                    try {
                        val field = cls.getDeclaredField("method")
                        field.isAccessible = true
                        field.set(connection, method)
                        break
                    } catch (_: NoSuchFieldException) {
                        cls = cls.superclass
                    }
                }
                try {
                    val delegateField = connection.javaClass.getDeclaredField("delegate")
                    delegateField.isAccessible = true
                    val delegate = delegateField.get(connection)
                    if (delegate is HttpURLConnection) {
                        setMethod(delegate, method)
                    }
                } catch (_: Exception) {
                }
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
}
