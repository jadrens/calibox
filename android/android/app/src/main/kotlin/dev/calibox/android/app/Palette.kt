package dev.calibox.android.app

import kotlin.math.*

/**
 * Tonal palette from one seed colour, in the spirit of Material 3: every role is the seed's hue
 * at a fixed CIE L* tone, so contrast stays the same whichever colour is picked. Plain Java, so
 * the host regression tests cover it.
 */
internal object Palette {
    // Roles, in the order of the arrays below.
    const val PRIMARY: Int = 0
    const val ON_PRIMARY: Int = 1
    const val PRIMARY_CONTAINER: Int = 2
    const val ON_PRIMARY_CONTAINER: Int = 3
    const val BACKGROUND: Int = 4
    const val SURFACE: Int = 5
    const val SURFACE_VARIANT: Int = 6
    const val ON_SURFACE: Int = 7
    const val ON_SURFACE_VARIANT: Int = 8
    const val OUTLINE: Int = 9
    const val ROLES: Int = 10

    // Fixed tones for generated presets, measured in L*.
    private val LIGHT_TONES = doubleArrayOf(40.0, 100.0, 90.0, 10.0, 97.0, 100.0, 93.0, 10.0, 41.0, 86.0)
    private val DARK_TONES = doubleArrayOf(80.0, 20.0, 30.0, 90.0, 6.0, 12.0, 19.0, 90.0, 72.0, 26.0)

    // Accent roles carry the seed's colourfulness; neutrals only a tint of its hue.
    private val CHROMA = doubleArrayOf(-1.0, -1.0, -1.0, -1.0, 3.0, 3.0, 7.0, 3.0, 8.0, 7.0)
    private const val MIN_ACCENT_CHROMA = 48.0

    /** ARGB colours indexed by the role constants.  */
    fun of(seed: Int, dark: Boolean): IntArray {
        val lch = lch(seed)
        val accent = max(lch[1], MIN_ACCENT_CHROMA)
        val tones = if (dark) DARK_TONES else LIGHT_TONES
        val colors = IntArray(ROLES)
        for (role in 0..<ROLES) {
            val chroma = if (CHROMA[role] < 0) accent else CHROMA[role]
            colors[role] = fromLch(tones[role], chroma, lch[2])
        }
        return colors
    }

    /** L*, C and hue in degrees of an sRGB colour (CIE Lab, D65).  */
    fun lch(argb: Int): DoubleArray {
        val lab = lab(argb)
        var hue = Math.toDegrees(atan2(lab[2], lab[1]))
        if (hue < 0) hue += 360.0
        return doubleArrayOf(lab[0], hypot(lab[1], lab[2]), hue)
    }

    /** Lightness of an sRGB colour as CIE L*.  */
    fun tone(argb: Int): Double {
        return lab(argb)[0]
    }

    /**
     * The colour at this L* and hue with as much of the chroma as sRGB can show; chroma is
     * reduced, never the tone, so contrast is kept.
     */
    fun fromLch(l: Double, chroma: Double, hue: Double): Int {
        val radians = Math.toRadians(hue)
        var low = 0.0
        var high = chroma
        var best = toArgb(l, 0.0, 0.0)
        if (inGamut(l, chroma * cos(radians), chroma * sin(radians))) return toArgb(
            l,
            chroma * cos(radians),
            chroma * sin(radians)
        )
        for (i in 0..23) {
            val mid = (low + high) / 2
            val a = mid * cos(radians)
            val b = mid * sin(radians)
            if (inGamut(l, a, b)) {
                low = mid
                best = toArgb(l, a, b)
            } else {
                high = mid
            }
        }
        return best
    }

    /** A colour laid over an opaque one, like CSS color-mix with transparent.  */
    fun blend(over: Int, under: Int, amount: Float): Int {
        var color = 0xFF shl 24
        for (shift in intArrayOf(16, 8, 0)) {
            val a = (over shr shift) and 0xFF
            val b = (under shr shift) and 0xFF
            color = color or (Math.round(a * amount + b * (1 - amount)) shl shift)
        }
        return color
    }

    private const val XN = 0.95047
    private const val YN = 1.0
    private const val ZN = 1.08883

    private fun lab(argb: Int): DoubleArray {
        val r = linear(((argb shr 16) and 0xFF) / 255.0)
        val g = linear(((argb shr 8) and 0xFF) / 255.0)
        val b = linear((argb and 0xFF) / 255.0)
        val x = (0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / XN
        val y = (0.2126729 * r + 0.7151522 * g + 0.0721750 * b) / YN
        val z = (0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / ZN
        val fx = labF(x)
        val fy = labF(y)
        val fz = labF(z)
        return doubleArrayOf(116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz))
    }

    private fun linearRgb(l: Double, a: Double, b: Double): DoubleArray {
        val fy = (l + 16) / 116
        val fx = fy + a / 500
        val fz = fy - b / 200
        val x = labInverse(fx) * XN
        val y = labInverse(fy) * YN
        val z = labInverse(fz) * ZN
        return doubleArrayOf(
            3.2404542 * x - 1.5371385 * y - 0.4985314 * z,
            -0.9692660 * x + 1.8760108 * y + 0.0415560 * z,
            0.0556434 * x - 0.2040259 * y + 1.0572252 * z
        )
    }

    private fun inGamut(l: Double, a: Double, b: Double): Boolean {
        for (channel in linearRgb(l, a, b)) if (channel < -1e-4 || channel > 1 + 1e-4) return false
        return true
    }

    private fun toArgb(l: Double, a: Double, b: Double): Int {
        val rgb = linearRgb(l, a, b)
        var color = -0x1000000
        for (i in 0..2) {
            val channel = Math.round(max(0.0, min(1.0, gamma(rgb[i]))) * 255).toInt()
            color = color or (channel shl (16 - 8 * i))
        }
        return color
    }

    private fun linear(c: Double): Double {
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun gamma(c: Double): Double {
        return if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1 / 2.4) - 0.055
    }

    private fun labF(t: Double): Double {
        return if (t > 216.0 / 24389) cbrt(t) else (24389.0 / 27 * t + 16) / 116
    }

    private fun labInverse(f: Double): Double {
        val cube = f * f * f
        return if (cube > 216.0 / 24389) cube else (116 * f - 16) / (24389.0 / 27)
    }
}
