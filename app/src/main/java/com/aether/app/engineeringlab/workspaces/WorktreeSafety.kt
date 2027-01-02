package com.aether.app.engineeringlab.workspaces

/** What the workspace manager refuses to do, and why. */
data class SafetyDecision(val allowed: Boolean, val reason: String) {
    companion object {
        fun allow(): SafetyDecision = SafetyDecision(true, "")
        fun refuse(reason: String): SafetyDecision = SafetyDecision(false, reason)
    }
}

/**
 * The rules that keep one agent's work from destroying another's.
 *
 * Every destructive action (removing a worktree, merging into a branch that moved, discarding
 * changes) passes through here first, and a refusal always carries the reason the user can act on.
 * Force flags exist only as an explicit argument the caller must set after a confirmation, never as
 * a default.
 */
object WorkspaceSafety {

    /** Removing a worktree is refused while it holds uncommitted work, unless the user forced it. */
    fun canRemove(state: WorktreeState, force: Boolean): SafetyDecision = when {
        state.readError != null ->
            SafetyDecision.refuse("Cannot read ${state.worktree.name}: ${state.readError}. Fix the worktree before removing it.")
        state.worktree.locked && !force ->
            SafetyDecision.refuse("${state.worktree.name} is locked. Unlock it first, or force the removal.")
        state.conflicted && !force ->
            SafetyDecision.refuse("${state.worktree.name} has merge conflicts. Resolve or discard them before removing the workspace.")
        state.dirty && !force ->
            SafetyDecision.refuse(
                "${state.worktree.name} has ${state.uncommittedCount} uncommitted change(s). Commit or discard them, or remove the workspace with force.",
            )
        else -> SafetyDecision.allow()
    }

    /** A branch cannot be deleted while a worktree still has it checked out. */
    fun canDeleteBranch(branch: String, worktrees: List<Worktree>): SafetyDecision {
        val holder = worktrees.firstOrNull { it.branchShort == branch }
        return if (holder != null) {
            SafetyDecision.refuse("Branch $branch is checked out in ${holder.name}. Remove that workspace first.")
        } else {
            SafetyDecision.allow()
        }
    }

    /** Merging is refused when the target has moved since the workspace branched from it. */
    fun canMerge(state: WorktreeState): SafetyDecision = when {
        state.conflicted -> SafetyDecision.refuse("${state.worktree.name} still has unresolved conflicts.")
        state.dirty -> SafetyDecision.refuse("${state.worktree.name} has uncommitted changes. Commit them before merging.")
        state.behind > 0 ->
            SafetyDecision.refuse(
                "${state.worktree.name} is ${state.behind} commit(s) behind its base. Rebase or merge the base in first, so the merge is not a surprise.",
            )
        else -> SafetyDecision.allow()
    }
}

/**
 * Builds the git commands for workspace management.
 *
 * Every user-supplied value is single-quoted the way a POSIX shell expects, so a branch name or a
 * path with spaces, quotes or `$(...)` cannot turn into a second command. That matters here more
 * than anywhere else in the app: these commands create and delete directories.
 */
object WorktreeCommands {

    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun list(): String = "git worktree list --porcelain"

    fun create(path: String, branch: String, base: String): String =
        "git worktree add -b ${quote(branch)} ${quote(path)} ${quote(base)}"

    fun remove(path: String, force: Boolean = false): String =
        "git worktree remove ${quote(path)}" + if (force) " --force" else ""

    fun status(worktreePath: String): String = "cd ${quote(worktreePath)} && git status --porcelain"

    fun aheadBehind(worktreePath: String, base: String): String =
        "cd ${quote(worktreePath)} && git rev-list --left-right --count ${quote(base)}...HEAD"

    fun mergeBase(worktreePath: String, base: String): String =
        "cd ${quote(worktreePath)} && git merge-base ${quote(base)} HEAD"

    /** A branch name derived from a task, kept to git's own character set. */
    fun branchName(task: String, existing: Set<String> = emptySet()): String {
        val slug = task.lowercase()
            .map { if (it.isLetterOrDigit()) it else '-' }
            .joinToString("")
            .trim('-')
            .replace(Regex("-+"), "-")
            .take(40)
            .ifEmpty { "workspace" }
        val base = "agent/$slug"
        if (base !in existing) return base
        var index = 2
        while ("$base-$index" in existing) index++
        return "$base-$index"
    }

    /** Where a new worktree lives, next to the repository, never inside it. */
    fun worktreePath(repoRoot: String, branch: String): String {
        val parent = repoRoot.trimEnd('/').substringBeforeLast('/', "")
        val name = branch.substringAfterLast('/')
        return (if (parent.isEmpty()) "" else "$parent/") + repoRoot.trimEnd('/').substringAfterLast('/') + "-" + name
    }
}
