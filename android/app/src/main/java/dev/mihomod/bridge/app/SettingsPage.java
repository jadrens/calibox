package dev.mihomod.bridge.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.List;
import java.util.Locale;

import dev.mihomod.bridge.Lang;
import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;
import dev.mihomod.bridge.VpnCoreService;

/** Root deployment, core settings and app preferences. Profiles live on the dashboard. */
final class SettingsPage extends Page {
    private static final String[][] PORTS = {
            {"mixed-port", "Mixed"}, {"socks-port", "SOCKS5"}, {"port", "HTTP"},
            {"redir-port", "Redir"}, {"tproxy-port", "TProxy"}};

    private static final String[] CATEGORIES = {"service", "core", "interface"};
    private Ui.Segmented categoryBar;
    private LinearLayout[] categories;
    private android.widget.ScrollView categoryScroll;

    private Ui.Segmented runMode;
    private TextView runModeHint;
    private boolean vpn;
    private Ui.StatusLine deploySummary;
    private ImageView deployExpand;
    private LinearLayout deployDetails;
    private boolean deployOpen;
    private boolean deployCurrent;
    private TextView deployState;
    private TextView installButton;
    private Switch bootSwitch;
    private TextView deployLog;
    private boolean deploying;
    private boolean bindingDeploy;


    private LinearLayout appsCard;
    private Ui.Segmented appsMode;
    private TextView appsSummary;
    private TextView appsChoose;
    private boolean appsBusy;
    private boolean appsPicking;

    private LinearLayout coreCard;
    private TextView coreState;
    private final EditText[] portInputs = new EditText[PORTS.length];
    private Switch allowLan;
    private Switch ipv6;
    private Switch sniffing;
    private Ui.Segmented logLevel;
    private Switch tunSwitch;
    private Ui.Segmented tunStack;
    private TextView tunVpnNote;
    private boolean bindingCore;
    private TextView upgradeRelease;
    private TextView upgradeAlpha;

    private static final String[] GEO_KEYS = {"geoip", "geosite", "mmdb", "asn"};
    private static final String[] GEO_PRESETS = {"metacubex", "jsdelivr", "loyalsoldier"};
    /** Per preset, the URLs for GEO_KEYS; null keeps the profile's own entry. */
    private static final String[][] GEO_URLS = {
            {"https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.dat",
                    "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat",
                    "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.metadb",
                    "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb"},
            {"https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat",
                    "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat",
                    "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.metadb",
                    "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/GeoLite2-ASN.mmdb"},
            {"https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
                    "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat",
                    "https://github.com/Loyalsoldier/geoip/releases/latest/download/Country.mmdb",
                    null},
    };
    private LinearLayout geoChoices;
    private LinearLayout geoCustom;
    private final EditText[] geoInputs = new EditText[GEO_KEYS.length];
    private TextView geoSave;

    private TextView endpointText;
    private Switch manualSwitch;
    private EditText hostInput;
    private EditText portInput;
    private EditText secretInput;

    SettingsPage(MainActivity activity) {
        super(activity);
        vpn = VpnCore.vpnMode(activity);
    }

    @Override String title() { return activity.getString(R.string.nav_settings); }

    @Override int icon() { return R.drawable.ic_nav_settings; }

