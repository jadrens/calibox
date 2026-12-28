package dev.calibox.android.app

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
import dev.calibox.android.Lang
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import dev.calibox.android.VpnCoreService
import dev.calibox.android.app.Deployer.PayloadFile
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.Segmented
import dev.calibox.android.app.Ui.StatusLine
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
    private var bootHint: TextView? = null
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
    private var unifiedDelay: Switch? = null
    private var findProcessMode: Segmented? = null
    private var tunSwitch: Switch? = null
    private var tunStack: Segmented? = null
    private var tunVpnNote: TextView? = null
    private var bindingCore = false
    private var tunToggling = false
    private var upgradeCore: TextView? = null

    private var statsPersistSw: Switch? = null
    private var statsConnsSw: Switch? = null
    private var statsAppsSw: Switch? = null
    private var statsUsersSw: Switch? = null
    private var statsHistorySw: Switch? = null
    private var statsHistory: Boolean? = null
    private var statsPowerSaveBtn: TextView? = null
    private var bindingStats = false
    private var applyingStats = false

    private var persistEnableSw: Switch? = null
    private var persistStatusText: TextView? = null
    private var persistViewBtn: TextView? = null
    private var persistClearBtn: TextView? = null
    private var bindingPersist = false
    private var applyingPersist = false
    private var persistSnapshot: RuntimeOverridesControl.Snapshot? = null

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
        core.addView(Ui.collapsible(a, buildPersistence() as LinearLayout, "persistence", true), Ui.cardParams(a))
        core.addView(Ui.collapsible(a, buildStats() as LinearLayout, "stats", false), Ui.cardParams(a))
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
        refreshNetEnvironmentText()
        rebuildNetRulesList()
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
        bootHint = Ui.text(a, a.getString(R.string.deploy_boot_vpn_hint), 12f, R.color.app_on_surface_variant)
        bootHint!!.setPadding(0, Ui.dp(a, 2f), 0, 0)
        bootHint!!.setVisibility(if (vpn) View.VISIBLE else View.GONE)
        card.addView(bootHint)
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
            if (VpnCore.running(activity)) VpnCoreService.stop(activity)
            Deployer.awaitStopped(activity) { VpnCore.running(activity) }
            Deployer.stopRootDaemon(activity)
            Deployer.syncSelections(activity, wantVpn)
            VpnCore.setMode(activity, wantVpn)
            if (!wantVpn) Deployer.clearRootDaemonCleanMark(activity)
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
        bootSwitch!!.setVisibility(View.VISIBLE)
        bootHint!!.setVisibility(if (vpn) View.VISIBLE else View.GONE)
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
            text.append(a.getString(R.string.deploy_daemon, fileState(status, payload, "caliboxd")))
                .append('\n')
            text.append(
                a.getString(
                    R.string.deploy_kernel,
                    fileState(status, payload, "work-dir/calibox-core")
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
        bindingDeploy = true
        bootSwitch!!.setChecked(VpnCore.vpnBootStart(activity))
        bindingDeploy = false
        Ui.setEnabled(checkNotNull(bootSwitch), !deploying)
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
            var after = Deployer.status(activity)
            if (!vpn && after.profile && !after.daemonRunning && after.daemonInstalled() && after.kernelInstalled()) {
                log(activity.getString(R.string.status_starting))
                Deployer.start()
                after = Deployer.status(activity)
            }
            after
        }, Done { status: Deployer.Status? ->
            setDeploying(false)
            bindDeploy(status!!)
            activity.refreshEndpoint(Runnable {
                loadCore()
                bindEndpoint()
                activity.resetStatusPoll()
            })
            if (!status.profile) activity.toast(activity.getString(R.string.deploy_done_need_profile))
            else if (!status.daemonRunning) activity.toast(activity.getString(R.string.deploy_done_start))
            else activity.toast(activity.getString(R.string.install_done))
        }, Done { e: Exception ->
            setDeploying(false)
            log(activity.getString(R.string.failed, MainActivity.message(e)))
            refreshDeploy()
        })
    }

    private fun setBoot(enabled: Boolean) {
        val isVpn = vpn
        activity.async<Boolean?>(Work {
            if (isVpn) VpnCore.setProfileOption(activity, "vpn-boot-start", enabled)
            else Deployer.setBootScript(enabled)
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
    private var backupPasswordInput: EditText? = null
    private var backupSkipInvalidSwitch: Switch? = null

    private fun currentBackupPassword(): String =
        backupPasswordInput?.getText()?.toString()?.trim().orEmpty()

    private fun currentSkipInvalid(): Boolean =
        backupSkipInvalidSwitch?.isChecked
            ?: Prefs.get(activity).getBoolean(Prefs.BACKUP_SKIP_INVALID, false)

    private fun buildBackup(): View {
        val a = activity
        val prefs = Prefs.get(a)
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_upload, a.getString(R.string.backup_title)))
        val hint = Ui.text(a, a.getString(R.string.backup_hint), 12f, R.color.app_on_surface_variant)
        hint.setPadding(0, 0, 0, Ui.dp(a, 6f))
        card.addView(hint)

        card.addView(Ui.label(a, a.getString(R.string.backup_password_label)))
        val encPassword = Ui.input(a, a.getString(R.string.backup_password_label), false)
        encPassword.setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        backupPasswordInput = encPassword
        card.addView(encPassword, Ui.matchWidth())
        val pwdHint = Ui.text(a, a.getString(R.string.backup_password_hint), 12f, R.color.app_on_surface_variant)
        pwdHint.setPadding(0, Ui.dp(a, 4f), 0, Ui.dp(a, 4f))
        card.addView(pwdHint)

        val skipInvalid = Ui.switchRow(a, a.getString(R.string.backup_skip_invalid))
        skipInvalid.setChecked(prefs.getBoolean(Prefs.BACKUP_SKIP_INVALID, false))
        skipInvalid.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(Prefs.BACKUP_SKIP_INVALID, checked).apply()
        }
        backupSkipInvalidSwitch = skipInvalid
        card.addView(skipInvalid, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 4f))

        val export = Ui.button(a, a.getString(R.string.backup_export), false)
        export.setOnClickListener {
            if (backupBusy) return@setOnClickListener
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            val ext = if (currentBackupPassword().isNotEmpty()) "enc.json" else "v2.json"
            val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(android.content.Intent.EXTRA_TITLE, "calibox-backup-$stamp.$ext")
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
            val pwd = currentBackupPassword()
            backupWork(Work { Backup.dav(a).upload(Backup.export(a, pwd), pwd.isNotEmpty()); null }) {
                a.toast(a.getString(R.string.backup_uploaded))
            }
        }
        val download = Ui.button(a, a.getString(R.string.backup_download), false)
        download.setOnClickListener {
            if (backupBusy) return@setOnClickListener
            saveDav.run()
            val pwd = currentBackupPassword()
            val skip = currentSkipInvalid()
            backupWork(Work { Backup.read(Backup.dav(a).download(null), pwd, skip) }) {
                confirmRestore(it as Backup.Contents)
            }
        }
        card.addView(Ui.buttonRow(a, upload, download), Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))

        val snapshotsBtn = Ui.button(a, a.getString(R.string.backup_snapshots), false)
        snapshotsBtn.setOnClickListener {
            if (backupBusy) return@setOnClickListener
            saveDav.run()
            backupWork(Work { Backup.dav(a).listSnapshots() }) { raw ->
                @Suppress("UNCHECKED_CAST")
                showWebDavSnapshotsDialog(raw as List<BackupCrypto.WebDavSnapshot>)
            }
        }
        card.addView(snapshotsBtn, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))

        val davHint = Ui.text(
            a, a.getString(R.string.backup_webdav_hint, Backup.WEBDAV_FILE), 12f, R.color.app_on_surface_variant
        )
        davHint.setPadding(0, Ui.dp(a, 6f), 0, 0)
        card.addView(davHint)
        return card
    }

    private fun showWebDavSnapshotsDialog(snapshots: List<BackupCrypto.WebDavSnapshot>) {
        val a = activity
        if (snapshots.isEmpty()) {
            a.toast(a.getString(R.string.backup_snapshots_empty))
            return
        }
        val labels = Array(snapshots.size) { idx ->
            val snap = snapshots[idx]
            var title = snap.fileName
            if (snap.isLatest) title = a.getString(R.string.backup_snapshot_latest, title)
            if (snap.encrypted) title = a.getString(R.string.backup_snapshot_encrypted, title)
            if (!snap.modifiedAt.isNullOrBlank()) title = "$title\n${snap.modifiedAt}"
            title
        }
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.backup_snapshots_title)
            .setItems(labels) { _, which ->
                val picked = snapshots[which]
                val pwd = currentBackupPassword()
                val skip = currentSkipInvalid()
                backupWork(Work { Backup.read(Backup.dav(a).download(picked.fileName), pwd, skip) }) {
                    confirmRestore(it as Backup.Contents)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        a.track(dialog, null)
        dialog.show()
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
        val pwd = currentBackupPassword()
        backupWork(Work {
            val data = Backup.export(a, pwd)
            (a.getContentResolver().openOutputStream(uri, "wt") ?: throw IOException("cannot write $uri")).use { it.write(data) }
            null
        }) { a.toast(a.getString(R.string.backup_saved)) }
    }

    fun backupPicked(uri: android.net.Uri) {
        val a = activity
        val pwd = currentBackupPassword()
        val skip = currentSkipInvalid()
        backupWork(Work {
            (a.getContentResolver().openInputStream(uri) ?: throw IOException("cannot read $uri")).use {
                Backup.read(it, pwd, skip)
            }
        }) { confirmRestore(it as Backup.Contents) }
    }

    private fun confirmRestore(contents: Backup.Contents) {
        val a = activity
        val created = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(contents.created))
        val msg = a.getString(R.string.backup_restore_confirm, created, contents.profiles) +
            "\n" + a.getString(R.string.backup_restore_source, contents.sourcePlatform)
        val skipInvalid = backupSkipInvalidSwitch?.isChecked
            ?: Prefs.get(a).getBoolean(Prefs.BACKUP_SKIP_INVALID, false)
        val dialog = AlertDialog.Builder(a).setTitle(R.string.backup_restore_title)
            .setMessage(msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.backup_restore) { _, _ ->
                backupWork(Work {
                    val toVpn = VpnCore.vpnMode(a)
                    val report = Backup.restore(a, contents, toVpn, skipInvalid)
                    if (Deployer.currentStatus(a).daemonRunning) {
                        if (toVpn) VpnCoreService.restart(a) else Deployer.restart()
                    }
                    report
                }) { raw ->
                    val report = raw as Backup.RestoreReport
                    if (report.skippedProfiles.isNotEmpty()) {
                        a.toast(
                            a.getString(
                                R.string.backup_restored_with_skipped,
                                report.importedCount,
                                report.skippedProfiles.size,
                                report.skippedProfiles.joinToString(", ")
                            )
                        )
                    } else {
                        a.toast(a.getString(R.string.backup_restored))
                    }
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
            if (!matters || !VpnCore.vpnMode(activity) || !VpnCore.running(activity)) return@Work false
            VpnCoreService.restart(activity)
            true
        }, Done { reconnecting: Boolean ->
            appsBusy = false
            bindApps()
            activity.toast(activity.getString(if (reconnecting) R.string.apps_reconnecting else R.string.apps_saved))
        }, Done { error: Exception ->
            appsBusy = false
            bindApps()
            activity.showError(activity.getString(R.string.core_change_failed, MainActivity.message(error)))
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
            if (i % 2 == 0) {
                row = Ui.horizontal(a)
                coreCard!!.addView(row, Ui.margins(Ui.matchWidth(), a, 0f, (if (i == 0) 0 else 8).toFloat(), 0f, 0f))
            }
            val field = Ui.vertical(a)
            field.addView(Ui.text(a, PORTS[i]!![1], 11f, R.color.app_on_surface_variant))
            val input = Ui.input(a, "—", true)
            input.setEnabled(false)
            input.setFocusable(false)
            field.addView(input, Ui.matchWidth())
            portInputs[i] = input
            val params = Ui.weight(1f)
            if (i % 2 != 0) params.leftMargin = Ui.dp(a, 8f)
            row!!.addView(field, params)
        }
        if (PORTS.size % 2 != 0) row!!.addView(View(a), Ui.weight((2 - PORTS.size % 2).toFloat()))
        allowLan = coreSwitch(a.getString(R.string.core_allow_lan), "allow-lan", true)
        ipv6 = coreSwitch("IPv6", "ipv6", false)
        sniffing = coreSwitch(a.getString(R.string.core_sniffing), "sniffing", true)
        coreCard!!.addView(Ui.label(a, a.getString(R.string.core_find_process_mode)))
        findProcessMode = Segmented(a).options(
            arrayOf<String>("on-demand", "always", "off"),
            arrayOf<String>("On demand", "Always", "Off")
        )
            .listener(SegmentListener { value: String? -> patch(jsonOf("find-process", value)) })
        coreCard!!.addView(findProcessMode, Ui.matchWidth())
        coreCard!!.addView(Ui.label(a, "TUN"))
        tunSwitch = Ui.switchRow(a, a.getString(R.string.core_tun_enable))
        tunSwitch!!.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            if (bindingCore || ProfileOptions.busy() || tunToggling) return@OnCheckedChangeListener
            toggleCoreTun(checked)
        })
        coreCard!!.addView(tunSwitch, Ui.matchWidth())
        coreCard!!.addView(Ui.label(a, a.getString(R.string.core_tun_stack)))
        tunStack = Segmented(a).options(
            arrayOf<String>("system", "smoltcp", "mixed"),
            arrayOf<String>("System", "smoltcp", "Mixed")
        )
            .listener(SegmentListener { value: String? ->
                if (bindingCore || ProfileOptions.busy()) return@SegmentListener
                Ui.setEnabled(checkNotNull(tunStack), false)
                val key = if (VpnCore.vpnMode(activity)) "vpn-stack" else "root-stack"
                ProfileOptions.change(activity, key, value, Runnable { this.loadCore() })
            })
        if (VpnCore.vpnMode(activity)) tunStack!!.select(VpnCore.vpnStack(activity))
        coreCard!!.addView(tunStack, Ui.matchWidth())
        tunVpnNote = Ui.text(a, a.getString(R.string.core_tun_vpn), 12f, R.color.app_on_surface_variant)
        tunVpnNote!!.setPadding(0, Ui.dp(a, 4f), 0, 0)
        tunVpnNote!!.setVisibility(View.GONE)
        coreCard!!.addView(tunVpnNote)
        return coreCard!!
    }

    internal fun onVpnConsentResult(granted: Boolean) {
        if (!tunToggling) return
        if (!granted) {
            tunToggling = false
            bindingCore = true
            tunSwitch?.setChecked(false)
            bindingCore = false
            loadCore()
            return
        }
        awaitVpnTunAndReload(true)
    }

    private fun toggleCoreTun(checked: Boolean) {
        if (VpnCore.vpnMode(activity)) {
            tunToggling = true
            Ui.setEnabled(checkNotNull(tunSwitch), false)
            if (checked) {
                if (activity.startVpn()) {
                    awaitVpnTunAndReload(true)
                }
            } else {
                // Non-root mode: turning off TUN disconnects the Android system VPN while keeping standby core API online.
                VpnCoreService.start(activity, false)
                awaitVpnTunAndReload(false)
            }
            return
        }
        tunToggling = true
        Ui.setEnabled(checkNotNull(tunSwitch), false)
        val prevRootTun = VpnCore.profileOption(activity, "root-tun")
        val api = activity.api()
        activity.async<Boolean>(Work {
            try {
                VpnCore.setProfileOption(activity, "root-tun", checked)
                if (VpnCore.profile(activity).isFile()) VpnCore.writeRuntime(activity, false)
                api.send(
                    "PATCH", "/configs",
                    JSONObject().put("tun", JSONObject().put("enable", checked)).toString()
                )
                true
            } catch (_: Exception) {
                try {
                    VpnCore.setProfileOption(activity, "root-tun", prevRootTun)
                } catch (_: IOException) {
                }
                false
            }
        }, Done { hotPatched: Boolean ->
            tunToggling = false
            if (hotPatched) {
                activity.toast(activity.getString(if (checked) R.string.home_tun_on else R.string.home_tun_off))
                loadCore()
            } else {
                ProfileOptions.change(activity, "root-tun", checked, Runnable { this.loadCore() })
            }
        }, Done { e: Exception ->
            tunToggling = false
            activity.showError(activity.getString(R.string.core_change_failed, MainActivity.message(e)))
            loadCore()
        })
    }

    private fun awaitVpnTunAndReload(wanted: Boolean) {
        val api = activity.api()
        activity.async<JSONObject?>(Work {
            var latest: JSONObject? = null
            for (attempt in 0 until 40) {
                Thread.sleep(200)
                val status = Deployer.currentStatus(activity)
                val reached = if (wanted) {
                    status.vpnTun && status.coreRunning
                } else {
                    !status.vpnTun && (!status.daemonRunning || status.coreRunning)
                }
                if (!reached) continue
                try {
                    val cfg = api.json("/configs")
                    val tunObj = cfg.optJSONObject("tun")
                    val reported = tunObj != null && tunObj.optBoolean("enable")
                    latest = cfg
                    if (reported == wanted) return@Work cfg
                } catch (_: Exception) {
                }
            }
            latest
        }, Done { cfg: JSONObject? ->
            tunToggling = false
            activity.toast(activity.getString(if (wanted) R.string.home_tun_on else R.string.home_tun_off))
            if (cfg != null) bindCore(cfg) else loadCore()
        }, Done { e: Exception ->
            tunToggling = false
            activity.showError(activity.getString(R.string.core_change_failed, MainActivity.message(e)))
            loadCore()
        })
    }

    private fun coreSwitch(label: String?, key: String, editable: Boolean): Switch {
        val view = Ui.switchRow(activity, label)
        view.setEnabled(editable)
        if (editable) {
            view.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
                if (!bindingCore) patch(jsonOf(key, checked))
            })
        }
        coreCard!!.addView(view, Ui.margins(Ui.matchWidth(), activity, 0f, 4f, 0f, 0f))
        return view
    }

    private fun patch(body: String?) {
        val api = activity.api()
        activity.async<Controller.Result?>(
            Work { api.send("PATCH", "/configs", body) },
            Done { r: Controller.Result? -> loadCore() },
            Done { e: Exception ->
                activity.showError(activity.getString(R.string.core_change_failed, MainActivity.message(e)))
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
                bindStats(StatsControl.readStored(activity))
                refreshPersistence()
            })
    }

    private fun bindCore(config: JSONObject) {
        bindingCore = true
        coreState!!.setVisibility(View.GONE)
        setCoreEnabled(true)
        for (i in PORTS.indices) {
            val input = checkNotNull(portInputs[i])
            val port = config.optInt(PORTS[i]!![0], 0)
            val value = if (port > 0) port.toString() else "—"
            input.setText(value)
        }
        allowLan!!.setChecked(config.optBoolean("allow-lan"))
        val dns = config.optJSONObject("dns")
        ipv6!!.setChecked(if (dns != null) dns.optBoolean("ipv6") else config.optBoolean("ipv6"))
        sniffing!!.setChecked(config.optBoolean("sniffing"))
        val unified = config.optBoolean("unified-delay")
        unifiedDelay?.setChecked(unified)
        if (config.has("unified-delay")) {
            Prefs.get(activity).edit().putBoolean(Prefs.UNIFIED_DELAY, unified).apply()
        }
        findProcessMode!!.select(config.optString("find-process", "on-demand"))
        val tun = config.optJSONObject("tun")
        val vpnMode = VpnCore.vpnMode(activity)
        tunSwitch!!.setChecked(tun != null && tun.optBoolean("enable"))
        val rawStack = if (tun == null) "mixed" else tun.optString("stack", "mixed").lowercase()
        val fallbackStack = if (rawStack == "gvisor") "smoltcp" else rawStack
        tunStack!!.select(
            if (vpnMode)
                VpnCore.vpnStack(activity)
            else
                VpnCore.rootStack(activity).ifEmpty { fallbackStack }
        )
        bindingCore = false
        Ui.setEnabled(checkNotNull(tunSwitch), !ProfileOptions.busy() && !tunToggling)
        Ui.setEnabled(checkNotNull(tunStack), !ProfileOptions.busy())
        tunVpnNote!!.setVisibility(if (vpnMode) View.VISIBLE else View.GONE)
        Ui.setEnabled(checkNotNull(upgradeCore), !vpnMode)
        StatsControl.fromConfig(config)?.let { bindStats(it) }
        if (config.has("persist-runtime-config") && !applyingPersist) {
            val livePersist = config.optBoolean("persist-runtime-config", false)
            val liveCount = config.optInt("persisted-overrides-count", persistSnapshot?.count ?: 0)
            bindingPersist = true
            persistEnableSw?.isChecked = livePersist
            bindingPersist = false
            persistStatusText?.text = activity.getString(
                if (livePersist) R.string.persist_status_live_on else R.string.persist_status_live_off,
                liveCount
            )
            persistViewBtn?.text = activity.getString(R.string.persist_view_overrides, liveCount)
        }
        refreshPersistence()
    }

    // ----- Runtime persistence & saved overrides (config.db) -------------------------------
    private fun buildPersistence(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_memory, a.getString(R.string.persist_settings_title)))
        val desc = Ui.text(a, a.getString(R.string.persist_settings_desc), 12f, R.color.app_on_surface_variant)
        card.addView(desc, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 6f))

        persistEnableSw = Ui.switchRow(a, a.getString(R.string.persist_opt_enable)).apply {
            isChecked = RuntimeOverridesControl.readStoredEnabled(a)
            setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { _, checked ->
                if (!bindingPersist && !applyingPersist) {
                    applyPersistToggle(checked)
                }
            })
        }
        card.addView(persistEnableSw, Ui.margins(Ui.matchWidth(), a, 0f, 2f, 0f, 0f))

        persistStatusText = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
        persistStatusText!!.setPadding(0, Ui.dp(a, 4f), 0, Ui.dp(a, 2f))
        card.addView(persistStatusText)

        persistViewBtn = Ui.button(a, a.getString(R.string.persist_view_overrides, 0), false).apply {
            setOnClickListener {
                if (!applyingPersist) openOverridesDialog()
            }
        }
        persistClearBtn = Ui.button(a, a.getString(R.string.persist_clear_all), false).apply {
            setOnClickListener {
                if (!applyingPersist) confirmClearOverrides()
            }
        }
        card.addView(
            Ui.buttonRow(a, persistViewBtn, persistClearBtn),
            Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f)
        )

        bindPersistence(RuntimeOverridesControl.readOfflineSnapshot(a))
        return card
    }

    private fun bindPersistence(snapshot: RuntimeOverridesControl.Snapshot) {
        persistSnapshot = snapshot
        bindingPersist = true
        persistEnableSw?.isChecked = snapshot.persistEnabled
        bindingPersist = false

        val statusRes = if (snapshot.live) {
            if (snapshot.persistEnabled) R.string.persist_status_live_on else R.string.persist_status_live_off
        } else {
            if (snapshot.persistEnabled) R.string.persist_status_offline_on else R.string.persist_status_offline_off
        }
        persistStatusText?.text = activity.getString(statusRes, snapshot.count)
        persistViewBtn?.text = activity.getString(R.string.persist_view_overrides, snapshot.count)
        persistClearBtn?.let { Ui.setEnabled(it, !applyingPersist && snapshot.count > 0) }
        persistViewBtn?.let { Ui.setEnabled(it, !applyingPersist) }
        persistEnableSw?.let { Ui.setEnabled(it, !applyingPersist) }
    }

    private fun refreshPersistence() {
        activity.async<RuntimeOverridesControl.Snapshot>(
            Work { RuntimeOverridesControl.fetchSnapshot(activity) },
            Done { snapshot -> if (!applyingPersist) bindPersistence(snapshot) }
        )
    }

    private fun applyPersistToggle(enabled: Boolean) {
        applyingPersist = true
        persistEnableSw?.let { Ui.setEnabled(it, false) }
        persistViewBtn?.let { Ui.setEnabled(it, false) }
        persistClearBtn?.let { Ui.setEnabled(it, false) }
        activity.async<Pair<RuntimeOverridesControl.ApplyResult, RuntimeOverridesControl.Snapshot>>(
            Work {
                val res = RuntimeOverridesControl.setPersistEnabled(activity, enabled)
                val snap = RuntimeOverridesControl.fetchSnapshot(activity)
                Pair(res, snap)
            },
            Done { pair ->
                val result = pair.first
                val snap = pair.second
                applyingPersist = false
                bindPersistence(snap)
                activity.toast(RuntimeOverridesControl.feedbackMessage(activity, result))
            },
            Done { e ->
                applyingPersist = false
                refreshPersistence()
                activity.showError(activity.getString(R.string.core_change_failed, MainActivity.message(e)))
            }
        )
    }

    private fun openOverridesDialog() {
        val a = activity
        persistViewBtn?.let { Ui.setEnabled(it, false) }
        a.async<RuntimeOverridesControl.Snapshot>(
            Work { RuntimeOverridesControl.fetchSnapshot(a) },
            Done { snapshot ->
                bindPersistence(snapshot)
                showOverridesDialog(snapshot)
            },
            Done { e ->
                persistViewBtn?.let { Ui.setEnabled(it, true) }
                a.showError(a.getString(R.string.core_change_failed, MainActivity.message(e)))
            }
        )
    }

    private fun showOverridesDialog(initialSnapshot: RuntimeOverridesControl.Snapshot) {
        val a = activity
        val outer = ScrollView(a)
        val container = Ui.vertical(a)
        val pad = Ui.dp(a, 20f)
        container.setPadding(pad, Ui.dp(a, 12f), pad, Ui.dp(a, 8f))
        outer.addView(container, Ui.matchWidth())

        lateinit var dialog: AlertDialog
        var busyInDialog = false

        fun renderContent(snap: RuntimeOverridesControl.Snapshot) {
            container.removeAllViews()
            if (!snap.persistEnabled && snap.items.isNotEmpty()) {
                val warn = Ui.text(
                    a,
                    a.getString(R.string.persist_overrides_inactive_note),
                    12f,
                    R.color.app_on_surface_variant
                )
                warn.setPadding(0, 0, 0, Ui.dp(a, 10f))
                container.addView(warn, Ui.matchWidth())
            }
            if (snap.items.isEmpty()) {
                val empty = Ui.text(
                    a,
                    a.getString(R.string.persist_overrides_empty),
                    14f,
                    R.color.app_on_surface_variant
                )
                empty.setPadding(0, Ui.dp(a, 8f), 0, Ui.dp(a, 8f))
                container.addView(empty, Ui.matchWidth())
                return
            }

            val dateFmt = java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.SHORT,
                java.text.DateFormat.SHORT
            )

            for (i in snap.items.indices) {
                val item = snap.items[i]
                val box = Ui.vertical(a)
                val boxPad = Ui.dp(a, 12f)
                box.setPadding(boxPad, Ui.dp(a, 10f), boxPad, Ui.dp(a, 10f))
                box.background = Ui.rounded(
                    Ui.color(a, R.color.app_surface_variant),
                    Ui.dp(a, 10f).toFloat()
                )

                val topRow = Ui.horizontal(a)
                val titleCol = Ui.vertical(a)
                val titleLine = Ui.text(
                    a,
                    "${RuntimeOverridesControl.keyDisplayName(a, item.key)} · ${RuntimeOverridesControl.categoryLabel(a, item.category)}",
                    13.5f,
                    R.color.app_on_surface
                )
                titleLine.typeface = android.graphics.Typeface.DEFAULT_BOLD
                titleCol.addView(titleLine, Ui.matchWidth())
                val keyMono = Ui.mono(a, item.key, 11.5f)
                keyMono.setTextColor(Ui.color(a, R.color.app_on_surface_variant))
                titleCol.addView(keyMono, Ui.matchWidth())
                topRow.addView(titleCol, Ui.weight(1f))

                val restoreBtn = Ui.chip(
                    a,
                    a.getString(R.string.persist_restore_one),
                    Ui.color(a, R.color.app_on_primary_container),
                    Ui.color(a, R.color.app_primary_container)
                )
                val chipH = Ui.dp(a, 10f)
                val chipV = Ui.dp(a, 6f)
                restoreBtn.setPadding(chipH, chipV, chipH, chipV)
                Ui.clickable(restoreBtn, 10f)
                restoreBtn.setOnClickListener {
                    if (busyInDialog) return@setOnClickListener
                    busyInDialog = true
                    Ui.setEnabled(restoreBtn, false)
                    a.async<RuntimeOverridesControl.Snapshot>(
                        Work { RuntimeOverridesControl.deleteOverride(a, item.key) },
                        Done { nextSnap ->
                            busyInDialog = false
                            bindPersistence(nextSnap)
                            renderContent(nextSnap)
                            a.toast(a.getString(R.string.persist_restored_one, item.key))
                            loadCore()
                        },
                        Done { e ->
                            busyInDialog = false
                            Ui.setEnabled(restoreBtn, true)
                            a.showError(a.getString(R.string.core_change_failed, MainActivity.message(e)))
                        }
                    )
                }
                topRow.addView(restoreBtn, Ui.wrap().also { it.leftMargin = Ui.dp(a, 8f) })
                box.addView(topRow, Ui.matchWidth())

                val diffText = if (item.baseValueText != null) {
                    a.getString(R.string.persist_diff_line, item.baseValueText, item.valueText)
                } else {
                    a.getString(R.string.persist_current_line, item.valueText)
                }
                val diffView = Ui.mono(a, diffText, 12f)
                diffView.setPadding(0, Ui.dp(a, 6f), 0, 0)
                box.addView(diffView, Ui.matchWidth())

                if (item.updatedAtSec > 0L) {
                    val tsView = Ui.text(
                        a,
                        dateFmt.format(Date(item.updatedAtSec * 1000L)),
                        11f,
                        R.color.app_on_surface_variant
                    )
                    tsView.setPadding(0, Ui.dp(a, 2f), 0, 0)
                    box.addView(tsView, Ui.matchWidth())
                }

                val params = Ui.matchWidth()
                if (i > 0) params.topMargin = Ui.dp(a, 8f)
                container.addView(box, params)
            }
        }

        renderContent(initialSnapshot)
        val builder = AlertDialog.Builder(a)
            .setTitle(R.string.persist_dialog_title)
            .setView(outer)
            .setNegativeButton(R.string.error_close, null)
        if (initialSnapshot.items.isNotEmpty()) {
            builder.setNeutralButton(R.string.persist_clear_all) { _, _ ->
                confirmClearOverrides()
            }
        }
        dialog = builder.create()
        a.track(dialog, null)
        dialog.show()
    }

    private fun confirmClearOverrides() {
        val a = activity
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.persist_clear_all)
            .setMessage(R.string.persist_clear_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.persist_clear_all) { _, _ ->
                applyingPersist = true
                persistClearBtn?.let { Ui.setEnabled(it, false) }
                a.async<RuntimeOverridesControl.Snapshot>(
                    Work { RuntimeOverridesControl.clearAllOverrides(a) },
                    Done { nextSnap ->
                        applyingPersist = false
                        bindPersistence(nextSnap)
                        a.toast(a.getString(R.string.persist_cleared_all))
                        loadCore()
                    },
                    Done { e ->
                        applyingPersist = false
                        refreshPersistence()
                        a.showError(a.getString(R.string.core_change_failed, MainActivity.message(e)))
                    }
                )
            }.create()
        a.track(dialog, null)
        dialog.show()
    }

    // ----- Traffic statistics --------------------------------------------------------------
    private fun buildStats(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_stats, a.getString(R.string.stats_settings_title)))
        val desc = Ui.text(a, a.getString(R.string.stats_settings_desc), 12f, R.color.app_on_surface_variant)
        card.addView(desc, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 6f))

        fun addStatsSwitch(labelRes: Int): Switch {
            val sw = Ui.switchRow(a, a.getString(labelRes))
            sw.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { _, _ ->
                if (!bindingStats && !applyingStats) applyStatsFromSwitches()
            })
            card.addView(sw, Ui.margins(Ui.matchWidth(), a, 0f, 2f, 0f, 0f))
            return sw
        }

        statsPersistSw = addStatsSwitch(R.string.stats_opt_persist)
        statsConnsSw = addStatsSwitch(R.string.stats_opt_connections)
        statsAppsSw = addStatsSwitch(R.string.stats_opt_apps)
        statsUsersSw = addStatsSwitch(R.string.stats_opt_users)
        statsHistorySw = addStatsSwitch(R.string.stats_opt_history)

        val actions = Ui.horizontal(a)
        statsPowerSaveBtn = Ui.button(a, a.getString(R.string.stats_power_save), false).apply {
            setOnClickListener {
                if (!applyingStats) {
                    applyStats(StatsControl.Flags(false, false, false, false, statsHistory?.let { false }))
                }
            }
        }
        val openStatsBtn = Ui.button(a, a.getString(R.string.stats_open_page), false).apply {
            setOnClickListener { activity.openDashboard(DashboardPage.STATS) }
        }
        actions.addView(statsPowerSaveBtn, Ui.weight(1f))
        actions.addView(openStatsBtn, Ui.weight(1f).also { it.leftMargin = Ui.dp(a, 10f) })
        card.addView(actions, Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f))

        bindStats(StatsControl.readStored(a, activity.statsFlags?.toJson()))
        return card
    }

    internal fun onStatsFlagsChanged(flags: StatsControl.Flags) {
        if (!applyingStats) bindStats(flags)
    }

    private fun bindStats(flags: StatsControl.Flags) {
        bindingStats = true
        statsPersistSw?.isChecked = flags.persist
        statsConnsSw?.isChecked = flags.connections
        statsAppsSw?.isChecked = flags.apps
        statsUsersSw?.isChecked = flags.users
        statsHistory = flags.history
        statsHistorySw?.isChecked = flags.history == true
        statsHistorySw?.visibility = if (flags.history == null) View.GONE else View.VISIBLE
        bindingStats = false
    }

    private fun setStatsControlsEnabled(enabled: Boolean) {
        statsPersistSw?.let { Ui.setEnabled(it, enabled) }
        statsConnsSw?.let { Ui.setEnabled(it, enabled) }
        statsAppsSw?.let { Ui.setEnabled(it, enabled) }
        statsUsersSw?.let { Ui.setEnabled(it, enabled) }
        statsHistorySw?.let { Ui.setEnabled(it, enabled) }
        statsPowerSaveBtn?.let { Ui.setEnabled(it, enabled) }
    }

    private fun applyStatsFromSwitches() {
        val flags = StatsControl.Flags(
            persist = statsPersistSw?.isChecked ?: false,
            connections = statsConnsSw?.isChecked ?: true,
            apps = statsAppsSw?.isChecked ?: true,
            users = statsUsersSw?.isChecked ?: false,
            history = statsHistorySw?.isChecked?.takeIf { statsHistory != null }
        )
        applyStats(flags)
    }

    private fun applyStats(flags: StatsControl.Flags) {
        applyingStats = true
        setStatsControlsEnabled(false)
        bindStats(flags)
        activity.async<StatsControl.ApplyResult>(
            Work { StatsControl.apply(activity, flags) },
            Done { result ->
                applyingStats = false
                setStatsControlsEnabled(true)
                activity.onStatsConfigChanged(result.flags)
                activity.toast(StatsControl.feedbackMessage(activity, result))
                refreshPersistence()
            },
            Done { e ->
                applyingStats = false
                setStatsControlsEnabled(true)
                bindStats(StatsControl.readStored(activity))
                activity.showError(activity.getString(R.string.core_change_failed, MainActivity.message(e)))
            }
        )
    }

    private fun setCoreEnabled(enabled: Boolean) {
        Ui.setEnabled(checkNotNull(allowLan), enabled)
        Ui.setEnabled(checkNotNull(sniffing), enabled)
        unifiedDelay?.let { Ui.setEnabled(it, enabled) }
        Ui.setEnabled(checkNotNull(findProcessMode), enabled)
        val canToggleTun = (enabled || VpnCore.vpnMode(activity)) && !ProfileOptions.busy() && !tunToggling
        Ui.setEnabled(checkNotNull(tunSwitch), canToggleTun)
        Ui.setEnabled(checkNotNull(tunStack), !ProfileOptions.busy())
    }

    // ----- GEO data sources ----------------------------------------------------------------
    private fun buildGeo(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_cloud_download, a.getString(R.string.geo_title)))
        geoChoices = Ui.vertical(a)
        card.addView(geoChoices, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        geoCustom = Ui.vertical(a)
        val labels = arrayOf<String?>("GeoIP", "GeoSite")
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
        if (urls.length() == 1) {
            for (i in GEO_KEYS.indices) {
                if (geoInputs[i]!!.getText().toString().trim().isEmpty()) {
                    geoInputs[i]!!.setError(activity.getString(R.string.geo_pair_required))
                    geoInputs[i]!!.requestFocus()
                    return
                }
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
        val coreUpgrade = action(
            R.string.actions_upgrade_core, "POST", "/upgrade", empty, upgrade
        )
        upgradeCore = coreUpgrade
        card.addView(Ui.buttonRow(a, reload, geo), Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f))
        card.addView(Ui.buttonRow(a, dns, fakeip), Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        card.addView(Ui.buttonRow(a, restart, coreUpgrade), Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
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
            val dialog = AlertDialog.Builder(activity).setTitle(label).setMessage(confirm)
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
                .create()
            activity.track(dialog, null)
            dialog.show()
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
                Deployer.reloadRoot(activity, api)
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
            activity.showError(activity.getString(R.string.actions_failed, label, MainActivity.message(e)))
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
    private var netEnvText: TextView? = null
    private var netRulesList: LinearLayout? = null
    private var autoBgProbeSwitch: Switch? = null
    private var autoBgIntervalSeg: Segmented? = null

    private fun refreshNetEnvironmentText() {
        val view = netEnvText ?: return
        val a = activity
        val env = NetworkRuntime.detectEnvironment(a)
        if (env.transport == "offline") {
            view.setText(a.getString(R.string.testing_net_env_offline))
        } else {
            val cidr = env.subnetCidr ?: env.localIp ?: "—"
            val gw = env.gateway ?: "—"
            view.setText(
                a.getString(
                    R.string.testing_net_env_summary,
                    env.transport.uppercase(Locale.US),
                    cidr,
                    gw,
                    env.fingerprint
                )
            )
        }
    }

    private fun rebuildNetRulesList() {
        val container = netRulesList ?: return
        val a = activity
        container.removeAllViews()
        val cfg = NetworkRuntime.loadConfig(a)
        if (cfg.rules.isEmpty()) {
            val empty = Ui.text(a, a.getString(R.string.net_rules_empty), 12f, R.color.app_on_surface_variant)
            empty.setPadding(0, Ui.dp(a, 4f), 0, Ui.dp(a, 4f))
            container.addView(empty)
            return
        }
        for (rule in cfg.rules) {
            val box = Ui.vertical(a)
            val pad = Ui.dp(a, 10f)
            box.setPadding(pad, Ui.dp(a, 8f), pad, Ui.dp(a, 8f))
            box.setBackground(Ui.surface(a))

            val header = Ui.horizontal(a)
            val title = Ui.text(
                a,
                rule.name.ifBlank { "${rule.targetName} → ${rule.choice}" },
                13f,
                R.color.app_on_surface
            )
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            header.addView(title, Ui.weight(1f))

            val sw = Switch(a)
            sw.isChecked = rule.enabled
            sw.setOnCheckedChangeListener { _, on ->
                val cur = NetworkRuntime.loadConfig(a)
                val updated = cur.rules.map { if (it.id == rule.id) it.copy(enabled = on) else it }
                NetworkRuntime.saveConfig(a, cur.copy(rules = updated))
            }
            header.addView(sw, Ui.wrap())
            box.addView(header, Ui.matchWidth())

            val condParts = ArrayList<String>()
            if (rule.transport.isNotBlank() && rule.transport != "any") condParts.add(rule.transport.uppercase(Locale.US))
            if (rule.cidr.isNotBlank()) condParts.add(rule.cidr)
            if (rule.gateway.isNotBlank()) condParts.add("GW ${rule.gateway}")
            if (rule.ssid.isNotBlank()) condParts.add(rule.ssid)
            if (rule.fingerprint.isNotBlank()) condParts.add(rule.fingerprint)

            val condLine = Ui.text(a, condParts.joinToString(" · "), 11f, R.color.app_on_surface_variant)
            condLine.setPadding(0, Ui.dp(a, 2f), 0, 0)
            box.addView(condLine, Ui.matchWidth())

            val fallbackLabel = rule.fallbackChoice.ifBlank { a.getString(R.string.net_rules_item_no_fallback) }
            val kindPrefix = if (rule.targetKind == "dialer") "[Dialer] " else ""
            val actionRow = Ui.horizontal(a)
            val actionText = Ui.text(
                a,
                a.getString(
                    R.string.net_rules_item_summary,
                    "$kindPrefix${rule.targetName}",
                    rule.choice,
                    fallbackLabel
                ),
                12f,
                R.color.app_primary
            )
            actionRow.addView(actionText, Ui.weight(1f))

            val delBtn = Ui.text(a, a.getString(R.string.route_delete), 12f, R.color.status_error)
            delBtn.setPadding(Ui.dp(a, 8f), Ui.dp(a, 4f), Ui.dp(a, 4f), Ui.dp(a, 4f))
            Ui.clickable(delBtn, 6f)
            delBtn.setOnClickListener {
                val cur = NetworkRuntime.loadConfig(a)
                val next = cur.rules.filterNot { it.id == rule.id }
                NetworkRuntime.saveConfig(a, cur.copy(rules = next))
                rebuildNetRulesList()
                a.toast(a.getString(R.string.net_rules_deleted))
            }
            actionRow.addView(delBtn, Ui.wrap())
            box.addView(actionRow, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))

            Ui.clickable(box, Ui.LIST_RADIUS)
            box.setOnClickListener { openNetRuleDialog(rule) }
            container.addView(box, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        }
    }

    private fun openNetRuleDialog(existing: NetworkSwitchRules.Rule?) {
        val a = activity
        val scroll = ScrollView(a)
        val body = Ui.vertical(a)
        val pad = Ui.dp(a, 16f)
        body.setPadding(pad, Ui.dp(a, 10f), pad, Ui.dp(a, 6f))
        scroll.addView(body)

        val nameInput = Ui.input(a, a.getString(R.string.net_rules_name), false)
        nameInput.setText(existing?.name.orEmpty())

        var selectedTransport = existing?.transport?.ifBlank { "any" } ?: "any"
        val transportSeg = Segmented(a).options(
            arrayOf("any", "wifi", "ethernet", "cellular"),
            arrayOf(
                a.getString(R.string.net_rules_transport_any),
                a.getString(R.string.net_rules_transport_wifi),
                a.getString(R.string.net_rules_transport_eth),
                a.getString(R.string.net_rules_transport_cell)
            )
        ).listener(SegmentListener { value ->
            selectedTransport = value ?: "any"
        })
        transportSeg.select(selectedTransport)

        val cidrInput = Ui.input(a, a.getString(R.string.net_rules_cidr), false)
        cidrInput.setText(existing?.cidr.orEmpty())
        val gwInput = Ui.input(a, a.getString(R.string.net_rules_gateway), false)
        gwInput.setText(existing?.gateway.orEmpty())
        val ifaceInput = Ui.input(a, a.getString(R.string.net_rules_iface), false)
        ifaceInput.setText(existing?.ssid.orEmpty())
        val fpInput = Ui.input(a, a.getString(R.string.net_rules_fingerprint), false)
        fpInput.setText(existing?.fingerprint.orEmpty())

        val fillCurrentBtn = Ui.button(a, a.getString(R.string.net_rules_use_current), false)
        fillCurrentBtn.setOnClickListener {
            val env = NetworkRuntime.detectEnvironment(a)
            if (env.transport == "offline") {
                a.toast(a.getString(R.string.testing_net_env_offline))
                return@setOnClickListener
            }
            if (env.transport in setOf("wifi", "ethernet", "cellular")) {
                selectedTransport = env.transport
                transportSeg.select(env.transport)
            }
            env.subnetCidr?.let { cidrInput.setText(it) }
            env.gateway?.let { gwInput.setText(it) }
            env.interfaceName?.let { ifaceInput.setText(it) }
            fpInput.setText(env.fingerprint)
            if (nameInput.getText().toString().isBlank()) {
                nameInput.setText("${env.transport.uppercase(Locale.US)} ${env.subnetCidr ?: env.fingerprint}")
            }
        }
        body.addView(fillCurrentBtn, Ui.matchWidth())
        body.addView(nameInput, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        body.addView(Ui.label(a, a.getString(R.string.net_rules_transport)))
        body.addView(transportSeg, Ui.matchWidth())
        body.addView(cidrInput, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        body.addView(gwInput, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        body.addView(ifaceInput, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        body.addView(fpInput, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))

        var selectedKind = existing?.targetKind?.ifBlank { "group" } ?: "group"
        body.addView(Ui.label(a, a.getString(R.string.net_rules_target_kind)))
        val kindSeg = Segmented(a).options(
            arrayOf("group", "dialer"),
            arrayOf(
                a.getString(R.string.net_rules_kind_group),
                a.getString(R.string.net_rules_kind_dialer)
            )
        ).listener(SegmentListener { value ->
            selectedKind = value ?: "group"
        })
        kindSeg.select(selectedKind)
        body.addView(kindSeg, Ui.matchWidth())

        val targetInput = Ui.input(a, a.getString(R.string.net_rules_target_name), false)
        targetInput.setText(existing?.targetName.orEmpty().ifEmpty { "Proxy" })
        val choiceInput = Ui.input(a, a.getString(R.string.net_rules_choice), false)
        choiceInput.setText(existing?.choice.orEmpty().ifEmpty { "DIRECT" })
        val fallbackInput = Ui.input(a, a.getString(R.string.net_rules_fallback), false)
        fallbackInput.setText(existing?.fallbackChoice.orEmpty())

        body.addView(targetInput, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        body.addView(choiceInput, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        body.addView(fallbackInput, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))

        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.net_rules_title)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val cidr = cidrInput.getText().toString().trim()
                val gw = gwInput.getText().toString().trim()
                val iface = ifaceInput.getText().toString().trim()
                val fp = fpInput.getText().toString().trim()
                val targetName = targetInput.getText().toString().trim()
                val choice = choiceInput.getText().toString().trim()
                val hasCond = (selectedTransport != "any") ||
                    cidr.isNotEmpty() || gw.isNotEmpty() || iface.isNotEmpty() || fp.isNotEmpty()
                if (!hasCond || targetName.isEmpty() || choice.isEmpty()) {
                    a.toast(a.getString(R.string.net_rules_invalid))
                    return@setOnClickListener
                }
                val rule = NetworkSwitchRules.Rule(
                    id = existing?.id ?: System.currentTimeMillis().toString(),
                    name = nameInput.getText().toString().trim().ifEmpty { "$targetName → $choice" },
                    enabled = existing?.enabled ?: true,
                    transport = selectedTransport,
                    cidr = cidr,
                    gateway = gw,
                    ssid = iface,
                    fingerprint = fp,
                    targetKind = selectedKind,
                    targetName = targetName,
                    choice = choice,
                    fallbackChoice = fallbackInput.getText().toString().trim()
                )
                val cur = NetworkRuntime.loadConfig(a)
                val next = ArrayList<NetworkSwitchRules.Rule>(cur.rules.size + 1)
                var replaced = false
                for (r in cur.rules) {
                    if (r.id == rule.id) {
                        next.add(rule)
                        replaced = true
                    } else {
                        next.add(r)
                    }
                }
                if (!replaced) next.add(rule)
                NetworkRuntime.saveConfig(a, cur.copy(rules = next))
                rebuildNetRulesList()
                dialog.dismiss()
                a.toast(a.getString(R.string.net_rules_saved))
                val api = a.api()
                a.async(Work { NetworkRuntime.applyRulesWithController(a, api) }, Done {}, Done {})
            }
        }
        a.track(dialog, null)
        dialog.show()
    }

    private fun buildTesting(): View {
        val a = activity
        val prefs = Prefs.get(a)
        val netCfg = NetworkRuntime.loadConfig(a)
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
            NetworkRuntime.syncTestingPrefs(a)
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
            NetworkRuntime.syncTestingPrefs(a)
        })
        timeout.select(prefs.getInt(Prefs.TEST_TIMEOUT, 5000).toString())
        card.addView(timeout, Ui.matchWidth())
        val unified = Ui.switchRow(a, a.getString(R.string.testing_unified_delay))
        unifiedDelay = unified
        unified.setChecked(prefs.getBoolean(Prefs.UNIFIED_DELAY, false))
        unified.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            if (bindingCore) return@OnCheckedChangeListener
            prefs.edit().putBoolean(Prefs.UNIFIED_DELAY, checked).apply()
            patch(jsonOf("unified-delay", checked))
        })
        card.addView(unified, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        card.addView(
            Ui.text(
                a, a.getString(R.string.testing_unified_delay_hint),
                12f, R.color.app_on_surface_variant
            )
        )
        val autoClose = Ui.switchRow(a, a.getString(R.string.testing_auto_close))
        autoClose.setChecked(prefs.getBoolean(Prefs.AUTO_CLOSE, true))
        autoClose.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            prefs.edit().putBoolean(Prefs.AUTO_CLOSE, checked).apply()
        })
        card.addView(autoClose, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))

        // Physical network fingerprint & node stability history
        card.addView(Ui.label(a, a.getString(R.string.testing_net_env_title)))
        val envText = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
        netEnvText = envText
        refreshNetEnvironmentText()
        card.addView(envText, Ui.matchWidth())

        val clearHealthBtn = Ui.button(a, a.getString(R.string.testing_clear_health), false)
        clearHealthBtn.setOnClickListener {
            a.async(
                Work { NodeHealth.clear(NetworkRuntime.healthFile(a)); null },
                Done { a.toast(a.getString(R.string.testing_health_cleared)) },
                Done {}
            )
        }
        card.addView(clearHealthBtn, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))

        // Optional Automatic Background Probe (opt-in, default false)
        val autoBg = Ui.switchRow(a, a.getString(R.string.testing_auto_bg_probe))
        autoBg.setChecked(netCfg.autoBackgroundProbe)
        autoBgProbeSwitch = autoBg
        card.addView(autoBg, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        card.addView(
            Ui.text(
                a,
                a.getString(R.string.testing_auto_bg_probe_hint),
                12f,
                R.color.app_on_surface_variant
            )
        )
        card.addView(Ui.label(a, a.getString(R.string.testing_auto_bg_interval)))
        val bgInterval = Segmented(a).options(
            arrayOf("5", "15", "30", "60"),
            arrayOf(
                a.getString(R.string.testing_minutes, 5),
                a.getString(R.string.testing_minutes, 15),
                a.getString(R.string.testing_minutes, 30),
                a.getString(R.string.testing_minutes, 60)
            )
        ).listener(SegmentListener { value ->
            val cur = NetworkRuntime.loadConfig(a)
            NetworkRuntime.saveConfig(
                a,
                cur.copy(backgroundProbeIntervalMins = (value ?: "15").toIntOrNull() ?: 15)
            )
        })
        bgInterval.select(netCfg.backgroundProbeIntervalMins.toString())
        Ui.setEnabled(bgInterval, netCfg.autoBackgroundProbe)
        autoBgIntervalSeg = bgInterval
        autoBg.setOnCheckedChangeListener { _, checked ->
            val cur = NetworkRuntime.loadConfig(a)
            NetworkRuntime.saveConfig(a, cur.copy(autoBackgroundProbe = checked))
            Ui.setEnabled(bgInterval, checked)
        }
        card.addView(bgInterval, Ui.matchWidth())

        // Network-Aware Auto-Switching Rules
        card.addView(Ui.label(a, a.getString(R.string.net_rules_title)))
        card.addView(
            Ui.text(
                a,
                a.getString(R.string.net_rules_hint),
                12f,
                R.color.app_on_surface_variant
            )
        )
        val rulesContainer = Ui.vertical(a)
        netRulesList = rulesContainer
        rebuildNetRulesList()
        card.addView(rulesContainer, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))

        val addRuleBtn = Ui.button(a, a.getString(R.string.net_rules_add), false)
        addRuleBtn.setOnClickListener { openNetRuleDialog(null) }
        val applyNowBtn = Ui.button(a, a.getString(R.string.net_rules_apply_now), false)
        applyNowBtn.setOnClickListener {
            val api = a.api()
            a.async(
                Work { NetworkRuntime.applyRulesWithController(a, api) },
                Done { count ->
                    refreshNetEnvironmentText()
                    a.toast(a.getString(R.string.net_rules_applied, count))
                },
                Done {}
            )
        }
        card.addView(
            Ui.buttonRow(a, addRuleBtn, applyNowBtn),
            Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f)
        )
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
        val allowLanController = Ui.switchRow(a, a.getString(R.string.endpoint_allow_lan)).apply {
            isChecked = prefs.getBoolean(Prefs.API_ALLOW_LAN, false)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean(Prefs.API_ALLOW_LAN, checked).apply() }
        }
        card.addView(allowLanController, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))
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
                a.getString(R.string.appearance_mode_dark), a.getString(R.string.appearance_mode_black)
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
            arrayOf<String?>("tproxy-port", "TProxy")
        )

        private val CATEGORIES = arrayOf<String?>("service", "core", "interface")
        private val GEO_KEYS = arrayOf<String?>("geoip", "geosite")
        private val GEO_PRESETS = arrayOf<String?>("metacubex", "jsdelivr", "loyalsoldier")

        /** Per preset, the URLs for GEO_KEYS; null keeps the profile's own entry.  */
        private val GEO_URLS = arrayOf<Array<String?>?>(
            arrayOf<String?>(
                "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.dat",
                "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat"
            ),
            arrayOf<String?>(
                "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat",
                "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat"
            ),
            arrayOf<String?>(
                "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
                "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat"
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
