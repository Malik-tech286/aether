package com.aether.app.engineeringlab.release

/** One changelog line, parsed from a conventional commit subject. */
data class ChangelogEntry(val type: String, val scope: String?, val text: String) {
    val group: String
        get() = when (type.lowercase()) {
            "feat", "feature" -> "Added"
            "fix", "bugfix" -> "Fixed"
            "perf" -> "Performance"
            "refactor", "revert" -> "Changed"
            "docs" -> "Documentation"
            "test", "tests" -> "Tests"
            "build", "ci", "chore", "style" -> "Maintenance"
            else -> "Other"
        }
}

/**
 * Builds a release changelog from commit subjects.
 *
 * A changelog that lists "update stuff" is noise, so entries are grouped by conventional-commit
 * type when the subject has one, and untyped subjects land under Other instead of being dropped.
 * The output is Markdown the user can paste into release notes.
 */
object ChangelogGenerator {

    private val conventional = Regex("""^(\w+)(?:\(([^)]+)\))?!?:\s*(.+)$""")

    fun parse(subjects: List<String>): List<ChangelogEntry> = subjects.mapNotNull { subject ->
        val line = subject.trim()
        if (line.isEmpty() || line.startsWith("Merge ")) return@mapNotNull null
        val match = conventional.find(line)
        if (match != null) {
            ChangelogEntry(
                type = match.groupValues[1],
                scope = match.groupValues[2].takeIf { it.isNotBlank() },
                text = match.groupValues[3].trim(),
            )
        } else {
            ChangelogEntry("other", null, line)
        }
    }

    fun render(versionName: String, entries: List<ChangelogEntry>): String {
        if (entries.isEmpty()) return "## $versionName\n\nNo changes listed.\n"
        val builder = StringBuilder()
        builder.append("## ").append(versionName).append("\n\n")
        val order = listOf("Added", "Fixed", "Performance", "Changed", "Documentation", "Tests", "Maintenance", "Other")
        entries.groupBy { it.group }.forEach { (group, groupEntries) ->
            builder.append("### ").append(group).append("\n")
            groupEntries.forEach { entry ->
                builder.append("- ")
                entry.scope?.let { builder.append("**").append(it).append("**: ") }
                builder.append(entry.text).append("\n")
            }
            builder.append("\n")
        }
        return builder.toString().trimEnd() + "\n"
    }

    /** Groups in the order a reader expects, not the order they happened to appear. */
    fun order(entries: List<ChangelogEntry>): List<ChangelogEntry> {
        val groups = listOf("Added", "Fixed", "Performance", "Changed", "Documentation", "Tests", "Maintenance", "Other")
        return entries.sortedBy { groups.indexOf(it.group).let { index -> if (index < 0) groups.size else index } }
    }
}
