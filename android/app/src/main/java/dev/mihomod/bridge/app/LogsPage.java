package dev.mihomod.bridge.app;

import android.graphics.Typeface;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;

/** Streams /logs; newest entries first, capped so long sessions stay light. */
final class LogsPage extends Page {
    private static final int LIMIT = 1500;
    /** Written by mihomod from the kernel's stdout (root mode). */
    private static final String ROOT_LOG = "/data/adb/mihomo/mihomo.log";
    /** logrus text lines: time="2026-11-08T10:41:24.1+08:00" level=info msg="..." */
    private static final Pattern LOG_LINE = Pattern.compile(
            "^time=\"[^\"]*T(\\d{2}:\\d{2}:\\d{2})[^\"]*\" level=(\\w+) msg=\"(.*)\"$");

    private static final class Entry {
        final String time;
        final String level;
        final String payload;

        Entry(String time, String level, String payload) {
            this.time = time;
            this.level = level;
            this.payload = payload;
        }
    }

    private final LinkedList<Entry> entries = new LinkedList<>();
    private final List<Entry> pending = new ArrayList<>();
    private final List<Entry> shown = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
    private final Runnable flush = this::flush;
    private Closeable stream;
    private String streamKey;
    private boolean paused;
    private String filter = "";
    private TextView empty;
    private ImageView pauseButton;

    LogsPage(MainActivity activity) { super(activity); }

    @Override String title() { return activity.getString(R.string.nav_logs); }

    @Override int icon() { return R.drawable.ic_nav_logs; }

    @Override View build() {
        LinearLayout column = Ui.vertical(activity);
        Ui.Segmented levels = new Ui.Segmented(activity).options(
                new String[]{"debug", "info", "warning", "error"},
                new String[]{"Debug", "Info", "Warning", "Error"}).listener(value -> {
                    Prefs.get(activity).edit().putString(Prefs.LOG_LEVEL, value).apply();
                    // Entries of the old level would otherwise stay mixed into the new view.
                    entries.clear();
                    synchronized (pending) {
                        pending.clear();
                    }
                    apply();
                    restart();
                });
        levels.select(level());
        column.addView(levels, Ui.margins(Ui.matchWidth(), activity, 16, 4, 16, 8));
        EditText search = Ui.input(activity, activity.getString(R.string.logs_filter), false);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}

