package dev.mihomod.bridge.app;

import android.animation.LayoutTransition;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;
import dev.mihomod.bridge.VpnCoreService;

/**
 * Several saved profiles, each with its own source and download settings. Tapping one makes
 * it the profile in use: it is checked, installed as the shared clash_profile.yaml and the
 * running core reloads. Below, the compatibility option that applies to all of them.
 */
final class ProfilePage extends Page {
    private boolean busy;
    private boolean kernelReady = true;
    private boolean adoptedLegacy;
    private Profiles profiles = new Profiles();

    private LinearLayout list;
    private TextView empty;
    private TextView importButton;
    private TextView addButton;
    private LinearLayout progressPanel;
    private TextView progressStage;
    private TextView progressBytes;
    private ProgressBar progressBar;
    private TextView profileLog;

    private Switch profileDefaults;
    private boolean bindingOptions;

    ProfilePage(MainActivity activity) { super(activity); }

    @Override String title() { return activity.getString(R.string.settings_profile); }

    @Override int icon() { return R.drawable.ic_cloud_download; }

    @Override View build() {
        LinearLayout column = Ui.vertical(activity);
        column.addView(buildProfiles(), Ui.cardParams(activity));
        column.addView(buildProfileOptions(), Ui.cardParams(activity));
        return scroll(column);
    }

    @Override void onShow() {
        activity.async(() -> Deployer.currentStatus(activity), this::bindStatus);
        reload();
        bindOptions();
    }

    /** Reads the list (adopting an existing profile the first time) and redraws it. */
    private void reload() {
        activity.async(() -> ProfileStore.load(activity), loaded -> {
            profiles = loaded;
            bindList();
            adoptLegacyUrl();
        }, e -> profileLog(activity.getString(R.string.failed, MainActivity.message(e))));
    }

    /** Takes the URL of a hand-written update.sh once, for a root profile that has none. */
    private void adoptLegacyUrl() {
        Profiles.Entry active = profiles.active();
        if (adoptedLegacy || active == null || active.remote() || VpnCore.vpnMode(activity)) return;
        adoptedLegacy = true;
        String id = active.id;
        activity.async(Deployer::legacySubscription, url -> {
            Profiles.Entry entry = profiles.get(id);
            if (url.isEmpty() || entry == null || entry.remote()) return;
            entry.url = url;
            save();
            bindList();
        });
    }

    /** VPN mode checks profiles with the bundled kernel, so it has to be in the APK. */
    private void bindStatus(Deployer.Status status) {
        kernelReady = !status.vpn || status.kernelBundled;
        bindButtons();
    }

    private void setBusy(boolean value) {
        busy = value;
        bindButtons();
        bindList();
    }

    private void bindButtons() {
        Ui.setEnabled(importButton, !busy && kernelReady);
        Ui.setEnabled(addButton, !busy && kernelReady);
    }

    private void profileLog(String line) { Ui.appendLog(activity, profileLog, line); }

    private boolean save() {
        try {
            ProfileStore.save(activity, profiles);
            return true;
        } catch (IOException e) {
            activity.toast(MainActivity.message(e));
            return false;
        }
    }

    // ----- List -----------------------------------------------------------------------------

