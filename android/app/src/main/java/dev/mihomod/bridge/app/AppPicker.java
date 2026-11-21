package dev.mihomod.bridge.app;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

import dev.mihomod.bridge.R;

/** Picks the apps VPN mode's per-app routing applies to. */
final class AppPicker {
    private static final class Entry {
        final String name;
        final String label;
        final boolean system;
        final ApplicationInfo info;

        Entry(String name, String label, boolean system, ApplicationInfo info) {
            this.name = name;
            this.label = label;
            this.system = system;
            this.info = info;
        }
    }

    private AppPicker() {}

    /** {@code closed} runs once the picker is gone, or failed to open. */
    static void show(MainActivity activity, Set<String> current, Consumer<Set<String>> save,
            Runnable closed) {
        activity.toast(activity.getString(R.string.apps_loading));
        activity.async(() -> load(activity), entries -> open(activity, entries, current, save, closed),
                error -> {
                    closed.run();
                    activity.toast(MainActivity.message(error));
                });
    }

    /** Installed apps that can use the network at all, except this one, which always stays in. */
    private static List<Entry> load(Context context) {
        PackageManager manager = context.getPackageManager();
        List<ApplicationInfo> apps = new ArrayList<>();
        try {
            for (PackageInfo info : manager.getInstalledPackages(PackageManager.GET_PERMISSIONS))
                if (info.applicationInfo != null && requests(info, Manifest.permission.INTERNET))
                    apps.add(info.applicationInfo);
        } catch (RuntimeException tooLarge) {
            // Every permission of every package can exceed the binder limit on crowded devices.
            apps.clear();
            for (ApplicationInfo app : manager.getInstalledApplications(0))
                if (manager.checkPermission(Manifest.permission.INTERNET, app.packageName)
                        == PackageManager.PERMISSION_GRANTED) apps.add(app);
        }
        List<Entry> entries = new ArrayList<>();
        for (ApplicationInfo app : apps) {
            if (app.packageName.equals(context.getPackageName())) continue;
            boolean system = (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && (app.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
            entries.add(new Entry(app.packageName, app.loadLabel(manager).toString(), system, app));
        }
        Collator collator = Collator.getInstance();
        entries.sort((a, b) -> collator.compare(a.label, b.label));
        return entries;
    }

    private static boolean requests(PackageInfo info, String permission) {
        if (info.requestedPermissions == null) return false;
        for (String name : info.requestedPermissions) if (permission.equals(name)) return true;
        return false;
    }

    private static void open(MainActivity a, List<Entry> all, Set<String> current,
            Consumer<Set<String>> save, Runnable closed) {
        Set<String> selected = new TreeSet<>(current);
        // Chosen apps first, so the current choice is visible without scrolling.
        List<Entry> ordered = new ArrayList<>(all);
        ordered.sort((x, y) -> Boolean.compare(!selected.contains(x.name), !selected.contains(y.name)));
        List<Entry> shown = new ArrayList<>();
        PackageManager manager = a.getPackageManager();
        // Icons decode off the UI thread, one at a time, into a bounded cache.
        android.util.LruCache<String, Drawable> icons = new android.util.LruCache<>(120);
        java.util.concurrent.ExecutorService iconLoader =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

        LinearLayout root = Ui.vertical(a);
        int pad = Ui.dp(a, 16);
        root.setPadding(pad, Ui.dp(a, 8), pad, 0);
        android.widget.EditText search = Ui.input(a, a.getString(R.string.apps_search), false);
        root.addView(search, Ui.matchWidth());
        Switch system = Ui.switchRow(a, a.getString(R.string.apps_show_system));
        root.addView(system, Ui.matchWidth());
        TextView empty = Ui.text(a, a.getString(R.string.apps_none), 13, R.color.app_on_surface_variant);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, pad, 0, pad);
        root.addView(empty, Ui.matchWidth());
        ListView list = new ListView(a);
        list.setDivider(null);
        int height = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.55f);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));

        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }

            @Override public Object getItem(int position) { return shown.get(position); }

            @Override public long getItemId(int position) { return position; }

            @Override public View getView(int position, View view, ViewGroup parent) {
                if (view == null) view = row(a);
                Entry entry = shown.get(position);
                LinearLayout row = (LinearLayout) view;
                ImageView image = (ImageView) row.getChildAt(0);
                image.setTag(entry.name);
                Drawable icon = icons.get(entry.name);
                image.setImageDrawable(icon);
                if (icon == null) {
                    try {
                        iconLoader.execute(() -> {
                            if (!entry.name.equals(image.getTag())) return; // Scrolled past.
                            Drawable loaded = entry.info.loadIcon(manager);
                            main.post(() -> {
                                icons.put(entry.name, loaded);
                                if (entry.name.equals(image.getTag())) image.setImageDrawable(loaded);
                            });
                        });
                    } catch (java.util.concurrent.RejectedExecutionException ignored) {
                    }
                }
                LinearLayout texts = (LinearLayout) row.getChildAt(1);
                ((TextView) texts.getChildAt(0)).setText(entry.label);
                ((TextView) texts.getChildAt(1)).setText(entry.name);
                ((CheckBox) row.getChildAt(2)).setChecked(selected.contains(entry.name));
                return view;
            }
        };
        list.setAdapter(adapter);
        Runnable filter = () -> {
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            shown.clear();
            for (Entry entry : ordered) {
                if (entry.system && !system.isChecked() && !selected.contains(entry.name)) continue;
                if (!query.isEmpty() && !entry.label.toLowerCase(Locale.ROOT).contains(query)
                        && !entry.name.toLowerCase(Locale.ROOT).contains(query)) continue;
                shown.add(entry);
            }
            empty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
            list.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
            adapter.notifyDataSetChanged();
        };
        list.setOnItemClickListener((parent, view, position, id) -> {
            String name = shown.get(position).name;
            if (!selected.remove(name)) selected.add(name);
            adapter.notifyDataSetChanged();
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable s) { filter.run(); }
        });
        system.setOnCheckedChangeListener((v, checked) -> filter.run());
        filter.run();

        AlertDialog dialog = new AlertDialog.Builder(a)
                .setTitle(R.string.apps_choose)
                .setView(root)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    // Keep choices for apps not installed right now; the VPN skips them.
                    save.accept(Collections.unmodifiableSet(selected));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.apps_clear, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            selected.clear();
            filter.run();
        }));
        a.track(dialog, () -> {
            iconLoader.shutdownNow();
            closed.run();
        });
        dialog.show();
    }

    private static LinearLayout row(Context context) {
        LinearLayout row = Ui.horizontal(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(context, 52));
        row.setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 4));
        ImageView icon = new ImageView(context);
        int size = Ui.dp(context, 36);
        row.addView(icon, new LinearLayout.LayoutParams(size, size));
        LinearLayout texts = Ui.vertical(context);
        texts.setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 8), 0);
        texts.addView(Ui.single(Ui.text(context, "", 14, R.color.app_on_surface)));
        texts.addView(Ui.single(Ui.text(context, "", 11, R.color.app_on_surface_variant)));
        row.addView(texts, Ui.weight(1));
        CheckBox check = new CheckBox(context);
        // The row takes the tap; the box only shows the state.
        check.setClickable(false);
        check.setFocusable(false);
        row.addView(check, Ui.wrap());
        return row;
    }
}
