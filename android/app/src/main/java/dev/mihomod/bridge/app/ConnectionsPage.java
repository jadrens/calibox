package dev.mihomod.bridge.app;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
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

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.mihomod.bridge.R;

/** Active connections, refreshed every second, with per-connection speed and close. */
final class ConnectionsPage extends Page {
    private static final class Conn {
        String id;
        String host;
        String network;
        String type;
        String process;
        String rule;
        /** Logo of the site set when a GeoSite rule matched, else 0. */
        int ruleIcon;
        String chain;
        String source;
        long start;
        long upload;
        long download;
        long uploadSpeed;
        long downloadSpeed;
        JSONObject raw;
    }

    private final List<Conn> all = new ArrayList<>();
    private final List<Conn> shown = new ArrayList<>();
    private final Map<String, long[]> previous = new HashMap<>();
    private final Map<String, Long> starts = new HashMap<>();
    private final Adapter adapter = new Adapter();
    private final Runnable poll = this::poll;
    private TextView summary;
    private TextView empty;
    private Ui.Segmented sorts;
    private ImageView pauseButton;
    private String filter = "";
    private boolean paused;
    private boolean polling;
    private long lastPoll;

    ConnectionsPage(MainActivity activity) { super(activity); }

    @Override String title() { return activity.getString(R.string.nav_connections); }

    @Override int icon() { return R.drawable.ic_nav_connections; }

    @Override View build() {
        LinearLayout column = Ui.vertical(activity);
        EditText search = Ui.input(activity, activity.getString(R.string.conn_filter), false);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}

