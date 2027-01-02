package com.aether.app.engineeringlab

import android.content.Context
import com.aether.app.engineeringlab.security.ReportFormat
import com.aether.app.engineeringlab.security.ScanReport
import com.aether.app.engineeringlab.security.SecurityReportWriter
import com.aether.app.engineeringlab.release.BumpPart
import com.aether.app.engineeringlab.release.BumpPlan
import com.aether.app.engineeringlab.release.GradleReleaseParser
import com.aether.app.engineeringlab.release.ReleaseConfig
import com.aether.app.engineeringlab.release.ApkSizeReport
import com.aether.app.engineeringlab.release.ReleaseReadiness
import com.aether.app.engineeringlab.release.ReleaseReport
import com.aether.app.engineeringlab.release.VersionBump
import com.aether.app.engineeringlab.eval.BenchmarkSuite
import com.aether.app.engineeringlab.eval.BenchmarkTask
import com.aether.app.engineeringlab.eval.EvaluationReport
import com.aether.app.engineeringlab.eval.EvaluationRunner
import com.aether.app.engineeringlab.eval.ModelMetrics
import com.aether.app.engineeringlab.eval.ModelTarget
import com.aether.app.engineeringlab.eval.ProviderModelCaller
import com.aether.app.engineeringlab.eval.Ranking
import com.aether.app.engineeringlab.security.SecurityScanEngine
import com.aether.app.engineeringlab.testing.BuildLogParser
import com.aether.app.engineeringlab.testing.JUnitXmlParser
import com.aether.app.engineeringlab.testing.TestDiscovery
import com.aether.app.engineeringlab.testing.TestLabSnapshot
import com.aether.app.engineeringlab.testing.TestRunTracker
import com.aether.app.engineeringlab.workspaces.WorkspaceAccess
import com.aether.app.engineeringlab.workspaces.WorkspaceCapabilities
import com.aether.app.engineeringlab.testing.TestRunSummary
import com.aether.app.engineeringlab.workspaces.ChangeComparison
import com.aether.app.engineeringlab.workspaces.ComparedFile
import com.aether.app.engineeringlab.workspaces.SafetyDecision
import com.aether.app.engineeringlab.workspaces.Worktree
import com.aether.app.engineeringlab.workspaces.WorktreeCommands
import com.aether.app.engineeringlab.workspaces.WorktreeParsing
import com.aether.app.engineeringlab.workspaces.WorktreeState
import com.aether.app.engineeringlab.workspaces.WorkspaceSafety
import com.aether.app.engineeringlab.supply.Distribution
import com.aether.app.engineeringlab.supply.OsvClient
import com.aether.app.engineeringlab.supply.SbomWriter
import com.aether.app.engineeringlab.supply.SupplyChainAuditor
import com.aether.app.engineeringlab.supply.SupplyChainReport
import com.aether.app.workspace.WorkspaceFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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
class EngineeringLab(
    private val context: Context,
    private val shellRouter: com.aether.app.data.env.ShellTierRouter,
    private val providers: com.aether.app.data.ProviderRepository,
) {

    /** Files scanned so far in the running scan; the UI collects it for the progress line. */
    val securityProgress = MutableStateFlow(0)

    /** Dashboard state: the newest counts from each system that has run. */
    val summary = MutableStateFlow(LabSummary())

    private val supplyAuditor = SupplyChainAuditor(Distribution.PLAY_STORE)

    private val exportDirectory: File
        get() = File(context.cacheDir, "shared").apply { mkdirs() }

    suspend fun scanSecurity(fs: WorkspaceFs): ScanReport = withContext(Dispatchers.IO) {
        securityProgress.value = 0
        // The scanner's own rule tables are patterns, not secrets; excluding the lab's package keeps
        // the report about the user's project instead of about the detector.
        val report = SecurityScanEngine(
            WorkspaceProjectSource(fs),
            excludePathFragments = setOf("com/aether/app/engineeringlab/security/"),
        ).scan { scanned ->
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
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val advisories = OsvClient { url, body ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            postJson(url, body)
        }.query(report.inventory.dependencies)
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
        val files = WorkspaceProjectSource(fs).files().toList()
        val buildFiles = files.filter { it.path.endsWith("build.gradle.kts") || it.path.endsWith("build.gradle") }
        val module = buildFiles.firstOrNull { it.text.contains("com.android.application") }
            ?: buildFiles.firstOrNull()
            ?: error("No Gradle build file was found in this workspace.")
        // The manifest is read too: the package it still declares has to agree with applicationId, and
        // that is a cross-system fact neither the build script nor the manifest shows on its own.
        val moduleDirectory = module.path.substringBeforeLast('/', "")
        val manifest = files
            .filter { it.path.endsWith("src/main/AndroidManifest.xml") }
            .sortedBy { if (it.path.startsWith(moduleDirectory)) 0 else 1 }
            .firstOrNull()
        val manifestPackage = manifest?.text
            ?.let { Regex("""package\s*=\s*"([^"]+)"""").find(it)?.groupValues?.get(1) }
        val config = GradleReleaseParser.parse(module.path, module.text)
            .copy(manifestPackage = manifestPackage)
        val checks = ReleaseReadiness.check(config)
        summary.value = summary.value.copy(releaseBlocking = checks.count {
            it.severity == com.aether.app.engineeringlab.security.Severity.CRITICAL ||
                it.severity == com.aether.app.engineeringlab.security.Severity.HIGH
        })
        // A build that already ran leaves an APK in the workspace; its zip table says where the bytes
        // went. A workspace without one is normal and is not an error.
        val apk = runCatching {
            val newest = builtApks(fs).firstOrNull() ?: return@runCatching null
            analyzeApk(fs, newest)
        }.getOrNull()
        ReleaseReport(config = config, checks = checks, apkSize = apk)
    }

    /**
     * Lists the repository's worktrees and the state of each one. Read-only.
     *
     * Every command runs through the app's existing shell router in the workspace root, so this
     * works on a device workspace and on an SSH host the same way.
     */
    suspend fun listWorktrees(fs: WorkspaceFs): List<WorktreeState> = withContext(Dispatchers.IO) {
        val listing = runGit(fs, WorktreeCommands.list())
        if (listing.exitCode != 0) {
            error(listing.rawStderr.ifBlank { listing.rawOutput }.take(300).ifBlank { "git worktree list failed" })
        }
        WorktreeParsing.parseWorktreeList(listing.rawOutput).map { worktree ->
            val status = runCatching { runGit(fs, WorktreeCommands.status(worktree.path)) }.getOrNull()
            when {
                status == null -> WorktreeState(worktree, readError = "git status could not run")
                status.exitCode != 0 -> WorktreeState(
                    worktree,
                    readError = status.rawStderr.ifBlank { status.rawOutput }.take(160).ifBlank { "git status failed" },
                )
                else -> {
                    // The branch and its distance from upstream are what tell a reviewer whether this
                    // worktree is behind, ahead, or has no upstream at all.
                    val branch = worktree.branchShort
                    val tracking = branch?.let {
                        runCatching { runGit(fs, "git rev-list --left-right --count " + WorktreeCommands.quote(it) + "...@{upstream}") }
                            .getOrNull()
                    }
                    val aheadBehind = if (tracking != null && tracking.exitCode == 0) {
                        WorktreeParsing.parseAheadBehind(tracking.rawOutput)
                    } else {
                        0 to 0
                    }
                    WorktreeState(
                        worktree = worktree,
                        changes = WorktreeParsing.parseStatus(status.rawOutput),
                        branch = branch,
                        ahead = aheadBehind.first,
                        behind = aheadBehind.second,
                    )
                }
            }
        }
    }

    /** Creates an isolated worktree on a new branch. Returns the path it created. */
    suspend fun createWorktree(fs: WorkspaceFs, task: String, base: String = "main"): String = withContext(Dispatchers.IO) {
        val root = access(fs).workingDirectory?.absolutePath
            ?: error(access(fs).reason ?: "No shell for this workspace.")
        val existing = listWorktrees(fs).mapNotNull { it.worktree.branchShort }.toSet()
        val branch = WorktreeCommands.branchName(task, existing)
        val path = WorktreeCommands.worktreePath(root, branch)
        val result = runGit(fs, WorktreeCommands.create(path, branch, base))
        if (result.exitCode != 0) {
            error(result.rawStderr.ifBlank { result.rawOutput }.take(300).ifBlank { "git worktree add failed" })
        }
        path
    }

    /**
     * Removes a worktree, but only when [WorkspaceSafety] allows it. [force] is what the user ticks
     * after reading the refusal, never a default.
     */
    suspend fun removeWorktree(fs: WorkspaceFs, state: WorktreeState, force: Boolean): SafetyDecision =
        withContext(Dispatchers.IO) {
            val decision = WorkspaceSafety.canRemove(state, force)
            if (!decision.allowed) return@withContext decision
            val result = runGit(fs, WorktreeCommands.remove(state.worktree.path, force))
            if (result.exitCode != 0) {
                SafetyDecision.refuse(result.rawStderr.ifBlank { result.rawOutput }.take(300).ifBlank { "git worktree remove failed" })
            } else {
                SafetyDecision.allow()
            }
        }

    /** Files two worktrees both touch, which is where a merge will conflict. */
    suspend fun compareWorktrees(fs: WorkspaceFs, first: WorktreeState, second: WorktreeState): List<ComparedFile> =
        ChangeComparison.compare(first.changes, second.changes)

    /** Finds the tests the project already has. Reads files only. */
    suspend fun discoverTests(fs: WorkspaceFs): TestLabSnapshot = withContext(Dispatchers.IO) {
        TestDiscovery.discover(WorkspaceProjectSource(fs).files().map { it.path }.toList())
    }

    /**
     * Runs the module's unit tests and reads the JUnit XML they write.
     *
     * This executes Gradle in the workspace, which can take minutes: the page shows a spinner and
     * the run is cancellable by leaving the page. Instrumentation tests are never run from here,
     * because that needs a device or emulator and this page does not pretend to have one.
     */
    suspend fun runUnitTests(fs: WorkspaceFs): TestLabSnapshot = withContext(Dispatchers.IO) {
        val discovered = discoverTests(fs)
        val runId = "run-" + System.currentTimeMillis()
        val module = TestRunTracker.moduleOf(discovered.unitTestFiles)
        // The command clears last run's reports first, so anything read afterwards was written by
        // this run; the outcome itself comes from TestRunTracker, not from the files alone.
        val result = runShell(fs, TestRunTracker.command(module))
        val output = result.rawOutput + "\n" + result.rawStderr
        val summaries = ArrayList<TestRunSummary>()
        // Read every module that has tests, not only `app`: a multi-module project writes its XML
        // under each module's own build directory. Each module keeps its own summary so a merged
        // total can always be traced back to the module and the run that produced it.
        val modules = TestRunTracker.modulesOf(discovered.unitTestFiles)
        val perModule = LinkedHashMap<String, TestRunSummary>()
        for (module in modules) {
            val moduleSummaries = ArrayList<TestRunSummary>()
            for (relative in TestRunTracker.resultDirectories(listOf(module))) {
                val directory = runCatching { fs.resolve(relative) }.getOrNull() ?: continue
                if (!directory.exists || !directory.isDirectory) continue
                for (node in runCatching { directory.list() }.getOrDefault(emptyList())) {
                    if (!node.isFile || !node.name.endsWith(".xml") || node.length > 5_000_000) continue
                    runCatching { moduleSummaries += JUnitXmlParser.parse(node.readText()) }
                }
            }
            if (moduleSummaries.isNotEmpty()) perModule[module] = JUnitXmlParser.merge(moduleSummaries)
            summaries += moduleSummaries
        }
        val summary = if (summaries.isEmpty()) null else JUnitXmlParser.merge(summaries)
        val status = TestRunTracker.classify(
            exitCode = result.exitCode,
            timedOut = result.timedOut,
            cancelled = false,
            summary = summary,
        )
        val notes = discovered.notes.toMutableList()
        if (result.timedOut) notes += "The test task hit the time limit and was stopped."
        if (status == com.aether.app.engineeringlab.testing.TestRunStatus.NO_RESULTS) {
            notes += "Last output: " + output.trim().takeLast(400).ifBlank { "(no output)" }
        }
        discovered.copy(
            lastRun = summary,
            moduleSummaries = perModule,
            lastRunStatus = status,
            runId = runId,
            diagnostics = BuildLogParser.diagnostics(output),
            notes = notes,
        )
    }

    /** The APKs a Gradle build already left in the workspace, release builds first. Read-only. */
    suspend fun builtApks(fs: WorkspaceFs): List<String> = withContext(Dispatchers.IO) {
        fs.walk(".")
            .filter { it.isFile && it.name.endsWith(".apk") && it.relPath.contains("/build/outputs/apk/") }
            .map { it.relPath }
            .toList()
            .sortedWith(compareByDescending<String> { it.contains("release", ignoreCase = true) }.thenByDescending { it })
    }

    /**
     * Breaks down the size of a built APK from its zip entry table. Needs a real directory to open
     * the file, so a file-picker workspace cannot do this and says so.
     */
    suspend fun analyzeApk(fs: WorkspaceFs, relativePath: String): ApkSizeReport = withContext(Dispatchers.IO) {
        val root = access(fs).workingDirectory
            ?: error(access(fs).reason ?: "No shell for this workspace.")
        val file = File(root, relativePath)
        if (!file.isFile) error("No APK at " + relativePath)
        java.util.zip.ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .map { com.aether.app.engineeringlab.release.ApkEntry(it.name, it.size, it.compressedSize) }
                .toList()
            com.aether.app.engineeringlab.release.ApkAnalyzer.analyze(entries)
        }
    }

    /** Release notes from the repository's own commit subjects. Read-only. */
    suspend fun releaseChangelog(fs: WorkspaceFs, config: ReleaseConfig): String = withContext(Dispatchers.IO) {
        val log = runGit(fs, "git log -60 --pretty=format:%s")
        if (log.exitCode != 0) {
            error(log.rawStderr.ifBlank { log.rawOutput }.take(200).ifBlank { "git log failed" })
        }
        com.aether.app.engineeringlab.release.ChangelogGenerator.render(
            versionName = config.versionName ?: "Unreleased",
            entries = com.aether.app.engineeringlab.release.ChangelogGenerator.parse(log.rawOutput.lines()),
        )
    }

    /** Where commands run for this workspace, or the reason they cannot. */
    private fun access(fs: WorkspaceFs): WorkspaceAccess =
        WorkspaceCapabilities.resolve(
            shellRoot = fs.shellRoot,
            sshRoot = (fs as? com.aether.app.workspace.SshFs)?.root,
            isSaf = fs.isSaf,
        )

    private suspend fun runShell(fs: WorkspaceFs, command: String): com.aether.app.data.env.ShellRunResult {
        val root = access(fs).workingDirectory?.absolutePath ?: error(access(fs).reason ?: "No shell for this workspace.")
        return shellRouter.runWorkspace(
            "cd " + WorktreeCommands.quote(root) + " && " + command,
            fs,
            timeoutMs = TEST_TIMEOUT_MS,
            maxOutput = 512_000,
        )
    }

    private suspend fun runGit(fs: WorkspaceFs, command: String): com.aether.app.data.env.ShellRunResult {
        val root = access(fs).workingDirectory?.absolutePath ?: error(access(fs).reason ?: "No shell for this workspace.")
        return shellRouter.runWorkspace(
            "cd " + WorktreeCommands.quote(root) + " && " + command,
            fs,
            timeoutMs = 60_000,
            maxOutput = 256_000,
        )
    }

    /**
     * Runs the benchmark suite against the selected models through the app's own provider stack.
     * Every call is a real request; a failure is recorded as a failed attempt, never hidden.
     */
    suspend fun runEvaluation(
        models: List<ModelTarget>,
        tasks: List<BenchmarkTask> = BenchmarkSuite.tasks,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): EvaluationReport = EvaluationRunner(ProviderModelCaller(providers))
        .run(models, tasks, onProgress)

    /** Metrics and ranking for a finished report. Pure: no I/O, same input gives the same order. */
    fun rankEvaluation(report: EvaluationReport): List<Ranking.Weighted> =
        Ranking.rank(Ranking.metrics(report))

    fun metrics(report: EvaluationReport): List<ModelMetrics> = Ranking.metrics(report)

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

    private companion object {
        const val TEST_TIMEOUT_MS = 900_000
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}
