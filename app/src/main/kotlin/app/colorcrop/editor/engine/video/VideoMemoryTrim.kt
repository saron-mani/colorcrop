package app.colorcrop.editor.engine.video

/**
 * Pure policy for the memory-pressure trim hook. Kept free of Android types
 * so JVM tests can cover the thresholds.
 */
object VideoMemoryTrim {
    /** `ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW` (level 10). */
    const val LEVEL_RUNNING_LOW: Int = 10

    /** `ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN` (level 20). */
    const val LEVEL_UI_HIDDEN: Int = 20

    /** Equivalent to legacy severe low-memory pressure (level 80, avoids deprecated API constant). */
    const val LEVEL_LOW_MEMORY: Int = 80

    /** Whether non-essential temporary caches should be deleted. */
    fun shouldTrimCaches(level: Int): Boolean = level >= LEVEL_RUNNING_LOW

    /** Whether the cached share copies can be deleted (app no longer visible). */
    fun shouldTrimShareCache(level: Int): Boolean = level >= LEVEL_UI_HIDDEN
}
