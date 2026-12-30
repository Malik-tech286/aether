package com.aether.app.engineeringlab.security

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class ReportFormat { JSON, HTML }

/**
 * Renders a [ScanReport] as JSON or as a self-contained HTML page.
 *
 * Both formats are built by hand rather than through a serialization or template library: the
 * output must be identical on the JVM and on Android, must contain no external assets (the HTML is
 * opened from a device with no network), and must never emit a live credential. Findings are
 * already redacted by the scanners; the writers only escape what they are given.
 */
object SecurityReportWriter {

    private const val SCHEMA_VERSION = 1
    private val timestampFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

    fun render(report: ScanReport, format: ReportFormat, generatedAtMillis: Long = System.currentTimeMillis()): String =
        when (format) {
            ReportFormat.JSON -> toJson(report, generatedAtMillis)
            ReportFormat.HTML -> toHtml(report, generatedAtMillis)
        }

    fun toJson(report: ScanReport, generatedAtMillis: Long = System.currentTimeMillis()): String {
        val builder = StringBuilder(4096)
        builder.append("{\n")
        builder.append("  \"schemaVersion\": ").append(SCHEMA_VERSION).append(",\n")
        builder.append("  \"tool\": \"Aether Security Center\",\n")
        builder.append("  \"generatedAt\": \"").append(timestamp(generatedAtMillis)).append("\",\n")
        builder.append("  \"filesScanned\": ").append(report.filesScanned).append(",\n")
        builder.append("  \"durationMillis\": ").append(report.durationMillis).append(",\n")
        builder.append("  \"summary\": {")
        builder.append(
            Severity.entries.joinToString(", ") { severity ->
                "\"${severity.label.lowercase()}\": ${report.count(severity)}"
            },
        )
        builder.append("},\n")
        builder.append("  \"findings\": [")
        if (report.findings.isEmpty()) {
            builder.append("]\n}\n")
            return builder.toString()
        }
        builder.append('\n')
        report.sorted().forEachIndexed { index, finding ->
            builder.append("    {")
            builder.append("\"ruleId\": \"").append(escapeJson(finding.ruleId)).append("\", ")
            builder.append("\"title\": \"").append(escapeJson(finding.title)).append("\", ")
            builder.append("\"severity\": \"").append(finding.severity.label).append("\", ")
            builder.append("\"category\": \"").append(finding.category.label).append("\", ")
            builder.append("\"confidence\": \"").append(finding.confidence.label).append("\", ")
            builder.append("\"file\": \"").append(escapeJson(finding.file)).append("\", ")
            builder.append("\"line\": ").append(finding.line).append(", ")
            builder.append("\"evidence\": \"").append(escapeJson(finding.evidence)).append("\", ")
            builder.append("\"remediation\": \"").append(escapeJson(finding.remediation)).append("\"")
            builder.append("}")
            if (index != report.findings.size - 1) builder.append(',')
            builder.append('\n')
        }
        builder.append("  ]\n}\n")
        return builder.toString()
    }

