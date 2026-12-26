package dev.calibox.android.app

import kotlin.math.round

/** Request identity and strict result validation, independent of JSON's default coercions.  */
internal object LatencyResults {
    fun key(url: String, node: String?): String {
        return url.length.toString() + ":" + url + node
    }

    fun probeFailed(code: Int, message: String): Boolean {
        return code == 504 && message == "Timeout"
                || code == 503 && message == "An error occurred in the delay test"
    }

    fun value(value: Any?): Int? {
        if (value !is Number) return null
        val delay = value.toDouble()
        if (delay < 0 || delay > Int.MAX_VALUE || delay != round(delay)) return null
        return delay.toInt()
    }
}
