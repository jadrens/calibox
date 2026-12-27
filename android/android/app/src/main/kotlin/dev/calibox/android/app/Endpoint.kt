package dev.calibox.android.app

import android.content.Context
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlin.math.min

/**
 * Where the controller lives. caliboxd and VPN mode write files/panel.json on every start; before
 * either ran, the shared profile itself is read. A manual address in the settings wins over both.
 */
internal class Endpoint(
    val host: String, val port: Int, val secret: String, val dashboardUrl: String,
    /** String resource naming where the address came from.  */
    val source: Int
) {
    fun controller(): Controller {
        return Controller(host, port, secret)
    }

    fun webPanelUrl(): String {
        val base = if (dashboardUrl.endsWith("/"))
            dashboardUrl.substring(0, dashboardUrl.length - 1)
        else
            dashboardUrl
        return (base + "/?hostname=" + Controller.encode(host) + "&port=" + port
                + "&secret=" + Controller.encode(secret))
    }

    companion object {
        const val DEFAULT_DASHBOARD: String = "https://cdash.koi.ci"

        /**
         * Fast, non-blocking initial endpoint for Activity creation (no disk reads of panel.json
         * or the profile YAML). Followed immediately by async [resolve].
         */
        fun initial(context: Context): Endpoint {
            val prefs = Prefs.get(context)
            if (prefs.getBoolean(Prefs.API_MANUAL, false)) {
                return Endpoint(
                    prefs.getString(Prefs.API_HOST, "127.0.0.1") ?: "127.0.0.1",
                    prefs.getInt(Prefs.API_PORT, 9090),
                    prefs.getString(Prefs.API_SECRET, "").orEmpty(),
                    DEFAULT_DASHBOARD,
                    R.string.source_manual
                )
            }
            return Endpoint("127.0.0.1", 9090, "", DEFAULT_DASHBOARD, R.string.source_default)
        }

        /** Reads files, so call it off the main thread where possible.  */
        fun resolve(context: Context): Endpoint {
            val prefs = Prefs.get(context)
            val panel: Endpoint? = fromPanelFile(context)
            val dashboard = if (panel != null) panel.dashboardUrl else DEFAULT_DASHBOARD
            if (prefs.getBoolean(Prefs.API_MANUAL, false)) {
                return Endpoint(
                    prefs.getString(Prefs.API_HOST, "127.0.0.1") ?: "127.0.0.1",
                    prefs.getInt(Prefs.API_PORT, 9090), prefs.getString(Prefs.API_SECRET, "").orEmpty(),
                    dashboard, R.string.source_manual
                )
            }
            if (panel != null) return panel
            val profile: Endpoint? = fromProfile(context)
            if (profile != null) return profile
            return Endpoint("127.0.0.1", 9090, "", dashboard, R.string.source_default)
        }

        private fun fromPanelFile(context: Context): Endpoint? {
            val file = File(context.getFilesDir(), "panel.json")
            if (!file.isFile() || file.length() > 8192) return null
            try {
                FileInputStream(file).use { input ->
                    val bytes = ByteArray(file.length().toInt())
                    var offset = 0
                    while (offset < bytes.size) {
                        val count = input.read(bytes, offset, bytes.size - offset)
                        if (count < 0) break
                        offset += count
                    }
                    val value = JSONObject(String(bytes, 0, offset, StandardCharsets.UTF_8))
                    val port = value.optInt("port", 0)
                    if (port < 1 || port > 65535) return null
                    return Endpoint(
                        value.optString("hostname", "127.0.0.1"), port,
                        value.optString("secret", ""),
                        value.optString("base_url", DEFAULT_DASHBOARD), R.string.source_daemon
                    )
                }
            } catch (e: Exception) {
                return null
            }
        }

        private val profileCacheLock = Any()
        private var cachedProfilePath: String? = null
        private var cachedProfileMtime: Long = -2L
        private var cachedProfileLength: Long = -2L
        private var cachedProfileController: VpnCore.ControllerInfo? = null

        /**
         * The shared profile, readable without root. In VPN mode a profile without a controller
         * gets the default address passed on the command line, so that is what it falls back to.
         */
        private fun fromProfile(context: Context): Endpoint? {
            val profile = VpnCore.profile(context)
            if (!profile.isFile()) return null
            val path = profile.getAbsolutePath()
            val mtime = profile.lastModified()
            val len = profile.length()
            var controller: VpnCore.ControllerInfo? = synchronized(profileCacheLock) {
                if (path == cachedProfilePath && mtime == cachedProfileMtime && len == cachedProfileLength) {
                    cachedProfileController
                } else {
                    null
                }
            }
            if (controller == null) {
                try {
                    val parsed = VpnCore.controller(profile)
                    synchronized(profileCacheLock) {
                        cachedProfilePath = path
                        cachedProfileMtime = profile.lastModified()
                        cachedProfileLength = profile.length()
                        cachedProfileController = parsed
                    }
                    controller = parsed
                } catch (e: IOException) {
                    return null
                }
            }
            if (controller.address == null && !VpnCore.vpnMode(context)) return null
            return Endpoint(
                "127.0.0.1", controller.port, controller.secret, DEFAULT_DASHBOARD,
                R.string.source_profile
            )
        }
    }
}
