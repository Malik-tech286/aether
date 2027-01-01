package com.aether.app.engineeringlab

import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the newest result of each lab page for the life of the process.
 *
 * The pages hold their results in `remember`, which a configuration change (rotation, split screen,
 * a theme change) throws away, so a finished security scan used to disappear and had to be run again.
 * Keeping the last result here means the page reopens with what it already found. Nothing is written
 * to disk: a restart starts clean rather than showing a report that may no longer describe the files.
 */
object LabStateCache {

    private val entries = ConcurrentHashMap<String, Any>()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(key: String): T? = entries[key] as T?

    fun put(key: String, value: Any) {
        entries[key] = value
    }

    fun remove(key: String) {
        entries.remove(key)
    }

    /** The key for one page in one workspace, so two projects never show each other's results. */
    fun key(system: String, workspacePath: String?): String = system + ":" + (workspacePath ?: "none")
}