    private View buildProfiles() {
        MainActivity a = activity;
        LinearLayout card = Ui.card(a);
        LayoutTransition transition = new LayoutTransition();
        transition.enableTransitionType(LayoutTransition.CHANGING);
        card.setLayoutTransition(transition);
        card.addView(Ui.cardTitle(a, R.drawable.ic_cloud_download, a.getString(R.string.profiles_title)));
        list = Ui.vertical(a);
        card.addView(list, Ui.margins(Ui.matchWidth(), a, 0, 10, 0, 0));
        empty = Ui.text(a, a.getString(R.string.profiles_empty), 13, R.color.app_on_surface_variant);
        empty.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
        card.addView(empty);
        card.addView(buildProgress(), Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        importButton = Ui.button(a, a.getString(R.string.profiles_import), false);
        importButton.setOnClickListener(v -> pickProfile());
        addButton = Ui.button(a, a.getString(R.string.profiles_add_url), true);
        addButton.setOnClickListener(v -> edit(null, null));
        card.addView(Ui.buttonRow(a, importButton, addButton), Ui.margins(Ui.matchWidth(), a, 0, 12, 0, 0));
        profileLog = Ui.logView(a);
        card.addView(profileLog, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        bindList();
        return card;
    }

    private void bindList() {
        if (list == null) return;
        list.removeAllViews();
        for (Profiles.Entry entry : profiles.list) {
            LinearLayout.LayoutParams params = Ui.matchWidth();
            if (list.getChildCount() > 0) params.topMargin = Ui.dp(activity, 8);
            list.addView(row(entry), params);
        }
        empty.setVisibility(profiles.list.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /**
     * Source icon, name and a line with where it comes from and when it last changed. The one
     * in use is tinted and ticked; the buttons update (subscriptions only) and edit.
     */
    private View row(Profiles.Entry entry) {
        MainActivity a = activity;
        boolean inUse = entry.id.equals(profiles.active);
        LinearLayout row = Ui.horizontal(a);
        row.setMinimumHeight(Ui.dp(a, 64));
        row.setPadding(Ui.dp(a, 14), Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 8));
        row.setBackground(Ui.rounded(Ui.color(a, inUse ? R.color.app_primary_container
                : R.color.app_surface_variant), Ui.dp(a, 20)));
        Ui.clickable(row, 20);
        Ui.press(row);
        int fg = inUse ? R.color.app_on_primary_container : R.color.app_on_surface;
        ImageView source = Ui.icon(a, entry.remote() ? R.drawable.ic_cloud_download : R.drawable.ic_file,
                inUse ? R.color.app_on_primary_container : R.color.app_on_surface_variant, 22);
        source.setContentDescription(a.getString(entry.remote() ? R.string.profiles_title : R.string.profiles_local));
        row.addView(source, Ui.margins(new LinearLayout.LayoutParams(Ui.dp(a, 22), Ui.dp(a, 22)), a, 0, 0, 14, 0));

        LinearLayout texts = Ui.vertical(a);
        LinearLayout nameRow = Ui.horizontal(a);
        TextView name = Ui.single(Ui.text(a, entry.name, 15, fg));
        name.setTypeface(Typeface.DEFAULT_BOLD);
        nameRow.addView(name, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (inUse) {
            ImageView tick = Ui.icon(a, R.drawable.ic_check_circle, R.color.app_primary, 16);
            tick.setContentDescription(a.getString(R.string.profiles_in_use));
            nameRow.addView(tick, Ui.margins(new LinearLayout.LayoutParams(Ui.dp(a, 16), Ui.dp(a, 16)), a, 6, 0, 0, 0));
        }
        texts.addView(nameRow, Ui.matchWidth());
        String where = entry.remote() ? Profiles.nameForUrl(entry.url) : a.getString(R.string.profiles_local);
        String when = entry.updated > 0 ? a.getString(R.string.profiles_updated_ago,
                Ui.elapsed(a, System.currentTimeMillis() - entry.updated))
                : a.getString(R.string.profiles_never_updated);
        // A name taken from the host would only repeat it.
        String line = where.equalsIgnoreCase(entry.name) ? when : where + " · " + when;
        TextView detail = Ui.single(Ui.text(a, line, 12,
                inUse ? R.color.app_on_primary_container : R.color.app_on_surface_variant));
        detail.setPadding(0, Ui.dp(a, 2), 0, 0);
        texts.addView(detail);
        row.addView(texts, Ui.weight(1));

        if (entry.remote()) {
            ImageView update = Ui.iconButton(a, R.drawable.ic_refresh,
                    a.getString(R.string.profiles_update, entry.name));
            update.setImageTintList(ColorStateList.valueOf(Ui.color(a, fg)));
            update.setOnClickListener(v -> update(entry));
            Ui.setEnabled(update, !busy && kernelReady);
            row.addView(update);
        }
        ImageView editButton = Ui.iconButton(a, R.drawable.ic_edit, a.getString(R.string.profiles_edit));
        editButton.setImageTintList(ColorStateList.valueOf(Ui.color(a, fg)));
        editButton.setOnClickListener(v -> edit(entry, null));
        row.addView(editButton);

        row.setContentDescription(entry.name + ", " + where + (inUse ? ", " + a.getString(R.string.profiles_in_use) : ""));
        row.setOnClickListener(v -> {
            if (!inUse) activate(entry);
        });
        row.setOnLongClickListener(v -> {
            edit(entry, null);
            return true;
        });
        Ui.setEnabled(row, !busy);
        return row;
    }

    // ----- Actions --------------------------------------------------------------------------

    private void activate(Profiles.Entry entry) {
        if (busy || !kernelReady) return;
        File store = ProfileStore.file(activity, entry.id);
        String id = entry.id;
        runInstall(activity.getString(R.string.profiles_switching, entry.name),
                R.string.profile_stage_reading, (vpn, progress) -> {
                    VpnCore.useStoredProfile(activity, store, vpn);
                    return "";
                }, true, () -> {
                    profiles.active = id;
                    save();
                    activity.toast(activity.getString(R.string.profiles_switched, entry.name));
                }, null);
    }

    private void update(Profiles.Entry entry) {
        if (busy || !kernelReady) return;
        boolean inUse = entry.id.equals(profiles.active);
        download(entry, inUse, () -> {
            entry.updated = System.currentTimeMillis();
            save();
            activity.toast(activity.getString(R.string.deploy_profile_updated));
        }, null);
    }

    /** Downloads an entry's subscription into its own file, with its own headers and proxy. */
    private void download(Profiles.Entry entry, boolean activate, Runnable done, Runnable failed) {
        Map<String, String> headers;
        java.net.Proxy custom = null;
        try {
            headers = ProfileDownload.parseHeaders(entry.headers);
            if (ProfileDownload.PROXY_CUSTOM.equals(entry.proxyMode))
                custom = ProfileDownload.parseProxy(entry.proxy);
        } catch (IllegalArgumentException e) {
            activity.toast(MainActivity.message(e));
            return;
        }
        final java.net.Proxy customProxy = custom;
        String url = entry.url;
        String mode = entry.proxyMode;
        Controller api = activity.api();
        File store = ProfileStore.file(activity, entry.id);
        runInstall(activity.getString(R.string.profiles_update, entry.name),
                R.string.profile_stage_connecting, checked(store, activate, progress -> {
                    java.net.Proxy proxy = customProxy;
                    if (ProfileDownload.PROXY_CORE.equals(mode)) proxy = coreProxy(api);
                    if (proxy != null && proxy != java.net.Proxy.NO_PROXY)
                        profileLog(activity.getString(R.string.profile_via_proxy, proxy.address().toString()));
                    if (!headers.isEmpty())
                        profileLog(activity.getString(R.string.profile_with_headers,
                                String.join(", ", headers.keySet())));
                    try {
                        return ProfileDownload.open(url, headers, proxy, progress);
                    } catch (ProfileDownload.HttpStatusException e) {
                        throw new IOException(activity.getString(R.string.err_download, e.code), e);
                    }
                }), activate, done, failed);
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

    /** A picked file becomes a new local profile; the first one is put in use straight away. */
    void importProfile(Uri uri) {
        if (busy) return;
        String fileName = displayName(uri);
        Profiles.Entry entry = new Profiles.Entry();
        entry.id = profiles.newId();
        String base = Profiles.nameForFile(fileName);
        entry.name = profiles.uniqueName(base.isEmpty() ? activity.getString(R.string.profiles_default_name) : base);
        boolean first = profiles.active() == null;
        runInstall(activity.getString(R.string.deploy_importing, fileName),
                R.string.profile_stage_reading, checked(ProfileStore.file(activity, entry.id), first, progress -> {
                    InputStream input = activity.getContentResolver().openInputStream(uri);
                    if (input == null) throw new IOException(activity.getString(R.string.deploy_read_failed));
                    return new ProfileDownload.Counting(input, fileSize(uri), progress);
                }), first, () -> {
                    entry.updated = System.currentTimeMillis();
                    profiles.list.add(entry);
                    if (first) profiles.active = entry.id;
                    save();
                    if (!first) activity.toast(activity.getString(R.string.profiles_added, entry.name));
                }, null);
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor cursor = activity.getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        } catch (RuntimeException ignored) {
        }
        return uri.getLastPathSegment();
    }

    private long fileSize(Uri uri) {
        try (android.database.Cursor cursor = activity.getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0);
        } catch (RuntimeException ignored) {
        }
        return -1;
    }

    // ----- Editor ---------------------------------------------------------------------------

    /**
     * Name, URL and download options of one profile; {@code entry} null adds a new one from a
     * URL. {@code draft} refills the fields after a failed first download.
     */
    private void edit(Profiles.Entry entry, Profiles.Entry draft) {
        if (busy) return;
        MainActivity a = activity;
        Profiles.Entry values = draft != null ? draft : entry;
        LinearLayout form = Ui.vertical(a);
        int pad = Ui.dp(a, 22);
        form.setPadding(pad, Ui.dp(a, 8), pad, 0);

        form.addView(Ui.label(a, a.getString(R.string.profiles_name)));
        EditText name = Ui.input(a, a.getString(R.string.profiles_default_name), false);
        name.setInputType(InputType.TYPE_CLASS_TEXT);
        if (values != null) name.setText(values.name);
        form.addView(name, Ui.matchWidth());

        form.addView(Ui.label(a, a.getString(R.string.profiles_url)));
        EditText url = Ui.input(a, "https://…", false);
        if (values != null) url.setText(values.url);
        form.addView(url, Ui.matchWidth());

        form.addView(Ui.label(a, a.getString(R.string.profile_headers_label)));
        EditText headers = Ui.input(a, "Authorization: Bearer …\nUser-Agent: clash-verge/v2", false);
        headers.setSingleLine(false);
        headers.setMinLines(2);
        headers.setMaxLines(6);
        headers.setGravity(Gravity.TOP | Gravity.START);
        headers.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        headers.setTypeface(Typeface.MONOSPACE);
        if (values != null) headers.setText(values.headers);
        form.addView(headers, Ui.matchWidth());
        TextView headersHint = Ui.text(a, a.getString(R.string.profile_headers_hint), 12,
                R.color.app_on_surface_variant);
        headersHint.setPadding(0, Ui.dp(a, 4), 0, 0);
        form.addView(headersHint);

        form.addView(Ui.label(a, a.getString(R.string.profile_proxy_label)));
        Ui.Segmented proxyMode = new Ui.Segmented(a).options(new String[]{ProfileDownload.PROXY_DIRECT,
                ProfileDownload.PROXY_CORE, ProfileDownload.PROXY_CUSTOM}, new String[]{
                a.getString(R.string.profile_proxy_direct), a.getString(R.string.profile_proxy_core),
                a.getString(R.string.profile_proxy_custom)});
        proxyMode.select(values != null ? values.proxyMode : ProfileDownload.PROXY_DIRECT);
        form.addView(proxyMode, Ui.matchWidth());
        EditText proxy = Ui.input(a, "http://127.0.0.1:7890 · socks5://host:1080", false);
        if (values != null) proxy.setText(values.proxy);
        form.addView(proxy, Ui.margins(Ui.matchWidth(), a, 0, 8, 0, 0));
        TextView proxyHint = Ui.text(a, "", 12, R.color.app_on_surface_variant);
        proxyHint.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 8));
        form.addView(proxyHint);
        Runnable bindProxy = () -> {
            String mode = proxyMode.selected();
            boolean custom = ProfileDownload.PROXY_CUSTOM.equals(mode);
            proxy.setVisibility(custom ? View.VISIBLE : View.GONE);
            proxyHint.setText(ProfileDownload.PROXY_CORE.equals(mode) ? R.string.profile_proxy_core_hint
                    : custom ? R.string.profile_proxy_custom_hint : R.string.profile_proxy_direct_hint);
        };
        proxyMode.listener(value -> bindProxy.run());
        bindProxy.run();

        ScrollView scroll = new ScrollView(a);
        scroll.addView(form);
        boolean adding = entry == null;
        AlertDialog.Builder builder = new AlertDialog.Builder(a)
                .setTitle(adding ? R.string.profiles_new : R.string.profiles_edit)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(adding ? R.string.profiles_add_download : R.string.profiles_save, null);
        if (!adding) builder.setNeutralButton(R.string.profiles_delete, null);
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                Profiles.Entry result = new Profiles.Entry();
                result.name = name.getText().toString().trim();
                result.url = url.getText().toString().trim();
                result.headers = headers.getText().toString().trim();
                result.proxyMode = proxyMode.selected();
                result.proxy = proxy.getText().toString().trim();
                String problem = check(result, adding);
                if (problem != null) {
                    activity.toast(problem);
                    return;
                }
                dialog.dismiss();
                if (adding) add(result);
                else apply(entry, result);
            });
            if (!adding) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                dialog.dismiss();
                delete(entry);
            });
        });
        activity.track(dialog, null);
        dialog.show();
    }

    /** What is wrong with the editor's values, or null. */
    private String check(Profiles.Entry values, boolean adding) {
        boolean http = values.url.startsWith("http://") || values.url.startsWith("https://");
        if ((adding || !values.url.isEmpty()) && !http)
            return activity.getString(R.string.profiles_url_needed);
        try {
            ProfileDownload.parseHeaders(values.headers);
        } catch (IllegalArgumentException e) {
            return activity.getString(R.string.profile_headers_invalid, e.getMessage());
        }
        if (ProfileDownload.PROXY_CUSTOM.equals(values.proxyMode)) {
            try {
                ProfileDownload.parseProxy(values.proxy);
            } catch (IllegalArgumentException e) {
                return activity.getString(R.string.profile_proxy_invalid, e.getMessage());
            }
        }
        return null;
    }

    /** Downloads first and lists the profile only once that worked; on failure the editor returns. */
    private void add(Profiles.Entry values) {
        Profiles.Entry entry = new Profiles.Entry();
        entry.id = profiles.newId();
        String base = values.name.isEmpty() ? Profiles.nameForUrl(values.url) : values.name;
        entry.name = profiles.uniqueName(base);
        entry.url = values.url;
        entry.headers = values.headers;
        entry.proxyMode = values.proxyMode;
        entry.proxy = values.proxy;
        boolean first = profiles.active() == null;
        download(entry, first, () -> {
            entry.updated = System.currentTimeMillis();
            profiles.list.add(entry);
            if (first) profiles.active = entry.id;
            save();
            bindList();
            if (!first) activity.toast(activity.getString(R.string.profiles_added, entry.name));
        }, () -> edit(null, values));
    }

    private void apply(Profiles.Entry entry, Profiles.Entry values) {
        if (!values.name.isEmpty() && !values.name.equals(entry.name)) {
            entry.name = ""; // so its own old name doesn't count as taken
            entry.name = profiles.uniqueName(values.name);
        }
        entry.url = values.url;
        entry.headers = values.headers;
        entry.proxyMode = values.proxyMode;
        entry.proxy = values.proxy;
        if (save()) activity.toast(activity.getString(R.string.profiles_saved, entry.name));
        bindList();
    }

    private void delete(Profiles.Entry entry) {
        if (!profiles.canRemove(entry.id)) {
            activity.toast(activity.getString(R.string.profiles_delete_active));
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setMessage(activity.getString(R.string.profiles_delete_confirm, entry.name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.profiles_delete, (d, w) -> {
                    try {
                        ProfileStore.remove(activity, profiles, entry.id);
                    } catch (IOException e) {
                        activity.toast(MainActivity.message(e));
                    }
                    bindList();
                })
                .create();
        activity.track(dialog, null);
        dialog.show();
    }

    /** The running core's own listener, read from the controller so it matches what is open. */
    private java.net.Proxy coreProxy(Controller api) throws IOException {
        JSONObject config;
        try {
            config = api.json("/configs");
        } catch (IOException e) {
            throw new IOException(activity.getString(R.string.profile_proxy_core_down), e);
        }
        java.net.Proxy proxy = ProfileDownload.coreProxy(config.optInt("mixed-port"),
                config.optInt("port"), config.optInt("socks-port"));
        if (proxy == null) throw new IOException(activity.getString(R.string.profile_proxy_core_no_port));
        return proxy;
    }

    interface ProfileSource {
        InputStream open(ProfileDownload.Progress progress) throws Exception;
    }

    /** The work of one install, given the run mode; returns the kernel's output to log. */
    interface Installer {
        String run(boolean vpn, ProfileDownload.Progress progress) throws Exception;
    }

    /** Reads new content, checks it with the kernel and saves it as {@code store}. */
    private Installer checked(File store, boolean activate, ProfileSource source) {
        return (vpn, progress) -> {
            String output;
            try (InputStream input = source.open(progress)) {
                output = VpnCore.installProfile(activity, input, vpn, store, activate);
            }
            if (!output.isEmpty()) profileLog(output);
            profileLog(activity.getString(activate ? R.string.deploy_profile_written
                    : R.string.profiles_stored));
            return "";
        };
    }

    /**
     * Reads a profile, checks it with the kernel and saves it as {@code store}. With
     * {@code activate} it also becomes the shared profile and a running core reloads.
     */
    private void runInstall(String label, int firstStage, Installer installer,
            boolean activate, Runnable done, Runnable failed) {
        if (busy) return;
        setBusy(true);
        profileLog.setText("");
        profileLog.setVisibility(View.GONE);
        profileLog(label + "…");
        startProgress(firstStage);
        Controller api = activity.api();
        ProfileDownload.Progress progress = new ProfileDownload.Progress() {
            @Override public void update(long read, long total) {
                activity.main.post(() -> showBytes(R.string.profile_stage_downloading, read, total));
            }

            @Override public void finished(long read) {
                activity.main.post(() -> {
                    showBytes(R.string.profile_stage_checking, read, read);
                    progressBar.setIndeterminate(true);
                });
            }
        };
        activity.async(() -> {
            // Not the vpn field: after a process restart it is still unset when a picked file returns.
            boolean toVpn = VpnCore.vpnMode(activity);
            installer.run(toVpn, progress);
            Deployer.Status status = toVpn ? Deployer.vpnStatus(activity) : Deployer.status(activity);
            if (activate && status.daemonRunning) {
                activity.main.post(() -> stage(R.string.profile_stage_reloading));
                try {
                    if (toVpn) VpnCoreService.restart(activity);
                    else api.send("PUT", "/configs?force=true", new JSONObject()
                            .put("payload", VpnCore.rootRuntimeContents(activity)).toString());
                    profileLog(activity.getString(R.string.deploy_reloaded));
                } catch (Exception e) {
                    profileLog(activity.getString(R.string.deploy_reload_failed, MainActivity.message(e)));
                }
            }
            return status;
        }, status -> {
            finishProgress(true);
            bindStatus(status);
            if (done != null) done.run();
            setBusy(false);
            if (activate) activity.refreshEndpoint(activity::coreChanged);
        }, e -> {
            finishProgress(false);
            profileLog(activity.getString(R.string.failed, MainActivity.message(e)));
            setBusy(false);
            if (failed != null) failed.run();
        });
    }

    // Progress panel: slides in, follows the stages, then fades out on success.

    private View buildProgress() {
        MainActivity a = activity;
        progressPanel = Ui.vertical(a);
        int pad = Ui.dp(a, 12);
        progressPanel.setPadding(pad, Ui.dp(a, 10), pad, Ui.dp(a, 12));
        progressPanel.setBackground(Ui.rounded(Ui.color(a, R.color.app_surface_variant), Ui.dp(a, 12)));
        LinearLayout progressRow = Ui.horizontal(a);
        progressStage = Ui.text(a, "", 13, R.color.app_on_surface);
        progressStage.setTypeface(Typeface.DEFAULT_BOLD);
        progressRow.addView(Ui.single(progressStage), Ui.weight(1));
        progressBytes = Ui.text(a, "", 12, R.color.app_on_surface_variant);
        progressBytes.setTypeface(Typeface.MONOSPACE);
        progressRow.addView(progressBytes, Ui.wrap());
        progressPanel.addView(progressRow, Ui.matchWidth());
        progressBar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setProgressTintList(ColorStateList.valueOf(Ui.color(a, R.color.app_primary)));
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(Ui.color(a, R.color.app_primary)));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.color(a, R.color.app_outline)));
        progressPanel.addView(progressBar, Ui.margins(Ui.matchWidth(), a, 0, 6, 0, 0));
        progressPanel.setVisibility(View.GONE);
        return progressPanel;
    }

    private void startProgress(int stageRes) {
        progressPanel.animate().cancel();
        progressStage.setTextColor(Ui.color(activity, R.color.app_on_surface));
        progressBar.setProgressTintList(ColorStateList.valueOf(Ui.color(activity, R.color.app_primary)));
        progressBar.setIndeterminate(true);
        progressBar.setProgress(0);
        progressBytes.setText("");
        progressStage.setText(stageRes);
        if (progressPanel.getVisibility() != View.VISIBLE) {
            progressPanel.setAlpha(0f);
            progressPanel.setTranslationY(-Ui.dp(activity, 6));
            progressPanel.setVisibility(View.VISIBLE);
        }
        progressPanel.animate().alpha(1f).translationY(0).setDuration(220).start();
    }

    private void stage(int stageRes) {
        progressStage.setText(stageRes);
        progressStage.setAlpha(0.3f);
        progressStage.animate().alpha(1f).setDuration(180).start();
        progressBar.setIndeterminate(true);
    }

    private void showBytes(int stageRes, long read, long total) {
        if (!activity.getString(stageRes).contentEquals(progressStage.getText())) stage(stageRes);
        if (total > 0) {
            progressBar.setIndeterminate(false);
            progressBar.setProgress((int) Math.min(1000, read * 1000 / total), true);
            progressBytes.setText(activity.getString(R.string.profile_bytes_of, Ui.bytes(read), Ui.bytes(total)));
        } else {
            progressBar.setIndeterminate(true);
            progressBytes.setText(Ui.bytes(read));
        }
    }

    private void finishProgress(boolean ok) {
        int color = Ui.color(activity, ok ? R.color.app_good : R.color.app_error);
        progressBar.setProgressTintList(ColorStateList.valueOf(color));
        progressStage.setTextColor(color);
        stage(ok ? R.string.profile_stage_done : R.string.profile_stage_failed);
        progressBar.setIndeterminate(false); // stage() switched it back to indeterminate
        progressBar.setProgress(1000, true);
        if (!ok) return; // The failure stays until the next attempt; the log says why.
        progressPanel.animate().alpha(0f).translationY(-Ui.dp(activity, 6)).setStartDelay(1600)
                .setDuration(260).withEndAction(() -> {
                    progressPanel.setVisibility(View.GONE);
                    progressPanel.animate().setStartDelay(0);
                }).start();
    }

    // ----- Compatibility --------------------------------------------------------------------

    private View buildProfileOptions() {
        LinearLayout card = Ui.card(activity);
        card.addView(Ui.cardTitle(activity, R.drawable.ic_tune, activity.getString(R.string.profile_options_title)));
        profileDefaults = Ui.switchRow(activity, activity.getString(R.string.profile_defaults));
        profileDefaults.setChecked(VpnCore.compatibilityDefaults(activity));
        profileDefaults.setOnCheckedChangeListener((v, checked) -> {
            if (bindingOptions) return;
            Ui.setEnabled(profileDefaults, false);
            ProfileOptions.change(activity, "defaults", checked, this::bindOptions);
        });
        card.addView(profileDefaults, Ui.matchWidth());
        card.addView(Ui.text(activity, activity.getString(R.string.profile_defaults_hint),
                12, R.color.app_on_surface_variant));
        return card;
    }

    private void bindOptions() {
        Ui.setEnabled(profileDefaults, !ProfileOptions.busy());
        bindingOptions = true;
        profileDefaults.setChecked(VpnCore.compatibilityDefaults(activity));
        bindingOptions = false;
    }
}
