package dev.mihomod.bridge.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.List;
import java.util.Locale;

import dev.mihomod.bridge.Lang;
import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;

/** Root deployment, profile import, core settings and app preferences. */
final class SettingsPage extends Page {
    private static final String[][] PORTS = {
            {"mixed-port", "Mixed"}, {"socks-port", "SOCKS5"}, {"port", "HTTP"},
            {"redir-port", "Redir"}, {"tproxy-port", "TProxy"}};

    private Ui.Segmented runMode;
    private TextView runModeHint;
    private boolean vpn;
    private TextView deploySummary;
    private ImageView deployExpand;
    private LinearLayout deployDetails;
    private boolean deployOpen;
    private boolean deployCurrent;
    private TextView deployState;
    private TextView installButton;
    private TextView importButton;
    private TextView subscribeButton;
    private TextView subscriptionLabel;
    private EditText subscriptionInput;
    private TextView subscriptionState;
    private Switch bootSwitch;
    private TextView deployLog;
    private boolean deploying;
    private boolean bindingDeploy;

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

    @Override View build() {
        MainActivity a = activity;
        LinearLayout column = Ui.vertical(a);
        column.addView(buildDeploy(), Ui.cardParams(a));
        column.addView(buildCore(), Ui.cardParams(a));
        column.addView(buildActions(), Ui.cardParams(a));
        column.addView(buildTesting(), Ui.cardParams(a));
        column.addView(buildEndpoint(), Ui.cardParams(a));
        column.addView(buildLanguage(), Ui.cardParams(a));
        return scroll(column);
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
        card.addView(Ui.title(a, a.getString(R.string.deploy_title)));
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
        deploySummary = Ui.text(a, a.getString(R.string.checking), 13, R.color.app_on_surface_variant);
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
        subscriptionLabel = Ui.label(a, "");
        card.addView(subscriptionLabel);
        subscriptionInput = Ui.input(a, "https://…", false);
        subscriptionInput.setText(Prefs.get(a).getString(Prefs.SUBSCRIPTION, ""));
        subscriptionInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        subscriptionInput.setOnEditorActionListener((v, action, event) -> {
            saveSubscription();
            return false;
        });
        subscriptionInput.setOnFocusChangeListener((v, focused) -> {
            if (!focused) saveSubscription();
        });
        card.addView(subscriptionInput, Ui.matchWidth());
        subscriptionState = Ui.text(a, "", 12, R.color.app_on_surface_variant);
        subscriptionState.setPadding(0, Ui.dp(a, 4), 0, 0);
        card.addView(subscriptionState);
        bindSubscription();
        importButton = Ui.button(a, a.getString(R.string.deploy_import_local), false);
        importButton.setOnClickListener(v -> pickProfile());
        subscribeButton = Ui.button(a, a.getString(R.string.deploy_update_subscription), false);
        subscribeButton.setOnClickListener(v -> updateSubscription());
        card.addView(Ui.buttonRow(a, importButton, subscribeButton),
                Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        bootSwitch = Ui.switchRow(a, a.getString(R.string.deploy_boot));
        bootSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (!bindingDeploy) setBoot(checked);
        });
        card.addView(bootSwitch, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        deployLog = Ui.mono(a, "", 11);
        deployLog.setTextColor(Ui.color(a, R.color.app_on_surface_variant));
        deployLog.setBackground(Ui.rounded(Ui.color(a, R.color.app_surface_variant), Ui.dp(a, 10)));
        int pad = Ui.dp(a, 10);
        deployLog.setPadding(pad, pad, pad, pad);
        deployLog.setTextIsSelectable(true);
        deployLog.setVisibility(View.GONE);
        card.addView(deployLog, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        return card;
    }

    private void refreshDeploy() {
        activity.async(() -> Deployer.currentStatus(activity), this::bindDeploy);
        if (vpn || !Prefs.get(activity).getString(Prefs.SUBSCRIPTION, "").isEmpty()) return;
        // Adopt the URL of a hand-written update.sh once, so it does not have to be typed again.
        activity.async(Deployer::legacySubscription, url -> {
            if (url.isEmpty() || subscriptionInput.getText().length() > 0) return;
            subscriptionInput.setText(url);
            saveSubscription();
        });
    }

    /** The other mode's service has to be stopped first: both would claim the same ports. */
    private void switchMode(boolean wantVpn) {
        if (wantVpn == vpn) return;
        Ui.setEnabled(runMode, false);
        activity.async(() -> {
            if (Deployer.currentStatus(activity).daemonRunning)
                throw new java.io.IOException(activity.getString(R.string.mode_stop_first));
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
        subscriptionLabel.setText(activity.getString(R.string.deploy_subscription_label,
                VpnCore.PROFILE_PATH));
        bootSwitch.setVisibility(vpn ? View.GONE : View.VISIBLE);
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
            deploySummary.setText(a.getString(R.string.deploy_current, version));
        } else {
            deploySummary.setText(status.root ? R.string.deploy_needed : R.string.status_no_root);
        }
        bindDeployDetails();
        bindingDeploy = true;
        bootSwitch.setChecked(status.bootScript);
        bindingDeploy = false;
        Ui.setEnabled(installButton, !deploying && !payload.isEmpty());
        // The profile is the app's own file now, so changing it needs no root.
        Ui.setEnabled(importButton, !deploying);
        Ui.setEnabled(subscribeButton, !deploying);
        Ui.setEnabled(bootSwitch, !deploying && status.root && status.daemonInstalled());
    }

    private void bindVpnDeploy(Deployer.Status status) {
        String version = status.kernelVersion.isEmpty() ? ""
                : " · " + Deployer.shortKernelVersion(status.kernelVersion);
        deploySummary.setText(!status.kernelBundled ? activity.getString(R.string.vpn_no_kernel)
                : activity.getString(R.string.deploy_vpn_summary, activity.getString(status.profile
                        ? R.string.deploy_profile_ready : R.string.deploy_profile_missing), version));
        bindDeployDetails();
        Ui.setEnabled(importButton, !deploying && status.kernelBundled);
        Ui.setEnabled(subscribeButton, !deploying && status.kernelBundled);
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

    private void log(String line) {
        activity.main.post(() -> {
            deployLog.setVisibility(View.VISIBLE);
            CharSequence old = deployLog.getText();
            deployLog.setText(old.length() == 0 ? line : old + "\n" + line);
        });
    }

    private void setDeploying(boolean value) {
        deploying = value;
        Ui.setEnabled(installButton, !value);
        Ui.setEnabled(importButton, !value);
        Ui.setEnabled(subscribeButton, !value);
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

    @SuppressWarnings("deprecation")
    private void pickProfile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try {
            activity.startActivityForResult(intent, MainActivity.REQUEST_PROFILE);
        } catch (android.content.ActivityNotFoundException e) {
            activity.toast(activity.getString(R.string.deploy_no_picker));
        }
    }

    void importProfile(Uri uri) {
        runProfileImport(activity.getString(R.string.deploy_importing, uri.getLastPathSegment()), () -> {
            InputStream input = activity.getContentResolver().openInputStream(uri);
            if (input == null)
                throw new java.io.IOException(activity.getString(R.string.deploy_read_failed));
            return input;
        });
    }

    private void saveSubscription() {
        String url = subscriptionInput.getText().toString().trim();
        SharedPreferences prefs = Prefs.get(activity);
        if (url.equals(prefs.getString(Prefs.SUBSCRIPTION, ""))) return;
        prefs.edit().putString(Prefs.SUBSCRIPTION, url).remove(Prefs.SUBSCRIPTION_UPDATED).apply();
        bindSubscription();
    }

    private void bindSubscription() {
        long updated = Prefs.get(activity).getLong(Prefs.SUBSCRIPTION_UPDATED, 0);
        subscriptionState.setText(updated > 0
                ? activity.getString(R.string.deploy_subscription_updated,
                        Ui.elapsed(activity, System.currentTimeMillis() - updated))
                : activity.getString(R.string.deploy_subscription_never));
    }

    /** Like update.sh (download into clash_profile.yaml), then reloads the running core. */
    private void updateSubscription() {
        saveSubscription();
        String url = subscriptionInput.getText().toString().trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            activity.toast(activity.getString(R.string.deploy_subscription_missing));
            return;
        }
        runProfileImport(activity.getString(R.string.deploy_downloading),
                () -> Deployer.download(url), () -> {
            Prefs.get(activity).edit()
                    .putLong(Prefs.SUBSCRIPTION_UPDATED, System.currentTimeMillis()).apply();
            bindSubscription();
        });
    }

    private void runProfileImport(String label, MainActivity.Work<InputStream> source) {
        runProfileImport(label, source, null);
    }

    private void runProfileImport(String label, MainActivity.Work<InputStream> source,
            Runnable done) {
        if (deploying) return;
        setDeploying(true);
        deployLog.setText("");
        log(label + "…");
        Controller api = activity.api();
        boolean toVpn = vpn;
        activity.async(() -> {
            String output;
            try (InputStream input = source.run()) {
                output = VpnCore.installProfile(activity, input, toVpn);
            }
            if (!output.isEmpty()) log(output);
            log(activity.getString(R.string.deploy_profile_written));
            Deployer.Status status = toVpn ? Deployer.vpnStatus(activity) : Deployer.status(activity);
            if (status.daemonRunning) {
                try {
                    api.send("PUT", "/configs?force=true", "{\"path\":\"\",\"payload\":\"\"}");
                    log(activity.getString(R.string.deploy_reloaded));
                } catch (Exception e) {
                    log(activity.getString(R.string.deploy_reload_failed, MainActivity.message(e)));
                }
            }
            return status;
        }, status -> {
            setDeploying(false);
            bindDeploy(status);
            activity.refreshEndpoint(null);
            if (done != null) done.run();
            activity.toast(activity.getString(R.string.deploy_profile_updated));
        }, e -> {
            setDeploying(false);
            log(activity.getString(R.string.failed, MainActivity.message(e)));
            refreshDeploy();
        });
    }

    // ----- Core configuration -------------------------------------------------------------

    private View buildCore() {
        MainActivity a = activity;
        coreCard = Ui.card(a);
        coreCard.addView(Ui.title(a, a.getString(R.string.core_title)));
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
                .listener(value -> patch("{\"tun\":{\"stack\":\"" + value + "\"}}"));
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
        tunStack.select(tun == null ? "" : tun.optString("stack").toLowerCase(Locale.ROOT));
        bindingCore = false;
        // Changing the TUN in VPN mode closes the descriptor the kernel cannot get back. The
        // kernel also cannot replace itself, since it runs from the read-only APK libraries.
        boolean vpnMode = VpnCore.vpnMode(activity);
        Ui.setEnabled(tunSwitch, !vpnMode);
        Ui.setEnabled(tunStack, !vpnMode);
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
        Ui.setEnabled(tunStack, enabled);
    }

    // ----- One-shot core actions ----------------------------------------------------------

    private View buildActions() {
        MainActivity a = activity;
        LinearLayout card = Ui.card(a);
        card.addView(Ui.title(a, a.getString(R.string.actions_title)));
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
            Controller.Result result = api.call(method, path, body, 120000);
            if (!result.ok()) throw new java.io.IOException(result.error());
            return true;
        }, ok -> {
            Ui.setEnabled(button, true);
            activity.toast(activity.getString(R.string.actions_done, label));
            loadCore();
        }, e -> {
            Ui.setEnabled(button, true);
            activity.toast(activity.getString(R.string.actions_failed, label, MainActivity.message(e)));
        });
    }

