package dev.calibox.android.app

import java.util.regex.Pattern

/** Explicit trailing {tag} names are the only relay-folding marker.  */
internal object RelayNames {
    private val NAME: Pattern = Pattern.compile("^([^{}\\r\\n]+)\\{([^{}\\r\\n]+)\\}$")

    fun base(name: String?): String? {
        val match = NAME.matcher(name)
        if (!match.matches() || match.group(1).trim { it <= ' ' }.isEmpty() || match.group(2).trim { it <= ' ' }
                .isEmpty()) return null
        return match.group(1)
    }

    fun group(names: List<String?>): MutableMap<String?, MutableList<String?>?> {
        val variants: MutableMap<String?, MutableList<String?>?> = LinkedHashMap<String?, MutableList<String?>?>()
        for (name in names) {
            val base = base(name)
            if (base != null) variants.computeIfAbsent(base) { ignored: String? -> java.util.ArrayList<String?>() }!!
                .add(name)
        }
        return variants
    }
}
