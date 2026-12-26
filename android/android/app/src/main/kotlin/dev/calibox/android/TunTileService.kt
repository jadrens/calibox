package dev.calibox.android

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.calibox.android.app.MainActivity
import kotlin.IllegalStateException
import kotlin.Suppress
import kotlin.concurrent.Volatile

class TunTileService : TileService() {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(Lang.wrap(base))
    }

    override fun onStartListening() {
        super.onStartListening()
        visibleInstance = this
        render(
            StatusService.currentTunState(), StatusService.currentStatusText(),
            StatusService.isServiceRunning, StatusService.isPending
        )
    }

    override fun onStopListening() {
        if (visibleInstance == this) visibleInstance = null
        super.onStopListening()
    }

    override fun onDestroy() {
        if (visibleInstance == this) visibleInstance = null
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        if (VpnCore.vpnMode(this)) {
            if (VpnCoreService.tunActive) VpnCoreService.start(this, false)
            else startVpn()
            return
        }
        if (!StatusService.isServiceRunning) {
            render(null, getString(R.string.service_not_running), false, false)
            return
        }
        Thread(Runnable {
            StatusService.sendToggle()
            mainHandler.post(Runnable {
                render(
                    StatusService.currentTunState(),
                    StatusService.currentStatusText(), StatusService.isServiceRunning,
                    StatusService.isPending
                )
            })
        }, "calibox-tun-tile").start()
    }

    /** VPN mode has no TUN without the VPN, so the tile turns the whole thing on.  */
    private fun startVpn() {
        if (VpnService.prepare(this) == null) {
            try {
                VpnCoreService.start(this)
                render(null, getString(R.string.vpn_notif_starting), true, true)
                return
            } catch (ignored: IllegalStateException) {
                // Not allowed to start a foreground service from here; the app can.
            }
        }
        // The app asks for the VPN permission when needed, then starts it.
        val intent: Intent? = Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_START_VPN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this, 5, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        } else {
            startActivityAndCollapseLegacy(intent)
        }
    }

    // Only reached below Android 14, where the Intent overload still works.
    @Suppress("deprecation")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startActivityAndCollapseLegacy(intent: Intent?) {
        startActivityAndCollapse(intent)
    }

    private fun render(enabled: Boolean?, status: String?, available: Boolean, changing: Boolean) {
        val tile = getQsTile()
        if (tile == null) return
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_calibox_status))
        tile.setLabel(getString(R.string.tile_label))
        if (changing) {
            tile.setState(Tile.STATE_UNAVAILABLE)
        } else if (!available) {
            tile.setState(if (VpnCore.vpnMode(this)) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE)
        } else {
            tile.setState(if (true == enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.setSubtitle(status)
        tile.setContentDescription(getString(R.string.tile_description, status))
        tile.updateTile()
    }

    companion object {
        @Volatile
        private var visibleInstance: TunTileService? = null
        fun publish(enabled: kotlin.Boolean?, status: String?, pending: kotlin.Boolean) {
            val service: TunTileService? = visibleInstance
            if (service != null) service.mainHandler.post(
                Runnable { service.render(enabled, status, true, pending) })
        }

        fun publishUnavailable() {
            val service: TunTileService? = visibleInstance
            if (service != null) service.mainHandler.post(
                Runnable {
                    service.render(
                        null, service.getString(R.string.service_not_running),
                        false, false
                    )
                })
        }
    }
}
