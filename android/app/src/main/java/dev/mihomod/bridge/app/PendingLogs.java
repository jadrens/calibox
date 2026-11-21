package dev.mihomod.bridge.app;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Bounded incoming logs and one outstanding flush, even under continuous traffic. */
final class PendingLogs<T> {
    private final int limit;
    private final ArrayDeque<T> entries = new ArrayDeque<>();
    private boolean scheduled;

    PendingLogs(int limit) { this.limit = limit; }

    synchronized boolean offer(T entry) {
        if (entries.size() == limit) entries.removeFirst();
        entries.addLast(entry);
        if (scheduled) return false;
        scheduled = true;
        return true;
    }

    synchronized List<T> drain(boolean paused) {
        scheduled = false;
        if (paused) return Collections.emptyList();
        List<T> result = new ArrayList<>(entries);
        entries.clear();
        return result;
    }

    synchronized void clear() { entries.clear(); }
}
