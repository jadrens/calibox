package dev.calibox.android.app

/** Main-thread state for one group's serialized PUTs and its latest optimistic choice.  */
internal class SelectionQueue(private var desired: String) {
    private var confirmed: String
    private var running = false

    init {
        confirmed = desired
    }

    fun choose(node: String): String? {
        desired = node
        if (running) return null
        running = true
        return node
    }

    fun complete(sent: String, success: Boolean): String? {
        if (success) confirmed = sent
        if (desired == sent && !success) desired = confirmed
        if (desired != confirmed) return desired
        running = false
        return null
    }

    fun shown(): String {
        return desired
    }

    fun running(): Boolean {
        return running
    }
}
