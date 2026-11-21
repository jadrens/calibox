package dev.mihomod.bridge.app;

/**
 * Tonal palette from one seed colour, in the spirit of Material 3: every role is the seed's hue
 * at a fixed CIE L* tone, so contrast stays the same whichever colour is picked. Plain Java, so
 * the host regression tests cover it.
 */
final class Palette {
    // Roles, in the order of the arrays below.
    static final int PRIMARY = 0;
    static final int ON_PRIMARY = 1;
    static final int PRIMARY_CONTAINER = 2;
    static final int ON_PRIMARY_CONTAINER = 3;
    static final int BACKGROUND = 4;
    static final int SURFACE = 5;
    static final int SURFACE_VARIANT = 6;
    static final int ON_SURFACE = 7;
    static final int ON_SURFACE_VARIANT = 8;
    static final int OUTLINE = 9;
    static final int ROLES = 10;

    // Fixed tones for generated presets, measured in L*.
    private static final double[] LIGHT_TONES = {40, 100, 90, 10, 97, 100, 93, 10, 41, 86};
    private static final double[] DARK_TONES = {80, 20, 30, 90, 6, 12, 19, 90, 72, 26};
    // Accent roles carry the seed's colourfulness; neutrals only a tint of its hue.
    private static final double[] CHROMA = {-1, -1, -1, -1, 3, 3, 7, 3, 8, 7};
    private static final double MIN_ACCENT_CHROMA = 48;

    private Palette() {}

    /** ARGB colours indexed by the role constants. */
    static int[] of(int seed, boolean dark) {
        double[] lch = lch(seed);
        double accent = Math.max(lch[1], MIN_ACCENT_CHROMA);
        double[] tones = dark ? DARK_TONES : LIGHT_TONES;
        int[] colors = new int[ROLES];
        for (int role = 0; role < ROLES; role++) {
            double chroma = CHROMA[role] < 0 ? accent : CHROMA[role];
            colors[role] = fromLch(tones[role], chroma, lch[2]);
        }
        return colors;
    }

    /** L*, C and hue in degrees of an sRGB colour (CIE Lab, D65). */
    static double[] lch(int argb) {
        double[] lab = lab(argb);
        double hue = Math.toDegrees(Math.atan2(lab[2], lab[1]));
        if (hue < 0) hue += 360;
        return new double[]{lab[0], Math.hypot(lab[1], lab[2]), hue};
    }

    /** Lightness of an sRGB colour as CIE L*. */
    static double tone(int argb) { return lab(argb)[0]; }

    /**
     * The colour at this L* and hue with as much of the chroma as sRGB can show; chroma is
     * reduced, never the tone, so contrast is kept.
     */
    static int fromLch(double l, double chroma, double hue) {
        double radians = Math.toRadians(hue);
        double low = 0;
        double high = chroma;
        int best = toArgb(l, 0, 0);
        if (inGamut(l, chroma * Math.cos(radians), chroma * Math.sin(radians)))
            return toArgb(l, chroma * Math.cos(radians), chroma * Math.sin(radians));
        for (int i = 0; i < 24; i++) {
            double mid = (low + high) / 2;
            double a = mid * Math.cos(radians);
            double b = mid * Math.sin(radians);
            if (inGamut(l, a, b)) {
                low = mid;
                best = toArgb(l, a, b);
            } else {
                high = mid;
            }
        }
        return best;
    }

    private static final double XN = 0.95047;
    private static final double YN = 1.0;
    private static final double ZN = 1.08883;

    private static double[] lab(int argb) {
        double r = linear(((argb >> 16) & 0xFF) / 255.0);
        double g = linear(((argb >> 8) & 0xFF) / 255.0);
        double b = linear((argb & 0xFF) / 255.0);
        double x = (0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / XN;
        double y = (0.2126729 * r + 0.7151522 * g + 0.0721750 * b) / YN;
        double z = (0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / ZN;
        double fx = labF(x);
        double fy = labF(y);
        double fz = labF(z);
        return new double[]{116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)};
    }

    private static double[] linearRgb(double l, double a, double b) {
        double fy = (l + 16) / 116;
        double fx = fy + a / 500;
        double fz = fy - b / 200;
        double x = labInverse(fx) * XN;
        double y = labInverse(fy) * YN;
        double z = labInverse(fz) * ZN;
        return new double[]{
                3.2404542 * x - 1.5371385 * y - 0.4985314 * z,
                -0.9692660 * x + 1.8760108 * y + 0.0415560 * z,
                0.0556434 * x - 0.2040259 * y + 1.0572252 * z};
    }

    private static boolean inGamut(double l, double a, double b) {
        for (double channel : linearRgb(l, a, b))
            if (channel < -1e-4 || channel > 1 + 1e-4) return false;
        return true;
    }

    private static int toArgb(double l, double a, double b) {
        double[] rgb = linearRgb(l, a, b);
        int color = 0xFF000000;
        for (int i = 0; i < 3; i++) {
            int channel = (int) Math.round(Math.max(0, Math.min(1, gamma(rgb[i]))) * 255);
            color |= channel << (16 - 8 * i);
        }
        return color;
    }

    private static double linear(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double gamma(double c) {
        return c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1 / 2.4) - 0.055;
    }

    private static double labF(double t) {
        return t > 216.0 / 24389 ? Math.cbrt(t) : (24389.0 / 27 * t + 16) / 116;
    }

    private static double labInverse(double f) {
        double cube = f * f * f;
        return cube > 216.0 / 24389 ? cube : (116 * f - 16) / (24389.0 / 27);
    }
}
