package com.aether.app.engineeringlab

import android.content.Context
import com.aether.app.engineeringlab.security.ReportFormat
import com.aether.app.engineeringlab.security.ScanReport
import com.aether.app.engineeringlab.security.SecurityReportWriter
import com.aether.app.engineeringlab.security.SecurityScanEngine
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

    private val exportDirectory: File
        get() = File(context.cacheDir, "shared").apply { mkdirs() }

    suspend fun scanSecurity(fs: WorkspaceFs): ScanReport = withContext(Dispatchers.IO) {
        securityProgress.value = 0
        SecurityScanEngine(WorkspaceProjectSource(fs)).scan { scanned ->
            securityProgress.value = scanned
        }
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

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}
