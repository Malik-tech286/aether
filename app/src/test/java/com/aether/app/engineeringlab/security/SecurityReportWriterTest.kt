package com.aether.app.engineeringlab.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityReportWriterTest {

    private val finding = Finding(
        ruleId = "secret.github_token",
        title = "GitHub token",
        severity = Severity.CRITICAL,
        category = SecurityCategory.SECRETS,
        file = "app/src/main/java/com/example/Keys.kt",
        line = 12,
        evidence = """val token = "ghp_•••••••• (40 chars, sha256:1a2b3c4d)"""",
        remediation = "Rotate the token and load it from <secure> storage & CI secrets.",
    )

    private val report = ScanReport(
        findings = listOf(finding),
        filesScanned = 42,
        startedAtMillis = 1_000,
        finishedAtMillis = 1_500,
    )

    @Test
    fun `json carries the schema, the summary and the finding`() {
        val json = SecurityReportWriter.toJson(report, generatedAtMillis = 1_700_000_000_000)

        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("\"filesScanned\": 42"))
        assertTrue(json.contains("\"durationMillis\": 500"))
        assertTrue(json.contains("\"critical\": 1"))
        assertTrue(json.contains("\"high\": 0"))
        assertTrue(json.contains("\"ruleId\": \"secret.github_token\""))
        assertTrue(json.contains("\"line\": 12"))
        assertTrue(json.contains("2023-11-14T22:13:20Z"))
    }

    @Test
    fun `json escapes quotes and control characters`() {
        val json = SecurityReportWriter.toJson(report)
        assertFalse("unescaped quotes would break the document", json.contains("\"\"\""))
        assertTrue(json.contains("\\\""))
    }

    @Test
    fun `an empty report still produces valid json`() {
        val empty = ScanReport(emptyList(), filesScanned = 0, startedAtMillis = 0, finishedAtMillis = 0)
        val json = SecurityReportWriter.toJson(empty)
        assertTrue(json.contains("\"findings\": []"))
        assertTrue(json.trimEnd().endsWith("}"))
    }

    @Test
    fun `html escapes markup from findings`() {
        val html = SecurityReportWriter.toHtml(report)

        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue(html.contains("&lt;secure&gt;"))
        assertTrue(html.contains("&amp; CI secrets"))
        assertFalse("raw markup must not reach the page", html.contains("<secure>"))
    }

    @Test
    fun `html is self contained and shows every severity bucket`() {
        val html = SecurityReportWriter.toHtml(report)
        Severity.entries.forEach { severity ->
            assertTrue("missing bucket ${severity.label}", html.contains(">${severity.label}<"))
        }
        assertFalse("no external assets", html.contains("http://"))
        assertFalse("no external assets", html.contains("https://"))
    }

    @Test
    fun `a clean scan says so instead of rendering an empty table`() {
        val clean = ScanReport(emptyList(), filesScanned = 7, startedAtMillis = 0, finishedAtMillis = 10)
        val html = SecurityReportWriter.toHtml(clean)
        assertTrue(html.contains("No findings"))
        assertFalse(html.contains("<table>"))
    }

    @Test
    fun `render dispatches on the requested format`() {
        assertTrue(SecurityReportWriter.render(report, ReportFormat.JSON).trimStart().startsWith("{"))
        assertTrue(SecurityReportWriter.render(report, ReportFormat.HTML).startsWith("<!DOCTYPE html>"))
    }

    @Test
    fun `findings are sorted by severity then location`() {
        val low = finding.copy(ruleId = "a", severity = Severity.LOW, file = "z.kt", line = 1)
        val criticalLater = finding.copy(ruleId = "b", severity = Severity.CRITICAL, file = "b.kt", line = 9)
        val unsorted = ScanReport(
            findings = listOf(low, criticalLater),
            filesScanned = 1,
            startedAtMillis = 0,
            finishedAtMillis = 1,
        )

        val ordered = unsorted.sorted()
        assertEquals("b", ordered.first().ruleId)
        assertEquals("a", ordered.last().ruleId)
        assertEquals(1, unsorted.count(Severity.LOW))
        assertEquals(1, unsorted.count(Severity.CRITICAL))
        assertEquals(0, unsorted.count(Severity.HIGH))
    }
}
