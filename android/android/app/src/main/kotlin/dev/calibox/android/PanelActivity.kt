package dev.calibox.android

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.View.OnApplyWindowInsetsListener
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import dev.calibox.android.app.Backup
import dev.calibox.android.app.Endpoint
import org.json.JSONObject

class PanelActivity : Activity() {
    private var web: WebView? = null
    private var loadedUrl: String? = null
    private var expectedOrigin: String? = null
    private var pendingBaseUrl: String = "http://127.0.0.1:9090"
    private var pendingSecret: String = ""
    private var endpointReady = false
    private var reloadedForCurrentConfig = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        web = WebView(this)
        val settings = web!!.getSettings()
        settings.setJavaScriptEnabled(true)
        settings.setDomStorageEnabled(true)
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW)
        web!!.setWebViewClient(object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url ?: return true
                if (isAllowedOrigin(target)) return false
                val scheme = target.scheme?.lowercase()
                if (scheme == "https" || scheme == "http") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val pageUrl = url ?: return
                if (!endpointReady || !isAllowedOrigin(Uri.parse(pageUrl))) return
                val script = buildInjectionScript(pendingBaseUrl, pendingSecret)
                view!!.evaluateJavascript(script) { raw ->
                    if (raw != null && raw.trim() == "true" && !reloadedForCurrentConfig) {
                        reloadedForCurrentConfig = true
                        view.reload()
                    }
                }
            }
        })
        // WebView lets content scroll under its own padding, so insets go on a wrapper
        // and are consumed there; otherwise the page also gets them as CSS safe-area insets.
        val root = FrameLayout(this)
        root.addView(
            web,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        root.setOnApplyWindowInsetsListener(OnApplyWindowInsetsListener { view: View?, insets: WindowInsets? ->
            this.applyInsets(view!!, insets!!)!!
        })
        setContentView(root)
        if (state != null && web!!.restoreState(state) != null) {
            loadedUrl = state.getString(STATE_URL)
            expectedOrigin = state.getString(STATE_ORIGIN)
            resolveEndpoint(getIntent(), loadInitial = false)
        } else {
            load(getIntent())
        }
    }

    private fun isAllowedOrigin(uri: Uri): Boolean {
        val origin = expectedOrigin ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val authority = uri.authority ?: return false
        return "$scheme://$authority".equals(origin, ignoreCase = true)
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
        state.putString(STATE_ORIGIN, expectedOrigin)
    }

    @Suppress("deprecation")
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
        resolveEndpoint(intent, loadInitial = true)
    }

    private fun resolveEndpoint(intent: Intent?, loadInitial: Boolean) {
        val appContext = applicationContext
        Thread {
            val endpoint = Endpoint.resolve(appContext)
            val url = intent?.getStringExtra(EXTRA_URL) ?: endpoint.webPanelUrl()
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase()
            val authority = uri.authority
            val origin = if (scheme == "https" || scheme == "http") "$scheme://$authority" else null
            val host = if (endpoint.host.contains(':')) "[${endpoint.host}]" else endpoint.host
            val baseUrl = "http://$host:${endpoint.port}"
            val allowMixedLan = scheme == "https" && !Backup.isLoopbackHost(endpoint.host)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    expectedOrigin = origin
                    pendingBaseUrl = baseUrl
                    pendingSecret = endpoint.secret
                    endpointReady = true
                    reloadedForCurrentConfig = false
                    web?.settings?.mixedContentMode = if (allowMixedLan) {
                        WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    } else {
                        WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }
                    if (loadInitial && origin != null && url != loadedUrl) {
                        loadedUrl = url
                        web?.loadUrl(url)
                    } else if (!loadInitial && origin != null) {
                        val current = web?.url
                        if (current != null && isAllowedOrigin(Uri.parse(current))) {
                            val script = buildInjectionScript(pendingBaseUrl, pendingSecret)
                            web?.evaluateJavascript(script) { raw ->
                                if (raw != null && raw.trim() == "true" && !reloadedForCurrentConfig) {
                                    reloadedForCurrentConfig = true
                                    web?.reload()
                                }
                            }
                        }
                    }
                }
            }
        }.start()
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
        private const val STATE_ORIGIN = "panel_origin"

        internal fun buildInjectionScript(baseUrl: String, secret: String): String {
            val payload = JSONObject()
                .put("baseURL", baseUrl)
                .put("secret", secret)
            val quoted = JSONObject.quote(payload.toString())
            return """
                (function() {
                  try {
                    var key = 'calibox.dashboard';
                    var cur = JSON.parse(localStorage.getItem(key) || '{}');
                    var list = Array.isArray(cur.clashAPIConfigs) ? cur.clashAPIConfigs : [];
                    var next = JSON.parse($quoted);
                    var idx = list.findIndex(function(x) { return x && x.baseURL === next.baseURL; });
                    var prev = idx >= 0 ? list[idx] : null;
                    var changed = !prev || prev.secret !== next.secret || cur.selectedClashAPIConfigIndex !== idx;
                    var entry = { baseURL: next.baseURL, secret: next.secret, addedAt: (prev && prev.addedAt) ? prev.addedAt : Date.now() };
                    if (idx >= 0) { list[idx] = entry; } else { list.push(entry); idx = list.length - 1; }
                    cur.clashAPIConfigs = list;
                    cur.selectedClashAPIConfigIndex = idx;
                    localStorage.setItem(key, JSON.stringify(cur));
                    return changed;
                  } catch (e) {
                    return false;
                  }
                })();
            """.trimIndent()
        }
    }
}