    /** Cards grouped under a category bar that stays above the scrolling column. */
    @Override View build() {
        MainActivity a = activity;
        LinearLayout service = Ui.vertical(a);
        service.addView(Ui.collapsible(a, (LinearLayout) buildDeploy(), "deploy", true), Ui.cardParams(a));
        service.addView(Ui.collapsible(a, (LinearLayout) buildApps(), "apps", true), Ui.cardParams(a));
        LinearLayout core = Ui.vertical(a);
        core.addView(Ui.collapsible(a, (LinearLayout) buildCore(), "core", true), Ui.cardParams(a));
        core.addView(Ui.collapsible(a, (LinearLayout) buildGeo(), "geo", false), Ui.cardParams(a));
        core.addView(Ui.collapsible(a, (LinearLayout) buildActions(), "actions", false), Ui.cardParams(a));
        core.addView(Ui.collapsible(a, (LinearLayout) buildEndpoint(), "endpoint", false), Ui.cardParams(a));
        LinearLayout ui = Ui.vertical(a);
        android.appwidget.AppWidgetManager widgets = android.appwidget.AppWidgetManager.getInstance(a);
        if (widgets.isRequestPinAppWidgetSupported()) {
            TextView addWidget = Ui.button(a, a.getString(R.string.widget_add), false);
            addWidget.setOnClickListener(v -> {
                if (!widgets.requestPinAppWidget(new android.content.ComponentName(a, ServiceWidget.class),
                        null, null)) a.toast(a.getString(R.string.widget_add_from_launcher));
            });
            ui.addView(addWidget, Ui.cardParams(a));
        }
        ui.addView(Ui.collapsible(a, (LinearLayout) buildProxyDisplay(), "display", true), Ui.cardParams(a));
        ui.addView(Ui.collapsible(a, (LinearLayout) buildTesting(), "testing", false), Ui.cardParams(a));
        ui.addView(Ui.collapsible(a, (LinearLayout) buildAppearance(), "appearance", true), Ui.cardParams(a));
        ui.addView(Ui.collapsible(a, (LinearLayout) buildLanguage(), "language", false), Ui.cardParams(a));
        categories = new LinearLayout[]{service, core, ui};

        LinearLayout column = Ui.vertical(a);
        for (LinearLayout category : categories) column.addView(category, Ui.matchWidth());
        categoryScroll = scroll(column);
        cards = null; // The visible category staggers its own cards in animateIn.
        categoryBar = new Ui.Segmented(a).options(CATEGORIES, new String[]{
                a.getString(R.string.settings_service), a.getString(R.string.settings_core),
                a.getString(R.string.settings_interface)}).listener(this::showCategory);
        LinearLayout page = Ui.vertical(a);
        page.addView(categoryBar, Ui.margins(Ui.matchWidth(), a, 16, 4, 16, 8));
        page.addView(categoryScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        String saved = Prefs.get(a).getString(Prefs.SETTINGS_CATEGORY, CATEGORIES[0]);
        showCategory(java.util.Arrays.asList(CATEGORIES).contains(saved) ? saved : CATEGORIES[0]);
        return page;
    }

    @Override void animateIn(int direction) {
        super.animateIn(direction);
        for (LinearLayout category : categories)
            if (category.getVisibility() == View.VISIBLE) Ui.stagger(category);
    }

    private void showCategory(String category) {
        categoryBar.select(category);
        int before = -1;
        for (int i = 0; i < categories.length; i++)
            if (categories[i].getVisibility() == View.VISIBLE) before = i;
        for (int i = 0; i < categories.length; i++) {
            boolean visible = CATEGORIES[i].equals(category);
            categories[i].setVisibility(visible ? View.VISIBLE : View.GONE);
            if (visible && before >= 0 && before != i) {
                Ui.enter(categories[i], Integer.signum(i - before));
                Ui.stagger(categories[i]);
            }
        }
        categoryScroll.scrollTo(0, 0);
        Prefs.get(activity).edit().putString(Prefs.SETTINGS_CATEGORY, category).apply();
    }

    @Override void onShow() {
        refreshDeploy();
        loadCore();
        bindEndpoint();
    }

    @Override void onEndpointChanged() {
        if (!activity.isActive(this)) return;
        loadCore();
        bindEndpoint();
    }

    // ----- Deployment ---------------------------------------------------------------------

    private View buildDeploy() {
        MainActivity a = activity;
        LinearLayout card = Ui.card(a);
        card.addView(Ui.cardTitle(a, R.drawable.ic_install, a.getString(R.string.deploy_title)));
        card.addView(Ui.label(a, a.getString(R.string.mode_title)));
        runMode = new Ui.Segmented(a).options(new String[]{"root", "vpn"},
                new String[]{a.getString(R.string.mode_root), a.getString(R.string.mode_vpn)})
                .listener(value -> {
                    if (!bindingDeploy) switchMode(value.equals("vpn"));
                });
        runMode.select(vpn ? "vpn" : "root");
        card.addView(runMode, Ui.matchWidth());
        runModeHint = Ui.text(a, "", 12, R.color.app_on_surface_variant);
        runModeHint.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 4));
        card.addView(runModeHint);
        // Installing is a one-off: once everything matches the bundled payload the details fold
        // into a single summary row that can still be tapped open.
        LinearLayout summary = Ui.horizontal(a);
        summary.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
        deploySummary = new Ui.StatusLine(a, 13).set(R.drawable.ic_hourglass,
                R.color.app_on_surface_variant, a.getString(R.string.checking));
        summary.addView(deploySummary, Ui.weight(1));
        deployExpand = Ui.icon(a, R.drawable.ic_expand, R.color.app_on_surface_variant, 20);
        summary.addView(deployExpand);
        Ui.clickable(summary, 8);
        summary.setOnClickListener(v -> {
            deployOpen = !deployOpen;
            bindDeployDetails();
        });
        card.addView(summary, Ui.matchWidth());
        deployDetails = Ui.vertical(a);
        deployState = Ui.text(a, "", 13, R.color.app_on_surface_variant);
        deployState.setPadding(0, Ui.dp(a, 2), 0, Ui.dp(a, 10));
        deployState.setLineSpacing(Ui.dp(a, 3), 1f);
        deployDetails.addView(deployState);
        installButton = Ui.button(a, a.getString(R.string.deploy_install), true);
        installButton.setOnClickListener(v -> install());
        deployDetails.addView(installButton, Ui.matchWidth());
        card.addView(deployDetails, Ui.matchWidth());
        bootSwitch = Ui.switchRow(a, a.getString(R.string.deploy_boot));
        bootSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (!bindingDeploy) setBoot(checked);
        });
        card.addView(bootSwitch, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        deployLog = Ui.logView(a);
        card.addView(deployLog, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        return card;
    }


    private void refreshDeploy() {
        activity.async(() -> Deployer.currentStatus(activity), this::bindDeploy);
    }

    /** The other mode's service has to be stopped first: both would claim the same ports. */
    private void switchMode(boolean wantVpn) {
        if (wantVpn == vpn) return;
        Ui.setEnabled(runMode, false);
        activity.async(() -> {
            if (Deployer.currentStatus(activity).daemonRunning)
                throw new java.io.IOException(activity.getString(R.string.mode_stop_first));
            Deployer.syncSelections(activity, wantVpn);
            VpnCore.setMode(activity, wantVpn);
            // The address the other mode last wrote; each mode rewrites it when it starts.
            //noinspection ResultOfMethodCallIgnored
            new java.io.File(activity.getFilesDir(), "panel.json").delete();
            return Deployer.currentStatus(activity);
        }, status -> {
            Ui.setEnabled(runMode, true);
            bindDeploy(status);
            activity.refreshEndpoint(null);
            loadCore();
            activity.toast(activity.getString(R.string.mode_switched, activity.getString(
                    wantVpn ? R.string.mode_vpn : R.string.mode_root)));
        }, e -> {
            Ui.setEnabled(runMode, true);
            bindingDeploy = true;
            runMode.select(vpn ? "vpn" : "root");
            bindingDeploy = false;
            activity.toast(MainActivity.message(e));
        });
    }

    private void bindDeploy(Deployer.Status status) {
        vpn = status.vpn;
        bindingDeploy = true;
        runMode.select(vpn ? "vpn" : "root");
        bindingDeploy = false;
        runModeHint.setText(vpn ? R.string.mode_vpn_hint : R.string.mode_root_hint);
        bootSwitch.setVisibility(vpn ? View.GONE : View.VISIBLE);
        appsCard.setVisibility(vpn ? View.VISIBLE : View.GONE);
        if (vpn) {
            bindVpnDeploy(status);
            return;
        }
        List<Deployer.PayloadFile> payload = Deployer.payload(activity);
        MainActivity a = activity;
        StringBuilder text = new StringBuilder();
        if (!status.root) {
            text.append(a.getString(R.string.deploy_no_root));
        } else {
            text.append(a.getString(R.string.deploy_dir, Deployer.DIR)).append('\n');
            text.append(a.getString(R.string.deploy_daemon, fileState(status, payload, "mihomod")))
                    .append('\n');
            text.append(a.getString(R.string.deploy_kernel,
                    fileState(status, payload, "work-dir/mihomo")));
            if (!status.kernelVersion.isEmpty())
                text.append(a.getString(R.string.deploy_kernel_version,
                        Deployer.shortKernelVersion(status.kernelVersion)));
            text.append('\n');
            text.append(a.getString(R.string.deploy_profile, a.getString(status.profile
                    ? R.string.deploy_profile_ready : R.string.deploy_profile_missing))).append('\n');
            text.append(a.getString(R.string.deploy_service, a.getString(status.daemonRunning
                    ? R.string.deploy_running : R.string.deploy_stopped)));
        }
        if (payload.isEmpty()) text.append('\n').append(a.getString(R.string.deploy_no_payload));
        deployState.setText(text);
        deployCurrent = status.root && status.profile && isCurrent(status, payload);
        if (deployCurrent) {
            String version = status.kernelVersion.isEmpty() ? ""
                    : " · " + Deployer.shortKernelVersion(status.kernelVersion);
            deploySummary.set(R.drawable.ic_check_circle, R.color.app_good,
                    a.getString(R.string.deploy_current, version));
        } else {
            deploySummary.set(status.root ? R.drawable.ic_warning : R.drawable.ic_error,
                    status.root ? R.color.app_warn : R.color.app_error,
                    a.getString(status.root ? R.string.deploy_needed : R.string.status_no_root));
        }
        bindDeployDetails();
        bindingDeploy = true;
        bootSwitch.setChecked(status.bootScript);
        bindingDeploy = false;
        Ui.setEnabled(installButton, !deploying && !payload.isEmpty());
        Ui.setEnabled(bootSwitch, !deploying && status.root && status.daemonInstalled());
    }

    private void bindVpnDeploy(Deployer.Status status) {
        String version = status.kernelVersion.isEmpty() ? ""
                : " · " + Deployer.shortKernelVersion(status.kernelVersion);
        int icon = !status.kernelBundled ? R.drawable.ic_error
                : status.profile ? R.drawable.ic_check_circle : R.drawable.ic_warning;
        int color = !status.kernelBundled ? R.color.app_error
                : status.profile ? R.color.app_good : R.color.app_warn;
        deploySummary.set(icon, color, !status.kernelBundled ? activity.getString(R.string.vpn_no_kernel)
                : activity.getString(R.string.deploy_vpn_summary, activity.getString(status.profile
                        ? R.string.deploy_profile_ready : R.string.deploy_profile_missing), version));
        bindDeployDetails();
    }

    /** Every bundled file is on the device, and the replaceable ones match the bundled copy. */
    private static boolean isCurrent(Deployer.Status status, List<Deployer.PayloadFile> payload) {
        if (payload.isEmpty()) return false;
        for (Deployer.PayloadFile file : payload) {
            String installed = status.installed.getOrDefault(file.target, "");
            if (installed.isEmpty() || (file.overwrite && !installed.equals(file.sha256)))
                return false;
        }
        return true;
    }

    private void bindDeployDetails() {
        // VPN mode has nothing to install: the kernel is part of the APK.
        boolean open = !vpn && (deployOpen || !deployCurrent);
        deployDetails.setVisibility(open ? View.VISIBLE : View.GONE);
        deployExpand.setVisibility(vpn ? View.GONE : View.VISIBLE);
        deployExpand.setRotation(open ? 180 : 0);
    }

    private String fileState(Deployer.Status status, List<Deployer.PayloadFile> payload,
            String target) {
        String installed = status.installed.getOrDefault(target, "");
        if (installed.isEmpty()) return activity.getString(R.string.deploy_file_missing);
        for (Deployer.PayloadFile file : payload) {
            if (file.target.equals(target))
                return activity.getString(installed.equals(file.sha256)
                        ? R.string.deploy_file_same : R.string.deploy_file_different);
        }
        return activity.getString(R.string.deploy_file_installed);
    }

    private void log(String line) { Ui.appendLog(activity, deployLog, line); }

    private void setDeploying(boolean value) {
        deploying = value;
        Ui.setEnabled(installButton, !value);
    }

    private void install() {
        if (deploying) return;
        setDeploying(true);
        deployLog.setText("");
        log(activity.getString(R.string.deploy_checking_root));
        activity.async(() -> {
            Deployer.Status status = Deployer.status(activity);
            if (!status.root)
                throw new java.io.IOException(activity.getString(R.string.status_no_root));
            Deployer.install(activity, status, this::log);
            return Deployer.status(activity);
        }, status -> {
            setDeploying(false);
            bindDeploy(status);
            if (!status.profile) activity.toast(activity.getString(R.string.deploy_done_need_profile));
            else if (!status.daemonRunning)
                activity.toast(activity.getString(R.string.deploy_done_start));
        }, e -> {
            setDeploying(false);
            log(activity.getString(R.string.failed, MainActivity.message(e)));
            refreshDeploy();
        });
    }

    private void setBoot(boolean enabled) {
        activity.async(() -> {
            Deployer.setBootScript(enabled);
            return true;
        }, ok -> activity.toast(activity.getString(enabled ? R.string.deploy_boot_on
                : R.string.deploy_boot_off)), e -> {
            activity.toast(activity.getString(R.string.deploy_setting_failed, MainActivity.message(e)));
            refreshDeploy();
        });
    }

    // ----- Core configuration -------------------------------------------------------------

    // ----- Per-app proxy (VPN mode) -------------------------------------------------------

    private View buildApps() {
        MainActivity a = activity;
        appsCard = Ui.card(a);
        appsCard.addView(Ui.cardTitle(a, R.drawable.ic_apps, a.getString(R.string.apps_title)));
        appsMode = new Ui.Segmented(a).options(
                new String[]{VpnCore.APPS_ALL, VpnCore.APPS_ALLOW, VpnCore.APPS_BYPASS},
                new String[]{a.getString(R.string.apps_all), a.getString(R.string.apps_allow),
                        a.getString(R.string.apps_bypass)})
                .listener(value -> saveApps(value, VpnCore.apps(activity)));
        appsCard.addView(appsMode, Ui.matchWidth());
        LinearLayout row = Ui.horizontal(a);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        appsSummary = Ui.text(a, "", 13, R.color.app_on_surface_variant);
        row.addView(appsSummary, Ui.weight(1));
        appsChoose = Ui.button(a, a.getString(R.string.apps_choose), false);
        appsChoose.setOnClickListener(v -> {
            if (appsBusy || appsPicking) return;
            appsPicking = true;
            AppPicker.show(activity, VpnCore.apps(activity),
                    apps -> saveApps(VpnCore.appMode(activity), apps), () -> appsPicking = false);
        });
        row.addView(appsChoose, Ui.wrap());
        appsCard.addView(row, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        TextView hint = Ui.text(a, a.getString(R.string.apps_hint), 12, R.color.app_on_surface_variant);
        hint.setPadding(0, Ui.dp(a, 6), 0, 0);
        appsCard.addView(hint);
        appsCard.setVisibility(vpn ? View.VISIBLE : View.GONE);
        bindApps();
        return appsCard;
    }

    private void bindApps() {
        String mode = VpnCore.appMode(activity);
        appsMode.select(mode);
        appsSummary.setText(activity.getString(R.string.apps_selected, VpnCore.apps(activity).size()));
        Ui.setEnabled(appsMode, !appsBusy);
        Ui.setEnabled(appsChoose, !appsBusy);
    }

    /** Saves the choice; a running VPN rebuilds its interface, since Android applies it there. */
    private void saveApps(String mode, java.util.Set<String> apps) {
        if (appsBusy) return;
        String previous = VpnCore.appMode(activity);
        if (mode.equals(previous) && apps.equals(VpnCore.apps(activity))) {
            bindApps();
            return;
        }
        appsBusy = true;
        bindApps();
        activity.async(() -> {
            VpnCore.setApps(activity, mode, apps);
            boolean matters = !mode.equals(VpnCore.APPS_ALL) || !previous.equals(VpnCore.APPS_ALL);
            if (!matters || !VpnCore.vpnMode(activity) || !VpnCore.running()) return false;
            VpnCoreService.restart(activity);
            return true;
        }, reconnecting -> {
            appsBusy = false;
            bindApps();
            activity.toast(activity.getString(reconnecting ? R.string.apps_reconnecting : R.string.apps_saved));
        }, error -> {
            appsBusy = false;
            bindApps();
            activity.toast(activity.getString(R.string.core_change_failed, MainActivity.message(error)));
        });
    }

    private View buildCore() {
        MainActivity a = activity;
        coreCard = Ui.card(a);
        coreCard.addView(Ui.cardTitle(a, R.drawable.ic_memory, a.getString(R.string.core_title)));
        coreState = Ui.text(a, "", 13, R.color.app_error);
        coreState.setVisibility(View.GONE);
        coreCard.addView(coreState);
        coreCard.addView(Ui.label(a, a.getString(R.string.core_ports)));
        LinearLayout row = null;
        for (int i = 0; i < PORTS.length; i++) {
            if (i % 3 == 0) {
                row = Ui.horizontal(a);
                coreCard.addView(row, Ui.margins(Ui.matchWidth(), a, 0, i == 0 ? 0 : 8, 0, 0));
            }
            LinearLayout field = Ui.vertical(a);
            field.addView(Ui.text(a, PORTS[i][1], 11, R.color.app_on_surface_variant));
            EditText input = Ui.input(a, "—", true);
            input.setImeOptions(EditorInfo.IME_ACTION_DONE);
            final String key = PORTS[i][0];
            input.setOnEditorActionListener((v, actionId, event) -> {
                applyPort(key, input);
                return false;
            });
            input.setOnFocusChangeListener((v, focused) -> {
                if (!focused) applyPort(key, input);
            });
            field.addView(input, Ui.matchWidth());
            portInputs[i] = input;
            LinearLayout.LayoutParams params = Ui.weight(1);
            if (i % 3 != 0) params.leftMargin = Ui.dp(a, 8);
            row.addView(field, params);
        }
        if (PORTS.length % 3 != 0) row.addView(new View(a), Ui.weight(3 - PORTS.length % 3));
        allowLan = coreSwitch(a.getString(R.string.core_allow_lan), "allow-lan");
        ipv6 = coreSwitch("IPv6", "ipv6");
        sniffing = coreSwitch(a.getString(R.string.core_sniffing), "sniffing");
        coreCard.addView(Ui.label(a, a.getString(R.string.core_log_level)));
        logLevel = new Ui.Segmented(a).options(
                new String[]{"debug", "info", "warning", "error", "silent"},
                new String[]{"Debug", "Info", "Warn", "Error", "Silent"})
                .listener(value -> patch(jsonOf("log-level", value)));
        coreCard.addView(logLevel, Ui.matchWidth());
        coreCard.addView(Ui.label(a, "TUN"));
        tunSwitch = Ui.switchRow(a, a.getString(R.string.core_tun_enable));
        tunSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (!bindingCore) patch("{\"tun\":{\"enable\":" + checked + "}}");
        });
        coreCard.addView(tunSwitch, Ui.matchWidth());
        coreCard.addView(Ui.label(a, a.getString(R.string.core_tun_stack)));
        tunStack = new Ui.Segmented(a).options(new String[]{"system", "gvisor", "mixed"},
                new String[]{"System", "gVisor", "Mixed"})
                .listener(value -> {
                    if (bindingCore) return;
                    if (VpnCore.vpnMode(activity)) {
                        Ui.setEnabled(tunStack, false);
                        ProfileOptions.change(activity, "vpn-stack", value, this::loadCore);
                    }
                    else patch("{\"tun\":{\"stack\":\"" + value + "\"}}");
                });
        if (VpnCore.vpnMode(activity)) tunStack.select(VpnCore.vpnStack(activity));
        coreCard.addView(tunStack, Ui.matchWidth());
        tunVpnNote = Ui.text(a, a.getString(R.string.core_tun_vpn), 12, R.color.app_on_surface_variant);
        tunVpnNote.setPadding(0, Ui.dp(a, 4), 0, 0);
        tunVpnNote.setVisibility(View.GONE);
        coreCard.addView(tunVpnNote);
        return coreCard;
    }

    private Switch coreSwitch(String label, String key) {
        Switch view = Ui.switchRow(activity, label);
        view.setOnCheckedChangeListener((v, checked) -> {
            if (!bindingCore) patch(jsonOf(key, checked));
        });
        coreCard.addView(view, Ui.margins(Ui.matchWidth(), activity, 0, 4, 0, 0));
        return view;
    }

    private static String jsonOf(String key, Object value) {
        try {
            return new JSONObject().put(key, value).toString();
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void applyPort(String key, EditText input) {
        if (bindingCore || input.getTag() == null) return;
        String text = input.getText().toString().trim();
        if (text.equals(input.getTag())) return;
        int port;
        try {
            port = text.isEmpty() ? 0 : Integer.parseInt(text);
        } catch (NumberFormatException e) {
            port = -1;
        }
        if (port < 0 || port > 65535) {
            activity.toast(activity.getString(R.string.core_port_range));
            input.setText((String) input.getTag());
            return;
        }
        input.setTag(String.valueOf(port));
        patch(jsonOf(key, port));
    }

    private void patch(String body) {
        Controller api = activity.api();
        activity.async(() -> api.send("PATCH", "/configs", body), r -> loadCore(), e -> {
            activity.toast(activity.getString(R.string.core_change_failed, MainActivity.message(e)));
            loadCore();
        });
    }

    private void loadCore() {
        Controller api = activity.api();
        activity.async(() -> api.json("/configs"), this::bindCore, e -> {
            coreState.setText(activity.getString(R.string.core_read_failed, MainActivity.message(e)));
            coreState.setVisibility(View.VISIBLE);
            setCoreEnabled(false);
        });
    }

    private void bindCore(JSONObject config) {
        bindingCore = true;
        coreState.setVisibility(View.GONE);
        setCoreEnabled(true);
        for (int i = 0; i < PORTS.length; i++) {
            EditText input = portInputs[i];
            if (input.hasFocus()) continue;
            String value = String.valueOf(config.optInt(PORTS[i][0], 0));
            input.setTag(value);
            input.setText(value);
        }
        allowLan.setChecked(config.optBoolean("allow-lan"));
        ipv6.setChecked(config.optBoolean("ipv6"));
        sniffing.setChecked(config.optBoolean("sniffing"));
        logLevel.select(config.optString("log-level", "info").toLowerCase(Locale.ROOT));
        JSONObject tun = config.optJSONObject("tun");
        tunSwitch.setChecked(tun != null && tun.optBoolean("enable"));
        tunStack.select(VpnCore.vpnMode(activity) ? VpnCore.vpnStack(activity)
                : tun == null ? "" : tun.optString("stack").toLowerCase(Locale.ROOT));
        bindingCore = false;
        // Changing the TUN in VPN mode closes the descriptor the kernel cannot get back. The
        // kernel also cannot replace itself, since it runs from the read-only APK libraries.
        boolean vpnMode = VpnCore.vpnMode(activity);
        Ui.setEnabled(tunSwitch, !vpnMode);
        Ui.setEnabled(tunStack, !ProfileOptions.busy());
        tunVpnNote.setVisibility(vpnMode ? View.VISIBLE : View.GONE);
        Ui.setEnabled(upgradeRelease, !vpnMode);
        Ui.setEnabled(upgradeAlpha, !vpnMode);
    }

    private void setCoreEnabled(boolean enabled) {
        for (EditText input : portInputs) Ui.setEnabled(input, enabled);
        Ui.setEnabled(allowLan, enabled);
        Ui.setEnabled(ipv6, enabled);
        Ui.setEnabled(sniffing, enabled);
        Ui.setEnabled(logLevel, enabled);
        Ui.setEnabled(tunSwitch, enabled);
        Ui.setEnabled(tunStack, !ProfileOptions.busy() && (enabled || VpnCore.vpnMode(activity)));
    }

    // ----- GEO data sources ----------------------------------------------------------------

    private View buildGeo() {
        MainActivity a = activity;
        LinearLayout card = Ui.card(a);
        card.addView(Ui.cardTitle(a, R.drawable.ic_cloud_download, a.getString(R.string.geo_title)));
        geoChoices = Ui.vertical(a);
        card.addView(geoChoices, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        geoCustom = Ui.vertical(a);
        String[] labels = {"GeoIP", "GeoSite", "MMDB", "ASN"};
        JSONObject current = VpnCore.geoX(a);
        for (int i = 0; i < GEO_KEYS.length; i++) {
            geoCustom.addView(Ui.text(a, labels[i], 11, R.color.app_on_surface_variant),
                    Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 2));
            EditText input = Ui.input(a, a.getString(R.string.geo_keep), false);
            input.setText(current.optString(GEO_KEYS[i], ""));
            geoInputs[i] = input;
            geoCustom.addView(input, Ui.matchWidth());
        }
        geoSave = Ui.button(a, a.getString(R.string.geo_save), true);
        geoSave.setOnClickListener(v -> saveCustomGeo());
        geoCustom.addView(geoSave, Ui.margins(Ui.matchWidth(), a, 0, 10, 0, 0));
        card.addView(geoCustom, Ui.matchWidth());
        TextView hint = Ui.text(a, a.getString(R.string.geo_hint), 12, R.color.app_on_surface_variant);
        hint.setPadding(0, Ui.dp(a, 8), 0, 0);
        card.addView(hint);
        TextView update = action(R.string.actions_geo, "POST", "/upgrade/geo",
                "{\"path\":\"\",\"payload\":\"\"}", null);
        card.addView(update, Ui.margins(Ui.matchWidth(), a, 0, 10, 0, 0));
        bindGeo();
        return card;
    }

    private void bindGeo() { bindGeo(VpnCore.geoProvider(activity)); }

    /** Shows {@code selected} ticked; "custom" also opens the URL fields. */
    private void bindGeo(String selected) {
        MainActivity a = activity;
        String[] values = {"profile", GEO_PRESETS[0], GEO_PRESETS[1], GEO_PRESETS[2], "custom"};
        String[] labels = {a.getString(R.string.geo_profile), a.getString(R.string.geo_metacubex),
                a.getString(R.string.geo_jsdelivr), a.getString(R.string.geo_loyalsoldier),
                a.getString(R.string.geo_custom)};
        if (!java.util.Arrays.asList(values).contains(selected)) selected = "custom";
        geoChoices.removeAllViews();
        geoChoices.addView(Ui.choices(a, values, labels, selected, value -> {
            if (ProfileOptions.busy()) return;
            if (!value.equals("custom")) {
                applyGeo(value, value.equals("profile") ? null : presetUrls(value));
                return;
            }
            // Start from the URLs in effect, so a mirror only needs its host changed.
            JSONObject current = VpnCore.geoX(a);
            for (int i = 0; i < GEO_KEYS.length; i++)
                geoInputs[i].setText(current.optString(GEO_KEYS[i], ""));
            bindGeo("custom");
        }), Ui.matchWidth());
        geoCustom.setVisibility(selected.equals("custom") ? View.VISIBLE : View.GONE);
        Ui.setEnabled(geoSave, !ProfileOptions.busy());
    }

    private static JSONObject presetUrls(String preset) {
        String[] urls = GEO_URLS[java.util.Arrays.asList(GEO_PRESETS).indexOf(preset)];
        JSONObject result = new JSONObject();
        try {
            for (int i = 0; i < GEO_KEYS.length; i++)
                if (urls[i] != null) result.put(GEO_KEYS[i], urls[i]);
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
        return result;
    }

    private void saveCustomGeo() {
        JSONObject urls = new JSONObject();
        for (int i = 0; i < GEO_KEYS.length; i++) {
            String value = geoInputs[i].getText().toString().trim();
            if (value.isEmpty()) continue;
            android.net.Uri uri = android.net.Uri.parse(value);
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getHost().isEmpty()) {
                geoInputs[i].setError(activity.getString(R.string.geo_invalid));
                geoInputs[i].requestFocus();
                return;
            }
            try {
                urls.put(GEO_KEYS[i], value);
            } catch (org.json.JSONException e) {
                throw new IllegalStateException(e);
            }
        }
        applyGeo(urls.length() == 0 ? "profile" : "custom", urls.length() == 0 ? null : urls);
    }

    private void applyGeo(String provider, JSONObject urls) {
        java.util.Map<String, Object> values = new java.util.HashMap<>();
        values.put("geo-provider", provider);
        values.put("geox-url", urls);
        Ui.setEnabled(geoSave, false);
        ProfileOptions.change(activity, values, this::bindGeo);
    }

    // ----- One-shot core actions ----------------------------------------------------------

    private View buildActions() {
        MainActivity a = activity;
        LinearLayout card = Ui.card(a);
        card.addView(Ui.cardTitle(a, R.drawable.ic_bolt, a.getString(R.string.actions_title)));
        String empty = "{\"path\":\"\",\"payload\":\"\"}";
        String upgrade = a.getString(R.string.actions_upgrade_confirm);
        TextView reload = action(R.string.actions_reload, "PUT", "/configs?force=true", empty, null);
        TextView geo = action(R.string.actions_geo, "POST", "/upgrade/geo", empty, null);
        TextView dns = action(R.string.actions_dns, "POST", "/cache/dns/flush", null, null);
        TextView fakeip = action(R.string.actions_fakeip, "POST", "/cache/fakeip/flush", null, null);
        TextView restart = action(R.string.actions_restart, "POST", "/restart", empty,
                a.getString(R.string.actions_restart_confirm));
        TextView release = action(R.string.actions_upgrade_release, "POST",
                "/upgrade?channel=release", empty, upgrade);
        TextView alpha = action(R.string.actions_upgrade_alpha, "POST", "/upgrade?channel=alpha",
                empty, upgrade);
        upgradeRelease = release;
        upgradeAlpha = alpha;
        card.addView(Ui.buttonRow(a, reload, geo), Ui.margins(Ui.matchWidth(), a, 0, 10, 0, 0));
        card.addView(Ui.buttonRow(a, dns, fakeip), Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        card.addView(restart, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        card.addView(Ui.buttonRow(a, release, alpha), Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        return card;
    }

    private TextView action(int labelRes, String method, String path, String body,
            String confirm) {
        String label = activity.getString(labelRes);
        TextView button = Ui.button(activity, label, false);
        button.setTextSize(13);
        button.setOnClickListener(v -> {
            if (confirm == null) {
                runAction(button, label, method, path, body);
                return;
            }
            new AlertDialog.Builder(activity).setTitle(label).setMessage(confirm)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.proceed,
                            (d, w) -> runAction(button, label, method, path, body))
                    .show();
        });
        return button;
    }

    private void runAction(TextView button, String label, String method, String path,
            String body) {
        Controller api = activity.api();
        Ui.setEnabled(button, false);
        activity.async(() -> {
            if (method.equals("PUT") && path.startsWith("/configs")) {
                boolean toVpn = VpnCore.vpnMode(activity);
                VpnCore.writeRuntime(activity, toVpn);
                if (toVpn) {
                    VpnCoreService.restart(activity);
                    return true;
                }
                api.send("PUT", path, new JSONObject().put("path", VpnCore.rootRuntime(activity)
                        .getAbsolutePath()).put("payload", "").toString());
                return true;
            }
            Controller.Result result = api.call(method, path, body, 120000);
            if (!result.ok()) throw new java.io.IOException(result.error());
            return true;
        }, ok -> {
            Ui.setEnabled(button, true);
            activity.toast(activity.getString(R.string.actions_done, label));
            if (path.startsWith("/configs") || path.startsWith("/restart") || path.startsWith("/upgrade"))
                activity.refreshEndpoint(activity::coreChanged);
            loadCore();
        }, e -> {
            Ui.setEnabled(button, true);
            activity.toast(activity.getString(R.string.actions_failed, label, MainActivity.message(e)));
        });
    }

    // ----- Proxy display -----------------------------------------------------------------

    private View buildProxyDisplay() {
        MainActivity a = activity;
        SharedPreferences prefs = Prefs.get(a);
        LinearLayout card = Ui.card(a);
        card.addView(Ui.cardTitle(a, R.drawable.ic_visibility, a.getString(R.string.proxy_display_title)));
        card.addView(Ui.label(a, a.getString(R.string.proxy_display_layout)));
        Ui.Segmented layout = new Ui.Segmented(a).options(new String[]{"auto", "list", "grid"},
                new String[]{a.getString(R.string.proxy_display_auto),
                        a.getString(R.string.proxy_display_list),
                        a.getString(R.string.proxy_display_grid)}).listener(value ->
                prefs.edit().putString(Prefs.PROXY_LAYOUT, value).apply());
        layout.select(prefs.getString(Prefs.PROXY_LAYOUT, "auto"));
        card.addView(layout, Ui.matchWidth());
        Switch foldGroups = Ui.switchRow(a, a.getString(R.string.proxy_display_fold_groups));
        foldGroups.setChecked(prefs.getBoolean(Prefs.FOLD_GROUPS, true));
        foldGroups.setOnCheckedChangeListener((v, checked) ->
                prefs.edit().putBoolean(Prefs.FOLD_GROUPS, checked).apply());
        card.addView(foldGroups, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        card.addView(Ui.text(a, a.getString(R.string.proxy_display_fold_groups_hint),
                12, R.color.app_on_surface_variant));
        Switch foldRelays = Ui.switchRow(a, a.getString(R.string.proxy_display_fold_relays));
        foldRelays.setChecked(prefs.getBoolean(Prefs.FOLD_RELAYS, true));
        foldRelays.setOnCheckedChangeListener((v, checked) ->
                prefs.edit().putBoolean(Prefs.FOLD_RELAYS, checked).apply());
        card.addView(foldRelays, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        card.addView(Ui.text(a, a.getString(R.string.proxy_display_fold_relays_hint),
                12, R.color.app_on_surface_variant));
        Switch directLanding = Ui.switchRow(a, a.getString(R.string.testing_direct_landing));
        directLanding.setChecked(prefs.getBoolean(Prefs.ALLOW_DIRECT_LANDING, false));
        directLanding.setOnCheckedChangeListener((v, checked) ->
                prefs.edit().putBoolean(Prefs.ALLOW_DIRECT_LANDING, checked).apply());
        card.addView(directLanding, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        return card;
    }

    // ----- Latency test and switching -----------------------------------------------------

    private View buildTesting() {
        MainActivity a = activity;
        SharedPreferences prefs = Prefs.get(a);
        LinearLayout card = Ui.card(a);
        card.addView(Ui.cardTitle(a, R.drawable.ic_latency_test, a.getString(R.string.testing_title)));
        card.addView(Ui.label(a, a.getString(R.string.testing_url)));
        EditText url = Ui.input(a, Prefs.DEFAULT_TEST_URL, false);
        url.setText(prefs.getString(Prefs.TEST_URL, Prefs.DEFAULT_TEST_URL));
        url.setImeOptions(EditorInfo.IME_ACTION_DONE);
        url.setOnFocusChangeListener((v, focused) -> {
            if (focused) return;
            String value = url.getText().toString().trim();
            prefs.edit().putString(Prefs.TEST_URL,
                    value.isEmpty() ? Prefs.DEFAULT_TEST_URL : value).apply();
        });
        url.setOnEditorActionListener((v, id, e) -> {
            url.clearFocus();
            return false;
        });
        card.addView(url, Ui.matchWidth());
        card.addView(Ui.label(a, a.getString(R.string.testing_timeout)));
        Ui.Segmented timeout = new Ui.Segmented(a).options(new String[]{"2000", "5000", "10000"},
                new String[]{a.getString(R.string.testing_seconds, 2), a.getString(R.string.testing_seconds, 5),
                        a.getString(R.string.testing_seconds, 10)}).listener(value ->
                prefs.edit().putInt(Prefs.TEST_TIMEOUT, Integer.parseInt(value)).apply());
        timeout.select(String.valueOf(prefs.getInt(Prefs.TEST_TIMEOUT, 5000)));
        card.addView(timeout, Ui.matchWidth());
        Switch autoClose = Ui.switchRow(a, a.getString(R.string.testing_auto_close));
        autoClose.setChecked(prefs.getBoolean(Prefs.AUTO_CLOSE, true));
        autoClose.setOnCheckedChangeListener((v, checked) ->
                prefs.edit().putBoolean(Prefs.AUTO_CLOSE, checked).apply());
        card.addView(autoClose, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        return card;
    }

    // ----- Controller address -------------------------------------------------------------

    private View buildEndpoint() {
        MainActivity a = activity;
        SharedPreferences prefs = Prefs.get(a);
        LinearLayout card = Ui.card(a);
        card.addView(Ui.cardTitle(a, R.drawable.ic_link, a.getString(R.string.endpoint_title)));
        endpointText = Ui.text(a, "", 13, R.color.app_on_surface_variant);
        endpointText.setPadding(0, Ui.dp(a, 6), 0, 0);
        card.addView(endpointText);
        manualSwitch = Ui.switchRow(a, a.getString(R.string.endpoint_manual));
        manualSwitch.setChecked(prefs.getBoolean(Prefs.API_MANUAL, false));
        card.addView(manualSwitch, Ui.margins(Ui.matchWidth(), a, 0, 4, 0, 0));
        hostInput = Ui.input(a, a.getString(R.string.endpoint_host), false);
        portInput = Ui.input(a, a.getString(R.string.endpoint_port), true);
        secretInput = Ui.input(a, "secret", false);
        secretInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        hostInput.setText(prefs.getString(Prefs.API_HOST, "127.0.0.1"));
        portInput.setText(String.valueOf(prefs.getInt(Prefs.API_PORT, 9090)));
        secretInput.setText(prefs.getString(Prefs.API_SECRET, ""));
        LinearLayout address = Ui.horizontal(a);
        address.addView(hostInput, Ui.weight(2));
        address.addView(portInput, Ui.margins(Ui.weight(1), a, 8, 0, 0, 0));
        card.addView(address, Ui.margins(Ui.matchWidth(), a, 0, 4, 0, 0));
        card.addView(secretInput, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        TextView save = Ui.button(a, a.getString(R.string.endpoint_save), false);
        save.setOnClickListener(v -> saveEndpoint());
        TextView web = Ui.button(a, a.getString(R.string.endpoint_open_web), false);
        web.setOnClickListener(v -> activity.openWebPanel());
        card.addView(Ui.buttonRow(a, save, web), Ui.margins(Ui.matchWidth(), a, 0, 10, 0, 0));
        manualSwitch.setOnCheckedChangeListener((v, checked) -> bindManual(checked));
        bindManual(manualSwitch.isChecked());
        return card;
    }

    private void bindManual(boolean manual) {
        Ui.setEnabled(hostInput, manual);
        Ui.setEnabled(portInput, manual);
        Ui.setEnabled(secretInput, manual);
    }

    private void bindEndpoint() {
        Endpoint endpoint = activity.endpoint();
        endpointText.setText(activity.getString(R.string.endpoint_info, endpoint.host,
                endpoint.port, activity.getString(endpoint.source)));
    }

    private void saveEndpoint() {
        SharedPreferences.Editor editor = Prefs.get(activity).edit();
        boolean manual = manualSwitch.isChecked();
        editor.putBoolean(Prefs.API_MANUAL, manual);
        if (manual) {
            int port;
            try {
                port = Integer.parseInt(portInput.getText().toString().trim());
            } catch (NumberFormatException e) {
                port = -1;
            }
            String host = hostInput.getText().toString().trim();
            if (port < 1 || port > 65535 || host.isEmpty()) {
                activity.toast(activity.getString(R.string.endpoint_invalid));
                return;
            }
            editor.putString(Prefs.API_HOST, host).putInt(Prefs.API_PORT, port)
                    .putString(Prefs.API_SECRET, secretInput.getText().toString());
        }
        editor.apply();
        activity.refreshEndpoint(() -> {
            bindEndpoint();
            loadCore();
            activity.toast(activity.getString(R.string.endpoint_switched,
                    activity.endpoint().host, activity.endpoint().port));
        });
    }

    // ----- Appearance ---------------------------------------------------------------------

    private View buildAppearance() {
        MainActivity a = activity;
        LinearLayout card = Ui.card(a);
        card.addView(Ui.cardTitle(a, R.drawable.ic_palette, a.getString(R.string.appearance_title)));
        card.addView(Ui.label(a, a.getString(R.string.appearance_mode)));
        Ui.Segmented mode = new Ui.Segmented(a).options(Theme.MODES, new String[]{
                a.getString(R.string.appearance_mode_system), a.getString(R.string.appearance_mode_light),
                a.getString(R.string.appearance_mode_dark)}).listener(value -> {
            if (value.equals(Theme.mode(a))) return;
            Prefs.get(a).edit().putString(Prefs.THEME_MODE, value).apply();
            a.restyle();
        });
        mode.select(Theme.mode(a));
        card.addView(mode, Ui.matchWidth());

        String accent = Theme.accent(a);
        card.addView(Ui.label(a, a.getString(R.string.appearance_accent)));
        int presetsStart = Theme.dynamic() ? 2 : 1;
        String[] values = new String[Theme.ACCENTS.length + presetsStart];
        String[] names = new String[values.length];
        int[] colors = new int[values.length];
        values[0] = Theme.ACCENT_CALIBOX;
        names[0] = a.getString(R.string.appearance_accent_calibox);
        colors[0] = a.getColor(R.color.app_primary);
        if (Theme.dynamic()) {
            values[1] = Theme.ACCENT_SYSTEM;
            names[1] = a.getString(R.string.appearance_accent_wallpaper);
            colors[1] = a.getColor(R.color.wallpaper_primary);
        }
        int[] labels = {R.string.appearance_accent_blue, R.string.appearance_accent_teal,
                R.string.appearance_accent_green, R.string.appearance_accent_amber,
                R.string.appearance_accent_orange, R.string.appearance_accent_red,
                R.string.appearance_accent_pink, R.string.appearance_accent_purple};
        boolean night = Theme.night(a);
        for (int i = 0; i < Theme.ACCENTS.length; i++) {
            int index = i + presetsStart;
            values[index] = Theme.ACCENTS[i];
            names[index] = a.getString(labels[i]);
            colors[index] = Palette.of(Theme.SEEDS[i], night)[Palette.PRIMARY];
        }
        int perRow = 5;
        TextView chosenName = Ui.text(a, "", 12, R.color.app_on_surface_variant);
        for (int start = 0; start < values.length; start += perRow) {
            LinearLayout row = Ui.horizontal(a);
            for (int i = start; i < start + perRow; i++) {
                FrameLayout cell = new FrameLayout(a);
                if (i < values.length) {
                    cell.addView(swatch(values[i], names[i], colors[i], values[i].equals(accent)),
                            new FrameLayout.LayoutParams(Ui.dp(a, 44), Ui.dp(a, 44), Gravity.CENTER));
                    if (values[i].equals(accent)) chosenName.setText(names[i]);
                }
                row.addView(cell, new LinearLayout.LayoutParams(0, Ui.dp(a, 52), 1));
            }
            card.addView(row, Ui.matchWidth());
        }
        card.addView(chosenName, Ui.margins(Ui.matchWidth(), a, 0, 2, 0, 0));
        return card;
    }

    /** A round colour swatch with a tick on the selected colour. */
    private View swatch(String value, String name, int color, boolean chosen) {
        MainActivity a = activity;
        FrameLayout swatch = new FrameLayout(a);
        GradientDrawable fill = new GradientDrawable();
        fill.setShape(GradientDrawable.OVAL);
        fill.setColor(color);
        swatch.setBackground(fill);
        if (chosen) {
            // White or black, whichever reads on the swatch.
            int tick = Palette.tone(color) > 60 ? 0xFF000000 : 0xFFFFFFFF;
            ImageView check = new ImageView(a);
            check.setImageResource(R.drawable.ic_check);
            check.setImageTintList(android.content.res.ColorStateList.valueOf(tick));
            swatch.addView(check, new FrameLayout.LayoutParams(Ui.dp(a, 22), Ui.dp(a, 22), Gravity.CENTER));
        }
        swatch.setContentDescription(name);
        swatch.setSelected(chosen);
        swatch.setClickable(true);
        swatch.setFocusable(true);
        Ui.press(swatch);
        swatch.setOnClickListener(v -> {
            if (chosen) return;
            Prefs.get(a).edit().putString(Prefs.THEME_ACCENT, value).apply();
            a.restyle();
        });
        return swatch;
    }

    // ----- App language -------------------------------------------------------------------

    private View buildLanguage() {
        MainActivity a = activity;
        LinearLayout card = Ui.card(a);
        card.addView(Ui.cardTitle(a, R.drawable.ic_language, a.getString(R.string.language_title)));
        // Each language is named in itself, so it can be found whatever the current one is.
        String[] labels = {a.getString(R.string.language_system),
                a.getString(R.string.language_en), a.getString(R.string.language_zh)};
        card.addView(Ui.choices(a, Lang.TAGS, labels, Lang.current(a), tag -> Lang.set(a, tag)),
                Ui.margins(Ui.matchWidth(), a, 0, 10, 0, 0));
        return card;
    }
}
