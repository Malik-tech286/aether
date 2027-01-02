package com.aether.app.engineeringlab.release

/** One entry inside an APK, as read from the zip directory. */
data class ApkEntry(val name: String, val size: Long, val compressedSize: Long = size)

/** Where an APK's bytes go. */
data class ApkSizeReport(
    val totalBytes: Long,
    val byCategory: Map<String, Long>,
    val largest: List<ApkEntry>,
    val dexFiles: Int,
    val nativeLibraries: Int,
    val entryCount: Int,
) {
    fun share(category: String): Double =
        if (totalBytes <= 0) 0.0 else (byCategory[category] ?: 0L).toDouble() / totalBytes

    companion object {
        fun human(bytes: Long): String = when {
            bytes >= 1_048_576 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1_048_576.0)
            bytes >= 1024 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}

/**
 * Breaks an APK down by what the bytes are for, from the zip's own entry table.
 *
 * Reading the entry table needs no Android SDK and no signing key, so the page can show where the
 * size goes before any build exists. It reports sizes, not content: an entry name is all it reads.
 */
object ApkAnalyzer {

    fun analyze(entries: List<ApkEntry>): ApkSizeReport {
        val categories = LinkedHashMap<String, Long>()
        for (entry in entries) {
            categories[category(entry.name)] = (categories[category(entry.name)] ?: 0L) + entry.size
        }
        return ApkSizeReport(
            totalBytes = entries.sumOf { it.size },
            byCategory = categories.entries.sortedByDescending { it.value }.associate { it.key to it.value },
            largest = entries.sortedByDescending { it.size }.take(10),
            dexFiles = entries.count { it.name.matches(Regex("""classes\d*\.dex""")) },
            nativeLibraries = entries.count { it.name.startsWith("lib/") && it.name.endsWith(".so") },
            entryCount = entries.size,
        )
    }

    fun category(name: String): String = when {
        name.matches(Regex("""classes\d*\.dex""")) -> "DEX code"
        name.startsWith("lib/") && name.endsWith(".so") -> "Native libraries"
        name.startsWith("res/") -> "Resources"
        name.startsWith("assets/") -> "Assets"
        name.startsWith("META-INF/") -> "Signature and metadata"
        name == "resources.arsc" -> "Resource table"
        name == "AndroidManifest.xml" -> "Manifest"
        name.startsWith("kotlin/") -> "Kotlin metadata"
        else -> "Other"
    }
}