            @Override public void afterTextChanged(Editable s) {
                filter = s.toString().trim().toLowerCase(Locale.ROOT);
                apply();
            }
        });
        column.addView(search, Ui.margins(Ui.matchWidth(), activity, 16, 4, 16, 8));
        sorts = new Ui.Segmented(activity).options(
                new String[]{"time", "download", "upload", "speed"},
                new String[]{activity.getString(R.string.conn_sort_newest),
                        activity.getString(R.string.conn_sort_download),
                        activity.getString(R.string.conn_sort_upload),
                        activity.getString(R.string.conn_sort_speed)}).listener(value -> {
                    Prefs.get(activity).edit().putString(Prefs.CONNECTION_SORT, value).apply();
                    apply();
                });
        sorts.select(Prefs.get(activity).getString(Prefs.CONNECTION_SORT, "time"));
        column.addView(sorts, Ui.margins(Ui.matchWidth(), activity, 16, 0, 16, 6));
        summary = Ui.text(activity, "", 12, R.color.app_on_surface_variant);
        column.addView(summary, Ui.margins(Ui.matchWidth(), activity, 20, 2, 16, 4));
        empty = Ui.text(activity, "", 14, R.color.app_on_surface_variant);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, Ui.dp(activity, 48), 0, 0);
        column.addView(empty, Ui.matchWidth());
        ListView list = new ListView(activity);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        int pad = Ui.dp(activity, 16);
        list.setPadding(pad, 0, pad, pad);
        activity.floatAbove(list);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> details(shown.get(position)));
        column.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return column;
    }

    @Override void addActions(LinearLayout bar) {
        pauseButton = Ui.iconButton(activity, paused ? R.drawable.ic_play : R.drawable.ic_pause,
                activity.getString(R.string.conn_pause));
        pauseButton.setOnClickListener(v -> {
            paused = !paused;
            pauseButton.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
            activity.toast(activity.getString(paused ? R.string.conn_paused : R.string.conn_resumed));
        });
        ImageView closeAll = Ui.iconButton(activity, R.drawable.ic_delete,
                activity.getString(R.string.conn_close_all));
        closeAll.setOnClickListener(v -> closeAll());
        bar.addView(pauseButton);
        bar.addView(closeAll);
    }

    @Override void onShow() {
        activity.main.removeCallbacks(poll);
        activity.main.post(poll);
    }

    @Override void onHide() { activity.main.removeCallbacks(poll); }

    private void poll() {
        if (!activity.isActive(this)) return;
        activity.main.postDelayed(poll, 1000);
        if (paused || polling) return;
        polling = true;
        Controller api = activity.api();
        activity.async(() -> api.json("/connections"), value -> {
            polling = false;
            bind(value);
        }, e -> {
            polling = false;
            all.clear();
            apply();
            summary.setText("");
            empty.setText(activity.getString(R.string.conn_read_failed, MainActivity.message(e)));
            empty.setVisibility(View.VISIBLE);
        });
    }

    private void bind(JSONObject value) {
        long now = System.currentTimeMillis();
        double seconds = lastPoll == 0 ? 1 : Math.max(0.2, (now - lastPoll) / 1000.0);
        lastPoll = now;
        all.clear();
        Map<String, long[]> next = new HashMap<>();
        // mihomo sends "connections": null when there are none.
        JSONArray list = value.optJSONArray("connections");
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                Conn conn = parse(item);
                long[] before = previous.get(conn.id);
                if (before != null) {
                    conn.downloadSpeed = Math.max(0, (long) ((conn.download - before[0]) / seconds));
                    conn.uploadSpeed = Math.max(0, (long) ((conn.upload - before[1]) / seconds));
                }
                next.put(conn.id, new long[]{conn.download, conn.upload});
                all.add(conn);
            }
        }
        previous.clear();
        previous.putAll(next);
        starts.keySet().retainAll(next.keySet());
        summary.setText(activity.getResources().getQuantityString(R.plurals.conn_summary,
                all.size(), all.size(), Ui.bytes(value.optLong("downloadTotal")),
                Ui.bytes(value.optLong("uploadTotal"))));
        apply();
    }

    private Conn parse(JSONObject item) {
        Conn conn = new Conn();
        conn.raw = item;
        conn.id = item.optString("id");
        JSONObject meta = item.optJSONObject("metadata");
        if (meta == null) meta = new JSONObject();
        String host = meta.optString("host");
        if (host.isEmpty()) host = meta.optString("sniffHost");
        if (host.isEmpty()) host = meta.optString("destinationIP");
        String port = meta.optString("destinationPort");
        conn.host = port.isEmpty() ? host : host + ":" + port;
        conn.network = meta.optString("network").toUpperCase(Locale.ROOT);
        conn.type = meta.optString("type");
        conn.process = meta.optString("process");
        if (conn.process.isEmpty()) {
            String path = meta.optString("processPath");
            conn.process = path.substring(path.lastIndexOf('/') + 1);
        }
        conn.source = meta.optString("sourceIP");
        String payload = item.optString("rulePayload");
        conn.rule = item.optString("rule") + (payload.isEmpty() ? "" : "(" + payload + ")");
        conn.ruleIcon = "GeoSite".equalsIgnoreCase(item.optString("rule")) && !payload.isEmpty()
                ? Brands.geosite(payload) : 0;
        JSONArray chains = item.optJSONArray("chains");
        conn.chain = chains != null && chains.length() > 0 ? chains.optString(0) : "";
        conn.upload = item.optLong("upload");
        conn.download = item.optLong("download");
        Long start = starts.get(conn.id);
        if (start == null) {
            try {
                start = java.time.OffsetDateTime.parse(item.optString("start"))
                        .toInstant().toEpochMilli();
            } catch (Exception e) {
                start = System.currentTimeMillis();
            }
            starts.put(conn.id, start);
        }
        conn.start = start;
        return conn;
    }

    private void apply() {
        shown.clear();
        for (Conn conn : all) {
            if (!filter.isEmpty()) {
                String haystack = (conn.host + " " + conn.process + " " + conn.rule + " "
                        + conn.chain + " " + conn.source).toLowerCase(Locale.ROOT);
                if (!haystack.contains(filter)) continue;
            }
            shown.add(conn);
        }
        String sort = sorts == null ? "time" : sorts.selected();
        if ("download".equals(sort)) Collections.sort(shown, (a, b) -> Long.compare(b.download, a.download));
        else if ("upload".equals(sort)) Collections.sort(shown, (a, b) -> Long.compare(b.upload, a.upload));
        else if ("speed".equals(sort)) Collections.sort(shown, (a, b) -> Long.compare(
                b.downloadSpeed + b.uploadSpeed, a.downloadSpeed + a.uploadSpeed));
        else Collections.sort(shown, (a, b) -> Long.compare(b.start, a.start));
        if (empty != null) {
            empty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
            empty.setText(all.isEmpty() ? R.string.conn_none : R.string.conn_no_match);
        }
        adapter.notifyDataSetChanged();
    }

    private void close(String id) {
        Controller api = activity.api();
        activity.async(() -> api.send("DELETE", "/connections/" + Controller.encode(id), null),
                r -> {
                    Iterator<Conn> it = all.iterator();
                    while (it.hasNext()) if (it.next().id.equals(id)) it.remove();
                    apply();
                });
    }

    private void closeAll() {
        new AlertDialog.Builder(activity)
                .setTitle(R.string.conn_close_all)
                .setMessage(activity.getResources().getQuantityString(
                        R.plurals.conn_close_all_message, all.size(), all.size()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.conn_disconnect, (d, w) -> {
                    Controller api = activity.api();
                    activity.async(() -> api.send("DELETE", "/connections", null), r -> {
                        all.clear();
                        apply();
                        activity.toast(activity.getString(R.string.conn_closed_all));
                    });
                })
                .show();
    }

    private void details(Conn conn) {
        StringBuilder text = new StringBuilder();
        JSONObject meta = conn.raw.optJSONObject("metadata");
        if (meta != null) {
            Iterator<String> keys = meta.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                String value = meta.optString(key);
                if (!value.isEmpty() && !value.equals("0")) text.append(key).append(": ").append(value).append('\n');
            }
        }
        text.append("rule: ").append(conn.rule).append('\n');
        JSONArray chains = conn.raw.optJSONArray("chains");
        if (chains != null) {
            List<String> hops = new ArrayList<>();
            for (int i = chains.length() - 1; i >= 0; i--) hops.add(chains.optString(i));
            text.append("chains: ").append(android.text.TextUtils.join(" › ", hops)).append('\n');
        }
        text.append("download: ").append(Ui.bytes(conn.download)).append('\n');
        text.append("upload: ").append(Ui.bytes(conn.upload)).append('\n');
        text.append("duration: ").append(Ui.elapsed(activity, System.currentTimeMillis() - conn.start));
        TextView body = Ui.mono(activity, text.toString().trim(), 12);
        body.setTextIsSelectable(true);
        int pad = Ui.dp(activity, 20);
        body.setPadding(pad, Ui.dp(activity, 8), pad, 0);
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.addView(body);
        new AlertDialog.Builder(activity)
                .setTitle(conn.host)
                .setView(scroll)
                .setNegativeButton(R.string.conn_dismiss, null)
                .setPositiveButton(R.string.conn_close_one, (d, w) -> close(conn.id))
                .show();
    }

    private static final class Holder {
        TextView host;
        TextView time;
        TextView network;
        TextView process;
        TextView totals;
        ImageView ruleIcon;
        TextView chain;
        TextView speed;
        ImageView close;
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }

        @Override public Object getItem(int position) { return shown.get(position); }

        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convert, ViewGroup parent) {
            Holder holder;
            if (convert == null) {
                holder = new Holder();
                LinearLayout outer = Ui.vertical(activity);
                // The close button is focusable, which would otherwise swallow row clicks.
                outer.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                outer.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 4));
                outer.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                LinearLayout card = Ui.vertical(activity);
                int pad = Ui.dp(activity, 12);
                card.setPadding(Ui.dp(activity, 14), pad, Ui.dp(activity, 4), pad);
                card.setBackground(Ui.rounded(Ui.color(activity, R.color.app_surface),
                        Ui.dp(activity, 20)));
                LinearLayout first = Ui.horizontal(activity);
                holder.host = Ui.single(Ui.text(activity, "", 14, R.color.app_on_surface));
                holder.host.setTypeface(Typeface.DEFAULT_BOLD);
                first.addView(holder.host, Ui.weight(1));
                holder.time = Ui.text(activity, "", 11, R.color.app_on_surface_variant);
                first.addView(holder.time, Ui.margins(Ui.wrap(), activity, 8, 0, 0, 0));
                holder.close = Ui.iconButton(activity, R.drawable.ic_close,
                        activity.getString(R.string.conn_disconnect));
                first.addView(holder.close);
                card.addView(first, Ui.matchWidth());
                LinearLayout second = Ui.horizontal(activity);
                holder.network = Ui.chip(activity, "",
                        Ui.color(activity, R.color.app_on_primary_container),
                        Ui.color(activity, R.color.app_primary_container));
                second.addView(holder.network);
                holder.process = Ui.single(Ui.text(activity, "", 12, R.color.app_on_surface_variant));
                second.addView(holder.process, Ui.margins(Ui.weight(1), activity, 8, 0, 0, 0));
                holder.totals = Ui.text(activity, "", 12, R.color.app_on_surface_variant);
                second.addView(holder.totals, Ui.margins(Ui.wrap(), activity, 8, 0, 10, 0));
                card.addView(second, Ui.matchWidth());
                LinearLayout third = Ui.horizontal(activity);
                holder.ruleIcon = new ImageView(activity);
                third.addView(holder.ruleIcon, Ui.margins(new LinearLayout.LayoutParams(
                        Ui.dp(activity, 14), Ui.dp(activity, 14)), activity, 0, 0, 6, 0));
                holder.chain = Ui.single(Ui.text(activity, "", 12, R.color.app_on_surface_variant));
                third.addView(holder.chain, Ui.weight(1));
                holder.speed = Ui.text(activity, "", 12, R.color.app_download);
                holder.speed.setTypeface(Typeface.DEFAULT_BOLD);
                third.addView(holder.speed, Ui.margins(Ui.wrap(), activity, 8, 0, 10, 0));
                card.addView(third, Ui.margins(Ui.matchWidth(), activity, 0, 4, 0, 0));
                outer.addView(card, Ui.matchWidth());
                outer.setTag(holder);
                convert = outer;
            } else {
                holder = (Holder) convert.getTag();
            }
            Conn conn = shown.get(position);
            holder.host.setText(conn.host);
            holder.time.setText(Ui.elapsed(activity, System.currentTimeMillis() - conn.start));
            holder.network.setText(conn.network + (conn.type.isEmpty() ? "" : " · " + conn.type));
            holder.process.setText(conn.process);
            holder.totals.setText("↓ " + Ui.bytes(conn.download) + "  ↑ " + Ui.bytes(conn.upload));
            holder.ruleIcon.setImageResource(conn.ruleIcon);
            holder.ruleIcon.setVisibility(conn.ruleIcon == 0 ? View.GONE : View.VISIBLE);
            holder.chain.setText(conn.rule.isEmpty() ? conn.chain : conn.rule + " › " + conn.chain);
            long speed = conn.downloadSpeed + conn.uploadSpeed;
            holder.speed.setText(speed > 0 ? "↓ " + Ui.rate(conn.downloadSpeed) + " ↑ "
                    + Ui.rate(conn.uploadSpeed) : "");
            holder.close.setOnClickListener(v -> close(conn.id));
            return convert;
        }
    }
}