    fun toHtml(report: ScanReport, generatedAtMillis: Long = System.currentTimeMillis()): String {
        val sorted = report.sorted()
        val builder = StringBuilder(8192)
        builder.append(
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Aether Security Center report</title>
            <style>
              :root { color-scheme: dark; }
              * { box-sizing: border-box; }
              body { margin: 0; padding: 24px; background: #0b0d12; color: #e7e9ee;
                     font: 14px/1.5 -apple-system, "Segoe UI", Roboto, system-ui, sans-serif; }
              h1 { font-size: 20px; margin: 0 0 4px; font-weight: 650; letter-spacing: -0.01em; }
              .meta { color: #9aa3b2; font-size: 12px; margin-bottom: 20px; }
              .cards { display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 22px; }
              .card { flex: 1 1 120px; min-width: 110px; padding: 12px 14px; border-radius: 12px;
                      background: #141821; border: 1px solid #1f2531; }
              .card .n { font-size: 22px; font-weight: 650; }
              .card .k { font-size: 11px; text-transform: uppercase; letter-spacing: 0.06em; color: #9aa3b2; }
              table { width: 100%; border-collapse: collapse; font-size: 13px; }
              th { text-align: left; font-size: 11px; text-transform: uppercase; letter-spacing: 0.06em;
                   color: #9aa3b2; border-bottom: 1px solid #1f2531; padding: 8px 10px; }
              td { border-bottom: 1px solid #171c25; padding: 10px; vertical-align: top; }
              tr:last-child td { border-bottom: none; }
              .sev { display: inline-block; padding: 2px 8px; border-radius: 999px; font-size: 11px;
                     font-weight: 650; white-space: nowrap; }
              .Critical { background: #3b0d12; color: #ff7b85; }
              .High { background: #3a1a09; color: #ffab70; }
              .Medium { background: #33290a; color: #f0d264; }
              .Low { background: #0f2a33; color: #7fd0e8; }
              .Informational { background: #1b2130; color: #a9b4c6; }
              .path { font-family: ui-monospace, "SF Mono", Menlo, monospace; font-size: 12px; color: #c8d0dd; }
              .evidence { font-family: ui-monospace, "SF Mono", Menlo, monospace; font-size: 12px;
                          color: #9fb0c6; word-break: break-word; }
              .remediation { color: #a9b4c6; font-size: 12px; margin-top: 4px; }
              .empty { padding: 28px; text-align: center; color: #9aa3b2; border: 1px dashed #1f2531; border-radius: 12px; }
            </style>
            </head>
            <body>
            <h1>Aether Security Center</h1>
            <div class="meta">${report.filesScanned} files scanned in ${report.durationMillis} ms &middot; generated ${timestamp(generatedAtMillis)}</div>
            """.trimIndent(),
        )
        builder.append("<div class=\"cards\">\n")
        for (severity in Severity.entries) {
            builder.append(
                "<div class=\"card\"><div class=\"n\">${report.count(severity)}</div>" +
                    "<div class=\"k\">${severity.label}</div></div>\n",
            )
        }
        builder.append("</div>\n")

        if (sorted.isEmpty()) {
            builder.append("<div class=\"empty\">No findings. Every check ran and reported nothing.</div>\n")
        } else {
            builder.append("<table>\n<thead><tr><th>Severity</th><th>Finding</th><th>Location</th></tr></thead>\n<tbody>\n")
            for (finding in sorted) {
                builder.append("<tr>")
                builder.append("<td><span class=\"sev ${finding.severity.label}\">${finding.severity.label}</span></td>")
                builder.append("<td><strong>${escapeHtml(finding.title)}</strong>")
                builder.append("<div class=\"evidence\">${escapeHtml(finding.evidence)}</div>")
                builder.append("<div class=\"remediation\">${escapeHtml(finding.remediation)}</div></td>")
                builder.append("<td><span class=\"path\">${escapeHtml(finding.location)}</span>")
                builder.append("<div class=\"meta\">${escapeHtml(finding.category.label)} &middot; ${escapeHtml(finding.confidence.label)}</div></td>")
                builder.append("</tr>\n")
            }
            builder.append("</tbody>\n</table>\n")
        }
        builder.append("</body>\n</html>\n")
        return builder.toString()
    }

    private fun timestamp(millis: Long): String = timestampFormat.format(Instant.ofEpochMilli(millis))

    internal fun escapeJson(value: String): String {
        val builder = StringBuilder(value.length + 8)
        for (char in value) {
            when (char) {
                '"' -> builder.append("\\\"")
                '\\' -> builder.append("\\\\")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '\t' -> builder.append("\\t")
                '\b' -> builder.append("\\b")
                '\u000C' -> builder.append("\\f")
                else -> if (char < ' ') builder.append("\\u%04x".format(char.code)) else builder.append(char)
            }
        }
        return builder.toString()
    }

    internal fun escapeHtml(value: String): String {
        val builder = StringBuilder(value.length + 8)
        for (char in value) {
            when (char) {
                '&' -> builder.append("&amp;")
                '<' -> builder.append("&lt;")
                '>' -> builder.append("&gt;")
                '"' -> builder.append("&quot;")
                '\'' -> builder.append("&#39;")
                else -> builder.append(char)
            }
        }
        return builder.toString()
    }
}
