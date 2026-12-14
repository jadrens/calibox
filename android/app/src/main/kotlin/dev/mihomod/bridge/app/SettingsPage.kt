package dev.mihomod.bridge.app

import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.View.OnFocusChangeListener
import android.view.inputmethod.EditorInfo
import android.widget.*
import android.widget.TextView.OnEditorActionListener
import dev.mihomod.bridge.Lang
import dev.mihomod.bridge.R
import dev.mihomod.bridge.VpnCore
import dev.mihomod.bridge.VpnCoreService
import dev.mihomod.bridge.app.Deployer.PayloadFile
import dev.mihomod.bridge.app.MainActivity.Done
import dev.mihomod.bridge.app.MainActivity.Work
import dev.mihomod.bridge.app.Ui.SegmentListener
import dev.mihomod.bridge.app.Ui.Segmented
import dev.mihomod.bridge.app.Ui.StatusLine
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.*
import java.util.function.Consumer

/** Root deployment, core settings and app preferences. Profiles live on the dashboard.  */
internal class SettingsPage(activity: MainActivity) : Page(activity) {
    private var categoryBar: Segmented? = null
    private lateinit var categories: Array<LinearLayout>
    private var categoryScroll: ScrollView? = null

    private var runMode: Segmented? = null
    private var runModeHint: TextView? = null
    private var vpn: Boolean
    private var deploySummary: StatusLine? = null
    private var deployExpand: ImageView? = null
    private var deployDetails: LinearLayout? = null
    private var deployOpen = false
    private var deployCurrent = false
    private var deployState: TextView? = null
    private var installButton: TextView? = null
    private var bootSwitch: Switch? = null
    private var deployLog: TextView? = null
    private var deploying = false
    private var bindingDeploy = false


    private var appsCard: LinearLayout? = null
    private var appsMode: Segmented? = null
    private var appsSummary: TextView? = null
    private var appsChoose: TextView? = null
    private var appsBusy = false
    private var appsPicking = false

    private var coreCard: LinearLayout? = null
    private var coreState: TextView? = null
    private val portInputs: Array<EditText?> = arrayOfNulls<EditText>(PORTS.size)
    private var allowLan: Switch? = null
    private var ipv6: Switch? = null
    private var sniffing: Switch? = null
    private var logLevel: Segmented? = null
    private var tunSwitch: Switch? = null
    private var tunStack: Segmented? = null
    private var tunVpnNote: TextView? = null
    private var bindingCore = false
    private var upgradeRelease: TextView? = null
    private var upgradeAlpha: TextView? = null

    private var geoChoices: LinearLayout? = null
    private var geoCustom: LinearLayout? = null
    private val geoInputs = arrayOfNulls<EditText>(GEO_KEYS.size)
    private var geoSave: TextView? = null

    private var endpointText: TextView? = null
    private var manualSwitch: Switch? = null
    private var hostInput: EditText? = null
    private var portInput: EditText? = null
    private var secretInput: EditText? = null

    init {
        vpn = VpnCore.vpnMode(activity)
    }

    override fun title(): String? {
        return activity.getString(R.string.nav_settings)
    }

    override fun icon(): Int {
        return R.drawable.ic_nav_settings
    }

