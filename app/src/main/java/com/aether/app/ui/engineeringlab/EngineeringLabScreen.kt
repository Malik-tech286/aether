package com.aether.app.ui.engineeringlab

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aether.app.AppContainer
import com.aether.app.R
import com.aether.app.engineeringlab.security.Confidence
import com.aether.app.engineeringlab.security.Finding
import com.aether.app.engineeringlab.security.ReportFormat
import com.aether.app.engineeringlab.security.ScanReport
import com.aether.app.engineeringlab.SbomFormat
import com.aether.app.engineeringlab.release.BumpPart
import com.aether.app.engineeringlab.release.ReleaseCheck
import com.aether.app.engineeringlab.release.ReleaseReport
import com.aether.app.engineeringlab.eval.EvaluationReport
import com.aether.app.engineeringlab.eval.ModelTarget
import com.aether.app.engineeringlab.testing.TestLabSnapshot
import com.aether.app.engineeringlab.workspaces.WorktreeState
import com.aether.app.engineeringlab.security.Severity
import com.aether.app.engineeringlab.supply.DependencyAdvisory
import com.aether.app.engineeringlab.supply.LicenseFinding
import com.aether.app.engineeringlab.supply.SupplyChainReport
import com.aether.app.ui.common.AppHeader
import com.aether.app.ui.common.Button
import com.aether.app.ui.common.OutlinedButton
import com.aether.app.ui.common.TextButton
import com.aether.app.ui.theme.AetherMono
import kotlinx.coroutines.launch

/** One row on the Engineering Lab dashboard. [enabled] is false until that system is implemented. */
private data class LabSystem(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val enabled: Boolean,
)

private val systems = listOf(
    LabSystem(
        id = "security",
        title = "Aether Security Center",
        subtitle = "Secrets, manifest, permissions, WebView, TLS, reports",
        icon = Icons.Outlined.Shield,
        enabled = true,
    ),
    LabSystem(
        id = "testlab",
        title = "Aether Android Test Lab",
        subtitle = "Tests, builds, logcat, reports",
        icon = Icons.Outlined.BugReport,
        enabled = true,
    ),
    LabSystem(
        id = "supply",
        title = "Aether Supply Chain Auditor",
        subtitle = "Dependencies, licences, SBOM, advisories",
        icon = Icons.Outlined.Checklist,
        enabled = true,
    ),
    LabSystem(
        id = "workspaces",
        title = "Aether Isolated Agent Workspaces",
        subtitle = "Worktrees, branches, conflicts, review",
        icon = Icons.Outlined.AccountTree,
        enabled = true,
    ),
    LabSystem(
        id = "eval",
        title = "Aether Model Evaluation Lab",
        subtitle = "Benchmarks, latency, cost, tool reliability",
        icon = Icons.Outlined.Science,
        enabled = true,
    ),
    LabSystem(
        id = "release",
        title = "Aether Release Manager",
        subtitle = "Versioning, signing, size, readiness",
        icon = Icons.Outlined.RocketLaunch,
        enabled = true,
    ),
)

/**
 * The Aether Engineering Lab: one section inside the existing navigation, with a dashboard that
 * lists every system and a page per system.
 *
 * A system whose implementation has not landed yet is shown disabled rather than with controls that
 * do nothing: a dead button reads as a broken feature, and this page is the place the user looks to
 * know what actually works.
 */
