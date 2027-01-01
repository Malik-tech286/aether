package com.aether.app.engineeringlab.testing

/** What a test run actually did, as opposed to what its files contain. */
enum class TestRunStatus {
    RUNNING,
    PASSED,
    FAILED,
    CANCELLED,
    NO_RESULTS,
}

/**
 * Decides the outcome of a test run from the facts of the run, not from whatever XML happens to be
 * on disk.
 *
 * The failure this prevents: Gradle leaves `app/build/test-results/...` behind, so a run that fails
 * to compile - or that never starts - used to display the previous run's green results. The command
 * therefore clears that directory before running ([command]), and the outcome is decided here from
 * the exit code, the timeout, cancellation and the summary that was written during this run.
 */
object TestRunTracker {

    /**
     * Gradle's unit-test task for [module], with last run's reports cleared first.
     *
     * The module is not assumed to be `:app`: a project can name it anything, and running the wrong
     * task would report another module's tests.
     */
    fun command(module: String = ":app"): String {
        // Clearing only `app`'s directory would leave another module's last-run XML in place, which is
        // exactly how a stale green result gets shown. An empty module means "every module", so the
        // clear covers every results directory the tree has.
        val clear = if (module.isBlank()) {
            "find . -type d -path '*/build/test-results/testDebugUnitTest' -prune -exec rm -rf {} +"
        } else {
            "rm -rf " + module.removePrefix(":").replace(':', '/').ifBlank { "app" } +
                "/build/test-results/testDebugUnitTest"
        }
        return clear + " && ./gradlew " + taskSelector(module) + " --console=plain"
    }

    /** Every module that has unit tests, as Gradle paths: `app/src/test/...` gives `:app`. */
    fun modulesOf(testPaths: List<String>): List<String> = testPaths.mapNotNull { path ->
        val index = path.indexOf("/src/test/")
        if (index <= 0) null else ":" + path.substring(0, index).replace('/', ':')
    }.distinct().sorted()

    /** Where the test task writes JUnit XML for [modules], relative to the workspace root. */
    fun resultDirectories(modules: List<String>): List<String> {
        val paths = modules.map { it.removePrefix(":") }.filter { it.isNotBlank() }
        return (if (paths.isEmpty()) listOf("app") else paths)
            .map { it.replace(':', '/') + "/build/test-results/testDebugUnitTest" }
            .distinct()
    }

    /** The module a test path belongs to: `app/src/test/...` means `:app`. */
    fun moduleOf(testPaths: List<String>, fallback: String = ":app"): String {
        val modules = modulesOf(testPaths)
        return when {
            modules.isEmpty() -> fallback
            modules.size == 1 -> modules.first()
            // More than one module has tests: run them all rather than guessing one.
            else -> ""
        }
    }

    fun classify(
        exitCode: Int?,
        timedOut: Boolean,
        cancelled: Boolean,
        summary: TestRunSummary?,
    ): TestRunStatus = when {
        cancelled -> TestRunStatus.CANCELLED
        timedOut -> TestRunStatus.FAILED
        summary == null -> TestRunStatus.NO_RESULTS
        summary.failed > 0 -> TestRunStatus.FAILED
        exitCode != null && exitCode != 0 -> TestRunStatus.FAILED
        else -> TestRunStatus.PASSED
    }

    /** The Gradle task selector for [module]; an empty module means "every module". */
    fun taskSelector(module: String): String {
        // A Gradle task path keeps the project separators: `:core:data:testDebugUnitTest`.
        val path = module.removePrefix(":")
        return if (path.isBlank()) "testDebugUnitTest" else ":$path:testDebugUnitTest"
    }

    /** The one line the page shows; never says "passed" unless the run passed. */
    fun describe(status: TestRunStatus, summary: TestRunSummary?, exitCode: Int?): String = when (status) {
        TestRunStatus.RUNNING -> "Running the test task…"
        TestRunStatus.CANCELLED -> "The run was cancelled. Its result is unknown."
        TestRunStatus.NO_RESULTS -> "The test task produced no results" +
            (exitCode?.let { " (exit code $it)" } ?: "") + ". Nothing is claimed about these tests."
        TestRunStatus.FAILED -> summary?.let { "${it.failed} failed, ${it.passed} passed" }
            ?: "The test task failed before writing results."
        TestRunStatus.PASSED -> summary?.let { "${it.passed} passed in ${(it.durationSeconds * 1000).toInt()} ms" }
            ?: "Passed."
    }
}
