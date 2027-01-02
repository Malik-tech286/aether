package com.aether.app.engineeringlab.testing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestLabTest {

    private val junitXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <testsuite name="com.aether.app.SecurityTest" tests="3" skipped="1" failures="1" errors="0" time="0.42">
            <testcase name="detectsToken" classname="com.aether.app.SecurityTest" time="0.1"/>
            <testcase name="ignoresPlaceholder" classname="com.aether.app.SecurityTest" time="0.2">
                <failure message="expected false but was true">stack trace here</failure>
            </testcase>
            <testcase name="skippedOne" classname="com.aether.app.SecurityTest" time="0.0">
                <skipped/>
            </testcase>
        </testsuite>
        <testsuite name="com.aether.app.OtherTest" tests="1" failures="0" errors="1" time="0.1">
            <testcase name="errorsOut" classname="com.aether.app.OtherTest" time="0.1">
                <error message="boom">trace</error>
            </testcase>
        </testsuite>
    """.trimIndent()

    @Test
    fun `junit xml is read into a run summary`() {
        val summary = JUnitXmlParser.parse(junitXml)

        assertEquals(2, summary.suites)
        assertEquals(4, summary.total)
        assertEquals(1, summary.passed)
        assertEquals(2, summary.failed)
        assertEquals(1, summary.skipped)
        assertFalse(summary.ok)
        assertEquals(0.52, summary.durationSeconds, 0.001)
    }

    @Test
    fun `failure messages are kept for the failures only`() {
        val summary = JUnitXmlParser.parse(junitXml)
        val failures = summary.failures

        assertEquals(2, failures.size)
        assertEquals("expected false but was true", failures.first { it.name == "ignoresPlaceholder" }.message)
        assertEquals("boom", failures.first { it.name == "errorsOut" }.message)
        assertNull(summary.cases.first { it.name == "detectsToken" }.message)
    }

    @Test
    fun `a green run is reported as ok`() {
        val green = """
            <testsuite name="A" tests="2" failures="0" errors="0" time="0.2">
                <testcase name="one" classname="A" time="0.1"/>
                <testcase name="two" classname="A" time="0.1"/>
            </testsuite>
        """.trimIndent()

        val summary = JUnitXmlParser.parse(green)
        assertTrue(summary.ok)
        assertEquals(2, summary.passed)
        assertEquals("A.two", summary.cases[1].displayName)
    }

    @Test
    fun `several report files merge into one run`() {
        val merged = JUnitXmlParser.merge(listOf(JUnitXmlParser.parse(junitXml), JUnitXmlParser.parse(junitXml)))
        assertEquals(4, merged.suites)
        assertEquals(8, merged.total)
    }

    @Test
    fun `an empty or unknown report yields an empty summary`() {
        val empty = JUnitXmlParser.parse("")
        assertEquals(0, empty.total)
        assertFalse(empty.ok)
    }

    @Test
    fun `kotlin compiler errors and warnings are parsed with their position`() {
        val log = """
            > Task :app:compileDebugKotlin
            e: file:///workspace/aether/app/src/main/java/Main.kt:12:34 Unresolved reference: foo
            w: file:///workspace/aether/app/src/main/java/Other.kt:7:1 Variable is never used
        """.trimIndent()

        val diagnostics = BuildLogParser.diagnostics(log)

        assertEquals(2, diagnostics.size)
        val error = diagnostics.first { it.isError }
        assertEquals(12, error.line)
        assertEquals(34, error.column)
        assertTrue(error.message.contains("Unresolved reference"))
        assertTrue("the workspace prefix is stripped", error.file.endsWith("app/src/main/java/Main.kt"))
        assertFalse(diagnostics[1].isError)
    }

    @Test
    fun `javac errors and gradle failures are parsed`() {
        val log = """
            /workspace/app/src/main/java/Legacy.java:42: error: cannot find symbol
            * What went wrong:
            Execution failed for task ':app:compileDebugJavaWithJavac'.
        """.trimIndent()

        val diagnostics = BuildLogParser.diagnostics(log)

        assertEquals(2, diagnostics.size)
        assertEquals(42, diagnostics[0].line)
        assertTrue(diagnostics[1].message.contains("Execution failed"))
        assertEquals(0, diagnostics[1].line)
    }

    @Test
    fun `a crash is read from logcat and a logged exception is not a crash`() {
        val logcat = """
            I/ActivityManager: Start proc com.aether.app
            E/SomeWorker: java.io.IOException: transient, handled
            E/AndroidRuntime: FATAL EXCEPTION: main
            E/AndroidRuntime: Process: com.aether.app, PID: 4242
            E/AndroidRuntime: java.lang.NullPointerException: Attempt to invoke virtual method
            E/AndroidRuntime:     at com.aether.app.Main.onCreate(Main.kt:12)
            E/AndroidRuntime:     at android.app.Activity.performCreate(Activity.java:8000)
        """.trimIndent()

        val crashes = CrashDetector.crashes(logcat)

        assertEquals(1, crashes.size)
        assertEquals("com.aether.app", crashes.first().process)
        assertTrue(crashes.first().exception.contains("NullPointerException"))
        assertEquals(2, crashes.first().frames.size)
        assertTrue(crashes.first().summary.contains("com.aether.app"))
    }

    @Test
    fun `no fatal exception means no crash`() {
        val logcat = "E/SomeWorker: java.io.IOException: handled\nI/Ok: done"
        assertTrue(CrashDetector.crashes(logcat).isEmpty())
    }

    @Test
    fun `test discovery separates unit and instrumentation sources`() {
        val snapshot = TestDiscovery.discover(
            listOf(
                "app/src/test/java/com/aether/app/SecretScannerTest.kt",
                "app/src/test/java/com/aether/app/ManifestAnalyzerTest.kt",
                "app/src/androidTest/java/com/aether/app/DeviceTest.kt",
                "app/src/main/java/com/aether/app/Main.kt",
                "README.md",
            ),
        )

        assertEquals(2, snapshot.unitTestFiles.size)
        assertEquals(1, snapshot.instrumentationTestFiles.size)
        assertTrue(snapshot.hasTests)
        assertTrue(snapshot.notes.any { it.contains("needs a device") })
    }

    @Test
    fun `the test command clears last run's reports before running`() {
        val command = TestRunTracker.command()
        assertTrue(command.startsWith("rm -rf app/build/test-results/testDebugUnitTest && "))
        assertTrue(command.contains(":app:testDebugUnitTest"))
    }

    @Test
    fun `the test command follows the module that holds the tests`() {
        assertTrue(TestRunTracker.command(":app").contains(":app:testDebugUnitTest"))
        assertTrue(TestRunTracker.command(":launcher").contains("rm -rf launcher/build/test-results/testDebugUnitTest"))
        assertEquals(":app", TestRunTracker.moduleOf(listOf("app/src/test/java/A.kt")))
        assertEquals(":launcher", TestRunTracker.moduleOf(listOf("launcher/src/test/java/A.kt")))
        assertEquals(":app", TestRunTracker.moduleOf(emptyList()))
        assertEquals("two modules means run them all", "", TestRunTracker.moduleOf(
            listOf("app/src/test/java/A.kt", "launcher/src/test/java/B.kt"),
        ))
        assertEquals("testDebugUnitTest", TestRunTracker.taskSelector(""))
        assertEquals(":app:testDebugUnitTest", TestRunTracker.taskSelector("app"))
    }

    @Test
    fun `a run that fails to compile is not a green run`() {
        assertEquals(
            TestRunStatus.NO_RESULTS,
            TestRunTracker.classify(exitCode = 1, timedOut = false, cancelled = false, summary = null),
        )
        assertEquals(
            TestRunStatus.FAILED,
            TestRunTracker.classify(exitCode = 1, timedOut = false, cancelled = false, summary = JUnitXmlParser.parse("")),
        )
    }

    @Test
    fun `an old green report cannot pass a failed run`() {
        val green = JUnitXmlParser.parse(
            """
            <testsuite name="A" tests="1" failures="0" errors="0" time="0.1">
                <testcase name="ok" classname="A" time="0.1"/>
            </testsuite>
            """.trimIndent(),
        )
        assertEquals(TestRunStatus.PASSED, TestRunTracker.classify(0, false, false, green))
        assertEquals("a non-zero exit beats a green report", TestRunStatus.FAILED, TestRunTracker.classify(1, false, false, green))
        assertEquals(TestRunStatus.FAILED, TestRunTracker.classify(0, timedOut = true, cancelled = false, summary = green))
        assertEquals(TestRunStatus.CANCELLED, TestRunTracker.classify(null, false, cancelled = true, summary = green))
    }

    @Test
    fun `the status line never claims a pass it did not have`() {
        assertTrue(TestRunTracker.describe(TestRunStatus.NO_RESULTS, null, 1).contains("produced no results"))
        assertTrue(TestRunTracker.describe(TestRunStatus.CANCELLED, null, null).contains("unknown"))
        assertTrue(TestRunTracker.describe(TestRunStatus.PASSED, JUnitXmlParser.parse(
            """<testsuite name="A" tests="1" failures="0" time="0.1"><testcase name="a" classname="A"/></testsuite>""",
        ), 0).contains("passed"))
    }

    @Test
    fun `a project without tests says so`() {
        val snapshot = TestDiscovery.discover(listOf("app/src/main/java/Main.kt"))
        assertFalse(snapshot.hasTests)
        assertTrue(snapshot.notes.any { it.contains("No unit or instrumentation test sources") })
    }

    @Test
    fun `a multi-module project runs and reads every module`() {
        val paths = listOf(
            "app/src/test/java/com/aether/app/AppTest.kt",
            "core/data/src/test/java/com/aether/core/DataTest.kt",
            "app/src/main/java/com/aether/app/Main.kt",
        )
        assertEquals(listOf(":app", ":core:data"), TestRunTracker.modulesOf(paths))
        // Two modules: run the whole task, not one module's task.
        assertEquals("", TestRunTracker.moduleOf(paths))
        val command = TestRunTracker.command("")
        assertTrue(command.contains("find . -type d -path '*/build/test-results/testDebugUnitTest'"))
        assertTrue(command.contains("./gradlew testDebugUnitTest --console=plain"))
        assertFalse("a multi-module run must not be narrowed to :app", command.contains(":app:testDebugUnitTest"))
        assertEquals(
            listOf("app/build/test-results/testDebugUnitTest", "core/data/build/test-results/testDebugUnitTest"),
            TestRunTracker.resultDirectories(TestRunTracker.modulesOf(paths)),
        )
    }

    @Test
    fun `a single module clears and reads only its own results`() {
        val paths = listOf("core/data/src/test/java/com/aether/core/DataTest.kt")
        assertEquals(":core:data", TestRunTracker.moduleOf(paths))
        val command = TestRunTracker.command(":core:data")
        assertTrue(command.startsWith("rm -rf core/data/build/test-results/testDebugUnitTest && "))
        assertTrue(command.contains("./gradlew :core:data:testDebugUnitTest"))
        assertFalse(command.contains("find ."))
        assertEquals(listOf("core/data/build/test-results/testDebugUnitTest"), TestRunTracker.resultDirectories(listOf(":core:data")))
    }

    @Test
    fun `a project without test paths falls back to app`() {
        assertEquals(":app", TestRunTracker.moduleOf(emptyList()))
        assertEquals(listOf("app/build/test-results/testDebugUnitTest"), TestRunTracker.resultDirectories(emptyList()))
    }

    @Test
    fun `tests in the root project run the root task and read the root results`() {
        val paths = listOf("src/test/java/com/example/RootTest.kt")
        assertEquals(listOf(":"), TestRunTracker.modulesOf(paths))
        assertEquals(":", TestRunTracker.moduleOf(paths))
        val command = TestRunTracker.command(":")
        assertTrue(command.startsWith("rm -rf build/test-results/testDebugUnitTest && "))
        assertTrue(command.contains("./gradlew testDebugUnitTest --console=plain"))
        assertFalse("a root project must not be sent to :app", command.contains(":app:testDebugUnitTest"))
        assertEquals(listOf("build/test-results/testDebugUnitTest"), TestRunTracker.resultDirectories(listOf(":")))
    }

    @Test
    fun `a report with no test cases is not a pass`() {
        val empty = JUnitXmlParser.parse("""<testsuite name="com.example.Empty" tests="0" failures="0" errors="0"></testsuite>""")
        assertEquals(0, empty.total)
        assertEquals(TestRunStatus.NO_RESULTS, TestRunTracker.classify(exitCode = 0, timedOut = false, cancelled = false, summary = empty))
        assertEquals(TestRunStatus.NO_RESULTS, TestRunTracker.classify(exitCode = 0, timedOut = false, cancelled = false, summary = null))
        // A run with real passes and no failures is the only PASSED case.
        val real = JUnitXmlParser.parse("""<testsuite name="S" tests="1"><testcase name="ok"/></testsuite>""")
        assertEquals(TestRunStatus.PASSED, TestRunTracker.classify(exitCode = 0, timedOut = false, cancelled = false, summary = real))
    }
}
