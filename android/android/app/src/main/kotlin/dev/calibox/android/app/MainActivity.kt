package dev.calibox.android.app

import org.json.JSONObject
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.*
import android.view.View.OnApplyWindowInsetsListener
import android.view.View.OnLayoutChangeListener
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.*
import dev.calibox.android.GeoDownload
import dev.calibox.android.Lang
import dev.calibox.android.PanelActivity
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import dev.calibox.android.VpnCoreService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.concurrent.Volatile
import kotlin.math.max

/** Native replacement for the web dashboard, plus root deployment of caliboxd or VPN mode.  */
class MainActivity : Activity() {
    internal fun interface Work<T> {
        @Throws(Exception::class)
        fun run(): T
    }

    internal fun interface Done<T> {
        fun accept(value: T)
    }

    val io: ExecutorService = Executors.newCachedThreadPool()
    val main: Handler = Handler(Looper.getMainLooper())

    @Volatile
    private var endpoint: Endpoint? = null
    private lateinit var pages: Array<Page>
    private var current = -1
    private var resumed = false
    private var destroyed = false
    private val dialogs: MutableSet<Dialog> = HashSet<Dialog>()

    /** Keeps the header's connection state current on every tab, not just the home page.  */
    private val statusPoll = Runnable { this.pollStatus() }

