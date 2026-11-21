package dev.mihomod.bridge.app;

/** Request identity and strict result validation, independent of JSON's default coercions. */
final class LatencyResults {
    private LatencyResults() {}

    static String key(String url, String node) { return url.length() + ":" + url + node; }

    static boolean probeFailed(int code, String message) {
        return code == 504 && message.equals("Timeout")
                || code == 503 && message.equals("An error occurred in the delay test");
    }

    static Integer value(Object value) {
        if (!(value instanceof Number)) return null;
        double delay = ((Number) value).doubleValue();
        if (delay < 0 || delay > Integer.MAX_VALUE || delay != Math.rint(delay)) return null;
        return (int) delay;
    }
}
