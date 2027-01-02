package com.aether.app.engineeringlab.testing

/** One test case as the runner reported it. */
data class TestCase(
    val suite: String,
    val name: String,
    val timeSeconds: Double = 0.0,
    val status: TestStatus = TestStatus.PASSED,
    val message: String? = null,
) {
    val displayName: String get() = if (suite.isBlank()) name else "$suite.$name"
}

enum class TestStatus { PASSED, FAILED, ERROR, SKIPPED }

/** Totals for one run, from the JUnit XML the test task writes. */
data class TestRunSummary(
    val suites: Int,
    val cases: List<TestCase>,
    val durationSeconds: Double,
) {
    val total: Int get() = cases.size
    val passed: Int get() = cases.count { it.status == TestStatus.PASSED }
    val failed: Int get() = cases.count { it.status == TestStatus.FAILED || it.status == TestStatus.ERROR }
    val skipped: Int get() = cases.count { it.status == TestStatus.SKIPPED }
    val ok: Boolean get() = failed == 0 && total > 0

    val failures: List<TestCase> get() = cases.filter { it.status == TestStatus.FAILED || it.status == TestStatus.ERROR }
}

/**
 * Reads the JUnit XML that `:app:testDebugUnitTest` writes.
 *
 * The format is flat enough to parse without an XML library, which keeps this working on device and
 * in a plain JVM test. Attributes are read by name rather than by position, because Gradle, AGP and
 * the test runners disagree about attribute order and about which optional attributes they emit.
 */
object JUnitXmlParser {

    fun parse(xml: String): TestRunSummary {
        val suiteBlocks = Regex("""<testsuite\b([^>]*)>(.*?)</testsuite>""", setOf(RegexOption.DOT_MATCHES_ALL))
            .findAll(xml).toList()
        if (suiteBlocks.isEmpty()) {
            // A single <testsuite .../> with no children, or a bare <testcase> list.
            val cases = parseCases(xml, "")
            return TestRunSummary(suites = if (cases.isEmpty()) 0 else 1, cases = cases, durationSeconds = 0.0)
        }
        val allCases = ArrayList<TestCase>()
        var duration = 0.0
        suiteBlocks.forEach { block ->
            val attributes = attributes(block.groupValues[1])
            val suiteName = attributes["name"].orEmpty()
            duration += attributes["time"]?.toDoubleOrNull() ?: 0.0
            allCases += parseCases(block.groupValues[2], suiteName)
        }
        return TestRunSummary(suites = suiteBlocks.size, cases = allCases, durationSeconds = duration)
    }

