package dev.calibox.android

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.View.OnApplyWindowInsetsListener
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import dev.calibox.android.app.MainActivity

class PanelActivity : Activity() {
    private var web: WebView? = null
    private var loadedUrl: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        web = WebView(this)
        val settings = web!!.getSettings()
        settings.setJavaScriptEnabled(true)
        settings.setDomStorageEnabled(true)
        // The dashboard is usually served over HTTPS while the controller is plain HTTP.
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW)
        web!!.setWebViewClient(WebViewClient())
        // WebView lets content scroll under its own padding, so insets go on a wrapper
        // and are consumed there; otherwise the page also gets them as CSS safe-area insets.
        val root = FrameLayout(this)
        root.addView(
            web, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.setOnApplyWindowInsetsListener(OnApplyWindowInsetsListener { view: View?, insets: WindowInsets? ->
            this.applyInsets(
                view!!,
                insets!!
            )!!
        })
        setContentView(root)

        if (state != null && web!!.restoreState(state) != null) {
            loadedUrl = state.getString(STATE_URL)
        } else {
            load(getIntent())
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        load(intent)
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        web!!.saveState(state)
        state.putString(STATE_URL, loadedUrl)
    }

    // Opened from the app, back returns to it; opened alone from the launcher shortcut, the
    // panel stays loaded in the background instead.
    override fun onBackPressed() {
        if (web!!.canGoBack()) web!!.goBack()
        else if (isTaskRoot()) moveTaskToBack(true)
        else finish()
    }

    override fun onDestroy() {
        web!!.destroy()
        super.onDestroy()
    }

    // Reopening keeps the current page unless the panel address changed. The launcher shortcut
    // carries no URL, so it is resolved off the main thread the same way the app does.
    private fun load(intent: Intent?) {
        val explicit = intent?.getStringExtra(EXTRA_URL)
        if (explicit != null) {
            loadResolved(explicit)
            return
        }
        val appContext = applicationContext
        Thread {
            val url = MainActivity.webPanelUrl(appContext)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) loadResolved(url)
            }
        }.start()
    }

    private fun loadResolved(url: String) {
        if (url == loadedUrl) return
        loadedUrl = url
        web?.loadUrl(url)
    }

    private fun applyInsets(view: View, insets: WindowInsets): WindowInsets? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bars = insets.getInsets(
                (WindowInsets.Type.systemBars()
                        or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            return WindowInsets.CONSUMED
        }
        view.setPadding(
            insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
            insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom()
        )
        return insets.consumeSystemWindowInsets()
    }

    companion object {
        const val EXTRA_URL: String = "dev.calibox.tsu.PANEL_URL"
        private const val STATE_URL = "panel_url"
    }
}
