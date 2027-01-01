package com.aether.app.engineeringlab.security

/**
 * Runs every Security Center check over a [ProjectSource] and returns one report.
 *
 * The engine owns ordering, de-duplication and the file counter; each check owns its own rules.
 * Progress is reported per file so the UI can show a live counter on a large project.
 */
class SecurityScanEngine(
    private val source: ProjectSource,
    private val rules: List<SecretRule> = SecretRules.all,
    private val permissions: PermissionCatalog = PermissionCatalog,
    private val clock: () -> Long = { System.currentTimeMillis() },
    /**
     * Path fragments to leave out. A scanner's own rule table is a list of the patterns it looks for,
     * so scanning itself reports its rules as findings; excluding the package that holds them keeps
     * the report about the project. Empty by default, so a caller that wants everything gets it.
     */
    private val excludePathFragments: Set<String> = emptySet(),
) {

    fun scan(onProgress: ((scanned: Int) -> Unit)? = null): ScanReport {
        val started = clock()
        val secretScanner = SecretScanner(rules)
        val manifestAnalyzer = ManifestAnalyzer(permissions)
        val webViewAudit = WebViewAudit()
        val networkAudit = NetworkAudit()

        val findings = ArrayList<Finding>()
        val skipped = ArrayList<String>()
        var filesScanned = 0

        for (file in source.files()) {
            if (excludePathFragments.any { file.path.contains(it) }) continue
            filesScanned++
            if (file.path.endsWith("AndroidManifest.xml")) {
                findings += manifestAnalyzer.analyze(file.path, file.text)
            } else {
                findings += secretScanner.scan(file)
                if (file.path.endsWith(".kt") || file.path.endsWith(".java")) {
                    findings += webViewAudit.scan(file)
                    findings += networkAudit.scan(file)
                }
            }
            if (filesScanned % 25 == 0) onProgress?.invoke(filesScanned)
        }
        onProgress?.invoke(filesScanned)

        val deduplicated = findings
            .groupBy { Triple(it.ruleId, it.file, it.line) }
            .map { (_, group) -> demoteInTestTree(group.first()) }

        return ScanReport(
            findings = deduplicated.sortedWith(
                compareBy<Finding> { it.severity.rank }.thenBy { it.file }.thenBy { it.line }.thenBy { it.ruleId },
            ),
            filesScanned = filesScanned,
            startedAtMillis = started,
            finishedAtMillis = clock(),
            skipped = skipped,
        )
    }

    /**
     * A fixture that contains a token shape is still reported, because a fixture holding a real key
     * is a real leak, but one step lower and marked Likely so a report of the test tree does not
     * read as a live incident. Doing it here keeps every check consistent.
     */
    private fun demoteInTestTree(finding: Finding): Finding {
        if (!PathClassifier.isTestOrFixture(finding.file)) return finding
        if (finding.severity == Severity.INFORMATIONAL) return finding.copy(confidence = Confidence.REVIEW)
        val rank = (finding.severity.rank + 1).coerceAtMost(Severity.INFORMATIONAL.rank)
        return finding.copy(
            severity = Severity.entries.first { it.rank == rank },
            confidence = Confidence.LIKELY,
        )
    }
}