    private fun parseCases(body: String, suiteName: String): List<TestCase> {
        val pattern = Regex("""<testcase\b([^>]*?)(/>|>(.*?)</testcase>)""", setOf(RegexOption.DOT_MATCHES_ALL))
        return pattern.findAll(body).mapNotNull { match ->
            val attributes = attributes(match.groupValues[1])
            val name = attributes["name"] ?: return@mapNotNull null
            val inner = match.groupValues[3]
            val status = when {
                inner.contains("<failure") -> TestStatus.FAILED
                inner.contains("<error") -> TestStatus.ERROR
                inner.contains("<skipped") -> TestStatus.SKIPPED
                else -> TestStatus.PASSED
            }
            val message = when (status) {
                TestStatus.FAILED, TestStatus.ERROR ->
                    Regex("""message="([^"]*)"""").find(inner)?.groupValues?.get(1)?.take(300)
                        ?: Regex("""<(?:failure|error)[^>]*>([^<]{0,300})""").find(inner)?.groupValues?.get(1)?.trim()
                else -> null
            }
            TestCase(
                suite = attributes["classname"] ?: suiteName,
                name = name,
                timeSeconds = attributes["time"]?.toDoubleOrNull() ?: 0.0,
                status = status,
                message = message,
            )
        }.toList()
    }

    private fun attributes(text: String): Map<String, String> {
        val pattern = Regex("""([A-Za-z_][A-Za-z0-9_:-]*)\s*=\s*"([^"]*)"""")
        return pattern.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }

    /** Merges several report files, as a test task writes one per test class. */
    fun merge(summaries: List<TestRunSummary>): TestRunSummary = TestRunSummary(
        suites = summaries.sumOf { it.suites },
        cases = summaries.flatMap { it.cases },
        durationSeconds = summaries.sumOf { it.durationSeconds },
    )
}

/** A compile error or warning from a Gradle build log, with the position a person can open. */
data class BuildDiagnostic(
    val file: String,
    val line: Int,
    val column: Int = 0,
    val message: String,
    val isError: Boolean = true,
)

/**
 * Finds compiler diagnostics in Gradle output.
 *
 * Kotlin prints `e: file:///path/File.kt:12:34 message`, Java prints `path/File.java:12: error:
 * message`, and Gradle's own failures print `What went wrong:`. All three are recognised; anything
 * else is left out rather than guessed at.
 */
object BuildLogParser {

    private val kotlin = Regex("""^([ew]): (?:file://)?([^:]+):(\d+):(\d+)\s+(.*)$""")
    private val javac = Regex("""^([^:\s]+\.java):(\d+):\s*(error|warning):\s*(.*)$""")
    private val failureHeader = Regex("""^\* What went wrong:$""")

    fun diagnostics(output: String): List<BuildDiagnostic> {
        val diagnostics = ArrayList<BuildDiagnostic>()
        val lines = output.lines()
        for ((index, raw) in lines.withIndex()) {
            val line = raw.trimEnd()
            kotlin.find(line)?.let { match ->
                diagnostics += BuildDiagnostic(
                    file = cleanPath(match.groupValues[2]),
                    line = match.groupValues[3].toIntOrNull() ?: 0,
                    column = match.groupValues[4].toIntOrNull() ?: 0,
                    message = match.groupValues[5].trim(),
                    isError = match.groupValues[1] == "e",
                )
                return@let
            }
            javac.find(line)?.let { match ->
                diagnostics += BuildDiagnostic(
                    file = cleanPath(match.groupValues[1]),
                    line = match.groupValues[2].toIntOrNull() ?: 0,
                    message = match.groupValues[4].trim(),
                    isError = match.groupValues[3] == "error",
                )
                return@let
            }
            if (failureHeader.matches(line)) {
                val detail = lines.drop(index + 1).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                if (detail.isNotEmpty()) {
                    diagnostics += BuildDiagnostic(file = "", line = 0, message = detail, isError = true)
                }
            }
        }
        return diagnostics
    }

    private fun cleanPath(path: String): String =
        path.removePrefix("file://").substringAfter("/workspace/", path.removePrefix("file://"))
}

/** A crash found in logcat output. */
data class CrashReport(val process: String, val exception: String, val frames: List<String>) {
    val summary: String get() = "$process: $exception"
}

/**
 * Detects application crashes in logcat output.
 *
 * Android prints `FATAL EXCEPTION: main` followed by the process name and the stack, so the detector
 * reads forward from that marker instead of scanning for exception names, which also appear in
 * caught-and-logged errors.
 */
object CrashDetector {

    /** The message part of a logcat line, or the whole line when it carries no tag. */
    private fun payloadOf(line: String): String {
        val trimmed = line.trim()
        val tagEnd = trimmed.indexOf("AndroidRuntime:")
        return if (tagEnd >= 0) trimmed.substring(tagEnd + "AndroidRuntime:".length).trim() else trimmed
    }

    fun crashes(logcat: String): List<CrashReport> {
        val lines = logcat.lines()
        val crashes = ArrayList<CrashReport>()
        var index = 0
        while (index < lines.size) {
            if (lines[index].contains("FATAL EXCEPTION")) {
                val block = lines.drop(index).take(40)
                val processLine = block.firstOrNull { it.contains("Process:") } ?: ""
                val process = processLine.substringAfter("Process:", "").substringBefore(",").trim()
                val exception = block.map { payloadOf(it) }
                    .firstOrNull { it.contains("Exception") || it.contains("Error:") }
                    .orEmpty()
                // A logcat line is "E/AndroidRuntime:     at com.x.Y(Z.kt:1)"; a captured stack is
                // just "    at com.x.Y(Z.kt:1)". Both are read by looking past the tag.
                val frames = block.map { payloadOf(it) }.filter { it.startsWith("at ") }.take(10)
                crashes += CrashReport(process = process.ifEmpty { "unknown" }, exception = exception, frames = frames)
            }
            index++
        }
        return crashes
    }
}

/** What the Test Lab found in one project: the tests that exist and the last run's result. */
data class TestLabSnapshot(
    val unitTestFiles: List<String>,
    val instrumentationTestFiles: List<String>,
    val lastRun: TestRunSummary? = null,
    /** The same run split by the module that produced each report, so a total is never unattributed. */
    val moduleSummaries: Map<String, TestRunSummary> = emptyMap(),
    /** Outcome of the run that produced [lastRun]; null before any run in this session. */
    val lastRunStatus: TestRunStatus? = null,
    val runId: String? = null,
    val diagnostics: List<BuildDiagnostic> = emptyList(),
    val crashes: List<CrashReport> = emptyList(),
    val notes: List<String> = emptyList(),
) {
    val hasTests: Boolean get() = unitTestFiles.isNotEmpty() || instrumentationTestFiles.isNotEmpty()
}

/** Finds the test sources a project already has, without running anything. */
object TestDiscovery {

    fun discover(paths: List<String>): TestLabSnapshot {
        val unit = paths.filter { path ->
            (path.contains("/src/test/") || path.startsWith("src/test/")) &&
                (path.endsWith(".kt") || path.endsWith(".java"))
        }.sorted()
        val instrumentation = paths.filter { path ->
            (path.contains("/src/androidTest/") || path.startsWith("src/androidTest/")) &&
                (path.endsWith(".kt") || path.endsWith(".java"))
        }.sorted()
        val notes = buildList {
            if (unit.isEmpty() && instrumentation.isEmpty()) {
                add("No unit or instrumentation test sources were found in this project.")
            }
            if (instrumentation.isNotEmpty()) {
                add("${instrumentation.size} instrumentation test files exist. Running them needs a device or emulator; this page does not claim a device run.")
            }
        }
        return TestLabSnapshot(unit, instrumentation, notes = notes)
    }
}
