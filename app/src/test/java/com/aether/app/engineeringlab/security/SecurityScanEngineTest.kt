package com.aether.app.engineeringlab.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SecurityScanEngineTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun write(relative: String, content: String): File {
        val file = File(folder.root, relative)
        file.parentFile.mkdirs()
        file.writeText(content)
        return file
    }

    @Test
    fun `every check contributes to one report`() {
        val source = MapSource(
            mapOf(
                "app/src/main/AndroidManifest.xml" to """
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                        <application android:debuggable="true">
                            <activity android:name=".Main" android:exported="true" />
                        </application>
                    </manifest>
                """.trimIndent(),
                "app/src/main/java/com/example/Keys.kt" to
                    """val token = "ghp_${"A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"}"""",
                "app/src/main/java/com/example/Web.kt" to """
                    val webView = WebView(context)
                    webView.addJavascriptInterface(bridge, "Aether")
                """.trimIndent(),
                "README.md" to "# Aether",
            ),
        )

        val report = SecurityScanEngine(source).scan()

        assertEquals(4, report.filesScanned)
        val ids = report.findings.map { it.ruleId }.toSet()
        assertTrue(ids.contains("manifest.debuggable"))
        assertTrue(ids.contains("manifest.exported_without_permission"))
        assertTrue(ids.contains("secret.github_token"))
        assertTrue(ids.contains("webview.javascript_interface"))
        assertTrue("severity order is the display order", report.findings.first().severity.rank <= report.findings.last().severity.rank)
    }

    @Test
    fun `the same issue in the same place is reported once`() {
        val source = MapSource(
            mapOf(
                "Keys.kt" to """val token = "ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"""",
            ),
        )

        val report = SecurityScanEngine(source).scan()
        val keys = report.findings.map { Triple(it.ruleId, it.file, it.line) }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `progress is reported for the ui`() {
        val source = MapSource((1..60).associate { "File$it.kt" to "class File$it" })
        val seen = ArrayList<Int>()

        val report = SecurityScanEngine(source).scan { seen += it }

        assertEquals(60, report.filesScanned)
        assertTrue("progress fires during the scan, not only at the end", seen.size > 1)
        assertEquals(60, seen.last())
    }

    @Test
    fun `a clean project reports nothing and says how much it read`() {
        val source = MapSource(
            mapOf(
                "app/src/main/java/com/example/Clean.kt" to """
                    class Clean {
                        fun base() = "https://api.aether.example/v1"
                    }
                """.trimIndent(),
            ),
        )

        val report = SecurityScanEngine(source).scan()
        assertTrue(report.findings.isEmpty())
        assertEquals(1, report.filesScanned)
        assertEquals(false, report.hasBlocking)
    }

    @Test
    fun `directory source skips build output, vcs internals and binary files`() {
        write("app/src/main/java/com/example/Keys.kt", """val token = "ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"""")
        write("app/build/generated/Generated.kt", """val token = "ghp_Z9y8X7w6V5u4T3s2R1q0P9o8N7m6L5k4J3i2"""")
        write(".git/config", """url = https://token@github.com/example/repo""")
        write("assets/logo.png", "\u0000\u0001binary")

        val report = SecurityScanEngine(DirectorySource(folder.root)).scan()

        assertEquals("only the source file is scanned", 1, report.filesScanned)
        assertTrue(report.findings.all { it.file.contains("src/main") })
    }

    @Test
    fun `directory source ignores files over the size limit`() {
        val big = "x".repeat(2000)
        write("app/src/main/java/Big.kt", big + """val token = "ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"""")

        val report = SecurityScanEngine(DirectorySource(folder.root, ScanLimits(maxFileBytes = 1000))).scan()

        assertEquals(0, report.filesScanned)
        assertTrue(report.findings.isEmpty())
    }

    @Test
    fun `findings in a test tree are demoted and marked likely`() {
        val source = MapSource(
            mapOf(
                "app/src/test/java/com/aether/Fixture.kt" to
                    """val token = "ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"""",
                "app/src/main/java/com/aether/Real.kt" to
                    """val token = "ghp_Z9y8X7w6V5u4T3s2R1q0P9o8N7m6L5k4J3i2"""",
            ),
        )

        val report = SecurityScanEngine(source).scan()
        val fixture = report.findings.first { it.file.contains("/test/") }
        val real = report.findings.first { it.file.contains("/main/") }

        assertEquals(Severity.HIGH, fixture.severity)
        assertEquals(Confidence.LIKELY, fixture.confidence)
        assertEquals(Severity.CRITICAL, real.severity)
        assertEquals(Confidence.CONFIRMED, real.confidence)
    }

    @Test
    fun `a com example package is production code, not a fixture`() {
        val source = MapSource(
            mapOf(
                "app/src/main/java/com/example/Api.kt" to
                    """val token = "ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"""",
            ),
        )

        val finding = SecurityScanEngine(source).scan().findings.first()
        assertEquals(Severity.CRITICAL, finding.severity)
        assertEquals(Confidence.CONFIRMED, finding.confidence)
    }

    @Test
    fun `the scanner's own rule files can be left out of a scan`() {
        val source = MapSource(
            mapOf(
                "app/src/main/java/com/aether/app/engineeringlab/security/NetworkAudit.kt" to
                    """val r = Regex(""" + "\"\"\"" + """ALLOW_ALL_HOSTNAME_VERIFIER""" + "\"\"\"" + """)""",
                "app/src/main/java/com/aether/app/Real.kt" to
                    """val url = "http://api.aether.example/v1"""",
            ),
        )

        val withRules = SecurityScanEngine(source).scan()
        val withoutRules = SecurityScanEngine(
            source,
            excludePathFragments = setOf("com/aether/app/engineeringlab/security/"),
        ).scan()

        assertTrue(withRules.findings.any { it.file.contains("engineeringlab/security") })
        assertEquals(1, withoutRules.filesScanned)
        assertTrue(withoutRules.findings.none { it.file.contains("engineeringlab/security") })
        assertTrue(withoutRules.findings.any { it.file == "app/src/main/java/com/aether/app/Real.kt" })
    }

    @Test
    fun `a missing directory yields an empty report rather than an exception`() {
        val report = SecurityScanEngine(DirectorySource(File(folder.root, "does-not-exist"))).scan()
        assertEquals(0, report.filesScanned)
        assertTrue(report.findings.isEmpty())
    }
}
