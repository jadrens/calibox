package dev.mihomod.bridge.app;

import android.animation.ValueAnimator;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.mihomod.bridge.R;

/** Proxy groups, the nodes in them, and proxy providers, as in the web dashboard. */
final class ProxiesPage extends Page {
    private static final List<String> BUILTIN = Arrays.asList("Direct", "Reject", "RejectDrop",
            "Pass", "Compatible", "Selector", "URLTest", "Fallback", "LoadBalance", "Relay",
            "Unknown");
    private static final List<String> NO_LATENCY = Arrays.asList("Reject", "RejectDrop", "Pass");
    private static final List<String> SELECTABLE = Arrays.asList("Selector", "URLTest", "Fallback");
    // A trailing [abc] puts the group into drawer abc, like the web dashboard.
    private static final Pattern DRAWER = Pattern.compile("^(.*\\S)\\s*\\[([^\\[\\]]+)]$");

    static final class Proxy {
        String name;
        String type;
        String now = "";
        String fixed = "";
        String testUrl = "";
        String provider = "";
        // Empty unless the node dials out through another proxy.
        String dialer = "";
        List<String> all;
        boolean udp;
        boolean hidden;
        int history = -1;
        final Map<String, Integer> extra = new HashMap<>();
    }

    static final class Provider {
        String name;
        String vehicle;
        String updatedAt;
        final List<String> proxies = new ArrayList<>();
        long upload;
        long download;
        long total;
        long expire;
    }

    private static final int DRAWER_ROW = 0;
    private static final int GROUP_ROW = 1;
    private static final int NODES_ROW = 2;
    private static final int SECTION_ROW = 3;
    private static final int PROVIDER_ROW = 4;
    private static final int MESSAGE_ROW = 5;

    private static final class Row {
        final int kind;
        final String key;
        String label;
        String group;
        String[] nodes;
        // Base node to the explicitly tagged relay variants folded into it.
        Map<String, List<String>> variants;
        int depth;
        int count;
        boolean open;
        Provider provider;

        Row(int kind, String key) {
            this.kind = kind;
            this.key = key;
        }
    }

    private final Map<String, Proxy> proxies = new HashMap<>();
    private final List<String> groups = new ArrayList<>();
    private final List<Provider> providers = new ArrayList<>();
    private final Set<String> landingNodes = new HashSet<>();
    private final Map<String, Integer> tested = new HashMap<>();
    private final Set<String> testing = new HashSet<>();
    // When each single-node result arrived, so its cells can animate it in.
    private final Map<String, Long> revealed = new HashMap<>();
    private final Map<String, SelectionQueue> selections = new HashMap<>();
    private final Map<String, Set<String>> groupTestNodes = new HashMap<>();
    private volatile int contextVersion;
    private int loadVersion;
    private final Set<String> expanded = new HashSet<>();
    // Search expands matches temporarily, without overwriting the saved fold state.
    private final Set<String> searchCollapsed = new HashSet<>();
    private final List<Row> rows = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private String filter = "";
    private String message;
    private int columns = 2;
    private boolean loading;
    private PullToRefresh pullToRefresh;
    private ImageView sortButton;
    private ImageView hideButton;
    private PopupWindow menu;
    private Runnable menuBinder;

    ProxiesPage(MainActivity activity) {
        super(activity);
        message = activity.getString(R.string.loading);
        expanded.addAll(Prefs.get(activity).getStringSet(Prefs.EXPANDED, Collections.emptySet()));
    }

    @Override String title() { return activity.getString(R.string.nav_proxies); }

    @Override int icon() { return R.drawable.ic_nav_proxies; }

    @Override View build() {
        LinearLayout column = Ui.vertical(activity);
        int pad = Ui.dp(activity, 16);
        Ui.SearchBar search = new Ui.SearchBar(activity, activity.getString(R.string.proxies_search))
                .listener(text -> {
                    filter = text;
                    searchCollapsed.clear();
                    rebuild();
                });
        column.addView(search, Ui.margins(Ui.matchWidth(), activity, 16, 6, 16, 8));
        ListView list = new ListView(activity);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(pad, 0, pad, pad);
        activity.floatAbove(list);
        list.setAdapter(adapter);
        pullToRefresh = new PullToRefresh(list);
        column.addView(pullToRefresh, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return column;
    }

    private final class PullToRefresh extends FrameLayout {
        private final ListView list;
        private final ProgressBar indicator;
        private final int touchSlop;
        private final int threshold;
        private float downX;
        private float downY;
        private float distance;
        private boolean canPull;
        private boolean dragging;
        private boolean refreshing;

        PullToRefresh(ListView list) {
            super(activity);
            this.list = list;
            touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
            threshold = Ui.dp(activity, 72);
            addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            indicator = new ProgressBar(activity, null, android.R.attr.progressBarStyleSmall);
            indicator.setIndeterminateTintList(ColorStateList.valueOf(
                    Ui.color(activity, R.color.app_primary)));
            int size = Ui.dp(activity, 36);
            indicator.setBackground(Ui.rounded(Ui.color(activity, R.color.app_surface), size / 2f));
            int pad = Ui.dp(activity, 8);
            indicator.setPadding(pad, pad, pad, pad);
            Ui.elevate(indicator, 3);
            indicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            indicator.setVisibility(INVISIBLE);
            addView(indicator, new LayoutParams(size, size, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    dragging = false;
                    canPull = !loading && !list.canScrollVertically(-1);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!canPull) break;
                    float dx = Math.abs(event.getX() - downX);
                    float dy = event.getY() - downY;
                    if (Math.max(dx, Math.abs(dy)) <= touchSlop) break;
                    // Decide once the gesture has a direction so sideways swipes reach the pager.
                    canPull = false;
                    if (dy > dx && !loading && !list.canScrollVertically(-1)) {
                        dragging = true;
                        updatePull(event.getY());
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    canPull = false;
                    break;
                default:
                    break;
            }
            return false;
        }

        // This view consumes a drag only. The toolbar button provides the accessible action.
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!dragging) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    updatePull(event.getY());
                    return true;
                case MotionEvent.ACTION_UP:
                    updatePull(event.getY());
                    endPull(distance >= threshold);
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    endPull(false);
                    return true;
                default:
                    return true;
            }
        }

        private void updatePull(float y) {
            distance = Math.max(0, y - downY - touchSlop);
            float progress = Math.min(1, distance / threshold);
            indicator.setTranslationY(progress * Ui.dp(activity, 14));
            indicator.setAlpha(progress);
            indicator.setVisibility(distance > 0 ? VISIBLE : INVISIBLE);
        }

        private void endPull(boolean refresh) {
            dragging = false;
            if (refresh) refreshProxies();
            if (!refreshing) indicator.setVisibility(INVISIBLE);
        }