    private var titleView: TextView? = null
    private var subtitleView: TextView? = null
    private var actions: LinearLayout? = null
    private var content: PagePager? = null
    private var header: LinearLayout? = null
    private var nav: FrameLayout? = null
    private lateinit var navIcons: Array<ImageView?>
    private lateinit var navButtons: Array<View?>
    private lateinit var navLabels: Array<TextView?>
    private var navPosition = 0f
    private var navInset = 0
    private var navIndicator: View? = null
    private val navColors = ArgbEvaluator()
    internal var settings: SettingsPage? = null
    internal var dashboard: DashboardPage? = null
    private var home: HomePage? = null
    internal var statsFlags: StatsControl.Flags? = null
    private var night = false
    private val underNav: MutableList<View> = ArrayList<View>()
    private var navSpace = 0
    private var navTravel = 0
    private var holdNavHidden = false
    private var fabSlot: FrameLayout? = null
    private var navHidden = false

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(Theme.wrap(Lang.wrap(base)))
    }

    // uiMode is handled here so a system dark-mode switch only rebuilds when the app follows it.
    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config!!)
        if (Theme.mode(this) == Theme.MODE_SYSTEM && night != Theme.night(this)) recreate()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        night = Theme.night(this)
        getWindow().setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Ui.color(this, R.color.app_background)))
        getWindow().getDecorView().setAlpha(1f)
        endpoint = Endpoint.initial(this)
        settings = SettingsPage(this)
        home = HomePage(this)
        dashboard = DashboardPage(this)
        pages = arrayOf<Page>(home!!, dashboard!!, settings!!)
        setContentView(buildShell())
        edgeToEdge()
        select(if (state == null) 0 else state.getInt(STATE_TAB, 0))
        refreshEndpoint(null)
        ServiceWidget.refresh(this)
        if (state == null) handleIntent(getIntent())
        if (state == null) startupCheck()
        if (state == null) {
            ProfileAutoUpdateService.syncAsync(this)
            main.post { if (!destroyed) dashboard!!.profile.autoUpdate() }
        }
        if (state == null) onboard()
        if (state == null) requestNotifications()
    }

    /** The status notification needs this on Android 13+; the battery prompt follows its answer. */
    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        } else requestBatteryExemption()
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(request, permissions, results)
        if (request == REQUEST_NOTIFICATIONS) requestBatteryExemption()
    }

    /** Asked once: a declined exemption stays changeable in system settings. */
    @android.annotation.SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val prefs = Prefs.get(this)
        if (prefs.getBoolean(Prefs.BATTERY_ASKED, false)) return
        val power = getSystemService(android.os.PowerManager::class.java)
        if (power.isIgnoringBatteryOptimizations(packageName)) return
        prefs.edit().putBoolean(Prefs.BATTERY_ASKED, true).apply()
        // MIUI/HyperOS answers the standard request with a battery page that has no option to
        // change; its own autostart and battery saver switches live in App info.
        if (Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)) {
            val dialog = android.app.AlertDialog.Builder(this)
                .setTitle(R.string.keepalive_title)
                .setMessage(R.string.keepalive_message)
                .setNegativeButton(R.string.keepalive_later, null)
                .setPositiveButton(R.string.keepalive_open) { _, _ ->
                    try {
                        startActivity(
                            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(android.net.Uri.parse("package:$packageName"))
                        )
                    } catch (e: ActivityNotFoundException) {
                    }
                }
                .create()
            track(dialog, null)
            dialog.show()
            return
        }
        try {
            startActivity(
                Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(android.net.Uri.parse("package:$packageName"))
            )
        } catch (e: ActivityNotFoundException) {
        }
    }

    private class StartupResult(
        val status: Deployer.Status,
        val started: Boolean?,
        val outdatedRootCore: Boolean
    )

    /** Runs one status check on app launch for both auto-start and outdated-root-core notice. */
    private fun startupCheck() {
        async<StartupResult>(Work {
            val status = Deployer.currentStatus(this)
            val started: Boolean? = if (status.vpn) {
                if (status.kernelBundled && status.profile && !status.daemonRunning) {
                    // A root daemon left running would hold the ports the VPN core needs.
                    Deployer.stopRootDaemonIfNeeded(this)
                    true
                } else null
            } else if (status.root && status.daemonInstalled() && status.kernelInstalled()
                && status.profile && !status.daemonRunning
            ) {
                Deployer.start()
                false
            } else null
            val outdated = !status.vpn && status.root && status.directory
                    && !SettingsPage.isCurrent(status, Deployer.payload(this))
            StartupResult(status, started, outdated)
        }, Done { result: StartupResult ->
            home!!.applyStatus(result.status)
            if (result.started == true) VpnCoreService.startStandby(this)
            if (result.started != null) home!!.onCoreStarting(result.started)
            if (result.outdatedRootCore) showOutdatedRootCoreDialog()
        }, Done { e: Exception -> showErrorOrToast(message(e)) })
    }

    /** Opening the app starts the core: VPN mode without the VPN, root mode as its daemon.  */
    fun autoStart() {
        // null: nothing to start; true: start the VPN core; false: the root daemon was started.
        async<Boolean?>(Work {
            val status = Deployer.currentStatus(this)
            if (status.vpn) {
                if (status.kernelBundled && status.profile && !status.daemonRunning) {
                    // A root daemon left running would hold the ports the VPN core needs.
                    Deployer.stopRootDaemonIfNeeded(this)
                    true
                } else null
            } else if (status.root && status.daemonInstalled() && status.kernelInstalled()
                && status.profile && !status.daemonRunning
            ) {
                Deployer.start()
                false
            } else null
        }, Done { started: Boolean? ->
            if (started == true) VpnCoreService.startStandby(this)
            if (started != null) home!!.onCoreStarting(started)
        }, Done { e: Exception -> showErrorOrToast(message(e)) })
    }

    private fun showOutdatedRootCoreDialog() {
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(R.string.core_update_title)
            .setMessage(R.string.core_update_message)
            .setNegativeButton(R.string.core_update_later, null)
            .setPositiveButton(R.string.core_update_now) { _, _ ->
                openSettings()
                settings!!.installNow()
            }
            .create()
        track(dialog, null)
        dialog.show()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null || ACTION_START_VPN != intent.getAction()) return
        select(0)
        if (startVpn()) home!!.onVpnStarting()
    }

    /**
     * Starts VPN mode, or asks for the VPN permission and starts it once granted. Returns
     * whether it started right away.
     */
    @Suppress("deprecation")
    fun startVpn(): Boolean {
        val consent = VpnService.prepare(this)
        if (consent == null) {
            VpnCoreService.start(this)
            return true
        }
        try {
            startActivityForResult(consent, REQUEST_VPN)
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.vpn_permission_denied))
        }
        return false
    }

    /** While the core downloads a database for the rules, starting it takes longer. */
    var downloading: Boolean = false
        private set
    internal var currentDownload: GeoDownload? = null
        private set
    private var downloadBar: View? = null
    private var downloadText: TextView? = null
    private var downloadProgress: ProgressBar? = null
    private val downloads = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = showDownload(GeoDownload.from(intent))
    }

    private fun buildDownloadBar(): View {
        val bar = Ui.vertical(this)
        bar.setPadding(Ui.dp(this, 20f), Ui.dp(this, 4f), Ui.dp(this, 20f), Ui.dp(this, 8f))
        downloadText = Ui.text(this, "", 13f, R.color.app_on_surface)
        bar.addView(downloadText, Ui.matchWidth())
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        val primary = ColorStateList.valueOf(Ui.color(this, R.color.app_primary))
        progress.max = 1000
        progress.progressTintList = primary
        progress.indeterminateTintList = primary
        bar.addView(progress, Ui.margins(Ui.matchWidth(), this, 0f, 6f, 0f, 0f))
        downloadProgress = progress
        bar.visibility = View.GONE
        downloadBar = bar
        return bar
    }

    internal fun showDownload(progress: GeoDownload?) {
        currentDownload = progress
        downloading = progress != null
        downloadBar?.visibility = if (progress != null) View.VISIBLE else View.GONE
        if (progress != null) {
            downloadText?.text = progress.text()
            val permille = progress.permille()
            downloadProgress?.isIndeterminate = permille == null
            if (permille != null) downloadProgress?.progress = permille
        }
        home?.onDownloadProgress(progress)
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onResume() {
        super.onResume()
        resumed = true
        val filter = android.content.IntentFilter(GeoDownload.ACTION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(downloads, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(downloads, filter)
        async<GeoDownload?>(
            Work { GeoDownload.current(this) ?: Deployer.currentStatus(this).geoDownload },
            Done { initial -> if (resumed && initial != null) showDownload(initial) }
        )
        if (current >= 0) pages[current].onShow()
        main.removeCallbacks(statusPoll)
        main.post(statusPoll)
    }

    override fun onPause() {
        resumed = false
        unregisterReceiver(downloads)
        showDownload(null)
        main.removeCallbacks(statusPoll)
        if (current >= 0) pages[current].onHide()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        content!!.cancelAnimation()
        // Recreated for a language change, for example: open dialogs would leak the window.
        for (dialog in ArrayList<Dialog>(dialogs)) dialog.dismiss()
        dialogs.clear()
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt(STATE_TAB, current)
    }

    @Suppress("deprecation")
    override fun onBackPressed() {
        if (current != 0) select(0)
        else super.onBackPressed()
    }

    /** First launch with no profile: say what the app needs and offer the ways to add one.  */
    private fun onboard() {
        val prefs = Prefs.get(this)
        if (prefs.getBoolean(Prefs.ONBOARDED, false)) return
        async<Profiles>(Work { ProfileStore.load(this) }, Done { profiles: Profiles ->
            prefs.edit().putBoolean(Prefs.ONBOARDED, true).apply()
            if (profiles.list.isNotEmpty()) return@Done
            openDashboard(DashboardPage.Companion.PROFILE)
            dashboard!!.profile.chooseSource(getString(R.string.onboard_title), getString(R.string.onboard_message))
        })
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val scan = com.google.zxing.integration.android.IntentIntegrator.parseActivityResult(request, result, data)
        if (scan != null) {
            val text = scan.contents
            if (text != null) {
                openDashboard(DashboardPage.Companion.PROFILE)
                dashboard!!.profile.scanned(text)
            }
            return
        }
        if (request == REQUEST_PROFILE && result == RESULT_OK && data != null && data.getData() != null) {
            openDashboard(DashboardPage.Companion.PROFILE)
            dashboard!!.profile.importProfile(checkNotNull(data.data))
        }
        val uri = data?.data
        if (result == RESULT_OK && uri != null) {
            if (request == REQUEST_BACKUP_EXPORT) settings!!.backupExported(uri)
            if (request == REQUEST_BACKUP_IMPORT) settings!!.backupPicked(uri)
            if (request == REQUEST_TEXT_EXPORT) {
                val payload = pendingExportText
                pendingExportText = null
                if (payload != null) {
                    async<Unit>(
                        Work {
                            val out = contentResolver.openOutputStream(uri)
                                ?: throw java.io.IOException("Cannot open destination URI")
                            out.use { it.write(payload.toByteArray(java.nio.charset.StandardCharsets.UTF_8)) }
                        },
                        Done { toast(getString(R.string.capture_exported_ok)) },
                        Done { e -> showErrorOrToast(message(e)) }
                    )
                }
            }
        }
        if (request == REQUEST_VPN) {
            if (result == RESULT_OK) {
                VpnCoreService.start(this)
                home!!.onVpnStarting()
                settings?.onVpnConsentResult(true)
            } else {
                toast(getString(R.string.vpn_permission_denied))
                home!!.onVpnConsentCanceled()
                settings?.onVpnConsentResult(false)
            }
        }
    }

    /** Rebuilds the activity for a new theme, fading out first so the switch isn't a flash.  */
    fun restyle() {
        // Only the content fades: recreate() keeps the window and its decor view, so an alpha
        // left on the decor would hide the new activity.
        val root = findViewById<View>(android.R.id.content)
        root.animate().alpha(0f).setDuration(140).withEndAction(Runnable { this.recreate() }).start()
    }

    internal fun endpoint(): Endpoint {
        return endpoint!!
    }

    internal fun api(): Controller {
        return endpoint!!.controller()
    }

    /** Dismissed with the activity; forgotten once it closes by itself.  */
    fun track(dialog: Dialog, closed: Runnable?) {
        dialogs.add(dialog)
        dialog.setOnDismissListener(DialogInterface.OnDismissListener { d: DialogInterface? ->
            dialogs.remove(dialog)
            if (closed != null) closed.run()
        })
    }

    internal fun isActive(page: Page): Boolean {
        return resumed && current >= 0 && pages[current].contains(page)
    }

    fun select(index: Int) {
        content!!.select(index, current >= 0)
    }

    /** Commit lifecycle/chrome once settling ends; previews do not start polling.  */
    private fun activatePage(index: Int) {
        if (index == current) return
        if (current >= 0 && resumed) pages[current].onHide()
        if (current >= 0) pages[current].shown = false
        current = index
        val page = pages[index]
        setHeaderLifted(false)
        navTravel = 0
        holdNavHidden = false
        setNavHidden(false)
        showFloatingAction(page.floatingAction())
        refreshChrome(page)
        for (i in navButtons.indices) navButtons[i]!!.setSelected(i == index)
        page.shown = true
        if (resumed) page.onShow()
    }

    /** The same fractional position renders the page and the floating navigation pill.  */
    private fun updateNavigation(position: Float) {
        if (navIndicator == null) return
        navPosition = position
        val slot = nav!!.getWidth() / pages.size.toFloat()
        navIndicator!!.setTranslationX(slot * position + (slot - Ui.dp(this, NAV_PILL)) / 2)
        val inactive = Ui.color(this, R.color.app_on_surface_variant)
        val active = Ui.color(this, R.color.app_on_secondary_container)
        val activeLabel = Ui.color(this, R.color.app_on_surface)
        for (i in navIcons.indices) {
            val weight = PagerMotion.weight(position, i)
            val color = navColors.evaluate(weight, inactive, active) as Int
            navIcons[i]!!.setImageTintList(ColorStateList.valueOf(color))
            navIcons[i]!!.setScaleX(.94f + .06f * weight)
            navIcons[i]!!.setScaleY(.94f + .06f * weight)
            navLabels[i]!!.setTextColor(navColors.evaluate(weight, inactive, activeLabel) as Int)
        }
        if (content!!.isMoving) setNavHidden(false)
    }

    /** Header title and toolbar actions of the page on screen; a page calls it when its part changes.  */
    internal fun refreshChrome(page: Page) {
        if (current < 0 || pages[current] !== page) return
        setTitleAnimated(checkNotNull(page.title()))
        actions!!.removeAllViews()
        page.addActions(checkNotNull(actions))
    }

    /** A dashboard part's toolbar depends on what it loaded.  */
    internal fun refreshDashboardChrome() {
        dashboard?.let { refreshChrome(it) }
    }

    /** LibChecker-style text switch: the old title slides up and out, the new one rises in.  */
    private fun setTitleAnimated(title: String) {
        if (title.contentEquals(titleView!!.getText())) return
        if (titleView!!.getText().length == 0) {
            titleView!!.setText(title)
            return
        }
        val shift = Ui.dp(this, 10f).toFloat()
        titleView!!.animate().cancel()
        titleView!!.animate().alpha(0f).translationY(-shift).setDuration(110).withEndAction(Runnable {
            titleView!!.setText(title)
            titleView!!.setTranslationY(shift)
            titleView!!.animate().alpha(1f).translationY(0f).setDuration(220)
                .setInterpolator(DecelerateInterpolator(2f)).start()
        }).start()
    }

    private var headerLifted = false

    /** The header takes the surface colour and a hairline shadow once content scrolls under it.  */
    internal fun contentScrolled(page: Page, scrolled: Boolean) {
        if (current >= 0 && pages[current].contains(page)) setHeaderLifted(scrolled)
    }

    /**
     * Content moved by dy pixels (positive towards the end). Reading on hides the navigation,
     * any scroll back brings it straight back, and so does reaching the top.
     */
    fun navScrolled(dy: Int, atTop: Boolean) {
        if (content!!.isMoving) return
        if (holdNavHidden) {
            if (atTop) return
            holdNavHidden = false
        }
        if (atTop) {
            navTravel = 0
            setNavHidden(false)
            return
        }
        // Small jitters in either direction are ignored until they add up.
        if (dy > 0 != navTravel > 0) navTravel = 0
        navTravel += dy
        val threshold = Ui.dp(this, 24f)
        if (navTravel > threshold) setNavHidden(true)
        else if (navTravel < -threshold / 3) setNavHidden(false)
    }

    private fun setNavHidden(hidden: Boolean) {
        if (hidden == navHidden) return
        navHidden = hidden
        val distance =
            (nav!!.getHeight() + (nav!!.getLayoutParams() as FrameLayout.LayoutParams).bottomMargin).toFloat()
        nav!!.animate().cancel()
        nav!!.animate().translationY(if (hidden) distance else 0f).alpha(if (hidden) 0f else 1f)
            .setDuration((if (hidden) 200 else 260).toLong())
            .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
            .start()
        // The floating action stays, dropping into the space the navigation leaves.
        fabSlot!!.animate().cancel()
        fabSlot!!.animate().translationY(if (hidden) (nav!!.getHeight() - navInset).toFloat() else 0f)
            .setDuration((if (hidden) 200 else 260).toLong())
            .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
            .start()
    }

    private fun setHeaderLifted(lifted: Boolean) {
        if (lifted == headerLifted) return
        headerLifted = lifted
        val from = Ui.color(this, if (lifted) R.color.app_background else R.color.app_nav)
        val to = Ui.color(this, if (lifted) R.color.app_nav else R.color.app_background)
        val fade = ValueAnimator.ofArgb(from, to)
        fade.setDuration(200)
        fade.addUpdateListener(AnimatorUpdateListener { a: ValueAnimator? -> header!!.setBackgroundColor(a!!.getAnimatedValue() as Int) })
        fade.start()
        header!!.animate().translationZ((if (lifted) Ui.dp(this, 3f) else 0).toFloat()).setDuration(200).start()
    }

    fun openSettings() {
        select(2)
    }

    private var pendingExportText: String? = null

    fun exportTextDocument(fileName: String, mimeType: String, content: String) {
        pendingExportText = content
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        try {
            @Suppress("deprecation")
            startActivityForResult(intent, REQUEST_TEXT_EXPORT)
        } catch (e: ActivityNotFoundException) {
            showErrorOrToast(message(e))
        }
    }

    fun openConnectionsWithFilter(query: String) {
        openDashboard(DashboardPage.CONNECTIONS)
        dashboard!!.connections.applyExternalQuery(query)
    }

    fun openCaptureWithFilter(query: String) {
        openDashboard(DashboardPage.CAPTURE)
        dashboard!!.capture.applyExternalQuery(query)
    }

    fun addHostToMitm(hostPattern: String, onDone: (() -> Unit)? = null) {
        val clean = hostPattern.trim()
        if (clean.isEmpty()) return
        val api = api()
        async<Boolean>(
            Work {
                val cur = api.json("/mitm/hosts")
                val hostsArr = cur.optJSONArray("hosts") ?: org.json.JSONArray()
                val exclArr = cur.optJSONArray("excluded_hosts") ?: org.json.JSONArray()
                val nextHosts = org.json.JSONArray()
                var exists = false
                for (i in 0 until hostsArr.length()) {
                    val h = hostsArr.optString(i, "").trim()
                    if (h.isNotEmpty()) {
                        nextHosts.put(h)
                        if (h.equals(clean, ignoreCase = true)) exists = true
                    }
                }
                if (!exists) {
                    nextHosts.put(clean)
                    val payload = JSONObject()
                        .put("hosts", nextHosts)
                        .put("excluded_hosts", exclArr)
                    api.send("PUT", "/mitm/hosts", payload.toString())
                }
                !exists
            },
            Done { added ->
                toast(
                    getString(
                        if (added) R.string.capture_mitm_host_added else R.string.capture_mitm_host_exists,
                        clean
                    )
                )
                onDone?.invoke()
            },
            Done { e -> showErrorOrToast(message(e)) }
        )
    }

    fun openDashboard(tab: String) {
        select(1)
        dashboard!!.show(tab)
    }

    fun coreChanged() {
        for (page in pages) page.onEndpointChanged()
    }

    fun openWebPanel() {
        startActivity(
            Intent(this, PanelActivity::class.java)
                .putExtra(PanelActivity.EXTRA_URL, endpoint!!.webPanelUrl())
        )
    }

    /** Re-reads panel.json (or the profile) and tells every page.  */
    fun onProxyNodeChanged() {
        home?.onProxyNodeChanged()
    }

    fun refreshEndpoint(after: Runnable?) {
        async<Endpoint>(Work { Endpoint.resolve(this) }, Done { value: Endpoint ->
            val currentEndpoint = endpoint
            val changed = currentEndpoint == null
                    || value.controller().describe() != api().describe()
                    || value.secret != currentEndpoint.secret
                    || value.source != currentEndpoint.source
                    || value.dashboardUrl != currentEndpoint.dashboardUrl
            endpoint = value
            if (changed) for (page in pages) page.onEndpointChanged()
            if (after != null) after.run()
        })
    }

    fun setSubtitle(value: String?) {
        subtitleView!!.setCompoundDrawablesRelative(null, null, null, null)
        subtitleView!!.setText(value)
    }

    /** The controller state as a small coloured icon before the text.  */
    /** Subtitle for a reachable core: its version, and whether traffic goes through it (VPN or TUN).  */
    fun showCore(version: JSONObject, config: JSONObject) {
        val ver = version.optString("version", getString(R.string.home_unknown_version))
        val core = if (ver.startsWith("calibox", ignoreCase = true)) {
            ver
        } else {
            getString(R.string.home_subtitle_connected, ver)
        }
        val tun = config.optJSONObject("tun")?.optBoolean("enable") == true
        StatsControl.fromConfig(config)?.let { updateStatsFlags(it) }
        if (tun) setControllerSubtitle(true, core)
        else setControllerSubtitle(
            true,
            getString(R.string.home_subtitle_off, core, if (VpnCore.vpnMode(this)) "VPN" else "TUN"),
            R.color.app_on_surface_variant
        )
    }

    private fun updateStatsFlags(flags: StatsControl.Flags) {
        if (statsFlags == flags) return
        statsFlags = flags
        home?.onStatsFlagsChanged(flags)
        dashboard?.connections?.onStatsFlagsChanged(flags)
        dashboard?.stats?.onStatsFlagsChanged(flags)
        settings?.onStatsFlagsChanged(flags)
    }

    internal fun onStatsConfigChanged(flags: StatsControl.Flags) {
        statsFlags = flags
        home?.onStatsFlagsChanged(flags)
        dashboard?.connections?.onStatsFlagsChanged(flags)
        dashboard?.stats?.onStatsFlagsChanged(flags)
        settings?.onStatsFlagsChanged(flags)
    }

    fun setControllerSubtitle(connected: Boolean, value: String?, tint: Int = 0) {
        val icon = getDrawable(
            if (connected)
                dev.calibox.android.R.drawable.ic_check_circle
            else
                dev.calibox.android.R.drawable.ic_error
        )!!.mutate()
        icon.setTint(Ui.color(this, if (tint != 0) tint else if (connected) R.color.app_good else R.color.app_error))
        val size = Ui.dp(this, 13f)
        icon.setBounds(0, 0, size, size)
        subtitleView!!.setCompoundDrawablesRelative(icon, null, null, null)
        subtitleView!!.setCompoundDrawablePadding(Ui.dp(this, 5f))
        subtitleView!!.setText(value)
    }

    private fun pollStatus() {
        if (!resumed || destroyed) return
        refreshEndpoint(Runnable {
            val api = api()
            async<Array<JSONObject>?>(
                Work { arrayOf<JSONObject>(api.json("/version"), api.json("/configs")) },
                Done { values: Array<JSONObject>? ->
                    if (downloading && !VpnCore.vpnMode(this)) showDownload(null)
                    showCore(values!![0], values[1])
                },
                Done { _: Exception ->
                    async<GeoDownload?>(
                        Work { Deployer.currentStatus(this).geoDownload },
                        Done { geo ->
                            if (geo != null) {
                                showDownload(geo)
                                setControllerSubtitle(false, geo.text(), R.color.app_warn)
                            } else {
                                if (!VpnCore.vpnMode(this) && downloading) showDownload(null)
                                setControllerSubtitle(false, getString(R.string.home_subtitle_disconnected))
                            }
                        }
                    )
                })
        })
        main.postDelayed(statusPoll, 5000)
    }

    internal fun resetStatusPoll() {
        if (!resumed || destroyed) return
        main.removeCallbacks(statusPoll)
        main.postDelayed(statusPoll, 5000)
    }

    fun toast(message: String?) {
        if (!destroyed) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    /**
     * Shows full error details (such as multi-line kernel rejection traces) in a scrollable,
     * selectable dialog with a Copy button so Android Toast never silently truncates them.
     */
    fun showError(detail: String?, title: String? = null) {
        if (destroyed || detail.isNullOrBlank()) return
        val scroll = ScrollView(this)
        val padH = Ui.dp(this, 20f)
        val padTop = Ui.dp(this, 12f)
        val padBottom = Ui.dp(this, 8f)
        val text = Ui.text(this, detail, 12.5f, R.color.app_on_surface)
        text.setTypeface(Typeface.MONOSPACE)
        text.setTextIsSelectable(true)
        text.setPadding(padH, padTop, padH, padBottom)
        scroll.addView(text, Ui.matchWidth())
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(title ?: getString(R.string.error_dialog_title))
            .setView(scroll)
            .setNeutralButton(R.string.error_copy) { _, _ ->
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("error", detail))
                toast(getString(R.string.error_copied))
            }
            .setPositiveButton(R.string.error_close, null)
            .create()
        track(dialog, null)
        dialog.show()
    }

    /** Uses a full dialog for multi-line or long errors that a Toast would clip. */
    fun showErrorOrToast(detail: String?, title: String? = null) {
        if (destroyed || detail.isNullOrBlank()) return
        if (detail.contains('\n') || detail.length > 90) showError(detail, title)
        else toast(detail)
    }

    /** Runs work on the IO pool; errors become a toast or error dialog unless the activity is gone.  */
    internal fun <T> async(work: Work<T>, done: Done<T>) {
        async(work, done, null)
    }

    internal fun <T> async(work: Work<T>, done: Done<T>?, failed: Done<Exception>?) {
        if (destroyed) return
        try {
            io.execute(Runnable {
                try {
                    val value = work.run()
                    main.post(Runnable {
                        if (!destroyed && done != null) done.accept(value)
                    })
                } catch (e: Exception) {
                    main.post(Runnable {
                        if (destroyed) return@Runnable
                        if (failed != null) failed.accept(e)
                        else showErrorOrToast(message(e))
                    })
                }
            })
        } catch (ignored: RejectedExecutionException) {
        }
    }

    private fun buildShell(): View {
        val root = Ui.vertical(this)
        root.setBackgroundColor(Ui.color(this, R.color.app_background))

        header = Ui.horizontal(this)
        header!!.setBackgroundColor(Ui.color(this, R.color.app_background))
        header!!.setPadding(Ui.dp(this, 20f), Ui.dp(this, 8f), Ui.dp(this, 8f), Ui.dp(this, 8f))
        val titles = Ui.vertical(this)
        titleView = Ui.text(this, "", 22f, R.color.app_on_surface)
        subtitleView = Ui.single(Ui.text(this, "", 12f, R.color.app_on_surface_variant))
        titles.addView(titleView)
        titles.addView(subtitleView)
        header!!.addView(titles, Ui.weight(1f))
        actions = Ui.horizontal(this)
        header!!.addView(actions, Ui.wrap())
        root.addView(header, Ui.matchWidth())
        root.addView(buildDownloadBar(), Ui.matchWidth())

        // The navigation floats over the content, which scrolls on underneath it.
        val body = FrameLayout(this)
        root.addView(
            body, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        content = PagePager(this, pages.size, object : PagePager.Listener {
            override fun createPage(index: Int): View? {
                return pages[index].view()
            }

            override fun onProgress(position: Float) {
                updateNavigation(position)
            }

            override fun onSelected(index: Int) {
                activatePage(index)
            }

            override fun swipesInside(): Boolean {
                return navHidden && current >= 0 && pages[current].hasInnerLevels()
            }

            override fun swipeInside(direction: Int) {
                if (current < 0) return
                // The new part opens at its top; that must not bring the navigation back.
                holdNavHidden = true
                // Swiping past the last part brings the navigation back, so the next swipe changes pages.
                if (!pages[current].swipeInside(direction)) {
                    holdNavHidden = false
                    setNavHidden(false)
                }
            }
        })
        body.addView(
            content, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // The dashboard's phone navigation: a full-width bar with a pill behind the icon and a label.
        nav = FrameLayout(this)
        nav!!.setBackgroundColor(Ui.color(this, R.color.app_nav))
        // Taps between the items must not reach the page underneath.
        nav!!.setClickable(true)
        nav!!.addOnLayoutChangeListener(OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int ->
            if (r - l != or - ol) updateNavigation(navPosition)
            updateNavSpace()
        })
        navIcons = arrayOfNulls<ImageView>(pages.size)
        navButtons = arrayOfNulls<View>(pages.size)
        navLabels = arrayOfNulls<TextView>(pages.size)
        navIndicator = View(this)
        navIndicator!!.setBackground(
            Ui.rounded(Ui.color(this, R.color.app_secondary_container), Ui.dp(this, 15f).toFloat())
        )
        val pill = FrameLayout.LayoutParams(Ui.dp(this, NAV_PILL), Ui.dp(this, 30f))
        pill.topMargin = Ui.dp(this, 8f)
        nav!!.addView(navIndicator, pill)
        val navRow = Ui.horizontal(this)
        for (i in pages.indices) {
            val index = i
            val item = Ui.vertical(this)
            item.setGravity(Gravity.CENTER_HORIZONTAL)
            item.setPadding(0, Ui.dp(this, 8f), 0, Ui.dp(this, 8f))
            val iconBox = FrameLayout(this)
            val icon = Ui.icon(this, pages[i].icon(), R.color.app_on_surface_variant, 22f)
            iconBox.addView(
                icon, FrameLayout.LayoutParams(Ui.dp(this, 22f), Ui.dp(this, 22f), Gravity.CENTER)
            )
            item.addView(iconBox, LinearLayout.LayoutParams(Ui.dp(this, NAV_PILL), Ui.dp(this, 30f)))
            val label = Ui.single(Ui.text(this, pages[i].navTitle(), 11f, R.color.app_on_surface_variant))
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            item.addView(label, Ui.margins(Ui.wrap(), this, 0f, 3f, 0f, 0f))
            item.setOnClickListener(View.OnClickListener { v: View? -> select(index) })
            item.setContentDescription(pages[i].navTitle())
            navIcons[i] = icon
            navButtons[i] = item
            navLabels[i] = label
            navRow.addView(item, Ui.weight(1f))
        }
        nav!!.addView(
            navRow, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val divider = View(this)
        divider.setBackgroundColor(Ui.color(this, R.color.app_outline))
        nav!!.addView(divider, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, Ui.dp(this, 1f))))
        body.addView(
            nav, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
            )
        )
        fabSlot = FrameLayout(this)
        fabSlot!!.setClipChildren(false)
        fabSlot!!.setClipToPadding(false)
        body.addView(
            fabSlot, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END
            )
        )
        fabSlot!!.addOnLayoutChangeListener(OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int -> updateNavSpace() })
        root.setOnApplyWindowInsetsListener(OnApplyWindowInsetsListener { view: View?, insets: WindowInsets? ->
            this.applyInsets(
                view!!,
                insets!!
            )
        })
        return root
    }

    @Suppress("deprecation")
    private fun edgeToEdge() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false)
            // Set explicitly: a forced light/dark mode may differ from what the system assumed.
            val light = (WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
            val controller = getWindow().getInsetsController()
            if (controller != null) controller.setSystemBarsAppearance(if (night) 0 else light, light)
        } else {
            val decor = getWindow().getDecorView()
            decor.setSystemUiVisibility(
                (decor.getSystemUiVisibility()
                        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
            )
        }
    }

    @Suppress("deprecation")
    private fun applyInsets(view: View, insets: WindowInsets): WindowInsets {
        val left: Int
        val top: Int
        val right: Int
        val bottom: Int
        var ime = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bars = insets.getInsets(
                WindowInsets.Type.systemBars()
                        or WindowInsets.Type.displayCutout()
            )
            left = bars.left
            top = bars.top
            right = bars.right
            bottom = bars.bottom
            ime = insets.getInsets(WindowInsets.Type.ime()).bottom
        } else {
            left = insets.getSystemWindowInsetLeft()
            top = insets.getStableInsetTop()
            right = insets.getSystemWindowInsetRight()
            bottom = insets.getStableInsetBottom()
            ime = max(0, insets.getSystemWindowInsetBottom() - bottom)
        }
        view.setPadding(left, 0, right, 0)
        header!!.setPadding(Ui.dp(this, 20f), top + Ui.dp(this, 8f), Ui.dp(this, 8f), Ui.dp(this, 8f))
        // The keyboard covers the navigation bar, so it replaces that padding instead of adding.
        val typing = ime > bottom
        nav!!.setVisibility(if (typing) View.GONE else View.VISIBLE)
        navInset = bottom
        nav!!.setPadding(0, 0, 0, bottom)
        content!!.setPadding(0, 0, 0, if (typing) ime else 0)
        updateNavSpace()
        return insets
    }

    /**
     * Gives a scrolling view room at the bottom so its last item can scroll clear of the
     * floating navigation. Its own bottom padding is kept and added to.
     */
    fun floatAbove(scroller: ViewGroup) {
        scroller.setTag(R.id.ui_nav_base, scroller.getPaddingBottom())
        scroller.setClipToPadding(false)
        underNav.add(scroller)
        padUnderNav(scroller)
        if (scroller is AbsListView) watchList(scroller)
    }

    /** Lists report positions, not offsets, so the movement is measured on the first visible row.  */
    private fun watchList(list: AbsListView) {
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            private var lastPosition = -1
            private var lastTop = 0

            override fun onScrollStateChanged(view: AbsListView?, state: Int) {}

            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                val child = view.getChildAt(0)
                if (child == null) return
                val top = child.getTop()
                val atTop = first == 0 && top >= view.getPaddingTop()
                if (lastPosition >= 0) {
                    val dy = if (first == lastPosition)
                        lastTop - top
                    else
                        if (first > lastPosition) Ui.dp(this@MainActivity, 48f) else -Ui.dp(this@MainActivity, 48f)
                    if (dy != 0 || atTop) navScrolled(dy, atTop)
                }
                lastPosition = first
                lastTop = top
            }
        })
    }

    private fun showFloatingAction(action: View?) {
        if (fabSlot!!.getChildCount() > 0 && fabSlot!!.getChildAt(0) === action) return
        fabSlot!!.removeAllViews()
        if (action == null) {
            updateNavSpace()
            return
        }
        if (action.getParent() != null) (action.getParent() as ViewGroup).removeView(action)
        fabSlot!!.addView(action)
        action.setScaleX(0.5f)
        action.setScaleY(0.5f)
        action.setAlpha(0f)
        action.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320)
            .setInterpolator(OvershootInterpolator(1.8f)).start()
    }

    /** The floating action sits above the navigation, at its end.  */
    private fun placeFloatingAction() {
        val params = fabSlot!!.getLayoutParams() as FrameLayout.LayoutParams
        val bottom = Ui.dp(this, 12f) + if (nav!!.getVisibility() == View.VISIBLE) nav!!.getHeight() else navInset
        if (params.bottomMargin == bottom && params.rightMargin == Ui.dp(this, 16f)) return
        params.bottomMargin = bottom
        params.rightMargin = Ui.dp(this, 16f)
        fabSlot!!.setLayoutParams(params)
    }

    private fun updateNavSpace() {
        placeFloatingAction()
        var space = 0
        if (nav!!.getVisibility() == View.VISIBLE && nav!!.getHeight() > 0) {
            space = (nav!!.getHeight() + (nav!!.getLayoutParams() as FrameLayout.LayoutParams).bottomMargin
                    + Ui.dp(this, 8f))
        }
        if (fabSlot!!.getChildCount() > 0 && fabSlot!!.getHeight() > 0) {
            space = max(
                space, (fabSlot!!.getHeight()
                        + (fabSlot!!.getLayoutParams() as FrameLayout.LayoutParams).bottomMargin + Ui.dp(this, 8f))
            )
        }
        if (space == navSpace) return
        navSpace = space
        for (view in underNav) padUnderNav(view)
    }

    private fun padUnderNav(view: View) {
        val base = view.getTag(R.id.ui_nav_base)
        view.setPadding(
            view.getPaddingLeft(), view.getPaddingTop(), view.getPaddingRight(),
            (if (base is Int) base else 0) + navSpace
        )
    }

    companion object {
        /** Opens the app and starts VPN mode, asking for the VPN permission first if needed.  */
        const val ACTION_START_VPN: String = "dev.calibox.tsu.action.START_VPN"
        const val REQUEST_PROFILE: Int = 41
        const val REQUEST_VPN: Int = 42
        const val REQUEST_BACKUP_EXPORT: Int = 43
        const val REQUEST_BACKUP_IMPORT: Int = 44
        private const val REQUEST_NOTIFICATIONS = 45
        const val REQUEST_TEXT_EXPORT: Int = 46
        private const val STATE_TAB = "tab"
        private const val NAV_PILL = 56f

        /** For the launcher shortcut, which opens the panel without going through this activity.  */
        fun webPanelUrl(context: Context): String {
            return Endpoint.resolve(context).webPanelUrl()
        }

        fun message(e: Exception): String {
            val text = e.message
            return if (text.isNullOrEmpty()) e.javaClass.simpleName else text
        }
    }
}
