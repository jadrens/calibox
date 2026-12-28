package dev.calibox.android

/**
 * Maps Android ComponentCallbacks2 trim levels to concrete in-process cache evictions.
 *
 * Numeric values match android.content.ComponentCallbacks2 so this policy stays JVM-testable.
 */
internal object MemoryTrimPolicy {
    const val TRIM_MEMORY_RUNNING_MODERATE: Int = 5
    const val TRIM_MEMORY_RUNNING_LOW: Int = 10
    const val TRIM_MEMORY_RUNNING_CRITICAL: Int = 15
    const val TRIM_MEMORY_UI_HIDDEN: Int = 20
    const val TRIM_MEMORY_BACKGROUND: Int = 40
    const val TRIM_MEMORY_MODERATE: Int = 60
    const val TRIM_MEMORY_COMPLETE: Int = 80

    data class TrimPlan(
        val clearIcons: Boolean,
        val clearMetadata: Boolean,
        val clearOwnerCache: Boolean,
    )

    fun plan(level: Int): TrimPlan {
        return when {
            level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_CRITICAL -> TrimPlan(
                clearIcons = true,
                clearMetadata = true,
                clearOwnerCache = true,
            )
            level >= TRIM_MEMORY_UI_HIDDEN -> TrimPlan(
                clearIcons = true,
                clearMetadata = false,
                clearOwnerCache = false,
            )
            level >= TRIM_MEMORY_RUNNING_LOW -> TrimPlan(
                clearIcons = true,
                clearMetadata = false,
                clearOwnerCache = true,
            )
            else -> TrimPlan(
                clearIcons = false,
                clearMetadata = false,
                clearOwnerCache = false,
            )
        }
    }
}
