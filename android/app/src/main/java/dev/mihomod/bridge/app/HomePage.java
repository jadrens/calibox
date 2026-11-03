package dev.mihomod.bridge.app;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.Closeable;
import java.io.IOException;

import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;
import dev.mihomod.bridge.VpnCoreService;

/** Service control, live traffic and the two switches people flip most: TUN and mode. */
final class HomePage extends Page {
    private View statusDot;
    private TextView statusText;
    private TextView statusDetail;
    private TextView startButton;
    private TextView stopButton;
    private TextView restartButton;
    private TextView setupButton;
    private TextView downRate;
    private TextView upRate;
    private TextView downTotal;
    private TextView upTotal;
    private TextView connections;
    private TextView memory;
    private TrafficChart chart;
    private Switch tunSwitch;
    private Ui.Segmented modes;
    private TextView coreText;
    private TextView coreError;

    private Closeable traffic;
    private Closeable memoryStream;
    private boolean binding;
    private boolean busy;
    // The kernel process can be up before its API listens; live traffic proves it is reachable.
    private boolean coreLoaded;
    private boolean coreLoading;
    private int statusGeneration;
    private Deployer.Status lastStatus;
    private final Runnable connectionPoll = this::pollConnections;

    HomePage(MainActivity activity) { super(activity); }

    @Override String title() { return activity.getString(R.string.nav_home); }

    @Override int icon() { return R.drawable.ic_nav_home; }

