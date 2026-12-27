package dev.calibox.android.app

import java.util.*

/** Bounded incoming logs and one outstanding flush, even under continuous traffic.  */
internal class PendingLogs<T : Any>(private val limit: Int) {
    private val entries = ArrayDeque<T>()
    private var scheduled = false

    @Synchronized
    fun offer(entry: T): Boolean {
        if (entries.size == limit) entries.removeFirst()
        entries.addLast(entry)
        if (scheduled) return false
        scheduled = true
        return true
    }

    @Synchronized
    fun drain(paused: Boolean): MutableList<T> {
        scheduled = false
        if (paused) return mutableListOf<T>()
        val result: MutableList<T> = ArrayList<T>(entries)
        entries.clear()
        return result
    }

    @Synchronized
    fun clear() {
        entries.clear()
        scheduled = false
    }
}
