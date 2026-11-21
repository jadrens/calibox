package dev.mihomod.bridge.app;

/** Shared fractional page position for touch settling and navigation rendering. */
final class PagerMotion {
    private PagerMotion() {}

    static float clamp(float position, int count) {
        return Math.max(0f, Math.min(count - 1f, position));
    }

    static int target(float position, float velocity, float minimumVelocity, int count) {
        int page = Math.round(position);
        if (Math.abs(velocity) > minimumVelocity) {
            page = velocity > 0f ? (int) Math.floor(position + .001f) + 1
                    : (int) Math.ceil(position - .001f) - 1;
        }
        return (int) clamp(page, count);
    }

    static float weight(float position, int index) {
        return Math.max(0f, 1f - Math.abs(position - index));
    }
}