    @Override View build() {
        MainActivity a = activity;
        LinearLayout column = Ui.vertical(a);

        LinearLayout service = Ui.card(a);
        LinearLayout statusRow = Ui.horizontal(a);
        statusDot = new View(a);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(Ui.color(a, R.color.app_on_surface_variant));
        statusDot.setBackground(dot);
        int dotSize = Ui.dp(a, 10);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotParams.rightMargin = Ui.dp(a, 10);
        statusRow.addView(statusDot, dotParams);
        statusText = Ui.title(a, a.getString(R.string.home_checking));
        statusRow.addView(statusText, Ui.weight(1));
        service.addView(statusRow);
        statusDetail = Ui.text(a, "", 13, R.color.app_on_surface_variant);
        statusDetail.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 12));
        service.addView(statusDetail);
        startButton = Ui.button(a, a.getString(R.string.home_start), true);
        stopButton = Ui.button(a, a.getString(R.string.home_stop), false);
        restartButton = Ui.button(a, a.getString(R.string.home_restart), false);
        startButton.setOnClickListener(v -> serviceAction(0));
        stopButton.setOnClickListener(v -> serviceAction(1));
        restartButton.setOnClickListener(v -> serviceAction(2));
        service.addView(Ui.buttonRow(a, startButton, stopButton, restartButton));
        setupButton = Ui.button(a, a.getString(R.string.home_go_install), true);
        setupButton.setOnClickListener(v -> {
            if (lastStatus != null && !lastStatus.vpn && !lastStatus.root) refreshStatus();
            else activity.openSettings();
        });
        setupButton.setVisibility(View.GONE);
        service.addView(setupButton, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        column.addView(service, Ui.cardParams(a));

        LinearLayout trafficCard = Ui.card(a);
        LinearLayout rates = Ui.horizontal(a);
        downRate = rateText(R.color.app_download);
        upRate = rateText(R.color.app_upload);
        rates.addView(rateBlock(a.getString(R.string.home_download), downRate), Ui.weight(1));
        rates.addView(rateBlock(a.getString(R.string.home_upload), upRate), Ui.weight(1));
        trafficCard.addView(rates);
        chart = new TrafficChart(a);
        trafficCard.addView(chart, Ui.margins(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(a, 110)), a, 0, 12, 0, 12));
        LinearLayout stats = Ui.horizontal(a);
        downTotal = statText(stats, a.getString(R.string.home_total_down));
        upTotal = statText(stats, a.getString(R.string.home_total_up));
        connections = statText(stats, a.getString(R.string.home_connections));
        memory = statText(stats, a.getString(R.string.home_memory));
        trafficCard.addView(stats);
        column.addView(trafficCard, Ui.cardParams(a));

        LinearLayout control = Ui.card(a);
        control.addView(Ui.title(a, a.getString(R.string.home_proxy)));
        tunSwitch = Ui.switchRow(a, a.getString(R.string.home_tun_mode));
        tunSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (!binding) setTun(checked);
        });
        control.addView(tunSwitch, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        control.addView(Ui.label(a, a.getString(R.string.home_outbound_mode)));
        String[] defaultModes = {"rule", "global", "direct"};
        modes = new Ui.Segmented(a).options(defaultModes, modeLabels(defaultModes))
                .listener(this::setMode);
        control.addView(modes, Ui.matchWidth());
        column.addView(control, Ui.cardParams(a));

        LinearLayout core = Ui.card(a);
        core.addView(Ui.title(a, a.getString(R.string.home_core)));
        coreText = Ui.text(a, "", 13, R.color.app_on_surface_variant);
        coreText.setPadding(0, Ui.dp(a, 6), 0, 0);
        core.addView(coreText);
        coreError = Ui.text(a, "", 13, R.color.app_error);
        coreError.setVisibility(View.GONE);
        core.addView(coreError);
        column.addView(core, Ui.cardParams(a));
        return scroll(column);
    }

    /** Known modes get a translated label; anything else the core lists shows as is. */
    private String[] modeLabels(String[] values) {
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            switch (values[i].toLowerCase(java.util.Locale.ROOT)) {
                case "rule":
                    labels[i] = activity.getString(R.string.mode_rule);
                    break;
                case "global":
                    labels[i] = activity.getString(R.string.mode_global);
                    break;
                case "direct":
                    labels[i] = activity.getString(R.string.mode_direct);
                    break;
                default:
                    labels[i] = values[i];
            }
        }
        return labels;
    }

    private TextView rateText(int color) {
        TextView view = Ui.text(activity, "—", 24, color);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private View rateBlock(String name, TextView value) {
        LinearLayout block = Ui.vertical(activity);
        block.addView(Ui.text(activity, name, 12, R.color.app_on_surface_variant));
        block.addView(value);
        return block;
    }

    private TextView statText(LinearLayout row, String name) {
        LinearLayout block = Ui.vertical(activity);
        block.setGravity(Gravity.START);
        block.addView(Ui.text(activity, name, 11, R.color.app_on_surface_variant));
        TextView value = Ui.single(Ui.text(activity, "—", 14, R.color.app_on_surface));
        value.setTypeface(Typeface.DEFAULT_BOLD);
        block.addView(value);
        row.addView(block, Ui.weight(1));
        return value;
    }

    @Override void addActions(LinearLayout bar) {
        android.widget.ImageView web = Ui.iconButton(activity, R.drawable.ic_web,
                activity.getString(R.string.web_panel));
        web.setOnClickListener(v -> activity.openWebPanel());
        bar.addView(web);
        android.widget.ImageView refresh = Ui.iconButton(activity, R.drawable.ic_refresh,
                activity.getString(R.string.refresh));
        refresh.setOnClickListener(v -> {
            activity.refreshEndpoint(null);
            refreshStatus();
            loadCore();
        });
        bar.addView(refresh);
    }

    @Override void onShow() {
        refreshStatus();
        loadCore();
        startStreams();
        activity.main.post(connectionPoll);
    }

    @Override void onHide() {
        stopStreams();
        activity.main.removeCallbacks(connectionPoll);
    }

    @Override void onEndpointChanged() {
        if (!activity.isActive(this)) return;
        stopStreams();
        startStreams();
        loadCore();
    }

    private void startStreams() {
        Controller api = activity.api();
        chart.clear();
        traffic = api.stream("/traffic", 10000, line -> {
            try {
                JSONObject value = new JSONObject(line);
                activity.main.post(() -> showTraffic(value));
            } catch (Exception ignored) {
            }
        }, () -> activity.main.post(() -> {
            clearTraffic();
            activity.main.postDelayed(this::restartStreams, 3000);
        }));
        memoryStream = api.stream("/memory", 10000, line -> {
            try {
                long inuse = new JSONObject(line).optLong("inuse");
                if (inuse > 0) activity.main.post(() -> memory.setText(Ui.bytes(inuse)));
            } catch (Exception ignored) {
            }
        }, null);
    }

    private void clearTraffic() {
        coreLoaded = false;
        for (TextView view : new TextView[]{downRate, upRate, downTotal, upTotal, connections, memory})
            view.setText("—");
        chart.clear();
    }

    private void restartStreams() {
        if (!activity.isActive(this)) return;
        stopStreams();
        startStreams();
        loadCore();
    }

    private void stopStreams() {
        close(traffic);
        close(memoryStream);
        traffic = null;
        memoryStream = null;
    }

    private static void close(Closeable stream) {
        if (stream == null) return;
        try {
            stream.close();
        } catch (IOException ignored) {
        }
    }

    private void showTraffic(JSONObject value) {
        if (!activity.isActive(this)) return;
        long down = value.optLong("down");
        long up = value.optLong("up");
        downRate.setText(Ui.rate(down));
        upRate.setText(Ui.rate(up));
        if (value.has("downTotal")) downTotal.setText(Ui.bytes(value.optLong("downTotal")));
        if (value.has("upTotal")) upTotal.setText(Ui.bytes(value.optLong("upTotal")));
        chart.add(down, up);
        if (!coreLoaded && !coreLoading) loadCore();
    }

    private void pollConnections() {
        if (!activity.isActive(this)) return;
        Controller api = activity.api();
        activity.async(() -> {
            JSONArray list = api.json("/connections").optJSONArray("connections");
            return list == null ? 0 : list.length();
        }, count -> connections.setText(String.valueOf(count)), e -> connections.setText("—"));
        activity.main.postDelayed(connectionPoll, 3000);
    }

    private void loadCore() {
        Controller api = activity.api();
        Endpoint endpoint = activity.endpoint();
        coreLoading = true;
        activity.async(() -> new JSONObject[]{api.json("/configs"), api.json("/version")},
                values -> {
                    coreLoading = false;
                    coreLoaded = true;
                    JSONObject config = values[0];
                    JSONObject version = values[1];
                    bindConfig(config);
                    String core = version.optString("version",
                            activity.getString(R.string.home_unknown_version));
                    coreText.setText(activity.getString(R.string.home_core_info, core,
                            api.describe(), activity.getString(endpoint.source)));
                    coreError.setVisibility(View.GONE);
                    activity.setSubtitle(activity.getString(R.string.home_subtitle_connected, core));
                    Ui.setEnabled(tunSwitch, true);
                    Ui.setEnabled(modes, true);
                }, e -> {
                    coreLoading = false;
                    coreLoaded = false;
                    coreText.setText(activity.getString(R.string.home_controller_info,
                            api.describe(), activity.getString(endpoint.source)));
                    coreError.setText(MainActivity.message(e));
                    coreError.setVisibility(View.VISIBLE);
                    activity.setSubtitle(activity.getString(R.string.home_subtitle_disconnected));
                    Ui.setEnabled(tunSwitch, false);
                    Ui.setEnabled(modes, false);
                });
    }

    private void bindConfig(JSONObject config) {
        binding = true;
        JSONObject tun = config.optJSONObject("tun");
        tunSwitch.setChecked(tun != null && tun.optBoolean("enable"));
        JSONArray modeList = config.optJSONArray("mode-list");
        if (modeList != null && modeList.length() > 0) {
            String[] values = new String[modeList.length()];
            for (int i = 0; i < values.length; i++) values[i] = modeList.optString(i);
            modes.options(values, modeLabels(values));
        }
        modes.select(config.optString("mode", "rule").toLowerCase(java.util.Locale.ROOT));
        binding = false;
    }

    private void setTun(boolean enabled) {
        Controller api = activity.api();
        Ui.setEnabled(tunSwitch, false);
        activity.async(() -> api.send("PATCH", "/configs",
                "{\"tun\":{\"enable\":" + enabled + "}}"), r -> {
            Ui.setEnabled(tunSwitch, true);
            activity.toast(activity.getString(enabled ? R.string.home_tun_on : R.string.home_tun_off));
            loadCore();
        }, e -> {
            Ui.setEnabled(tunSwitch, true);
            activity.toast(activity.getString(R.string.home_tun_failed, MainActivity.message(e)));
            loadCore();
        });
    }

    private void setMode(String mode) {
        Controller api = activity.api();
        activity.async(() -> api.send("PATCH", "/configs",
                new JSONObject().put("mode", mode).toString()), r -> loadCore(), e -> {
                    activity.toast(activity.getString(R.string.home_mode_failed, MainActivity.message(e)));
                    loadCore();
                });
    }

    private void refreshStatus() {
        final int generation = ++statusGeneration;
        activity.async(() -> Deployer.currentStatus(activity), status -> {
            if (generation == statusGeneration) bindStatus(status);
        });
    }

    /** VPN mode was just started (possibly after the permission dialog); follow it up. */
    void onVpnStarting() {
        if (busy) return;
        busy = true;
        statusText.setText(R.string.status_starting);
        Ui.setEnabled(startButton, false);
        waitForState(Boolean.TRUE, false, 0);
    }

    private void bindStatus(Deployer.Status status) {
        lastStatus = status;
        // In VPN mode the TUN is the VPN: Start and Stop already switch it.
        tunSwitch.setVisibility(status.vpn ? View.GONE : View.VISIBLE);
        if (status.vpn) {
            bindVpnStatus(status);
            return;
        }
        int color;
        String detail;
        setupButton.setVisibility(View.GONE);
        if (!status.root) {
            color = R.color.app_error;
            statusText.setText(R.string.status_no_root);
            detail = activity.getString(R.string.status_no_root_detail);
            setupButton.setText(R.string.status_request_root);
            setupButton.setVisibility(View.VISIBLE);
        } else if (!status.daemonInstalled() || !status.kernelInstalled()) {
            color = R.color.app_warn;
            statusText.setText(R.string.status_not_installed);
            detail = activity.getString(R.string.status_not_installed_detail, Deployer.DIR);
            setupButton.setText(R.string.home_go_install);
            setupButton.setVisibility(View.VISIBLE);
        } else if (status.daemonRunning) {
            color = status.mihomoRunning ? R.color.app_good : R.color.app_warn;
            statusText.setText(status.mihomoRunning ? R.string.status_running
                    : R.string.status_kernel_down);
            detail = (status.mihomoRunning ? "mihomo PID " + status.mihomoPid
                    : activity.getString(R.string.status_waiting_kernel))
                    + (status.kernelVersion.isEmpty() ? ""
                    : " · " + Deployer.shortKernelVersion(status.kernelVersion));
        } else {
            color = R.color.app_on_surface_variant;
            statusText.setText(R.string.status_stopped);
            detail = activity.getString(status.profile ? R.string.status_stopped_detail
                    : R.string.status_no_profile_detail);
        }
        if (status.root && !status.profile && status.daemonInstalled()) {
            setupButton.setText(R.string.status_import_profile);
            setupButton.setVisibility(View.VISIBLE);
        }
        ((GradientDrawable) statusDot.getBackground()).setColor(Ui.color(activity, color));
        statusDetail.setText(detail);
        boolean installed = status.root && status.daemonInstalled() && status.kernelInstalled();
        Ui.setEnabled(startButton, !busy && installed && !status.daemonRunning && status.profile);
        Ui.setEnabled(stopButton, !busy && installed && status.daemonRunning);
        Ui.setEnabled(restartButton, !busy && installed && status.daemonRunning);
    }

    private void bindVpnStatus(Deployer.Status status) {
        int color;
        String detail;
        String version = status.kernelVersion.isEmpty() ? ""
                : Deployer.shortKernelVersion(status.kernelVersion);
        setupButton.setVisibility(View.GONE);
        if (!status.kernelBundled) {
            color = R.color.app_error;
            statusText.setText(R.string.status_not_installed);
            detail = activity.getString(R.string.vpn_no_kernel);
        } else if (status.daemonRunning) {
            color = R.color.app_good;
            statusText.setText(R.string.status_vpn_running);
            detail = activity.getString(R.string.status_vpn_detail, version);
        } else if (!status.vpnError.isEmpty()) {
            color = R.color.app_error;
            statusText.setText(R.string.vpn_failed);
            detail = status.vpnError;
        } else {
            color = R.color.app_on_surface_variant;
            statusText.setText(R.string.status_vpn_stopped);
            detail = activity.getString(status.profile ? R.string.status_vpn_stopped_detail
                    : R.string.status_no_profile_detail);
            if (!status.profile) {
                setupButton.setText(R.string.status_import_profile);
                setupButton.setVisibility(View.VISIBLE);
            }
        }
        ((GradientDrawable) statusDot.getBackground()).setColor(Ui.color(activity, color));
        statusDetail.setText(detail);
        boolean ready = status.kernelBundled && status.profile;
        Ui.setEnabled(startButton, !busy && ready && !status.daemonRunning);
        Ui.setEnabled(stopButton, !busy && status.daemonRunning);
        Ui.setEnabled(restartButton, !busy && ready && status.daemonRunning);
    }

    /** 0 start, 1 stop, 2 restart. */
    private void serviceAction(int action) {
        if (busy) return;
        busy = true;
        statusText.setText(action == 0 ? R.string.status_starting
                : action == 1 ? R.string.status_stopping : R.string.status_restarting);
        Ui.setEnabled(startButton, false);
        Ui.setEnabled(stopButton, false);
        Ui.setEnabled(restartButton, false);
        boolean vpn = lastStatus != null && lastStatus.vpn;
        activity.async(() -> {
            if (vpn) {
                if (action != 0) stopVpnAndWait();
            } else if (action == 0) {
                Deployer.start();
            } else if (action == 1) {
                Deployer.stop();
            } else {
                Deployer.restart();
            }
            return true;
        }, ok -> {
            // Starting VPN mode may first need the permission dialog, which comes back to
            // MainActivity and then onVpnStarting().
            if (vpn && action != 1 && !activity.startVpn()) {
                busy = false;
                refreshStatus();
                return;
            }
            waitForState(action == 1 ? Boolean.FALSE : Boolean.TRUE, !vpn && action == 2, 0);
        }, e -> {
            busy = false;
            activity.toast(MainActivity.message(e));
            refreshStatus();
        });
    }

    /** Stops VPN mode and waits up to five seconds for its kernel to go away. */
    private void stopVpnAndWait() throws InterruptedException {
        VpnCoreService.stop(activity);
        for (int i = 0; i < 50 && VpnCore.running(); i++) Thread.sleep(100);
    }

    /**
     * Polls until the daemon reaches the wanted state. A restart first has to see it go down,
     * which stop.sh takes about five seconds to do.
     */
    private void waitForState(Boolean running, boolean throughStop, int attempt) {
        activity.main.postDelayed(() -> activity.async(() -> Deployer.currentStatus(activity), status -> {
            boolean stillDown = throughStop && status.daemonRunning && attempt < 8;
            boolean reached = !stillDown && status.daemonRunning == running
                    && (!running || status.mihomoRunning);
            // VPN mode records why it stopped; no point waiting out the timeout then.
            boolean failed = status.vpn && !status.daemonRunning && !status.vpnError.isEmpty()
                    && attempt >= 1;
            if (failed) {
                busy = false;
                bindStatus(status);
                return;
            }
            if (reached || attempt >= 20) {
                busy = false;
                bindStatus(status);
                activity.refreshEndpoint(this::loadCore);
                if (!reached) activity.toast(activity.getString(R.string.status_wait_timeout));
                return;
            }
            waitForState(running, stillDown, attempt + 1);
        }), 1000);
    }
}
