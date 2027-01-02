package com.aether.app.engineeringlab.release

/** Which part of the version to move. */
enum class BumpPart { VERSION_CODE_ONLY, PATCH, MINOR, MAJOR }

/** One line to rewrite, with the exact text before and after. */
data class VersionEdit(val line: Int, val key: String, val from: String, val to: String)

data class BumpPlan(
    val versionCode: Int,
    val versionName: String,
    val edits: List<VersionEdit>,
) {
    val summary: String
        get() = "versionCode $versionCode, versionName $versionName"
}

/**
 * Computes the next version and the exact line edits that produce it, without writing anything.
 *
 * A release bump is a change to a file the user owns, so this returns a plan: the page shows the
 * two lines that would change, and the write happens only when the user confirms. Version names
 * follow semantic versioning when they already look semantic; anything else is bumped in its last
 * numeric component.
 */
object VersionBump {

    fun plan(config: ReleaseConfig, part: BumpPart): BumpPlan? {
        val currentCode = config.versionCode
        val currentName = config.versionName
        if (currentCode == null && currentName == null) return null
        val nextCode = (currentCode ?: 0) + 1
        val nextName = if (part == BumpPart.VERSION_CODE_ONLY) currentName.orEmpty() else bumpName(currentName, part)

        val edits = ArrayList<VersionEdit>()
        config.release["versionCode"]?.let { /* release blocks rarely pin a version; ignored */ }
        versionAssignment(config, "versionCode")?.let { assignment ->
            edits += VersionEdit(assignment.line, "versionCode", assignment.value, nextCode.toString())
        }
        if (part != BumpPart.VERSION_CODE_ONLY && nextName.isNotEmpty()) {
            versionAssignment(config, "versionName")?.let { assignment ->
                edits += VersionEdit(assignment.line, "versionName", assignment.value, nextName)
            }
        }
        return BumpPlan(nextCode, nextName.ifEmpty { currentName.orEmpty() }, edits)
    }

    /** `3.4` -> `3.4.1` for PATCH, `3.5` for MINOR, `4.0` for MAJOR. */
    fun bumpName(versionName: String?, part: BumpPart): String {
        val raw = versionName?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val suffix = raw.dropWhile { it.isDigit() || it == '.' }
        val numbers = raw.takeWhile { it.isDigit() || it == '.' }.split('.').mapNotNull { it.toIntOrNull() }
        if (numbers.isEmpty()) return raw
        val major = numbers.getOrElse(0) { 0 }
        val minor = numbers.getOrElse(1) { 0 }
        val patch = numbers.getOrElse(2) { 0 }
        val bumped = when (part) {
            BumpPart.MAJOR -> listOf(major + 1, 0, 0)
            BumpPart.MINOR -> listOf(major, minor + 1, 0)
            BumpPart.PATCH -> if (numbers.size >= 3) listOf(major, minor, patch + 1) else listOf(major, minor, 1)
            BumpPart.VERSION_CODE_ONLY -> numbers
        }
        val joined = if (part == BumpPart.PATCH || numbers.size >= 3) {
            bumped.joinToString(".")
        } else {
            bumped.take(2).joinToString(".")
        }
        return joined + suffix
    }

    /** The `versionCode`/`versionName` assignment that a release build actually reads. */
    fun versionAssignment(config: ReleaseConfig, key: String): GradleAssignment? =
        config.release[key] ?: config.defaultConfigAssignment(key)

    /** Applies a plan to the build script text. Lines are 1-based and replaced only where they match. */
    fun apply(text: String, plan: BumpPlan): String {
        if (plan.edits.isEmpty()) return text
        val lines = text.lines().toMutableList()
        for (edit in plan.edits) {
            val index = edit.line - 1
            if (index !in lines.indices) continue
            val original = lines[index]
            val quoted = original.contains("\"${edit.from}\"")
            val replacement = if (quoted) original.replace("\"${edit.from}\"", "\"${edit.to}\"")
            else original.replaceFirst(edit.from, edit.to)
            if (replacement != original) lines[index] = replacement
        }
        return lines.joinToString("\n")
    }
}
