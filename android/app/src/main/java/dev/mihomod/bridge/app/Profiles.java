package dev.mihomod.bridge.app;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The saved profiles and which one is in use. Each profile keeps its own source and download
 * settings; the one in use is what gets installed as the shared clash_profile.yaml. Plain Java,
 * so the rules are covered by the host regression tests; ProfileStore does the files.
 */
final class Profiles {
    static final class Entry {
        String id;
        String name;
        /** Subscription URL; empty for a profile imported from a file. */
        String url = "";
        String headers = "";
        String proxyMode = ProfileDownload.PROXY_DIRECT;
        String proxy = "";
        /** When the content last changed, in ms; 0 if it never has. */
        long updated;

        boolean remote() { return !url.isEmpty(); }
    }

    final List<Entry> list = new ArrayList<>();
    /** Id of the profile in use, or "" when none is. */
    String active = "";

    Entry get(String id) {
        for (Entry entry : list) if (entry.id.equals(id)) return entry;
        return null;
    }

    Entry active() { return get(active); }

    /** A new entry with a fresh id and a name that no other profile has. */
    Entry add(String name, String url) {
        Entry entry = new Entry();
        entry.id = newId();
        entry.name = uniqueName(name);
        entry.url = url == null ? "" : url.trim();
        list.add(entry);
        return entry;
    }

    /** The profile in use can't be removed; switch first, so the core always has one. */
    boolean canRemove(String id) { return get(id) != null && !id.equals(active); }

    void remove(String id) {
        if (!canRemove(id)) throw new IllegalStateException("profile in use");
        list.remove(get(id));
    }

    /** Short, file-name safe, and different from every existing id. */
    String newId() {
        long seed = System.currentTimeMillis();
        while (true) {
            String id = "p" + Long.toString(seed, 36);
            if (get(id) == null) return id;
            seed++;
        }
    }

    /** "name", or "name 2", "name 3"… when it is taken (case-insensitively). */
    String uniqueName(String base) {
        String name = base == null || base.trim().isEmpty() ? "Profile" : base.trim();
        if (!taken(name)) return name;
        for (int i = 2; ; i++) {
            String candidate = name + " " + i;
            if (!taken(candidate)) return candidate;
        }
    }

    private boolean taken(String name) {
        for (Entry entry : list)
            if (entry.name.toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    /** The host of a subscription URL without "www.", as a default name; "" if there is none. */
    static String nameForUrl(String url) {
        try {
            String host = new URI(url.trim()).getHost();
            if (host == null) return "";
            return host.startsWith("www.") ? host.substring(4) : host;
        } catch (Exception e) {
            return "";
        }
    }

    /** A picked file's name without a YAML extension. */
    static String nameForFile(String file) {
        if (file == null) return "";
        String name = file;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf(':'));
        if (slash >= 0) name = name.substring(slash + 1);
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".yaml")) name = name.substring(0, name.length() - 5);
        else if (lower.endsWith(".yml")) name = name.substring(0, name.length() - 4);
        return name.trim();
    }
}
