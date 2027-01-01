package com.aether.app.engineeringlab.workspaces

import java.io.File

/** Where commands run for a workspace, or why they cannot. */
data class WorkspaceAccess(val workingDirectory: File?, val reason: String?) {
    val available: Boolean get() = workingDirectory != null
}

/**
 * Decides whether shell-based features (git worktrees, Gradle runs) can work on a workspace.
 *
 * A device workspace exposes a real directory, an SSH workspace exposes its remote path (the shell
 * router runs the command on the host), and a workspace opened through the system file picker has no
 * shell at all. Treating the last one as "device only" and the SSH one as unsupported was wrong:
 * both used to fail with a message that named the wrong cause.
 */
object WorkspaceCapabilities {

    fun resolve(shellRoot: File?, sshRoot: String?, isSaf: Boolean): WorkspaceAccess = when {
        shellRoot != null -> WorkspaceAccess(shellRoot, null)
        sshRoot != null && sshRoot.isNotBlank() -> WorkspaceAccess(File(sshRoot), null)
        isSaf -> WorkspaceAccess(
            null,
            "This workspace was opened through the system file picker, so it has no shell. " +
                "Git worktrees and Gradle runs need a device or SSH workspace.",
        )
        else -> WorkspaceAccess(null, "This workspace has no shell directory, so commands cannot run in it.")
    }
}
