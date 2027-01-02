package com.aether.app.engineeringlab.workspaces

/** One git worktree as `git worktree list --porcelain` describes it. */
data class Worktree(
    val path: String,
    val head: String?,
    val branch: String?,
    val bare: Boolean = false,
    val detached: Boolean = false,
    val locked: Boolean = false,
    val prunable: Boolean = false,
) {
    val name: String get() = path.trimEnd('/').substringAfterLast('/')
    val branchShort: String? get() = branch?.removePrefix("refs/heads/")
}

/** A changed path inside a worktree, from `git status --porcelain`. */
data class ChangedFile(val path: String, val indexStatus: Char, val worktreeStatus: Char) {
    val staged: Boolean get() = indexStatus != ' ' && indexStatus != '?'
    val untracked: Boolean get() = indexStatus == '?' && worktreeStatus == '?'
    val deleted: Boolean get() = indexStatus == 'D' || worktreeStatus == 'D'
    val renamed: Boolean get() = indexStatus == 'R' || worktreeStatus == 'R'
    val conflicted: Boolean get() = isConflictPair(indexStatus, worktreeStatus)

    companion object {
        /** The unmerged pairs git reports during a merge, rebase or cherry-pick. */
        private val conflicts = setOf(
            "DD", "AU", "UD", "UA", "DU", "AA", "UU",
        )

        fun isConflictPair(index: Char, worktree: Char): Boolean = "$index$worktree" in conflicts
    }
}

/** Everything known about one worktree at one moment. */
data class WorktreeState(
    val worktree: Worktree,
    val changes: List<ChangedFile> = emptyList(),
    val branch: String? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
    val readError: String? = null,
) {
    val dirty: Boolean get() = changes.isNotEmpty()
    val conflicted: Boolean get() = changes.any { it.conflicted }
    val uncommittedCount: Int get() = changes.size

    val label: String
        get() = when {
            readError != null -> "Unreadable"
            conflicted -> "Conflicts"
            dirty -> "$uncommittedCount uncommitted"
            else -> "Clean"
        }
}

/** Parses the git output this feature depends on. Pure text in, models out. */
object WorktreeParsing {

    /**
     * `git worktree list --porcelain` is a blank-line separated list of records with `key value`
     * lines. A record always starts with `worktree <path>`.
     */
    fun parseWorktreeList(output: String): List<Worktree> {
        val worktrees = ArrayList<Worktree>()
        var path: String? = null
        var head: String? = null
        var branch: String? = null
        var bare = false
        var detached = false
        var locked = false
        var prunable = false

        fun flush() {
            val current = path ?: return
            worktrees += Worktree(current, head, branch, bare, detached, locked, prunable)
            path = null
            head = null
            branch = null
            bare = false
            detached = false
            locked = false
            prunable = false
        }

        for (raw in output.lines()) {
            val line = raw.trimEnd()
            if (line.isEmpty()) {
                flush()
                continue
            }
            when {
                line.startsWith("worktree ") -> {
                    flush()
                    path = line.removePrefix("worktree ").trim()
                }
                line.startsWith("HEAD ") -> head = line.removePrefix("HEAD ").trim()
                line.startsWith("branch ") -> branch = line.removePrefix("branch ").trim()
                line == "bare" -> bare = true
                line == "detached" -> detached = true
                line.startsWith("locked") -> locked = true
                line.startsWith("prunable") -> prunable = true
            }
        }
        flush()
        return worktrees
    }

    /**
     * `git status --porcelain` reports two status columns per path. A rename also carries the old
     * path after an arrow, which is kept as the file's path so the user recognises the file.
     */
    fun parseStatus(output: String): List<ChangedFile> = output.lines().mapNotNull { raw ->
        if (raw.length < 4) return@mapNotNull null
        val indexStatus = raw[0]
        val worktreeStatus = raw[1]
        var path = raw.substring(3).trim()
        if (path.contains(" -> ")) path = path.substringAfter(" -> ")
        if (path.isEmpty()) return@mapNotNull null
        ChangedFile(path.trim('"'), indexStatus, worktreeStatus)
    }

    /** `git rev-list --left-right --count a...b` prints "ahead<TAB>behind". */
    fun parseAheadBehind(output: String): Pair<Int, Int> {
        val parts = output.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
        if (parts.size < 2) return 0 to 0
        return parts[0] to parts[1]
    }
}

/** A file that differs between two worktrees. */
data class ComparedFile(val path: String, val inSource: Boolean, val inTarget: Boolean) {
    val onlyInSource: Boolean get() = inSource && !inTarget
    val onlyInTarget: Boolean get() = inTarget && !inSource
    val inBoth: Boolean get() = inSource && inTarget
}

/**
 * Compares the change sets of two worktrees so a reviewer can see what an agent's branch touches
 * before merging it. Same-file-in-both is reported, because that is where a merge conflict will be.
 */
object ChangeComparison {

    fun compare(source: List<ChangedFile>, target: List<ChangedFile>): List<ComparedFile> {
        val sourcePaths = source.map { it.path }.toSet()
        val targetPaths = target.map { it.path }.toSet()
        return (sourcePaths + targetPaths).sorted().map { path ->
            ComparedFile(path, path in sourcePaths, path in targetPaths)
        }
    }

    fun overlap(source: List<ChangedFile>, target: List<ChangedFile>): List<String> =
        compare(source, target).filter { it.inBoth }.map { it.path }
}
