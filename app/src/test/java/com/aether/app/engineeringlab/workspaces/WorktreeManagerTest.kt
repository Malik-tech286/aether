package com.aether.app.engineeringlab.workspaces

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorktreeManagerTest {

    private val porcelain = """
        worktree /home/malik/aether
        HEAD 1a16bcb767bbeda53cdc7744dd5bdaa8ab1c9173
        branch refs/heads/main

        worktree /home/malik/aether-security
        HEAD 9f2c1ab44cd1b9c7d2a6f0e5b8c3d1a4e7f0b2c5
        branch refs/heads/agent/security-center
        locked

        worktree /home/malik/aether-detached
        HEAD 5b3c2a1f0e9d8c7b6a5f4e3d2c1b0a9f8e7d6c5b
        detached
    """.trimIndent()

    @Test
    fun `worktree list is parsed into records`() {
        val worktrees = WorktreeParsing.parseWorktreeList(porcelain)

        assertEquals(3, worktrees.size)
        assertEquals("aether", worktrees[0].name)
        assertEquals("main", worktrees[0].branchShort)
        assertFalse(worktrees[0].locked)
        assertEquals("agent/security-center", worktrees[1].branchShort)
        assertTrue(worktrees[1].locked)
        assertTrue(worktrees[2].detached)
        assertNull(worktrees[2].branch)
    }

    @Test
    fun `status porcelain is parsed including renames and untracked files`() {
        val status = """
             M app/src/main/java/Main.kt
            A  app/src/main/java/New.kt
            ?? notes.txt
            R  old/Name.kt -> app/Name.kt
            D  removed.txt
        """.trimIndent()

        val changes = WorktreeParsing.parseStatus(status)

        assertEquals(5, changes.size)
        assertEquals("app/src/main/java/Main.kt", changes[0].path)
        assertFalse(changes[0].staged)
        assertTrue(changes[1].staged)
        assertTrue(changes[2].untracked)
        assertEquals("a rename reports the new path", "app/Name.kt", changes[3].path)
        assertTrue(changes[3].renamed)
        assertTrue(changes[4].deleted)
    }

    @Test
    fun `merge conflicts are recognised from the status pair`() {
        val conflicts = WorktreeParsing.parseStatus(
            """
            UU app/src/main/java/Conflict.kt
            AA other/Added.kt
            DD gone/Deleted.kt
            """.trimIndent(),
        )

        assertTrue(conflicts.all { it.conflicted })
        assertEquals(3, conflicts.size)
        assertFalse(ChangedFile("app/Main.kt", 'M', ' ').conflicted)
    }

    @Test
    fun `a worktree label says what a person needs to know`() {
        val worktree = Worktree("/repo/aether", "abc", "refs/heads/main")
        assertEquals("Clean", WorktreeState(worktree).label)
        assertEquals(
            "2 uncommitted",
            WorktreeState(worktree, listOf(ChangedFile("a", 'M', ' '), ChangedFile("b", '?', '?'))).label,
        )
        assertEquals("Conflicts", WorktreeState(worktree, listOf(ChangedFile("a", 'U', 'U'))).label)
        assertEquals("Unreadable", WorktreeState(worktree, readError = "not a git repository").label)
    }

    @Test
    fun `removing a clean workspace is allowed`() {
        val state = WorktreeState(Worktree("/repo/aether", "abc", "refs/heads/main"))
        assertTrue(WorkspaceSafety.canRemove(state, force = false).allowed)
    }

    @Test
    fun `removing a dirty workspace is refused with the count`() {
        val state = WorktreeState(
            Worktree("/repo/aether", "abc", "refs/heads/main"),
            listOf(ChangedFile("a", 'M', ' '), ChangedFile("b", 'M', ' ')),
        )
        val decision = WorkspaceSafety.canRemove(state, force = false)
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("2 uncommitted"))
    }

    @Test
    fun `force removes a dirty workspace but never an unreadable one`() {
        val dirty = WorktreeState(Worktree("/repo/aether", "abc", null), listOf(ChangedFile("a", 'M', ' ')))
        assertTrue(WorkspaceSafety.canRemove(dirty, force = true).allowed)

        val unreadable = WorktreeState(Worktree("/repo/aether", "abc", null), readError = "permission denied")
        assertFalse(WorkspaceSafety.canRemove(unreadable, force = true).allowed)
    }

    @Test
    fun `a locked workspace needs force`() {
        val locked = WorktreeState(Worktree("/repo/aether", "abc", null, locked = true))
        assertFalse(WorkspaceSafety.canRemove(locked, force = false).allowed)
        assertTrue(WorkspaceSafety.canRemove(locked, force = true).allowed)
    }

    @Test
    fun `merging is refused while the workspace is behind or dirty`() {
        val worktree = Worktree("/repo/aether", "abc", "refs/heads/agent/x")
        assertTrue(WorkspaceSafety.canMerge(WorktreeState(worktree)).allowed)
        assertFalse(WorkspaceSafety.canMerge(WorktreeState(worktree, behind = 3)).allowed)
        assertFalse(WorkspaceSafety.canMerge(WorktreeState(worktree, listOf(ChangedFile("a", 'M', ' ')))).allowed)
        assertFalse(WorkspaceSafety.canMerge(WorktreeState(worktree, listOf(ChangedFile("a", 'U', 'U')))).allowed)
    }

    @Test
    fun `a branch cannot be deleted while a workspace has it checked out`() {
        val worktrees = WorktreeParsing.parseWorktreeList(porcelain)
        assertFalse(WorkspaceSafety.canDeleteBranch("agent/security-center", worktrees).allowed)
        assertTrue(WorkspaceSafety.canDeleteBranch("agent/finished", worktrees).allowed)
    }

    @Test
    fun `commands quote every user supplied value`() {
        assertEquals("'a b'", WorktreeCommands.quote("a b"))
        assertEquals("'it'\\''s'", WorktreeCommands.quote("it's"))

        val injected = WorktreeCommands.create("/tmp/repo x", "agent/a; rm -rf /", "main")
        assertTrue(injected.contains("'agent/a; rm -rf /'"))
        assertFalse("the semicolon must stay inside quotes", injected.contains("; rm -rf / "))
        assertEquals("git worktree add -b 'agent/x' '/tmp/repo' 'main'", WorktreeCommands.create("/tmp/repo", "agent/x", "main"))
        assertEquals("git worktree remove '/tmp/repo' --force", WorktreeCommands.remove("/tmp/repo", force = true))
        assertEquals("cd '/tmp/repo' && git status --porcelain", WorktreeCommands.status("/tmp/repo"))
    }

    @Test
    fun `branch names are slugs and never collide`() {
        assertEquals("agent/security-center", WorktreeCommands.branchName("Security Center"))
        assertEquals("agent/fix-2", WorktreeCommands.branchName("fix", setOf("agent/fix")))
        assertEquals("agent/workspace", WorktreeCommands.branchName("!!!", emptySet()))
        val long = WorktreeCommands.branchName("a".repeat(100))
        assertTrue(long.length <= "agent/".length + 40)
    }

    @Test
    fun `a new worktree is created beside the repository, not inside it`() {
        assertEquals("/home/malik/aether-security", WorktreeCommands.worktreePath("/home/malik/aether", "agent/security"))
    }

    @Test
    fun `two workspaces touching the same file are reported before a merge`() {
        val mine = WorktreeParsing.parseStatus(" M app/Main.kt\n?? notes.txt")
        val theirs = WorktreeParsing.parseStatus(" M app/Main.kt\n M app/Other.kt")

        val compared = ChangeComparison.compare(mine, theirs)
        val overlap = ChangeComparison.overlap(mine, theirs)

        assertEquals(listOf("app/Main.kt"), overlap)
        assertTrue(compared.first { it.path == "app/Main.kt" }.inBoth)
        assertTrue(compared.first { it.path == "notes.txt" }.onlyInSource)
        assertTrue(compared.first { it.path == "app/Other.kt" }.onlyInTarget)
    }

    @Test
    fun `a device workspace runs commands in its own directory`() {
        val access = WorkspaceCapabilities.resolve(java.io.File("/data/user/0/app/files/ws"), null, isSaf = false)
        assertTrue(access.available)
        assertEquals("/data/user/0/app/files/ws", access.workingDirectory?.path)
        assertNull(access.reason)
    }

    @Test
    fun `an SSH workspace runs commands at its remote path instead of being refused`() {
        val access = WorkspaceCapabilities.resolve(null, "/home/malik/aether", isSaf = false)
        assertTrue("SSH workspaces support shell commands", access.available)
        assertEquals("/home/malik/aether", access.workingDirectory?.path)
    }

    @Test
    fun `a file-picker workspace explains why commands cannot run`() {
        val access = WorkspaceCapabilities.resolve(null, null, isSaf = true)
        assertFalse(access.available)
        assertTrue(access.reason!!.contains("system file picker"))
    }

    @Test
    fun `ahead behind output is parsed`() {
        assertEquals(2 to 5, WorktreeParsing.parseAheadBehind("2\t5\n"))
        assertEquals(0 to 0, WorktreeParsing.parseAheadBehind("garbage"))
    }
}
