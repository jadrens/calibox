package dev.mihomod.bridge.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import dev.mihomod.bridge.Lang
import dev.mihomod.bridge.VpnCore
import dev.mihomod.bridge.VpnCoreService
import java.io.IOException
import kotlin.Int
import kotlin.RuntimeException
import kotlin.Suppress

/** A launcher tap can request VPN consent or start a foreground service from this window.  */
class WidgetToggleActivity : Activity() {
    private var handled = false
    private var waitingForConsent = false

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(Lang.wrap(base))
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        waitingForConsent = saved != null && saved.getBoolean("consent")
        handled = waitingForConsent
    }

    override fun onSaveInstanceState(saved: Bundle) {
        super.onSaveInstanceState(saved)
        saved.putBoolean("consent", waitingForConsent)
    }

    override fun onResume() {
        super.onResume()
        if (handled) return
        handled = true
        val app = getApplicationContext()
        val vpn = VpnCore.mode(app)
        Thread(Runnable {
            val state: ServiceWidget.State? = ServiceWidget.state(app, vpn)
            if (state == ServiceWidget.State.STOPPING || vpn != VpnCore.mode(app)) {
                runOnUiThread(Runnable {
                    ServiceWidget.refresh(this)
                    finish()
                })
            } else if (state == ServiceWidget.State.SETUP) {
                runOnUiThread(Runnable {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                })
            } else if (true == vpn) {
                runOnUiThread(Runnable { this.toggleVpn() })
            } else {
                toggleRoot(state == ServiceWidget.State.OFF)
            }
        }, "calibox-widget-toggle").start()
    }

    @Suppress("deprecation")
    private fun toggleVpn() {
        if (isFinishing() || isDestroyed()) return
        try {
            if (VpnCore.running()) {
                VpnCoreService.stop(this)
                complete(false, true)
                return
            }
            val consent = VpnService.prepare(this)
            if (consent == null) startVpn()
            else {
                waitingForConsent = true
                startActivityForResult(consent, REQUEST_VPN)
            }
        } catch (e: RuntimeException) {
            failed(MainActivity.message(e))
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != REQUEST_VPN) return
        waitingForConsent = false
        if (result == RESULT_OK && VpnCore.vpnMode(this)) startVpn()
        else {
            ServiceWidget.refresh(this)
            finish()
        }
    }

    private fun startVpn() {
        try {
            if (!VpnCore.running()) VpnCoreService.start(this)
            complete(true, true)
        } catch (e: RuntimeException) {
            failed(MainActivity.message(e))
        }
    }

    private fun toggleRoot(start: kotlin.Boolean) {
        try {
            if (start) Deployer.start()
            else Deployer.stop()
            runOnUiThread(Runnable { complete(start, false) })
        } catch (e: IOException) {
            runOnUiThread(Runnable { failed(MainActivity.message(e)) })
        }
    }

    private fun complete(starting: kotlin.Boolean, vpn: kotlin.Boolean) {
        ServiceWidget.show(this, if (starting) ServiceWidget.State.STARTING else ServiceWidget.State.STOPPING)
        ServiceWidget.afterToggle(this, vpn, starting)
        finish()
    }

    private fun failed(message: String?) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        ServiceWidget.refresh(this)
        finish()
    }

    companion object {
        private const val REQUEST_VPN = 1
    }
}
