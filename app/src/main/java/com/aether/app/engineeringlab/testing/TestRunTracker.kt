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

    /** Gradle's unit-test task for this module, with last run's reports cleared first. */
    fun command(module: String = ":app"): String =
        "rm -rf app/build/test-results/testDebugUnitTest && " +
            "./gradlew $module:testDebugUnitTest --console=plain"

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
