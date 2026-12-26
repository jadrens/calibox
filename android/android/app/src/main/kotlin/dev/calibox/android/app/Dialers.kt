package dev.calibox.android.app

/**
 * Which hop each outbound dials through, as reported by /dialers. The rules match the web
 * dashboard's modules/dialers/hooks.ts. Free of Android classes, so the host tests cover it.
 */
internal object Dialers {
    const val ALL: String = "all"
    const val CHAINED: String = "chained"
    const val OVERRIDDEN: String = "overridden"

    class Group(val name: String, val now: String, val all: List<String>)

    class Item(
        val name: String,
        val default: String,
        /** Set by hand at runtime; null when the profile's own hop is in use.  */
        val override: String?,
        val selected: String,
        val now: String,
        val groups: List<Group>,
        val locked: Boolean,
        /** Null from cores that don't list them.  */
        val candidates: List<String>?
    ) {
        val overridden: Boolean get() = override != null
        val chained: Boolean get() = now.isNotEmpty() && now != "DIRECT"

        fun hop(): String = when {
            selected.isNotEmpty() && selected != now -> "$selected ($now)"
            now.isNotEmpty() -> now
            else -> "DIRECT"
        }

        fun choices(outbounds: List<String>): List<String> = when {
            locked -> emptyList()
            candidates != null -> candidates
            groups.isNotEmpty() -> groups.flatMap { it.all }.filter { it != name }.distinct()
            else -> listOf("DIRECT") + outbounds.filter { it != name }
        }

        fun editable(outbounds: List<String>): Boolean =
            !locked && (groups.isNotEmpty() || choices(outbounds).isNotEmpty())
    }

    /** Overridden first, then chained, then by name.  */
    fun visible(items: List<Item>, view: String?, query: String): List<Item> {
        val q = query.trim().lowercase()
        return items
            .filter {
                when (view) {
                    CHAINED -> it.chained
                    OVERRIDDEN -> it.overridden
                    else -> true
                }
            }
            .filter { item ->
                q.isEmpty() || listOf(item.name, item.default, item.selected, item.now).any { q in it.lowercase() }
                        || item.groups.any { g -> q in g.name.lowercase() || g.all.any { q in it.lowercase() } }
            }
            .sortedWith(compareBy({ !it.overridden }, { !it.chained }, { it.name.lowercase() }))
    }
}
