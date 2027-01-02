package com.aether.app.engineeringlab.security

import java.io.File

/** One text file handed to the scanners. [path] is project-relative with `/` separators. */
data class SourceFile(val path: String, val text: String)

/**
 * Read-only view of the project the scanners run against.
 *
 * The scanners take this interface rather than `WorkspaceFs` so the whole Security Center core
 * stays free of Android and of the app's workspace layer: it can run over a device workspace, an
 * SSH host, an imported GitHub clone, or a plain directory in a unit test, with the same code.
 */
interface ProjectSource {
    fun files(): Sequence<SourceFile>
}

/** Bounds so a scan of a huge tree cannot run away with memory or time. */
data class ScanLimits(
    val maxFileBytes: Long = 1_500_000,
    val maxFiles: Int = 20_000,
)

/**
 * Which files are worth reading. Build outputs, dependency caches and VCS internals are skipped: a
 * scan that reports generated code is noise, and reading `.git` packs as text is both wrong and
 * slow. The rules live here rather than inside a walker so the device workspace adapter and the
 * plain-directory walker cannot drift apart.
 */
object SourceFilter {

    private val ignoredDirectories = setOf(
        ".git", ".gradle", ".kotlin", ".idea", ".cxx", ".fleet", "build", "out", "dist",
        "node_modules", "venv", ".venv", "__pycache__", "pods", "target", "coverage", ".m2",
        ".svelte-kit", ".next", ".nuxt", "generated",
    )

    private val scannableExtensions = setOf(
        "kt", "kts", "java", "xml", "gradle", "properties", "json", "yml", "yaml", "toml",
        "txt", "md", "cfg", "ini", "conf", "env", "sh", "bash", "zsh", "ps1", "js", "jsx",
        "ts", "tsx", "py", "rb", "go", "rs", "c", "h", "cpp", "hpp", "cmake", "pro", "lock",
        "pem", "key", "plist", "html", "htm", "sql", "swift", "m", "mm", "php", "cs", "scala",
        "proto", "aidl", "pom", "graphql", "tf", "tfvars",
    )

    private val scannableNames = setOf(
        ".env", ".env.local", ".env.example", "local.properties", "gradle.properties",
        "keystore.properties", "dockerfile", "docker-compose.yml", "gradlew", "makefile",
    )

    fun isIgnoredDirectory(name: String): Boolean = name.lowercase() in ignoredDirectories

    fun isScannableName(name: String): Boolean {
        val lower = name.lowercase()
        if (lower in scannableNames) return true
        val extension = lower.substringAfterLast('.', "")
        return extension.isNotEmpty() && extension in scannableExtensions
    }
}

/**
 * Walks a real directory. Used for tests and for any workspace that is a real filesystem path.
 */
class DirectorySource(
    private val root: File,
    private val limits: ScanLimits = ScanLimits(),
) : ProjectSource {

    override fun files(): Sequence<SourceFile> = sequence {
        if (!root.isDirectory) return@sequence
        var emitted = 0
        for (file in root.walkTopDown().onEnter { dir -> dir == root || !SourceFilter.isIgnoredDirectory(dir.name) }) {
            if (emitted >= limits.maxFiles) break
            if (!file.isFile) continue
            if (!SourceFilter.isScannableName(file.name)) continue
            if (file.length() > limits.maxFileBytes) continue
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            // A NUL byte means binary content; reading a PNG as text produces bogus matches.
            if (text.indexOf('\u0000') >= 0) continue
            emitted++
            yield(SourceFile(relativePath(file), text))
        }
    }

    private fun relativePath(file: File): String =
        runCatching { file.relativeTo(root).path }.getOrDefault(file.name).replace(File.separatorChar, '/')
}

/**
 * In-memory source. Unit tests use it so a scanner can be exercised without touching the disk,
 * and the app can use it for a workspace whose files were already read.
 */
class MapSource(private val contents: Map<String, String>) : ProjectSource {
    override fun files(): Sequence<SourceFile> = contents.entries.asSequence().map { SourceFile(it.key, it.value) }
}

/**
 * Classifies a project path so test and fixture trees can be reported without being presented as
 * live production problems. A path is a test path when one of its segments is a test directory
 * name: `com/example/...` is a package, not a fixture, and must not be treated as one.
 */
internal object PathClassifier {

    private val testSegments = setOf("test", "tests", "androidtest", "fixtures", "testfixtures", "samples")

    fun isTestOrFixture(path: String): Boolean =
        path.lowercase().split('/', '\\').any { it in testSegments }
}

/** Helpers shared by the scanners: offset to line, line text, escaping. */
internal object TextPositions {

    /** The full source line containing [offset], trimmed to [maxLength] characters. */
    fun lineTextAt(text: String, offset: Int, maxLength: Int = 400): String {
        if (text.isEmpty()) return ""
        val safeOffset = offset.coerceIn(0, text.length - 1)
        val start = text.lastIndexOf('\n', safeOffset).let { if (it < 0) 0 else it + 1 }
        val end = text.indexOf('\n', safeOffset).let { if (it < 0) text.length else it }
        val line = text.substring(start.coerceAtMost(text.length), end.coerceAtMost(text.length)).trim()
        return if (line.length <= maxLength) line else line.take(maxLength) + "…"
    }

    /** Offsets of every line start, so line lookups over one file are O(log n) instead of O(n). */
    fun lineStarts(text: String): IntArray {
        val starts = ArrayList<Int>(text.length / 40 + 1)
        starts.add(0)
        for (index in text.indices) if (text[index] == '\n') starts.add(index + 1)
        return starts.toIntArray()
    }

    /** 1-based line for [offset] using a precomputed [starts] table. */
    fun lineFromStarts(starts: IntArray, offset: Int): Int {
        var low = 0
        var high = starts.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (starts[mid] <= offset) low = mid else high = mid - 1
        }
        return low + 1
    }
}
