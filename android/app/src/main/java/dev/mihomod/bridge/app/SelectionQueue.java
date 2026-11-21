package dev.mihomod.bridge.app;

/** Main-thread state for one group's serialized PUTs and its latest optimistic choice. */
final class SelectionQueue {
    private String confirmed;
    private String desired;
    private boolean running;

    SelectionQueue(String current) { confirmed = desired = current; }

    String choose(String node) {
        desired = node;
        if (running) return null;
        running = true;
        return node;
    }

    String complete(String sent, boolean success) {
        if (success) confirmed = sent;
        if (desired.equals(sent) && !success) desired = confirmed;
        if (!desired.equals(confirmed)) return desired;
        running = false;
        return null;
    }

    String shown() { return desired; }
    boolean running() { return running; }
}
