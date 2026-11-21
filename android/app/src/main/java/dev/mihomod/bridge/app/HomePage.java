package dev.mihomod.bridge.app;

import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Typeface;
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
    private PulseDot statusDot;
    private TextView statusText;
    private TextView statusDetail;
    private android.widget.FrameLayout fab;
    private android.widget.ImageView fabIcon;
    private boolean canStart;
    private boolean canStop;
    private int fabShown;
    private int lastFabIcon;
    private boolean canRestart;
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
    private Ui.StatusLine coreKernel;
    private Ui.StatusLine coreController;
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

    @Override String title() { return activity.getString(R.string.app_name); }

    @Override String navTitle() { return activity.getString(R.string.nav_home); }

    @Override int icon() { return R.drawable.ic_nav_home; }

    @Override View build() {
        MainActivity a = activity;
        LinearLayout column = Ui.vertical(a);

        LinearLayout service = Ui.card(a);
        service.setBackground(Ui.rounded(Ui.color(a, R.color.app_surface_variant),
                Ui.dp(a, Ui.CARD_RADIUS)));
        LinearLayout overview = Ui.horizontal(a);
        LinearLayout status = Ui.vertical(a);
        LinearLayout statusRow = Ui.horizontal(a);
        statusDot = new PulseDot(a);
        statusDot.set(Ui.color(a, R.color.app_on_surface_variant), false);
        int dotSize = Ui.dp(a, 28);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotParams.rightMargin = Ui.dp(a, 8);
        dotParams.leftMargin = -Ui.dp(a, 6);
        statusRow.addView(statusDot, dotParams);
        statusText = Ui.title(a, a.getString(R.string.home_checking));
        statusText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22);
        statusRow.addView(statusText, Ui.weight(1));
        status.addView(statusRow);
        statusDetail = Ui.text(a, "", 13, R.color.app_on_surface_variant);
        statusDetail.setPadding(0, Ui.dp(a, 2), 0, 0);
        status.addView(statusDetail);
        overview.addView(status, Ui.weight(1));
        android.widget.ImageView mascot = new android.widget.ImageView(a);
        mascot.setImageResource(R.mipmap.ic_launcher);
        ColorMatrix artwork = new ColorMatrix();
        artwork.setSaturation(0.65f);
        mascot.setColorFilter(new ColorMatrixColorFilter(artwork));
        mascot.setBackground(Ui.rounded(Ui.color(a, R.color.app_surface_variant), Ui.dp(a, 22)));
        mascot.setClipToOutline(true);
        mascot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int mascotSize = Ui.dp(a, 76);
        overview.addView(mascot, Ui.margins(new LinearLayout.LayoutParams(mascotSize, mascotSize),
                a, 10, 0, 0, 0));
        service.addView(overview, Ui.matchWidth());
        // Start, stop and (long press) restart are the round button floating at the bottom.
        buildFab();
        setupButton = Ui.button(a, a.getString(R.string.home_go_install), true);
        setupButton.setOnClickListener(v -> {
            if (lastStatus != null && !lastStatus.vpn && !lastStatus.root) refreshStatus();
            else if (lastStatus != null && !lastStatus.profile
                    && (lastStatus.vpn || lastStatus.daemonInstalled()))
                activity.openDashboard(DashboardPage.PROFILE);
            else activity.openSettings();
        });
        setupButton.setVisibility(View.GONE);
        service.addView(setupButton, Ui.margins(Ui.matchWidth(), a, 0, 16, 0, 0));
        column.addView(service, Ui.cardParams(a));

        LinearLayout trafficCard = Ui.card(a);
        trafficCard.addView(Ui.cardTitle(a, R.drawable.ic_speed, a.getString(R.string.home_traffic)),
                Ui.margins(Ui.matchWidth(), a, 0, 0, 0, 10));
        LinearLayout rates = Ui.horizontal(a);
        downRate = rateText(R.color.app_download);
        upRate = rateText(R.color.app_upload);
        rates.addView(rateBlock(R.drawable.ic_download, R.color.app_download,
                a.getString(R.string.home_download), downRate), Ui.weight(1));
        rates.addView(rateBlock(R.drawable.ic_upload, R.color.app_upload,
                a.getString(R.string.home_upload), upRate), Ui.weight(1));
        trafficCard.addView(rates);
        chart = new TrafficChart(a);
        trafficCard.addView(chart, Ui.margins(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(a, 120)), a, 0, 12, 0, 0));
        column.addView(trafficCard, Ui.cardParams(a));

        // FlClash-style tiles: two rows of two, each a tinted block with a big figure.
        LinearLayout statsCard = Ui.vertical(a);
        LinearLayout top = Ui.horizontal(a);
        LinearLayout bottom = Ui.horizontal(a);
        downTotal = statText(top, R.drawable.ic_download, a.getString(R.string.home_total_down), true);
        upTotal = statText(top, R.drawable.ic_upload, a.getString(R.string.home_total_up), false);
        connections = statText(bottom, R.drawable.ic_nav_connections, a.getString(R.string.home_connections), true);
        memory = statText(bottom, R.drawable.ic_memory, a.getString(R.string.home_memory), false);
        View connectionsTile = (View) connections.getParent();
        Ui.clickable(connectionsTile, 20);
        Ui.press(connectionsTile).setOnClickListener(v -> activity.openDashboard(DashboardPage.CONNECTIONS));
        statsCard.addView(top, Ui.matchWidth());
        statsCard.addView(bottom, Ui.margins(Ui.matchWidth(), a, 0, 12, 0, 0));
        column.addView(statsCard, Ui.cardParams(a));

        LinearLayout control = Ui.card(a);
        control.addView(Ui.cardTitle(a, R.drawable.ic_nav_proxies, a.getString(R.string.home_proxy)));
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
        core.addView(Ui.cardTitle(a, R.drawable.ic_memory, a.getString(R.string.home_core)));
        // One icon per fact: the kernel's state, then the controller it is reached through.
        coreKernel = new Ui.StatusLine(a, 14).set(R.drawable.ic_hourglass,
                R.color.app_on_surface_variant, a.getString(R.string.checking));
        core.addView(coreKernel, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        coreController = new Ui.StatusLine(a, 13);
        coreController.setVisibility(View.GONE);
        core.addView(coreController, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        coreError = Ui.text(a, "", 12, R.color.app_error);
        coreError.setPadding(Ui.dp(a, 26), Ui.dp(a, 4), 0, 0);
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
        TextView view = Ui.single(Ui.text(activity, "—", 30, color));
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        view.setFontFeatureSettings("tnum");
        view.setLetterSpacing(-0.02f);
        return view;
    }

    /** An arrow in the series colour says download or upload, so no word is needed. */
    private View rateBlock(int icon, int color, String name, TextView value) {
        LinearLayout block = Ui.horizontal(activity);
        android.widget.ImageView arrow = Ui.icon(activity, icon, color, 22);
        arrow.setContentDescription(name);
        block.addView(arrow, Ui.margins(new LinearLayout.LayoutParams(Ui.dp(activity, 22),
                Ui.dp(activity, 22)), activity, 0, 0, 6, 0));
        block.addView(value, Ui.weight(1));
        return block;
    }

    private TextView statText(LinearLayout row, int icon, String name, boolean first) {
        LinearLayout block = Ui.vertical(activity);
        block.setGravity(Gravity.START);
        int pad = Ui.dp(activity, 18);
        block.setPadding(pad, Ui.dp(activity, 16), pad, Ui.dp(activity, 16));
        block.setBackground(Ui.rounded(Ui.color(activity, R.color.app_surface), Ui.dp(activity, 24)));
        Ui.elevate(block, 1);
        LinearLayout label = Ui.horizontal(activity);
        label.addView(Ui.icon(activity, icon, R.color.app_on_surface_variant, 16),
                Ui.margins(new LinearLayout.LayoutParams(Ui.dp(activity, 16), Ui.dp(activity, 16)),
                        activity, 0, 0, 6, 0));
        label.addView(Ui.single(Ui.text(activity, name, 12, R.color.app_on_surface_variant)), Ui.weight(1));
        block.addView(label, Ui.matchWidth());
        TextView value = Ui.single(Ui.text(activity, "—", 20, R.color.app_on_surface));
        value.setTypeface(Typeface.DEFAULT_BOLD);
        value.setFontFeatureSettings("tnum");
        value.setPadding(0, Ui.dp(activity, 4), 0, 0);
        block.addView(value);
        LinearLayout.LayoutParams params = Ui.weight(1);
        if (!first) params.leftMargin = Ui.dp(activity, 12);
        row.addView(block, params);
        return value;
    }

    /** Sets a figure, with a quick lift when the value actually changes. */
    private void figure(TextView view, String value) {
        CharSequence next = Ui.figure(activity, value);
        if (next.toString().contentEquals(view.getText())) return;
        view.setText(next);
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
                if (inuse > 0) activity.main.post(() -> figure(memory, Ui.bytes(inuse)));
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
        figure(downRate, Ui.rate(down));
        figure(upRate, Ui.rate(up));
        if (value.has("downTotal")) figure(downTotal, Ui.bytes(value.optLong("downTotal")));
        if (value.has("upTotal")) figure(upTotal, Ui.bytes(value.optLong("upTotal")));
        chart.add(down, up);
        if (!coreLoaded && !coreLoading) loadCore();
    }

    private void pollConnections() {
        if (!activity.isActive(this)) return;
        if (!busy && lastStatus != null && lastStatus.vpn) refreshStatus();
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
                    coreKernel.set(R.drawable.ic_check_circle, R.color.app_good,
                            "mihomo " + core, R.color.app_on_surface);
                    bindController(api, endpoint);
                    coreError.setVisibility(View.GONE);
                    activity.setControllerSubtitle(true,
                            activity.getString(R.string.home_subtitle_connected, core));
                    Ui.setEnabled(tunSwitch, true);
                    Ui.setEnabled(modes, true);
                }, e -> {
                    coreLoading = false;
                    coreLoaded = false;
                    coreKernel.set(R.drawable.ic_error, R.color.app_error,
                            activity.getString(R.string.home_subtitle_disconnected), R.color.app_on_surface);
                    bindController(api, endpoint);
                    // "Can't connect" only repeats the row above; other errors (auth, timeouts) add to it.
                    String error = MainActivity.message(e);
                    boolean news = !error.equals(dev.mihomod.bridge.Lang.text(R.string.err_connect, api.describe()));
                    coreError.setText(error);
                    coreError.setVisibility(news ? View.VISIBLE : View.GONE);
                    activity.setControllerSubtitle(false,
                            activity.getString(R.string.home_subtitle_disconnected));
                    Ui.setEnabled(tunSwitch, false);
                    Ui.setEnabled(modes, false);
                });
    }

    private void bindController(Controller api, Endpoint endpoint) {
        coreController.set(R.drawable.ic_link, R.color.app_on_surface_variant,
                api.describe() + " · " + activity.getString(endpoint.source));
        coreController.setVisibility(View.VISIBLE);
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
        canStart = false;
        bindFab();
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
            // The version is in the subtitle and the core card, so it isn't repeated here.
            detail = status.mihomoRunning ? "mihomo PID " + status.mihomoPid
                    : activity.getString(R.string.status_waiting_kernel);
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
        statusDot.set(Ui.color(activity, color), color == R.color.app_good);
        statusDetail.setText(detail);
        boolean installed = status.root && status.daemonInstalled() && status.kernelInstalled();
        canStart = !busy && installed && !status.daemonRunning && status.profile;
        canStop = !busy && installed && status.daemonRunning;
        canRestart = !busy && installed && status.daemonRunning;
        bindFab();
    }

    private void bindVpnStatus(Deployer.Status status) {
        int color;
        String detail;
        setupButton.setVisibility(View.GONE);
        if (!status.kernelBundled) {
            color = R.color.app_error;
            statusText.setText(R.string.status_not_installed);
            detail = activity.getString(R.string.vpn_no_kernel);
        } else if (status.daemonRunning) {
            color = status.mihomoRunning ? R.color.app_good : R.color.app_warn;
            statusText.setText(status.mihomoRunning ? R.string.status_vpn_running
                    : R.string.status_starting);
            detail = status.mihomoRunning ? activity.getString(R.string.status_vpn_detail) : "";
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
        statusDot.set(Ui.color(activity, color), color == R.color.app_good);
        statusDetail.setText(detail);
        boolean ready = status.kernelBundled && status.profile;
        canStart = !busy && ready && !status.daemonRunning;
        canStop = !busy && status.daemonRunning;
        canRestart = !busy && ready && status.daemonRunning;
        bindFab();
    }

    @Override View floatingAction() { return fab; }

    private static final int FAB_START = 1;
    private static final int FAB_STOP = 2;
    private static final int FAB_IDLE = 3;

    private void buildFab() {
        MainActivity a = activity;
        fab = new android.widget.FrameLayout(a);
        int size = Ui.dp(a, 64);
        fab.setLayoutParams(new android.widget.FrameLayout.LayoutParams(size, size));
        fabIcon = new android.widget.ImageView(a);
        fab.addView(fabIcon, new android.widget.FrameLayout.LayoutParams(Ui.dp(a, 28), Ui.dp(a, 28),
                Gravity.CENTER));
        fab.setClickable(true);
        fab.setFocusable(true);
        Ui.press(fab);
        fab.setOnClickListener(v -> {
            if (canStop) serviceAction(1);
            else if (canStart) serviceAction(0);
        });
        // Long press restarts; returning true gives the usual haptic tick.
        fab.setOnLongClickListener(v -> {
            if (!canRestart) return false;
            serviceAction(2);
            return true;
        });
        // Screen readers announce the long-press action as "Restart" rather than a bare gesture.
        fab.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                if (canRestart) info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK,
                        host.getContext().getString(R.string.home_restart)));
            }
        });
        fabShown = 0;
        bindFab();
    }

    /**
     * Play while stopped, stop while running, greyed while busy or not set up. The icon turns
     * in when it changes, the way FlClash's start button morphs.
     */
    private void bindFab() {
        if (fab == null) return;
        MainActivity a = activity;
        int state = canStop ? FAB_STOP : canStart ? FAB_START : FAB_IDLE;
        if (state == fabShown) return;
        fabShown = state;
        int background = state == FAB_START ? R.color.app_primary
                : state == FAB_STOP ? R.color.app_primary_container : R.color.app_surface_variant;
        int tint = state == FAB_START ? R.color.app_on_primary
                : state == FAB_STOP ? R.color.app_on_primary_container : R.color.app_on_surface_variant;
        android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
        circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        circle.setColor(Ui.color(a, background));
        fab.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Ui.color(a, R.color.app_ripple)), circle, null));
        Ui.elevate(fab, 4);
        fab.setEnabled(state != FAB_IDLE);
        fab.setAlpha(state == FAB_IDLE ? 0.75f : 1f);
        fabIcon.setImageTintList(android.content.res.ColorStateList.valueOf(Ui.color(a, tint)));
        // While busy or not set up the last icon stays (play before anything is known).
        int icon = state == FAB_STOP ? R.drawable.ic_stop
                : state == FAB_START || lastFabIcon == 0 ? R.drawable.ic_play : lastFabIcon;
        fab.setContentDescription(a.getString(icon == R.drawable.ic_stop ? R.string.home_stop
                : R.string.home_start));
        if (icon == lastFabIcon) return;
        boolean first = lastFabIcon == 0;
        lastFabIcon = icon;
        fabIcon.setImageResource(icon);
        if (first) return;
        fabIcon.setRotation(-90f);
        fabIcon.setScaleX(0.4f);
        fabIcon.setScaleY(0.4f);
        fabIcon.animate().rotation(0f).scaleX(1f).scaleY(1f).setDuration(360)
                .setInterpolator(new android.view.animation.OvershootInterpolator(2f)).start();
    }

    /** 0 start, 1 stop, 2 restart. */
    private void serviceAction(int action) {
        if (busy) return;
        busy = true;
        statusText.setText(action == 0 ? R.string.status_starting
                : action == 1 ? R.string.status_stopping : R.string.status_restarting);
        canStart = false;
        canStop = false;
        canRestart = false;
        bindFab();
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
    private void stopVpnAndWait() throws IOException, InterruptedException {
        VpnCoreService.stop(activity);
        for (int i = 0; i < 50; i++) {
            if (!VpnCore.running()) return;
            Thread.sleep(100);
        }
        if (VpnCore.running())
            throw new IOException(activity.getString(R.string.status_wait_timeout));
    }

    /**
     * Polls until the daemon reaches the wanted state. A restart first has to see it go down,
     * which stop.sh takes about five seconds to do.
     */
    private void waitForState(Boolean running, boolean throughStop, int attempt) {
        activity.main.postDelayed(() -> activity.async(() -> Deployer.currentStatus(activity), status -> {
            boolean stillDown = throughStop && status.daemonRunning && attempt < 8;
            boolean reached = !stillDown && status.daemonRunning == running
                    && (!running || status.vpn || status.mihomoRunning);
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