    // ----- Latency test and switching -----------------------------------------------------

    private View buildTesting() {
        MainActivity a = activity;
        SharedPreferences prefs = Prefs.get(a);
        LinearLayout card = Ui.card(a);
        card.addView(Ui.title(a, a.getString(R.string.testing_title)));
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
        Switch directLanding = Ui.switchRow(a, a.getString(R.string.testing_direct_landing));
        directLanding.setChecked(prefs.getBoolean(Prefs.ALLOW_DIRECT_LANDING, false));
        directLanding.setOnCheckedChangeListener((v, checked) ->
                prefs.edit().putBoolean(Prefs.ALLOW_DIRECT_LANDING, checked).apply());
        card.addView(directLanding, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        return card;
    }

    // ----- Controller address -------------------------------------------------------------

    private View buildEndpoint() {
        MainActivity a = activity;
        SharedPreferences prefs = Prefs.get(a);
        LinearLayout card = Ui.card(a);
        card.addView(Ui.title(a, a.getString(R.string.endpoint_title)));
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

    // ----- App language -------------------------------------------------------------------

    private View buildLanguage() {
        MainActivity a = activity;
        LinearLayout card = Ui.card(a);
        card.addView(Ui.title(a, a.getString(R.string.language_title)));
        String[] labels = {a.getString(R.string.language_system),
                a.getString(R.string.language_en), a.getString(R.string.language_zh)};
        Ui.Segmented language = new Ui.Segmented(a).options(Lang.TAGS, labels)
                .listener(tag -> Lang.set(a, tag));
        language.select(Lang.current(a));
        card.addView(language, Ui.margins(Ui.matchWidth(), a, 0, 10, 0, 0));
        return card;
    }
}
