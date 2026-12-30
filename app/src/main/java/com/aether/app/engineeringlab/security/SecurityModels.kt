package com.aether.app.engineeringlab.security

/**
 * Severity ladder shared by every Aether Security Center check.
 *
 * The order is the display order: Critical first. [rank] exists so findings can be sorted
 * without depending on enum ordinal.
 */
enum class Severity(val label: String, val rank: Int) {
    CRITICAL("Critical", 0),
    HIGH("High", 1),
    MEDIUM("Medium", 2),
    LOW("Low", 3),
    INFORMATIONAL("Informational", 4);

    companion object {
        fun fromLabel(label: String): Severity =
            entries.firstOrNull { it.label.equals(label.trim(), ignoreCase = true) } ?: INFORMATIONAL
    }
}

/** Which family of checks produced a finding. Drives the per-section filters in the UI. */
enum class SecurityCategory(val label: String) {
    SECRETS("Secrets"),
    MANIFEST("Manifest"),
    PERMISSIONS("Permissions"),
    WEBVIEW("WebView"),
    NETWORK("Network"),
    DEPENDENCIES("Dependencies")
}

/**
 * How sure a check is that the finding is real.
 *
 * A pattern match alone is not proof: a token-shaped string can be a fixture or a placeholder.
 * Confirmed means the match is a provider-issued credential shape with no placeholder markers,
 * Likely means the shape is right but the value is generic, and Review means the rule cannot tell
 * and a human should look. Reports keep this distinction so a heuristic hit is never presented as
 * a proven vulnerability.
 */
enum class Confidence(val label: String) {
    CONFIRMED("Confirmed"),
    LIKELY("Likely"),
    REVIEW("Needs review")
}

/**
 * One security finding. [evidence] is always already redacted: no scanner in this package ever
 * puts a live credential into a finding, because findings end up in JSON/HTML reports the user
 * can export and share.
 */
data class Finding(
    val ruleId: String,
    val title: String,
    val severity: Severity,
    val category: SecurityCategory,
    val file: String,
    val line: Int,
    val evidence: String,
    val remediation: String,
    val confidence: Confidence = Confidence.CONFIRMED,
) {
    /** `path:line` for the report table, or just the path for file-level findings. */
    val location: String get() = if (line > 0) "$file:$line" else file
}

/** Result of a whole-project scan. Immutable so the UI can hold it across recompositions. */
data class ScanReport(
    val findings: List<Finding>,
    val filesScanned: Int,
    val startedAtMillis: Long,
    val finishedAtMillis: Long,
    val skipped: List<String> = emptyList(),
) {
    val durationMillis: Long get() = (finishedAtMillis - startedAtMillis).coerceAtLeast(0)

    fun count(severity: Severity): Int = findings.count { it.severity == severity }

    val summary: Map<Severity, Int> get() = Severity.entries.associateWith { count(it) }

    val hasBlocking: Boolean get() = findings.any { it.severity == Severity.CRITICAL || it.severity == Severity.HIGH }

    /** Findings in display order: severity first, then file, then line. */
    fun sorted(): List<Finding> = findings.sortedWith(
        compareBy<Finding> { it.severity.rank }
            .thenBy { it.file }
            .thenBy { it.line }
            .thenBy { it.ruleId },
    )
}
