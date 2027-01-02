package com.aether.app.engineeringlab

import com.aether.app.engineeringlab.security.ProjectSource
import com.aether.app.engineeringlab.security.ScanLimits
import com.aether.app.engineeringlab.security.SourceFile
import com.aether.app.engineeringlab.security.SourceFilter
import com.aether.app.workspace.WorkspaceFs

/**
 * Reads a project through the app's workspace layer, so the Security Center can scan whatever the
 * user actually has open: a device workspace, an SSH host, or an imported GitHub clone.
 *
 * Files are read lazily and one at a time, and the same limits as the directory walker apply, so a
 * large workspace is bounded in memory. A file that cannot be read is skipped rather than aborting
 * the scan: one unreadable file must not hide every other finding.
 */
class WorkspaceProjectSource(
    private val fs: WorkspaceFs,
    private val limits: ScanLimits = ScanLimits(),
) : ProjectSource {

    override fun files(): Sequence<SourceFile> = sequence {
        val walk = runCatching { fs.walk(".") }.getOrNull() ?: return@sequence
        var emitted = 0
        for (node in walk) {
            if (emitted >= limits.maxFiles) break
            if (!node.isFile) continue
            if (!SourceFilter.isScannableName(node.name)) continue
            if (node.length > limits.maxFileBytes) continue
            if (runCatching { node.isBinary() }.getOrDefault(true)) continue
            val text = runCatching { node.readText() }.getOrNull() ?: continue
            if (text.indexOf('\u0000') >= 0) continue
            emitted++
            yield(SourceFile(normalize(node.relPath), text))
        }
    }

    private fun normalize(path: String): String =
        path.replace('\\', '/').removePrefix("./").trimStart('/')
}