            @Override public void afterTextChanged(Editable s) {
                filter = s.toString().trim().toLowerCase(Locale.ROOT);
                apply();
            }
        });
        column.addView(search, Ui.margins(Ui.matchWidth(), activity, 16, 0, 16, 6));
        empty = Ui.text(activity, activity.getString(R.string.logs_waiting), 14,
                R.color.app_on_surface_variant);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, Ui.dp(activity, 48), 0, 0);
        column.addView(empty, Ui.matchWidth());
        ListView list = new ListView(activity);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        int pad = Ui.dp(activity, 16);
        list.setPadding(pad, 0, pad, pad);
        list.setAdapter(adapter);
        column.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return column;
    }

    @Override void addActions(LinearLayout bar) {
        pauseButton = Ui.iconButton(activity, paused ? R.drawable.ic_play : R.drawable.ic_pause,
                activity.getString(R.string.logs_pause));
        pauseButton.setOnClickListener(v -> {
            paused = !paused;
            pauseButton.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
            if (!paused) flush();
        });
        ImageView load = Ui.iconButton(activity, R.drawable.ic_refresh,
                activity.getString(R.string.logs_load_file));
        load.setOnClickListener(v -> loadFile());
        ImageView clear = Ui.iconButton(activity, R.drawable.ic_delete,
                activity.getString(R.string.logs_clear));
        clear.setOnClickListener(v -> {
            entries.clear();
            synchronized (pending) {
                pending.clear();
            }
            apply();
        });
        bar.addView(load);
        bar.addView(pauseButton);
        bar.addView(clear);
    }

    /**
     * Shows the tail of the kernel's log file as a snapshot and pauses the live stream, so it
     * works even when the controller's /logs stream does not.
     */
    private void loadFile() {
        boolean vpn = VpnCore.vpnMode(activity);
        File vpnLog = VpnCore.log(activity);
        activity.async(() -> vpn ? tail(vpnLog) : rootTail(), text -> {
            List<Entry> loaded = parse(text);
            paused = true;
            if (pauseButton != null) pauseButton.setImageResource(R.drawable.ic_play);
            synchronized (pending) {
                pending.clear();
            }
            entries.clear();
            for (Entry entry : loaded) entries.addFirst(entry);
            while (entries.size() > LIMIT) entries.removeLast();
            apply();
            activity.toast(loaded.isEmpty() ? activity.getString(R.string.logs_file_empty)
                    : activity.getString(R.string.logs_file_loaded, loaded.size()));
        }, e -> activity.toast(activity.getString(R.string.logs_file_failed,
                MainActivity.message(e))));
    }

    private static String rootTail() throws IOException {
        Root.Result result = Root.run("[ -f " + ROOT_LOG + " ] && tail -n " + LIMIT + " "
                + ROOT_LOG, 15);
        // A missing file (exit 1, no output) just means nothing was written yet.
        if (!result.ok() && !result.output.trim().isEmpty())
            throw new IOException(result.output.trim());
        return result.output;
    }

    /** Last 512 KiB of the file, which covers LIMIT lines of typical length. */
    private static String tail(File file) throws IOException {
        if (!file.isFile()) return "";
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            long start = Math.max(0, input.length() - 512 * 1024);
            byte[] bytes = new byte[(int) (input.length() - start)];
            input.seek(start);
            input.readFully(bytes);
            String text = new String(bytes, StandardCharsets.UTF_8);
            // Drop the partial first line when the window starts mid-file.
            if (start > 0) text = text.substring(text.indexOf('\n') + 1);
            return text;
        }
    }

    private static List<Entry> parse(String text) {
        List<Entry> result = new ArrayList<>();
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            Matcher match = LOG_LINE.matcher(line);
            if (match.matches()) {
                result.add(new Entry(match.group(1), match.group(2), unescape(match.group(3))));
            } else {
                result.add(new Entry("", "", line));
            }
        }
        int extra = result.size() - LIMIT;
        return extra > 0 ? result.subList(extra, result.size()) : result;
    }

    private static String unescape(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(++i);
                out.append(next == 'n' ? '\n' : next == 't' ? '\t' : next);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private String level() { return Prefs.get(activity).getString(Prefs.LOG_LEVEL, "info"); }

    @Override void onShow() {
        Controller api = activity.api();
        String key = api.describe() + "|" + api.secret + "|" + level();
        if (stream != null && key.equals(streamKey)) return;
        restart();
    }

    @Override void onHide() {
        // The stream only lives while the tab is visible; the buffer survives.
        stop();
    }

    @Override void onEndpointChanged() {
        if (activity.isActive(this)) restart();
    }

    private void restart() {
        stop();
        Controller api = activity.api();
        streamKey = api.describe() + "|" + api.secret + "|" + level();
        // mihomo sends no response until the first entry of this level, so a quiet level gives
        // no sign of success; drop the failure note from the previous attempt instead.
        if (empty != null && entries.isEmpty()) empty.setText(R.string.logs_waiting);
        stream = api.stream("/logs?level=" + level(), 0, line -> {
            try {
                JSONObject value = new JSONObject(line);
                Entry entry = new Entry(clock.format(new Date()), value.optString("type"),
                        value.optString("payload"));
                synchronized (pending) {
                    pending.add(entry);
                }
                activity.main.removeCallbacks(flush);
                activity.main.postDelayed(flush, 250);
            } catch (Exception ignored) {
            }
        }, () -> activity.main.post(() -> {
            if (!activity.isActive(this)) return;
            stream = null;
            if (entries.isEmpty()) empty.setText(R.string.logs_stream_failed);
            activity.main.postDelayed(() -> {
                if (activity.isActive(this) && stream == null) restart();
            }, 3000);
        }));
    }

    private void stop() {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
            }
        }
        stream = null;
    }

    private void flush() {
        if (paused) return;
        synchronized (pending) {
            for (Entry entry : pending) entries.addFirst(entry);
            pending.clear();
        }
        while (entries.size() > LIMIT) entries.removeLast();
        apply();
    }

    private void apply() {
        shown.clear();
        for (Entry entry : entries) {
            if (filter.isEmpty() || entry.payload.toLowerCase(Locale.ROOT).contains(filter)
                    || entry.level.contains(filter))
                shown.add(entry);
        }
        if (empty != null) {
            empty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
            if (shown.isEmpty())
                empty.setText(entries.isEmpty() ? R.string.logs_waiting : R.string.logs_no_match);
        }
        adapter.notifyDataSetChanged();
    }

    private int levelColor(String level) {
        switch (level) {
            case "error":
                return Ui.color(activity, R.color.app_error);
            case "warning":
                return Ui.color(activity, R.color.app_warn);
            case "debug":
                return Ui.color(activity, R.color.app_on_surface_variant);
            default:
                return Ui.color(activity, R.color.app_primary);
        }
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }

        @Override public Object getItem(int position) { return shown.get(position); }

        @Override public long getItemId(int position) { return position; }

        @Override public boolean isEnabled(int position) { return false; }

        @Override public View getView(int position, View convert, ViewGroup parent) {
            TextView view;
            if (convert instanceof TextView) {
                view = (TextView) convert;
            } else {
                view = Ui.text(activity, "", 12, R.color.app_on_surface);
                view.setTextIsSelectable(false);
                view.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                view.setPadding(Ui.dp(activity, 4), Ui.dp(activity, 6), Ui.dp(activity, 4),
                        Ui.dp(activity, 6));
            }
            Entry entry = shown.get(position);
            SpannableStringBuilder text = new SpannableStringBuilder();
            text.append(entry.time).append("  ");
            text.setSpan(new ForegroundColorSpan(Ui.color(activity, R.color.app_on_surface_variant)),
                    0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            int start = text.length();
            text.append(entry.level.toUpperCase(Locale.ROOT));
            text.setSpan(new ForegroundColorSpan(levelColor(entry.level)), start, text.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.append("  ").append(entry.payload);
            view.setText(text);
            view.setBackgroundColor(position % 2 == 0 ? 0 : Ui.color(activity, R.color.app_surface));
            return view;
        }
    }
}
