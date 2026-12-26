package dev.calibox.android.app

/**
 * Search text as combined filters: every space-separated term must match. "field:value" looks in
 * one field only, a leading "-" excludes, and quotes keep spaces inside a value.
 */
internal class QueryFilter private constructor(private val terms: List<Term>) {
    private class Term(val field: String?, val value: String, val negate: Boolean)

    fun isEmpty(): Boolean = terms.isEmpty()

    /** [fields] maps lower-case field names (and aliases) to their text.  */
    fun matches(fields: Map<String, String?>): Boolean {
        for (term in terms) {
            val found = if (term.field != null && fields.containsKey(term.field)) {
                fields[term.field].orEmpty().lowercase().contains(term.value)
            } else {
                val text = if (term.field != null) term.field + ":" + term.value else term.value
                fields.values.any { it.orEmpty().lowercase().contains(text) }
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