@Composable
fun EngineeringLabScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenFile: (String, Int) -> Unit,
    sessionId: String? = null,
    projectId: String? = null,
) {
    val uiContext = androidx.compose.ui.platform.LocalContext.current
    val workspace by remember(sessionId, projectId) {
        container.workspace.forTools(sessionId, projectId)
    }.collectAsStateWithLifecycle(initialValue = null)
    var openSystem by remember { mutableStateOf<String?>(null) }
    val summary by container.engineeringLab.summary.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            AppHeader(
                title = uiContext.getString(R.string.engineering_lab_title),
                subtitle = openSystem?.let { id -> systems.firstOrNull { it.id == id }?.title }
                    ?: workspace?.displayPath,
                onBack = { if (openSystem != null) openSystem = null else onBack() },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (openSystem) {
                "security" -> SecurityCenterPage(
                    container = container,
                    workspace = workspace,
                    onOpenFile = onOpenFile,
                )
                "supply" -> SupplyChainPage(container = container, workspace = workspace)
                "release" -> ReleasePage(container = container, workspace = workspace)
                "workspaces" -> WorkspacesPage(container = container, workspace = workspace)
                "eval" -> ModelEvalPage(container = container)
                "testlab" -> TestLabPage(container = container, workspace = workspace)
                else -> LabDashboard(
                    hasWorkspace = workspace != null,
                    summary = summary,
                    onOpen = { system ->
                        if (system.enabled) openSystem = system.id
                        else Toast.makeText(
                            uiContext,
                            uiContext.getString(R.string.engineering_lab_not_ready),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                )
            }
        }
    }
}

@Composable
private fun LabDashboard(
    hasWorkspace: Boolean,
    summary: com.aether.app.engineeringlab.LabSummary,
    onOpen: (LabSystem) -> Unit,
) {
    val uiContext = androidx.compose.ui.platform.LocalContext.current
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = uiContext.getString(if (hasWorkspace) R.string.engineering_lab_intro else R.string.engineering_lab_no_workspace),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        systems.forEach { system ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().clickable { onOpen(system) },
            ) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        system.icon,
                        contentDescription = null,
                        tint = if (system.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            system.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (system.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            system.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = resultLine(system.id, summary) ?: uiContext.getString(
                            if (system.enabled) R.string.engineering_lab_status_ready else R.string.engineering_lab_status_pending,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (system.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Icon(
                        Icons.Outlined.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SecurityCenterPage(
    container: AppContainer,
    workspace: com.aether.app.workspace.WorkspaceFs?,
    onOpenFile: (String, Int) -> Unit,
) {
    val hasWorkspace = workspace != null
    val uiContext = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val progress by container.engineeringLab.securityProgress.collectAsStateWithLifecycle()
    val cacheKey = com.aether.app.engineeringlab.LabStateCache.key("security", workspace?.displayPath)
    var report by remember(cacheKey) { mutableStateOf<ScanReport?>(com.aether.app.engineeringlab.LabStateCache.get(cacheKey)) }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var severityFilter by remember { mutableStateOf<Severity?>(null) }
    var query by remember { mutableStateOf("") }
    fun scan() {
        val fs = workspace ?: return
        scanning = true
        error = null
        scope.launch {
            runCatching { container.engineeringLab.scanSecurity(fs) }
                .onSuccess {
                    report = it
                    com.aether.app.engineeringlab.LabStateCache.put(cacheKey, it)
                }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            scanning = false
        }
    }

    fun export(format: ReportFormat) {
        val current = report ?: return
        scope.launch {
            runCatching { container.engineeringLab.exportSecurity(current, format) }
                .onSuccess { exported -> shareFile(uiContext, exported.file, format) }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { scan() }, enabled = hasWorkspace && !scanning) {
                Text(uiContext.getString(R.string.engineering_lab_scan))
            }
            OutlinedButton(onClick = { export(ReportFormat.JSON) }, enabled = report != null) {
                Text("JSON")
            }
            OutlinedButton(onClick = { export(ReportFormat.HTML) }, enabled = report != null) {
                Text("HTML")
            }
            if (scanning) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    uiContext.getString(R.string.engineering_lab_scanning, progress),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val current = report
        error?.let {
            Text(
                it,
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (!hasWorkspace) {
            Text(
                uiContext.getString(R.string.engineering_lab_no_workspace),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        if (current == null) {
            Text(
                uiContext.getString(R.string.engineering_lab_security_hint),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }

        SeverityStrip(current, severityFilter) { severityFilter = it }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            label = { Text(uiContext.getString(R.string.engineering_lab_search)) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        val visible = current.sorted().filter { finding ->
            (severityFilter == null || finding.severity == severityFilter) &&
                (query.isBlank() || finding.title.contains(query, true) ||
                    finding.file.contains(query, true) || finding.ruleId.contains(query, true))
        }
        Text(
            uiContext.getString(
                R.string.engineering_lab_result_line,
                current.filesScanned,
                current.durationMillis,
                visible.size,
            ),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (visible.isEmpty()) {
            Text(
                uiContext.getString(R.string.engineering_lab_no_findings),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(visible, key = { it.ruleId + it.file + it.line }) { finding ->
                FindingRow(finding, onOpenFile)
            }
        }
    }
}

@Composable
private fun SeverityStrip(report: ScanReport, selected: Severity?, onSelect: (Severity?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SeverityChip(
            label = "All",
            count = report.findings.size,
            active = selected == null,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = { onSelect(null) },
        )
        Severity.entries.forEach { severity ->
            SeverityChip(
                label = severity.label,
                count = report.count(severity),
                active = selected == severity,
                color = severityColor(severity),
                onClick = { onSelect(if (selected == severity) null else severity) },
            )
        }
    }
}

@Composable
private fun SeverityChip(label: String, count: Int, active: Boolean, color: Color, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (active) color.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = color,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FindingRow(finding: Finding, onOpenFile: (String, Int) -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    finding.severity.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = severityColor(finding.severity),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    finding.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                finding.location,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = AetherMono),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable { onOpenFile(finding.file, finding.line) },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                finding.evidence,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = AetherMono),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                finding.remediation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (finding.confidence != Confidence.CONFIRMED) {
                Spacer(Modifier.height(4.dp))
                Text(
                    finding.confidence.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The newest result for a system, or null when it has not run in this session. */
private fun resultLine(systemId: String, summary: com.aether.app.engineeringlab.LabSummary): String? = when (systemId) {
    "security" -> summary.securityFindings?.let { "$it findings · ${summary.securityBlocking ?: 0} high+" }
    "supply" -> summary.dependencies?.let { "$it deps" }
    "release" -> summary.releaseBlocking?.let { "$it blocking" }
    else -> null
}

private fun severityColor(severity: Severity): Color = when (severity) {
    Severity.CRITICAL -> Color(0xFFFF6B76)
    Severity.HIGH -> Color(0xFFFF9A5C)
    Severity.MEDIUM -> Color(0xFFE8C55C)
    Severity.LOW -> Color(0xFF6FC6DE)
    Severity.INFORMATIONAL -> Color(0xFF9AA6B8)
}

/** Hands a rendered report to the system share sheet through the app's existing FileProvider. */
private fun shareFile(context: Context, file: java.io.File, format: ReportFormat) {
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.update", file)
        val mime = if (format == ReportFormat.JSON) "application/json" else "text/html"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, file.name))
    }.onFailure { error ->
        Toast.makeText(
            context,
            context.getString(R.string.ui_failed, error.localizedMessage ?: error.javaClass.simpleName),
            Toast.LENGTH_LONG,
        ).show()
    }
}

/**
 * Supply Chain Auditor page: dependency discovery, licence obligations, advisories and SBOM export.
 *
 * The advisory lookup is the one action that uses the network, so it is a separate button with the
 * exact disclosure next to it: package names, versions and ecosystems only.
 */
@Composable
private fun SupplyChainPage(container: AppContainer, workspace: com.aether.app.workspace.WorkspaceFs?) {
    val uiContext = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val cacheKey = com.aether.app.engineeringlab.LabStateCache.key("supply", workspace?.displayPath)
    var report by remember(cacheKey) { mutableStateOf<SupplyChainReport?>(com.aether.app.engineeringlab.LabStateCache.get(cacheKey)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var onlineChecked by remember { mutableStateOf(false) }

    fun scan() {
        val fs = workspace ?: return
        busy = true
        error = null
        onlineChecked = false
        scope.launch {
            runCatching { container.engineeringLab.scanSupply(fs) }
                .onSuccess {
                    report = it
                    com.aether.app.engineeringlab.LabStateCache.put(cacheKey, it)
                }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    fun checkOnline() {
        val current = report ?: return
        busy = true
        error = null
        scope.launch {
            runCatching { container.engineeringLab.checkAdvisories(current) }
                .onSuccess {
                    report = it
                    onlineChecked = true
                    com.aether.app.engineeringlab.LabStateCache.put(cacheKey, it)
                }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    fun exportSbom(format: SbomFormat) {
        val current = report ?: return
        scope.launch {
            runCatching { container.engineeringLab.exportSbom(current, format) }
                .onSuccess { exported -> shareFile(uiContext, exported.file, ReportFormat.JSON) }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { scan() }, enabled = workspace != null && !busy) {
                Text(uiContext.getString(R.string.engineering_lab_supply_scan))
            }
            OutlinedButton(onClick = { checkOnline() }, enabled = report != null && !busy) {
                Text(uiContext.getString(R.string.engineering_lab_supply_online))
            }
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        error?.let {
            Text(
                it,
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        val current = report
        if (current == null) {
            Text(
                uiContext.getString(R.string.engineering_lab_supply_hint),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                uiContext.getString(
                    R.string.engineering_lab_supply_summary,
                    current.inventory.dependencies.size,
                    current.inventory.direct.size,
                    current.inventory.transitive.size,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { exportSbom(SbomFormat.CYCLONEDX) }) { Text("CycloneDX") }
                OutlinedButton(onClick = { exportSbom(SbomFormat.SPDX) }) { Text("SPDX") }
            }
            Text(
                uiContext.getString(R.string.engineering_lab_supply_online_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onlineChecked) {
                Text(
                    uiContext.getString(
                        R.string.engineering_lab_supply_advisories,
                        current.withAdvisories,
                        current.criticalAdvisories,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                current.advisories.take(30).forEach { entry ->
                    AdvisoryRow(entry)
                }
            }
            if (current.licenses.isNotEmpty()) {
                Text(
                    uiContext.getString(R.string.engineering_lab_supply_licenses),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                current.licenses.take(30).forEach { LicenseRow(it) }
            }
            if (current.warnings.isNotEmpty()) {
                Text(
                    uiContext.getString(R.string.engineering_lab_supply_warnings),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                current.warnings.forEach { warning ->
                    Text(
                        warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AdvisoryRow(entry: DependencyAdvisory) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp)) {
            Text(
                entry.dependency.displayName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            entry.advisories.take(4).forEach { advisory ->
                Text(
                    advisory.id + " · " + (advisory.severity ?: "unknown") + " · " + advisory.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                advisory.fixedVersion?.let { fixed ->
                    Text(
                        "fixed in $fixed",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun LicenseRow(finding: LicenseFinding) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp)) {
            Text(
                finding.dependency.displayName + " · " + finding.category.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            finding.obligation?.let { obligation ->
                Text(
                    obligation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Release Manager page: what the release build actually is, what blocks shipping it, and what a
 * version bump would change. Everything on this page is read-only; the bump is a preview of the two
 * lines that would move, and nothing is written, signed or built from here.
 */
@Composable
private fun ReleasePage(container: AppContainer, workspace: com.aether.app.workspace.WorkspaceFs?) {
    val uiContext = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val cacheKey = com.aether.app.engineeringlab.LabStateCache.key("release", workspace?.displayPath)
    var report by remember(cacheKey) { mutableStateOf<ReleaseReport?>(com.aether.app.engineeringlab.LabStateCache.get(cacheKey)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var bumpPart by remember { mutableStateOf<BumpPart?>(null) }
    var changelog by remember { mutableStateOf<String?>(null) }
    val canRun = workspace?.let {
        com.aether.app.engineeringlab.workspaces.WorkspaceCapabilities.resolve(
            shellRoot = it.shellRoot,
            sshRoot = (it as? com.aether.app.workspace.SshFs)?.root,
            isSaf = it.isSaf,
        ).available
    } == true

    fun generateChangelog() {
        val fs = workspace ?: return
        val current = report ?: return
        busy = true
        error = null
        scope.launch {
            runCatching { container.engineeringLab.releaseChangelog(fs, current.config) }
                .onSuccess { changelog = it }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    fun scan() {
        val fs = workspace ?: return
        busy = true
        error = null
        scope.launch {
            runCatching { container.engineeringLab.scanRelease(fs) }
                .onSuccess {
                    report = it
                    com.aether.app.engineeringlab.LabStateCache.put(cacheKey, it)
                }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { scan() }, enabled = workspace != null && !busy) {
                Text(uiContext.getString(R.string.engineering_lab_release_scan))
            }
            OutlinedButton(onClick = { generateChangelog() }, enabled = canRun && report != null && !busy) {
                Text(uiContext.getString(R.string.engineering_lab_release_changelog))
            }
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        error?.let {
            Text(
                it,
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        val current = report
        if (current == null) {
            Text(
                uiContext.getString(R.string.engineering_lab_release_hint),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        current.config.sourceFile,
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = AetherMono),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        uiContext.getString(
                            R.string.engineering_lab_release_version,
                            current.config.versionCode?.toString() ?: "—",
                            current.config.versionName ?: "—",
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        uiContext.getString(
                            R.string.engineering_lab_release_sdk,
                            current.config.minSdk?.toString() ?: "—",
                            current.config.targetSdk?.toString() ?: "—",
                            current.config.compileSdk?.toString() ?: "—",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        current.config.applicationId ?: uiContext.getString(R.string.engineering_lab_release_no_app_id),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = AetherMono),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                if (current.ready) {
                    uiContext.getString(R.string.engineering_lab_release_ready)
                } else {
                    uiContext.getString(R.string.engineering_lab_release_blocked, current.blocking.size)
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (current.ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            current.checks.forEach { check -> ReleaseCheckRow(check) }
            // Size is read from an APK the build already produced; without one the page says so
            // instead of showing a number it does not have.
            val apk = current.apkSize
            Text(
                uiContext.getString(R.string.engineering_lab_release_size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            if (apk == null) {
                Text(
                    uiContext.getString(R.string.engineering_lab_release_no_apk),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    uiContext.getString(
                        R.string.engineering_lab_release_apk_total,
                        com.aether.app.engineeringlab.release.ApkSizeReport.human(apk.totalBytes),
                        apk.entryCount,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                apk.byCategory.entries.sortedByDescending { it.value }.take(6).forEach { entry ->
                    Text(
                        entry.key + " · " + com.aether.app.engineeringlab.release.ApkSizeReport.human(entry.value) +
                            " (" + (apk.share(entry.key) * 100).toInt() + "%)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                apk.largest.take(5).forEach { entry ->
                    Text(
                        entry.name + " · " + com.aether.app.engineeringlab.release.ApkSizeReport.human(entry.size),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = AetherMono),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            changelog?.let { text ->
                Text(
                    uiContext.getString(R.string.engineering_lab_release_changelog_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text,
                        Modifier.padding(10.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = AetherMono),
                    )
                }
            }
            Text(
                uiContext.getString(R.string.engineering_lab_release_bump),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { bumpPart = BumpPart.PATCH }) { Text("Patch") }
                OutlinedButton(onClick = { bumpPart = BumpPart.MINOR }) { Text("Minor") }
                OutlinedButton(onClick = { bumpPart = BumpPart.MAJOR }) { Text("Major") }
            }
            val plan = bumpPart?.let { part -> container.engineeringLab.planVersionBump(current.config, part) }
            if (plan != null) {
                Text(
                    uiContext.getString(
                        R.string.engineering_lab_release_bump_preview,
                        plan.versionCode.toString(),
                        plan.versionName,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                plan.edits.forEach { edit ->
                    Text(
                        "${edit.line}: ${edit.key} ${edit.from} → ${edit.to}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = AetherMono),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    uiContext.getString(R.string.engineering_lab_release_bump_readonly),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ReleaseCheckRow(check: ReleaseCheck) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    check.severity.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = severityColor(check.severity),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    check.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                check.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                check.remediation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (check.line > 0) {
                Text(
                    "${check.file}:${check.line}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = AetherMono),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/**
 * Isolated Agent Workspaces page: the repository's git worktrees, what state each one is in, and the
 * two operations that matter (create one on a new branch, remove one). Removal goes through the
 * safety rules first: a worktree holding uncommitted work is refused with the reason, and forcing it
 * is a separate, explicit choice.
 */
@Composable
private fun WorkspacesPage(container: AppContainer, workspace: com.aether.app.workspace.WorkspaceFs?) {
    val uiContext = androidx.compose.ui.platform.LocalContext.current
    val access = workspace?.let {
        com.aether.app.engineeringlab.workspaces.WorkspaceCapabilities.resolve(
            shellRoot = it.shellRoot,
            sshRoot = (it as? com.aether.app.workspace.SshFs)?.root,
            isSaf = it.isSaf,
        )
    }
    val scope = rememberCoroutineScope()
    val cacheKey = com.aether.app.engineeringlab.LabStateCache.key("workspaces", workspace?.displayPath)
    var states by remember(cacheKey) { mutableStateOf<List<WorktreeState>?>(com.aether.app.engineeringlab.LabStateCache.get(cacheKey)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var taskName by remember { mutableStateOf("") }
    var pendingRemoval by remember { mutableStateOf<WorktreeState?>(null) }
    var refusal by remember { mutableStateOf<String?>(null) }
    var refusedState by remember { mutableStateOf<WorktreeState?>(null) }

    fun refresh() {
        val fs = workspace ?: return
        busy = true
        error = null
        scope.launch {
            runCatching { container.engineeringLab.listWorktrees(fs) }
                .onSuccess {
                    states = it
                    com.aether.app.engineeringlab.LabStateCache.put(cacheKey, it)
                }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    fun remove(state: WorktreeState, force: Boolean) {
        val fs = workspace ?: return
        busy = true
        error = null
        scope.launch {
            val decision = runCatching { container.engineeringLab.removeWorktree(fs, state, force) }
                .getOrElse { com.aether.app.engineeringlab.workspaces.SafetyDecision(false, it.message ?: "removal failed") }
            if (decision.allowed) {
                refusal = null
                refusedState = null
                refresh()
            } else {
                refusal = decision.reason
                refusedState = state
            }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { refresh() }, enabled = access?.available == true && !busy) {
                Text(uiContext.getString(R.string.engineering_lab_workspaces_refresh))
            }
            OutlinedButton(onClick = { creating = true }, enabled = access?.available == true && !busy) {
                Text(uiContext.getString(R.string.engineering_lab_workspaces_create))
            }
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        error?.let {
            Text(
                it,
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (access != null && !access.available) {
            Text(
                access.reason.orEmpty(),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        val current = states
        if (current == null) {
            Text(
                uiContext.getString(R.string.engineering_lab_workspaces_hint),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        if (current.isEmpty()) {
            Text(
                uiContext.getString(R.string.engineering_lab_workspaces_empty),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(current, key = { it.worktree.path }) { state ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                state.worktree.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                state.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    state.readError != null -> MaterialTheme.colorScheme.error
                                    state.conflicted || state.dirty -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.primary
                                },
                            )
                        }
                        Text(
                            state.worktree.branchShort ?: uiContext.getString(R.string.engineering_lab_workspaces_detached),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = AetherMono),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            state.worktree.path,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = AetherMono),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.changes.isNotEmpty()) {
                            Text(
                                state.changes.take(5).joinToString(", ") { it.path.substringAfterLast('/') },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = { pendingRemoval = state },
                            enabled = !busy,
                        ) {
                            Text(uiContext.getString(R.string.engineering_lab_workspaces_remove))
                        }
                    }
                }
            }
        }
    }

    if (creating) {
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text(uiContext.getString(R.string.engineering_lab_workspaces_create)) },
            text = {
                OutlinedTextField(
                    value = taskName,
                    onValueChange = { taskName = it },
                    singleLine = true,
                    label = { Text(uiContext.getString(R.string.engineering_lab_workspaces_task)) },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val fs = workspace
                        if (fs != null && taskName.isNotBlank()) {
                            creating = false
                            busy = true
                            scope.launch {
                                runCatching { container.engineeringLab.createWorktree(fs, taskName) }
                                    .onSuccess {
                                        taskName = ""
                                        refresh()
                                    }
                                    .onFailure { error = it.message ?: it.javaClass.simpleName }
                                busy = false
                            }
                        }
                    },
                ) { Text(uiContext.getString(R.string.engineering_lab_workspaces_create_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { creating = false }) {
                    Text(uiContext.getString(R.string.settings_action_cancel))
                }
            },
        )
    }

    pendingRemoval?.let { state ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text(uiContext.getString(R.string.engineering_lab_workspaces_remove)) },
            text = {
                Text(
                    uiContext.getString(
                        R.string.engineering_lab_workspaces_remove_confirm,
                        state.worktree.name,
                        state.label,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemoval = null
                    remove(state, force = false)
                }) { Text(uiContext.getString(R.string.engineering_lab_workspaces_remove_confirm_action)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = null }) {
                    Text(uiContext.getString(R.string.settings_action_cancel))
                }
            },
        )
    }

    refusal?.let { reason ->
        AlertDialog(
            onDismissRequest = { refusal = null },
            title = { Text(uiContext.getString(R.string.engineering_lab_workspaces_refused)) },
            text = { Text(reason) },
            confirmButton = {
                TextButton(onClick = {
                    val state = refusedState
                    refusal = null
                    refusedState = null
                    if (state != null) remove(state, force = true)
                }) { Text(uiContext.getString(R.string.engineering_lab_workspaces_force)) }
            },
            dismissButton = {
                TextButton(onClick = { refusal = null }) {
                    Text(uiContext.getString(R.string.settings_action_cancel))
                }
            },
        )
    }
}

/**
 * Model Evaluation Lab page: pick the configured providers to compare, run the same tasks against
 * all of them, and read the ranking. Every number comes from a real call through the provider stack;
 * a provider that fails is shown as failed rather than dropped.
 */
@Composable
private fun ModelEvalPage(container: AppContainer) {
    val uiContext = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val providers by container.providers.providers.collectAsStateWithLifecycle(initialValue = emptyList())
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    val cacheKey = com.aether.app.engineeringlab.LabStateCache.key("eval", workspace?.displayPath)
    var report by remember(cacheKey) { mutableStateOf<EvaluationReport?>(com.aether.app.engineeringlab.LabStateCache.get(cacheKey)) }
    var ranked by remember { mutableStateOf<List<com.aether.app.engineeringlab.eval.Ranking.Weighted>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0 to 0) }
    var error by remember { mutableStateOf<String?>(null) }

    fun run() {
        val targets = providers.filter { it.id in selected }.map {
            ModelTarget(id = it.model.ifBlank { it.id }, label = "${it.name} · ${it.model}", providerId = it.id)
        }
        if (targets.isEmpty()) return
        busy = true
        error = null
        progress = 0 to targets.size * com.aether.app.engineeringlab.eval.BenchmarkSuite.tasks.size
        scope.launch {
            runCatching {
                container.engineeringLab.runEvaluation(targets) { done, total -> progress = done to total }
            }.onSuccess { result ->
                report = result
                ranked = container.engineeringLab.rankEvaluation(result)
            }.onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { run() }, enabled = !busy && selected.isNotEmpty()) {
                Text(uiContext.getString(R.string.engineering_lab_eval_run))
            }
            if (busy) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    uiContext.getString(R.string.engineering_lab_eval_progress, progress.first, progress.second),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        error?.let {
            Text(
                it,
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                uiContext.getString(R.string.engineering_lab_eval_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (providers.isEmpty()) {
                Text(
                    uiContext.getString(R.string.engineering_lab_eval_no_providers),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            providers.forEach { provider ->
                val checked = provider.id in selected
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (checked) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().clickable {
                        selected = if (checked) selected - provider.id else selected + provider.id
                    },
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(provider.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                provider.model.ifBlank { uiContext.getString(R.string.engineering_lab_eval_no_model) },
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = AetherMono),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (checked) Text("✓", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            if (ranked.isNotEmpty()) {
                Text(
                    uiContext.getString(R.string.engineering_lab_eval_ranking),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                ranked.forEachIndexed { index, entry ->
                    val metrics = entry.metrics
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(
                                "${index + 1}. ${metrics.model.label} · ${(entry.score * 100).toInt()}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                uiContext.getString(
                                    R.string.engineering_lab_eval_metrics,
                                    metrics.successes,
                                    metrics.attempts,
                                    metrics.averageQuality.toInt(),
                                    metrics.averageLatencyMs.toInt(),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            metrics.estimatedCostUsd?.let { cost ->
                                Text(
                                    uiContext.getString(R.string.engineering_lab_eval_cost, cost),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            metrics.toolCallSuccessRate?.let { rate ->
                                Text(
                                    uiContext.getString(R.string.engineering_lab_eval_tools, (rate * 100).toInt()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                report?.let { result ->
                    Text(
                        uiContext.getString(R.string.engineering_lab_eval_duration, result.durationMillis),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * Android Test Lab page: what tests the project has, a real unit-test run, and what came back.
 *
 * The run is the project's own Gradle task, so its result is the project's own result. Instrumentation
 * tests are listed but never claimed as run: that needs a device or emulator, and the page says so.
 */
@Composable
private fun TestLabPage(container: AppContainer, workspace: com.aether.app.workspace.WorkspaceFs?) {
    val uiContext = androidx.compose.ui.platform.LocalContext.current
    val canRun = workspace?.let {
        com.aether.app.engineeringlab.workspaces.WorkspaceCapabilities.resolve(
            shellRoot = it.shellRoot,
            sshRoot = (it as? com.aether.app.workspace.SshFs)?.root,
            isSaf = it.isSaf,
        ).available
    } == true
    val scope = rememberCoroutineScope()
    val cacheKey = com.aether.app.engineeringlab.LabStateCache.key("tests", workspace?.displayPath)
    var snapshot by remember(cacheKey) { mutableStateOf<TestLabSnapshot?>(com.aether.app.engineeringlab.LabStateCache.get(cacheKey)) }
    var busy by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var logcat by remember { mutableStateOf("") }
    var crashes by remember { mutableStateOf<List<com.aether.app.engineeringlab.testing.CrashReport>?>(null) }

    fun discover() {
        val fs = workspace ?: return
        busy = true
        error = null
        scope.launch {
            runCatching { container.engineeringLab.discoverTests(fs) }
                .onSuccess {
                    snapshot = it
                    com.aether.app.engineeringlab.LabStateCache.put(cacheKey, it)
                }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    fun runTests() {
        val fs = workspace ?: return
        busy = true
        running = true
        error = null
        scope.launch {
            runCatching { container.engineeringLab.runUnitTests(fs) }
                .onSuccess {
                    snapshot = it
                    com.aether.app.engineeringlab.LabStateCache.put(cacheKey, it)
                }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            running = false
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = { discover() }, enabled = workspace != null && !busy) {
                Text(uiContext.getString(R.string.engineering_lab_tests_discover))
            }
            Button(onClick = { runTests() }, enabled = canRun && !busy) {
                Text(uiContext.getString(R.string.engineering_lab_tests_run))
            }
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        error?.let {
            Text(
                it,
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (!canRun && workspace != null) {
            Text(
                uiContext.getString(R.string.engineering_lab_tests_no_shell),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val current = snapshot
        if (current == null) {
            Text(
                uiContext.getString(R.string.engineering_lab_tests_hint),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (running) {
                Text(
                    uiContext.getString(R.string.engineering_lab_tests_running),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                uiContext.getString(
                    R.string.engineering_lab_tests_found,
                    current.unitTestFiles.size,
                    current.instrumentationTestFiles.size,
                ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            current.lastRunStatus?.let { status ->
                Text(
                    com.aether.app.engineeringlab.testing.TestRunTracker.describe(status, current.lastRun, null),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = when (status) {
                        com.aether.app.engineeringlab.testing.TestRunStatus.PASSED -> MaterialTheme.colorScheme.primary
                        com.aether.app.engineeringlab.testing.TestRunStatus.RUNNING -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.error
                    },
                )
            }
            current.lastRun?.let { run ->
                Text(
                    uiContext.getString(
                        R.string.engineering_lab_tests_result,
                        run.passed,
                        run.failed,
                        run.skipped,
                        (run.durationSeconds * 1000).toInt(),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (run.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                run.failures.take(20).forEach { case ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(
                                case.displayName,
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = AetherMono),
                                color = MaterialTheme.colorScheme.error,
                            )
                            case.message?.let { message ->
                                Text(
                                    message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            if (current.diagnostics.isNotEmpty()) {
                Text(
                    uiContext.getString(R.string.engineering_lab_tests_diagnostics, current.diagnostics.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                current.diagnostics.take(20).forEach { diagnostic ->
                    Text(
                        (if (diagnostic.file.isNotEmpty()) "${diagnostic.file}:${diagnostic.line} " else "") + diagnostic.message,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = AetherMono),
                        color = if (diagnostic.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            current.notes.forEach { note ->
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Crash analysis: the logcat text is read on the device and never sent anywhere.
            Text(
                uiContext.getString(R.string.engineering_lab_tests_logcat_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                uiContext.getString(R.string.engineering_lab_tests_logcat_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = logcat,
                onValueChange = { logcat = it },
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = AetherMono),
                minLines = 3,
                maxLines = 8,
            )
            Button(
                onClick = {
                    crashes = com.aether.app.engineeringlab.testing.CrashDetector.crashes(logcat)
                },
                enabled = logcat.isNotBlank(),
            ) {
                Text(uiContext.getString(R.string.engineering_lab_tests_logcat_action))
            }
            crashes?.let { found ->
                if (found.isEmpty()) {
                    Text(
                        uiContext.getString(R.string.engineering_lab_tests_logcat_none),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Text(
                        uiContext.getString(R.string.engineering_lab_tests_logcat_found, found.size),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                    found.take(10).forEach { crash ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                Text(
                                    crash.summary,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = AetherMono),
                                    color = MaterialTheme.colorScheme.error,
                                )
                                crash.frames.take(6).forEach { frame ->
                                    Text(
                                        frame,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = AetherMono),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