        void setRefreshing(boolean refreshing) {
            if (this.refreshing == refreshing) return;
            this.refreshing = refreshing;
            indicator.setTranslationY(Ui.dp(activity, 14));
            indicator.setAlpha(1);
            indicator.setVisibility(refreshing ? VISIBLE : INVISIBLE);
        }
    }

    @Override void addActions(LinearLayout bar) {
        sortButton = Ui.iconButton(activity, R.drawable.ic_sort,
                activity.getString(R.string.proxies_sort));
        sortButton.setOnClickListener(v -> cycleSort());
        hideButton = Ui.iconButton(activity, R.drawable.ic_visibility_off,
                activity.getString(R.string.proxies_hide_dead));
        hideButton.setOnClickListener(v -> {
            SharedPreferences prefs = Prefs.get(activity);
            boolean hide = !prefs.getBoolean(Prefs.HIDE_DEAD, false);
            prefs.edit().putBoolean(Prefs.HIDE_DEAD, hide).apply();
            activity.toast(activity.getString(hide ? R.string.proxies_hidden : R.string.proxies_show_all));
            tintToolbar();
            rebuild();
        });
        ImageView refresh = Ui.iconButton(activity, R.drawable.ic_refresh,
                activity.getString(R.string.refresh));
        refresh.setOnClickListener(v -> refreshProxies());
        bar.addView(sortButton);
        bar.addView(hideButton);
        bar.addView(refresh);
        tintToolbar();
    }

    private void tintToolbar() {
        if (hideButton == null) return;
        boolean hide = Prefs.get(activity).getBoolean(Prefs.HIDE_DEAD, false);
        hideButton.setImageTintList(android.content.res.ColorStateList.valueOf(Ui.color(activity,
                hide ? R.color.app_primary : R.color.app_on_surface_variant)));
        boolean sorted = !sort().equals("natural");
        sortButton.setImageTintList(android.content.res.ColorStateList.valueOf(Ui.color(activity,
                sorted ? R.color.app_primary : R.color.app_on_surface_variant)));
    }

    private String sort() { return Prefs.get(activity).getString(Prefs.PROXY_SORT, "natural"); }

    private void cycleSort() {
        String next;
        int label;
        switch (sort()) {
            case "natural":
                next = "name";
                label = R.string.proxies_sort_name;
                break;
            case "name":
                next = "latency";
                label = R.string.proxies_sort_latency;
                break;
            default:
                next = "natural";
                label = R.string.proxies_sort_natural;
        }
        Prefs.get(activity).edit().putString(Prefs.PROXY_SORT, next).apply();
        activity.toast(activity.getString(label));
        tintToolbar();
        rebuild();
    }

    @Override void onShow() {
        // Display preferences can change while this page's views are kept alive.
        rebuild();
        load();
    }

    @Override void onHide() {
        if (menu != null) menu.dismiss();
    }

    private void refreshProxies() {
        if (loading || switching() || !activity.isActive(this)) return;
        onEndpointChanged();
        if (loading && pullToRefresh != null) pullToRefresh.setRefreshing(true);
    }

    @Override void onEndpointChanged() {
        contextVersion++;
        loadVersion++;
        finishLoading();
        tested.clear();
        testing.clear();
        groupTestNodes.clear();
        revealed.clear();
        selections.clear();
        proxies.clear();
        groups.clear();
        providers.clear();
        landingNodes.clear();
        if (menu != null) menu.dismiss();
        message = activity.getString(R.string.loading);
        if (activity.isActive(this)) load();
    }

    private void load() {
        if (loading || switching()) return;
        loading = true;
        int version = ++loadVersion;
        Controller api = activity.api();
        activity.async(() -> new JSONObject[]{api.json("/proxies"), providersOrEmpty(api)},
                values -> {
                    if (version != loadVersion) return;
                    finishLoading();
                    parse(values[0], values[1]);
                    message = groups.isEmpty() ? activity.getString(R.string.proxies_none) : null;
                    rebuild();
                }, e -> {
                    if (version != loadVersion) return;
                    finishLoading();
                    message = activity.getString(R.string.proxies_read_failed, MainActivity.message(e));
                    rebuild();
                });
    }

    private void finishLoading() {
        loading = false;
        if (pullToRefresh != null) pullToRefresh.setRefreshing(false);
    }

    // Cores without provider support answer 404; that is not an error for this page.
    private static JSONObject providersOrEmpty(Controller api) {
        try {
            return api.json("/providers/proxies");
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void parse(JSONObject proxiesJson, JSONObject providersJson) {
        proxies.clear();
        groups.clear();
        providers.clear();
        JSONObject map = proxiesJson.optJSONObject("proxies");
        List<String> globalOrder = null;
        if (map != null) {
            Iterator<String> keys = map.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Proxy proxy = parseProxy(map.optJSONObject(key), key);
                proxies.put(key, proxy);
                if (proxy.all != null) {
                    if (!proxy.hidden) groups.add(key);
                    if (key.equals("GLOBAL")) globalOrder = new ArrayList<>(proxy.all);
                }
            }
        }
        if (globalOrder != null) {
            globalOrder.add("GLOBAL");
            final List<String> order = globalOrder;
            Collections.sort(groups, (a, b) -> Integer.compare(order.indexOf(a), order.indexOf(b)));
        }
        JSONObject providerMap = providersJson.optJSONObject("providers");
        if (providerMap == null) {
            indexLandings();
            return;
        }
        Iterator<String> keys = providerMap.keys();
        while (keys.hasNext()) {
            JSONObject value = providerMap.optJSONObject(keys.next());
            if (value == null) continue;
            Provider provider = new Provider();
            provider.name = value.optString("name");
            provider.vehicle = value.optString("vehicleType");
            if (provider.name.equals("default") || provider.vehicle.equals("Compatible")) continue;
            provider.updatedAt = value.optString("updatedAt", "");
            JSONArray list = value.optJSONArray("proxies");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item == null) continue;
                    String name = item.optString("name");
                    Proxy proxy = proxies.get(name);
                    if (proxy == null) {
                        proxy = parseProxy(item, name);
                        proxies.put(name, proxy);
                    }
                    proxy.provider = provider.name;
                    provider.proxies.add(name);
                }
            }
            JSONObject sub = value.optJSONObject("subscriptionInfo");
            if (sub != null) {
                provider.upload = sub.optLong("Upload");
                provider.download = sub.optLong("Download");
                provider.total = sub.optLong("Total");
                provider.expire = sub.optLong("Expire");
            }
            providers.add(provider);
        }
        indexLandings();
    }

    private void indexLandings() {
        landingNodes.clear();
        for (String name : proxies.keySet()) {
            String base = RelayNames.base(name);
            if (base != null) landingNodes.add(base);
        }
    }

    private static Proxy parseProxy(JSONObject value, String name) {
        Proxy proxy = new Proxy();
        proxy.name = name;
        if (value == null) {
            proxy.type = "Unknown";
            return proxy;
        }
        proxy.type = value.optString("type", "Unknown");
        proxy.now = value.optString("now", "");
        proxy.fixed = value.optString("fixed", "");
        proxy.testUrl = value.optString("testUrl", "");
        proxy.udp = value.optBoolean("udp");
        proxy.hidden = value.optBoolean("hidden");
        proxy.dialer = value.optString("dialer-proxy", "");
        JSONArray all = value.optJSONArray("all");
        if (all != null) {
            proxy.all = new ArrayList<>();
            for (int i = 0; i < all.length(); i++) proxy.all.add(all.optString(i));
        }
        proxy.history = lastDelay(value.optJSONArray("history"));
        JSONObject extra = value.optJSONObject("extra");
        if (extra != null) {
            Iterator<String> urls = extra.keys();
            while (urls.hasNext()) {
                String url = urls.next();
                JSONObject entry = extra.optJSONObject(url);
                if (entry != null) proxy.extra.put(url, lastDelay(entry.optJSONArray("history")));
            }
        }
        return proxy;
    }

    private static int lastDelay(JSONArray history) {
        if (history == null || history.length() == 0) return -1;
        JSONObject last = history.optJSONObject(history.length() - 1);
        return last == null ? -1 : last.optInt("delay", -1);
    }

    /** -1 unknown, 0 failed, otherwise milliseconds; groups show their selected member. */
    private int delay(String group, String name, int depth) {
        if (depth > 8) return -1;
        String url = effectiveTestUrl(group, name);
        String leaf = leafOf(name);
        Integer value = tested.get(LatencyResults.key(url, leaf));
        if (value != null) return value;
        Proxy proxy = proxies.get(leaf);
        if (proxy == null) return -1;
        Integer extra = proxy.extra.get(url);
        if (extra != null && extra >= 0) return extra;
        return proxy.extra.isEmpty() ? proxy.history : -1;
    }

    private boolean isLeaf(String name) {
        Proxy proxy = proxies.get(name);
        return proxy != null && proxy.all == null && !BUILTIN.contains(proxy.type);
    }

    private String[] segments() {
        List<String> out = new ArrayList<>();
        for (String part : filter.toLowerCase(Locale.ROOT).split(" "))
            if (!part.trim().isEmpty()) out.add(part.trim());
        return out.toArray(new String[0]);
    }

    private static boolean matches(String name, String[] segments) {
        if (segments.length == 0) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String segment : segments) if (lower.contains(segment)) return true;
        return false;
    }

    private List<String> members(String group, List<String> source, boolean filterNodes,
            String[] segments) {
        List<String> out = new ArrayList<>();
        boolean hideDead = Prefs.get(activity).getBoolean(Prefs.HIDE_DEAD, false);
        boolean direct = allowDirectLanding();
        Proxy owner = proxies.get(group);
        for (String name : source) {
            if (filterNodes && !matches(name, segments)) continue;
            // A hidden landing node stays in the list only to fold its relays, so its own
            // (direct) latency must not drop it.
            if (hideDead && isLeaf(name) && delay(group, name, 0) == 0
                    && (owner == null || !name.equals(owner.now))
                    && (direct || !isLanding(name))) continue;
            out.add(name);
        }
        String sort = sort();
        if (sort.equals("name")) {
            Collections.sort(out, String::compareToIgnoreCase);
        } else if (sort.equals("latency")) {
            Collections.sort(out, (a, b) -> {
                int x = delay(group, a, 0);
                int y = delay(group, b, 0);
                return Integer.compare(x <= 0 ? Integer.MAX_VALUE : x, y <= 0 ? Integer.MAX_VALUE : y);
            });
        }
        return out;
    }

    private void rebuild() {
        float width = activity.getResources().getConfiguration().screenWidthDp;
        String layout = Prefs.get(activity).getString(Prefs.PROXY_LAYOUT, "auto");
        columns = layout.equals("list") ? 1 : layout.equals("grid") ? 2
                : width >= 900 ? 4 : width >= 600 ? 3 : 2;
        rows.clear();
        if (message != null && proxies.isEmpty()) {
            Row row = new Row(MESSAGE_ROW, "message");
            row.label = message;
            rows.add(row);
            refresh();
            return;
        }
        String[] segments = segments();
        boolean filtering = segments.length > 0;
        boolean foldGroups = Prefs.get(activity).getBoolean(Prefs.FOLD_GROUPS, true);
        Map<String, List<String[]>> drawers = new LinkedHashMap<>();
        List<String[]> entries = new ArrayList<>();
        for (String group : groups) {
            Matcher matcher = DRAWER.matcher(group);
            if (foldGroups && matcher.matches() && !matcher.group(2).trim().isEmpty()) {
                String drawer = matcher.group(2).trim();
                List<String[]> list = drawers.get(drawer);
                if (list == null) {
                    list = new ArrayList<>();
                    drawers.put(drawer, list);
                    entries.add(new String[]{"drawer", drawer});
                }
                list.add(new String[]{group, matcher.group(1)});
            } else {
                entries.add(new String[]{"group", group});
            }
        }
        for (String[] value : entries) {
            if (value[0].equals("group")) {
                addGroup(value[1], value[1], 0, segments);
                continue;
            }
            List<String[]> members = drawers.get(value[1]);
            List<String[]> visible = new ArrayList<>();
            for (String[] member : members)
                if (groupVisible(member[0], segments)) visible.add(member);
            if (visible.isEmpty()) continue;
            Row drawer = new Row(DRAWER_ROW, "drawer:" + value[1]);
            drawer.label = value[1];
            drawer.count = visible.size();
            drawer.open = isOpen(drawer.key, filtering);
            rows.add(drawer);
            if (drawer.open)
                for (String[] member : visible) addGroup(member[0], member[1], 1, segments);
        }
        if (!providers.isEmpty()) {
            boolean sectionAdded = false;
            for (Provider provider : providers) {
                List<String> nodes = members(null, provider.proxies,
                        !matches(provider.name, segments), segments);
                if (filtering && nodes.isEmpty() && !matches(provider.name, segments)) continue;
                if (!sectionAdded) {
                    rows.add(new Row(SECTION_ROW, "section:providers"));
                    sectionAdded = true;
                }
                Row row = new Row(PROVIDER_ROW, "provider:" + provider.name);
                row.provider = provider;
                row.open = isOpen(row.key, filtering);
                rows.add(row);
                if (row.open) addNodes(null, nodes, 0);
            }
        }
        if (rows.isEmpty()) {
            Row row = new Row(MESSAGE_ROW, "message");
            row.label = activity.getString(filtering ? R.string.proxies_no_matches
                    : R.string.proxies_none);
            rows.add(row);
        }
        refresh();
    }

    private void refresh() {
        adapter.notifyDataSetChanged();
        if (menuBinder != null) menuBinder.run();
    }

    private boolean groupVisible(String group, String[] segments) {
        if (matches(group, segments)) return true;
        Proxy proxy = proxies.get(group);
        if (proxy == null || proxy.all == null) return false;
        for (String name : proxy.all) if (matches(name, segments)) return true;
        return false;
    }

    private void addGroup(String name, String label, int depth, String[] segments) {
        Proxy group = proxies.get(name);
        if (group == null || group.all == null) return;
        boolean nameMatched = matches(name, segments);
        List<String> nodes = members(name, group.all, !nameMatched, segments);
        if (!nameMatched && nodes.isEmpty()) return;
        Row row = new Row(GROUP_ROW, name);
        row.label = label;
        row.depth = depth;
        row.count = group.all.size();
        row.open = isOpen(name, segments.length > 0);
        rows.add(row);
        if (row.open) addNodes(name, nodes, depth);
    }

    private void addNodes(String group, List<String> nodes, int depth) {
        Map<String, List<String>> variants = Prefs.get(activity).getBoolean(Prefs.FOLD_RELAYS, true)
                ? RelayNames.group(nodes) : Collections.emptyMap();
        if (!variants.isEmpty()) {
            Set<String> present = new HashSet<>(nodes);
            Set<String> insertedBases = new HashSet<>();
            Set<String> folded = new HashSet<>();
            for (List<String> list : variants.values()) folded.addAll(list);
            List<String> kept = new ArrayList<>();
            for (String name : nodes) {
                if (!folded.contains(name)) {
                    kept.add(name);
                    continue;
                }
                String base = RelayNames.base(name);
                if (base != null && !present.contains(base) && insertedBases.add(base)) {
                    kept.add(base);
                }
            }
            nodes = kept;
        }
        if (!allowDirectLanding()) {
            List<String> kept = new ArrayList<>();
            for (String name : nodes)
                if (variants.containsKey(name) || !hiddenLanding(group, name)) kept.add(name);
            nodes = kept;
        }
        for (int i = 0; i < nodes.size(); i += columns) {
            Row row = new Row(NODES_ROW, (group == null ? "" : group) + "#" + i);
            row.group = group;
            row.variants = variants;
            row.depth = depth;
            row.nodes = nodes.subList(i, Math.min(nodes.size(), i + columns)).toArray(new String[0]);
            rows.add(row);
        }
    }

    /** A landing node is one that server-side relay nodes forward to, i.e. base of a relay. */
    private boolean isLanding(String name) {
        return landingNodes.contains(name);
    }

    private boolean allowDirectLanding() {
        return Prefs.get(activity).getBoolean(Prefs.ALLOW_DIRECT_LANDING, false);
    }

    /** A landing node reached without a relay is hidden unless the group currently uses it. */
    private boolean hiddenLanding(String groupName, String name) {
        if (allowDirectLanding() || !isLanding(name)) return false;
        Proxy group = groupName == null ? null : proxies.get(groupName);
        return group == null || !name.equals(group.now);
    }

    private void toggle(String key) {
        if (segments().length > 0) {
            if (!searchCollapsed.remove(key)) searchCollapsed.add(key);
        } else {
            if (!expanded.remove(key)) expanded.add(key);
            Prefs.get(activity).edit().putStringSet(Prefs.EXPANDED, new HashSet<>(expanded)).apply();
        }
        rebuild();
    }

    private boolean isOpen(String key, boolean filtering) {
        return filtering ? !searchCollapsed.contains(key) : expanded.contains(key);
    }

    private String testUrl(String group) {
        Proxy proxy = group == null ? null : proxies.get(group);
        if (proxy != null && !proxy.testUrl.isEmpty()) return proxy.testUrl;
        return Prefs.get(activity).getString(Prefs.TEST_URL, Prefs.DEFAULT_TEST_URL);
    }

    private String effectiveTestUrl(String group, String name) {
        String url = testUrl(group);
        for (int i = 0; i < 8; i++) {
            Proxy proxy = proxies.get(name);
            if (proxy == null || proxy.now.isEmpty()) break;
            if (!proxy.testUrl.isEmpty()) url = proxy.testUrl;
            name = proxy.now;
        }
        return url;
    }

    private String nodeTestKey(String group, String name) {
        return LatencyResults.key(effectiveTestUrl(group, name), leafOf(name));
    }

    private int testTimeout() { return Prefs.get(activity).getInt(Prefs.TEST_TIMEOUT, 5000); }

    private void testNode(String group, String name) {
        String url = effectiveTestUrl(group, name);
        String target = testTarget(name);
        if (target == null) return;
        String key = LatencyResults.key(url, target);
        if (isTesting(key)) return;
        if (!testing.add("node:" + key)) return;
        int version = contextVersion;
        refresh();
        Controller api = activity.api();
        int timeout = testTimeout();
        String path = "/proxies/" + Controller.encode(target) + "/delay?url="
                + Controller.encode(url) + "&timeout=" + timeout;
        activity.async(() -> {
            Controller.Result result = api.call("GET", path, null, timeout + 5000);
            if (!result.ok()) {
                if (LatencyResults.probeFailed(result.code, result.json().optString("message"))) return 0;
                throw new java.io.IOException(result.error());
            }
            Integer value = LatencyResults.value(result.json().opt("delay"));
            if (value == null) throw new java.io.IOException(activity.getString(R.string.proxies_invalid_delay));
            return value;
        }, value -> {
            if (version != contextVersion) return;
            testing.remove("node:" + key);
            tested.put(key, value);
            revealed.put(key, SystemClock.uptimeMillis());
            rebuild();
        }, e -> {
            if (version != contextVersion) return;
            testing.remove("node:" + key);
            activity.toast(activity.getString(R.string.proxies_test_failed, MainActivity.message(e)));
            rebuild();
        });
    }

    /** Measures every member of a group in one /group/{name}/delay request. */
    private void testGroup(String name) {
        Proxy group = proxies.get(name);
        if (group == null || group.all == null || testing.contains("group:" + name)) return;
        Map<String, String> targets = new LinkedHashMap<>();
        for (String member : group.all) {
            String target = testTarget(member);
            if (target != null) targets.put(member, target);
        }
        if (targets.isEmpty()) return;
        int version = contextVersion;
        String url = testUrl(name);
        testing.add("group:" + name);
        // Stored under the key each cell reads (nodeTestKey). That differs from the request URL
        // only for nested groups with their own url, which mihomo probes with this group's URL.
        Map<String, String> resultKeys = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : targets.entrySet())
            resultKeys.put(entry.getKey(), LatencyResults.key(
                    effectiveTestUrl(name, entry.getKey()), entry.getValue()));
        Set<String> keys = new HashSet<>(resultKeys.values());
        groupTestNodes.put(name, keys);
        refresh();
        Controller api = activity.api();
        int timeout = testTimeout();
        String path = "/group/" + Controller.encode(name) + "/delay?url="
                + Controller.encode(url) + "&timeout=" + timeout;
        activity.async(() -> {
            Controller.Result result = api.call("GET", path, null, timeout + 5000);
            if (!result.ok()) {
                if (result.code == 504 && result.json().optString("message")
                        .equals("get delay: all proxies timeout")) {
                    JSONObject failed = new JSONObject();
                    for (String member : targets.keySet()) failed.put(member, 0);
                    return failed;
                }
                throw new java.io.IOException(result.error());
            }
            return result.json();
        }, values -> {
            if (version != contextVersion) return;
            testing.remove("group:" + name);
            groupTestNodes.remove(name);
            long now = SystemClock.uptimeMillis();
            for (Map.Entry<String, String> entry : targets.entrySet()) {
                if (!entry.getValue().equals(testTarget(entry.getKey()))) continue;
                Integer value = LatencyResults.value(values.opt(entry.getKey()));
                if (value == null) continue; // Omitted entries do not mean a failed probe.
                String key = resultKeys.get(entry.getKey());
                tested.put(key, value);
                revealed.put(key, now);
            }
            rebuild();
        }, e -> {
            if (version != contextVersion) return;
            testing.remove("group:" + name);
            groupTestNodes.remove(name);
            activity.toast(activity.getString(R.string.proxies_test_failed, MainActivity.message(e)));
            rebuild();
        });
    }

    private boolean switching() {
        for (SelectionQueue queue : selections.values()) if (queue.running()) return true;
        return false;
    }

    private boolean isTesting(String key) {
        if (testing.contains("node:" + key)) return true;
        for (Set<String> keys : groupTestNodes.values()) if (keys.contains(key)) return true;
        return false;
    }

    private void select(String groupName, String node) {
        Proxy group = proxies.get(groupName);
        if (group == null || !SELECTABLE.contains(group.type) || node.equals(group.now)) return;
        SelectionQueue queue = selections.get(groupName);
        if (queue == null || !queue.running()) {
            queue = new SelectionQueue(group.now);
            selections.put(groupName, queue);
        }
        String send = queue.choose(node);
        group.now = node;
        loadVersion++; // An older snapshot cannot overwrite an optimistic selection.
        finishLoading();
        rebuild();
        if (send != null) sendSelection(groupName, send, queue);
    }

    private void sendSelection(String groupName, String node, SelectionQueue queue) {
        int version = contextVersion;
        Controller api = activity.api();
        boolean autoClose = Prefs.get(activity).getBoolean(Prefs.AUTO_CLOSE, true);
        String leaf = leafOf(node);
        activity.async(() -> {
            if (version != contextVersion) return false;
            api.send("PUT", "/proxies/" + Controller.encode(groupName),
                    new JSONObject().put("name", node).toString());
            if (autoClose && version == contextVersion) closeOffLeaf(api, groupName, leaf);
            return true;
        }, ok -> finishSelection(groupName, node, queue, version, null),
                e -> finishSelection(groupName, node, queue, version, e));
    }

    private void finishSelection(String groupName, String sent, SelectionQueue queue,
            int version, Exception error) {
        if (version != contextVersion) return;
        String next = queue.complete(sent, error == null);
        Proxy group = proxies.get(groupName);
        if (group != null) group.now = queue.shown();
        if (error != null) activity.toast(activity.getString(R.string.proxies_switch_failed,
                groupName, MainActivity.message(error)));
        rebuild();
        if (next != null) sendSelection(groupName, next, queue);
        else if (!switching()) load();
    }

    private String leafOf(String name) {
        String current = name;
        for (int i = 0; i < 8; i++) {
            Proxy proxy = proxies.get(current);
            if (proxy == null || proxy.now.isEmpty()) break;
            current = proxy.now;
        }
        return current;
    }

    /** Connections that still run through the group but not on the new node are cut. */
    private static void closeOffLeaf(Controller api, String group, String leaf) {
        try {
            JSONArray list = api.json("/connections").optJSONArray("connections");
            if (list == null) return;
            for (int i = 0; i < list.length(); i++) {
                JSONObject connection = list.optJSONObject(i);
                if (connection == null) continue;
                JSONArray chains = connection.optJSONArray("chains");
                if (chains == null) continue;
                boolean hasGroup = false;
                boolean hasLeaf = false;
                for (int j = 0; j < chains.length(); j++) {
                    String hop = chains.optString(j);
                    if (hop.equals(group)) hasGroup = true;
                    if (hop.equals(leaf)) hasLeaf = true;
                }
                if (hasGroup && !hasLeaf)
                    api.call("DELETE", "/connections/" + Controller.encode(
                            connection.optString("id")), null, 5000);
            }
        } catch (Exception ignored) {
        }
    }

    private void updateProvider(Provider provider) {
        int version = contextVersion;
        String key = "update:" + provider.name;
        if (testing.contains(key)) return;
        testing.add(key);
        refresh();
        Controller api = activity.api();
        String path = "/providers/proxies/" + Controller.encode(provider.name);
        activity.async(() -> {
            Controller.Result result = api.call("PUT", path, null, 30000);
            if (!result.ok()) throw new java.io.IOException(result.error());
            return true;
        }, ok -> {
            if (version != contextVersion) return;
            testing.remove(key);
            activity.toast(activity.getString(R.string.proxies_provider_updated, provider.name));
            load();
        }, e -> {
            if (version != contextVersion) return;
            testing.remove(key);
            activity.toast(activity.getString(R.string.proxies_provider_error, provider.name,
                    MainActivity.message(e)));
            load();
        });
    }

    private String nowChain(String group) {
        StringBuilder chain = new StringBuilder();
        String current = proxies.get(group).now;
        for (int i = 0; i < 4 && current != null && !current.isEmpty(); i++) {
            if (chain.length() > 0) chain.append(" › ");
            chain.append(current);
            Proxy next = proxies.get(current);
            current = next == null ? null : next.now;
        }
        return chain.toString();
    }

    private String delayText(int delay) {
        return delay > 0 ? delay + " ms" : delay == 0 ? activity.getString(R.string.proxies_timeout) : "";
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }

        @Override public Object getItem(int position) { return rows.get(position); }

        @Override public long getItemId(int position) { return position; }

        @Override public int getViewTypeCount() { return 6; }

        @Override public int getItemViewType(int position) { return rows.get(position).kind; }

        @Override public boolean isEnabled(int position) { return false; }

        @Override public View getView(int position, View convert, ViewGroup parent) {
            Row row = rows.get(position);
            switch (row.kind) {
                case DRAWER_ROW:
                    return header(row, convert);
                case GROUP_ROW:
                    return header(row, convert);
                case NODES_ROW:
                    return nodes(row, convert);
                case PROVIDER_ROW:
                    return provider(row, convert);
                case SECTION_ROW: {
                    TextView view = convert instanceof TextView ? (TextView) convert
                            : Ui.label(activity, activity.getString(R.string.proxies_providers));
                    view.setPadding(Ui.dp(activity, 4), Ui.dp(activity, 16), 0, Ui.dp(activity, 4));
                    return view;
                }
                default: {
                    TextView view = convert instanceof TextView ? (TextView) convert
                            : Ui.text(activity, "", 14, R.color.app_on_surface_variant);
                    view.setText(row.label);
                    view.setGravity(Gravity.CENTER);
                    view.setPadding(0, Ui.dp(activity, 48), 0, 0);
                    return view;
                }
            }
        }
    }

    /**
     * Icons for the group types that pick a node by themselves; -1 for a plain Selector, which
     * gets no badge at all since it is the usual case, and 0 for types without an icon.
     */
    private static int groupTypeIcon(String type) {
        switch (type) {
            case "Selector": return -1;
            case "URLTest": return R.drawable.ic_speed;
            case "Fallback": return R.drawable.ic_group_fallback;
            case "LoadBalance": return R.drawable.ic_brand_load;
            case "Relay": return R.drawable.ic_link;
            default: return 0;
        }
    }

    private static final class HeaderHolder {
        LinearLayout root;
        ImageView brand;
        TextView name;
        TextView type;
        ImageView typeIcon;
        TextView detail;
        TextView latency;
        ImageView test;
        ImageView expand;
    }

    private View header(Row row, View convert) {
        HeaderHolder holder;
        if (convert != null && convert.getTag() instanceof HeaderHolder) {
            holder = (HeaderHolder) convert.getTag();
        } else {
            holder = new HeaderHolder();
            LinearLayout outer = Ui.vertical(activity);
            outer.setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout card = Ui.horizontal(activity);
            card.setBackground(Ui.rounded(Ui.color(activity, R.color.app_surface),
                    Ui.dp(activity, 22)));
            Ui.clickable(card, 22);
            Ui.press(card);
            card.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 10), Ui.dp(activity, 4),
                    Ui.dp(activity, 10));
            holder.brand = new ImageView(activity);
            card.addView(holder.brand, Ui.margins(new LinearLayout.LayoutParams(
                    Ui.dp(activity, 26), Ui.dp(activity, 26)), activity, 0, 0, 12, 0));
            LinearLayout texts = Ui.vertical(activity);
            LinearLayout titleRow = Ui.horizontal(activity);
            holder.name = Ui.single(Ui.title(activity, ""));
            // Shrinks before the type chip does, so long names ellipsize instead of pushing it out.
            titleRow.addView(holder.name, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            holder.type = Ui.chip(activity, "", Ui.color(activity, R.color.app_on_primary_container),
                    Ui.color(activity, R.color.app_primary_container));
            titleRow.addView(holder.type, Ui.margins(Ui.wrap(), activity, 8, 0, 0, 0));
            holder.typeIcon = Ui.icon(activity, R.drawable.ic_speed,
                    R.color.app_on_primary_container, 14);
            int chipPad = Ui.dp(activity, 4);
            holder.typeIcon.setPadding(chipPad, chipPad, chipPad, chipPad);
            holder.typeIcon.setBackground(Ui.rounded(Ui.color(activity, R.color.app_primary_container),
                    Ui.dp(activity, 8)));
            titleRow.addView(holder.typeIcon, Ui.margins(new LinearLayout.LayoutParams(
                    Ui.dp(activity, 22), Ui.dp(activity, 22)), activity, 8, 0, 0, 0));
            texts.addView(titleRow, Ui.matchWidth());
            holder.detail = Ui.single(Ui.text(activity, "", 12, R.color.app_on_surface_variant));
            holder.detail.setPadding(0, Ui.dp(activity, 2), 0, 0);
            texts.addView(holder.detail);
            card.addView(texts, Ui.weight(1));
            holder.latency = Ui.text(activity, "", 12, R.color.app_on_surface_variant);
            holder.latency.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(holder.latency, Ui.margins(Ui.wrap(), activity, 8, 0, 0, 0));
            holder.test = Ui.iconButton(activity, R.drawable.ic_latency_test,
                    activity.getString(R.string.proxies_test_group));
            card.addView(holder.test);
            holder.expand = Ui.icon(activity, R.drawable.ic_expand,
                    R.color.app_on_surface_variant, 24);
            card.addView(holder.expand, Ui.margins(new LinearLayout.LayoutParams(
                    Ui.dp(activity, 24), Ui.dp(activity, 24)), activity, 0, 0, 8, 0));
            outer.addView(card, Ui.matchWidth());
            holder.root = card;
            outer.setTag(holder);
            convert = outer;
        }
        boolean drawer = row.kind == DRAWER_ROW;
        ((LinearLayout) convert).setPadding(Ui.dp(activity, row.depth * 12), Ui.dp(activity, 8),
                0, Ui.dp(activity, 2));
        holder.name.setText(row.label);
        int brand = Brands.icon(row.label);
        holder.brand.setImageResource(brand);
        holder.brand.setVisibility(brand == 0 ? View.GONE : View.VISIBLE);
        holder.root.setOnClickListener(v -> toggle(row.key));
        holder.root.setOnLongClickListener(drawer ? null : v -> {
            testGroup(row.key);
            return true;
        });
        holder.root.setLongClickable(!drawer);
        holder.test.setVisibility(drawer ? View.GONE : View.VISIBLE);
        holder.test.setOnClickListener(drawer ? null : v -> testGroup(row.key));
        Ui.setEnabled(holder.test, !testing.contains("group:" + row.key));
        if (drawer) {
            holder.type.setText(activity.getResources().getQuantityString(R.plurals.proxies_groups,
                    row.count, row.count));
            holder.type.setVisibility(View.VISIBLE);
            holder.typeIcon.setVisibility(View.GONE);
            holder.detail.setVisibility(View.GONE);
            holder.latency.setText("");
        } else {
            Proxy group = proxies.get(row.key);
            // Known group types read as an icon (long press names it); others keep the text.
            int typeIcon = groupTypeIcon(group.type);
            holder.type.setText(group.type);
            holder.type.setVisibility(typeIcon == 0 ? View.VISIBLE : View.GONE);
            holder.typeIcon.setVisibility(typeIcon > 0 ? View.VISIBLE : View.GONE);
            if (typeIcon > 0) {
                holder.typeIcon.setImageResource(typeIcon);
                holder.typeIcon.setContentDescription(group.type);
                holder.typeIcon.setTooltipText(group.type);
            }
            String chain = nowChain(row.key);
            if (!group.fixed.isEmpty() && !group.type.equals("Selector"))
                chain = activity.getString(R.string.proxies_fixed, chain);
            holder.detail.setText(chain.isEmpty() ? activity.getResources().getQuantityString(
                    R.plurals.proxies_nodes, row.count, row.count) : chain);
            holder.detail.setVisibility(View.VISIBLE);
            int delay = group.now.isEmpty() ? -1 : delay(row.key, group.now, 0);
            holder.latency.setText(delayText(delay));
            holder.latency.setTextColor(Ui.latencyColor(activity, delay));
        }
        holder.expand.setRotation(row.open ? 180 : 0);
        return convert;
    }

    private static final class Cell {
        LinearLayout root;
        TextView name;
        TextView badge;
        TextView type;
        LinearLayout bottom;
    }

    private Cell newCell() {
        Cell cell = new Cell();
        cell.root = Ui.press(Ui.vertical(activity));
        int pad = Ui.dp(activity, 10);
        cell.root.setPadding(pad, Ui.dp(activity, 8), pad, Ui.dp(activity, 8));
        LinearLayout top = Ui.horizontal(activity);
        top.setGravity(Gravity.TOP);
        cell.name = Ui.text(activity, "", 13, R.color.app_on_surface);
        cell.name.setMaxLines(2);
        cell.name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cell.name.setMinLines(2);
        top.addView(cell.name, Ui.weight(1));
        cell.badge = Ui.chip(activity, "", Ui.color(activity, R.color.app_on_primary_container),
                Ui.color(activity, R.color.app_primary_container));
        cell.badge.setVisibility(View.GONE);
        top.addView(cell.badge, Ui.margins(Ui.wrap(), activity, 6, 0, 0, 0));
        cell.root.addView(top, Ui.matchWidth());
        cell.bottom = Ui.horizontal(activity);
        cell.type = Ui.single(Ui.text(activity, "", 11, R.color.app_on_surface_variant));
        cell.bottom.addView(cell.type, Ui.weight(1));
        TextView latency = Ui.text(activity, "", 11, R.color.app_on_surface_variant);
        latency.setTypeface(Typeface.DEFAULT_BOLD);
        cell.bottom.addView(latency, Ui.wrap());
        ProgressBar spinner = new ProgressBar(activity, null,
                android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(
                Ui.color(activity, R.color.app_primary)));
        spinner.setVisibility(View.GONE);
        cell.bottom.addView(spinner, new LinearLayout.LayoutParams(
                Ui.dp(activity, 14), Ui.dp(activity, 14)));
        cell.root.addView(cell.bottom, Ui.margins(Ui.matchWidth(), activity, 0, 4, 0, 0));
        cell.root.setTag(cell);
        return cell;
    }

    private View nodes(Row row, View convert) {
        LinearLayout line;
        if (convert instanceof LinearLayout && ((LinearLayout) convert).getChildCount() == columns
                && "nodes".equals(convert.getContentDescription())) {
            line = (LinearLayout) convert;
        } else {
            line = Ui.horizontal(activity);
            line.setContentDescription("nodes");
            line.setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            line.setGravity(Gravity.TOP);
            for (int i = 0; i < columns; i++) {
                LinearLayout.LayoutParams params = Ui.weight(1);
                params.leftMargin = i == 0 ? 0 : Ui.dp(activity, 8);
                line.addView(newCell().root, params);
            }
        }
        line.setPadding(Ui.dp(activity, row.depth * 12), Ui.dp(activity, 8), 0, 0);
        for (int i = 0; i < columns; i++) {
            Cell cell = (Cell) line.getChildAt(i).getTag();
            if (i >= row.nodes.length) {
                cell.root.setVisibility(View.INVISIBLE);
                continue;
            }
            cell.root.setVisibility(View.VISIBLE);
            String name = row.nodes[i];
            List<String> variants = row.variants.get(name);
            if (variants != null) bindMenu(cell, row.group, name, variants);
            else bindNode(cell, row.group, name, null, null);
        }
        return line;
    }

    private void styleCell(Cell cell, boolean selected) {
        android.graphics.drawable.GradientDrawable shape = Ui.rounded(Ui.color(activity, selected
                ? R.color.app_primary_container : R.color.app_surface), Ui.dp(activity, 16));
        cell.root.setBackground(Ui.ripple(activity, shape, Ui.dp(activity, 16)));
        cell.name.setTextColor(Ui.color(activity,
                selected ? R.color.app_on_primary_container : R.color.app_on_surface));
        cell.name.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private static String typeText(Proxy proxy) {
        return proxy == null ? "" : proxy.type + (proxy.udp ? " · UDP" : "");
    }

    /** One node; inside a dialer menu, base is the node it was folded into and onPick closes it. */
    private void bindNode(Cell cell, String groupName, String name, String base, Runnable onPick) {
        Proxy group = groupName == null ? null : proxies.get(groupName);
        boolean selectable = group != null && SELECTABLE.contains(group.type);
        Proxy proxy = proxies.get(name);
        styleCell(cell, group != null && name.equals(group.now));
        cell.badge.setVisibility(View.GONE);
        if (base == null) {
            cell.name.setText(name);
            cell.type.setText(typeText(proxy));
        } else {
            // Fade the shared base so the suffix that tells variants apart stands out.
            SpannableString text = new SpannableString(name);
            text.setSpan(new ForegroundColorSpan(Ui.color(activity, R.color.app_on_surface_variant)),
                    0, base.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            cell.name.setText(text);
            cell.type.setText(proxy == null || proxy.dialer.isEmpty() ? "" : "→ " + proxy.dialer);
        }
        boolean measurable = proxy == null || !NO_LATENCY.contains(proxy.type);
        String target = testTarget(name);
        bindLatency(cell.bottom, nodeTestKey(groupName, name),
                measurable ? delay(groupName, name, 0) : -1);
        cell.root.setOnClickListener(selectable ? v -> {
            select(groupName, name);
            if (onPick != null) onPick.run();
        } : null);
        cell.root.setClickable(selectable);
        cell.root.setOnLongClickListener(v -> {
            if (target != null) testNode(groupName, name);
            return true;
        });
    }

    /** The node a long press measures: the node itself, or the leaf a group currently uses. */
    private String testTarget(String name) {
        String leaf = isLeaf(name) ? name : leafOf(name);
        return isLeaf(leaf) ? leaf : null;
    }

    /**
     * A base node with its {tag} relay variants folded in. Tapping opens a picker of all of them;
     * a long press tests the selected member, or every member when none is selected.
     */
    private void bindMenu(Cell cell, String groupName, String base, List<String> variants) {
        Proxy group = groupName == null ? null : proxies.get(groupName);
        boolean hasBase = proxies.containsKey(base);
        List<String> members = new ArrayList<>();
        if (hasBase && !hiddenLanding(groupName, base)) members.add(base);
        members.addAll(variants);
        String now = group != null && members.contains(group.now) ? group.now : null;
        styleCell(cell, now != null);
        cell.name.setText(base);
        cell.badge.setText((hasBase ? "+" : "") + variants.size() + " ▾");
        cell.badge.setBackground(Ui.rounded(Ui.color(activity, now != null
                ? R.color.app_surface : R.color.app_primary_container), Ui.dp(activity, 8)));
        cell.badge.setVisibility(View.VISIBLE);
        if (now != null && !now.equals(base)) {
            Proxy picked = proxies.get(now);
            String suffix = now.substring(base.length());
            cell.type.setText(picked == null || picked.dialer.isEmpty() ? suffix : suffix + " → " + picked.dialer);
        } else {
            cell.type.setText(typeText(hasBase ? proxies.get(base) : proxies.get(variants.get(0))));
        }
        // Only the selected member's latency is shown; the spinner follows whichever is measured.
        String shown = now;
        if (shown == null) {
            shown = members.get(0);
            for (String member : members) {
                if (isTesting(nodeTestKey(groupName, member))) {
                    shown = member;
                    break;
                }
            }
        }
        bindLatency(cell.bottom, nodeTestKey(groupName, shown),
                now == null ? -1 : delay(groupName, now, 0));
        cell.root.setOnClickListener(v -> openMenu(v, groupName, base, members));
        cell.root.setClickable(true);
        cell.root.setOnLongClickListener(v -> {
            for (String member : now == null ? members : Collections.singletonList(now)) {
                String target = testTarget(member);
                if (target != null) testNode(groupName, member);
            }
            return true;
        });
    }

    private void openMenu(View anchor, String groupName, String base, List<String> members) {
        if (menu != null) menu.dismiss();
        LinearLayout panel = Ui.vertical(activity);
        int pad = Ui.dp(activity, 6);
        panel.setPadding(pad, pad, pad, pad);
        List<Cell> cells = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            Cell cell = newCell();
            panel.addView(cell.root, Ui.margins(Ui.matchWidth(), activity, 0, i == 0 ? 0 : 6, 0, 0));
            cells.add(cell);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(panel);
        int width = Math.min(Math.max(anchor.getWidth(), Ui.dp(activity, 240)),
                activity.getResources().getDisplayMetrics().widthPixels - Ui.dp(activity, 32));
        PopupWindow popup = new PopupWindow(scroll, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(Ui.rounded(Ui.color(activity, R.color.app_surface_variant),
                Ui.dp(activity, 16)));
        popup.setElevation(Ui.dp(activity, 8));
        popup.setOutsideTouchable(true);
        menuBinder = () -> {
            for (int i = 0; i < cells.size(); i++) {
                String name = members.get(i);
                bindNode(cells.get(i), groupName, name, name.equals(base) ? null : base,
                        popup::dismiss);
            }
        };
        menuBinder.run();
        popup.setOnDismissListener(() -> {
            if (menu != popup) return;
            menu = null;
            menuBinder = null;
        });
        menu = popup;
        popup.showAsDropDown(anchor, 0, Ui.dp(activity, 4));
    }

    private static final long REVEAL_MS = 600;

    /** The latency an animator is revealing, so rebinding the same cell lets it finish. */
    private static final class Reveal {
        String name;
        ValueAnimator animator;
    }

    /** Spinner while a node is measured, then the result counts up, or a timeout shakes in. */
    private void bindLatency(LinearLayout bottom, String name, int delay) {
        TextView latency = (TextView) bottom.getChildAt(1);
        ProgressBar spinner = (ProgressBar) bottom.getChildAt(2);
        Reveal reveal = (Reveal) latency.getTag();
        if (reveal == null) {
            reveal = new Reveal();
            latency.setTag(reveal);
        }
        if (isTesting(name)) {
            if (reveal.animator != null) reveal.animator.cancel();
            latency.setVisibility(View.GONE);
            if (spinner.getVisibility() != View.VISIBLE) {
                spinner.setVisibility(View.VISIBLE);
                spinner.setAlpha(0f);
                spinner.setScaleX(0.4f);
                spinner.setScaleY(0.4f);
                spinner.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180)
                        .setInterpolator(new DecelerateInterpolator()).start();
            }
            return;
        }
        spinner.animate().cancel();
        spinner.setVisibility(View.GONE);
        latency.setVisibility(View.VISIBLE);
        latency.setTextColor(Ui.latencyColor(activity, delay));
        if (reveal.animator != null && reveal.animator.isRunning() && name.equals(reveal.name))
            return;
        if (reveal.animator != null) reveal.animator.cancel();
        reveal.animator = null;
        latency.setAlpha(1f);
        latency.setTranslationX(0f);
        latency.setTranslationY(0f);
        latency.setText(delayText(delay));
        Long at = revealed.get(name);
        if (at == null) return;
        long age = SystemClock.uptimeMillis() - at;
        if (age >= REVEAL_MS) {
            revealed.remove(name);
            return;
        }
        float shift = Ui.dp(activity, 6);
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        if (delay > 0) {
            animator.setDuration(REVEAL_MS);
            animator.setInterpolator(new DecelerateInterpolator(2f));
            animator.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                latency.setText(Math.round(delay * f) + " ms");
                latency.setAlpha(Math.min(1f, f * 2.5f));
                latency.setTranslationY(shift * (1f - f));
            });
        } else {
            animator.setDuration(420);
            animator.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                latency.setAlpha(Math.min(1f, f * 4f));
                latency.setTranslationX(shift * (float) (Math.sin(f * Math.PI * 4) * (1f - f)));
            });
        }
        reveal.name = name;
        reveal.animator = animator;
        animator.start();
    }

    private static final class ProviderHolder {
        TextView name;
        TextView detail;
        View usage;
        View usageFill;
        ImageView update;
        ImageView expand;
        LinearLayout card;
    }

    private View provider(Row row, View convert) {
        ProviderHolder holder;
        if (convert != null && convert.getTag() instanceof ProviderHolder) {
            holder = (ProviderHolder) convert.getTag();
        } else {
            holder = new ProviderHolder();
            LinearLayout outer = Ui.vertical(activity);
            outer.setPadding(0, Ui.dp(activity, 8), 0, Ui.dp(activity, 2));
            outer.setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout card = Ui.vertical(activity);
            card.setBackground(Ui.rounded(Ui.color(activity, R.color.app_surface),
                    Ui.dp(activity, 22)));
            Ui.clickable(card, 22);
            Ui.press(card);
            card.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 10), Ui.dp(activity, 4),
                    Ui.dp(activity, 10));
            LinearLayout top = Ui.horizontal(activity);
            LinearLayout texts = Ui.vertical(activity);
            holder.name = Ui.single(Ui.title(activity, ""));
            texts.addView(holder.name);
            holder.detail = Ui.text(activity, "", 12, R.color.app_on_surface_variant);
            texts.addView(holder.detail);
            top.addView(texts, Ui.weight(1));
            holder.update = Ui.iconButton(activity, R.drawable.ic_refresh,
                    activity.getString(R.string.proxies_update));
            top.addView(holder.update);
            holder.expand = Ui.icon(activity, R.drawable.ic_expand,
                    R.color.app_on_surface_variant, 24);
            top.addView(holder.expand, Ui.margins(new LinearLayout.LayoutParams(
                    Ui.dp(activity, 24), Ui.dp(activity, 24)), activity, 0, 0, 8, 0));
            card.addView(top, Ui.matchWidth());
            LinearLayout usage = Ui.horizontal(activity);
            usage.setBackground(Ui.rounded(Ui.color(activity, R.color.app_surface_variant),
                    Ui.dp(activity, 3)));
            View fill = new View(activity);
            fill.setBackground(Ui.rounded(Ui.color(activity, R.color.app_primary),
                    Ui.dp(activity, 3)));
            usage.addView(fill, new LinearLayout.LayoutParams(0, Ui.dp(activity, 6), 0));
            View rest = new View(activity);
            usage.addView(rest, new LinearLayout.LayoutParams(0, Ui.dp(activity, 6), 1));
            card.addView(usage, Ui.margins(Ui.matchWidth(), activity, 0, 8, 10, 0));
            holder.usage = usage;
            holder.usageFill = fill;
            holder.card = card;
            outer.addView(card, Ui.matchWidth());
            outer.setTag(holder);
            convert = outer;
        }
        Provider provider = row.provider;
        holder.name.setText(provider.name);
        StringBuilder detail = new StringBuilder(provider.vehicle).append(" · ")
                .append(activity.getResources().getQuantityString(R.plurals.proxies_nodes,
                        provider.proxies.size(), provider.proxies.size()));
        String updated = since(provider.updatedAt);
        if (!updated.isEmpty())
            detail.append(" · ").append(activity.getString(R.string.proxies_updated_ago, updated));
        if (provider.total > 0) {
            detail.append('\n').append(activity.getString(R.string.proxies_usage,
                    Ui.bytes(provider.upload + provider.download), Ui.bytes(provider.total)));
            if (provider.expire > 0)
                detail.append(" · ").append(activity.getString(R.string.proxies_expires,
                        new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
                                .format(new java.util.Date(provider.expire * 1000))));
            float used = Math.min(1f, (provider.upload + provider.download) / (float) provider.total);
            ((LinearLayout.LayoutParams) holder.usageFill.getLayoutParams()).weight = used;
            ((LinearLayout.LayoutParams) ((LinearLayout) holder.usage).getChildAt(1)
                    .getLayoutParams()).weight = 1 - used;
            holder.usage.setVisibility(View.VISIBLE);
            holder.usage.requestLayout();
        } else {
            holder.usage.setVisibility(View.GONE);
        }
        holder.detail.setText(detail);
        Ui.setEnabled(holder.update, !testing.contains("update:" + provider.name));
        holder.update.setOnClickListener(v -> updateProvider(provider));
        holder.card.setOnClickListener(v -> toggle(row.key));
        holder.expand.setRotation(row.open ? 180 : 0);
        return convert;
    }

    /** How long ago an ISO timestamp was, "" when unknown. */
    private String since(String iso) {
        if (iso == null || iso.isEmpty()) return "";
        try {
            long then = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli();
            long diff = System.currentTimeMillis() - then;
            if (diff < 0 || then < 86400000L) return "";
            return Ui.elapsed(activity, diff);
        } catch (Exception e) {
            return "";
        }
    }
}
