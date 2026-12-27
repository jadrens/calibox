package dev.calibox.android.app

/**
 * Search text as combined filters: every space-separated term must match. "field:value" looks in
 * one field only, a leading "-" excludes, and quotes keep spaces inside a value.
 */
internal class QueryFilter private constructor(private val terms: List<Term>) {
    private class Term(
        val field: String?,
        val value: String,
        val negate: Boolean,
        val plainText: String = if (field != null) "$field:$value" else value
    )

    fun isEmpty(): Boolean = terms.isEmpty()

    /** [fields] maps lower-case field names (and aliases) to their text.  */
    fun matches(fields: Map<String, String?>): Boolean {
        if (terms.isEmpty()) return true
        for (term in terms) {
            val found = if (term.field != null && fields.containsKey(term.field)) {
                fields[term.field]?.contains(term.value, ignoreCase = true) == true
            } else {
                fields.values.any { it?.contains(term.plainText, ignoreCase = true) == true }
            }
            if (found == term.negate) return false
        }
        return true
    }

    /**
     * Allocation-free field matching: [fieldLookup] returns non-null (use "" for empty) when the
     * field name is recognized, or null for unknown field names (which fall back to [anyFieldMatches]).
     */
    fun matches(fieldLookup: (String) -> String?, anyFieldMatches: (String) -> Boolean): Boolean {
        if (terms.isEmpty()) return true
        for (term in terms) {
            val target = if (term.field != null) fieldLookup(term.field) else null
            val found = if (target != null) {
                target.contains(term.value, ignoreCase = true)
            } else {
                anyFieldMatches(term.plainText)
            }
            if (found == term.negate) return false
        }
        return true
    }

    companion object {
        fun parse(query: String): QueryFilter {
            val terms = ArrayList<Term>()
            for (word in split(query)) {
                var text = word
                val negate = text.length > 1 && text.startsWith("-")
                if (negate) text = text.substring(1)
                val colon = text.indexOf(':')
                val field = if (colon > 0 && colon < text.length - 1) text.substring(0, colon).lowercase() else null
                val value = (if (field != null) text.substring(colon + 1) else text).lowercase()
                if (value.isNotEmpty()) terms.add(Term(field, value, negate))
            }
            return QueryFilter(terms)
        }

        /** A term that matches [value] in [field], quoted when it has spaces.  */
        fun term(field: String, value: String): String {
            return if (value.any { it.isWhitespace() }) "$field:\"${value.replace("\"", "")}\"" else "$field:$value"
        }

        private fun split(query: String): List<String> {
            val words = ArrayList<String>()
            val word = StringBuilder()
            var quoted = false
            for (c in query) {
                if (c == '"') quoted = !quoted
                else if (c.isWhitespace() && !quoted) {
                    if (word.isNotEmpty()) words.add(word.toString())
                    word.setLength(0)
                } else word.append(c)
            }
            if (word.isNotEmpty()) words.add(word.toString())
            return words
        }
    }
}
