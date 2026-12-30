package com.aether.app.engineeringlab

import android.content.Context
import com.aether.app.engineeringlab.security.ReportFormat
import com.aether.app.engineeringlab.security.ScanReport
import com.aether.app.engineeringlab.security.SecurityReportWriter
import com.aether.app.engineeringlab.release.BumpPart
import com.aether.app.engineeringlab.release.BumpPlan
import com.aether.app.engineeringlab.release.GradleReleaseParser
import com.aether.app.engineeringlab.release.ReleaseConfig
import com.aether.app.engineeringlab.release.ReleaseReadiness
import com.aether.app.engineeringlab.release.ReleaseReport
import com.aether.app.engineeringlab.release.VersionBump
import com.aether.app.engineeringlab.security.SecurityScanEngine
import com.aether.app.engineeringlab.supply.Distribution
import com.aether.app.engineeringlab.supply.OsvClient
import com.aether.app.engineeringlab.supply.SbomWriter
import com.aether.app.engineeringlab.supply.SupplyChainAuditor
import com.aether.app.engineeringlab.supply.SupplyChainReport
import com.aether.app.workspace.WorkspaceFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A rendered report on disk, ready to hand to the system share sheet. */
data class EngineeringReportFile(val file: File, val text: String)

/**
 * The newest result of each system, so the dashboard can show what a run found without opening
 * every page. A null field means that system has not run yet.
 */
data class LabSummary(
    val securityFindings: Int? = null,
    val securityBlocking: Int? = null,
    val dependencies: Int? = null,
    val releaseBlocking: Int? = null,
)

/** The two SBOM formats the auditor can export. */
enum class SbomFormat { CYCLONEDX, SPDX }

/**
 * Entry point for the Aether Engineering Lab.
 *
 * Holds no per-screen state: the UI owns selection and filters, this class owns the work that must
 * happen off the main thread (scanning, rendering, writing an export) and the small amount of state
 * that has to cross a thread boundary safely ([securityProgress]).
 *
 * Every scan runs on [Dispatchers.IO] over a [WorkspaceFs], so a scan of a large project never
 * blocks the UI and never reads files on the main thread.
 */
class EngineeringLab(private val context: Context) {

    /** Files scanned so far in the running scan; the UI collects it for the progress line. */
    val securityProgress = MutableStateFlow(0)

    /** Dashboard state: the newest counts from each system that has run. */
    val summary = MutableStateFlow(LabSummary())

    private val supplyAuditor = SupplyChainAuditor(Distribution.PLAY_STORE)

    private val exportDirectory: File
        get() = File(context.cacheDir, "shared").apply { mkdirs() }

    suspend fun scanSecurity(fs: WorkspaceFs): ScanReport = withContext(Dispatchers.IO) {
        securityProgress.value = 0
        val report = SecurityScanEngine(WorkspaceProjectSource(fs)).scan { scanned ->
            securityProgress.value = scanned
        }
        summary.value = summary.value.copy(
            securityFindings = report.findings.size,
            securityBlocking = report.findings.count {
                it.severity == com.aether.app.engineeringlab.security.Severity.CRITICAL ||
                    it.severity == com.aether.app.engineeringlab.security.Severity.HIGH
            },
        )
        report
    }

    /**
     * Renders [report] and writes it into the FileProvider's shared cache directory. Only the newest
     * export of each kind is kept, so repeated taps do not grow the cache.
     */
    suspend fun exportSecurity(report: ScanReport, format: ReportFormat): EngineeringReportFile =
        withContext(Dispatchers.IO) {
            val text = SecurityReportWriter.render(report, format)
            val extension = if (format == ReportFormat.JSON) "json" else "html"
            val name = "aether-security-" + timestamp() + "." + extension
            exportDirectory.listFiles()
                ?.filter { it.name.startsWith("aether-security-") }
                ?.forEach { it.delete() }
            val file = File(exportDirectory, name)
            file.writeText(text)
            EngineeringReportFile(file, text)
        }

    /**
     * Reads the project's build files and classifies licences. Purely local: no package manager is
     * run and nothing leaves the device.
     */
    suspend fun scanSupply(fs: WorkspaceFs): SupplyChainReport = withContext(Dispatchers.IO) {
        val inventory = supplyAuditor.discover(WorkspaceProjectSource(fs))
        summary.value = summary.value.copy(dependencies = inventory.dependencies.size)
        supplyAuditor.audit(inventory)
    }

    /**
     * Adds OSV advisories to an existing report. This is the only call that leaves the device: the
     * request body is built by [OsvClient.buildQueryBody] and contains package names, versions and
     * ecosystems only. The UI asks the user before calling it.
     */
    suspend fun checkAdvisories(report: SupplyChainReport): SupplyChainReport = withContext(Dispatchers.IO) {
        val advisories = OsvClient { url, body -> postJson(url, body) }.query(report.inventory.dependencies)
        supplyAuditor.audit(report.inventory, advisories)
    }

    suspend fun exportSbom(report: SupplyChainReport, format: SbomFormat): EngineeringReportFile =
        withContext(Dispatchers.IO) {
            val text = when (format) {
                SbomFormat.CYCLONEDX -> SbomWriter.toCycloneDx(report.inventory)
                SbomFormat.SPDX -> SbomWriter.toSpdx(report.inventory)
            }
            val extension = if (format == SbomFormat.CYCLONEDX) "cdx.json" else "spdx.json"
            val name = "aether-sbom-" + timestamp() + "." + extension
            exportDirectory.listFiles()?.filter { it.name.startsWith("aether-sbom-") }?.forEach { it.delete() }
            val file = File(exportDirectory, name)
            file.writeText(text)
            EngineeringReportFile(file, text)
        }

    /**
     * Reads the Android module's build script and runs the release checks. Read-only: nothing is
     * written, signed or built, so it is safe to run at any time.
     */
    suspend fun scanRelease(fs: WorkspaceFs): ReleaseReport = withContext(Dispatchers.IO) {
        val buildFiles = WorkspaceProjectSource(fs).files()
            .filter { it.path.endsWith("build.gradle.kts") || it.path.endsWith("build.gradle") }
            .toList()
        val module = buildFiles.firstOrNull { it.text.contains("com.android.application") }
            ?: buildFiles.firstOrNull()
            ?: error("No Gradle build file was found in this workspace.")
        val config = GradleReleaseParser.parse(module.path, module.text)
        val checks = ReleaseReadiness.check(config)
        summary.value = summary.value.copy(releaseBlocking = checks.count {
            it.severity == com.aether.app.engineeringlab.security.Severity.CRITICAL ||
                it.severity == com.aether.app.engineeringlab.security.Severity.HIGH
        })
        ReleaseReport(config = config, checks = checks)
    }

    /** What a version bump would change, without changing it. */
    fun planVersionBump(config: ReleaseConfig, part: BumpPart): BumpPlan? = VersionBump.plan(config, part)

    private suspend fun postJson(url: String, body: String): String = withContext(Dispatchers.IO) {
        val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("Advisory service answered HTTP $code")
            text
        } finally {
            connection.disconnect()
        }
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}