    /** Cards grouped under a category bar that stays above the scrolling column.  */
    override fun build(): View {
        val a = activity
        val service = Ui.vertical(a)
        service.addView(Ui.collapsible(a, buildDeploy() as LinearLayout, "deploy", true), Ui.cardParams(a))
        service.addView(Ui.collapsible(a, buildApps() as LinearLayout, "apps", true), Ui.cardParams(a))
        service.addView(Ui.collapsible(a, buildBackup() as LinearLayout, "backup", false), Ui.cardParams(a))
        val core = Ui.vertical(a)
        core.addView(Ui.collapsible(a, buildCore() as LinearLayout, "core", true), Ui.cardParams(a))
        core.addView(Ui.collapsible(a, buildGeo() as LinearLayout, "geo", false), Ui.cardParams(a))
        core.addView(Ui.collapsible(a, buildActions() as LinearLayout, "actions", false), Ui.cardParams(a))
        core.addView(Ui.collapsible(a, buildEndpoint() as LinearLayout, "endpoint", false), Ui.cardParams(a))
        val ui = Ui.vertical(a)
        val widgets = AppWidgetManager.getInstance(a)
        if (widgets.isRequestPinAppWidgetSupported()) {
            val addWidget = Ui.button(a, a.getString(R.string.widget_add), false)
            addWidget.setOnClickListener(View.OnClickListener { v: View? ->
                if (!widgets.requestPinAppWidget(
                        ComponentName(a, ServiceWidget::class.java),
                        null, null
                    )
                ) a.toast(a.getString(R.string.widget_add_from_launcher))
            })
            ui.addView(addWidget, Ui.cardParams(a))
        }
        ui.addView(Ui.collapsible(a, buildProxyDisplay() as LinearLayout, "display", true), Ui.cardParams(a))
        ui.addView(Ui.collapsible(a, buildTesting() as LinearLayout, "testing", false), Ui.cardParams(a))
        ui.addView(Ui.collapsible(a, buildAppearance() as LinearLayout, "appearance", true), Ui.cardParams(a))
        ui.addView(Ui.collapsible(a, buildLanguage() as LinearLayout, "language", false), Ui.cardParams(a))
        categories = arrayOf<LinearLayout>(service, core, ui)

        val column = Ui.vertical(a)
        for (category in categories) column.addView(category, Ui.matchWidth())
        categoryScroll = scroll(column)
        cards = null // The visible category staggers its own cards in animateIn.
        categoryBar = Segmented(a).options(
            CATEGORIES, arrayOf<String?>(
                a.getString(R.string.settings_service), a.getString(R.string.settings_core),
                a.getString(R.string.settings_interface)
            )
        ).listener(SegmentListener { category: String? -> this.showCategory(category) })
        val page = Ui.vertical(a)
        page.addView(categoryBar, Ui.margins(Ui.matchWidth(), a, 16f, 4f, 16f, 8f))
        page.addView(
            categoryScroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        val saved = Prefs.get(a).getString(Prefs.SETTINGS_CATEGORY, CATEGORIES[0])
        showCategory(if (Arrays.asList<String?>(*CATEGORIES).contains(saved)) saved else CATEGORIES[0])
        return page
    }

    override fun animateIn(direction: Int) {
        super.animateIn(direction)
        for (category in categories) if (category.getVisibility() == View.VISIBLE) Ui.stagger(category)
    }

    override fun hasInnerLevels(): Boolean = true

    override fun swipeInside(direction: Int): Boolean {
        val current = categories.indexOfFirst { it.getVisibility() == View.VISIBLE }
        val next = current + direction
        if (current < 0 || next !in CATEGORIES.indices) return false
        showCategory(CATEGORIES[next])
        return true
    }

    private fun showCategory(category: String?) {
        categoryBar!!.select(category)
        var before = -1
        for (i in categories.indices) if (categories[i].getVisibility() == View.VISIBLE) before = i
        for (i in categories.indices) {
            val visible = CATEGORIES[i] == category
            categories[i].setVisibility(if (visible) View.VISIBLE else View.GONE)
            if (visible && before >= 0 && before != i) {
                Ui.enter(categories[i], Integer.signum(i - before))
                Ui.stagger(categories[i])
            }
        }
        categoryScroll!!.scrollTo(0, 0)
        Prefs.get(activity).edit().putString(Prefs.SETTINGS_CATEGORY, category).apply()
    }

    override fun onShow() {
        refreshDeploy()
        loadCore()
        bindEndpoint()
    }

    override fun onEndpointChanged() {
        if (!activity.isActive(this)) return
        loadCore()
        bindEndpoint()
    }

    // ----- Deployment ---------------------------------------------------------------------
    private fun buildDeploy(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_install, a.getString(R.string.deploy_title)))
        card.addView(Ui.label(a, a.getString(R.string.mode_title)))
        runMode = Segmented(a).options(
            arrayOf<String>("root", "vpn"),
            arrayOf<String?>(a.getString(R.string.mode_root), a.getString(R.string.mode_vpn))
        )
            .listener(SegmentListener { value: String? ->
                if (!bindingDeploy) switchMode(value == "vpn")
            })
        runMode!!.select(if (vpn) "vpn" else "root")
        card.addView(runMode, Ui.matchWidth())
        runModeHint = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
        runModeHint!!.setPadding(0, Ui.dp(a, 4f), 0, Ui.dp(a, 4f))
        card.addView(runModeHint)
        // Installing is a one-off: once everything matches the bundled payload the details fold
        // into a single summary row that can still be tapped open.
        val summary = Ui.horizontal(a)
        summary.setPadding(0, Ui.dp(a, 6f), 0, Ui.dp(a, 6f))
        deploySummary = StatusLine(a, 13f).set(
            R.drawable.ic_hourglass,
            R.color.app_on_surface_variant, a.getString(R.string.checking)
        )
        summary.addView(deploySummary, Ui.weight(1f))
        deployExpand = Ui.icon(a, R.drawable.ic_expand, R.color.app_on_surface_variant, 20f)
        summary.addView(deployExpand)
        Ui.clickable(summary, 8f)
        summary.setOnClickListener(View.OnClickListener { v: View? ->
            deployOpen = !deployOpen
            bindDeployDetails()
        })
        card.addView(summary, Ui.matchWidth())
        deployDetails = Ui.vertical(a)
        deployState = Ui.text(a, "", 13f, R.color.app_on_surface_variant)
        deployState!!.setPadding(0, Ui.dp(a, 2f), 0, Ui.dp(a, 10f))
        deployState!!.setLineSpacing(Ui.dp(a, 3f).toFloat(), 1f)
        deployDetails!!.addView(deployState)
        installButton = Ui.button(a, a.getString(R.string.deploy_install), true)
        installButton!!.setOnClickListener(View.OnClickListener { v: View? -> install() })
        deployDetails!!.addView(installButton, Ui.matchWidth())
        card.addView(deployDetails, Ui.matchWidth())
        bootSwitch = Ui.switchRow(a, a.getString(R.string.deploy_boot))
        bootSwitch!!.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            if (!bindingDeploy) setBoot(checked)
        })
        card.addView(bootSwitch, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        deployLog = Ui.logView(a)
        card.addView(deployLog, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        return card
    }


    private fun refreshDeploy() {
        activity.async<Deployer.Status>(
            Work { Deployer.currentStatus(activity) },
            Done { status: Deployer.Status -> this.bindDeploy(status) })
    }

    /** The other mode's service has to be stopped first: both would claim the same ports.  */
    private fun switchMode(wantVpn: Boolean) {
        if (wantVpn == vpn) return
        Ui.setEnabled(checkNotNull(runMode), false)
        activity.async<Deployer.Status>(Work {
            // The core starts with the app, so the running mode's core is stopped here rather than by the user.
            // Both cores are stopped, whichever mode is current: a root daemon can outlive root mode.
            if (VpnCore.running()) VpnCoreService.stop(activity)
            Deployer.awaitStopped(activity) { VpnCore.running() }
            Deployer.stopRootDaemon(activity)
            Deployer.syncSelections(activity, wantVpn)
            VpnCore.setMode(activity, wantVpn)
            // The address the other mode last wrote; each mode rewrites it when it starts.
            File(activity.getFilesDir(), "panel.json").delete()
            Deployer.currentStatus(activity)
        }, Done { status: Deployer.Status? ->
            Ui.setEnabled(checkNotNull(runMode), true)
            bindDeploy(status!!)
            activity.refreshEndpoint(null)
            loadCore()
            activity.autoStart()
            activity.toast(
                activity.getString(
                    R.string.mode_switched, activity.getString(
                        if (wantVpn) R.string.mode_vpn else R.string.mode_root
                    )
                )
            )
        }, Done { e: Exception ->
            Ui.setEnabled(checkNotNull(runMode), true)
            bindingDeploy = true
            runMode!!.select(if (vpn) "vpn" else "root")
            bindingDeploy = false
            activity.toast(MainActivity.message(e))
        })
    }

    private fun bindDeploy(status: Deployer.Status) {
        vpn = status.vpn
        bindingDeploy = true
        runMode!!.select(if (vpn) "vpn" else "root")
        bindingDeploy = false
        runModeHint!!.setText(if (vpn) R.string.mode_vpn_hint else R.string.mode_root_hint)
        bootSwitch!!.setVisibility(if (vpn) View.GONE else View.VISIBLE)
        appsCard!!.setVisibility(if (vpn) View.VISIBLE else View.GONE)
        if (vpn) {
            bindVpnDeploy(status)
            return
        }
        val payload = Deployer.payload(activity)
        val a = activity
        val text = StringBuilder()
        if (!status.root) {
            text.append(a.getString(R.string.deploy_no_root))
        } else {
            text.append(a.getString(R.string.deploy_dir, Deployer.DIR)).append('\n')
            text.append(a.getString(R.string.deploy_daemon, fileState(status, payload, "mihomod")))
                .append('\n')
            text.append(
                a.getString(
                    R.string.deploy_kernel,
                    fileState(status, payload, "work-dir/mihomo")
                )
            )
            if (!status.kernelVersion.isEmpty()) text.append(
                a.getString(
                    R.string.deploy_kernel_version,
                    Deployer.shortKernelVersion(status.kernelVersion)
                )
            )
            text.append('\n')
            text.append(
                a.getString(
                    R.string.deploy_profile, a.getString(
                        if (status.profile)
                            R.string.deploy_profile_ready
                        else
                            R.string.deploy_profile_missing
                    )
                )
            ).append('\n')
            text.append(
                a.getString(
                    R.string.deploy_service, a.getString(
                        if (status.daemonRunning)
                            R.string.deploy_running
                        else
                            R.string.deploy_stopped
                    )
                )
            )
        }
        if (payload.isEmpty()) text.append('\n').append(a.getString(R.string.deploy_no_payload))
        deployState!!.setText(text)
        deployCurrent = status.root && status.profile && isCurrent(status, payload)
        if (deployCurrent) {
            val version = if (status.kernelVersion.isEmpty())
                ""
            else
                " · " + Deployer.shortKernelVersion(status.kernelVersion)
            deploySummary!!.set(
                R.drawable.ic_check_circle, R.color.app_good,
                a.getString(R.string.deploy_current, version)
            )
        } else {
            deploySummary!!.set(
                if (status.root) R.drawable.ic_warning else R.drawable.ic_error,
                if (status.root) R.color.app_warn else R.color.app_error,
                a.getString(if (status.root) R.string.deploy_needed else R.string.status_no_root)
            )
        }
        bindDeployDetails()
        bindingDeploy = true
        bootSwitch!!.setChecked(status.bootScript)
        bindingDeploy = false
        Ui.setEnabled(checkNotNull(installButton), !deploying && !payload.isEmpty())
        Ui.setEnabled(checkNotNull(bootSwitch), !deploying && status.root && status.daemonInstalled())
    }

    private fun bindVpnDeploy(status: Deployer.Status) {
        val version = if (status.kernelVersion.isEmpty())
            ""
        else
            " · " + Deployer.shortKernelVersion(status.kernelVersion)
        val icon = if (!status.kernelBundled)
            R.drawable.ic_error
        else
            if (status.profile) R.drawable.ic_check_circle else R.drawable.ic_warning
        val color = if (!status.kernelBundled)
            R.color.app_error
        else
            if (status.profile) R.color.app_good else R.color.app_warn
        deploySummary!!.set(
            icon, color, if (!status.kernelBundled)
                activity.getString(R.string.vpn_no_kernel)
            else
                activity.getString(
                    R.string.deploy_vpn_summary, activity.getString(
                        if (status.profile)
                            R.string.deploy_profile_ready
                        else
                            R.string.deploy_profile_missing
                    ), version
                )
        )
        bindDeployDetails()
    }

    private fun bindDeployDetails() {
        // VPN mode has nothing to install: the kernel is part of the APK.
        val open = !vpn && (deployOpen || !deployCurrent)
        deployDetails!!.setVisibility(if (open) View.VISIBLE else View.GONE)
        deployExpand!!.setVisibility(if (vpn) View.GONE else View.VISIBLE)
        deployExpand!!.setRotation((if (open) 180 else 0).toFloat())
    }

    private fun fileState(
        status: Deployer.Status, payload: MutableList<PayloadFile>,
        target: String
    ): String? {
        val installed = status.installed.getOrDefault(target, "")
        if (installed.isNullOrEmpty()) return activity.getString(R.string.deploy_file_missing)
        for (file in payload) {
            if (file.target == target) return activity.getString(
                if (installed == file.sha256)
                    R.string.deploy_file_same
                else
                    R.string.deploy_file_different
            )
        }
        return activity.getString(R.string.deploy_file_installed)
    }

    private fun log(line: String?) {
        Ui.appendLog(activity, checkNotNull(deployLog), line)
    }

    private fun setDeploying(value: Boolean) {
        deploying = value
        Ui.setEnabled(checkNotNull(installButton), !value)
    }

    /** Runs the root install from outside this page, building it first if needed.  */
    fun installNow() {
        view()
        install()
    }

    private fun install() {
        if (deploying) return
        setDeploying(true)
        deployLog!!.setText("")
        log(activity.getString(R.string.deploy_checking_root))
        activity.async<Deployer.Status>(Work {
            val status = Deployer.status(activity)
            if (!status.root) throw IOException(activity.getString(R.string.status_no_root))
            Deployer.install(activity, status, Deployer.Log { line: String? -> this.log(line) })
            Deployer.status(activity)
        }, Done { status: Deployer.Status? ->
            setDeploying(false)
            bindDeploy(status!!)
            if (!status.profile) activity.toast(activity.getString(R.string.deploy_done_need_profile))
            else if (!status.daemonRunning) activity.toast(activity.getString(R.string.deploy_done_start))
        }, Done { e: Exception ->
            setDeploying(false)
            log(activity.getString(R.string.failed, MainActivity.message(e)))
            refreshDeploy()
        })
    }

    private fun setBoot(enabled: Boolean) {
        activity.async<Boolean?>(Work {
            Deployer.setBootScript(enabled)
            true
        }, Done { ok: Boolean? ->
            activity.toast(
                activity.getString(
                    if (enabled)
                        R.string.deploy_boot_on
                    else
                        R.string.deploy_boot_off
                )
            )
        }, Done { e: Exception ->
            activity.toast(activity.getString(R.string.deploy_setting_failed, MainActivity.message(e)))
            refreshDeploy()
        })
    }

    // ----- Core configuration -------------------------------------------------------------
    // ----- Per-app proxy (VPN mode) -------------------------------------------------------
    private fun buildApps(): View {
        val a = activity
        appsCard = Ui.card(a)
        appsCard!!.addView(Ui.cardTitle(a, R.drawable.ic_apps, a.getString(R.string.apps_title)))
        appsMode = Segmented(a).options(
            arrayOf<String>(VpnCore.APPS_ALL, VpnCore.APPS_ALLOW, VpnCore.APPS_BYPASS),
            arrayOf<String?>(
                a.getString(R.string.apps_all), a.getString(R.string.apps_allow),
                a.getString(R.string.apps_bypass)
            )
        )
            .listener(SegmentListener { value: String? -> saveApps(value!!, VpnCore.apps(activity)) })
        appsCard!!.addView(appsMode, Ui.matchWidth())
        val row = Ui.horizontal(a)
        row.setGravity(Gravity.CENTER_VERTICAL)
        appsSummary = Ui.text(a, "", 13f, R.color.app_on_surface_variant)
        row.addView(appsSummary, Ui.weight(1f))
        appsChoose = Ui.button(a, a.getString(R.string.apps_choose), false)
        appsChoose!!.setOnClickListener(View.OnClickListener { v: View? ->
            if (appsBusy || appsPicking) return@OnClickListener
            appsPicking = true
            AppPicker.show(
                activity,
                VpnCore.apps(activity),
                Consumer { apps: MutableSet<String?>? -> saveApps(VpnCore.appMode(activity), apps!!) },
                Runnable { appsPicking = false })
        })
        row.addView(appsChoose, Ui.wrap())
        appsCard!!.addView(row, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        val hint = Ui.text(a, a.getString(R.string.apps_hint), 12f, R.color.app_on_surface_variant)
        hint.setPadding(0, Ui.dp(a, 6f), 0, 0)
        appsCard!!.addView(hint)
        appsCard!!.addView(Ui.label(a, a.getString(R.string.vpn_network)))
        networkSwitch(R.string.vpn_bypass_private, R.string.vpn_bypass_private_hint, "vpn-bypass-private", VpnCore.vpnBypassPrivate(a))
        networkSwitch(R.string.vpn_dns_hijack, R.string.vpn_dns_hijack_hint, "vpn-dns-hijack", VpnCore.vpnDnsHijack(a))
        networkSwitch(R.string.vpn_ipv6, R.string.vpn_ipv6_hint, "vpn-ipv6", VpnCore.vpnIpv6(a))
        appsCard!!.setVisibility(if (vpn) View.VISIBLE else View.GONE)
        bindApps()
        return appsCard!!
    }

    // ----- Backup ---------------------------------------------------------------------------
    private var backupBusy = false

    private fun buildBackup(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_upload, a.getString(R.string.backup_title)))
        val hint = Ui.text(a, a.getString(R.string.backup_hint), 12f, R.color.app_on_surface_variant)
        hint.setPadding(0, 0, 0, Ui.dp(a, 6f))
        card.addView(hint)
        val export = Ui.button(a, a.getString(R.string.backup_export), false)
        export.setOnClickListener {
            if (backupBusy) return@setOnClickListener
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())
            val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("application/zip")
                .putExtra(android.content.Intent.EXTRA_TITLE, "calibox-backup-$stamp.zip")
            a.startActivityForResult(intent, MainActivity.REQUEST_BACKUP_EXPORT)
        }
        val restore = Ui.button(a, a.getString(R.string.backup_import), false)
        restore.setOnClickListener {
            if (backupBusy) return@setOnClickListener
            val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*")
            a.startActivityForResult(intent, MainActivity.REQUEST_BACKUP_IMPORT)
        }
        card.addView(Ui.buttonRow(a, export, restore), Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))

        card.addView(Ui.label(a, a.getString(R.string.backup_webdav)))
        val prefs = Prefs.get(a)
        val url = Ui.input(a, "https://dav.example.com/calibox/", false)
        url.setText(prefs.getString(Backup.WEBDAV_URL, ""))
        val user = Ui.input(a, a.getString(R.string.backup_webdav_user), false)
        user.setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        user.setText(prefs.getString(Backup.WEBDAV_USER, ""))
        val password = Ui.input(a, a.getString(R.string.backup_webdav_password), false)
        password.setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        password.setText(prefs.getString(Backup.WEBDAV_PASSWORD, ""))
        for (input in arrayOf(url, user, password))
            card.addView(input, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        val saveDav = Runnable {
            prefs.edit().putString(Backup.WEBDAV_URL, url.getText().toString().trim())
                .putString(Backup.WEBDAV_USER, user.getText().toString())
                .putString(Backup.WEBDAV_PASSWORD, password.getText().toString()).apply()
        }
        val upload = Ui.button(a, a.getString(R.string.backup_upload), false)
        upload.setOnClickListener {
            if (backupBusy) return@setOnClickListener
            saveDav.run()
            backupWork(Work { Backup.dav(a).upload(Backup.export(a)); null }) {
                a.toast(a.getString(R.string.backup_uploaded))
            }
        }
        val download = Ui.button(a, a.getString(R.string.backup_download), false)
        download.setOnClickListener {
            if (backupBusy) return@setOnClickListener
            saveDav.run()
            backupWork(Work { Backup.read(Backup.dav(a).download()) }) { confirmRestore(it as Backup.Contents) }
        }
        card.addView(Ui.buttonRow(a, upload, download), Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        val davHint = Ui.text(
            a, a.getString(R.string.backup_webdav_hint, Backup.WEBDAV_FILE), 12f, R.color.app_on_surface_variant
        )
        davHint.setPadding(0, Ui.dp(a, 6f), 0, 0)
        card.addView(davHint)
        return card
    }

    private fun backupWork(work: Work<Any?>, done: (Any?) -> Unit) {
        backupBusy = true
        activity.async<Any?>(work, Done { result: Any? ->
            backupBusy = false
            done(result)
        }, Done { e: Exception ->
            backupBusy = false
            activity.toast(activity.getString(R.string.backup_failed, MainActivity.message(e)))
        })
    }

    fun backupExported(uri: android.net.Uri) {
        val a = activity
        backupWork(Work {
            val data = Backup.export(a)
            (a.getContentResolver().openOutputStream(uri, "wt") ?: throw IOException("cannot write $uri")).use { it.write(data) }
            null
        }) { a.toast(a.getString(R.string.backup_saved)) }
    }

    fun backupPicked(uri: android.net.Uri) {
        val a = activity
        backupWork(Work {
            (a.getContentResolver().openInputStream(uri) ?: throw IOException("cannot read $uri")).use { Backup.read(it) }
        }) { confirmRestore(it as Backup.Contents) }
    }

    private fun confirmRestore(contents: Backup.Contents) {
        val a = activity
        val created = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(contents.created))
        val dialog = AlertDialog.Builder(a).setTitle(R.string.backup_restore_title)
            .setMessage(a.getString(R.string.backup_restore_confirm, created, contents.profiles))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.backup_restore) { _, _ ->
                backupWork(Work {
                    val toVpn = VpnCore.vpnMode(a)
                    Backup.restore(a, contents, toVpn)
                    if (Deployer.currentStatus(a).daemonRunning) {
                        if (toVpn) VpnCoreService.restart(a) else Deployer.restart()
                    }
                    null
                }) {
                    a.toast(a.getString(R.string.backup_restored))
                    a.restyle()
                }
            }.create()
        a.track(dialog, null)
        dialog.show()
    }

    /** Each choice rewrites the runtime profile and reconnects a running VPN.  */
    private fun networkSwitch(label: Int, hint: Int, key: String, checked: Boolean) {
        val a = activity
        val view = Ui.switchRow(a, a.getString(label))
        view.setChecked(checked)
        view.setOnCheckedChangeListener { _: CompoundButton?, on: Boolean ->
            if (ProfileOptions.busy()) {
                view.setChecked(!on)
                return@setOnCheckedChangeListener
            }
            Ui.setEnabled(view, false)
            ProfileOptions.change(a, key, on, Runnable {
                Ui.setEnabled(view, true)
                val stored = VpnCore.options(a).optBoolean(key, checked)
                if (view.isChecked() != stored) view.setChecked(stored)
            })
        }
        appsCard!!.addView(view, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))
        val note = Ui.text(a, a.getString(hint), 12f, R.color.app_on_surface_variant)
        appsCard!!.addView(note)
    }

    private fun bindApps() {
        val mode = VpnCore.appMode(activity)
        appsMode!!.select(mode)
        appsSummary!!.setText(activity.getString(R.string.apps_selected, VpnCore.apps(activity).size))
        Ui.setEnabled(checkNotNull(appsMode), !appsBusy)
        Ui.setEnabled(checkNotNull(appsChoose), !appsBusy)
    }

    /** Saves the choice; a running VPN rebuilds its interface, since Android applies it there.  */
    private fun saveApps(mode: String, apps: MutableSet<String?>) {
        if (appsBusy) return
        val previous = VpnCore.appMode(activity)
        if (mode == previous && apps == VpnCore.apps(activity)) {
            bindApps()
            return
        }
        appsBusy = true
        bindApps()
        activity.async<Boolean>(Work {
            VpnCore.setApps(activity, mode, apps)
            val matters = mode != VpnCore.APPS_ALL || previous != VpnCore.APPS_ALL
            if (!matters || !VpnCore.vpnMode(activity) || !VpnCore.running()) return@Work false
            VpnCoreService.restart(activity)
            true
        }, Done { reconnecting: Boolean ->
            appsBusy = false
            bindApps()
            activity.toast(activity.getString(if (reconnecting) R.string.apps_reconnecting else R.string.apps_saved))
        }, Done { error: Exception ->
            appsBusy = false
            bindApps()
            activity.toast(activity.getString(R.string.core_change_failed, MainActivity.message(error)))
        })
    }

    private fun buildCore(): View {
        val a = activity
        coreCard = Ui.card(a)
        coreCard!!.addView(Ui.cardTitle(a, R.drawable.ic_memory, a.getString(R.string.core_title)))
        coreState = Ui.text(a, "", 13f, R.color.app_error)
        coreState!!.setVisibility(View.GONE)
        coreCard!!.addView(coreState)
        coreCard!!.addView(Ui.label(a, a.getString(R.string.core_ports)))
        var row: LinearLayout? = null
        for (i in PORTS.indices) {
            if (i % 3 == 0) {
                row = Ui.horizontal(a)
                coreCard!!.addView(row, Ui.margins(Ui.matchWidth(), a, 0f, (if (i == 0) 0 else 8).toFloat(), 0f, 0f))
            }
            val field = Ui.vertical(a)
            field.addView(Ui.text(a, PORTS[i]!![1], 11f, R.color.app_on_surface_variant))
            val input = Ui.input(a, "—", true)
            input.setImeOptions(EditorInfo.IME_ACTION_DONE)
            val key: String = PORTS[i]!![0]!!
            input.setOnEditorActionListener(OnEditorActionListener { v: TextView?, actionId: Int, event: KeyEvent? ->
                applyPort(key, input)
                false
            })
            input.setOnFocusChangeListener(OnFocusChangeListener { v: View?, focused: Boolean ->
                if (!focused) applyPort(key, input)
            })
            field.addView(input, Ui.matchWidth())
            portInputs[i] = input
            val params = Ui.weight(1f)
            if (i % 3 != 0) params.leftMargin = Ui.dp(a, 8f)
            row!!.addView(field, params)
        }
        if (PORTS.size % 3 != 0) row!!.addView(View(a), Ui.weight((3 - PORTS.size % 3).toFloat()))
        allowLan = coreSwitch(a.getString(R.string.core_allow_lan), "allow-lan")
        ipv6 = coreSwitch("IPv6", "ipv6")
        sniffing = coreSwitch(a.getString(R.string.core_sniffing), "sniffing")
        coreCard!!.addView(Ui.label(a, a.getString(R.string.core_log_level)))
        logLevel = Segmented(a).options(
            arrayOf<String>("debug", "info", "warning", "error", "silent"),
            arrayOf<String>("Debug", "Info", "Warn", "Error", "Silent")
        )
            .listener(SegmentListener { value: String? -> patch(jsonOf("log-level", value)) })
        coreCard!!.addView(logLevel, Ui.matchWidth())
        coreCard!!.addView(Ui.label(a, "TUN"))
        tunSwitch = Ui.switchRow(a, a.getString(R.string.core_tun_enable))
        tunSwitch!!.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            if (!bindingCore) patch("{\"tun\":{\"enable\":" + checked + "}}")
        })
        coreCard!!.addView(tunSwitch, Ui.matchWidth())
        coreCard!!.addView(Ui.label(a, a.getString(R.string.core_tun_stack)))
        tunStack = Segmented(a).options(
            arrayOf<String>("system", "gvisor", "mixed"),
            arrayOf<String>("System", "gVisor", "Mixed")
        )
            .listener(SegmentListener { value: String? ->
                if (bindingCore) return@SegmentListener
                if (VpnCore.vpnMode(activity)) {
                    Ui.setEnabled(checkNotNull(tunStack), false)
                    ProfileOptions.change(activity, "vpn-stack", value, Runnable { this.loadCore() })
                } else patch("{\"tun\":{\"stack\":\"" + value + "\"}}")
            })
        if (VpnCore.vpnMode(activity)) tunStack!!.select(VpnCore.vpnStack(activity))
        coreCard!!.addView(tunStack, Ui.matchWidth())
        tunVpnNote = Ui.text(a, a.getString(R.string.core_tun_vpn), 12f, R.color.app_on_surface_variant)
        tunVpnNote!!.setPadding(0, Ui.dp(a, 4f), 0, 0)
        tunVpnNote!!.setVisibility(View.GONE)
        coreCard!!.addView(tunVpnNote)
        return coreCard!!
    }

    private fun coreSwitch(label: String?, key: String): Switch {
        val view = Ui.switchRow(activity, label)
        view.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            if (!bindingCore) patch(jsonOf(key, checked))
        })
        coreCard!!.addView(view, Ui.margins(Ui.matchWidth(), activity, 0f, 4f, 0f, 0f))
        return view
    }

    private fun applyPort(key: String, input: EditText) {
        if (bindingCore || input.getTag() == null) return
        val text = input.getText().toString().trim { it <= ' ' }
        if (text == input.getTag()) return
        var port: Int
        try {
            port = if (text.isEmpty()) 0 else text.toInt()
        } catch (e: NumberFormatException) {
            port = -1
        }
        if (port < 0 || port > 65535) {
            activity.toast(activity.getString(R.string.core_port_range))
            input.setText(input.getTag() as String?)
            return
        }
        input.setTag(port.toString())
        patch(jsonOf(key, port))
    }

    private fun patch(body: String?) {
        val api = activity.api()
        activity.async<Controller.Result?>(
            Work { api.send("PATCH", "/configs", body) },
            Done { r: Controller.Result? -> loadCore() },
            Done { e: Exception ->
                activity.toast(activity.getString(R.string.core_change_failed, MainActivity.message(e)))
                loadCore()
            })
    }

    private fun loadCore() {
        val api = activity.api()
        activity.async<JSONObject>(
            Work { api.json("/configs") },
            Done { config: JSONObject -> this.bindCore(config) },
            Done { e: Exception ->
                coreState!!.setText(activity.getString(R.string.core_read_failed, MainActivity.message(e)))
                coreState!!.setVisibility(View.VISIBLE)
                setCoreEnabled(false)
            })
    }

    private fun bindCore(config: JSONObject) {
        bindingCore = true
        coreState!!.setVisibility(View.GONE)
        setCoreEnabled(true)
        for (i in PORTS.indices) {
            val input = checkNotNull(portInputs[i])
            if (input.hasFocus()) continue
            val value = config.optInt(PORTS[i]!![0], 0).toString()
            input.setTag(value)
            input.setText(value)
        }
        allowLan!!.setChecked(config.optBoolean("allow-lan"))
        ipv6!!.setChecked(config.optBoolean("ipv6"))
        sniffing!!.setChecked(config.optBoolean("sniffing"))
        logLevel!!.select(config.optString("log-level", "info").lowercase())
        val tun = config.optJSONObject("tun")
        tunSwitch!!.setChecked(tun != null && tun.optBoolean("enable"))
        tunStack!!.select(
            if (VpnCore.vpnMode(activity))
                VpnCore.vpnStack(activity)
            else
                if (tun == null) "" else tun.optString("stack").lowercase()
        )
        bindingCore = false
        // Changing the TUN in VPN mode closes the descriptor the kernel cannot get back. The
        // kernel also cannot replace itself, since it runs from the read-only APK libraries.
        val vpnMode = VpnCore.vpnMode(activity)
        Ui.setEnabled(checkNotNull(tunSwitch), !vpnMode)
        Ui.setEnabled(checkNotNull(tunStack), !ProfileOptions.busy())
        tunVpnNote!!.setVisibility(if (vpnMode) View.VISIBLE else View.GONE)
        Ui.setEnabled(checkNotNull(upgradeRelease), !vpnMode)
        Ui.setEnabled(checkNotNull(upgradeAlpha), !vpnMode)
    }

    private fun setCoreEnabled(enabled: Boolean) {
        for (input in portInputs) Ui.setEnabled(checkNotNull(input), enabled)
        Ui.setEnabled(checkNotNull(allowLan), enabled)
        Ui.setEnabled(checkNotNull(ipv6), enabled)
        Ui.setEnabled(checkNotNull(sniffing), enabled)
        Ui.setEnabled(checkNotNull(logLevel), enabled)
        Ui.setEnabled(checkNotNull(tunSwitch), enabled)
        Ui.setEnabled(checkNotNull(tunStack), !ProfileOptions.busy() && (enabled || VpnCore.vpnMode(activity)))
    }

    // ----- GEO data sources ----------------------------------------------------------------
    private fun buildGeo(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_cloud_download, a.getString(R.string.geo_title)))
        geoChoices = Ui.vertical(a)
        card.addView(geoChoices, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        geoCustom = Ui.vertical(a)
        val labels = arrayOf<String?>("GeoIP", "GeoSite", "MMDB", "ASN")
        val current = VpnCore.geoX(a)
        for (i in GEO_KEYS.indices) {
            geoCustom!!.addView(
                Ui.text(a, labels[i], 11f, R.color.app_on_surface_variant),
                Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 2f)
            )
            val input = Ui.input(a, a.getString(R.string.geo_keep), false)
            input.setText(current.optString(GEO_KEYS[i], ""))
            geoInputs[i] = input
            geoCustom!!.addView(input, Ui.matchWidth())
        }
        geoSave = Ui.button(a, a.getString(R.string.geo_save), true)
        geoSave!!.setOnClickListener(View.OnClickListener { v: View? -> saveCustomGeo() })
        geoCustom!!.addView(geoSave, Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f))
        card.addView(geoCustom, Ui.matchWidth())
        val hint = Ui.text(a, a.getString(R.string.geo_hint), 12f, R.color.app_on_surface_variant)
        hint.setPadding(0, Ui.dp(a, 8f), 0, 0)
        card.addView(hint)
        val update = action(
            R.string.actions_geo, "POST", "/upgrade/geo",
            "{\"path\":\"\",\"payload\":\"\"}", null
        )
        card.addView(update, Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f))
        bindGeo()
        return card
    }

    /** Shows `selected` ticked; "custom" also opens the URL fields.  */
    private fun bindGeo(selected: String = VpnCore.geoProvider(activity)) {
        var selected = selected
        val a = activity
        val values = arrayOf<String?>("profile", GEO_PRESETS[0], GEO_PRESETS[1], GEO_PRESETS[2], "custom")
        val labels = arrayOf<String?>(
            a.getString(R.string.geo_profile), a.getString(R.string.geo_metacubex),
            a.getString(R.string.geo_jsdelivr), a.getString(R.string.geo_loyalsoldier),
            a.getString(R.string.geo_custom)
        )
        if (!Arrays.asList<String?>(*values).contains(selected)) selected = "custom"
        geoChoices!!.removeAllViews()
        geoChoices!!.addView(Ui.choices(a, values, labels, selected, SegmentListener { value: String? ->
            if (ProfileOptions.busy()) return@SegmentListener
            if (value != "custom") {
                applyGeo(value!!, if (value == "profile") null else Companion.presetUrls(value))
                return@SegmentListener
            }
            // Start from the URLs in effect, so a mirror only needs its host changed.
            val current = VpnCore.geoX(a)
            for (i in GEO_KEYS.indices) geoInputs[i]!!.setText(current.optString(GEO_KEYS[i], ""))
            bindGeo("custom")
        }), Ui.matchWidth())
        geoCustom!!.setVisibility(if (selected == "custom") View.VISIBLE else View.GONE)
        Ui.setEnabled(checkNotNull(geoSave), !ProfileOptions.busy())
    }

    private fun saveCustomGeo() {
        val urls = JSONObject()
        for (i in GEO_KEYS.indices) {
            val value = geoInputs[i]!!.getText().toString().trim { it <= ' ' }
            if (value.isEmpty()) continue
            val uri = Uri.parse(value)
            val scheme = uri.getScheme()
            if (!("http".equals(scheme, ignoreCase = true) || "https".equals(
                    scheme,
                    ignoreCase = true
                )) || uri.getHost() == null || uri.getHost()!!.isEmpty()
            ) {
                geoInputs[i]!!.setError(activity.getString(R.string.geo_invalid))
                geoInputs[i]!!.requestFocus()
                return
            }
            try {
                urls.put(GEO_KEYS[i], value)
            } catch (e: JSONException) {
                throw IllegalStateException(e)
            }
        }
        applyGeo(if (urls.length() == 0) "profile" else "custom", if (urls.length() == 0) null else urls)
    }

    private fun applyGeo(provider: String, urls: JSONObject?) {
        val values: MutableMap<String?, Any?> = HashMap<String?, Any?>()
        values.put("geo-provider", provider)
        values.put("geox-url", urls)
        Ui.setEnabled(checkNotNull(geoSave), false)
        ProfileOptions.change(activity, values, Runnable { this.bindGeo() })
    }

    // ----- One-shot core actions ----------------------------------------------------------
    private fun buildActions(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_bolt, a.getString(R.string.actions_title)))
        val empty = "{\"path\":\"\",\"payload\":\"\"}"
        val upgrade: String? = a.getString(R.string.actions_upgrade_confirm)
        val reload = action(R.string.actions_reload, "PUT", "/configs?force=true", empty, null)
        val geo = action(R.string.actions_geo, "POST", "/upgrade/geo", empty, null)
        val dns = action(R.string.actions_dns, "POST", "/cache/dns/flush", null, null)
        val fakeip = action(R.string.actions_fakeip, "POST", "/cache/fakeip/flush", null, null)
        val restart = action(
            R.string.actions_restart, "POST", "/restart", empty,
            a.getString(R.string.actions_restart_confirm)
        )
        val release = action(
            R.string.actions_upgrade_release, "POST",
            "/upgrade?channel=release", empty, upgrade
        )
        val alpha = action(
            R.string.actions_upgrade_alpha, "POST", "/upgrade?channel=alpha",
            empty, upgrade
        )
        upgradeRelease = release
        upgradeAlpha = alpha
        card.addView(Ui.buttonRow(a, reload, geo), Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f))
        card.addView(Ui.buttonRow(a, dns, fakeip), Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        card.addView(restart, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        card.addView(Ui.buttonRow(a, release, alpha), Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        return card
    }

    private fun action(
        labelRes: Int, method: String, path: String, body: String?,
        confirm: String?
    ): TextView {
        val label: String? = activity.getString(labelRes)
        val button = Ui.button(activity, label, false)
        button.setTextSize(13f)
        button.setOnClickListener(View.OnClickListener { v: View? ->
            if (confirm == null) {
                runAction(button, label, method, path, body)
                return@OnClickListener
            }
            AlertDialog.Builder(activity).setTitle(label).setMessage(confirm)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(
                    R.string.proceed,
                    DialogInterface.OnClickListener { d: DialogInterface?, w: Int ->
                        runAction(
                            button,
                            label,
                            method,
                            path,
                            body
                        )
                    })
                .show()
        })
        return button
    }

    private fun runAction(
        button: TextView, label: String?, method: String, path: String,
        body: String?
    ) {
        val api = activity.api()
        Ui.setEnabled(button, false)
        activity.async<Boolean?>(Work {
            if (method == "PUT" && path.startsWith("/configs")) {
                val toVpn = VpnCore.vpnMode(activity)
                VpnCore.writeRuntime(activity, toVpn)
                if (toVpn) {
                    VpnCoreService.restart(activity)
                    return@Work true
                }
                api.send(
                    "PUT", path, JSONObject().put(
                        "path", VpnCore.rootRuntime(activity)
                            .getAbsolutePath()
                    ).put("payload", "").toString()
                )
                return@Work true
            }
            val result = api.call(method, path, body, 120000)
            if (!result.ok()) throw IOException(result.error())
            true
        }, Done { ok: Boolean? ->
            Ui.setEnabled(button, true)
            activity.toast(activity.getString(R.string.actions_done, label))
            if (path.startsWith("/configs") || path.startsWith("/restart") || path.startsWith("/upgrade")) activity.refreshEndpoint(
                Runnable { activity.coreChanged() })
            loadCore()
        }, Done { e: Exception ->
            Ui.setEnabled(button, true)
            activity.toast(activity.getString(R.string.actions_failed, label, MainActivity.message(e)))
        })
    }

    // ----- Proxy display -----------------------------------------------------------------
    private fun buildProxyDisplay(): View {
        val a = activity
        val prefs = Prefs.get(a)
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_visibility, a.getString(R.string.proxy_display_title)))
        card.addView(Ui.label(a, a.getString(R.string.proxy_display_layout)))
        val layout = Segmented(a).options(
            arrayOf<String>("auto", "list", "grid"),
            arrayOf<String?>(
                a.getString(R.string.proxy_display_auto),
                a.getString(R.string.proxy_display_list),
                a.getString(R.string.proxy_display_grid)
            )
        ).listener(SegmentListener { value: String? -> prefs.edit().putString(Prefs.PROXY_LAYOUT, value).apply() })
        layout.select(prefs.getString(Prefs.PROXY_LAYOUT, "auto"))
        card.addView(layout, Ui.matchWidth())
        val foldGroups = Ui.switchRow(a, a.getString(R.string.proxy_display_fold_groups))
        foldGroups.setChecked(prefs.getBoolean(Prefs.FOLD_GROUPS, true))
        foldGroups.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            prefs.edit().putBoolean(Prefs.FOLD_GROUPS, checked).apply()
        })
        card.addView(foldGroups, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        card.addView(
            Ui.text(
                a, a.getString(R.string.proxy_display_fold_groups_hint),
                12f, R.color.app_on_surface_variant
            )
        )
        val foldRelays = Ui.switchRow(a, a.getString(R.string.proxy_display_fold_relays))
        foldRelays.setChecked(prefs.getBoolean(Prefs.FOLD_RELAYS, true))
        foldRelays.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            prefs.edit().putBoolean(Prefs.FOLD_RELAYS, checked).apply()
        })
        card.addView(foldRelays, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        card.addView(
            Ui.text(
                a, a.getString(R.string.proxy_display_fold_relays_hint),
                12f, R.color.app_on_surface_variant
            )
        )
        val directLanding = Ui.switchRow(a, a.getString(R.string.testing_direct_landing))
        directLanding.setChecked(prefs.getBoolean(Prefs.ALLOW_DIRECT_LANDING, false))
        directLanding.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            prefs.edit().putBoolean(Prefs.ALLOW_DIRECT_LANDING, checked).apply()
        })
        card.addView(directLanding, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        val homeIpCard = Ui.switchRow(a, a.getString(R.string.settings_home_ip_card))
        homeIpCard.setChecked(prefs.getBoolean(Prefs.HOME_IP_CARD, true))
        homeIpCard.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { _: CompoundButton?, checked: Boolean ->
            prefs.edit().putBoolean(Prefs.HOME_IP_CARD, checked).apply()
        })
        card.addView(homeIpCard, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        card.addView(Ui.text(a, a.getString(R.string.settings_home_ip_card_hint), 12f, R.color.app_on_surface_variant))
        return card
    }

    // ----- Latency test and switching -----------------------------------------------------
    private fun buildTesting(): View {
        val a = activity
        val prefs = Prefs.get(a)
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_latency_test, a.getString(R.string.testing_title)))
        card.addView(Ui.label(a, a.getString(R.string.testing_url)))
        val url = Ui.input(a, Prefs.DEFAULT_TEST_URL, false)
        url.setText(prefs.getString(Prefs.TEST_URL, Prefs.DEFAULT_TEST_URL))
        url.setImeOptions(EditorInfo.IME_ACTION_DONE)
        url.setOnFocusChangeListener(OnFocusChangeListener { v: View?, focused: Boolean ->
            if (focused) return@OnFocusChangeListener
            val value = url.getText().toString().trim { it <= ' ' }
            prefs.edit().putString(
                Prefs.TEST_URL,
                if (value.isEmpty()) Prefs.DEFAULT_TEST_URL else value
            ).apply()
        })
        url.setOnEditorActionListener(OnEditorActionListener { v: TextView?, id: Int, e: KeyEvent? ->
            url.clearFocus()
            false
        })
        card.addView(url, Ui.matchWidth())
        card.addView(Ui.label(a, a.getString(R.string.testing_timeout)))
        val timeout = Segmented(a).options(
            arrayOf<String>("2000", "5000", "10000"),
            arrayOf<String?>(
                a.getString(R.string.testing_seconds, 2), a.getString(R.string.testing_seconds, 5),
                a.getString(R.string.testing_seconds, 10)
            )
        ).listener(SegmentListener { value: String? ->
            prefs.edit().putInt(Prefs.TEST_TIMEOUT, value!!.toInt()).apply()
        })
        timeout.select(prefs.getInt(Prefs.TEST_TIMEOUT, 5000).toString())
        card.addView(timeout, Ui.matchWidth())
        val autoClose = Ui.switchRow(a, a.getString(R.string.testing_auto_close))
        autoClose.setChecked(prefs.getBoolean(Prefs.AUTO_CLOSE, true))
        autoClose.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            prefs.edit().putBoolean(Prefs.AUTO_CLOSE, checked).apply()
        })
        card.addView(autoClose, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        return card
    }

    // ----- Controller address -------------------------------------------------------------
    private fun buildEndpoint(): View {
        val a = activity
        val prefs = Prefs.get(a)
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_link, a.getString(R.string.endpoint_title)))
        endpointText = Ui.text(a, "", 13f, R.color.app_on_surface_variant)
        endpointText!!.setPadding(0, Ui.dp(a, 6f), 0, 0)
        card.addView(endpointText)
        manualSwitch = Ui.switchRow(a, a.getString(R.string.endpoint_manual))
        manualSwitch!!.setChecked(prefs.getBoolean(Prefs.API_MANUAL, false))
        card.addView(manualSwitch, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))
        hostInput = Ui.input(a, a.getString(R.string.endpoint_host), false)
        portInput = Ui.input(a, a.getString(R.string.endpoint_port), true)
        secretInput = Ui.input(a, "secret", false)
        secretInput!!.setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        hostInput!!.setText(prefs.getString(Prefs.API_HOST, "127.0.0.1"))
        portInput!!.setText(prefs.getInt(Prefs.API_PORT, 9090).toString())
        secretInput!!.setText(prefs.getString(Prefs.API_SECRET, ""))
        val address = Ui.horizontal(a)
        address.addView(hostInput, Ui.weight(2f))
        address.addView(portInput, Ui.margins(Ui.weight(1f), a, 8f, 0f, 0f, 0f))
        card.addView(address, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))
        card.addView(secretInput, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        val save = Ui.button(a, a.getString(R.string.endpoint_save), false)
        save.setOnClickListener(View.OnClickListener { v: View? -> saveEndpoint() })
        val web = Ui.button(a, a.getString(R.string.endpoint_open_web), false)
        web.setOnClickListener(View.OnClickListener { v: View? -> activity.openWebPanel() })
        card.addView(Ui.buttonRow(a, save, web), Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f))
        manualSwitch!!.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            bindManual(
                checked
            )
        })
        bindManual(manualSwitch!!.isChecked())
        return card
    }

    private fun bindManual(manual: Boolean) {
        Ui.setEnabled(checkNotNull(hostInput), manual)
        Ui.setEnabled(checkNotNull(portInput), manual)
        Ui.setEnabled(checkNotNull(secretInput), manual)
    }

    private fun bindEndpoint() {
        val endpoint = activity.endpoint()
        endpointText!!.setText(
            activity.getString(
                R.string.endpoint_info, endpoint.host,
                endpoint.port, activity.getString(endpoint.source)
            )
        )
    }

    private fun saveEndpoint() {
        val editor = Prefs.get(activity).edit()
        val manual = manualSwitch!!.isChecked()
        editor.putBoolean(Prefs.API_MANUAL, manual)
        if (manual) {
            var port: Int
            try {
                port = portInput!!.getText().toString().trim { it <= ' ' }.toInt()
            } catch (e: NumberFormatException) {
                port = -1
            }
            val host = hostInput!!.getText().toString().trim { it <= ' ' }
            if (port < 1 || port > 65535 || host.isEmpty()) {
                activity.toast(activity.getString(R.string.endpoint_invalid))
                return
            }
            editor.putString(Prefs.API_HOST, host).putInt(Prefs.API_PORT, port)
                .putString(Prefs.API_SECRET, secretInput!!.getText().toString())
        }
        editor.apply()
        activity.refreshEndpoint(Runnable {
            bindEndpoint()
            loadCore()
            activity.toast(
                activity.getString(
                    R.string.endpoint_switched,
                    activity.endpoint().host, activity.endpoint().port
                )
            )
        })
    }

    // ----- Appearance ---------------------------------------------------------------------
    private fun buildAppearance(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_palette, a.getString(R.string.appearance_title)))
        card.addView(Ui.label(a, a.getString(R.string.appearance_mode)))
        val mode = Segmented(a).options(
            Theme.MODES, arrayOf<String?>(
                a.getString(R.string.appearance_mode_system), a.getString(R.string.appearance_mode_light),
                a.getString(R.string.appearance_mode_dark)
            )
        ).listener(SegmentListener { value: String? ->
            if (value == Theme.mode(a)) return@SegmentListener
            Prefs.get(a).edit().putString(Prefs.THEME_MODE, value).apply()
            a.restyle()
        })
        mode.select(Theme.mode(a))
        card.addView(mode, Ui.matchWidth())

        val accent = Theme.accent(a)
        card.addView(Ui.label(a, a.getString(R.string.appearance_accent)))
        val presetsStart = if (Theme.dynamic()) 2 else 1
        val values = arrayOfNulls<String>(Theme.ACCENTS.size + presetsStart)
        val names = arrayOfNulls<String>(values.size)
        val colors = IntArray(values.size)
        values[0] = Theme.ACCENT_CALIBOX
        names[0] = a.getString(R.string.appearance_accent_calibox)
        colors[0] = a.getColor(R.color.app_primary)
        if (Theme.dynamic()) {
            values[1] = Theme.ACCENT_SYSTEM
            names[1] = a.getString(R.string.appearance_accent_wallpaper)
            colors[1] = a.getColor(R.color.wallpaper_primary)
        }
        val labels = intArrayOf(
            R.string.appearance_accent_blue, R.string.appearance_accent_teal,
            R.string.appearance_accent_green, R.string.appearance_accent_amber,
            R.string.appearance_accent_orange, R.string.appearance_accent_red,
            R.string.appearance_accent_pink, R.string.appearance_accent_purple
        )
        val night = Theme.night(a)
        for (i in Theme.ACCENTS.indices) {
            val index = i + presetsStart
            values[index] = Theme.ACCENTS[i]
            names[index] = a.getString(labels[i])
            colors[index] = Palette.of(Theme.SEEDS[i], night)[Palette.PRIMARY]
        }
        val perRow = 5
        val chosenName = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
        var start = 0
        while (start < values.size) {
            val row = Ui.horizontal(a)
            for (i in start..<start + perRow) {
                val cell = FrameLayout(a)
                if (i < values.size) {
                    cell.addView(
                        swatch(values[i], names[i], colors[i], values[i] == accent),
                        FrameLayout.LayoutParams(Ui.dp(a, 44f), Ui.dp(a, 44f), Gravity.CENTER)
                    )
                    if (values[i] == accent) chosenName.setText(names[i])
                }
                row.addView(cell, LinearLayout.LayoutParams(0, Ui.dp(a, 52f), 1f))
            }
            card.addView(row, Ui.matchWidth())
            start += perRow
        }
        card.addView(chosenName, Ui.margins(Ui.matchWidth(), a, 0f, 2f, 0f, 0f))
        return card
    }

    /** A round colour swatch with a tick on the selected colour.  */
    private fun swatch(value: String?, name: String?, color: Int, chosen: Boolean): View {
        val a = activity
        val swatch = FrameLayout(a)
        val fill = GradientDrawable()
        fill.setShape(GradientDrawable.OVAL)
        fill.setColor(color)
        swatch.setBackground(fill)
        if (chosen) {
            // White or black, whichever reads on the swatch.
            val tick = if (Palette.tone(color) > 60) -0x1000000 else -0x1
            val check = ImageView(a)
            check.setImageResource(R.drawable.ic_check)
            check.setImageTintList(ColorStateList.valueOf(tick))
            swatch.addView(check, FrameLayout.LayoutParams(Ui.dp(a, 22f), Ui.dp(a, 22f), Gravity.CENTER))
        }
        swatch.setContentDescription(name)
        swatch.setSelected(chosen)
        swatch.setClickable(true)
        swatch.setFocusable(true)
        Ui.press(swatch)
        swatch.setOnClickListener(View.OnClickListener { v: View? ->
            if (chosen) return@OnClickListener
            Prefs.get(a).edit().putString(Prefs.THEME_ACCENT, value).apply()
            a.restyle()
        })
        return swatch
    }

    // ----- App language -------------------------------------------------------------------
    private fun buildLanguage(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_language, a.getString(R.string.language_title)))
        // Each language is named in itself, so it can be found whatever the current one is.
        val labels = arrayOf<String?>(
            a.getString(R.string.language_system),
            a.getString(R.string.language_en), a.getString(R.string.language_zh)
        )
        card.addView(
            Ui.choices(a, Lang.TAGS, labels, Lang.current(a), SegmentListener { tag: String? -> Lang.set(a, checkNotNull(tag)) }),
            Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f)
        )
        return card
    }

    companion object {
        private val PORTS = arrayOf<Array<String?>?>(
            arrayOf<String?>("mixed-port", "Mixed"),
            arrayOf<String?>("socks-port", "SOCKS5"),
            arrayOf<String?>("port", "HTTP"),
            arrayOf<String?>("redir-port", "Redir"),
            arrayOf<String?>("tproxy-port", "TProxy")
        )

        private val CATEGORIES = arrayOf<String?>("service", "core", "interface")
        private val GEO_KEYS = arrayOf<String?>("geoip", "geosite", "mmdb", "asn")
        private val GEO_PRESETS = arrayOf<String?>("metacubex", "jsdelivr", "loyalsoldier")

        /** Per preset, the URLs for GEO_KEYS; null keeps the profile's own entry.  */
        private val GEO_URLS = arrayOf<Array<String?>?>(
            arrayOf<String?>(
                "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.dat",
                "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat",
                "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.metadb",
                "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb"
            ),
            arrayOf<String?>(
                "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat",
                "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat",
                "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.metadb",
                "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/GeoLite2-ASN.mmdb"
            ),
            arrayOf<String?>(
                "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
                "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat",
                "https://github.com/Loyalsoldier/geoip/releases/latest/download/Country.mmdb",
                null
            ),
        )

        /** Every bundled file is on the device, and the replaceable ones match the bundled copy.  */
        fun isCurrent(status: Deployer.Status, payload: MutableList<PayloadFile>): Boolean {
            if (payload.isEmpty()) return false
            for (file in payload) {
                val installed = status.installed.getOrDefault(file.target, "")
                if (installed.isNullOrEmpty() || (file.overwrite && installed != file.sha256)) return false
            }
            return true
        }

        private fun jsonOf(key: String, value: Any?): String? {
            try {
                return JSONObject().put(key, value).toString()
            } catch (e: JSONException) {
                throw IllegalStateException(e)
            }
        }

        private fun presetUrls(preset: String): JSONObject {
            val urls: Array<String?> = GEO_URLS[Arrays.asList<String?>(*GEO_PRESETS)
                .indexOf(preset)]!!
            val result = JSONObject()
            try {
                for (i in GEO_KEYS.indices) if (urls[i] != null) result.put(GEO_KEYS[i], urls[i])
            } catch (e: JSONException) {
                throw IllegalStateException(e)
            }
            return result
        }
    }
}
